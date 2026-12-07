package io.github.onlinemo.meloxwatch.data.transfer

import android.app.Application
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], application = Application::class)
class BrowserTransferPeerTest {
    @get:Rule val temporary = TemporaryFolder()
    private val origin = "https://127.0.0.1:8443"

    @Test fun signedPairNeedsLocalApprovalAndReplayTamperingAndUnapprovedCapabilitiesCannotReachBackend() = runBlocking(Dispatchers.Default) {
        val clock = TransferTestFixtures.Clock()
        val fixture = TransferTestFixtures.StoreFixture(temporary.newFolder(), clock = clock)
        val authority = TransferSessionAuthority(clock)
        val opening = authority.begin(TransferTestFixtures.fingerprint())
        val peer = BrowserTransferPeer(authority, fixture.store, fixture.backend, origin, clock)
        val client = Client(peer.hello())
        val pair = TransferRequest.Pair(TransferTestFixtures.id(), opening.target, opening.sessionId,
            checkNotNull(authority.pairingCodeForLocalUi()), setOf(TransferCapability.READ_LIBRARY))
        val pairWire = client.request(pair, initial = true)
        assertTrue(client.execute(peer, pairWire) is TransferResponse.PairPending)
        assertEquals(client.fingerprint, authority.state.value.pending?.fingerprint)
        assertFailure(TransferIssue.NOT_APPROVED, client.execute(peer, client.request(TransferRequest.Authenticate(TransferTestFixtures.id(), opening.target, opening.sessionId))))
        authority.approveForLocalUi(client.fingerprint, setOf(TransferCapability.READ_LIBRARY))
        val auth = client.execute(peer, client.request(TransferRequest.Authenticate(TransferTestFixtures.id(), opening.target, opening.sessionId))) as TransferResponse.Authenticated
        val scope = TransferScope(opening.target, opening.sessionId, auth.bearer)
        val read = TransferRequest.ReadPage(TransferTestFixtures.id(), scope, TransferCatalogKind.TRACKS,
            null, null, null, null, null, "", 100)
        val wire = client.request(read)
        assertTrue(client.execute(peer, wire) is TransferResponse.Page)
        val calls = fixture.backend.readCalls.get()
        expect(TransferIssue.UNAUTHENTICATED) { client.execute(peer, wire) }
        val fresh = client.request(read)
        val tampered = fresh.body.copyOf().also { it[23] = (it[23].toInt() xor 1).toByte() }
        expect(TransferIssue.INTEGRITY_FAILED) { client.execute(peer,
            BrowserTransferHttp.Request(fresh.method, fresh.path, fresh.headers, tampered, true)) }
        assertFailure(TransferIssue.PERMISSION_DENIED, client.execute(peer, client.request(TransferRequest.BeginUpload(
            TransferTestFixtures.id(), scope, TransferTestFixtures.declaration(TransferTestFixtures.wav())))))
        assertEquals(calls, fixture.backend.readCalls.get())
        assertEquals(0, fixture.backend.commitCalls.get())
        assertEquals(0, fixture.accounting.reservationCount)
        clock.now = 1000L
        repeat(TransferLimits.CONTROLS_PER_SECOND - 1) { peer.admitAsset() }
        expect(TransferIssue.BUSY) { peer.hello() }
        expect(TransferIssue.RATE_LIMITED) { peer.admitAsset() }
        expect(TransferIssue.RATE_LIMITED) { peer.hello() }
        clock.now = 2000L
        peer.admitAsset()
        expect(TransferIssue.BUSY) { peer.hello() }
        clock.now = TransferLimits.SESSION_MS
        expect(TransferIssue.EXPIRED) { peer.admitAsset() }
        authority.stop()
        expect(TransferIssue.CLOSED) { peer.admitAsset() }
        peer.close()
    }

    @Test fun approvedUploadSurvivesIndependentHttpWiresAndSignedExitAcknowledgesActualRetirement() = runBlocking(Dispatchers.Default) {
        val fixture = TransferTestFixtures.StoreFixture(temporary.newFolder())
        var failViewClose = true
        val backend = object : TransferBackend by fixture.backend {
            override suspend fun closePeerViews(peer: TransferFingerprint, sessionId: String) {
                if (failViewClose) { failViewClose = false; throw TransferException(TransferIssue.STORAGE_UNAVAILABLE) }
                fixture.backend.closePeerViews(peer, sessionId)
            }
        }
        var responseLease: TransferFingerprint? = null
        val authority = TransferSessionAuthority(onRevoked = { revoked ->
            if (revoked != null) {
                assertEquals(revoked, responseLease)
                assertEquals(1, fixture.backend.closeCalls.get())
                assertEquals(0, fixture.accounting.reservationCount)
            }
        })
        val opening = authority.begin(TransferTestFixtures.fingerprint())
        val peer = BrowserTransferPeer(authority, fixture.store, backend, origin)
        val client = Client(peer.hello())
        client.execute(peer, client.request(TransferRequest.Pair(TransferTestFixtures.id(), opening.target, opening.sessionId,
            checkNotNull(authority.pairingCodeForLocalUi()), setOf(TransferCapability.UPLOAD_AUDIO)), initial = true))
        authority.approveForLocalUi(client.fingerprint, setOf(TransferCapability.UPLOAD_AUDIO))
        val auth = client.execute(peer, client.request(TransferRequest.Authenticate(TransferTestFixtures.id(), opening.target, opening.sessionId))) as TransferResponse.Authenticated
        val scope = TransferScope(opening.target, opening.sessionId, auth.bearer)
        val audio = TransferTestFixtures.wav()
        val operation = TransferTestFixtures.id()
        val ready = client.execute(peer, client.request(TransferRequest.BeginUpload(operation, scope, TransferTestFixtures.declaration(audio)))) as TransferResponse.UploadReady
        assertEquals(1, fixture.accounting.reservationCount)
        val accepted = client.execute(peer, client.request(TransferRequest.UploadChunk(TransferTestFixtures.id(), scope, ready.ticket, 0L, audio))) as TransferResponse.ChunkAccepted
        assertEquals(audio.size.toLong(), accepted.nextOffset)
        val complete = client.execute(peer, client.request(TransferRequest.FinishUpload(TransferTestFixtures.id(), scope, ready.ticket))) as TransferResponse.Completed
        assertTrue(fixture.backend.receiptExists(operation) && complete.receipt.actualBytes == audio.size.toLong())
        assertEquals(1, fixture.backend.commitCalls.get())
        assertEquals(0, fixture.accounting.reservationCount)
        val exitRequest = client.request(null)
        val invalidSignature = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(256))
        val unverified = BrowserTransferHttp.Request(exitRequest.method, exitRequest.path,
            exitRequest.headers + ("x-melox-signature" to invalidSignature), exitRequest.body, exitRequest.keepAlive)
        expect(TransferIssue.UNAUTHENTICATED) {
            peer.logout(unverified, onRetired = { fail("Unverified exit cannot lease a response") }) {
                fail("Unverified exit cannot acknowledge retirement")
            }
        }
        expect(TransferIssue.RECOVERY_REQUIRED) {
            peer.logout(client.request(null), onRetired = { fail("Unfinished close cannot lease a response") }) {
                fail("Unfinished close cannot acknowledge exit")
            }
        }
        assertTrue(!peer.logoutCompleted)
        expect(TransferIssue.CLOSED) { client.execute(peer, client.request(TransferRequest.Authenticate(TransferTestFixtures.id(), opening.target, opening.sessionId))) }
        var acknowledged = false
        peer.logout(client.request(null), onRetired = { verifiedPeer ->
            assertEquals(client.fingerprint, verifiedPeer)
            assertEquals(client.fingerprint, authority.state.value.approvedPeer)
            assertEquals(1, fixture.backend.closeCalls.get())
            responseLease = verifiedPeer
        }) {
            assertEquals(1, fixture.backend.closeCalls.get())
            assertEquals(0, fixture.accounting.reservationCount)
            assertTrue(authority.state.value.approvedPeer == null)
            acknowledged = true
        }
        assertTrue(acknowledged)
        responseLease = null
        peer.logout(client.request(null), onRetired = { verifiedPeer ->
            assertEquals(client.fingerprint, verifiedPeer)
            assertTrue(responseLease == null)
            responseLease = verifiedPeer
        }) { assertEquals(1, fixture.backend.closeCalls.get()) }
        assertEquals(client.fingerprint, responseLease)
        expect(TransferIssue.CLOSED) { client.execute(peer, client.request(TransferRequest.Authenticate(TransferTestFixtures.id(), opening.target, opening.sessionId))) }
        authority.stop()
        expect(TransferIssue.CLOSED) {
            peer.logout(client.request(null), onRetired = { fail("Closed session cannot lease a response") }) {
                fail("Closed session cannot acknowledge exit")
            }
        }
        peer.close()
    }

    private inner class Client(private val hello: BrowserTransferPeer.Hello) {
        private val key: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val fingerprint = TransferFingerprint.digest(key.public.encoded)
        private var sequence = 0L

        /** Independent HTTP input streams exercise the session-owned upload processor. */
        fun request(request: TransferRequest?, initial: Boolean = false): BrowserTransferHttp.Request {
            val body = ByteArrayOutputStream().also { out -> request?.let { TransferProtocolCodec.writeRequest(out, it) } }.toByteArray()
            val method = if (request == null) "DELETE" else "POST"
            val path = if (request == null) BrowserTransferHttp.PEER else BrowserTransferHttp.REQUEST
            val nonce = b64(ByteArray(16).also(java.security.SecureRandom()::nextBytes))
            val hash = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it.toInt() and 255) }
            val next = (++sequence).toString()
            val fields = listOf("MeloXBrowserBridge/1", method, path, origin, hello.opening.target.forLocalDisplay(),
                hello.opening.sessionId, fingerprint.forLocalDisplay(), hello.challengeId, hello.challengeNonce, next, nonce, hash)
            val signed = ByteArrayOutputStream()
            DataOutputStream(signed).use { out -> fields.forEach { field ->
                val bytes = field.toByteArray(Charsets.UTF_8); out.writeInt(bytes.size); out.write(bytes)
            } }
            val signature = Signature.getInstance("SHA256withRSA").run { initSign(key.private); update(signed.toByteArray()); sign() }
            val header = buildString {
                append("$method $path HTTP/1.1\r\nHost: 127.0.0.1:8443\r\nOrigin: $origin\r\n")
                append("Content-Length: ${body.size}\r\n")
                if (request != null) append("Content-Type: application/octet-stream\r\n")
                append("X-MeloX-Bridge: 1\r\nX-MeloX-Target: ${hello.opening.target.forLocalDisplay()}\r\n")
                append("X-MeloX-Session: ${hello.opening.sessionId}\r\nX-MeloX-Peer: ${fingerprint.forLocalDisplay()}\r\n")
                append("X-MeloX-Challenge: ${hello.challengeId}\r\nX-MeloX-Sequence: $next\r\nX-MeloX-Nonce: $nonce\r\n")
                append("X-MeloX-Body-SHA256: $hash\r\nX-MeloX-Signature: ${b64(signature)}\r\n")
                if (initial) append("X-MeloX-Public-Key: ${b64(key.public.encoded)}\r\n")
                append("\r\n")
            }
            return checkNotNull(BrowserTransferHttp(origin).read(ByteArrayInputStream(header.toByteArray(Charsets.US_ASCII) + body)))
        }

        suspend fun execute(peer: BrowserTransferPeer, request: BrowserTransferHttp.Request): TransferResponse {
            var response: TransferResponse? = null
            peer.execute(request) { it.checkActive(); response = it.response }
            return checkNotNull(response)
        }
        private fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private suspend fun expect(issue: TransferIssue, action: suspend () -> Unit) {
        try { action(); fail("Expected a signed transfer rejection") }
        catch (error: TransferException) { assertEquals(issue, error.issue) }
    }

    private fun assertFailure(issue: TransferIssue, response: TransferResponse) {
        assertTrue(response is TransferResponse.Failure)
        assertEquals(issue, (response as TransferResponse.Failure).issue)
    }
}
