package io.github.onlinemo.meloxwatch.ui.library

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.data.library.LibraryTrack
import io.github.onlinemo.meloxwatch.data.library.LibraryViewToken
import io.github.onlinemo.meloxwatch.data.playlists.LocalPlaylistRepository
import io.github.onlinemo.meloxwatch.data.playlists.FrozenPlaylistInput
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistInputPage
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistPageSource
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistReference
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistLimits
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistCatalogPage
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistCatalogView
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistException
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistIssue
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistKind
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistMutation
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistMutationRequest
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistSnapshot
import io.github.onlinemo.meloxwatch.data.playlists.playlistName
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.ui.playlists.playlistReference
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** 关闭只退休这一读 owner；准确重试恢复同一冻结输入，不重新读取或替换原曲目。 */
internal class TrackPlaylistSource(val input: FrozenPlaylistInput, private val reference: PlaylistReference) {
    private var closed = false
    val source = PlaylistPageSource { offset, limit ->
        check(!closed)
        require(offset in 0L..1L && limit in 1..PlaylistLimits.PAGE_SIZE)
        PlaylistInputPage(input, offset, if (offset == 0L) listOf(reference) else emptyList(), true)
    }
    fun close() { closed = true }
    fun renewed() = TrackPlaylistSource(input, reference)
}
internal data class TrackPlaylistAddAttempt(val request: PlaylistMutationRequest, val source: TrackPlaylistSource,
    val target: PlaylistSnapshot? = null)
internal data class TrackPlaylistCreateDraft(
    val ownerId: String,
    val name: String,
    val createRequest: PlaylistMutationRequest? = null,
    val created: PlaylistSnapshot? = null,
    val source: TrackPlaylistSource? = null,
    val add: TrackPlaylistAddAttempt? = null,
)
internal enum class TrackPlaylistNotice { ADDED, CREATED_AND_ADDED, CREATED_RETAINED, CREATION_PENDING }
internal data class TrackPlaylistMessage(val id: String, val notice: TrackPlaylistNotice, val createdName: String? = null)
internal data class LibraryTrackPlaylistsUiState(
    val trackKey: TrackKey? = null,
    val page: PlaylistCatalogPage? = null,
    val membership: Set<String> = emptySet(),
    val firstPage: Boolean = true,
    val create: TrackPlaylistCreateDraft? = null,
    val add: TrackPlaylistAddAttempt? = null,
    val working: Boolean = false,
    val retiring: Boolean = false,
    val issue: PlaylistIssue? = null,
    val message: TrackPlaylistMessage? = null,
) {
    val busy: Boolean get() = working || retiring
}

/** 详情歌单只持一页目录；创建与加入分别保存真实回执，同一加入票据可以准确重试。 */
internal class LibraryTrackPlaylistsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MeloXApplication
    private val playlists: LocalPlaylistRepository = app.playlists
    private val mutableState = MutableStateFlow(LibraryTrackPlaylistsUiState())
    val state = mutableState.asStateFlow()
    private class Binding(val track: LibraryTrack, val view: LibraryViewToken, val navigation: LibraryNavigationOwner, val epoch: Any)
    private var binding: Binding? = null
    private var catalog: PlaylistCatalogView? = null
    private var visible = false
    private var command: Job? = null
    private var cleanup: Job? = null

    fun show(track: LibraryTrack, view: LibraryViewToken, navigation: LibraryNavigationOwner) {
        if (visible && binding?.let { it.track.trackKey == track.trackKey && it.view == view && it.navigation === navigation } == true) return
        hide()
        val previous = binding
        val epoch = app.backupMutationBarrier.captureReadyEpoch() ?: return
        binding = Binding(track, view, navigation, epoch)
        visible = true
        val sameScope = previous != null && previous.track.trackKey == track.trackKey && previous.navigation === navigation && previous.epoch === epoch
        run(afterRetirement = true) {
            if (!sameScope) {
                val old = mutableState.value
                mutableState.value = LibraryTrackPlaylistsUiState(trackKey = track.trackKey, working = true,
                    message = retainedCreationMessage(old.create) ?: old.message)
            } else mutableState.update { state ->
                val draft = state.create
                val source = draft?.source?.renewed()
                val renewed = if (draft == null) null else draft.copy(source = source, add = draft.add?.let { it.copy(source = checkNotNull(source)) })
                state.copy(create = renewed,
                    add = state.add?.let { it.copy(source = it.source.renewed()) })
            }
            load(first = true)
        }
    }

    fun hide() {
        visible = false
        command?.cancel()
        if (cleanup?.isCompleted == false) return
        val owned = catalog
        val stopping = command
        if (owned == null && stopping?.isCompleted != false) return
        mutableState.update { it.copy(retiring = true) }
        lateinit var actual: Job
        actual = viewModelScope.launch(NonCancellable, start = CoroutineStart.LAZY) {
            try {
                stopping?.join()
                try { observeIssuedCreation() }
                finally {
                    mutableState.value.create?.source?.close()
                    mutableState.value.add?.source?.close()
                }
                val ownedCatalog = catalog
                if (ownedCatalog != null) {
                    withTimeout(2_500L) { playlists.closeView(ownedCatalog.viewId) }
                    if (catalog === ownedCatalog) catalog = null
                }
            } catch (failure: Exception) { if (cleanup === actual) fail(failure) }
            finally { if (cleanup === actual) mutableState.update { it.copy(retiring = false) } }
        }
        cleanup = actual
        actual.start()
    }

    fun firstPage() = run { load(first = true) }
    fun nextPage() = run { load(first = false) }

    private suspend fun load(first: Boolean) {
        val owned = requireBinding()
        playlists.initialize()
        if (first) {
            catalog?.let { withContext(NonCancellable) { withTimeout(2_500L) { playlists.closeView(it.viewId) } } }
            catalog = null
        }
        if (catalog == null) withContext(NonCancellable) { catalog = playlists.openCatalogView() }
        val after = if (first) null else mutableState.value.page?.nextCursor ?: return
        val page = playlists.catalogPage(checkNotNull(catalog), after)
        val membership = app.trackPlaylistMembership(page, owned.track.trackKey)
        requireCurrent(owned)
        mutableState.update { it.copy(page = page, membership = membership, firstPage = first, issue = null) }
    }

    fun add(target: PlaylistSnapshot) {
        val state = mutableState.value
        if (state.add != null || state.create != null || target.kind != PlaylistKind.ORDINARY ||
            state.page?.playlists?.none { it == target } != false || target.playlistId in state.membership) return
        run {
            val source = selectedSource(requireBinding())
            val attempt = TrackPlaylistAddAttempt(PlaylistMutationRequest(newId(), target.playlistId, target.revision,
                PlaylistMutation.Add(source.input)), source, target)
            mutableState.update { it.copy(add = attempt) }
            applyAdd(attempt)
        }
    }

    fun retryAdd() = run { mutableState.value.add?.let { applyAdd(it) } }
    fun reloadAddTarget() {
        if (mutableState.value.issue != PlaylistIssue.CONFLICT) return
        run {
            val owned = requireBinding()
            val attempt = mutableState.value.add ?: return@run
            val target = playlists.snapshot(attempt.request.playlistId) ?: throw PlaylistException(PlaylistIssue.NOT_FOUND)
            requireCurrent(owned)
            if (target.kind != PlaylistKind.ORDINARY) throw PlaylistException(PlaylistIssue.AUTOMATIC_MEMBERS)
            mutableState.update { it.copy(add = attempt.copy(target = target,
                request = attempt.request.copy(operationId = newId(), expectedRevision = target.revision)), issue = null) }
        }
    }
    private suspend fun applyAdd(attempt: TrackPlaylistAddAttempt) {
        val owned = requireBinding()
        playlists.apply(attempt.request, attempt.source.source)
        requireCurrent(owned)
        attempt.source.close()
        mutableState.update { it.copy(add = null, message = TrackPlaylistMessage(newId(), TrackPlaylistNotice.ADDED)) }
        load(first = true)
    }

    fun beginCreate(name: String) {
        if (!visible || mutableState.value.busy || mutableState.value.add != null || mutableState.value.create != null) return
        val bounded = name.take(name.offsetByCodePoints(0, minOf(80, name.codePointCount(0, name.length))))
        mutableState.update { it.copy(create = TrackPlaylistCreateDraft(newId(), bounded), issue = null) }
    }
    fun editName(name: String) {
        if (!visible || mutableState.value.busy || name.codePointCount(0, name.length) > 80) return
        mutableState.update { state -> state.copy(create = state.create?.takeIf { it.createRequest == null }?.copy(name = name) ?: state.create) }
    }
    fun createAndAdd() = run {
        val owned = requireBinding()
        var draft = mutableState.value.create ?: return@run
        if (draft.createRequest == null) {
            val name = playlistName(draft.name)
            val source = selectedSource(owned)
            draft = draft.copy(createRequest = PlaylistMutationRequest(newId(), newId(), 0L, PlaylistMutation.Create(name)), source = source)
            mutableState.update { it.copy(create = draft) }
        }
        if (draft.created == null) {
            val request = checkNotNull(draft.createRequest)
            val commit = playlists.apply(request)
            val created = commit.snapshot ?: playlists.snapshot(request.playlistId) ?: throw PlaylistException(PlaylistIssue.NOT_FOUND)
            val source = checkNotNull(draft.source)
            draft = draft.copy(created = created, add = TrackPlaylistAddAttempt(PlaylistMutationRequest(newId(), created.playlistId,
                created.revision, PlaylistMutation.Add(source.input)), source, created))
            mutableState.update { if (it.create?.ownerId == draft.ownerId) it.copy(create = draft) else it }
        }
        currentCoroutineContext().ensureActive()
        requireCurrent(owned)
        val attempt = checkNotNull(draft.add)
        playlists.apply(attempt.request, attempt.source.source)
        requireCurrent(owned)
        attempt.source.close()
        mutableState.update { it.copy(create = null, message = TrackPlaylistMessage(newId(), TrackPlaylistNotice.CREATED_AND_ADDED)) }
        load(first = true)
    }

    /** 明确重载只更新已创建目标的修订号；原创建回执与曲目输入继续保留。 */
    fun reloadCreatedTarget() {
        if (mutableState.value.issue != PlaylistIssue.CONFLICT) return
        run {
            val owned = requireBinding()
            val draft = mutableState.value.create ?: return@run
            val created = draft.created ?: return@run
            val current = playlists.snapshot(created.playlistId) ?: throw PlaylistException(PlaylistIssue.NOT_FOUND)
            requireCurrent(owned)
            if (current.kind != PlaylistKind.ORDINARY) throw PlaylistException(PlaylistIssue.AUTOMATIC_MEMBERS)
            val add = checkNotNull(draft.add)
            mutableState.update { it.copy(create = draft.copy(created = current,
                add = add.copy(target = current, request = add.request.copy(operationId = newId(), expectedRevision = current.revision))), issue = null) }
        }
    }

    fun ownsTrack(key: TrackKey?, navigation: LibraryNavigationOwner): Boolean =
        binding?.let { it.track.trackKey == key && it.navigation === navigation && navigation.isCurrent } == true

    fun back(onRetired: (() -> Unit)? = null): Boolean {
        val hasDraft = mutableState.value.create != null || mutableState.value.add != null
        if (!hasDraft && !visible) return cleanup?.isCompleted == false
        if (!hasDraft && command?.isCompleted != false && cleanup?.isCompleted != false) return false
        val owned = binding
        if (!hasDraft) visible = false
        val stopping = command
        val previous = cleanup
        stopping?.cancel()
        mutableState.update { it.copy(retiring = true) }
        lateinit var actual: Job
        actual = viewModelScope.launch(NonCancellable, start = CoroutineStart.LAZY) {
            try {
                previous?.join()
                stopping?.join()
                try { observeIssuedCreation() }
                finally {
                    mutableState.value.create?.source?.close()
                    mutableState.value.add?.source?.close()
                }
                val retained = retainedCreationMessage(mutableState.value.create)
                mutableState.update { it.copy(create = null, add = null, issue = null, message = retained ?: it.message) }
                if (!hasDraft) {
                    catalog?.let { withTimeout(2_500L) { playlists.closeView(it.viewId) } }
                    catalog = null
                    if (binding === owned && owned?.navigation?.isCurrent == true) onRetired?.invoke()
                }
            } catch (failure: Exception) { if (cleanup === actual) fail(failure) }
            finally { if (cleanup === actual) mutableState.update { it.copy(retiring = false) } }
        }
        cleanup = actual
        actual.start()
        return true
    }
    fun acknowledgeMessage(id: String) { mutableState.update { if (it.message?.id == id) it.copy(message = null) else it } }

    private suspend fun selectedSource(owned: Binding): TrackPlaylistSource {
        val track = app.library.locate(owned.view, owned.track.trackKey)?.track ?: throw PlaylistException(PlaylistIssue.SOURCE_CHANGED)
        requireCurrent(owned)
        return TrackPlaylistSource(FrozenPlaylistInput(newId(), owned.view.revision, 1L), track.playlistReference())
    }
    private suspend fun observeIssuedCreation() {
        val draft = mutableState.value.create ?: return
        val request = draft.createRequest ?: return
        if (draft.created != null) return
        val observed = withTimeout(2_500L) { playlists.snapshot(request.playlistId) } ?: return
        val source = checkNotNull(draft.source)
        mutableState.update { state -> if (state.create?.ownerId != draft.ownerId) state else state.copy(create = draft.copy(created = observed,
            add = TrackPlaylistAddAttempt(PlaylistMutationRequest(newId(), observed.playlistId, observed.revision,
                PlaylistMutation.Add(source.input)), source, observed))) }
    }
    private fun retainedCreationMessage(draft: TrackPlaylistCreateDraft?): TrackPlaylistMessage? {
        val request = draft?.createRequest ?: return null
        return if (draft.created != null) TrackPlaylistMessage(request.operationId, TrackPlaylistNotice.CREATED_RETAINED, draft.created.name)
            else TrackPlaylistMessage(request.operationId, TrackPlaylistNotice.CREATION_PENDING)
    }
    private fun requireBinding(): Binding = checkNotNull(binding).also(::requireCurrent)
    private fun requireCurrent(owned: Binding) {
        if (!visible || binding !== owned || !owned.navigation.isCurrent || !app.backupMutationBarrier.matchesReadyEpoch(owned.epoch))
            throw PlaylistException(PlaylistIssue.SOURCE_CHANGED)
    }
    private fun run(afterRetirement: Boolean = false, action: suspend () -> Unit) {
        if (!visible || command?.isCompleted == false && !afterRetirement) return
        val retiring = cleanup
        mutableState.update { it.copy(working = true, issue = null) }
        lateinit var actual: Job
        actual = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                retiring?.join()
                requireBinding()
                action()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { if (command === actual) fail(failure) }
            finally { if (command === actual) mutableState.update { it.copy(working = false) } }
        }
        command = actual
        actual.start()
    }
    private fun fail(failure: Exception) { mutableState.update { it.copy(issue = (failure as? PlaylistException)?.issue ?: PlaylistIssue.STORAGE_UNAVAILABLE) } }
    override fun onCleared() { hide(); super.onCleared() }
    private fun newId(): String = UUID.randomUUID().toString()
}
