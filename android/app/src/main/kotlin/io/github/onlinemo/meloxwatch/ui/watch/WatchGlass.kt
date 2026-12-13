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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.LocalReduceMotion
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors

/** 透明材质透出既有背景和页头缓存；控件不再启动采样、解码或独立模糊任务。 */
@Composable
internal fun Modifier.watchGlassSurface(
    pressed: Boolean,
    cornerRadius: Dp,
    primaryLowPower: Boolean = false,
    pressedScale: Float = 1.12f,
    idleAlpha: Float = 0.11f,
): Modifier {
    // 应用省电使用原参考的静态细边；关闭动态模糊不会进入此材质分支。
    if (LocalWatchPowerSnapshot.current.powerSaveMode == true) {
        val shape = RoundedCornerShape(cornerRadius)
        return watchHeaderBackdropChanges().background(Color(if (primaryLowPower) 0xff262626 else 0xff1a1a1a), shape)
            .border(if (primaryLowPower) 2.dp else 1.5.dp,
                Color.White.copy(alpha = if (primaryLowPower) 0.18f else 0.14f), shape)
    }
    val reduced = LocalReduceMotion.current
    val scale = animateFloatAsState(if (pressed) pressedScale else 1f,
        tween(if (reduced) 0 else 250, easing = CubicBezierEasing(0.3f, 1.6f, 0.5f, 1f)),
        label = "watch-glass-press")
    val fill = animateFloatAsState(if (pressed) 0.26f else idleAlpha,
        tween(if (reduced) 0 else 150), label = "watch-glass-fill")
    return watchHeaderBackdropChanges().graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }.drawWithCache {
        val rimWidth = 0.75.dp.toPx()
        if (size.minDimension <= rimWidth * 2f) return@drawWithCache onDrawWithContent { drawContent() }
        val radius = cornerRadius.toPx().coerceAtMost(size.minDimension / 2f)
        val outline = Path().apply {
            addRoundRect(RoundRect(Rect(Offset.Zero, size), CornerRadius(radius)))
        }
        val nativeOutline = outline.asAndroidPath()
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
            color = Color.White.copy(alpha = 0.28f).toArgb()
            style = Paint.Style.STROKE
            strokeWidth = 0.5.dp.toPx()
            setShadowLayer(0.5.dp.toPx(), 0f, 0.5.dp.toPx(), color)
        }
        onDrawWithContent {
            val contentScope = this
            clipPath(outline, clipOp = ClipOp.Difference) {
                drawIntoCanvas { it.nativeCanvas.drawPath(nativeOutline, shadow) }
            }
            clipPath(outline) {
                drawPath(outline, Color.White.copy(alpha = fill.value))
                drawIntoCanvas { it.nativeCanvas.drawPath(nativeOutline, innerLight) }
                drawPath(rim, rimBrush, style = Stroke(rimWidth))
                contentScope.drawContent()
            }
        }
    }
}

/** 显式玻璃动作保留普通行的尺寸、文字和单一命令门禁。 */
@Composable
internal fun WatchGlassAction(label: String, enabled: Boolean = true, onClick: () -> Unit) {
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
        Box(Modifier.fillMaxWidth().heightIn(min = watchRowMinimum()).watchGlassSurface(pressed, radius)
            .then(if (visibleFocus) Modifier.border(2.dp, colors.focus, shape) else Modifier)) {
            WatchText(label, Modifier.fillMaxWidth().padding(horizontal = horizontal, vertical = watchSpacing(8.dp)),
                primary = true, enabled = enabled)
        }
    }
}
