package io.github.onlinemo.meloxwatch.data.fileoperations

import io.github.onlinemo.meloxwatch.data.library.LocalContentValidation
import io.github.onlinemo.meloxwatch.data.local.LocalSourceAccess
import io.github.onlinemo.meloxwatch.data.local.LocalSourceKind
import io.github.onlinemo.meloxwatch.data.local.ObservedCandidate
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsLimits
import io.github.onlinemo.meloxwatch.data.lyrics.load.LocalLyricsLoadLimits
import io.github.onlinemo.meloxwatch.data.lyrics.load.LocalLyricsSourceResolver
import io.github.onlinemo.meloxwatch.data.lyrics.load.LyricsSiblingScope
import io.github.onlinemo.meloxwatch.data.lyrics.load.LyricsSiblingStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 完整音频证明之后才在其真实授权父目录寻找附属项，查找沿现有 4096+EOF 预算。 */
internal class FileRelatedLyricsResolver(access: LocalSourceAccess) {
    private val resolver = LocalLyricsSourceResolver(access, LocalLyricsLoadLimits(), Dispatchers.IO)
    suspend fun resolve(target: FileOperationTarget): ObservedCandidate? {
        val audio = target.descriptor ?: return null
        val proof = target.proof ?: return null
        val parent = target.parentObjectId ?: return null
        if (target.ownership != FileResourceOwnership.EXTERNAL_ORIGINAL || audio.source.spec.kind != LocalSourceKind.TREE) return null
        if (proof.objectId != audio.objectId || proof.uri != audio.location.uri) throw FileOperationException(FileOperationIssue.SOURCE_CHANGED)
        val verified = audio.copy(contentValidation = LocalContentValidation.VERIFIED)
        val result = resolver.resolve(verified, LyricsSiblingScope(parent, proof.displayName)) { currentCoroutineContext().ensureActive() }
        return result.candidate?.takeIf { result.status == LyricsSiblingStatus.MATCHED &&
            it.sizeBytes?.let { size -> size <= LyricsLimits.INPUT_BYTES } != false }
    }
}
