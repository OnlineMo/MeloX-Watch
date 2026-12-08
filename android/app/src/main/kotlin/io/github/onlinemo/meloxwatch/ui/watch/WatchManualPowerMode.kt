package io.github.onlinemo.meloxwatch.ui.watch

import androidx.annotation.MainThread
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.ViewModel
import io.github.onlinemo.meloxwatch.data.themes.AppearanceOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class WatchManualPowerState(val enabled: Boolean = false, val automaticallyEnabled: Boolean = false)

/** 应用省电采用保存偏好和真实电量；手动关闭的低电量区间不会立刻重新自动开启。 */
@MainThread
internal class WatchManualPowerMode : ViewModel() {
    private val mutableState = MutableStateFlow(WatchManualPowerState())
    val state = mutableState.asStateFlow()
    private var options: AppearanceOptions? = null
    private var battery: Int? = null
    private var snoozed = false
    private class ManualProposal(val enabled: Boolean, val baseRevision: Long?)
    private var pendingManual: ManualProposal? = null

    fun update(saved: AppearanceOptions, batteryPercent: Int?) {
        val previous = options
        val actualBattery = batteryPercent?.takeIf { it in 0..100 }
        val batteryChanged = battery != actualBattery
        options = saved
        battery = actualBattery
        if (pendingManual != null) return
        if (previous == null) {
            snoozed = false
            mutableState.value = WatchManualPowerState(saved.lowPowerMode)
        } else if (previous.lowPowerMode != saved.lowPowerMode) applyManual(saved.lowPowerMode)
        if (previous == null || batteryChanged || previous.autoLowPower != saved.autoLowPower ||
            previous.lowPowerThresholdPercent != saved.lowPowerThresholdPercent) evaluateBattery()
    }

    fun selectManual(enabled: Boolean, baseRevision: Long? = null) {
        pendingManual = ManualProposal(enabled, baseRevision)
        applyManual(enabled)
    }

    private fun applyManual(enabled: Boolean) {
        val saved = options
        snoozed = !enabled && saved?.autoLowPower == true &&
            battery?.let { it <= saved.lowPowerThresholdPercent } == true
        mutableState.value = WatchManualPowerState(enabled, automaticallyEnabled = false)
    }

    /** A confirmed no-op preserves the manual event's low-battery snooze without a write. */
    fun acknowledgeManual() {
        pendingManual = null
        evaluateBattery()
    }

    fun cancelManual(saved: AppearanceOptions, batteryPercent: Int?) {
        pendingManual = null
        options = saved
        battery = batteryPercent?.takeIf { it in 0..100 }
        snoozed = false
        mutableState.value = WatchManualPowerState(saved.lowPowerMode)
        evaluateBattery()
    }

    /** Only the editor's completed save and its fresh revision can acknowledge a proposal. */
    fun reconcile(
        saved: AppearanceOptions,
        batteryPercent: Int?,
        savedRevision: Long?,
        editorVisible: Boolean,
        working: Boolean,
        failed: Boolean,
        requiresRead: Boolean = false,
        saveSucceeded: Boolean = false,
    ) {
        val proposal = pendingManual
        if (proposal == null) {
            update(saved, batteryPercent)
            return
        }
        val base = proposal.baseRevision
        val confirmed = !working && !failed && !requiresRead && saveSucceeded && base != null &&
            savedRevision != null && savedRevision > base && saved.lowPowerMode == proposal.enabled
        if (confirmed) {
            // Consume the new snapshot while the proposal still protects its manual override.
            update(saved, batteryPercent)
            acknowledgeManual()
        } else if (!working && (failed || requiresRead || !editorVisible || base == null || savedRevision != base)) {
            cancelManual(saved, batteryPercent)
        } else update(saved, batteryPercent)
    }

    private fun evaluateBattery() {
        val saved = options ?: return
        val value = battery
        if (saved.autoLowPower && value == null) return
        val low = saved.autoLowPower && value != null && value <= saved.lowPowerThresholdPercent
        val current = mutableState.value
        if (low) {
            if (!current.enabled && !snoozed) mutableState.value = WatchManualPowerState(true, automaticallyEnabled = true)
        } else {
            if (current.enabled && current.automaticallyEnabled) mutableState.value = WatchManualPowerState()
            snoozed = false
        }
    }
}

internal val LocalWatchManualPowerMode = staticCompositionLocalOf<WatchManualPowerMode?> { null }
