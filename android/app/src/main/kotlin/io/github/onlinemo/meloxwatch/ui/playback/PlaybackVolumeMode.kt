package io.github.onlinemo.meloxwatch.ui.playback

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.MainThread
import io.github.onlinemo.meloxwatch.model.PlaybackControlsPreferences
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive

/** A null owner retires the page; saved controls remain data rather than an implicit enable switch. */
internal data class PlaybackVolumeModeContext(val ownerId: String?, val controls: PlaybackControlsPreferences)

/** One monotonic deadline covers the visible temporary mode. It never owns a player or request. */
@MainThread
internal class PlaybackVolumeMode(
    private val scope: CoroutineScope,
    private val currentContext: () -> PlaybackVolumeModeContext,
    private val onChanged: () -> Unit,
    private val handler: Handler = Handler(Looper.getMainLooper()),
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private val mutableActive = MutableStateFlow(false)
    val active = mutableActive.asStateFlow()
    var token: String? = null
        private set
    private var owner: PlaybackVolumeModeContext? = null
    private var expiresAt = 0L
    private var closed = false
    private val deadline = object : Runnable {
        override fun run() {
            contextChanged()
            if (token == null) return
            val remaining = expiresAt - now()
            if (remaining <= 0L) retire()
            else if (!handler.postDelayed(this, remaining)) retire()
        }
    }

    fun toggle() {
        checkMain()
        if (token != null) retire() else keep()
    }

    /** An explicit effective interaction opens the display or extends the same mode owner. */
    fun keep() {
        checkMain()
        val captured = currentContext()
        if (closed || !scope.isActive || captured.ownerId == null) {
            retire()
            return
        }
        if (owner != captured || token == null) {
            retire()
            val next = UUID.randomUUID().toString()
            owner = captured
            token = next
            mutableActive.value = true
            // A synchronous observer can close or replace the mode before input retirement.
            if (token != next || owner != captured) return
            onChanged()
            val actual = currentContext()
            if (token != next || owner != captured) return
            if (closed || !scope.isActive || actual != captured) {
                retire()
                return
            }
        }
        val current = now()
        if (current < 0L || current > Long.MAX_VALUE - HOLD_MS) {
            retire()
            return
        }
        expiresAt = current + HOLD_MS
        handler.removeCallbacks(deadline)
        if (!handler.postDelayed(deadline, HOLD_MS)) retire()
    }

    fun contextChanged() {
        checkMain()
        if (token == null) return
        val actual = currentContext()
        if (closed || !scope.isActive || actual.ownerId == null || actual != owner) retire()
    }

    fun close() {
        checkMain()
        closed = true
        retire()
    }

    private fun retire() {
        handler.removeCallbacks(deadline)
        val changed = token != null
        token = null
        owner = null
        expiresAt = 0L
        mutableActive.value = false
        if (changed) onChanged()
    }

    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper())

    companion object { const val HOLD_MS = 3_000L }
}
