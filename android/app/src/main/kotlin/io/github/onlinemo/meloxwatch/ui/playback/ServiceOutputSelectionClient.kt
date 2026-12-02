package io.github.onlinemo.meloxwatch.ui.playback

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.ListenableFuture
import io.github.onlinemo.meloxwatch.playback.route.OutputSelectionCommands
import io.github.onlinemo.meloxwatch.playback.route.OutputSelectionIssue
import io.github.onlinemo.meloxwatch.playback.route.OutputSelectionReply
import io.github.onlinemo.meloxwatch.playback.route.OutputSelectionRequest
import io.github.onlinemo.meloxwatch.playback.route.OutputSelectionSnapshot
import java.util.UUID
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class OutputSelectionClientContext(val connectionGeneration: Long, val sessionId: String?,
    val backendGeneration: Long?, val visitToken: String?, val eligible: Boolean)

data class OutputSelectionUiState(val snapshot: OutputSelectionSnapshot? = null, val working: Boolean = false,
    val issue: OutputSelectionIssue? = null, val preferenceSubmitted: Boolean = false)

/** One read/request/completion-read chain keeps the common input slot until each original future settles. */
@MainThread
@androidx.annotation.OptIn(UnstableApi::class)
class ServiceOutputSelectionClient(
    private val scope: CoroutineScope,
    private val currentContext: () -> OutputSelectionClientContext,
    private val dispatch: (OutputSelectionClientContext, SessionCommand, Bundle) -> ListenableFuture<SessionResult>?,
    private val onUnsettledReply: (Long) -> Unit,
    private val observeDevices: ((() -> Unit) -> AutoCloseable),
) {
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executor { callback -> if (Looper.myLooper() == Looper.getMainLooper()) callback.run() else handler.post(callback) }
    private val mutableState = MutableStateFlow(OutputSelectionUiState())
    val state = mutableState.asStateFlow()
    private var visible = false
    private var closed = false
    private var epoch = Any()
    private var context: OutputSelectionClientContext? = null
    private var snapshotContext: OutputSelectionClientContext? = null
    private var observation: AutoCloseable? = null
    private var observationRetiring = false
    private var working: Job? = null
    private var pending: ReplyWaiter? = null
    private var refreshRequested = false
    private var retryRequired = false
    val busy: Boolean get() = working != null || pending != null

    fun onVisible() {
        checkMain()
        if (closed) return
        if (!visible) {
            visible = true
            epoch = Any()
        }
        refresh()
    }

    fun onHidden() {
        checkMain()
        visible = false
        epoch = Any()
        refreshRequested = false
        observationRetiring = true
        closeObservation()
        retire()
    }

    /** Page/window/backend changes retire only presentation; sent preference requests are never replayed. */
    fun contextChanged() {
        checkMain()
        if (closed) return
        val actual = currentContext()
        if (actual == context) return
        context = actual
        retire()
        if (visible && eligible(actual)) {
            refreshRequested = true
            drainRefresh()
        }
    }

    fun refresh() {
        checkMain()
        if (!visible || closed) return
        if (!ensureObservation()) {
            mutableState.value = OutputSelectionUiState(working = busy, issue = OutputSelectionIssue.UNAVAILABLE)
            return
        }
        retryRequired = false
        refreshRequested = true
        contextChanged()
        drainRefresh()
    }

    fun request(targetToken: String) {
        checkMain()
        val before = mutableState.value.snapshot ?: return
        val captured = currentContext()
        if (busy || !isCurrent(captured) || snapshotContext != captured || !before.selectable ||
            before.options.none { it.token == targetToken }) return
        val request = OutputSelectionRequest(before.sessionId, before.backendGeneration, before.inventoryToken, targetToken, UUID.randomUUID().toString())
        start(captured) {
            val receipt = awaitReply(captured, OutputSelectionCommands.request, OutputSelectionCommands.requestArguments(request)) ?: return@start
            currentCoroutineContext().ensureActive()
            if (!isCurrent(captured)) return@start
            if (receipt.issue != null || receipt.submittedRequestId != request.operationId) {
                mutableState.value = OutputSelectionUiState(issue = receipt.issue ?: OutputSelectionIssue.REJECTED)
                return@start
            }
            val after = read(captured) ?: return@start
            currentCoroutineContext().ensureActive()
            if (!isCurrent(captured)) return@start
            if (after.lastRequestId != request.operationId || after.requestedToken != targetToken) {
                mutableState.value = OutputSelectionUiState(issue = OutputSelectionIssue.STALE)
            } else {
                snapshotContext = captured
                mutableState.value = OutputSelectionUiState(after, preferenceSubmitted = true)
            }
        }
    }

    fun close() { checkMain(); if (closed) return; onHidden(); closed = true }

    /** A paused/retired renderer cannot keep a stale actual-output badge from an earlier read. */
    fun clearActualOutput() {
        checkMain()
        val value = mutableState.value
        val before = value.snapshot ?: return
        if (before.actualToken == null) return
        mutableState.value = value.copy(snapshot = OutputSelectionSnapshot(before.sessionId, before.backendGeneration,
            before.inventoryToken, before.options, before.requestedToken, null, before.lastRequestId, before.selectable))
    }

    private fun closeObservation(): Boolean {
        val previous = observation ?: return true
        return try {
            previous.close()
            if (observation === previous) observation = null
            true
        } catch (_: RuntimeException) { false }
    }

    private fun ensureObservation(): Boolean {
        if (observation != null && !observationRetiring) return true
        if (!closeObservation()) return false
        val visit = epoch
        return try {
            observation = observeDevices { if (visible && !closed && epoch === visit) refresh() }
            observationRetiring = false
            true
        } catch (failure: OutputSelectionObservationFailure) {
            observation = failure.cleanup
            observationRetiring = true
            false
        } catch (_: RuntimeException) { false }
    }

    private fun retire() {
        snapshotContext = null
        mutableState.value = OutputSelectionUiState(working = busy)
        working?.cancel()
        pending?.retired = true
    }

    private fun drainRefresh() {
        if (!refreshRequested || busy || retryRequired || !visible || closed) return
        val captured = currentContext()
        if (!eligible(captured)) return
        context = captured
        refreshRequested = false
        start(captured) {
            val snapshot = read(captured) ?: return@start
            currentCoroutineContext().ensureActive()
            if (isCurrent(captured)) {
                snapshotContext = captured
                mutableState.value = OutputSelectionUiState(snapshot,
                    issue = if (snapshot.selectable) null else OutputSelectionIssue.UNSUPPORTED)
            }
        }
    }

    private fun start(captured: OutputSelectionClientContext, operation: suspend () -> Unit) {
        val visit = epoch
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try { operation() }
            finally {
                working = null
                if (visible && !closed && epoch === visit && isCurrent(captured)) {
                    mutableState.value = mutableState.value.copy(working = false)
                }
                drainRefresh()
            }
        }
        working = job
        mutableState.value = mutableState.value.copy(working = true, issue = null, preferenceSubmitted = false)
        job.start()
    }

    private suspend fun read(captured: OutputSelectionClientContext): OutputSelectionSnapshot? {
        val reply = awaitReply(captured, OutputSelectionCommands.read, OutputSelectionCommands.readArguments()) ?: return null
        currentCoroutineContext().ensureActive()
        if (!isCurrent(captured)) return null
        val snapshot = reply.snapshot
        if (snapshot == null || snapshot.sessionId != captured.sessionId || snapshot.backendGeneration != captured.backendGeneration) {
            mutableState.value = OutputSelectionUiState(issue = reply.issue ?: OutputSelectionIssue.STALE)
            return null
        }
        return snapshot
    }

    private suspend fun awaitReply(captured: OutputSelectionClientContext, command: SessionCommand, arguments: Bundle): OutputSelectionReply? {
        currentCoroutineContext().ensureActive()
        val caller = currentCoroutineContext()[Job]
        return suspendCoroutine { continuation ->
            if (pending != null || caller?.isActive == false || !isCurrent(captured)) { continuation.resume(null); return@suspendCoroutine }
            val waiter = ReplyWaiter(captured, caller)
            pending = waiter
            val future = try { if (isCurrent(captured)) dispatch(captured, command, arguments) else null } catch (_: RuntimeException) { null }
            if (future == null) {
                pending = null
                if (isCurrent(captured)) mutableState.value = OutputSelectionUiState(issue = OutputSelectionIssue.UNAVAILABLE)
                continuation.resume(null)
                return@suspendCoroutine
            }
            val deadline = Runnable {
                if (pending !== waiter || future.isDone) return@Runnable
                waiter.retired = true
                retryRequired = true
                try { onUnsettledReply(captured.connectionGeneration) } catch (_: RuntimeException) { }
            }
            handler.postDelayed(deadline, REPLY_DEADLINE_MS)
            future.addListener({
                checkMain()
                handler.removeCallbacks(deadline)
                val result = try { future.get() } catch (_: Exception) { null }
                val current = !waiter.retired && waiter.caller?.isActive != false && isCurrent(waiter.context)
                if (pending === waiter) pending = null
                val reply = if (current && result?.resultCode == SessionResult.RESULT_SUCCESS)
                    try { OutputSelectionCommands.readReply(result.extras) } catch (_: RuntimeException) { null } else null
                if (current && reply == null) mutableState.value = OutputSelectionUiState(issue = OutputSelectionIssue.UNAVAILABLE)
                continuation.resume(reply)
            }, executor)
        }
    }

    private fun eligible(value: OutputSelectionClientContext): Boolean = value.eligible && value.visitToken != null &&
        value.sessionId != null && value.backendGeneration != null
    private fun isCurrent(value: OutputSelectionClientContext): Boolean = visible && !closed && eligible(value) && currentContext() == value
    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper())
    private class ReplyWaiter(val context: OutputSelectionClientContext, val caller: Job?) { var retired = false }
    companion object { const val REPLY_DEADLINE_MS = 3_000L }
}

internal class OutputSelectionObservationFailure(val cleanup: AutoCloseable) : RuntimeException("Output observation cleanup is unconfirmed")

/** The inventory observer has no scanning, Bluetooth connection, persistent names or background ticker. */
internal class AndroidOutputSelectionObservation(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    fun observe(changed: () -> Unit): AutoCloseable {
        val manager = checkNotNull(audio)
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = changed()
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = changed()
        }
        try { manager.registerAudioDeviceCallback(callback, handler) }
        catch (failure: RuntimeException) {
            try { manager.unregisterAudioDeviceCallback(callback) }
            catch (_: RuntimeException) {
                throw OutputSelectionObservationFailure(AutoCloseable { manager.unregisterAudioDeviceCallback(callback) })
            }
            throw failure
        }
        return AutoCloseable { manager.unregisterAudioDeviceCallback(callback) }
    }
}
