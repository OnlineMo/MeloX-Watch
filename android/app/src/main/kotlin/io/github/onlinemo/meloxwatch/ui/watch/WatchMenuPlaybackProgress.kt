package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.onlinemo.meloxwatch.playback.input.SeekGestureMode
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeFonts

/** A 20dp visual progress slot has a separate 48dp target inside the otherwise noninteractive card. */
@Composable
internal fun WatchMenuPlaybackProgress(title: String, position: String, remaining: String,
    fraction: Double?, mode: SeekGestureMode, enabled: Boolean, gestureKey: Any?, description: String,
    disabledReason: String, onBegin: () -> String?, onDrag: (String, Double) -> Boolean,
    onRelease: (String) -> Boolean, onTap: (String, Double) -> Boolean, onCancel: (String) -> Unit,
    onSetProgress: (Double) -> Boolean, modifier: Modifier = Modifier,
    commitPending: Boolean = false) {
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    val item = LocalWatchItemInteraction.current
    val value = fraction?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
    val interactive = enabled && value != null && item?.enabled != false
    fun mayUse() = interactive && item?.allowsInput() != false
    val callbacks by rememberUpdatedState(ProgressCallbacks(
        { if (mayUse()) onBegin() else null },
        { id, progress -> mayUse() && onDrag(id, progress) },
        { id -> mayUse() && onRelease(id) },
        { id, progress -> mayUse() && onTap(id, progress) }, onCancel,
        { progress -> mayUse() && onSetProgress(progress) }))
    val round = LocalWatchListRound.current ?: LocalConfiguration.current.isScreenRound
    val horizontal = watchSpacing(if (round) 12.dp else 13.dp)
    val vertical = watchSpacing(9.dp)
    val visualHeight = watchSpacing(20.dp)
    val trackHeight = watchSpacing(4.dp)
    Layout(modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(watchSpacing(19.dp))).background(colors.surface),
        content = {
            BasicText(title, Modifier.fillMaxWidth().heightIn(min = watchSpacing(19.dp)),
                style = TextStyle(color = colors.text, fontFamily = fonts.originalFamily,
                    fontWeight = FontWeight.SemiBold, fontSynthesis = FontSynthesis.None,
                    fontSize = 15.sp, lineHeight = 19.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Canvas(Modifier.semantics {
                contentDescription = description
                progressBarRangeInfo = value?.let { ProgressBarRangeInfo(it.toFloat(), 0f..1f) }
                    ?: ProgressBarRangeInfo.Indeterminate
                if (interactive) setProgress { progress -> progress.isFinite() && progress in 0f..1f &&
                    callbacks.setProgress(progress.toDouble()) }
                else { disabled(); stateDescription = disabledReason }
            }.pointerInput(interactive, mode, gestureKey) {
                if (interactive) awaitEachGesture { awaitProgressBarGesture(mode) { callbacks } }
            }) {
                val inset = 4.dp.toPx()
                val width = (size.width - inset * 2f).coerceAtLeast(0f)
                val height = trackHeight.toPx()
                val origin = Offset(inset, (size.height - height) / 2f)
                val radius = CornerRadius(height / 2f)
                drawRoundRect(colors.text.copy(alpha = 0.24f), origin, Size(width, height), radius)
                value?.takeIf { it > 0.0 }?.let { progress ->
                    drawRoundRect(if (interactive || commitPending) colors.text else colors.disabled, origin,
                        Size(width * progress.toFloat(), height), radius)
                }
            }
            Row(Modifier.fillMaxWidth().heightIn(min = watchSpacing(14.dp)), horizontalArrangement = Arrangement.SpaceBetween) {
                val timeStyle = TextStyle(color = colors.secondary, fontFamily = fonts.originalFamily,
                    fontSynthesis = FontSynthesis.None, fontSize = 12.sp, lineHeight = 14.sp, fontFeatureSettings = "tnum")
                BasicText(position, style = timeStyle)
                BasicText(remaining, style = timeStyle)
            }
        }) { children, constraints ->
        val width = constraints.maxWidth
        val padding = horizontal.roundToPx().coerceAtMost(((width - 48.dp.roundToPx()) / 2).coerceAtLeast(0))
        val contentWidth = (width - padding * 2).coerceAtLeast(0)
        val textConstraints = Constraints(minWidth = contentWidth, maxWidth = contentWidth)
        val titleFrame = children[0].measure(textConstraints)
        // The shared pointer adapter maps a physical 4dp track inset; align that track with the text.
        val sliderPadding = (padding - 4.dp.roundToPx()).coerceAtLeast(0)
        val slider = children[1].measure(Constraints.fixed(width - sliderPadding * 2, 48.dp.roundToPx()))
        val times = children[2].measure(textConstraints)
        val top = vertical.roundToPx()
        val slot = visualHeight.roundToPx()
        val sliderTop = top + titleFrame.height + slot / 2 - slider.height / 2
        val timeTop = top + titleFrame.height + slot
        layout(width, constraints.constrainHeight(timeTop + times.height + top)) {
            titleFrame.placeRelative(padding, top)
            slider.placeRelative(sliderPadding, sliderTop)
            times.placeRelative(padding, timeTop)
        }
    }
}
