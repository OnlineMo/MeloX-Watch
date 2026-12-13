package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeFonts
import io.github.onlinemo.meloxwatch.data.themes.themeContrast

/** A 36dp visual capsule sits inside its own unscaled 48dp operation target. */
@Composable
internal fun WatchActionCapsule(label: String, glyph: WatchGlyph?, onClick: (() -> Unit)?,
    modifier: Modifier = Modifier, enabled: Boolean = true, selected: Boolean = false, actionLabel: String = label) {
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    val item = LocalWatchItemInteraction.current
    val interaction = remember { MutableInteractionSource() }
    val drawingOnly = LocalWatchBackSceneDrawing.current
    val pressed = if (drawingOnly) false else interaction.collectIsPressedAsState().value
    val focused = if (drawingOnly) false else interaction.collectIsFocusedAsState().value
    val visibleFocus = focused && LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val foreground = if (!enabled) colors.disabled else if (maxOf(
        themeContrast(colors.accent.toArgb(), colors.surface.toArgb()),
        themeContrast(colors.accent.toArgb(), colors.background.toArgb())) >= 4.5) colors.accent else colors.text
    val shape = RoundedCornerShape(watchSpacing(18.dp))
    Box(modifier.heightIn(min = 48.dp).then(if (onClick != null) Modifier.semantics { this.selected = selected } else Modifier)
        .then(if (onClick != null && !drawingOnly) Modifier.clickable(interactionSource = interaction, indication = null,
            enabled = enabled && item?.enabled != false, role = Role.Button, onClickLabel = actionLabel,
            onClick = { if (item?.allowsInput() != false) onClick() }) else Modifier),
        contentAlignment = Alignment.Center) {
        Row(Modifier.fillMaxWidth().height(watchSpacing(36.dp))
            .watchGlassSurface(pressed, watchSpacing(18.dp), pressedScale = 1.04f)
            .then(if (visibleFocus) Modifier.border(2.dp, colors.focus, shape) else Modifier),
            horizontalArrangement = Arrangement.spacedBy(watchSpacing(5.dp), Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically) {
            if (glyph != null) WatchSymbol(glyph, foreground, Modifier.size(watchSpacing(if (glyph == WatchGlyph.PLAY) 13.dp else 14.dp)))
            BasicText(label, style = TextStyle(color = foreground,
                fontFamily = fonts.originalFamily, fontWeight = FontWeight.SemiBold, fontSynthesis = FontSynthesis.None,
                fontSize = 14.sp, lineHeight = 16.8.sp, letterSpacing = 0.1.sp), maxLines = 1)
        }
    }
}
