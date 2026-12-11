package io.github.onlinemo.meloxwatch.ui.lyrics

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.layout.layout
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchPowerSnapshot
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import kotlin.math.ceil
import kotlin.math.floor
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsTimedLine
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsWordPosition
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsWordAnimationQuality
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchAppearance
import io.github.onlinemo.meloxwatch.data.themes.themeContrast

/**
 * 只消费调用层已经校验、解码并保有的两个 face；组件不打开文件、不下载字体、不缓存轴组合。
 * 可变字体的真实 wght 设置须在该 face 中配置；FontSynthesis.None 避免伪造未支持的字重。
 */
data class LyricsFonts(
    val originalFamily: FontFamily = FontFamily.Default,
    val translationFamily: FontFamily = FontFamily.Default,
    val originalWeight: FontWeight = FontWeight.SemiBold,
    val translationWeight: FontWeight = FontWeight.Normal,
)

internal data class LyricsWordRange(val start: Int, val endExclusive: Int)

private data class LyricsWordFillSlice(val path: Path, val bounds: Rect, val rightToLeft: Boolean)

/** Prepared only when shaping or the real word changes, rather than on every animation frame. */
private fun lyricsWordFillSlices(layout: TextLayoutResult, range: LyricsWordRange): List<LyricsWordFillSlice> {
    val slices = ArrayList<LyricsWordFillSlice>()
    var start = range.start
    while (start < range.endExclusive) {
        val line = layout.getLineForOffset(start)
        val direction = layout.getBidiRunDirection(start)
        var end = start + 1
        while (end < range.endExclusive && layout.getLineForOffset(end) == line &&
            layout.getBidiRunDirection(end) == direction) end++
        val path = layout.getPathForRange(start, end)
        val bounds = path.getBounds()
        if (bounds.width > 0f && bounds.width.isFinite()) {
            slices += LyricsWordFillSlice(path, bounds, direction == ResolvedTextDirection.Rtl)
        }
        start = end
    }
    return slices
}

/** Dimming retains a readable glyph core; decoration never determines the text contrast. */
private fun lyricsReadableColor(foreground: Color, backdrop: Color, requestedAlpha: Float): Color {
    val requested = requestedAlpha.coerceIn(0f, 1f)
    fun mixed(alpha: Float): Color = foreground.copy(alpha = alpha).compositeOver(backdrop)
    val initial = mixed(requested)
    if (themeContrast(initial.toArgb(), backdrop.toArgb()) >= 4.5) return initial
    var lower = requested
    var upper = 1f
    repeat(12) {
        val middle = (lower + upper) / 2f
        if (themeContrast(mixed(middle).toArgb(), backdrop.toArgb()) >= 4.5) upper = middle else lower = middle
    }
    return mixed(upper)
}

internal fun lyricsWordRange(line: LyricsTimedLine, word: LyricsWordPosition?): LyricsWordRange? {
    if (word == null || word.lineId != line.id || line.wordTimings.getOrNull(word.wordIndex) != word.timing) return null
    val start = word.timing.startChar
    val end = word.timing.endChar
    val text = line.text
    if (start < 0 || end > text.length || start >= end) return null
    if (start > 0 && text[start].isLowSurrogate() && text[start - 1].isHighSurrogate()) return null
    if (end < text.length && text[end].isLowSurrogate() && text[end - 1].isHighSurrogate()) return null
    return LyricsWordRange(start, end)
}

/** Only real timing enables word fill; this component owns no media clock, seek or file access. */
@Composable
internal fun LyricsTextBlock(
    text: String,
    translation: String?,
    active: Boolean,
    wordRange: LyricsWordRange?,
    options: LyricsDisplayOptions,
    fonts: LyricsFonts,
    currentLabel: String,
    actionLabel: String?,
    onPreview: (() -> Unit)?,
    visible: Boolean,
    modifier: Modifier = Modifier,
    transparent: Boolean = false,
    showActionLabel: Boolean = true,
    romanization: String? = null,
    wordProgress: Double? = null,
    wordDurationMs: Long? = null,
    focusGeometry: LyricsFocusGeometry? = null,
    browsing: Boolean = false,
    completedPrefixEnd: Int? = null,
) {
    val colors = LocalWatchThemeColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed = if (visible) {
        val value by interaction.collectIsPressedAsState()
        value
    } else false
    val focused = if (visible) {
        val value by interaction.collectIsFocusedAsState()
        value
    } else false
    val shape = RoundedCornerShape(8.dp)
    val alignment = if (options.alignment == LyricsAlignment.CENTER) TextAlign.Center else TextAlign.Start
    val effects = options.effects
    val dynamicBlur = LocalWatchAppearance.current.dynamicBlurEnabled && LocalWatchPowerSnapshot.current.powerSaveMode != true
    val unfocused = (!active || browsing && effects.uniformBrowseDim) && !pressed && !focused
    val actualProgress = wordProgress?.takeIf { it.isFinite() && it in 0.0..1.0 &&
        wordRange != null && wordDurationMs != null && wordDurationMs > 0L && options.emphasizeWords }
    val prefixEnd = (completedPrefixEnd ?: wordRange?.start)?.takeIf { end ->
        end in 0..text.length && !(end in 1 until text.length && text[end].isLowSurrogate() && text[end - 1].isHighSurrogate())
    }
    val dynamicWords = options.emphasizeWords && effects.wordAnimationQuality != LyricsWordAnimationQuality.STATIC
    val trackedWordPresentation = dynamicWords && (actualProgress != null ||
        wordRange == null && prefixEnd != null && prefixEnd > 0)
    val baseColor = if (!trackedWordPresentation && active && !(transparent && wordRange != null)) colors.text else colors.secondary
    val color = remember(baseColor, colors, effects.nonFocusedDim, unfocused) {
        lyricsReadableColor(baseColor, colors.surface, if (unfocused) 1f - effects.nonFocusedDim * 0.55f else 1f)
    }
    val fillProgress = if (actualProgress != null && visible && active &&
        effects.wordAnimationQuality == LyricsWordAnimationQuality.SMOOTH) {
        key(wordRange) {
            val progress by animateFloatAsState(actualProgress.toFloat(),
                animationSpec = tween(50, easing = LinearEasing), label = "lyrics-real-word-fill")
            progress
        }
    } else actualProgress?.toFloat()
    val continuous = fillProgress != null && effects.wordAnimationQuality != LyricsWordAnimationQuality.STATIC
    val safeAccent = if (themeContrast(colors.accent.toArgb(),
        (if (pressed) colors.pressed else colors.surface).toArgb()) >= 4.5) colors.accent else colors.text
    val original = remember(text, wordRange, pressed, colors, transparent, safeAccent, continuous) {
        buildAnnotatedString {
            append(text)
            if (wordRange != null && !continuous) {
                // 已唱前缀只来自当前真实字时间；照片上的强调文字使用白色，不把图形强调色当文字。
                addStyle(SpanStyle(color = if (transparent || pressed) colors.text else safeAccent,
                    textDecoration = if (transparent) TextDecoration.None else TextDecoration.Underline),
                    if (transparent) 0 else wordRange.start, wordRange.endExclusive)
            }
        }
    }
    var textLayout by remember(text) { mutableStateOf<TextLayoutResult?>(null) }
    val prepareFill = dynamicWords && actualProgress != null
    val fillSlices = remember(textLayout, wordRange, prepareFill) {
        val layout = textLayout
        if (prepareFill && layout != null && wordRange != null) lyricsWordFillSlices(layout, wordRange) else emptyList()
    }
    val prefixPath = remember(textLayout, prefixEnd, trackedWordPresentation) {
        if (trackedWordPresentation && textLayout != null && prefixEnd != null && prefixEnd > 0) {
            textLayout?.getPathForRange(0, prefixEnd)
        } else null
    }
    val haloRadius = if (!pressed && !focused) lyricsReferenceBlur(focusGeometry, effects, active, browsing, dynamicBlur) else 0f
    val density = LocalDensity.current
    val blurRadius = with(density) { haloRadius.dp.toPx() }
    val window = LocalWindowInfo.current.containerSize
    val glyphSize = textLayout?.size
    // Focused controls and large text retain sharp glyphs; only the visible text layers own blur.
    val glyphBlur = remember(blurRadius, density.fontScale, window, glyphSize) {
        if (Build.VERSION.SDK_INT >= 31 && blurRadius > 0f && density.fontScale <= 1f && glyphSize != null &&
            window.width > 0 && window.height > 0 && glyphSize.width <= window.width && glyphSize.height <= window.height) {
            // The shared header uses the same Android radius-to-sigma mapping for CSS blur.
            val radius = maxOf(0.01f, (blurRadius - 0.5f) / 0.57735f)
            BlurEffect(radius, radius, TileMode.Decal)
        } else null
    }
    val glyphModifier = if (glyphBlur == null) Modifier else Modifier.graphicsLayer { renderEffect = glyphBlur }
    val longNote = actualProgress != null && wordDurationMs != null && wordDurationMs >= effects.longToneThresholdMs
    val intent = if (onPreview == null) Modifier else Modifier.clickable(
        interactionSource = interaction,
        indication = null,
        enabled = visible,
        role = Role.Button,
        onClickLabel = actionLabel,
        onClick = onPreview,
    )
    Column(
        modifier.fillMaxWidth().heightIn(min = if (actionLabel != null) 48.dp else 0.dp)
            .clip(shape)
            .background(if (pressed) colors.pressed else if (transparent) Color.Transparent else colors.surface)
            .border(if (focused) 2.dp else 0.dp, if (focused) colors.focus else Color.Transparent, shape)
            .semantics(mergeDescendants = true) {
                if (actionLabel != null && onPreview == null) disabled()
                if (active) {
                    selected = true
                    stateDescription = currentLabel
                }
            }
            .then(intent)
            .padding(horizontal = 2.dp, vertical = if (transparent) (options.blockSpacingDp / 2f).dp else 8.dp),
        verticalArrangement = if (transparent) Arrangement.Center else Arrangement.spacedBy(6.dp),
    ) {
        // Reserve the configured maximum once; active-line changes only affect drawing.
        val blockModifier = if (transparent) Modifier.layout { measurable, constraints ->
            val reserve = effects.currentLineScale
            val childConstraints = constraints.copy(
                minWidth = floor(constraints.minWidth / reserve).toInt(),
                maxWidth = if (constraints.hasBoundedWidth) floor(constraints.maxWidth / reserve).toInt() else constraints.maxWidth,
                minHeight = floor(constraints.minHeight / reserve).toInt(),
                maxHeight = if (constraints.hasBoundedHeight) floor(constraints.maxHeight / reserve).toInt() else constraints.maxHeight,
            )
            val child = measurable.measure(childConstraints)
            val width = constraints.constrainWidth(ceil(child.width * reserve).toInt())
            val height = constraints.constrainHeight(ceil(child.height * reserve).toInt())
            layout(width, height) {
                child.place(if (options.alignment == LyricsAlignment.CENTER) (width - child.width) / 2 else 0, 0)
            }
        }.graphicsLayer {
            val scale = if (active) effects.currentLineScale else 1f
            scaleX = scale
            scaleY = scale
            transformOrigin = TransformOrigin(if (options.alignment == LyricsAlignment.CENTER) 0.5f else 0f, 0f)
        } else Modifier
        Column(Modifier.fillMaxWidth().then(blockModifier),
            verticalArrangement = if (transparent) Arrangement.Top else Arrangement.spacedBy(6.dp)) {
            BasicText(
                original,
                Modifier.fillMaxWidth().then(glyphModifier).drawWithContent {
                    drawContent()
                    val layout = textLayout ?: return@drawWithContent
                    if (!visible || !active || !dynamicWords) return@drawWithContent
                    val highlight = if (transparent || pressed) colors.text else safeAccent
                    prefixPath?.let { path -> clipPath(path) { drawText(layout, color = highlight) } }
                    if (!continuous) return@drawWithContent
                    var remaining = fillSlices.sumOf { it.bounds.width.toDouble() }.toFloat() * (fillProgress ?: 0f)
                    for (slice in fillSlices) {
                        val width = remaining.coerceIn(0f, slice.bounds.width)
                        remaining -= slice.bounds.width
                        if (width <= 0f) continue
                        val left = if (slice.rightToLeft) slice.bounds.right - width else slice.bounds.left
                        val right = if (slice.rightToLeft) slice.bounds.right else slice.bounds.left + width
                        val expansion = if (longNote) effects.longToneExpansion * (fillProgress ?: 0f) else 0f
                        val glow = if (dynamicBlur && longNote && effects.glowEnabled && effects.glowIntensity > 0f) {
                            Shadow(highlight.copy(alpha = 0.6f), Offset.Zero, 6.dp.toPx() * effects.glowIntensity)
                        } else null
                        withTransform({ scale(1f + expansion, 1f + expansion, slice.bounds.center) }) {
                            clipPath(slice.path) {
                                clipRect(left, slice.bounds.top, right, slice.bounds.bottom) {
                                    drawText(layout, color = highlight, shadow = glow)
                                }
                            }
                        }
                    }
                },
                style = TextStyle(
                    color = color,
                    fontFamily = fonts.originalFamily,
                    fontWeight = fonts.originalWeight,
                    fontSynthesis = FontSynthesis.None,
                    fontSize = (options.textSizeSp * if (active && !transparent) effects.currentLineScale else 1f).sp,
                    lineHeight = (options.textSizeSp * if (transparent) 1.2f else effects.currentLineScale * 1.4f).sp,
                    textAlign = alignment,
                ),
                onTextLayout = { if (textLayout != it) textLayout = it },
            )
            if (romanization != null && effects.showRomanization) BasicText(
                romanization,
                Modifier.fillMaxWidth().then(if (transparent) Modifier.padding(top = 1.dp) else Modifier).then(glyphModifier),
                style = TextStyle(
                    color = remember(colors, effects.romanizationOpacity) {
                        lyricsReadableColor(colors.secondary, colors.surface, effects.romanizationOpacity)
                    },
                    fontFamily = fonts.translationFamily,
                    fontWeight = fonts.translationWeight,
                    fontSynthesis = FontSynthesis.None,
                    fontSize = (options.textSizeSp * effects.romanizationScale).sp,
                    lineHeight = (options.textSizeSp * effects.romanizationScale * if (transparent) 1.2f else 1.4f).sp,
                    textAlign = alignment,
                ),
            )
            if (translation != null) BasicText(
                translation,
                Modifier.fillMaxWidth().then(if (transparent) Modifier.padding(top = 3.dp) else Modifier).then(glyphModifier),
                style = TextStyle(
                    color = colors.secondary,
                    fontFamily = fonts.translationFamily,
                    fontWeight = fonts.translationWeight,
                    fontSynthesis = FontSynthesis.None,
                    fontSize = (if (transparent) 13.5f else (options.textSizeSp * 0.8f).coerceAtLeast(14f)).sp,
                    lineHeight = (if (transparent) 13.5f * 1.25f else (options.textSizeSp * 1.12f).coerceAtLeast(20f)).sp,
                    textAlign = alignment,
                ),
            )
            if (actionLabel != null && showActionLabel) Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(Modifier.width(12.dp), contentAlignment = Alignment.Center) {
                    if (active) Canvas(Modifier.size(10.dp)) {
                        val marker = Path().apply {
                            moveTo(0f, 0f)
                            lineTo(size.width, size.height / 2f)
                            lineTo(0f, size.height)
                            close()
                        }
                        drawPath(marker, colors.accent)
                    }
                }
                BasicText(actionLabel, Modifier.weight(1f), style = TextStyle(
                    color = colors.secondary,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    textAlign = alignment,
                ))
            }
        }
    }
}
