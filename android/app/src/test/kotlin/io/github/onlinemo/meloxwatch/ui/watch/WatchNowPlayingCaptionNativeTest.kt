package io.github.onlinemo.meloxwatch.ui.watch

import android.graphics.Bitmap
import android.graphics.Typeface
import android.os.LocaleList
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import io.github.onlinemo.meloxwatch.data.fonts.initializeNativeLyricsFonts
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Real shaping and painted ink distinguish fallback leading from collisions between captions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WatchNowPlayingCaptionNativeTest {
    @Test fun latinAndCjkKeepTheSameLineBaselinesAndNeverPaintOverTheArtist() {
        initializeNativeLyricsFonts()
        val density = Density(310f / 160f)
        val width = 466f / density.density
        val resolver = createFontFamilyResolver(RuntimeEnvironment.getApplication())
        val measurer = TextMeasurer(resolver, density, LayoutDirection.Ltr)
        val titleStyle = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.SemiBold,
            fontSynthesis = FontSynthesis.None, fontSize = 15.5.sp, lineHeight = 19.5.sp, textAlign = TextAlign.Center)
        val artistStyle = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal,
            fontSynthesis = FontSynthesis.None, fontSize = 14.sp, lineHeight = 17.sp, textAlign = TextAlign.Center,
            platformStyle = PlatformTextStyle(includeFontPadding = false))
        val titleFace = resolver.resolve(FontFamily.Default, FontWeight.SemiBold,
            FontStyle.Normal, FontSynthesis.None).value as Typeface
        val artistFace = resolver.resolve(FontFamily.Default, FontWeight.Normal,
            FontStyle.Normal, FontSynthesis.None).value as Typeface
        val titlePaint = watchHeroTextPaint(titleStyle, titleFace, density, LocaleList.getDefault())
        val artistPaint = watchHeroTextPaint(artistStyle, artistFace, density, LocaleList.getDefault())
        val artistText = "合成艺人"
        assertTrue("Both native fallback chains must contain the synthetic CJK glyphs",
            ("合成标题" + artistText).toSet().all { titlePaint.hasGlyph(it.toString()) && artistPaint.hasGlyph(it.toString()) })
        val artistLayout = measurer.measure(AnnotatedString(artistText), artistStyle, maxLines = 1,
            overflow = TextOverflow.Ellipsis, constraints = Constraints(maxWidth = ((width - 76f) * density.density).roundToInt()))
        val artist = watchHeroTextMeasurement(artistText, artistLayout, artistPaint, density.density, 17f)
        val measured = listOf("Sample Title", "合成标题").map { text ->
            val layout = measurer.measure(AnnotatedString(text), titleStyle, maxLines = 1,
                overflow = TextOverflow.Ellipsis, constraints = Constraints(maxWidth = ((width - 60f) * density.density).roundToInt()))
            layout to watchHeroTextMeasurement(text, layout, titlePaint, density.density, 19.5f)
        }
        assertTrue("The regression must exercise a taller fallback paragraph", measured[1].second.height > measured[0].second.height)
        val geometries = measured.map { (_, title) ->
            checkNotNull(referenceNowPlayingGeometry(width, width, width, width, 0f, 0f, true,
                title.height, artist.height, 1f, titleMeasurement = title, artistMeasurement = artist))
        }
        assertEquals(geometries[0].artwork, geometries[1].artwork)
        assertEquals(geometries[0].artist, geometries[1].artist)
        assertEquals(geometries[0].referenceTransport, geometries[1].referenceTransport)
        assertEquals(geometries[0].title.top + measured[0].second.baseline,
            geometries[1].title.top + measured[1].second.baseline, 0.001f)
        assertEquals((geometries[0].title.top * density.density).roundToInt() + measured[0].first.firstBaseline,
            (geometries[1].title.top * density.density).roundToInt() + measured[1].first.firstBaseline, 0.01f)
        for (index in measured.indices) {
            val (layout, title) = measured[index]
            val geometry = geometries[index]
            val artistFrame = checkNotNull(geometry.artist)
            val titleRows = paintedRows(layout, geometry.title, geometry.centerX, density.density)
            val artistRows = paintedRows(artistLayout, artistFrame, geometry.centerX, density.density)
            assertTrue(titleRows.isNotEmpty())
            assertTrue(artistRows.isNotEmpty())
            assertTrue("Complete title ink must end before any artist ink begins", titleRows.last() < artistRows.first())
            val cover = checkNotNull(geometry.artwork)
            assertTrue(titleRows.first() > ((cover.top + cover.size) * density.density).roundToInt())
            assertNull(referenceNowPlayingGeometry(width, width, width, width, 0f, 0f, true,
                title.height, artist.height, 1f, titleMeasurement = title.copy(inkBottom =
                    artistFrame.top + artist.inkTop - geometry.title.top + 1f), artistMeasurement = artist))
        }
        assertNull(referenceNowPlayingGeometry(width, width, width, width, 0f, 0f, true,
            measured[1].second.height, artist.height, 1f, fontScale = 1.3f,
            titleMeasurement = measured[1].second, artistMeasurement = artist))
    }

    private fun paintedRows(layout: TextLayoutResult, frame: HeroText, centerX: Float, pixelsPerDp: Float): List<Int> {
        val bitmap = Bitmap.createBitmap(466, 466, Bitmap.Config.ARGB_8888)
        try {
            val canvas = ComposeCanvas(bitmap.asImageBitmap())
            canvas.translate(((centerX - frame.width / 2f) * pixelsPerDp).roundToInt().toFloat(),
                (frame.top * pixelsPerDp).roundToInt().toFloat())
            layout.multiParagraph.paint(canvas, ComposeColor.White)
            val pixels = IntArray(466 * 466)
            bitmap.getPixels(pixels, 0, 466, 0, 0, 466, 466)
            return (0 until 466).filter { y -> (0 until 466).any { x -> android.graphics.Color.alpha(pixels[y * 466 + x]) > 0 } }
        } finally { bitmap.recycle() }
    }
}
