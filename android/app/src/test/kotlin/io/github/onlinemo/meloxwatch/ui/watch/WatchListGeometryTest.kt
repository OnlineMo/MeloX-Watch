package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import io.github.onlinemo.meloxwatch.data.themes.BackgroundRoundClip
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchListGeometryTest {
    @Test fun roundedMinimumHeightKeepsItsValidTouchArea() {
        val geometry = WatchListGeometry(BackgroundRoundClip(233f, 233f, 233f),
            Offset.Zero, 466f, 466f, 1f, 0f, 16f)
        // These lower endpoints reproduce the ARMv7 draw failures after height rounding.
        for ((top, bottom) in listOf(11.000004f to 107f, 14.500004f to 110.5f,
            27.500004f to 123.5f, 200f to 296f)) {
            assertTrue(geometry.hasTouchArea(Rect(100f, top, 366f, bottom), 96f))
        }
        assertFalse(geometry.hasTouchArea(Rect(100f, 14.5f, 366f, 60.5f), 96f))
    }
}
