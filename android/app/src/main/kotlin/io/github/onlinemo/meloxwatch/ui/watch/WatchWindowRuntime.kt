package io.github.onlinemo.meloxwatch.ui.watch

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.Player
import io.github.onlinemo.meloxwatch.ui.ProbePlaybackState
import io.github.onlinemo.meloxwatch.BuildConfig
import io.github.onlinemo.meloxwatch.data.themes.AppearanceOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class WatchWindowVisibility(
    val resumed: Boolean = false,
    val focused: Boolean = false,
    val interactive: Boolean = false,
    val unlocked: Boolean = false,
) {
    val interactiveAndUnlocked: Boolean get() = interactive && unlocked
    val visible: Boolean get() = resumed && focused && interactiveAndUnlocked
}

internal enum class WatchDisplayState { ACTIVE, DIMMED, OFF }

/** A paused, valid item can still show lyrics; an ended or disconnected item cannot hold the screen. */
internal fun lyricsKeepBrightRequested(
    savedPreference: Boolean,
    selectedLyricsPage: Boolean,
    playback: ProbePlaybackState,
): Boolean = savedPreference && selectedLyricsPage && playback.isConnected && playback.hasMedia &&
    !playback.mediaId.isNullOrBlank() && !playback.hasError &&
    (playback.playbackState == Player.STATE_READY || playback.playbackState == Player.STATE_BUFFERING)

/**
 * One Activity owns this Window flag and its current lyrics lease. System/lifecycle callbacks clear
 * it synchronously, so a hidden composition or a delayed media/UI tick cannot keep the screen awake.
 */
@MainThread
internal class WatchWindowRuntime(
    private val activity: ComponentActivity,
    private val onPowerChanged: () -> Unit = {},
    private val onDisplayRetiring: (WatchDisplayState) -> Unit = {},
    private val onDisplayStateChanged: (WatchDisplayState) -> Unit = {},
    private val onVisibilityChanged: (WatchWindowVisibility) -> Unit = {},
) : AutoCloseable {
    private val power = activity.getSystemService(PowerManager::class.java)
    private val keyguard = activity.getSystemService(KeyguardManager::class.java)
    private val mutableVisibility = MutableStateFlow(WatchWindowVisibility())
    val visibility = mutableVisibility.asStateFlow()
    private val mutablePowerState = MutableStateFlow(WatchPowerSnapshot())
    val powerState = mutablePowerState.asStateFlow()
    private var activePowerLease: Any? = null
    private var powerObservation: PowerObservation? = null
    private var resumed = false
    private var focused = false
    private var interactive = false
    private var unlocked = false
    private var receiverRegistered = false
    private var closed = false
    private var activeLyricsLease: Any? = null
    private var lyricsRequested = false
    private var holdingFlag = false
    private var applicationPowerSaving = false
    private val displayHandler = Handler(Looper.getMainLooper())
    private val mutableDisplayState = MutableStateFlow(WatchDisplayState.OFF)
    val displayState = mutableDisplayState.asStateFlow()
    private var displayPolicy: AppearanceOptions? = null
    private var displayHardwareVisible = false
    private var displayTimerArmed = false
    private var displayRetiring = false
    private val displayTimeout = Runnable {
        displayTimerArmed = false
        if (!closed && mutableVisibility.value.visible && displayPolicy != null && !lyricsStayBright()) {
            changeDisplay(if (allowsDimDisplay()) WatchDisplayState.DIMMED else WatchDisplayState.OFF)
            publish()
        }
    }

    /** This foreground idle policy is not a system ambient entitlement or a screen-wake request. */
    fun setDisplayPolicy(options: AppearanceOptions?) {
        if (closed || displayPolicy == options) return
        val previous = displayPolicy
        displayPolicy = options
        if (options == null) {
            stopDisplayTimer()
            if (mutableDisplayState.value == WatchDisplayState.DIMMED) changeDisplay(WatchDisplayState.OFF)
        } else if (mutableDisplayState.value == WatchDisplayState.DIMMED && !allowsDimDisplay()) {
            changeDisplay(WatchDisplayState.OFF)
        } else if (mutableDisplayState.value == WatchDisplayState.ACTIVE &&
            (previous == null || previous.lowPowerMode != options.lowPowerMode)) armDisplayTimer()
        publish()
    }

    /** The first accepted input only wakes this app's idle surface; it cannot unlock or wake hardware. */
    fun onDisplayActivity(): Boolean {
        if (closed || !mutableVisibility.value.visible) return false
        val waking = mutableDisplayState.value != WatchDisplayState.ACTIVE
        changeDisplay(WatchDisplayState.ACTIVE)
        armDisplayTimer()
        publish()
        return waking
    }

    private fun lyricsStayBright(): Boolean = activeLyricsLease != null && lyricsRequested &&
        !applicationPowerSaving && displayPolicy?.lowPowerMode != true && displayPolicy?.theaterMode != true

    private fun allowsDimDisplay(): Boolean = displayPolicy?.let {
        it.alwaysOnDisplay && !it.lowPowerMode && !it.theaterMode && !applicationPowerSaving
    } == true

    private fun changeDisplay(next: WatchDisplayState) {
        val previous = mutableDisplayState.value
        if (previous == next) return
        if (previous == WatchDisplayState.ACTIVE && next != WatchDisplayState.ACTIVE && displayHardwareVisible) {
            displayRetiring = true
            try { onDisplayRetiring(next) } catch (_: RuntimeException) { }
            finally { displayRetiring = false }
        }
        mutableDisplayState.value = next
        if (BuildConfig.DEBUG) Log.d("MeloXWatchWindow", "display=$previous->$next hardwareVisible=$displayHardwareVisible")
        onDisplayStateChanged(next)
    }

    private fun stopDisplayTimer() {
        displayHandler.removeCallbacks(displayTimeout)
        displayTimerArmed = false
    }

    private fun armDisplayTimer() {
        stopDisplayTimer()
        if (closed || displayRetiring || !displayHardwareVisible || displayPolicy == null || lyricsStayBright() ||
            mutableDisplayState.value != WatchDisplayState.ACTIVE) return
        displayTimerArmed = true
        displayHandler.postDelayed(displayTimeout, if (displayPolicy?.lowPowerMode == true || applicationPowerSaving) 45_000L else 120_000L)
    }

    private fun syncDisplay(visible: Boolean) {
        if (!visible) {
            displayHardwareVisible = false
            stopDisplayTimer()
            changeDisplay(WatchDisplayState.OFF)
            return
        }
        if (!displayHardwareVisible) {
            displayHardwareVisible = true
            changeDisplay(WatchDisplayState.ACTIVE)
        }
        if (lyricsStayBright()) {
            stopDisplayTimer()
            changeDisplay(WatchDisplayState.ACTIVE)
        } else if (mutableDisplayState.value == WatchDisplayState.ACTIVE && !displayTimerArmed) armDisplayTimer()
    }

    fun setApplicationPowerSaving(enabled: Boolean) {
        if (closed || applicationPowerSaving == enabled) return
        applicationPowerSaving = enabled
        publish()
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (closed || !receiverRegistered) return
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF, Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> refreshDeviceState()
            }
        }
    }
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        if (!closed) when (event) {
            Lifecycle.Event.ON_START -> registerScreenReceiver()
            Lifecycle.Event.ON_RESUME -> {
                resumed = true
                focused = activity.window.decorView.hasWindowFocus()
                refreshDeviceState()
            }
            Lifecycle.Event.ON_PAUSE -> {
                resumed = false
                publish()
            }
            Lifecycle.Event.ON_STOP -> {
                resumed = false
                focused = false
                publish()
                unregisterScreenReceiver()
            }
            Lifecycle.Event.ON_DESTROY -> close()
            else -> Unit
        }
    }

    init {
        activity.lifecycle.addObserver(lifecycleObserver)
    }

    /** MainActivity forwards the actual callback; no polling or guessed focus is used. */
    fun windowFocusChanged(hasFocus: Boolean) {
        if (closed) return
        focused = hasFocus
        if (!hasFocus) publish()
        refreshDeviceState()
    }

    fun acquireLyricsLease(): LyricsLease {
        check(!closed) { "The Window owner has been destroyed" }
        val token = Any()
        activeLyricsLease = token
        lyricsRequested = false
        publish()
        return LyricsLease(this, token)
    }

    /** 可见 UI 借用同一 Window owner；过期 lease 不能停止后继的系统观察。 */
    fun acquirePowerLease(): PowerLease? {
        if (closed) return null
        val token = Any()
        activePowerLease = token
        publish()
        return PowerLease(this, token)
    }

    private fun releasePowerLease(token: Any) {
        if (closed || activePowerLease !== token) return
        activePowerLease = null
        publish()
    }

    private fun updateLyricsRequest(token: Any, requested: Boolean) {
        if (closed || activeLyricsLease !== token) return
        lyricsRequested = requested
        if (!requested) publish()
        refreshDeviceState()
    }

    private fun releaseLyricsLease(token: Any) {
        if (closed || activeLyricsLease !== token) return
        activeLyricsLease = null
        lyricsRequested = false
        publish()
    }

    private fun registerScreenReceiver() {
        if (receiverRegistered || closed) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        // All three actions are protected system broadcasts. USER_PRESENT can come from SystemUI,
        // whose UID differs from system_server; the callback only re-reads actual device state.
        ContextCompat.registerReceiver(activity, screenReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        receiverRegistered = true
        refreshDeviceState()
    }

    private fun unregisterScreenReceiver() {
        if (!receiverRegistered) return
        receiverRegistered = false
        activity.unregisterReceiver(screenReceiver)
    }

    private fun refreshDeviceState() {
        try {
            val actualInteractive = power?.isInteractive == true
            val actualUnlocked = keyguard?.isKeyguardLocked == false && keyguard?.isDeviceLocked == false
            interactive = actualInteractive
            unlocked = actualUnlocked
        } catch (_: RuntimeException) {
            // Binder/service failure cannot leave a previously held flag or claim device visibility.
            interactive = false
            unlocked = false
        }
        publish()
    }

    private fun syncPowerObservation(visible: Boolean) {
        val token = activePowerLease
        if (!visible || token == null) {
            retirePowerObservation()
            return
        }
        if (powerObservation?.token === token) return
        retirePowerObservation()
        val observation = PowerObservation(token)
        powerObservation = observation
        observation.start()
    }

    private fun retirePowerObservation() {
        val retired = powerObservation
        powerObservation = null
        retired?.close()
        mutablePowerState.value = WatchPowerSnapshot()
    }

    /** 每次可见期独立 receiver；旧回调不能更新重新进入后的快照。 */
    private inner class PowerObservation(val token: Any) : AutoCloseable {
        private var registered = false
        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (!isCurrent()) return
                when (intent.action) {
                    Intent.ACTION_BATTERY_CHANGED, PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> refresh()
                }
            }
        }

        private fun isCurrent(): Boolean = registered && !closed && powerObservation === this &&
            activePowerLease === token && mutableVisibility.value.visible

        fun start() {
            registered = true
            try {
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_BATTERY_CHANGED)
                    addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                }
                // 两个 action 均为受保护系统广播；回调仅重新读取系统实际状态。
                ContextCompat.registerReceiver(activity, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
                refresh()
            } catch (_: RuntimeException) {
                close()
                if (powerObservation === this) mutablePowerState.value = WatchPowerSnapshot()
            }
        }

        private fun refresh() {
            if (!isCurrent()) return
            val battery = try {
                val actual = activity.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                actual?.let { intent ->
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                    if (scale > 0 && level in 0..scale) (level.toLong() * 100L / scale).toInt() else null
                }
            } catch (_: RuntimeException) { null }
            val powerSave = try { power?.isPowerSaveMode } catch (_: RuntimeException) { null }
            if (isCurrent()) {
                val next = WatchPowerSnapshot(battery, powerSave)
                if (mutablePowerState.value != next) {
                    mutablePowerState.value = next
                    onPowerChanged()
                }
            }
        }

        override fun close() {
            if (!registered) return
            registered = false
            try { activity.unregisterReceiver(receiver) } catch (_: RuntimeException) {
                // 本地 admission 已同步撤销；迟到广播不能恢复观察或保留旧值。
            }
        }
    }

    private fun publish() {
        val snapshot = WatchWindowVisibility(
            resumed = resumed && !closed,
            focused = focused && !closed,
            interactive = interactive && !closed,
            unlocked = unlocked && !closed,
        )
        syncDisplay(snapshot.visible)
        val globalDisplayHold = displayPolicy != null && mutableDisplayState.value != WatchDisplayState.OFF
        val requested = snapshot.visible && (lyricsStayBright() || globalDisplayHold)
        if (requested != holdingFlag) {
            if (requested) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            holdingFlag = requested
        }
        val visibilityChanged = mutableVisibility.value != snapshot
        mutableVisibility.value = snapshot
        if (visibilityChanged) {
            if (BuildConfig.DEBUG) Log.d("MeloXWatchWindow", "resumed=${snapshot.resumed} focused=${snapshot.focused} " +
                "interactive=${snapshot.interactive} unlocked=${snapshot.unlocked} display=${mutableDisplayState.value}")
            // The sole Window source retires memory before returning from focus/system callbacks.
            onVisibilityChanged(snapshot)
        }
        syncPowerObservation(snapshot.visible)
    }

    override fun close() {
        if (closed) return
        closed = true
        activePowerLease = null
        activeLyricsLease = null
        lyricsRequested = false
        publish()
        try {
            unregisterScreenReceiver()
        } finally {
            activity.lifecycle.removeObserver(lifecycleObserver)
        }
    }

    class PowerLease internal constructor(private val owner: WatchWindowRuntime, private val token: Any) : AutoCloseable {
        override fun close() = owner.releasePowerLease(token)
    }

    /** A retired composition cannot clear or re-enable its successor's request. */
    class LyricsLease internal constructor(private val owner: WatchWindowRuntime, private val token: Any) : AutoCloseable {
        fun update(requested: Boolean) = owner.updateLyricsRequest(token, requested)
        override fun close() = owner.releaseLyricsLease(token)
    }
}
