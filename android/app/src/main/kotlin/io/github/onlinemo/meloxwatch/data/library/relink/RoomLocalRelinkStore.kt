package io.github.onlinemo.meloxwatch.data.library.relink

import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteStatement
import io.github.onlinemo.meloxwatch.data.database.MeloXDatabase
import io.github.onlinemo.meloxwatch.data.library.LibraryCodec
import io.github.onlinemo.meloxwatch.data.library.LibraryException
import io.github.onlinemo.meloxwatch.data.library.LibraryIssue
import io.github.onlinemo.meloxwatch.data.library.LibraryLocationEntity
import io.github.onlinemo.meloxwatch.data.library.LibrarySortKeys
import io.github.onlinemo.meloxwatch.data.library.LibraryTrackLocationEntity
import io.github.onlinemo.meloxwatch.data.library.LibraryTrackVersionEntity
import io.github.onlinemo.meloxwatch.data.library.RoomLocalLibraryRepository
import io.github.onlinemo.meloxwatch.data.library.metadata
import io.github.onlinemo.meloxwatch.data.library.reference
import io.github.onlinemo.meloxwatch.data.local.SourceReadException
import io.github.onlinemo.meloxwatch.data.local.SourceReadIssue
import io.github.onlinemo.meloxwatch.data.queue.QueueHeadEntity
import io.github.onlinemo.meloxwatch.model.LocalLocationReference
import io.github.onlinemo.meloxwatch.model.TrackKey
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Native receipts, old relations and complete queue references commit with the original TrackKey. */
internal class RoomLocalRelinkStore(private val database: MeloXDatabase,
    private val library: RoomLocalLibraryRepository) {
    private val dao get() = database.localRelinkDao()
    private val queue get() = database.queueDao()
    private val tracks get() = library.dao

    internal data class Snapshot(val trackKey: TrackKey, val metadataDigest: String, val relationDigest: String,
        val targetDigest: String, val defaultLocationId: String?, val head: QueueHeadEntity?,
        val originalTitle: String, val match: LocalRelinkMatch, val oldLocations: Long,
        val otherTargetTracks: Long, val queueEntries: Long, val playlistReferences: Long,
        val favoriteReferences: Long, val historyReferences: Long) {
        override fun toString() = "LocalRelinkSnapshot(oldLocations=$oldLocations, queueEntries=$queueEntries)"
    }

    suspend fun snapshot(key: TrackKey, input: LocalRelinkInput): Snapshot = library.libraryTransaction {
        snapshotUnlocked(key, input)
    }

    private suspend fun snapshotUnlocked(key: TrackKey, input: LocalRelinkInput): Snapshot {
        val old = ordinary(key)
        val row = library.relinkRowUnlocked(key) ?: fail(LibraryIssue.SOURCE_UNAVAILABLE)
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        var provenSame = true
        var provenDifferent = false
        forLocations(key) { relation, location, route ->
            count = Math.addExact(count, 1L)
            digest.add(relation.relationId, locationDigest(location), route)
            val previous = location.verifiedContentToken ?: location.previousVerifiedContentToken
                ?: location.contentToken?.takeIf { it.startsWith("sha256:") }
            val target = input.verifiedContentToken
            if (previous == null || target == null) provenSame = false
            else if (previous != target) { provenSame = false; provenDifferent = true }
        }
        if (count == 0L) fail(LibraryIssue.SOURCE_UNAVAILABLE)
        val target = library.relinkCandidateLocationUnlocked(input.observation.source, input.observation.root)
        val source = tracks.source(input.observation.source.sourceId)
        if (source?.activeScanId != null) fail(LibraryIssue.BUSY)
        val targetDigest = LibrarySortKeys.fingerprint(LibrarySortKeys.identity(
            target?.let(::locationDigest).orEmpty(), source?.toString().orEmpty(),
            source?.let { tracks.grant(it.grantId)?.toString() }.orEmpty(),
            target?.let { routeDigest(it.locationId) }.orEmpty()))
        val head = queue.head()
        return Snapshot(key, metadataDigest(old), digest.hex(), targetDigest, row.selectedLocationId, head,
            old.displayTitle, when { provenSame -> LocalRelinkMatch.VERIFIED_MATCH
                provenDifferent -> LocalRelinkMatch.DIFFERENT_CONTENT; else -> LocalRelinkMatch.UNKNOWN_CONTENT }, count,
            target?.let { scalar("SELECT COUNT(DISTINCT trackId) FROM local_track_locations WHERE locationId=? AND validTo IS NULL AND trackId<>?", it.locationId, key.trackId) } ?: 0L,
            queueCount(head, key),
            scalar("""SELECT COUNT(*) FROM playlist_members m JOIN playlist_generations g ON g.dataGenerationId=m.generationId
                JOIN playlist_heads h ON h.activeGenerationId=g.generationId AND h.deleted=0
                WHERE m.providerId=? AND m.trackId=? AND g.kind!='FAVORITES'""", key.providerId, key.trackId),
            scalar("""SELECT COUNT(*) FROM playlist_members m JOIN playlist_generations g ON g.dataGenerationId=m.generationId
                JOIN playlist_heads h ON h.activeGenerationId=g.generationId AND h.deleted=0
                WHERE m.providerId=? AND m.trackId=? AND g.kind='FAVORITES'""", key.providerId, key.trackId),
            scalar("SELECT COUNT(*) FROM listening_history WHERE providerId=? AND trackId=? AND historyEpoch=(SELECT historyEpoch FROM listening_meta WHERE id=1)", key.providerId, key.trackId))
    }

    suspend fun apply(operationId: String, expected: Snapshot, input: LocalRelinkInput): LocalRelinkReceipt =
        library.libraryTransaction(finalPublication = true) {
            dao.operation(operationId)?.let { existing ->
                if (existing.trackId != expected.trackKey.trackId) fail(LibraryIssue.CONFLICT)
                return@libraryTransaction existing.receipt()
            }
            val actual = snapshotUnlocked(expected.trackKey, input)
            if (actual.metadataDigest != expected.metadataDigest || actual.relationDigest != expected.relationDigest ||
                actual.targetDigest != expected.targetDigest || actual.match != expected.match ||
                !sameQueue(actual.head, expected.head)) fail(LibraryIssue.CONFLICT)
            val key = expected.trackKey
            val old = ordinary(key)
            val meta = library.meta()
            val revision = Math.addExact(meta.revision, 1L)
            val sequence = meta.nextScanSequence
            val target = library.relinkCandidateLocationUnlocked(input.observation.source, input.observation.root)
            if (target != null) {
                val previous = target.verifiedContentToken ?: target.previousVerifiedContentToken
                if (previous != null && input.verifiedContentToken != previous ||
                    target.contentToken != null && target.contentToken != input.observation.root.providerContentToken ||
                    target.sizeBytes != null && input.observation.root.sizeBytes != null && target.sizeBytes != input.observation.root.sizeBytes) {
                    throw SourceReadException(SourceReadIssue.SOURCE_CHANGED)
                }
            }
            val read = library.registerRelinkAccessUnlocked(input, key, revision, sequence)
            val relationId = UUID.randomUUID().toString()
            val head = queue.head()
            val currentWasTarget = head?.activeGenerationId?.let { generation -> head.currentEntryId?.let {
                queue.entry(generation, it)?.let { entry -> entry.providerId == key.providerId && entry.trackId == key.trackId }
            } } == true
            val repaired = queueCount(head, key)
            val finalQueue = if (head?.activeGenerationId != null && repaired > 0L) Math.addExact(head.queueRevision, 1L) else head?.queueRevision ?: 0L
            val position = when {
                !currentWasTarget -> head?.positionMs ?: 0L
                actual.match != LocalRelinkMatch.VERIFIED_MATCH -> 0L
                else -> clamp(head?.positionMs ?: 0L, input.metadata.durationMs)
            }
            val checkpoint = if (currentWasTarget) Math.addExact(head?.checkpointRevision ?: 0L, 1L) else head?.checkpointRevision ?: 0L
            val operation = LocalRelinkOperationEntity(operationId, key.trackId, "APPLIED", revision, null,
                LibraryCodec.metadata(old.metadata()), old.filename, old.displayTitle, old.metadataIssue, old.member,
                expected.defaultLocationId, "", read.source.spec.sourceId, read.aliasId, read.location.locationId,
                relationId, read.location.contentRevision, read.providerContentToken, read.verifiedContentToken, read.sizeBytes,
                read.location.uri, read.location.grantUri, read.location.grantFlags, read.location.access.name,
                input.metadata.durationMs, input.metadata.title ?: input.observation.root.displayName,
                actual.oldLocations, repaired, head?.activeGenerationId, head?.queueRevision ?: 0L,
                head?.currentEntryId, head?.positionMs ?: 0L, currentWasTarget, finalQueue, checkpoint, 0L)
            dao.insertOperation(operation)
            // Snapshot the prior routes after target registration only when they are unchanged.
            // No relation is retired until its durable undo row exists in this same transaction.
            forLocations(key) { relation, location, route ->
                dao.insertLocationBefore(LocalRelinkLocationBeforeEntity(operationId, relation.relationId,
                    relation.locationId, location.identityKey, location.contentRevision, location.contentToken,
                    location.verifiedContentToken, location.previousVerifiedContentToken, location.sizeBytes, route))
            }
            head?.activeGenerationId?.let { generation -> execute("""INSERT INTO local_relink_queue_before
                SELECT ?,generationId,queueEntryId,locationId,locationUri,grantUri,grantFlags,access,contentRevision,durationMs,displayName
                FROM queue_entries WHERE generationId=? AND providerId=? AND trackId=? AND cueReference IS NULL""",
                operationId, generation, key.providerId, key.trackId) }
            tracks.closeTrackRelations(key.trackId, revision)
            tracks.insertRelation(LibraryTrackLocationEntity(relationId, key.trackId, read.location.locationId, revision, null))
            library.writeTrackVersion(old, input.metadata, input.observation.root.displayName, null, revision)
            tracks.updateMeta(meta.copy(revision = revision, nextScanSequence = Math.addExact(sequence, 1L)))
            // Canonical location selection is the same query used by real playback.
            val canonical = library.resolveLocalReadUnlocked(key, read.location.locationId, read.location.contentRevision)
            repairQueue(head, key, canonical.location, input.metadata.durationMs,
                input.metadata.title ?: input.observation.root.displayName, finalQueue, checkpoint, position)
            val committed = operation.copy(afterMetadataDigest = metadataDigest(ordinary(key)))
            if (dao.updateOperation(committed) != 1) fail(LibraryIssue.RECOVERY_REQUIRED)
            committed.receipt()
        }

    suspend fun prepareUndo(operationId: String): Pair<LocalRelinkOperationEntity, Snapshot> = library.libraryTransaction {
        val operation = dao.operation(operationId) ?: fail(LibraryIssue.SOURCE_UNAVAILABLE)
        requireUndo(operation)
        val key = TrackKey(TrackKey.LOCAL_PROVIDER, operation.trackId)
        val old = ordinary(key)
        val head = queue.head()
        operation to Snapshot(key, metadataDigest(old), undoDigest(operation), "", null, head, old.displayTitle,
            LocalRelinkMatch.UNKNOWN_CONTENT, operation.oldLocations, 0L, queueCount(head, key), 0L, 0L, 0L)
    }

    suspend fun undo(operationId: String, expected: Snapshot): LocalRelinkReceipt = library.libraryTransaction(finalPublication = true) {
        val operation = dao.operation(operationId) ?: fail(LibraryIssue.SOURCE_UNAVAILABLE)
        if (operation.state == "UNDONE") return@libraryTransaction operation.receipt()
        requireUndo(operation)
        val key = expected.trackKey
        val old = ordinary(key)
        val head = queue.head()
        if (key.trackId != operation.trackId || metadataDigest(old) != expected.metadataDigest ||
            undoDigest(operation) != expected.relationDigest || !sameQueue(head, expected.head)) fail(LibraryIssue.CONFLICT)
        val meta = library.meta()
        val revision = Math.addExact(meta.revision, 1L)
        tracks.closeTrackRelations(key.trackId, revision)
        forBefore(operationId) { before ->
            tracks.insertRelation(LibraryTrackLocationEntity(UUID.randomUUID().toString(), key.trackId, before.locationId, revision, null))
        }
        val metadata = LibraryCodec.metadata(operation.beforeMetadata)
        library.writeTrackVersion(old.copy(member = operation.beforeMember), metadata,
            operation.beforeFilename, operation.beforeMetadataIssue, revision, operation.beforeDisplayTitle)
        tracks.updateMeta(meta.copy(revision = revision))
        val fallback = library.relinkRowUnlocked(key)?.reference()
        val repaired = queueCount(head, key)
        val finalQueue = if (head?.activeGenerationId != null && repaired > 0L) Math.addExact(head.queueRevision, 1L) else head?.queueRevision ?: 0L
        val currentTarget = head?.activeGenerationId?.let { generation -> head.currentEntryId?.let {
            queue.entry(generation, it)?.let { entry -> entry.providerId == key.providerId && entry.trackId == key.trackId }
        } } == true
        val restoreCheckpoint = currentTarget && head?.activeGenerationId == operation.beforeQueueGenerationId &&
            head?.currentEntryId == operation.beforeCurrentEntryId && head?.checkpointRevision == operation.afterCheckpointRevision &&
            head?.queueRevision == operation.afterQueueRevision
        val position = if (currentTarget) clamp(if (restoreCheckpoint) operation.beforePositionMs else head?.positionMs ?: 0L, metadata.durationMs)
            else head?.positionMs ?: 0L
        val checkpoint = if (currentTarget) Math.addExact(head?.checkpointRevision ?: 0L, 1L) else head?.checkpointRevision ?: 0L
        repairQueue(head, key, fallback, metadata.durationMs, operation.beforeDisplayTitle, finalQueue, checkpoint, position)
        // Per-instance references are restored when the same durable queue instance still exists.
        head?.activeGenerationId?.let { generation -> execute("""UPDATE queue_entries SET
            locationId=(SELECT b.previousLocationId FROM local_relink_queue_before b WHERE b.operationId=? AND b.generationId=queue_entries.generationId AND b.queueEntryId=queue_entries.queueEntryId),
            locationUri=(SELECT b.previousLocationUri FROM local_relink_queue_before b WHERE b.operationId=? AND b.generationId=queue_entries.generationId AND b.queueEntryId=queue_entries.queueEntryId),
            grantUri=(SELECT b.previousGrantUri FROM local_relink_queue_before b WHERE b.operationId=? AND b.generationId=queue_entries.generationId AND b.queueEntryId=queue_entries.queueEntryId),
            grantFlags=(SELECT b.previousGrantFlags FROM local_relink_queue_before b WHERE b.operationId=? AND b.generationId=queue_entries.generationId AND b.queueEntryId=queue_entries.queueEntryId),
            access=(SELECT b.previousAccess FROM local_relink_queue_before b WHERE b.operationId=? AND b.generationId=queue_entries.generationId AND b.queueEntryId=queue_entries.queueEntryId),
            contentRevision=(SELECT b.previousContentRevision FROM local_relink_queue_before b WHERE b.operationId=? AND b.generationId=queue_entries.generationId AND b.queueEntryId=queue_entries.queueEntryId),
            durationMs=(SELECT b.previousDurationMs FROM local_relink_queue_before b WHERE b.operationId=? AND b.generationId=queue_entries.generationId AND b.queueEntryId=queue_entries.queueEntryId),
            displayName=(SELECT b.previousDisplayName FROM local_relink_queue_before b WHERE b.operationId=? AND b.generationId=queue_entries.generationId AND b.queueEntryId=queue_entries.queueEntryId)
            WHERE generationId=? AND providerId=? AND trackId=? AND cueReference IS NULL AND EXISTS
            (SELECT 1 FROM local_relink_queue_before b WHERE b.operationId=? AND b.generationId=queue_entries.generationId AND b.queueEntryId=queue_entries.queueEntryId)""",
            operationId, operationId, operationId, operationId, operationId, operationId, operationId, operationId,
            generation, key.providerId, key.trackId, operationId) }
        val committed = operation.copy(state = "UNDONE", undoRevision = revision, undoneQueueEntries = repaired)
        if (dao.updateOperation(committed) != 1) fail(LibraryIssue.RECOVERY_REQUIRED)
        committed.receipt()
    }

    suspend fun history(key: TrackKey, after: String? = null): LocalRelinkHistoryPage = library.libraryTransaction {
        if (key.providerId != TrackKey.LOCAL_PROVIDER) fail(LibraryIssue.INVALID_INPUT)
        val rows = dao.history(key.trackId, after, 101)
        LocalRelinkHistoryPage(rows.take(100).map { it.receipt() }, rows.getOrNull(100)?.let { rows[99].operationId })
    }

    suspend fun receipt(operationId: String): LocalRelinkReceipt? = library.libraryTransaction {
        dao.operation(operationId)?.receipt()
    }

    private suspend fun requireUndo(operation: LocalRelinkOperationEntity) {
        if (operation.state != "APPLIED" || dao.latestApplied(operation.trackId)?.operationId != operation.operationId) fail(LibraryIssue.CONFLICT)
        val old = ordinary(TrackKey(TrackKey.LOCAL_PROVIDER, operation.trackId))
        if (metadataDigest(old) != operation.afterMetadataDigest) fail(LibraryIssue.CONFLICT)
    }

    private suspend fun undoDigest(operation: LocalRelinkOperationEntity): String {
        val key = TrackKey(TrackKey.LOCAL_PROVIDER, operation.trackId)
        val currentRelations = relationIds(key)
        if (currentRelations.size != 1 || currentRelations.single() != operation.targetRelationId) fail(LibraryIssue.CONFLICT)
        val target = tracks.location(operation.targetLocationId) ?: fail(LibraryIssue.SOURCE_CHANGED)
        if (target.contentRevision != operation.targetContentRevision || target.contentToken != operation.targetProviderContentToken ||
            target.verifiedContentToken != operation.targetVerifiedContentToken || target.sizeBytes != operation.targetSizeBytes) fail(LibraryIssue.SOURCE_CHANGED)
        val digest = MessageDigest.getInstance("SHA-256")
        digest.add(locationDigest(target), routeDigest(target.locationId))
        var count = 0L
        forBefore(operation.operationId) { before ->
            val location = tracks.location(before.locationId) ?: fail(LibraryIssue.SOURCE_CHANGED)
            val route = routeDigest(location.locationId)
            if (location.identityKey != before.identityKey || location.contentRevision != before.contentRevision ||
                location.contentToken != before.contentToken || location.verifiedContentToken != before.verifiedContentToken ||
                location.previousVerifiedContentToken != before.previousVerifiedContentToken || location.sizeBytes != before.sizeBytes ||
                route != before.routeDigest) fail(LibraryIssue.SOURCE_CHANGED)
            digest.add(before.relationId, locationDigest(location), route)
            count = Math.addExact(count, 1L)
        }
        if (count != operation.oldLocations) fail(LibraryIssue.RECOVERY_REQUIRED)
        return digest.hex()
    }

    private suspend fun ordinary(key: TrackKey): LibraryTrackVersionEntity {
        if (key.providerId != TrackKey.LOCAL_PROVIDER) fail(LibraryIssue.INVALID_INPUT)
        return (tracks.currentTrack(key.trackId) ?: fail(LibraryIssue.SOURCE_UNAVAILABLE)).also {
            if (it.providerId != key.providerId || it.cueReference != null) fail(LibraryIssue.INVALID_INPUT)
        }
    }

    private suspend fun forLocations(key: TrackKey, action: suspend (LibraryTrackLocationEntity, LibraryLocationEntity, String) -> Unit) {
        var after: String? = null
        while (true) {
            val ids = relationIds(key, after)
            if (ids.isEmpty()) return
            for (relationId in ids) {
                currentCoroutineContext().ensureActive()
                val relation = relation(relationId) ?: fail(LibraryIssue.RECOVERY_REQUIRED)
                val location = tracks.location(relation.locationId) ?: fail(LibraryIssue.RECOVERY_REQUIRED)
                action(relation, location, routeDigest(location.locationId))
            }
            after = ids.last()
        }
    }

    private suspend fun forBefore(operationId: String, action: suspend (LocalRelinkLocationBeforeEntity) -> Unit) {
        var after: String? = null
        while (true) {
            val page = dao.locationsBefore(operationId, after)
            if (page.isEmpty()) return
            for (row in page) { currentCoroutineContext().ensureActive(); action(row) }
            after = page.last().relationId
        }
    }

    private suspend fun relationIds(key: TrackKey, after: String? = null): List<String> = textPage(
        "SELECT relationId FROM local_track_locations WHERE trackId=? AND validTo IS NULL AND (? IS NULL OR relationId>?) ORDER BY relationId LIMIT 100",
        key.trackId, after, after)
    private suspend fun relation(id: String): LibraryTrackLocationEntity? = database.useWriterConnection { writer ->
        writer.usePrepared("SELECT relationId,trackId,locationId,validFrom,validTo FROM local_track_locations WHERE relationId=? AND validTo IS NULL") { statement ->
            statement.bindText(1, id)
            if (!statement.step()) null else LibraryTrackLocationEntity(statement.getText(0), statement.getText(1), statement.getText(2),
                statement.getLong(3), if (statement.isNull(4)) null else statement.getLong(4))
        }
    }
    private suspend fun routeDigest(locationId: String): String {
        var after: String? = null
        val digest = MessageDigest.getInstance("SHA-256")
        while (true) {
            val ids = textPage("SELECT aliasId FROM local_access_aliases WHERE locationId=? AND (? IS NULL OR aliasId>?) ORDER BY aliasId LIMIT 100", locationId, after, after)
            if (ids.isEmpty()) return digest.hex()
            for (id in ids) {
                val alias = tracks.aliasById(id) ?: fail(LibraryIssue.RECOVERY_REQUIRED)
                val source = tracks.source(alias.sourceId) ?: fail(LibraryIssue.RECOVERY_REQUIRED)
                if (source.activeScanId != null) fail(LibraryIssue.BUSY)
                digest.add(alias.toString(), tracks.currentAlias(id)?.toString().orEmpty(), source.toString(),
                    tracks.grant(source.grantId)?.toString().orEmpty())
            }
            after = ids.last()
        }
    }

    private suspend fun queueCount(head: QueueHeadEntity?, key: TrackKey): Long = head?.activeGenerationId?.let {
        scalar("SELECT COUNT(*) FROM queue_entries WHERE generationId=? AND providerId=? AND trackId=? AND cueReference IS NULL", it, key.providerId, key.trackId)
    } ?: 0L
    private suspend fun repairQueue(head: QueueHeadEntity?, key: TrackKey, reference: LocalLocationReference?,
        duration: Long?, title: String, revision: Long, checkpoint: Long, position: Long) {
        val generation = head?.activeGenerationId ?: return
        if (revision == head.queueRevision) return
        execute("""UPDATE queue_entries SET locationId=?,locationUri=?,grantUri=?,grantFlags=?,access=?,contentRevision=?,durationMs=?,displayName=?
            WHERE generationId=? AND providerId=? AND trackId=? AND cueReference IS NULL""",
            reference?.locationId, reference?.uri, reference?.grantUri, reference?.grantFlags, reference?.access?.name,
            reference?.contentRevision, duration, title, generation, key.providerId, key.trackId)
        execute("UPDATE queue_generations SET committedQueueRevision=? WHERE generationId=? AND phase=2", revision, generation)
        execute("UPDATE queue_head SET queueRevision=?,checkpointRevision=?,positionMs=? WHERE id=1 AND activeGenerationId=? AND queueRevision=?",
            revision, checkpoint, position, generation, head.queueRevision)
    }
    private fun sameQueue(left: QueueHeadEntity?, right: QueueHeadEntity?): Boolean =
        left?.activeGenerationId == right?.activeGenerationId && (left?.queueRevision ?: 0L) == (right?.queueRevision ?: 0L) &&
            left?.currentEntryId == right?.currentEntryId
    private fun metadataDigest(value: LibraryTrackVersionEntity) = LibrarySortKeys.fingerprint(LibrarySortKeys.identity(
        LibraryCodec.metadata(value.metadata()), value.filename, value.displayTitle, value.metadataIssue.orEmpty(), value.member.toString()))
    private fun locationDigest(value: LibraryLocationEntity) = LibrarySortKeys.identity(value.locationId, value.identityKey,
        value.contentRevision.toString(), value.contentToken.orEmpty(), value.verifiedContentToken.orEmpty(),
        value.previousVerifiedContentToken.orEmpty(), value.sizeBytes?.toString().orEmpty())
    private fun LocalRelinkOperationEntity.receipt() = LocalRelinkReceipt(operationId, TrackKey(TrackKey.LOCAL_PROVIDER, trackId),
        undoRevision ?: committedRevision, if (state == "UNDONE") undoneQueueEntries else affectedQueueEntries, state == "UNDONE")
    private fun clamp(position: Long, duration: Long?) = if (duration == null) position.coerceAtLeast(0L) else position.coerceIn(0L, duration)
    private fun MessageDigest.add(vararg values: String) { update(LibrarySortKeys.identity(*values).toByteArray(Charsets.UTF_8)) }
    private fun MessageDigest.hex() = digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    private fun fail(issue: LibraryIssue): Nothing = throw LibraryException(issue)

    private suspend fun scalar(sql: String, vararg values: Any?): Long = database.useWriterConnection { writer ->
        writer.usePrepared(sql) { statement -> bind(statement, values); if (statement.step()) statement.getLong(0) else 0L }
    }
    private suspend fun textPage(sql: String, vararg values: Any?): List<String> = database.useWriterConnection { writer ->
        writer.usePrepared(sql) { statement -> bind(statement, values); buildList { while (statement.step()) add(statement.getText(0)) } }
    }
    private suspend fun execute(sql: String, vararg values: Any?) = database.useWriterConnection { writer ->
        writer.usePrepared(sql) { statement -> bind(statement, values); statement.step(); Unit }
    }
    private fun bind(statement: SQLiteStatement, values: Array<out Any?>) = values.forEachIndexed { index, value -> when (value) {
        null -> statement.bindNull(index + 1); is String -> statement.bindText(index + 1, value)
        is Long -> statement.bindLong(index + 1, value); is Int -> statement.bindLong(index + 1, value.toLong())
        else -> fail(LibraryIssue.INVALID_INPUT)
    } }
}
