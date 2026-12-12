package io.github.onlinemo.meloxwatch.playback.input

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/** Consumes each acknowledged step before requesting a bounded platform pulse. */
internal class AndroidRotaryHaptics(context: Context) {
    private val application = context.applicationContext
    private var state = RotaryHapticState()

    fun onApplied(applied: RotaryAppliedStep, context: RotaryInputContext, enabled: () -> Boolean) {
        val vibrator = try {
            if (Build.VERSION.SDK_INT >= 31) application.getSystemService(VibratorManager::class.java)?.defaultVibrator
            else application.getSystemService(Vibrator::class.java)
        } catch (_: RuntimeException) { null }
        val hasVibrator = try { vibrator?.hasVibrator() == true } catch (_: RuntimeException) { false }
        val decision = RotaryHapticGate.evaluate(state, applied, context, SystemClock.elapsedRealtime(),
            enabled = enabled(), hasVibrator = hasVibrator)
        state = decision.state
        if (decision.requestPulse) {
            try { vibrator?.vibrate(VibrationEffect.createOneShot(RotaryHapticGate.PULSE_DURATION_MS, VibrationEffect.DEFAULT_AMPLITUDE)) }
            catch (_: RuntimeException) { }
        }
    }
}
