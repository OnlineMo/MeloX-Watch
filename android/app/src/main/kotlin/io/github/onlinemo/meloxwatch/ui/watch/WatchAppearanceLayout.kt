package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.onlinemo.meloxwatch.data.themes.BackgroundRoundClip
import io.github.onlinemo.meloxwatch.model.ScreenShape
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchAppearance
import kotlin.math.abs
import kotlin.math.sqrt

/** Only application layout changes. System density/fontScale and minimum hit areas stay authoritative. */
@Composable
fun watchSpacing(value: Dp): Dp = value * LocalWatchAppearance.current.scale

@Composable
fun watchRowMinimum(): Dp = maxOf(48.dp, watchSpacing(52.dp))

/**
 * 完整窗口圆几何使用窗口像素，不能由 IME 缩小后的可视区重建。
 * [isPresentedNow] 在布局与绘制时即时核对当前页面所有者，不创建额外订阅。
 */
data class WatchRowEdgeContext(
    val circleInWindow: BackgroundRoundClip,
    val isPresentedNow: () -> Boolean,
)

val LocalWatchRowEdgeContext = staticCompositionLocalOf<WatchRowEdgeContext?> { null }

/** 返回边缘预览的行内宽度与中心；绘制据此等比缩放，布局和独立触区保持原尺寸。 */
internal fun watchRowSurfaceBounds(
    circle: BackgroundRoundClip,
    rowInWindow: Rect,
    verticalSamplePx: Float,
    horizontalInsetPx: Float,
): Rect {
    val width = rowInWindow.width
    val height = rowInWindow.height
    val full = Rect(0f, 0f, width, height)
    if (width <= 0f || height <= 0f) return full
    val sample = minOf(height / 2f, verticalSamplePx)
    val centerY = rowInWindow.top + height / 2f
    fun halfChord(y: Float): Float {
        val distance = abs(y - circle.centerY)
        if (distance >= circle.radius) return 0f
        return sqrt(circle.radius * circle.radius - distance * distance)
    }
    val halfWidth = (minOf(halfChord(centerY - sample), halfChord(centerY + sample)) - horizontalInsetPx)
        .coerceAtLeast(0f)
    val circleCenter = circle.centerX - rowInWindow.left
    val left = (circleCenter - halfWidth).coerceIn(0f, width)
    val right = (circleCenter + halfWidth).coerceIn(0f, width)
    val available = right - left
    if (available >= width * 0.985f) return full
    // 边缘预览至少保留半宽；完整内容滚到中央恢复原比例，并保持不透明材质。
    val visualWidth = maxOf(width * 0.5f, available)
    val visualCenter = circleCenter.coerceIn(visualWidth / 2f, width - visualWidth / 2f)
    return Rect(visualCenter - visualWidth / 2f, 0f, visualCenter + visualWidth / 2f, height)
}

fun protectsPhysicalRoundBounds(preference: ScreenShape, actualRound: Boolean): Boolean =
    actualRound || preference == ScreenShape.ROUND

/** Remove simple suffix groups from the hero only; nested, malformed or all-suffix titles stay intact. */
fun compactPlaybackTitle(original: String, enabled: Boolean): String {
    if (!enabled || original.length > 4096) return original
    val pairs = mapOf(')' to '(', '）' to '（', ']' to '[', '】' to '【')
    var pending: Char? = null
    for (character in original) {
        if (character in pairs.values) {
            if (pending != null) return original
            pending = character
        } else if (character in pairs.keys) {
            if (pending != pairs[character]) return original
            pending = null
        }
    }
    if (pending != null) return original
    var end = original.trimEnd().length
    var removed = false
    while (end > 0) {
        val close = original[end - 1]
        val open = pairs[close] ?: break
        var cursor = end - 2
        while (cursor >= 0 && original[cursor] != open) {
            val value = original[cursor]
            if (value in pairs.keys || value in pairs.values) return original
            cursor--
        }
        if (cursor < 0) return original
        end = cursor
        while (end > 0 && original[end - 1].isWhitespace()) end--
        removed = true
    }
    return if (removed && end > 0) original.substring(0, end) else original
}
