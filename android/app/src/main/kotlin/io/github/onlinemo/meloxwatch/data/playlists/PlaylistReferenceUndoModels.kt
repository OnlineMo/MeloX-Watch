package io.github.onlinemo.meloxwatch.data.playlists

data class PlaylistReferenceHistoryCursor(val appliedRevision: Long, val operationId: String) {
    init { require(appliedRevision >= 0L); requirePlaylistIdentifier(operationId) }
}

/** 页面只读有界结果；提示不是原件、URI授权或当前可播放性的证明。 */
data class PlaylistReferenceHistoryRecord(val operationId: String, val memberId: String, val ordinal: Long,
    val appliedRevision: Long, val beforeTitle: String?, val afterTitle: String?,
    val undoOperationId: String?, val undoRevision: Long?) {
    val undone: Boolean get() = undoOperationId != null
    override fun toString(): String = "PlaylistReferenceHistoryRecord(ordinal=$ordinal, undone=$undone)"
}

data class PlaylistReferenceHistoryPage(val records: List<PlaylistReferenceHistoryRecord>,
    val nextCursor: PlaylistReferenceHistoryCursor?)

data class PlaylistReferenceUndoPreview(val originalOperationId: String, val playlistId: String,
    val memberId: String, val ordinal: Long, val expectedRevision: Long, val expectedAfter: PlaylistReference,
    val beforeTitle: String?, val afterTitle: String?) {
    init {
        requirePlaylistIdentifier(originalOperationId); requirePlaylistIdentifier(playlistId)
        requirePlaylistIdentifier(memberId); require(ordinal >= 0L && expectedRevision >= 0L)
    }
    override fun toString(): String = "PlaylistReferenceUndoPreview(ordinal=$ordinal)"
}
