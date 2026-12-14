package io.github.onlinemo.meloxwatch.ui.online

import android.app.Application
import android.content.ComponentName
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.playback.ProbePlaybackService
import io.github.onlinemo.meloxwatch.ui.ProbePage
import io.github.onlinemo.meloxwatch.ui.ProbeViewModel
import io.github.onlinemo.meloxwatch.ui.ProbeEdgeBackAdmission
import io.github.onlinemo.meloxwatch.ui.ProbeEdgeBackScope
import io.github.onlinemo.meloxwatch.ui.ProbePageRuntimeTestFixture
import io.github.onlinemo.meloxwatch.ui.ProbePaneNavigationCapture
import io.github.onlinemo.meloxwatch.ui.ProbePaneVisit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode

/** Actual page admission, VM, native Room/history and controlled EAPI; no Activity/device claim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], application = Application::class, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class OnlineViewModelEdgeBackTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var fixture: OnlineSearchFixture
    @Before fun open() = runBlocking {
        fixture = OnlineSearchFixture(temporary.root)
        fixture.signIn()
    }
    @After fun close() = runBlocking { if (::fixture.isInitialized) fixture.close() }

    @Test(timeout = 30_000L) fun aCancelledVisitKeepsSelectionAndOriginalPageAndCompletionReturnsOneLevelWithoutRequery() = runBlocking {
        val model = fixture.visibleModel()
        val catalog = loadCatalog(model)
        var continuation: () -> Unit = {}
        var targetVisit: ProbePaneVisit? = null
        val returned = mutableListOf<Pair<ProbePaneVisit, ProbePaneVisit>>()
        val capture = object : ProbePaneNavigationCapture {
            override fun beforeEnter(from: ProbePaneVisit, target: ProbePaneVisit, parentKey: Any,
                onRejected: () -> Unit, resume: () -> Unit): Boolean {
                assertEquals(model.backPreviewPane, from)
                assertEquals(from.key, parentKey)
                targetVisit = target
                continuation = resume
                return true
            }
            override fun returned(from: ProbePaneVisit, target: ProbePaneVisit) { returned += from to target }
        }
        val firstBinding = model.bindBackPreviewNavigation(capture)
        model.choose(catalog.rows.single())
        assertEquals(OnlineScreen.CATALOG, model.state.value.screen)
        firstBinding.close()
        continuation()
        assertEquals(OnlineScreen.CATALOG, model.state.value.screen)
        val binding = model.bindBackPreviewNavigation(capture)
        model.choose(catalog.rows.single())
        firstBinding.close()
        continuation()
        assertEquals(targetVisit, model.backPreviewPane)
        continuation()
        val selected = model.state.value.selected
        val calls = fixture.calls.toList()
        var admission: ProbeEdgeBackAdmission? = null
        val pages = ProbePageRuntimeTestFixture { admission?.isInProgress == true }
        val activity = Any()
        var dispatched = 0
        try {
            admission = ProbeEdgeBackAdmission(
                readScope = { ProbeEdgeBackScope(pages.state.page, activity, pages.runtime.sourceEpoch.value, pages.runtime.windowEpoch.value) },
                blocked = { model.edgeBackBlocked }, hideUi = { token -> assertTrue(model.suspendForEdgeBack(token)) },
                restoreUi = { model.setVisible(true) }, releaseInput = model::releaseEdgeBack,
                dispatchBack = { token -> model.dispatchEdgeBack(token) {
                    dispatched++
                    assertTrue(model.back())
                    assertEquals(calls, fixture.calls.toList())
                } })
            val owner = checkNotNull(admission)
            val cancelled = checkNotNull(owner.begin(pages.selection))
            model.setVisible(false, retainEdgeBack = true)
            assertEquals(OnlineScreen.TRACK_ACTION, model.state.value.screen)
            assertSame(selected, model.state.value.selected)
            assertSame(catalog.snapshot, model.state.value.snapshot)
            assertEquals(catalog.pageStart, model.state.value.pageStart)
            assertSame(catalog.rows, model.state.value.rows)
            model.refresh()
            assertFalse(model.back())
            model.releaseEdgeBack(Any())
            var staleDispatches = 0
            model.dispatchEdgeBack(Any()) { staleDispatches++ }
            assertEquals(0, staleDispatches)
            owner.cancel(cancelled)
            assertFalse(owner.isInProgress)
            assertFalse(model.state.value.busy)
            assertSame(selected, model.state.value.selected)
            assertEquals(OnlineScreen.TRACK_ACTION, model.state.value.screen)
            assertEquals(calls, fixture.calls.toList())
            val completed = checkNotNull(owner.begin(pages.selection))
            owner.complete(completed)
            owner.complete(completed)
            owner.cancel(cancelled)
            assertEquals(1, dispatched)
            assertEquals(OnlineScreen.CATALOG, model.state.value.screen)
            assertNull(model.state.value.selected)
            assertSame(catalog.snapshot, model.state.value.snapshot)
            assertEquals(catalog.pageStart, model.state.value.pageStart)
            assertSame(catalog.rows, model.state.value.rows)
            assertEquals(calls, fixture.calls.toList())
            assertEquals(1, returned.size)
            assertEquals(model.backPreviewPane, returned.single().second)
        } finally {
            binding.close()
            try { admission?.close(); model.setVisible(false) } finally { pages.close() }
        }
    }

    @Test(timeout = 30_000L) fun catalogReturnDefersHistoryUntilReleaseAndCancellingSearchPreservesItsDraftAndHistory() = runBlocking {
        val model = fixture.visibleModel()
        loadCatalog(model)
        val calls = fixture.calls.toList()
        val token = Any()
        assertTrue(model.suspendForEdgeBack(token))
        model.dispatchEdgeBack(token) {
            assertTrue(model.back())
            assertEquals(OnlineScreen.SEARCH, model.state.value.screen)
            assertNull(model.state.value.searchHistory)
            assertFalse(model.state.value.busy)
            assertEquals(calls, fixture.calls.toList())
        }
        model.releaseEdgeBack(token)
        model.setVisible(true)
        val search = awaitOnlineState(model) { !it.busy && it.screen == OnlineScreen.SEARCH && it.searchHistory != null }
        model.editSearch("Preserved draft")
        val cancelled = Any()
        assertTrue(model.suspendForEdgeBack(cancelled))
        assertSame(search.searchHistory, model.state.value.searchHistory)
        assertEquals("Preserved draft", model.state.value.searchDraft)
        model.releaseEdgeBack(cancelled)
        model.setVisible(true)
        assertSame(search.searchHistory, model.state.value.searchHistory)
        assertEquals("Preserved draft", model.state.value.searchDraft)
        assertEquals(calls, fixture.calls.toList())
    }

    @Test(timeout = 30_000L) fun aCancelledPhysicalReplyStillBlocksAdmissionUntilItsOriginalCleanupReallyEnds() = runBlocking {
        val model = fixture.visibleModel()
        model.showSearch()
        awaitOnlineState(model) { !it.busy && it.screen == OnlineScreen.SEARCH }
        val gate = fixture.blockNextReply()
        try {
            model.editSearch("Held reply")
            model.search()
            awaitOnlineCondition { gate.entered.isCompleted }
            assertTrue(model.edgeBackBlocked)
            assertFalse(model.suspendForEdgeBack(Any()))
            model.setVisible(false)
            assertFalse(model.state.value.busy)
            assertTrue(model.edgeBackBlocked)
            model.setVisible(true)
            val calls = fixture.calls.toList()
            assertTrue(model.edgeBackBlocked)
            assertFalse(model.suspendForEdgeBack(Any()))
            assertEquals(calls, fixture.calls.toList())
            gate.release.complete(Unit)
            awaitOnlineState(model) { !it.busy && it.snapshot != null }
            assertTrue(gate.exited.isCompleted)
            assertFalse(model.edgeBackBlocked)
            val current = Any()
            assertTrue(model.suspendForEdgeBack(current))
            model.releaseEdgeBack(current)
            model.setVisible(true)
            assertFalse(model.edgeBackBlocked)
        } finally { gate.release.complete(Unit) }
    }

    @Test(timeout = 30_000L) fun realVisibilityRetirementRevokesTheVisitAndReentryCannotRestoreAnOldAccountSelection() = runBlocking {
        val model = fixture.visibleModel()
        val catalog = loadCatalog(model)
        model.choose(catalog.rows.single())
        val generation = model.state.value.account.generation
        var shown = true
        var admission: ProbeEdgeBackAdmission? = null
        val pages = ProbePageRuntimeTestFixture { admission?.isInProgress == true }
        val activity = Any()
        var dispatched = 0
        try {
            admission = ProbeEdgeBackAdmission(
                readScope = { if (shown) ProbeEdgeBackScope(pages.state.page, activity, pages.runtime.sourceEpoch.value, pages.runtime.windowEpoch.value) else null },
                blocked = { model.edgeBackBlocked }, hideUi = { token -> assertTrue(model.suspendForEdgeBack(token)) },
                restoreUi = { model.setVisible(shown) }, releaseInput = model::releaseEdgeBack,
                dispatchBack = { token -> model.dispatchEdgeBack(token) { dispatched++; model.back() } })
            val owner = checkNotNull(admission)
            val retired = checkNotNull(owner.begin(pages.selection))
            fixture.signIn("202")
            assertEquals(generation, model.state.value.account.generation)
            assertTrue(model.state.value.selected != null)
            shown = false
            model.setVisible(false)
            owner.recheck()
            owner.complete(retired)
            assertFalse(owner.isInProgress)
            assertEquals(0, dispatched)
            assertEquals(OnlineScreen.CATALOG, model.state.value.screen)
            assertNull(model.state.value.selected)
            assertNull(model.state.value.searchHistory)
            shown = true
            model.setVisible(true)
            awaitOnlineState(model) { !it.busy && it.account.generation == fixture.sessions.snapshot.value.generation }
            assertNull(model.state.value.selected)
            assertNull(model.state.value.snapshot)
            assertTrue(model.state.value.rows.isEmpty())
            assertEquals(listOf("Controlled edge source"), fixture.calls.toList())
            val next = loadCatalog(model)
            model.choose(next.rows.single())
            assertTrue(model.suspendForEdgeBack(Any()))
            // A new visibility owner cannot claim cancellation restoration without the old release.
            model.setVisible(true)
            awaitOnlineState(model) { !it.busy }
            assertEquals(OnlineScreen.CATALOG, model.state.value.screen)
            assertNull(model.state.value.selected)
        } finally {
            try { admission?.close(); model.setVisible(false) } finally { pages.close() }
        }
    }

    @Config(application = MeloXApplication::class)
    @Test(timeout = 30_000L) fun actualInputInvalidationSeesTheInstalledVisitBeforeItsSynchronousVisibilityCallback() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as MeloXApplication
        Shadows.shadowOf(app).declareComponentUnbindable(ComponentName(app, ProbePlaybackService::class.java))
        val model = fixture.visibleModel()
        val catalog = loadCatalog(model)
        model.choose(catalog.rows.single())
        val selected = model.state.value.selected
        val calls = fixture.calls.toList()
        val store = ViewModelStore()
        val probe = ViewModelProvider(store, viewModelFactory {
            initializer { ProbeViewModel(app, SavedStateHandle()) }
        })[ProbeViewModel::class.java]
        var armed = false
        var callbacks = 0
        val presentation = probe.bindUiPresentation(update = {
            if (armed) {
                callbacks++
                model.setVisible(!probe.pageMotionBlocked, retainEdgeBack = probe.pageMotionBlocked)
            }
        }, retire = {})
        try {
            probe.onForeground()
            probe.setWindowFocused(true)
            probe.setWindowPresented(true)
            probe.showPage(ProbePage.ONLINE)
            armed = true
            val token = Any()
            assertTrue(model.suspendForEdgeBack(token) { probe.beginPageMotion(token, presentation) })
            assertTrue(callbacks > 0)
            assertTrue(probe.pageMotionBlocked)
            assertEquals(OnlineScreen.TRACK_ACTION, model.state.value.screen)
            assertSame(selected, model.state.value.selected)
            assertSame(catalog.snapshot, model.state.value.snapshot)
            assertFalse(model.back())
            model.releaseEdgeBack(token)
            assertTrue(probe.endPageMotion(token))
            assertFalse(probe.pageMotionBlocked)
            assertSame(selected, model.state.value.selected)
            assertEquals(OnlineScreen.TRACK_ACTION, model.state.value.screen)
            assertEquals(calls, fixture.calls.toList())
        } finally {
            armed = false
            try { probe.onBackground() }
            finally {
                presentation.close()
                store.clear()
                Shadows.shadowOf(Looper.getMainLooper()).idle()
            }
        }
    }

    private suspend fun loadCatalog(model: OnlineViewModel): OnlineUiState {
        model.showSearch()
        awaitOnlineState(model) { !it.busy && it.screen == OnlineScreen.SEARCH }
        model.editSearch("Controlled edge source")
        model.search()
        return awaitOnlineState(model) { !it.busy && it.screen == OnlineScreen.CATALOG && it.snapshot != null }
    }
}
