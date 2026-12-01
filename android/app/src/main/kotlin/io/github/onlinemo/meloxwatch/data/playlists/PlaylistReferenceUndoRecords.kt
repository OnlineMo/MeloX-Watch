package io.github.onlinemo.meloxwatch.data.playlists

import io.github.onlinemo.meloxwatch.data.cue.CueReferenceCodec
import io.github.onlinemo.meloxwatch.model.TrackKey

internal fun PlaylistReference.undoImage() = PlaylistReferenceUndoImage(identityKey(), trackKey?.providerId,
    trackKey?.trackId, placeholderId, issue?.name, titleHint, artistHint, albumHint, relativePathHint,
    descriptionHint, durationMs, cueReference?.let(CueReferenceCodec::encode))

internal fun PlaylistReferenceUndoImage.reference(): PlaylistReference {
    try {
        require((providerId == null) == (trackId == null))
        val reference = PlaylistReference(providerId?.let { TrackKey(it, checkNotNull(trackId)) }, placeholderId,
            issue?.let(PlaylistReferenceIssue::valueOf), titleHint, artistHint, albumHint, relativePathHint,
            descriptionHint, durationMs, cueReference?.let { CueReferenceCodec.decode(it, portableOnly = true) })
        require(reference.identityKey() == referenceKey)
        return reference
    } catch (error: IllegalArgumentException) {
        throw PlaylistException(PlaylistIssue.RECOVERY_REQUIRED, error)
    } catch (error: IllegalStateException) {
        throw PlaylistException(PlaylistIssue.RECOVERY_REQUIRED, error)
    }
}

/** 原/逆向回执与前后像共用同一事务读取；损坏记录不伪装为可撤销或已成功。 */
internal suspend fun PlaylistDao.validateReferenceUndo(row: PlaylistReferenceUndoEntity) {
    try {
        requirePlaylistIdentifier(row.operationId)
        requirePlaylistIdentifier(row.playlistId)
        requirePlaylistIdentifier(row.memberId)
        row.undoOperationId?.let(::requirePlaylistIdentifier)
    } catch (error: IllegalArgumentException) {
        throw PlaylistException(PlaylistIssue.RECOVERY_REQUIRED, error)
    }
    if (row.ordinal < 0L || row.appliedRevision < 0L || row.before.reference() == row.after.reference()) {
        throw PlaylistException(PlaylistIssue.RECOVERY_REQUIRED)
    }
    val original = receipt(row.operationId) ?: throw PlaylistException(PlaylistIssue.RECOVERY_REQUIRED)
    if (original.playlistId != row.playlistId || original.appliedRevision != row.appliedRevision ||
        original.result != PlaylistOperationResult.REFERENCE_REPLACED.name) throw PlaylistException(PlaylistIssue.RECOVERY_REQUIRED)
    if ((row.undoOperationId == null) != (row.undoRevision == null)) throw PlaylistException(PlaylistIssue.RECOVERY_REQUIRED)
    row.undoOperationId?.let { operationId ->
        val undo = receipt(operationId) ?: throw PlaylistException(PlaylistIssue.RECOVERY_REQUIRED)
        if (undo.playlistId != row.playlistId || undo.appliedRevision != row.undoRevision ||
            undo.result != PlaylistOperationResult.REFERENCE_RESTORED.name || undo.appliedRevision <= row.appliedRevision) {
            throw PlaylistException(PlaylistIssue.RECOVERY_REQUIRED)
        }
    }
}
