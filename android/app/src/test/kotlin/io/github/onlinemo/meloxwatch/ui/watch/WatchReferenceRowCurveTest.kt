package io.github.onlinemo.meloxwatch.ui.watch

import io.github.onlinemo.meloxwatch.data.themes.BackgroundRoundClip
import org.junit.Assert.assertEquals
import org.junit.Test

/** Numeric samples from the frozen reference, including the fade and full-size plateau boundaries. */
class WatchReferenceRowCurveTest {
    @Test
    fun frozenReferenceSamplesPreserveCurveAndOpacityQuantization() {
        val circle = BackgroundRoundClip(96f, 96f, 96f)
        val samples = arrayOf(
            doubleArrayOf(12.0, 0.5, 0.0),
            doubleArrayOf(24.0, 0.5, 0.0),
            doubleArrayOf(30.0, 0.588, 0.37),
            doubleArrayOf(40.0, 0.765, 1.0),
            doubleArrayOf(48.0, 0.871, 1.0),
            doubleArrayOf(60.0, 1.0, 1.0),
            doubleArrayOf(96.0, 1.0, 1.0),
            doubleArrayOf(144.0, 0.871, 1.0),
            doubleArrayOf(152.0, 0.765, 1.0),
            doubleArrayOf(162.0, 0.588, 0.37),
            doubleArrayOf(168.0, 0.5, 0.0),
        )
        for (sample in samples) {
            val raw = watchReferenceRowRawScale(circle, sample[0], 52, 148f, 15f, 8f)
            assertEquals(sample[1], watchReferenceRowScale(raw), 0.000000001)
            assertEquals(sample[2].toFloat(), watchReferenceRowAlpha(raw), 0.000001f)
        }
        assertEquals(0.985, watchReferenceRowScale(0.985), 0.0)
        assertEquals(1.0, watchReferenceRowScale(0.985001), 0.0)
    }

    @Test
    fun mirroredLayoutEdgesProduceIdenticalPresentedHeights() {
        val circle = BackgroundRoundClip(96f, 96f, 96f)
        // The two anchor representations are mirror images of actual list placement, not a reused original-height center.
        for (top in listOf(0.0, 12.0, 20.0, 32.0, 45.0, 64.0, 84.0, 96.0, 100.0, 120.0, 140.0, 160.0)) {
            val down = watchReferenceRowHeight(circle, top, false, 52, 148f, 15f, 8f)
            val up = watchReferenceRowHeight(circle, 192.0 - top, true, 52, 148f, 15f, 8f)
            assertEquals(down, up)
        }
        assertEquals(26, watchReferenceRowHeight(circle, 12.0, false, 52, 148f, 15f, 8f))
        assertEquals(52, watchReferenceRowHeight(circle, 75.0, false, 52, 148f, 15f, 8f))
    }
}
