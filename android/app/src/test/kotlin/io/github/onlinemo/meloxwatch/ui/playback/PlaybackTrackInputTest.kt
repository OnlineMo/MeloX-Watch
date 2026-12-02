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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Callback boundaries only; real service/Room completion and device acceptance are separate. */
class PlaybackTrackInputTest {
    @Test(timeout = 30000L)
    fun trackWithoutSeekAuthorityUsesTheSavedDirectionAndOneSharedSlot() = runBlocking {
        val fixture = Fixture(this)
        try {
            fixture.context = PAGE.copy(controls = CONTROLS.copy(rotaryOrientation = RotaryOrientation.REVERSED))
            assertTrue(fixture.input.rotary(1_000L, 3.0))
            val step = withTimeout(10_000L) { fixture.entered.await() }
            assertEquals(RotaryTarget.TRACK, step.target)
            assertEquals(-1, step.delta)
            assertTrue(fixture.input.busy)
            SeekGestureSurface.entries.forEach { assertNull(fixture.input.begin(it)) }
            assertFalse(fixture.input.rotary(1_100L, 1.0))
            fixture.reply.complete(true)
            fixture.settle()
            assertEquals(1, fixture.calls)
            assertTrue(fixture.applied.single().first.changed)
        } finally { fixture.close() }
    }

    @Test(timeout = 30000L)
    fun aSynchronousPendingObserverRetiresTrackBeforeItsDispatcherStarts() = runBlocking {
        val fixture = Fixture(this)
        val observer = launch(start = CoroutineStart.UNDISPATCHED) {
            fixture.input.rotaryPending.collect { if (it) fixture.input.invalidate() }
        }
        try {
            assertTrue(fixture.input.rotary(1_000L, 1.0))
            fixture.settle()
            assertEquals(0, fixture.calls)
            assertTrue(fixture.applied.isEmpty())
        } finally { observer.cancelAndJoin(); fixture.close() }
    }

    @Test(timeout = 30000L)
    fun itsOwnTrackChangeMayReplaceSeekOwnerWithoutRetiringTheNavigationOwner() = runBlocking {
        val fixture = Fixture(this)
        try {
            assertTrue(fixture.input.rotary(1_000L, 1.0))
            withTimeout(10_000L) { fixture.entered.await() }
            fixture.context = PAGE.copy(serviceOwnerId = "new-seek-owner", durationMs = 15_000L, positionMs = 0L)
            fixture.input.contextChanged()
            assertTrue(fixture.input.busy)
            fixture.reply.complete(true)
            fixture.settle()
            assertTrue(fixture.applied.single().first.changed)
        } finally { fixture.close() }
    }

    @Test(timeout = 30000L)
    fun staleTrackRepliesHoldOccupancyAndCannotPublishSuccess() = runBlocking {
        val retired = listOf(PAGE.copy(navigationOwnerId = "new-session-or-backend"), PAGE.copy(navigationOwnerId = null),
            PAGE.copy(settingsRevision = 2L), PAGE.copy(controlsStateKey = "saving"),
            PAGE.copy(controls = CONTROLS.copy(rotaryAction = RotaryAction.MEDIA_VOLUME)),
            PAGE.copy(mainVisible = false), PAGE.copy(foreground = false), PAGE.copy(listHasPriority = true))
        retired.forEach { context ->
            val fixture = Fixture(this)
            try {
                assertTrue(fixture.input.rotary(1_000L, 1.0))
                withTimeout(10_000L) { fixture.entered.await() }
                fixture.context = context
                fixture.input.contextChanged()
                assertTrue(fixture.input.busy)
                SeekGestureSurface.entries.forEach { assertNull(fixture.input.begin(it)) }
                fixture.reply.complete(true)
                fixture.settle()
                assertTrue(fixture.applied.isEmpty())
            } finally { fixture.close() }
        }
    }

    @Test(timeout = 30000L)
    fun noNavigationOwnerOrUnchangedResultCannotProduceTrackSuccess() = runBlocking {
        val fixture = Fixture(this)
        try {
            fixture.context = PAGE.copy(navigationOwnerId = null)
            assertTrue(fixture.input.rotary(1_000L, 1.0))
            fixture.settle()
            assertEquals(0, fixture.calls)
            fixture.context = PAGE
            fixture.input.contextChanged()
            assertTrue(fixture.input.rotary(1_100L, 1.0))
            withTimeout(10_000L) { fixture.entered.await() }
            fixture.reply.complete(false)
            fixture.settle()
            assertFalse(fixture.applied.single().first.changed)
        } finally { fixture.close() }
    }

    private class Fixture(owner: CoroutineScope) {
        private val job = SupervisorJob(owner.coroutineContext[Job])
        private val scope = CoroutineScope(owner.coroutineContext + job)
        var context = PAGE
        var calls = 0
        val entered = CompletableDeferred<RotaryStep>()
        val reply = CompletableDeferred<Boolean>()
        val applied = mutableListOf<Pair<RotaryAppliedStep, RotaryInputContext>>()
        val input = PlaybackPageInput(scope, { context }, { null }, { false }, { false }, { false },
            { outcome, current -> applied.add(outcome to current) },
            { step, _ -> calls++; entered.complete(step); withContext(NonCancellable) { reply.await() } })
        suspend fun settle() = withTimeout(10_000L) { job.children.toList().forEach { it.join() } }
        suspend fun close() { input.close(); reply.complete(false); job.cancelAndJoin() }
    }

    private companion object {
        val CONTROLS = PlaybackControlsPreferences(rotaryEnabled = true, rotaryAction = RotaryAction.TRACK)
        val PAGE = PlaybackPageInputContext(null, "focus", true, true, true, false, 0L, null,
            CONTROLS, "saved", 1L, navigationOwnerId = "connection:session:backend")
    }
}
