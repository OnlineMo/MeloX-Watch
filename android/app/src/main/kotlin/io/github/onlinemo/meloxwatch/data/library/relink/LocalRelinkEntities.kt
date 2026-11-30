package io.github.onlinemo.meloxwatch.data.library.relink

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Receipts survive a lost UI acknowledgement; they never restore provider access or file bytes. */
@Entity(tableName = "local_relink_operations", indices = [
    Index(value = ["trackId", "state", "committedRevision"], name = "index_local_relink_operations_trackId_state_committedRevision"),
])
data class LocalRelinkOperationEntity(
    @PrimaryKey val operationId: String,
    val trackId: String,
    val state: String,
    val committedRevision: Long,
    val undoRevision: Long?,
    val beforeMetadata: String,
    val beforeFilename: String,
    val beforeDisplayTitle: String,
    val beforeMetadataIssue: String?,
    val beforeMember: Boolean,
    val beforeDefaultLocationId: String?,
    val afterMetadataDigest: String,
    val targetSourceId: String,
    val targetAliasId: String,
    val targetLocationId: String,
    val targetRelationId: String,
    val targetContentRevision: Long,
    val targetProviderContentToken: String?,
    val targetVerifiedContentToken: String?,
    val targetSizeBytes: Long?,
    val targetUri: String,
    val targetGrantUri: String,
    val targetGrantFlags: Int,
    val targetAccess: String,
    val targetDurationMs: Long?,
    val targetDisplayTitle: String,
    val oldLocations: Long,
    val affectedQueueEntries: Long,
    val beforeQueueGenerationId: String?,
    val beforeQueueRevision: Long,
    val beforeCurrentEntryId: String?,
    val beforePositionMs: Long,
    val beforeCurrentWasTarget: Boolean,
    val afterQueueRevision: Long,
    val afterCheckpointRevision: Long,
    val undoneQueueEntries: Long,
)

@Entity(tableName = "local_relink_locations_before", primaryKeys = ["operationId", "relationId"],
    foreignKeys = [ForeignKey(entity = LocalRelinkOperationEntity::class, parentColumns = ["operationId"],
        childColumns = ["operationId"], onDelete = ForeignKey.CASCADE)])
data class LocalRelinkLocationBeforeEntity(
    val operationId: String,
    val relationId: String,
    val locationId: String,
    val identityKey: String,
    val contentRevision: Long,
    val contentToken: String?,
    val verifiedContentToken: String?,
    val previousVerifiedContentToken: String?,
    val sizeBytes: Long?,
    val routeDigest: String,
)

/** Full queues use durable rows; an undo snapshot never truncates to the visible player window. */
@Entity(tableName = "local_relink_queue_before", primaryKeys = ["operationId", "generationId", "queueEntryId"],
    foreignKeys = [ForeignKey(entity = LocalRelinkOperationEntity::class, parentColumns = ["operationId"],
        childColumns = ["operationId"], onDelete = ForeignKey.CASCADE)])
data class LocalRelinkQueueBeforeEntity(
    val operationId: String,
    val generationId: String,
    val queueEntryId: String,
    val previousLocationId: String?,
    val previousLocationUri: String?,
    val previousGrantUri: String?,
    val previousGrantFlags: Int?,
    val previousAccess: String?,
    val previousContentRevision: Long?,
    val previousDurationMs: Long?,
    val previousDisplayName: String?,
)
