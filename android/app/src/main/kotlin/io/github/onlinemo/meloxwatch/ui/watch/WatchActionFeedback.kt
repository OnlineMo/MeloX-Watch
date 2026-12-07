package io.github.onlinemo.meloxwatch.ui.watch

import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.annotation.MainThread
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.onlinemo.meloxwatch.data.themes.AppearanceOptions

internal enum class WatchActionFeedbackKind { TICK, CLICK, SUCCESS }

internal val LocalWatchActionFeedback = staticCompositionLocalOf<(WatchActionFeedbackKind) -> Unit> { {} }

/** Foreground feedback follows system controls; no forced vibration, retained timer or music player. */
@MainThread
internal class WatchActionFeedbackOwner(
    private val view: View,
    private val canPresent: () -> Boolean,
    private val readSavedOptions: () -> AppearanceOptions?,
) : AutoCloseable {
    private var closed = false
    private var lastTickMs: Long? = null

    fun permitsHaptics(): Boolean = !closed && canPresent() && readSavedOptions()?.globalHapticsEnabled == true

    fun perform(kind: WatchActionFeedbackKind) {
        if (closed || !canPresent()) return
        val options = readSavedOptions() ?: return
        if (!options.globalHapticsEnabled) return
        if (kind == WatchActionFeedbackKind.TICK) {
            val now = SystemClock.uptimeMillis()
            if (lastTickMs?.let { now - it < 35L } == true) return
            lastTickMs = now
        }
        val haptic = when (kind) {
            WatchActionFeedbackKind.TICK -> HapticFeedbackConstants.CLOCK_TICK
            WatchActionFeedbackKind.CLICK -> HapticFeedbackConstants.VIRTUAL_KEY
            WatchActionFeedbackKind.SUCCESS -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
        }
        try { view.performHapticFeedback(haptic) } catch (_: RuntimeException) { }
    }

    override fun close() { closed = true; lastTickMs = null }
}
