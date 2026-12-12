package io.github.onlinemo.meloxwatch.ui.watch

import io.github.onlinemo.meloxwatch.data.library.LocalAudioMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class WatchAppearanceTitleTest {
    /** AC-105-E exercises the actual presentation transform; normal examples are controls only. */
    @Test(timeout = 5_000L)
    fun malformedAndMultilingualBracketTitlesStayNonemptyWithoutRewritingOriginalMetadata() {
        val preserved = listOf(
            "Song (Live (Edit))",
            "曲目（现场 [Remix]）",
            "夜空【ライブ（編集）】",
            "Song (Live",
            "中文标题（现场",
            "夜空【ライブ",
            "Song (Live]",
            "曲目【现场）",
            "夜空）",
            "()",
            "(Live)",
            "（现场）",
            "[Remix]",
            "【ライブ】",
            "（现场） [Remix]",
            "  (Live)  ",
        )
        val controls = listOf(
            "Song (Live)" to "Song",
            "中文标题（现场）" to "中文标题",
            "夜空【ライブ】" to "夜空",
            "Café [Remix]" to "Café",
            "夜空 🎵 Café（现场） [Live]" to "夜空 🎵 Café",
            "A (middle) title" to "A (middle) title",
        )
        for ((original, expected) in preserved.map { it to it } + controls) {
            val metadata = LocalAudioMetadata(title = original, artist = "Synthetic artist",
                artists = listOf("Synthetic artist", "合成艺人"), album = "Synthetic album",
                albumArtist = "Synthetic album artist", durationMs = 120_000L, discNumber = 1, trackNumber = 2)
            val before = metadata.copy(artists = metadata.artists.toList())

            val compact = compactPlaybackTitle(checkNotNull(metadata.title), enabled = true)
            assertEquals("Unexpected presentation for $original", expected, compact)
            assertFalse("Bracket handling must not produce a blank title", compact.isBlank())
            assertEquals("Presentation must preserve the full source title", original, metadata.title)
            assertEquals("Presentation must preserve all parsed metadata", before, metadata)

            assertEquals(original, compactPlaybackTitle(checkNotNull(metadata.title), enabled = false))
            assertEquals("Disabling presentation must also preserve metadata", before, metadata)
        }
    }
}
