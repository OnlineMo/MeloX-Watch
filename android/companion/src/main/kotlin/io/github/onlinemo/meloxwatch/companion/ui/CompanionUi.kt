package io.github.onlinemo.meloxwatch.companion.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.onlinemo.meloxwatch.companion.R
import io.github.onlinemo.meloxwatch.companion.data.CompanionConnectionPhase
import io.github.onlinemo.meloxwatch.companion.data.CompanionEditPhase
import io.github.onlinemo.meloxwatch.companion.data.CompanionIconRole
import io.github.onlinemo.meloxwatch.companion.ui.about.CompanionLicensesState
import io.github.onlinemo.meloxwatch.companion.ui.about.CompanionLicensesViewModel
import io.github.onlinemo.meloxwatch.companion.ui.about.companionLicenseItems
import io.github.onlinemo.meloxwatch.data.transfer.TransferIssue
import io.github.onlinemo.meloxwatch.data.transfer.TransferReceipt
import io.github.onlinemo.meloxwatch.data.transfer.TransferReceiptKind

@Composable
internal fun CompanionUi(
    state: CompanionUiState, model: CompanionViewModel,
    licenseState: CompanionLicensesState, licenses: CompanionLicensesViewModel,
    onExit: () -> Unit, selectAudio: () -> Unit,
    selectIcon: (CompanionIconRole, String, String, CompanionThemeEditor, CompanionThemeUiLease) -> Unit,
    onBluetoothLyrics: () -> Unit = {},
) {
    val themeUi = rememberCompanionThemeUiLease(state, model)
    val formUi = rememberCompanionFormUiLease(state, model)
    // Connection and transfer share the existing pairing/picker scope; only their visible content differs.
    var transferPane by rememberSaveable { mutableStateOf(false) }
    val tab = companionDisplayTab(state.screen, transferPane)
    val navigationEnabled = companionNavigationAvailable(state)
    DisposableEffect(state.screen, licenses) {
        if (state.screen == CompanionScreen.LICENSES) licenses.show() else licenses.hide()
        onDispose { licenses.hide() }
    }
    val back: () -> Unit = {
        if (state.screen != CompanionScreen.LICENSES || !licenses.backToList()) {
            if (state.screen == CompanionScreen.LICENSES) licenses.hide()
            if (state.screen == CompanionScreen.CONNECTION) onExit() else model.back()
        }
    }
    BackHandler(enabled = state.screen != CompanionScreen.CONNECTION, onBack = back)
    // 六入口同时保留独立布局索引/偏移；不恢复被业务围栏清理的库窗口或选择。
    val connectionScroll = rememberLazyListState()
    val transferScroll = rememberLazyListState()
    val libraryScroll = rememberLazyListState()
    val playlistScroll = rememberLazyListState()
    val displayScroll = rememberLazyListState()
    val themeScroll = rememberLazyListState()
    val licensesScroll = rememberLazyListState()
    val licenseDetailScroll = rememberLazyListState()
    // 打包许可的布局 key 保存新选择边界，配置重建不覆盖已恢复的正文位置。
    var lastLicenseLayoutId by rememberSaveable { mutableStateOf<String?>(null) }
    val scroll = when (state.screen) {
        CompanionScreen.CONNECTION -> if (transferPane) transferScroll else connectionScroll
        CompanionScreen.LIBRARY -> libraryScroll
        CompanionScreen.PLAYLIST -> playlistScroll
        CompanionScreen.DISPLAY -> displayScroll
        CompanionScreen.THEME -> themeScroll
        CompanionScreen.LICENSES -> if (licenseState.selected == null) licensesScroll else licenseDetailScroll
    }
    // 返回目录不重置目录位置；新的许可选择从完整正文起点开始。
    val selectedLicenseId = licenseState.selected?.id
    LaunchedEffect(state.screen, selectedLicenseId) {
        if (state.screen == CompanionScreen.LICENSES && selectedLicenseId != null && selectedLicenseId != lastLicenseLayoutId) {
            licenseDetailScroll.scrollToItem(0)
        }
        lastLicenseLayoutId = if (state.screen == CompanionScreen.LICENSES) selectedLicenseId else null
    }
    var navigationOpen by remember { mutableStateOf(false) }
    val selectPage: (CompanionScreen) -> Unit = { screen ->
        val current = model.state.value
        val samePage = current.screen == screen && (screen != CompanionScreen.CONNECTION || !transferPane)
        if (!samePage && companionNavigationAvailable(current)) {
            if (current.screen == CompanionScreen.LICENSES) licenses.hide()
            if (screen == CompanionScreen.CONNECTION || screen == CompanionScreen.LICENSES) transferPane = false
            if (current.screen != screen) model.navigate(screen)
        }
    }
    val selectTab: (CompanionTab) -> Unit = { selected ->
        val current = model.state.value
        if (selected != companionDisplayTab(current.screen, transferPane) && companionNavigationAvailable(current)) {
            if (current.screen == CompanionScreen.LICENSES) licenses.hide()
            transferPane = selected == CompanionTab.TRANSFER
            val screen = when (selected) {
                CompanionTab.CONNECTION, CompanionTab.TRANSFER -> CompanionScreen.CONNECTION
                CompanionTab.LIBRARY -> CompanionScreen.LIBRARY
                CompanionTab.THEME -> CompanionScreen.THEME
            }
            if (current.screen != screen) model.navigate(screen)
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(CompanionInk.background)
        .windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
        val tabBarWidth = (minOf(maxWidth, 430.dp) - 28.dp).coerceAtLeast(0.dp)
        val tabBarHeight = companionTabBarHeight(tabBarWidth) + 16.dp
        val headerHeight = companionHeaderHeight(minOf(maxWidth, 430.dp))
        // Keep a scrollable body viewport; the menu retains every destination in short windows.
        val showTabBar = maxHeight >= headerHeight + 96.dp + tabBarHeight
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                Modifier.widthIn(max = 430.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                MeloXBack(stringResource(R.string.back), back, modifier = Modifier.weight(1f))
                MeloXNavigationMenuButton(stringResource(R.string.page_navigation), screenName(state.screen),
                    { navigationOpen = true }, enabled = navigationEnabled)
            }
            Column(Modifier.widthIn(max = 430.dp).fillMaxWidth().weight(1f)) {
                LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp), state = scroll) {
                    item(key = "page-title") {
                        MeloXPageTitle(if (state.screen == CompanionScreen.CONNECTION && transferPane)
                            stringResource(R.string.companion_transfer) else screenName(state.screen))
                    }
                    if (state.screen != CompanionScreen.LICENSES) {
                        item(key = "session-status") {
                            MeloXCard {
                                val target = state.connection.target ?: state.local?.target
                                MeloXText(connectionPhaseName(state.connection.phase))
                                if (target != null) MeloXText(stringResource(R.string.target_label, target.label), secondary = true)
                                if (state.busy || state.stopping || state.recovering) {
                                    MeloXText(stringResource(if (state.stopping || state.recovering) R.string.retiring else R.string.working), secondary = true)
                                    if (state.busy && !state.stopping) MeloXAction(stringResource(R.string.cancel_work), { model.stop() })
                                }
                                if (state.local == null) {
                                    MeloXText(stringResource(R.string.loading_local), secondary = true)
                                    MeloXAction(stringResource(R.string.reload_local), model::reloadLocal, enabled = !state.busy && !state.stopping && !state.recovering && state.documentIssue != TransferIssue.RECOVERY_REQUIRED)
                                }
                            }
                        }
                        val issue = state.issue ?: state.documentIssue ?: state.connection.issue
                        if (issue != null || state.pickerUnavailable) item(key = "fixed-error") {
                            MeloXCard {
                                MeloXText(if (state.pickerUnavailable) stringResource(R.string.error_picker) else transferIssueText(checkNotNull(issue)))
                                if (issue == TransferIssue.RECOVERY_REQUIRED || state.documentIssue == TransferIssue.RECOVERY_REQUIRED || state.connection.phase == CompanionConnectionPhase.RECOVERY_REQUIRED) {
                                    MeloXAction(stringResource(R.string.retry_retirement), model::retryRecovery, enabled = !state.stopping && !state.recovering)
                                }
                                if (issue != TransferIssue.RECOVERY_REQUIRED) MeloXAction(stringResource(R.string.dismiss), model::dismissIssue)
                            }
                        }
                    }
                    when (state.screen) {
                        CompanionScreen.CONNECTION -> {
                            if (transferPane) uploadItems(state, model, selectAudio)
                            else {
                                item(key = "bluetooth-lyrics-receiver") {
                                    MeloXAction(stringResource(R.string.bluetooth_lyrics_receiver_title), onBluetoothLyrics)
                                }
                                connectionItems(state, model)
                            }
                        }
                        CompanionScreen.LIBRARY -> { companionFormItems(state, model, formUi); libraryItems(state, model, formUi) }
                        CompanionScreen.PLAYLIST -> { companionFormItems(state, model, formUi); playlistItems(state, model, formUi) }
                        CompanionScreen.DISPLAY -> { companionFormItems(state, model, formUi); displayItems(state, model, formUi) }
                        CompanionScreen.THEME -> themeItems(state, model, checkNotNull(themeUi), selectIcon)
                        CompanionScreen.LICENSES -> companionLicenseItems(licenseState, licenses)
                    }
                }
            }
            if (showTabBar) {
                Column(Modifier.widthIn(max = 430.dp).fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                    MeloXCompanionTabBar(tab, onSelected = selectTab, enabled = navigationEnabled)
                }
            }
        }
    }
    if (navigationOpen) {
        MeloXNavigationDialog(state.screen, onSelected = { screen ->
            navigationOpen = false
            selectPage(screen)
        }, onDismiss = { navigationOpen = false }, enabled = navigationEnabled,
            onTransfer = { navigationOpen = false; selectTab(CompanionTab.TRANSFER) })
    }
}

/** A retained selection or picker cannot be cleared by the existing navigation transition. */
private fun companionNavigationAvailable(state: CompanionUiState): Boolean =
    !state.busy && !state.stopping && !state.recovering && !state.pickerPending &&
        state.trackSelection == CompanionTrackSelection.NONE &&
        state.documentIssue != TransferIssue.RECOVERY_REQUIRED &&
        state.connection.phase != CompanionConnectionPhase.RECOVERY_REQUIRED

private fun companionDisplayTab(screen: CompanionScreen, transferPane: Boolean): CompanionTab = when (screen) {
    CompanionScreen.CONNECTION -> if (transferPane) CompanionTab.TRANSFER else CompanionTab.CONNECTION
    CompanionScreen.LIBRARY, CompanionScreen.PLAYLIST, CompanionScreen.DISPLAY -> CompanionTab.LIBRARY
    CompanionScreen.THEME -> CompanionTab.THEME
    CompanionScreen.LICENSES -> CompanionTab.CONNECTION
}

/** 列表项回收保留输入；页面销毁使其回调失效并停止活动任务。 */
@Composable
internal fun rememberCompanionThemeUiLease(state: CompanionUiState, model: CompanionViewModel): CompanionThemeUiLease? {
    val ui = remember(model, state.screen, state.themeUiGeneration) {
        if (state.screen == CompanionScreen.THEME) CompanionThemeUiLease(state.themeUiGeneration) else null
    }
    DisposableEffect(model, ui) {
        ui?.let(model::activateThemeUi)
        onDispose { ui?.let(model::disposeThemeUi) }
    }
    return ui
}

@Composable
internal fun screenName(screen: CompanionScreen): String = stringResource(when (screen) {
    CompanionScreen.CONNECTION -> R.string.connection
    CompanionScreen.LIBRARY -> R.string.library
    CompanionScreen.PLAYLIST -> R.string.playlists
    CompanionScreen.DISPLAY -> R.string.display_info
    CompanionScreen.THEME -> R.string.theme
    CompanionScreen.LICENSES -> R.string.licenses
})

@Composable
internal fun connectionPhaseName(phase: CompanionConnectionPhase): String = stringResource(when (phase) {
    CompanionConnectionPhase.OFF -> R.string.connection_off
    CompanionConnectionPhase.CONNECTING, CompanionConnectionPhase.PAIRING -> R.string.connection_pairing
    CompanionConnectionPhase.WAITING_FOR_WATCH -> R.string.connection_waiting
    CompanionConnectionPhase.AUTHENTICATING -> R.string.connection_authenticating
    CompanionConnectionPhase.READY -> R.string.connection_ready
    CompanionConnectionPhase.STOPPING -> R.string.retiring
    CompanionConnectionPhase.RECOVERY_REQUIRED -> R.string.error_recovery
})

@Composable
internal fun editPhaseName(phase: CompanionEditPhase): String = stringResource(when (phase) {
    CompanionEditPhase.DRAFT -> R.string.draft_saved
    CompanionEditPhase.PREVIEWED -> R.string.preview_ready
    CompanionEditPhase.SUBMITTING -> R.string.working
    CompanionEditPhase.UNCERTAIN -> R.string.result_uncertain
    CompanionEditPhase.COMPLETED -> R.string.result_committed
    CompanionEditPhase.CONFLICT -> R.string.conflict_keep_draft
})

@Composable
internal fun ReceiptView(receipt: TransferReceipt) {
    MeloXText(stringResource(when (receipt.result) {
        TransferReceiptKind.AUDIO_COMMITTED -> R.string.receipt_audio
        TransferReceiptKind.THEME_PENDING_CONFIRMATION -> R.string.receipt_theme
        TransferReceiptKind.PLAYLIST_COMMITTED -> R.string.receipt_playlist
        TransferReceiptKind.DISPLAY_COMMITTED -> R.string.receipt_display
    }))
    MeloXText(stringResource(R.string.device_revision, receipt.revision), secondary = true)
}
