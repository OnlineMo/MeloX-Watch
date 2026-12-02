package io.github.onlinemo.meloxwatch.ui.playback

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import io.github.onlinemo.meloxwatch.playback.route.OutputSelectionCommands
import io.github.onlinemo.meloxwatch.playback.route.OutputSelectionKind
import io.github.onlinemo.meloxwatch.playback.route.OutputSelectionOption
import io.github.onlinemo.meloxwatch.playback.route.OutputSelectionReply
import io.github.onlinemo.meloxwatch.playback.route.OutputSelectionRequest
import io.github.onlinemo.meloxwatch.playback.route.OutputSelectionSnapshot
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@UnstableApi
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class ServiceOutputSelectionClientTest {
    @Test fun normalSelectionUsesTheOriginalReplyAndOneCompletionReadWithoutClaimingActualRouting() = runTest {
        val fixture = Fixture(backgroundScope)
        try {
            fixture.client.onVisible()
            runCurrent()
            assertEquals(listOf(OutputSelectionCommands.read), fixture.commands)
            fixture.client.request(fixture.target)
            runCurrent()
            assertTrue(fixture.client.busy)
            fixture.finish()
            runCurrent()
            assertEquals(listOf(OutputSelectionCommands.read, OutputSelectionCommands.request, OutputSelectionCommands.read), fixture.commands)
            assertTrue(fixture.client.state.value.preferenceSubmitted)
            assertEquals(fixture.target, fixture.client.state.value.snapshot?.requestedToken)
            assertNull(fixture.client.state.value.snapshot?.actualToken)
        } finally { fixture.client.close(); fixture.finish(); runCurrent() }
    }

    @Test fun hidingAndDeadlineRetireThePresentationButKeepTheOriginalFutureAndSlotUntilCompletion() = runTest {
        val fixture = Fixture(backgroundScope)
        try {
            fixture.client.onVisible()
            runCurrent()
            fixture.client.request(fixture.target)
            runCurrent()
            fixture.client.onHidden()
            assertTrue(fixture.client.busy)
            assertFalse(fixture.requestFuture.isCancelled)
            assertNull(fixture.client.state.value.snapshot)
            fixture.client.request(fixture.target)
            fixture.finish()
            runCurrent()
            assertFalse(fixture.client.busy)
            assertEquals(2, fixture.commands.size)

            fixture.resetRequest()
            fixture.client.onVisible()
            runCurrent()
            fixture.client.request(fixture.target)
            runCurrent()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ServiceOutputSelectionClient.REPLY_DEADLINE_MS + 1L))
            assertEquals(1, fixture.retirements)
            assertTrue(fixture.client.busy)
            assertFalse(fixture.requestFuture.isCancelled)
            fixture.finish()
            runCurrent()
            assertFalse(fixture.client.busy)
            assertFalse(fixture.client.state.value.preferenceSubmitted)
        } finally { fixture.client.close(); fixture.finish(); runCurrent() }
    }

    private class Fixture(scope: CoroutineScope) {
        private val session = UUID.randomUUID().toString()
        val target = UUID.randomUUID().toString()
        private val default = UUID.randomUUID().toString()
        var context = OutputSelectionClientContext(1L, session, 1L, "visit", true)
        val commands = mutableListOf<SessionCommand>()
        var requestFuture = SettableFuture.create<SessionResult>()
        private var request: OutputSelectionRequest? = null
        var retirements = 0
        val client: ServiceOutputSelectionClient = ServiceOutputSelectionClient(scope, { context }, ::send, {
            assertEquals(context.connectionGeneration, it)
            retirements++
            context = context.copy(eligible = false)
            client.contextChanged()
        }, { AutoCloseable { } })
        private fun send(expected: OutputSelectionClientContext, command: SessionCommand, arguments: Bundle): ListenableFuture<SessionResult> {
            assertEquals(context, expected)
            commands += command
            if (command == OutputSelectionCommands.request) {
                request = OutputSelectionCommands.readRequest(arguments)
                return requestFuture
            }
            OutputSelectionCommands.validateRead(arguments)
            val snapshot = OutputSelectionSnapshot(session, 1L, UUID.randomUUID().toString(),
                listOf(OutputSelectionOption(default, "", OutputSelectionKind.DEFAULT),
                    OutputSelectionOption(target, "Local test output", OutputSelectionKind.HEADPHONES)),
                target.takeIf { requestFuture.isDone && request != null }, null,
                request?.operationId.takeIf { requestFuture.isDone }, true)
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, OutputSelectionCommands.replyArguments(OutputSelectionReply(snapshot))))
        }
        fun finish() {
            request?.let { requestFuture.set(SessionResult(SessionResult.RESULT_SUCCESS,
                OutputSelectionCommands.replyArguments(OutputSelectionReply(submittedRequestId = it.operationId)))) }
        }
        fun resetRequest() { request = null; requestFuture = SettableFuture.create(); context = context.copy(eligible = true) }
    }
}
