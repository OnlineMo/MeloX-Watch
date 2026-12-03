package io.github.onlinemo.meloxwatch.companion.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import io.github.onlinemo.meloxwatch.companion.R

/*
 * Structure adapted from MeloX-Third/MeloX-Android, commit 83632b17e1ee857bc428134528e0fd86c5fd4d01:
 * ui/library/LibraryScreen.kt (MeloXLibrarySegmentedPicker) and ui/MeloXApp.kt (RootTabButton).
 * GNU GPL v3; see LICENSE. Adapted on 2026-11-26 for six existing companion destinations.
 */
@Composable
internal fun MeloXPageTitle(title: String) {
    BasicText(
        title,
        Modifier.fillMaxWidth().semantics { heading() },
        style = CompanionTypography.page.copy(color = CompanionInk.primary, fontFamily = FontFamily.SansSerif),
    )
}

@Composable
internal fun MeloXBack(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var focused by remember { mutableStateOf(false) }
    val reverse = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp)
            .onFocusChanged { focused = it.isFocused }
            .background(if (pressed) CompanionInk.pressed else CompanionInk.background, CompanionShape.control)
            .then(if (focused) Modifier.border(2.dp, CompanionInk.focus, CompanionShape.control) else Modifier)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Canvas(Modifier.size(22.dp).clearAndSetSemantics { }) {
            val near = if (reverse) .72f else .28f
            val far = if (reverse) .28f else .72f
            val path = Path().apply {
                moveTo(size.width * far, size.height * .18f)
                lineTo(size.width * near, size.height * .5f)
                lineTo(size.width * far, size.height * .82f)
            }
            drawPath(path, CompanionInk.focus, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        BasicText(label, style = CompanionTypography.body.copy(color = CompanionInk.primary, fontFamily = FontFamily.SansSerif))
    }
}

@Composable
internal fun MeloXNavigationMenuButton(label: String, currentPage: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier.size(48.dp)
            .semantics { contentDescription = label; stateDescription = currentPage }
            .onFocusChanged { focused = it.isFocused }
            .background(if (pressed) CompanionInk.pressed else CompanionInk.raised, CompanionShape.control)
            .border(if (focused) 2.dp else 1.dp, if (focused) CompanionInk.focus else CompanionInk.border, CompanionShape.control)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(22.dp).clearAndSetSemantics { }) {
            for (height in listOf(.22f, .5f, .78f)) {
                drawLine(CompanionInk.focus, Offset(size.width * .12f, size.height * height), Offset(size.width * .88f, size.height * height), 2.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}

/** 短窗口使用独立有界视口，原六入口不挤占正文或改写其列表索引。 */
@Composable
internal fun MeloXNavigationDialog(selected: CompanionScreen, onSelected: (CompanionScreen) -> Unit, onDismiss: () -> Unit) {
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val maximumHeight = with(LocalDensity.current) { windowHeight.toDp() * .85f }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(max = maximumHeight)
                .background(CompanionInk.surface, CompanionShape.card)
                .verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            MeloXPageTitle(screenName(selected))
            MeloXNavigation(selected, onSelected)
            MeloXAction(stringResource(R.string.cancel), onDismiss)
        }
    }
}

@Composable
internal fun MeloXNavigation(selected: CompanionScreen, onSelected: (CompanionScreen) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // 六入口仅按可用矩形宽度分组；标签可增高并随独立导航区滚动，不横藏或缩小热区。
        val columns = when {
            maxWidth >= 640.dp -> 6
            maxWidth >= 416.dp -> 3
            maxWidth >= 184.dp -> 2
            else -> 1
        }
        Column(
            Modifier.fillMaxWidth().selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (screens in CompanionScreen.entries.chunked(columns)) {
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (screen in screens) {
                        MeloXNavigationTab(
                            screenName(screen),
                            selected = screen == selected,
                            onClick = { onSelected(screen) },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MeloXNavigationTab(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var focused by remember { mutableStateOf(false) }
    val outline = when {
        focused -> CompanionInk.focus
        selected -> CompanionInk.accent
        else -> CompanionInk.border
    }
    Column(
        modifier.heightIn(min = 48.dp)
            .onFocusChanged { focused = it.isFocused }
            .background(if (pressed) CompanionInk.pressed else CompanionInk.raised, CompanionShape.navigation)
            .border(if (focused || selected) 2.dp else 1.dp, outline, CompanionShape.navigation)
            .selectable(selected, interactionSource = interaction, indication = null, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // 固定符号盒保持选中前后几何一致；对勾和Tab语义共同表达选中，不依赖红色。
        Canvas(Modifier.size(16.dp).clearAndSetSemantics { }) {
            if (selected) {
                drawLine(CompanionInk.primary, Offset(size.width * .12f, size.height * .5f), Offset(size.width * .4f, size.height * .8f), 2.dp.toPx(), StrokeCap.Round)
                drawLine(CompanionInk.primary, Offset(size.width * .4f, size.height * .8f), Offset(size.width * .88f, size.height * .18f), 2.dp.toPx(), StrokeCap.Round)
            }
        }
        BasicText(
            label,
            style = CompanionTypography.secondary.copy(
                color = CompanionInk.primary,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                fontFamily = FontFamily.SansSerif,
            ),
        )
    }
}
