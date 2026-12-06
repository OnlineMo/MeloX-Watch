package io.github.onlinemo.meloxwatch.data.transfer

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import io.github.onlinemo.meloxwatch.data.local.BrowserCertificateFormat
import io.github.onlinemo.meloxwatch.data.local.LocalProviderIo
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.security.auth.x500.X500Principal

/** Browser trust is explicit and separate from the native mutual-TLS identity. */
class BrowserTlsIdentity private constructor(
    private val leafKey: PrivateKey,
    private val leaf: X509Certificate,
    private val authority: X509Certificate,
) {
    val targetFingerprint: TransferFingerprint = TransferFingerprint.digest(leaf.encoded)
    val authorityFingerprint: TransferFingerprint = TransferFingerprint.digest(authority.encoded)

    /** Only this public CA certificate may be exported to a verified local destination. */
    fun publicAuthorityCertificate(): ByteArray = authority.encoded.copyOf()

    fun serverContext(): SSLContext = SSLContext.getInstance("TLSv1.2").also { context ->
        context.init(arrayOf(object : X509ExtendedKeyManager() {
            override fun getClientAliases(keyType: String?, issuers: Array<Principal>?): Array<String>? = null
            override fun chooseClientAlias(keyType: Array<String>?, issuers: Array<Principal>?, socket: Socket?): String? = null
            override fun getServerAliases(keyType: String?, issuers: Array<Principal>?): Array<String>? = if (keyType == "RSA") arrayOf("browser") else null
            override fun chooseServerAlias(keyType: String?, issuers: Array<Principal>?, socket: Socket?): String? = if (keyType == "RSA") "browser" else null
            override fun getCertificateChain(alias: String?): Array<X509Certificate>? = if (alias == "browser") arrayOf(leaf, authority) else null
            override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == "browser") leafKey else null
            override fun chooseEngineClientAlias(keyType: Array<String>?, issuers: Array<Principal>?, engine: SSLEngine?): String? = null
            override fun chooseEngineServerAlias(keyType: String?, issuers: Array<Principal>?, engine: SSLEngine?): String? = if (keyType == "RSA") "browser" else null
        }), null, SecureRandom())
    }

    fun serverSocket(context: SSLContext, raw: Socket): SSLSocket =
        (context.socketFactory.createSocket(raw, raw.inetAddress.hostAddress, raw.port, true) as SSLSocket).also { socket ->
            requireBrowser("TLSv1.2" in socket.supportedProtocols && CIPHER in socket.supportedCipherSuites)
            socket.useClientMode = false
            socket.needClientAuth = false
            socket.enabledProtocols = arrayOf("TLSv1.2")
            socket.enabledCipherSuites = arrayOf(CIPHER)
            socket.soTimeout = TransferLimits.IDLE_MS.toInt()
            socket.setSoLinger(false, 0)
        }

    companion object {
        private const val ROOT_ALIAS = "melox.browser.ca.v1"
        private const val LEAF_ALIAS = "melox.browser.leaf.v1"
        private const val CIPHER = "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256"
        private const val DAY_MS = 86_400_000L
        private const val MAX_CERT_BYTES = 16 * 1024
        private val ROOT_NAME = X500Principal("CN=MeloX Local Browser Authority")
        private val LEAF_NAME = X500Principal("CN=MeloX Local Browser Server")

        /** An existing key/certificate mismatch fails closed; native keys are never touched. */
        suspend fun loadOrCreate(context: Context, io: LocalProviderIo, address: InetAddress): BrowserTlsIdentity = io.read { signal ->
            signal.throwIfCanceled()
            requireBrowser((address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress ||
                address.address.size == 16 && (address.address[0].toInt() and 0xfe) == 0xfc) &&
                !address.isAnyLocalAddress && !address.isMulticastAddress && address.address.size in setOf(4, 16))
            val directory = File(context.applicationContext.noBackupFilesDir, "browser-tls-v1")
            requireBrowser(directory.absoluteFile == directory.canonicalFile && !Files.isSymbolicLink(directory.toPath()) &&
                (directory.isDirectory || directory.mkdirs()))
            val rootFile = File(directory, "authority.der")
            val leafFile = File(directory, "server.der")
            val store = KeyStore.getInstance("AndroidKeyStore").also { it.load(null) }
            val rootExists = store.containsAlias(ROOT_ALIAS)
            val leafExists = store.containsAlias(LEAF_ALIAS)
            val new = !rootExists && !leafExists && !atomicExists(rootFile) && !atomicExists(leafFile)
            requireBrowser(new || rootExists && leafExists && atomicReadable(rootFile) && atomicReadable(leafFile))
            var createdRoot = false
            var createdLeaf = false
            var completed = false
            try {
                val now = Date()
                if (new) {
                    createdRoot = true; generate(store, ROOT_ALIAS, now)
                    createdLeaf = true; generate(store, LEAF_ALIAS, now)
                }
                signal.throwIfCanceled()
                val rootKey = store.getKey(ROOT_ALIAS, null) as? PrivateKey ?: throw TransferException(TransferIssue.IDENTITY_UNAVAILABLE)
                val leafKey = store.getKey(LEAF_ALIAS, null) as? PrivateKey ?: throw TransferException(TransferIssue.IDENTITY_UNAVAILABLE)
                val rootPublic = store.getCertificate(ROOT_ALIAS).publicKey as? RSAPublicKey ?: throw TransferException(TransferIssue.IDENTITY_UNAVAILABLE)
                val leafPublic = store.getCertificate(LEAF_ALIAS).publicKey as? RSAPublicKey ?: throw TransferException(TransferIssue.IDENTITY_UNAVAILABLE)
                requireBrowser(rootPublic.modulus.bitLength() == 2048 && leafPublic.modulus.bitLength() == 2048)
                proveKey(rootKey, rootPublic)
                proveKey(leafKey, leafPublic)
                val root = if (new) certificate(rootPublic.encoded, rootKey, true, null, now)
                    else readCertificate(rootFile)
                validateRoot(root, rootPublic, now)
                val previous = if (new) null else readCertificate(leafFile).also { validateLeaf(it, root, leafPublic) }
                val previousAddress = previous?.let(::certificateAddress)
                // A new explicitly selected address or expiry renews only the leaf under the same trusted CA/key.
                val leaf = if (previous == null || previousAddress?.contentEquals(address.address) != true || previous.notAfter.time - now.time < 7 * DAY_MS)
                    certificate(leafPublic.encoded, rootKey, false, address.address, now, root.notAfter)
                else previous
                validateLeaf(leaf, root, leafPublic)
                leaf.checkValidity(now)
                signal.throwIfCanceled()
                if (new) writeCertificate(rootFile, root.encoded)
                if (previous !== leaf) writeCertificate(leafFile, leaf.encoded)
                signal.throwIfCanceled()
                BrowserTlsIdentity(leafKey, leaf, root).also { completed = true }
            } catch (cancelled: android.os.OperationCanceledException) { throw cancelled }
              catch (error: TransferException) { throw error }
              catch (_: Exception) { throw TransferException(TransferIssue.IDENTITY_UNAVAILABLE) }
            finally {
                // Only never-returned first-install identities may be cleaned up; existing trust stays intact.
                if (!completed && new) {
                    if (createdLeaf) store.deleteEntry(LEAF_ALIAS)
                    if (createdRoot) store.deleteEntry(ROOT_ALIAS)
                    if (leafFile.exists()) AtomicFile(leafFile).delete()
                    if (rootFile.exists()) AtomicFile(rootFile).delete()
                }
            }
        }

        private fun generate(store: KeyStore, alias: String, now: Date) {
            requireBrowser(!store.containsAlias(alias))
            val builder = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setKeySize(2048).setDigests(KeyProperties.DIGEST_SHA256)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .setCertificateSubject(if (alias == ROOT_ALIAS) ROOT_NAME else LEAF_NAME).setCertificateSerialNumber(serial())
                .setCertificateNotBefore(Date(now.time - DAY_MS)).setCertificateNotAfter(Date(now.time + 5 * 365 * DAY_MS))
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply { initialize(builder.build()) }.generateKeyPair()
        }

        private fun readCertificate(file: File): X509Certificate {
            for (part in listOf(file, File(file.path + ".bak"), File(file.path + ".new"))) {
                requireBrowser(!Files.isSymbolicLink(part.toPath()) && (!part.exists() ||
                    Files.isRegularFile(part.toPath(), LinkOption.NOFOLLOW_LINKS) && part.length() <= MAX_CERT_BYTES))
            }
            val bytes = AtomicFile(file).openRead().use { input ->
                val buffer = ByteArray(MAX_CERT_BYTES + 1)
                var count = 0
                while (count < buffer.size) {
                    val read = input.read(buffer, count, buffer.size - count)
                    if (read < 0) break
                    if (read > 0) count += read
                }
                requireBrowser(count in 1..MAX_CERT_BYTES)
                buffer.copyOf(count)
            }
            requireBrowser(bytes.size in 1..MAX_CERT_BYTES)
            return parse(bytes)
        }

        private fun atomicExists(file: File): Boolean = listOf(file, File(file.path + ".bak"), File(file.path + ".new"))
            .any { Files.exists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }

        private fun atomicReadable(file: File): Boolean = file.isFile || File(file.path + ".bak").isFile

        private fun proveKey(key: PrivateKey, public: RSAPublicKey) {
            val challenge = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val signed = Signature.getInstance("SHA256withRSA").apply { initSign(key); update(challenge) }.sign()
            requireBrowser(Signature.getInstance("SHA256withRSA").apply { initVerify(public); update(challenge) }.verify(signed))
        }

        private fun parse(bytes: ByteArray): X509Certificate = ByteArrayInputStream(bytes).use { input ->
            (CertificateFactory.getInstance("X.509").generateCertificate(input) as X509Certificate).also {
                requireBrowser(input.available() == 0 && it.encoded.contentEquals(bytes))
            }
        }

        private fun writeCertificate(file: File, bytes: ByteArray) {
            requireBrowser(bytes.size in 1..MAX_CERT_BYTES && !Files.isSymbolicLink(file.toPath()))
            val atomic = AtomicFile(file)
            val output = atomic.startWrite()
            try { output.write(bytes); atomic.finishWrite(output) }
            catch (error: Exception) { atomic.failWrite(output); throw error }
        }

        private fun validateRoot(root: X509Certificate, public: RSAPublicKey, now: Date) {
            BrowserCertificateFormat.verify(root.encoded, now)
            requireBrowser(root.publicKey.encoded.contentEquals(public.encoded))
        }

        private fun validateLeaf(leaf: X509Certificate, root: X509Certificate, public: RSAPublicKey) {
            leaf.verify(root.publicKey)
            val usage = leaf.keyUsage
            val alternative = leaf.subjectAlternativeNames?.singleOrNull()
            requireBrowser(leaf.subjectX500Principal == LEAF_NAME && leaf.issuerX500Principal == ROOT_NAME && leaf.publicKey.encoded.contentEquals(public.encoded) &&
                leaf.basicConstraints == -1 && leaf.sigAlgOID == "1.2.840.113549.1.1.11" && !leaf.hasUnsupportedCriticalExtension() &&
                leaf.extendedKeyUsage == listOf("1.3.6.1.5.5.7.3.1") && alternative?.getOrNull(0) == 7 && alternative?.getOrNull(1) is String &&
                leaf.notBefore >= root.notBefore && leaf.notAfter <= root.notAfter &&
                leaf.criticalExtensionOIDs?.containsAll(setOf("2.5.29.19", "2.5.29.15")) == true &&
                usage != null && usage[0] && usage.indices.all { it == 0 || !usage[it] } && leaf.encoded.size <= MAX_CERT_BYTES)
            certificateAddress(leaf)
        }

        private fun certificateAddress(certificate: X509Certificate): ByteArray {
            val literal = certificate.subjectAlternativeNames?.singleOrNull()?.getOrNull(1) as? String
                ?: throw TransferException(TransferIssue.IDENTITY_UNAVAILABLE)
            // A numeric type7 SAN is never a hostname; rejecting every other character avoids DNS.
            requireBrowser(literal.length <= 45 && literal.all { it in "0123456789abcdefABCDEF:." } &&
                (':' in literal || literal.matches(Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))))
            return InetAddress.getByName(literal).address
        }

        private fun serial(): BigInteger = BigInteger(127, SecureRandom()).add(BigInteger.ONE)

        /** RFC5280's required fields/extensions only; values originate from the actual runtime identity. */
        private fun certificate(spki: ByteArray, signer: PrivateKey, ca: Boolean, address: ByteArray?, now: Date, until: Date? = null): X509Certificate {
            val algorithm = Der.sequence(Der.oid(SHA256_RSA), Der.tag(5, byteArrayOf()))
            val basic = if (ca) Der.sequence(Der.tag(1, byteArrayOf(-1)), Der.integer(BigInteger.ZERO)) else Der.sequence()
            val usage = Der.tag(3, if (ca) byteArrayOf(2, 4) else byteArrayOf(7, -128))
            val extensions = mutableListOf(
                extension(BASIC_CONSTRAINTS, basic, true), extension(KEY_USAGE, usage, true),
            )
            if (!ca) {
                requireBrowser(address?.size in setOf(4, 16))
                extensions += extension(EXTENDED_USAGE, Der.sequence(Der.oid(SERVER_AUTH)), false)
                extensions += extension(SUBJECT_ALT_NAME, Der.sequence(Der.tag(0x87, checkNotNull(address))), false)
            }
            val expires = minOf(now.time + (if (ca) 5 * 365 else 365) * DAY_MS, until?.time ?: Long.MAX_VALUE)
            val validity = Der.sequence(Der.time(Date(now.time - DAY_MS)), Der.time(Date(expires)))
            val tbs = Der.sequence(Der.tag(0xa0, Der.integer(BigInteger.valueOf(2L))), Der.integer(serial()), algorithm,
                ROOT_NAME.encoded, validity, (if (ca) ROOT_NAME else LEAF_NAME).encoded, spki, Der.tag(0xa3, Der.sequence(*extensions.toTypedArray())))
            val signature = Signature.getInstance("SHA256withRSA").apply { initSign(signer); update(tbs) }.sign()
            return parse(Der.sequence(tbs, algorithm, Der.tag(3, byteArrayOf(0) + signature)))
        }

        private fun extension(oid: ByteArray, value: ByteArray, critical: Boolean): ByteArray =
            if (critical) Der.sequence(Der.oid(oid), Der.tag(1, byteArrayOf(-1)), Der.tag(4, value))
            else Der.sequence(Der.oid(oid), Der.tag(4, value))

        private val SHA256_RSA = byteArrayOf(0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 1, 1, 0x0b)
        private val BASIC_CONSTRAINTS = byteArrayOf(0x55, 0x1d, 0x13)
        private val KEY_USAGE = byteArrayOf(0x55, 0x1d, 0x0f)
        private val SUBJECT_ALT_NAME = byteArrayOf(0x55, 0x1d, 0x11)
        private val EXTENDED_USAGE = byteArrayOf(0x55, 0x1d, 0x25)
        private val SERVER_AUTH = byteArrayOf(0x2b, 6, 1, 5, 5, 7, 3, 1)
    }
}

private object Der {
    fun tag(type: Int, bytes: ByteArray): ByteArray {
        requireBrowser(bytes.size <= 16 * 1024)
        val size = if (bytes.size < 128) byteArrayOf(bytes.size.toByte()) else if (bytes.size < 256) byteArrayOf(0x81.toByte(), bytes.size.toByte())
            else byteArrayOf(0x82.toByte(), (bytes.size ushr 8).toByte(), bytes.size.toByte())
        return byteArrayOf(type.toByte()) + size + bytes
    }
    fun sequence(vararg values: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        for (value in values) { requireBrowser(output.size() + value.size <= 16 * 1024); output.write(value) }
        return tag(0x30, output.toByteArray())
    }
    fun integer(value: BigInteger): ByteArray = tag(2, value.toByteArray())
    fun oid(bytes: ByteArray): ByteArray = tag(6, bytes)
    fun time(value: Date): ByteArray {
        val year = SimpleDateFormat("yyyy", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(value).toInt()
        val generalized = year !in 1950..2049
        return tag(if (generalized) 0x18 else 0x17, SimpleDateFormat(if (generalized) "yyyyMMddHHmmss'Z'" else "yyMMddHHmmss'Z'", Locale.ROOT).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(value).toByteArray(Charsets.US_ASCII))
    }
}

private fun requireBrowser(condition: Boolean) { if (!condition) throw TransferException(TransferIssue.IDENTITY_UNAVAILABLE) }
