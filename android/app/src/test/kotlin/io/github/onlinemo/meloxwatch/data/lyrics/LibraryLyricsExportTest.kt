package io.github.onlinemo.meloxwatch.data.lyrics

import io.github.onlinemo.meloxwatch.data.lyrics.active.normalizedLibraryLrc
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryLyricsExportTest {
    @Test fun normalizedExportKeepsRealWordBoundariesRepeatedTimesAndTheSourceOffset() = runBlocking {
        val parser = LocalLyricsParser()
        val original = parser.parse(("[offset:75]\n" +
            "[00:01.000]<00:01.000>one <00:01.500>two<00:02.000>\n" +
            "[00:03.000][00:04.000]repeated\nplain\n").toByteArray(Charsets.UTF_8))
        val exported = normalizedLibraryLrc(original)
        val observed = parser.parse(exported)
        assertTrue(String(exported, Charsets.UTF_8).startsWith("[offset:75]\n"))
        assertEquals(original.sourceOffsetMs, observed.sourceOffsetMs)
        assertEquals(original.kind, observed.kind)
        assertEquals(original.sourceLines.map { it.text }, observed.sourceLines.map { it.text })
        assertEquals(original.timeline.size, observed.timeline.size)
        for (index in 0 until original.timeline.size) {
            assertEquals(original.timeline.line(index).startsAtMs, observed.timeline.line(index).startsAtMs)
            assertEquals(original.timeline.line(index).text, observed.timeline.line(index).text)
            assertEquals(original.timeline.line(index).wordTimings, observed.timeline.line(index).wordTimings)
        }
    }

    @Test fun plainTextExportDoesNotCreateTimingOrDiscardText() = runBlocking {
        val parser = LocalLyricsParser()
        val original = parser.parse("First line\n第二行\n\nFinal line\n".toByteArray(Charsets.UTF_8))
        val observed = parser.parse(normalizedLibraryLrc(original))
        assertEquals(LyricsKind.PLAIN_TEXT, observed.kind)
        assertEquals(0, observed.timeline.size)
        assertEquals(original.sourceLines.map { it.text }, observed.sourceLines.map { it.text })
        assertEquals(original.sourceOffsetMs, observed.sourceOffsetMs)
    }
}
