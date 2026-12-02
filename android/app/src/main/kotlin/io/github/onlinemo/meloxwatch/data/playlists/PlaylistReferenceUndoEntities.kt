package io.github.onlinemo.meloxwatch.data.playlists

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** 每次真实替换只保存一个成员前后像；旧generation回收不影响撤销，不包含文件或授权能力。 */
@Entity(tableName = "playlist_reference_undo", foreignKeys = [
    ForeignKey(entity = PlaylistReceiptEntity::class, parentColumns = ["operationId"],
        childColumns = ["operationId"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = PlaylistReceiptEntity::class, parentColumns = ["operationId"],
        childColumns = ["undoOperationId"], onDelete = ForeignKey.RESTRICT),
], indices = [
    Index(value = ["playlistId", "appliedRevision", "operationId"],
        name = "index_playlist_reference_undo_playlistId_appliedRevision_operationId"),
    Index(value = ["undoOperationId"], unique = true, name = "index_playlist_reference_undo_undoOperationId"),
])
data class PlaylistReferenceUndoEntity(
    @PrimaryKey val operationId: String,
    val playlistId: String,
    val memberId: String,
    val ordinal: Long,
    val appliedRevision: Long,
    @Embedded(prefix = "before_") val before: PlaylistReferenceUndoImage,
    @Embedded(prefix = "after_") val after: PlaylistReferenceUndoImage,
    val undoOperationId: String? = null,
    val undoRevision: Long? = null,
)

/** 字段沿用成员引用的限额和可空契约；占位、失效TrackKey及可移植CUE提示均可保留。 */
data class PlaylistReferenceUndoImage(
    val referenceKey: String,
    val providerId: String?,
    val trackId: String?,
    val placeholderId: String?,
    val issue: String?,
    val titleHint: String?,
    val artistHint: String?,
    val albumHint: String?,
    val relativePathHint: String?,
    val descriptionHint: String?,
    val durationMs: Long?,
    val cueReference: String?,
)
