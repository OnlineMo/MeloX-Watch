package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeFonts
import io.github.onlinemo.meloxwatch.data.themes.themeContrast

/** The final reference's field keeps native input and font scaling inside the same card. */
@Composable
internal fun WatchReferenceField(label: String, value: String, enabled: Boolean, onChange: (String) -> Unit,
    singleLine: Boolean = true, keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default, maxLines: Int = if (singleLine) 1 else 4) {
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val item = LocalWatchItemInteraction.current
    Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(bottom = watchSpacing(4.dp))
        .clickable(enabled = enabled && item?.enabled != false) {
            if (item?.allowsInput() != false) { focus.requestFocus(); keyboard?.show() }
        }
        .watchHeaderBackdropChanges().background(colors.surface, RoundedCornerShape(watchSpacing(18.dp)))
        .padding(start = watchSpacing(12.dp), top = watchSpacing(8.dp), end = watchSpacing(12.dp), bottom = watchSpacing(10.dp)),
        verticalArrangement = Arrangement.spacedBy(watchSpacing(4.dp))) {
        if (label.isNotEmpty()) BasicText(label, style = TextStyle(color = colors.secondary, fontFamily = fonts.originalFamily,
            fontSynthesis = FontSynthesis.None, fontSize = 11.sp, lineHeight = 14.sp))
        BasicTextField(value, { if (enabled && item?.allowsInput() != false) onChange(it) },
            Modifier.fillMaxWidth().heightIn(min = 20.dp).focusRequester(focus)
                .then(if (label.isNotEmpty()) Modifier.semantics { contentDescription = label } else Modifier),
            enabled = enabled && item?.enabled != false,
            textStyle = TextStyle(color = if (enabled) colors.text else colors.disabled, fontFamily = fonts.originalFamily,
                fontWeight = fonts.originalWeight, fontSynthesis = FontSynthesis.None, fontSize = 14.5.sp, lineHeight = 18.sp),
            cursorBrush = SolidColor(colors.accent), singleLine = singleLine, maxLines = if (singleLine) 1 else maxLines,
            minLines = if (!singleLine && label.isEmpty()) 4 else 1,
            keyboardOptions = keyboardOptions, keyboardActions = keyboardActions)
    }
}

@Composable
internal fun WatchReferenceCapsuleGroup(labels: List<String>, actions: List<@Composable (Modifier) -> Unit>) {
    require(labels.size == actions.size && actions.isNotEmpty())
    val fonts = LocalWatchThemeFonts.current
    val density = LocalDensity.current
    val measure = rememberTextMeasurer()
    val style = TextStyle(fontFamily = fonts.originalFamily, fontWeight = FontWeight.SemiBold,
        fontSynthesis = FontSynthesis.None, fontSize = 14.sp, lineHeight = 16.8.sp, letterSpacing = 0.1.sp)
    val width = labels.maxOf { label -> with(density) { measure.measure(AnnotatedString(label), style, maxLines = 1).size.width.toDp() } }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = watchSpacing(6.dp)
        val required = maxOf(48.dp, width + watchSpacing(21.dp)) * actions.size + gap * (actions.size - 1)
        if (maxWidth >= required) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            for (action in actions) action(Modifier.weight(1f))
        } else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
            for (action in actions) action(Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun WatchReferenceNote(title: String, content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    val surface = remember(colors) {
        val desired = Color.White.copy(alpha = 0.09f).compositeOver(colors.background)
        listOf(desired, colors.surface).first { color -> themeContrast(colors.text.toArgb(), color.toArgb()) >= 4.5 &&
            themeContrast(colors.secondary.toArgb(), color.toArgb()) >= 4.5 }
    }
    Column(Modifier.fillMaxWidth().padding(bottom = watchSpacing(4.dp))
        .watchHeaderBackdropChanges().background(surface, RoundedCornerShape(watchSpacing(18.dp)))
        .padding(horizontal = watchSpacing(12.dp), vertical = watchSpacing(10.dp))) {
        BasicText(title, Modifier.padding(bottom = watchSpacing(2.dp)), style = TextStyle(color = colors.text,
            fontFamily = fonts.originalFamily, fontSynthesis = FontSynthesis.None, fontWeight = FontWeight.Bold,
            fontSize = 13.sp, lineHeight = 17.sp))
        content()
    }
}

@Composable
internal fun WatchReferenceFoot(text: String) {
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    BasicText(text, Modifier.fillMaxWidth().padding(horizontal = watchSpacing(8.dp), vertical = watchSpacing(3.dp)),
        style = TextStyle(color = colors.secondary, fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight,
            fontSynthesis = FontSynthesis.None, fontSize = 12.sp, lineHeight = 17.sp))
}

@Composable
internal fun WatchReferenceNoteText(text: String) {
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    BasicText(text, style = TextStyle(color = colors.secondary, fontFamily = fonts.originalFamily,
        fontWeight = fonts.originalWeight, fontSynthesis = FontSynthesis.None, fontSize = 12.sp, lineHeight = 17.sp))
}

@Composable
internal fun WatchReferenceValueRow(title: String, value: String) {
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).watchHeaderBackdropChanges()
        .background(colors.surface, RoundedCornerShape(watchSpacing(19.dp)))
        .padding(horizontal = watchSpacing(12.dp), vertical = watchSpacing(8.dp))) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(watchSpacing(8.dp)),
            verticalAlignment = Alignment.CenterVertically) {
            BasicText(title, Modifier.weight(1f), style = TextStyle(color = colors.text, fontFamily = fonts.originalFamily,
                fontWeight = fonts.originalWeight, fontSynthesis = FontSynthesis.None, fontSize = 16.sp, lineHeight = 20.sp))
            BasicText(value, Modifier.weight(1f), style = TextStyle(color = colors.secondary, fontFamily = fonts.originalFamily,
                fontWeight = fonts.originalWeight, fontSynthesis = FontSynthesis.None, fontSize = 14.sp, lineHeight = 17.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.End))
        }
    }
}

@Composable
internal fun WatchReferenceMembershipRow(title: String, detail: String, checked: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    WatchContentRow(enabled = enabled, onClick = onClick) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(watchSpacing(8.dp)),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                BasicText(title, style = TextStyle(color = colors.text, fontFamily = fonts.originalFamily,
                    fontWeight = fonts.originalWeight, fontSynthesis = FontSynthesis.None, fontSize = 16.sp, lineHeight = 20.sp))
                BasicText(detail, style = TextStyle(color = colors.secondary, fontFamily = fonts.originalFamily,
                    fontWeight = fonts.originalWeight, fontSynthesis = FontSynthesis.None, fontSize = 12.sp, lineHeight = 16.sp))
            }
            WatchSymbol(if (checked) WatchGlyph.CHECK else WatchGlyph.PLUS, colors.accent, Modifier.size(watchSpacing(15.dp)))
        }
    }
}
