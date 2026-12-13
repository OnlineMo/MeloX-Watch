package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeFonts
import io.github.onlinemo.meloxwatch.data.themes.themeContrast

/** The final Row/Toggle references share one label column and a trailing state indicator. */
@Composable
internal fun WatchPreferenceRow(label: String, checked: Boolean, enabled: Boolean, switch: Boolean,
    detail: String? = null, checkbox: Boolean = false, onChange: (Boolean) -> Unit) {
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    val owner = LocalWatchItemInteraction.current
    val actionFeedback = LocalWatchActionFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val inputMode = LocalInputModeManager.current
    // 触控模式的程序焦点仍接收输入；可见边框只标识键盘或旋转导航焦点。
    val visibleFocus = focused && inputMode.inputMode == InputMode.Keyboard
    val mayUse = enabled && owner?.enabled != false
    val radius = watchSpacing(19.dp)
    val shape = RoundedCornerShape(radius)
    val action = if (switch || checkbox) Modifier.toggleable(checked, enabled = mayUse,
        role = if (switch) Role.Switch else Role.Checkbox,
        interactionSource = interaction, indication = null,
        onValueChange = { if (enabled && owner?.allowsInput() != false) { actionFeedback(WatchActionFeedbackKind.CLICK); onChange(it) } })
    else Modifier.selectable(checked, enabled = mayUse, role = Role.RadioButton,
        interactionSource = interaction, indication = null,
        onClick = { if (enabled && owner?.allowsInput() != false) { actionFeedback(WatchActionFeedbackKind.CLICK); onChange(true) } })
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = watchRowMinimum()).clip(shape)
        .watchHeaderBackdropChanges().background(if (pressed) colors.pressed else colors.surface)
        .then(if (visibleFocus) Modifier.border(2.dp, colors.focus, shape) else Modifier).then(action)) {
        val horizontal = minOf(watchSpacing(12.dp), (maxWidth - minOf(48.dp, maxWidth)) / 2f)
        val gap = watchSpacing(9.dp)
        val indicatorWidth = watchIconSize(if (switch) 36.dp else 16.dp)
        val indicatorHeight = watchIconSize(if (switch) 21.dp else 16.dp)
        val position by animateFloatAsState(if (checked) 1f else 0f,
            tween(280, easing = CubicBezierEasing(0.3f, 1.4f, 0.5f, 1f)), label = "preference-toggle-position")
        // Fixed track colors preserve contrast throughout the thumb's decorative motion.
        val track = if (checked) colors.accent else colors.focus
        val indicator: @Composable () -> Unit = {
            Canvas(Modifier.size(indicatorWidth, indicatorHeight)) {
                if (switch) {
                    val trackColor = if (mayUse) track else colors.surface
                    drawRoundRect(trackColor, size = size,
                        cornerRadius = CornerRadius(size.height / 2f))
                    if (!mayUse) drawRoundRect(colors.focus, size = size,
                        cornerRadius = CornerRadius(size.height / 2f), style = Stroke(1.dp.toPx()))
                    val unit = size.height / 21f
                    val thumb = if (!mayUse) colors.disabled else if (themeContrast(colors.text.toArgb(), trackColor.toArgb()) >= 3.0)
                        colors.text else colors.background
                    drawCircle(thumb, 8.5f * unit,
                        center = Offset((10.5f + 15f * position) * unit, size.height / 2f))
                } else if (checked) {
                    val tick = Path().apply {
                        moveTo(size.width * 0.18f, size.height * 0.52f)
                        lineTo(size.width * 0.42f, size.height * 0.75f)
                        lineTo(size.width * 0.82f, size.height * 0.22f)
                    }
                    drawPath(tick, if (mayUse) colors.accent else colors.disabled,
                        style = Stroke(size.minDimension / 9f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
        }
        val title: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier, verticalArrangement = Arrangement.spacedBy(watchSpacing(1.dp))) {
                BasicText(label, Modifier.fillMaxWidth(), style = TextStyle(color = if (mayUse) colors.text else colors.disabled,
                    fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight,
                    fontSynthesis = FontSynthesis.None, fontSize = 16.sp, lineHeight = 20.sp))
                if (detail != null) BasicText(detail, Modifier.fillMaxWidth(), style = TextStyle(color = if (mayUse) colors.secondary else colors.disabled,
                    fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight,
                    fontSynthesis = FontSynthesis.None, fontSize = 14.sp, lineHeight = 17.sp))
            }
        }
        val body = Modifier.fillMaxWidth().padding(horizontal = horizontal, vertical = watchSpacing(8.dp))
        if (maxWidth - horizontal * 2f >= 48.dp + gap + indicatorWidth) {
            Row(body, horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
                title(Modifier.weight(1f))
                indicator()
            }
        } else Column(body, verticalArrangement = Arrangement.spacedBy(gap), horizontalAlignment = Alignment.End) {
            title(Modifier.fillMaxWidth())
            indicator()
        }
    }
}

@Composable
internal fun WatchPreferenceFoot(text: String, error: Boolean = false) {
    val fonts = LocalWatchThemeFonts.current
    val colors = LocalWatchThemeColors.current
    val round = LocalWatchListRound.current ?: LocalConfiguration.current.isScreenRound
    BasicText(text, Modifier.fillMaxWidth().padding(horizontal = watchSpacing(12.dp),
        vertical = watchSpacing(4.dp)), style = TextStyle(color = if (error) colors.error else colors.secondary,
        fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight, fontSynthesis = FontSynthesis.None,
        fontSize = 13.5.sp, lineHeight = 17.sp, textAlign = if (round) TextAlign.Center else TextAlign.Start))
}
