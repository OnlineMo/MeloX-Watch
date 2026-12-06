package io.github.onlinemo.meloxwatch.data.local

import java.io.ByteArrayInputStream
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Date
import javax.security.auth.x500.X500Principal

/** Only the separate public browser CA is exportable; SANs and arbitrary extensions fail closed. */
internal object BrowserCertificateFormat {
    const val MAXIMUM_BYTES = 16 * 1024
    private val name = X500Principal("CN=MeloX Local Browser Authority")
    private val extensions = setOf("2.5.29.19", "2.5.29.15")

    fun verify(bytes: ByteArray, now: Date = Date()): X509Certificate {
        if (bytes.size !in 1..MAXIMUM_BYTES) throw LocalArtifactException(LocalArtifactIssue.TOO_LARGE)
        try {
            val certificate = ByteArrayInputStream(bytes).use { input ->
                (CertificateFactory.getInstance("X.509").generateCertificate(input) as X509Certificate).also {
                    require(input.available() == 0 && it.encoded.contentEquals(bytes))
                }
            }
            val public = certificate.publicKey as? RSAPublicKey ?: throw IllegalArgumentException()
            val usage = certificate.keyUsage
            require(public.modulus.bitLength() == 2048 && public.publicExponent == java.math.BigInteger.valueOf(65537L) &&
                certificate.subjectX500Principal == name && certificate.issuerX500Principal == name &&
                certificate.basicConstraints == 0 && certificate.sigAlgOID == "1.2.840.113549.1.1.11" &&
                certificate.criticalExtensionOIDs == extensions && certificate.nonCriticalExtensionOIDs.orEmpty().isEmpty() &&
                !certificate.hasUnsupportedCriticalExtension() && certificate.subjectAlternativeNames == null &&
                certificate.extendedKeyUsage == null && usage != null && usage.size > 5 && usage[5] &&
                usage.indices.all { it == 5 || !usage[it] })
            certificate.checkValidity(now)
            certificate.verify(public)
            return certificate
        } catch (failure: LocalArtifactException) { throw failure }
          catch (_: Exception) { throw LocalArtifactException(LocalArtifactIssue.INTEGRITY_MISMATCH) }
    }
}
