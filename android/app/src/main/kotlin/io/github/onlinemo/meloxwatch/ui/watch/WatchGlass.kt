package io.github.onlinemo.meloxwatch.ui.watch

import android.graphics.Paint
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.LocalReduceMotion
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeFonts
import io.github.onlinemo.meloxwatch.data.themes.BackgroundViewport
import io.github.onlinemo.meloxwatch.data.themes.themeContrast

/** 控件只绘制共享背景派生图；不启动采样、解码或独立模糊任务。 */
@Composable
internal fun Modifier.watchGlassSurface(
    pressed: Boolean,
    cornerRadius: Dp,
    primaryLowPower: Boolean = false,
    pressedScale: Float = 1.12f,
    idleAlpha: Float = 0.11f,
): Modifier {
    val reduced = LocalReduceMotion.current
    val scale = animateFloatAsState(if (pressed) pressedScale else 1f,
        tween(if (reduced) 0 else 250, easing = CubicBezierEasing(0.3f, 1.6f, 0.5f, 1f)),
        label = "watch-glass-press")
    val surface = watchHeaderBackdropChanges().graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
    // 应用省电使用原参考的静态细边；关闭动态模糊不会进入此材质分支。
    if (LocalWatchPowerSnapshot.current.powerSaveMode == true) {
        val shape = RoundedCornerShape(cornerRadius)
        return surface.background(Color(if (primaryLowPower) 0xff262626 else 0xff1a1a1a), shape)
            .border(if (primaryLowPower) 2.dp else 1.5.dp,
                Color.White.copy(alpha = if (primaryLowPower) 0.18f else 0.14f), shape)
    }
    val fill = animateFloatAsState(if (pressed) 0.26f else idleAlpha,
        tween(if (reduced) 0 else 150), label = "watch-glass-fill")
    val backdrop = LocalWatchGlassBackdrop.current
    val dim = LocalWatchGlassDim.current
    val motion = LocalWatchGlassMotion.current
    var placement by remember { mutableStateOf<WatchGlassPlacement?>(null) }
    val recordedTransform = remember { WatchGlassTransform() }
    return surface.onGloballyPositioned { coordinates ->
        val next = WatchGlassPlacement(coordinates, coordinates.localToWindow(Offset.Zero),
            coordinates.localToWindow(Offset(1f, 0f)), coordinates.localToWindow(Offset(0f, 1f)))
        if (placement != next) placement = next
    }.drawWithCache {
        val rimWidth = 0.75.dp.toPx()
        if (size.minDimension <= rimWidth * 2f) return@drawWithCache onDrawWithContent { drawContent() }
        val radius = cornerRadius.toPx().coerceAtMost(size.minDimension / 2f)
        val outline = Path().apply {
            addRoundRect(RoundRect(Rect(Offset.Zero, size), CornerRadius(radius)))
        }
        val nativeOutline = outline.asAndroidPath()
        val lightReach = 2.dp.toPx()
        val innerLightMask = Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(Rect(-lightReach, -lightReach, size.width + lightReach, size.height + lightReach))
            addRoundRect(RoundRect(Rect(Offset.Zero, size), CornerRadius(radius)))
        }.asAndroidPath()
        val inset = rimWidth / 2f
        val rim = Path().apply {
            addRoundRect(RoundRect(Rect(inset, inset, size.width - inset, size.height - inset),
                CornerRadius((radius - inset).coerceAtLeast(0f))))
        }
        val gradientReach = (size.width + size.height) / 4f
        val gradientCenter = Offset(size.width / 2f, size.height / 2f)
        val gradientOffset = Offset(gradientReach, gradientReach)
        val rimBrush = Brush.linearGradient(colorStops = arrayOf(
            0f to Color.White.copy(alpha = 0.55f),
            0.32f to Color.White.copy(alpha = 0.06f),
            0.66f to Color.White.copy(alpha = 0.05f),
            1f to Color.White.copy(alpha = 0.34f)), start = gradientCenter - gradientOffset, end = gradientCenter + gradientOffset)
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            // 非零微量填充保留原生阴影指令；外部裁切避免它把透明玻璃中心涂黑。
            color = Color.Black.copy(alpha = 1f / 255f).toArgb()
            setShadowLayer(10.dp.toPx(), 0f, 3.dp.toPx(), Color.Black.copy(alpha = 0.22f).toArgb())
        }
        val innerLight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            // 镂空遮罩把偏移阴影投到内侧，避免高光叠加成整圈亮边。
            color = Color.White.copy(alpha = 1f / 255f).toArgb()
            setShadowLayer(0.5.dp.toPx(), 0f, 0.5.dp.toPx(), Color.White.copy(alpha = 0.28f).toArgb())
        }
        val drawing = backdrop?.drawing
        val colorFilter = drawing?.let { ColorFilter.colorMatrix(watchGlassColorMatrix(it.scene.mask, dim)) }
        val physicalClip = drawing?.scene?.viewport?.roundClip?.let { circle -> Path().apply {
            addOval(Rect(circle.centerX - circle.radius, circle.centerY - circle.radius,
                circle.centerX + circle.radius, circle.centerY + circle.radius))
        } }
        onDrawWithContent {
            val contentScope = this
            clipPath(outline, clipOp = ClipOp.Difference) {
                drawIntoCanvas { it.nativeCanvas.drawPath(nativeOutline, shadow) }
            }
            clipPath(outline) {
                val coordinates = placement?.coordinates
                val surface = drawing?.scene?.coordinates
                var painted = false
                // 直接订阅现有按压/Pager 状态；父层重放不能把背景纹理一起拉伸。
                if (scale.value.isFinite() && motion().isFinite() && drawing != null &&
                    (drawing.scene.image == null || drawing.frame != null) &&
                    drawing.frame?.lease?.bitmap?.isRecycled != true) {
                    if (coordinates?.isAttached == true && surface?.isAttached == true) {
                        recordedTransform.matrix.reset()
                        coordinates.transformFrom(surface, recordedTransform.matrix)
                        recordedTransform.viewport = drawing.scene.viewport
                        recordedTransform.key = drawing.frame?.key
                        recordedTransform.valid = recordedTransform.matrix.values.all { it.isFinite() }
                    }
                    // EdgeBack 的已 pin 原图允许 HWUI 重画已退休树；只复用该帧实际画过的坐标。
                    val canTransform = recordedTransform.valid && recordedTransform.viewport == drawing.scene.viewport &&
                        recordedTransform.key == drawing.frame?.key &&
                        (coordinates?.isAttached == true && surface?.isAttached == true || drawing.retained)
                    if (canTransform) withTransform({ transform(recordedTransform.matrix) }) {
                        fun androidx.compose.ui.graphics.drawscope.DrawScope.paintBackground() {
                            val viewport = drawing.scene.viewport
                            val image = drawing.frame?.image
                            if (image == null) drawRect(Color(drawing.scene.baseColor),
                                size = androidx.compose.ui.geometry.Size(viewport.widthPx.toFloat(), viewport.heightPx.toFloat()),
                                colorFilter = colorFilter)
                            else drawImage(image, dstSize = IntSize(viewport.widthPx, viewport.heightPx),
                                filterQuality = FilterQuality.Low, colorFilter = colorFilter)
                        }
                        if (physicalClip == null) paintBackground() else clipPath(physicalClip) { paintBackground() }
                        painted = true
                    }
                }
                if (painted && drawing != null) backdrop?.didDraw(drawing)
                drawPath(outline, Color.White.copy(alpha = fill.value))
                drawIntoCanvas { it.nativeCanvas.drawPath(innerLightMask, innerLight) }
                drawPath(rim, rimBrush, style = Stroke(rimWidth))
                contentScope.drawContent()
            }
        }
    }
}

private data class WatchGlassPlacement(val coordinates: LayoutCoordinates, val origin: Offset,
    val horizontal: Offset, val vertical: Offset)

private class WatchGlassTransform {
    val matrix = Matrix()
    var viewport: BackgroundViewport? = null
    var key: String? = null
    var valid = false
}

/** 显式玻璃动作保留普通行的尺寸、文字和单一命令门禁。 */
@Composable
internal fun WatchGlassAction(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    WatchGlassActionBody(enabled, onClick) { horizontal ->
        WatchText(label, Modifier.fillMaxWidth().padding(horizontal = horizontal, vertical = watchSpacing(8.dp)),
            primary = true, enabled = enabled)
    }
}

/** 滚动回退仍保留原图标和完整文字，不因换行切换成普通列表材质。 */
@Composable
internal fun WatchGlassGlyphAction(label: String, glyph: WatchGlyph?, enabled: Boolean = true,
    disclosure: Boolean = false, glyphSize: Dp = 20.dp, accent: Boolean = false, onClick: () -> Unit) {
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    val foreground = if (!enabled) colors.disabled else if (accent && maxOf(
        themeContrast(colors.accent.toArgb(), colors.surface.toArgb()),
        themeContrast(colors.accent.toArgb(), colors.background.toArgb())) >= 4.5) colors.accent else colors.text
    val textStyle = TextStyle(color = foreground, fontFamily = fonts.originalFamily,
        fontSynthesis = FontSynthesis.None, fontWeight = if (accent) FontWeight.SemiBold else FontWeight.Medium,
        fontSize = if (accent) 14.sp else 16.sp, lineHeight = if (accent) 16.8.sp else 20.sp,
        letterSpacing = if (accent) 0.1.sp else 0.sp)
    WatchGlassActionBody(enabled, onClick, pressedScale = if (accent) 1.04f else 1.12f) { horizontal ->
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = horizontal, vertical = watchSpacing(8.dp))) {
            val gap = watchSpacing(9.dp)
            val iconSize = watchIconSize(24.dp)
            val drawingSize = watchIconSize(glyphSize)
            val disclosureSize = watchIconSize(12.dp)
            if (maxWidth >= (if (glyph != null) iconSize + gap else 0.dp) + 48.dp +
                (if (disclosure) disclosureSize + gap else 0.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(gap)) {
                    if (glyph != null) Box(Modifier.size(iconSize), contentAlignment = Alignment.Center) {
                        WatchSymbol(glyph, foreground, Modifier.size(drawingSize))
                    }
                    BasicText(label, Modifier.weight(1f), style = textStyle)
                    if (disclosure) WatchSymbol(WatchGlyph.CHEVRON, if (enabled) colors.secondary else colors.disabled,
                        Modifier.size(disclosureSize))
                }
            } else {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
                    if (glyph != null) Box(Modifier.size(iconSize), contentAlignment = Alignment.Center) {
                        WatchSymbol(glyph, foreground, Modifier.size(drawingSize))
                    }
                    BasicText(label, Modifier.fillMaxWidth(), style = textStyle)
                }
            }
        }
    }
}

@Composable
private fun WatchGlassActionBody(enabled: Boolean, onClick: () -> Unit, pressedScale: Float = 1.12f,
    content: @Composable (Dp) -> Unit) {
    val colors = LocalWatchThemeColors.current
    val item = LocalWatchItemInteraction.current
    val feedback = LocalWatchActionFeedback.current
    val drawingOnly = LocalWatchBackSceneDrawing.current
    val interaction = remember { MutableInteractionSource() }
    val pressed = if (drawingOnly) false else interaction.collectIsPressedAsState().value
    val focused = if (drawingOnly) false else interaction.collectIsFocusedAsState().value
    val visibleFocus = focused && LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val radius = watchSpacing(19.dp)
    val shape = RoundedCornerShape(radius)
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = watchRowMinimum())
        .then(if (drawingOnly) Modifier else Modifier.clickable(interactionSource = interaction, indication = null,
            enabled = enabled && item?.enabled != false, role = Role.Button,
            onClick = { if (enabled && item?.allowsInput() != false) { feedback(WatchActionFeedbackKind.CLICK); onClick() } }))) {
        val horizontal = minOf(watchSpacing(12.dp), (maxWidth - minOf(48.dp, maxWidth)) / 2f)
        Box(Modifier.fillMaxWidth().heightIn(min = watchRowMinimum()).watchGlassSurface(pressed, radius, pressedScale = pressedScale)
            .then(if (visibleFocus) Modifier.border(2.dp, colors.focus, shape) else Modifier)) {
            content(horizontal)
        }
    }
}
