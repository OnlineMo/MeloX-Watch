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
    private var intentRevision = 0L

    /** Motion retains only an unexpired display intent, never an input owner or mode token. */
    data class MotionIntent internal constructor(val expiresAt: Long, val controls: PlaybackControlsPreferences,
        internal val revision: Long)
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
        if (token != null) {
            intentRevision += 1L
            retire()
        } else keep()
    }

    /** An explicit effective interaction opens the display or extends the same mode owner. */
    fun keep() {
        checkMain()
        intentRevision += 1L
        val revision = intentRevision
        val captured = currentContext()
        if (revision != intentRevision) return
        if (closed || !scope.isActive || captured.ownerId == null) {
            retire()
            return
        }
        val current = now()
        if (current < 0L || current > Long.MAX_VALUE - HOLD_MS) {
            retire()
            return
        }
        activate(captured, current + HOLD_MS, revision)
    }

    /** The caller has already revoked motion input and independently captures its playback scope. */
    fun suspendForMotion(): MotionIntent? {
        checkMain()
        val current = now()
        val captured = owner
        val intent = if (!closed && scope.isActive && token != null && captured != null &&
            current >= 0L && expiresAt > current && expiresAt - current <= HOLD_MS)
            MotionIntent(expiresAt, captured.controls, intentRevision) else null
        retire()
        return intent?.takeIf { it.revision == intentRevision }
    }

    /** A same-scope return consumes its intent and binds a fresh owner without extending the deadline. */
    fun resumeAfterMotion(intent: MotionIntent?): Boolean {
        checkMain()
        if (intent == null || closed || !scope.isActive || token != null || intent.revision != intentRevision) return false
        val captured = currentContext()
        if (closed || !scope.isActive || token != null || intent.revision != intentRevision) return false
        if (captured.controls != intent.controls) {
            intentRevision += 1L
            return false
        }
        val current = now()
        if (captured.ownerId == null || current < 0L || intent.expiresAt <= current ||
            intent.expiresAt - current > HOLD_MS) return false
        intentRevision += 1L
        return activate(captured, intent.expiresAt, intentRevision)
    }

    /** A waiting return may retain display only while the original intention and deadline are current. */
    fun motionIntentRemaining(intent: MotionIntent): Long? {
        checkMain()
        if (closed || !scope.isActive || token != null || intent.revision != intentRevision) return null
        val current = now()
        val remaining = intent.expiresAt - current
        return remaining.takeIf { current >= 0L && intent.expiresAt > current && it <= HOLD_MS }
    }

    private fun activate(captured: PlaybackVolumeModeContext, deadlineAt: Long, revision: Long): Boolean {
        if (owner != captured || token == null) {
            retire()
            if (closed || !scope.isActive || revision != intentRevision) return false
            val next = UUID.randomUUID().toString()
            owner = captured
            token = next
            mutableActive.value = true
            // A synchronous observer can close or replace the mode before input retirement.
            if (token != next || owner != captured || revision != intentRevision) return false
            onChanged()
            val actual = currentContext()
            if (token != next || owner != captured || revision != intentRevision) return false
            if (closed || !scope.isActive || actual != captured) {
                retire()
                return false
            }
        }
        val current = now()
        if (current < 0L || deadlineAt <= current || deadlineAt - current > HOLD_MS) {
            retire()
            return false
        }
        expiresAt = deadlineAt
        handler.removeCallbacks(deadline)
        if (!handler.postDelayed(deadline, deadlineAt - current)) {
            retire()
            return false
        }
        return true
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
        intentRevision += 1L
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
