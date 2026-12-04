package io.github.onlinemo.meloxwatch.data.fileoperations

import io.github.onlinemo.meloxwatch.data.fileoperations.fixture.AudioWriteFixtures
import io.github.onlinemo.meloxwatch.data.library.LibraryViewToken
import io.github.onlinemo.meloxwatch.data.local.AndroidLocalSources
import io.github.onlinemo.meloxwatch.data.queue.QueueInputPage
import io.github.onlinemo.meloxwatch.data.queue.QueuePageSource
import io.github.onlinemo.meloxwatch.data.queue.QueueReplacementRequest
import io.github.onlinemo.meloxwatch.model.FrozenQueueView
import io.github.onlinemo.meloxwatch.model.QueueCheckpoint
import io.github.onlinemo.meloxwatch.model.QueueEntry
import io.github.onlinemo.meloxwatch.model.QueueMode
import io.github.onlinemo.meloxwatch.model.QueueRepeatMode
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryBatchFileSelectionTest : FileOperationRoomTestFixture() {
    @Test fun cancelledFullSelectionAndReplayedIndexConfirmationKeepTheExactRuntimeScope() = runBlocking {
        val bytes = AudioWriteFixtures.mp3()
        val ids = (0..100).map { tree.putAudio("batch-$it.mp3", bytes, "audio/mpeg") }
        scan(*ids.toTypedArray())
        val originalOverview = library.overview()
        val runtime = FileOperationsRuntime(context, library, queues, io, host,
            cancelScan = { }, validateRead = AndroidLocalSources(context, io)::validateRead,
            requireFileMutationReady = { readinessIssue?.let { throw FileOperationException(it) } },
            progressScope = this)
        var origin: LibraryViewToken? = null
        var ownedDraft: FileSelectionDraft? = null
        try {
            runtime.initialize()
            val browse = library.openView()
            origin = browse
            val initial = runtime.openSelectionDraft(browse.viewId)
            ownedDraft = initial
            val firstPage = runtime.selectionDraftPage(initial)
            val secondPage = runtime.selectionDraftPage(initial, after = checkNotNull(firstPage.nextCursor))
            assertEquals(101L, browse.totalCount)
            assertEquals(100, firstPage.tracks.size)
            assertEquals(1, secondPage.tracks.size)
            assertEquals(firstPage.view, secondPage.view)
            assertEquals(browse.revision, initial.view.revision)
            assertEquals(browse.totalCount, initial.view.totalCount)
            val allKeys = (firstPage.tracks + secondPage.tracks).map { it.trackKey }
            assertEquals(101, allKeys.toSet().size)
            val firstTrack = firstPage.tracks.first()
            val lastTrack = secondPage.tracks.single()
            val otherTrack = firstPage.tracks[1]

            val queueView = FrozenQueueView("library-batch-file-queue", browse.revision, 3L)
            val queueRows = listOf(firstTrack, lastTrack, firstTrack).mapIndexed { index, track ->
                QueueEntry("batch-file-instance-$index", track.trackKey, index.toLong(), index.toLong(),
                    track.title, location = checkNotNull(track.location))
            }
            val queueCommit = queues.replace(QueueReplacementRequest(UUID.randomUUID().toString(), null, 0L,
                queueView, mode = QueueMode(repeat = QueueRepeatMode.LIST, cycleLimit = 3)),
                QueuePageSource { offset, limit -> QueueInputPage(queueView, offset, queueRows.drop(offset.toInt()).take(limit)) })
            val originalQueue = queues.saveCheckpoint(queueCommit.snapshot.generationId, queueCommit.snapshot.checkpointRevision,
                QueueCheckpoint(queueRows.last().queueEntryId, 3210L, 1))
            val originalQueueRows = queues.page(originalQueue.generationId, 0L, 100)

            // Runtime owns its noBackup journal and selection lease; the fixture journal is independent.
            val all = runtime.selectAllDraft(initial, true)
            ownedDraft = all
            val cancelledPreview = runtime.prepare(UUID.randomUUID().toString(), all.selection,
                FileOperationCommand.removeFromIndex(), runtime.selectionProducer(all))
            assertEquals(101L, cancelledPreview.selectedCount)
            assertEquals(0L, cancelledPreview.physicalCount)
            val cancelled = runtime.confirm(FileOperationConfirmation(cancelledPreview.operationId, cancelledPreview.binding,
                cancelledPreview.kind, false, false, false))
            assertEquals(FileOperationPhase.CANCELLED, cancelled.phase)
            assertEquals(0L, cancelled.completed)
            assertEquals(101L, cancelled.notExecuted)
            assertEquals(0L, cancelled.failed)
            assertEquals(0L, cancelled.needsRecovery)
            val cancelledFirst = runtime.items(cancelled.operationId)
            val cancelledLast = runtime.items(cancelled.operationId, cancelledFirst.last().ordinal)
            assertEquals(100, cancelledFirst.size)
            assertEquals(1, cancelledLast.size)
            assertEquals(allKeys, (cancelledFirst + cancelledLast).map { it.target.trackKey })
            assertTrue((cancelledFirst + cancelledLast).all { it.phase == FileItemPhase.CANCELLED })
            assertEquals(originalOverview.revision, library.overview().revision)
            assertEquals(101L, library.overview().totalTracks)
            assertTrue(runtime.ignoredTracks().tracks.isEmpty())
            assertEquals(secondPage, runtime.selectionDraftPage(all, after = checkNotNull(firstPage.nextCursor)))
            assertEquals(originalQueue, queues.snapshot())
            assertEquals(originalQueueRows, queues.page(originalQueue.generationId, 0L, 100))
            assertEquals(0, tree.deletes.get())
            for (id in ids) assertArrayEquals(bytes, tree.bytes(id))

            val none = runtime.selectAllDraft(all, false)
            ownedDraft = none
            val firstSelected = runtime.toggleSelectionDraft(none, firstTrack.trackKey)
            ownedDraft = firstSelected
            val selected = runtime.toggleSelectionDraft(firstSelected, lastTrack.trackKey)
            ownedDraft = selected
            val expectedRemoved = listOf(firstTrack.trackKey, lastTrack.trackKey)
            val preview = runtime.prepare(UUID.randomUUID().toString(), selected.selection,
                FileOperationCommand.removeFromIndex(), runtime.selectionProducer(selected))
            assertEquals(2L, preview.selectedCount)
            assertEquals(expectedRemoved, runtime.items(preview.operationId).map { it.target.trackKey })
            val confirmation = FileOperationConfirmation(preview.operationId, preview.binding, preview.kind, true, false, false)
            val completed = runtime.confirm(confirmation)
            assertEquals(FileOperationPhase.COMPLETED, completed.phase)
            assertEquals(2L, completed.completed)
            assertEquals(0L, completed.failed)
            assertEquals(0L, completed.notExecuted)
            assertEquals(0L, completed.needsRecovery)
            assertEquals(99L, library.overview().totalTracks)
            assertEquals(expectedRemoved.toSet(), runtime.ignoredTracks().tracks.map { it.trackKey }.toSet())

            val cleared = runtime.selectAllDraft(selected, false)
            ownedDraft = cleared
            val changed = runtime.toggleSelectionDraft(cleared, otherTrack.trackKey)
            ownedDraft = changed
            assertEquals(1L, changed.selectedCount)
            assertEquals(setOf(otherTrack.trackKey), runtime.selectionMembership(changed, listOf(otherTrack.trackKey)))
            // A new selection cannot change the durable rows bound to an already completed confirmation.
            assertEquals(completed, runtime.confirm(confirmation))
            assertEquals(expectedRemoved, runtime.items(preview.operationId).map { it.target.trackKey })
            val current = library.openView()
            try {
                assertEquals(99L, current.totalCount)
                val remaining = library.page(current).tracks.map { it.trackKey }.toSet()
                assertEquals(allKeys.toSet() - expectedRemoved.toSet(), remaining)
                assertTrue(otherTrack.trackKey in remaining)
            } finally { library.closeView(current.viewId) }
            assertEquals(expectedRemoved.toSet(), runtime.ignoredTracks().tracks.map { it.trackKey }.toSet())
            assertEquals(originalQueue, queues.snapshot())
            assertEquals(originalQueueRows, queues.page(originalQueue.generationId, 0L, 100))
            assertFalse(host.isReserved())
            assertEquals(0, tree.deletes.get())
            assertEquals(0, tree.renames.get())
            for (id in ids) assertArrayEquals(bytes, tree.bytes(id))
        } finally {
            try { ownedDraft?.let { runtime.closeSelectionDraft(it) } }
            finally {
                try { origin?.let { library.closeView(it.viewId) } }
                finally { runtime.closeForOwner() }
            }
        }
    }
}
