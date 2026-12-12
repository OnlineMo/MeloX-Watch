package io.github.onlinemo.meloxwatch.data.about

data class AppVersion(val name: String, val code: Long) {
    init {
        require(code in 0..2_100_000_000L)
        require(ProjectVersion.parse(name) != null)
    }
}

internal data class ProjectVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<ProjectVersion> {
    override fun compareTo(other: ProjectVersion): Int =
        compareValuesBy(this, other, ProjectVersion::major, ProjectVersion::minor, ProjectVersion::patch)

    companion object {
        private val pattern = Regex("(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)")

        fun parse(value: String): ProjectVersion? {
            if (value.length > 32) return null
            val matched = pattern.matchEntire(value) ?: return null
            val parts = matched.groupValues.drop(1).map { it.toIntOrNull() ?: return null }
            return ProjectVersion(parts[0], parts[1], parts[2])
        }
    }
}

enum class ProjectUpdateIssue {
    UNAVAILABLE,
    TIMEOUT,
    BUSY,
    NO_RELEASE,
    INVALID_RELEASE,
    UNTRUSTED_SOURCE,
    CERTIFICATE_MISMATCH,
    DOWNGRADE,
    TOO_LARGE,
}

/** 仅保存已核验的公开发布摘要；账号、设备及曲库不会进入更新请求。 */
data class ProjectReleaseSummary(
    val version: AppVersion,
    val releasePage: String,
    val notes: String,
    val prerelease: Boolean,
    val sourceSha: String,
    val snapshotSha: String?,
    val watchApkSha256: String,
    val phoneApkSha256: String?,
    val preview: ProjectPreviewIdentity? = null,
)

data class ProjectPreviewIdentity(
    val previewVersion: String,
    val tagSourceSha: String,
    val buildSha: String,
    val runId: Long,
    val runAttempt: Long,
    val artifactId: Long,
    val certificateSha256: String,
)

enum class ProjectUpdateComparison { AVAILABLE, CURRENT, DIFFERENT_PREVIEW, UNKNOWN_PREVIEW }

internal data class ProjectUpdateCheck(val release: ProjectReleaseSummary, val comparison: ProjectUpdateComparison) {
    val hasUpdate: Boolean get() = comparison == ProjectUpdateComparison.AVAILABLE ||
        comparison == ProjectUpdateComparison.DIFFERENT_PREVIEW
}

/** SHA 不提供时间顺序；同版预览只比较实际 APK 字节，不把差异称为更新版本。 */
internal fun comparePreviewBuild(
    release: ProjectReleaseSummary,
    current: AppVersion,
    installedApkSha256: String?,
): ProjectUpdateComparison {
    require(release.preview != null)
    val next = checkNotNull(ProjectVersion.parse(release.version.name))
    val previous = checkNotNull(ProjectVersion.parse(current.name))
    if (next < previous || release.version.code < current.code) throw ProjectUpdateException(ProjectUpdateIssue.DOWNGRADE)
    if ((next == previous) != (release.version.code == current.code)) {
        throw ProjectUpdateException(ProjectUpdateIssue.INVALID_RELEASE)
    }
    val knownHash = installedApkSha256?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }
    if (release.version != current) {
        if (knownHash == release.watchApkSha256) throw ProjectUpdateException(ProjectUpdateIssue.INVALID_RELEASE)
        return ProjectUpdateComparison.AVAILABLE
    }
    return when (knownHash) {
        null -> ProjectUpdateComparison.UNKNOWN_PREVIEW
        release.watchApkSha256 -> ProjectUpdateComparison.CURRENT
        else -> ProjectUpdateComparison.DIFFERENT_PREVIEW
    }
}

sealed interface ProjectUpdateState {
    data object Idle : ProjectUpdateState
    data object Checking : ProjectUpdateState
    data object Cancelled : ProjectUpdateState
    data class Checked(
        val release: ProjectReleaseSummary,
        val hasUpdate: Boolean,
        val checkedAtEpochMs: Long,
        val comparison: ProjectUpdateComparison = if (hasUpdate) ProjectUpdateComparison.AVAILABLE else ProjectUpdateComparison.CURRENT,
    ) : ProjectUpdateState
    data class Failed(val issue: ProjectUpdateIssue, val checkedAtEpochMs: Long) : ProjectUpdateState
}

internal class ProjectUpdateException(val issue: ProjectUpdateIssue) : Exception(issue.name)

object ProjectChannels {
    const val REPOSITORY = "OnlineMo/MeloX-Watch"
    const val SOURCE_PAGE = "https://github.com/OnlineMo/MeloX-Watch"
    const val RELEASES_PAGE = "$SOURCE_PAGE/releases"
    const val WATCH_PACKAGE = "io.github.onlinemo.meloxwatch"
    const val PHONE_PACKAGE = "io.github.onlinemo.meloxwatch.companion"
    const val RELEASE_CERTIFICATE_SHA256 = "71efe629047abc6a3149a22ddb305d0dce0d2d1012b9e8a054921a121981d188"
    const val WATCH_PREVIEW_PACKAGE = "io.github.onlinemo.meloxwatch.dev"
    const val FIRST_PREVIEW_VERSION = "0.0.1"
    const val FIRST_PREVIEW_TAG = "preview-0.0.1"
    const val FIRST_PREVIEW_PAGE = "$RELEASES_PAGE/tag/$FIRST_PREVIEW_TAG"
    const val FIRST_PREVIEW_SOURCE_SHA = "6d82c51e3e537e4d5626104bc0bf8c68c1b2d271"
    const val FIRST_PREVIEW_ASSET_NAME = "MeloX-Watch-preview.apk"
    const val PREVIEW_CERTIFICATE_SHA256 = "ebc8227eb1ed5f7a1cda29d28bbd44a6b03d11aa46b9af9e607ef200166597ef"

    /** The fixed first preview has its own tag; other release pages require a canonical version. */
    internal fun acceptsPage(url: String): Boolean {
        if (url == SOURCE_PAGE || url == RELEASES_PAGE || url == FIRST_PREVIEW_PAGE) return true
        val prefix = "$RELEASES_PAGE/tag/v"
        return url.startsWith(prefix) && ProjectVersion.parse(url.substring(prefix.length)) != null
    }
}
