package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.onlinemo.meloxwatch.data.themes.themeContrast
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors

/** An accent remains legible on the reference glass at both resting and pressed opacity. */
internal fun watchVolumeAccent(accent: Color, text: Color, background: Color): Color {
    val resting = text.copy(alpha = 0.11f).compositeOver(background)
    val pressed = text.copy(alpha = 0.26f).compositeOver(background)
    return if (themeContrast(accent.toArgb(), resting.toArgb()) >= 3.0 &&
        themeContrast(accent.toArgb(), pressed.toArgb()) >= 3.0) accent else text
}

/**
 * The 34dp glass capsule follows the final reference. Its button and slider own separate
 * 48dp-wide targets; the available height protects the lower transport controls. The host
 * supplies the existing route-bound draft and exact callbacks, including disposal cancellation.
 */
@Composable
internal fun WatchPlaybackVolumeRail(
    value: Double?,
    open: Boolean,
    showButton: Boolean,
    enabled: Boolean,
    gestureKey: Any?,
    toggleLabel: String,
    description: String,
    stateLabel: String,
    disabledReason: String,
    maximumHeight: Dp,
    onToggle: () -> Unit,
    onBegin: () -> String?,
    onDrag: (String, Double) -> Boolean,
    onRelease: (String) -> Boolean,
    onCancel: (String) -> Unit,
    onSetProgress: (Double) -> Boolean,
    modifier: Modifier = Modifier,
) {
    if (!open && !showButton) return
    val colors = LocalWatchThemeColors.current
    val displayed = value?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
    val bodyHeight = minOf(118.dp, (maximumHeight - 7.dp).coerceAtLeast(34.dp))
    val sliderHeight = bodyHeight - 52.dp
    // A short square keeps the toggle and its independent controls page, rather than shrinking a target.
    val expanded = open && sliderHeight >= 48.dp
    val actualHeight = if (expanded) bodyHeight else 34.dp
    val interactive = expanded && enabled && displayed != null
    val tint = if (open) watchVolumeAccent(colors.accent, colors.text, colors.background) else colors.text
    val buttonInteraction = remember { MutableInteractionSource() }
    val pressed by buttonInteraction.collectIsPressedAsState()
    val buttonFocused by buttonInteraction.collectIsFocusedAsState()
    val sliderInteraction = remember { MutableInteractionSource() }
    val sliderFocused by sliderInteraction.collectIsFocusedAsState()
    val callbacks by rememberUpdatedState(VolumeRailCallbacks(onBegin, onDrag, onRelease, onCancel, onSetProgress))
    val shape = RoundedCornerShape(17.dp)
    val rim = remember(colors.text) { Brush.linearGradient(
        0f to colors.text.copy(alpha = 0.55f), 0.32f to colors.text.copy(alpha = 0.06f),
        0.66f to colors.text.copy(alpha = 0.05f), 1f to colors.text.copy(alpha = 0.34f)) }
    Box(modifier.width(48.dp).height(if (expanded) actualHeight + 7.dp else 48.dp)) {
        Box(Modifier.absoluteOffset(7.dp, 7.dp).width(34.dp).height(actualHeight).clip(shape)
            .background(colors.text.copy(alpha = if (pressed) 0.26f else 0.11f))
            .border(BorderStroke(0.75.dp, rim), shape))
        Box(Modifier.size(48.dp).clip(CircleShape)
            .then(if (buttonFocused) Modifier.border(1.5.dp, colors.text, CircleShape) else Modifier)
            .semantics { contentDescription = toggleLabel }
            .clickable(interactionSource = buttonInteraction, indication = null, role = Role.Button,
                onClick = onToggle), contentAlignment = Alignment.Center) {
            WatchVolumeRailGlyph(tint)
        }
        if (expanded) Canvas(Modifier.absoluteOffset(y = 48.dp).width(48.dp).height(sliderHeight)
            .then(if (sliderFocused) Modifier.border(1.5.dp, colors.text, RoundedCornerShape(8.dp)) else Modifier)
            .semantics {
                contentDescription = description
                progressBarRangeInfo = displayed?.let { ProgressBarRangeInfo(it.toFloat(), 0f..1f) }
                    ?: ProgressBarRangeInfo.Indeterminate
                stateDescription = if (interactive) stateLabel else disabledReason
                if (interactive) setProgress { fraction ->
                    fraction.isFinite() && fraction in 0f..1f && callbacks.setProgress(fraction.toDouble())
                } else disabled()
            }
            .focusable(enabled = interactive, interactionSource = sliderInteraction)
            .pointerInput(interactive, gestureKey) {
                if (!interactive) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (down.isConsumed || currentEvent.changes.size != 1) return@awaitEachGesture
                    val capturedSize = size
                    if (capturedSize.width <= 0 || capturedSize.height <= 0) return@awaitEachGesture
                    if (!down.position.x.isFinite() || !down.position.y.isFinite() ||
                        down.position.x !in 0f..capturedSize.width.toFloat() ||
                        down.position.y !in 0f..capturedSize.height.toFloat()) return@awaitEachGesture
                    val exact = callbacks
                    var gesture: String? = null
                    var released = false
                    fun fraction(y: Float) = (1.0 - y.toDouble() / capturedSize.height.toDouble()).coerceIn(0.0, 1.0)
                    try {
                        // This dedicated slider captures one pointer. Down only previews; no write occurs until up.
                        val exactGesture = exact.begin() ?: return@awaitEachGesture
                        gesture = exactGesture
                        down.consume()
                        if (!exact.drag(exactGesture, fraction(down.position.y))) return@awaitEachGesture
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.singleOrNull() ?: break
                            if (change.id != down.id || size != capturedSize || change.isConsumed ||
                                !change.position.x.isFinite() || !change.position.y.isFinite() ||
                                change.position.x !in 0f..capturedSize.width.toFloat() ||
                                change.position.y !in 0f..capturedSize.height.toFloat()) break
                            change.consume()
                            if (!exact.drag(exactGesture, fraction(change.position.y))) break
                            if (!change.pressed) {
                                released = exact.release(exactGesture)
                                break
                            }
                        }
                    } finally {
                        if (!released) gesture?.let(exact.cancel)
                    }
                }
            }) {
            // The top 3dp remain visual only, keeping this target below the separate button target.
            val top = -3.dp.toPx()
            val bottom = size.height
            val center = size.width / 2f
            val stroke = 6.dp.toPx()
            drawLine(colors.text.copy(alpha = 0.22f), Offset(center, top), Offset(center, bottom),
                strokeWidth = stroke, cap = StrokeCap.Round)
            displayed?.takeIf { it > 0.0 }?.let { current ->
                drawLine(if (interactive) colors.text else colors.disabled, Offset(center, bottom),
                    Offset(center, bottom - (bottom - top) * current.toFloat()), strokeWidth = stroke, cap = StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun WatchVolumeRailGlyph(color: Color) {
    Canvas(Modifier.size(16.dp)) {
        val width = size.width
        val height = size.height
        val path = Path().apply {
            moveTo(width * 0.12f, height * 0.36f); lineTo(width * 0.3f, height * 0.36f)
            lineTo(width * 0.52f, height * 0.18f); lineTo(width * 0.52f, height * 0.82f)
            lineTo(width * 0.3f, height * 0.64f); lineTo(width * 0.12f, height * 0.64f); close()
        }
        drawPath(path, color, style = Stroke(2.dp.toPx()))
        drawArc(color, -60f, 120f, false, Offset(width * 0.47f, height * 0.19f),
            Size(width * 0.4f, height * 0.62f), style = Stroke(2.dp.toPx()))
    }
}

private class VolumeRailCallbacks(
    val begin: () -> String?,
    val drag: (String, Double) -> Boolean,
    val release: (String) -> Boolean,
    val cancel: (String) -> Unit,
    val setProgress: (Double) -> Boolean,
)
