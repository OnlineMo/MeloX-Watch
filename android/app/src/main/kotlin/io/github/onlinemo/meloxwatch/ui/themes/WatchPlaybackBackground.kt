package io.github.onlinemo.meloxwatch.ui.themes

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntSize
import io.github.onlinemo.meloxwatch.data.themes.ThemePalette
import io.github.onlinemo.meloxwatch.data.themes.validateThemePalette
import io.github.onlinemo.meloxwatch.data.themes.themeContrast
import kotlin.math.roundToInt

/** Static decoration only. The controller, rather than composition, owns/retire its lease. */
@Composable
fun WatchPlaybackBackground(
    display: PlaybackBackgroundDisplay,
    modifier: Modifier = Modifier,
    minimumReadingMask: Int? = 0,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier) {
        Canvas(Modifier.matchParentSize().clearAndSetSemantics {}) { drawWatchPlaybackBackground(display, minimumReadingMask) }
        content()
    }
}

/** Required text/actions sit on these opaque validated surfaces, never directly on a photo. */
@Composable
fun WatchThemeOpaqueSurface(
    palette: ThemePalette,
    modifier: Modifier = Modifier,
    raised: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    validateThemePalette(palette)
    Box(modifier.background(Color(if (raised) palette.surfaceRaised else palette.surface)), content = content)
}

/** Shared by the real composable and native graphics definitions; it never starts a resource load. */
internal fun DrawScope.drawWatchPlaybackBackground(display: PlaybackBackgroundDisplay, minimumReadingMask: Int? = 0) {
    val frame = display.frame
    drawRect(Color(frame?.baseColor ?: display.palette?.background ?: 0xff000000.toInt()))
    if (!display.visible || frame == null || size.width <= 0f || size.height <= 0f) return
    val request = display.request ?: return
    val image = frame.image?.bitmap ?: return
    if (image.isRecycled || minimumReadingMask == null) return
    fun DrawScope.paint() {
        drawImage(image.asImageBitmap(), dstSize = IntSize(size.width.roundToInt().coerceAtLeast(1),
            size.height.roundToInt().coerceAtLeast(1)), filterQuality = FilterQuality.Low)
        val mask = maxOf(display.darkMaskPercent, minimumReadingMask)
        if (mask != 0) drawRect(Color.Black.copy(alpha = mask / 100f))
    }
    val circle = request.viewport.roundClip
    if (circle == null) paint()
    else {
        val scaleX = size.width / request.viewport.widthPx
        val scaleY = size.height / request.viewport.heightPx
        val path = Path().apply {
            addOval(Rect((circle.centerX - circle.radius) * scaleX, (circle.centerY - circle.radius) * scaleY,
                (circle.centerX + circle.radius) * scaleX, (circle.centerY + circle.radius) * scaleY))
        }
        clipPath(path) { paint() }
    }
}

/** 静态上界覆盖最亮照片；暗字主题使用已校验底色，避免照片改变必要文案对比度。 */
internal fun readingMaskForPalette(palette: ThemePalette): Int? {
    val black = 0xff000000.toInt()
    val texts = listOf(palette.textPrimary, palette.textSecondary, palette.disabledText, palette.error)
    val controls = listOf(palette.focus, palette.accent)
    if (texts.any { themeContrast(it, black) < 4.5 } || controls.any { themeContrast(it, black) < 3.0 }) return null
    for (percent in 0..100) {
        val channel = (255f * (1f - percent / 100f)).roundToInt()
        val lightest = black or (channel shl 16) or (channel shl 8) or channel
        if (texts.all { themeContrast(it, lightest) >= 4.5 } && controls.all { themeContrast(it, lightest) >= 3.0 }) {
            return minOf(100, percent + 1)
        }
    }
    return null
}
