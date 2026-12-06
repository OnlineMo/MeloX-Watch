package io.github.onlinemo.meloxwatch.ui.lyrics.library

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.data.library.LibraryException
import io.github.onlinemo.meloxwatch.data.library.LibraryTrack
import io.github.onlinemo.meloxwatch.data.local.LocalSourceKind
import io.github.onlinemo.meloxwatch.data.local.LocalSourceSpec
import io.github.onlinemo.meloxwatch.data.local.SourceReadException
import io.github.onlinemo.meloxwatch.data.lyrics.LocalLyricsParser
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsDocument
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsEncoding
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsEncodingChoice
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsKind
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsLimits
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsMemoryOwner
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsParseException
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsParseIssue
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsUserOffset
import io.github.onlinemo.meloxwatch.data.lyrics.active.LibraryLyricsContext
import io.github.onlinemo.meloxwatch.data.lyrics.active.LibraryLyricsTextIo
import io.github.onlinemo.meloxwatch.data.lyrics.active.LyricsDocumentResolutionException
import io.github.onlinemo.meloxwatch.data.lyrics.active.LyricsLoadAuthority
import io.github.onlinemo.meloxwatch.data.lyrics.active.lyricsBytesSha256
import io.github.onlinemo.meloxwatch.data.lyrics.active.lyricsResolutionIssue
import io.github.onlinemo.meloxwatch.data.lyrics.active.normalizedLibraryLrc
import io.github.onlinemo.meloxwatch.data.lyrics.load.LocalLyricsLoadResult
import io.github.onlinemo.meloxwatch.data.lyrics.load.LocalLyricsLoader
import io.github.onlinemo.meloxwatch.data.lyrics.load.LyricsDocumentInput
import io.github.onlinemo.meloxwatch.data.lyrics.load.LyricsLoadBinding
import io.github.onlinemo.meloxwatch.data.lyrics.load.LyricsLoadIssue
import io.github.onlinemo.meloxwatch.data.lyrics.load.LyricsLoadRequest
import io.github.onlinemo.meloxwatch.data.lyrics.load.LyricsLoadSelection
import io.github.onlinemo.meloxwatch.data.lyrics.load.LyricsSourceOrigin
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsAssociation
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsLibraryWriteFence
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsTrackCommitResult
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsTrackIssue
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsTrackPreferences
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsTrackReadResult
import io.github.onlinemo.meloxwatch.model.TrackKey
import java.nio.charset.Charset
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class LibraryLyricsSummary(val kind: LyricsKind, val lineCount: Int, val hasWordTimings: Boolean,
    val origin: LyricsSourceOrigin?, val userDelayMs: Int, val hasAssociation: Boolean)
data class LibraryLyricsPreview(val lineCount: Int, val timedLineCount: Int, val hasWordTimings: Boolean,
    val invalidTimes: Int, val kind: LyricsKind)
data class LibraryLyricsPickerRequest(val requestId: String, val trackKey: TrackKey, val export: Boolean = false)
enum class LibraryLyricsNotice { SAVED, CANCELLED, CONFLICT, STALE, EXPORTED, READ_REQUIRED }
data class LibraryTrackLyricsState(
    val trackKey: TrackKey? = null,
    val summary: LibraryLyricsSummary? = null,
    val preferences: LyricsTrackPreferences? = null,
    val text: String = "",
    val preview: LibraryLyricsPreview? = null,
    val offsetDraftMs: Int? = null,
    val working: Boolean = false,
    val analyzing: Boolean = false,
    val retiring: Boolean = false,
    val issue: LyricsLoadIssue? = null,
    val trackIssue: LyricsTrackIssue? = null,
    val notice: LibraryLyricsNotice? = null,
    val pickerRequest: LibraryLyricsPickerRequest? = null,
    val pickerLaunched: Boolean = false,
) {
    val busy: Boolean get() = working || analyzing || retiring
    val hasDraft: Boolean get() = text.isNotEmpty() || preview != null || offsetDraftMs != null || pickerRequest != null
    val canAdjustOffset: Boolean get() = summary?.kind == LyricsKind.SYNCHRONIZED && preferences != null
}

/** Library management owns a selected row and no media clock, queue command or external-lyrics lease. */
class LibraryTrackLyricsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MeloXApplication
    private val authority = LyricsLoadAuthority()
    private val loader = LocalLyricsLoader.android(app, app.localProviderIo, app.library, app.localSources, authority::isCurrent)
    private val textIo = LibraryLyricsTextIo(app, app.localProviderIo)
    private val mutable = MutableStateFlow(LibraryTrackLyricsState())
    val state = mutable.asStateFlow()
    private val active = AtomicReference<Visit?>()
    private var selected: LibraryTrack? = null
    @Volatile private var visible = false
    private var generation = 0L
    private var activation: Job? = null
    private var operation: Job? = null
    private var parsing: Job? = null
    private var pageMemory: LyricsMemoryOwner.Lease? = null
    private var draftMemory: LyricsMemoryOwner.Lease? = null
    private val textDrafts = MutableStateFlow<TextDraft?>(null)
    private var context: LibraryLyricsContext? = null
    private var prepared: Preview? = null
    private var acquired: LyricsLoadRequest? = null
    private var returned: PickerResult? = null
    private var pickerProposal: PickerProposal? = null
    private var offsetProposal: OffsetProposal? = null
    private var readRequired = false

    private class Visit(val track: LibraryTrack, val generation: Long) { @Volatile var epoch: Any? = null }
    private data class TextDraft(val ticket: Any, val visit: Visit, val text: String,
        val context: LibraryLyricsContext?, val preferences: LyricsTrackPreferences?, val epoch: Any?)
    private data class Preview(val visit: Visit, val context: LibraryLyricsContext, val preferences: LyricsTrackPreferences,
        val epoch: Any, val bytes: ByteArray, val document: LyricsDocument, val input: LyricsDocumentInput?)
    private data class PickerResult(val request: LibraryLyricsPickerRequest, val uri: String, val flags: Int)
    private data class PickerProposal(val request: LibraryLyricsPickerRequest, val track: LibraryTrack,
        val context: LibraryLyricsContext, val preferences: LyricsTrackPreferences, val epoch: Any)
    private data class OffsetProposal(val visit: Visit, val context: LibraryLyricsContext,
        val preferences: LyricsTrackPreferences, val epoch: Any)

    fun begin(track: LibraryTrack) {
        val prior = selected
        if (prior != null && sameTrack(prior, track)) { selected = track; return }
        retire(preserveDraft = false)
        selected = track
        readRequired = false
        mutable.value = LibraryTrackLyricsState(trackKey = track.trackKey)
        if (visible) activate()
    }

    fun setVisible(value: Boolean) {
        if (visible == value) return
        visible = value
        if (value) activate() else retire(preserveDraft = true)
    }

    private fun activate() {
        val track = selected ?: return
        val oldOperation = operation
        val oldParsing = parsing
        activation?.cancel()
        mutable.update { it.copy(retiring = oldOperation?.isCompleted == false || oldParsing?.isCompleted == false) }
        activation = viewModelScope.launch {
            oldOperation?.join(); oldParsing?.join()
            if (!visible || selected?.let { sameTrack(it, track) } != true) return@launch
            if (generation == Long.MAX_VALUE) { mutable.update { it.copy(issue = LyricsLoadIssue.STALE_REQUEST, retiring = false) }; return@launch }
            val visit = Visit(track, ++generation)
            val memory = draftMemory?.retain() ?: app.lyricsMemory.acquire(visit)
            draftMemory?.close(); draftMemory = null
            if (memory == null) { mutable.update { it.copy(issue = LyricsLoadIssue.BUSY, retiring = false) }; return@launch }
            pageMemory = memory
            active.set(visit)
            mutable.update { it.copy(retiring = false, issue = null) }
            startParser(visit)
            run(visit) {
                val result = returned?.takeIf { it.request == mutable.value.pickerRequest }
                if (result != null) {
                    returned = null
                    mutable.update { it.copy(pickerRequest = null, pickerLaunched = false) }
                    consumePicker(visit, result)
                } else loadCurrent(visit)
                if (mutable.value.text.isNotEmpty() && prepared == null) enqueueText(visit)
            }
        }
    }

    private fun retire(preserveDraft: Boolean) {
        active.getAndSet(null)
        acquired?.let(authority::retire); acquired = null
        activation?.cancel(); operation?.cancel(); parsing?.cancel()
        context = null; prepared = null; textDrafts.value = null
        offsetProposal = null
        draftMemory?.close(); draftMemory = null
        if (preserveDraft && (mutable.value.text.isNotEmpty() || mutable.value.pickerRequest != null)) draftMemory = pageMemory
        else pageMemory?.close()
        pageMemory = null
        mutable.update { it.copy(preview = null, analyzing = false,
            working = false, retiring = operation?.isCompleted == false || parsing?.isCompleted == false,
            text = if (preserveDraft) it.text else "", offsetDraftMs = null,
            pickerRequest = if (preserveDraft) it.pickerRequest else null,
            pickerLaunched = preserveDraft && it.pickerLaunched) }
        if (!preserveDraft) { returned = null; pickerProposal = null }
        val retiredOperation = operation
        val retiredParsing = parsing
        val retired: (Throwable?) -> Unit = {
            viewModelScope.launch {
                if (active.get() == null && operation === retiredOperation && parsing === retiredParsing &&
                    retiredOperation?.isCompleted != false && retiredParsing?.isCompleted != false)
                    mutable.update { it.copy(retiring = false) }
            }
        }
        retiredOperation?.invokeOnCompletion(retired)
        retiredParsing?.invokeOnCompletion(retired)
    }

    fun retry() {
        if (!visible || mutable.value.busy) return
        val visit = active.get()
        if (visit == null) activate() else run(visit) {
            loadCurrent(visit)
            if (mutable.value.text.isNotEmpty()) enqueueText(visit)
        }
    }

    fun editText(value: String) {
        val visit = active.get() ?: return
        if (!current(visit) || mutable.value.working || mutable.value.retiring) return
        if (value.length > LyricsLimits.INPUT_BYTES / 2) { mutable.update { it.copy(issue = LyricsLoadIssue.INPUT_TOO_LARGE) }; return }
        prepared = null
        mutable.update { it.copy(text = value, preview = null, issue = null, notice = null) }
        enqueueText(visit)
    }

    private fun enqueueText(visit: Visit) {
        textDrafts.value = mutable.value.text.takeIf(String::isNotEmpty)?.let {
            TextDraft(Any(), visit, it, context, mutable.value.preferences, visit.epoch)
        }
    }

    private fun startParser(visit: Visit) {
        parsing = viewModelScope.launch {
            textDrafts.collectLatest { draft ->
                if (draft == null || draft.visit !== visit || !current(visit)) return@collectLatest
                val memory = pageMemory?.retain() ?: return@collectLatest
                mutable.update { it.copy(analyzing = true, preview = null) }
                try {
                    val bytes = withContext(Dispatchers.Default) { draft.text.toByteArray(Charsets.UTF_8) }
                    if (bytes.size !in 1..LyricsLimits.INPUT_BYTES) throw LyricsDocumentResolutionException(LyricsLoadIssue.INPUT_TOO_LARGE)
                    val document = parser(memory, bytes.size, draft.text.length).parse(bytes, LyricsEncodingChoice.UTF8)
                    if (!current(visit) || textDrafts.value !== draft) return@collectLatest
                    val local = draft.context
                    val preferences = draft.preferences
                    val epoch = draft.epoch
                    if (!app.backupMutationBarrier.matchesReadyEpoch(epoch)) throw LyricsDocumentResolutionException(LyricsLoadIssue.STALE_REQUEST)
                    prepared = if (local != null && preferences != null && epoch != null)
                        Preview(visit, local, preferences, epoch, bytes, document, null) else null
                    mutable.update { it.copy(preview = document.preview(), issue = if (prepared == null) LyricsLoadIssue.SOURCE_UNAVAILABLE else null) }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Throwable) { if (current(visit) && textDrafts.value === draft) publish(failure) }
                finally {
                    memory.close()
                    if (current(visit) && (textDrafts.value === draft || textDrafts.value == null)) mutable.update { it.copy(analyzing = false) }
                }
            }
        }
    }

    fun requestDocument(): LibraryLyricsPickerRequest? = requestPicker(export = false)
    fun requestExport(): LibraryLyricsPickerRequest? = requestPicker(export = true)
    private fun requestPicker(export: Boolean): LibraryLyricsPickerRequest? {
        val visit = active.get() ?: return null
        val local = context ?: return null
        val preferences = mutable.value.preferences ?: return null
        val epoch = visit.epoch ?: return null
        if (!current(visit) || mutable.value.busy || mutable.value.pickerRequest != null || readRequired) return null
        if (export && mutable.value.summary?.kind?.let { it != LyricsKind.EMPTY } != true) return null
        if (!app.backupMutationBarrier.matchesReadyEpoch(epoch)) {
            publish(LyricsDocumentResolutionException(LyricsLoadIssue.STALE_REQUEST)); return null
        }
        return LibraryLyricsPickerRequest(UUID.randomUUID().toString(), visit.track.trackKey, export).also { request ->
            pickerProposal = PickerProposal(request, visit.track, local, preferences, epoch)
            mutable.update { it.copy(pickerRequest = request, pickerLaunched = false, notice = null) }
        }
    }
    fun pickerLaunched(requestId: String) {
        mutable.update { if (it.pickerRequest?.requestId == requestId) it.copy(pickerLaunched = true) else it }
    }
    fun pickerUnavailable(requestId: String) {
        if (mutable.value.pickerRequest?.requestId != requestId) return
        returned = null; pickerProposal = null
        mutable.update { it.copy(pickerRequest = null, pickerLaunched = false, issue = LyricsLoadIssue.SOURCE_UNAVAILABLE) }
    }
    fun documentPicked(requestId: String, uri: String?, flags: Int) = picked(requestId, uri, flags, export = false)
    fun exportPicked(requestId: String, uri: String?, flags: Int) = picked(requestId, uri, flags, export = true)
    private fun picked(requestId: String, uri: String?, flags: Int, export: Boolean) {
        val request = mutable.value.pickerRequest?.takeIf { it.requestId == requestId && it.export == export } ?: return
        if (request.trackKey != selected?.trackKey || uri == null) {
            returned = null; pickerProposal = null
            mutable.update { it.copy(pickerRequest = null, pickerLaunched = false, notice = LibraryLyricsNotice.CANCELLED) }
            return
        }
        if (uri.length > 8_192 || uri.any(Char::isISOControl)) {
            returned = null; pickerProposal = null
            mutable.update { it.copy(pickerRequest = null, pickerLaunched = false) }
            publish(LyricsDocumentResolutionException(LyricsLoadIssue.INVALID_INPUT)); return
        }
        val result = PickerResult(request, uri, flags)
        val visit = active.get()
        if (!visible || visit == null || mutable.value.busy) { returned = result; return }
        run(visit) {
            mutable.update { it.copy(pickerRequest = null, pickerLaunched = false) }
            consumePicker(visit, result)
        }
    }
    private suspend fun consumePicker(visit: Visit, result: PickerResult) {
        val proposal = pickerProposal?.takeIf { it.request == result.request && sameTrack(it.track, visit.track) }
            ?: throw LyricsDocumentResolutionException(LyricsLoadIssue.STALE_REQUEST)
        try {
            // A STOP/return may revalidate the same chooser, but must not replace its old READY epoch.
            visit.epoch = proposal.epoch
            ensureContext(visit, proposal.context, proposal.epoch)
            if (readPreferences(visit) != proposal.preferences) throw LyricsDocumentResolutionException(LyricsLoadIssue.STALE_REQUEST)
            context = proposal.context
            if (result.request.export) export(visit, result, proposal) else previewFile(visit, result, proposal)
        } finally { if (pickerProposal === proposal) pickerProposal = null }
    }

    private suspend fun previewFile(visit: Visit, result: PickerResult, proposal: PickerProposal) {
        val memory = pageMemory ?: throw LyricsDocumentResolutionException(LyricsLoadIssue.BUSY)
        textDrafts.value = null; prepared = null
        mutable.update { it.copy(preview = null) }
        val local = proposal.context
        val preferences = proposal.preferences
        ensureContext(visit, local, proposal.epoch)
        val input = app.lyricsDocuments.preview(result.uri, result.flags, visit.generation, LyricsEncodingChoice.AUTO_BOM_OR_UTF8)
        app.localSources.verifyObservedCandidate(input.source, input.candidate)
        val bytes = textIo.read(input)
        app.localSources.verifyObservedCandidate(input.source, input.candidate)
        val document = parser(memory, bytes.size, bytes.size + mutable.value.text.length).parse(bytes)
        val text = withContext(Dispatchers.Default) {
            when (document.encoding) {
                LyricsEncoding.UTF8 -> String(bytes, Charsets.UTF_8)
                LyricsEncoding.UTF16_LE -> String(bytes, Charsets.UTF_16LE)
                LyricsEncoding.UTF16_BE -> String(bytes, Charsets.UTF_16BE)
                LyricsEncoding.GB18030 -> String(bytes, Charset.forName("GB18030"))
            }.removePrefix("\uFEFF")
        }
        if (text.length > LyricsLimits.INPUT_BYTES / 2) throw LyricsDocumentResolutionException(LyricsLoadIssue.INPUT_TOO_LARGE)
        ensureContext(visit, local, proposal.epoch)
        prepared = Preview(visit, local, preferences, proposal.epoch, bytes, document,
            input.copy(expectedContentSha256 = lyricsBytesSha256(bytes)))
        mutable.update { it.copy(text = text, preview = document.preview(), preferences = preferences, issue = null,
            summary = if (it.preferences?.revision == preferences.revision) it.summary else
                LibraryLyricsSummary(LyricsKind.EMPTY, 0, false, null, preferences.userDelayMs, preferences.primary != null)) }
    }

    fun confirmPreview() {
        val preview = prepared ?: return
        if (!current(preview.visit) || mutable.value.busy || mutable.value.pickerRequest != null ||
            mutable.value.issue != null || mutable.value.trackIssue != null || readRequired || preview.document.kind == LyricsKind.EMPTY) return
        run(preview.visit) {
            if (!app.backupMutationBarrier.matchesReadyEpoch(preview.epoch)) throw LyricsDocumentResolutionException(LyricsLoadIssue.STALE_REQUEST)
            ensureContext(preview.visit, preview.context)
            val hash = lyricsBytesSha256(preview.bytes)
            if (preview.input != null) {
                val pin = app.lyricsDocuments.prepareAssociation(preview.input, hash)
                try { commit(preview.visit, preview.context, preview.preferences, preview.preferences.copy(primary = pin.association), preview.epoch) }
                finally { pin.release() }
            } else {
                val pin = app.lyricsCopies.createConfirmedMetadata(preview.bytes, hash)
                try {
                    val source = LocalSourceSpec("lyrics:" + UUID.randomUUID().toString(), LocalSourceKind.DOCUMENT, pin.uri)
                    val observed = app.localSources.observe(source)
                    val association = LyricsAssociation(observed.root.objectId, observed.source.sourceId, pin.uri, 0, LyricsEncodingChoice.UTF8, hash)
                    commit(preview.visit, preview.context, preview.preferences, preview.preferences.copy(primary = association), preview.epoch)
                } finally { pin.release() }
            }
        }
    }

    fun cancelPreview() {
        cancelRunning()
        textDrafts.value = null; prepared = null
        mutable.update { it.copy(text = "", preview = null, notice = LibraryLyricsNotice.CANCELLED) }
    }
    fun clearAssociation() {
        val visit = active.get() ?: return
        val local = context ?: return
        val preferences = mutable.value.preferences ?: return
        val epoch = visit.epoch ?: return
        if (!current(visit) || mutable.value.busy || mutable.value.pickerRequest != null || readRequired) return
        run(visit) {
            ensureContext(visit, local)
            commit(visit, local, preferences, preferences.copy(primary = null), epoch)
        }
    }
    fun editOffset(value: Int) {
        val visit = active.get() ?: return
        val local = context ?: return
        val preferences = mutable.value.preferences ?: return
        val epoch = visit.epoch ?: return
        if (!current(visit) || mutable.value.busy || mutable.value.pickerRequest != null || readRequired || !mutable.value.canAdjustOffset) return
        if (!app.backupMutationBarrier.matchesReadyEpoch(epoch)) { publish(LyricsDocumentResolutionException(LyricsLoadIssue.STALE_REQUEST)); return }
        if (offsetProposal?.visit !== visit) offsetProposal = OffsetProposal(visit, local, preferences, epoch)
        val bounded = ((value.toDouble() / LyricsUserOffset.STEP_MS).roundToInt().toLong() * LyricsUserOffset.STEP_MS)
            .coerceIn(-LyricsUserOffset.MAX_DELAY_MS.toLong(), LyricsUserOffset.MAX_DELAY_MS.toLong()).toInt()
        mutable.update { it.copy(offsetDraftMs = bounded, notice = null) }
    }
    fun confirmOffset() {
        val visit = active.get() ?: return
        val proposal = offsetProposal ?: return
        val offset = mutable.value.offsetDraftMs ?: return
        if (!current(visit) || mutable.value.busy || mutable.value.pickerRequest != null || readRequired ||
            !mutable.value.canAdjustOffset || proposal.visit !== visit) return
        run(visit) {
            if (!app.backupMutationBarrier.matchesReadyEpoch(proposal.epoch)) throw LyricsDocumentResolutionException(LyricsLoadIssue.STALE_REQUEST)
            ensureContext(visit, proposal.context)
            commit(visit, proposal.context, proposal.preferences, proposal.preferences.copy(userDelayMs = offset), proposal.epoch)
        }
    }
    fun cancelOffset() { cancelRunning(); offsetProposal = null; mutable.update { it.copy(offsetDraftMs = null) } }
    fun resetOffset() = editOffset(0)

    private fun cancelRunning() {
        if (operation?.isCompleted == false) {
            operation?.cancel()
            mutable.update { it.copy(retiring = true) }
        }
    }

    /** Back clears the uncommitted layer before host navigation; busy work retains its retirement. */
    fun back(): Boolean {
        if (mutable.value.busy) {
            operation?.cancel(); textDrafts.value = null; prepared = null; offsetProposal = null
            mutable.update { it.copy(text = "", preview = null, offsetDraftMs = null,
                pickerRequest = null, pickerLaunched = false, retiring = operation?.isCompleted == false) }
            returned = null; pickerProposal = null
            return true
        }
        if (mutable.value.hasDraft) {
            cancelPreview(); cancelOffset()
            mutable.update { it.copy(pickerRequest = null, pickerLaunched = false) }
            returned = null; pickerProposal = null
            return true
        }
        return false
    }

    private suspend fun loadCurrent(visit: Visit, forExport: Boolean = false): LocalLyricsLoadResult.Loaded? {
        val local = freshContext(visit)
        val preferences = readPreferences(visit)
        mutable.update { it.copy(preferences = preferences) }
        val input = preferences.primary?.let { app.lyricsDocuments.resolve(it, visit.generation) }
        val binding = local.binding(visit)
        val request = LyricsLoadRequest(binding, LyricsLoadSelection.Automatic(input, local.local.siblingScope),
            maxAccountedBytes = availableBytes(forExport))
        acquired?.let(authority::retire)
        acquired = request; authority.install(request)
        return when (val loaded = loader.load(request)) {
            is LocalLyricsLoadResult.Loaded -> {
                ensureContext(visit, local)
                mutable.update { it.copy(summary = LibraryLyricsSummary(loaded.document.kind, loaded.document.sourceLines.size,
                    loaded.document.hasWordTimings, loaded.source.origin, preferences.userDelayMs, preferences.primary != null), issue = null) }
                loaded
            }
            is LocalLyricsLoadResult.Unavailable -> {
                checkCurrent(visit)
                mutable.update { it.copy(summary = LibraryLyricsSummary(LyricsKind.EMPTY, 0, false, null,
                    preferences.userDelayMs, preferences.primary != null), issue = loaded.failure.issue) }
                null
            }
        }
    }

    private suspend fun freshContext(visit: Visit): LibraryLyricsContext {
        checkCurrent(visit)
        app.requireBackupStorageReady(); app.fileOperations.assertPlaybackReadable()
        val epoch = app.backupMutationBarrier.captureReadyEpoch() ?: throw LyricsDocumentResolutionException(LyricsLoadIssue.BUSY)
        val local = app.lyricsContexts.resolveLibrary(visit.track)
        if (!app.validateLyricsContext(local.local) || !app.backupMutationBarrier.matchesReadyEpoch(epoch))
            throw LyricsDocumentResolutionException(LyricsLoadIssue.SOURCE_CHANGED)
        checkCurrent(visit)
        visit.epoch = epoch; context = local
        return local
    }
    private suspend fun ensureContext(visit: Visit, expected: LibraryLyricsContext, epoch: Any? = visit.epoch) {
        checkCurrent(visit)
        if (!app.backupMutationBarrier.matchesReadyEpoch(epoch) || !app.validateLyricsContext(expected.local) ||
            app.lyricsContexts.resolveLibrary(visit.track) != expected) throw LyricsDocumentResolutionException(LyricsLoadIssue.SOURCE_CHANGED)
        checkCurrent(visit)
        if (!app.backupMutationBarrier.matchesReadyEpoch(epoch)) throw LyricsDocumentResolutionException(LyricsLoadIssue.STALE_REQUEST)
    }
    private suspend fun readPreferences(visit: Visit): LyricsTrackPreferences {
        val result = app.lyricsTracks.read(visit.track.trackKey)
        checkCurrent(visit)
        if (!app.backupMutationBarrier.matchesReadyEpoch(visit.epoch)) throw LyricsDocumentResolutionException(LyricsLoadIssue.STALE_REQUEST)
        return when (result) {
            is LyricsTrackReadResult.Ready -> {
                readRequired = false
                mutable.update { if (it.notice == LibraryLyricsNotice.READ_REQUIRED) it.copy(notice = null) else it }
                result.preferences
            }
            is LyricsTrackReadResult.Unavailable -> { mutable.update { it.copy(trackIssue = result.issue) }; throw LyricsDocumentResolutionException(LyricsLoadIssue.SOURCE_UNAVAILABLE) }
        }
    }
    private suspend fun commit(visit: Visit, local: LibraryLyricsContext, before: LyricsTrackPreferences,
        next: LyricsTrackPreferences, epoch: Any) {
        checkCurrent(visit)
        readRequired = true
        val result = app.lyricsTracks.commitLibrary(before.revision, next,
            LyricsLibraryWriteFence(local.binding(visit), local.local.audio.aliasId, local.trackVersionId)) {
            current(visit) && app.backupMutationBarrier.matchesReadyEpoch(epoch)
        }
        checkCurrent(visit)
        if (result !is LyricsTrackCommitResult.Failed) readRequired = false
        when (result) {
            is LyricsTrackCommitResult.Saved, is LyricsTrackCommitResult.Unchanged -> {
                val actual = if (result is LyricsTrackCommitResult.Saved) result.preferences else (result as LyricsTrackCommitResult.Unchanged).preferences
                textDrafts.value = null; prepared = null; offsetProposal = null
                mutable.update { it.copy(preferences = actual, text = "", preview = null, offsetDraftMs = null,
                    notice = LibraryLyricsNotice.SAVED, issue = null, trackIssue = null) }
                loadCurrent(visit)
            }
            is LyricsTrackCommitResult.Conflict -> {
                prepared = null; offsetProposal = null
                mutable.update { it.copy(preferences = result.current, preview = null,
                    notice = LibraryLyricsNotice.CONFLICT, issue = LyricsLoadIssue.STALE_REQUEST) }
            }
            is LyricsTrackCommitResult.Stale -> {
                prepared = null; offsetProposal = null
                mutable.update { it.copy(preview = null, notice = LibraryLyricsNotice.STALE, issue = LyricsLoadIssue.STALE_REQUEST) }
            }
            is LyricsTrackCommitResult.Failed -> {
                prepared = null; offsetProposal = null
                mutable.update { it.copy(preview = null, trackIssue = result.issue, issue = LyricsLoadIssue.IO_FAILURE,
                    notice = LibraryLyricsNotice.READ_REQUIRED) }
            }
        }
    }
    private suspend fun export(visit: Visit, result: PickerResult, proposal: PickerProposal) {
        prepared = null; textDrafts.value = null; mutable.update { it.copy(preview = null) }
        val loaded = loadCurrent(visit, forExport = true) ?: throw LyricsDocumentResolutionException(LyricsLoadIssue.NO_LYRICS)
        val request = acquired ?: throw LyricsDocumentResolutionException(LyricsLoadIssue.STALE_REQUEST)
        if (!loader.validate(request, loaded)) throw LyricsDocumentResolutionException(LyricsLoadIssue.SOURCE_CHANGED)
        val bytes = normalizedLibraryLrc(loaded.document)
        ensureContext(visit, proposal.context, proposal.epoch)
        if (readPreferences(visit) != proposal.preferences) throw LyricsDocumentResolutionException(LyricsLoadIssue.STALE_REQUEST)
        val forbidden = setOfNotNull(context?.local?.audio?.location?.uri, mutable.value.preferences?.primary?.uri,
            mutable.value.preferences?.translation?.uri)
        textIo.export(result.uri, result.flags, bytes, forbidden) {
            current(visit) && app.backupMutationBarrier.matchesReadyEpoch(proposal.epoch)
        }
        checkCurrent(visit)
        mutable.update { it.copy(notice = LibraryLyricsNotice.EXPORTED) }
        if (mutable.value.text.isNotEmpty()) enqueueText(visit)
    }

    private fun run(visit: Visit, action: suspend () -> Unit) {
        if (!current(visit) || operation?.isCompleted == false || mutable.value.retiring) return
        val memory = pageMemory?.retain() ?: return
        val reads = app.localProviderIo.trackReads()
        mutable.update { it.copy(working = true, issue = null, trackIssue = null) }
        val command = viewModelScope.launch(reads) {
            try { action() }
            catch (cancelled: CancellationException) {
                if (current(visit)) {
                    prepared = null; offsetProposal = null
                    mutable.update { it.copy(preview = null, notice = if (readRequired) LibraryLyricsNotice.READ_REQUIRED else LibraryLyricsNotice.CANCELLED,
                        issue = if (readRequired) LyricsLoadIssue.STALE_REQUEST else it.issue) }
                }
                throw cancelled
            }
            catch (failure: Throwable) { if (current(visit)) publish(failure) }
            finally {
                withContext(NonCancellable) { reads.awaitRetired() }
                memory.close()
                if (active.get() === visit || active.get() == null) mutable.update { it.copy(working = false, retiring = false) }
            }
        }
        operation = command
        command.invokeOnCompletion {
            viewModelScope.launch {
                val result = returned?.takeIf { it.request == mutable.value.pickerRequest }
                if (current(visit) && operation === command && result != null) {
                    returned = null
                    mutable.update { it.copy(pickerRequest = null, pickerLaunched = false) }
                    run(visit) { consumePicker(visit, result) }
                }
            }
        }
    }
    private fun parser(memory: LyricsMemoryOwner.Lease, bytes: Int, characters: Int): LocalLyricsParser {
        val bound = memory.maxAccountedBytes - bytes.toLong() * 2L - characters.toLong() * 2L - 65_536L
        if (bound <= 0) throw LyricsDocumentResolutionException(LyricsLoadIssue.MEMORY_LIMIT)
        return LocalLyricsParser(LyricsLimits(maxAccountedBytes = bound))
    }
    private fun availableBytes(forExport: Boolean): Long = (checkNotNull(pageMemory).maxAccountedBytes - mutable.value.text.length.toLong() * 2L -
        (if (forExport) 2L * LyricsLimits.INPUT_BYTES else 0L) - 65_536L).coerceAtLeast(1L)
    private fun LibraryLyricsContext.binding(visit: Visit): LyricsLoadBinding {
        val audio = local.audio
        return LyricsLoadBinding(audio.trackKey, audio.location.locationId, audio.location.contentRevision,
            audio.source.spec.sourceId, audio.source.revision, audio.source.authEpoch, visit.generation, visit.generation)
    }
    private fun current(visit: Visit): Boolean = visible && active.get() === visit
    private suspend fun checkCurrent(visit: Visit) {
        currentCoroutineContext().ensureActive()
        if (!current(visit)) throw LyricsDocumentResolutionException(LyricsLoadIssue.STALE_REQUEST)
    }
    private fun publish(failure: Throwable) {
        val issue = when (failure) {
            is LyricsDocumentResolutionException -> failure.issue
            is SourceReadException -> failure.lyricsResolutionIssue()
            is LyricsParseException -> when (failure.issue) {
                LyricsParseIssue.MEMORY_LIMIT -> LyricsLoadIssue.MEMORY_LIMIT
                LyricsParseIssue.INPUT_TOO_LARGE -> LyricsLoadIssue.INPUT_TOO_LARGE
                else -> LyricsLoadIssue.PARSE_FAILED
            }
            is LibraryException -> LyricsLoadIssue.SOURCE_CHANGED
            is OutOfMemoryError -> LyricsLoadIssue.MEMORY_LIMIT
            else -> LyricsLoadIssue.IO_FAILURE
        }
        if (readRequired) { prepared = null; offsetProposal = null }
        mutable.update { it.copy(issue = issue, analyzing = false,
            preview = if (readRequired) null else it.preview,
            notice = if (readRequired) LibraryLyricsNotice.READ_REQUIRED else it.notice) }
    }
    private fun LyricsDocument.preview() = LibraryLyricsPreview(sourceLines.size, timeline.size, hasWordTimings,
        diagnostics.invalidLineTimestampCount + diagnostics.invalidWordTimingLineCount, kind)
    private fun sameTrack(first: LibraryTrack, second: LibraryTrack): Boolean = first.trackKey == second.trackKey &&
        first.location == second.location && first.aliasId == second.aliasId && first.cueReference == second.cueReference
    override fun onCleared() { visible = false; retire(preserveDraft = false); super.onCleared() }
}
