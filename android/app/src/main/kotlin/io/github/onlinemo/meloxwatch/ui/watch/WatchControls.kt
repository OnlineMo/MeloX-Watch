package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.ui.text.font.FontSynthesis

import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeFonts

import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.onlinemo.meloxwatch.data.themes.themeContrast
import io.github.onlinemo.meloxwatch.R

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
private fun Modifier.watchRowSurface(color: Color, cornerRadius: Dp, outline: Color? = null): Modifier {
    val context = LocalWatchRowEdgeContext.current
    if (context == null || LocalDensity.current.fontScale > 1f) {
        return background(color).then(if (outline == null) Modifier
            else Modifier.border(1.dp, outline, RoundedCornerShape(cornerRadius)))
    }
    return then(WatchRowSurfaceElement(
        context = context,
        color = color,
        backdrop = LocalWatchThemeColors.current.background,
        cornerRadius = cornerRadius,
        outline = outline,
        verticalSample = watchSpacing(15.dp),
        horizontalInset = watchSpacing(8.dp),
    ))
}

private data class WatchRowSurfaceElement(
    val context: WatchRowEdgeContext,
    val color: Color,
    val backdrop: Color,
    val cornerRadius: Dp,
    val outline: Color?,
    val verticalSample: Dp,
    val horizontalInset: Dp,
) : ModifierNodeElement<WatchRowSurfaceNode>() {
    override fun create() = WatchRowSurfaceNode(this)

    override fun update(node: WatchRowSurfaceNode) {
        node.surface = this
        if (context.isPresentedNow()) node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "watchRowSurface"
        properties["color"] = color
        properties["cornerRadius"] = cornerRadius
    }
}

/** 行的实测位置驱动材质与内容在同一轮等比绘制，原布局和独立触区保持。 */
private class WatchRowSurfaceNode(var surface: WatchRowSurfaceElement) : Modifier.Node(),
    DrawModifierNode, GlobalPositionAwareModifierNode {
    override val shouldAutoInvalidate = false
    private var rowPosition = Offset.Zero
    private var rowSize = IntSize.Zero
    private var hasPosition = false
    private var rowVisible = false

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (!surface.context.isPresentedNow() || !coordinates.isAttached) return
        val position = coordinates.positionInWindow()
        val measuredSize = coordinates.size
        val visibleBounds = coordinates.boundsInWindow()
        val visible = visibleBounds.width > 0f && visibleBounds.height > 0f
        if (!hasPosition || rowPosition != position || rowSize != measuredSize || rowVisible != visible) {
            rowPosition = position
            rowSize = measuredSize
            hasPosition = true
            rowVisible = visible
            invalidateDraw()
        }
    }

    override fun onReset() {
        rowSize = IntSize.Zero
        hasPosition = false
        rowVisible = false
    }

    override fun onDetach() {
        rowSize = IntSize.Zero
        hasPosition = false
        rowVisible = false
    }

    override fun ContentDrawScope.draw() {
        if (!surface.context.isPresentedNow()) {
            drawContent()
            return
        }
        val bounds = if (hasPosition && rowVisible) {
            watchRowSurfaceBounds(
                circle = surface.context.circleInWindow,
                rowInWindow = Rect(rowPosition, size),
                verticalSamplePx = surface.verticalSample.toPx(),
                horizontalInsetPx = surface.horizontalInset.toPx(),
            )
        } else Rect(Offset.Zero, size)
        val rowScale = if (size.width > 0f) (bounds.width / size.width).coerceIn(0.5f, 1f) else 1f
        if (rowScale < 1f) drawRect(surface.backdrop)
        val contentScope = this
        withTransform({
            translate(bounds.center.x - size.width * rowScale / 2f, bounds.center.y - size.height * rowScale / 2f)
            scale(scaleX = rowScale, scaleY = rowScale, pivot = Offset.Zero)
        }) {
            val corner = minOf(surface.cornerRadius.toPx(), size.width / 2f, size.height / 2f)
            drawRoundRect(surface.color, cornerRadius = CornerRadius(corner))
            surface.outline?.let { color ->
                val stroke = 1.dp.toPx()
                if (size.width > stroke && size.height > stroke) {
                    drawRoundRect(color, Offset(stroke / 2f, stroke / 2f),
                        Size(size.width - stroke, size.height - stroke),
                        CornerRadius((corner - stroke / 2f).coerceAtLeast(0f)), style = Stroke(stroke))
                }
            }
            // 保留当前ContentDrawScope，在同一canvas变换内绘制后继内容。
            contentScope.drawContent()
        }
    }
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
            val iconSize = watchSpacing(24.dp)
            val gap = watchSpacing(9.dp)
            val valueWidth = minOf(watchSpacing(80.dp), maxWidth * 0.35f)
            val titleStyle = TextStyle(color = if (enabled) colors.text else colors.disabled,
                fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight,
                fontSynthesis = FontSynthesis.None, fontSize = 16.sp, lineHeight = 20.sp)
            val valueStyle = titleStyle.copy(color = if (enabled) colors.secondary else colors.disabled,
                fontSize = 14.sp, lineHeight = 17.sp)
            val icon: @Composable () -> Unit = {
                Box(Modifier.size(iconSize), contentAlignment = Alignment.Center) {
                    WatchSymbol(glyph, if (enabled) colors.accent else colors.disabled, Modifier.size(watchSpacing(20.dp)))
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
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(watchSpacing(22.dp))).background(colors.surface)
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
    onClick: () -> Unit,
) {
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val cornerRadius = watchSpacing(19.dp)
    val shape = RoundedCornerShape(cornerRadius)
    val selection = if (selected == null) Modifier else Modifier.semantics { this.selected = selected }
    BoxWithConstraints(
        Modifier.fillMaxWidth().heightIn(min = watchRowMinimum()).clip(shape)
            .watchRowSurface(if (pressed) colors.pressed else colors.surface, cornerRadius)
            .then(if (focused || selected == true) Modifier.border(2.dp,
                if (focused) colors.focus else colors.accent, shape) else Modifier)
            .then(selection)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled,
                role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.CenterStart,
    ) {
        val horizontal = minOf(watchSpacing(12.dp), (maxWidth - minOf(48.dp, maxWidth)) / 2f)
        val gap = watchSpacing(9.dp)
        val iconSize = watchSpacing(24.dp)
        val disclosureSize = watchSpacing(12.dp)
        val contentModifier = Modifier.fillMaxWidth().padding(horizontal = horizontal, vertical = watchSpacing(8.dp))
        val labelText: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier, verticalArrangement = Arrangement.spacedBy(watchSpacing(2.dp))) {
                BasicText(label, style = TextStyle(
                    color = if (enabled) colors.text else colors.disabled,
                    fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight,
                    fontSynthesis = FontSynthesis.None, fontSize = 16.sp, lineHeight = 20.sp))
                if (detail != null) BasicText(detail, style = TextStyle(
                    color = if (enabled) colors.secondary else colors.disabled,
                    fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight,
                    fontSynthesis = FontSynthesis.None, fontSize = 12.sp, lineHeight = 16.sp))
            }
        }
        // 大字保留换行；窄列让出披露图标和横向装饰，不压缩文字或触区。
        if (maxWidth - horizontal * 2f >= iconSize + disclosureSize + gap * 2f + 48.dp) {
            Row(contentModifier, verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(gap)) {
                Box(Modifier.size(iconSize), contentAlignment = Alignment.Center) {
                    WatchSymbol(glyph, if (enabled) colors.accent else colors.disabled, Modifier.size(watchSpacing(20.dp)))
                }
                labelText(Modifier.weight(1f))
                WatchSymbol(WatchGlyph.CHEVRON, if (enabled) colors.text.copy(alpha = 0.36f) else colors.disabled,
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
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalWatchThemeColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val cornerRadius = watchSpacing(19.dp)
    val shape = RoundedCornerShape(cornerRadius)
    val selection = if (selected == null) Modifier else Modifier.semantics { this.selected = selected }
    BoxWithConstraints(
        modifier.fillMaxWidth().heightIn(min = watchRowMinimum()).clip(shape)
            .watchRowSurface(if (pressed) colors.pressed else if (primary) colors.raised else colors.surface, cornerRadius)
            .then(if (focused || selected == true) Modifier.border(2.dp,
                if (focused) colors.focus else colors.accent, shape) else Modifier).then(selection)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
    ) {
        // 窄列先让出装饰留白，正文保留与完整触区相同的最小可用宽度。
        val horizontal = minOf(watchSpacing(12.dp), (maxWidth - minOf(48.dp, maxWidth)) / 2f)
        Column(Modifier.fillMaxWidth().padding(horizontal = horizontal, vertical = watchSpacing(8.dp)),
            verticalArrangement = Arrangement.spacedBy(watchSpacing(6.dp)), content = content)
    }
}

@Composable
fun WatchCheckRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    WatchToggleRow(label, checked, enabled, Role.Checkbox, onChange)
}

@Composable
fun WatchSwitchRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    WatchToggleRow(label, checked, enabled, Role.Switch, onChange)
}

@Composable
private fun WatchToggleRow(label: String, checked: Boolean, enabled: Boolean, role: Role, onChange: (Boolean) -> Unit) {
    val colors = LocalWatchThemeColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val cornerRadius = watchSpacing(14.dp)
    val shape = RoundedCornerShape(cornerRadius)
    BoxWithConstraints(
        Modifier.fillMaxWidth().heightIn(min = watchRowMinimum()).clip(shape)
            .watchRowSurface(if (pressed) colors.pressed else colors.surface, cornerRadius,
                outline = if (focused) null else colors.outline)
            .then(if (focused) Modifier.border(2.dp, colors.focus, shape) else Modifier)
            .toggleable(value = checked, interactionSource = interaction, indication = null,
                enabled = enabled, role = role, onValueChange = onChange),
        contentAlignment = Alignment.CenterStart,
    ) {
        val horizontal = minOf(watchSpacing(12.dp), (maxWidth - minOf(48.dp, maxWidth)) / 2f)
        val gap = watchSpacing(10.dp)
        val contentModifier = Modifier.fillMaxWidth().padding(horizontal = horizontal, vertical = watchSpacing(12.dp))
        val indicatorWidth = if (role == Role.Switch) 32.dp else 24.dp
        val indicator: @Composable () -> Unit = {
            Canvas(if (role == Role.Switch) Modifier.size(32.dp, 24.dp) else Modifier.size(24.dp)) {
                val color = if (enabled) colors.text else colors.disabled
                if (role == Role.Switch) {
                    drawRoundRect(color, Offset(0f, size.height / 6f), Size(size.width, size.height * 2f / 3f),
                        CornerRadius(size.height / 3f),
                        style = if (checked) androidx.compose.ui.graphics.drawscope.Fill else Stroke(2.dp.toPx()))
                    drawCircle(if (checked) colors.background else color, size.height * 0.22f,
                        Offset(size.width * if (checked) 0.75f else 0.25f, size.height / 2f))
                } else {
                    val inset = 2.dp.toPx()
                    drawRoundRect(color, Offset(inset, inset), Size(size.width - inset * 2f, size.height - inset * 2f),
                        CornerRadius(4.dp.toPx()), style = if (checked) androidx.compose.ui.graphics.drawscope.Fill else Stroke(2.dp.toPx()))
                    if (checked) {
                        val tick = Path().apply {
                            moveTo(size.width * 0.27f, size.height * 0.52f)
                            lineTo(size.width * 0.43f, size.height * 0.68f)
                            lineTo(size.width * 0.75f, size.height * 0.34f)
                        }
                        drawPath(tick, colors.background, style = Stroke(2.dp.toPx()))
                    }
                }
            }
        }
        // 图形和间隔不能把文字的权重列压至零；不足时保持同一整行操作并转为单列。
        if (maxWidth - horizontal * 2f >= indicatorWidth + gap + 48.dp) {
            Row(contentModifier, horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
                indicator()
                WatchText(label, Modifier.weight(1f), primary = true, enabled = enabled)
            }
        } else {
            Column(contentModifier, verticalArrangement = Arrangement.spacedBy(gap)) {
                indicator()
                WatchText(label, Modifier.fillMaxWidth(), primary = true, enabled = enabled)
            }
        }
    }
}

@Composable
fun WatchChoiceRow(label: String, selected: Boolean, enabled: Boolean = true, onSelect: () -> Unit) {
    val colors = LocalWatchThemeColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val cornerRadius = watchSpacing(14.dp)
    val shape = RoundedCornerShape(cornerRadius)
    BoxWithConstraints(
        Modifier.fillMaxWidth().heightIn(min = watchRowMinimum()).clip(shape)
            .watchRowSurface(if (pressed) colors.pressed else colors.surface, cornerRadius,
                outline = if (focused) null else colors.outline)
            .then(if (focused) Modifier.border(2.dp, colors.focus, shape) else Modifier)
            .selectable(selected = selected, interactionSource = interaction, indication = null,
                enabled = enabled, role = Role.RadioButton, onClick = onSelect),
        contentAlignment = Alignment.CenterStart,
    ) {
        val horizontal = minOf(watchSpacing(12.dp), (maxWidth - minOf(48.dp, maxWidth)) / 2f)
        val gap = watchSpacing(10.dp)
        val contentModifier = Modifier.fillMaxWidth().padding(horizontal = horizontal, vertical = watchSpacing(12.dp))
        val indicator: @Composable () -> Unit = {
            Canvas(Modifier.size(24.dp)) {
                val color = if (enabled) colors.text else colors.disabled
                drawCircle(color, radius = size.minDimension * 0.4f, style = Stroke(2.dp.toPx()))
                if (selected) drawCircle(color, radius = size.minDimension * 0.22f)
            }
        }
        if (maxWidth - horizontal * 2f >= 24.dp + gap + 48.dp) {
            Row(contentModifier, horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
                indicator()
                WatchText(label, Modifier.weight(1f), primary = true, enabled = enabled)
            }
        } else {
            Column(contentModifier, verticalArrangement = Arrangement.spacedBy(gap)) {
                indicator()
                WatchText(label, Modifier.fillMaxWidth(), primary = true, enabled = enabled)
            }
        }
    }
}


/** Output preference rows keep a real radio action, a reference icon and an independent trailing check. */
@Composable
fun WatchOutputChoiceRow(label: String, glyph: WatchGlyph, selected: Boolean, enabled: Boolean = true, onSelect: () -> Unit) {
    val colors = LocalWatchThemeColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val cornerRadius = watchSpacing(19.dp)
    val shape = RoundedCornerShape(cornerRadius)
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = watchRowMinimum()).clip(shape)
        .watchRowSurface(if (pressed) colors.pressed else colors.surface, cornerRadius)
        .then(if (focused) Modifier.border(2.dp, colors.focus, shape) else Modifier)
        .selectable(selected = selected, interactionSource = interaction, indication = null,
            enabled = enabled, role = Role.RadioButton, onClick = onSelect)) {
        val horizontal = minOf(watchSpacing(12.dp), (maxWidth - minOf(48.dp, maxWidth)) / 2f)
        val gap = watchSpacing(9.dp)
        val contentModifier = Modifier.fillMaxWidth().padding(horizontal = horizontal, vertical = watchSpacing(8.dp))
        val check: @Composable () -> Unit = {
            Canvas(Modifier.size(watchSpacing(18.dp))) {
                if (selected) {
                    val tick = Path().apply {
                        moveTo(size.width * 0.18f, size.height * 0.52f)
                        lineTo(size.width * 0.42f, size.height * 0.75f)
                        lineTo(size.width * 0.82f, size.height * 0.22f)
                    }
                    drawPath(tick, if (enabled) colors.text else colors.disabled, style = Stroke(2.dp.toPx()))
                }
            }
        }
        val compact = maxWidth - horizontal * 2f >= watchSpacing(24.dp) + watchSpacing(18.dp) + gap * 2f + 48.dp
        if (compact) Row(contentModifier, horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
            WatchSymbol(glyph, if (enabled) colors.accent else colors.disabled, Modifier.size(watchSpacing(24.dp)))
            WatchText(label, Modifier.weight(1f), primary = true, enabled = enabled)
            check()
        } else Column(contentModifier, verticalArrangement = Arrangement.spacedBy(gap)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                WatchSymbol(glyph, if (enabled) colors.accent else colors.disabled, Modifier.size(watchSpacing(24.dp)))
                check()
            }
            WatchText(label, Modifier.fillMaxWidth(), primary = true, enabled = enabled)
        }
    }
}

enum class WatchGlyph {
    MENU, BACK, PLAY, PAUSE, PREVIOUS, NEXT, QUEUE, MUSIC, LIBRARY, ALBUM, ARTIST, FOLDER,
    LYRICS, SETTINGS, VOLUME, TIMER, TRANSFER, BACKUP, SEARCH, HELP, INFO, CHEVRON,
    HEART, HEART_FILLED, SHUFFLE, REPEAT, REPEAT_ONE, SEQUENCE, MOON, OUTPUT, RADIO,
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
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val diameter = visualSize ?: watchSpacing(if (emphasized) 46.dp else
        if (glyph == WatchGlyph.PREVIOUS || glyph == WatchGlyph.NEXT || !LocalConfiguration.current.isScreenRound) 34.dp else 32.dp)
    val rim = remember(colors.text) { Brush.linearGradient(
        0f to colors.text.copy(alpha = 0.55f), 0.32f to colors.text.copy(alpha = 0.06f),
        0.66f to colors.text.copy(alpha = 0.05f), 1f to colors.text.copy(alpha = 0.34f)) }
    // The reference's visible discs sit inside independent, accessible touch areas.
    Box(
        modifier.size(maxOf(48.dp, size, diameter)).clip(CircleShape)
            .semantics { contentDescription = label }
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.absoluteOffset(visualOffset.x, visualOffset.y).size(diameter).clip(CircleShape)
            .background(colors.text.copy(alpha = if (pressed) 0.26f else if (emphasized) 0.17f else 0.11f))
            .border(BorderStroke(watchSpacing(0.75.dp), rim), CircleShape)
            .then(if (focused) Modifier.border(1.5.dp, colors.text, CircleShape) else Modifier),
            contentAlignment = Alignment.Center) {
            WatchSymbol(glyph, if (enabled) iconColor ?: colors.text else colors.disabled,
                Modifier.size(watchSpacing(if (emphasized) 19.5.dp else
                    if (glyph == WatchGlyph.PREVIOUS || glyph == WatchGlyph.NEXT) 15.dp else 16.dp)))
        }
    }
}

@Composable
private fun WatchSymbol(glyph: WatchGlyph, color: Color, modifier: Modifier) {
    val drawable = when (glyph) {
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
    if (drawable != null) {
        Image(painterResource(drawable), contentDescription = null, modifier = modifier, colorFilter = ColorFilter.tint(color))
        return
    }
    Canvas(modifier) {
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
                    moveTo(width * 0.2f, height * 0.5f); lineTo(width * 0.8f, height * 0.5f)
                    moveTo(width * 0.6f, height * 0.27f); lineTo(width * 0.82f, height * 0.5f)
                    lineTo(width * 0.6f, height * 0.73f)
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
                drawRoundRect(color, Offset(width * 0.1f, height * 0.14f), Size(width * 0.8f, height * 0.72f),
                    CornerRadius(width * 0.1f), style = Stroke(stroke))
                line(0.25f, 0.35f, 0.75f, 0.35f); line(0.25f, 0.5f, 0.65f, 0.5f); line(0.25f, 0.65f, 0.75f, 0.65f)
            }
            WatchGlyph.SETTINGS -> {
                drawCircle(color, width * 0.24f, style = Stroke(stroke)); drawCircle(color, width * 0.08f, style = Stroke(stroke))
                for ((x, y) in listOf(0.5f to 0.08f, 0.8f to 0.2f, 0.92f to 0.5f, 0.8f to 0.8f,
                    0.5f to 0.92f, 0.2f to 0.8f, 0.08f to 0.5f, 0.2f to 0.2f)) {
                    line(0.5f + (x - 0.5f) * 0.64f, 0.5f + (y - 0.5f) * 0.64f, x, y)
                }
            }
            WatchGlyph.VOLUME -> {
                val path = Path().apply {
                    moveTo(width * 0.12f, height * 0.36f); lineTo(width * 0.3f, height * 0.36f)
                    lineTo(width * 0.52f, height * 0.18f); lineTo(width * 0.52f, height * 0.82f)
                    lineTo(width * 0.3f, height * 0.64f); lineTo(width * 0.12f, height * 0.64f); close()
                }
                drawPath(path, color, style = Stroke(stroke))
                drawArc(color, -60f, 120f, false, Offset(width * 0.47f, height * 0.19f),
                    Size(width * 0.4f, height * 0.62f), style = Stroke(stroke))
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
            WatchGlyph.PREVIOUS -> { line(0.16f, 0.16f, 0.16f, 0.84f); triangle(0.79f, 0.28f) }
            WatchGlyph.NEXT -> { triangle(0.21f, 0.72f); line(0.84f, 0.16f, 0.84f, 0.84f) }
            WatchGlyph.HEART, WatchGlyph.HEART_FILLED, WatchGlyph.SHUFFLE, WatchGlyph.REPEAT,
            WatchGlyph.REPEAT_ONE, WatchGlyph.MOON, WatchGlyph.OUTPUT, WatchGlyph.RADIO -> Unit
        }
    }
}
