package io.github.onlinemo.meloxwatch.ui.playlists

import io.github.onlinemo.meloxwatch.data.playlists.PlaylistException
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistIssue
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistQueueAvailability
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistReferenceHistoryCursor
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistReferenceHistoryRecord
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 界面意图、确认和任务时序；Room持久回执另由生产数据库测试覆盖。 */
class PlaylistEntryReferenceUndoViewModelTest {
    @Test(timeout = 30_000L)
    fun renderedUndoRejectsRetiredCallbacksAndRetryAndChooserWaitForTheOriginalTaskToExit() = runBlocking {
        val fixture = PlaylistEntryTestFixture(this)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val retirementEntered = CompletableDeferred<Unit>()
        val retirementRelease = CompletableDeferred<Unit>()
        val libraryEntered = CompletableDeferred<Unit>()
        val libraryRelease = CompletableDeferred<Unit>()
        var retiredUndoJob: Job? = null
        var recreated: PlaylistEntryViewModel? = null
        try {
            val normalMap = fixture.ui.ports.mapRows
            fixture.ui.ports.mapRows = { rows -> normalMap(rows).map { it.copy(availability = PlaylistQueueAvailability.MISSING) } }
            fixture.ui.showDetails()
            val queueBefore = fixture.queues.current()
            fixture.entry.onVisible(PlaylistEntrySurface.PLAYLISTS)
            val snapshot = checkNotNull(fixture.ui.ports.playlists.detail.value)
            val member = fixture.ui.ports.playlists.memberAt(0L)
            val record = PlaylistReferenceHistoryRecord("accepted-reference-repair", member.memberId, member.ordinal,
                snapshot.revision, "Original missing title", "Associated title", null, null)
            fixture.recovery.historyRecords.add(record)
            fixture.recovery.historyNextCursor = PlaylistReferenceHistoryCursor(record.appliedRevision, record.operationId)
            fixture.entry.openReferenceHistory()
            val historyA = checkNotNull(fixture.await { it.referenceHistory?.records == listOf(record) && !it.loading }.referencePageBinding)
            fixture.entry.previewReferenceUndo(historyA, record)
            val undoA = checkNotNull(fixture.await { it.referenceUndoPreview != null && !it.loading }.referencePageBinding)
            fixture.entry.confirmReferenceUndo(undoA)
            assertTrue(fixture.recovery.undoConfirmations.isEmpty())
            fixture.entry.confirmReferenceUndoChoice(undoA, true)
            fixture.entry.cancelReferenceUndo(undoA)
            assertEquals(PlaylistPickerScreen.REFERENCE_HISTORY, fixture.entry.uiState.value.screen)
            assertNull(fixture.entry.uiState.value.referenceUndoPreview)
            assertTrue(fixture.recovery.undoConfirmations.isEmpty())
            fixture.entry.closeReferenceHistory(checkNotNull(fixture.entry.uiState.value.referencePageBinding))
            fixture.entry.openReferenceHistory()
            val historyB = checkNotNull(fixture.await { it.referenceHistory?.records == listOf(record) && !it.loading }.referencePageBinding)
            val readsBeforeOldCallbacks = fixture.recovery.historyCalls.size
            val previewsBeforeOldCallbacks = fixture.recovery.undoPreviews.size
            fixture.entry.firstReferenceHistory(historyA)
            fixture.entry.nextReferenceHistory(historyA)
            fixture.entry.previewReferenceUndo(historyA, record)
            fixture.entry.retryReferencePage(historyA)
            fixture.entry.closeReferenceHistory(historyA)
            assertEquals(historyB, fixture.entry.uiState.value.referencePageBinding)
            assertEquals(readsBeforeOldCallbacks, fixture.recovery.historyCalls.size)
            assertEquals(previewsBeforeOldCallbacks, fixture.recovery.undoPreviews.size)
            fixture.entry.previewReferenceUndo(historyB, record)
            val undoB = checkNotNull(fixture.await { it.referenceUndoPreview != null && !it.loading }.referencePageBinding)
            assertEquals(undoA.preview, undoB.preview)
            assertNotEquals(undoA.generation, undoB.generation)
            fixture.entry.confirmReferenceUndoChoice(undoA, true)
            fixture.entry.confirmReferenceUndo(undoA)
            fixture.entry.cancelReferenceUndo(undoA)
            fixture.entry.firstReferenceHistory(undoA)
            fixture.entry.retryReferencePage(undoA)
            fixture.entry.closeReferenceHistory(historyA)
            assertEquals(undoB, fixture.entry.uiState.value.referencePageBinding)
            assertFalse(fixture.entry.uiState.value.referenceUndoConfirmed)
            assertTrue(fixture.recovery.undoConfirmations.isEmpty())
            assertEquals(readsBeforeOldCallbacks, fixture.recovery.historyCalls.size)
            val normalConfirm = fixture.recovery.undoConfirm
            fixture.recovery.undoConfirm = { _, _ ->
                entered.complete(Unit)
                release.await()
                throw PlaylistException(PlaylistIssue.STORAGE_UNAVAILABLE)
            }
            fixture.entry.confirmReferenceUndoChoice(undoB, true)
            fixture.entry.confirmReferenceUndo(undoB)
            withTimeout(5_000L) { entered.await() }
            fixture.entry.confirmReferenceUndo(checkNotNull(fixture.entry.uiState.value.referencePageBinding))
            assertEquals(1, fixture.recovery.undoConfirmations.size)
            release.complete(Unit)
            fixture.await { it.issue == PlaylistUiIssue.STORAGE_UNAVAILABLE && !it.saving }
            fixture.recovery.undoConfirm = normalConfirm
            val retryBinding = checkNotNull(fixture.entry.uiState.value.referencePageBinding)
            fixture.entry.retryReferencePage(retryBinding)
            fixture.await { it.notice == PlaylistEntryNotice.REFERENCE_RESTORED &&
                it.referenceHistory?.records?.singleOrNull()?.undone == true && !it.saving }
            assertEquals(2, fixture.recovery.undoConfirmations.size)
            assertEquals(fixture.recovery.undoConfirmations[0], fixture.recovery.undoConfirmations[1])
            assertTrue(fixture.library.locateCalls.isEmpty())
            fixture.ui.await { it.view != null && it.canUseView && !it.loading }
            val nextMember = fixture.ui.ports.playlists.memberAt(1L)
            val nextRecord = record.copy(operationId = "later-accepted-reference-repair", memberId = nextMember.memberId,
                ordinal = nextMember.ordinal, appliedRevision = checkNotNull(fixture.ui.ports.playlists.detail.value).revision)
            fixture.recovery.historyRecords.add(nextRecord)
            fixture.entry.firstReferenceHistory(checkNotNull(fixture.entry.uiState.value.referencePageBinding))
            val pendingHistory = checkNotNull(fixture.await { it.referenceHistory?.records?.contains(nextRecord) == true &&
                !it.loading }.referencePageBinding)
            fixture.ui.model.selectMember(fixture.ui.model.uiState.value.rows.first())
            val target = checkNotNull(fixture.ui.model.recoveryTarget(PlaylistRecoveryAction.REASSOCIATE))
            fixture.entry.previewReferenceUndo(pendingHistory, nextRecord)
            val pendingUndo = checkNotNull(fixture.await { it.referenceUndoPreview?.originalOperationId == nextRecord.operationId &&
                !it.loading }.referencePageBinding)
            fixture.recovery.undoConfirm = { _, _ ->
                retiredUndoJob = checkNotNull(currentCoroutineContext()[Job])
                withContext(NonCancellable) {
                    retirementEntered.complete(Unit)
                    retirementRelease.await()
                    throw PlaylistException(PlaylistIssue.STORAGE_UNAVAILABLE)
                }
            }
            fixture.entry.confirmReferenceUndoChoice(pendingUndo, true)
            fixture.entry.confirmReferenceUndo(pendingUndo)
            withTimeout(5_000L) { retirementEntered.await() }
            val retired = checkNotNull(retiredUndoJob)
            val readsBeforeRetirement = fixture.library.openViewCalls
            fixture.library.beforeOpenView = {
                assertTrue("Library admission requires the cancelled reference task to finish", retired.isCompleted)
                libraryEntered.complete(Unit)
                libraryRelease.await()
            }
            fixture.entry.onHidden()
            assertFalse(retired.isActive)
            assertFalse(retired.isCompleted)
            fixture.entry.onVisible(PlaylistEntrySurface.PLAYLISTS)
            val pickerScope = checkNotNull(fixture.scope.coroutineContext[Job])
            val jobsBeforeWaiter = pickerScope.children.toSet()
            val historyReadsBeforeWaiter = fixture.recovery.historyCalls.size
            fixture.entry.openReferenceHistory()
            val historyWaiter = (pickerScope.children.toSet() - jobsBeforeWaiter).single()
            val waitingHistory = checkNotNull(fixture.entry.uiState.value.referencePageBinding)
            assertTrue(fixture.entry.uiState.value.loading)
            yield()
            assertEquals(historyReadsBeforeWaiter, fixture.recovery.historyCalls.size)
            fixture.entry.closeReferenceHistory(waitingHistory)
            withTimeout(5_000L) { historyWaiter.join() }
            assertTrue(historyWaiter.isCancelled && historyWaiter.isCompleted)
            assertFalse(retired.isCompleted)
            fixture.entry.recover(target)
            assertEquals(PlaylistPickerScreen.REPLACEMENT, fixture.entry.uiState.value.screen)
            assertEquals(readsBeforeRetirement, fixture.library.openViewCalls)
            assertFalse(libraryEntered.isCompleted)
            retirementRelease.complete(Unit)
            withTimeout(5_000L) { libraryEntered.await() }
            assertTrue(retired.isCompleted)
            assertEquals(readsBeforeRetirement + 1, fixture.library.openViewCalls)
            libraryRelease.complete(Unit)
            fixture.await { it.screen == PlaylistPickerScreen.REPLACEMENT && it.replacements != null && !it.loading }
            assertNull(fixture.entry.uiState.value.issue)
            assertEquals(queueBefore, fixture.queues.state.value)
            assertTrue(fixture.documents.registered.isEmpty())
            fixture.entry.onHidden()
            val fresh = PlaylistEntryViewModel(fixture.ui.model, fixture.ui.ports.playlists, fixture.library,
                fixture.queues, fixture.documents, fixture.recovery, fixture.scope, closeLibraryView = fixture.library::closeView)
            recreated = fresh
            fresh.onVisible(PlaylistEntrySurface.PLAYLISTS)
            fresh.openReferenceHistory()
            val history = withTimeout(5_000L) { fresh.uiState.first { it.referenceHistory != null && !it.loading } }
            assertTrue(checkNotNull(history.referenceHistory).records.single { it.operationId == record.operationId }.undone)
            assertNull(history.referenceUndoPreview)
            assertFalse(history.referenceUndoConfirmed)
            assertEquals(3, fixture.recovery.undoConfirmations.size)
        } finally {
            release.complete(Unit)
            retirementRelease.complete(Unit)
            libraryRelease.complete(Unit)
            recreated?.onHidden()
            fixture.close()
        }
    }
}
