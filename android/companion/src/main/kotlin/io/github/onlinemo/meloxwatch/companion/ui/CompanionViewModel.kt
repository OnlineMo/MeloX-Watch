package io.github.onlinemo.meloxwatch.companion.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.onlinemo.meloxwatch.companion.data.CompanionCachedPage
import io.github.onlinemo.meloxwatch.companion.data.CompanionConnectionPhase
import io.github.onlinemo.meloxwatch.companion.data.CompanionConnectionState
import io.github.onlinemo.meloxwatch.companion.data.CompanionDisplayDraft
import io.github.onlinemo.meloxwatch.companion.data.CompanionDocuments
import io.github.onlinemo.meloxwatch.companion.data.CompanionEditPhase
import io.github.onlinemo.meloxwatch.companion.data.CompanionEndpoint
import io.github.onlinemo.meloxwatch.companion.data.CompanionIconRole
import io.github.onlinemo.meloxwatch.companion.data.CompanionLimits
import io.github.onlinemo.meloxwatch.companion.data.CompanionLocalState
import io.github.onlinemo.meloxwatch.companion.data.CompanionPageWindow
import io.github.onlinemo.meloxwatch.companion.data.CompanionTarget
import io.github.onlinemo.meloxwatch.companion.data.CompanionThemePreview
import io.github.onlinemo.meloxwatch.companion.data.CompanionUploadPhase
import io.github.onlinemo.meloxwatch.companion.data.CompanionUploadProgress
import io.github.onlinemo.meloxwatch.companion.data.localFingerprint
import io.github.onlinemo.meloxwatch.companion.data.requireLocalText
import io.github.onlinemo.meloxwatch.companion.transfer.CompanionTransferClient
import io.github.onlinemo.meloxwatch.data.transfer.TransferCapability
import io.github.onlinemo.meloxwatch.data.transfer.TransferCatalogKind
import io.github.onlinemo.meloxwatch.data.transfer.TransferCatalogRow
import io.github.onlinemo.meloxwatch.data.transfer.TransferDisplayKind
import io.github.onlinemo.meloxwatch.data.transfer.TransferDisplayPatch
import io.github.onlinemo.meloxwatch.data.transfer.TransferDisplayState
import io.github.onlinemo.meloxwatch.data.transfer.TransferException
import io.github.onlinemo.meloxwatch.data.transfer.TransferFingerprint
import io.github.onlinemo.meloxwatch.data.transfer.TransferIssue
import io.github.onlinemo.meloxwatch.data.transfer.TransferLibraryRevision
import io.github.onlinemo.meloxwatch.data.transfer.TransferPlaylistEdit
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

internal enum class CompanionScreen { CONNECTION, LIBRARY, PLAYLIST, DISPLAY, THEME, LICENSES }
internal enum class CompanionTrackSelection { NONE, PLAYLIST_ADD, DISPLAY_ADD, DISPLAY_REMOVE }
internal enum class CompanionPickerKind { AUDIO, ICON }

/** An outstanding system result survives Activity replacement only in this ViewModel. */
internal class CompanionPickerTicket internal constructor(
    val kind: CompanionPickerKind,
    internal val generation: Long,
    internal val screen: CompanionScreen,
    internal val target: TransferFingerprint?,
    internal val themeRevision: Long?,
    internal val role: CompanionIconRole? = null,
    internal val licenseName: String = "",
    internal val licenseText: String = "",
) {
    override fun toString(): String = "<local-document-picker-ticket>"
}

/** 连接输入只留内存，不进入实例恢复或本地记录。 */
internal class CompanionConnectionForm(
    val address: String = "", val port: String = "", val label: String = "", val fingerprint: String = "", val code: String = "",
    val requested: Set<TransferCapability> = emptySet(),
) {
    fun edited(
        address: String = this.address, port: String = this.port, label: String = this.label,
        fingerprint: String = this.fingerprint, code: String = this.code, requested: Set<TransferCapability> = this.requested,
    ): CompanionConnectionForm = CompanionConnectionForm(address, port, label, fingerprint, code, requested.toSet())
    override fun toString(): String = "<local-connection-input>"
}

internal class CompanionPlaylistSelection(
    val target: TransferFingerprint, val row: TransferCatalogRow.Playlist, val libraryRevision: TransferLibraryRevision,
    val sessionId: String,
) { override fun toString(): String = "<selected-device-playlist>" }

internal class CompanionGroupSelection(
    val target: TransferFingerprint, val state: TransferDisplayState,
    val sessionId: String,
    val catalogScreen: CompanionScreen = CompanionScreen.DISPLAY,
) { override fun toString(): String = "<selected-device-group>" }

internal data class CompanionUiState(
    val screen: CompanionScreen = CompanionScreen.CONNECTION,
    val local: CompanionLocalState? = null,
    val connection: CompanionConnectionState = CompanionConnectionState(),
    val form: CompanionConnectionForm = CompanionConnectionForm(),
    val busy: Boolean = false,
    val stopping: Boolean = false,
    val recovering: Boolean = false,
    val documentIssue: TransferIssue? = null,
    val issue: TransferIssue? = null,
    val pickerUnavailable: Boolean = false,
    val pickerPending: Boolean = false,
    val pageWindow: CompanionPageWindow = emptyWindow(TransferCatalogKind.TRACKS),
    val playlist: CompanionPlaylistSelection? = null,
    val group: CompanionGroupSelection? = null,
    val trackSelection: CompanionTrackSelection = CompanionTrackSelection.NONE,
    val selectedTracks: Set<String> = emptySet(),
    val selectedTrackRevision: TransferLibraryRevision? = null,
    val uploadProgress: CompanionUploadProgress? = null,
    val themePreview: CompanionThemePreview? = null,
    val themeEditor: CompanionThemeEditor? = null,
    val themeUiGeneration: Long = 0L,
    val formInputs: CompanionFormInputs = CompanionFormInputs(),
    val formUiGeneration: Long = 0L,
) {
    fun allowed(capability: TransferCapability): Boolean = connection.phase == CompanionConnectionPhase.READY && capability in connection.capabilities
    val available: Boolean get() = local != null && !busy && !stopping && !recovering && !pickerPending && documentIssue != TransferIssue.RECOVERY_REQUIRED && connection.phase != CompanionConnectionPhase.RECOVERY_REQUIRED
    override fun toString(): String = "<companion-ui-state>"
}

internal fun emptyWindow(kind: TransferCatalogKind, search: String = "", parentId: String? = null): CompanionPageWindow =
    CompanionPageWindow(kind, search, parentId, emptyList(), -1)

/** A retained selection or picker cannot be cleared by the existing navigation transition. */
internal fun companionNavigationAvailable(state: CompanionUiState): Boolean =
    !state.busy && !state.stopping && !state.recovering && !state.pickerPending &&
        state.trackSelection == CompanionTrackSelection.NONE &&
        state.documentIssue != TransferIssue.RECOVERY_REQUIRED &&
        state.connection.phase != CompanionConnectionPhase.RECOVERY_REQUIRED

/**
 * 明确意图只接纳一个业务任务，停止与恢复使用独立有界控制任务。
 * 未退出的物理句柄仍可触达关闭控制；后台或恢复状态不自动连接、
 * 提交草稿或修改手表的播放会话。
 */
internal class CompanionViewModel(
    private val documents: CompanionDocuments,
    private val transfer: CompanionTransferClient,
) : ViewModel() {
    private val mutableState = MutableStateFlow(CompanionUiState())
    val state: StateFlow<CompanionUiState> = mutableState.asStateFlow()
    private val controlScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var work: Job? = null
    private var stopWork: Job? = null
    private var recoveryWork: Job? = null
    private var forgetAfterStop = false
    private var viewGeneration = 0L
    @Volatile private var foreground = false
    @Volatile private var cleared = false
    @Volatile private var themeUi: CompanionThemeUiLease? = null
    @Volatile private var formUi: CompanionFormUiLease? = null
    private var localRefreshPending = false
    private var picker: PendingPicker? = null

    /** One URI is held until real retirement permits the original local preparation action. */
    private class PendingPicker(val ticket: CompanionPickerTicket) {
        var returned = false
        var cancelled = false
        var uri: Uri? = null
        override fun toString(): String = "<pending-local-document>"
    }

    init {
        viewModelScope.launch { transfer.state.collect { connection ->
            updateState { reconcileCompanionThemeEditor(it.copy(connection = connection)) }
            drainLocalRefresh()
            drainPicker()
        } }
        viewModelScope.launch { documents.issue.collect { issue ->
            updateState { it.copy(documentIssue = issue) }
            drainLocalRefresh()
            drainPicker()
        } }
        viewModelScope.launch { documents.working.collect { occupied ->
            if (!occupied) {
                drainLocalRefresh()
                drainPicker()
            }
        } }
        reloadLocal()
    }

    fun foreground() {
        if (cleared || !viewModelScope.isActive) return
        if (!foreground) {
            foreground = true
            retireThemeUi()
            retireFormUi()
        }
        reloadLocal()
        drainPicker()
    }

    /** 原始表单与当前页面控件分别持有生命周期，页面退出不丢弃输入。 */
    fun activateThemeUi(ui: CompanionThemeUiLease): Boolean {
        val current = state.value
        if (cleared || !viewModelScope.isActive || !foreground || current.screen != CompanionScreen.THEME ||
            current.themeUiGeneration != ui.generation || themeUi != null && themeUi !== ui) return false
        themeUi = ui
        drainLocalRefresh()
        drainPicker()
        return true
    }

    fun disposeThemeUi(ui: CompanionThemeUiLease) {
        if (themeUi !== ui) return
        retireThemeUi()
        if (work != null) retireWork()
    }

    private fun retireThemeUi() {
        themeUi = null
        updateState { it.copy(themeUiGeneration = Math.addExact(it.themeUiGeneration, 1L)) }
    }

    private fun themeUiActive(ui: CompanionThemeUiLease): Boolean {
        val current = state.value
        return !cleared && viewModelScope.isActive && foreground && current.screen == CompanionScreen.THEME &&
            current.themeUiGeneration == ui.generation && themeUi === ui
    }

    private fun updateState(change: (CompanionUiState) -> CompanionUiState) {
        mutableState.update { old ->
            val changed = change(old)
            val generation = if (companionFormControlContext(old) != companionFormControlContext(changed))
                Math.addExact(changed.formUiGeneration, 1L) else changed.formUiGeneration
            val current = changed.copy(formUiGeneration = generation)
            current.copy(formInputs = current.formInputs.reconcile(current))
        }
    }

    fun activateFormUi(ui: CompanionFormUiLease): Boolean {
        val current = state.value
        if (cleared || !viewModelScope.isActive || !foreground || current.formUiGeneration != ui.generation ||
            current.screen !in setOf(CompanionScreen.LIBRARY, CompanionScreen.PLAYLIST, CompanionScreen.DISPLAY) ||
            formUi?.let { it !== ui && formUiActive(it) } == true) return false
        formUi = ui
        return true
    }

    fun disposeFormUi(ui: CompanionFormUiLease) {
        if (formUi !== ui) return
        val wasActive = formUiActive(ui)
        formUi = null
        // An old context's delayed disposal cannot stop work admitted by its successor.
        if (!wasActive) return
        retireFormUi()
        if (work != null) retireWork()
    }

    private fun retireFormUi() {
        formUi = null
        updateState { it.copy(formUiGeneration = Math.addExact(it.formUiGeneration, 1L)) }
    }

    private fun formUiActive(ui: CompanionFormUiLease): Boolean = !cleared && viewModelScope.isActive && foreground &&
        formUi === ui && state.value.formUiGeneration == ui.generation

    fun formUiAction(ui: CompanionFormUiLease?, action: () -> Unit) {
        if (ui != null && formUiActive(ui) && state.value.available) action()
    }

    private fun formCurrent(slot: CompanionFormSlot, input: CompanionTextInput, ui: CompanionFormUiLease,
        ready: Boolean = false): Boolean {
        val current = state.value
        return formUiActive(ui) && current.screen == slot.screen && (!ready || current.available) &&
            current.formInputs[slot]?.sameBinding(input) == true && input.key == companionFormKey(current, slot)
    }

    fun editForm(slot: CompanionFormSlot, input: CompanionTextInput?, ui: CompanionFormUiLease?, value: String) {
        if (input == null || ui == null || !formCurrent(slot, input, ui, ready = true)) return
        if (value.length > slot.maximum) return
        updateState { old -> old.copy(formInputs = old.formInputs.replace(slot,
            checkNotNull(old.formInputs[slot]).edited(value, slot.maximum)), issue = null) }
    }

    fun discardForm(slot: CompanionFormSlot, input: CompanionTextInput, ui: CompanionFormUiLease?) {
        if (ui == null || !formUiActive(ui) || !state.value.available || state.value.screen != slot.screen ||
            state.value.formInputs[slot]?.sameBinding(input) != true) return
        updateState { old ->
            val empty = old.formInputs.replace(slot, null)
            old.copy(formInputs = empty, issue = null)
        }
    }

    private fun requireForm(slot: CompanionFormSlot, input: CompanionTextInput, ui: CompanionFormUiLease) {
        if (!formUiActive(ui)) throw CancellationException("Companion form UI retired")
        if (state.value.formInputs[slot] !== input || !formCurrent(slot, input, ui))
            throw TransferException(TransferIssue.CONFLICT)
    }

    private fun commitForm(slot: CompanionFormSlot, input: CompanionTextInput) {
        updateState { old -> if (old.formInputs[slot] !== input) old else
            old.copy(formInputs = old.formInputs.replace(slot, input.committed())) }
    }

    fun searchForm(slot: CompanionFormSlot, input: CompanionTextInput?, ui: CompanionFormUiLease?) {
        if (input == null || ui == null || !formCurrent(slot, input, ui, ready = true)) return
        val allowed = when (slot) {
            CompanionFormSlot.LIBRARY_SEARCH, CompanionFormSlot.PLAYLIST_SEARCH, CompanionFormSlot.DISPLAY_SEARCH -> true
            else -> false
        }
        if (!allowed) return
        launchWork {
            requireForm(slot, input, ui)
            val window = state.value.pageWindow
            performRead(window.kind, input.value, window.parentId, previous = false)
            commitForm(slot, input)
        }
    }

    fun prepareFormPlaylist(slot: CompanionFormSlot, input: CompanionTextInput?, ui: CompanionFormUiLease?) {
        if (input == null || ui == null || !formCurrent(slot, input, ui, ready = true)) return
        if (slot !in setOf(CompanionFormSlot.PLAYLIST_CREATE, CompanionFormSlot.PLAYLIST_RENAME, CompanionFormSlot.PLAYLIST_MOVE)) return
        launchWork {
            requireForm(slot, input, ui)
            val edit = when (slot) {
                CompanionFormSlot.PLAYLIST_CREATE -> TransferPlaylistEdit.Create(input.value)
                CompanionFormSlot.PLAYLIST_RENAME -> TransferPlaylistEdit.Rename(input.value)
                else -> {
                    val ordinal = input.value.toLongOrNull() ?: throw TransferException(TransferIssue.INVALID_INPUT)
                    val count = state.value.playlist?.row?.memberCount ?: throw TransferException(TransferIssue.NOT_FOUND)
                    if (ordinal !in 1..count) throw TransferException(TransferIssue.INVALID_INPUT)
                    TransferPlaylistEdit.Move(checkNotNull(input.key.memberId), ordinal - 1L)
                }
            }
            preparePlaylistDraft(edit) { requireForm(slot, input, ui) }
            commitForm(slot, input)
        }
    }

    fun editMoveForm(row: TransferCatalogRow.Member, ui: CompanionFormUiLease?, value: String) {
        if (ui == null || !formUiActive(ui) || !state.value.available || state.value.screen != CompanionScreen.PLAYLIST ||
            value.length > CompanionFormSlot.PLAYLIST_MOVE.maximum) return
        try {
            val page = currentPage(TransferCatalogKind.PLAYLIST_MEMBERS)
            if (page.page.rows.none { it === row }) throw TransferException(TransferIssue.CONFLICT)
            val key = companionFormKey(state.value, CompanionFormSlot.PLAYLIST_MOVE)?.copy(memberId = row.memberId)
                ?: throw TransferException(TransferIssue.NOT_FOUND)
            val existing = state.value.formInputs[CompanionFormSlot.PLAYLIST_MOVE]
            if (existing != null && existing.dirty && existing.key != key) throw TransferException(TransferIssue.CONFLICT)
            val input = existing?.takeIf { it.key == key } ?: CompanionTextInput.start(key, (row.ordinal + 1L).toString())
            updateState { it.copy(formInputs = it.formInputs.replace(CompanionFormSlot.PLAYLIST_MOVE,
                input.edited(value, CompanionFormSlot.PLAYLIST_MOVE.maximum)), issue = null) }
        } catch (error: Exception) { show(error) }
    }

    fun readFormDisplay(id: CompanionTextInput?, kind: CompanionTextInput?, ui: CompanionFormUiLease?) {
        if (id == null || kind == null || ui == null || !formCurrent(CompanionFormSlot.DISPLAY_ID, id, ui, ready = true) ||
            !formCurrent(CompanionFormSlot.DISPLAY_KIND, kind, ui, ready = true)) return
        launchWork {
            requireForm(CompanionFormSlot.DISPLAY_ID, id, ui)
            requireForm(CompanionFormSlot.DISPLAY_KIND, kind, ui)
            val selected = TransferDisplayKind.entries.firstOrNull { it.name == kind.value }
                ?: throw TransferException(TransferIssue.INVALID_INPUT)
            openDisplay(selected, id.value)
            commitForm(CompanionFormSlot.DISPLAY_ID, id)
            commitForm(CompanionFormSlot.DISPLAY_KIND, kind)
        }
    }

    fun prepareFormDisplay(input: CompanionTextInput?, ui: CompanionFormUiLease?) {
        if (input == null || ui == null || !formCurrent(CompanionFormSlot.DISPLAY_RENAME, input, ui, ready = true)) return
        launchWork {
            requireForm(CompanionFormSlot.DISPLAY_RENAME, input, ui)
            prepareDisplayDraft(TransferDisplayPatch.Rename(input.value), validate = {
                requireForm(CompanionFormSlot.DISPLAY_RENAME, input, ui)
            })
            commitForm(CompanionFormSlot.DISPLAY_RENAME, input)
        }
    }

    fun requestAudioPicker(): CompanionPickerTicket? = requestPicker(CompanionPickerKind.AUDIO)

    fun requestIconPicker(role: CompanionIconRole, licenseName: String, licenseText: String,
        expected: CompanionThemeEditor, ui: CompanionThemeUiLease): CompanionPickerTicket? {
        if (!acceptThemeEditor(expected, ui)) return null
        try {
            requireLocalText(licenseName, 512)
            requireLocalText(licenseText, 16 * 1024, multiline = true)
        } catch (error: Exception) { show(error); return null }
        return requestPicker(CompanionPickerKind.ICON, role, licenseName, licenseText)
    }

    private fun requestPicker(kind: CompanionPickerKind, role: CompanionIconRole? = null,
        licenseName: String = "", licenseText: String = ""): CompanionPickerTicket? {
        val current = state.value
        val expectedScreen = if (kind == CompanionPickerKind.AUDIO) CompanionScreen.CONNECTION else CompanionScreen.THEME
        if (cleared || !viewModelScope.isActive || !foreground || !current.available || picker != null || current.screen != expectedScreen) {
            if (!cleared) show(TransferException(TransferIssue.BUSY))
            return null
        }
        if (kind == CompanionPickerKind.AUDIO && current.local?.upload != null) {
            show(TransferException(TransferIssue.BUSY))
            return null
        }
        val ticket = CompanionPickerTicket(kind, viewGeneration, current.screen, current.local?.target?.fingerprint,
            current.local?.theme?.revision.takeIf { kind == CompanionPickerKind.ICON }, role, licenseName, licenseText)
        picker = PendingPicker(ticket)
        updateState { it.copy(pickerPending = true, pickerUnavailable = false, issue = null) }
        return ticket
    }

    /** The registry has one outstanding result per kind; a retired ticket still owns its callback slot. */
    fun pickerTicket(kind: CompanionPickerKind): CompanionPickerTicket? = picker?.takeIf {
        it.ticket.kind == kind && !it.returned
    }?.ticket

    fun pickerReturned(ticket: CompanionPickerTicket, uri: Uri?): Boolean {
        val pending = picker?.takeIf { it.ticket === ticket && !it.returned } ?: return false
        pending.returned = true
        if (pending.cancelled || uri == null) {
            picker = null
            publishPickerState()
            drainLocalRefresh()
            return true
        }
        if (uri.scheme != "content" || uri.authority.isNullOrBlank() || uri.toString().length > 16 * 1024) {
            picker = null
            publishPickerState()
            show(TransferException(TransferIssue.INVALID_INPUT))
            drainLocalRefresh()
            return true
        }
        pending.uri = uri
        publishPickerState()
        drainPicker()
        return true
    }

    fun pickerLaunchFailed(ticket: CompanionPickerTicket) {
        val pending = picker?.takeIf { it.ticket === ticket && !it.returned } ?: return
        picker = null
        pending.uri = null
        publishPickerState()
        pickerUnavailable()
        drainLocalRefresh()
    }

    private fun cancelPicker(releaseCallback: Boolean = false) {
        picker?.let { pending ->
            pending.cancelled = true
            pending.uri = null
            // An unreturned launch is retained so its late result cannot belong to a newer request.
            if (releaseCallback || pending.returned) picker = null
        }
        publishPickerState()
    }

    private fun publishPickerState() {
        val pending = picker
        updateState { it.copy(pickerPending = pending != null,
            busy = work != null || pending?.let { item -> item.returned && !item.cancelled } == true) }
    }

    private fun drainPicker() {
        val pending = picker ?: return
        val uri = pending.uri ?: return
        if (cleared || !viewModelScope.isActive || !foreground || pending.cancelled || !pending.returned) return
        val ticket = pending.ticket
        val current = state.value
        val targetChanged = ticket.target != current.local?.target?.fingerprint
        if (ticket.kind == CompanionPickerKind.ICON && themeUi?.let(::themeUiActive) != true) return
        if (targetChanged || ticket.generation != viewGeneration || ticket.screen != current.screen ||
            ticket.kind == CompanionPickerKind.ICON && ticket.themeRevision != current.local?.theme?.revision) {
            cancelPicker()
            show(TransferException(if (targetChanged) TransferIssue.WRONG_TARGET else TransferIssue.CONFLICT))
            drainLocalRefresh()
            return
        }
        // Stop completion, the document worker and explicit recovery must all truly release admission.
        launchWork(pickerOwner = pending) {
            when (ticket.kind) {
                CompanionPickerKind.AUDIO -> prepareAudio(uri)
                CompanionPickerKind.ICON -> prepareIcon(uri, checkNotNull(ticket.role), ticket.licenseName, ticket.licenseText)
            }
        }
    }

    fun reloadLocal() {
        if (cleared || !viewModelScope.isActive || state.value.local == null && work != null) return
        localRefreshPending = true
        drainLocalRefresh()
    }

    /** 合并为一次读取并等待既有物理操作退出；读取失败不自动重试。 */
    private fun drainLocalRefresh() {
        if (!localRefreshPending || cleared || !viewModelScope.isActive ||
            !foreground && state.value.local != null || state.value.stopping || work != null || stopWork != null ||
            recoveryWork != null || documents.working.value || picker != null ||
            documents.issue.value == TransferIssue.RECOVERY_REQUIRED ||
            transfer.state.value.phase == CompanionConnectionPhase.RECOVERY_REQUIRED) return
        localRefreshPending = false
        launchWork(clearIssue = false) {
            val initial = state.value.local == null
            val record = if (initial) documents.initialize() else documents.read()
            updateState { old ->
                val form = if (initial && old.local == null) old.form.edited(
                    label = record.target?.label.orEmpty(), fingerprint = record.target?.fingerprint?.forLocalDisplay().orEmpty())
                else old.form
                reconcileCompanionThemeEditor(old.copy(local = record, form = form))
            }
        }
    }

    fun editConnection(change: (CompanionConnectionForm) -> CompanionConnectionForm) {
        val old = state.value.form
        val edited = change(old)
        if (edited.fingerprint != old.fingerprint) cancelPicker()
        updateState { it.copy(form = edited, issue = null) }
    }

    /** 显式前台导航读取已授权首页；重建和后台恢复不产生网络请求。 */
    fun openScreen(screen: CompanionScreen) {
        val current = state.value
        if (!foreground || !companionNavigationAvailable(current) || current.screen == screen) return
        navigate(screen)
        if (state.value.available && screen in setOf(CompanionScreen.LIBRARY, CompanionScreen.PLAYLIST, CompanionScreen.DISPLAY) &&
            state.value.allowed(TransferCapability.READ_LIBRARY)) refresh()
    }

    fun navigate(screen: CompanionScreen) {
        cancelPicker()
        viewGeneration = Math.addExact(viewGeneration, 1L)
        retireThemeUi()
        retireFormUi()
        if (work != null || recoveryWork != null) stop()
        val kind = when (screen) {
            CompanionScreen.PLAYLIST -> TransferCatalogKind.PLAYLISTS
            CompanionScreen.DISPLAY -> TransferCatalogKind.ALBUMS
            else -> TransferCatalogKind.TRACKS
        }
        updateState { it.copy(screen = screen, pageWindow = emptyWindow(kind), playlist = null, group = null, trackSelection = CompanionTrackSelection.NONE,
            selectedTracks = emptySet(), selectedTrackRevision = null, themePreview = null, issue = null, pickerUnavailable = false) }
    }

    fun back() {
        val old = state.value
        when {
            old.trackSelection != CompanionTrackSelection.NONE -> cancelTrackSelection()
            old.screen == CompanionScreen.PLAYLIST && old.playlist != null -> showPlaylists()
            old.group != null && old.screen in setOf(CompanionScreen.DISPLAY, CompanionScreen.LIBRARY) -> showGroups(old.group.state.kind)
            else -> navigate(CompanionScreen.CONNECTION)
        }
    }

    fun dismissIssue() {
        transfer.clearIssue()
        updateState {
            it.copy(issue = null, pickerUnavailable = false)
        }
    }
    fun pickerUnavailable() { updateState { it.copy(pickerUnavailable = true) } }

    fun pair() = launchWork {
        val form = state.value.form
        if (!form.code.matches(Regex("[0-9]{8}")) || form.requested.isEmpty()) throw TransferException(TransferIssue.INVALID_INPUT)
        val address = CompanionEndpoint.parse(form.address, form.port)
        val target = CompanionTarget(localFingerprint(form.fingerprint), form.label)
        clearCatalog()
        transfer.pair(address, target, form.code, form.requested)
        local(documents.update { it.copy(target = target) })
        updateState { it.copy(form = it.form.edited(code = "")) }
    }

    fun authenticate() = launchWork {
        val form = state.value.form
        val target = transfer.authenticate(CompanionEndpoint.parse(form.address, form.port))
        local(documents.update { it.copy(target = target) })
    }

    /** 本地撤配对立即清缓存；持久草稿仍绑定原目标。 */
    fun stop(forget: Boolean = false) {
        if (cleared) return
        cancelPicker()
        retireFormUi()
        retireWork(forget)
    }

    private fun retireWork(forget: Boolean = false) {
        // 先关闭准入，再取消可能同步触发完成回调的旧业务任务。
        updateState { it.copy(stopping = true, form = it.form.edited(code = "")) }
        forgetAfterStop = forgetAfterStop || forget
        if (forget) clearCatalog()
        recoveryWork?.cancel(CancellationException("Companion recovery stopped"))
        val operation = work
        operation?.cancel(CancellationException("Companion stopped"))
        documents.cancel()
        val network = transfer.disconnect(forget)
        if (stopWork?.isActive == true) return
        val control = controlScope.launch(start = CoroutineStart.LAZY) {
            try {
                withTimeout(CompanionLimits.RETIREMENT_WAIT_MS) {
                    var failed = false
                    try { network.await() }
                    catch (error: CancellationException) { throw error }
                    catch (_: Exception) { failed = true }
                    try { documents.awaitStopped() }
                    catch (error: CancellationException) { throw error }
                    catch (_: Exception) { failed = true }
                    if (failed) throw TransferException(TransferIssue.RECOVERY_REQUIRED)
                    operation?.join()
                    if (forgetAfterStop) {
                        local(documents.update {
                            it.copy(target = null)
                        })
                        forgetAfterStop = false
                    }
                }
            } catch (_: TimeoutCancellationException) {
                documents.markRecoveryRequired()
                show(TransferException(TransferIssue.RECOVERY_REQUIRED))
            }
              catch (error: CancellationException) { throw error }
              catch (error: Exception) { show(error) }
            finally {
                updateState { it.copy(stopping = false, form = it.form.edited(address = "", port = "", code = "")) }
            }
        }
        stopWork = control
        control.invokeOnCompletion {
            if (stopWork === control) {
                stopWork = null
                publishPickerState()
                drainLocalRefresh()
                drainPicker()
            }
        }
        control.start()
    }

    fun background() {
        foreground = false
        retireThemeUi()
        retireFormUi()
        updateState {
            it.copy(themePreview = null)
        }
        // A system picker temporarily stops the Activity; its result is still an explicit local intent.
        retireWork()
    }

    fun retryRecovery() {
        if (recoveryWork != null || stopWork?.isActive == true) {
            show(TransferException(TransferIssue.BUSY))
            return
        }
        updateState { it.copy(recovering = true, issue = null) }
        val control = controlScope.launch(start = CoroutineStart.LAZY) {
            try {
                withTimeout(CompanionLimits.RETIREMENT_WAIT_MS) {
                    // 旧业务可能正在等 TLS 退出，先触达网络关闭，不用 busy 封死恢复入口。
                    transfer.retryRetirement()
                    documents.retryRetirement()
                    val restored = documents.update { recoverDrafts(it).let { local -> if (forgetAfterStop) local.copy(target = null) else local } }
                    forgetAfterStop = false
                    local(restored)
                }
            } catch (_: TimeoutCancellationException) {
                documents.markRecoveryRequired()
                show(TransferException(TransferIssue.RECOVERY_REQUIRED))
            }
              catch (error: CancellationException) { throw error }
              catch (error: Exception) { show(error) }
            finally {
                updateState {
                    it.copy(recovering = false)
                }
            }
        }
        recoveryWork = control
        control.invokeOnCompletion {
            if (recoveryWork === control) {
                recoveryWork = null
                publishPickerState()
                drainLocalRefresh()
                drainPicker()
            }
        }
        control.start()
    }

    private suspend fun prepareAudio(uri: Uri) {
        val draft = documents.prepareAudio(uri)
        local(documents.update {
            old -> if (old.upload?.operationId != draft.operationId) throw TransferException(TransferIssue.CONFLICT)
            old
        })
        updateState { it.copy(uploadProgress = null, pickerUnavailable = false) }
    }

    private suspend fun prepareIcon(uri: Uri, role: CompanionIconRole, licenseName: String, licenseText: String) {
        documents.prepareIcon(uri, role, licenseName, licenseText)
        local(documents.update { it })
        updateState { it.copy(pickerUnavailable = false, themePreview = null) }
    }

    /** 编辑仅更新 ViewModel 的一份有界表单；字段变化不触发写入或发送。 */
    fun editTheme(expected: CompanionThemeEditor, ui: CompanionThemeUiLease,
        change: (CompanionThemeEditor) -> CompanionThemeEditor) {
        if (!acceptThemeEditor(expected, ui)) return
        try {
            updateState { old ->
                val current = old.themeEditor ?: throw TransferException(TransferIssue.NOT_FOUND)
                if (!themeUiActive(ui) || !current.sameBinding(expected) ||
                    !current.current(checkNotNull(old.local).theme, companionThemeTarget(old))) {
                    throw TransferException(TransferIssue.CONFLICT)
                }
                old.copy(themeEditor = change(current), issue = null)
            }
        } catch (error: Exception) { show(error) }
    }

    fun acceptThemeEditor(expected: CompanionThemeEditor, ui: CompanionThemeUiLease,
        requireCurrent: Boolean = true): Boolean {
        val current = state.value
        val editor = current.themeEditor ?: return false
        val saved = current.local?.theme ?: return false
        return themeUiActive(ui) && current.available && editor.sameBinding(expected) &&
            (!requireCurrent || editor.current(saved, companionThemeTarget(current)))
    }

    /** 放弃输入时明确读取存储所有者的当前记录，避免采用过期页面快照。 */
    fun discardThemeInputs(expected: CompanionThemeEditor, ui: CompanionThemeUiLease) {
        if (!acceptThemeEditor(expected, ui, requireCurrent = false)) return
        launchWork {
            val record = documents.read()
            coroutineContext.ensureActive()
            updateState { old ->
                if (!themeUiActive(ui) || old.themeEditor?.sameBinding(expected) != true) old
                else {
                    val updated = old.copy(local = record, themePreview = null, issue = null)
                    updated.copy(themeEditor = CompanionThemeEditor.start(record.theme, companionThemeTarget(updated)))
                }
            }
        }
    }

    fun saveTheme(expected: CompanionThemeEditor, ui: CompanionThemeUiLease) {
        if (!acceptThemeEditor(expected, ui)) return
        launchWork {
            try {
                val editor = state.value.themeEditor ?: throw TransferException(TransferIssue.NOT_FOUND)
                val target = companionThemeTarget(state.value)
                if (!editor.sameBinding(expected)) throw TransferException(TransferIssue.CONFLICT)
                val record = documents.update { old ->
                    val current = state.value
                    if (!themeUiActive(ui)) throw CancellationException("Theme UI retired")
                    if (current.themeEditor !== editor) throw TransferException(TransferIssue.CONFLICT)
                    if (companionThemeTarget(current) != target || old.target?.fingerprint != target) {
                        throw TransferException(TransferIssue.WRONG_TARGET)
                    }
                    old.copy(theme = editor.applyTo(old.theme, target))
                }
                updateState { old ->
                    val updated = old.copy(local = record, themePreview = null)
                    val form = if (themeUiActive(ui) && old.themeEditor === editor) {
                        editor.saved(record.theme, companionThemeTarget(updated))
                    } else old.themeEditor
                    reconcileCompanionThemeEditor(updated.copy(themeEditor = form))
                }
            } catch (error: Exception) {
                // 原子安装可能先于取消回执完成；等待物理退出后读回当前记录，不重放编辑或上传。
                localRefreshPending = true
                throw error
            }
        }
    }

    fun removeIcon(role: CompanionIconRole, expected: CompanionThemeEditor, ui: CompanionThemeUiLease) {
        if (!acceptThemeEditor(expected, ui)) return
        launchWork {
            try {
                local(documents.update { old ->
                    if (!themeUiActive(ui)) throw CancellationException("Theme UI retired")
                    if (old.target?.fingerprint != expected.target || companionThemeTarget(state.value) != expected.target) {
                        throw TransferException(TransferIssue.WRONG_TARGET)
                    }
                    if (!expected.current(old.theme, expected.target)) throw TransferException(TransferIssue.CONFLICT)
                    old.copy(theme = old.theme.edited(icons = old.theme.icons.filter { it.role != role }))
                })
                documents.retryRetirement()
                updateState { it.copy(themePreview = null) }
            } catch (error: Exception) {
                localRefreshPending = true
                throw error
            }
        }
    }

    fun previewTheme(expected: CompanionThemeEditor, ui: CompanionThemeUiLease) {
        if (!acceptThemeEditor(expected, ui, requireCurrent = false)) return
        launchWork {
            val preview = documents.previewTheme()
            if (!themeUiActive(ui)) throw CancellationException("Theme UI retired")
            updateState { it.copy(themePreview = preview) }
        }
    }

    fun prepareTheme(expected: CompanionThemeEditor, ui: CompanionThemeUiLease) {
        if (!acceptThemeEditor(expected, ui, requireCurrent = false)) return
        launchWork {
            if (!themeUiActive(ui)) throw CancellationException("Theme UI retired")
            documents.prepareTheme()
            local(documents.read())
            updateState { it.copy(uploadProgress = null) }
        }
    }

    fun sendUpload() = launchWork {
        val old = state.value.local?.upload ?: throw TransferException(TransferIssue.NOT_FOUND)
        val target = ready(old.declaration.kind.capability)
        if (old.target != null && old.target != target) throw TransferException(TransferIssue.WRONG_TARGET)
        if (old.phase !in setOf(CompanionUploadPhase.READY, CompanionUploadPhase.UNCERTAIN, CompanionUploadPhase.FAILED, CompanionUploadPhase.CANCELLED)) throw TransferException(TransferIssue.BUSY)
        val draft = old.bind(target).withResult(CompanionUploadPhase.SENDING)
        local(documents.update {
            record -> if (record.upload?.operationId != draft.operationId) throw TransferException(TransferIssue.CONFLICT)
            record.copy(upload = draft)
        })
        updateState { it.copy(uploadProgress = CompanionUploadProgress(CompanionUploadPhase.SENDING, 0L, checkNotNull(draft.declaration.declaredBytes))) }
        try {
            val receipt = transfer.upload(draft, { documents.verifiedFile(draft) }) { progress -> updateState { it.copy(uploadProgress = progress) } }
            local(documents.update {
                record -> if (record.upload?.operationId != draft.operationId) throw TransferException(TransferIssue.CONFLICT)
                record.copy(upload = draft.withResult(CompanionUploadPhase.COMPLETED, receipt), lastReceipt = receipt)
            })
            updateState { it.copy(uploadProgress = CompanionUploadProgress(CompanionUploadPhase.COMPLETED, checkNotNull(draft.declaration.declaredBytes), checkNotNull(draft.declaration.declaredBytes))) }
        } catch (error: Exception) {
            preserveAfterFailure { record ->
                val actual = record.upload
                if (actual?.operationId != draft.operationId || actual.receipt != null) record
                else record.copy(upload = actual.withResult(if (uncertain(error)) CompanionUploadPhase.UNCERTAIN else CompanionUploadPhase.FAILED))
            }
            updateState { current -> current.copy(uploadProgress = current.uploadProgress?.let { progress ->
                    CompanionUploadProgress(if (uncertain(error)) CompanionUploadPhase.UNCERTAIN else CompanionUploadPhase.FAILED, progress.sentBytes, progress.totalBytes,
                    when (error) {
                        is CancellationException -> null
                        is TransferException -> error.issue
                        else -> TransferIssue.INVALID_INPUT
                    })
                }) }
            throw error
        }
    }

    fun discardUpload() = launchWork {
        local(documents.discardPreparedCopy())
        updateState {
            it.copy(uploadProgress = null)
        }
    }

    fun refresh(kind: TransferCatalogKind = state.value.pageWindow.kind, search: String = state.value.pageWindow.search, parentId: String? = state.value.pageWindow.parentId) = launchWork {
        performRead(kind, search, parentId, previous = false)
    }

    fun nextPage() {
        val window = state.value.pageWindow
        window.cachedNext()?.let {
            next -> updateState {
                it.copy(pageWindow = next)
            }
            return
        }
        if (window.current?.page?.nextCursor == null) return
        launchWork { performRead(window.kind, window.search, window.parentId, previous = true) }
    }

    fun previousPage() { updateState { it.copy(pageWindow = it.pageWindow.previous()) } }

    private suspend fun performRead(kind: TransferCatalogKind, search: String, parentId: String?, previous: Boolean) {
        val connection = state.value.connection
        val target = ready(TransferCapability.READ_LIBRARY)
        val session = connection.sessionId ?: throw TransferException(TransferIssue.EXPIRED)
        val generation = viewGeneration
        val old = state.value.pageWindow
        if (previous && (old.kind != kind || old.search != search || old.parentId != parentId || old.current?.target != target || old.current?.sessionId != session)) throw TransferException(TransferIssue.CONFLICT)
        val page = transfer.readPage(kind, search, parentId, if (previous) old.current?.page else null)
        if (generation != viewGeneration) throw CancellationException("Catalog view changed")
        val cached = CompanionCachedPage(target, session, page, System.currentTimeMillis())
        val window = if (previous) old.append(cached) else emptyWindow(kind, search, parentId).append(cached)
        updateState { it.copy(pageWindow = window, issue = null) }
    }

    fun selectPlaylist(row: TransferCatalogRow.Playlist) = launchWork {
        val cached = currentPage(TransferCatalogKind.PLAYLISTS)
        if (cached.page.rows.none { it === row }) throw TransferException(TransferIssue.CONFLICT)
        endTrackSelection()
        updateState { it.copy(screen = CompanionScreen.PLAYLIST, playlist = CompanionPlaylistSelection(cached.target, row, cached.page.libraryRevision, cached.sessionId), group = null) }
        performRead(TransferCatalogKind.PLAYLIST_MEMBERS, "", row.playlistId, previous = false)
    }

    fun showPlaylists() {
        viewGeneration = Math.addExact(viewGeneration, 1L)
        if (work != null) stop()
        endTrackSelection()
        updateState { it.copy(screen = CompanionScreen.PLAYLIST, playlist = null, pageWindow = emptyWindow(TransferCatalogKind.PLAYLISTS)) }
        if (state.value.available && state.value.allowed(TransferCapability.READ_LIBRARY)) refresh(TransferCatalogKind.PLAYLISTS, "", null)
    }

    fun choosePlaylistTracks() {
        val selected = state.value.playlist
        if (!state.value.available || selected == null || selected.row.automatic || !state.value.allowed(TransferCapability.WRITE_PLAYLISTS)) {
            show(TransferException(TransferIssue.PERMISSION_DENIED))
            return
        }
        if (selected.target != state.value.connection.target?.fingerprint) {
            show(TransferException(TransferIssue.WRONG_TARGET))
            return
        }
        endTrackSelection()
        updateState { it.copy(screen = CompanionScreen.LIBRARY, trackSelection = CompanionTrackSelection.PLAYLIST_ADD, pageWindow = emptyWindow(TransferCatalogKind.TRACKS)) }
        refresh(TransferCatalogKind.TRACKS, "", null)
    }

    fun chooseDisplayTracks(remove: Boolean) {
        val selected = state.value.group
        if (!state.value.available || selected == null || !state.value.allowed(TransferCapability.WRITE_DISPLAY_METADATA)) {
            show(TransferException(TransferIssue.PERMISSION_DENIED))
            return
        }
        if (selected.target != state.value.connection.target?.fingerprint) {
            show(TransferException(TransferIssue.WRONG_TARGET))
            return
        }
        endTrackSelection()
        val kind = if (remove) membersKind(selected.state.kind) else TransferCatalogKind.TRACKS
        val parent = if (remove) selected.state.entityId else null
        updateState { it.copy(screen = CompanionScreen.LIBRARY,
            trackSelection = if (remove) CompanionTrackSelection.DISPLAY_REMOVE else CompanionTrackSelection.DISPLAY_ADD, pageWindow = emptyWindow(kind, parentId = parent)) }
        refresh(kind, "", parent)
    }

    fun cancelTrackSelection() {
        val old = state.value
        if (old.trackSelection == CompanionTrackSelection.NONE) return
        val screen = if (old.trackSelection == CompanionTrackSelection.PLAYLIST_ADD) CompanionScreen.PLAYLIST else CompanionScreen.DISPLAY
        val kind = if (screen == CompanionScreen.PLAYLIST) TransferCatalogKind.PLAYLIST_MEMBERS else old.group?.state?.kind?.let(::membersKind) ?: TransferCatalogKind.ALBUMS
        val parent = if (screen == CompanionScreen.PLAYLIST) old.playlist?.row?.playlistId else old.group?.state?.entityId
        val target = if (screen == CompanionScreen.PLAYLIST) old.playlist?.target else old.group?.target
        val sessionId = if (screen == CompanionScreen.PLAYLIST) old.playlist?.sessionId else old.group?.sessionId
        endTrackSelection()
        viewGeneration = Math.addExact(viewGeneration, 1L)
        if (work != null) stop()
        updateState { it.copy(screen = screen, pageWindow = if (parent == null) emptyWindow(if (screen == CompanionScreen.PLAYLIST) TransferCatalogKind.PLAYLISTS else TransferCatalogKind.ALBUMS) else emptyWindow(kind, parentId = parent)) }
        // The selection query retired the parent view; an explicit return reads its same authorized target again.
        val current = state.value
        if (foreground && current.available && current.allowed(TransferCapability.READ_LIBRARY) && parent != null &&
            target != null && sessionId != null && current.connection.target?.fingerprint == target && current.connection.sessionId == sessionId) {
            refresh(kind, "", parent)
        }
    }

    fun toggleTrack(row: TransferCatalogRow.Track) {
        try {
            if (!state.value.available) throw TransferException(TransferIssue.BUSY)
            val selected = toggleCompanionTrack(state.value, row)
            updateState { it.copy(selectedTracks = selected.selectedTracks, selectedTrackRevision = selected.selectedTrackRevision) }
        } catch (error: Exception) { show(error) }
    }

    fun clearTrackSelection() { updateState { it.copy(selectedTracks = emptySet(), selectedTrackRevision = null) } }
    private fun endTrackSelection() { updateState { it.copy(selectedTracks = emptySet(), selectedTrackRevision = null, trackSelection = CompanionTrackSelection.NONE) } }

    fun deletePlaylist() = launchWork { preparePlaylistDraft(TransferPlaylistEdit.Delete(confirmed = true)) }
    fun removeMember(memberId: String) = launchWork { preparePlaylistDraft(TransferPlaylistEdit.Remove(memberId, confirmed = true)) }

    private suspend fun preparePlaylistDraft(edit: TransferPlaylistEdit, validate: () -> Unit = {}) {
        validate()
        val selected = state.value.playlist
        val draft = prepareCompanionPlaylistDraft(state.value, edit)
        local(documents.update {
            old -> validate()
            if (old.playlist?.phase in setOf(CompanionEditPhase.SUBMITTING, CompanionEditPhase.UNCERTAIN)) throw TransferException(TransferIssue.BUSY)
            old.copy(playlist = draft)
        })
        endTrackSelection()
        updateState { it.copy(screen = CompanionScreen.PLAYLIST, playlist = if (edit is TransferPlaylistEdit.Create) null else selected,
            pageWindow = if (selected == null || edit is TransferPlaylistEdit.Create) emptyWindow(TransferCatalogKind.PLAYLISTS) else emptyWindow(TransferCatalogKind.PLAYLIST_MEMBERS, parentId = selected.row.playlistId)) }
    }

    fun prepareSelectedTracks() = launchWork {
        val old = state.value
        val tracks = old.selectedTracks.toList()
        if (tracks.isEmpty()) throw TransferException(TransferIssue.INVALID_INPUT)
        when (old.trackSelection) {
            CompanionTrackSelection.PLAYLIST_ADD -> preparePlaylistDraft(TransferPlaylistEdit.Add(tracks))
            CompanionTrackSelection.DISPLAY_ADD -> prepareDisplayDraft(TransferDisplayPatch.Add(tracks), old.selectedTrackRevision)
            CompanionTrackSelection.DISPLAY_REMOVE -> prepareDisplayDraft(TransferDisplayPatch.Remove(tracks), old.selectedTrackRevision)
            CompanionTrackSelection.NONE -> throw TransferException(TransferIssue.INVALID_INPUT)
        }
    }

    fun submitPlaylist() = launchWork {
        val old = state.value.local?.playlist ?: throw TransferException(TransferIssue.NOT_FOUND)
        ready(TransferCapability.WRITE_PLAYLISTS)
        if (old.phase !in setOf(CompanionEditPhase.DRAFT, CompanionEditPhase.UNCERTAIN)) throw TransferException(TransferIssue.CONFLICT)
        val draft = old.withPhase(CompanionEditPhase.SUBMITTING)
        local(documents.update {
            record -> if (record.playlist?.operationId != draft.operationId) throw TransferException(TransferIssue.CONFLICT)
            record.copy(playlist = draft)
        })
        try {
            val receipt = transfer.editPlaylist(draft)
            local(documents.update {
                record -> if (record.playlist?.operationId != draft.operationId) throw TransferException(TransferIssue.CONFLICT)
                record.copy(playlist = draft.withPhase(CompanionEditPhase.COMPLETED, receipt), lastReceipt = receipt)
            })
            endTrackSelection()
            updateState { it.copy(playlist = null, pageWindow = emptyWindow(TransferCatalogKind.PLAYLISTS)) }
            if (state.value.allowed(TransferCapability.READ_LIBRARY)) performRead(TransferCatalogKind.PLAYLISTS, "", null, previous = false)
        } catch (error: Exception) {
            preserveAfterFailure {
                record -> val actual = record.playlist
                if (actual?.operationId != draft.operationId || actual.receipt != null) record else record.copy(playlist = actual.withPhase(if (error is TransferException && error.issue == TransferIssue.CONFLICT) CompanionEditPhase.CONFLICT else CompanionEditPhase.UNCERTAIN))
            }
            throw error
        }
    }

    fun discardPlaylistDraft() = launchWork { local(documents.update { it.copy(playlist = null) }) }

    fun reloadPlaylistDraftTarget() = launchWork {
        val draft = state.value.local?.playlist ?: throw TransferException(TransferIssue.NOT_FOUND)
        if (ready(TransferCapability.READ_LIBRARY) != draft.target) throw TransferException(TransferIssue.WRONG_TARGET)
        endTrackSelection()
        updateState { it.copy(screen = CompanionScreen.PLAYLIST, playlist = null) }
        performRead(TransferCatalogKind.PLAYLISTS, "", null, previous = false)
    }

    fun selectGroup(row: TransferCatalogRow.Group) = launchWork {
        val cached = currentGroupPage(row)
        val kind = displayKind(cached.page.kind)
        openDisplay(kind, row.entityId)
    }


    private suspend fun openDisplay(kind: TransferDisplayKind, entityId: String) {
        val target = ready(TransferCapability.WRITE_DISPLAY_METADATA)
        val catalogScreen = groupCatalogScreen()
        val context = transfer.readDisplay(kind, entityId)
        endTrackSelection()
        val sessionId = state.value.connection.sessionId ?: throw TransferException(TransferIssue.EXPIRED)
        updateState { it.copy(screen = CompanionScreen.DISPLAY, group = CompanionGroupSelection(target, context, sessionId, catalogScreen), playlist = null,
            pageWindow = emptyWindow(membersKind(kind), parentId = entityId)) }
    }

    fun browseGroup(row: TransferCatalogRow.Group) = launchWork {
        val cached = currentGroupPage(row)
        val kind = displayKind(cached.page.kind)
        val context = TransferDisplayState(kind, row.entityId, row.revision, cached.page.libraryRevision, row.title, row.trackCount)
        val catalogScreen = groupCatalogScreen()
        endTrackSelection()
        updateState { it.copy(screen = CompanionScreen.LIBRARY, group = CompanionGroupSelection(cached.target, context, cached.sessionId, catalogScreen), playlist = null) }
        performRead(membersKind(kind), "", row.entityId, previous = false)
    }

    fun showGroupMembers() = launchWork {
        val selected = state.value.group ?: throw TransferException(TransferIssue.NOT_FOUND)
        if (selected.target != ready(TransferCapability.READ_LIBRARY)) throw TransferException(TransferIssue.WRONG_TARGET)
        updateState { it.copy(screen = CompanionScreen.DISPLAY) }
        performRead(membersKind(selected.state.kind), "", selected.state.entityId, previous = false)
    }

    fun showGroups(kind: TransferDisplayKind) {
        val catalogScreen = groupCatalogScreen()
        viewGeneration = Math.addExact(viewGeneration, 1L)
        if (work != null) stop()
        endTrackSelection()
        val catalog = if (kind == TransferDisplayKind.ALBUM) TransferCatalogKind.ALBUMS else TransferCatalogKind.ARTISTS
        updateState { it.copy(screen = catalogScreen, group = null, pageWindow = emptyWindow(catalog)) }
        if (state.value.available && state.value.allowed(TransferCapability.READ_LIBRARY)) refresh(catalog, "", null)
    }

    private fun groupCatalogScreen(): CompanionScreen = state.value.group?.catalogScreen
        ?: if (state.value.screen == CompanionScreen.LIBRARY) CompanionScreen.LIBRARY else CompanionScreen.DISPLAY

    fun reloadDisplayDraftTarget() = launchWork {
        val draft = state.value.local?.display ?: throw TransferException(TransferIssue.NOT_FOUND)
        if (ready(TransferCapability.WRITE_DISPLAY_METADATA) != draft.target) throw TransferException(TransferIssue.WRONG_TARGET)
        openDisplay(draft.kind, draft.entityId)
    }


    private suspend fun prepareDisplayDraft(patch: TransferDisplayPatch, selectedFence: TransferLibraryRevision? = null,
        validate: () -> Unit = {}) {
        validate()
        val draft = prepareCompanionDisplayDraft(state.value, patch, selectedFence)
        local(documents.update {
            old -> validate()
            if (old.display?.phase in setOf(CompanionEditPhase.SUBMITTING, CompanionEditPhase.UNCERTAIN)) throw TransferException(TransferIssue.BUSY)
            old.copy(display = draft)
        })
        endTrackSelection()
        updateState { it.copy(screen = CompanionScreen.DISPLAY, pageWindow = emptyWindow(membersKind(draft.kind), parentId = draft.entityId)) }
    }

    fun previewDisplay() = launchWork {
        val draft = state.value.local?.display ?: throw TransferException(TransferIssue.NOT_FOUND)
        try {
            val preview = transfer.previewDisplay(draft)
            local(documents.update {
                old -> if (old.display?.operationId != draft.operationId) throw TransferException(TransferIssue.CONFLICT)
                old.copy(display = draft.withPreview(preview))
            })
        } catch (error: Exception) {
            if (error is TransferException && error.issue in setOf(TransferIssue.CONFLICT, TransferIssue.NOT_FOUND)) preserveAfterFailure { record ->
                if (record.display?.operationId != draft.operationId) record else record.copy(display = draft.withPhase(CompanionEditPhase.CONFLICT))
            }
            throw error
        }
    }

    fun submitDisplay() = launchWork {
        val old = state.value.local?.display ?: throw TransferException(TransferIssue.NOT_FOUND)
        ready(TransferCapability.WRITE_DISPLAY_METADATA)
        if (old.phase !in setOf(CompanionEditPhase.PREVIEWED, CompanionEditPhase.UNCERTAIN)) throw TransferException(TransferIssue.CONFLICT)
        val draft = old.withPhase(CompanionEditPhase.SUBMITTING)
        local(documents.update {
            record -> if (record.display?.operationId != draft.operationId) throw TransferException(TransferIssue.CONFLICT)
            record.copy(display = draft)
        })
        try {
            val receipt = transfer.applyDisplay(draft)
            local(documents.update {
                record -> if (record.display?.operationId != draft.operationId) throw TransferException(TransferIssue.CONFLICT)
                record.copy(display = draft.withPhase(CompanionEditPhase.COMPLETED, receipt), lastReceipt = receipt)
            })
            updateState { it.copy(group = null) }
            if (state.value.allowed(TransferCapability.READ_LIBRARY)) performRead(if (draft.kind == TransferDisplayKind.ALBUM) TransferCatalogKind.ALBUMS else TransferCatalogKind.ARTISTS, "", null, previous = false)
        } catch (error: Exception) {
            preserveAfterFailure {
                record -> val actual = record.display
                if (actual?.operationId != draft.operationId || actual.receipt != null) record else record.copy(display = actual.withPhase(if (error is TransferException && error.issue in setOf(TransferIssue.CONFLICT, TransferIssue.NOT_FOUND)) CompanionEditPhase.CONFLICT else CompanionEditPhase.UNCERTAIN))
            }
            throw error
        }
    }

    fun discardDisplayDraft() = launchWork { local(documents.update { it.copy(display = null) }) }

    private fun currentGroupPage(row: TransferCatalogRow.Group): CompanionCachedPage {
        val cached = currentPage(state.value.pageWindow.kind)
        displayKind(cached.page.kind)
        if (cached.page.rows.none { it === row } || row.revision != cached.page.libraryRevision.catalogRevision) throw TransferException(TransferIssue.CONFLICT)
        return cached
    }

    private fun currentPage(kind: TransferCatalogKind): CompanionCachedPage {
        return currentCompanionPage(state.value, kind)
    }

    private fun ready(capability: TransferCapability): TransferFingerprint {
        return readyCompanionTarget(state.value, capability)
    }

    private suspend fun preserveAfterFailure(change: (CompanionLocalState) -> CompanionLocalState) = withContext(NonCancellable) {
        try {
            withTimeout(CompanionLimits.RETIREMENT_WAIT_MS) {
                documents.awaitStopped()
                local(documents.update(change))
            }
        }
        catch (_: Exception) {
            documents.markRecoveryRequired()
            updateState {
                it.copy(issue = TransferIssue.RECOVERY_REQUIRED)
            }
        }
    }

    private fun uncertain(error: Exception): Boolean = error is CancellationException || error !is TransferException || error.issue in setOf(
        TransferIssue.INTERRUPTED, TransferIssue.CLOSED, TransferIssue.EXPIRED, TransferIssue.TRANSPORT_FAILED,
        TransferIssue.RECOVERY_REQUIRED, TransferIssue.STORAGE_UNAVAILABLE,
    )

    private fun recoverDrafts(record: CompanionLocalState): CompanionLocalState = record.copy(
        upload = record.upload?.let { if (it.phase in setOf(CompanionUploadPhase.SENDING, CompanionUploadPhase.VERIFYING, CompanionUploadPhase.STOPPING)) it.withResult(CompanionUploadPhase.UNCERTAIN) else it },
        playlist = record.playlist?.let { if (it.phase == CompanionEditPhase.SUBMITTING) it.withPhase(CompanionEditPhase.UNCERTAIN) else it },
        display = record.display?.let { if (it.phase == CompanionEditPhase.SUBMITTING) it.withPhase(CompanionEditPhase.UNCERTAIN) else it },
    )

    private fun clearCatalog() { updateState { it.copy(pageWindow = emptyWindow(TransferCatalogKind.TRACKS), playlist = null, group = null, selectedTracks = emptySet(), selectedTrackRevision = null, trackSelection = CompanionTrackSelection.NONE) } }
    private fun local(record: CompanionLocalState) { updateState { reconcileCompanionThemeEditor(it.copy(local = record)) } }
    private fun show(error: Exception) {
        val issue = companionVisibleIssue(error)
        updateState { it.copy(issue = issue) }
    }

    private fun launchWork(pickerOwner: PendingPicker? = null, clearIssue: Boolean = true, action: suspend () -> Unit) {
        if (cleared || !viewModelScope.isActive) return
        if (state.value.stopping || work != null || stopWork != null || recoveryWork != null || documents.working.value ||
            picker != null && picker !== pickerOwner ||
            transfer.state.value.phase == CompanionConnectionPhase.RECOVERY_REQUIRED || documents.issue.value == TransferIssue.RECOVERY_REQUIRED) {
            if (pickerOwner == null) show(TransferException(TransferIssue.BUSY))
            return
        }
        updateState { it.copy(busy = true, issue = if (clearIssue) null else it.issue) }
        val generation = viewGeneration
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try { action() }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                coroutineContext.ensureActive()
                if (generation == viewGeneration) show(error)
            }
            catch (_: OutOfMemoryError) {
                coroutineContext.ensureActive()
                if (generation == viewGeneration) show(TransferException(TransferIssue.STORAGE_UNAVAILABLE))
            }
        }
        work = job
        if (pickerOwner != null) {
            check(picker === pickerOwner)
            pickerOwner.uri = null
            picker = null
            publishPickerState()
        }
        // An already cancelled lazy job can complete synchronously while this callback is registered.
        job.invokeOnCompletion {
            if (work === job) {
                work = null
                publishPickerState()
                drainLocalRefresh()
                drainPicker()
            }
        }
        job.start()
    }

    override fun onCleared() {
        cleared = true
        cancelPicker(releaseCallback = true)
        background()
        val retiring = stopWork
        if (retiring == null) controlScope.cancel() else retiring.invokeOnCompletion { controlScope.cancel() }
        super.onCleared()
    }
}

internal fun membersKind(kind: TransferDisplayKind): TransferCatalogKind = if (kind == TransferDisplayKind.ALBUM) TransferCatalogKind.ALBUM_TRACKS else TransferCatalogKind.ARTIST_TRACKS
internal fun displayKind(kind: TransferCatalogKind): TransferDisplayKind = when (kind) {
    TransferCatalogKind.ALBUMS -> TransferDisplayKind.ALBUM
    TransferCatalogKind.ARTISTS -> TransferDisplayKind.ARTIST
    else -> throw TransferException(TransferIssue.INVALID_INPUT)
}
