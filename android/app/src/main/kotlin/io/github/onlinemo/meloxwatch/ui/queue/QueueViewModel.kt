package io.github.onlinemo.meloxwatch.ui.queue

import android.app.Application
import androidx.annotation.MainThread
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkLimits
import io.github.onlinemo.meloxwatch.data.queue.QueueArtistReader
import io.github.onlinemo.meloxwatch.data.queue.QueueStoreException
import io.github.onlinemo.meloxwatch.data.queue.QueueStoreIssue
import io.github.onlinemo.meloxwatch.model.QueueEntry
import io.github.onlinemo.meloxwatch.model.QueueLimits
import io.github.onlinemo.meloxwatch.model.QueueMode
import io.github.onlinemo.meloxwatch.model.QueueMutation
import io.github.onlinemo.meloxwatch.model.QueueMutationRequest
import io.github.onlinemo.meloxwatch.model.QueueRepeatMode
import io.github.onlinemo.meloxwatch.model.QueueSnapshot
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.ui.ProbePaneNavigationCapture
import io.github.onlinemo.meloxwatch.ui.ProbePaneVisit
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

enum class QueueViewerFailure {
    CONFLICT,
    STORAGE_FULL,
    STORAGE_UNAVAILABLE,
    RECOVERY_REQUIRED,
    READ_FAILED,
}

enum class QueueEditAction { MENU, CHOOSE_ENTRY, CHOOSE, REMOVE, MOVE, MODE }
enum class QueueEditMessage { REMOVED, CURRENT_REMOVED_PAUSED, MOVED, MODE_SAVED }
enum class QueueArtistPhase { IDLE, LOADING, READY, FAILED }

/** Editing keeps only one instance and its revision; the queue itself stays in durable rows. */
data class QueueEditDraft(
    val base: QueueSnapshot,
    val operationId: String,
    val action: QueueEditAction,
    val entry: QueueEntry? = null,
    val destinationText: String = "",
    val shuffle: Boolean = base.mode.shuffle,
    val repeat: QueueRepeatMode = base.mode.repeat,
    val limitEnabled: Boolean = base.mode.cycleLimit != null,
    val limitText: String = (base.mode.cycleLimit ?: 2).toString(),
    val submitted: Boolean = false,
) {
    val destinationOrder: Long? get() = destinationText.toLongOrNull()?.takeIf {
        it in 1L..base.entryCount
    }?.minus(1L)
    val mode: QueueMode? get() {
        val limit = if (limitEnabled) limitText.toIntOrNull()?.takeIf { it in 1..99 } ?: return null else null
        return QueueMode(shuffle, repeat, limit)
    }
    val canSubmit: Boolean get() = when (action) {
        QueueEditAction.MENU, QueueEditAction.CHOOSE_ENTRY, QueueEditAction.CHOOSE -> false
        QueueEditAction.MOVE -> destinationOrder != null
        QueueEditAction.MODE -> mode != null
        QueueEditAction.REMOVE -> entry != null
    }

    fun request(): QueueMutationRequest {
        check(canSubmit)
        val edit = when (action) {
            QueueEditAction.REMOVE -> checkNotNull(entry).let {
                QueueMutation.Remove(it.queueEntryId, it.queueEntryId == base.currentEntryId)
            }
            QueueEditAction.MOVE -> QueueMutation.Move(checkNotNull(entry).queueEntryId, checkNotNull(destinationOrder))
            QueueEditAction.MODE -> QueueMutation.SetMode(checkNotNull(mode))
            QueueEditAction.MENU, QueueEditAction.CHOOSE_ENTRY, QueueEditAction.CHOOSE -> error("Choose a queue edit first")
        }
        return QueueMutationRequest(operationId, base.generationId, base.queueRevision, base.currentEntryId, edit)
    }
}

/** snapshot 与 entries 只成对发布；保留一页，不把 UI 窗口当作完整队列。 */
data class QueueViewerState(
    val snapshot: QueueSnapshot? = null,
    val entries: List<QueueEntry> = emptyList(),
    val pageStart: Long = 0L,
    val loading: Boolean = false,
    val failure: QueueViewerFailure? = null,
    val showingPreviousData: Boolean = false,
    val hasLoaded: Boolean = false,
    val editor: QueueEditDraft? = null,
    val editMessage: QueueEditMessage? = null,
    val rowsIdentity: Any? = null,
    val visibleEntryIds: Set<String> = emptySet(),
    val artists: Map<TrackKey, String?> = emptyMap(),
    val artistPhase: QueueArtistPhase = QueueArtistPhase.IDLE,
    val revalidating: Boolean = false,
) {
    val canSelect: Boolean
        get() = hasLoaded && snapshot != null && !loading && !revalidating && failure == null && !showingPreviousData

    val hasPreviousPage: Boolean
        get() = canSelect && pageStart > 0L

    val hasNextPage: Boolean
        get() = canSelect && snapshot != null && snapshot.entryCount - pageStart > entries.size.toLong()

    val editorConflict: Boolean get() = editor?.base?.let { base ->
        val actual = snapshot ?: return@let true
        actual.generationId != base.generationId || actual.queueRevision != base.queueRevision ||
            actual.currentEntryId != base.currentEntryId
    } == true
}

/**
 * 只在队列页可见时观察/查询。失败锁住旧的完整页，明确重载才接受后续快照。
 * 请求身份同时约束分页和观察错误，取消后迟到的结果不能覆盖后来页面。
 */
class QueueViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MeloXApplication
    private val queues = app.queues
    private val artistReader = QueueArtistReader(app.library.database.libraryDao())
    private val mutableUiState = MutableStateFlow(QueueViewerState())
    val uiState: StateFlow<QueueViewerState> = mutableUiState.asStateFlow()

    private var visible = false
    private var drawingReadOwner: Any? = null
    private val reading: Boolean get() = visible || drawingReadOwner != null
    private var readRows = true
    private var editorRetainedOnHidden = false
    private var reloadRequired = false
    private var observationIdentity: Any? = null
    private var requestIdentity: Any? = null
    private var observationJob: Job? = null
    private var pageJob: Job? = null
    private var artistIdentity: Any? = null
    private var artistJob: Job? = null
    private var target: PageTarget? = null
    private data class RetainedRows(val snapshot: QueueSnapshot, val entries: List<QueueEntry>,
        val pageStart: Long, val artists: Map<TrackKey, String?>)
    private var retainedRows: RetainedRows? = null
    private data class BackPaneKey(val action: QueueEditAction?, val entry: String? = null)
    private class BackBinding(val capture: ProbePaneNavigationCapture) { var open = true }
    private var backBinding: BackBinding? = null
    private var pendingBackCapture: Any? = null
    private var visibilityRevision = 0L
    private var backPane = ProbePaneVisit(BackPaneKey(null), Any())
    internal val backPreviewPane: ProbePaneVisit get() {
        val editor = mutableUiState.value.editor
        val key = BackPaneKey(editor?.action, editor?.entry?.queueEntryId)
        if (backPane.key != key) backPane = ProbePaneVisit(key, Any())
        return backPane
    }

    internal fun bindBackPreviewNavigation(capture: ProbePaneNavigationCapture): AutoCloseable {
        backBinding?.open = false
        pendingBackCapture = null
        val binding = BackBinding(capture)
        backBinding = binding
        return AutoCloseable {
            binding.open = false
            if (backBinding === binding) { backBinding = null; pendingBackCapture = null }
        }
    }

    /** Only an explicit editor entry owns this slot; row paging and mutations never capture. */
    private fun presentEditor(draft: QueueEditDraft, clearMessage: Boolean = true, allowed: (QueueViewerState) -> Boolean) {
        val state = mutableUiState.value
        if (!visible || !allowed(state)) return
        val from = backPreviewPane
        val target = ProbePaneVisit(BackPaneKey(draft.action, draft.entry?.queueEntryId), Any())
        val binding = backBinding?.takeIf { it.open }
        if (binding == null || from.key == target.key) {
            mutableUiState.value = state.copy(editor = draft, editMessage = if (clearMessage) null else state.editMessage)
            backPane = target
            return
        }
        if (pendingBackCapture != null) return
        val pending = Any()
        val visibility = visibilityRevision
        pendingBackCapture = pending
        var resumed = false
        val deferred = binding.capture.beforeEnter(from, target, BackPaneKey(null),
            onRejected = { if (pendingBackCapture === pending) pendingBackCapture = null }) {
            if (pendingBackCapture === pending) {
                pendingBackCapture = null
                val actual = mutableUiState.value
                if (backBinding === binding && binding.open && visible && visibilityRevision == visibility &&
                    backPreviewPane == from && actual.editor === state.editor && allowed(actual) &&
                    actual.snapshot?.generationId == draft.base.generationId && actual.snapshot?.queueRevision == draft.base.queueRevision) {
                    resumed = true
                    mutableUiState.value = actual.copy(editor = draft, editMessage = if (clearMessage) null else actual.editMessage)
                    backPane = target
                }
            }
        }
        if (!deferred && pendingBackCapture === pending) {
            pendingBackCapture = null
            if (!resumed && visible && allowed(mutableUiState.value) && backPreviewPane == from &&
                mutableUiState.value.snapshot?.generationId == draft.base.generationId &&
                mutableUiState.value.snapshot?.queueRevision == draft.base.queueRevision) {
                mutableUiState.value = mutableUiState.value.let { it.copy(editor = draft, editMessage = if (clearMessage) null else it.editMessage) }
                backPane = target
            }
        }
    }

    private fun rememberVerifiedRows() {
        val state = mutableUiState.value
        val snapshot = state.snapshot ?: return
        if (!state.hasLoaded || state.loading || state.showingPreviousData || state.failure != null ||
            state.entries.size.toLong() != minOf(QueueLimits.PAGE_SIZE.toLong(), snapshot.entryCount - state.pageStart)) return
        retainedRows = RetainedRows(snapshot, state.entries, state.pageStart, state.artists)
    }

    @MainThread
    fun onVisible(readRows: Boolean = true) {
        if (visible && this.readRows == readRows) return
        visibilityRevision++
        val wasReading = reading
        val previousRows = this.readRows
        if (!readRows && editorRetainedOnHidden) clearEditor(returned = false)
        visible = true
        this.readRows = readRows
        editorRetainedOnHidden = false
        if (!wasReading || previousRows != readRows) startObserving()
    }

    /** 仅视口交集取得本地有界读取；不放行编辑、手动分页或图片可见键。 */
    @MainThread
    fun acquireDrawingRead(): AutoCloseable {
        val wasReading = reading
        val previousRows = readRows
        val owner = Any()
        drawingReadOwner = owner
        if (!visible && (!wasReading || !previousRows)) {
            readRows = true
            startObserving()
        }
        return AutoCloseable {
            if (drawingReadOwner === owner) cancelDrawingReads()
        }
    }

    /** 窗口隐藏同步撤销读取；旧视口的晚到关闭不能撤销后继租约。 */
    @MainThread
    fun cancelDrawingReads() {
        if (drawingReadOwner == null) return
        drawingReadOwner = null
        if (!visible) {
            rememberVerifiedRows()
            cancelReads()
            mutableUiState.value = mutableUiState.value.copy(loading = false)
        }
    }

    /** A media replacement on the same visible route retains its draft and original CAS base. */
    @MainThread
    fun onHidden(preserveEditor: Boolean = false) {
        visibilityRevision++
        pendingBackCapture = null
        rememberVerifiedRows()
        visible = false
        if (!reading) cancelReads()
        mutableUiState.value = mutableUiState.value.let { state ->
            editorRetainedOnHidden = preserveEditor && state.editor != null
            state.copy(loading = state.loading && reading, editor = state.editor.takeIf { preserveEditor })
        }
    }

    /** The host reports laid-out keys, with the exact published page token; prefetch grants no artwork work. */
    @MainThread
    fun setVisibleItemKeys(rowsIdentity: Any?, keys: List<Any>) {
        val state = mutableUiState.value
        if (!visible || !readRows || !state.canSelect || rowsIdentity == null || state.rowsIdentity !== rowsIdentity) return
        val rowKeys = state.entries.associate { "queue:entry:${it.queueEntryId}" to it.queueEntryId }
        val ids = keys.asSequence().take(QueueLimits.PAGE_SIZE).filterIsInstance<String>().mapNotNull { rowKeys[it] }
            .distinct().take(ArtworkLimits.VISIBLE_REFRESH_ITEMS).toSet()
        if (ids != state.visibleEntryIds) mutableUiState.value = state.copy(visibleEntryIds = ids)
    }

    @MainThread
    fun previousPage() {
        val state = mutableUiState.value
        if (!visible || !state.hasPreviousPage) return
        loadPage(state.snapshot, maxOf(0L, state.pageStart - QueueLimits.PAGE_SIZE))
    }

    @MainThread
    fun nextPage() {
        val state = mutableUiState.value
        if (!visible || !state.hasNextPage) return
        // hasNextPage 保证和小于完整 Long 数量，包括 Long.MAX_VALUE 的末页。
        loadPage(state.snapshot, state.pageStart + state.entries.size.toLong())
    }

    @MainThread
    fun retry() {
        if (!visible || mutableUiState.value.loading) return
        pendingBackCapture = null
        reloadRequired = false
        mutableUiState.value = mutableUiState.value.copy(failure = null, editor = null)
        startObserving()
    }

    fun locateCurrent() {
        val state = mutableUiState.value
        if (visible && state.canSelect) loadPage(state.snapshot, currentSegment(state.snapshot))
    }

    fun beginQueueControls() {
        val state = mutableUiState.value
        val base = state.snapshot ?: return
        if (!visible || !state.canSelect || state.editor != null) return
        presentEditor(QueueEditDraft(base, "queue:" + UUID.randomUUID(), QueueEditAction.MENU)) {
            it.canSelect && it.editor == null
        }
    }

    /** 管理选择只保留一个实例草稿；迟到的菜单/行回调不能重新进入已退出的任务。 */
    fun beginEntryManagement() {
        if (!readRows) return
        val state = mutableUiState.value
        val base = state.snapshot ?: return
        if (!visible || !state.canSelect || state.editorConflict || state.editor?.action != QueueEditAction.MENU) return
        presentEditor(QueueEditDraft(base, "queue:" + UUID.randomUUID(), QueueEditAction.CHOOSE_ENTRY)) {
            readRows && it.canSelect && !it.editorConflict && it.editor?.action == QueueEditAction.MENU
        }
    }

    fun beginEntryEdit(entry: QueueEntry) {
        if (!readRows) return
        val state = mutableUiState.value
        val base = state.snapshot ?: return
        if (!visible || !state.canSelect || state.editorConflict ||
            state.editor?.action != QueueEditAction.CHOOSE_ENTRY || state.entries.none { it == entry }
        ) return
        presentEditor(QueueEditDraft(
            base, "queue:" + UUID.randomUUID(), QueueEditAction.CHOOSE, entry,
            destinationText = (entry.playbackOrder + 1L).toString(),
        )) { readRows && it.canSelect && !it.editorConflict && it.editor?.action == QueueEditAction.CHOOSE_ENTRY && it.entries.any { row -> row == entry } }
    }

    fun chooseEntryAction(action: QueueEditAction) {
        if (action != QueueEditAction.REMOVE && action != QueueEditAction.MOVE) return
        val state = mutableUiState.value
        val draft = state.editor ?: return
        if (draft.entry == null) return
        if (!state.canSelect || draft.submitted) {
            editDraft { it.copy(action = action) }
            return
        }
        presentEditor(draft.copy(action = action), clearMessage = false) { it.canSelect && it.editor === draft }
    }

    fun beginModeEdit() {
        val state = mutableUiState.value
        val base = state.snapshot ?: return
        if (!visible || !state.canSelect || state.editorConflict || state.editor?.action != QueueEditAction.MENU) return
        presentEditor(QueueEditDraft(base, "queue:" + UUID.randomUUID(), QueueEditAction.MODE)) {
            it.canSelect && !it.editorConflict && it.editor?.action == QueueEditAction.MENU
        }
    }

    fun setDestination(value: String) {
        if (value.length <= 19 && value.all { it in '0'..'9' }) editDraft { it.copy(destinationText = value) }
    }

    fun stepDestination(delta: Int) {
        val draft = mutableUiState.value.editor ?: return
        val current = draft.destinationText.toLongOrNull()?.takeIf { it in 1L..draft.base.entryCount } ?: return
        val next = when {
            delta < 0 && current > 1L -> current - 1L
            delta > 0 && current < draft.base.entryCount -> current + 1L
            else -> return
        }
        setDestination(next.toString())
    }

    fun setShuffle(value: Boolean) = editDraft { it.copy(shuffle = value) }
    fun setRepeat(value: QueueRepeatMode) = editDraft { it.copy(repeat = value) }
    fun setCycleLimitEnabled(value: Boolean) = editDraft { it.copy(limitEnabled = value) }
    fun setCycleLimitText(value: String) {
        if (value.length <= 2 && value.all { it in '0'..'9' }) editDraft { it.copy(limitText = value) }
    }

    fun cancelEdit() {
        clearEditor(returned = true)
    }

    private fun clearEditor(returned: Boolean) {
        pendingBackCapture = null
        val from = backPreviewPane
        editorRetainedOnHidden = false
        mutableUiState.value = mutableUiState.value.copy(editor = null)
        if (returned && from.key != backPreviewPane.key)
            backBinding?.takeIf { it.open }?.capture?.returned(from, backPreviewPane)
    }

    /** Route/window producers may hide the retained draft before a replacement page is bound. */
    @MainThread
    fun discardRetiredEditor() {
        if (editorRetainedOnHidden) clearEditor(returned = false)
    }

    fun submitEdit(onSubmit: (QueueMutationRequest) -> Unit) {
        val state = mutableUiState.value
        val draft = state.editor ?: return
        if (visible && state.canSelect && !state.editorConflict && draft.canSubmit) {
            mutableUiState.value = state.copy(editor = draft.copy(submitted = true))
            onSubmit(draft.request())
        }
    }

    fun finishEdit(operationId: String) {
        val state = mutableUiState.value
        val draft = state.editor?.takeIf { it.operationId == operationId } ?: return
        val message = when (draft.action) {
            QueueEditAction.REMOVE -> if (draft.entry?.queueEntryId == draft.base.currentEntryId)
                QueueEditMessage.CURRENT_REMOVED_PAUSED else QueueEditMessage.REMOVED
            QueueEditAction.MOVE -> QueueEditMessage.MOVED
            QueueEditAction.MODE -> QueueEditMessage.MODE_SAVED
            QueueEditAction.MENU, QueueEditAction.CHOOSE_ENTRY, QueueEditAction.CHOOSE -> return
        }
        mutableUiState.value = state.copy(editor = null, editMessage = message)
    }

    fun acknowledgeModeMessage(generationId: String?, queueRevision: Long?) {
        val state = mutableUiState.value
        if (state.editMessage == QueueEditMessage.MODE_SAVED && state.snapshot?.generationId == generationId &&
            state.snapshot?.queueRevision == queueRevision) mutableUiState.value = state.copy(editMessage = null)
    }

    private fun editDraft(change: (QueueEditDraft) -> QueueEditDraft) {
        if (!visible) return
        mutableUiState.value = mutableUiState.value.let { state -> state.copy(editor = state.editor?.let { draft ->
            val changed = change(draft)
            if (changed == draft) draft else changed.copy(
                operationId = if (draft.submitted) "queue:" + UUID.randomUUID() else draft.operationId,
                submitted = false,
            )
        }) }
    }

    private fun startObserving() {
        rememberVerifiedRows()
        cancelReads()
        val identity = Any()
        observationIdentity = identity
        if (!reloadRequired) {
            mutableUiState.value = mutableUiState.value.let { state ->
                // Retain the drawn rows, but their old summary cannot admit an edit after a hidden interval.
                state.copy(loading = state.loading || !state.hasLoaded, revalidating = true)
            }
        }
        observationJob = viewModelScope.launch {
            try {
                app.requireBackupStorageReady()
                queues.snapshots().collect { snapshot ->
                    if (ownsObservation(identity) && !reloadRequired) {
                        val state = mutableUiState.value
                        if (!readRows) {
                            // 菜单只观察摘要；最后校验的有界窗口单独保存，菜单不暴露行或启动图片工作。
                            if (retainedRows?.let { sameRows(it.snapshot, snapshot) } == false) retainedRows = null
                            mutableUiState.value = state.copy(snapshot = snapshot, entries = emptyList(),
                                loading = false, revalidating = false, showingPreviousData = false, hasLoaded = true,
                                rowsIdentity = null, visibleEntryIds = emptySet(), artists = emptyMap(),
                                artistPhase = QueueArtistPhase.IDLE)
                            return@collect
                        }
                        val retained = retainedRows?.takeIf { sameRows(it.snapshot, snapshot) }
                        if (target == null && !state.showingPreviousData && state.entries.isEmpty() &&
                            retained != null && retained.entries.isNotEmpty()) {
                            val identity = Any()
                            mutableUiState.value = state.copy(snapshot = snapshot, entries = retained.entries,
                                pageStart = retained.pageStart, loading = false, revalidating = false, showingPreviousData = false,
                                hasLoaded = true, rowsIdentity = identity, artists = retained.artists)
                            loadArtists(identity, retained.entries)
                            return@collect
                        }
                        val pending = target
                        if (state.hasLoaded && !state.loading && !state.showingPreviousData && pending == null &&
                            sameRows(state.snapshot, snapshot) && state.entries.size.toLong() ==
                            minOf(QueueLimits.PAGE_SIZE.toLong(), (snapshot?.entryCount ?: 0L) - state.pageStart)
                        ) {
                            // 同一窗口重获可见性或检查点更新只校验摘要，不重入整页读取/滚动重置。
                            val rowIdentity = state.rowsIdentity ?: Any()
                            mutableUiState.value = state.copy(snapshot = snapshot, revalidating = false, showingPreviousData = false,
                                rowsIdentity = rowIdentity)
                            if (state.rowsIdentity == null) loadArtists(rowIdentity, state.entries)
                            return@collect
                        }
                        val start = when {
                            pending != null && pending.generationId == snapshot?.generationId -> pending.pageStart
                            state.hasLoaded && state.snapshot?.generationId == snapshot?.generationId -> state.pageStart
                            else -> currentSegment(snapshot)
                        }
                        loadPage(snapshot, start)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (ownsObservation(identity)) fail(error)
            }
        }
    }

    private fun loadPage(snapshot: QueueSnapshot?, requestedStart: Long) {
        if (!reading || !readRows || reloadRequired) return
        val start = boundedStart(requestedStart, snapshot?.entryCount ?: 0L)
        val identity = Any()
        requestIdentity = identity
        pageJob?.cancel()
        cancelArtistRead()
        target = PageTarget(snapshot?.generationId, start)
        mutableUiState.value = mutableUiState.value.let { state ->
            state.copy(loading = true, showingPreviousData = state.hasLoaded)
        }
        pageJob = viewModelScope.launch {
            try {
                val entries = if (snapshot == null || snapshot.entryCount == 0L) {
                    emptyList()
                } else {
                    queues.page(snapshot.generationId, start, QueueLimits.PAGE_SIZE)
                }
                val verified = queues.snapshot()
                // 行属于冻结代次；独立 checkpoint 可更新，但不能把新代次与旧行拼在一起。
                if (!sameRows(snapshot, verified)) throw QueueStoreException(QueueStoreIssue.CONFLICT)
                verifyPage(verified, entries, start)
                if (ownsRequest(identity)) {
                    target = null
                    val previousState = mutableUiState.value
                    mutableUiState.value = QueueViewerState(
                        snapshot = verified,
                        entries = entries,
                        pageStart = start,
                        hasLoaded = true,
                        editor = previousState.editor,
                        editMessage = previousState.editMessage,
                        rowsIdentity = identity,
                        artistPhase = QueueArtistPhase.LOADING,
                    )
                    loadArtists(identity, entries)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (ownsRequest(identity)) fail(error)
            }
        }
    }

    private fun fail(error: Exception) {
        reloadRequired = true
        requestIdentity = null
        pageJob?.cancel()
        cancelArtistRead()
        target = null
        val failure = when ((error as? QueueStoreException)?.issue) {
            QueueStoreIssue.CONFLICT, QueueStoreIssue.SOURCE_CHANGED -> QueueViewerFailure.CONFLICT
            QueueStoreIssue.STORAGE_FULL -> QueueViewerFailure.STORAGE_FULL
            QueueStoreIssue.STORAGE_UNAVAILABLE -> QueueViewerFailure.STORAGE_UNAVAILABLE
            QueueStoreIssue.RECOVERY_REQUIRED, QueueStoreIssue.INCOMPLETE -> QueueViewerFailure.RECOVERY_REQUIRED
            else -> QueueViewerFailure.READ_FAILED
        }
        mutableUiState.value = mutableUiState.value.let { state ->
            state.copy(loading = false, revalidating = false, failure = failure, showingPreviousData = state.hasLoaded)
        }
    }

    private fun cancelReads() {
        observationIdentity = null
        requestIdentity = null
        observationJob?.cancel()
        pageJob?.cancel()
        cancelArtistRead()
        observationJob = null
        pageJob = null
        target = null
    }

    private fun loadArtists(rowsIdentity: Any, entries: List<QueueEntry>) {
        val identity = Any()
        artistIdentity = identity
        artistJob = viewModelScope.launch {
            try {
                val artists = artistReader.read(entries)
                if (ownsArtistRead(identity, rowsIdentity)) {
                    mutableUiState.value = mutableUiState.value.copy(artists = artists, artistPhase = QueueArtistPhase.READY)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (ownsArtistRead(identity, rowsIdentity)) {
                    mutableUiState.value = mutableUiState.value.copy(artists = emptyMap(), artistPhase = QueueArtistPhase.FAILED)
                }
            }
        }
    }

    private fun cancelArtistRead() {
        artistIdentity = null
        artistJob?.cancel()
        artistJob = null
        mutableUiState.value = mutableUiState.value.let { state ->
            state.copy(rowsIdentity = null, visibleEntryIds = emptySet(),
                artistPhase = if (state.artistPhase == QueueArtistPhase.LOADING) QueueArtistPhase.IDLE else state.artistPhase)
        }
    }

    private fun ownsArtistRead(identity: Any, rowsIdentity: Any): Boolean =
        reading && !reloadRequired && artistIdentity === identity && mutableUiState.value.rowsIdentity === rowsIdentity

    private fun ownsObservation(identity: Any): Boolean = reading && observationIdentity === identity

    private fun ownsRequest(identity: Any): Boolean = reading && requestIdentity === identity && !reloadRequired

    private fun currentSegment(snapshot: QueueSnapshot?): Long =
        ((snapshot?.currentPlaybackOrder ?: 0L) / QueueLimits.PAGE_SIZE) * QueueLimits.PAGE_SIZE

    private fun boundedStart(requestedStart: Long, count: Long): Long {
        if (count == 0L) return 0L
        val lastPage = ((count - 1L) / QueueLimits.PAGE_SIZE) * QueueLimits.PAGE_SIZE
        return requestedStart.coerceIn(0L, lastPage)
    }

    private fun sameRows(expected: QueueSnapshot?, actual: QueueSnapshot?): Boolean {
        if (expected == null || actual == null) return expected == actual
        return expected.generationId == actual.generationId && expected.queueRevision == actual.queueRevision &&
            expected.view == actual.view && expected.mode == actual.mode &&
            expected.schemaVersion == actual.schemaVersion
    }

    override fun onCleared() {
        backBinding?.open = false
        backBinding = null
        pendingBackCapture = null
        super.onCleared()
    }

    private fun verifyPage(snapshot: QueueSnapshot?, entries: List<QueueEntry>, start: Long) {
        val remaining = (snapshot?.entryCount ?: 0L) - start
        val expectedSize = minOf(QueueLimits.PAGE_SIZE.toLong(), remaining)
        if (remaining < 0L || entries.size.toLong() != expectedSize) {
            throw QueueStoreException(QueueStoreIssue.RECOVERY_REQUIRED)
        }
        val ids = HashSet<String>()
        entries.forEachIndexed { index, entry ->
            if (entry.playbackOrder != start + index.toLong() || !ids.add(entry.queueEntryId)) {
                throw QueueStoreException(QueueStoreIssue.RECOVERY_REQUIRED)
            }
        }
    }

    private data class PageTarget(val generationId: String?, val pageStart: Long)
}
