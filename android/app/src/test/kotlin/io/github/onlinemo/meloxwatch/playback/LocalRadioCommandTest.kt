package io.github.onlinemo.meloxwatch.playback

import androidx.media3.common.util.UnstableApi
import androidx.media3.session.SessionResult
import io.github.onlinemo.meloxwatch.model.QueueMode
import io.github.onlinemo.meloxwatch.model.QueueRepeatMode
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.ui.radioCommandResultIssue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 命令/ACK协议和Long池边界；不运行播放服务、解码器或设备。 */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE)
class LocalRadioCommandTest {
    @Test fun theRadioCommandPreservesFullLongCountWithoutRowsOrAnInventedSelectedTrack() {
        val input = command(Long.MAX_VALUE)
        val args = PlaybackCommands.libraryArguments(input)
        assertEquals(input, PlaybackCommands.readLibrary(args))
        assertFalse(args.containsKey("entries"))
        assertFalse(args.containsKey("uri"))
        assertFalse(args.containsKey("track"))
        val first = libraryReplacementStart(input)
        assertTrue(first in 0L until Long.MAX_VALUE)
        assertEquals(first, libraryReplacementStart(PlaybackCommands.readLibrary(args)))
        assertEquals(0L, libraryReplacementStart(command(1L)))
    }

    @Test fun onlyTheExactOriginalReceiptCanAcceptPlayback() {
        val success = SessionResult(SessionResult.RESULT_SUCCESS, PlaybackCommands.operationReceiptArguments("radio-op"))
        assertNull(radioCommandResultIssue(success, "radio-op"))
        assertEquals(QueuePlaybackIssue.SOURCE_CHANGED, radioCommandResultIssue(success, "another-op"))
        assertEquals(QueuePlaybackIssue.SOURCE_CHANGED,
            radioCommandResultIssue(SessionResult(SessionResult.RESULT_SUCCESS), "radio-op"))
        val failure = PlaybackCommands.operationReceiptArguments("radio-op").apply { putString("failure", "CONFLICT") }
        assertEquals(QueuePlaybackIssue.CONFLICT, radioCommandResultIssue(SessionResult(-1, failure), "radio-op"))
    }

    @Test fun malformedRadioModesAndSelectionsCannotBecomeAnInsertionOrPartialPool() {
        rejects { command(205L).copy(mode = QueueMode(shuffle = false, repeat = QueueRepeatMode.LIST)) }
        rejects { command(205L).copy(mode = QueueMode(shuffle = true, repeat = QueueRepeatMode.OFF)) }
        rejects { command(205L).copy(mode = QueueMode(shuffle = true, repeat = QueueRepeatMode.LIST, cycleLimit = 2)) }
        rejects { command(205L).copy(selected = TrackKey(TrackKey.LOCAL_PROVIDER, "selected"), selectedOriginalOrder = 0L) }
        val old = command(205L).copy(action = LibraryQueueAction.REPLACE_COMPLETE_LIST,
            selected = TrackKey(TrackKey.LOCAL_PROVIDER, "selected"), selectedOriginalOrder = 204L)
        assertEquals(204L, libraryReplacementStart(old))
    }

    private fun command(count: Long) = LibraryQueueCommand("frozen-view", "radio-op", null, 0L,
        null, 7L, count, null, null, QueueMode(true, QueueRepeatMode.LIST), LibraryQueueAction.REPLACE_SHUFFLE_POOL)

    private fun rejects(block: () -> Unit) {
        try { block() } catch (_: IllegalArgumentException) { return }
        throw AssertionError("Invalid radio command was accepted")
    }
}
