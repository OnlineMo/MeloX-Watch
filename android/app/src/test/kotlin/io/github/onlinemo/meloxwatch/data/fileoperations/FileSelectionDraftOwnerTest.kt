package io.github.onlinemo.meloxwatch.data.fileoperations

import io.github.onlinemo.meloxwatch.data.fileoperations.fixture.AudioWriteFixtures
import io.github.onlinemo.meloxwatch.model.TrackKey
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileSelectionDraftOwnerTest : FileOperationRoomTestFixture() {
    @Test fun crossPageSelectionAndSelectAllReuseTheOneActualQueueViewLease() = runBlocking {
        val ids = (0..200).map { tree.putAudio("$it.mp3", AudioWriteFixtures.mp3(), "audio/mpeg") }
        scan(*ids.toTypedArray())
        val uiView = library.openView()
        val owner = FileSelectionDraftOwner(library, journal, io)
        var draft = owner.open(uiView.viewId)
        try {
            val firstPage = owner.page(draft)
            val nextPage = owner.page(draft, after = checkNotNull(firstPage.nextCursor))
            val returned = owner.page(draft, before = checkNotNull(nextPage.previousCursor))
            assertEquals(firstPage.view, returned.view)
            assertEquals(firstPage.tracks.map { it.trackKey }, returned.tracks.map { it.trackKey })
            assertEquals(100, returned.tracks.size)
            val first = selected(ids.first())
            val last = selected(ids.last())
            draft = owner.toggle(draft, first.trackKey)
            draft = owner.toggle(draft, last.trackKey)
            assertEquals(setOf(first.trackKey, last.trackKey), owner.membership(draft, listOf(first.trackKey, last.trackKey)))
            draft = owner.selectAll(draft, true)
            draft = owner.toggle(draft, last.trackKey)
            assertEquals(200L, draft.selectedCount)
            val producer = owner.producer(draft)
            try {
                var offset = 0L
                val observed = HashSet<TrackKey>()
                while (offset < draft.selectedCount) {
                    val page = producer.read(offset, 100)
                    assertEquals(draft.selection, page.selection)
                    assertTrue(page.tracks.size in 1..100)
                    observed += page.tracks.map { it.trackKey }
                    offset += page.tracks.size
                    assertEquals(offset == draft.selectedCount, page.complete)
                }
                assertEquals(200, observed.size)
                assertTrue(first.trackKey in observed)
                assertFalse(last.trackKey in observed)
            } finally { producer.close() }
            assertTrue(owner.membership(draft, listOf(first.trackKey)).isNotEmpty())
        } finally {
            owner.close(draft)
            library.closeView(uiView.viewId)
        }
        assertEquals(null, io.read { journal.selectionDraft(draft.draftId) })
    }

    @Test fun wholeListDefaultSelectionDoesNotMaterializeTwentyThousandAndOneDraftRows() = runBlocking {
        val initial = FileSelectionDraft(java.util.UUID.randomUUID().toString(), FileSelectionToken("full-draft-view", 1L, 20_001L))
        val selected = io.read {
            journal.createSelectionDraft(initial)
            journal.selectAllDraft(initial.draftId, initial.revision, true)
        }
        assertTrue(selected.allSelected)
        assertEquals(20_001L, selected.selectedCount)
        assertEquals(0L, io.read { draftRows(selected.draftId) })
        val tail = TrackKey(TrackKey.LOCAL_PROVIDER, "tail-20000")
        val excluded = io.read { journal.toggleSelectionDraft(initial.draftId, selected.revision, FileSelectedTrack(tail, null, null)) }
        assertEquals(20_000L, excluded.selectedCount)
        assertEquals(1L, io.read { draftRows(selected.draftId) })
        assertEquals(setOf(tail), io.read { journal.draftExceptions(initial.draftId, excluded.revision, listOf(tail)) })
        val reselected = io.read { journal.toggleSelectionDraft(initial.draftId, excluded.revision, FileSelectedTrack(tail, null, null)) }
        assertEquals(20_001L, reselected.selectedCount)
        assertEquals(1L, io.read { draftRows(reselected.draftId) })
        assertTrue(io.read { journal.draftExceptions(reselected.draftId, reselected.revision, listOf(tail)) }.isEmpty())
        assertEquals(setOf(tail), io.read { journal.draftBaseOmissions(reselected.draftId, reselected.revision, listOf(tail)) })
        assertEquals(listOf(tail), io.read { journal.selectedDraftTailPage(reselected.draftId, reselected.revision, null) }.map { it.selected.trackKey })
        io.read { journal.retireSelectionDraft(initial.draftId) }
    }

    @Test fun reselectedWholeListTracksAppendInSelectionOrderAcrossPagesAndSubsetOrderIsPreserved() = runBlocking {
        val ids = (0..2).map { tree.putAudio("selection-$it.mp3", AudioWriteFixtures.mp3(), "audio/mpeg") }
        scan(*ids.toTypedArray())
        val uiView = library.openView()
        val original = library.page(uiView, null, 3).tracks.map { it.trackKey }
        val owner = FileSelectionDraftOwner(library, journal, io)
        var draft = owner.open(uiView.viewId)
        try {
            draft = owner.selectAll(draft, true)
            for (key in original.take(2)) {
                draft = owner.toggle(draft, key)
                draft = owner.toggle(draft, key)
            }
            assertEquals(3L, draft.selectedCount)
            assertEquals(original.toSet(), owner.membership(draft, original))
            val expected = listOf(original[2], original[0], original[1])
            val producer = owner.producer(draft)
            try {
                val first = producer.read(0L, 2)
                assertEquals(expected.take(2), first.tracks.map { it.trackKey })
                assertFalse(first.complete)
                val last = producer.read(2L, 2)
                assertEquals(expected.drop(2), last.tracks.map { it.trackKey })
                assertTrue(last.complete)
            } finally { producer.close() }
            val replay = owner.producer(draft)
            try { assertEquals(expected, replay.read(0L, 3).tracks.map { it.trackKey }) }
            finally { replay.close() }

            draft = owner.toggle(draft, original[0])
            assertEquals(setOf(original[1], original[2]), owner.membership(draft, original))
            draft = owner.toggle(draft, original[0])
            val changed = owner.producer(draft)
            try { assertEquals(listOf(original[2], original[1], original[0]), changed.read(0L, 3).tracks.map { it.trackKey }) }
            finally { changed.close() }

            draft = owner.selectAll(draft, false)
            draft = owner.toggle(draft, original[1])
            draft = owner.toggle(draft, original[0])
            draft = owner.toggle(draft, original[1])
            draft = owner.toggle(draft, original[1])
            val subset = owner.producer(draft)
            try { assertEquals(listOf(original[0], original[1]), subset.read(0L, 2).tracks.map { it.trackKey }) }
            finally { subset.close() }
        } finally {
            owner.close(draft)
            library.closeView(uiView.viewId)
        }
    }

    @Test fun cancelledReadRetirementDoesNotWaitForAnUnrelatedReadBeforeRetryableDraftClose() = runBlocking {
        val id = tree.putAudio("retirement.mp3", AudioWriteFixtures.mp3(), "audio/mpeg")
        scan(id)
        val uiView = library.openView()
        val key = library.page(uiView, null, 1).tracks.single().trackKey
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CountDownLatch(1)
        val otherEntered = CompletableDeferred<Unit>()
        val releaseOther = CountDownLatch(1)
        val blockingJournal = object : FileOperationJournal by journal {
            override fun draftExceptions(draftId: String, expectedRevision: Long, keys: List<TrackKey>): Set<TrackKey> {
                firstEntered.complete(Unit)
                check(releaseFirst.await(10, TimeUnit.SECONDS))
                return journal.draftExceptions(draftId, expectedRevision, keys)
            }
        }
        val owner = FileSelectionDraftOwner(library, blockingJournal, io)
        val draft = owner.open(uiView.viewId)
        val retirement = io.trackReads()
        val cancelledRead = async(Dispatchers.Default + retirement) { owner.membership(draft, listOf(key)) }
        try {
            withTimeout(5_000) { firstEntered.await() }
            cancelledRead.cancelAndJoin()
            val firstRetired = async(start = CoroutineStart.UNDISPATCHED) { retirement.awaitRetired() }
            assertFalse(firstRetired.isCompleted)
            releaseFirst.countDown()
            withTimeout(5_000) { firstRetired.await() }

            val unrelatedRead = async(Dispatchers.Default) {
                io.read {
                    otherEntered.complete(Unit)
                    check(releaseOther.await(10, TimeUnit.SECONDS))
                }
            }
            try {
                withTimeout(5_000) { otherEntered.await() }
                val closeAttempt = async { runCatching { owner.close(draft) } }
                try {
                    // 独立await保留清理机会，即使错误实现进入NonCancellable的全局idle等待。
                    val failure = withTimeout(5_000) { closeAttempt.await() }.exceptionOrNull()
                    assertTrue(failure is FileOperationException)
                    assertEquals(FileOperationIssue.BUSY, (failure as FileOperationException).issue)
                    assertFalse(unrelatedRead.isCompleted)
                    releaseOther.countDown()
                    withTimeout(5_000) { unrelatedRead.await() }
                    assertEquals(draft, io.read { journal.selectionDraft(draft.draftId) })
                    assertEquals(listOf(key), owner.page(draft).tracks.map { it.trackKey })
                    owner.close(draft)
                    assertEquals(null, io.read { journal.selectionDraft(draft.draftId) })
                } finally {
                    releaseOther.countDown()
                    closeAttempt.cancelAndJoin()
                }
            } finally {
                releaseOther.countDown()
                unrelatedRead.cancelAndJoin()
            }
        } finally {
            releaseFirst.countDown()
            releaseOther.countDown()
            cancelledRead.cancelAndJoin()
            withTimeout(5_000) { io.awaitIdle() }
            owner.close(draft)
            library.closeView(uiView.viewId)
        }
    }

    private fun draftRows(id: String): Long = BundledSQLiteDriver().open(File(temporaryFolder.root, "file-operation-journal.db").absolutePath).use { connection ->
        connection.prepare("SELECT COUNT(*) FROM file_draft_tracks WHERE draftId=?").use { query ->
            query.bindText(1, id)
            check(query.step())
            query.getLong(0)
        }
    }
}
