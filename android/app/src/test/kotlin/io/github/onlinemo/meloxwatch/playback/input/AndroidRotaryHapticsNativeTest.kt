package io.github.onlinemo.meloxwatch.playback.input

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.os.Vibrator
import android.os.VibratorManager
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowVibrator

/** Exercises public Android vibration calls and their real shadow stop timer; no physical-device claim. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class AndroidRotaryHapticsNativeTest {
    @Test(timeout = 30_000L)
    @Config(sdk = [26])
    fun legacyVibratorRejectsAbsentRapidBackgroundAndRetiredFeedbackWithoutSustainingAPulse() {
        assertEquals(26, Build.VERSION.SDK_INT)
        val application = RuntimeEnvironment.getApplication() as Context
        verifyPlatformBoundary(application, requireNotNull(application.getSystemService(Vibrator::class.java)))
    }

    @Test(timeout = 30_000L)
    @Config(sdk = [32])
    fun managerVibratorRejectsAbsentRapidBackgroundAndRetiredFeedbackWithoutSustainingAPulse() {
        assertEquals(32, Build.VERSION.SDK_INT)
        val application = RuntimeEnvironment.getApplication() as Context
        val manager = requireNotNull(application.getSystemService(VibratorManager::class.java))
        verifyPlatformBoundary(application, manager.defaultVibrator)
    }

    private fun verifyPlatformBoundary(application: Context, vibrator: Vibrator) {
        val shadow = Shadow.extract<ShadowVibrator>(vibrator)
        val haptics = AndroidRotaryHaptics(application)
        val owner = RotaryInputContext("playback", 1L, foreground = true)
        fun applied() = RotaryAppliedStep(RotaryStep("playback", 1L, RotaryTarget.MEDIA_VOLUME, 1,
            SystemClock.elapsedRealtime()), changed = true)
        fun advance(milliseconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(milliseconds))
        fun assertShortPulse() {
            assertTrue(shadow.isVibrating())
            if (Build.VERSION.SDK_INT < 31) assertEquals(8L, shadow.getMilliseconds())
            else {
                assertEquals(8L, requireNotNull(shadow.getPattern()).sum())
                assertEquals(-1, shadow.getRepeat())
            }
        }

        shadow.setHasVibrator(false)
        assertFalse(vibrator.hasVibrator())
        val absent = applied()
        haptics.onApplied(absent, owner) { true }
        assertFalse(shadow.isVibrating())
        assertEquals(0L, shadow.getMilliseconds())
        assertNull(shadow.getPattern())
        shadow.setHasVibrator(true)
        assertTrue(vibrator.hasVibrator())
        advance(150L)
        haptics.onApplied(absent, owner) { true }
        assertFalse(shadow.isVibrating())

        advance(1L)
        val first = applied()
        haptics.onApplied(first, owner) { true }
        assertShortPulse()
        for (elapsed in 1L..149L) {
            advance(1L)
            assertEquals(first.step.issuedElapsedMs + elapsed, SystemClock.elapsedRealtime())
            haptics.onApplied(applied(), owner) { true }
            assertEquals("Pulse must stop at 8ms despite rapid feedback at ${elapsed}ms",
                elapsed < 8L, shadow.isVibrating())
        }
        advance(1L)
        val next = applied()
        assertEquals(first.step.issuedElapsedMs + 150L, next.step.issuedElapsedMs)
        haptics.onApplied(next, owner) { true }
        assertShortPulse()
        advance(7L)
        assertTrue(shadow.isVibrating())
        advance(1L)
        assertFalse(shadow.isVibrating())
        advance(150L)
        haptics.onApplied(next, owner) { true }
        assertFalse(shadow.isVibrating())

        for ((context, enabled) in listOf(owner.copy(foreground = false) to true,
            owner.copy(focusToken = "child") to true, owner.copy(settingsRevision = 2L) to true,
            owner.copy(listHasPriority = true) to true, owner to false)) {
            advance(150L)
            val retired = applied()
            haptics.onApplied(retired, context) { enabled }
            assertFalse(shadow.isVibrating())
            haptics.onApplied(retired, owner) { true }
            assertFalse(shadow.isVibrating())
        }
        advance(1L)
        haptics.onApplied(applied(), owner) { true }
        assertShortPulse()
        advance(8L)
        assertFalse(shadow.isVibrating())
    }
}
