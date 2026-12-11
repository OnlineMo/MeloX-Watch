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
import org.junit.Assert.assertNull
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
        var context = PlaybackVolumeModeContext("page:connection:session:backend:settings", saved)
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

            mode.keep()
            val beforeMotion = mode.token
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000L))
            context = context.copy(ownerId = null)
            val intent = requireNotNull(mode.suspendForMotion())
            assertEquals(saved, intent.controls)
            assertEquals(2_000L, mode.motionIntentRemaining(intent))
            assertFalse(mode.active.value)
            assertNull(mode.token)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500L))
            assertEquals(1_500L, mode.motionIntentRemaining(intent))
            context = context.copy(ownerId = "returned-page:connection:session:backend:settings")
            assertTrue(mode.resumeAfterMotion(intent))
            assertNull(mode.motionIntentRemaining(intent))
            assertTrue(mode.active.value)
            assertNotEquals(beforeMotion, mode.token)
            assertFalse(mode.resumeAfterMotion(intent))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_499L))
            assertTrue(mode.active.value)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1L))
            assertFalse(mode.active.value)
            assertNull(mode.token)

            mode.keep()
            context = context.copy(ownerId = null)
            val expired = requireNotNull(mode.suspendForMotion())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3_000L))
            assertNull(mode.motionIntentRemaining(expired))
            context = context.copy(ownerId = "returned-after-deadline")
            assertFalse(mode.resumeAfterMotion(expired))
            assertFalse(mode.active.value)
            assertNull(mode.token)
            assertEquals(saved, context.controls)
        } finally { mode.close(); job.cancel() }
    }

    @Test fun ownerSettingsAndClosureRetireTheOldDeadlineBeforeAnotherModeCanOpen() {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Unconfined)
        val original = PlaybackVolumeModeContext("page:connection:session:backend:settings", PlaybackControlsPreferences())
        var context = original
        var retireOnChanged = false
        val mode = PlaybackVolumeMode(scope, { context }, {
            if (retireOnChanged) context = context.copy(ownerId = null)
        })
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
            context = original
            mode.keep()
            val beforeMotion = mode.token
            context = original.copy(ownerId = null)
            val waiting = requireNotNull(mode.suspendForMotion())
            assertFalse(mode.resumeAfterMotion(waiting))
            assertNull(mode.token)
            context = original.copy(ownerId = "fresh-returned-owner")
            assertTrue(mode.resumeAfterMotion(waiting))
            assertNotEquals(beforeMotion, mode.token)
            mode.toggle()
            assertFalse(mode.resumeAfterMotion(waiting))

            context = original
            mode.keep()
            context = original.copy(ownerId = null)
            val changedControls = requireNotNull(mode.suspendForMotion())
            context = original.copy(ownerId = "fresh-control-owner", controls = original.controls.copy(rotaryHaptics = true))
            assertFalse(mode.resumeAfterMotion(changedControls))
            context = original.copy(ownerId = "fresh-control-owner")
            assertFalse(mode.resumeAfterMotion(changedControls))
            assertNull(mode.token)

            context = original
            mode.keep()
            context = original.copy(ownerId = null)
            val superseded = requireNotNull(mode.suspendForMotion())
            context = original.copy(ownerId = "fresh-explicit-owner")
            mode.keep()
            context = context.copy(ownerId = null)
            mode.contextChanged()
            context = original.copy(ownerId = "fresh-return-after-explicit-interaction")
            assertFalse(mode.resumeAfterMotion(superseded))

            context = original
            mode.keep()
            context = original.copy(ownerId = null)
            val synchronousRetirement = requireNotNull(mode.suspendForMotion())
            context = original.copy(ownerId = "fresh-synchronous-owner")
            retireOnChanged = true
            assertFalse(mode.resumeAfterMotion(synchronousRetirement))
            assertFalse(mode.active.value)
            assertNull(mode.token)
            retireOnChanged = false
            context = original
            assertFalse(mode.resumeAfterMotion(synchronousRetirement))

            mode.keep()
            context = original.copy(ownerId = null)
            val closing = requireNotNull(mode.suspendForMotion())
            mode.close()
            context = original
            assertFalse(mode.resumeAfterMotion(closing))
            mode.keep()
            assertFalse(mode.active.value)
        } finally { mode.close(); job.cancel() }
    }
}
