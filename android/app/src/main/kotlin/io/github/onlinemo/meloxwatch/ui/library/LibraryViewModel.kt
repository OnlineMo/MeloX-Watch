package io.github.onlinemo.meloxwatch.ui.library

import android.app.Application
import android.os.Bundle
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.data.backup.BackupException
import io.github.onlinemo.meloxwatch.data.backup.BackupIssue
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkRefreshController
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkRefreshPhase
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkRefreshRequest
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkRefreshState
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkException
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkIssue
import io.github.onlinemo.meloxwatch.data.imports.ImportIssue
import io.github.onlinemo.meloxwatch.data.local.SourceReadException
import io.github.onlinemo.meloxwatch.data.local.SourceReadIssue
import io.github.onlinemo.meloxwatch.data.library.LibraryCursor
import io.github.onlinemo.meloxwatch.data.library.LibraryException
import io.github.onlinemo.meloxwatch.data.library.LibraryFavoriteSnapshot
import io.github.onlinemo.meloxwatch.data.library.LibraryFolder
import io.github.onlinemo.meloxwatch.data.library.LibraryFolderPage
import io.github.onlinemo.meloxwatch.data.library.LibraryGroup
import io.github.onlinemo.meloxwatch.data.library.LibraryGroupKind
import io.github.onlinemo.meloxwatch.data.library.LibraryGroupPage
import io.github.onlinemo.meloxwatch.data.library.LibraryIssue
import io.github.onlinemo.meloxwatch.data.library.LibraryOverview
import io.github.onlinemo.meloxwatch.data.library.LibraryPage
import io.github.onlinemo.meloxwatch.data.library.LibraryQuery
import io.github.onlinemo.meloxwatch.data.library.LibrarySection
import io.github.onlinemo.meloxwatch.data.library.LibraryTrack
import io.github.onlinemo.meloxwatch.data.library.LibraryViewToken
import io.github.onlinemo.meloxwatch.data.library.LocalLibraryRepository
import io.github.onlinemo.meloxwatch.data.preferences.PreferencesState
import io.github.onlinemo.meloxwatch.data.preferences.PreferencesWriteResult
import io.github.onlinemo.meloxwatch.data.queue.QueueStoreException
import io.github.onlinemo.meloxwatch.data.queue.QueueStoreIssue
import io.github.onlinemo.meloxwatch.model.LibraryLayout
import io.github.onlinemo.meloxwatch.model.CoverRefreshScope
import io.github.onlinemo.meloxwatch.model.LibraryListContext
import io.github.onlinemo.meloxwatch.model.LibrarySort
import io.github.onlinemo.meloxwatch.model.LibrarySortField
import io.github.onlinemo.meloxwatch.model.QueueMode
import io.github.onlinemo.meloxwatch.model.SongTapPolicy
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.model.UserPreferences
import io.github.onlinemo.meloxwatch.playback.LibraryQueueAction
import io.github.onlinemo.meloxwatch.playback.LibraryQueueCommand
import io.github.onlinemo.meloxwatch.ui.ProbePaneNavigationCapture
import io.github.onlinemo.meloxwatch.ui.ProbePaneVisit
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext

enum class LibraryScreen { ALL, SEARCH, ALBUMS, ARTISTS, FOLDERS, RECENT, DETAIL, SOURCES, HISTORY, STATISTICS }
enum class LibraryLevel { ROOT, LOCAL_HOME, BROWSE }
enum class LibraryDetailSection { INFO, LYRICS, MORE }
enum class LibraryDetailPanel { TRACK, LYRICS, DISPLAY_NAME }
data class LibraryDisplayNameEdit(val trackKey: TrackKey, val revision: Long, val name: String, val readEpoch: Any)

/** A real navigation retires this owner; Activity STOP/recreation does not grant a new route. */
class LibraryNavigationOwner internal constructor() {
    val savedStateId: String = UUID.randomUUID().toString()
    @Volatile var isCurrent: Boolean = true
        private set
    internal fun retire() { isCurrent = false }
    override fun toString(): String = "LibraryNavigationOwner"
}

data class LibrarySortEdit(val base: UserPreferences, val context: LibraryListContext, val sort: LibrarySort)

data class LibraryGroupSelection(val kind: LibraryGroupKind, val key: String, val title: String?, val subtitle: String?)

private data class LibraryGroupOrigin(
    val screen: LibraryScreen,
    val group: LibraryGroupSelection?,
    val afterKey: String?,
    val scrollId: String,
    val revision: Long?,
    val anchor: TrackKey?,
)

private data class LibrarySearchOrigin(
    val screen: LibraryScreen,
    val level: LibraryLevel,
    val browseParent: LibraryLevel,
    val context: LibraryListContext,
    val query: LibraryQuery,
    val folder: LibraryFolder?,
    val detail: LibraryTrack?,
    val parentScreen: LibraryScreen,
    val anchor: TrackKey?,
    val group: LibraryGroupSelection?,
    val groupAfterKey: String?,
    val scrollId: String,
    val revision: Long?,
)

/** Confirmation stays in memory; restoring navigation must never repeat a playback operation. */
data class LibraryPlayDraft(
    val command: LibraryQueueCommand,
    val previousCount: Long,
    val selectedTitle: String?,
    val submittedAction: LibraryQueueAction? = null,
)

data class LibraryUiState(
    val screen: LibraryScreen = LibraryScreen.ALL,
    val level: LibraryLevel = LibraryLevel.BROWSE,
    val browseParent: LibraryLevel = LibraryLevel.LOCAL_HOME,
    val context: LibraryListContext = LibraryListContext.ALL,
    val query: LibraryQuery = LibraryQuery(),
    val searchDraft: String = "",
    val searchSubmitted: Boolean = false,
    val searchInputValid: Boolean = true,
    val overview: LibraryOverview? = null,
    val page: LibraryPage? = null,
    val pageStart: Long = 0L,
    val groupPage: LibraryGroupPage? = null,
    val groupPageKind: LibraryGroupKind? = null,
    val groupPageOwner: LibraryNavigationOwner? = null,
    val group: LibraryGroupSelection? = null,
    val groupAfterKey: String? = null,
    val browseScrollId: String = UUID.randomUUID().toString(),
    val groupScrollIds: List<String> = emptyList(),
    val browseRevision: Long? = null,
    val browseWindowIdentity: String? = null,
    val folderPage: LibraryFolderPage? = null,
    val folder: LibraryFolder? = null,
    val sections: List<LibrarySection> = emptyList(),
    val detail: LibraryTrack? = null,
    val loading: Boolean = false,
    val showingPreviousData: Boolean = false,
    val hasNewData: Boolean = false,
    val issue: LibraryIssue? = null,
    val importRecoveryIssue: ImportIssue? = null,
    val preferences: UserPreferences = UserPreferences(),
    val preferencesWritable: Boolean = false,
    val sortEdit: LibrarySortEdit? = null,
    val sortSaving: Boolean = false,
    val sortConflict: Boolean = false,
    val artworkPreparing: Boolean = false,
    val artworkRefreshPreview: ArtworkRefreshRequest? = null,
    val artworkRefresh: ArtworkRefreshState? = null,
    val artworkRevision: Long = 0L,
    val visibleArtworkCount: Int = 0,
    val artworkSourceIssue: SourceReadIssue? = null,
    val coverRefreshScope: CoverRefreshScope = CoverRefreshScope.CURRENT,
    val playPreparing: Boolean = false,
    val playDraft: LibraryPlayDraft? = null,
    val playIssue: LibraryIssue? = null,
    val favoriteProjectionIssue: LibraryIssue? = null,
    val detailSection: LibraryDetailSection = LibraryDetailSection.INFO,
    val detailPanel: LibraryDetailPanel = LibraryDetailPanel.TRACK,
    val displayNameEdit: LibraryDisplayNameEdit? = null,
    val displayNameBusy: Boolean = false,
    val displayNameIssue: LibraryIssue? = null,
    val detailSourceName: String? = null,
    val detailRelativePath: String? = null,
    val detailSizeBytes: Long? = null,
    val detailDisplayName: String? = null,
) {
    val showingHub: Boolean get() = level != LibraryLevel.BROWSE
    val isArtistGroup: Boolean get() = level == LibraryLevel.BROWSE && screen == LibraryScreen.ALL &&
        query.artistKey != null && query.albumKey == null
    val isGroupBrowse: Boolean get() = level == LibraryLevel.BROWSE &&
        (screen in setOf(LibraryScreen.ALBUMS, LibraryScreen.ARTISTS) ||
            screen == LibraryScreen.ALL && (query.albumKey != null || query.artistKey != null))
    val searchIdle: Boolean get() = context == LibraryListContext.SEARCH && !searchSubmitted
    val canReload: Boolean get() = !loading && !searchIdle
    val canPlay: Boolean get() = level != LibraryLevel.ROOT && !searchIdle && !loading && !playPreparing && !showingPreviousData && issue == null && page?.view?.totalCount?.let { it > 0L } == true
    val hasPrevious: Boolean get() = !loading && !showingPreviousData && pageStart > 0L && page?.previousCursor != null
    val hasNext: Boolean get() = !loading && !showingPreviousData && page?.nextCursor != null
    val layout: LibraryLayout get() = preferences.libraryLayout
}

/** A visible page owns one lease; navigation cancels work and releases it before opening another. */
class LibraryViewModel internal constructor(
    application: Application,
    private val saved: SavedStateHandle,
    private val library: LocalLibraryRepository,
) : AndroidViewModel(application) {
    constructor(application: Application, saved: SavedStateHandle) : this(application, saved, (application as MeloXApplication).library)

    private val app = application as MeloXApplication
    private val mutableState = MutableStateFlow(restoredState())
    val uiState = mutableState.asStateFlow()
    private val mutableNavigation = MutableStateFlow(LibraryNavigationOwner())
    internal val navigation = mutableNavigation.asStateFlow()
    @Volatile private var visible = false
    private var visibilityRevision = 0L
    private var generation = 0L
    private var leaseJob: Job? = null
    private val leaseMutex = Mutex()
    private var pageJob: Job? = null
    private var favoriteJob: Job? = null
    private class FavoriteReadBinding(val page: LibraryPage, val view: LibraryViewToken,
        val generation: Long, val target: LibraryFavoriteSnapshot?)
    private var favoriteRead: FavoriteReadBinding? = null
    private var observers: Job? = null
    private var retiringObservers: Job? = null
    private var initializationComplete = false
    private var sortJob: Job? = null
    private var artworkJob: Job? = null
    private var coverScopeJob: Job? = null
    private var playJob: Job? = null
    private var displayNameJob: Job? = null
    private var detailFactsJob: Job? = null
    private val refreshOwner = lazy { ArtworkRefreshController(app.artworks, app.localProviderIo, viewModelScope,
        library, app.localSources::validateRead) }
    private val refresh get() = refreshOwner.value
    private var visibleArtwork = emptyList<LibraryTrack>()
    private var lastArtworkCompletion: String? = null
    private var artworkSettingsVisible = false
    private var artworkSettingsOwner: Any? = null
    private var artworkSettingsObserver: Job? = null
    private var view: LibraryViewToken? = null
    private var searchOrigin: LibrarySearchOrigin? = null
    private val groupOrigins = restoredGroupOrigins()
    private var pendingGroupAnchor = restoredGroupAnchor()
    private var parentScreen = LibraryScreen.entries.firstOrNull { it.name == saved.get<String>("library.parent") } ?: LibraryScreen.ALL
    private var lastFileRefresh: Pair<String, TrackKey>? = null
    private data class BackPaneKey(val screen: LibraryScreen, val level: LibraryLevel, val browseParent: LibraryLevel,
        val context: LibraryListContext, val query: LibraryQuery, val detail: TrackKey?,
        val panel: LibraryDetailPanel, val section: LibraryDetailSection)
    private class BackCaptureBinding(val capture: ProbePaneNavigationCapture) { var open = true }
    private var backCapture: BackCaptureBinding? = null
    private var pendingBackCapture: Any? = null
    private var acceptedBackEntry: ProbePaneVisit? = null
    private var returningBackPreview = 0
    private var backPane = ProbePaneVisit(backPaneKey(mutableState.value), Any())

    /** Logical identity excludes result windows; a reopened pane still gets its own visit token. */
    internal val backPreviewPane: ProbePaneVisit get() {
        val key = backPaneKey(mutableState.value)
        if (backPane.key != key) backPane = ProbePaneVisit(key, Any())
        return backPane
    }

    internal fun bindBackPreviewNavigation(capture: ProbePaneNavigationCapture): AutoCloseable {
        backCapture?.open = false
        pendingBackCapture = null
        val binding = BackCaptureBinding(capture)
        backCapture = binding
        return AutoCloseable {
            binding.open = false
            if (backCapture === binding) { backCapture = null; pendingBackCapture = null }
        }
    }

    private fun backPaneKey(state: LibraryUiState, detail: TrackKey? = state.detail?.trackKey): BackPaneKey =
        BackPaneKey(state.screen, state.level,
            state.browseParent.takeIf { state.level == LibraryLevel.BROWSE } ?: LibraryLevel.LOCAL_HOME,
            state.context, if (state.screen == LibraryScreen.SEARCH) LibraryQuery() else state.query,
            if (state.screen == LibraryScreen.DETAIL) detail ?: detailKey() else null,
            state.detailPanel.takeIf { state.screen == LibraryScreen.DETAIL } ?: LibraryDetailPanel.TRACK,
            state.detailSection.takeIf { state.screen == LibraryScreen.DETAIL } ?: LibraryDetailSection.INFO)

    private fun homeBackPane(level: LibraryLevel): BackPaneKey =
        backPaneKey(LibraryUiState(screen = LibraryScreen.ALL, level = level))

    /** Delay the whole entry, including origin edits and loaders, until the visible source is copied. */
    private fun captureBackEntry(targetKey: Any, parentKey: Any, resume: () -> Unit): Boolean {
        val binding = backCapture ?: return false
        if (!binding.open || !visible || returningBackPreview != 0 || acceptedBackEntry != null) return false
        val from = backPreviewPane
        if (from.key == targetKey || parentKey == targetKey) return false
        if (pendingBackCapture != null) return true
        val ticket = Any()
        val target = ProbePaneVisit(targetKey, Any())
        val owner = mutableNavigation.value
        val visibility = visibilityRevision
        pendingBackCapture = ticket
        var resumed = false
        val deferred = binding.capture.beforeEnter(from, target, parentKey,
            onRejected = { if (pendingBackCapture === ticket) pendingBackCapture = null }) {
            if (pendingBackCapture !== ticket || backCapture !== binding || !binding.open || !visible ||
                visibilityRevision != visibility || !owner.isCurrent || mutableNavigation.value !== owner ||
                backPreviewPane != from) {
                if (pendingBackCapture === ticket) pendingBackCapture = null
                return@beforeEnter
            }
            pendingBackCapture = null
            acceptedBackEntry = target
            try { resumed = true; resume() } finally { acceptedBackEntry = null }
        }
        if (!deferred && pendingBackCapture === ticket) pendingBackCapture = null
        return deferred || resumed
    }

    private inline fun <T> withoutBackEntryCapture(action: () -> T): T {
        pendingBackCapture = null
        returningBackPreview++
        try { return action() } finally { returningBackPreview-- }
    }

    fun onVisible() {
        if (visible) return
        visible = true
        refresh.onForeground()
        startObservers(retryStorage = false)
    }

    private fun startObservers(retryStorage: Boolean) {
        val previous = retiringObservers?.takeUnless { it.isCompleted } ?: observers
        val visibilityToken = ++visibilityRevision
        initializationComplete = false
        mutableState.update { it.copy(loading = true, issue = null,
            preferencesWritable = false, showingPreviousData = it.page != null) }
        observers = viewModelScope.launch {
            try {
                // 停止的初始化仍可能持有物理读取或尚未退出的子观察者。
                if (retryStorage) app.retryBackupStorageReady(previous)
                else {
                    val retired = withTimeoutOrNull(8_000L) { previous?.join(); true }
                    if (retired != true) throw LibraryException(LibraryIssue.BUSY)
                    app.requireBackupStorageReady()
                }
                if (retiringObservers === previous) retiringObservers = null
                library.initialize()
                val initial = app.preferences.state.first { it !is PreferencesState.Loading }
                val initialPreferences = when (initial) {
                    is PreferencesState.Ready -> initial.preferences
                    is PreferencesState.Unavailable -> initial.lastKnown
                    PreferencesState.Loading -> null
                }
                if (!isVisible(visibilityToken)) return@launch
                initializationComplete = true
                mutableState.update { it.copy(preferences = initialPreferences ?: it.preferences,
                    coverRefreshScope = initialPreferences?.coverRefreshScope ?: it.coverRefreshScope,
                    preferencesWritable = initial is PreferencesState.Ready && initial.canWrite) }
                launch {
                    observeVisible(visibilityToken) { refresh.state.collect { result ->
                        if (!isVisible(visibilityToken)) return@collect
                        acceptArtworkResult(result)
                    } }
                }
                launch {
                    observeVisible(visibilityToken) { library.observeOverview().collect { overview ->
                        if (!isVisible(visibilityToken)) return@collect
                        mutableState.update { state -> state.copy(overview = overview, hasNewData = view?.revision?.let { it != overview.revision } == true) }
                        refreshPageFavorites()
                    } }
                }
                launch {
                    observeVisible(visibilityToken) { app.preferences.state.collect { preferences ->
                        if (!isVisible(visibilityToken)) return@collect
                        val confirmed = when (preferences) {
                            is PreferencesState.Ready -> preferences.preferences
                            is PreferencesState.Unavailable -> preferences.lastKnown
                            PreferencesState.Loading -> null
                        }
                        mutableState.update { state -> state.copy(
                            preferences = confirmed ?: state.preferences,
                            coverRefreshScope = confirmed?.coverRefreshScope ?: state.coverRefreshScope,
                            preferencesWritable = preferences is PreferencesState.Ready && preferences.canWrite,
                            sortConflict = state.sortEdit?.let { confirmed == null || it.base.revision != confirmed.revision } == true,
                        ) }
                    } }
                }
                reload()
                launch {
                    try {
                        val issue = app.recoverLocalState()
                        if (isVisible(visibilityToken)) mutableState.update { it.copy(importRecoveryIssue = issue) }
                    } catch (error: CancellationException) { throw error }
                    catch (_: Exception) {
                        if (isVisible(visibilityToken)) mutableState.update { it.copy(importRecoveryIssue = ImportIssue.RECOVERY_REQUIRED) }
                    }
                }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { if (isVisible(visibilityToken)) fail(error) }
        }
    }

    private fun isVisible(token: Long): Boolean = visible && token == visibilityRevision

    private suspend fun observeVisible(token: Long, work: suspend () -> Unit) {
        try { work() }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) { if (isVisible(token)) fail(error) }
    }

    fun onHidden() {
        pendingBackCapture = null
        cancelPlay()
        visible = false
        visibilityRevision += 1L
        generation += 1L
        val stoppingObservers = observers
        stoppingObservers?.cancel()
        // 取消新的等待者不能替换仍持有物理读取的原初始化任务。
        if (retiringObservers?.isCompleted != false) retiringObservers = stoppingObservers
        observers = null
        pageJob?.cancel(); pageJob = null
        displayNameJob?.cancel()
        detailFactsJob?.cancel()
        favoriteJob?.cancel(); favoriteJob = null
        favoriteRead = null
        leaseJob?.cancel()
        view = null
        artworkJob?.cancel(); artworkJob = null
        visibleArtwork = emptyList()
        if (refreshOwner.isInitialized() && !artworkSettingsVisible) {
            cancelArtworkPreview()
            refresh.onBackground()
        }
        mutableState.update { it.copy(loading = false, showingPreviousData = it.page != null, sortEdit = null,
            displayNameEdit = null, displayNameIssue = null,
            artworkPreparing = false, artworkRefreshPreview = null, visibleArtworkCount = 0) }
        app.artworks.trimUnused()
    }

    fun showHub() {
        if (mutableState.value.level != LibraryLevel.ROOT) show(LibraryScreen.ALL, LibraryLevel.ROOT)
    }

    fun showLocalHome() {
        if (mutableState.value.level != LibraryLevel.LOCAL_HOME) show(LibraryScreen.ALL, LibraryLevel.LOCAL_HOME)
    }

    fun showBrowseHome() {
        withoutBackEntryCapture {
            if (mutableState.value.browseParent == LibraryLevel.ROOT) showHub() else showLocalHome()
        }
    }

    fun show(screen: LibraryScreen) = show(screen, LibraryLevel.BROWSE,
        if (screen == LibraryScreen.RECENT) when (mutableState.value.level) {
            LibraryLevel.ROOT -> LibraryLevel.ROOT
            LibraryLevel.LOCAL_HOME -> LibraryLevel.LOCAL_HOME
            LibraryLevel.BROWSE -> mutableState.value.browseParent
        } else LibraryLevel.LOCAL_HOME)

    private fun show(screen: LibraryScreen, level: LibraryLevel, browseParent: LibraryLevel = LibraryLevel.LOCAL_HOME,
        capturedQuery: LibraryQuery? = null) {
        if (screen == LibraryScreen.SEARCH) { beginSearch(); return }
        val state = mutableState.value
        val targetContext = if (screen == LibraryScreen.RECENT) LibraryListContext.RECENT else LibraryListContext.ALL
        val targetQuery = capturedQuery ?: if (screen == LibraryScreen.RECENT)
            LibraryQuery(addedSinceEpochMs = System.currentTimeMillis() - RECENT_WINDOW_MS) else LibraryQuery()
        val target = backPaneKey(state.copy(screen = screen, level = level, browseParent = browseParent,
            context = targetContext, query = targetQuery, detail = null))
        val parent = homeBackPane(if (level == LibraryLevel.LOCAL_HOME) LibraryLevel.ROOT else browseParent)
        if (level != LibraryLevel.ROOT && captureBackEntry(target, parent) { show(screen, level, browseParent, targetQuery) }) return
        // 本地首页与全部歌曲复用同一完整视图；根目录只观察概览，不持有歌曲视图。
        val reuseView = state.level != level && level != LibraryLevel.ROOT && state.level != LibraryLevel.ROOT &&
            screen == LibraryScreen.ALL &&
            state.screen == LibraryScreen.ALL && state.context == LibraryListContext.ALL &&
            state.query == LibraryQuery() && state.sortEdit == null && !state.loading &&
            !state.showingPreviousData && view != null && state.page?.view == view
        stopArtworkForNavigation()
        searchOrigin = null
        groupOrigins.clear()
        pendingGroupAnchor = null
        parentScreen = LibraryScreen.ALL
        val context = targetContext
        val query = targetQuery
        selectScreen { it.copy(screen = screen, level = level, browseParent = browseParent, context = context, query = query,
            group = null, groupAfterKey = null, browseScrollId = UUID.randomUUID().toString(), browseRevision = null,
            detail = null, folder = null, sortEdit = null, searchDraft = "", searchSubmitted = false, searchInputValid = true,
            page = if (level == LibraryLevel.ROOT) null else it.page,
            pageStart = if (level == LibraryLevel.ROOT) 0L else it.pageStart,
            groupPage = if (level == LibraryLevel.ROOT) null else it.groupPage,
            folderPage = if (level == LibraryLevel.ROOT) null else it.folderPage,
            sections = if (level == LibraryLevel.ROOT) emptyList() else it.sections) }
        rememberNavigation()
        if (reuseView) validateReusedView(checkNotNull(view), state.page?.tracks?.firstOrNull()?.trackKey)
        else openView()
    }

    private fun validateReusedView(token: LibraryViewToken, anchor: TrackKey?) {
        val owner = mutableNavigation.value
        pageTask { requestGeneration ->
            try {
                val checked = withTimeoutOrNull(REUSE_VIEW_CHECK_TIMEOUT_MS) {
                    library.validateView(token)
                    true
                }
                if (checked != true) throw LibraryException(LibraryIssue.BUSY)
                currentCoroutineContext().ensureActive()
            } catch (error: LibraryException) {
                if (error.issue != LibraryIssue.VIEW_EXPIRED) throw error
                if (visible && requestGeneration == generation && view == token &&
                    owner.isCurrent && owner === mutableNavigation.value) {
                    // A new browse lease restores the anchor; it never resubmits an old play draft.
                    openView(anchor)
                }
            }
        }
    }

    private fun beginSearch() {
        val state = mutableState.value
        if (state.screen == LibraryScreen.SEARCH) return
        if (captureSearchEntry { beginSearch() }) return
        stopArtworkForNavigation()
        if (searchOrigin != null) {
            selectScreen { it.copy(screen = LibraryScreen.SEARCH, level = LibraryLevel.BROWSE, detail = null, sortEdit = null) }
            openView()
            return
        }
        // The source navigation remains saved; a new process restores it without a search term.
        searchOrigin = LibrarySearchOrigin(state.screen, state.level, state.browseParent, state.context, state.query, state.folder, state.detail,
            parentScreen, state.page?.tracks?.firstOrNull()?.trackKey, state.group, state.groupAfterKey,
            state.browseScrollId, state.browseRevision)
        retireView()
        selectScreen { it.copy(screen = LibraryScreen.SEARCH, level = LibraryLevel.BROWSE,
            browseParent = if (state.level == LibraryLevel.ROOT) LibraryLevel.ROOT else state.browseParent,
            context = LibraryListContext.SEARCH,
            group = null, groupAfterKey = null,
            query = LibraryQuery(), searchSubmitted = false, detail = null, folder = null, sortEdit = null,
            page = null, pageStart = 0L, groupPage = null, folderPage = null, sections = emptyList(),
            loading = false, showingPreviousData = false, hasNewData = false, issue = null) }
    }

    private fun captureSearchEntry(resume: () -> Unit): Boolean {
        val state = mutableState.value
        if (state.screen == LibraryScreen.SEARCH) return false
        val next = state.copy(screen = LibraryScreen.SEARCH, level = LibraryLevel.BROWSE,
            browseParent = if (searchOrigin == null && state.level == LibraryLevel.ROOT) LibraryLevel.ROOT else state.browseParent,
            context = if (searchOrigin == null) LibraryListContext.SEARCH else state.context,
            query = if (searchOrigin == null) LibraryQuery() else state.query, detail = null)
        return captureBackEntry(backPaneKey(next), backPreviewPane.key, resume)
    }

    fun updateSearch(value: String) {
        if (captureSearchEntry { updateSearch(value) }) return
        beginSearch()
        val valid = value.length <= MAX_SEARCH_LENGTH
        val state = mutableState.value
        if (value == state.searchDraft && valid == state.searchInputValid) return
        stopArtworkForNavigation()
        retireView()
        // Editing invalidates the displayed lease immediately, including rejected oversized input.
        mutableState.update { it.copy(searchDraft = value.take(MAX_SEARCH_LENGTH), searchInputValid = valid,
            searchSubmitted = false, query = LibraryQuery(), page = null, pageStart = 0L, groupPage = null,
            folderPage = null, sections = emptyList(), detail = null, loading = false,
            showingPreviousData = false, hasNewData = false, issue = if (valid) null else LibraryIssue.INVALID_INPUT) }
    }

    fun clearSearch() = updateSearch("")

    fun submitSearch() {
        if (captureSearchEntry { submitSearch() }) return
        beginSearch()
        val state = mutableState.value
        if (!state.searchInputValid || state.searchDraft.isBlank()) return
        stopArtworkForNavigation()
        mutableState.update { it.copy(query = LibraryQuery(search = state.searchDraft.trim()), searchSubmitted = true) }
        openView()
    }

    fun cancelSearch() = withoutBackEntryCapture { cancelSearchImmediately() }

    private fun cancelSearchImmediately() {
        val origin = searchOrigin ?: return
        stopArtworkForNavigation()
        searchOrigin = null
        parentScreen = origin.parentScreen
        pendingGroupAnchor = origin.anchor.takeIf { origin.group != null || origin.screen in setOf(LibraryScreen.ALBUMS, LibraryScreen.ARTISTS) }
        selectScreen { it.copy(screen = origin.screen, level = origin.level, browseParent = origin.browseParent,
            context = origin.context, query = origin.query,
            group = origin.group, groupAfterKey = origin.groupAfterKey, browseScrollId = origin.scrollId,
            browseRevision = origin.revision,
            folder = origin.folder, detail = origin.detail, searchDraft = "", searchSubmitted = false,
            searchInputValid = true, sortEdit = null, page = null, pageStart = 0L, groupPage = null,
            folderPage = null, sections = emptyList(), loading = false, showingPreviousData = false,
            hasNewData = false, issue = null) }
        rememberNavigation()
        openView(anchor = origin.anchor)
    }

    fun openGroup(group: LibraryGroup, kind: LibraryGroupKind, fromView: LibraryViewToken, owner: LibraryNavigationOwner) {
        val state = mutableState.value
        val currentView = view ?: return
        val groups = state.groupPage ?: return
        if (!visible || state.loading || state.showingPreviousData || state.issue != null ||
            !owner.isCurrent || owner !== mutableNavigation.value || owner !== state.groupPageOwner ||
            groupKind(state) != kind || state.groupPageKind != kind || groups.view != currentView ||
            fromView != currentView || group !in groups.groups) return
        val targetQuery = if (kind == LibraryGroupKind.ALBUM) LibraryQuery(albumKey = group.key) else LibraryQuery(artistKey = group.key)
        val target = backPaneKey(state.copy(screen = LibraryScreen.ALL, level = LibraryLevel.BROWSE, query = targetQuery,
            context = if (kind == LibraryGroupKind.ALBUM) LibraryListContext.ALBUM else LibraryListContext.ARTIST, detail = null))
        if (captureBackEntry(target, backPreviewPane.key) { openGroup(group, kind, fromView, owner) }) return
        stopArtworkForNavigation()
        groupOrigins.addLast(LibraryGroupOrigin(state.screen, state.group, state.groupAfterKey, state.browseScrollId,
            state.browseRevision, state.page?.tracks?.firstOrNull()?.trackKey))
        while (groupOrigins.size > 2) groupOrigins.removeFirst()
        pendingGroupAnchor = null
        parentScreen = if (kind == LibraryGroupKind.ALBUM) LibraryScreen.ALBUMS else LibraryScreen.ARTISTS
        // 艺人只决定专辑的发现与返回来源，专辑按完整 albumKey 读取全部曲目。
        val query = targetQuery
        selectScreen { it.copy(screen = LibraryScreen.ALL, level = LibraryLevel.BROWSE, query = query,
            context = if (kind == LibraryGroupKind.ALBUM) LibraryListContext.ALBUM else LibraryListContext.ARTIST,
            group = LibraryGroupSelection(kind, group.key, group.title, group.subtitle), groupAfterKey = null,
            browseScrollId = UUID.randomUUID().toString(), browseRevision = null,
            page = null, pageStart = 0L, groupPage = null, folderPage = null, sections = emptyList(),
            folder = null, sortEdit = null, detail = null) }
        rememberNavigation()
        openView()
    }

    fun openFolder(folder: LibraryFolder) {
        val state = mutableState.value
        val query = LibraryQuery(sourceId = folder.sourceId, folderNodeId = folder.nodeId)
        val target = backPaneKey(state.copy(screen = LibraryScreen.FOLDERS, level = LibraryLevel.BROWSE,
            context = LibraryListContext.FOLDER, query = query, detail = null))
        val parent = if (folder.parentNodeId == null)
            backPaneKey(state.copy(screen = LibraryScreen.FOLDERS, level = LibraryLevel.BROWSE,
                browseParent = LibraryLevel.LOCAL_HOME, context = LibraryListContext.ALL, query = LibraryQuery(), detail = null))
        else backPaneKey(state.copy(screen = LibraryScreen.FOLDERS, level = LibraryLevel.BROWSE,
            context = LibraryListContext.FOLDER,
            query = LibraryQuery(sourceId = folder.sourceId, folderNodeId = folder.parentNodeId), detail = null))
        if (captureBackEntry(target, parent) { openFolder(folder) }) return
        stopArtworkForNavigation()
        groupOrigins.clear()
        pendingGroupAnchor = null
        selectScreen { it.copy(screen = LibraryScreen.FOLDERS, level = LibraryLevel.BROWSE, context = LibraryListContext.FOLDER,
            query = LibraryQuery(sourceId = folder.sourceId, folderNodeId = folder.nodeId), folder = folder, detail = null, sortEdit = null,
            group = null, groupAfterKey = null) }
        rememberNavigation()
        openView()
    }

    fun upFolder() {
        val current = mutableState.value.folder ?: run { withoutBackEntryCapture { show(LibraryScreen.FOLDERS) }; return }
        // The indexed parent identity is already part of the visible folder. Select it before
        // loaders resume; a suspended swipe must not need a hidden database read to return.
        withoutBackEntryCapture {
            val parent = current.parentNodeId
            if (parent == null) show(LibraryScreen.FOLDERS)
            else {
                stopArtworkForNavigation()
                groupOrigins.clear()
                pendingGroupAnchor = null
                selectScreen { it.copy(screen = LibraryScreen.FOLDERS, level = LibraryLevel.BROWSE,
                    context = LibraryListContext.FOLDER,
                    query = LibraryQuery(sourceId = current.sourceId, folderNodeId = parent),
                    folder = null, detail = null, sortEdit = null, group = null, groupAfterKey = null) }
                rememberNavigation()
                openView()
            }
        }
    }

    fun openDetail(track: LibraryTrack) {
        if (!mutableState.value.canPlay) return
        val target = backPaneKey(mutableState.value.copy(screen = LibraryScreen.DETAIL, level = LibraryLevel.BROWSE,
            detail = track, detailSection = LibraryDetailSection.INFO, detailPanel = LibraryDetailPanel.TRACK))
        val parent = backPaneKey(mutableState.value.copy(level = LibraryLevel.BROWSE, detail = null))
        if (captureBackEntry(target, parent) { openDetail(track) }) return
        stopArtworkForNavigation()
        parentScreen = mutableState.value.screen
        selectScreen { it.copy(screen = LibraryScreen.DETAIL, level = LibraryLevel.BROWSE, detail = track,
            detailSection = LibraryDetailSection.INFO, detailPanel = LibraryDetailPanel.TRACK, displayNameEdit = null, displayNameIssue = null,
            detailSourceName = null, detailRelativePath = null, detailSizeBytes = null, detailDisplayName = null) }
        readDetailFacts(track.trackKey)
        if (searchOrigin == null) {
            saved["library.detail.provider"] = track.trackKey.providerId
            saved["library.detail.track"] = track.trackKey.trackId
        }
        rememberNavigation()
    }

    fun openTrackFromHistory(key: TrackKey) {
        val state = mutableState.value
        val target = backPaneKey(state.copy(screen = LibraryScreen.DETAIL, level = LibraryLevel.BROWSE,
            context = LibraryListContext.ALL, query = LibraryQuery(), detail = null), key)
        val parent = backPaneKey(state.copy(level = LibraryLevel.BROWSE, context = LibraryListContext.ALL,
            query = LibraryQuery(), detail = null))
        if (captureBackEntry(target, parent) { openTrackFromHistory(key) }) return
        stopArtworkForNavigation()
        groupOrigins.clear()
        pendingGroupAnchor = null
        parentScreen = mutableState.value.screen
        saved["library.detail.provider"] = key.providerId
        saved["library.detail.track"] = key.trackId
        selectScreen { it.copy(screen = LibraryScreen.DETAIL, level = LibraryLevel.BROWSE, context = LibraryListContext.ALL,
            query = LibraryQuery(), folder = null, detail = null, sortEdit = null, group = null, groupAfterKey = null) }
        rememberNavigation()
        openView(anchor = key)
    }

    fun back(): Boolean = withoutBackEntryCapture { backImmediately() }

    private fun backImmediately(): Boolean {
        val state = mutableState.value
        if (state.displayNameBusy) return true
        if (state.screen == LibraryScreen.DETAIL && state.detailPanel != LibraryDetailPanel.TRACK) {
            closeDetailPanel()
            return true
        }
        if (state.playDraft != null || state.playPreparing) { cancelPlay(); return true }
        if (state.sortEdit != null) { cancelSort(); return true }
        if (state.level == LibraryLevel.ROOT) return false
        if (state.level == LibraryLevel.LOCAL_HOME) { showHub(); return true }
        if (state.screen == LibraryScreen.DETAIL) {
            stopArtworkForNavigation()
            selectScreen { it.copy(screen = parentScreen, detail = null) }
            rememberNavigation()
            if (parentScreen in setOf(LibraryScreen.SOURCES, LibraryScreen.HISTORY, LibraryScreen.STATISTICS) ||
                mutableState.value.isArtistGroup && mutableState.value.groupPage == null)
                openView(anchor = state.page?.tracks?.firstOrNull()?.trackKey)
            return true
        }
        if (state.screen == LibraryScreen.SEARCH) { cancelSearch(); return true }
        if (state.screen == LibraryScreen.FOLDERS && state.folder != null) { upFolder(); return true }
        if (state.query.albumKey != null || state.query.artistKey != null) {
            if (groupOrigins.isNotEmpty()) restoreGroupOrigin(groupOrigins.removeLast())
            else show(if (state.query.albumKey != null) LibraryScreen.ALBUMS else LibraryScreen.ARTISTS)
            return true
        }
        showBrowseHome()
        return true
    }

    fun reload() {
        if (!visible) return
        if (!initializationComplete) {
            if (observers?.isActive == true) return
            startObservers(retryStorage = true)
            return
        }
        openView(anchor = mutableState.value.page?.tracks?.firstOrNull()?.trackKey ?: pendingGroupAnchor)
    }

    fun chooseDetailSection(key: TrackKey, section: LibraryDetailSection) {
        val state = mutableState.value
        if (!visible || state.screen != LibraryScreen.DETAIL || state.detail?.trackKey != key ||
            state.detailPanel != LibraryDetailPanel.TRACK || state.displayNameBusy) return
        selectScreen { it.copy(detailSection = section) }
    }

    fun openDetailLyrics(key: TrackKey) {
        if (!visible || mutableState.value.detail?.trackKey != key || mutableState.value.screen != LibraryScreen.DETAIL) return
        val state = mutableState.value
        if (captureBackEntry(backPaneKey(state.copy(detailPanel = LibraryDetailPanel.LYRICS)),
                backPaneKey(state.copy(detailPanel = LibraryDetailPanel.TRACK))) { openDetailLyrics(key) }) return
        selectScreen { it.copy(detailPanel = LibraryDetailPanel.LYRICS) }
    }

    fun closeDetailPanel() = withoutBackEntryCapture { closeDetailPanelImmediately() }

    private fun closeDetailPanelImmediately() {
        if (mutableState.value.displayNameBusy) return
        selectScreen { it.copy(detailPanel = LibraryDetailPanel.TRACK, displayNameEdit = null, displayNameIssue = null) }
    }

    fun beginDisplayName(key: TrackKey) {
        val state = mutableState.value
        if (!visible || state.screen != LibraryScreen.DETAIL || state.detail?.trackKey != key || state.displayNameBusy) return
        if (captureBackEntry(backPaneKey(state.copy(detailPanel = LibraryDetailPanel.DISPLAY_NAME)),
                backPaneKey(state.copy(detailPanel = LibraryDetailPanel.TRACK))) { beginDisplayName(key) }) return
        val epoch = app.backupMutationBarrier.captureReadyEpoch() ?: return
        selectScreen { it.copy(detailPanel = LibraryDetailPanel.DISPLAY_NAME, displayNameEdit = null, displayNameBusy = true,
            displayNameIssue = null) }
        displayNameJob = viewModelScope.launch {
            try {
                val read = app.library.readTrackDisplayName(key)
                if (!visible || !app.backupMutationBarrier.matchesReadyEpoch(epoch) || mutableState.value.detail?.trackKey != key) return@launch
                mutableState.update { it.copy(displayNameEdit = LibraryDisplayNameEdit(key, read.revision, read.name ?: read.displayTitle, epoch)) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { mutableState.update { it.copy(displayNameIssue = (failure as? LibraryException)?.issue ?: LibraryIssue.STORAGE_UNAVAILABLE) } }
            finally { mutableState.update { it.copy(displayNameBusy = false) } }
        }
    }

    fun editDisplayName(value: String) {
        if (value.length > 4096 || mutableState.value.displayNameBusy) return
        mutableState.update { it.copy(displayNameEdit = it.displayNameEdit?.copy(name = value)) }
    }

    fun saveDisplayName(restoreOriginal: Boolean = false) {
        val state = mutableState.value
        val draft = state.displayNameEdit ?: return
        if (!visible || state.displayNameBusy || !restoreOriginal && draft.name.isBlank()) return
        mutableState.update { it.copy(displayNameBusy = true, displayNameIssue = null) }
        displayNameJob = viewModelScope.launch {
            try {
                app.fileOperations.commitTrackDisplayName(draft.trackKey, draft.revision, if (restoreOriginal) null else draft.name) {
                    visible && app.backupMutationBarrier.matchesReadyEpoch(draft.readEpoch) && mutableState.value.displayNameEdit === draft
                }
                if (visible && mutableState.value.displayNameEdit === draft) {
                    selectScreen { it.copy(detailPanel = LibraryDetailPanel.TRACK, displayNameEdit = null) }
                    reload()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { mutableState.update { it.copy(displayNameIssue = (failure as? LibraryException)?.issue ?: LibraryIssue.STORAGE_UNAVAILABLE) } }
            finally { mutableState.update { it.copy(displayNameBusy = false) } }
        }
    }

    fun refreshTrackAfterFileOperation(operationId: String, key: TrackKey, returnToBrowse: Boolean): Boolean {
        if (!visible || !initializationComplete) return false
        if (lastFileRefresh == (operationId to key)) return true
        if (mutableState.value.screen == LibraryScreen.DETAIL && mutableState.value.detail?.trackKey == key && returnToBrowse) {
            selectScreen { it.copy(screen = parentScreen, detail = null, detailPanel = LibraryDetailPanel.TRACK,
                displayNameEdit = null, displayNameIssue = null) }
            rememberNavigation()
        }
        openView(anchor = mutableState.value.page?.tracks?.firstOrNull { !returnToBrowse || it.trackKey != key }?.trackKey)
        lastFileRefresh = operationId to key
        return true
    }

    private fun readDetailFacts(key: TrackKey) {
        detailFactsJob?.cancel()
        val epoch = app.backupMutationBarrier.captureReadyEpoch() ?: return
        detailFactsJob = viewModelScope.launch {
            try {
                val facts = app.library.readTrackDetailFacts(key)
                val displayName = app.library.readTrackDisplayName(key)
                if (!visible || !app.backupMutationBarrier.matchesReadyEpoch(epoch)) return@launch
                mutableState.update { state -> if (state.screen != LibraryScreen.DETAIL || state.detail?.trackKey != key) state else
                    state.copy(detailSourceName = facts.sourceName, detailRelativePath = facts.relativePath, detailSizeBytes = facts.sizeBytes,
                        detailDisplayName = displayName.name) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Unknown details retain their explicit empty projection. */ }
        }
    }

    @androidx.annotation.MainThread
    private fun selectScreen(change: (LibraryUiState) -> LibraryUiState) {
        val previousPane = backPreviewPane
        val previous = mutableState.value
        val changed = change(previous)
        val currentGroup = changed.isGroupBrowse || changed.group != null || searchOrigin?.let {
            it.group != null || it.screen in setOf(LibraryScreen.ALBUMS, LibraryScreen.ARTISTS)
        } == true
        val next = changed.copy(groupScrollIds = (groupOrigins.map { it.scrollId } +
            listOfNotNull(changed.browseScrollId.takeIf { currentGroup })).distinct())
        if (previous.screen != next.screen || previous.level != next.level || previous.query != next.query || previous.context != next.context ||
            previous.detailPanel != next.detailPanel ||
            previous.detailSection != next.detailSection || previous.detail?.trackKey != next.detail?.trackKey) {
            if (acceptedBackEntry == null) pendingBackCapture = null
            mutableNavigation.value.retire()
            // Distinct owners preserve a leave/reenter even when StateFlow coalesces both screens.
            mutableNavigation.value = LibraryNavigationOwner()
            val published = next.copy(groupPageOwner = mutableNavigation.value.takeIf {
                next.groupPage?.view == view && next.groupPage != null && next.groupPageKind == groupKind(next)
            })
            val key = backPaneKey(published)
            // Synchronous readers of this emission must see the prepared visit, never a temporary token.
            backPane = acceptedBackEntry?.takeIf { it.key == key } ?: ProbePaneVisit(key, Any())
            mutableState.value = published
            if (returningBackPreview != 0 && previousPane.key != key)
                backCapture?.takeIf { it.open }?.capture?.returned(previousPane, backPane)
            return
        }
        mutableState.value = next
        acceptedBackEntry?.takeIf { it.key == backPaneKey(next) }?.let { backPane = it }
    }

    override fun onCleared() {
        backCapture?.open = false
        backCapture = null
        pendingBackCapture = null
        mutableNavigation.value.retire()
        cancelArtworkPreview()
        if (refreshOwner.isInitialized()) refresh.onBackground()
        super.onCleared()
    }

    fun nextPage() {
        val state = mutableState.value
        val after = state.page?.nextCursor ?: return
        if (state.hasNext) loadPage(after = after, start = state.pageStart + requireNotNull(state.page).tracks.size)
    }

    fun previousPage() {
        val state = mutableState.value
        val before = state.page?.previousCursor ?: return
        if (state.hasPrevious) loadPage(before = before, start = (state.pageStart - 100L).coerceAtLeast(0L))
    }

    fun jumpSection(section: LibrarySection) {
        if (!mutableState.value.canPlay) return
        loadPage(after = section.cursorBefore, determineStart = true)
    }

    fun nextGroups(fromView: LibraryViewToken, owner: LibraryNavigationOwner) {
        val state = mutableState.value
        val token = view ?: return
        if (state.loading || state.showingPreviousData || state.issue != null || state.groupPage?.view != token ||
            fromView != token || owner !== state.groupPageOwner) return
        val key = state.groupPage?.nextKey ?: return
        val kind = groupKind(state) ?: return
        if (!owner.isCurrent || owner !== mutableNavigation.value) return
        pageTask { generation -> val page = library.groups(token, kind, key)
            if (owner.isCurrent && owner === mutableNavigation.value) {
                val window = groupWindowIdentity(state.page.takeIf { state.isArtistGroup }, page)
                if (owner.isCurrent && owner === mutableNavigation.value)
                    publish(generation) { it.copy(groupPage = page, groupAfterKey = key, groupPageKind = kind,
                        groupPageOwner = owner, browseWindowIdentity = window) }
            }
        }
    }

    private fun groupKind(state: LibraryUiState): LibraryGroupKind? = when {
        state.screen == LibraryScreen.ALBUMS -> LibraryGroupKind.ALBUM
        state.screen == LibraryScreen.ARTISTS -> LibraryGroupKind.ARTIST
        state.isArtistGroup -> LibraryGroupKind.ALBUM
        else -> null
    }

    private fun restoreGroupOrigin(origin: LibraryGroupOrigin) {
        stopArtworkForNavigation()
        val query = groupQuery(origin.group)
        parentScreen = if (origin.group?.kind == LibraryGroupKind.ARTIST) LibraryScreen.ARTISTS else LibraryScreen.ALL
        pendingGroupAnchor = origin.anchor
        selectScreen { it.copy(screen = origin.screen, level = LibraryLevel.BROWSE, context = groupContext(origin.group),
            query = query, group = origin.group, groupAfterKey = origin.afterKey,
            browseScrollId = origin.scrollId, browseRevision = origin.revision,
            page = null, pageStart = 0L, groupPage = null, folderPage = null, folder = null,
            detail = null, sortEdit = null, sections = emptyList(), loading = false,
            showingPreviousData = false, hasNewData = false, issue = null) }
        rememberNavigation()
        openView(anchor = origin.anchor)
    }

    private fun groupQuery(group: LibraryGroupSelection?): LibraryQuery = when (group?.kind) {
        LibraryGroupKind.ARTIST -> LibraryQuery(artistKey = group.key)
        LibraryGroupKind.ALBUM -> LibraryQuery(albumKey = group.key)
        null -> LibraryQuery()
    }

    private fun groupContext(group: LibraryGroupSelection?): LibraryListContext = when (group?.kind) {
        LibraryGroupKind.ARTIST -> LibraryListContext.ARTIST
        LibraryGroupKind.ALBUM -> LibraryListContext.ALBUM
        null -> LibraryListContext.ALL
    }

    fun nextFolders() {
        val state = mutableState.value
        val token = view ?: return
        val key = state.folderPage?.nextNodeId ?: return
        pageTask { generation -> val page = library.folders(token, state.folder?.nodeId, key); publish(generation) { it.copy(folderPage = page) } }
    }

    /**
     * Freeze the visible source and observed queue once. Neither a later preference update nor a
     * changed current item may silently change an already displayed confirmation.
     */
    fun preparePlay(
        selected: TrackKey?,
        explicitAction: LibraryQueueAction? = null,
        onCommit: (LibraryQueueCommand) -> Unit,
    ) {
        val state = mutableState.value
        val token = view ?: return
        if (!visible || !state.canPlay || playJob?.isActive == true || state.page?.view != token) return
        val requestGeneration = generation
        mutableState.update { it.copy(playPreparing = true, playDraft = null, playIssue = null) }
        playJob = viewModelScope.launch {
            try {
                val location = if (selected == null) {
                    library.validateView(token)
                    null
                } else library.locate(token, selected) ?: throw LibraryException(LibraryIssue.SOURCE_CHANGED)
                val queue = app.queues.snapshot()
                if (!visible || requestGeneration != generation || view != token) return@launch
                val action = explicitAction ?: if (selected == null) null else when (state.preferences.songTapPolicy) {
                    SongTapPolicy.ASK -> null
                    SongTapPolicy.INSERT_AND_PLAY -> LibraryQueueAction.INSERT_AND_PLAY
                    SongTapPolicy.REPLACE_COMPLETE_LIST -> LibraryQueueAction.REPLACE_COMPLETE_LIST
                }
                val capturedMode = queue?.mode ?: QueueMode()
                val mode = when {
                    selected == null && explicitAction == LibraryQueueAction.REPLACE_COMPLETE_LIST -> capturedMode.copy(shuffle = false)
                    selected == null && explicitAction == LibraryQueueAction.REPLACE_SHUFFLED_LIST -> capturedMode.copy(shuffle = true)
                    else -> capturedMode
                }
                val command = LibraryQueueCommand(
                    viewId = token.viewId,
                    operationId = "library:" + UUID.randomUUID(),
                    expectedGenerationId = queue?.generationId,
                    expectedQueueRevision = queue?.queueRevision ?: 0L,
                    selected = selected,
                    viewRevision = token.revision,
                    viewCount = token.totalCount,
                    selectedOriginalOrder = location?.ordinal,
                    expectedCurrentEntryId = queue?.currentEntryId,
                    mode = mode,
                    action = action ?: LibraryQueueAction.REPLACE_COMPLETE_LIST,
                )
                mutableState.update { it.copy(playPreparing = false, playDraft = LibraryPlayDraft(
                    command, queue?.entryCount ?: 0L, location?.track?.title, action,
                )) }
                if (action != null) onCommit(command)
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                if (visible && requestGeneration == generation) {
                    val issue = when (error) {
                        is LibraryException -> error.issue
                        is QueueStoreException -> when (error.issue) {
                            QueueStoreIssue.CONFLICT, QueueStoreIssue.SOURCE_CHANGED -> LibraryIssue.CONFLICT
                            QueueStoreIssue.STORAGE_FULL -> LibraryIssue.STORAGE_FULL
                            QueueStoreIssue.RECOVERY_REQUIRED, QueueStoreIssue.INCOMPLETE -> LibraryIssue.RECOVERY_REQUIRED
                            else -> LibraryIssue.STORAGE_UNAVAILABLE
                        }
                        else -> LibraryIssue.STORAGE_UNAVAILABLE
                    }
                    mutableState.update { it.copy(playIssue = issue) }
                }
            } finally {
                if (requestGeneration == generation) mutableState.update { it.copy(playPreparing = false) }
            }
        }
    }

    fun confirmPlay(action: LibraryQueueAction, onCommit: (LibraryQueueCommand) -> Unit) {
        val state = mutableState.value
        val draft = state.playDraft ?: return
        if (!visible || !state.canPlay || state.page?.view != view || draft.command.viewId != view?.viewId) return
        val changesIntent = draft.submittedAction != null && draft.submittedAction != action
        val command = draft.command.copy(
            action = action,
            operationId = if (changesIntent) "library:" + UUID.randomUUID() else draft.command.operationId,
        )
        mutableState.update { it.copy(playDraft = draft.copy(command = command, submittedAction = action), playIssue = null) }
        onCommit(command)
    }

    fun cancelPlay() {
        playJob?.cancel()
        playJob = null
        mutableState.update { it.copy(playPreparing = false, playDraft = null, playIssue = null) }
    }

    /** A sent command's navigation belongs to this visit and submitted draft, not its durable queue receipt. */
    internal fun capturePlayNavigation(command: LibraryQueueCommand): () -> Boolean {
        val owner = mutableNavigation.value
        val requestGeneration = generation
        return {
            val draft = mutableState.value.playDraft
            visible && requestGeneration == generation && owner.isCurrent && owner === mutableNavigation.value &&
                draft != null && draft.command == command && draft.submittedAction == command.action
        }
    }

    fun beginSort() {
        val state = mutableState.value
        if (!state.preferencesWritable) return
        mutableState.update { it.copy(sortEdit = LibrarySortEdit(state.preferences, state.context,
            state.preferences.librarySorts.getValue(state.context)), sortConflict = false) }
    }

    fun chooseSort(field: LibrarySortField) = editSort { it.copy(field = field) }
    fun toggleSortDirection() = editSort { it.copy(descending = !it.descending) }
    private fun editSort(edit: (LibrarySort) -> LibrarySort) {
        if (mutableState.value.sortSaving) return
        mutableState.update { state -> state.copy(sortEdit = state.sortEdit?.let { it.copy(sort = edit(it.sort)) }) }
        openView()
    }

    fun cancelSort() {
        if (mutableState.value.sortSaving) return
        mutableState.update { it.copy(sortEdit = null, sortConflict = false) }
        openView()
    }

    fun saveSort() {
        val draft = mutableState.value.sortEdit ?: return
        if (sortJob?.isActive == true) return
        sortJob = viewModelScope.launch {
            mutableState.update { it.copy(sortSaving = true, issue = null) }
            try {
                val values = draft.base.librarySorts + (draft.context to draft.sort)
                when (val result = app.preferences.save(draft.base.revision, draft.base.asDraft().copy(librarySorts = values))) {
                    is PreferencesWriteResult.Saved -> mutableState.update { it.copy(preferences = result.preferences, sortEdit = null) }
                    is PreferencesWriteResult.Unchanged -> mutableState.update { it.copy(preferences = result.preferences, sortEdit = null) }
                    is PreferencesWriteResult.Conflict -> mutableState.update { it.copy(sortConflict = true) }
                    is PreferencesWriteResult.Failed -> mutableState.update { it.copy(issue = LibraryIssue.STORAGE_UNAVAILABLE) }
                    is PreferencesWriteResult.Cancelled -> Unit
                }
                if (mutableState.value.sortEdit == null && visible) openView()
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { fail(error) }
            finally { mutableState.update { it.copy(sortSaving = false) } }
        }
    }

    /** The viewport supplies actual lazy item keys; a page-sized query is never a refresh scope. */
    fun setVisibleItemKeys(keys: List<Any>) {
        if (!visible) return
        val state = mutableState.value
        val visibleKeys = keys.toSet()
        visibleArtwork = if (state.showingHub) emptyList() else if (state.screen == LibraryScreen.DETAIL) {
            listOfNotNull(state.detail)
        } else if (state.layout == LibraryLayout.GRID) {
            state.page?.tracks.orEmpty().chunked(2).filter { "pair:${it.first().trackKey.trackId}" in visibleKeys }.flatten()
        } else state.page?.tracks.orEmpty().filter { "track:${it.trackKey.providerId}:${it.trackKey.trackId}" in visibleKeys }
        mutableState.update { it.copy(visibleArtworkCount = visibleArtwork.size) }
    }

    fun prepareArtworkRefresh() {
        if (!visible || artworkJob?.isCompleted == false || mutableState.value.artworkRefreshPreview != null) return
        val targets = visibleArtwork.toList()
        if (targets.isEmpty() || targets.size > 32) {
            mutableState.update { it.copy(issue = LibraryIssue.INVALID_INPUT) }
            return
        }
        val token = generation
        val path = mutableState.value.preferences.artworkReadPath
        mutableState.update { it.copy(artworkPreparing = true, issue = null, artworkSourceIssue = null) }
        artworkJob = viewModelScope.launch {
            try {
                val descriptors = targets.map { track ->
                    val location = track.location ?: throw LibraryException(LibraryIssue.SOURCE_UNAVAILABLE)
                    val descriptor = library.resolveLocalRead(track.trackKey, location.locationId, location.contentRevision)
                    app.localSources.validateRead(descriptor)
                }
                if (visible && token == generation) {
                    val preview = refresh.prepareVisible(descriptors, path)
                    mutableState.update { it.copy(artworkRefreshPreview = preview) }
                }
            } catch (error: CancellationException) { throw error }
            catch (error: SourceReadException) { publish(token) { it.copy(artworkSourceIssue = error.issue) } }
            catch (error: ArtworkException) { publish(token) { it.copy(issue = if (error.issue == ArtworkIssue.BUSY) LibraryIssue.BUSY else LibraryIssue.SOURCE_UNAVAILABLE) } }
            catch (error: Exception) { if (token == generation && visible) fail(error) }
            finally { if (token == generation) mutableState.update { it.copy(artworkPreparing = false) } }
        }
    }

    private fun acceptArtworkResult(result: ArtworkRefreshState?) {
        val terminal = result?.phase in setOf(ArtworkRefreshPhase.COMPLETED, ArtworkRefreshPhase.CANCELLED,
            ArtworkRefreshPhase.PAUSED_BACKGROUND, ArtworkRefreshPhase.FAILED)
        val changed = terminal && result?.refreshId != lastArtworkCompletion
        if (changed) lastArtworkCompletion = result?.refreshId
        mutableState.update { it.copy(artworkRefresh = result,
            artworkRevision = it.artworkRevision + if (changed) 1L else 0L) }
    }

    fun onArtworkSettingsVisible(owner: Any) {
        if (artworkSettingsVisible && artworkSettingsOwner === owner) return
        artworkSettingsObserver?.cancel()
        artworkSettingsOwner = owner
        artworkSettingsVisible = true
        refresh.onForeground()
        artworkSettingsObserver = viewModelScope.launch {
            launch {
                refresh.state.collect { if (artworkSettingsVisible && artworkSettingsOwner === owner) acceptArtworkResult(it) }
            }
            app.preferences.state.collect { stored ->
                if (!artworkSettingsVisible || artworkSettingsOwner !== owner) return@collect
                val confirmed = when (stored) {
                    is PreferencesState.Ready -> stored.preferences
                    is PreferencesState.Unavailable -> stored.lastKnown
                    PreferencesState.Loading -> null
                }
                mutableState.update { state -> state.copy(
                    preferences = confirmed ?: state.preferences,
                    coverRefreshScope = confirmed?.coverRefreshScope ?: state.coverRefreshScope,
                    preferencesWritable = stored is PreferencesState.Ready && stored.canWrite,
                ) }
            }
        }
    }

    fun onArtworkSettingsHidden(owner: Any) {
        if (!artworkSettingsVisible || artworkSettingsOwner !== owner) return
        artworkSettingsOwner = null
        artworkSettingsVisible = false
        artworkSettingsObserver?.cancel(); artworkSettingsObserver = null
        coverScopeJob?.cancel()
        if (!visible) {
            cancelArtworkPreview()
            refresh.onBackground()
        }
    }

    /** The shared preference owner commits the selection; confirmation and work never replay. */
    fun chooseCoverRefreshScope(value: CoverRefreshScope) {
        if (!artworkSettingsVisible || coverScopeJob?.isCompleted == false || mutableState.value.artworkPreparing || mutableState.value.artworkRefreshPreview != null ||
            mutableState.value.artworkRefresh?.phase in setOf(ArtworkRefreshPhase.RUNNING, ArtworkRefreshPhase.STOPPING)) return
        val stored = (app.preferences.state.value as? PreferencesState.Ready)?.takeIf { it.canWrite }
        if (stored == null) {
            mutableState.update { it.copy(issue = LibraryIssue.STORAGE_UNAVAILABLE) }
            return
        }
        val owner = artworkSettingsOwner
        coverScopeJob = viewModelScope.launch {
            try {
                val result = app.preferences.save(stored.preferences.revision,
                    stored.preferences.asDraft().copy(coverRefreshScope = value))
                if (!artworkSettingsVisible || artworkSettingsOwner !== owner) return@launch
                when (result) {
                    is PreferencesWriteResult.Saved -> mutableState.update { it.copy(preferences = result.preferences,
                        coverRefreshScope = result.preferences.coverRefreshScope, issue = null) }
                    is PreferencesWriteResult.Unchanged -> mutableState.update { it.copy(preferences = result.preferences,
                        coverRefreshScope = result.preferences.coverRefreshScope, issue = null) }
                    is PreferencesWriteResult.Conflict -> mutableState.update { it.copy(preferences = result.current,
                        coverRefreshScope = result.current.coverRefreshScope, issue = LibraryIssue.CONFLICT) }
                    is PreferencesWriteResult.Failed -> mutableState.update { it.copy(issue = LibraryIssue.STORAGE_UNAVAILABLE) }
                    is PreferencesWriteResult.Cancelled -> Unit
                }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { if (artworkSettingsVisible && artworkSettingsOwner === owner) fail(error) }
        }
    }

    fun prepareArtworkRange() {
        if ((!visible && !artworkSettingsVisible) || coverScopeJob?.isCompleted == false || artworkJob?.isCompleted == false ||
            mutableState.value.artworkRefreshPreview != null) return
        val state = mutableState.value
        val preferences = (app.preferences.state.value as? PreferencesState.Ready)?.takeIf { it.canWrite }?.preferences
        if (preferences == null) {
            mutableState.update { it.copy(issue = LibraryIssue.STORAGE_UNAVAILABLE) }
            return
        }
        // Freeze the confirmed selection, including a cold start before the visible projection emits.
        val scope = preferences.coverRefreshScope
        if (scope == CoverRefreshScope.CURRENT && state.searchIdle) {
            mutableState.update { it.copy(issue = LibraryIssue.INVALID_INPUT) }
            return
        }
        val token = generation
        val query = if (scope == CoverRefreshScope.ALL) LibraryQuery() else state.query
        mutableState.update { it.copy(artworkPreparing = true, issue = null, artworkSourceIssue = null) }
        artworkJob = viewModelScope.launch {
            var prepared: ArtworkRefreshRequest? = null
            var presented = false
            try {
                app.requireBackupStorageReady()
                library.initialize()
                val current = when (val stored = app.preferences.state.first { it !is PreferencesState.Loading }) {
                    is PreferencesState.Ready -> stored.preferences
                    is PreferencesState.Unavailable -> stored.lastKnown ?: state.preferences
                    PreferencesState.Loading -> state.preferences
                }
                prepared = refresh.prepareRange(query, current.librarySorts.getValue(state.context), scope,
                    current.artworkReadPath)
                currentCoroutineContext().ensureActive()
                if ((visible || artworkSettingsVisible) && token == generation) {
                    mutableState.update { it.copy(artworkRefreshPreview = prepared, preferences = current) }
                    presented = true
                }
            } catch (error: CancellationException) { throw error }
            catch (error: SourceReadException) {
                if ((visible || artworkSettingsVisible) && token == generation) mutableState.update { it.copy(artworkSourceIssue = error.issue) }
            } catch (error: ArtworkException) {
                if ((visible || artworkSettingsVisible) && token == generation) mutableState.update { it.copy(issue =
                    if (error.issue == ArtworkIssue.BUSY) LibraryIssue.BUSY else LibraryIssue.SOURCE_UNAVAILABLE) }
            } catch (error: Exception) {
                if ((visible || artworkSettingsVisible) && token == generation) fail(error)
            } finally {
                try { if (!presented) prepared?.let { withContext(NonCancellable) { refresh.discardPreview(it.refreshId) } } }
                catch (error: Exception) { if (visible || artworkSettingsVisible) fail(error) }
                finally { if (token == generation) mutableState.update { it.copy(artworkPreparing = false) } }
            }
        }
    }

    fun cancelArtworkPreview() {
        artworkJob?.cancel()
        val preview = mutableState.value.artworkRefreshPreview
        mutableState.update { it.copy(artworkRefreshPreview = null, artworkPreparing = false) }
        if (preview != null && refreshOwner.isInitialized()) viewModelScope.launch(NonCancellable) {
            try { refresh.discardPreview(preview.refreshId) }
            catch (error: Exception) { if (visible || artworkSettingsVisible) fail(error) }
        }
    }
    fun confirmArtworkRefresh() {
        val preview = mutableState.value.artworkRefreshPreview ?: return
        if ((!visible && !artworkSettingsVisible) || artworkJob?.isCompleted == false) return
        artworkJob = viewModelScope.launch {
            try { refresh.start(preview); mutableState.update { it.copy(artworkRefreshPreview = null) } }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) { fail(error) }
        }
    }
    fun cancelArtworkRefresh() {
        val id = mutableState.value.artworkRefresh?.refreshId ?: return
        viewModelScope.launch { refresh.cancel(id) }
    }

    private fun stopArtworkForNavigation() {
        cancelPlay()
        cancelArtworkPreview()
        artworkJob?.cancel(); artworkJob = null
        visibleArtwork = emptyList()
        if (refreshOwner.isInitialized()) { refresh.onBackground(); if (visible) refresh.onForeground() }
        mutableState.update { it.copy(artworkPreparing = false, artworkRefreshPreview = null, visibleArtworkCount = 0, artworkSourceIssue = null) }
    }

    private fun retireView() {
        generation += 1L
        pageJob?.cancel(); pageJob = null
        favoriteJob?.cancel(); favoriteJob = null
        favoriteRead = null
        leaseJob?.cancel()
        view = null
    }

    private fun openView(anchor: TrackKey? = null) {
        cancelPlay()
        retireView()
        val token = generation
        if (!visible || !initializationComplete) return
        val requested = mutableState.value
        val requestedOwner = mutableNavigation.value
        if (requested.searchIdle) {
            mutableState.update { it.copy(loading = false, showingPreviousData = false) }
            return
        }
        if (requested.level == LibraryLevel.ROOT ||
            requested.screen in setOf(LibraryScreen.SOURCES, LibraryScreen.HISTORY, LibraryScreen.STATISTICS)) {
            mutableState.update { it.copy(loading = false, issue = null, showingPreviousData = false) }
            return
        }
        mutableState.update { it.copy(loading = true, issue = null, showingPreviousData = it.page != null) }
        leaseJob = viewModelScope.launch {
            // Cancelled waiters cannot let a newer request overtake a lease still releasing metadata.
            leaseMutex.withLock {
                var opened: LibraryViewToken? = null
                try {
                    currentCoroutineContext().ensureActive()
                    val sort = requested.sortEdit?.sort ?: requested.preferences.librarySorts.getValue(requested.context)
                    val loaded = library.openView(requested.query, sort)
                    opened = loaded
                    if (token != generation || !visible) return@launch
                    view = loaded
                    val location = anchor?.let { library.locate(loaded, it) }
                    val tracks = library.page(loaded, location?.cursorBefore)
                    val requestedGroupKind = groupKind(requested)
                    val groups = requestedGroupKind?.let { library.groups(loaded, it, requested.groupAfterKey) }
                    val folders = if (requested.screen == LibraryScreen.FOLDERS) library.folders(loaded, requested.folder?.nodeId) else null
                    val actualFolder = requested.query.folderNodeId?.let { library.folder(loaded, it) }
                    val sections = if (sort.field in setOf(LibrarySortField.TITLE, LibrarySortField.ARTIST, LibrarySortField.ALBUM, LibrarySortField.FILENAME_NATURAL)) library.sections(loaded) else emptyList()
                    val detail = if (requested.screen == LibraryScreen.DETAIL) (requested.detail?.trackKey ?: detailKey())?.let { library.locate(loaded, it)?.track } else null
                    val window = if (requested.isGroupBrowse || requested.group != null)
                        groupWindowIdentity(tracks.takeIf { requested.group != null }, groups) else null
                    if (token != generation || !visible) return@launch
                    mutableState.update { it.copy(page = tracks, issue = null, pageStart = location?.ordinal ?: 0L, groupPage = groups, folderPage = folders,
                        groupPageKind = requestedGroupKind, groupPageOwner = requestedOwner.takeIf {
                            groups != null && it.isCurrent && it === mutableNavigation.value
                        },
                        browseRevision = loaded.revision,
                        browseWindowIdentity = window,
                        favoriteProjectionIssue = null,
                        folder = actualFolder, sections = sections, detail = detail, loading = false, showingPreviousData = false,
                        hasNewData = it.overview?.revision?.let { revision -> revision != loaded.revision } == true) }
                    pendingGroupAnchor = null
                    rememberNavigation()
                    detail?.trackKey?.let(::readDetailFacts)
                    refreshPageFavorites()
                    awaitCancellation()
                } catch (error: CancellationException) { throw error }
                catch (error: Exception) { if (token == generation && visible) fail(error) }
                finally { opened?.let { retired ->
                    try { library.closeView(retired.viewId) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) {
                        // The repository retains a failed retirement. Only its still-displayed page
                        // receives the error; this lease mutex prevents a new view passing that close.
                        if (mutableState.value.page?.view?.viewId == retired.viewId) fail(failure)
                    }
                } }
            }
        }
    }

    private fun loadPage(after: LibraryCursor? = null, before: LibraryCursor? = null, start: Long = 0L, determineStart: Boolean = false) {
        val currentView = view ?: return
        val requested = mutableState.value
        pageTask { token ->
            val page = if (before == null) library.page(currentView, after) else library.previousPage(currentView, before)
            val actualStart = if (determineStart) page.tracks.firstOrNull()?.let { library.locate(currentView, it.trackKey)?.ordinal } ?: 0L else start
            val window = if (requested.isGroupBrowse)
                groupWindowIdentity(page.takeIf { requested.group != null }, requested.groupPage) else null
            publish(token) { it.copy(page = page, pageStart = actualStart, showingPreviousData = false,
                browseWindowIdentity = window) }
        }
    }

    /** 实际有界窗口改变才重置滚动；扫描修订或前方序号变化本身不丢保存的偏移。 */
    private suspend fun groupWindowIdentity(page: LibraryPage?, groups: LibraryGroupPage?): String = withContext(Dispatchers.Default) {
        val digest = MessageDigest.getInstance("SHA-256")
        fun part(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            digest.update(byteArrayOf((bytes.size ushr 24).toByte(), (bytes.size ushr 16).toByte(),
                (bytes.size ushr 8).toByte(), bytes.size.toByte()))
            digest.update(bytes)
        }
        part("groups"); part((groups?.groups?.size ?: 0).toString())
        for (group in groups?.groups.orEmpty()) { currentCoroutineContext().ensureActive(); part(group.key) }
        val tracks = page?.tracks.orEmpty()
        part("tracks"); part(tracks.size.toString())
        for (track in tracks) {
            currentCoroutineContext().ensureActive(); part(track.trackKey.providerId); part(track.trackKey.trackId)
        }
        digest.digest().joinToString("") { byte -> (byte.toInt() and 255).toString(16).padStart(2, '0') }
    }

    private fun pageTask(work: suspend (Long) -> Unit) {
        if (!visible || pageJob?.isActive == true) return
        val token = generation
        mutableState.update { it.copy(loading = true, issue = null) }
        pageJob = viewModelScope.launch {
            try { work(token) }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) { if (token == generation && visible) fail(error) }
            finally { if (token == generation) {
                mutableState.update { it.copy(loading = false) }
                refreshPageFavorites()
            } }
        }
    }

    private fun publish(token: Long, update: (LibraryUiState) -> LibraryUiState) {
        if (token == generation && visible) {
            mutableState.update { update(it).copy(favoriteProjectionIssue = null) }
            rememberNavigation()
            refreshPageFavorites()
        }
    }

    private fun refreshPageFavorites() {
        val state = mutableState.value
        val page = state.page ?: return
        if (!visible || state.loading || state.showingPreviousData || view != page.view) return
        val target = state.overview?.favoriteSnapshot
        val active = favoriteRead
        if (favoriteJob?.isActive == true && active != null && active.page === page && active.view == page.view &&
            active.generation == generation && active.target == target) return
        favoriteJob?.cancel()
        favoriteRead = null
        if (page.favoriteSnapshot == target) return
        val read = FavoriteReadBinding(page, page.view, generation, target)
        favoriteRead = read
        favoriteJob = viewModelScope.launch {
            try {
                val updated = library.refreshFavorites(page)
                currentCoroutineContext().ensureActive()
                if (read.generation == generation && visible && view == read.view && favoriteRead === read) {
                    mutableState.update { current ->
                        if (current.page === page && current.overview?.favoriteSnapshot == read.target &&
                            updated.favoriteSnapshot == read.target)
                            current.copy(page = updated, favoriteProjectionIssue = null) else current
                    }
                }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                if (read.generation == generation && visible && view == read.view && favoriteRead === read) {
                    mutableState.update { current ->
                        if (current.page === page && current.overview?.favoriteSnapshot == read.target) current.copy(
                            page = page.copy(tracks = page.tracks.map { it.copy(favorite = null) }, favoriteSnapshot = null),
                            favoriteProjectionIssue = (error as? LibraryException)?.issue ?: LibraryIssue.STORAGE_UNAVAILABLE,
                        ) else current
                    }
                }
            } finally { if (favoriteRead === read) favoriteRead = null }
        }
    }

    private fun fail(error: Exception) {
        val issue = when (error) {
            is LibraryException -> error.issue
            is BackupException -> when (error.issue) {
                BackupIssue.BUSY -> LibraryIssue.BUSY
                BackupIssue.STORAGE_FULL -> LibraryIssue.STORAGE_FULL
                BackupIssue.RECOVERY_REQUIRED, BackupIssue.INTEGRITY_MISMATCH,
                BackupIssue.PATH_ESCAPE, BackupIssue.PENDING_FILE_OPERATION -> LibraryIssue.RECOVERY_REQUIRED
                else -> LibraryIssue.STORAGE_UNAVAILABLE
            }
            else -> LibraryIssue.STORAGE_UNAVAILABLE
        }
        mutableState.update { it.copy(loading = false, issue = issue, showingPreviousData = it.page != null) }
    }

    private fun rememberNavigation() {
        val state = mutableState.value
        if (searchOrigin != null || state.context == LibraryListContext.SEARCH) return
        saved["library.screen"] = state.screen.name
        saved["library.hub"] = state.showingHub
        saved["library.level"] = state.level.name
        saved["library.browse-parent"] = state.browseParent.name
        saved["library.context"] = state.context.name
        saved["library.source"] = state.query.sourceId
        saved["library.folder"] = state.query.folderNodeId
        saved["library.album"] = state.query.albumKey
        saved["library.artist"] = state.query.artistKey
        saved["library.parent"] = parentScreen.name
        saved["library.group"] = state.group?.let(::groupBundle)
        saved["library.group-after"] = state.groupAfterKey
        saved["library.browse-id"] = state.browseScrollId
        saved["library.browse-revision"] = state.browseRevision
        val anchor = state.page?.tracks?.firstOrNull()?.trackKey ?: pendingGroupAnchor
        saved["library.browse-anchor-provider"] = anchor?.providerId
        saved["library.browse-anchor-track"] = anchor?.trackId
        saved["library.group-origins"] = ArrayList(groupOrigins.map { origin -> Bundle().apply {
            putString("screen", origin.screen.name)
            putBundle("group", origin.group?.let(::groupBundle))
            putString("after", origin.afterKey)
            putString("scroll", origin.scrollId)
            origin.revision?.let { putLong("revision", it) }
            putString("anchor-provider", origin.anchor?.providerId)
            putString("anchor-track", origin.anchor?.trackId)
        } })
    }

    private fun groupBundle(group: LibraryGroupSelection): Bundle = Bundle().apply {
        putString("kind", group.kind.name); putString("key", group.key)
        putString("title", group.title); putString("subtitle", group.subtitle)
    }

    private fun readGroup(bundle: Bundle?): LibraryGroupSelection? {
        if (bundle == null) return null
        val kind = LibraryGroupKind.entries.firstOrNull { it.name == bundle.getString("kind") } ?: return null
        val key = bundle.getString("key")?.takeIf { it.length <= MAX_GROUP_KEY_LENGTH } ?: return null
        val title = bundle.getString("title")?.takeIf { it.length <= MAX_SEARCH_LENGTH }
        val subtitle = bundle.getString("subtitle")?.takeIf { it.length <= MAX_SEARCH_LENGTH }
        return LibraryGroupSelection(kind, key, title, subtitle)
    }

    private fun restoredGroupOrigins(): ArrayDeque<LibraryGroupOrigin> {
        val restored = saved.get<Any?>("library.group-origins") as? List<*> ?: return ArrayDeque()
        if (restored.size > 2) return ArrayDeque()
        val origins = ArrayDeque<LibraryGroupOrigin>()
        for (value in restored) {
            val bundle = value as? Bundle ?: return ArrayDeque()
            val screen = LibraryScreen.entries.firstOrNull { it.name == bundle.getString("screen") } ?: return ArrayDeque()
            val group = readGroup(bundle.getBundle("group"))
            if (screen !in setOf(LibraryScreen.ALBUMS, LibraryScreen.ARTISTS) &&
                !(screen == LibraryScreen.ALL && group?.kind == LibraryGroupKind.ARTIST)) return ArrayDeque()
            val scroll = bundle.getString("scroll")?.takeIf(::validScrollId) ?: return ArrayDeque()
            val after = bundle.getString("after")?.takeIf { it.length <= MAX_GROUP_KEY_LENGTH }
            val revision = bundle.takeIf { it.containsKey("revision") }?.getLong("revision")?.takeIf { it >= 0L }
            val provider = bundle.getString("anchor-provider")
            val track = bundle.getString("anchor-track")
            val anchor = if (provider != null && track != null) TrackKey(provider, track) else null
            origins.addLast(LibraryGroupOrigin(screen, group, after, scroll, revision, anchor))
        }
        return origins
    }

    private fun restoredGroupAnchor(): TrackKey? {
        if (!mutableState.value.isGroupBrowse &&
            !(mutableState.value.screen == LibraryScreen.DETAIL && mutableState.value.group != null)) return null
        val provider = saved.get<String>("library.browse-anchor-provider") ?: return null
        val track = saved.get<String>("library.browse-anchor-track") ?: return null
        return TrackKey(provider, track)
    }

    private fun validScrollId(value: String): Boolean = value.length == 36 &&
        runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

    private fun detailKey(): TrackKey? {
        val provider = saved.get<String>("library.detail.provider") ?: return null
        val track = saved.get<String>("library.detail.track") ?: return null
        return TrackKey(provider, track)
    }

    private fun restoredState(): LibraryUiState {
        saved.remove<String>("library.search")
        var screen = LibraryScreen.entries.firstOrNull { it.name == saved.get<String>("library.screen") } ?: LibraryScreen.ALL
        var context = LibraryListContext.entries.firstOrNull { it.name == saved.get<String>("library.context") } ?: LibraryListContext.ALL
        if (screen == LibraryScreen.SEARCH || context == LibraryListContext.SEARCH ||
            screen == LibraryScreen.DETAIL && saved.get<String>("library.parent") == LibraryScreen.SEARCH.name) {
            screen = LibraryScreen.ALL
            context = LibraryListContext.ALL
            saved["library.screen"] = screen.name
            saved["library.context"] = context.name
            saved["library.parent"] = LibraryScreen.ALL.name
            for (key in listOf("library.source", "library.folder", "library.album", "library.artist",
                "library.detail.provider", "library.detail.track")) saved.remove<String>(key)
            for (key in listOf("library.group", "library.group-after", "library.group-origins",
                "library.browse-id", "library.browse-revision", "library.browse-anchor-provider", "library.browse-anchor-track"))
                saved.remove<Any?>(key)
        }
        val source = saved.get<String>("library.source")
        val recent = screen == LibraryScreen.RECENT || context == LibraryListContext.RECENT ||
            screen == LibraryScreen.DETAIL && saved.get<String>("library.parent") == LibraryScreen.RECENT.name
        val query = LibraryQuery(sourceId = source,
            folderNodeId = saved.get<String>("library.folder").takeIf { source != null },
            albumKey = saved.get<String>("library.album"), artistKey = saved.get<String>("library.artist"),
            addedSinceEpochMs = if (recent) System.currentTimeMillis() - RECENT_WINDOW_MS else null,
        )
        val homeCompatible = screen == LibraryScreen.ALL && context == LibraryListContext.ALL && query == LibraryQuery()
        val restoredLevel = LibraryLevel.entries.firstOrNull { it.name == saved.get<String>("library.level") }
            ?: if (saved.get<Any?>("library.hub") as? Boolean != false && homeCompatible) LibraryLevel.ROOT
            else LibraryLevel.BROWSE
        val level = if (homeCompatible) restoredLevel else LibraryLevel.BROWSE
        val browseParent = if (saved.get<String>("library.browse-parent") == LibraryLevel.ROOT.name &&
            (screen == LibraryScreen.RECENT || screen == LibraryScreen.DETAIL &&
                saved.get<String>("library.parent") == LibraryScreen.RECENT.name)) LibraryLevel.ROOT else LibraryLevel.LOCAL_HOME
        val group = readGroup(saved.get<Bundle>("library.group"))?.takeIf {
            if (it.kind == LibraryGroupKind.ALBUM) query.albumKey == it.key && query.artistKey == null
            else query.artistKey == it.key && query.albumKey == null
        } ?: when {
            query.albumKey != null && query.artistKey == null -> LibraryGroupSelection(LibraryGroupKind.ALBUM, query.albumKey, null, null)
            query.artistKey != null && query.albumKey == null -> LibraryGroupSelection(LibraryGroupKind.ARTIST, query.artistKey, null, null)
            else -> null
        }
        val scroll = saved.get<String>("library.browse-id")?.takeIf(::validScrollId) ?: UUID.randomUUID().toString()
        val state = LibraryUiState(screen = screen, level = level, browseParent = browseParent, context = context, query = query,
            group = group, groupAfterKey = saved.get<String>("library.group-after")?.takeIf { it.length <= MAX_GROUP_KEY_LENGTH },
            browseScrollId = scroll, browseRevision = saved.get<Long>("library.browse-revision")?.takeIf { it >= 0L })
        return state.copy(groupScrollIds = (restoredGroupOrigins().map { it.scrollId } +
            listOfNotNull(scroll.takeIf { state.isGroupBrowse || state.group != null })).distinct())
    }

    companion object {
        private const val RECENT_WINDOW_MS = 30L * 24 * 60 * 60 * 1000
        private const val REUSE_VIEW_CHECK_TIMEOUT_MS = 3_000L
        private const val MAX_SEARCH_LENGTH = 4096
        // 4096字符标签经Unicode小写和码点键编码后可扩展，不能截掉合法长艺人名。
        private const val MAX_GROUP_KEY_LENGTH = 128 * 1024
    }
}
