package io.github.onlinemo.meloxwatch.data.fileoperations

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.result.IntentSenderRequest
import io.github.onlinemo.meloxwatch.data.local.AndroidLocalSources
import io.github.onlinemo.meloxwatch.data.local.LocalProviderIo
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows

/** Real Runtime/registry lifecycle and read admission; result delivery/decoder sound remain device gates. */
class FileSystemDeletionCallerExitTest : MediaStoreDeletionTestFixture() {
    /** One real admitted journal worker is paused; its continuation and guard remain owned. */
    private class PausedProviderDispatcher : CoroutineDispatcher() {
        private val pauseNext = AtomicBoolean(false)
        private var worker: Pair<CoroutineContext, Runnable>? = null
        val held = CompletableDeferred<Unit>()
        fun pauseOnce() { check(pauseNext.compareAndSet(false, true)) }
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (pauseNext.getAndSet(false)) {
                worker = context to block
                held.complete(Unit)
            } else Dispatchers.IO.dispatch(context, block)
        }
        fun resumeWorker() {
            val pending = checkNotNull(worker)
            worker = null
            Dispatchers.IO.dispatch(pending.first, pending.second)
        }
    }

    @Test(timeout = 30_000L) fun callerLossWithoutAReceiptReleasesTheJobAndIsolatesOnlyTheExactTargetUntilARealReturn() = runBlocking {
        media.put(1L); media.put(2L); scanMedia(1L)
        val chosen = selected(objectId(1L))
        val originalSource = source.spec.sourceId
        scanMedia(2L, sourceId = "independent-media-delete-fixture")
        val independentChosen = selected(objectId(2L))
        val dispatcher = PausedProviderDispatcher()
        val runtimeIo = LocalProviderIo(dispatcher)
        var runtime = FileOperationsRuntime(context, library, queues, runtimeIo, host, cancelScan = { },
            validateRead = AndroidLocalSources(context, runtimeIo)::validateRead,
            requireFileMutationReady = { readinessIssue?.let { throw FileOperationException(it) } })
        runtime.initialize()
        val owner = runtime.systemDeletion
        val first = Robolectric.buildActivity(FixtureDeletionRegistryActivity::class.java).setup()
        val old = first.get().also { it.owner = owner }
        old.resultHandler = { ticket, code -> runtime.systemDeletionReturned(ticket, code); Unit }
        val firstLaunchCompleted = CompletableDeferred<Unit>()
        old.callerPresentation = owner.bindPresentation(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), { true }) { pending ->
            old.ticket = owner.savedTicket()
            old.launcher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
            firstLaunchCompleted.complete(Unit)
        }
        val selection = FileSelectionToken("caller-exit-fixture", library.overview().revision, 1L)
        val preview = runtime.prepare(UUID.randomUUID().toString(), selection, FileOperationCommand.deleteOriginal(),
            FileSelectionPageSource { offset, _ -> FileSelectionPage(selection, offset, listOf(chosen), true) })
        val command = launch(Dispatchers.Main.immediate) {
            try { runtime.confirm(confirmation(preview)) } catch (_: CancellationException) { }
        }
        withTimeout(5_000L) { firstLaunchCompleted.await() }
        val started = checkNotNull(Shadows.shadowOf(old).lastIntentSenderRequest)
        assertTrue(host.isReserved())
        assertFalse(command.isCompleted)
        val saved = Bundle()
        // The caller finishes with no dispatchResult and no substituted RESULT_CANCELED/OK.
        old.finish()
        command.cancel()
        dispatcher.pauseOnce()
        first.pause().stop().saveInstanceState(saved).destroy()
        withTimeout(5_000L) { dispatcher.held.await() }
        assertTrue(host.isReserved())
        assertFalse(command.isCompleted)
        assertEquals(FileSystemDeletionState.CALLER_LOST, owner.pendingReceipt()?.state)
        // Production registry clearing is reused while the original journal worker has not retired.
        val second = Robolectric.buildActivity(FixtureDeletionRegistryActivity::class.java).create(saved).start().resume().visible()
        val current = second.get().also { it.owner = owner }
        var resultTask: Job? = null
        current.resultHandler = { ticket, code -> resultTask = runtime.systemDeletionReturned(ticket, code) }
        current.callerPresentation = owner.bindPresentation(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), { true }) {
            error("An unknown old request cannot be relaunched")
        }
        assertNull(Shadows.shadowOf(current).lastIntentSenderRequest)
        assertTrue(owner.awaitingPlatformResult)
        assertTrue(current.activityResultRegistry.dispatchResult(started.requestCode, Activity.RESULT_CANCELED, Intent()))
        assertEquals(FileSystemDeletionState.REJECTED, owner.pendingReceipt()?.state)
        assertFalse(checkNotNull(resultTask).isCompleted)
        dispatcher.resumeWorker()
        withTimeout(5_000L) { command.join(); checkNotNull(resultTask).join() }
        assertFalse(host.isReserved())
        assertNull(owner.pendingReceipt())
        assertTrue(media.file(1L).exists())
        assertEquals(1, media.requested.size)
        assertEquals(0, media.appDeletes)
        second.close()

        // Another caller exits without a result. Runtime is reconstructed solely from its private journal.
        val third = Robolectric.buildActivity(FixtureDeletionRegistryActivity::class.java).setup()
        val leaving = third.get().also { it.owner = owner }
        leaving.resultHandler = { ticket, code -> runtime.systemDeletionReturned(ticket, code); Unit }
        val leavingLaunchCompleted = CompletableDeferred<Unit>()
        leaving.callerPresentation = owner.bindPresentation(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), { true }) { pending ->
            leaving.ticket = owner.savedTicket()
            leaving.launcher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
            leavingLaunchCompleted.complete(Unit)
        }
        val retrySelection = FileSelectionToken("caller-lost-journal-fixture", library.overview().revision, 1L)
        val waiting = runtime.prepare(UUID.randomUUID().toString(), retrySelection, FileOperationCommand.deleteOriginal(),
            FileSelectionPageSource { offset, _ -> FileSelectionPage(retrySelection, offset, listOf(chosen), true) })
        val waitingCommand = launch(Dispatchers.Main.immediate) {
            try { runtime.confirm(confirmation(waiting)) } catch (_: CancellationException) { }
        }
        withTimeout(5_000L) { leavingLaunchCompleted.await() }
        val unresolvedRequest = checkNotNull(Shadows.shadowOf(leaving).lastIntentSenderRequest)
        val unresolvedSaved = Bundle()
        media.permissionDenied = true
        leaving.finish()
        waitingCommand.cancel()
        third.pause().stop().saveInstanceState(unresolvedSaved).destroy()
        withTimeout(5_000L) { waitingCommand.join() }
        assertFalse(owner.hasLaunchedConfirmation)
        assertFalse(host.isReserved())
        assertEquals(FileOperationPhase.NEEDS_RECOVERY, runtime.readProgress(waiting.operationId).phase)
        assertEquals(0L, runtime.readProgress(waiting.operationId).completed)
        assertEquals(FileOperationIssue.RECOVERY_REQUIRED, runtime.items(waiting.operationId).single().issue)
        media.permissionDenied = false
        runtime.closeForOwner()
        runtime = FileOperationsRuntime(context, library, queues, runtimeIo, host, cancelScan = { },
            validateRead = AndroidLocalSources(context, runtimeIo)::validateRead,
            requireFileMutationReady = { readinessIssue?.let { throw FileOperationException(it) } })
        runtime.initialize()
        val recoveredOwner = runtime.systemDeletion
        assertEquals(FileSystemDeletionState.CALLER_LOST, recoveredOwner.pendingReceipt()?.state)
        assertTrue(runtime.hasPendingSource(originalSource))
        runtime.withExclusiveLibraryMutation(requireNoPending = false) { }
        val original = library.resolveLocalRead(chosen.trackKey, null)
        val independent = library.resolveLocalRead(independentChosen.trackKey, null)
        runtime.assertPlaybackReadable()
        expectSuspendIssue(FileOperationIssue.RECOVERY_REQUIRED) {
            runtime.assertPlaybackTargetReadable(original.location.locationId, original.location.uri)
        }
        runtime.assertPlaybackTargetReadable(independent.location.locationId, independent.location.uri)
        assertTrue(host.mayAllocate())
        context.contentResolver.openFileDescriptor(android.net.Uri.parse(independent.location.uri), "r")!!.use {
            assertTrue(it.fileDescriptor.valid())
        }
        val independentSelection = FileSelectionToken("persistent-ticket-capacity-fixture", library.overview().revision, 1L)
        val independentPreview = runtime.prepare(UUID.randomUUID().toString(), independentSelection, FileOperationCommand.deleteOriginal(),
            FileSelectionPageSource { offset, _ -> FileSelectionPage(independentSelection, offset, listOf(independentChosen), true) })
        expectSuspendIssue(FileOperationIssue.RECOVERY_REQUIRED) { runtime.confirm(confirmation(independentPreview)) }
        assertEquals(2, media.requested.size)
        assertEquals(0, media.appDeletes)
        assertTrue(media.file(2L).exists())
        assertEquals(FileOperationPhase.NEEDS_RECOVERY, runtime.recover(waiting.operationId).phase)
        expectSuspendIssue(FileOperationIssue.RECOVERY_REQUIRED) { runtime.retry(confirmation(waiting)) }

        val fourth = Robolectric.buildActivity(FixtureDeletionRegistryActivity::class.java).create(unresolvedSaved).start().resume().visible()
        val returned = fourth.get().also { it.owner = recoveredOwner }
        returned.resultHandler = { ticket, code -> resultTask = runtime.systemDeletionReturned(ticket, code) }
        returned.callerPresentation = recoveredOwner.bindPresentation(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), { true }) {
            error("A journal-restored old request cannot be relaunched")
        }
        assertTrue(recoveredOwner.awaitingPlatformResult)
        assertNull(Shadows.shadowOf(returned).lastIntentSenderRequest)
        val oldRegistryTicket = checkNotNull(returned.ticket)
        // 确切原件已消失并完成索引协调，仍不能复用尚待真实回执的 registry 槽。
        media.systemDelete(1L)
        assertEquals(1L, runtime.recover(waiting.operationId).completed)
        val reconciled = runtime.items(waiting.operationId).single()
        assertEquals(FileItemPhase.INDEX_RECONCILED, reconciled.phase)
        assertEquals(FileSystemDeletionState.REMOVAL_OBSERVED, reconciled.artifacts.systemDeletion?.state)
        assertTrue(recoveredOwner.awaitingPlatformResult)
        assertEquals(oldRegistryTicket, recoveredOwner.registryTicket(returned.ticket))
        runtime.withExclusiveLibraryMutation { }
        runtime.assertPlaybackTargetReadable(independent.location.locationId, independent.location.uri)
        val beforeReturnSelection = FileSelectionToken("observed-ticket-capacity-fixture", library.overview().revision, 1L)
        val beforeReturnPreview = runtime.prepare(UUID.randomUUID().toString(), beforeReturnSelection, FileOperationCommand.deleteOriginal(),
            FileSelectionPageSource { offset, _ -> FileSelectionPage(beforeReturnSelection, offset, listOf(independentChosen), true) })
        expectSuspendIssue(FileOperationIssue.RECOVERY_REQUIRED) { runtime.confirm(confirmation(beforeReturnPreview)) }
        assertEquals(oldRegistryTicket, recoveredOwner.registryTicket(returned.ticket))
        assertEquals(2, media.requested.size)
        assertTrue(media.file(2L).exists())

        // 真实旧回执只结清原操作；之后新票据必须等待自己的平台结果。
        assertTrue(returned.activityResultRegistry.dispatchResult(unresolvedRequest.requestCode, Activity.RESULT_OK, Intent()))
        withTimeout(5_000L) { checkNotNull(resultTask).join() }
        assertEquals(1L, runtime.readProgress(waiting.operationId).completed)
        assertEquals(2, media.requested.size)
        assertEquals(0, media.appDeletes)
        assertEquals(1, media.systemDeletes)
        assertFalse(media.file(1L).exists())
        assertTrue(media.file(2L).exists())
        runtime.assertPlaybackReadable()
        assertNull(recoveredOwner.pendingReceipt())
        assertFalse(recoveredOwner.awaitingPlatformResult)
        val nextLaunchCompleted = CompletableDeferred<Unit>()
        returned.callerPresentation = recoveredOwner.bindPresentation(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), { true }) { pending ->
            returned.ticket = recoveredOwner.savedTicket()
            returned.launcher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
            nextLaunchCompleted.complete(Unit)
        }
        val afterReturnSelection = FileSelectionToken("settled-ticket-capacity-fixture", library.overview().revision, 1L)
        val afterReturnPreview = runtime.prepare(UUID.randomUUID().toString(), afterReturnSelection, FileOperationCommand.deleteOriginal(),
            FileSelectionPageSource { offset, _ -> FileSelectionPage(afterReturnSelection, offset, listOf(independentChosen), true) })
        val nextCommand = launch(Dispatchers.Main.immediate) {
            try { runtime.confirm(confirmation(afterReturnPreview)) } catch (_: CancellationException) { }
        }
        withTimeout(5_000L) { nextLaunchCompleted.await() }
        val nextRequest = checkNotNull(Shadows.shadowOf(returned).lastIntentSenderRequest)
        assertFalse(oldRegistryTicket == checkNotNull(returned.ticket))
        assertEquals(3, media.requested.size)
        assertFalse(nextCommand.isCompleted)
        assertEquals(0L, runtime.readProgress(afterReturnPreview.operationId).completed)
        assertTrue(media.file(2L).exists())
        assertTrue(returned.activityResultRegistry.dispatchResult(nextRequest.requestCode, Activity.RESULT_CANCELED, Intent()))
        withTimeout(5_000L) { nextCommand.join() }
        assertTrue(media.file(2L).exists())
        assertEquals(0, media.appDeletes)
        assertEquals(1, media.systemDeletes)
        fourth.close()
        runtime.closeForOwner()
    }
}
