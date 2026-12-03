package io.github.onlinemo.meloxwatch.ui.dsp

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.onlinemo.meloxwatch.data.backup.BackupAccessState
import io.github.onlinemo.meloxwatch.data.backup.BackupMutationBarrier
import io.github.onlinemo.meloxwatch.playback.dsp.BuiltinDspPresets
import io.github.onlinemo.meloxwatch.playback.dsp.DspLimits
import io.github.onlinemo.meloxwatch.playback.dsp.DspPreset
import io.github.onlinemo.meloxwatch.playback.dsp.DspRuntime
import io.github.onlinemo.meloxwatch.playback.dsp.DspSaveResult
import io.github.onlinemo.meloxwatch.playback.dsp.DspSettings
import io.github.onlinemo.meloxwatch.playback.dsp.DspSettingsIssue
import io.github.onlinemo.meloxwatch.playback.dsp.DspSettingsStore
import io.github.onlinemo.meloxwatch.playback.dsp.DspSnapshot
import io.github.onlinemo.meloxwatch.playback.dsp.DspStorageException
import io.github.onlinemo.meloxwatch.playback.dsp.DspStored
import io.github.onlinemo.meloxwatch.playback.dsp.normalizedPresetName
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class DspEditorIssue { PRESET_NAME_INVALID, PRESET_NAME_CONFLICT, PRESET_LIMIT, PREVIEW_CONFLICT, READ_REQUIRED, DRAFT_CONFLICT }

data class DspEditorState(
    val saved: DspSnapshot = DspSnapshot(null),
    val draft: DspSettings? = null,
    val presets: List<DspPreset> = emptyList(),
    val baseRevision: Long? = null,
    val visible: Boolean = false,
    val working: Boolean = false,
    val backupBusy: Boolean = false,
    val requiresRead: Boolean = true,
    val previewEnabled: Boolean = false,
    val savedFeedback: Boolean = false,
    val storageIssue: DspSettingsIssue? = null,
    val editorIssue: DspEditorIssue? = null,
    val draftBaseline: DspStored? = null,
    val recoveredDraft: DspDraftProposal? = null,
    val recoveredReadReady: Boolean = false,
    val presetName: String = "",
    val renamePresetId: String? = null,
) {
    val editable: Boolean get() = visible && !working && !backupBusy && !requiresRead && recoveredDraft == null && draft != null && baseRevision != null
    val dirty: Boolean get() = draft != saved.saved?.settings || presets != saved.saved?.presets
}

/** 未保存值只保留本机恢复提案；实际读回和明确核对后才能编辑，不重放预览或保存。 */
class DspViewModel private constructor(
    private val store: DspSettingsStore,
    private val runtime: DspRuntime,
    private val backupBarrier: BackupMutationBarrier,
    private val drafts: DspSavedDrafts?,
) : ViewModel() {
    constructor(store: DspSettingsStore, runtime: DspRuntime, backupBarrier: BackupMutationBarrier) :
        this(store, runtime, backupBarrier, null)
    internal constructor(store: DspSettingsStore, runtime: DspRuntime, backupBarrier: BackupMutationBarrier, saved: SavedStateHandle) :
        this(store, runtime, backupBarrier, DspSavedDrafts(saved))

    private val previewOwner = Any()
    private val mutableState = MutableStateFlow(drafts?.restore().let { restored -> DspEditorState(
        draft = restored?.proposed?.settings,
        presets = restored?.proposed?.presets.orEmpty(),
        baseRevision = restored?.baseline?.revision,
        draftBaseline = restored?.baseline,
        recoveredDraft = restored,
        presetName = restored?.presetName.orEmpty(),
        renamePresetId = restored?.renamePresetId,
    ) })
    val state = mutableState.asStateFlow()
    private var observation: Job? = null
    private var backupObservation: Job? = null
    private var runtimeObservation: Job? = null
    private var operation: Job? = null
    private var operationTicket: Any? = null
    private data class SaveIntent(val revision: Long, val settings: DspSettings, val presets: List<DspPreset>)
    private var pendingSave: SaveIntent? = null
    private var readTicket: Any? = null
    private var recoveredReadEpoch: Any? = null

    fun setVisible(visible: Boolean) {
        if (visible == state.value.visible) return
        publish(state.value.copy(visible = visible))
        if (!visible) {
            readTicket = null
            recoveredReadEpoch = null
            observation?.cancel()
            observation = null
            backupObservation?.cancel()
            backupObservation = null
            runtimeObservation?.cancel()
            runtimeObservation = null
            runtime.endPreview(previewOwner)
            operation?.cancel()
            publish(state.value.copy(previewEnabled = false, recoveredReadReady = false,
                requiresRead = state.value.requiresRead || operation != null))
            return
        }
        backupObservation = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            backupBarrier.state.collect { access ->
                val wasBusy = state.value.backupBusy
                val busy = access != BackupAccessState.READY
                if (busy) runtime.endPreview(previewOwner)
                publish(state.value.copy(backupBusy = busy, recoveredReadReady = state.value.recoveredReadReady && !busy,
                    requiresRead = state.value.requiresRead || busy && state.value.recoveredDraft != null,
                    previewEnabled = if (busy) false else state.value.previewEnabled))
                if (wasBusy && !busy && state.value.requiresRead && operation == null) retryRead()
            }
        }
        observation = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            store.state.collect { actual ->
                if (actual.saved != null || actual.issue != null) accept(actual, readCompleted = false)
            }
        }
        runtimeObservation = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            runtime.state.collect {
                // sink 重建会撤销临时预览；即使 StateFlow 合并关闭事件，界面仍显示真实预览所有权。
                if (state.value.previewEnabled && !runtime.hasPreview(previewOwner)) {
                    publish(state.value.copy(previewEnabled = false))
                }
            }
        }
        if (operation == null) retryRead()
    }

    fun retryRead() {
        if (!state.value.visible || operation != null || state.value.backupBusy) return
        recoveredReadEpoch = null
        publish(state.value.copy(requiresRead = true, recoveredReadReady = false))
        val epoch = backupBarrier.captureReadyEpoch() ?: return
        val ticket = Any()
        readTicket = ticket
        begin {
            try {
                val actual = withContext(Dispatchers.IO) { store.read() }
                val current = readTicket === ticket && state.value.visible && !state.value.backupBusy &&
                    backupBarrier.matchesReadyEpoch(epoch)
                recoveredReadEpoch = if (current) epoch else null
                accept(actual, readCompleted = current)
            } finally { if (readTicket === ticket) readTicket = null }
        }
    }

    fun change(settings: DspSettings) {
        if (!state.value.editable) return
        publish(state.value.copy(draft = settings.immutableCopy(), savedFeedback = false,
            editorIssue = null, storageIssue = null))
        if (state.value.previewEnabled) applyPreview()
    }

    fun updatePresetName(value: String) {
        if (!state.value.editable || !validDspPresetInput(value)) return
        publish(state.value.copy(presetName = value, savedFeedback = false))
    }

    fun beginPresetRename(id: String) {
        if (!state.value.editable) return
        val preset = state.value.presets.singleOrNull { it.id == id } ?: return
        publish(state.value.copy(presetName = preset.name, renamePresetId = id))
    }

    fun cancelPresetName() {
        if (!state.value.editable) return
        publish(state.value.copy(presetName = "", renamePresetId = null))
    }

    fun commitPresetName() {
        val actual = state.value
        if (!actual.editable) return
        val rename = actual.renamePresetId
        if (rename == null) saveNamedPreset(actual.presetName) else renamePreset(rename, actual.presetName)
    }

    /** 仅鲜读的同一基线可恢复编辑；较新已提交后像只确认完成，其它修订不自动重基。 */
    fun reviewRecoveredDraft() {
        if (state.value.recoveredDraft == null || !state.value.visible) return
        try {
            backupBarrier.workerMutation({ DspStorageException(DspSettingsIssue.BUSY) }) {
                val current = state.value
                val proposal = current.recoveredDraft ?: return@workerMutation
                if (!current.visible || current.working || current.backupBusy || !current.recoveredReadReady || current.requiresRead) return@workerMutation
                if (!backupBarrier.matchesReadyEpoch(recoveredReadEpoch)) {
                    recoveredReadEpoch = null
                    publish(current.copy(requiresRead = true, recoveredReadReady = false))
                    return@workerMutation
                }
                val snapshot = store.state.value
                val saved = snapshot.saved ?: return@workerMutation
                if (snapshot != current.saved || snapshot.issue != null) return@workerMutation
                val unchanged = saved == proposal.baseline
                val alreadySaved = saved.revision > proposal.baseline.revision &&
                    saved.settings == proposal.proposed.settings && saved.presets == proposal.proposed.presets
                if (!unchanged && !alreadySaved) {
                    recoveredReadEpoch = null
                    publish(current.copy(editorIssue = DspEditorIssue.DRAFT_CONFLICT, recoveredReadReady = false))
                    return@workerMutation
                }
                runtime.endPreview(previewOwner)
                recoveredReadEpoch = null
                publish(current.copy(draft = if (unchanged) proposal.proposed.settings else saved.settings,
                    presets = if (unchanged) proposal.proposed.presets else saved.presets,
                    draftBaseline = saved.immutableCopy(), baseRevision = saved.revision, recoveredDraft = null,
                    recoveredReadReady = false, previewEnabled = false, editorIssue = null, storageIssue = null,
                    savedFeedback = alreadySaved, presetName = proposal.presetName, renamePresetId = proposal.renamePresetId))
            }
        } catch (error: DspStorageException) {
            recoveredReadEpoch = null
            val current = state.value
            if (current.recoveredDraft != null && current.visible) {
                publish(current.copy(requiresRead = true, recoveredReadReady = false, storageIssue = error.issue))
            }
        }
    }

    fun enablePreview(enabled: Boolean) {
        if (!state.value.editable) return
        if (enabled && (!runtime.state.value.processing || runtime.state.value.issue != null)) return
        if (!enabled) {
            runtime.endPreview(previewOwner)
            publish(state.value.copy(previewEnabled = false))
        } else {
            publish(state.value.copy(previewEnabled = true, savedFeedback = false))
            applyPreview()
        }
    }

    private fun applyPreview() {
        val draft = state.value.draft ?: return
        val revision = state.value.baseRevision ?: return
        // 此操作不挂起或排队；与恢复代次同一 admission 下发布原子参数。
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                backupBarrier.mutation({ DspStorageException(DspSettingsIssue.BUSY) }) {
                    if (!runtime.preview(previewOwner, revision, draft)) {
                        runtime.endPreview(previewOwner)
                        publish(state.value.copy(previewEnabled = false,
                            editorIssue = DspEditorIssue.PREVIEW_CONFLICT, requiresRead = true))
                    }
                }
            } catch (error: DspStorageException) {
                runtime.endPreview(previewOwner)
                publish(state.value.copy(previewEnabled = false, storageIssue = error.issue))
            }
        }
    }

    fun selectPreset(id: String) {
        if (!state.value.editable) return
        val preset = (BuiltinDspPresets.values + state.value.presets).singleOrNull { it.id == id } ?: return
        val draft = state.value.draft ?: return
        change(draft.copy(selectedPresetId = preset.id, bandGainTenthsDb = preset.bandGainTenthsDb.toList()))
    }

    fun saveNamedPreset(name: String, replaceId: String? = null) {
        if (!state.value.editable) return
        val actual = state.value
        val draft = actual.draft ?: return
        val selected = replaceId?.let { id -> actual.presets.singleOrNull { it.id == id } }
        if (replaceId != null && selected == null) return
        val clean = name.trim()
        val preset = try { DspPreset(selected?.id ?: "custom_" + UUID.randomUUID().toString(), clean,
            draft.bandGainTenthsDb.toList()) }
        catch (_: IllegalArgumentException) {
            publish(actual.copy(editorIssue = DspEditorIssue.PRESET_NAME_INVALID))
            return
        }
        if (actual.presets.any { it.id != preset.id && normalizedPresetName(it.name) == normalizedPresetName(clean) }) {
            publish(actual.copy(editorIssue = DspEditorIssue.PRESET_NAME_CONFLICT))
            return
        }
        if (selected == null && actual.presets.size == DspLimits.MAX_PRESETS) {
            publish(actual.copy(editorIssue = DspEditorIssue.PRESET_LIMIT))
            return
        }
        val presets = if (selected == null) actual.presets + preset else actual.presets.map { if (it.id == preset.id) preset else it }
        publish(actual.copy(presets = presets.toList(), draft = draft.copy(selectedPresetId = preset.id),
            savedFeedback = false, editorIssue = null, presetName = "", renamePresetId = null))
        if (state.value.previewEnabled) applyPreview()
    }

    fun renamePreset(id: String, name: String) {
        if (!state.value.editable) return
        val actual = state.value
        val preset = actual.presets.singleOrNull { it.id == id } ?: return
        val clean = name.trim()
        val replacement = try { preset.copy(name = clean) }
        catch (_: IllegalArgumentException) {
            publish(actual.copy(editorIssue = DspEditorIssue.PRESET_NAME_INVALID))
            return
        }
        if (actual.presets.any { it.id != id && normalizedPresetName(it.name) == normalizedPresetName(clean) }) {
            publish(actual.copy(editorIssue = DspEditorIssue.PRESET_NAME_CONFLICT))
            return
        }
        publish(actual.copy(presets = actual.presets.map { if (it.id == id) replacement else it },
            savedFeedback = false, editorIssue = null, presetName = "", renamePresetId = null))
    }

    /** 调用者先展示具体配置名并独立确认；当前曲线保留，只移除命名引用。 */
    fun deletePreset(id: String) {
        if (!state.value.editable || state.value.presets.none { it.id == id }) return
        val actual = state.value
        val draft = actual.draft ?: return
        publish(actual.copy(presets = actual.presets.filter { it.id != id }, savedFeedback = false,
            draft = if (draft.selectedPresetId == id) draft.copy(selectedPresetId = null) else draft,
            renamePresetId = actual.renamePresetId?.takeUnless { it == id }))
        if (state.value.previewEnabled) applyPreview()
    }

    fun defaults() = change(DspSettings())

    fun cancel() {
        recoveredReadEpoch = null
        runtime.endPreview(previewOwner)
        val actual = state.value
        val saved = actual.saved.saved
        publish(actual.copy(draft = saved?.settings, presets = saved?.presets.orEmpty(),
            baseRevision = saved?.revision, draftBaseline = saved?.immutableCopy(), recoveredDraft = null,
            recoveredReadReady = false, presetName = "", renamePresetId = null,
            previewEnabled = false, savedFeedback = false, editorIssue = null))
    }

    fun save() {
        val actual = state.value
        if (!actual.editable || operation != null) return
        val revision = actual.baseRevision ?: return
        val settings = actual.draft?.immutableCopy() ?: return
        val presets = actual.presets.map { it.copy(bandGainTenthsDb = it.bandGainTenthsDb.toList()) }
        pendingSave = SaveIntent(revision, settings, presets)
        begin {
            val result = withContext(Dispatchers.IO) { store.compareAndSet(revision, settings, presets) }
            runtime.endPreview(previewOwner)
            when (result) {
                is DspSaveResult.Saved -> {
                    accept(result.snapshot, readCompleted = true, preserveDraft = false)
                    val current = state.value
                    val same = current.saved == result.snapshot
                    publish(current.copy(savedFeedback = same && current.saved.issue == null,
                        storageIssue = current.storageIssue ?: if (same) null else DspSettingsIssue.CONFLICT,
                        previewEnabled = false))
                }
                is DspSaveResult.Conflict -> {
                    accept(result.actual, readCompleted = true)
                    publish(state.value.copy(storageIssue = DspSettingsIssue.CONFLICT, previewEnabled = false))
                }
                is DspSaveResult.Failed -> {
                    publish(state.value.copy(storageIssue = result.issue, previewEnabled = false,
                        requiresRead = true))
                }
            }
        }
    }

    fun recoverDefaults(token: String) {
        if (!state.value.visible || state.value.backupBusy || operation != null || state.value.saved.recoveryToken != token) return
        begin {
            when (val result = withContext(Dispatchers.IO) { store.recoverDefaults(token) }) {
                is DspSaveResult.Saved -> accept(result.snapshot, readCompleted = true, preserveDraft = false)
                is DspSaveResult.Conflict -> accept(result.actual, readCompleted = true, preserveDraft = false)
                is DspSaveResult.Failed -> publish(state.value.copy(storageIssue = result.issue, requiresRead = true))
            }
        }
    }

    private fun accept(snapshot: DspSnapshot, readCompleted: Boolean, preserveDraft: Boolean = true) {
        val published = store.state.value
        // 已返回的读/CAS 应答可以晚于另一次真实提交；恢复期间只读可见代次，不提前展示原生值。
        val actual = if (snapshot == published) snapshot
            else if (snapshot.issue == DspSettingsIssue.BUSY) published.copy(issue = snapshot.issue)
            else published
        val previous = state.value
        val saved = actual.saved
        val valid = saved != null && actual.issue == null
        val same = saved?.revision == previous.baseRevision && saved == previous.draftBaseline
        val preserve = preserveDraft && valid && same && previous.draft != null
        if (saved != null) runtime.setSaved(saved)
        if (!same || !valid) runtime.endPreview(previewOwner)
        val submitted = pendingSave
        // 完整已存后像可以先于命令应答发布；不同外部值仍保留未提交提案，不借运行状态推断成功。
        val submittedIsSaved = submitted != null && saved != null && actual.issue == null &&
            saved.revision >= submitted.revision && saved.settings == submitted.settings && saved.presets == submitted.presets
        val recovered = previous.recoveredDraft ?:
            if (preserveDraft && !preserve && !submittedIsSaved) proposal(previous) else null
        if (recovered != null && preserveDraft) {
            val fresh = readCompleted && previous.visible && !previous.backupBusy && snapshot == published && valid &&
                backupBarrier.matchesReadyEpoch(recoveredReadEpoch)
            if (!fresh) recoveredReadEpoch = null
            publish(previous.copy(saved = actual, storageIssue = actual.issue, recoveredDraft = recovered,
                recoveredReadReady = fresh, previewEnabled = false, savedFeedback = false, requiresRead = !fresh))
            return
        }
        publish(previous.copy(saved = actual,
            draft = if (preserve) previous.draft else saved?.settings,
            presets = if (preserve) previous.presets else saved?.presets.orEmpty(),
            baseRevision = saved?.revision, draftBaseline = saved?.immutableCopy(), recoveredDraft = null,
            recoveredReadReady = false, storageIssue = actual.issue,
            renamePresetId = previous.renamePresetId?.takeIf { id ->
                (if (preserve) previous.presets else saved?.presets.orEmpty()).any { it.id == id }
            },
            previewEnabled = previous.previewEnabled && same && valid,
            savedFeedback = previous.savedFeedback && actual == previous.saved,
            requiresRead = if (readCompleted) !valid else previous.requiresRead || !valid))
    }

    private fun publish(next: DspEditorState) {
        drafts?.record(proposal(next))
        mutableState.value = next
    }

    private fun proposal(next: DspEditorState): DspDraftProposal? =
        next.recoveredDraft ?: next.draftBaseline?.let { baseline -> next.draft?.let { draft ->
            if (draft == baseline.settings && next.presets == baseline.presets && next.presetName.isEmpty() && next.renamePresetId == null) null
            else DspDraftProposal(baseline, DspStored(baseline.revision, draft, next.presets), next.presetName, next.renamePresetId)
        } }

    private fun begin(action: suspend () -> Unit) {
        val ticket = Any()
        operationTicket = ticket
        publish(state.value.copy(working = true, savedFeedback = false, editorIssue = null))
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try { action() }
            catch (cancelled: CancellationException) {
                runtime.endPreview(previewOwner)
                if (operationTicket === ticket) publish(state.value.copy(requiresRead = true, previewEnabled = false))
                throw cancelled
            } catch (_: Exception) {
                runtime.endPreview(previewOwner)
                if (operationTicket === ticket) publish(state.value.copy(requiresRead = true,
                    previewEnabled = false, storageIssue = DspSettingsIssue.STORAGE_UNAVAILABLE))
            } finally {
                if (operationTicket === ticket) {
                    operation = null
                    operationTicket = null
                    pendingSave = null
                    publish(state.value.copy(working = false))
                }
            }
        }
        operation = job
        job.start()
    }

    override fun onCleared() {
        readTicket = null
        recoveredReadEpoch = null
        runtime.endPreview(previewOwner)
        observation?.cancel()
        backupObservation?.cancel()
        runtimeObservation?.cancel()
        operation?.cancel()
        super.onCleared()
    }
}
