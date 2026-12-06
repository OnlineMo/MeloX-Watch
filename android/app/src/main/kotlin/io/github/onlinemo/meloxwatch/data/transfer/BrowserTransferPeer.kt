package io.github.onlinemo.meloxwatch.data.transfer

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/** One ephemeral peer and processor belong to the session, rather than an HTTP socket. */
class BrowserTransferPeer(
    private val authority: TransferSessionAuthority,
    private val store: TransferUploadStore,
    private val backend: TransferBackend,
    private val expectedOrigin: String,
    private val clock: TransferClock = TransferClock { System.nanoTime() / 1_000_000L },
    private val random: SecureRandom = SecureRandom(),
) {
    init { require(expectedOrigin.length <= 512) }
    private val stateLock = Any()
    private val requestMutex = Mutex()
    private val invalidated = AtomicBoolean(false)
    private var challenge: Challenge? = null
    private var enrollment: Enrollment? = null
    @Volatile private var logoutRetiring = false
    @Volatile private var logoutComplete = false
    private var rateWindow = clock.monotonicMs()
    private var controls = 0
    private var chunks = 0
    val logoutCompleted: Boolean get() = logoutComplete
    @Volatile private var processor: TransferRequestProcessor? = null
    val peerFingerprint: TransferFingerprint? get() = synchronized(stateLock) { enrollment?.fingerprint }

    class Hello(val opening: TransferOpening, val challengeId: String, val challengeNonce: String) {
        override fun toString(): String = "<local-browser-hello>"
    }
    private class Challenge(val opening: TransferOpening, val id: String, val nonce: String, val deadline: Long)
    private class Enrollment(val fingerprint: TransferFingerprint, val key: RSAPublicKey, val challenge: Challenge,
        var sequence: Long, val nonces: ArrayDeque<String>)

    /** Packaged assets share the session control budget and original deadline. */
    internal fun admitAsset() = synchronized(stateLock) {
        checkBusinessActive()
        admit(chunk = false)
    }

    fun hello(): Hello = synchronized(stateLock) {
        admit(chunk = false)
        checkBusinessActive()
        if (enrollment != null) throw TransferException(TransferIssue.BUSY)
        val opening = authority.currentOpening()
        val now = clock.monotonicMs()
        val current = challenge?.takeIf { it.deadline > now && it.opening.sessionId == opening.sessionId }
            ?: Challenge(opening, UUID.randomUUID().toString(), base64(ByteArray(32).also(random::nextBytes)),
                Math.addExact(now, minOf(opening.remainingMs, TransferLimits.PAIRING_MS))).also { challenge = it }
        Hello(opening, current.id, current.nonce)
    }

    /** tryLock prevents an unbounded queue; the slot includes actual response transmission. */
    suspend fun execute(request: BrowserTransferHttp.Request, write: (TransferProcessedResponse) -> Unit) {
        if (!requestMutex.tryLock()) throw TransferException(TransferIssue.BUSY)
        try {
            checkBusinessActive()
            if (request.method != "POST" || request.path != BrowserTransferHttp.REQUEST) invalid()
            val input = ByteArrayInputStream(request.body)
            val decoded = TransferProtocolCodec.readRequest(input)
            if (input.available() != 0) invalid()
            admit(decoded is TransferRequest.UploadChunk)
            val selected = verify(request, decoded)
            val handler = processor ?: TransferRequestProcessor(selected.fingerprint, authority, store, backend, clock)
            val result = try { handler.process(decoded) } catch (failure: TransferException) {
                TransferProcessedResponse(TransferResponse.Failure(decoded.requestId, failure.issue)) { checkBusinessActive() }
            }
            checkBusinessActive()
            if (decoded is TransferRequest.Pair && result.response is TransferResponse.PairPending) synchronized(stateLock) {
                checkBusinessActive()
                enrollment = selected
                processor = handler
            }
            write(TransferProcessedResponse(result.response) { checkBusinessActive(); result.checkActive() })
        } finally { requestMutex.unlock() }
    }

    /** After retirement only signed exit receipts remain; the original session deadline still applies. */
    suspend fun logout(request: BrowserTransferHttp.Request,
        onRetired: (TransferFingerprint) -> Unit = {}, write: () -> Unit) {
        if (!requestMutex.tryLock()) throw TransferException(TransferIssue.BUSY)
        try {
            checkActive()
            if (request.method != "DELETE" || request.path != BrowserTransferHttp.PEER || request.body.isNotEmpty()) invalid()
            admit(chunk = false)
            val selected = verify(request, null)
            val revoke = !logoutComplete
            if (revoke) {
                // Failed retirement cannot reopen business or discard its signed recovery owner.
                logoutRetiring = true
                try {
                    processor?.close()
                    processor = null
                    backend.closePeerViews(selected.fingerprint, selected.challenge.opening.sessionId)
                } catch (_: Exception) {
                    throw TransferException(TransferIssue.RECOVERY_REQUIRED)
                }
            }
            checkActive()
            // The response lease follows actual retirement and precedes peer-specific revocation.
            onRetired(selected.fingerprint)
            if (revoke) {
                logoutComplete = true
                authority.revokeForLocalUi(selected.fingerprint)
            }
            checkActive()
            write()
        } finally { requestMutex.unlock() }
    }

    /** Safe for the parent's stop/revoke callback; physical retirement is acknowledged by close. */
    fun invalidate() { invalidated.set(true) }

    /** Invoke after raw/TLS close and worker join; a failed close keeps the same processor. */
    suspend fun close() = withContext(NonCancellable) {
        invalidate()
        requestMutex.lock()
        try {
            processor?.close()
            processor = null
            synchronized(stateLock) { enrollment = null; challenge = null }
        } finally { requestMutex.unlock() }
    }

    private fun verify(request: BrowserTransferHttp.Request, decoded: TransferRequest?): Enrollment = synchronized(stateLock) {
        checkActive()
        val opening = authority.currentOpening()
        val target = required(request, "X-MeloX-Target")
        val session = required(request, "X-MeloX-Session")
        val peer = required(request, "X-MeloX-Peer")
        val challengeId = required(request, "X-MeloX-Challenge")
        val sequenceText = required(request, "X-MeloX-Sequence")
        val nonce = required(request, "X-MeloX-Nonce")
        val hash = required(request, "X-MeloX-Body-SHA256")
        if (required(request, "X-MeloX-Bridge") != "1" || request.header("Origin") != expectedOrigin ||
            !HEX.matches(target) || !HEX.matches(peer) || !HEX.matches(hash) || !UUID_TEXT.matches(session) ||
            !UUID_TEXT.matches(challengeId) || !SEQUENCE.matches(sequenceText)) invalid()
        val sequence = sequenceText.toLongOrNull()?.takeIf { it > 0 } ?: invalid()
        decodeBase64(nonce, 16, 16)
        val signature = decodeBase64(required(request, "X-MeloX-Signature"), 256, 256)
        if (target != opening.target.forLocalDisplay() || session != opening.sessionId) throw TransferException(TransferIssue.WRONG_TARGET)
        if (hash != hex(MessageDigest.getInstance("SHA-256").digest(request.body))) throw TransferException(TransferIssue.INTEGRITY_FAILED)
        when (decoded) {
            is TransferRequest.Pair -> if (decoded.target != opening.target || decoded.sessionId != session) throw TransferException(TransferIssue.WRONG_TARGET)
            is TransferRequest.Authenticate -> if (decoded.target != opening.target || decoded.sessionId != session) throw TransferException(TransferIssue.WRONG_TARGET)
            is TransferRequest.Authorized -> if (decoded.scope.target != opening.target || decoded.scope.sessionId != session) throw TransferException(TransferIssue.WRONG_TARGET)
            null -> Unit
        }
        val current = enrollment
        val selected: Enrollment
        if (current == null) {
            if (decoded !is TransferRequest.Pair) throw TransferException(TransferIssue.UNAUTHENTICATED)
            val initial = challenge ?: throw TransferException(TransferIssue.UNAUTHENTICATED)
            // Consuming before key/signature work makes one challenge a single enrollment attempt.
            challenge = null
            if (initial.id != challengeId || initial.opening.sessionId != session) throw TransferException(TransferIssue.WRONG_TARGET)
            if (clock.monotonicMs() >= initial.deadline) throw TransferException(TransferIssue.EXPIRED)
            val encoded = decodeBase64(required(request, "X-MeloX-Public-Key"), 1, 1024)
            val key = try { KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(encoded)) as? RSAPublicKey }
                catch (_: Exception) { null } ?: invalid()
            if (key.modulus.bitLength() != 2048 || key.publicExponent.toString() != "65537" || !key.encoded.contentEquals(encoded)) invalid()
            val fingerprint = TransferFingerprint.digest(encoded)
            if (fingerprint.forLocalDisplay() != peer) throw TransferException(TransferIssue.UNAUTHENTICATED)
            selected = Enrollment(fingerprint, key, initial, 0L, ArrayDeque())
        } else {
            if (decoded is TransferRequest.Pair || request.header("X-MeloX-Public-Key") != null) invalid()
            if (current.fingerprint.forLocalDisplay() != peer || current.challenge.id != challengeId) throw TransferException(TransferIssue.UNAUTHENTICATED)
            selected = current
        }
        if (sequence <= selected.sequence || nonce in selected.nonces) throw TransferException(TransferIssue.UNAUTHENTICATED)
        val fields = listOf("MeloXBrowserBridge/1", request.method, request.path, expectedOrigin, target, session,
            peer, challengeId, selected.challenge.nonce, sequenceText, nonce, hash)
        val valid = try {
            Signature.getInstance("SHA256withRSA").run { initVerify(selected.key); update(signedFields(fields)); verify(signature) }
        } catch (_: Exception) { false }
        if (!valid) throw TransferException(TransferIssue.UNAUTHENTICATED)
        selected.sequence = sequence
        selected.nonces.addLast(nonce)
        while (selected.nonces.size > 32) selected.nonces.removeFirst()
        selected
    }

    private fun checkActive() {
        if (invalidated.get()) throw TransferException(TransferIssue.CLOSED)
        authority.currentOpening()
    }

    private fun checkBusinessActive() {
        checkActive()
        if (logoutRetiring) throw TransferException(TransferIssue.CLOSED)
    }

    /** Session admission survives failed enrollment attempts and precedes RSA work. */
    private fun admit(chunk: Boolean) = synchronized(stateLock) {
        val now = clock.monotonicMs()
        if (now - rateWindow >= 1000L) { rateWindow = now; controls = 0; chunks = 0 }
        if (chunk) {
            if (chunks >= TransferLimits.CHUNKS_PER_SECOND) throw TransferException(TransferIssue.RATE_LIMITED)
            chunks++
        } else {
            if (controls >= TransferLimits.CONTROLS_PER_SECOND) throw TransferException(TransferIssue.RATE_LIMITED)
            controls++
        }
    }

    companion object {
        private val HEX = Regex("[0-9a-f]{64}")
        private val UUID_TEXT = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val SEQUENCE = Regex("[1-9][0-9]{0,18}")
        private val BASE64URL = Regex("[A-Za-z0-9_-]+")
        private fun required(request: BrowserTransferHttp.Request, name: String): String = request.header(name) ?: invalid()
        private fun base64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        private fun decodeBase64(text: String, minimum: Int, maximum: Int): ByteArray {
            if (!BASE64URL.matches(text) || text.length > (maximum * 4 + 2) / 3) invalid()
            val bytes = try { Base64.getUrlDecoder().decode(text) } catch (_: IllegalArgumentException) { invalid() }
            if (bytes.size !in minimum..maximum || base64(bytes) != text) invalid()
            return bytes
        }
        private fun signedFields(fields: List<String>): ByteArray {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { output -> fields.forEach { field ->
                val encoded = field.toByteArray(Charsets.UTF_8)
                output.writeInt(encoded.size)
                output.write(encoded)
            } }
            return bytes.toByteArray()
        }
        private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
        private fun invalid(): Nothing = throw TransferException(TransferIssue.INVALID_INPUT)
    }
}
