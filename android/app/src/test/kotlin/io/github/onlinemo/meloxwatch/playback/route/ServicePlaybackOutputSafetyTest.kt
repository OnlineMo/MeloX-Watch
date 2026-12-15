package io.github.onlinemo.meloxwatch.playback.route

import android.app.Application
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.onlinemo.meloxwatch.playback.PlaybackAudioFocusOwner
import java.lang.reflect.Proxy
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** 原路由票据与焦点门经过受控平台输入；不能作为设备发声或瞬时外放窗口证据。 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class ServicePlaybackOutputSafetyTest {
    @Test fun missingNoisyStillStopsOnActualRerouteAndDeviceRemovalAndOldFocusCannotResume() {
        val application: Application = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(application).grantPermissions(application.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val audio = checkNotNull(application.getSystemService(AudioManager::class.java))
        val shadow = Shadows.shadowOf(audio)
        shadow.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        val outputs = Outputs()
        val player = OutputPlayer()
        lateinit var safety: ServicePlaybackOutputSafety
        lateinit var focus: PlaybackAudioFocusOwner
        lateinit var fixture: RouteTestFixture
        fixture = RouteTestFixture(executor = Executor { Handler(Looper.getMainLooper()).post(it) }, onChanged = {
            safety.actualRouteChanged(fixture.route.cachedDeviceId(), player.playing)
        })
        safety = ServicePlaybackOutputSafety(outputs, onPause = {
            focus.userPause()
            fixture.route.setPlaybackActive(false)
            player.player.pause()
        })
        focus = PlaybackAudioFocusOwner(application, player = { player.player }, backendGeneration = { 1L },
            ensureForeground = { true }, pauseQueue = { player.player.pause() }, checkpoint = {},
            resumeQueue = { if (safety.requestPlay()) focus.requestPlay() }, onFailure = { throw AssertionError(it) })
        try {
            safety.bindBackend(Any())
            val source = fixture.attach(FakeRoutingSource().also { it.deviceId = 1 })
            fun confirmedPlay() {
                assertFalse(safety.requestPlay())
                assertTrue(safety.confirmOutput(checkNotNull(safety.state.value.confirmationId)))
                assertTrue(safety.requestPlay())
                assertTrue(focus.requestPlay())
                fixture.route.setPlaybackActive(true)
                Shadows.shadowOf(Looper.getMainLooper()).idle()
            }
            confirmedPlay()
            assertTrue(safety.state.value.actualOutputKnown)

            // 明确暂停撤销焦点意图，但连续有效的已核实输出允许原普通 Play 恢复。
            safety.userPause()
            focus.userPause()
            fixture.route.setPlaybackActive(false)
            player.player.pause()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse(safety.state.value.actualOutputKnown)
            assertTrue(safety.state.value.expectedOutputKnown)
            assertEquals(null, safety.state.value.confirmationId)
            assertTrue(safety.requestPlay())
            assertTrue(focus.requestPlay())
            fixture.route.setPlaybackActive(true)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(safety.state.value.actualOutputKnown)
            val oldFocus = shadow.lastAudioFocusRequest

            // 没有 noisy 广播，真实路由观察从耳机转到扬声器仍走同一暂停门。
            source.deviceId = 2
            source.callbacks.last().invoke()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse(player.playing)
            assertEquals(PlaybackOutputSafetyIssue.OUTPUT_CHANGED, safety.state.value.issue)
            oldFocus.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            assertFalse(player.playing)

            source.deviceId = 1
            confirmedPlay()
            val secondFocus = shadow.lastAudioFocusRequest
            outputs.values = listOf(PlaybackOutputDevice(2, PlaybackOutputKind.SPEAKER))
            outputs.callbacks.last().invoke(listOf(PlaybackOutputDevice(1, PlaybackOutputKind.PERSONAL)))
            assertFalse(player.playing)
            assertEquals(PlaybackOutputSafetyIssue.HEADPHONES_DISCONNECTED, safety.state.value.issue)
            outputs.values = Outputs.initial
            outputs.callbacks.last().invoke(emptyList())
            secondFocus.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            assertFalse(player.playing)
            assertFalse(safety.requestPlay())
        } finally {
            safety.close()
            focus.close()
            fixture.route.close()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun expiredConfirmationAndUnknownRouteFailureCannotUseStaleBackendConsent() {
        val outputs = Outputs()
        var pauses = 0
        var clockElapsed = 1_000L
        var routePlaying = false
        lateinit var safety: ServicePlaybackOutputSafety
        lateinit var fixture: RouteTestFixture
        safety = ServicePlaybackOutputSafety(outputs, elapsedRealtime = { clockElapsed }, onPause = {
            pauses += 1
            assertTrue(fixture.route.safetyObservationFailed())
            routePlaying = false
            fixture.route.setPlaybackActive(false)
            // 原暂停会刷新路由状态；同一次故障回读不能递归暂停。
            safety.actualRouteChanged(fixture.route.cachedDeviceId(), playing = false,
                observationFailed = fixture.route.safetyObservationFailed())
        })
        fixture = RouteTestFixture(executor = Executor { Handler(Looper.getMainLooper()).post(it) }, onChanged = {
            safety.actualRouteChanged(fixture.route.cachedDeviceId(), routePlaying,
                observationFailed = fixture.route.safetyObservationFailed())
        })
        try {
            safety.bindBackend(Any())
            assertFalse(safety.requestPlay())
            val oldToken = checkNotNull(safety.state.value.confirmationId)
            val oldCallback = outputs.callbacks.last()
            safety.bindBackend(Any())
            oldCallback(listOf(PlaybackOutputDevice(1, PlaybackOutputKind.PERSONAL)))
            assertEquals(0, pauses)
            assertFalse(safety.confirmOutput(oldToken))

            assertFalse(safety.requestPlay())
            val expiring = checkNotNull(safety.state.value.confirmationId)
            clockElapsed += ServicePlaybackOutputSafety.CONFIRMATION_TTL_MS / 2L
            assertFalse(safety.requestPlay())
            assertEquals(expiring, safety.state.value.confirmationId)
            clockElapsed += ServicePlaybackOutputSafety.CONFIRMATION_TTL_MS / 2L
            assertFalse(safety.confirmOutput(expiring))
            val renewed = checkNotNull(safety.state.value.confirmationId)
            assertNotEquals(expiring, renewed)
            clockElapsed += ServicePlaybackOutputSafety.CONFIRMATION_TTL_MS
            assertFalse(safety.requestPlay())
            val offered = checkNotNull(safety.state.value.confirmationId)
            assertNotEquals(renewed, offered)
            clockElapsed -= 1L
            assertFalse(safety.confirmOutput(offered))

            outputs.failRead = true
            assertFalse(safety.requestPlay())
            val failedToken = checkNotNull(safety.state.value.confirmationId)
            assertFalse(safety.state.value.deviceObservationAvailable)
            outputs.failRead = false
            assertFalse(safety.confirmOutput(failedToken))
            assertTrue(safety.confirmOutput(checkNotNull(safety.state.value.confirmationId)))
            assertTrue(safety.requestPlay())
            val source = fixture.attach(FakeRoutingSource().also { it.deviceId = null })
            routePlaying = true
            fixture.route.setPlaybackActive(true)
            assertFalse(fixture.route.cachedState().known)
            // 路由状态仍 unknown，真实 source 读失败必须经原 publish 回调通知安全门。
            source.readFailure = true
            fixture.route.read()
            source.readFailure = false
            fixture.route.read()
            assertTrue(fixture.route.safetyObservationFailed())
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, pauses)
            assertFalse(safety.state.value.actualOutputKnown)
            assertEquals(PlaybackOutputSafetyIssue.OBSERVATION_UNAVAILABLE, safety.state.value.issue)
            assertFalse(fixture.route.safetyObservationFailed())
            safety.close()
            outputs.callbacks.last().invoke(listOf(PlaybackOutputDevice(1, PlaybackOutputKind.PERSONAL)))
            assertEquals(1, pauses)
            assertFalse(safety.confirmOutput(failedToken))
        } finally {
            safety.close()
            fixture.route.close()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun refreshingOnlyAgingPendingTicketsDoesNotGrantOutputPermission() {
        val outputs = Outputs()
        var clockElapsed = 1_000L
        var pauses = 0
        val safety = ServicePlaybackOutputSafety(outputs, onPause = { pauses++ }, elapsedRealtime = { clockElapsed })
        try {
            safety.bindBackend(Any())
            safety.refreshPendingConfirmation("00000000-0000-0000-0000-000000000001")
            assertEquals(null, safety.state.value.confirmationId)
            assertFalse(safety.requestPlay())
            val original = checkNotNull(safety.state.value.confirmationId)
            clockElapsed += ServicePlaybackOutputSafety.CONFIRMATION_TTL_MS / 2L - 1L
            safety.refreshPendingConfirmation(original)
            assertEquals(original, safety.state.value.confirmationId)
            clockElapsed += 1L
            safety.refreshPendingConfirmation(original)
            val refreshed = checkNotNull(safety.state.value.confirmationId)
            assertNotEquals(original, refreshed)
            assertFalse(safety.confirmOutput(original))
            assertFalse(safety.requestPlay())
            assertEquals(0, pauses)
            assertTrue(safety.confirmOutput(refreshed))
            assertTrue(safety.requestPlay())
            safety.refreshPendingConfirmation(refreshed)
            assertEquals(null, safety.state.value.confirmationId)
        } finally { safety.close() }
    }

    @Test fun refreshKeepsExpiryInventoryAndBackendBoundToTheNewExplicitConfirmation() {
        val outputs = Outputs()
        var clockElapsed = 1_000L
        val safety = ServicePlaybackOutputSafety(outputs, onPause = { throw AssertionError("Prompt read paused playback") },
            elapsedRealtime = { clockElapsed })
        try {
            safety.bindBackend(Any())
            assertFalse(safety.requestPlay())
            val expired = checkNotNull(safety.state.value.confirmationId)
            clockElapsed += ServicePlaybackOutputSafety.CONFIRMATION_TTL_MS
            safety.refreshPendingConfirmation(expired)
            val refreshed = checkNotNull(safety.state.value.confirmationId)
            assertNotEquals(expired, refreshed)
            assertFalse(safety.confirmOutput(expired))
            assertFalse(safety.requestPlay())
            clockElapsed += ServicePlaybackOutputSafety.CONFIRMATION_TTL_MS / 2L
            val priorReads = outputs.reads
            safety.refreshPendingConfirmation(expired)
            assertEquals(refreshed, safety.state.value.confirmationId)
            assertEquals(priorReads, outputs.reads)
            outputs.values = listOf(PlaybackOutputDevice(2, PlaybackOutputKind.SPEAKER))
            assertFalse(safety.confirmOutput(refreshed))
            val rebound = checkNotNull(safety.state.value.confirmationId)
            assertNotEquals(refreshed, rebound)
            assertTrue(safety.confirmOutput(rebound))
            assertTrue(safety.requestPlay())
            safety.bindBackend(Any())
            safety.refreshPendingConfirmation(rebound)
            assertEquals(null, safety.state.value.confirmationId)
            assertFalse(safety.confirmOutput(rebound))
        } finally { safety.close() }
    }

    private class Outputs : PlaybackOutputDevices {
        var values = initial
        var failRead = false
        var reads = 0
        val callbacks = mutableListOf<(List<PlaybackOutputDevice>?) -> Unit>()
        override fun read(): List<PlaybackOutputDevice> {
            reads++
            if (failRead) throw SecurityException("Output inventory unavailable")
            return values
        }
        override fun observe(changed: (List<PlaybackOutputDevice>?) -> Unit): RoutingListenerRemoval {
            callbacks += changed
            return RoutingListenerRemoval { }
        }
        companion object {
            val initial = listOf(PlaybackOutputDevice(1, PlaybackOutputKind.PERSONAL), PlaybackOutputDevice(2, PlaybackOutputKind.SPEAKER))
        }
    }

    private class OutputPlayer {
        var playing = false
        val player: Player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.singleOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "OutputPlayer"
                "getCurrentMediaItem" -> MediaItem.Builder().setMediaId("output-fixture").build()
                "getPlayerError" -> null
                "getPlayWhenReady", "isPlaying" -> playing
                "play" -> {
                    playing = true
                    null
                }
                "pause" -> {
                    playing = false
                    null
                }
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    Float::class.javaPrimitiveType -> 0f
                    else -> null
                }
            }
        } as Player
    }
}
