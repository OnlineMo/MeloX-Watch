package io.github.onlinemo.meloxwatch.ui.playback

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.ListenableFuture
import io.github.onlinemo.meloxwatch.playback.route.PlaybackOutputSafetyCommands
import java.util.concurrent.Executor

internal data class OutputConfirmationClientContext(val connectionGeneration: Long,
    val visitToken: String?, val confirmationPending: Boolean) {
    val eligible: Boolean get() = visitToken != null && confirmationPending
}

/** One visible prompt read at a time; replacement tickets do not restart its bounded cadence. */
@MainThread
@androidx.annotation.OptIn(UnstableApi::class)
internal class ServiceOutputConfirmationClient(
    private val currentContext: () -> OutputConfirmationClientContext,
    private val currentConfirmation: () -> String?,
    private val dispatch: (OutputConfirmationClientContext, SessionCommand, Bundle) -> ListenableFuture<SessionResult>?,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executor { callback ->
        if (Looper.myLooper() == Looper.getMainLooper()) callback.run() else handler.post(callback)
    }
    private var presented: OutputConfirmationClientContext? = null
    private var pending: ListenableFuture<SessionResult>? = null
    private var closed = false
    private val refresh = object : Runnable {
        override fun run() {
            val expected = presented ?: return
            if (closed || currentContext() != expected || !expected.eligible) {
                contextChanged()
                return
            }
            if (pending == null) {
                val token = currentConfirmation()
                val future = if (token == null) null else try {
                    dispatch(expected, PlaybackOutputSafetyCommands.refreshPending,
                        PlaybackOutputSafetyCommands.refreshArguments(token))
                } catch (_: RuntimeException) { null }
                if (future != null) {
                    pending = future
                    future.addListener({
                        if (pending === future) pending = null
                        try { future.get() } catch (_: Exception) { /* A read has no playback receipt to apply. */ }
                    }, executor)
                }
            }
            if (!closed && presented == expected && currentContext() == expected)
                handler.postDelayed(this, REFRESH_INTERVAL_MS)
        }
    }

    fun contextChanged() {
        checkMain()
        if (closed) return
        val next = currentContext().takeIf { it.eligible }
        if (next == presented) return
        retire()
        presented = next
        if (next != null) handler.post(refresh)
    }

    fun onHidden() { checkMain(); retire() }

    fun close() {
        checkMain()
        if (closed) return
        closed = true
        retire()
    }

    private fun retire() {
        handler.removeCallbacks(refresh)
        presented = null
        // An uncooperative future retains the only read slot until its original completion.
        try { pending?.cancel(false) } catch (_: RuntimeException) { /* Retain the original read slot. */ }
    }

    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper())

    companion object { const val REFRESH_INTERVAL_MS = 10_000L }
}
