package io.github.onlinemo.meloxwatch.ui.playback

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import io.github.onlinemo.meloxwatch.model.PlaybackControlsPreferences
import io.github.onlinemo.meloxwatch.model.QueueNavigationBinding
import io.github.onlinemo.meloxwatch.model.QueueNavigationReceipt
import io.github.onlinemo.meloxwatch.model.QueueNavigationRequest
import io.github.onlinemo.meloxwatch.model.RotaryAction
import io.github.onlinemo.meloxwatch.playback.QueueNavigationCommands
import io.github.onlinemo.meloxwatch.playback.input.RotaryStep
import io.github.onlinemo.meloxwatch.playback.input.RotaryTarget
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Controlled futures define IPC boundaries; they do not assert native or device completion. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class ServiceQueueNavigationClientTest {
    @Test(timeout = 30000L)
    fun theCapturedPageCannotBorrowAReplacementFocusSettingsOrServiceOwner() = runBlocking {
        val original = Fixture().context
        val replacements = listOf(original.copy(connectionGeneration = 8L), original.copy(inputOwnerId = "other-focus:saved:1"),
            original.copy(inputOwnerId = "focus:saved:2"), original.copy(sessionId = "other-session"),
            original.copy(backendGeneration = 3L), original.copy(eligible = false),
            original.copy(controls = original.controls.copy(rotaryAction = RotaryAction.MEDIA_VOLUME)))
        replacements.forEach { replacement ->
            val fixture = Fixture()
            val captured = fixture.captured
            fixture.context = replacement
            assertFalse(fixture.client.rotary(STEP, captured))
            assertTrue(fixture.commands.isEmpty())
        }
    }

    @Test(timeout = 30000L)
    fun synchronousContextRetirementBeforeSendPreventsEvenTheRead() = runBlocking {
        val caller = Job()
        val scope = CoroutineScope(coroutineContext + caller)
        val fixture = Fixture()
        fixture.onContextRead = { if (++fixture.contextReads == 3) caller.cancel() }
        val task = scope.async(start = CoroutineStart.UNDISPATCHED) { fixture.client.rotary(STEP, fixture.captured) }
        try {
            withTimeout(10_000L) { task.join() }
            assertTrue(task.isCancelled)
            assertTrue(fixture.commands.isEmpty())
        } finally { fixture.finish(); caller.cancelAndJoin() }
    }

    @Test(timeout = 30000L)
    fun cancellationDuringReadSendDrainsItsOriginalFutureBeforeReleasingTheCaller() = runBlocking {
        val caller = Job()
        val scope = CoroutineScope(coroutineContext + caller)
        val fixture = Fixture(holdRead = true)
        fixture.onReadSend = { caller.cancel() }
        val task = scope.async(start = CoroutineStart.UNDISPATCHED) { fixture.client.rotary(STEP, fixture.captured) }
        try {
            assertFalse(task.isCompleted)
            assertFalse(fixture.readFuture.isCancelled)
            assertEquals(listOf(QueueNavigationCommands.read), fixture.commands)
            fixture.readFuture.set(SessionResult(SessionResult.RESULT_SUCCESS, QueueNavigationCommands.bindingArguments(BEFORE)))
            withTimeout(10_000L) { task.join() }
            assertTrue(task.isCancelled)
            assertEquals(0, fixture.navigations)
        } finally { fixture.finish(); caller.cancelAndJoin() }
    }

    @Test(timeout = 30000L)
    fun cancelledNavigationKeepsTheFutureAndCannotSendAStaleFreshRead() = runBlocking {
        val caller = Job()
        val scope = CoroutineScope(coroutineContext + caller)
        val fixture = Fixture()
        fixture.onNavigationSend = { caller.cancel() }
        val task = scope.async(start = CoroutineStart.UNDISPATCHED) { fixture.client.rotary(STEP, fixture.captured) }
        try {
            assertEquals(1, fixture.navigations)
            assertFalse(task.isCompleted)
            assertFalse(fixture.navigationFuture.isCancelled)
            fixture.finish()
            withTimeout(10_000L) { task.join() }
            assertTrue(task.isCancelled)
            assertEquals(1, fixture.reads)
        } finally { fixture.finish(); caller.cancelAndJoin() }
    }

    @Test(timeout = 30000L)
    fun deadlineRetiresOnlyItsExactConnectionAndWaitsForTheOriginalReply() = runBlocking {
        val fixture = Fixture()
        val task = async(start = CoroutineStart.UNDISPATCHED) { fixture.client.rotary(STEP, fixture.captured) }
        try {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ServiceQueueNavigationClient.REPLY_DEADLINE_MS))
            assertEquals(listOf(7L), fixture.retired)
            assertFalse(task.isCompleted)
            assertFalse(fixture.navigationFuture.isCancelled)
            fixture.finish()
            assertFalse(withTimeout(10_000L) { task.await() })
            assertEquals(1, fixture.reads)
        } finally { fixture.finish(); task.cancelAndJoin() }
    }

    @Test(timeout = 30000L)
    fun receiptMustMatchTheRequestAndTheFreshCompletedAfterImage() = runBlocking {
        listOf("success", "wrong-operation", "superseded", "unchanged").forEach { scenario ->
            val fixture = Fixture()
            val task = async(start = CoroutineStart.UNDISPATCHED) { fixture.client.rotary(STEP, fixture.captured) }
            try {
                val request = requireNotNull(fixture.request)
                val receipt = when (scenario) {
                    "wrong-operation" -> QueueNavigationReceipt(request.copy(operationId = "other-operation"), AFTER, true)
                    "unchanged" -> QueueNavigationReceipt(request, BEFORE, false)
                    else -> QueueNavigationReceipt(request, AFTER, true)
                }
                if (scenario == "superseded") fixture.actual = AFTER.copy(playbackCycle = 6L)
                fixture.navigationFuture.set(SessionResult(SessionResult.RESULT_SUCCESS, QueueNavigationCommands.receiptArguments(receipt)))
                assertEquals(scenario == "success", withTimeout(10_000L) { task.await() })
                assertEquals(1, fixture.navigations)
                assertTrue(fixture.commands.size <= 3)
            } finally { fixture.finish(); task.cancelAndJoin() }
        }
    }

    @Test(timeout = 30000L)
    fun aFaultedCompletionReadCannotReportSuccessWithTheSameControllerAndAfterImage() = runBlocking {
        val fixture = Fixture()
        val original = fixture.context
        fixture.completionReadFaulted = true
        val task = async(start = CoroutineStart.UNDISPATCHED) { fixture.client.rotary(STEP, fixture.captured) }
        try {
            assertEquals(1, fixture.navigations)
            fixture.finish()
            assertFalse(withTimeout(10_000L) { task.await() })
            assertEquals(original, fixture.context)
            assertEquals(AFTER, fixture.actual)
            assertEquals(listOf(AFTER), fixture.completionReads)
            assertEquals(2, fixture.reads)
            assertEquals(3, fixture.commands.size)
        } finally { fixture.finish(); task.cancelAndJoin() }
    }

    private class Fixture(private val holdRead: Boolean = false) {
        var context = QueueNavigationClientContext(7L, "session", 2L, "focus:saved:1", true,
            PlaybackControlsPreferences(rotaryEnabled = true, rotaryAction = RotaryAction.TRACK))
        val captured: PlaybackPageInputContext get() = PlaybackPageInputContext(null, "focus", true, true, true,
            false, 0L, null, context.controls, "saved", 1L, navigationOwnerId = context.serviceOwnerId)
        var contextReads = 0
        var onContextRead: () -> Unit = {}
        var onReadSend: () -> Unit = {}
        var onNavigationSend: () -> Unit = {}
        var reads = 0
        var navigations = 0
        var actual = AFTER
        var completionReadFaulted = false
        val completionReads = mutableListOf<QueueNavigationBinding>()
        var request: QueueNavigationRequest? = null
        val commands = mutableListOf<SessionCommand>()
        val retired = mutableListOf<Long>()
        val readFuture = SettableFuture.create<SessionResult>()
        val navigationFuture = SettableFuture.create<SessionResult>()
        val client = ServiceQueueNavigationClient({ onContextRead(); context }, ::dispatch, { retired.add(it) })

        fun dispatch(expected: QueueNavigationClientContext, command: SessionCommand, arguments: Bundle): ListenableFuture<SessionResult> {
            assertEquals(context, expected)
            commands.add(command)
            return when (command) {
                QueueNavigationCommands.read -> {
                    reads++
                    val expectedAfter = QueueNavigationCommands.validateReadArguments(arguments)
                    expectedAfter?.let(completionReads::add)
                    onReadSend()
                    if (expectedAfter != null && completionReadFaulted) Futures.immediateFuture(SessionResult(androidx.media3.session.SessionError.ERROR_INVALID_STATE))
                    else if (holdRead && reads == 1) readFuture else Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS,
                        QueueNavigationCommands.bindingArguments(if (reads == 1) BEFORE else actual)))
                }
                QueueNavigationCommands.navigate -> {
                    navigations++
                    request = QueueNavigationCommands.readRequest(arguments)
                    onNavigationSend()
                    navigationFuture
                }
                else -> error("Unexpected navigation command")
            }
        }
        fun finish() {
            readFuture.set(SessionResult(SessionResult.RESULT_SUCCESS, QueueNavigationCommands.bindingArguments(BEFORE)))
            request?.let { navigationFuture.set(SessionResult(SessionResult.RESULT_SUCCESS,
                QueueNavigationCommands.receiptArguments(QueueNavigationReceipt(it, AFTER, true)))) }
        }
    }

    private companion object {
        val BEFORE = QueueNavigationBinding("session", 2L, "queue", 3L, "current", 7L, 40_000L, 3L)
        val AFTER = BEFORE.copy(queueEntryId = "next", playbackOrder = 8L, playbackCycle = 4L)
        val STEP = RotaryStep("focus", 1L, RotaryTarget.TRACK, 1, 1_000L)
    }
}
