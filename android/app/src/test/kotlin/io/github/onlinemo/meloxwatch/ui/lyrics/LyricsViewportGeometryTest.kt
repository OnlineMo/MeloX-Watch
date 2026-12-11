package io.github.onlinemo.meloxwatch.ui.lyrics

import io.github.onlinemo.meloxwatch.data.lyrics.LocalLyricsParser
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsClockMapping
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsUserOffset
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayEffects
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsFocusCoordinateMode
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayState
import io.github.onlinemo.meloxwatch.data.themes.AppearanceOptions
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.ui.watch.WatchLyricsMotionScope
import io.github.onlinemo.meloxwatch.ui.lyrics.entry.LyricsDrawingSource
import kotlin.math.hypot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsViewportGeometryTest {
    @Test
    fun referenceBlurUsesMeasuredDistanceAndKeepsZeroBaseAndUniformBrowsingSharp() {
        val effects = LyricsDisplayEffects(baseBlurIntensity = 1f, distanceBlurIntensity = 1f, uniformBrowseDim = true)
        val far = checkNotNull(lyricsFocusGeometry(120, 0f, 60f, 4, 2))
        assertEquals(2f, far.distance, 0.0001f)
        assertEquals(2f, lyricsReferenceBlur(far, effects, false, false, true), 0.0001f)
        assertEquals(0f, lyricsReferenceBlur(far, effects.copy(baseBlurIntensity = 0f), false, false, true), 0.0001f)
        assertEquals(0f, lyricsReferenceBlur(far, effects, false, true, true), 0.0001f)
        assertEquals(0f, lyricsReferenceBlur(far, effects, false, false, false), 0.0001f)
        assertEquals(0f, lyricsReferenceBlur(null, effects, false, false, true), 0.0001f)
        assertEquals(2.4f, lyricsReferenceBlur(LyricsFocusGeometry(0f, -1), effects, false, false, true), 0.0001f)
        assertEquals(0.7f, lyricsReferenceBlur(LyricsFocusGeometry(0f, 1), effects, false, false, true), 0.0001f)
        assertEquals(0f, lyricsReferenceBlur(LyricsFocusGeometry(1.35f, 2), effects, false, false, true), 0.0001f)
        assertNull(lyricsFocusGeometry(120, Float.NaN, 60f, 4, 2))
        assertNull(lyricsFocusGeometry(120, 0f, 0f, 4, 2))
        assertEquals(37.6f, lyricsReferenceStride(LyricsDisplayOptions(showTranslation = false)), 0.0001f)
    }

    @Test
    fun retiredPowerObservationKeepsTheSameFrameScopeButCannotAuthorizeAReplacementSource() {
        val identity = LyricsDrawingSource("queue", 1L, "entry", 7L)
        val saved = WatchLyricsMotionScope(identity, LyricsDisplayState.Loading, AppearanceOptions(), null, 3L,
            Any(), LyricsClockMapping(), powerSaveMode = false)
        assertTrue(saved.matches(saved.copy(powerSaveMode = null)))
        assertTrue(saved.matches(saved.copy(mapping = null)))
        assertFalse(saved.matches(saved.copy(powerSaveMode = true)))
        assertFalse(saved.matches(saved.copy(identity = identity.copy(sourceGeneration = 8L))))
        assertFalse(saved.matches(saved.copy(backendGeneration = 4L)))
        assertFalse(saved.matches(saved.copy(backupEpoch = Any())))
        assertFalse(saved.matches(saved.copy(appearance = saved.appearance.copy(dynamicBlurEnabled = false))))
        assertFalse(saved.matches(null))
    }

    @Test
    fun representativeRoundWindowsKeepIndependentTouchTargetsAndTheReadingBandInsideThePhysicalCircle() {
        for (size in listOf(192f, 260f)) {
            val window = Window(size, size, round = true)
            val geometry = checkNotNull(layout(window))

            assertTrue(geometry.primaryToolbar != null && geometry.secondaryToolbar != null)
            assertTrue(geometry.lineWidthDp >= 96f - TOLERANCE)
            assertSafe(window, geometry)
        }
    }

    @Test
    fun rectangularWindowsCanUseTheirCornersAndKeepTheFullReadingColumn() {
        for (height in listOf(192f, 260f)) {
            val window = Window(192f, height, round = false)
            val geometry = checkNotNull(layout(window))

            assertTrue(geometry.lineWidthDp >= 160f)
            assertSafe(window, geometry)
        }
        val round = checkNotNull(layout(Window(192f, 192f, round = true)))
        val rectangular = checkNotNull(layout(Window(192f, 192f, round = false)))
        assertTrue(rectangular.lineWidthDp > round.lineWidthDp)
    }

    @Test
    fun systemInsetsPreserveThePhysicalPositionsOfTheUpperControls() {
        val full = checkNotNull(layout(Window(240f, 240f, round = true)))
        val insetWindow = Window(220f, 218f, 240f, 240f, 12f, 8f, round = true)
        val inset = checkNotNull(layout(insetWindow))

        val fullPrimary = checkNotNull(full.primaryToolbar)
        val insetPrimary = checkNotNull(inset.primaryToolbar)
        assertEquals(fullPrimary.leftDp, insetPrimary.leftDp + 12f, TOLERANCE)
        assertEquals(fullPrimary.topDp, insetPrimary.topDp + 8f, TOLERANCE)
        assertSafe(insetWindow, inset)
    }

    @Test
    fun imeAndTopOcclusionDoNotCreateASmallerPhysicalRoundScreen() {
        val full = checkNotNull(layout(Window(240f, 240f, round = true)))
        val imeWindow = Window(240f, 200f, 240f, 240f, round = true)
        val ime = checkNotNull(layout(imeWindow))

        assertEquals(checkNotNull(full.primaryToolbar).leftDp, checkNotNull(ime.primaryToolbar).leftDp, TOLERANCE)
        assertEquals(checkNotNull(full.primaryToolbar).topDp, checkNotNull(ime.primaryToolbar).topDp, TOLERANCE)
        assertTrue(ime.bodyHeightDp < full.bodyHeightDp)
        assertSafe(imeWindow, ime)
        val occludedWindow = Window(240f, 152f, 240f, 240f, topInset = 80f, round = true)
        assertSafe(occludedWindow, checkNotNull(layout(occludedWindow)))
    }

    @Test
    fun anchorAndMarginChoicesKeepACentralReadableBandRatherThanClippingItsCorners() {
        val window = Window(192f, 192f, round = true)
        for (anchor in listOf(0.25f, 0.5f, 0.75f)) {
            val options = LyricsDisplayOptions(anchorFraction = anchor, horizontalMarginDp = 24f)
            val geometry = checkNotNull(layout(window, options = options))

            assertTrue(geometry.lineWidthDp >= 96f - TOLERANCE)
            assertSafe(window, geometry)
        }
    }

    @Test
    fun pagesWithoutToolbarActionsAndTinyViewportsKeepTheScrollingPath() {
        val window = Window(192f, 192f, round = true)
        val noToolbar = checkNotNull(layout(window, toolbarControls = 0))
        assertNull(noToolbar.primaryToolbar)
        assertNull(noToolbar.secondaryToolbar)
        assertEquals(0f, noToolbar.bodyTopDp, TOLERANCE)
        assertEquals(window.height, noToolbar.bodyHeightDp, TOLERANCE)

        val tiny = checkNotNull(layout(Window(48f, 80f, round = false)))
        assertNull(tiny.primaryToolbar)
        assertNull(tiny.secondaryToolbar)
        assertTrue(tiny.bodyHeightDp > 0f && tiny.lineWidthDp > 0f)
    }

    @Test
    fun invalidInputsCannotProduceInvalidGeometryAndFiniteLargeInputsCannotOverflowSquaredDistances() {
        assertNull(layout(Window(Float.NaN, 192f, round = true)))
        assertNull(layout(Window(192f, Float.POSITIVE_INFINITY, round = true)))
        assertNull(layout(Window(192f, 0f, round = true)))
        assertNull(layout(Window(192f, 192f, leftInset = -1f, round = true)))
        assertNull(layout(Window(192f, 192f, round = true), toolbarControls = 3))
        assertNull(layout(Window(192f, 192f, round = true), fontScale = Float.NaN))

        val options = LyricsDisplayOptions(anchorFraction = Float.NaN, horizontalMarginDp = Float.POSITIVE_INFINITY)
        val normalWindow = Window(192f, 192f, round = true)
        assertSafe(normalWindow, checkNotNull(layout(normalWindow, options = options)))
        val large = checkNotNull(layout(Window(Float.MAX_VALUE, Float.MAX_VALUE, round = true)))
        assertTrue(listOf(large.bodyTopDp, large.bodyHeightDp, large.lineLeftDp, large.lineWidthDp,
            large.anchorDp, large.beforePaddingDp, large.afterPaddingDp).all { it.isFinite() })
        assertTrue(large.lineWidthDp > 0f)
        assertNull(large.secondaryToolbar)
    }

    @Test
    fun measuredLongBlocksStartAtTheVisibleTopAndShortBlocksRemainCentered() {
        val geometry = checkNotNull(layout(Window(192f, 192f, round = true)))
        val anchor = geometry.anchorDp
        val shortHeight = 40
        val shortOffset = lyricsAnchorScrollOffset(shortHeight, anchor)
        assertEquals(anchor, anchor - shortOffset + shortHeight / 2f, TOLERANCE)

        val longHeight = 320
        val longOffset = lyricsAnchorScrollOffset(longHeight, anchor)
        assertTrue(kotlin.math.abs(anchor - longOffset) <= 0.5f)
        assertTrue(longHeight > geometry.bodyHeightDp)
        assertEquals(0, lyricsAnchorScrollOffset(longHeight, Float.NaN))
    }

    @Test
    fun windowFocusKeepsItsPhysicalPositionAcrossInsetsAndContentAreaRetainsItsOriginalMeaning() {
        for (round in listOf(false, true)) {
            val options = LyricsDisplayOptions(anchorFraction = 0.75f,
                focusCoordinateMode = LyricsFocusCoordinateMode.WINDOW, windowFocusFraction = 0.5f)
            for (window in listOf(Window(240f, 240f, round = round),
                    Window(220f, 218f, 240f, 240f, 12f, 8f, round = round))) {
                val geometry = checkNotNull(layout(window, options = options))
                assertEquals(152.4f, window.topInset + geometry.bodyTopDp + geometry.anchorDp, TOLERANCE)
                assertSafe(window, geometry)
            }
        }
        val rectangular = Window(240f, 240f, round = false)
        val short = checkNotNull(layout(Window(192f, 100f, round = false), toolbarControls = 0,
            options = LyricsDisplayOptions(textSizeSp = 32f, focusCoordinateMode = LyricsFocusCoordinateMode.WINDOW,
                windowFocusFraction = 0.5f)))
        assertEquals(68f, short.anchorDp, TOLERANCE)
        val legacy = checkNotNull(layout(rectangular, options = LyricsDisplayOptions(anchorFraction = 0.75f,
            focusCoordinateMode = LyricsFocusCoordinateMode.CONTENT_AREA, windowFocusFraction = 0.12f)))
        assertEquals(legacy.bodyHeightDp * 0.75f, legacy.anchorDp, TOLERANCE)
        val roundWindow = Window(192f, 192f, round = true)
        val constrained = checkNotNull(layout(roundWindow, options = LyricsDisplayOptions(
            focusCoordinateMode = LyricsFocusCoordinateMode.WINDOW, windowFocusFraction = 0.12f,
            effects = LyricsDisplayEffects(currentLineScale = 1.15f)), fontScale = 2f))
        assertSafe(roundWindow, constrained)
        val readingCenter = constrained.bodyTopDp + constrained.anchorDp
        val halfBand = 18f * 1.15f * 2f * 1.4f / 2f + 8f
        for (x in listOf(constrained.lineLeftDp, constrained.lineLeftDp + constrained.lineWidthDp)) {
            for (y in listOf(readingCenter - halfBand, readingCenter + halfBand)) {
                assertTrue(hypot(x.toDouble() - 96.0, y.toDouble() - 96.0) <= 88.0 + TOLERANCE)
            }
        }
    }

    @Test
    fun displayAdvanceChangesTheVisibleLineWithoutChangingTheConfirmedSeekOrUnknownClock() = runBlocking {
        val document = LocalLyricsParser().parse("[00:01]one\n[00:02]two".toByteArray())
        val mapping = LyricsClockMapping(userOffset = LyricsUserOffset(200))
        assertNull(lyricsDisplayFrame(document, 900L, mapping, visible = true, bound = true).position)
        val advanced = lyricsDisplayFrame(document, lyricsVisualMediaPosition(900L, 400), mapping, visible = true, bound = true)
        assertEquals(0, advanced.anchorIndex)
        val identity = LyricsPageIdentity(TrackKey("local", "geometry-track"), "queue", "entry", 1L)
        val preview = checkNotNull(lyricsPlayPreview(identity, document, 0, 10_000L, mapping, canSeek = true))
        assertEquals(1_200L, preview.target.mediaPositionMs)
        assertEquals(mapping, preview.clockMapping)
        assertEquals(-1L, lyricsVisualMediaPosition(-1L, 800))
        assertEquals(-1L, lyricsVisualMediaPosition(Long.MAX_VALUE, 800))
        assertNull(lyricsDisplayFrame(document, lyricsVisualMediaPosition(50L, -100), mapping, visible = true, bound = true).position)
        assertEquals(0, checkNotNull(lyricsFocusGeometry(0, 0f, 60f, 3, 3)).relativeLine)
        assertEquals(-2, checkNotNull(lyricsFocusGeometry(0, 0f, 60f, 1, 3)).relativeLine)
        assertEquals(2, checkNotNull(lyricsFocusGeometry(0, 0f, 60f, Int.MAX_VALUE, 0)).relativeLine)
        assertEquals(0, checkNotNull(lyricsFocusGeometry(0, 0f, 60f, 3, null)).relativeLine)
        val timed = LocalLyricsParser().parse("[00:00]<00:01>one<00:02>two<00:03>".toByteArray())
        val line = timed.timeline.line(0)
        assertEquals(0, lyricsCompletedPrefixEnd(line, 500L, null))
        val wordPosition = checkNotNull(timed.timeline.position(2_500L))
        assertEquals(3, lyricsCompletedPrefixEnd(line, wordPosition.lyricTimeMs, timed.timeline.word(0, wordPosition)))
        assertEquals(6, lyricsCompletedPrefixEnd(line, 3_500L, null))
    }

    private data class Window(
        val width: Float,
        val height: Float,
        val physicalWidth: Float = width,
        val physicalHeight: Float = height,
        val leftInset: Float = 0f,
        val topInset: Float = 0f,
        val round: Boolean,
    )

    private fun layout(
        window: Window,
        toolbarControls: Int = 2,
        options: LyricsDisplayOptions = LyricsDisplayOptions(),
        fontScale: Float = 1f,
    ): LyricsViewportGeometry? = lyricsViewportGeometry(
        window.width, window.height, window.physicalWidth, window.physicalHeight,
        window.leftInset, window.topInset, window.round, toolbarControls, options, fontScale = fontScale,
    )

    // 断言实际触区和中央阅读带的边界，不复制布局选择算法；这些定义留给云端执行。
    private fun assertSafe(window: Window, geometry: LyricsViewportGeometry) {
        assertTrue(geometry.bodyTopDp >= -TOLERANCE)
        assertTrue(geometry.bodyHeightDp > 0f)
        assertTrue(geometry.bodyTopDp + geometry.bodyHeightDp <= window.height + TOLERANCE)
        assertTrue(geometry.beforePaddingDp >= 0f && geometry.afterPaddingDp >= 0f)
        assertTrue(geometry.lineLeftDp >= -TOLERANCE)
        assertTrue(geometry.lineWidthDp > 0f)
        assertTrue(geometry.lineLeftDp + geometry.lineWidthDp <= window.width + TOLERANCE)
        val centerX = window.physicalWidth / 2.0 - window.leftInset
        val centerY = window.physicalHeight / 2.0 - window.topInset
        val radius = minOf(window.physicalWidth, window.physicalHeight) / 2.0 - 8.0
        val slots = listOfNotNull(geometry.primaryToolbar, geometry.secondaryToolbar)
        for (slot in slots) {
            assertTrue(slot.leftDp >= -TOLERANCE && slot.leftDp + 48f <= window.width + TOLERANCE)
            assertTrue(slot.topDp >= -TOLERANCE && slot.topDp + 48f <= window.height + TOLERANCE)
            assertTrue(slot.topDp + 48f + 8f <= geometry.bodyTopDp + TOLERANCE)
            if (window.round) {
                assertTrue(hypot(slot.leftDp + 24.0 - centerX, slot.topDp + 24.0 - centerY) + 24.0 <= radius + TOLERANCE)
            }
        }
        if (slots.size == 2) {
            val first = slots[0]
            val second = slots[1]
            assertTrue(hypot(first.leftDp - second.leftDp, first.topDp - second.topDp) >= 54f - TOLERANCE)
        }
        val readingCenter = geometry.bodyTopDp + geometry.anchorDp
        val halfBand = minOf(24f, geometry.bodyHeightDp / 2f)
        assertTrue(readingCenter - halfBand >= -TOLERANCE)
        assertTrue(readingCenter + halfBand <= window.height + TOLERANCE)
        if (window.round) {
            for (x in listOf(geometry.lineLeftDp, geometry.lineLeftDp + geometry.lineWidthDp)) {
                for (y in listOf(readingCenter - halfBand, readingCenter + halfBand)) {
                    assertTrue(hypot(x.toDouble() - centerX, y.toDouble() - centerY) <= radius + TOLERANCE)
                }
            }
        }
    }

    companion object { private const val TOLERANCE = 0.002f }
}
