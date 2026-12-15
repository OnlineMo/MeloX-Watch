package io.github.onlinemo.meloxwatch.ui.playback

import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import io.github.onlinemo.meloxwatch.playback.route.PlaybackOutputSafetyCommands
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class ServiceOutputConfirmationClientTest {
    @Test fun onlyPresentedPendingPromptsReadAtABoundedCadenceWithoutPlaybackCommands() {
        var context = OutputConfirmationClientContext(1L, null, true)
        var token = "00000000-0000-0000-0000-000000000001"
        var reads = 0
        val sentTokens = mutableListOf<String>()
        val client = ServiceOutputConfirmationClient({ context }, { token }) { _, command, arguments ->
            assertEquals(PlaybackOutputSafetyCommands.refreshPending, command)
            val sentToken = PlaybackOutputSafetyCommands.readRefresh(arguments)
            assertEquals(token, sentToken)
            sentTokens += sentToken
            reads++
            Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
        val looper = shadowOf(Looper.getMainLooper())
        try {
            client.contextChanged()
            looper.idleFor(Duration.ofMinutes(1L))
            assertEquals(0, reads)
            context = context.copy(visitToken = "player-visit", confirmationPending = false)
            client.contextChanged()
            looper.idle()
            assertEquals(0, reads)
            context = context.copy(confirmationPending = true)
            client.contextChanged()
            looper.idle()
            assertEquals(1, reads)
            token = "00000000-0000-0000-0000-000000000002"
            repeat(10) { client.contextChanged() }
            looper.idle()
            assertEquals(1, reads)
            looper.idleFor(Duration.ofMillis(ServiceOutputConfirmationClient.REFRESH_INTERVAL_MS))
            assertEquals(2, reads)
            assertEquals(listOf("00000000-0000-0000-0000-000000000001", token), sentTokens)
            context = context.copy(confirmationPending = false)
            client.contextChanged()
            looper.idleFor(Duration.ofMinutes(1L))
            assertEquals(2, reads)
        } finally { client.close(); looper.idle() }
    }

    @Test fun retirementCancelsReadsAndAnUnsettledOriginalCannotBeOvertakenOnReturn() {
        var context = OutputConfirmationClientContext(1L, "original-visit", true)
        var token = "00000000-0000-0000-0000-000000000001"
        var reads = 0
        var cancellationAttempts = 0
        val original = SettableFuture.create<SessionResult>()
        val next = SettableFuture.create<SessionResult>()
        val uncancellable = object : ListenableFuture<SessionResult> by original {
            override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
                cancellationAttempts++
                return false
            }
        }
        val client = ServiceOutputConfirmationClient({ context }, { token }) { _, _, arguments ->
            assertEquals(token, PlaybackOutputSafetyCommands.readRefresh(arguments))
            reads++
            if (reads == 1) uncancellable else next
        }
        val looper = shadowOf(Looper.getMainLooper())
        try {
            client.contextChanged()
            looper.idle()
            assertEquals(1, reads)
            context = context.copy(visitToken = null)
            client.contextChanged()
            assertEquals(1, cancellationAttempts)
            looper.idleFor(Duration.ofSeconds(30L))
            assertEquals(1, reads)
            assertFalse(original.isCancelled)
            context = context.copy(connectionGeneration = 2L, visitToken = "replacement-visit")
            token = "00000000-0000-0000-0000-000000000002"
            client.contextChanged()
            looper.idleFor(Duration.ofSeconds(20L))
            assertEquals(1, reads)
            original.set(SessionResult(SessionResult.RESULT_SUCCESS))
            looper.idleFor(Duration.ofMillis(ServiceOutputConfirmationClient.REFRESH_INTERVAL_MS))
            assertEquals(2, reads)
            context = context.copy(visitToken = null)
            client.contextChanged()
            assertTrue(next.isCancelled)
            looper.idleFor(Duration.ofMinutes(1L))
            assertEquals(2, reads)
        } finally { client.close(); looper.idle() }
    }
}
