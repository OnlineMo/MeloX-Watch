package io.github.onlinemo.meloxwatch.data.library

import io.github.onlinemo.meloxwatch.data.local.SourceReadIssue
import io.github.onlinemo.meloxwatch.data.playlists.LocalPlaylistRepository
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistCommit
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistIssue
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistMember
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistMutation
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistMutationRequest
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistOperationResult
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistPageSource
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistReference
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistReferenceIssue
import io.github.onlinemo.meloxwatch.data.queue.QueueInputPage
import io.github.onlinemo.meloxwatch.data.queue.QueuePageSource
import io.github.onlinemo.meloxwatch.data.queue.QueueReplacementRequest
import io.github.onlinemo.meloxwatch.data.queue.RoomQueueStore
import io.github.onlinemo.meloxwatch.model.FrozenQueueView
import io.github.onlinemo.meloxwatch.model.QueueEntry
import io.github.onlinemo.meloxwatch.model.TrackKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** 真实Room前后像、成员CAS与回执；测试定义不代表云端或设备验收通过。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RoomPlaylistReferenceUndoTest : PlaylistRecoveryRoomFixture() {
    @Test(timeout = 30_000L)
    fun placeholderAndMissingTrackUndoRestoreTheExactMembersWithoutRestoringAccessOrChangingTheActiveQueue() = runBlocking {
        val queue = RoomQueueStore(database)
        queue.initialize()
        val queueInput = FrozenQueueView("unrelated-queue-input", 0L, 1L)
        val queueBefore = queue.replace(QueueReplacementRequest("unrelated-queue-operation", null, 0L,
            queueInput, initialPositionMs = 4_321L), QueuePageSource { offset, _ ->
            assertEquals(0L, offset)
            QueueInputPage(queueInput, offset, listOf(QueueEntry("unrelated-current-entry", sameNamedDecoy,
                0L, 0L, "Unrelated active queue", 90_000L)))
        }, {}).snapshot
        val queueRowsBefore = queue.page(queueBefore.generationId, 0L)
        val oldReferences = listOf(
            PlaylistReference(placeholderId = "original-placeholder", issue = PlaylistReferenceIssue.REQUIRES_REASSOCIATION,
                titleHint = "Unresolved stored title", artistHint = "Stored artist", albumHint = "Stored album",
                relativePathHint = "Old/unresolved.mp3", descriptionHint = "content://descriptor-only/unresolved", durationMs = 123_000L),
            PlaylistReference(TrackKey(TrackKey.LOCAL_PROVIDER, "original-missing-track"), titleHint = "Missing stored title",
                relativePathHint = "Old/missing.mp3", descriptionHint = "content://descriptor-only/missing"),
        )
        val repairs = oldReferences.mapIndexed { index, reference -> repair("restore-$index", reference) }
        val currentSource = checkNotNull(library.source(source.spec.sourceId))
        library.setSourceIssue(currentSource.spec.sourceId, currentSource.authEpoch, SourceReadIssue.PERMISSION_REVOKED)
        val deniedSource = library.source(source.spec.sourceId)
        val libraryBeforeUndo = library.overview()
        for (repair in repairs) {
            val record = controller.history(repair.accepted.playlistId).records.single()
            assertFalse(record.undone)
            val preview = controller.previewUndo(repair.accepted.playlistId, repair.operationId)
            val restored = controller.confirmUndo("undo-${repair.operationId}", preview, confirmed = true)
            assertEquals(PlaylistOperationResult.REFERENCE_RESTORED, restored.result)
            assertFalse(restored.wasReplay)
            assertEquals(repair.accepted.appliedRevision + 1L, restored.appliedRevision)
            assertEquals(repair.before, members(checkNotNull(restored.snapshot)))
            assertTrue(controller.history(restored.playlistId).records.single().undone)
        }
        assertEquals(deniedSource, library.source(source.spec.sourceId))
        assertEquals(libraryBeforeUndo, library.overview())
        assertEquals(queueBefore, queue.snapshot())
        assertEquals(queueRowsBefore, queue.page(queueBefore.generationId, 0L))
        assertEquals(0, database.libraryDao().views().size)
        integrity()
    }

    @Test(timeout = 30_000L)
    fun laterRevisionAfterImageAndDeletionRejectUndoWithoutOverwritingTheWinningEditOrMarkingItUndone() = runBlocking {
        for (change in listOf("revision", "after-image", "deleted")) {
            val repair = repair("conflict-$change", PlaylistReference(placeholderId = "missing-$change",
                issue = PlaylistReferenceIssue.REQUIRES_REASSOCIATION, titleHint = "Original $change"))
            val snapshot = checkNotNull(repair.accepted.snapshot)
            val preview = controller.previewUndo(snapshot.playlistId, repair.operationId)
            val mutation = when (change) {
                "revision" -> PlaylistMutation.Rename("Later accepted name")
                "after-image" -> PlaylistMutation.ReplaceReference(preview.memberId,
                    preview.expectedAfter.copy(titleHint = "Later independently edited title"), confirmed = true)
                else -> PlaylistMutation.Delete(confirmed = true)
            }
            val winner = playlists.apply(PlaylistMutationRequest("winning-$change", snapshot.playlistId,
                snapshot.revision, mutation))
            val winnerMembers = winner.snapshot?.let { members(it) }
            val checkedPreview = if (change == "revision") preview else preview.copy(expectedRevision = winner.appliedRevision)
            val expectedIssue = if (change == "deleted") PlaylistIssue.NOT_FOUND else PlaylistIssue.CONFLICT
            expectIssue(expectedIssue) { controller.confirmUndo("rejected-$change", checkedPreview, confirmed = true) }
            assertEquals(winner.snapshot, playlists.snapshot(snapshot.playlistId))
            assertEquals(winnerMembers, winner.snapshot?.let { members(it) })
            assertNull(database.playlistDao().receipt("rejected-$change"))
            assertFalse(controller.history(snapshot.playlistId).records.single { it.operationId == repair.operationId }.undone)
        }
        integrity()
    }

    @Test(timeout = 30_000L)
    fun cancelledConfirmationAndLostUndoResponseKeepExactRetryAndRecreatedHistoryWithoutAnotherWrite() = runBlocking {
        val repair = repair("lost-response", PlaylistReference(placeholderId = "missing-before-lost-response",
            issue = PlaylistReferenceIssue.REQUIRES_REASSOCIATION, titleHint = "Original unresolved member"))
        val snapshot = checkNotNull(repair.accepted.snapshot)
        val preview = controller.previewUndo(snapshot.playlistId, repair.operationId)
        expectIssue(PlaylistIssue.INVALID_INPUT) { controller.confirmUndo("cancelled-undo", preview, confirmed = false) }
        assertEquals(snapshot, playlists.snapshot(snapshot.playlistId))
        assertNull(database.playlistDao().receipt("cancelled-undo"))
        val requests = mutableListOf<PlaylistMutationRequest>()
        val committed = CompletableDeferred<PlaylistCommit>()
        val port = object : LocalPlaylistRepository by playlists {
            override suspend fun apply(request: PlaylistMutationRequest, source: PlaylistPageSource?): PlaylistCommit {
                requests.add(request)
                val accepted = playlists.apply(request, source)
                committed.complete(accepted)
                awaitCancellation()
            }
        }
        controller = recovery(playlistPort = port)
        val job = launch { controller.confirmUndo("accepted-undo-response-lost", preview, confirmed = true) }
        val accepted = try {
            withTimeout(5_000L) { committed.await() }
        } finally { withTimeout(5_000L) { job.cancelAndJoin() } }
        assertTrue(job.isCancelled)
        assertEquals(1, requests.size)
        assertEquals(repair.before, members(checkNotNull(accepted.snapshot)))
        val receipt = checkNotNull(database.playlistDao().receipt("accepted-undo-response-lost"))
        controller = recovery()
        val replay = controller.confirmUndo("accepted-undo-response-lost", preview, confirmed = true)
        assertTrue(replay.wasReplay)
        assertEquals(accepted.appliedRevision, replay.appliedRevision)
        expectIssue(PlaylistIssue.INVALID_INPUT) {
            controller.confirmUndo("accepted-undo-response-lost", preview.copy(
                expectedAfter = preview.expectedAfter.copy(titleHint = "Different retry payload")), confirmed = true)
        }
        assertEquals(receipt, database.playlistDao().receipt("accepted-undo-response-lost"))
        reopen()
        val history = controller.history(snapshot.playlistId).records.single()
        assertTrue(history.undone)
        assertEquals("accepted-undo-response-lost", history.undoOperationId)
        assertEquals(accepted.appliedRevision, history.undoRevision)
        val recreatedReplay = controller.confirmUndo("accepted-undo-response-lost", preview, confirmed = true)
        assertTrue(recreatedReplay.wasReplay)
        assertEquals(accepted.snapshot, recreatedReplay.snapshot)
        assertEquals(repair.before, members(checkNotNull(recreatedReplay.snapshot)))
        expectIssue(PlaylistIssue.CONFLICT) { controller.previewUndo(snapshot.playlistId, repair.operationId) }
        assertEquals(0, database.libraryDao().views().size)
        integrity()
    }

    private suspend fun repair(id: String, original: PlaylistReference): Repair {
        val target = target(id, listOf(PlaylistReference(sameNamedDecoy, titleHint = "Unrelated first member"), original,
            PlaylistReference(TrackKey(TrackKey.LOCAL_PROVIDER, "unrelated-tail-$id"), titleHint = "Unrelated tail")))
        val before = members(target.view.snapshot)
        val preview = controller.preview(target, replacement)
        val operationId = "repair-$id"
        val accepted = controller.confirm(operationId, preview.previewId, confirmed = true)
        playlists.closeView(target.view.viewId)
        return Repair(before, operationId, accepted)
    }

    private data class Repair(val before: List<PlaylistMember>, val operationId: String, val accepted: PlaylistCommit)
}
