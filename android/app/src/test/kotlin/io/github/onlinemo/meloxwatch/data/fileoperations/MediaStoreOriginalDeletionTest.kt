package io.github.onlinemo.meloxwatch.data.fileoperations

import android.app.Activity
import android.content.Intent
import android.os.Build
import androidx.activity.result.IntentSenderRequest
import io.github.onlinemo.meloxwatch.data.local.SourceReadIssue
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.util.ReflectionHelpers

/** Real resolver/Files/Room/journal; scripted system actions are explicit host boundaries. */
class MediaStoreOriginalDeletionTest : MediaStoreDeletionTestFixture() {
    private class Gate(private val action: suspend (FileSystemDeletionRequest) -> FileSystemDeletionOutcome) : FileSystemDeletionGate {
        val requests = ArrayList<FileSystemDeletionRequest>()
        override suspend fun confirm(request: FileSystemDeletionRequest, beforeLaunch: suspend () -> Unit,
            onReturned: suspend (FileSystemDeletionOutcome) -> Unit) {
            requests += request
            beforeLaunch()
            onReturned(action(request))
        }
    }

    @Test(timeout = 30_000L) fun api30ObservesActualRemovalAndNeverConvertsResultOkIntoAnUnverifiedDelete() = runBlocking {
        media.put(1L); media.put(2L); scanMedia(1L, 2L)
        val deletedAliasId = checkNotNull(database.libraryDao().alias(source.spec.sourceId, objectId(1L))).aliasId
        val retainedAliasId = checkNotNull(database.libraryDao().alias(source.spec.sourceId, objectId(2L))).aliasId
        val before = library.overview()
        assertEquals(2L, before.totalTracks)
        assertEquals(2L, before.availableTracks)
        val other = Files.readAllBytes(media.file(2L).toPath())
        val unchanged = Gate { FileSystemDeletionOutcome(true, false) }
        val port = mediaRepository(unchanged)
        val preview = prepare(port, selected(objectId(1L)), FileOperationCommand.deleteOriginal())
        expectSuspendIssue(FileOperationIssue.RECOVERY_REQUIRED) { port.confirm(confirmation(preview)) }
        assertEquals(0L, port.readProgress(preview.operationId).completed)
        assertTrue(media.file(1L).exists())
        assertEquals(2L, library.overview().availableTracks)
        assertNull(checkNotNull(database.libraryDao().currentAlias(deletedAliasId)).readIssue)
        val accepted = Gate { media.systemDelete(1L); FileSystemDeletionOutcome(true, false) }
        val result = mediaRepository(accepted).retry(confirmation(preview))
        assertEquals(FileOperationPhase.COMPLETED, result.phase)
        assertEquals(1L, result.completed)
        assertNotEquals(unchanged.requests.single().ticket.attemptId, accepted.requests.single().ticket.attemptId)
        assertEquals(0, media.appDeletes)
        assertEquals(1, media.systemDeletes)
        assertEquals(2, media.requested.size)
        assertFalse(media.file(1L).exists())
        assertArrayEquals(other, Files.readAllBytes(media.file(2L).toPath()))
        // 保留缺失曲目及原因；物理删除只使该位置不可用，总数不能代替可用数。
        val after = library.overview()
        assertEquals(2L, after.totalTracks)
        assertEquals(1L, after.availableTracks)
        assertEquals(SourceReadIssue.FILE_MISSING.name, checkNotNull(database.libraryDao().currentAlias(deletedAliasId)).readIssue)
        assertNull(checkNotNull(database.libraryDao().currentAlias(retainedAliasId)).readIssue)
    }

    @Test(timeout = 30_000L) fun api29RetriesTheExactGrantedObjectOnceAndDoesNotContinueRetiredAuthorization() = runBlocking {
        // SDK29 control flow runs on the pinned SDK30 host, not an API29 OS permission grant.
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 29)
        try {
            media.put(1L); media.put(2L); media.needsAuthorization = true; scanMedia(1L, 2L)
            val grant = Gate { assertEquals(FileSystemDeletionMode.AUTHORIZE_RETRY, it.ticket.mode)
                media.authorized = true; FileSystemDeletionOutcome(true, false) }
            val port = mediaRepository(grant)
            val preview = prepare(port, selected(objectId(1L)), FileOperationCommand.deleteOriginal())
            assertEquals(FileOperationPhase.COMPLETED, port.confirm(confirmation(preview)).phase)
            assertEquals(2, media.appDeletes)
            media.authorized = false
            val retired = Gate { media.authorized = true; FileSystemDeletionOutcome(true, true) }
            val retiredPort = mediaRepository(retired)
            val second = prepare(retiredPort, selected(objectId(2L)), FileOperationCommand.deleteOriginal())
            try { retiredPort.confirm(confirmation(second)) } catch (_: CancellationException) { }
            assertTrue(media.file(2L).exists())
            assertEquals(3, media.appDeletes)
            assertEquals(0L, retiredPort.readProgress(second.operationId).completed)
            assertTrue(media.requested.isEmpty())
        } finally { ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 30) }
    }

    @Test(timeout = 30_000L) fun cancellationAndOldTicketsLeaveTheOriginalAndIndexIntact() = runBlocking {
        media.put(1L); scanMedia(1L)
        val bytes = Files.readAllBytes(media.file(1L).toPath())
        val gate = Gate { FileSystemDeletionOutcome(false, false) }
        val port = mediaRepository(gate)
        val preview = prepare(port, selected(objectId(1L)), FileOperationCommand.deleteOriginal())
        try { port.confirm(confirmation(preview)) } catch (_: CancellationException) { }
        val ticket = gate.requests.single().ticket.copy(state = FileSystemDeletionState.ACCEPTED)
        expectSuspendIssue(FileOperationIssue.CONFIRMATION_REQUIRED) {
            port.coordinateSystemDeletionResult(ticket.copy(attemptId = UUID.randomUUID().toString()))
        }
        expectSuspendIssue(FileOperationIssue.CONFIRMATION_REQUIRED) { port.coordinateSystemDeletionResult(ticket) }
        assertEquals(0L, port.readProgress(preview.operationId).completed)
        assertEquals(1L, library.overview().totalTracks)
        assertArrayEquals(bytes, Files.readAllBytes(media.file(1L).toPath()))
        assertEquals(0, media.appDeletes)
        assertEquals(0, media.systemDeletes)
    }

    @Test(timeout = 30_000L) fun replacingTheObjectWithEqualBytesBlocksTheAuthorizationRetry() = runBlocking {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 29)
        try {
            media.put(1L); media.needsAuthorization = true; scanMedia(1L)
            val replacement = Gate {
                val staged = Files.createTempFile(media.root.toPath(), "replacement", ".audio")
                Files.copy(media.file(1L).toPath(), staged, StandardCopyOption.REPLACE_EXISTING)
                Files.move(staged, media.file(1L).toPath(), StandardCopyOption.REPLACE_EXISTING)
                media.authorized = true
                FileSystemDeletionOutcome(true, false)
            }
            val port = mediaRepository(replacement)
            val preview = prepare(port, selected(objectId(1L)), FileOperationCommand.deleteOriginal())
            assertEquals(0L, port.confirm(confirmation(preview)).completed)
            assertTrue(media.file(1L).exists())
            assertEquals(1, media.appDeletes)
        } finally { ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 30) }
    }

    @Test(timeout = 30_000L) fun partialBatchReportsOnlyItsSelectedObjectsAndRetainsTheMutationFenceDuringConfirmation() = runBlocking {
        media.put(1L); media.put(2L); media.put(3L); scanMedia(1L, 2L, 3L)
        val selection = FileSelectionToken("media-batch-fixture", library.overview().revision, 2L)
        val tracks = listOf(selected(objectId(1L)), selected(objectId(2L)))
        var prompts = 0
        val gate = Gate {
            assertTrue(io.read { journal.hasPendingSource(source.spec.sourceId) })
            expectSuspendIssue(FileOperationIssue.BUSY) { guard.originalMutation { error("Cannot enter") } }
            prompts++
            if (prompts == 1) { media.systemDelete(1L); FileSystemDeletionOutcome(true, false) }
            else FileSystemDeletionOutcome(false, false)
        }
        val port = mediaRepository(gate)
        val preview = port.prepare(UUID.randomUUID().toString(), selection, FileOperationCommand.deleteOriginal(),
            FileSelectionPageSource { offset, _ -> FileSelectionPage(selection, offset, tracks, true) })
        try { port.confirm(confirmation(preview)) } catch (_: CancellationException) { }
        val result = port.readProgress(preview.operationId)
        assertEquals(1L, result.completed)
        assertEquals(1L, result.notExecuted)
        assertFalse(media.file(1L).exists())
        assertTrue(media.file(2L).exists())
        assertTrue(media.file(3L).exists())
        assertEquals(0, media.appDeletes)
    }

    @Test(timeout = 30_000L) fun receivedReceiptSurvivesAJournalWriteFailureAndRecoveryDoesNotReplayAuthorization() = runBlocking {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 29)
        try {
            media.put(1L); media.needsAuthorization = true; scanMedia(1L)
            var failReceiptWrite = true
            // One journal-write fault is explicit injection, not an observed disk-full condition.
            val failing = object : FileOperationJournal by journal {
                override fun updateItem(item: FileOperationItem) {
                    if (failReceiptWrite && item.artifacts.systemDeletion?.state == FileSystemDeletionState.ACCEPTED) {
                        failReceiptWrite = false
                        throw FileOperationException(FileOperationIssue.STORAGE_FULL)
                    }
                    journal.updateItem(item)
                }
            }
            val owner = FileSystemDeletionOwner()
            val controller = Robolectric.buildActivity(FixtureDeletionRegistryActivity::class.java).setup()
            val activity = controller.get().also { it.owner = owner }
            val launchCompleted = CompletableDeferred<Unit>()
            activity.callerPresentation = owner.bindPresentation(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), { true }) { pending ->
                activity.ticket = owner.savedTicket()
                activity.launcher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                launchCompleted.complete(Unit)
            }
            val port = mediaRepository(owner, failing)
            val preview = prepare(port, selected(objectId(1L)), FileOperationCommand.deleteOriginal())
            val command = launch(Dispatchers.Main.immediate) {
                expectSuspendIssue(FileOperationIssue.STORAGE_FULL) { port.confirm(confirmation(preview)) }
            }
            withTimeout(5_000L) { launchCompleted.await() }
            val started = checkNotNull(Shadows.shadowOf(activity).lastIntentSenderRequest)
            media.authorized = true
            assertTrue(activity.activityResultRegistry.dispatchResult(started.requestCode, Activity.RESULT_OK, Intent()))
            withTimeout(5_000L) { command.join() }
            val restored = FileSystemDeletionOwner()
            restored.restoreSavedTicket(owner.savedTicket())
            val receipt = checkNotNull(restored.pendingReceipt())
            mediaRepository(UnavailableFileSystemDeletionGate).coordinateSystemDeletionResult(receipt)
            restored.acknowledgeReceipt(receipt)
            assertEquals(1, media.appDeletes)
            assertTrue(media.requested.isEmpty())
            assertTrue(media.file(1L).exists())
            assertEquals(1L, library.overview().totalTracks)
            assertEquals(0L, port.readProgress(preview.operationId).completed)
            controller.close()
        } finally { ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 30) }
    }
}
