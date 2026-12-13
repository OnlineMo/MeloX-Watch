package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.ui.fonts.WatchSystemFontControls
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import kotlin.math.roundToInt

/** A single gesture previews bounded values; completion is a separate persistence intent. */
@Composable
fun WatchSettingSlider(title: String, text: String, value: Float, range: ClosedFloatingPointRange<Float>,
    step: Float, enabled: Boolean, onValueChange: (Float) -> Unit, onValueChangeFinished: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(watchSpacing(4.dp))) {
        WatchInformationRow(title, text, enabled = enabled)
        WatchSettingSliderControl(title, text, value, range, step, enabled, onValueChange, onValueChangeFinished)
    }
}

/** Both reference cards get their own row geometry and scroll key in a transforming list. */
internal fun LazyListScope.watchSettingSliderItems(key: String, title: Int, text: @Composable () -> String,
    value: Float, range: ClosedFloatingPointRange<Float>, step: Float, enabled: Boolean,
    onValueChange: (Float) -> Unit, onValueChangeFinished: () -> Unit) {
    item(key = "$key:value") { WatchSystemFontControls {
        WatchInformationRow(stringResource(title), text(), enabled = enabled)
    } }
    item(key = "$key:control") { WatchSystemFontControls {
        WatchSettingSliderControl(stringResource(title), text(), value, range, step, enabled,
            onValueChange, onValueChangeFinished)
    } }
}

@Composable
private fun WatchSettingSliderControl(title: String, text: String, value: Float,
    range: ClosedFloatingPointRange<Float>, step: Float, enabled: Boolean,
    onValueChange: (Float) -> Unit, onValueChangeFinished: () -> Unit) {
    require(range.start.isFinite() && range.endInclusive.isFinite() && range.start < range.endInclusive)
    require(step.isFinite() && step > 0f)
    val bounded = if (value.isFinite()) value.coerceIn(range) else range.start
    val current by rememberUpdatedState(bounded)
    val change by rememberUpdatedState(onValueChange)
    val finish by rememberUpdatedState(onValueChangeFinished)
    val owner = LocalWatchItemInteraction.current
    val currentOwner by rememberUpdatedState(owner)
    val mayUse = enabled && owner?.enabled != false
    val currentMayUse by rememberUpdatedState(mayUse)
    val actionFeedback = LocalWatchActionFeedback.current
    val colors = LocalWatchThemeColors.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val visibleFocus = focused && LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val radius = with(LocalDensity.current) { 2.dp.toPx() }
    var width by remember { mutableFloatStateOf(0f) }
    val updateValue: (Float) -> Unit = { candidate ->
        if (currentMayUse && currentOwner?.allowsInput() != false) {
            val finite = if (candidate.isFinite()) candidate.coerceIn(range) else current
            val next = (range.start + ((finite - range.start) / step).roundToInt() * step).coerceIn(range)
            if (next != current) {
                actionFeedback(WatchActionFeedbackKind.TICK)
                change(next)
            }
        }
    }
    val commit: () -> Unit = { if (currentMayUse && currentOwner?.allowsInput() != false) finish() }
    val atPosition: (Float) -> Unit = { x ->
        val available = width - radius * 2f
        if (available > 0f && x.isFinite()) updateValue(range.start +
            ((x - radius) / available).coerceIn(0f, 1f) * (range.endInclusive - range.start))
    }
    val rangeSteps = (((range.endInclusive - range.start) / step).roundToInt() - 1).coerceAtLeast(0)
    val track: @Composable (Modifier) -> Unit = { modifier ->
        Canvas(modifier.heightIn(min = 48.dp).onSizeChanged { width = it.width.toFloat() }
            .then(if (visibleFocus) Modifier.border(1.5.dp, colors.focus, RoundedCornerShape(8.dp)) else Modifier)
            .semantics {
                contentDescription = title
                stateDescription = text
                progressBarRangeInfo = ProgressBarRangeInfo(bounded, range, rangeSteps)
                if (!mayUse) disabled() else setProgress { requested ->
                    if (!requested.isFinite() || !currentMayUse || currentOwner?.allowsInput() == false) false else {
                        updateValue(requested); commit(); true
                    }
                }
            }
            .onKeyEvent { event ->
                if (!currentMayUse || event.type != KeyEventType.KeyDown) false else {
                    val direction = when (event.key) { Key.DirectionLeft -> -1; Key.DirectionRight -> 1; else -> 0 }
                    if (direction == 0) false else { updateValue(current + direction * step); commit(); true }
                }
            }
            .focusable(mayUse, interaction)
            .pointerInput(mayUse, range, step) { if (mayUse) detectTapGestures { atPosition(it.x); commit() } }
            .pointerInput(mayUse, range, step) { if (mayUse) detectHorizontalDragGestures(
                onDragStart = { atPosition(it.x) }, onDragEnd = commit,
                onHorizontalDrag = { pointer, _ -> pointer.consume(); atPosition(pointer.position.x) }) }) {
            val start = Offset(radius, size.height / 2f)
            val end = Offset((size.width - radius).coerceAtLeast(radius), start.y)
            val fraction = (bounded - range.start) / (range.endInclusive - range.start)
            drawLine(Color.White.copy(alpha = 0.22f), start, end, 5.dp.toPx(), StrokeCap.Round)
            if (fraction > 0f) drawLine(if (mayUse) colors.accent else colors.disabled, start,
                Offset(start.x + (end.x - start.x) * fraction, start.y), 5.dp.toPx(), StrokeCap.Round)
        }
    }
    val lower = stringResource(R.string.lyrics_setting_less)
    val higher = stringResource(R.string.lyrics_setting_more)
    val decrease: @Composable () -> Unit = { WatchSliderStep("$title, $lower", WatchGlyph.MINUS,
        mayUse && bounded > range.start) { updateValue(current - step); commit() } }
    val increase: @Composable () -> Unit = { WatchSliderStep("$title, $higher", WatchGlyph.PLUS,
        mayUse && bounded < range.endInclusive) { updateValue(current + step); commit() } }
    val shape = RoundedCornerShape(watchSpacing(19.dp))
    BoxWithConstraints(Modifier.fillMaxWidth().clip(shape)
        .watchHeaderBackdropChanges().background(colors.surface)) {
        val availableWidth = maxWidth
        if (availableWidth >= 144.dp) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            decrease(); track(Modifier.weight(1f)); increase()
        } else Column(Modifier.fillMaxWidth()) {
            track(Modifier.fillMaxWidth())
            if (availableWidth >= 96.dp) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                decrease(); increase()
            } else { decrease(); increase() }
        }
    }
}

@Composable
private fun WatchSliderStep(label: String, glyph: WatchGlyph, enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalWatchThemeColors.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val visibleFocus = focused && LocalInputModeManager.current.inputMode == InputMode.Keyboard
    Box(Modifier.size(48.dp).semantics { contentDescription = label }
        .then(if (visibleFocus) Modifier.border(1.5.dp, colors.focus, RoundedCornerShape(8.dp)) else Modifier)
        .clickable(enabled = enabled, role = Role.Button, interactionSource = interaction, indication = null,
            onClick = onClick), contentAlignment = Alignment.Center) {
        WatchSymbol(glyph, if (enabled) colors.text else colors.disabled, Modifier.size(watchIconSize(15.dp)))
    }
}
