package io.github.onlinemo.meloxwatch.ui.playback

import io.github.onlinemo.meloxwatch.model.PlaybackControlsPreferences
import io.github.onlinemo.meloxwatch.model.RotaryAction
import io.github.onlinemo.meloxwatch.model.RotaryOrientation
import io.github.onlinemo.meloxwatch.playback.input.RotaryAppliedStep
import io.github.onlinemo.meloxwatch.playback.input.RotaryInputContext
import io.github.onlinemo.meloxwatch.playback.input.RotaryStep
import io.github.onlinemo.meloxwatch.playback.input.RotaryTarget
import io.github.onlinemo.meloxwatch.playback.input.SeekGestureSurface
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shared callback-slot definitions only; real service completion and device acceptance stay separate. */
class PlaybackTemporaryVolumeInputTest {
    @Test(timeout = 30000L)
    fun temporaryVolumePreservesTheSavedEnableSwitchDirectionAndTrackMapping() = runBlocking {
        val fixture = Fixture(this)
        try {
            val saved = CONTROLS.copy(rotaryAction = RotaryAction.TRACK, rotaryOrientation = RotaryOrientation.REVERSED)
            fixture.context = PAGE.copy(controls = saved)
            assertTrue(fixture.input.rotary(1_000L, 1.0))
            val step = withTimeout(10_000L) { fixture.entered.await() }
            assertEquals(RotaryTarget.MEDIA_VOLUME, step.target)
            assertEquals(-1, step.delta)
            assertEquals(saved, fixture.captured.single().controls)
            assertEquals("mode-a", fixture.captured.single().temporaryVolumeModeToken)
            fixture.reply.complete(true)
            fixture.settle()
            assertTrue(fixture.applied.single().first.changed)
            assertEquals(0, fixture.trackCalls)
            assertEquals(0, fixture.seekCalls)
            fixture.context = PAGE.copy(controls = saved.copy(rotaryEnabled = false))
            fixture.input.contextChanged()
            assertFalse(fixture.input.rotary(1_100L, 1.0))
            assertEquals(1, fixture.captured.size)
            assertEquals(RotaryAction.TRACK, fixture.context.controls.rotaryAction)
        } finally { fixture.close() }
    }

    @Test(timeout = 30000L)
    fun modeReplacementDropsSameTargetFractionsAndClosureWaitsForTheOriginalVolumeCallback() = runBlocking {
        val fixture = Fixture(this)
        try {
            assertTrue(fixture.input.rotary(1_000L, 0.6))
            fixture.context = PAGE.copy(temporaryVolumeModeToken = "mode-b")
            // A fresh getter must reject residuals even before the host's context notification.
            assertTrue(fixture.input.rotary(1_100L, 0.6))
            assertTrue(fixture.captured.isEmpty())
            assertTrue(fixture.input.rotary(1_200L, 0.4))
            withTimeout(10_000L) { fixture.entered.await() }
            assertTrue(fixture.input.busy)
            fixture.context = PAGE.copy(temporaryVolumeModeToken = null)
            fixture.input.contextChanged()
            assertTrue(fixture.input.busy)
            SeekGestureSurface.entries.forEach { assertNull(fixture.input.begin(it)) }
            assertFalse(fixture.input.rotary(1_300L, 1.0))
            fixture.reply.complete(true)
            fixture.settle()
            assertFalse(fixture.input.busy)
            assertTrue(fixture.applied.isEmpty())
            assertEquals(1, fixture.captured.size)
        } finally { fixture.close() }
    }

    private class Fixture(owner: CoroutineScope) {
        private val job = SupervisorJob(owner.coroutineContext[Job])
        private val scope = CoroutineScope(owner.coroutineContext + job)
        var context = PAGE
        var trackCalls = 0
        var seekCalls = 0
        val entered = CompletableDeferred<RotaryStep>()
        val reply = CompletableDeferred<Boolean>()
        val captured = mutableListOf<PlaybackPageInputContext>()
        val applied = mutableListOf<Pair<RotaryAppliedStep, RotaryInputContext>>()
        val input = PlaybackPageInput(scope, { context }, { seekCalls++; null }, { false }, { seekCalls++; false },
            { false }, { outcome, live -> applied.add(outcome to live) }, { _, _ -> trackCalls++; false },
            { step, page -> captured.add(page); entered.complete(step); withContext(NonCancellable) { reply.await() } })
        suspend fun settle() = withTimeout(10_000L) { job.children.toList().forEach { it.join() } }
        suspend fun close() { input.close(); reply.complete(false); job.cancelAndJoin() }
    }

    private companion object {
        val CONTROLS = PlaybackControlsPreferences(rotaryEnabled = true, rotaryAction = RotaryAction.MEDIA_VOLUME)
        val PAGE = PlaybackPageInputContext(null, "focus", true, true, true, false, 0L, null,
            CONTROLS, "saved", 1L, navigationOwnerId = "session:backend", temporaryVolumeModeToken = "mode-a")
    }
}
