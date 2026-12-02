package io.github.onlinemo.meloxwatch.playback.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class OutputPreferenceSafetyTest {
    @Test fun aPreferenceCannotBorrowOldPermissionAndFallbackPausesBeforeAnotherExplicitResume() {
        var pauses = 0
        val devices = object : PlaybackOutputDevices {
            override fun read() = listOf(PlaybackOutputDevice(1, PlaybackOutputKind.SPEAKER), PlaybackOutputDevice(2, PlaybackOutputKind.PERSONAL))
            override fun observe(changed: (List<PlaybackOutputDevice>?) -> Unit) = RoutingListenerRemoval { }
        }
        val safety = ServicePlaybackOutputSafety(devices, { pauses++ })
        try {
            safety.bindBackend(Any())
            assertFalse(safety.requestPlay())
            assertTrue(safety.confirmOutput(checkNotNull(safety.state.value.confirmationId)))
            safety.actualRouteChanged(1, playing = true)
            assertTrue(safety.state.value.expectedOutputKnown)
            safety.userPause()
            safety.preferenceChanged(2)
            assertFalse(safety.requestPlay())
            assertTrue(safety.confirmOutput(checkNotNull(safety.state.value.confirmationId)))
            safety.actualRouteChanged(1, playing = true)
            assertEquals(1, pauses)
            assertEquals(PlaybackOutputSafetyIssue.OUTPUT_CHANGED, safety.state.value.issue)
            assertTrue(safety.confirmOutput(checkNotNull(safety.state.value.confirmationId)))
            safety.actualRouteChanged(2, playing = true)
            assertEquals(1, pauses)
            safety.userPause()
            safety.preferenceChanged()
            assertFalse(safety.requestPlay())
            assertTrue(safety.confirmOutput(checkNotNull(safety.state.value.confirmationId)))
            safety.actualRouteChanged(1, playing = true)
            assertEquals(1, pauses)
        } finally { safety.close() }
    }
}
