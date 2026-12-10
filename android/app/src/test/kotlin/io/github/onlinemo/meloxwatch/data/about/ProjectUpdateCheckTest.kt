package io.github.onlinemo.meloxwatch.data.about

import io.github.onlinemo.meloxwatch.data.network.JsonArray
import io.github.onlinemo.meloxwatch.data.network.JsonBounds
import io.github.onlinemo.meloxwatch.data.network.StrictJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 相同开发版本可承载不同 APK；无实际摘要时不得用版本号推定已是同一构建。 */
class ProjectUpdateCheckTest {
    @Test(timeout = 5_000L)
    fun equalVersionAndActualApkBytesAreCurrentWhileDifferentBytesAreOnlyDifferentBuilds() {
        val release = preview()
        assertEquals(ProjectUpdateComparison.CURRENT, comparePreviewBuild(release, release.version, HASH))
        val changed = release.copy(sourceSha = "3".repeat(40), watchApkSha256 = "b".repeat(64),
            preview = checkNotNull(release.preview).copy(buildSha = "3".repeat(40), runId = 8))
        val result = ProjectUpdateCheck(changed, comparePreviewBuild(changed, release.version, HASH))
        assertEquals(ProjectUpdateComparison.DIFFERENT_PREVIEW, result.comparison)
        assertTrue(result.hasUpdate)
        assertFalse(result.comparison == ProjectUpdateComparison.AVAILABLE)
    }

    @Test(timeout = 5_000L)
    fun missingOrMalformedInstalledDigestNeverDeclaresThePreviewCurrent() {
        val release = preview()
        for (unknown in listOf(null, "", "A".repeat(64), "a".repeat(63))) {
            val result = ProjectUpdateCheck(release, comparePreviewBuild(release, release.version, unknown))
            assertEquals(ProjectUpdateComparison.UNKNOWN_PREVIEW, result.comparison)
            assertFalse(result.hasUpdate)
        }
    }

    @Test(timeout = 5_000L)
    fun actualVersionAndCodeGrowthIsIndependentOfTheFrozenPreviewTag() {
        val release = preview().copy(version = AppVersion("0.0.2", 2), watchApkSha256 = "b".repeat(64))
        assertEquals("0.0.1", release.preview?.previewVersion)
        assertEquals(ProjectUpdateComparison.AVAILABLE, comparePreviewBuild(release, AppVersion("0.0.1", 1), HASH))
        rejected(ProjectUpdateIssue.INVALID_RELEASE) { comparePreviewBuild(release, AppVersion("0.0.1", 1), release.watchApkSha256) }
    }

    @Test(timeout = 5_000L)
    fun aPreviewCannotDowngradeOrChangeOnlyOneVersionCoordinate() {
        val release = preview()
        rejected(ProjectUpdateIssue.DOWNGRADE) { comparePreviewBuild(release, AppVersion("0.0.2", 2), HASH) }
        rejected(ProjectUpdateIssue.INVALID_RELEASE) { comparePreviewBuild(release.copy(version = AppVersion("0.0.1", 2)), release.version, HASH) }
        rejected(ProjectUpdateIssue.INVALID_RELEASE) { comparePreviewBuild(release.copy(version = AppVersion("0.0.2", 1)), release.version, HASH) }
    }

    @Test(timeout = 5_000L)
    fun knownPreviewEntriesDoNotBecomeFormalRecordsOrPoisonAValidFormalCatalog() {
        val formal = StrictJson.decode(fixture("catalog.json"), JsonBounds(ProjectReleaseReader.RESPONSE_BYTES)) as JsonArray
        val preview = StrictJson.decode(fixture("preview-catalog.json"), JsonBounds(ProjectReleaseReader.RESPONSE_BYTES)) as JsonArray
        val mixed = StrictJson.encode(JsonArray(formal.values + preview.values), ProjectReleaseReader.RESPONSE_BYTES)
        val entry = ProjectReleaseReader.catalog(mixed, excludeFirstPreview = true)
        assertEquals("0.1.0", entry.versionName)
        val published = ProjectReleaseReader.published(entry, fixture("candidate.json"), fixture("publication.json"), AppVersion("0.0.1", 1))
        assertEquals(AppVersion("0.1.0", 7), published.version)
        assertEquals("b".repeat(64), published.phoneApkSha256)
        rejected(ProjectUpdateIssue.INVALID_RELEASE) { ProjectReleaseReader.catalog(fixture("preview-catalog.json")) }
        rejected(ProjectUpdateIssue.NO_RELEASE) { ProjectReleaseReader.catalog(fixture("preview-catalog.json"), excludeFirstPreview = true) }
    }

    private fun preview(): ProjectReleaseSummary = checkNotNull(ProjectPreviewReleaseReader.catalog(fixture("preview-catalog.json")))
    private fun fixture(name: String): ByteArray = checkNotNull(javaClass.getResourceAsStream("/fixtures/about/$name")).use { it.readBytes() }
    private fun rejected(issue: ProjectUpdateIssue, action: () -> Any?) {
        try {
            action()
            throw AssertionError("Invalid version coordinates were accepted")
        } catch (failure: ProjectUpdateException) {
            assertEquals(issue, failure.issue)
        }
    }
    companion object { private val HASH = "a".repeat(64) }
}
