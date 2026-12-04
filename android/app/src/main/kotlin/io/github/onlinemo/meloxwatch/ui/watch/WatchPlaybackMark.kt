package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.StartOffsetType
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.LocalReduceMotion
import io.github.onlinemo.meloxwatch.R
import kotlin.math.roundToInt

private val periods = intArrayOf(900, 740, 1050, 820, 900)
private val offsets = intArrayOf(0, 500, 200, 700, 350)
private val pausedHeights = floatArrayOf(0.32f, 0.68f, 1f, 0.56f, 0.32f)
private val waveEasing = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)

/** One visible current item draws the reference indicator; no audio samples or hidden timers are read. */
@Composable
internal fun WatchPlaybackMark(playing: Boolean, color: Color, itemKey: Any, modifier: Modifier = Modifier) {
    val readVisible = LocalWatchListItemVisible.current
    var drawBounds by remember(itemKey) { mutableStateOf<Rect?>(null) }
    val inViewport by remember(readVisible, itemKey) {
        derivedStateOf { readVisible?.invoke(itemKey, drawBounds) ?: (drawBounds?.isEmpty == false) }
    }
    val reduceMotion = LocalReduceMotion.current
    val powerSave = LocalWatchPowerSnapshot.current.powerSaveMode == true
    val label = stringResource(if (playing) R.string.probe_playing else R.string.watch_browse_current_track)
    val heights = if (playing && inViewport && !reduceMotion && !powerSave) {
        val transition = rememberInfiniteTransition(label = "Current track")
        List(5) { index ->
            val duration = periods[index]
            transition.animateFloat(0.28f, 0.5f, infiniteRepeatable(
                animation = keyframes {
                    durationMillis = duration
                    0.28f at 0 using waveEasing
                    1f at (duration * 0.55f).roundToInt() using waveEasing
                    0.5f at duration
                }, repeatMode = RepeatMode.Reverse,
                initialStartOffset = StartOffset(offsets[index], StartOffsetType.FastForward)), label = "Current bar $index")
        }
    } else null
    val density = LocalDensity.current
    val width = with(density) { watchSpacing(16.dp).toPx() }
    val height = with(density) { watchSpacing(15.dp).toPx() }
    val gap = with(density) { watchSpacing(1.5.dp).toPx() }
    val corner = with(density) { watchSpacing(1.dp).toPx() }
    Canvas(modifier.onGloballyPositioned { drawBounds = it.boundsInWindow() }.semantics { contentDescription = label }) {
        val actualWidth = minOf(size.width, width)
        val actualHeight = minOf(size.height, height)
        val actualGap = minOf(gap, actualWidth / 5f)
        val barWidth = (actualWidth - actualGap * 4f) / 5f
        val start = (size.width - actualWidth) / 2f
        repeat(5) { index ->
            val barHeight = actualHeight * (heights?.get(index)?.value ?: pausedHeights[index])
            drawRoundRect(color, Offset(start + index * (barWidth + actualGap), (size.height - barHeight) / 2f),
                Size(barWidth, barHeight), CornerRadius(minOf(corner, barWidth / 2f, barHeight / 2f)))
        }
    }
}
