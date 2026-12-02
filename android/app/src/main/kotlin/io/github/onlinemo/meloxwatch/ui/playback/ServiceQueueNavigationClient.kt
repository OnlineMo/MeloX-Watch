package io.github.onlinemo.meloxwatch.ui.playback

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.ListenableFuture
import io.github.onlinemo.meloxwatch.model.PlaybackControlsPreferences
import io.github.onlinemo.meloxwatch.model.QueueNavigationBinding
import io.github.onlinemo.meloxwatch.model.QueueNavigationRequest
import io.github.onlinemo.meloxwatch.model.RotaryAction
import io.github.onlinemo.meloxwatch.playback.QueueNavigationCommands
import io.github.onlinemo.meloxwatch.playback.input.RotaryStep
import io.github.onlinemo.meloxwatch.playback.input.RotaryTarget
import java.util.UUID
import java.util.concurrent.Executor
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

data class QueueNavigationClientContext(val connectionGeneration: Long, val sessionId: String?,
    val backendGeneration: Long?, val inputOwnerId: String?, val eligible: Boolean,
    val controls: PlaybackControlsPreferences = PlaybackControlsPreferences()) {
    val serviceOwnerId: String? get() = if (sessionId != null && backendGeneration != null)
        "$connectionGeneration:$sessionId:$backendGeneration" else null
}

/**
 * PlaybackPageInput retains the shared slot through this callback. Once sent, the original future
 * is drained without cancelling it; an unsettled reply retires only that exact controller connection.
 * Controller retirement is not evidence that the service/native command has finished.
 */
@MainThread
@androidx.annotation.OptIn(UnstableApi::class)
internal class ServiceQueueNavigationClient(
    private val currentContext: () -> QueueNavigationClientContext,
    private val dispatch: (QueueNavigationClientContext, SessionCommand, Bundle) -> ListenableFuture<SessionResult>?,
    private val onUnsettledReply: (Long) -> Unit,
    private val handler: Handler = Handler(Looper.getMainLooper()),
    private val callbackExecutor: Executor = Executor { runnable ->
        if (Looper.myLooper() == Looper.getMainLooper()) runnable.run() else handler.post(runnable)
    },
) {
    private var pending: Request? = null

    suspend fun rotary(step: RotaryStep, captured: PlaybackPageInputContext): Boolean {
        checkMain()
        currentCoroutineContext().ensureActive()
        if (step.target != RotaryTarget.TRACK || pending != null) return false
        val context = currentContext()
        if (!eligible(context) || !captured.foreground || !captured.mainVisible || !captured.rotaryFocused ||
            captured.listHasPriority || captured.commandPending || captured.focusToken == null ||
            step.settingsRevision != captured.settingsRevision || context.serviceOwnerId != captured.navigationOwnerId ||
            context.controls != captured.controls ||
            context.inputOwnerId != "${captured.focusToken}:${captured.controlsStateKey}:${captured.settingsRevision}") return false
        val before = readBinding(context) ?: return false
        currentCoroutineContext().ensureActive()
        if (!isCurrent(context) || !owns(context, before)) return false
        val request = QueueNavigationRequest(UUID.randomUUID().toString(), before, step.delta)
        val reply = awaitReply(context, QueueNavigationCommands.navigate, QueueNavigationCommands.requestArguments(request)) ?: return false
        currentCoroutineContext().ensureActive()
        if (!isCurrent(context) || reply.resultCode != SessionResult.RESULT_SUCCESS) return false
        val receipt = try { QueueNavigationCommands.readReceipt(reply.extras) } catch (_: IllegalArgumentException) { return false }
        if (receipt.request != request || !receipt.changed || !owns(context, receipt.after)) return false
        // Session event delivery may trail the receipt. A pure fresh read rejects superseded ACKs.
        val actual = readBinding(context, receipt.after) ?: return false
        currentCoroutineContext().ensureActive()
        return isCurrent(context) && actual == receipt.after
    }

    private suspend fun readBinding(context: QueueNavigationClientContext, expectedAfter: QueueNavigationBinding? = null): QueueNavigationBinding? {
        val reply = awaitReply(context, QueueNavigationCommands.read, QueueNavigationCommands.readArguments(expectedAfter)) ?: return null
        currentCoroutineContext().ensureActive()
        if (!isCurrent(context) || reply.resultCode != SessionResult.RESULT_SUCCESS) return null
        return try { QueueNavigationCommands.readBinding(reply.extras).takeIf { owns(context, it) } }
        catch (_: IllegalArgumentException) { null }
    }

    private suspend fun awaitReply(context: QueueNavigationClientContext, command: SessionCommand, arguments: Bundle): SessionResult? {
        currentCoroutineContext().ensureActive()
        val caller = currentCoroutineContext()[Job]
        return suspendCoroutine { continuation ->
            if (pending != null || caller?.isActive == false || !isCurrent(context)) {
                continuation.resume(null)
                return@suspendCoroutine
            }
            val request = Request(context, caller)
            pending = request
            // Context callbacks may synchronously retire the caller immediately before IPC.
            if (!isCurrent(context) || caller?.isActive == false) {
                pending = null
                continuation.resume(null)
                return@suspendCoroutine
            }
            val future = try { dispatch(context, command, arguments) } catch (_: RuntimeException) { null }
            if (future == null) {
                pending = null
                continuation.resume(null)
                return@suspendCoroutine
            }
            val deadline = Runnable {
                if (pending !== request || future.isDone) return@Runnable
                request.retired = true
                try { onUnsettledReply(context.connectionGeneration) } catch (_: RuntimeException) {
                    // A failed retirement keeps the original reply slot; the host records its retry state.
                }
            }
            handler.postDelayed(deadline, REPLY_DEADLINE_MS)
            future.addListener({
                checkMain()
                handler.removeCallbacks(deadline)
                val reply = try { future.get() } catch (_: Exception) { null }
                val current = !request.retired && request.caller?.isActive != false && isCurrent(request.context)
                if (pending === request) pending = null
                continuation.resume(reply.takeIf { current })
            }, callbackExecutor)
        }
    }

    private fun owns(context: QueueNavigationClientContext, binding: QueueNavigationBinding): Boolean =
        binding.sessionId == context.sessionId && binding.backendGeneration == context.backendGeneration
    private fun eligible(context: QueueNavigationClientContext): Boolean =
        context.eligible && context.inputOwnerId != null && context.serviceOwnerId != null &&
            context.controls.rotaryEnabled && context.controls.rotaryAction == RotaryAction.TRACK
    private fun isCurrent(context: QueueNavigationClientContext): Boolean = eligible(context) && currentContext() == context
    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper())
    private class Request(val context: QueueNavigationClientContext, val caller: Job?) { var retired = false }

    companion object { const val REPLY_DEADLINE_MS = 3_000L }
}
