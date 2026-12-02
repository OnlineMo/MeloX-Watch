package io.github.onlinemo.meloxwatch.ui.playback

import android.os.Looper
import io.github.onlinemo.meloxwatch.model.PlaybackControlsPreferences
import io.github.onlinemo.meloxwatch.model.RotaryAction
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Deadline and owner definitions only; no media backend or physical-device claims. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class PlaybackVolumeModeTest {
    @Test fun effectiveInteractionExtendsOneDeadlineWithoutChangingSavedControls() {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Unconfined)
        val saved = PlaybackControlsPreferences(rotaryEnabled = false, rotaryAction = RotaryAction.TRACK)
        val context = PlaybackVolumeModeContext("page:connection:session:backend:settings", saved)
        var changes = 0
        val mode = PlaybackVolumeMode(scope, { context }, { changes++ })
        try {
            mode.toggle()
            val token = mode.token
            assertTrue(mode.active.value)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_000L))
            mode.keep()
            assertEquals(token, mode.token)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000L))
            assertTrue(mode.active.value)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_000L))
            assertFalse(mode.active.value)
            assertEquals(2, changes)
            assertEquals(saved, context.controls)
            assertFalse(context.controls.rotaryEnabled)
            assertEquals(RotaryAction.TRACK, context.controls.rotaryAction)
        } finally { mode.close(); job.cancel() }
    }

    @Test fun ownerSettingsAndClosureRetireTheOldDeadlineBeforeAnotherModeCanOpen() {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Unconfined)
        val original = PlaybackVolumeModeContext("page:connection:session:backend:settings", PlaybackControlsPreferences())
        var context = original
        val mode = PlaybackVolumeMode(scope, { context }, {})
        try {
            val replacements = listOf(original.copy(ownerId = null), original.copy(ownerId = "new-connection"),
                original.copy(ownerId = "new-session-or-backend"), original.copy(controls = original.controls.copy(rotaryHaptics = true)))
            for (replacement in replacements) {
                context = original
                mode.keep()
                val oldToken = mode.token
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000L))
                context = replacement
                mode.contextChanged()
                assertFalse(mode.active.value)
                context = original
                mode.keep()
                assertNotEquals(oldToken, mode.token)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_000L))
                assertTrue(mode.active.value)
                mode.toggle()
                assertFalse(mode.active.value)
            }
            mode.close()
            mode.keep()
            assertFalse(mode.active.value)
        } finally { mode.close(); job.cancel() }
    }
}
