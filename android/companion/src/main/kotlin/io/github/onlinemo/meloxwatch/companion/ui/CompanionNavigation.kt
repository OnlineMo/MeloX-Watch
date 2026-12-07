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
import androidx.compose.ui.graphics.drawscope.scale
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
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import io.github.onlinemo.meloxwatch.companion.R

/*
 * Structure adapted from MeloX-Third/MeloX-Android, commit 83632b17e1ee857bc428134528e0fd86c5fd4d01:
 * ui/library/LibraryScreen.kt (MeloXLibrarySegmentedPicker) and ui/MeloXApp.kt (RootTabButton).
 * GNU GPL v3; see LICENSE. Adapted on 2026-11-26 for six existing companion destinations.
 */
internal enum class CompanionTab {
    CONNECTION, LIBRARY, TRANSFER, THEME,
}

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
internal fun MeloXNavigationMenuButton(label: String, currentPage: String, onClick: () -> Unit, enabled: Boolean = true) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier.size(48.dp)
            .semantics { contentDescription = label; stateDescription = currentPage }
            .onFocusChanged { focused = it.isFocused }
            .background(if (pressed && enabled) CompanionInk.pressed else CompanionInk.raised, CompanionShape.control)
            .border(if (focused) 2.dp else 1.dp, if (focused) CompanionInk.focus else CompanionInk.border, CompanionShape.control)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(22.dp).clearAndSetSemantics { }) {
            for (height in listOf(.22f, .5f, .78f)) {
                drawLine(if (enabled) CompanionInk.accent else CompanionInk.secondary, Offset(size.width * .12f, size.height * height), Offset(size.width * .88f, size.height * height), 2.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}

/** 短窗口使用独立有界视口，原六入口不挤占正文或改写其列表索引。 */
@Composable
internal fun MeloXNavigationDialog(
    selected: CompanionScreen,
    onSelected: (CompanionScreen) -> Unit,
    onDismiss: () -> Unit,
    enabled: Boolean = true,
    onTransfer: (() -> Unit)? = null,
) {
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
            MeloXNavigation(selected, onSelected, enabled)
            if (onTransfer != null) MeloXAction(stringResource(R.string.companion_transfer), onTransfer, enabled = enabled)
            MeloXAction(stringResource(R.string.cancel), onDismiss)
        }
    }
}

@Composable
internal fun MeloXNavigation(selected: CompanionScreen, onSelected: (CompanionScreen) -> Unit, enabled: Boolean = true) {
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
                            enabled = enabled,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MeloXNavigationTab(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier, enabled: Boolean) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var focused by remember { mutableStateOf(false) }
    val outline = when {
        focused -> CompanionInk.focus
        selected && enabled -> CompanionInk.accent
        else -> CompanionInk.border
    }
    Column(
        modifier.heightIn(min = 48.dp)
            .onFocusChanged { focused = it.isFocused }
            .background(if (pressed && enabled) CompanionInk.pressed else CompanionInk.raised, CompanionShape.navigation)
            .border(if (focused || selected) 2.dp else 1.dp, outline, CompanionShape.navigation)
            .selectable(selected, interactionSource = interaction, indication = null, enabled = enabled, role = Role.Tab, onClick = onClick)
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
                color = if (enabled) CompanionInk.primary else CompanionInk.secondary,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                fontFamily = FontFamily.SansSerif,
            ),
        )
    }
}

@Composable
internal fun MeloXCompanionTabBar(
    selected: CompanionTab,
    onSelected: (CompanionTab) -> Unit,
    enabled: Boolean,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // 胶囊内保留每个入口至少48dp；窄窗口分行，大字体自然增高。
        val columns = companionTabColumns(maxWidth)
        Column(
            Modifier.fillMaxWidth().heightIn(min = 62.dp)
                .background(CompanionInk.raised, CompanionShape.capsule)
                .selectableGroup().padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (tabs in CompanionTab.entries.chunked(columns)) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    for (tab in tabs) {
                        MeloXCompanionTab(
                            tab = tab,
                            selected = selected == tab,
                            enabled = enabled,
                            onClick = { if (selected != tab) onSelected(tab) },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                }
            }
        }
    }
}

private fun companionTabColumns(width: Dp): Int = when {
    width >= 204.dp -> 4
    width >= 108.dp -> 2
    else -> 1
}

/** The back label may wrap when a short window also uses enlarged text. */
@Composable
internal fun companionHeaderHeight(width: Dp): Dp {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val textWidth = with(density) {
        (width.roundToPx() - 2 * 16.dp.roundToPx() - 48.dp.roundToPx() - 8.dp.roundToPx() -
            2 * 10.dp.roundToPx() - 22.dp.roundToPx() - 8.dp.roundToPx()).coerceAtLeast(1)
    }
    val textHeight = textMeasurer.measure(
        text = stringResource(R.string.back),
        style = CompanionTypography.body.copy(fontFamily = FontFamily.SansSerif),
        constraints = Constraints(maxWidth = textWidth),
    ).size.height
    return with(density) { maxOf(48.dp, 20.dp + maxOf(22.dp, textHeight.toDp())) + 8.dp }
}

/** Measure the same labels and row geometry before reserving bottom-bar space. */
@Composable
internal fun companionTabBarHeight(width: Dp): Dp {
    val columns = companionTabColumns(width)
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val textWidth = with(density) {
        ((width.roundToPx() - 2 * 6.dp.roundToPx()) / columns - 2 * 4.dp.roundToPx()).coerceAtLeast(1)
    }
    val labels = CompanionTab.entries.map { companionTabLabel(it) }
    val rowHeights = labels.chunked(columns).map { row ->
        val textHeight = row.maxOf { label ->
            textMeasurer.measure(
                text = label,
                style = CompanionTypography.tab.copy(fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.SansSerif),
                constraints = Constraints(maxWidth = textWidth),
            ).size.height
        }
        with(density) { maxOf(50.dp, 33.dp + textHeight.toDp()) }
    }
    return maxOf(62.dp, 12.dp + rowHeights.reduce { total, row -> total + row } + 4.dp * (rowHeights.size - 1))
}

@Composable
private fun companionTabLabel(tab: CompanionTab): String = stringResource(when (tab) {
    CompanionTab.CONNECTION -> R.string.connection
    CompanionTab.LIBRARY -> R.string.library
    CompanionTab.TRANSFER -> R.string.companion_transfer
    CompanionTab.THEME -> R.string.theme
})

@Composable
private fun MeloXCompanionTab(
    tab: CompanionTab,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var focused by remember { mutableStateOf(false) }
    val label = companionTabLabel(tab)
    Column(
        modifier.heightIn(min = 50.dp)
            .onFocusChanged { focused = it.isFocused }
            .background(
                when {
                    pressed && enabled -> CompanionInk.pressed
                    selected -> CompanionInk.surface
                    else -> CompanionInk.raised
                },
                CompanionShape.capsule,
            )
            .then(if (focused) Modifier.border(2.dp, CompanionInk.focus, CompanionShape.capsule) else Modifier)
            .selectable(selected, interactionSource = interaction, indication = null, enabled = enabled, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        MeloXCompanionTabGlyph(tab, selected && enabled)
        BasicText(
            label,
            style = CompanionTypography.tab.copy(
                color = if (selected && enabled) CompanionInk.primary else CompanionInk.secondary,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                fontFamily = FontFamily.SansSerif,
                textAlign = TextAlign.Center,
            ),
        )
    }
}

@Composable
private fun MeloXCompanionTabGlyph(tab: CompanionTab, emphasized: Boolean) {
    val paths = remember(tab) { companionTabPaths(tab) }
    Canvas(Modifier.size(21.dp).clearAndSetSemantics { }) {
        scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) {
            val stroke = Stroke(1.7f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            for (path in paths) drawPath(path, if (emphasized) CompanionInk.accent else CompanionInk.secondary, style = stroke)
        }
    }
}

/** 与网页版四入口共用24单位轮廓；缓存路径并使用连续圆角笔画。 */
private fun companionTabPaths(tab: CompanionTab): List<Path> = when (tab) {
    CompanionTab.CONNECTION -> listOf(
        Path().apply {
            moveTo(8f, 6f); lineTo(16f, 6f)
            cubicTo(17.657f, 6f, 19f, 7.343f, 19f, 9f); lineTo(19f, 15f)
            cubicTo(19f, 16.657f, 17.657f, 18f, 16f, 18f); lineTo(8f, 18f)
            cubicTo(6.343f, 18f, 5f, 16.657f, 5f, 15f); lineTo(5f, 9f)
            cubicTo(5f, 7.343f, 6.343f, 6f, 8f, 6f); close()
        },
        Path().apply {
            moveTo(9f, 6f); lineTo(9f, 2f); lineTo(15f, 2f); lineTo(15f, 6f)
            moveTo(9f, 18f); lineTo(9f, 22f); lineTo(15f, 22f); lineTo(15f, 18f)
        },
        Path().apply { moveTo(12f, 9f); lineTo(12f, 12f); lineTo(14f, 13f) },
    )
    CompanionTab.LIBRARY -> listOf(Path().apply {
        moveTo(4f, 4f); lineTo(8f, 4f); lineTo(8f, 20f); lineTo(4f, 20f); close()
        moveTo(10f, 4f); lineTo(14f, 4f); lineTo(14f, 20f); lineTo(10f, 20f); close()
        moveTo(16f, 5f); lineTo(20f, 4f); lineTo(23f, 19f); lineTo(19f, 20f); close()
    })
    CompanionTab.TRANSFER -> listOf(
        Path().apply {
            moveTo(12f, 16f); lineTo(12f, 3f)
            moveTo(7f, 8f); lineTo(12f, 3f); lineTo(17f, 8f)
        },
        Path().apply {
            moveTo(4f, 15f); lineTo(4f, 20f); quadraticTo(4f, 21f, 5f, 21f)
            lineTo(19f, 21f); quadraticTo(20f, 21f, 20f, 20f); lineTo(20f, 15f)
        },
    )
    CompanionTab.THEME -> listOf(
        Path().apply {
            moveTo(20f, 12f)
            cubicTo(20f, 7.58f, 16.42f, 4f, 12f, 4f)
            cubicTo(7.58f, 4f, 4f, 7.58f, 4f, 12f)
            cubicTo(4f, 16.42f, 7.58f, 20f, 12f, 20f)
            lineTo(14f, 20f)
            cubicTo(15.79f, 20f, 16.66f, 17.85f, 15f, 17f)
            cubicTo(13.34f, 16.15f, 14.21f, 14f, 16f, 14f)
            lineTo(18f, 14f); quadraticTo(20f, 14f, 20f, 12f); close()
        },
        Path().apply {
            moveTo(7f, 9f); lineTo(7.01f, 9f)
            moveTo(10f, 6f); lineTo(10.01f, 6f)
            moveTo(15f, 7f); lineTo(15.01f, 7f)
        },
    )
}
