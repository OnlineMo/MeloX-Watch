package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.ui.text.font.FontSynthesis

import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeFonts

import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeIcons

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.onlinemo.meloxwatch.data.themes.themeContrast
import io.github.onlinemo.meloxwatch.data.themes.ThemeIconRole
import io.github.onlinemo.meloxwatch.R
import kotlin.math.roundToInt

/** Static watch surfaces, system fonts and original geometric icons; no remote assets or animation. */
object WatchPalette {
    val Background = Color.Black
    val Row = Color(0xff212121)
    val Raised = Color(0xff2b2b2b)
    val Pressed = Color(0xff3a3a3a)
    val Text = Color.White
    val Secondary = Color(0xffc7c7cc)
    val Disabled = Color(0xffadadad)
    val Accent = Color(0xffff3b4e)
    val Focus = Color(0xff8a8a8a)
    val Outline = Color.White.copy(alpha = 0.14f)
}

@Composable
private fun Modifier.watchRowSurface(color: Color, cornerRadius: Dp): Modifier {
    // The reference cards have no resting outline; keyboard focus and selection draw their own edge.
    return watchHeaderBackdropChanges().background(color, RoundedCornerShape(cornerRadius))
}

@Composable
fun WatchText(
    text: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    error: Boolean = false,
    textAlign: TextAlign = TextAlign.Start,
) {
    val colors = LocalWatchThemeColors.current
    BasicText(text, modifier, style = TextStyle(
        color = when {
            !enabled -> colors.disabled
            error -> colors.error
            primary -> colors.text
            else -> colors.secondary
        },
        fontFamily = LocalWatchThemeFonts.current.originalFamily,
        fontSynthesis = FontSynthesis.None,
        fontSize = if (primary) 16.sp else 14.sp,
        lineHeight = if (primary) 20.sp else 17.sp,
        fontWeight = if (primary) FontWeight.Medium else FontWeight.Normal,
        textAlign = textAlign,
    ))
}

@Composable
fun WatchActionRow(
    label: String,
    enabled: Boolean = true,
    primary: Boolean = false,
    selected: Boolean? = null,
    onClick: () -> Unit,
) {
    WatchContentRow(enabled = enabled, primary = primary, selected = selected, onClick = onClick) {
        WatchText(label, Modifier.fillMaxWidth(), primary = true, enabled = enabled)
    }
}

/** A whole-row command keeps its current value separate from navigation disclosures. */
@Composable
fun WatchValueActionRow(
    label: String,
    glyph: WatchGlyph,
    value: String? = null,
    enabled: Boolean = true,
    selected: Boolean? = null,
    onClick: () -> Unit,
) {
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    WatchContentRow(enabled = enabled, selected = selected, onClick = onClick) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val iconSize = watchIconSize(24.dp)
            val gap = watchSpacing(9.dp)
            val valueWidth = minOf(watchSpacing(80.dp), maxWidth * 0.35f)
            val titleStyle = TextStyle(color = if (enabled) colors.text else colors.disabled,
                fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight,
                fontSynthesis = FontSynthesis.None, fontSize = 16.sp, lineHeight = 20.sp)
            val valueStyle = titleStyle.copy(color = if (enabled) colors.secondary else colors.disabled,
                fontSize = 14.sp, lineHeight = 17.sp)
            val icon: @Composable () -> Unit = {
                Box(Modifier.size(iconSize), contentAlignment = Alignment.Center) {
                    WatchSymbol(glyph, if (enabled) colors.accent else colors.disabled, Modifier.size(watchIconSize(20.dp)))
                }
            }
            val compact = maxWidth - iconSize - gap - (if (value == null) 0.dp else valueWidth + gap) >= 48.dp
            if (compact) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(gap)) {
                icon()
                BasicText(label, Modifier.weight(1f), style = titleStyle)
                if (value != null) BasicText(value, Modifier.widthIn(max = valueWidth), style = valueStyle,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
                icon()
                BasicText(label, Modifier.fillMaxWidth(), style = titleStyle)
                if (value != null) BasicText(value, Modifier.fillMaxWidth(), style = valueStyle)
            }
        }
    }
}

/** Read-only reference rows share the same surface and typography without a fabricated action. */
@Composable
fun WatchInformationRow(label: String, value: String, detail: String? = null, enabled: Boolean = true) {
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    val density = LocalDensity.current
    val valueStyle = TextStyle(color = if (enabled) colors.secondary else colors.disabled, fontFamily = fonts.originalFamily,
        fontWeight = fonts.originalWeight, fontSynthesis = FontSynthesis.None, fontSize = 14.sp, lineHeight = 17.sp)
    val measured = rememberTextMeasurer().measure(value, style = valueStyle, maxLines = 1)
    val valueWidth = with(density) { measured.size.width.toDp() }
    val radius = watchSpacing(19.dp)
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = watchRowMinimum())
        .clip(RoundedCornerShape(radius)).watchRowSurface(colors.surface, radius)
        .semantics(mergeDescendants = true) {}) {
        val horizontal = minOf(watchSpacing(12.dp), (maxWidth - minOf(48.dp, maxWidth)) / 2f)
        val gap = watchSpacing(9.dp)
        val body = Modifier.fillMaxWidth().padding(horizontal = horizontal, vertical = watchSpacing(8.dp))
        val title: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier, verticalArrangement = Arrangement.spacedBy(watchSpacing(1.dp))) {
                BasicText(label, style = TextStyle(color = if (enabled) colors.text else colors.disabled, fontFamily = fonts.originalFamily,
                    fontWeight = fonts.originalWeight, fontSynthesis = FontSynthesis.None, fontSize = 16.sp, lineHeight = 20.sp))
                if (detail != null) BasicText(detail, style = valueStyle)
            }
        }
        if (density.fontScale <= 1f && valueWidth + gap + 72.dp <= maxWidth - horizontal * 2f) {
            Row(body, horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
                title(Modifier.weight(1f))
                BasicText(value, Modifier.widthIn(min = valueWidth), style = valueStyle)
            }
        } else Column(body, verticalArrangement = Arrangement.spacedBy(gap)) {
            title(Modifier.fillMaxWidth())
            BasicText(value, Modifier.fillMaxWidth(), style = valueStyle)
        }
    }
}

/** Confirmation remains in the current window, so opening it does not retire the issuing owner. */
@Composable
fun WatchConfirmationPanel(
    title: String,
    confirmLabel: String,
    cancelLabel: String,
    visible: Boolean,
    confirmEnabled: Boolean = true,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!visible) return
    val colors = LocalWatchThemeColors.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(watchSpacing(22.dp))).watchHeaderBackdropChanges().background(colors.surface)
        .padding(watchSpacing(12.dp)), verticalArrangement = Arrangement.spacedBy(watchSpacing(9.dp))) {
        WatchText(title, Modifier.semantics { heading() }, primary = true)
        content()
        WatchActionRow(confirmLabel, enabled = confirmEnabled, primary = true, onClick = onConfirm)
        WatchActionRow(cancelLabel, onClick = onCancel)
    }
}

/** Navigation keeps a single full-row target, including the icon and disclosure. */
@Composable
fun WatchNavigationRow(
    label: String,
    glyph: WatchGlyph,
    enabled: Boolean = true,
    selected: Boolean? = null,
    detail: String? = null,
    accent: Boolean = false,
    disclosure: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = LocalWatchThemeColors.current
    val itemInteraction = LocalWatchItemInteraction.current
    val actionFeedback = LocalWatchActionFeedback.current
    val fonts = LocalWatchThemeFonts.current
    val drawingOnly = LocalWatchBackSceneDrawing.current
    val interaction = remember { MutableInteractionSource() }
    val pressed = if (drawingOnly) false else interaction.collectIsPressedAsState().value
    val focused = (if (drawingOnly) false else interaction.collectIsFocusedAsState().value) &&
        LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val cornerRadius = watchSpacing(19.dp)
    val shape = RoundedCornerShape(cornerRadius)
    val selection = if (selected == null) Modifier else Modifier.semantics { this.selected = selected }
    BoxWithConstraints(
        Modifier.fillMaxWidth().heightIn(min = watchRowMinimum()).clip(shape)
            .watchRowSurface(if (pressed) colors.pressed else colors.surface, cornerRadius)
            .then(if (focused || selected == true) Modifier.border(2.dp,
                if (focused) colors.focus else colors.accent, shape) else Modifier)
            .then(selection)
            .then(if (drawingOnly) Modifier else Modifier.clickable(interactionSource = interaction, indication = null,
                enabled = enabled && itemInteraction?.enabled != false, role = Role.Button,
                onClick = { if (enabled && itemInteraction?.allowsInput() != false) { actionFeedback(WatchActionFeedbackKind.CLICK); onClick() } })),
        contentAlignment = Alignment.CenterStart,
    ) {
        val horizontal = minOf(watchSpacing(12.dp), (maxWidth - minOf(48.dp, maxWidth)) / 2f)
        val gap = watchSpacing(9.dp)
        val iconSize = watchIconSize(24.dp)
        val disclosureSize = watchIconSize(12.dp)
        val contentModifier = Modifier.fillMaxWidth().padding(horizontal = horizontal, vertical = watchSpacing(8.dp))
        val labelText: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier, verticalArrangement = Arrangement.spacedBy(watchSpacing(2.dp))) {
                BasicText(label, style = TextStyle(
                    color = if (!enabled) colors.disabled else if (accent && themeContrast(colors.accent.toArgb(),
                        (if (pressed) colors.pressed else colors.surface).toArgb()) >= 4.5) colors.accent else if (accent) colors.error else colors.text,
                    fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight,
                    fontSynthesis = FontSynthesis.None, fontSize = 16.sp, lineHeight = 20.sp))
                if (detail != null) BasicText(detail, style = TextStyle(
                    color = if (enabled) colors.secondary else colors.disabled,
                    fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight,
                    fontSynthesis = FontSynthesis.None, fontSize = 12.sp, lineHeight = 16.sp))
            }
        }
        // 大字保留换行；窄列让出披露图标和横向装饰，不压缩文字或触区。
        if (maxWidth - horizontal * 2f >= iconSize + gap + 48.dp + if (disclosure) disclosureSize + gap else 0.dp) {
            Row(contentModifier, verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(gap)) {
                Box(Modifier.size(iconSize), contentAlignment = Alignment.Center) {
                    WatchSymbol(glyph, if (enabled) colors.accent else colors.disabled, Modifier.size(watchIconSize(20.dp)))
                }
                labelText(Modifier.weight(1f))
                if (disclosure) WatchSymbol(WatchGlyph.CHEVRON, if (enabled) colors.secondary else colors.disabled,
                    Modifier.size(disclosureSize))
            }
        } else {
            Column(contentModifier, verticalArrangement = Arrangement.spacedBy(gap)) {
                WatchSymbol(glyph, if (enabled) colors.accent else colors.disabled, Modifier.size(iconSize))
                labelText(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
fun WatchSectionTitle(title: String) {
    val fonts = LocalWatchThemeFonts.current
    BasicText(title, Modifier.fillMaxWidth()
        .padding(start = watchSpacing(12.dp), end = watchSpacing(12.dp),
            top = watchSpacing(12.dp), bottom = watchSpacing(4.dp)).semantics { heading() },
        style = TextStyle(color = LocalWatchThemeColors.current.secondary,
            fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight,
            fontSynthesis = FontSynthesis.None, fontSize = 14.sp, lineHeight = 18.sp,
            textAlign = if (LocalConfiguration.current.isScreenRound || LocalWatchRowEdgeContext.current != null)
                TextAlign.Center else TextAlign.Start))
}

@Composable
fun WatchPageTitle(title: String) {
    val fonts = LocalWatchThemeFonts.current
    val colors = LocalWatchThemeColors.current
    val titleColor = if (themeContrast(colors.accent.toArgb(), colors.background.toArgb()) >= 4.5)
        colors.accent else colors.text
    BasicText(title, Modifier.fillMaxWidth().semantics { heading() }, style = TextStyle(
        color = titleColor, fontFamily = fonts.originalFamily,
        fontWeight = fonts.originalWeight, fontSynthesis = FontSynthesis.None,
        fontSize = 18.sp, lineHeight = 24.sp, textAlign = TextAlign.Center))
}

/** The visible row owns its whole touch area; adjacent actions never share an enlarged hit target. */
@Composable
fun WatchContentRow(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    selected: Boolean? = null,
    onClick: () -> Unit,
    plain: Boolean = false,
    onClickLabel: String? = null,
    onLongClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    controlRole: Role = Role.Button,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalWatchThemeColors.current
    val itemInteraction = LocalWatchItemInteraction.current
    val actionFeedback = LocalWatchActionFeedback.current
    val drawingOnly = LocalWatchBackSceneDrawing.current
    val interaction = remember { MutableInteractionSource() }
    val pressed = if (drawingOnly) false else interaction.collectIsPressedAsState().value
    val focused = (if (drawingOnly) false else interaction.collectIsFocusedAsState().value) &&
        LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val cornerRadius = watchSpacing(if (plain) 14.dp else 19.dp)
    val shape = RoundedCornerShape(cornerRadius)
    val selection = if (selected == null) Modifier else Modifier.semantics { this.selected = selected }
    val click = { if (enabled && itemInteraction?.allowsInput() != false) { actionFeedback(WatchActionFeedbackKind.CLICK); onClick() } }
    val action = if (drawingOnly) Modifier else if (onLongClick == null) Modifier.clickable(
        interactionSource = interaction, indication = null, enabled = enabled && itemInteraction?.enabled != false,
        role = controlRole, onClickLabel = onClickLabel, onClick = click)
    else Modifier.combinedClickable(interactionSource = interaction, indication = null,
        enabled = enabled && itemInteraction?.enabled != false, role = controlRole,
        onClickLabel = onClickLabel, onLongClickLabel = onLongClickLabel,
        onLongClick = { if (enabled && itemInteraction?.allowsInput() != false) onLongClick() }, onClick = click)
    BoxWithConstraints(
        modifier.fillMaxWidth().heightIn(min = if (plain) watchControlSize(56.dp) else watchRowMinimum()).clip(shape)
            .watchRowSurface(if (pressed) colors.pressed else if (primary) colors.raised else colors.surface, cornerRadius)
            .then(if (focused || selected == true) Modifier.border(2.dp,
                if (focused) colors.focus else colors.accent, shape) else Modifier).then(selection).then(action),
    ) {
        // 窄列先让出装饰留白，正文保留与完整触区相同的最小可用宽度。
        val round = LocalWatchListRound.current ?: (LocalConfiguration.current.isScreenRound || LocalWatchRowEdgeContext.current != null)
        val horizontal = minOf(watchSpacing(if (plain && !round) 13.dp else 12.dp), (maxWidth - minOf(48.dp, maxWidth)) / 2f)
        Column(Modifier.fillMaxWidth().padding(horizontal = horizontal, vertical = watchSpacing(8.dp)),
            verticalArrangement = Arrangement.spacedBy(watchSpacing(6.dp)), content = content)
    }
}

@Composable
fun WatchCheckRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    WatchPreferenceRow(label, checked, enabled, switch = false, checkbox = true, onChange = onChange)
}

@Composable
fun WatchSwitchRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    WatchPreferenceRow(label, checked, enabled, switch = true, onChange = onChange)
}

@Composable
fun WatchChoiceRow(label: String, selected: Boolean, enabled: Boolean = true, onSelect: () -> Unit) {
    WatchPreferenceRow(label, selected, enabled, switch = false) { onSelect() }
}


/** Output preference rows keep a real radio action, a reference icon and an independent trailing check. */
@Composable
fun WatchOutputChoiceRow(label: String, glyph: WatchGlyph, selected: Boolean, enabled: Boolean = true, onSelect: () -> Unit) {
    val colors = LocalWatchThemeColors.current
    val itemInteraction = LocalWatchItemInteraction.current
    val actionFeedback = LocalWatchActionFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed = interaction.collectIsPressedAsState().value
    val focused = interaction.collectIsFocusedAsState().value &&
        LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val cornerRadius = watchSpacing(19.dp)
    val shape = RoundedCornerShape(cornerRadius)
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = watchRowMinimum()).clip(shape)
        .watchRowSurface(if (pressed) colors.pressed else colors.surface, cornerRadius)
        .then(if (focused) Modifier.border(2.dp, colors.focus, shape) else Modifier)
        .selectable(selected = selected, interactionSource = interaction, indication = null,
            enabled = enabled && itemInteraction?.enabled != false, role = Role.RadioButton,
            onClick = { if (enabled && itemInteraction?.allowsInput() != false) { actionFeedback(WatchActionFeedbackKind.CLICK); onSelect() } })) {
        val horizontal = minOf(watchSpacing(12.dp), (maxWidth - minOf(48.dp, maxWidth)) / 2f)
        val gap = watchSpacing(9.dp)
        val contentModifier = Modifier.fillMaxWidth().padding(horizontal = horizontal, vertical = watchSpacing(8.dp))
        val check: @Composable () -> Unit = {
            Canvas(Modifier.size(watchIconSize(18.dp))) {
                if (selected) {
                    val tick = Path().apply {
                        moveTo(size.width * 0.18f, size.height * 0.52f)
                        lineTo(size.width * 0.42f, size.height * 0.75f)
                        lineTo(size.width * 0.82f, size.height * 0.22f)
                    }
                    drawPath(tick, if (enabled) colors.text else colors.disabled, style = Stroke(size.minDimension / 9f))
                }
            }
        }
        val compact = maxWidth - horizontal * 2f >= watchIconSize(24.dp) + watchIconSize(18.dp) + gap * 2f + 48.dp
        if (compact) Row(contentModifier, horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
            WatchSymbol(glyph, if (enabled) colors.accent else colors.disabled, Modifier.size(watchIconSize(24.dp)))
            WatchText(label, Modifier.weight(1f), primary = true, enabled = enabled)
            check()
        } else Column(contentModifier, verticalArrangement = Arrangement.spacedBy(gap)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                WatchSymbol(glyph, if (enabled) colors.accent else colors.disabled, Modifier.size(watchIconSize(24.dp)))
                check()
            }
            WatchText(label, Modifier.fillMaxWidth(), primary = true, enabled = enabled)
        }
    }
}

enum class WatchGlyph {
    MENU, BACK, PLAY, PAUSE, PREVIOUS, NEXT, QUEUE, MUSIC, LIBRARY, ALBUM, ARTIST, FOLDER,
    LYRICS, SETTINGS, VOLUME, TIMER, TRANSFER, BACKUP, SEARCH, HELP, INFO, CHEVRON,
    HEART, HEART_FILLED, SHUFFLE, REPEAT, REPEAT_ONE, SEQUENCE, MOON, OUTPUT, RADIO, SORT,
    CHECK, CLOSE, PLUS, MINUS, LOCATE, DOWNLOAD, EYE,
}

@Composable
fun WatchCircleButton(
    label: String,
    glyph: WatchGlyph,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = 48.dp,
    emphasized: Boolean = false,
    visualSize: Dp? = null,
    visualOffset: DpOffset = DpOffset.Zero,
    iconColor: Color? = null,
    onClick: () -> Unit,
) {
    val colors = LocalWatchThemeColors.current
    val itemInteraction = LocalWatchItemInteraction.current
    val actionFeedback = LocalWatchActionFeedback.current
    val drawingOnly = LocalWatchBackSceneDrawing.current
    val interaction = remember { MutableInteractionSource() }
    val pressed = if (drawingOnly) false else interaction.collectIsPressedAsState().value
    val focused = (if (drawingOnly) false else interaction.collectIsFocusedAsState().value) &&
        LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val diameter = visualSize ?: watchSpacing(if (emphasized) 46.dp else
        if (glyph == WatchGlyph.PREVIOUS || glyph == WatchGlyph.NEXT || !LocalConfiguration.current.isScreenRound) 34.dp else 32.dp)
    val contrastSurface = if (pressed) colors.pressed else if (emphasized) colors.raised else colors.surface
    val requestedIcon = if (enabled) iconColor ?: colors.text else colors.disabled
    val foreground = if (themeContrast(requestedIcon.toArgb(), contrastSurface.toArgb()) >= 3.0) requestedIcon else colors.text
    // The reference's visible discs sit inside independent, accessible touch areas.
    Box(
        modifier.size(maxOf(48.dp, size, diameter)),
        contentAlignment = Alignment.Center,
    ) {
        // 圆形裁切只约束固定输入层；玻璃盘的按下态和外阴影仍可完整绘制。
        Box(Modifier.matchParentSize().clip(CircleShape).semantics { contentDescription = label }
            .then(if (drawingOnly) Modifier else Modifier.clickable(interactionSource = interaction, indication = null,
                enabled = enabled && itemInteraction?.enabled != false, role = Role.Button,
                onClick = { if (enabled && itemInteraction?.allowsInput() != false) { actionFeedback(WatchActionFeedbackKind.CLICK); onClick() } })))
        Box(Modifier.absoluteOffset(visualOffset.x, visualOffset.y).size(diameter)
            .watchGlassSurface(pressed, diameter / 2f,
                primaryLowPower = emphasized && (glyph == WatchGlyph.PLAY || glyph == WatchGlyph.PAUSE),
                idleAlpha = if (emphasized && (glyph == WatchGlyph.PLAY || glyph == WatchGlyph.PAUSE)) 0.17f else 0.11f)
            .then(if (focused) Modifier.border(1.5.dp, colors.text, CircleShape) else Modifier),
            contentAlignment = Alignment.Center) {
            WatchSymbol(glyph, foreground,
                Modifier.size(watchIconSize(if (emphasized) 19.5.dp else
                    if (glyph == WatchGlyph.PREVIOUS || glyph == WatchGlyph.NEXT) 15.dp else 16.dp)))
        }
    }
}

@Composable
internal fun WatchSymbol(glyph: WatchGlyph, color: Color, modifier: Modifier) {
    val drawable = when (glyph) {
        WatchGlyph.SORT -> R.drawable.watch_sort
        WatchGlyph.CHECK -> R.drawable.watch_check
        WatchGlyph.CLOSE -> R.drawable.watch_close
        WatchGlyph.PLUS -> R.drawable.watch_plus
        WatchGlyph.DOWNLOAD -> R.drawable.watch_download
        WatchGlyph.EYE -> R.drawable.watch_eye
        WatchGlyph.HEART -> R.drawable.watch_heart
        WatchGlyph.HEART_FILLED -> R.drawable.watch_heart_filled
        WatchGlyph.SHUFFLE -> R.drawable.watch_shuffle
        WatchGlyph.REPEAT -> R.drawable.watch_repeat
        WatchGlyph.REPEAT_ONE -> R.drawable.watch_repeat_one
        WatchGlyph.MOON -> R.drawable.watch_moon
        WatchGlyph.OUTPUT -> R.drawable.watch_output
        WatchGlyph.RADIO -> R.drawable.watch_radio
        else -> null
    }
    val icons = LocalWatchThemeIcons.current
    val role = watchThemeIconRole(glyph)
    val memory = LocalWatchPlaybackVisualMemory.current
    if (role != null && (icons?.contains(role) == true || memory?.iconForMotion(role) != null)) {
        val currentIcons = icons
        val fallback = drawable?.let { painterResource(it) }
        Canvas(modifier) {
            val held = memory?.iconForMotion(role)
            val image = held ?: currentIcons?.retain(role)
            if (image == null) {
                if (fallback != null) with(fallback) { draw(size = this@Canvas.size, colorFilter = ColorFilter.tint(color)) }
                else drawWatchGlyph(glyph, color)
            } else try {
                val region = image.region
                drawImage(image.bitmap.asImageBitmap(),
                    srcOffset = IntOffset(region.left, region.top), srcSize = IntSize(region.width, region.height),
                    dstSize = IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1)),
                    colorFilter = ColorFilter.tint(color), filterQuality = FilterQuality.Low)
                if (held == null && currentIcons != null) memory?.noteIcon(role) { currentIcons.retain(role) }
            } finally { if (held == null) image.close() }
        }
        return
    }
    if (drawable != null) {
        Image(painterResource(drawable), contentDescription = null, modifier = modifier, colorFilter = ColorFilter.tint(color))
        return
    }
    Canvas(modifier) { drawWatchGlyph(glyph, color) }
}

/** Only the Visit target uses this branch; live disabled controls retain their normal behavior. */
internal val LocalWatchBackSceneDrawing = androidx.compose.runtime.staticCompositionLocalOf { false }

internal fun watchThemeIconRole(glyph: WatchGlyph): ThemeIconRole? = when (glyph) {
    WatchGlyph.PLAY -> ThemeIconRole.PLAY
    WatchGlyph.PAUSE -> ThemeIconRole.PAUSE
    WatchGlyph.PREVIOUS -> ThemeIconRole.PREVIOUS
    WatchGlyph.NEXT -> ThemeIconRole.NEXT
    WatchGlyph.MENU -> ThemeIconRole.MENU
    WatchGlyph.BACK -> ThemeIconRole.BACK
    WatchGlyph.LYRICS -> ThemeIconRole.LYRICS
    WatchGlyph.HEART, WatchGlyph.HEART_FILLED -> ThemeIconRole.FAVORITE
    WatchGlyph.QUEUE -> ThemeIconRole.QUEUE
    else -> null
}

// 固定 24 单位路径只解析一次；播放与歌词入口共用圆角图形，绘制时沿实际图标尺寸缩放。
private val watchPreviousGlyphPath = PathParser().parsePathString(
    "M11.6 6.4v11.2a.8.8 0 0 1-1.26.66l-8-5.6a.8.8 0 0 1 0-1.32l8-5.6a.8.8 0 0 1 1.26.66zm10.4 0v11.2a.8.8 0 0 1-1.26.66l-8-5.6a.8.8 0 0 1 0-1.32l8-5.6A.8.8 0 0 1 22 6.4z"
).toPath()
private val watchNextGlyphPath = PathParser().parsePathString(
    "M12.4 6.4v11.2a.8.8 0 0 0 1.26.66l8-5.6a.8.8 0 0 0 0-1.32l-8-5.6a.8.8 0 0 0-1.26.66zM2 6.4v11.2a.8.8 0 0 0 1.26.66l8-5.6a.8.8 0 0 0 0-1.32l-8-5.6A.8.8 0 0 0 2 6.4z"
).toPath()
private val watchLyricsGlyphPath = PathParser().parsePathString(
    "M5.6 4h12.8A2.6 2.6 0 0 1 21 6.6v7.8a2.6 2.6 0 0 1-2.6 2.6H11l-4.4 3.4V17h-1A2.6 2.6 0 0 1 3 14.4V6.6A2.6 2.6 0 0 1 5.6 4zM7.6 9h8.8M7.6 12.4h5.6"
).toPath()
private val watchVolumeSpeakerGlyphPath = PathParser().parsePathString(
    "M4 9.4h2.8l4.3-3.6a.7.7 0 0 1 1.15.54v11.32a.7.7 0 0 1-1.15.54L6.8 14.6H4a1 1 0 0 1-1-1v-3.2a1 1 0 0 1 1-1z"
).toPath()
private val watchVolumeWavesGlyphPath = PathParser().parsePathString(
    "M15.6 9a4.3 4.3 0 0 1 0 6M18.2 6.4a8 8 0 0 1 0 11.2"
).toPath()

private fun DrawScope.drawWatchGlyph(glyph: WatchGlyph, color: Color) {
    val width = size.width
    val height = size.height
    val stroke = 2.dp.toPx()
    fun line(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(color,
        Offset(width * x1, height * y1), Offset(width * x2, height * y2), strokeWidth = stroke)
    fun triangle(left: Float, right: Float) {
        val path = Path().apply {
            moveTo(width * left, height * 0.16f)
            lineTo(width * right, height * 0.5f)
            lineTo(width * left, height * 0.84f)
            close()
        }
        drawPath(path, color)
    }
    when (glyph) {
        WatchGlyph.SEQUENCE -> {
            val path = Path().apply {
                for (y in listOf(0.32f, 0.68f)) {
                    moveTo(width * 0.17f, height * y); lineTo(width * 0.82f, height * y)
                    moveTo(width * 0.66f, height * (y - 0.13f)); lineTo(width * 0.82f, height * y)
                    lineTo(width * 0.66f, height * (y + 0.13f))
                }
            }
            drawPath(path, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        WatchGlyph.MENU -> for (x in listOf(5f / 24f, 0.5f, 19f / 24f))
            drawCircle(color, width / 12f, Offset(width * x, height / 2f))
        WatchGlyph.QUEUE -> for (y in listOf(6.5f, 12f, 17.5f)) {
            drawCircle(color, width * 1.7f / 24f, Offset(width * 4.6f / 24f, height * y / 24f))
            drawRoundRect(color, Offset(width * 8.6f / 24f, height * (y - 1.1f) / 24f),
                Size(width * 12.6f / 24f, height * 2.2f / 24f), CornerRadius(width * 1.1f / 24f))
        }
        WatchGlyph.BACK -> {
            val path = Path().apply {
                moveTo(width * 0.65f, height * 0.15f)
                lineTo(width * 0.3f, height * 0.5f)
                lineTo(width * 0.65f, height * 0.85f)
            }
            drawPath(path, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        WatchGlyph.CHEVRON -> {
            val path = Path().apply {
                moveTo(width * 0.35f, height * 0.2f)
                lineTo(width * 0.65f, height * 0.5f)
                lineTo(width * 0.35f, height * 0.8f)
            }
            drawPath(path, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        WatchGlyph.MUSIC -> {
            line(0.35f, 0.2f, 0.8f, 0.12f); line(0.35f, 0.2f, 0.35f, 0.73f); line(0.8f, 0.12f, 0.8f, 0.65f)
            drawCircle(color, width * 0.13f, Offset(width * 0.23f, height * 0.75f))
            drawCircle(color, width * 0.13f, Offset(width * 0.68f, height * 0.67f))
        }
        WatchGlyph.LIBRARY -> {
            line(0.15f, 0.15f, 0.15f, 0.85f); line(0.35f, 0.15f, 0.35f, 0.85f)
            line(0.57f, 0.17f, 0.57f, 0.85f); line(0.7f, 0.19f, 0.86f, 0.83f)
        }
        WatchGlyph.ALBUM -> {
            drawRoundRect(color, Offset(width * 0.12f, height * 0.12f), Size(width * 0.76f, height * 0.76f),
                CornerRadius(width * 0.12f), style = Stroke(stroke))
            drawCircle(color, width * 0.21f, style = Stroke(stroke))
            drawCircle(color, width * 0.045f)
        }
        WatchGlyph.ARTIST -> {
            drawCircle(color, width * 0.18f, Offset(width * 0.5f, height * 0.29f), style = Stroke(stroke))
            drawArc(color, 180f, 180f, false, Offset(width * 0.17f, height * 0.52f),
                Size(width * 0.66f, height * 0.6f), style = Stroke(stroke))
        }
        WatchGlyph.FOLDER -> {
            val path = Path().apply {
                moveTo(width * 0.12f, height * 0.3f); lineTo(width * 0.12f, height * 0.18f)
                lineTo(width * 0.4f, height * 0.18f); lineTo(width * 0.5f, height * 0.3f)
                lineTo(width * 0.88f, height * 0.3f); lineTo(width * 0.88f, height * 0.82f)
                lineTo(width * 0.12f, height * 0.82f); close()
            }
            drawPath(path, color, style = Stroke(stroke))
        }
        WatchGlyph.LYRICS -> {
            withTransform({ scale(width / 24f, height / 24f, pivot = Offset.Zero) }) {
                drawPath(watchLyricsGlyphPath, color,
                    style = Stroke(2.1f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        WatchGlyph.SETTINGS -> {
            drawCircle(color, width * 0.24f, style = Stroke(stroke)); drawCircle(color, width * 0.08f, style = Stroke(stroke))
            for ((x, y) in listOf(0.5f to 0.08f, 0.8f to 0.2f, 0.92f to 0.5f, 0.8f to 0.8f,
                0.5f to 0.92f, 0.2f to 0.8f, 0.08f to 0.5f, 0.2f to 0.2f)) {
                line(0.5f + (x - 0.5f) * 0.64f, 0.5f + (y - 0.5f) * 0.64f, x, y)
            }
        }
        WatchGlyph.VOLUME -> {
            withTransform({ scale(width / 24f, height / 24f, pivot = Offset.Zero) }) {
                drawPath(watchVolumeSpeakerGlyphPath, color)
                drawPath(watchVolumeWavesGlyphPath, color,
                    style = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        WatchGlyph.TIMER -> {
            drawCircle(color, width * 0.35f, Offset(width * 0.5f, height * 0.55f), style = Stroke(stroke))
            line(0.4f, 0.06f, 0.6f, 0.06f); line(0.5f, 0.2f, 0.5f, 0.08f)
            line(0.5f, 0.32f, 0.5f, 0.55f); line(0.5f, 0.55f, 0.68f, 0.55f)
        }
        WatchGlyph.TRANSFER -> {
            val path = Path().apply {
                moveTo(width * 0.3f, height * 0.15f); lineTo(width * 0.3f, height * 0.82f)
                moveTo(width * 0.15f, height * 0.3f); lineTo(width * 0.3f, height * 0.15f)
                lineTo(width * 0.45f, height * 0.3f)
                moveTo(width * 0.7f, height * 0.18f); lineTo(width * 0.7f, height * 0.85f)
                moveTo(width * 0.55f, height * 0.7f); lineTo(width * 0.7f, height * 0.85f)
                lineTo(width * 0.85f, height * 0.7f)
            }
            drawPath(path, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        WatchGlyph.BACKUP -> {
            val path = Path().apply {
                moveTo(width * 0.5f, height * 0.12f); lineTo(width * 0.5f, height * 0.62f)
                moveTo(width * 0.3f, height * 0.42f); lineTo(width * 0.5f, height * 0.62f)
                lineTo(width * 0.7f, height * 0.42f)
                moveTo(width * 0.15f, height * 0.62f); lineTo(width * 0.15f, height * 0.85f)
                lineTo(width * 0.85f, height * 0.85f); lineTo(width * 0.85f, height * 0.62f)
            }
            drawPath(path, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        WatchGlyph.SEARCH -> {
            drawCircle(color, width * 0.27f, Offset(width * 0.4f, height * 0.4f), style = Stroke(stroke))
            line(0.61f, 0.61f, 0.88f, 0.88f)
        }
        WatchGlyph.MINUS -> line(0.22f, 0.5f, 0.78f, 0.5f)
        WatchGlyph.LOCATE -> {
            val center = Offset(width / 2f, height / 2f)
            drawCircle(color, size.minDimension * 0.27f, center, style = Stroke(stroke))
            drawCircle(color, size.minDimension * 0.07f, center)
            for (direction in listOf(-1f, 1f)) {
                drawLine(color, center + Offset(direction * width * 0.33f, 0f),
                    center + Offset(direction * width * 0.46f, 0f), strokeWidth = stroke, cap = StrokeCap.Round)
                drawLine(color, center + Offset(0f, direction * height * 0.33f),
                    center + Offset(0f, direction * height * 0.46f), strokeWidth = stroke, cap = StrokeCap.Round)
            }
        }
        WatchGlyph.INFO, WatchGlyph.HELP -> {
            drawCircle(color, width * 0.38f, style = Stroke(stroke))
            drawCircle(color, width * 0.045f, Offset(width * 0.5f, height * 0.29f))
            line(0.5f, 0.45f, 0.5f, 0.73f)
        }
        WatchGlyph.PLAY -> triangle(0.27f, 0.85f)
        WatchGlyph.PAUSE -> {
            drawRect(color, Offset(width * 0.23f, height * 0.17f), Size(width * 0.18f, height * 0.66f))
            drawRect(color, Offset(width * 0.59f, height * 0.17f), Size(width * 0.18f, height * 0.66f))
        }
        WatchGlyph.PREVIOUS -> withTransform({ scale(width / 24f, height / 24f, pivot = Offset.Zero) }) {
            drawPath(watchPreviousGlyphPath, color)
        }
        WatchGlyph.NEXT -> withTransform({ scale(width / 24f, height / 24f, pivot = Offset.Zero) }) {
            drawPath(watchNextGlyphPath, color)
        }
        WatchGlyph.HEART, WatchGlyph.HEART_FILLED, WatchGlyph.SHUFFLE, WatchGlyph.REPEAT,
        WatchGlyph.REPEAT_ONE, WatchGlyph.MOON, WatchGlyph.OUTPUT, WatchGlyph.RADIO, WatchGlyph.SORT,
        WatchGlyph.CHECK, WatchGlyph.CLOSE, WatchGlyph.PLUS, WatchGlyph.DOWNLOAD, WatchGlyph.EYE -> Unit
    }
}
