package io.github.onlinemo.meloxwatch.data.about

import io.github.onlinemo.meloxwatch.data.network.BoundedHttpGetClient
import io.github.onlinemo.meloxwatch.data.network.JsonArray
import io.github.onlinemo.meloxwatch.data.network.JsonBounds
import io.github.onlinemo.meloxwatch.data.network.StrictJson
import java.io.IOException
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.OkHttp
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 全部响应由 interceptor 提供；真实项目 URL 只核对请求身份，不发生外网连接。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE)
class ProjectUpdateSourceTest {
    @Before fun initializeControlledUrlParsing() { OkHttp.initialize(RuntimeEnvironment.getApplication()) }

    @Test(timeout = 5_000L)
    fun constructionMakesNoRequestAndExplicitPreviewChecksOnlyReadTheCatalog() = runBlocking {
        val requests = Collections.synchronizedList(mutableListOf<Request>())
        val http = client { chain -> requests.add(chain.request()); response(chain, fixture("preview-catalog.json")) }
        val hashes = AtomicInteger()
        val source = ProjectUpdateSource(http, previewChannel = true, installedApkSha256 = {
            it(); hashes.incrementAndGet(); HASH
        })
        try {
            assertTrue(requests.isEmpty())
            assertEquals(0, hashes.get())
            val checked = source.check(CURRENT)
            assertEquals(ProjectUpdateComparison.CURRENT, checked.comparison)
            val page = checked.release.releasePage
            assertEquals(ProjectChannels.FIRST_PREVIEW_PAGE, page)
            assertTrue(ProjectChannels.acceptsPage(page))
            assertFalse(ProjectChannels.acceptsPage(page.replace("https://", "http://")))
            assertFalse(ProjectChannels.acceptsPage(page.replace(ProjectChannels.REPOSITORY, "Other/MeloX-Watch")))
            assertFalse(ProjectChannels.acceptsPage("${ProjectChannels.RELEASES_PAGE}/tag/preview-0.0.2"))
            assertFalse(ProjectChannels.acceptsPage("$page?download=1"))
            assertFalse(ProjectChannels.acceptsPage("$page#download"))
            assertEquals(1, hashes.get())
            assertEquals(listOf(CATALOG), requests.map { it.url.toString() })
            val request = requests.single()
            assertEquals("GET", request.method)
            assertEquals("application/json", request.header("Accept"))
            assertNull(request.header("Authorization"))
            assertNull(request.header("Cookie"))
            assertFalse(http.hasPhysicalRequest())
        } finally { http.close() }
    }

    @Test(timeout = 5_000L)
    fun aDifferentSameVersionPreviewDoesNotFetchAnApkOrClaimVersionGrowth() = runBlocking {
        val requests = AtomicInteger()
        val http = client { chain -> requests.incrementAndGet(); response(chain, fixture("preview-catalog.json")) }
        try {
            val checked = ProjectUpdateSource(http, previewChannel = true, installedApkSha256 = { "b".repeat(64) }).check(CURRENT)
            assertEquals(ProjectUpdateComparison.DIFFERENT_PREVIEW, checked.comparison)
            assertEquals(CURRENT, checked.release.version)
            assertTrue(checked.hasUpdate)
            assertEquals(1, requests.get())
        } finally { http.close() }
    }

    @Test(timeout = 5_000L)
    fun anUnreadableInstalledApkKeepsTheVerifiedPreviewComparisonUnknown() = runBlocking {
        val requests = AtomicInteger()
        val http = client { chain -> requests.incrementAndGet(); response(chain, fixture("preview-catalog.json")) }
        try {
            val checked = ProjectUpdateSource(http, previewChannel = true, installedApkSha256 = {
                throw IOException("Controlled unavailable installation")
            }).check(CURRENT)
            assertEquals(ProjectUpdateComparison.UNKNOWN_PREVIEW, checked.comparison)
            assertFalse(checked.hasUpdate)
            assertEquals(HASH, checked.release.watchApkSha256)
            assertEquals(1, requests.get())
        } finally { http.close() }
    }

    @Test(timeout = 5_000L)
    fun aPresentMalformedPreviewCannotFallbackToFormalAssetsOrReadTheInstallation() = runBlocking {
        val preview = fixture("preview-catalog.json").toString(Charsets.UTF_8)
            .replace("\"name\": \"MeloX-Watch-preview.apk\"", "\"name\": \"legacy-preview.apk\"")
        val catalog = mixedCatalog(preview.toByteArray(), fixture("catalog.json"))
        val requests = AtomicInteger()
        val hashes = AtomicInteger()
        val http = client { chain -> requests.incrementAndGet(); response(chain, catalog) }
        try {
            rejected(ProjectUpdateIssue.INVALID_RELEASE) {
                ProjectUpdateSource(http, previewChannel = true, installedApkSha256 = { hashes.incrementAndGet(); HASH }).check(CURRENT)
            }
            assertEquals(1, requests.get())
            assertEquals(0, hashes.get())
        } finally { http.close() }
    }

    @Test(timeout = 5_000L)
    fun formalChecksKeepBothManifestValidationsAndNeverReadThePreviewInstallationHash() = runBlocking {
        val catalog = mixedCatalog(fixture("catalog.json"), fixture("preview-catalog.json"))
        val requests = Collections.synchronizedList(mutableListOf<String>())
        val hashes = AtomicInteger()
        val http = client { chain ->
            val url = chain.request().url.toString()
            requests.add(url)
            response(chain, when (url) {
                CATALOG -> catalog
                CANDIDATE -> fixture("candidate.json")
                PUBLICATION -> fixture("publication.json")
                else -> throw IOException("Unexpected controlled update request")
            })
        }
        try {
            val checked = ProjectUpdateSource(http, installedApkSha256 = { hashes.incrementAndGet(); HASH }).check(CURRENT)
            assertEquals(ProjectUpdateComparison.AVAILABLE, checked.comparison)
            assertEquals(AppVersion("0.1.0", 7), checked.release.version)
            assertTrue(ProjectChannels.acceptsPage(checked.release.releasePage))
            assertEquals("b".repeat(64), checked.release.phoneApkSha256)
            assertNull(checked.release.preview)
            assertEquals(listOf(CATALOG, CANDIDATE, PUBLICATION), requests)
            assertEquals(0, hashes.get())
        } finally { http.close() }
    }

    @Test(timeout = 5_000L)
    fun aMissingPreviewCanStillUseTheFullyValidatedFormalChannel() = runBlocking {
        val requests = Collections.synchronizedList(mutableListOf<String>())
        val hashes = AtomicInteger()
        val http = client { chain ->
            val url = chain.request().url.toString()
            requests.add(url)
            response(chain, when (url) {
                CATALOG -> fixture("catalog.json")
                CANDIDATE -> fixture("candidate.json")
                PUBLICATION -> fixture("publication.json")
                else -> throw IOException("Unexpected controlled fallback request")
            })
        }
        try {
            val checked = ProjectUpdateSource(http, previewChannel = true,
                installedApkSha256 = { hashes.incrementAndGet(); HASH }).check(CURRENT)
            assertEquals(ProjectUpdateComparison.AVAILABLE, checked.comparison)
            assertNull(checked.release.preview)
            assertEquals(listOf(CATALOG, CANDIDATE, PUBLICATION), requests)
            assertEquals(0, hashes.get())
        } finally { http.close() }
    }

    @Test(timeout = 5_000L)
    fun cancellationDuringInstalledHashReadingPropagatesAndReleasesTheCheck() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val released = AtomicBoolean()
        val requests = AtomicInteger()
        val http = client { chain -> requests.incrementAndGet(); response(chain, fixture("preview-catalog.json")) }
        val source = ProjectUpdateSource(http, previewChannel = true, installedApkSha256 = {
            it(); entered.complete(Unit)
            try { awaitCancellation() } finally { released.set(true) }
        })
        val checking = async(Dispatchers.IO) { source.check(CURRENT) }
        try {
            withTimeout(2_000L) { entered.await() }
            checking.cancel(CancellationException("Controlled update cancellation"))
            withTimeout(2_000L) { checking.join() }
            assertTrue(checking.isCancelled)
            assertTrue(released.get())
            assertEquals(1, requests.get())
            assertFalse(http.hasPhysicalRequest())
        } finally { checking.cancel(); checking.join(); http.close() }
    }

    @Test(timeout = 5_000L)
    fun aCatalogRedirectIsUntrustedAndNeverStartsHashOrAssetWork() = runBlocking {
        val requests = AtomicInteger()
        val hashes = AtomicInteger()
        val http = client { chain ->
            requests.incrementAndGet()
            response(chain, byteArrayOf(), 302).newBuilder().header("Location", "https://untrusted.invalid/catalog").build()
        }
        try {
            rejected(ProjectUpdateIssue.UNTRUSTED_SOURCE) {
                ProjectUpdateSource(http, previewChannel = true, installedApkSha256 = { hashes.incrementAndGet(); HASH }).check(CURRENT)
            }
            assertEquals(1, requests.get())
            assertEquals(0, hashes.get())
        } finally { http.close() }
    }

    private fun client(interceptor: Interceptor) = BoundedHttpGetClient(RuntimeEnvironment.getApplication(),
        OkHttpClient.Builder().addInterceptor(interceptor).build())
    private fun response(chain: Interceptor.Chain, bytes: ByteArray, code: Int = 200) = Response.Builder()
        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("Controlled update response")
        .header("Content-Type", "application/json").body(bytes.toResponseBody()).build()
    private fun fixture(name: String): ByteArray = checkNotNull(javaClass.getResourceAsStream("/fixtures/about/$name")).use { it.readBytes() }
    private fun mixedCatalog(vararg catalogs: ByteArray): ByteArray = StrictJson.encode(JsonArray(catalogs.flatMap {
        (StrictJson.decode(it, JsonBounds(ProjectReleaseReader.RESPONSE_BYTES)) as JsonArray).values
    }), ProjectReleaseReader.RESPONSE_BYTES)
    private suspend fun rejected(issue: ProjectUpdateIssue, action: suspend () -> Any?) {
        try {
            action()
            throw AssertionError("Invalid update source was accepted")
        } catch (failure: ProjectUpdateException) { assertEquals(issue, failure.issue) }
    }

    companion object {
        private val CURRENT = AppVersion("0.0.1", 1)
        private val HASH = "a".repeat(64)
        private const val CATALOG = "https://api.github.com/repos/OnlineMo/MeloX-Watch/releases?per_page=5"
        private const val CANDIDATE = "https://github.com/OnlineMo/MeloX-Watch/releases/download/v0.1.0/candidate-manifest.json"
        private const val PUBLICATION = "https://github.com/OnlineMo/MeloX-Watch/releases/download/v0.1.0/publication-record.json"
    }
}
