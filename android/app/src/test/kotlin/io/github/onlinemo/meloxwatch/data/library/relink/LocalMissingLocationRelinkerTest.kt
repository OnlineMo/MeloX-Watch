package io.github.onlinemo.meloxwatch.data.library.relink

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.media.MediaMetadataRetriever
import android.provider.DocumentsContract
import io.github.onlinemo.meloxwatch.data.backup.BackupHeader
import io.github.onlinemo.meloxwatch.data.backup.BackupJsonCodec
import io.github.onlinemo.meloxwatch.data.backup.BackupMutationBarrier
import io.github.onlinemo.meloxwatch.data.backup.BackupScope
import io.github.onlinemo.meloxwatch.data.backup.RoomBackupCapture
import io.github.onlinemo.meloxwatch.data.database.FrozenRoomSchemaTestFixture
import io.github.onlinemo.meloxwatch.data.database.MeloXDatabase
import io.github.onlinemo.meloxwatch.data.database.withTestWriterSql
import io.github.onlinemo.meloxwatch.data.database.withTestWriterTransaction
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationPhysicalTestFixture
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationPlaybackHost
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationsRuntime
import io.github.onlinemo.meloxwatch.data.fileoperations.fixture.AudioWriteFixtures
import io.github.onlinemo.meloxwatch.data.library.LibraryException
import io.github.onlinemo.meloxwatch.data.library.LibraryIssue
import io.github.onlinemo.meloxwatch.data.library.RoomLocalLibraryRepository
import io.github.onlinemo.meloxwatch.data.local.AndroidLocalSources
import io.github.onlinemo.meloxwatch.data.local.LocalMetadataReader
import io.github.onlinemo.meloxwatch.data.local.LocalProviderIo
import io.github.onlinemo.meloxwatch.data.local.LocalSourceKind
import io.github.onlinemo.meloxwatch.data.local.LocalSourceSpec
import io.github.onlinemo.meloxwatch.data.local.SourceReadIssue
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsRoomRows
import io.github.onlinemo.meloxwatch.data.queue.QueueInputPage
import io.github.onlinemo.meloxwatch.data.queue.QueuePageSource
import io.github.onlinemo.meloxwatch.data.queue.QueueReplacementRequest
import io.github.onlinemo.meloxwatch.data.queue.RoomQueueStore
import io.github.onlinemo.meloxwatch.data.scan.MetadataOutcome
import io.github.onlinemo.meloxwatch.data.scan.ScanCounters
import io.github.onlinemo.meloxwatch.data.scan.ScanCoverage
import io.github.onlinemo.meloxwatch.data.scan.ScanMode
import io.github.onlinemo.meloxwatch.model.FrozenQueueView
import io.github.onlinemo.meloxwatch.model.LocalLocationReference
import io.github.onlinemo.meloxwatch.model.QueueCheckpoint
import io.github.onlinemo.meloxwatch.model.QueueEntry
import io.github.onlinemo.meloxwatch.model.QueueSnapshot
import io.github.onlinemo.meloxwatch.model.TrackKey
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.shadows.util.DataSource

/** Two representative native/provider flows cover normal migration/relink/undo and late failure. */
@OptIn(ExperimentalCoroutinesApi::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class LocalMissingLocationRelinkerTest : FileOperationPhysicalTestFixture() {
    private lateinit var database: MeloXDatabase
    private lateinit var library: RoomLocalLibraryRepository
    private lateinit var queues: RoomQueueStore
    private lateinit var sources: AndroidLocalSources
    private lateinit var metadata: LocalMetadataReader
    private lateinit var relinker: LocalMissingLocationRelinker
    private lateinit var files: FileOperationsRuntime
    private lateinit var io: LocalProviderIo
    private lateinit var barrier: BackupMutationBarrier
    private lateinit var privateContext: Context
    private lateinit var host: FileOperationPlaybackHost
    private lateinit var originalReference: LocalLocationReference
    private var closes = 0

    @Test(timeout = 60_000L)
    fun genuineV9MigrationThenProviderRelinkPreservesIdentityRelationshipsAndCompleteQueueAndDurableUndo() = runBlocking {
        val schema = FrozenRoomSchemaTestFixture.load("/database/melox-schema-9.json", 9,
            "56ab1aa4f163a15af3a8ae4d37933209b0053bdd957f25dd651d4c56f4e33136", "cb2109989cc4a0fd4762515cdda6f46c")
        prepareContext()
        val file = privateContext.getDatabasePath(MeloXDatabase.FILE_NAME)
        val before = SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            old.setForeignKeyConstraintsEnabled(true)
            schema.create(old)
            LyricsRoomRows.seed { table, values -> assertTrue(old.insertOrThrow(table, null, values) >= 0L) }
            old.version = 9
            schema.snapshotRows { old.rawQuery(it, null) }
        }
        open()
        database.withTestWriterSql {
            schema.assertRowsPreserved(before, this)
            assertEquals(12L, scalarLong("PRAGMA user_version"))
            assertEquals(0L, scalarLong("SELECT COUNT(*) FROM local_relink_operations"))
            query("PRAGMA foreign_key_check") { assertFalse(it.step()) }
        }
        initialize()
        val (key, selected, originalFile) = missingTrack()
        val targetKey = registerTrack(selected)
        assertTrue(targetKey != key)
        seedRelationships(key)
        seedRelationships(targetKey, target = true)
        val targetTrack = database.libraryDao().track(targetKey.trackId)
        val targetMetadata = database.libraryDao().currentTrack(targetKey.trackId)
        val targetRelations = database.libraryDao().trackRelations(targetKey.trackId)
        assertEquals(1, targetRelations.size)
        val targetRead = library.resolveLocalRead(targetKey)
        assertEquals(selected.observation.root.uri, targetRead.location.uri)
        val targetReferences = relationshipDigest(targetKey)
        val identity = database.libraryDao().track(key.trackId)
        val oldMetadata = database.libraryDao().currentTrack(key.trackId)
        val beforeQueue = fullQueue(key)
        val beforePlaylist = relationshipDigest(key)
        val preview = relinker.prepare(key, selected) { true }
        assertEquals(LocalRelinkMatch.VERIFIED_MATCH, preview.match)
        assertEquals(201L, preview.queueEntries)
        assertEquals(1L, preview.otherTargetTracks)
        assertEquals(1L, preview.favoriteReferences)
        assertEquals(1L, preview.playlistReferences)
        assertEquals(1L, preview.historyReferences)
        assertEquals(0, closes)
        attachPlayback()
        val receipt = relinker.confirm(preview, playbackPauseAccepted = true, unverifiedContentAccepted = false) { true }
        assertEquals(1, closes)
        assertEquals(identity, database.libraryDao().track(key.trackId))
        assertEquals(7L, database.libraryDao().currentTrack(key.trackId)?.playCount)
        assertEquals(targetTrack, database.libraryDao().track(targetKey.trackId))
        assertEquals(targetMetadata, database.libraryDao().currentTrack(targetKey.trackId))
        assertEquals(targetRelations, database.libraryDao().trackRelations(targetKey.trackId))
        assertEquals(targetReferences, relationshipDigest(targetKey))
        assertEquals(targetRead, library.resolveLocalRead(targetKey))
        sources.validateRead(library.resolveLocalRead(targetKey))
        assertEquals(beforePlaylist, relationshipDigest(key))
        val after = checkNotNull(queues.snapshot())
        assertEquals(beforeQueue.generationId, after.generationId)
        assertEquals(beforeQueue.queueRevision + 1L, after.queueRevision)
        assertEquals(beforeQueue.checkpoint, after.checkpoint)
        assertEquals(beforeQueue.mode, after.mode)
        var offset = 0L
        while (offset < 201L) {
            val page = queues.page(after.generationId, offset, 100)
            assertTrue(page.size <= 100 && page.isNotEmpty())
            for (entry in page) {
                assertEquals("relink-instance-$offset", entry.queueEntryId)
                assertEquals(offset++, entry.originalOrder)
                assertEquals(key, entry.trackKey)
                assertEquals(selected.observation.root.uri, checkNotNull(entry.location).uri)
            }
        }
        val read = library.resolveLocalRead(key)
        sources.validateRead(read)
        assertEquals(selected.verifiedContentToken, read.verifiedContentToken)
        assertEquals(receipt, relinker.confirm(preview, true, false) { true })
        assertEquals(after.queueRevision, checkNotNull(queues.snapshot()).queueRevision)
        val history = relinker.history(key)
        assertEquals(listOf(receipt), history.receipts)
        val undo = relinker.prepareUndo(history.receipts.single().operationId) { true }
        val undone = relinker.confirmUndo(undo, true) { true }
        assertTrue(undone.undone)
        assertEquals(targetTrack, database.libraryDao().track(targetKey.trackId))
        assertEquals(targetMetadata, database.libraryDao().currentTrack(targetKey.trackId))
        assertEquals(targetRelations, database.libraryDao().trackRelations(targetKey.trackId))
        assertEquals(targetReferences, relationshipDigest(targetKey))
        assertEquals(targetRead, library.resolveLocalRead(targetKey))
        assertEquals(identity, database.libraryDao().track(key.trackId))
        assertEquals(oldMetadata?.filename, database.libraryDao().currentTrack(key.trackId)?.filename)
        assertEquals(oldMetadata?.playCount, database.libraryDao().currentTrack(key.trackId)?.playCount)
        assertEquals(beforePlaylist, relationshipDigest(key))
        assertEquals(beforeQueue.checkpoint, checkNotNull(queues.snapshot()).checkpoint)
        for (start in listOf(0L, 100L, 200L)) for (entry in queues.page(after.generationId, start, 100)) {
            assertEquals(originalReference, entry.location)
        }
        assertFalse(originalFile.exists())
        assertNotNull(relinker.history(key).receipts.single().takeIf { it.undone })
        assertEquals(12, RoomBackupCapture(database).sourceDatabaseVersion())
        val oldHeader = BackupHeader(sourceDatabaseVersion = 9, scopes = setOf(BackupScope.LIBRARY), createdEpochMs = 1L)
        assertEquals(oldHeader, BackupJsonCodec.readHeader(BackupJsonCodec.header(oldHeader)))
    }

    @Test(timeout = 60_000L)
    fun changedQueueRejectsPreviewAndLateNativeFailureRollsBackLocationsMetadataQueueAndReceiptTogether() = runBlocking {
        prepareContext(); open(); initialize()
        val (key, selected) = missingTrack()
        seedRelationships(key)
        fullQueue(key)
        val stale = relinker.prepare(key, selected) { true }
        fullQueue(key)
        val staleFailure = failure { relinker.confirm(stale, true, false) { true } }
        assertEquals(LibraryIssue.CONFLICT, (staleFailure as LibraryException).issue)
        assertTrue(relinker.history(key).receipts.isEmpty())
        val preview = relinker.prepare(key, selected) { true }
        val before = RoomBackupCapture(database).mainDigest({ })
        val relationships = relationshipDigest(key)
        val beforeSources = database.withTestWriterSql { scalarLong("SELECT COUNT(*) FROM local_sources") }
        database.withTestWriterSql { execute("""CREATE TRIGGER relink_late_rollback BEFORE UPDATE ON queue_head
            BEGIN SELECT RAISE(ABORT, 'Relink rollback fixture'); END""") }
        val rollback = failure { relinker.confirm(preview, true, false) { true } }
        assertTrue(generateSequence<Throwable>(rollback) { it.cause }.take(16).any {
            it.message?.contains("Relink rollback fixture") == true
        })
        assertEquals(before, RoomBackupCapture(database).mainDigest({ }))
        assertEquals(relationships, relationshipDigest(key))
        database.withTestWriterSql {
            assertEquals(beforeSources, scalarLong("SELECT COUNT(*) FROM local_sources"))
            assertEquals(0L, scalarLong("SELECT COUNT(*) FROM local_relink_operations"))
            assertEquals(0L, scalarLong("SELECT COUNT(*) FROM local_relink_locations_before"))
            assertEquals(0L, scalarLong("SELECT COUNT(*) FROM local_relink_queue_before"))
            query("PRAGMA foreign_key_check") { assertFalse(it.step()) }
            execute("DROP TRIGGER relink_late_rollback")
        }
        io.awaitIdle()
    }

    private fun prepareContext() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        // Host decoder metadata is controlled; provider bytes, identity and fingerprints use production reads.
        val decoderSource = "local-relink-provider-metadata"
        DataSource.setFileDescriptorTransform { _, _ -> decoderSource }
        ShadowMediaMetadataRetriever.addMetadata(decoderSource, MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO, "yes")
        ShadowMediaMetadataRetriever.addMetadata(decoderSource, MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO, "no")
        ShadowMediaMetadataRetriever.addMetadata(decoderSource, MediaMetadataRetriever.METADATA_KEY_DURATION, "60000")
        ShadowMediaMetadataRetriever.addMetadata(decoderSource, MediaMetadataRetriever.METADATA_KEY_MIMETYPE, "audio/mpeg")
        val root = File(temporaryFolder.root, "relink-private").apply { mkdirs() }
        privateContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(root, "no-backup").apply { mkdirs() }
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
            override fun getDatabasePath(name: String) = File(root, "databases/$name").apply { checkNotNull(parentFile).mkdirs() }
        }
    }
    private suspend fun open() {
        barrier = BackupMutationBarrier()
        barrier.initializeStorage { }
        database = MeloXDatabase.open(privateContext, barrier)
    }
    private suspend fun initialize() {
        library = RoomLocalLibraryRepository(database, { 1_000L }, { 1_794_787_200_000L })
        library.initialize()
        library.setShortAudioFilter(library.rules().revision, false)
        queues = RoomQueueStore(database)
        queues.initialize()
        io = LocalProviderIo()
        sources = AndroidLocalSources(privateContext, io)
        metadata = LocalMetadataReader(privateContext, io)
        host = FileOperationPlaybackHost()
        host.updateRecoveryBlock(false)
        files = FileOperationsRuntime(privateContext, library, queues, io, host,
            cancelScan = { throw AssertionError("A relink must reject an active scan") },
            validateRead = sources::validateRead, requireFileMutationReady = barrier::requireReadyForFileMutation)
        files.initialize()
        relinker = LocalMissingLocationRelinker(RoomLocalRelinkStore(database, library), queues, files,
            barrier, io, LocalRelinkTargetVerifier(sources, metadata))
    }
    private suspend fun input(id: String): LocalRelinkInput {
        val uri = DocumentsContract.buildDocumentUri(authority, id)
        context.grantUriPermission(context.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val observed = sources.observe(LocalSourceSpec(UUID.randomUUID().toString(), LocalSourceKind.DOCUMENT,
            uri.toString(), Intent.FLAG_GRANT_READ_URI_PERMISSION))
        val token = metadata.contentToken(observed.root)
        val values = metadata.read(observed.root)
        return LocalRelinkTargetVerifier(sources, metadata).verify(LocalRelinkInput(observed, values, token))
    }
    private suspend fun missingTrack(): Triple<TrackKey, LocalRelinkInput, File> {
        val bytes = AudioWriteFixtures.mp3()
        val originalId = tree.putAudio("relink-original.mp3", bytes, "audio/mpeg")
        val replacementId = tree.putAudio("relink-replacement.mp3", bytes, "audio/mpeg")
        val original = input(originalId)
        val key = registerTrack(original)
        originalReference = library.resolveLocalRead(key).location
        val originalFile = tree.file(originalId)
        assertTrue(originalFile.delete())
        val source = checkNotNull(library.source(original.observation.source.sourceId))
        library.setSourceIssue(source.spec.sourceId, source.authEpoch, SourceReadIssue.FILE_MISSING)
        return Triple(key, input(replacementId), originalFile)
    }
    private suspend fun registerTrack(selected: LocalRelinkInput): TrackKey {
        val source = library.registerSource(selected.observation.source, selected.observation.access)
        val scan = library.beginScan(source.spec.sourceId, source.authEpoch, library.rules().revision, ScanMode.FULL)
        library.commitSeen(scan, listOf(selected.observation.root))
        library.commitMetadata(scan, listOf(MetadataOutcome(selected.observation.root.objectId, selected.metadata,
            verifiedContentToken = selected.verifiedContentToken)))
        val coverage = ScanCoverage(true, true, true, true, false)
        library.setCoverage(scan, coverage)
        var after: String? = null
        while (true) { val page = library.stageAbsence(scan, after); if (page.complete) break; after = page.nextAliasId }
        library.finishScan(scan, ScanCounters(), coverage)
        val view = library.openView()
        val key = try { library.page(view).tracks.single { it.sourceId == source.spec.sourceId }.trackKey }
            finally { library.closeView(view.viewId) }
        return key
    }
    private suspend fun fullQueue(key: TrackKey): QueueSnapshot {
        val head = queues.snapshot()
        val location = originalReference
        val view = FrozenQueueView(UUID.randomUUID().toString(), library.overview().revision, 201L)
        val committed = queues.replace(QueueReplacementRequest(UUID.randomUUID().toString(), head?.generationId,
            head?.queueRevision ?: 0L, view), QueuePageSource { offset, limit ->
            QueueInputPage(view, offset, (offset until minOf(201L, offset + limit)).map {
                QueueEntry("relink-instance-$it", key, it, it, "Before relink", location = location)
            })
        })
        return queues.saveCheckpoint(committed.snapshot.generationId, committed.snapshot.checkpointRevision,
            QueueCheckpoint("relink-instance-200", 0L, 0))
    }
    private suspend fun attachPlayback() {
        val identity = Any()
        assertTrue(host.attach(identity) { closes++; host.detach(identity) })
    }
    private suspend fun seedRelationships(key: TrackKey, target: Boolean = false) {
        val role = if (target) "target" else "original"
        database.withTestWriterTransaction {
            execute("INSERT OR IGNORE INTO playlist_meta VALUES(1,0,104)")
            for ((id, kind) in listOf("relink-$role-playlist" to "ORDINARY", "system:favorites" to "FAVORITES")) {
                execute("""INSERT OR IGNORE INTO playlist_generations(generationId,playlistId,dataGenerationId,operationId,fingerprint,state,revision,
                    name,nameKey,kind,createdEpochMs,updatedEpochMs,memberCount,validFrom,processId)
                    VALUES(?,?,?,?,'fixture','PUBLISHED',0,?,?,?,1,1,1,0,'fixture')""", id, id, id, id, id, id, kind)
                execute("INSERT OR IGNORE INTO playlist_heads(playlistId,activeGenerationId,revision,createdSequence,deleted) VALUES(?,?,0,?,0)",
                    id, id, if (kind == "FAVORITES") 101L else if (target) 103L else 102L)
                execute("INSERT INTO playlist_members(generationId,memberId,ordinal,referenceKey,providerId,trackId) VALUES(?,?,?,?,?,?)",
                    id, "$id-$role-member", if (kind == "FAVORITES" && target) 1L else 0L,
                    "$id-$role-reference", key.providerId, key.trackId)
                execute("UPDATE playlist_generations SET memberCount=(SELECT COUNT(*) FROM playlist_members WHERE generationId=?) WHERE generationId=?", id, id)
            }
            execute("""INSERT INTO listening_rounds(roundId,providerId,trackId,historyEpoch,statisticsEpoch,rulesVersion,
                firstProgressEpochMs,firstProgressElapsedMs,firstProgressZoneId,sampledEpochMs,sampledElapsedMs,sampledZoneId,
                lastProgressEpochMs,totalListeningMs,playCounted) VALUES(?,?,?,0,0,1,1,1,'UTC',1,1,'UTC',1,1,0)""",
                "relink-$role-history-round", key.providerId, key.trackId)
            execute("INSERT OR IGNORE INTO listening_meta VALUES(1,0,0,1,103,1,0,0)")
            execute("UPDATE listening_meta SET nextHistorySequence=MAX(nextHistorySequence,103) WHERE id=1")
            execute("""INSERT INTO listening_history(historyEpoch,historyId,roundId,providerId,trackId,firstProgressEpochMs,
                firstProgressZoneId,lastProgressEpochMs,listeningMs) VALUES(0,?,?,?,?,1,'UTC',1,1)""",
                if (target) 102L else 101L, "relink-$role-history-round", key.providerId, key.trackId)
        }
        library.libraryTransaction {
            library.updateListeningProjectionUnlocked(key, library.meta().statisticsEpoch, 7L, 9_000L)
        }
    }
    private suspend fun relationshipDigest(key: TrackKey): String = database.withTestWriterSql {
        val member = query("SELECT generationId,memberId,referenceKey FROM playlist_members WHERE providerId=? AND trackId=? ORDER BY generationId,memberId",
            key.providerId, key.trackId) { rows -> buildList { while (rows.step()) add("${rows.getText(0)}:${rows.getText(1)}:${rows.getText(2)}") } }
        val history = query("SELECT roundId,historyId FROM listening_history WHERE providerId=? AND trackId=? ORDER BY roundId",
            key.providerId, key.trackId) { rows -> buildList { while (rows.step()) add("${rows.getText(0)}:${rows.getLong(1)}") } }
        (member + history).joinToString("|")
    }
    private suspend fun failure(action: suspend () -> Unit): Exception {
        try { action() } catch (failure: Exception) { return failure }
        throw AssertionError("The explicit boundary must reject publication")
    }
    @After fun closeOwners() = runBlocking {
        try {
            if (::files.isInitialized) files.closeForOwner()
            if (::io.isInitialized) io.awaitIdle()
            if (::database.isInitialized) database.close()
        } finally {
            ShadowMediaMetadataRetriever.reset()
            Dispatchers.resetMain()
        }
    }
}
