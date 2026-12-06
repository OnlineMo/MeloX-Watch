package io.github.onlinemo.meloxwatch.ui.fileoperations

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.data.fileoperations.AudioTagField
import io.github.onlinemo.meloxwatch.data.fileoperations.AudioTagPatch
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationCommand
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationConfirmation
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationDestination
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationException
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationIssue
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationItem
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationKind
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationPhase
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationPreview
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationProgress
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationRecord
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationsState
import io.github.onlinemo.meloxwatch.data.fileoperations.FileRecoveryAction
import io.github.onlinemo.meloxwatch.data.fileoperations.FileRecoveryConfirmation
import io.github.onlinemo.meloxwatch.data.fileoperations.FileSelectedTrack
import io.github.onlinemo.meloxwatch.data.fileoperations.FileSelectionDraft
import io.github.onlinemo.meloxwatch.data.fileoperations.FileSelectionPage
import io.github.onlinemo.meloxwatch.data.fileoperations.FileSelectionPageSource
import io.github.onlinemo.meloxwatch.data.fileoperations.FileSelectionToken
import io.github.onlinemo.meloxwatch.data.fileoperations.FileTagDifference
import io.github.onlinemo.meloxwatch.data.fileoperations.FileIgnoredPage
import io.github.onlinemo.meloxwatch.data.library.LibrarySource
import io.github.onlinemo.meloxwatch.data.library.LibrarySourcePage
import io.github.onlinemo.meloxwatch.data.library.LibraryCursor
import io.github.onlinemo.meloxwatch.data.library.LibraryPage
import io.github.onlinemo.meloxwatch.data.library.LibraryException
import io.github.onlinemo.meloxwatch.data.library.LibraryIssue
import io.github.onlinemo.meloxwatch.data.library.LibraryTrack
import io.github.onlinemo.meloxwatch.data.library.LibraryViewToken
import io.github.onlinemo.meloxwatch.data.local.LocalSourceKind
import io.github.onlinemo.meloxwatch.data.local.LocalProviderIo
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistCatalogPage
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistCatalogView
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistCommit
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistException
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistIssue
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistKind
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistMutation
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistMutationRequest
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistSnapshot
import io.github.onlinemo.meloxwatch.model.TrackKey
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

data class LibraryBatchAddIntent(val draft: FileSelectionDraft, val request: PlaylistMutationRequest)
data class LibraryBatchAddResult(val operationId: String, val commit: PlaylistCommit)
data class LibraryBatchFileIntent(val draft: FileSelectionDraft, val operationId: String, val kind: FileOperationKind) {
    init { require(kind == FileOperationKind.REMOVE_FROM_INDEX || kind == FileOperationKind.DELETE_ORIGINAL) }
}
data class LibraryBatchFileResult(val operationId: String, val kind: FileOperationKind, val completed: Long)
enum class LibraryBatchNotice { EMPTY_SELECTION, CHOOSE_TARGET, READ_ONLY_TARGET }
data class LibraryBatchMessage(val id: String, val notice: LibraryBatchNotice)
data class LibraryBatchState(
    val origin: LibraryViewToken,
    val draft: FileSelectionDraft,
    val fileKind: FileOperationKind? = null,
    val catalog: PlaylistCatalogView? = null,
    val targets: PlaylistCatalogPage? = null,
    val targetsFirstPage: Boolean = true,
    val tracks: LibraryPage? = null,
    val pageStart: Long = 0L,
    val target: PlaylistSnapshot? = null,
    val intent: LibraryBatchAddIntent? = null,
    val fileIntent: LibraryBatchFileIntent? = null,
    val wholeFileAccepted: Boolean = false,
    val playbackClosedAccepted: Boolean = false,
    val commit: PlaylistCommit? = null,
    val issue: PlaylistIssue? = null,
    val closeRequired: Boolean = false,
) {
    val frozen: Boolean get() = intent != null || fileIntent != null
}

enum class FileEditorKind { TAGS, RENAME, MOVE }
data class FileEditor(
    val kind: FileEditorKind,
    val track: FileSelectedTrack?,
    val viewRevision: Long,
    val beforeTags: Map<AudioTagField, String> = emptyMap(),
    val tags: Map<AudioTagField, String> = emptyMap(),
    val oldName: String = "",
    val name: String = "",
    val destination: LibrarySource? = null,
)

data class FileTrackOperation(
    val ownerId: String,
    val track: FileSelectedTrack,
    val title: String,
    val viewRevision: Long,
    val kind: FileOperationKind,
    val readEpoch: Any?,
    val operationId: String? = null,
    val wholeFileAccepted: Boolean = false,
    val playbackClosedAccepted: Boolean = false,
    val closeRequired: Boolean = false,
)
data class FileTrackRefresh(val operationId: String, val trackKey: TrackKey, val returnToBrowse: Boolean)
data class FileTagReadMessage(val id: String, val fieldCount: Int)
data class FileOperationsUiState(
    val runtime: FileOperationsState = FileOperationsState.Loading,
    val draft: FileSelectionDraft? = null,
    val visibleSelected: Set<TrackKey> = emptySet(),
    val editor: FileEditor? = null,
    val destinations: LibrarySourcePage? = null,
    val preview: FileOperationPreview? = null,
    val kind: FileOperationKind? = null,
    val retrying: Boolean = false,
    val tagDifferences: List<FileTagDifference> = emptyList(),
    val progress: FileOperationProgress? = null,
    val items: List<FileOperationItem> = emptyList(),
    val pending: List<FileOperationRecord> = emptyList(),
    val ignored: FileIgnoredPage? = null,
    val recovery: FileRecoveryConfirmation? = null,
    val working: Boolean = false,
    val stopping: Boolean = false,
    val issue: FileOperationIssue? = null,
    val batch: LibraryBatchState? = null,
    val batchAddResult: LibraryBatchAddResult? = null,
    val batchFileResult: LibraryBatchFileResult? = null,
    val batchRefreshOperationId: String? = null,
    val batchMessage: LibraryBatchMessage? = null,
    val selectionCleanup: Boolean = false,
    val single: FileTrackOperation? = null,
    val singleRefresh: FileTrackRefresh? = null,
    val tagWritable: Boolean? = null,
    val tagDiscExpanded: Boolean = false,
    val tagReadMessage: FileTagReadMessage? = null,
    val relatedLyricsAccepted: Boolean = false,
) {
    val busy: Boolean get() = working || selectionCleanup
    val canBeginBatch: Boolean get() = !busy && batch == null && single == null && draft == null && preview == null && editor == null && recovery == null
    val singleStage: String get() = when {
        recovery != null -> "recovery"
        preview != null -> "preview:${preview.binding}"
        progress != null -> "result"
        editor != null -> "editor"
        else -> "reading"
    }
}

/** ViewModel 仅持显式草稿与命令；重建读取私有日志，不重放操作。 */
class FileOperationsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MeloXApplication
    private val mutableState = MutableStateFlow(FileOperationsUiState())
    val state = mutableState.asStateFlow()
    private var command: Job? = null
    private var observers: Job? = null
    private var visible = false
    private var visibleKeys: List<TrackKey> = emptyList()
    private var visibilityEpoch = 0L
    private var selectionCleanup: Job? = null
    private var retirementRequired = false
    private var membershipPending = false

    fun setVisible(value: Boolean, preserveSystemConfirmation: Boolean = false) {
        if (!value && !preserveSystemConfirmation) app.fileOperations.systemDeletion.retire()
        if (visible == value) return
        visible = value
        visibilityEpoch += 1L
        observers?.cancel()
        observers = null
        if (value) {
            observers = viewModelScope.launch {
                launch { app.fileOperations.state.collect { status -> mutableState.update { it.copy(runtime = status) } } }
                launch { app.fileOperations.progress.collect { progress ->
                    if (progress?.operationId == mutableState.value.progress?.operationId) mutableState.update { it.copy(progress = progress) }
                } }
                try { app.fileOperations.initialize() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { publish(failure) }
            }
        } else {
            if (!preserveSystemConfirmation) cancel()
            mutableState.update { it.copy(editor = if (preserveSystemConfirmation) it.editor else null,
                recovery = if (preserveSystemConfirmation) it.recovery else null,
                visibleSelected = if (preserveSystemConfirmation) it.visibleSelected else emptySet()) }
            if (!preserveSystemConfirmation) retireSelections()
        }
    }

    /** Batch navigation retains the Library view and owns a separate exact selection lease. */
    fun beginBatchAdd(origin: LibraryViewToken) = beginBatch(origin, null)

    fun beginBatchFiles(origin: LibraryViewToken, kind: FileOperationKind) {
        require(kind == FileOperationKind.REMOVE_FROM_INDEX || kind == FileOperationKind.DELETE_ORIGINAL)
        beginBatch(origin, kind)
    }

    private fun beginBatch(origin: LibraryViewToken, fileKind: FileOperationKind?) {
        val current = mutableState.value
        if (!current.canBeginBatch) return
        val epoch = visibilityEpoch
        run {
            var opened: FileSelectionDraft? = null
            try {
                val draft = app.fileOperations.openSelectionDraft(origin.viewId)
                opened = draft
                if (!visible || visibilityEpoch != epoch || draft.view.revision != origin.revision || draft.view.totalCount != origin.totalCount) {
                    throw FileOperationException(FileOperationIssue.SOURCE_CHANGED)
                }
                mutableState.update { it.copy(batch = LibraryBatchState(origin, draft, fileKind), visibleSelected = emptySet(),
                    progress = null, items = emptyList(), kind = null, retrying = false) }
                opened = null
                if (fileKind == null) loadBatchTargets(first = true)
                loadBatchTracks(null, 0L)
                refreshMembership()
            } finally {
                opened?.let { draft -> withContext(NonCancellable) { app.fileOperations.closeSelectionDraft(draft) } }
            }
        }
    }

    fun firstBatchTargets() = run {
        val batch = mutableState.value.batch ?: return@run
        if (batch.frozen || batch.fileKind != null) return@run
        if (batch.issue == PlaylistIssue.VIEW_EXPIRED) {
            batch.catalog?.let { catalog -> withTimeout(2_500L) { app.playlists.closeView(catalog.viewId) } }
            mutableState.update { state ->
                val owned = state.batch
                if (owned != null && owned.draft.draftId == batch.draft.draftId)
                    state.copy(batch = owned.copy(catalog = null, targets = null, target = null, issue = null)) else state
            }
        }
        loadBatchTargets(first = true)
        if (mutableState.value.batch?.tracks == null) { loadBatchTracks(null, 0L); refreshMembership() }
    }
    fun nextBatchTargets() = run { loadBatchTargets(first = false) }

    fun nextBatchTracks() = run {
        val batch = mutableState.value.batch ?: return@run
        if (batch.frozen) return@run
        val page = batch.tracks ?: return@run
        val after = page.nextCursor ?: return@run
        loadBatchTracks(after, batch.pageStart + page.tracks.size)
        refreshMembership()
    }
    fun previousBatchTracks() = run {
        val batch = mutableState.value.batch ?: return@run
        if (batch.frozen) return@run
        val before = batch.tracks?.previousCursor ?: return@run
        loadBatchTracks(before, (batch.pageStart - 100L).coerceAtLeast(0L), backwards = true)
        refreshMembership()
    }

    private suspend fun loadBatchTracks(cursor: LibraryCursor?, start: Long, backwards: Boolean = false) {
        val batch = mutableState.value.batch ?: return
        val epoch = visibilityEpoch
        val page = if (backwards) app.fileOperations.selectionDraftPage(batch.draft, before = cursor)
            else app.fileOperations.selectionDraftPage(batch.draft, after = cursor)
        if (visible && visibilityEpoch == epoch) mutableState.update { state ->
            val owned = state.batch
            if (owned != null && owned.draft == batch.draft) state.copy(batch = owned.copy(tracks = page, pageStart = start)) else state
        }
    }

    private suspend fun loadBatchTargets(first: Boolean) {
        val batch = mutableState.value.batch ?: return
        if (batch.frozen || batch.fileKind != null) return
        var catalog = batch.catalog
        if (catalog == null) {
            app.playlists.initialize()
            withContext(NonCancellable) {
                catalog = app.playlists.openCatalogView()
                mutableState.update { state ->
                    val owned = state.batch
                    if (owned != null && owned.draft.draftId == batch.draft.draftId) state.copy(batch = owned.copy(catalog = catalog)) else state
                }
            }
        }
        val after = if (first) null else batch.targets?.nextCursor ?: return
        val page = app.playlists.catalogPage(checkNotNull(catalog), after)
        mutableState.update { state ->
            val current = state.batch
            if (current == null || current.draft.draftId != batch.draft.draftId || current.frozen) state
            else state.copy(batch = current.copy(targets = page, targetsFirstPage = first,
                target = current.target ?: page.playlists.firstOrNull { it.kind == PlaylistKind.ORDINARY }, issue = null))
        }
    }

    fun chooseBatchTarget(target: PlaylistSnapshot) {
        val state = mutableState.value
        val batch = state.batch ?: return
        if (!visible || state.busy || retirementRequired || batch.frozen || batch.fileKind != null || target.kind != PlaylistKind.ORDINARY ||
            batch.targets?.playlists?.none { it == target } != false) return
        mutableState.update { it.copy(batch = batch.copy(target = target, issue = null)) }
    }

    fun executeBatchAdd() {
        val state = mutableState.value
        val batch = state.batch ?: return
        if (!visible || state.busy || batch.fileKind != null) return
        if (retirementRequired || batch.closeRequired) { closeBatchSelection(); return }
        val notice = when {
            batch.intent != null -> null
            batch.draft.selectedCount == 0L -> LibraryBatchNotice.EMPTY_SELECTION
            batch.target == null -> LibraryBatchNotice.CHOOSE_TARGET
            batch.target.kind != PlaylistKind.ORDINARY -> LibraryBatchNotice.READ_ONLY_TARGET
            else -> null
        }
        if (notice != null) {
            mutableState.update { it.copy(batchMessage = LibraryBatchMessage(UUID.randomUUID().toString(), notice),
                batchAddResult = null, batchFileResult = null) }
            return
        }
        performBatchAdd()
    }

    private fun performBatchAdd() = run {
        val batch = mutableState.value.batch ?: return@run
        if (batch.commit != null) { finishBatchAdd(); return@run }
        val intent = batch.intent ?: kotlin.run {
            val target = batch.target ?: throw PlaylistException(PlaylistIssue.INVALID_INPUT)
            if (batch.draft.selectedCount == 0L || target.kind != PlaylistKind.ORDINARY) throw PlaylistException(PlaylistIssue.INVALID_INPUT)
            val input = LibraryBatchPlaylistSource(batch.draft, app.fileOperations::selectionProducer).input
            LibraryBatchAddIntent(batch.draft, PlaylistMutationRequest(UUID.randomUUID().toString(), target.playlistId,
                target.revision, PlaylistMutation.Add(input)))
        }
        if (intent.draft != batch.draft) throw PlaylistException(PlaylistIssue.SOURCE_CHANGED)
        mutableState.update { it.copy(batch = batch.copy(intent = intent, issue = null)) }
        val source = LibraryBatchPlaylistSource(intent.draft, app.fileOperations::selectionProducer)
        try {
            val commit = app.playlists.apply(intent.request, source)
            mutableState.update { state ->
                val owned = state.batch
                if (owned != null && owned.draft.draftId == intent.draft.draftId) state.copy(batch = owned.copy(commit = commit)) else state
            }
        } finally { source.close() }
        finishBatchAdd()
    }

    private suspend fun finishBatchAdd() {
        val batch = mutableState.value.batch ?: return
        val commit = batch.commit ?: return
        val epoch = visibilityEpoch
        closeBatch(batch.draft.draftId)
        if (visible && visibilityEpoch == epoch) {
            val operationId = checkNotNull(batch.intent).request.operationId
            mutableState.update { it.copy(batchAddResult = LibraryBatchAddResult(operationId, commit), batchMessage = null,
                batchFileResult = null) }
        }
    }

    /** 动作、完整草稿和操作身份一并冻结，失败准备也不能把同一票据换成另一批对象。 */
    fun prepareBatchFiles() {
        val state = mutableState.value
        val batch = state.batch ?: return
        val kind = batch.fileKind ?: return
        if (!visible || state.busy) return
        if (retirementRequired || batch.closeRequired) { closeBatchSelection(); return }
        if (batch.draft.selectedCount == 0L) {
            mutableState.update { it.copy(batchMessage = LibraryBatchMessage(UUID.randomUUID().toString(),
                LibraryBatchNotice.EMPTY_SELECTION), batchAddResult = null, batchFileResult = null) }
            return
        }
        run {
            val intent = batch.fileIntent ?: LibraryBatchFileIntent(batch.draft, UUID.randomUUID().toString(), kind)
            if (intent.draft != batch.draft || intent.kind != kind) throw FileOperationException(FileOperationIssue.SOURCE_CHANGED)
            mutableState.update { state -> state.copy(batch = state.batch?.copy(fileIntent = intent)) }
            try {
                val preview = app.fileOperations.prepare(intent.operationId, intent.draft.selection, command(intent.kind),
                    app.fileOperations.selectionProducer(intent.draft))
                publishPreview(preview)
            } catch (failure: Throwable) {
                projectOperationFailure(intent.operationId, failure, closePrepared = true)
                throw failure
            }
        }
    }

    fun acceptBatchWholeFile(value: Boolean) = updateBatchAcceptance(whole = value)
    fun acceptBatchPlaybackClose(value: Boolean) = updateBatchAcceptance(playback = value)
    private fun updateBatchAcceptance(whole: Boolean? = null, playback: Boolean? = null) {
        val state = mutableState.value
        val batch = state.batch ?: return
        val preview = state.preview ?: return
        val intent = batch.fileIntent ?: return
        if (!visible || state.busy || intent.operationId != preview.operationId || intent.kind != preview.kind) return
        mutableState.update { it.copy(batch = batch.copy(wholeFileAccepted = whole ?: batch.wholeFileAccepted,
            playbackClosedAccepted = playback ?: batch.playbackClosedAccepted)) }
    }

    private suspend fun finishBatchFiles(progress: FileOperationProgress) {
        val batch = mutableState.value.batch ?: return
        val intent = batch.fileIntent ?: return
        if (intent.operationId != progress.operationId || progress.phase != FileOperationPhase.COMPLETED) return
        val epoch = visibilityEpoch
        try { closeBatch(batch.draft.draftId) }
        catch (failure: Exception) {
            mutableState.update { state -> state.copy(batch = state.batch?.copy(closeRequired = true)) }
            throw failure
        }
        if (visible && visibilityEpoch == epoch) mutableState.update { it.copy(
            batchFileResult = LibraryBatchFileResult(intent.operationId, intent.kind, progress.completed),
            batchAddResult = null, batchMessage = null) }
    }

    fun acknowledgeBatchAddResult(operationId: String) {
        mutableState.update { if (it.batchAddResult?.operationId == operationId) it.copy(batchAddResult = null) else it }
    }
    fun acknowledgeBatchMessage(id: String) {
        mutableState.update { if (it.batchMessage?.id == id) it.copy(batchMessage = null) else it }
    }
    fun acknowledgeBatchFileResult(operationId: String) {
        mutableState.update { if (it.batchFileResult?.operationId == operationId) it.copy(batchFileResult = null) else it }
    }
    fun acknowledgeBatchRefresh(operationId: String) {
        mutableState.update { if (it.batchRefreshOperationId == operationId) it.copy(batchRefreshOperationId = null) else it }
    }
    fun acknowledgeSingleRefresh(operationId: String) {
        mutableState.update { if (it.singleRefresh?.operationId == operationId) it.copy(singleRefresh = null) else it }
    }
    fun acknowledgeTagReadMessage(id: String) {
        mutableState.update { if (it.tagReadMessage?.id == id) it.copy(tagReadMessage = null) else it }
    }

    /** Navigation waits for its accepted command and reads before retiring this exact single-track pane. */
    fun closeTrackOperation() {
        if (mutableState.value.single == null) return
        cancel()
        retireSelections()
    }

    fun acceptTrackWholeFile(value: Boolean) = updateTrackAcceptance(whole = value)
    fun acceptTrackPlaybackClose(value: Boolean) = updateTrackAcceptance(playback = value)
    fun acceptRelatedLyrics(value: Boolean) {
        val state = mutableState.value
        if (!visible || state.busy || state.retrying || state.preview == null || state.items.singleOrNull()?.artifacts?.relatedLyrics == null) return
        mutableState.update { it.copy(relatedLyricsAccepted = value) }
    }
    private fun updateTrackAcceptance(whole: Boolean? = null, playback: Boolean? = null) {
        val state = mutableState.value
        val single = state.single ?: return
        val preview = state.preview ?: return
        if (!visible || state.busy || single.operationId != preview.operationId) return
        mutableState.update { it.copy(single = single.copy(wholeFileAccepted = whole ?: single.wholeFileAccepted,
            playbackClosedAccepted = playback ?: single.playbackClosedAccepted)) }
    }

    /** Back/STOP retires the physical read before releasing either the draft or the target catalog. */
    fun closeBatchSelection() {
        if (mutableState.value.batch == null) return
        cancel()
        retireSelections()
    }

    private fun retireSelections() {
        if (selectionCleanup?.isCompleted == false) return
        val stoppingCommand = command
        val regularId = mutableState.value.draft?.draftId
        val batchId = mutableState.value.batch?.draft?.draftId
        val singleId = mutableState.value.single?.ownerId
        if (regularId == null && batchId == null && singleId == null && stoppingCommand?.isCompleted != false) return
        retirementRequired = true
        mutableState.update { it.copy(selectionCleanup = true) }
        val cleanup = viewModelScope.launch(NonCancellable, start = CoroutineStart.LAZY) {
            try {
                stoppingCommand?.join()
                regularId?.let { id ->
                    mutableState.value.draft?.takeIf { it.draftId == id }?.let { draft ->
                        app.fileOperations.closeSelectionDraft(draft)
                        mutableState.update { if (it.draft?.draftId == id) it.copy(draft = null) else it }
                    }
                }
                batchId?.let { closeBatch(it) }
                singleId?.let { closeSingle(it) }
                retirementRequired = false
            } catch (failure: Exception) {
                mutableState.update { state -> state.copy(batch = state.batch?.copy(closeRequired = true),
                    single = state.single?.copy(closeRequired = true)) }
                publish(failure)
            }
            finally { mutableState.update { it.copy(selectionCleanup = false, visibleSelected = emptySet()) } }
        }
        selectionCleanup = cleanup
        cleanup.start()
    }

    private suspend fun closeSingle(ownerId: String) = withContext(NonCancellable) {
        val single = mutableState.value.single?.takeIf { it.ownerId == ownerId } ?: return@withContext
        currentCoroutineContext()[LocalProviderIo.ReadRetirement]?.awaitRetired()
        val id = single.operationId
        var progress = id?.takeIf { app.fileOperations.hasOperation(it) }?.let { app.fileOperations.readProgress(it) }
        val preview = mutableState.value.preview?.takeIf { it.operationId == id }
            ?: id?.takeIf { progress?.phase == FileOperationPhase.PREVIEW }?.let { app.fileOperations.operationPreview(it) }
        if (preview != null && (progress?.phase == FileOperationPhase.PREVIEW || mutableState.value.retrying)) {
            val rejected = FileOperationConfirmation(preview.operationId, preview.binding, preview.kind, false, false, false)
            progress = if (mutableState.value.retrying) app.fileOperations.retry(rejected) else app.fileOperations.confirm(rejected)
        }
        val changed = progress?.let { it.completed > 0L || it.needsRecovery > 0L || it.copiedWithSourceRetained > 0L } == true
        mutableState.update { state -> if (state.single?.ownerId != ownerId) state else state.copy(
            single = null, editor = null, preview = null, progress = null, items = emptyList(), recovery = null,
            destinations = null, tagDifferences = emptyList(), tagWritable = null, tagDiscExpanded = false,
            tagReadMessage = null, relatedLyricsAccepted = false, retrying = false, issue = null,
            singleRefresh = if (changed && id != null) FileTrackRefresh(id, single.track.trackKey,
                single.kind in setOf(FileOperationKind.REMOVE_FROM_INDEX, FileOperationKind.DELETE_ORIGINAL, FileOperationKind.DELETE_APP_COPY))
                else state.singleRefresh) }
    }

    private suspend fun finishSingle(progress: FileOperationProgress) {
        val single = mutableState.value.single ?: return
        if (single.operationId != progress.operationId || progress.phase != FileOperationPhase.COMPLETED) return
        try { closeSingle(single.ownerId) }
        catch (failure: Exception) {
            mutableState.update { state -> state.copy(single = state.single?.copy(closeRequired = true)) }
            throw failure
        }
    }

    private suspend fun closeBatch(draftId: String) = withContext(NonCancellable) {
        val batch = mutableState.value.batch?.takeIf { it.draft.draftId == draftId } ?: return@withContext
        val fileProgress = batch.fileIntent?.let { intent ->
            if (app.fileOperations.hasOperation(intent.operationId)) app.fileOperations.readProgress(intent.operationId) else null
        }
        batch.catalog?.let { catalog ->
            withTimeout(2_500L) { app.playlists.closeView(catalog.viewId) }
            mutableState.update { state ->
                val owned = state.batch
                if (owned != null && owned.draft.draftId == draftId) state.copy(batch = owned.copy(catalog = null)) else state
            }
        }
        app.fileOperations.closeSelectionDraft(batch.draft)
        mutableState.update { state ->
            if (state.batch?.draft?.draftId != draftId) state else {
                val operationId = batch.fileIntent?.operationId
                val changed = fileProgress?.let { it.completed > 0L || it.needsRecovery > 0L } == true
                state.copy(batch = null, visibleSelected = emptySet(),
                    batchRefreshOperationId = if (changed) operationId else state.batchRefreshOperationId,
                    preview = state.preview?.takeUnless { it.operationId == operationId },
                    progress = state.progress?.takeUnless { it.operationId == operationId },
                    items = if (operationId != null) emptyList() else state.items,
                    issue = if (operationId != null) null else state.issue,
                    retrying = if (operationId != null) false else state.retrying)
            }
        }
    }

    fun beginSelection(viewId: String) = run {
        if (mutableState.value.batch != null) throw FileOperationException(FileOperationIssue.BUSY)
        val epoch = visibilityEpoch
        mutableState.value.draft?.let { app.fileOperations.closeSelectionDraft(it) }
        val draft = app.fileOperations.openSelectionDraft(viewId)
        if (!visible || visibilityEpoch != epoch) {
            withContext(NonCancellable) { app.fileOperations.closeSelectionDraft(draft) }
            return@run
        }
        mutableState.update { it.copy(draft = draft, editor = null, visibleSelected = emptySet()) }
        refreshMembership()
    }
    fun toggle(key: TrackKey) = run {
        if (mutableState.value.batch?.frozen == true) throw FileOperationException(FileOperationIssue.BUSY)
        val draft = activeDraft() ?: return@run
        val changed = app.fileOperations.toggleSelectionDraft(draft, key)
        updateDraft(changed)
        refreshMembership()
    }
    fun selectAll(value: Boolean) = run {
        if (mutableState.value.batch?.frozen == true) throw FileOperationException(FileOperationIssue.BUSY)
        val draft = activeDraft() ?: return@run
        val changed = app.fileOperations.selectAllDraft(draft, value)
        updateDraft(changed)
        refreshMembership()
    }
    fun closeSelection() {
        if (retirementRequired) { retireSelections(); return }
        run {
            val draft = mutableState.value.draft ?: return@run
            app.fileOperations.closeSelectionDraft(draft)
            mutableState.update { it.copy(draft = null, visibleSelected = emptySet()) }
        }
    }
    fun visibleTracks(keys: List<TrackKey>) {
        visibleKeys = keys.take(100)
        membershipPending = true
        if (visible && command?.isCompleted != false && activeDraft() != null) run { refreshMembership() }
    }

    fun beginTags(track: LibraryTrack, revision: Long) {
        val single = beginSingle(track, revision, FileOperationKind.WRITE_TAGS) ?: return
        run { readSingleTags(single, replaceDraft = true) }
    }
    fun beginRename(track: LibraryTrack, revision: Long) {
        val single = beginSingle(track, revision, FileOperationKind.RENAME) ?: return
        mutableState.update { it.copy(editor = FileEditor(FileEditorKind.RENAME, single.track, revision,
            oldName = track.filename, name = track.filename)) }
    }
    fun beginMove(track: LibraryTrack? = null, revision: Long = 0L) {
        val single = if (track != null) beginSingle(track, revision, FileOperationKind.MOVE) ?: return else null
        run {
            if (track == null && (mutableState.value.draft?.selectedCount ?: 0L) == 0L) throw FileOperationException(FileOperationIssue.EMPTY_SELECTION)
            val destinations = app.library.sourcesPage()
            mutableState.update { it.copy(editor = FileEditor(FileEditorKind.MOVE, single?.track, revision), destinations = destinations, preview = null) }
        }
    }

    private fun beginSingle(track: LibraryTrack, revision: Long, kind: FileOperationKind): FileTrackOperation? {
        if (!visible || retirementRequired || !mutableState.value.canBeginBatch) return null
        val single = FileTrackOperation(UUID.randomUUID().toString(), selected(track), track.title, revision, kind,
            app.backupMutationBarrier.captureReadyEpoch())
        mutableState.update { it.copy(single = single, editor = null, preview = null, progress = null, kind = kind,
            items = emptyList(), issue = null, recovery = null, tagDifferences = emptyList(), tagWritable = null,
            tagReadMessage = null, tagDiscExpanded = false, relatedLyricsAccepted = false, retrying = false) }
        return single
    }

    fun readTags() {
        val single = mutableState.value.single ?: return
        if (single.kind != FileOperationKind.WRITE_TAGS || single.operationId != null) return
        run { readSingleTags(single, replaceDraft = mutableState.value.editor == null) }
    }

    private suspend fun readSingleTags(single: FileTrackOperation, replaceDraft: Boolean) {
        val epoch = visibilityEpoch
        val result = app.fileOperations.readTagFields(single.track, single.viewRevision)
        if (!app.backupMutationBarrier.matchesReadyEpoch(single.readEpoch)) throw FileOperationException(FileOperationIssue.SOURCE_CHANGED)
        if (!visible || visibilityEpoch != epoch || mutableState.value.single?.ownerId != single.ownerId || result.selected != single.track) return
        val values = result.values.mapValues { (field, value) -> value?.joinToString(if (field in setOf(AudioTagField.ARTISTS, AudioTagField.YEAR, AudioTagField.GENRE)) "\n" else "").orEmpty() }
        mutableState.update { state -> state.copy(tagWritable = result.writableFormat,
            editor = if (replaceDraft) FileEditor(FileEditorKind.TAGS, single.track, single.viewRevision, values, values) else state.editor,
            tagReadMessage = if (replaceDraft) null else FileTagReadMessage(UUID.randomUUID().toString(), result.fieldCount)) }
    }
    fun moreDestinations() = run {
        val after = mutableState.value.destinations?.nextSourceId ?: return@run
        val page = app.library.sourcesPage(after)
        mutableState.update { it.copy(destinations = page) }
    }
    fun firstDestinations() = run {
        val page = app.library.sourcesPage()
        mutableState.update { it.copy(destinations = page) }
    }
    fun destination(source: LibrarySource) {
        if (!visible || mutableState.value.busy || mutableState.value.single?.operationId != null || mutableState.value.editor?.kind != FileEditorKind.MOVE ||
            mutableState.value.destinations?.sources?.none { it == source } != false) return
        mutableState.update { it.copy(editor = it.editor?.copy(destination = source)) }
    }
    fun editName(value: String) {
        if (!visible || mutableState.value.busy || mutableState.value.single?.operationId != null || mutableState.value.editor?.kind != FileEditorKind.RENAME) return
        if (value.length <= 255) mutableState.update { it.copy(editor = it.editor?.copy(name = value)) }
    }
    fun editTag(field: AudioTagField, value: String) {
        if (!visible || mutableState.value.busy || mutableState.value.single?.operationId != null ||
            mutableState.value.single?.closeRequired == true || mutableState.value.editor?.kind != FileEditorKind.TAGS) return
        val limit = if (field in setOf(AudioTagField.ARTISTS, AudioTagField.YEAR, AudioTagField.GENRE)) 128 * 4096 else 4096
        if (value.length <= limit) mutableState.update { it.copy(editor = it.editor?.let { draft -> draft.copy(tags = draft.tags + (field to value)) }) }
    }
    fun toggleDiscField() {
        if (!visible || mutableState.value.busy || mutableState.value.single?.operationId != null || mutableState.value.editor?.kind != FileEditorKind.TAGS) return
        mutableState.update { it.copy(tagDiscExpanded = !it.tagDiscExpanded) }
    }
    fun cancelEditor() {
        if (mutableState.value.single != null) closeTrackOperation() else mutableState.update { it.copy(editor = null) }
    }
    fun prepareEditor() {
        if (mutableState.value.single?.closeRequired == true || mutableState.value.single?.operationId != null) return
        val editor = mutableState.value.editor ?: return
        if (editor.kind == FileEditorKind.TAGS && mutableState.value.single != null && mutableState.value.tagWritable != true) return
        run {
            val command = when (editor.kind) {
                FileEditorKind.TAGS -> {
                    val changed = editor.tags.filter { (field, value) -> value != editor.beforeTags[field] }
                    if (changed.isEmpty()) throw FileOperationException(FileOperationIssue.INVALID_INPUT)
                    FileOperationCommand.writeTags(AudioTagPatch(changed.mapValues { (field, value) ->
                        if (value.isBlank()) null else if (field in setOf(AudioTagField.ARTISTS, AudioTagField.YEAR, AudioTagField.GENRE)) value.lines().map(String::trim).filter(String::isNotEmpty)
                        else listOf(value)
                    }))
                }
                FileEditorKind.RENAME -> FileOperationCommand.rename(editor.name)
                FileEditorKind.MOVE -> {
                    val source = editor.destination ?: throw FileOperationException(FileOperationIssue.INVALID_INPUT)
                    if (source.spec.kind != LocalSourceKind.TREE) throw FileOperationException(FileOperationIssue.INVALID_INPUT)
                    FileOperationCommand.move(FileOperationDestination(source.spec.sourceId, source.spec.uri,
                        source.spec.rootObjectId ?: throw FileOperationException(FileOperationIssue.INVALID_INPUT), source.authEpoch))
                }
            }
            prepare(command, editor.track, editor.viewRevision)
            mutableState.update { if (it.single == null) it.copy(editor = null) else it }
        }
    }

    fun prepareSelection(kind: FileOperationKind) = run { prepare(command(kind), null, 0L) }
    fun prepareTrack(track: LibraryTrack, revision: Long, kind: FileOperationKind) {
        val single = beginSingle(track, revision, kind) ?: return
        run { prepare(if (kind == FileOperationKind.DELETE_ORIGINAL) FileOperationCommand.deleteOriginal(offerSameNameLyrics = true)
            else command(kind), single.track, revision) }
    }

    private suspend fun prepare(command: FileOperationCommand, single: FileSelectedTrack?, revision: Long) {
        val singlePane = mutableState.value.single?.takeIf { it.track == single && it.viewRevision == revision && it.kind == command.kind }
        val operationId = singlePane?.operationId ?: UUID.randomUUID().toString()
        if (singlePane != null) mutableState.update { it.copy(single = singlePane.copy(operationId = operationId)) }
        val draft = if (single == null) mutableState.value.draft ?: throw FileOperationException(FileOperationIssue.EMPTY_SELECTION) else null
        val selection = draft?.selection ?: FileSelectionToken("single:$operationId", revision, 1L)
        val producer = draft?.let { app.fileOperations.selectionProducer(it) } ?: FileSelectionPageSource { offset, limit ->
            if (singlePane != null && (!app.backupMutationBarrier.matchesReadyEpoch(singlePane.readEpoch) ||
                    mutableState.value.single?.ownerId != singlePane.ownerId)) throw FileOperationException(FileOperationIssue.SOURCE_CHANGED)
            if (offset != 0L || limit < 1) throw FileOperationException(FileOperationIssue.INVALID_INPUT)
            FileSelectionPage(selection, 0L, listOf(checkNotNull(single)), true)
        }
        try {
            val preview = app.fileOperations.prepare(operationId, selection, command, producer)
            publishPreview(preview)
        } catch (failure: Throwable) {
            projectOperationFailure(operationId, failure, closePrepared = true)
            throw failure
        }
        if (draft != null) { app.fileOperations.closeSelectionDraft(draft)
            mutableState.update { it.copy(draft = null, visibleSelected = emptySet()) } }
    }

    private suspend fun publishPreview(preview: FileOperationPreview, retrying: Boolean = false) {
        val operationId = preview.operationId
        val items = app.fileOperations.items(operationId, limit = RESULT_PAGE_SIZE)
        val differences = if (preview.kind == FileOperationKind.WRITE_TAGS && items.size == 1)
            app.fileOperations.tagDifferences(operationId, items.single().target.unitKey) else emptyList()
        val progress = app.fileOperations.readProgress(operationId)
        currentCoroutineContext().ensureActive()
        mutableState.update { state -> state.copy(preview = preview, kind = preview.kind, retrying = retrying,
            progress = progress, items = items, tagDifferences = differences,
            relatedLyricsAccepted = if (retrying) items.singleOrNull()?.artifacts?.relatedLyrics?.selected == true else false,
            batch = state.batch?.let { batch -> if (batch.fileIntent?.operationId == operationId)
                batch.copy(wholeFileAccepted = false, playbackClosedAccepted = false) else batch },
            single = state.single?.let { single -> if (single.operationId == operationId)
                single.copy(wholeFileAccepted = false, playbackClosedAccepted = false) else single }) }
    }
    fun confirm(wholeFileAccepted: Boolean, playbackClosedAccepted: Boolean,
        deleteRelatedLyrics: Boolean = mutableState.value.relatedLyricsAccepted) = run {
        val preview = mutableState.value.preview ?: return@run
        val confirmation = FileOperationConfirmation(preview.operationId, preview.binding, preview.kind, true, wholeFileAccepted, playbackClosedAccepted, deleteRelatedLyrics)
        try {
            val progress = if (mutableState.value.retrying) app.fileOperations.retry(confirmation) else app.fileOperations.confirm(confirmation)
            mutableState.update { it.copy(preview = null, progress = progress, tagDifferences = emptyList()) }
            loadItems(progress.operationId)
            finishBatchFiles(progress)
            finishSingle(progress)
        } catch (failure: Throwable) {
            projectOperationFailure(preview.operationId, failure)
            throw failure
        }
    }

    /** 系统取消也可能已有真实部分结果；先等本读取退休，再从日志投影同一操作。 */
    private suspend fun projectOperationFailure(operationId: String, failure: Throwable, closePrepared: Boolean = false) {
        if (mutableState.value.batch?.fileIntent?.operationId != operationId && mutableState.value.single?.operationId != operationId) return
        val reads = currentCoroutineContext()[LocalProviderIo.ReadRetirement]
        try {
            withContext(NonCancellable) {
                reads?.awaitRetired()
                if (!app.fileOperations.hasOperation(operationId)) return@withContext
                val progress = app.fileOperations.readProgress(operationId)
                val items = app.fileOperations.items(operationId, limit = RESULT_PAGE_SIZE)
                mutableState.update { state ->
                    val batch = state.batch
                    val single = state.single
                    if (batch?.fileIntent?.operationId != operationId && single?.operationId != operationId) state else
                        state.copy(preview = null, progress = progress, items = items, tagDifferences = emptyList(),
                            batch = if (batch?.fileIntent?.operationId == operationId) batch.copy(closeRequired = batch.closeRequired || closePrepared) else batch,
                            single = if (single?.operationId == operationId) single.copy(closeRequired = single.closeRequired || closePrepared) else single)
                }
            }
        } catch (reporting: Throwable) {
            mutableState.update { state -> state.copy(preview = null, batch = state.batch?.copy(closeRequired = true),
                single = state.single?.copy(closeRequired = true)) }
            if (reporting !== failure) failure.addSuppressed(reporting)
        }
    }
    fun cancelPreview() = run {
        val preview = mutableState.value.preview ?: return@run
        val confirmation = FileOperationConfirmation(preview.operationId, preview.binding, preview.kind, false, false, false)
        val progress = if (mutableState.value.retrying) app.fileOperations.retry(confirmation) else app.fileOperations.confirm(confirmation)
        mutableState.update { it.copy(preview = null, progress = progress, tagDifferences = emptyList()) }
        mutableState.value.single?.takeIf { it.operationId == progress.operationId }?.let { closeSingle(it.ownerId) }
        if (progress.phase == FileOperationPhase.CANCELLED && progress.completed == 0L && progress.needsRecovery == 0L) {
            mutableState.update { state -> state.copy(batch = state.batch?.let { batch ->
                if (batch.fileIntent?.operationId == progress.operationId) batch.copy(fileIntent = null,
                    wholeFileAccepted = false, playbackClosedAccepted = false) else batch },
                progress = if (state.batch?.fileIntent?.operationId == progress.operationId) null else state.progress,
                items = if (state.batch?.fileIntent?.operationId == progress.operationId) emptyList() else state.items) }
        }
    }
    fun sourceDeletionPreview() = run {
        val id = mutableState.value.progress?.operationId ?: return@run
        val preview = app.fileOperations.sourceDeletionPreview(id)
        publishPreview(preview)
    }
    fun keepCompletedCopies() = run {
        val id = mutableState.value.progress?.operationId ?: return@run
        val preview = app.fileOperations.sourceDeletionPreview(id)
        val progress = app.fileOperations.confirm(FileOperationConfirmation(id, preview.binding, preview.kind, false, false, false))
        mutableState.update { it.copy(progress = progress, preview = null) }
        finishSingle(progress)
    }
    fun pending(afterOperationId: String? = null) = run {
        val page = app.fileOperations.pending(afterOperationId, RESULT_PAGE_SIZE)
        mutableState.update { it.copy(pending = page) }
    }
    fun showOperation(record: FileOperationRecord) = run {
        val progress = app.fileOperations.readProgress(record.operationId)
        mutableState.update { it.copy(progress = progress, preview = null, kind = record.command.kind) }
        loadItems(record.operationId)
    }
    fun retryPreview() = run {
        val id = mutableState.value.progress?.operationId ?: return@run
        val preview = app.fileOperations.operationPreview(id)
        publishPreview(preview, retrying = true)
    }
    fun retryInitialize() = run { app.fileOperations.initialize() }
    fun ignored(afterTrackId: String? = null) = run {
        val page = app.fileOperations.ignoredTracks(afterTrackId, RESULT_PAGE_SIZE)
        mutableState.update { it.copy(ignored = page) }
    }
    fun restoreIgnored(key: TrackKey) = run {
        app.fileOperations.restoreIgnoredTrack(key)
        val page = app.fileOperations.ignoredTracks(limit = RESULT_PAGE_SIZE)
        mutableState.update { it.copy(ignored = page) }
    }
    fun recover() = run {
        val id = mutableState.value.progress?.operationId ?: return@run
        try {
            val progress = app.fileOperations.recover(id)
            mutableState.update { it.copy(progress = progress) }
            loadItems(id)
            finishBatchFiles(progress)
            finishSingle(progress)
        } catch (failure: Throwable) {
            projectOperationFailure(id, failure)
            throw failure
        }
    }
    fun nextItems() = run {
        val id = mutableState.value.progress?.operationId ?: return@run
        val after = mutableState.value.items.lastOrNull()?.ordinal ?: return@run
        loadItems(id, after)
    }
    fun firstItems() = run { mutableState.value.progress?.operationId?.let { loadItems(it) } }
    fun restoreIndex() = run {
        val id = mutableState.value.progress?.operationId ?: return@run
        val progress = app.fileOperations.restoreIndex(id)
        mutableState.update { it.copy(progress = progress) }
    }
    fun recovery(item: FileOperationItem, action: FileRecoveryAction) = run {
        val binding = app.fileOperations.recoveryBinding(item.operationId, item.target.unitKey, action)
        mutableState.update { it.copy(recovery = FileRecoveryConfirmation(item.operationId, item.target.unitKey, binding, action, false, false)) }
    }
    fun cancelRecovery() { mutableState.update { it.copy(recovery = null) } }
    fun confirmRecovery() = run {
        val draft = mutableState.value.recovery ?: return@run
        val confirmation = draft.copy(accepted = true, playbackPauseAndCloseAccepted = true)
        val progress = when (draft.action) {
            FileRecoveryAction.RESTORE_RETAINED_ORIGINAL -> app.fileOperations.restoreOriginal(confirmation)
            FileRecoveryAction.DISCARD_STAGING -> app.fileOperations.discardStaging(confirmation)
        }
        mutableState.update { it.copy(recovery = null, progress = progress) }
        loadItems(draft.operationId)
        finishSingle(progress)
    }
    fun cancel() { app.fileOperations.systemDeletion.retire()
        if (command?.isCompleted == false) { mutableState.update { it.copy(stopping = true) }
            command?.cancel() } }

    private suspend fun loadItems(id: String, after: Long? = null) {
        val page = app.fileOperations.items(id, after, RESULT_PAGE_SIZE)
        mutableState.update { it.copy(items = page) }
    }
    private suspend fun refreshMembership() {
        val draft = activeDraft() ?: return
        val keys = activeVisibleKeys()
        val epoch = visibilityEpoch
        membershipPending = false
        val selected = app.fileOperations.selectionMembership(draft, keys)
        if (visible && visibilityEpoch == epoch && activeDraft() == draft && activeVisibleKeys() == keys) {
            mutableState.update { it.copy(visibleSelected = selected) }
        }
    }
    private fun activeDraft(): FileSelectionDraft? = mutableState.value.batch?.draft ?: mutableState.value.draft
    private fun activeVisibleKeys(): List<TrackKey> = mutableState.value.batch?.let { batch ->
        batch.tracks?.tracks.orEmpty().map { it.trackKey }
    } ?: visibleKeys
    private fun updateDraft(draft: FileSelectionDraft) {
        mutableState.update { state ->
            val batch = state.batch
            if (batch != null && batch.draft.draftId == draft.draftId) state.copy(batch = batch.copy(draft = draft, issue = null))
            else if (state.draft?.draftId == draft.draftId) state.copy(draft = draft) else state
        }
    }
    private fun run(action: suspend () -> Unit) {
        if (!visible) return
        if (command?.isCompleted == false || selectionCleanup?.isCompleted == false || retirementRequired) { mutableState.update { it.copy(issue = FileOperationIssue.BUSY) }
            return }
        mutableState.update { it.copy(working = true, stopping = false, issue = null) }
        val reads = app.localProviderIo.trackReads()
        command = viewModelScope.launch(reads) {
            try { action() }
            catch (cancelled: CancellationException) { mutableState.update { it.copy(issue = FileOperationIssue.CANCELLED) }
                throw cancelled }
            catch (failure: Exception) { publish(failure) }
            finally { withContext(NonCancellable) { reads.awaitRetired() }
                if (currentCoroutineContext().isActive && visible && membershipPending && activeDraft() != null && !retirementRequired) {
                    try { refreshMembership() }
                    catch (_: CancellationException) {
                        membershipPending = true
                    }
                    catch (failure: Exception) { publish(failure) }
                }
                withContext(NonCancellable) { reads.awaitRetired() }
                mutableState.update { it.copy(working = false, stopping = false) } }
        }
    }
    private fun publish(failure: Exception) {
        mutableState.update { state ->
            val batch = state.batch
            if (failure is PlaylistException && batch != null) state.copy(batch = batch.copy(issue = failure.issue))
            else state.copy(issue = when (failure) {
                is FileOperationException -> failure.issue
                is LibraryException -> when (failure.issue) {
                    LibraryIssue.VIEW_EXPIRED -> FileOperationIssue.SOURCE_CHANGED
                    LibraryIssue.INCOMPLETE -> FileOperationIssue.INCOMPLETE_SCOPE
                    else -> FileOperationIssue.entries.firstOrNull { it.name == failure.issue.name } ?: FileOperationIssue.STORAGE_UNAVAILABLE
                }
                else -> FileOperationIssue.RECOVERY_REQUIRED
            })
        }
    }
    override fun onCleared() {
        visible = false
        visibilityEpoch += 1L
        observers?.cancel()
        cancel()
        retireSelections()
        super.onCleared()
    }
    private fun selected(track: LibraryTrack) = FileSelectedTrack(track.trackKey, track.location?.locationId, track.location?.contentRevision)
    private fun command(kind: FileOperationKind): FileOperationCommand = when (kind) {
        FileOperationKind.REMOVE_FROM_INDEX -> FileOperationCommand.removeFromIndex()
        FileOperationKind.DELETE_ORIGINAL -> FileOperationCommand.deleteOriginal()
        FileOperationKind.DELETE_APP_COPY -> FileOperationCommand.deleteAppCopy()
        else -> throw FileOperationException(FileOperationIssue.INVALID_INPUT)
    }
    private companion object { const val RESULT_PAGE_SIZE = 10 }
}
