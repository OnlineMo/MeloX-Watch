package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors

/** 固定页头组合实际背景strip；软件未就绪和省电时保留静态渐隐。 */
@Composable
internal fun WatchPageTopFade(topInset: Dp, backdrop: WatchHeaderBackdrop? = null, tintOpacity: Float? = null) {
    if (!topInset.value.isFinite() || topInset < 0.dp) return
    val background = LocalWatchThemeColors.current.background
    val host = LocalWatchHeaderBackdropHost.current
    val opacity = if (LocalWatchPowerSnapshot.current.powerSaveMode == true) 0.94f else tintOpacity ?: 0.78f
    val brush = remember(background, opacity) {
        // 参考的背景渐变与60%起渐隐的mask相乘；主题背景沿原颜色所有者处理。
        Brush.verticalGradient(colorStops = arrayOf(0f, 0.25f, 0.5f, 0.6f, 0.75f, 0.875f, 1f).map { fraction ->
            val mask = if (fraction <= 0.6f) 1f else (1f - fraction) / 0.4f
            fraction to background.copy(alpha = background.alpha * opacity * (1f - fraction) * mask)
        }.toTypedArray())
    }
    Canvas(Modifier.fillMaxWidth().height(topInset + watchSpacing(8.dp)).clearAndSetSemantics { }
        .then(if (backdrop == null) Modifier else Modifier.headerBackdropOverlay(backdrop))) {
        drawRect(brush)
        host?.didDrawStatic()
    }
}
