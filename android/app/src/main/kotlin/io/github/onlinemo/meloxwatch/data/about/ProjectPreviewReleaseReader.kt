package io.github.onlinemo.meloxwatch.data.about

import io.github.onlinemo.meloxwatch.data.network.JsonArray
import io.github.onlinemo.meloxwatch.data.network.JsonBoolean
import io.github.onlinemo.meloxwatch.data.network.JsonBounds
import io.github.onlinemo.meloxwatch.data.network.JsonNumber
import io.github.onlinemo.meloxwatch.data.network.JsonObject
import io.github.onlinemo.meloxwatch.data.network.JsonText
import io.github.onlinemo.meloxwatch.data.network.JsonValue
import io.github.onlinemo.meloxwatch.data.network.NetworkException
import io.github.onlinemo.meloxwatch.data.network.StrictJson

/** 首预览正文与固定手表资产独立绑定，不借正式候选格式接受 Debug 或缺失手机包。 */
internal object ProjectPreviewReleaseReader {
    private const val PREVIEW_VERSION = ProjectChannels.FIRST_PREVIEW_VERSION
    private const val TAG = ProjectChannels.FIRST_PREVIEW_TAG
    private const val TAG_SOURCE = ProjectChannels.FIRST_PREVIEW_SOURCE_SHA
    private const val APK_NAME = ProjectChannels.FIRST_PREVIEW_ASSET_NAME
    private const val DEBUG_CERTIFICATE = ProjectChannels.PREVIEW_CERTIFICATE_SHA256
    private const val DETAILS_OPEN = "<details><summary>完整来源与核验信息</summary>"
    private const val LATEST_PREFIX = "<!-- TEST-PREVIEW-01-LATEST "
    private const val BODY_CHARS = 16_384
    private val bounds = JsonBounds(ProjectReleaseReader.RESPONSE_BYTES, depth = 16, nodes = 12_000,
        stringChars = BODY_CHARS, members = 2_000)
    private val sha1Pattern = Regex("[0-9a-f]{40}")
    private val sha256Pattern = Regex("[0-9a-f]{64}")
    private val positivePattern = Regex("[1-9][0-9]*")
    private val detailsPattern = Regex(Regex.escape(DETAILS_OPEN) + "\\s*```json\\r?\\n([\\s\\S]*?)\\r?\\n```\\s*</details>")
    private val latestPattern = Regex("<!-- TEST-PREVIEW-01-LATEST source=([0-9a-f]{40}) run=([1-9][0-9]*) " +
        "attempt=([1-9][0-9]*) sha256=([0-9a-f]{64}) -->")

    fun catalog(bytes: ByteArray, checkCancelled: () -> Unit = {}): ProjectReleaseSummary? = checked {
        val releases = (StrictJson.decode(bytes, bounds, checkCancelled) as? JsonArray)?.values ?: invalid()
        require(releases.size <= 5)
        val previews = releases.mapNotNull { raw ->
            checkCancelled()
            val release = objectValue(raw)
            release.takeIf { (it["tag_name"] as? JsonText)?.value == TAG }
        }
        if (previews.isEmpty()) return@checked null
        require(previews.size == 1)
        read(previews.single(), checkCancelled)
    }

    private fun read(release: JsonObject, checkCancelled: () -> Unit): ProjectReleaseSummary {
        require(!boolean(release["draft"]) && boolean(release["prerelease"]))
        val page = text(release["html_url"], 256)
        require(page == "${ProjectChannels.RELEASES_PAGE}/tag/$TAG")
        val body = text(release["body"], BODY_CHARS)
        require(occurrences(body, DETAILS_OPEN, checkCancelled) == 1 &&
            occurrences(body, LATEST_PREFIX, checkCancelled) == 1)
        val details = detailsPattern.findAll(body).toList().singleOrNull() ?: invalid()
        val latest = latestPattern.findAll(body).toList().singleOrNull() ?: invalid()
        require(latest.range.first > details.range.last)
        val manifest = objectValue(StrictJson.decode(details.groupValues[1].toByteArray(Charsets.UTF_8), bounds, checkCancelled))
        require(integer(manifest["schema_version"]) == 1L && text(manifest["kind"]) == "watch-test-preview")
        // 当前 publisher 的公开 manifest 不附 repository；固定 API 和下载 URL 已绑定项目来源。
        manifest["repository"]?.let { require(text(it) == ProjectChannels.REPOSITORY) }
        require(text(manifest["preview_version"]) == PREVIEW_VERSION && text(manifest["tag"]) == TAG &&
            sha1(manifest["tag_source_sha"]) == TAG_SOURCE)
        require(text(manifest["signing_kind"]) == "stable-debug" &&
            text(manifest["native_companion_asset"]) == "EXCLUDED" &&
            text(manifest["formal_candidate_approval"]) == "NOT_GRANTED" &&
            text(manifest["device_acceptance"]) == "PENDING" && text(manifest["full_128_256_acceptance"]) == "PENDING")
        val scope = (manifest["publication_scope"] as? JsonArray)?.values ?: invalid()
        require(scope.size == 1 && text(scope.single()) == "watch")

        val source = sha1(manifest["source_sha"])
        val build = sha1(manifest["build_sha"])
        require(build == source)
        val run = integer(manifest["run_id"])
        val attempt = integer(manifest["run_attempt"])
        val artifact = integer(manifest["artifact_id"])
        val watch = objectValue(manifest["watch"])
        val hash = sha256(watch["sha256"])
        val byteCount = integer(watch["bytes"])
        require(text(watch["asset"], 128) == APK_NAME && latest.groupValues[1] == source &&
            latest.groupValues[2] == run.toString() && latest.groupValues[3] == attempt.toString() &&
            latest.groupValues[4] == hash)
        val certificate = sha256(watch["certificate_sha256"])
        if (certificate != DEBUG_CERTIFICATE) throw ProjectUpdateException(ProjectUpdateIssue.CERTIFICATE_MISMATCH)
        val identity = objectValue(watch["identity"])
        require(text(identity["package"]) == "${ProjectChannels.WATCH_PACKAGE}.dev" &&
            boolean(identity["debuggable"]) && !boolean(identity["profileable"]))
        val code = text(identity["version_code"], 16)
        require(positivePattern.matches(code))
        // 预览 tag 可保持不动；APK 自身版本仍按真实包身份读取。
        val version = AppVersion(text(identity["version_name"], 32), code.toLongOrNull() ?: invalid())

        val assets = (release["assets"] as? JsonArray)?.values ?: invalid()
        require(assets.size <= 32)
        var fixed: JsonObject? = null
        for (raw in assets) {
            checkCancelled()
            val asset = objectValue(raw)
            if ((asset["name"] as? JsonText)?.value != APK_NAME) continue
            require(fixed == null)
            fixed = asset
        }
        val asset = fixed ?: invalid()
        require(text(asset["state"]) == "uploaded" && integer(asset["size"]) == byteCount &&
            text(asset["digest"], 71) == "sha256:$hash" && text(asset["browser_download_url"], 512) ==
            "${ProjectChannels.RELEASES_PAGE}/download/$TAG/$APK_NAME")
        checkCancelled()
        val notes = body.removeRange(latest.range).removeRange(details.range).trim()
        return ProjectReleaseSummary(
            version = version,
            releasePage = page,
            notes = notes,
            prerelease = true,
            sourceSha = source,
            snapshotSha = null,
            watchApkSha256 = hash,
            phoneApkSha256 = null,
            preview = ProjectPreviewIdentity(PREVIEW_VERSION, TAG_SOURCE, build, run, attempt, artifact, certificate),
        )
    }

    private fun occurrences(value: String, token: String, checkCancelled: () -> Unit): Int {
        var start = 0
        var count = 0
        while (true) {
            checkCancelled()
            val found = value.indexOf(token, start)
            if (found < 0) return count
            count++
            start = found + token.length
        }
    }

    private fun objectValue(value: JsonValue?): JsonObject = value as? JsonObject ?: invalid()
    private fun text(value: JsonValue?, maximum: Int = 256): String = (value as? JsonText)?.value
        ?.takeIf { it.length <= maximum } ?: invalid()
    private fun boolean(value: JsonValue?): Boolean = (value as? JsonBoolean)?.value ?: invalid()
    private fun integer(value: JsonValue?): Long = (value as? JsonNumber)?.value
        ?.takeIf(positivePattern::matches)?.toLongOrNull() ?: invalid()
    private fun sha1(value: JsonValue?): String = text(value, 40).takeIf(sha1Pattern::matches) ?: invalid()
    private fun sha256(value: JsonValue?): String = text(value, 64).takeIf(sha256Pattern::matches) ?: invalid()
    private fun invalid(): Nothing = throw ProjectUpdateException(ProjectUpdateIssue.INVALID_RELEASE)

    private inline fun <T> checked(action: () -> T): T = try {
        action()
    } catch (failure: ProjectUpdateException) {
        throw failure
    } catch (_: NetworkException) {
        invalid()
    } catch (_: IllegalArgumentException) {
        invalid()
    } catch (_: OutOfMemoryError) {
        throw ProjectUpdateException(ProjectUpdateIssue.TOO_LARGE)
    }
}
