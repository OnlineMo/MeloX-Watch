package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.wear.compose.foundation.LocalReduceMotion

internal data class WatchVolumeRailGeometry(val disc: Dp, val visualLeft: Dp, val visualTop: Dp,
    val bodyHeight: Dp, val sliderTop: Dp, val sliderHeight: Dp) {
    val hasSlider: Boolean get() = sliderHeight >= 48.dp
}

internal fun watchVolumeRailGeometry(maximumHeight: Dp, round: Boolean): WatchVolumeRailGeometry {
    val disc = if (round) 32.dp else 34.dp
    val left = if (round) 11.5.dp else 7.dp
    val top = if (round) 14.5.dp else 7.dp
    val body = minOf(118.dp, (maximumHeight - top).coerceAtLeast(disc))
    val sliderTop = maxOf(48.dp, top + disc + 4.dp)
    return WatchVolumeRailGeometry(disc, left, top, body, sliderTop, top + body - 11.dp - sliderTop)
}

/** An accent remains legible on the reference glass at both resting and pressed opacity. */
internal fun watchVolumeAccent(accent: Color, text: Color, background: Color): Color {
    val resting = text.copy(alpha = 0.11f).compositeOver(background)
    val pressed = text.copy(alpha = 0.26f).compositeOver(background)
    return if (themeContrast(accent.toArgb(), resting.toArgb()) >= 3.0 &&
        themeContrast(accent.toArgb(), pressed.toArgb()) >= 3.0) accent else text
}

/**
 * The glass capsule preserves each shape's original volume-button disc and origin. Its button
 * and visible thumb/slider own separate 48dp-wide targets; height protects transport controls. The host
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
    round: Boolean = false,
    animate: Boolean = true,
    commitPending: Boolean = false,
    drawEnabled: Boolean = enabled,
    toggleEnabled: Boolean = true,
) {
    val colors = LocalWatchThemeColors.current
    val displayed = value?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
    val frame = remember(maximumHeight, round) { watchVolumeRailGeometry(maximumHeight, round) }
    val (disc, visualLeft, visualTop, bodyHeight, sliderTop) = frame
    // A short viewport keeps the toggle; the scrolling player retains a full touch rail.
    val expanded = open && frame.hasSlider
    val reduced = !animate || LocalReduceMotion.current
    val targetHeight = if (expanded) bodyHeight else disc
    val targetSliderOpacity = if (expanded) 1f else 0f
    val targetOpacity = if (open || showButton) 1f else 0f
    val opacityEasing = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)
    val actualHeight = if (reduced) targetHeight else animateDpAsState(targetHeight,
        tween(380, easing = CubicBezierEasing(0.2f, 0.9f, 0.25f, 1f)), label = "playback-volume-height").value
    val sliderOpacity = if (reduced) targetSliderOpacity else animateFloatAsState(targetSliderOpacity,
        tween(200, easing = opacityEasing), label = "playback-volume-slider").value
    val opacity = if (reduced) targetOpacity else animateFloatAsState(targetOpacity,
        tween(250, easing = opacityEasing), label = "playback-volume-visibility").value
    if (!open && !showButton && opacity == 0f) return
    val interactive = expanded && enabled && displayed != null
    val tint = if (open) watchVolumeAccent(colors.accent, colors.text, colors.background) else colors.text
    val buttonInteraction = remember { MutableInteractionSource() }
    val pressed by buttonInteraction.collectIsPressedAsState()
    val buttonFocused by buttonInteraction.collectIsFocusedAsState()
    val sliderInteraction = remember { MutableInteractionSource() }
    val sliderFocused by sliderInteraction.collectIsFocusedAsState()
    val callbacks by rememberUpdatedState(VolumeRailCallbacks(onBegin, onDrag, onRelease, onCancel, onSetProgress))
    val shape = RoundedCornerShape(disc / 2f)
    val rim = remember(colors.text) { Brush.linearGradient(
        0f to colors.text.copy(alpha = 0.55f), 0.32f to colors.text.copy(alpha = 0.06f),
        0.66f to colors.text.copy(alpha = 0.05f), 1f to colors.text.copy(alpha = 0.34f)) }
    // Only the capsule changes height. Closing withdraws input immediately while its drawing fades.
    Box(modifier.width(48.dp).height(maxOf(48.dp, actualHeight + visualTop))
        .graphicsLayer { alpha = opacity }) {
        Box(Modifier.absoluteOffset(visualLeft, visualTop).width(disc).height(actualHeight).clip(shape)
            .background(colors.text.copy(alpha = if (pressed) 0.26f else 0.11f))
            .border(BorderStroke(0.75.dp, rim), shape))
        Box(Modifier.size(48.dp).clip(CircleShape)
            .then(if (buttonFocused) Modifier.border(1.5.dp, colors.text, CircleShape) else Modifier)
            .semantics { contentDescription = toggleLabel }
            .clickable(interactionSource = buttonInteraction, indication = null, role = Role.Button,
                enabled = toggleEnabled && (open || showButton),
                onClick = onToggle), contentAlignment = Alignment.Center) {
            Box(Modifier.absoluteOffset(if (round) 3.5.dp else 0.dp, if (round) 6.5.dp else 0.dp).size(16.dp)) {
                if (round) WatchSymbol(WatchGlyph.VOLUME, tint, Modifier.size(16.dp)) else WatchVolumeRailGlyph(tint)
            }
        }
        if (expanded || sliderOpacity > 0f) Canvas(Modifier.absoluteOffset(y = sliderTop).width(48.dp)
            .height((visualTop + actualHeight - 11.dp - sliderTop).coerceAtLeast(0.dp))
            .graphicsLayer { alpha = sliderOpacity }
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
            .pointerInput(interactive, gestureKey, round) {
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
                    val endInset = 6.dp.toPx()
                    fun fraction(y: Float) = (1.0 - (y - endInset).toDouble() /
                        (capturedSize.height - endInset * 2f).toDouble()).coerceIn(0.0, 1.0)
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
            // The thumb stays fully inside its slider target; the toggle keeps its own 48dp region.
            val top = 6.dp.toPx()
            val bottom = size.height - top
            val center = size.width / 2f + if (round) 3.5.dp.toPx() else 0f
            val stroke = 6.dp.toPx()
            drawLine(colors.text.copy(alpha = 0.22f), Offset(center, top), Offset(center, bottom),
                strokeWidth = stroke, cap = StrokeCap.Round)
            displayed?.let { current ->
                val end = Offset(center, bottom - (bottom - top) * current.toFloat())
                val fill = if (drawEnabled || commitPending) colors.text else colors.disabled
                if (current > 0.0) drawLine(fill, Offset(center, bottom), end, strokeWidth = stroke, cap = StrokeCap.Round)
                drawCircle(colors.background, 5.5.dp.toPx(), end)
                drawCircle(fill, 4.dp.toPx(), end)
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
