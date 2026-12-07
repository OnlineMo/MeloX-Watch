package io.github.onlinemo.meloxwatch.data.local

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Public test certificates contain no device identity, private key or address. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [26], manifest = Config.NONE)
class BrowserCertificateExportTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun frozenCaHasItsOwnDomainAndRejectsOtherAuthoritiesOrChangedBytesBeforeOutput() = runBlocking {
        withTimeout(10_000L) {
            val cache = temporary.newFolder("cache")
            val context = object : ContextWrapper(RuntimeEnvironment.getApplication() as Context) {
                override fun getApplicationContext(): Context = this
                override fun getCacheDir(): File = cache
            }
            val documents = LocalArtifactDocuments(context, LocalProviderIo())
            val bytes = fixture("browser-authority-fixture.cer")
            val expected = bytes.copyOf()
            val frozen = documents.prepareBrowserCertificate(bytes)
            try {
                bytes.fill(0)
                assertEquals(LocalArtifactKind.BROWSER_CERTIFICATE, frozen.source.kind)
                assertEquals(expected.size.toLong(), frozen.source.expectedBytes)
                assertTrue(frozen.source.file.readBytes().contentEquals(expected))
                assertEquals(MessageDigest.getInstance("SHA-256").digest(expected).joinToString("") {
                    "%02x".format(it.toInt() and 0xff)
                }, frozen.source.sha256)
                assertEquals(0, LocalArtifactKind.BACKUP.ordinal)
                assertEquals(1, LocalArtifactKind.DIAGNOSTIC.ordinal)
                assertEquals(2, LocalArtifactKind.BROWSER_CERTIFICATE.ordinal)
                expect(LocalArtifactIssue.BUSY) { documents.prepareBrowserCertificate(expected) }
            } finally { documents.discardBrowserCertificate(frozen) }
            assertFalse(frozen.source.file.exists())
            expect(LocalArtifactIssue.INTEGRITY_MISMATCH) { documents.prepareBrowserCertificate(fixture("other-authority-fixture.cer")) }
            expect(LocalArtifactIssue.INTEGRITY_MISMATCH) { documents.prepareBrowserCertificate(expected + byteArrayOf(0)) }
            val changed = expected.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
            expect(LocalArtifactIssue.INTEGRITY_MISMATCH) { documents.prepareBrowserCertificate(changed) }
            expect(LocalArtifactIssue.TOO_LARGE) { documents.prepareBrowserCertificate(ByteArray(BrowserCertificateFormat.MAXIMUM_BYTES + 1)) }
            assertTrue(File(cache, "browser-certificate-exports").listFiles().orEmpty().isEmpty())
        }
    }

    private suspend fun expect(issue: LocalArtifactIssue, action: suspend () -> Unit) {
        try { action(); fail("Expected a certificate-domain rejection") }
        catch (error: LocalArtifactException) { assertEquals(issue, error.issue) }
    }

    private fun fixture(name: String): ByteArray = checkNotNull(javaClass.classLoader?.getResourceAsStream(name)).use { it.readBytes() }
}
