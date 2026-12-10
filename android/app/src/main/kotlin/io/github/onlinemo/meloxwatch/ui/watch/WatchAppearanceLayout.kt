package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.onlinemo.meloxwatch.data.themes.BackgroundRoundClip
import io.github.onlinemo.meloxwatch.model.ScreenShape
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchAppearance
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.floor
import kotlin.math.roundToInt

/** 应用尺度调整视觉尺寸和间距；系统 density、fontScale 与最小触控区保持权威。 */
@Composable
fun watchSpacing(value: Dp): Dp = value * LocalWatchAppearance.current.scale

@Composable
fun watchIconSize(value: Dp): Dp = value * LocalWatchAppearance.current.scale

@Composable
fun watchControlSize(value: Dp): Dp = maxOf(48.dp, value * LocalWatchAppearance.current.scale)

@Composable
fun watchRowMinimum(): Dp = watchControlSize(52.dp)

/**
 * 完整窗口圆几何使用窗口像素，不能由 IME 缩小后的可视区重建。
 * [isPresentedNow] 在布局与绘制时即时核对当前页面所有者，不创建额外订阅。
 */
data class WatchRowEdgeContext(
    val circleInWindow: BackgroundRoundClip,
    val isPresentedNow: () -> Boolean,
)

val LocalWatchRowEdgeContext = staticCompositionLocalOf<WatchRowEdgeContext?> { null }

/** The parent resolves forced layout and physical bounds once for row padding. */
internal val LocalWatchListRound = staticCompositionLocalOf<Boolean?> { null }

/** Complex controls retain their full-size touch areas. */
internal object WatchStaticListItem

/** Headings and footnotes follow the edge curve without requiring an interactive touch area. */
internal object WatchTextListItem

/** The frozen reference samples the original row height around its actual presented center. */
internal fun watchReferenceRowRawScale(circle: BackgroundRoundClip, centerY: Double,
    measuredHeight: Int, width: Float, samplePx: Float, insetPx: Float): Double {
    if (measuredHeight <= 0 || width <= 0f || !centerY.isFinite()) return 1.0
    val radius = circle.radius.toDouble()
    val sample = minOf(measuredHeight / 2.0, samplePx.toDouble())
    fun chord(y: Double): Double {
        val distance = abs(y - circle.centerY.toDouble())
        return if (distance >= radius) 0.0 else 2.0 * sqrt(radius * radius - distance * distance)
    }
    val available = minOf(chord(centerY - sample), chord(centerY + sample)) - insetPx * 2.0
    return (available / maxOf(1.0, width.toDouble())).coerceIn(0.5, 1.0)
}

internal fun watchReferenceRowScale(raw: Double): Double =
    if (raw > 0.985) 1.0 else floor(raw * 1000.0 + 0.5) / 1000.0

internal fun watchReferenceRowAlpha(raw: Double): Float =
    if (raw >= 0.74) 1f else (floor(((raw - 0.5) / 0.24).coerceAtLeast(0.0) * 100.0 + 0.5) / 100.0).toFloat()

/** Resolves the reference curve at the center implied by one fixed layout edge, without another measure. */
internal fun watchReferenceRowHeight(circle: BackgroundRoundClip, anchorY: Double, fromBottom: Boolean,
    measuredHeight: Int, width: Float, samplePx: Float, insetPx: Float): Int {
    if (measuredHeight <= 0 || !anchorY.isFinite()) return measuredHeight.coerceAtLeast(1)
    var lower = maxOf(1, (measuredHeight * 0.5).roundToInt())
    var upper = measuredHeight
    var best = measuredHeight
    var bestError = Int.MAX_VALUE
    // Integer bounds shrink on every step; at most 31 steps cover the complete positive Int range.
    repeat(32) {
        if (lower > upper) return best
        val candidate = lower + (upper - lower) / 2
        val center = anchorY + if (fromBottom) -candidate / 2.0 else candidate / 2.0
        val raw = watchReferenceRowRawScale(circle, center, measuredHeight, width, samplePx, insetPx)
        val expected = (measuredHeight * watchReferenceRowScale(raw)).roundToInt().coerceAtLeast(1)
        val difference = candidate - expected
        val error = abs(difference)
        if (error < bestError || error == bestError && candidate > best) {
            best = candidate
            bestError = error
        }
        if (difference == 0) return candidate
        if (difference < 0) lower = candidate + 1 else upper = candidate - 1
    }
    return best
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
