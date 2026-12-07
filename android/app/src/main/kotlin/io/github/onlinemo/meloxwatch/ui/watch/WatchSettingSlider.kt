package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import kotlin.math.roundToInt

/** A single gesture previews bounded values; completion is a separate persistence intent. */
@Composable
fun WatchSettingSlider(
    title: String,
    text: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    require(range.start.isFinite() && range.endInclusive.isFinite() && range.start < range.endInclusive)
    require(step.isFinite() && step > 0f)
    val bounded = if (value.isFinite()) value.coerceIn(range) else range.start
    val current by rememberUpdatedState(bounded)
    val change by rememberUpdatedState(onValueChange)
    val finish by rememberUpdatedState(onValueChangeFinished)
    val actionFeedback = LocalWatchActionFeedback.current
    val colors = LocalWatchThemeColors.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val density = LocalDensity.current
    val radius = with(density) { 6.dp.toPx() }
    var width by remember { mutableFloatStateOf(0f) }
    val quantize: (Float) -> Float = { candidate ->
        val finite = if (candidate.isFinite()) candidate.coerceIn(range) else current
        (range.start + ((finite - range.start) / step).roundToInt() * step).coerceIn(range)
    }
    val updateValue: (Float) -> Unit = { candidate ->
        val next = quantize(candidate)
        if (next != current) {
            actionFeedback(WatchActionFeedbackKind.TICK)
            change(next)
        }
    }
    val atPosition: (Float) -> Unit = { x ->
        val available = width - radius * 2f
        if (enabled && available > 0f && x.isFinite()) {
            updateValue(range.start + ((x - radius) / available).coerceIn(0f, 1f) *
                (range.endInclusive - range.start))
        }
    }
    val rangeSteps = (((range.endInclusive - range.start) / step).roundToInt() - 1).coerceAtLeast(0)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(watchSpacing(2.dp))) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (density.fontScale > 1f || maxWidth < 160.dp) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(watchSpacing(2.dp))) {
                    WatchText(title, Modifier.fillMaxWidth(), primary = true, enabled = enabled)
                    WatchText(text, Modifier.fillMaxWidth(), enabled = enabled)
                }
            } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(watchSpacing(8.dp))) {
                WatchText(title, Modifier.weight(1f), primary = true, enabled = enabled)
                WatchText(text, enabled = enabled)
            }
        }
        Canvas(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .onSizeChanged { width = it.width.toFloat() }
                .border(if (focused) 2.dp else 0.dp, if (focused) colors.focus else Color.Transparent,
                    RoundedCornerShape(watchSpacing(12.dp)))
                .semantics {
                    contentDescription = title
                    stateDescription = text
                    progressBarRangeInfo = ProgressBarRangeInfo(bounded, range, rangeSteps)
                    if (!enabled) disabled() else setProgress { requested ->
                        if (!requested.isFinite()) false else {
                            updateValue(requested)
                            finish()
                            true
                        }
                    }
                }
                .onKeyEvent { event ->
                    if (!enabled || event.type != KeyEventType.KeyDown) false else {
                        val direction = when (event.key) {
                            Key.DirectionLeft -> -1
                            Key.DirectionRight -> 1
                            else -> 0
                        }
                        if (direction == 0) false else {
                            updateValue(current + direction * step)
                            finish()
                            true
                        }
                    }
                }
                .focusable(enabled, interaction)
                .pointerInput(enabled, range, step) {
                    if (enabled) detectTapGestures { position -> atPosition(position.x); finish() }
                }
                .pointerInput(enabled, range, step) {
                    if (enabled) detectHorizontalDragGestures(
                        onDragStart = { position -> atPosition(position.x) },
                        onDragEnd = { finish() },
                        onHorizontalDrag = { pointer, _ -> pointer.consume(); atPosition(pointer.position.x) },
                    )
                },
        ) {
            val start = Offset(radius, size.height / 2f)
            val end = Offset((size.width - radius).coerceAtLeast(radius), start.y)
            val fraction = (bounded - range.start) / (range.endInclusive - range.start)
            val thumb = Offset(start.x + (end.x - start.x) * fraction, start.y)
            drawLine(colors.outline, start, end, strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
            drawLine(if (enabled) colors.accent else colors.disabled, start, thumb,
                strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
            drawCircle(if (enabled) colors.text else colors.disabled, radius, thumb)
        }
    }
}
