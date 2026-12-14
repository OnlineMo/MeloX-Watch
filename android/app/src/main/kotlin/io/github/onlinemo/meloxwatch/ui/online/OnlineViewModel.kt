package io.github.onlinemo.meloxwatch.ui.online

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import io.github.onlinemo.meloxwatch.data.auth.AuthException
import io.github.onlinemo.meloxwatch.data.auth.SessionSnapshot
import io.github.onlinemo.meloxwatch.data.auth.SessionValidity
import io.github.onlinemo.meloxwatch.data.themes.ThemeBitmapLease
import io.github.onlinemo.meloxwatch.data.online.OnlineCatalogFeature
import io.github.onlinemo.meloxwatch.data.online.OnlineCatalogQueueLease
import io.github.onlinemo.meloxwatch.data.online.OnlineLoginPresenter
import io.github.onlinemo.meloxwatch.data.online.OnlineLoginSnapshot
import io.github.onlinemo.meloxwatch.data.online.OnlineNetworkMonitor
import io.github.onlinemo.meloxwatch.data.online.OnlineQueueDirectory
import io.github.onlinemo.meloxwatch.data.online.OnlineQueueTicket
import io.github.onlinemo.meloxwatch.data.online.OnlineSearchHistoryCleanup
import io.github.onlinemo.meloxwatch.data.online.OnlineSearchHistoryException
import io.github.onlinemo.meloxwatch.data.online.OnlineSearchHistoryIssue
import io.github.onlinemo.meloxwatch.data.online.OnlineSearchHistoryScope
import io.github.onlinemo.meloxwatch.data.online.OnlineSearchHistoryView
import io.github.onlinemo.meloxwatch.data.online.authCatalogIssue
import io.github.onlinemo.meloxwatch.model.OnlineCatalogEntry
import io.github.onlinemo.meloxwatch.model.OnlineCatalogEntryKind
import io.github.onlinemo.meloxwatch.model.OnlineCatalogException
import io.github.onlinemo.meloxwatch.model.OnlineCatalogIssue
import io.github.onlinemo.meloxwatch.model.OnlineCatalogKind
import io.github.onlinemo.meloxwatch.model.OnlineCatalogProgress
import io.github.onlinemo.meloxwatch.model.OnlineCatalogQuery
import io.github.onlinemo.meloxwatch.model.OnlineCatalogSnapshot
import io.github.onlinemo.meloxwatch.model.QueueSnapshot
import io.github.onlinemo.meloxwatch.playback.OnlineQueueAction
import io.github.onlinemo.meloxwatch.playback.OnlineQueueCommand
import io.github.onlinemo.meloxwatch.playback.resources.StreamingQuality
import io.github.onlinemo.meloxwatch.ui.ProbePaneNavigationCapture
import io.github.onlinemo.meloxwatch.ui.ProbePaneVisit
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal enum class OnlineScreen { HOME, LOGIN, SEARCH, CATALOG, TRACK_ACTION, LOGOUT_CONFIRM }

internal data class OnlineUiState(
    val screen: OnlineScreen = OnlineScreen.HOME,
    val account: SessionSnapshot = SessionSnapshot(),
    val online: Boolean = false,
    val login: OnlineLoginSnapshot = OnlineLoginSnapshot(),
    val kind: OnlineCatalogKind? = null,
    val title: String? = null,
    val searchDraft: String = "",
    val searchHistory: OnlineSearchHistoryView? = null,
    val searchHistoryIssue: OnlineSearchHistoryIssue? = null,
    val searchHistoryCleanup: OnlineSearchHistoryCleanup? = null,
    val snapshot: OnlineCatalogSnapshot? = null,
    val rows: List<OnlineCatalogEntry> = emptyList(),
    val pageStart: Long = 0L,
    val selected: OnlineCatalogEntry? = null,
    val quality: StreamingQuality = StreamingQuality.STANDARD,
    val busy: Boolean = false,
    val progress: OnlineCatalogProgress? = null,
    val issue: OnlineCatalogIssue? = null,
    val submission: OnlineQueueSubmission? = null,
) {
    override fun toString(): String = "OnlineUiState(screen=$screen, busy=$busy, issue=$issue, redacted)"
}

/** One visible-page operation and one bounded login run; no saved URL, credential or independent Player. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class OnlineViewModel(
    private val featureProvider: suspend () -> OnlineCatalogFeature,
    private val queues: suspend () -> QueueSnapshot?,
    private val directory: OnlineQueueDirectory,
    private val submit: suspend (OnlineQueueCommand) -> OnlineQueueSubmission,
    private val onAccepted: (OnlineQueueAction) -> Unit,
    private val networkFactory: () -> OnlineNetworkMonitor,
) : ViewModel() {
    private val mutableState = MutableStateFlow(OnlineUiState())
    val state = mutableState.asStateFlow()
    @Volatile private var visible = false
    @Volatile private var intent = 0L
    @Volatile private var operationIntent: Long? = null
    private var feature: OnlineCatalogFeature? = null
    private var query: OnlineCatalogQuery? = null
    private var returnToPlaylists = false
    private var sharedSearch = false

    internal val isSharedSearchPage: Boolean get() = sharedSearch
    private var operation: Job? = null
    private var pendingStart: PendingStart? = null
    private var sessionObserver: Job? = null
    private var networkObserver: Job? = null
    private var loginObserver: Job? = null
    private var historyCleanupObserver: Job? = null
    private var network: OnlineNetworkMonitor? = null
    private var login: OnlineLoginPresenter? = null
    private var queueOperationId: String? = null
    private var edgeBackSuspension: EdgeBackSuspension? = null
    private var edgeBackDispatching = false
    private data class BackPaneKey(val screen: OnlineScreen, val kind: OnlineCatalogKind?, val argument: String?, val selectedId: String?)
    private fun backPaneKey(screen: OnlineScreen = mutableState.value.screen,
        requested: OnlineCatalogQuery? = query, selectedId: String? = mutableState.value.selected?.id): BackPaneKey {
        val catalog = screen == OnlineScreen.CATALOG || screen == OnlineScreen.TRACK_ACTION
        return BackPaneKey(screen, requested?.kind.takeIf { catalog }, requested?.argument.takeIf { catalog },
            selectedId.takeIf { screen == OnlineScreen.TRACK_ACTION })
    }
    private var lastBackPaneKey = backPaneKey()
    private var backPaneToken: Any = Any()
    private var preparedBackVisit: ProbePaneVisit? = null
    private var backNavigation: ProbePaneNavigationCapture? = null
    private var backBinding = Any()
    private var pendingBackCapture: Any? = null
    private var bypassBackCapture = false
    internal val backPreviewPane: ProbePaneVisit get() {
        val key = backPaneKey()
        val prepared = preparedBackVisit?.takeIf { it.key == key }
        if (key != lastBackPaneKey || prepared != null) {
            lastBackPaneKey = key
            backPaneToken = prepared?.token ?: Any()
            if (prepared != null) preparedBackVisit = null
        }
        return ProbePaneVisit(key, backPaneToken)
    }
    internal fun isBackPreviewSharedSearchRoot(key: Any): Boolean = when ((key as? BackPaneKey)?.screen) {
        OnlineScreen.HOME, OnlineScreen.SEARCH, OnlineScreen.CATALOG -> true
        else -> false
    }
    internal fun backPreviewSaveableKey(key: Any): String? {
        val pane = key as? BackPaneKey ?: return null
        return listOf(pane.screen.name, pane.kind?.name, pane.argument, pane.selectedId).joinToString("|") { value ->
            value?.let { "${it.length}:$it" } ?: "-"
        }
    }
    internal fun bindBackPreviewNavigation(capture: ProbePaneNavigationCapture): AutoCloseable {
        val binding = Any()
        backBinding = binding
        backNavigation = capture
        pendingBackCapture = null
        return AutoCloseable { if (backBinding === binding) { backNavigation = null; pendingBackCapture = null; backBinding = Any() } }
    }
    private fun captureBackEntry(targetKey: Any, parentKey: Any, action: () -> Unit): Boolean {
        if (!visible || edgeBackDispatching || bypassBackCapture) return false
        val from = backPreviewPane
        if (from.key == targetKey) return false
        if (pendingBackCapture != null) return true
        val capture = backNavigation ?: return false
        val target = ProbePaneVisit(targetKey, Any())
        val pending = Any()
        val binding = backBinding
        val owner = intent
        val account = OnlineSearchHistoryScope.of(mutableState.value.account)
        pendingBackCapture = pending
        val deferred = capture.beforeEnter(from, target, parentKey,
            onRejected = { if (pendingBackCapture === pending) pendingBackCapture = null }) {
            if (pendingBackCapture === pending) {
                pendingBackCapture = null
                if (visible && backBinding === binding && backNavigation === capture && intent == owner &&
                    backPreviewPane == from && account.matches(OnlineSearchHistoryScope.of(mutableState.value.account))) {
                    bypassBackCapture = true
                    preparedBackVisit = target
                    try { action() } finally { backPreviewPane; preparedBackVisit = null; bypassBackCapture = false }
                }
            }
        }
        if (deferred || pendingBackCapture !== pending) return true
        pendingBackCapture = null
        return false
    }

    /** The real cleanup slot can remain owned after its visible busy summary was retired. */
    internal val edgeBackBlocked: Boolean get() = operation != null || pendingStart != null || queueOperationId != null ||
        mutableState.value.busy || mutableState.value.screen in setOf(OnlineScreen.LOGIN, OnlineScreen.LOGOUT_CONFIRM)

    internal fun suspendForEdgeBack(token: Any, onSuspended: () -> Boolean = { true }): Boolean {
        if (!visible || edgeBackSuspension != null || edgeBackBlocked) return false
        edgeBackSuspension = EdgeBackSuspension(token, mutableState.value.screen, query)
        setVisible(false, retainEdgeBack = true)
        // Input invalidation synchronously publishes visibility; install this Visit before that callback.
        return onSuspended()
    }

    /** Only the admitted Visit may use button navigation while its observers remain hidden. */
    internal fun dispatchEdgeBack(token: Any, dispatch: () -> Unit) {
        val suspended = edgeBackSuspension
        if (suspended == null) { dispatch(); return }
        if (suspended.token !== token || suspended.released || edgeBackDispatching) return
        edgeBackDispatching = true
        try { dispatch() } finally { edgeBackDispatching = false }
    }

    internal fun releaseEdgeBack(token: Any) {
        edgeBackSuspension?.takeIf { it.token === token }?.released = true
    }

    fun setVisible(value: Boolean, retainEdgeBack: Boolean = false) {
        val suspended = edgeBackSuspension
        val retain = !value && retainEdgeBack && suspended != null && !suspended.released
        if (visible == value && (suspended == null || retain)) return
        val resume = suspended?.takeIf { value && it.released }
        if (!retain) edgeBackSuspension = null
        visible = value
        pendingBackCapture = null
        intent += 1L
        cancelOperation()
        if (value && suspended != null && resume == null) {
            // A new visibility owner has no release receipt for the previous Visit.
            mutableState.value = mutableState.value.copy(selected = null, searchHistory = null, searchHistoryIssue = null,
                screen = if (mutableState.value.screen == OnlineScreen.TRACK_ACTION) OnlineScreen.CATALOG else mutableState.value.screen)
        }
        if (!value) {
            login?.leave()
            loginObserver?.cancel()
            loginObserver = null
            historyCleanupObserver?.cancel()
            historyCleanupObserver = null
            sessionObserver?.cancel()
            sessionObserver = null
            networkObserver?.cancel()
            networkObserver = null
            network?.close()
            network = null
            mutableState.value = mutableState.value.copy(login = OnlineLoginSnapshot(), busy = false, progress = null,
                selected = if (retain) mutableState.value.selected else null,
                searchHistory = if (retain) mutableState.value.searchHistory else null,
                searchHistoryIssue = if (retain) mutableState.value.searchHistoryIssue else null,
                screen = if (!retain && mutableState.value.screen == OnlineScreen.TRACK_ACTION) OnlineScreen.CATALOG else mutableState.value.screen)
            return
        }
        if (resume != null && feature != null) {
            // A cancelled drag reattaches the existing owners without replaying catalog/history IO.
            val unchanged = mutableState.value.screen == resume.screen && query === resume.query
            val current = requireFeature()
            observe(current)
            if (!unchanged) {
                if (mutableState.value.screen == OnlineScreen.SEARCH) start { loadSearchHistory(current) }
                else if (query != null && mutableState.value.screen == OnlineScreen.CATALOG && mutableState.value.snapshot == null) {
                    start { load(current, refresh = false) }
                }
            }
            return
        }
        start {
            val current = initializedFeature()
            if (mutableState.value.screen == OnlineScreen.LOGIN) enterLogin(current)
            else if (mutableState.value.screen == OnlineScreen.SEARCH) loadSearchHistory(current)
            else if (!sharedSearch && query != null && mutableState.value.screen == OnlineScreen.CATALOG) load(current, refresh = false)
        }
    }

    /** A new discovery visit retires the old query before visibility can resume catalog IO. */
    fun prepareListenNow(): Boolean {
        if (visible) return false
        sharedSearch = false
        home()
        return true
    }

    fun prepareSharedSearch(): Boolean {
        if (visible) return false
        sharedSearch = true
        query = null
        returnToPlaylists = false
        navigate(OnlineScreen.SEARCH)
        mutableState.value = mutableState.value.copy(kind = OnlineCatalogKind.SEARCH,
            searchDraft = "", rows = emptyList(), snapshot = null, title = null, pageStart = 0L,
            searchHistory = null, searchHistoryIssue = null)
        return true
    }

    /** One explicit submit supersedes catalog work through its existing bounded cleanup slot. */
    fun editSharedSearch(value: String) {
        if (!visible || !sharedSearch || mutableState.value.screen !in
            setOf(OnlineScreen.HOME, OnlineScreen.SEARCH, OnlineScreen.CATALOG)) return
        query = null
        navigate(OnlineScreen.SEARCH)
        mutableState.value = mutableState.value.copy(kind = OnlineCatalogKind.SEARCH,
            searchDraft = value.take(256), rows = emptyList(), snapshot = null, title = null, pageStart = 0L)
    }

    /** Submission initializes the original feature before using its session or catalog. */
    fun searchShared(value: String) {
        val term = value.trim()
        if (!visible || !sharedSearch || term.isBlank() || value.length > 256 || value.any { it.code < 32 } ||
            mutableState.value.screen !in setOf(OnlineScreen.HOME, OnlineScreen.SEARCH, OnlineScreen.CATALOG)) return
        val requested = OnlineCatalogQuery(OnlineCatalogKind.SEARCH, term)
        if (captureBackEntry(backPaneKey(OnlineScreen.CATALOG, requested), backPaneKey(OnlineScreen.SEARCH)) { searchShared(value) }) return
        query = requested
        navigate(OnlineScreen.CATALOG)
        mutableState.value = mutableState.value.copy(kind = OnlineCatalogKind.SEARCH, searchDraft = value,
            title = null, rows = emptyList(), snapshot = null, pageStart = 0L)
        start {
            val current = initializedFeature()
            query = requested
            mutableState.value = mutableState.value.copy(searchDraft = value, kind = OnlineCatalogKind.SEARCH)
            recordSearch(current, current.sessions.snapshot.value, term)
            load(current, refresh = false)
        }
    }

    private suspend fun initializedFeature(): OnlineCatalogFeature {
        val current = feature ?: featureProvider().also { feature = it }
        currentCoroutineContext().ensureActive()
        current.sessions.restore()
        currentCoroutineContext().ensureActive()
        observe(current)
        return current
    }

    private fun observe(current: OnlineCatalogFeature) {
        sessionObserver?.cancel()
        sessionObserver = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            var initial = true
            current.sessions.snapshot.collect { account ->
                if (!visible) return@collect
                val first = initial
                initial = false
                val previous = mutableState.value.account
                val historyChanged = !OnlineSearchHistoryScope.of(previous).matches(OnlineSearchHistoryScope.of(account))
                mutableState.value = mutableState.value.copy(account = account,
                    searchHistory = if (historyChanged) null else mutableState.value.searchHistory,
                    searchHistoryIssue = if (historyChanged) null else mutableState.value.searchHistoryIssue)
                val scopeChanged = previous.account?.let { old ->
                    old.providerId != account.account?.providerId || old.accountId != account.account?.accountId
                } == true
                if (scopeChanged || account.validity == SessionValidity.SIGNED_OUT || account.validity == SessionValidity.UNAVAILABLE) {
                    query = null
                    mutableState.value = mutableState.value.copy(rows = emptyList(), snapshot = null, selected = null, title = null,
                        searchDraft = "", searchHistory = null, searchHistoryIssue = null)
                }
                if (!first && historyChanged && mutableState.value.screen == OnlineScreen.SEARCH) {
                    intent += 1L
                    cancelOperation()
                    start { loadSearchHistory(current) }
                }
                if (account.validity == SessionValidity.VERIFIED && mutableState.value.screen == OnlineScreen.LOGIN) {
                    login?.leave()
                    mutableState.value = mutableState.value.copy(screen = OnlineScreen.HOME, login = OnlineLoginSnapshot(), issue = null)
                }
            }
        }
        val presenter = login ?: current.login(viewModelScope).also { login = it }
        historyCleanupObserver?.cancel()
        historyCleanupObserver = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            presenter.historyCleanup.collect { cleanup ->
                if (visible) mutableState.value = mutableState.value.copy(searchHistoryCleanup = cleanup)
            }
        }
        val monitor = network ?: networkFactory().also { network = it }
        monitor.start()
        networkObserver?.cancel()
        networkObserver = viewModelScope.launch {
            monitor.online.collect { online ->
                if (visible) {
                    mutableState.value = mutableState.value.copy(online = online)
                    login?.networkChanged(online)
                }
            }
        }
    }

    fun beginLogin() {
        if (!visible) return
        if (captureBackEntry(backPaneKey(OnlineScreen.LOGIN), backPaneKey(OnlineScreen.HOME), ::beginLogin)) return
        navigate(OnlineScreen.LOGIN)
        start { enterLogin(requireFeature()) }
    }

    private fun enterLogin(current: OnlineCatalogFeature) {
        val presenter = login ?: current.login(viewModelScope).also { login = it }
        loginObserver?.cancel()
        loginObserver = viewModelScope.launch {
            presenter.state.collect { value ->
                if (visible && mutableState.value.screen == OnlineScreen.LOGIN) {
                    mutableState.value = mutableState.value.copy(login = value)
                }
            }
        }
        presenter.enter(network?.online?.value == true)
    }

    fun refreshLogin() {
        if (visible && mutableState.value.screen == OnlineScreen.LOGIN) {
            if (login == null) beginLogin() else login?.refresh()
        }
    }

    fun showLogoutConfirmation() {
        if (!visible) return
        if (captureBackEntry(backPaneKey(OnlineScreen.LOGOUT_CONFIRM), backPaneKey(OnlineScreen.HOME), ::showLogoutConfirmation)) return
        navigate(OnlineScreen.LOGOUT_CONFIRM)
    }
    fun confirmLogout() {
        if (!visible || mutableState.value.screen != OnlineScreen.LOGOUT_CONFIRM) return
        start {
            val current = requireFeature()
            val presenter = login ?: current.login(viewModelScope).also { login = it }
            presenter.logout().join()
            query = null
            mutableState.value = mutableState.value.copy(screen = OnlineScreen.HOME, account = current.sessions.snapshot.value,
                rows = emptyList(), snapshot = null, selected = null, searchDraft = "", searchHistory = null,
                searchHistoryIssue = null, searchHistoryCleanup = presenter.historyCleanup.value,
                issue = current.sessions.snapshot.value.issue?.let(::authCatalogIssue)
                    ?: presenter.lyricsCleanupIssue?.let { OnlineCatalogIssue.STORAGE_UNAVAILABLE })
        }
    }

    fun showSearch() {
        if (!visible && !edgeBackDispatching) return
        if (captureBackEntry(backPaneKey(OnlineScreen.SEARCH), backPaneKey(OnlineScreen.HOME), ::showSearch)) return
        query = null
        navigate(OnlineScreen.SEARCH)
        mutableState.value = mutableState.value.copy(rows = emptyList(), snapshot = null, title = null, kind = OnlineCatalogKind.SEARCH,
            searchHistory = null, searchHistoryIssue = null)
        start { loadSearchHistory(requireFeature()) }
    }
    fun editSearch(value: String) {
        if (!visible || mutableState.value.screen != OnlineScreen.SEARCH || mutableState.value.busy) return
        if (value.length <= 256 && value.none { it.code < 32 }) mutableState.value = mutableState.value.copy(searchDraft = value)
    }
    fun clearSearchDraft() { editSearch("") }
    fun chooseSearchHistory(expected: OnlineSearchHistoryView, index: Int): Boolean {
        if (!visible || mutableState.value.screen != OnlineScreen.SEARCH || mutableState.value.busy ||
            mutableState.value.searchHistory !== expected || expected.issue != null || index !in expected.queries.indices ||
            !historyScopeCurrent(expected.scope)) return false
        query = null
        navigate(OnlineScreen.SEARCH)
        mutableState.value = mutableState.value.copy(searchDraft = expected.queries[index], rows = emptyList(), snapshot = null,
            title = null, kind = OnlineCatalogKind.SEARCH)
        return true
    }
    fun clearSearchHistory(expected: OnlineSearchHistoryView) {
        if (!visible || mutableState.value.screen != OnlineScreen.SEARCH || mutableState.value.busy ||
            mutableState.value.searchHistory !== expected || expected.queries.isEmpty() && expected.issue != OnlineSearchHistoryIssue.CORRUPT &&
            expected.clearToken == null) return
        val owner = intent
        start {
            if (!historyPageCurrent(owner, expected.scope) || mutableState.value.searchHistory !== expected) return@start
            try {
                val cleared = requireFeature().searchHistory.clear(expected)
                currentCoroutineContext().ensureActive()
                if (historyPageCurrent(owner, expected.scope) && mutableState.value.searchHistory === expected) {
                    mutableState.value = mutableState.value.copy(searchHistory = cleared, searchHistoryIssue = null)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: OnlineSearchHistoryException) {
                if (historyPageCurrent(owner, expected.scope) && mutableState.value.searchHistory === expected) {
                    mutableState.value = mutableState.value.copy(searchHistory = error.recoverableView ?: expected, searchHistoryIssue = error.issue)
                }
            }
        }
    }
    fun retrySearchHistoryCleanup(expected: OnlineSearchHistoryCleanup) {
        if (!visible || mutableState.value.busy || mutableState.value.searchHistoryCleanup !== expected) return
        start {
            if (mutableState.value.searchHistoryCleanup === expected) login?.retryHistoryCleanup(expected)?.join()
        }
    }
    fun search() {
        val value = mutableState.value.searchDraft.trim()
        if (value.isBlank() || !visible || mutableState.value.screen != OnlineScreen.SEARCH || mutableState.value.busy) return
        open(OnlineCatalogQuery(OnlineCatalogKind.SEARCH, value), historySnapshot = mutableState.value.account)
    }
    private fun historyScopeCurrent(scope: OnlineSearchHistoryScope): Boolean =
        scope.matches(OnlineSearchHistoryScope.of(mutableState.value.account)) &&
            feature?.sessions?.snapshot?.value?.let { scope.matches(OnlineSearchHistoryScope.of(it)) } == true
    private fun historyPageCurrent(owner: Long, scope: OnlineSearchHistoryScope): Boolean =
        visible && intent == owner && mutableState.value.screen == OnlineScreen.SEARCH && historyScopeCurrent(scope)
    private suspend fun loadSearchHistory(current: OnlineCatalogFeature) {
        val captured = current.sessions.snapshot.value
        val scope = OnlineSearchHistoryScope.of(captured)
        val owner = intent
        try {
            val loaded = current.searchHistory.read(captured)
            currentCoroutineContext().ensureActive()
            if (historyPageCurrent(owner, scope)) mutableState.value = mutableState.value.copy(searchHistory = loaded,
                searchHistoryIssue = loaded.issue)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: OnlineSearchHistoryException) {
            if (historyPageCurrent(owner, scope)) mutableState.value = mutableState.value.copy(searchHistoryIssue = error.issue)
        }
    }
    private suspend fun recordSearch(current: OnlineCatalogFeature, captured: SessionSnapshot, value: String) {
        val owner = intent
        val scope = OnlineSearchHistoryScope.of(captured)
        if (!historyScopeCurrent(scope)) throw CancellationException("Online account changed")
        if (scope.accountHash == null) return
        try {
            val recorded = current.searchHistory.record(captured, value)
            currentCoroutineContext().ensureActive()
            if (visible && intent == owner && historyScopeCurrent(scope)) mutableState.value = mutableState.value.copy(
                searchHistory = recorded, searchHistoryIssue = null)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: OnlineSearchHistoryException) {
            if (visible && intent == owner && historyScopeCurrent(scope)) mutableState.value = mutableState.value.copy(searchHistoryIssue = error.issue)
        }
        currentCoroutineContext().ensureActive()
        if (!historyScopeCurrent(scope)) throw CancellationException("Online account changed")
    }
    fun open(kind: OnlineCatalogKind) { if (kind != OnlineCatalogKind.PLAYLIST && kind != OnlineCatalogKind.SEARCH) open(OnlineCatalogQuery(kind)) }
    private fun open(value: OnlineCatalogQuery, title: String? = null, historySnapshot: SessionSnapshot? = null) {
        if (!visible && !edgeBackDispatching) return
        val parent = when {
            value.kind == OnlineCatalogKind.SEARCH -> backPaneKey(OnlineScreen.SEARCH)
            returnToPlaylists && value.kind == OnlineCatalogKind.PLAYLIST ->
                backPaneKey(OnlineScreen.CATALOG, OnlineCatalogQuery(OnlineCatalogKind.PLAYLISTS))
            else -> backPaneKey(OnlineScreen.HOME)
        }
        if (captureBackEntry(backPaneKey(OnlineScreen.CATALOG, value), parent) { open(value, title, historySnapshot) }) return
        query = value
        navigate(OnlineScreen.CATALOG)
        mutableState.value = mutableState.value.copy(kind = value.kind, title = title, snapshot = null, rows = emptyList(), pageStart = 0L)
        start {
            val current = requireFeature()
            if (historySnapshot != null) recordSearch(current, historySnapshot, value.argument)
            load(current, refresh = false)
        }
    }

    fun choose(row: OnlineCatalogEntry) {
        if (!visible || mutableState.value.busy || row !in mutableState.value.rows) return
        val target = if (row.kind == OnlineCatalogEntryKind.PLAYLIST)
            backPaneKey(OnlineScreen.CATALOG, OnlineCatalogQuery(OnlineCatalogKind.PLAYLIST, row.id))
            else backPaneKey(OnlineScreen.TRACK_ACTION, selectedId = row.id)
        if (captureBackEntry(target, backPreviewPane.key) { choose(row) }) return
        if (row.kind == OnlineCatalogEntryKind.PLAYLIST) {
            returnToPlaylists = true
            open(OnlineCatalogQuery(OnlineCatalogKind.PLAYLIST, row.id), row.title)
        } else mutableState.value = mutableState.value.copy(screen = OnlineScreen.TRACK_ACTION, selected = row, issue = null, submission = null)
    }
    fun setQuality(value: StreamingQuality) { if (visible && !mutableState.value.busy) mutableState.value = mutableState.value.copy(quality = value) }
    suspend fun artwork(row: OnlineCatalogEntry, targetPx: Int): ThemeBitmapLease? {
        if (!visible || row !in mutableState.value.rows && row != mutableState.value.selected) return null
        val current = feature ?: return null
        val key = row.artworkKey
        if (key != null) {
            current.artworks.load(key, targetPx, mutableState.value.online)?.let { return it }
            if (current.artworks.hasTarget(key)) return null
        }
        if (!mutableState.value.online || row.kind != OnlineCatalogEntryKind.TRACK) return null
        val rebound = current.catalog.artworkKey(row.id) ?: return null
        return current.artworks.load(rebound, targetPx, allowNetwork = true)
    }
    fun refresh() { if (visible && query != null) start { load(requireFeature(), refresh = true) } }
    fun page(direction: Int) {
        if (!visible || direction !in listOf(-1, 1)) return
        start {
            val current = requireFeature()
            var snapshot = mutableState.value.snapshot ?: throw OnlineCatalogException(OnlineCatalogIssue.STALE_VIEW)
            val first = if (direction > 0) mutableState.value.pageStart + mutableState.value.rows.size
                else (mutableState.value.pageStart - PAGE_SIZE).coerceAtLeast(0L)
            val indexed = snapshot.kind in setOf(OnlineCatalogKind.LIKED, OnlineCatalogKind.PLAYLIST)
            if (direction > 0 && first >= snapshot.count && !snapshot.complete && !indexed) {
                if (!mutableState.value.online) return@start
                snapshot = current.catalog.next(snapshot, requireNotNull(query), ::progress)
            }
            if (first >= snapshot.count && snapshot.count > 0L) return@start
            loadPage(current, snapshot, first)
        }
    }

    private suspend fun load(current: OnlineCatalogFeature, refresh: Boolean) {
        val snapshot = current.catalog.load(requireNotNull(query), refresh, ::progress)
        val first = if (refresh) 0L else mutableState.value.pageStart.takeIf { it < snapshot.count } ?: 0L
        loadPage(current, snapshot, first)
    }

    private suspend fun loadPage(current: OnlineCatalogFeature, snapshot: OnlineCatalogSnapshot, first: Long) {
        var updated = snapshot
        var rows = current.catalog.page(updated, first)
        val indexed = updated.kind in setOf(OnlineCatalogKind.LIKED, OnlineCatalogKind.PLAYLIST)
        if (mutableState.value.online && indexed && first < updated.count && first >= updated.metadataCount) {
            // Offline browsing can leave this page ahead of the metadata cursor; fetch its one batch directly.
            updated = current.catalog.next(updated, requireNotNull(query), ::progress, first = first)
            rows = current.catalog.page(updated, first)
        }
        mutableState.value = mutableState.value.copy(snapshot = updated, pageStart = first, rows = rows)
    }

    fun playAll() = prepareQueue(0L, OnlineQueueAction.REPLACE_COMPLETE_LIST)
    fun playSelected(action: OnlineQueueAction) {
        val selected = mutableState.value.selected ?: return
        prepareQueue(selected.order, action, selected.id)
    }
    private fun prepareQueue(order: Long, action: OnlineQueueAction, selectedId: String? = null) {
        val initial = mutableState.value
        if (!visible || initial.busy || initial.kind == OnlineCatalogKind.PLAYLISTS ||
            initial.screen !in setOf(OnlineScreen.CATALOG, OnlineScreen.TRACK_ACTION)) return
        val owner = intent
        val screen = initial.screen
        val account = OnlineSearchHistoryScope.of(initial.account)
        val quality = initial.quality
        start {
            ensureQueueActionCurrent(owner, screen, selectedId, account)
            val current = requireFeature()
            val expected = queues()
            ensureQueueActionCurrent(owner, screen, selectedId, account)
            val old = mutableState.value.snapshot ?: throw OnlineCatalogException(OnlineCatalogIssue.STALE_VIEW)
            val complete = current.catalog.finish(old, requireNotNull(query), ::progress)
            ensureQueueActionCurrent(owner, screen, selectedId, account)
            val currentRows = current.catalog.page(complete, mutableState.value.pageStart)
            ensureQueueActionCurrent(owner, screen, selectedId, account)
            mutableState.value = mutableState.value.copy(snapshot = complete, rows = currentRows)
            if (order !in 0 until complete.count) throw OnlineCatalogException(OnlineCatalogIssue.STALE_VIEW)
            if (selectedId != null) {
                val selected = current.catalog.page(complete, order).firstOrNull()
                ensureQueueActionCurrent(owner, screen, selectedId, account)
                if (selected?.id != selectedId) throw OnlineCatalogException(OnlineCatalogIssue.STALE_VIEW)
            }
            var lease: OnlineCatalogQueueLease? = null
            var ticket: OnlineQueueTicket? = null
            try {
                val frozen = current.catalog.freeze(complete)
                lease = frozen
                ensureQueueActionCurrent(owner, screen, selectedId, account)
                val operationId = UUID.randomUUID().toString()
                queueOperationId = operationId
                val registered = directory.register(frozen, operationId, order, action, expected, quality)
                ticket = registered
                lease = null
                ensureQueueActionCurrent(owner, screen, selectedId, account)
                val result = submit(registered.command)
                // A service commit can precede a cancelled ACK. It remains authoritative;
                // this page must not replay play, roll back the queue or publish a stale navigation.
                ensureQueueActionCurrent(owner, screen, selectedId, account)
                mutableState.value = mutableState.value.copy(submission = result, issue = result.catalogIssue,
                    screen = if (result.accepted) OnlineScreen.CATALOG else mutableState.value.screen,
                    selected = if (result.accepted) null else mutableState.value.selected)
                if (result.accepted && currentCoroutineContext()[Job]?.isActive == true &&
                    queueActionCurrent(owner, OnlineScreen.CATALOG, null, account)) onAccepted(action)
            } finally {
                queueOperationId?.let(directory::cancel)
                queueOperationId = null
                ticket?.close()
                lease?.close()
            }
        }
    }

    private fun queueActionCurrent(owner: Long, screen: OnlineScreen, selectedId: String?,
        account: OnlineSearchHistoryScope): Boolean = visible && intent == owner && mutableState.value.screen == screen &&
        (selectedId == null || mutableState.value.selected?.id == selectedId) && historyScopeCurrent(account)

    private suspend fun ensureQueueActionCurrent(owner: Long, screen: OnlineScreen, selectedId: String?,
        account: OnlineSearchHistoryScope) {
        currentCoroutineContext().ensureActive()
        if (!queueActionCurrent(owner, screen, selectedId, account)) throw CancellationException("Online queue action retired")
    }

    fun cancel() {
        pendingBackCapture = null
        intent += 1L
        cancelOperation()
    }
    private fun cancelOperation() {
        pendingStart = null
        queueOperationId?.let(directory::cancel)
        operation?.cancel()
    }
    fun back(): Boolean {
        if ((!visible && !edgeBackDispatching) || mutableState.value.screen == OnlineScreen.HOME) return false
        val from = backPreviewPane
        pendingBackCapture = null
        bypassBackCapture = true
        try {
            when (mutableState.value.screen) {
                OnlineScreen.TRACK_ACTION -> navigate(OnlineScreen.CATALOG)
                OnlineScreen.CATALOG -> {
                    if (returnToPlaylists && mutableState.value.kind == OnlineCatalogKind.PLAYLIST) {
                        returnToPlaylists = false
                        open(OnlineCatalogKind.PLAYLISTS)
                    } else if (mutableState.value.kind == OnlineCatalogKind.SEARCH) showSearch()
                    else home()
                }
                else -> home()
            }
        } finally { bypassBackCapture = false }
        val target = backPreviewPane
        if (target.key != from.key) backNavigation?.returned(from, target)
        return true
    }
    private fun home() {
        query = null
        returnToPlaylists = false
        navigate(OnlineScreen.HOME)
        mutableState.value = mutableState.value.copy(rows = emptyList(), snapshot = null, selected = null, title = null, kind = null)
    }
    private fun navigate(screen: OnlineScreen) {
        intent += 1L
        cancelOperation()
        if (screen != OnlineScreen.LOGIN) login?.leave()
        mutableState.value = mutableState.value.copy(screen = screen, selected = null, issue = null, submission = null, progress = null, searchHistoryIssue = null)
    }

    private fun progress(value: OnlineCatalogProgress) {
        // Navigation invalidates old progress while the request still owns its cleanup slot.
        mutableState.update { current ->
            if (visible && operationIntent == intent) current.copy(progress = value) else current
        }
    }
    private fun requireFeature(): OnlineCatalogFeature = feature ?: throw OnlineCatalogException(OnlineCatalogIssue.CLOSED)
    private fun start(action: suspend () -> Unit) {
        if (!visible) return
        if (operation != null) {
            // Retain the old slot through noncancellable cleanup; one newest explicit intent may follow it.
            pendingStart = PendingStart(intent, action)
            mutableState.value = mutableState.value.copy(busy = true, issue = null)
            return
        }
        val owner = intent
        operationIntent = owner
        mutableState.value = mutableState.value.copy(busy = true, issue = null, submission = null)
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                action()
                currentCoroutineContext().ensureActive()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: OnlineCatalogException) { if (visible && intent == owner) mutableState.value = mutableState.value.copy(issue = error.issue) }
            catch (error: AuthException) { if (visible && intent == owner) mutableState.value = mutableState.value.copy(issue = authCatalogIssue(error.issue)) }
            catch (_: Exception) { if (visible && intent == owner) mutableState.value = mutableState.value.copy(issue = OnlineCatalogIssue.STORAGE_UNAVAILABLE) }
            finally {
                if (visible && intent == owner) mutableState.value = mutableState.value.copy(busy = false, progress = null)
            }
        }
        operation = job
        job.invokeOnCompletion {
            if (operation === job) {
                operation = null
                operationIntent = null
                val pending = pendingStart
                pendingStart = null
                if (visible && pending != null && pending.intent == intent) start(pending.action)
                else if (visible) mutableState.value = mutableState.value.copy(busy = false, progress = null)
            }
        }
        job.start()
    }

    override fun onCleared() {
        setVisible(false)
        login?.close()
        super.onCleared()
    }
    companion object { private const val PAGE_SIZE = 100 }
    private class PendingStart(val intent: Long, val action: suspend () -> Unit)
    private class EdgeBackSuspension(val token: Any, val screen: OnlineScreen, val query: OnlineCatalogQuery?) {
        var released = false
    }
}
