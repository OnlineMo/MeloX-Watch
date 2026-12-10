package io.github.onlinemo.meloxwatch.data.about

import io.github.onlinemo.meloxwatch.data.network.JsonArray
import io.github.onlinemo.meloxwatch.data.network.JsonBoolean
import io.github.onlinemo.meloxwatch.data.network.JsonBounds
import io.github.onlinemo.meloxwatch.data.network.JsonNumber
import io.github.onlinemo.meloxwatch.data.network.JsonObject
import io.github.onlinemo.meloxwatch.data.network.JsonText
import io.github.onlinemo.meloxwatch.data.network.JsonValue
import io.github.onlinemo.meloxwatch.data.network.StrictJson
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 首预览正文使用合成公开记录；回归不需要手机或 JSON 附件，也不证明实际 APK 签名。 */
class ProjectPreviewReleaseReaderTest {
    @Test(timeout = 5_000L)
    fun fixedWatchAndBodyManifestAreAcceptedWithoutPhoneOrJsonAssets() {
        val next = checkNotNull(ProjectPreviewReleaseReader.catalog(fixture()))
        assertEquals(AppVersion("0.0.1", 1), next.version)
        assertEquals(SOURCE, next.sourceSha)
        assertEquals(HASH, next.watchApkSha256)
        assertNull(next.snapshotSha)
        assertNull(next.phoneApkSha256)
        assertEquals("合成首预览；设备与正式发布验收保持独立。", next.notes)
        assertEquals(ProjectPreviewIdentity("0.0.1", TAG_SOURCE, SOURCE, 7, 1, 9, DEBUG_CERTIFICATE), next.preview)
        assertTrue(next.prerelease)
        assertFalse(next.notes.contains("TEST-PREVIEW-01-LATEST"))
    }

    @Test(timeout = 5_000L)
    fun repositoryMayBeAbsentButAnExplicitValueMustMatchTheProject() {
        val original = release()
        val data = manifest(original)
        assertNull(data["repository"])
        val absent = checkNotNull(read(original))
        assertEquals(absent, read(withManifest(original, changed(data, "repository", JsonText(ProjectChannels.REPOSITORY)))))
        rejected { read(withManifest(original, changed(data, "repository", JsonText("example.invalid/project")))) }
    }

    @Test(timeout = 5_000L)
    fun actualApkVersionIsIndependentOfTheFrozenPreviewVersion() {
        val original = release()
        val data = manifest(original)
        val watch = data["watch"] as JsonObject
        val identity = watch["identity"] as JsonObject
        val newer = changed(changed(identity, "version_name", JsonText("0.0.2")), "version_code", JsonText("2"))
        val next = checkNotNull(read(withManifest(original, changed(data, "watch", changed(watch, "identity", newer)))))
        assertEquals(AppVersion("0.0.2", 2), next.version)
        assertEquals("0.0.1", next.preview?.previewVersion)
    }

    @Test(timeout = 5_000L)
    fun absenceReturnsNullButMalformedOrDuplicateFirstPreviewNeverFallsBack() {
        assertNull(ProjectPreviewReleaseReader.catalog("[]".toByteArray()))
        val formal = changed(release(), "tag_name", JsonText("v0.1.0"))
        assertNull(read(formal))
        val bad = changed(release(), "assets", JsonArray(emptyList()))
        rejected { ProjectPreviewReleaseReader.catalog(encode(JsonArray(listOf(formal, bad)))) }
        rejected { ProjectPreviewReleaseReader.catalog(encode(JsonArray(listOf(release(), release())))) }
    }

    @Test(timeout = 5_000L)
    fun missingDuplicatedOrLegacyOnlyWatchAssetsAreRejected() {
        val original = release()
        val assets = (original["assets"] as JsonArray).values
        rejected { read(changed(original, "assets", JsonArray(emptyList()))) }
        rejected { read(changed(original, "assets", JsonArray(assets + assets.single()))) }
        val legacy = changed(assets.single() as JsonObject, "name", JsonText("watch-preview-s${SOURCE}-r7-a1-h${HASH}.apk"))
        rejected { read(changed(original, "assets", JsonArray(listOf(legacy)))) }
        val unrelated = JsonObject(mapOf("name" to JsonText("unrelated-notes.txt"), "size" to JsonText("ignored")))
        assertEquals(HASH, read(changed(original, "assets", JsonArray(assets + unrelated)))?.watchApkSha256)
    }

    @Test(timeout = 5_000L)
    fun fixedMetadataMustMatchTheWatchHashSizeStateAndExactProjectUrl() {
        val original = release()
        val fixed = ((original["assets"] as JsonArray).values.single() as JsonObject)
        for ((field, value) in listOf(
            "digest" to JsonText("sha256:" + "b".repeat(64)),
            "size" to JsonNumber("31002838"),
            "state" to JsonText("starter"),
            "browser_download_url" to JsonText("https://untrusted.invalid/MeloX-Watch-preview.apk"),
        )) {
            rejected { read(changed(original, "assets", JsonArray(listOf(changed(fixed, field, value))))) }
        }
    }

    @Test(timeout = 5_000L)
    fun bodySourceBuildAndProducingTupleMustMatchTheLatestMarker() {
        val original = release()
        val data = manifest(original)
        for ((field, value) in listOf(
            "source_sha" to JsonText("2".repeat(40)),
            "build_sha" to JsonText("2".repeat(40)),
            "run_id" to JsonNumber("8"),
            "run_attempt" to JsonNumber("2"),
            "artifact_id" to JsonNumber("0"),
            "run_id" to JsonNumber("7.0"),
        )) {
            rejected { read(withManifest(original, changed(data, field, value))) }
        }
        val watch = data["watch"] as JsonObject
        rejected { read(withManifest(original, changed(data, "watch", changed(watch, "sha256", JsonText("b".repeat(64)))))) }
        for ((before, after) in listOf(
            "source=$SOURCE" to "source=" + "2".repeat(40),
            "run=7" to "run=8",
            "attempt=1" to "attempt=2",
            "sha256=$HASH" to "sha256=" + "b".repeat(64),
        )) {
            rejected { read(changed(original, "body", JsonText(body(original).replace(before, after)))) }
        }
    }

    @Test(timeout = 5_000L)
    fun previewScopeAndCertificateCannotBorrowFormalReleaseIdentity() {
        val original = release()
        val data = manifest(original)
        for ((field, value) in listOf(
            "schema_version" to JsonNumber("2"),
            "kind" to JsonText("release-candidate"),
            "tag_source_sha" to JsonText("2".repeat(40)),
            "preview_version" to JsonText("0.0.2"),
            "publication_scope" to JsonArray(listOf(JsonText("watch"), JsonText("phone"))),
            "native_companion_asset" to JsonText("INCLUDED"),
            "formal_candidate_approval" to JsonText("GRANTED"),
            "device_acceptance" to JsonText("PASSED"),
            "full_128_256_acceptance" to JsonText("PASSED"),
        )) {
            rejected { read(withManifest(original, changed(data, field, value))) }
        }
        val watch = data["watch"] as JsonObject
        rejected(ProjectUpdateIssue.CERTIFICATE_MISMATCH) {
            read(withManifest(original, changed(data, "watch", changed(watch, "certificate_sha256",
                JsonText(ProjectChannels.RELEASE_CERTIFICATE_SHA256)))))
        }
        val identity = watch["identity"] as JsonObject
        for ((field, value) in listOf(
            "package" to JsonText(ProjectChannels.WATCH_PACKAGE),
            "debuggable" to JsonBoolean(false),
            "profileable" to JsonBoolean(true),
        )) {
            rejected {
                read(withManifest(original, changed(data, "watch", changed(watch, "identity", changed(identity, field, value)))))
            }
        }
    }

    @Test(timeout = 5_000L)
    fun duplicateEmbeddedJsonNamesAndAmbiguousOrMissingBodyRecordsAreRejected() {
        val original = release()
        val text = body(original)
        rejected { read(changed(original, "body", JsonText(text.replace("\"schema_version\": 1,", "\"schema_version\": 1, \"schema_version\": 1,")))) }
        val details = text.substring(text.indexOf(DETAILS_OPEN), text.indexOf("</details>") + "</details>".length)
        val marker = "<!-- TEST-PREVIEW-01-LATEST source=$SOURCE run=7 attempt=1 sha256=$HASH -->"
        for (bad in listOf(text + details, text + marker, text.replace("```json\n", "```text\n"))) {
            rejected { read(changed(original, "body", JsonText(bad))) }
        }
    }

    @Test(timeout = 5_000L)
    fun responseBodyAndInventoryBoundsArePreserved() {
        rejected { ProjectPreviewReleaseReader.catalog(ByteArray(ProjectReleaseReader.RESPONSE_BYTES + 1) { 32 }) }
        rejected { read(changed(release(), "body", JsonText("x".repeat(16_385)))) }
        val fixed = ((release()["assets"] as JsonArray).values.single())
        val assets = (1..32).map { JsonObject(mapOf("name" to JsonText("unrelated-$it.txt"))) } + fixed
        rejected { read(changed(release(), "assets", JsonArray(assets))) }
    }

    @Test(timeout = 5_000L)
    fun cancellationIsPreserved() {
        val cancelled = CancellationException("Fixture cancellation")
        try {
            ProjectPreviewReleaseReader.catalog(fixture()) { throw cancelled }
            throw AssertionError("Cancellation was swallowed")
        } catch (failure: CancellationException) {
            assertSame(cancelled, failure)
        }
    }

    private fun read(value: JsonObject): ProjectReleaseSummary? = ProjectPreviewReleaseReader.catalog(encode(JsonArray(listOf(value))))
    private fun release(): JsonObject = ((decode(fixture()) as JsonArray).values.single() as JsonObject)
    private fun body(release: JsonObject): String = (release["body"] as JsonText).value
    private fun manifest(release: JsonObject): JsonObject = decode(body(release).substringAfter("```json\n")
        .substringBefore("\n```").toByteArray()) as JsonObject
    private fun withManifest(release: JsonObject, value: JsonObject): JsonObject {
        val original = body(release)
        val start = original.indexOf("```json\n") + "```json\n".length
        val end = original.indexOf("\n```", start)
        return changed(release, "body", JsonText(original.replaceRange(start, end, encode(value).toString(Charsets.UTF_8))))
    }
    private fun fixture(): ByteArray = checkNotNull(javaClass.getResourceAsStream("/fixtures/about/preview-catalog.json")).use { it.readBytes() }
    private fun decode(bytes: ByteArray): JsonValue = StrictJson.decode(bytes, JsonBounds(ProjectReleaseReader.RESPONSE_BYTES))
    private fun encode(value: JsonValue): ByteArray = StrictJson.encode(value, ProjectReleaseReader.RESPONSE_BYTES)
    private fun changed(value: JsonObject, key: String, field: JsonValue): JsonObject = JsonObject(value.fields + (key to field))
    private fun rejected(issue: ProjectUpdateIssue = ProjectUpdateIssue.INVALID_RELEASE, action: () -> Any?) {
        try {
            action()
            throw AssertionError("Invalid preview was accepted")
        } catch (failure: ProjectUpdateException) {
            assertEquals(issue, failure.issue)
        }
    }

    companion object {
        private val SOURCE = "1".repeat(40)
        private val HASH = "a".repeat(64)
        private const val TAG_SOURCE = "6d82c51e3e537e4d5626104bc0bf8c68c1b2d271"
        private const val DEBUG_CERTIFICATE = "ebc8227eb1ed5f7a1cda29d28bbd44a6b03d11aa46b9af9e607ef200166597ef"
        private const val DETAILS_OPEN = "<details><summary>完整来源与核验信息</summary>"
    }
}
