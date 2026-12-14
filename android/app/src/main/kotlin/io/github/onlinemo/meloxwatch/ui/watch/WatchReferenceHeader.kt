package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.sp
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeFonts
import io.github.onlinemo.meloxwatch.data.themes.themeContrast
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** 大字和缩窗使用滚动页头，保留完整文字与独立触区。 */
internal fun supportsWatchReferenceHeader(width: Float, height: Float, round: Boolean, fontScale: Float,
    physicalWidth: Float = width, physicalHeight: Float = height): Boolean =
    width.isFinite() && height.isFinite() && fontScale.isFinite() &&
        (!round || kotlin.math.abs(physicalWidth - physicalHeight) <= 0.5f &&
            kotlin.math.abs(width - physicalWidth) <= 0.5f && kotlin.math.abs(height - physicalHeight) <= 0.5f) &&
        width >= (if (round) 192f else 176f) && height >= (if (round) 160f else 144f) && fontScale > 0f && fontScale <= 1f

@Composable
internal fun WatchScrollingHeader(title: String?, leftLabel: String, leftGlyph: WatchGlyph = WatchGlyph.BACK,
    onLeft: () -> Unit, clockDescription: (String) -> String, onScrollToTop: () -> Unit,
    visible: Boolean = true) {
    WatchGlassGlyphAction(leftLabel, leftGlyph, enabled = visible, disclosure = true, glyphSize = 15.6.dp,
        onClick = { if (visible) onLeft() })
    val clock = watchReferenceClock(visible)
    val powerStatus = watchPowerSaveStatusText(LocalWatchPowerSnapshot.current)
    WatchActionRow(stringResource(R.string.watch_power_clock_status, clockDescription(clock), powerStatus),
        onClick = { if (visible) onScrollToTop() })
    if (title != null) WatchSectionTitle(title)
}

@Composable
private fun watchReferenceClock(visible: Boolean = true): String {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val format = remember { DateTimeFormatter.ofPattern("H:mm", Locale.ROOT) }
    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        while (isActive) {
            now = System.currentTimeMillis()
            delay(60_000L - Math.floorMod(now, 60_000L))
        }
    }
    return Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).format(format)
}

/** Screen coordinates follow the final round/square header; drawing stays within full touch targets. */
@Composable
internal fun WatchReferenceHeader(
    title: String?,
    round: Boolean,
    visible: Boolean,
    leftLabel: String,
    leftGlyph: WatchGlyph = WatchGlyph.BACK,
    onLeft: () -> Unit,
    clockDescription: (String) -> String,
    onScrollToTop: () -> Unit,
    rightLabel: String? = null,
    rightGlyph: WatchGlyph = WatchGlyph.VOLUME,
    rightEnabled: Boolean = true,
    rightIconColor: Color? = null,
    onRight: (() -> Unit)? = null,
    centeredClock: Boolean = onRight != null,
) {
    if (!visible && !LocalWatchPlaybackDrawing.current) return
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    val titleColor = if (themeContrast(colors.accent.toArgb(), colors.background.toArgb()) >= 4.5) colors.accent else colors.text
    val clock = watchReferenceClock(visible)
    val powerSnapshot = LocalWatchPowerSnapshot.current
    val clockStatus = stringResource(R.string.watch_power_clock_status, clockDescription(clock), watchPowerSaveStatusText(powerSnapshot))
    val clockInteraction = remember { MutableInteractionSource() }
    val drawingOnly = LocalWatchBackSceneDrawing.current
    val clockFocused = if (drawingOnly) false else clockInteraction.collectIsFocusedAsState().value
    val clockVisibleFocus = clockFocused && LocalInputModeManager.current.inputMode == InputMode.Keyboard
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val screenWidth = maxWidth
        val disc = if (round) 32.dp else 34.dp
        val target = maxOf(48.dp, disc)
        val left = if (round) screenWidth * 0.1355f + 4.dp else 15.5.dp
        val top = if (round) screenWidth * 0.1575f + 2.8.dp else 18.5.dp
        val targetInset = (target - disc) / 2f
        // Shift only the round touch discs: the drawing keeps its measured position while
        // the full target stays clear of both the clock and the first scrolling row.
        val inward = if (round) 3.5.dp else 0.dp
        val upward = if (round) 6.5.dp else 0.dp
        WatchCircleButton(leftLabel, leftGlyph,
            modifier = Modifier.absoluteOffset(left - targetInset + inward, top - targetInset - upward),
            visualSize = disc, visualOffset = DpOffset(-inward, upward), onClick = { if (visible) onLeft() })
        if (rightLabel != null && onRight != null) WatchCircleButton(rightLabel, rightGlyph,
            modifier = Modifier.absoluteOffset(screenWidth - left - disc - targetInset - inward, top - targetInset - upward),
            enabled = rightEnabled, iconColor = rightIconColor, visualSize = disc,
            visualOffset = DpOffset(inward, upward), onClick = { if (visible) onRight() })

        val clockWidth = maxOf(48.dp, minOf(48.dp * maxOf(1f, LocalDensity.current.fontScale), screenWidth * 0.45f))
        val clockLeft = if (round || centeredClock) (screenWidth - clockWidth) / 2f else screenWidth - 16.dp - clockWidth
        val clockTop = if (round) 4.dp else 2.5.dp
        Box(Modifier.absoluteOffset(clockLeft, clockTop).size(clockWidth, 48.dp)
            .clip(CircleShape)
            .then(if (clockVisibleFocus) Modifier.border(1.5.dp, colors.text, CircleShape) else Modifier)
            .semantics { contentDescription = clockStatus }
            .then(if (drawingOnly) Modifier else Modifier.clickable(interactionSource = clockInteraction, indication = null,
                role = Role.Button, onClick = { if (visible) onScrollToTop() })), contentAlignment = Alignment.TopCenter) {
            BasicText(clock, Modifier.absoluteOffset(y = if (round) 10.dp else 14.dp), style = TextStyle(
                color = colors.text, fontFamily = fonts.originalFamily, fontWeight = FontWeight.SemiBold,
                fontSynthesis = FontSynthesis.None, fontSize = if (round) 15.sp else 16.sp, lineHeight = 18.sp))
        }
        if (powerSnapshot.powerSaveMode == true) {
            val yellow = Color(0xffffd60a)
            val dotColor = if (themeContrast(yellow.toArgb(), colors.background.toArgb()) >= 3.0) yellow else colors.text
            // 装饰位于既有时钟旁；时钟和左右按钮的完整触区及窗口几何不变。
            Box(Modifier.absoluteOffset((clockLeft - 8.dp).coerceAtLeast(0.dp), clockTop + if (round) 17.dp else 21.dp)
                .size(6.dp).clip(CircleShape).background(dotColor).clearAndSetSemantics { })
        }
        if (title != null && (round || !centeredClock)) {
            val titleWidth = minOf(if (round) 96.dp else 124.dp, screenWidth)
            BasicText(title,
                Modifier.absoluteOffset(if (round) (screenWidth - titleWidth) / 2f else screenWidth - 16.dp - titleWidth,
                    if (round) 33.dp else 36.5.dp).width(titleWidth).semantics { heading() },
                style = TextStyle(color = titleColor, fontFamily = fonts.originalFamily,
                    fontWeight = FontWeight.SemiBold, fontSynthesis = FontSynthesis.None,
                    fontSize = if (round) 14.sp else 15.sp, lineHeight = if (round) 17.sp else 18.sp,
                    textAlign = if (round) TextAlign.Center else TextAlign.End),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
