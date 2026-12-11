package io.github.onlinemo.meloxwatch.ui.library

import android.app.Activity
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.backup.BackupStartupState
import io.github.onlinemo.meloxwatch.data.themes.BackgroundRoundClip
import io.github.onlinemo.meloxwatch.data.local.FixtureAudioProvider
import io.github.onlinemo.meloxwatch.data.local.LocalSourceKind
import io.github.onlinemo.meloxwatch.data.local.fixtureAudioProvider
import io.github.onlinemo.meloxwatch.model.QueueEntry
import io.github.onlinemo.meloxwatch.model.ScreenShape
import io.github.onlinemo.meloxwatch.ui.ProbePageContent
import io.github.onlinemo.meloxwatch.ui.ProbePaneTransition
import io.github.onlinemo.meloxwatch.ui.ProbeTheme
import io.github.onlinemo.meloxwatch.ui.ProbeUiState
import io.github.onlinemo.meloxwatch.ui.sourcePlaybackStatus
import io.github.onlinemo.meloxwatch.playback.QueuePlaybackIssue
import io.github.onlinemo.meloxwatch.ui.watch.WatchText
import io.github.onlinemo.meloxwatch.ui.watch.WatchListState
import io.github.onlinemo.meloxwatch.ui.watch.WatchRowEdgeContext
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchRowEdgeContext
import io.github.onlinemo.meloxwatch.ui.watch.rememberWatchListState
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowActivity
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.shadows.util.DataSource
import org.robolectric.util.ReflectionHelpers

/** Real registration/dispatch with production Sources reads; Main/Window and native audio remain device gates. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], manifest = Config.NONE, application = MeloXApplication::class,
    qualifiers = "en-rUS-w192dp-h192dp-round-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalCoroutinesApi::class)
class SourcesEntryLaunchersTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var app: MeloXApplication
    private var store = ViewModelStore()
    private var saved = SavedStateHandle()
    private lateinit var model: SourcesViewModel
    private lateinit var library: LibraryViewModel
    private var controller: ActivityController<ComponentActivity>? = null
    private var currentActivity: ComponentActivity? = null
    private val launchers = AtomicReference<SourcesEntryLaunchers?>()
    private var testSourcesList by mutableStateOf(false)
    private var sourcesPane by mutableStateOf(true)
    private var sourcesHost by mutableStateOf(SourcesHostPage.LIBRARY)
    private var pendingPlaybackStatus by mutableStateOf<ProbeUiState?>(null)
    private var commandPending by mutableStateOf(false)
    private var displayOverride by mutableStateOf<SourcesUiState?>(null)
    private var visibleKeys = emptyList<Any>()
    private val playedPreviews = mutableListOf<QueueEntry>()
    private val scrollDispatcher = StandardTestDispatcher(TestCoroutineScheduler())
    private val scrollScope = CoroutineScope(SupervisorJob() + scrollDispatcher)
    private var actualList: WatchListState? = null
    private val activity: ComponentActivity get() = checkNotNull(controller).get()

    @Before
    fun createHostAndModels(): Unit {
        app = RuntimeEnvironment.getApplication() as MeloXApplication
        compose.waitUntil(10_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            app.backups.startup.value !is BackupStartupState.Loading
        }
        assertTrue(app.backups.startup.value is BackupStartupState.Ready)
        DataSource.setFileDescriptorTransform { _, _ -> "sources-launcher-metadata" }
        ShadowMediaMetadataRetriever.addMetadata("sources-launcher-metadata", MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO, "yes")
        ShadowMediaMetadataRetriever.addMetadata("sources-launcher-metadata", MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO, "no")
        ShadowMediaMetadataRetriever.addMetadata("sources-launcher-metadata", MediaMetadataRetriever.METADATA_KEY_DURATION, "60000")
        ShadowMediaMetadataRetriever.addMetadata("sources-launcher-metadata", MediaMetadataRetriever.METADATA_KEY_MIMETYPE, "audio/mpeg")
        compose.runOnUiThread {
            createModels()
            mountHost(null)
        }
        awaitReady()
    }

    @After
    fun releaseHostAndPhysicalReads(): Unit = runBlocking {
        compose.runOnUiThread {
            controller?.close()
            controller = null
            currentActivity = null
            store.clear()
        }
        scrollScope.cancel()
        withTimeout(10_000L) { app.localProviderIo.awaitIdle() }
        ShadowMediaMetadataRetriever.reset()
    }

    @Test(timeout = 30_000L)
    fun theRegisteredFileReturnBeforeStartWaitsForForegroundAndRepeatedClicksDoNotLaunchTwice(): Unit {
        installSourcesPicker(app, SourcesPickerKind.FILE)
        val file = audio("registry-stopped")
        compose.runOnIdle {
            checkNotNull(launchers.get()).chooseFile()
            checkNotNull(launchers.get()).chooseFile()
        }
        val started = requireNotNull(Shadows.shadowOf(activity).nextStartedActivityForResult)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, started.intent.action)
        assertNull(Shadows.shadowOf(activity).nextStartedActivityForResult)
        compose.runOnUiThread {
            checkNotNull(controller).pause().stop()
            assertTrue(activity.activityResultRegistry.dispatchResult(started.requestCode, Activity.RESULT_OK, Intent().setData(file.uri)))
        }
        assertTrue(model.uiState.value.awaitingPickerForeground)
        assertEquals(0, file.provider.queryReads)
        assertNull(model.uiState.value.selected)
        compose.runOnUiThread { checkNotNull(controller).start().resume().visible() }
        awaitPreview(file)
        assertFalse(model.uiState.value.awaitingPickerForeground)
        assertNotNull(model.uiState.value.selected?.verifiedContentToken)
    }

    @Test(timeout = 30_000L)
    fun registryRecreationRetainsLiveMemoryButAFreshSourcesOwnerOnlyDrainsSavedPlatformState(): Unit {
        installSourcesPicker(app, SourcesPickerKind.FILE)
        val retained = audio("registry-retained")
        val first = launchFile()
        recreateHost(freshSourcesOwner = false)
        dispatch(first, retained)
        awaitPreview(retained)
        assertTrue(retained.provider.queryReads > 0)

        val expired = audio("registry-fresh-owner")
        val second = launchFile()
        recreateHost(freshSourcesOwner = true)
        assertTrue(model.uiState.value.drainingPicker)
        dispatch(second, expired)
        compose.waitForIdle()
        assertEquals(0, expired.provider.queryReads)
        assertNull(model.uiState.value.selected)
        assertFalse(model.uiState.value.awaitingPicker)
        assertTrue(saved.keys().isEmpty())
        assertEquals(0L, runBlocking { app.library.overview().sourceCount })
        assertNull(app.scans.state.value)

        val fresh = audio("registry-after-drain")
        val third = launchFile()
        dispatch(third, fresh)
        awaitPreview(fresh)
        assertTrue(fresh.provider.queryReads > 0)
    }

    @Test(timeout = 40_000L)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun newReadableSelectionsRevealPlayWhileRefreshesAndSavedReturnsKeepTheActualAnchor(): Unit {
        installSourcesPicker(app, SourcesPickerKind.FILE)
        compose.runOnIdle { model.refreshEntryCapabilities(); testSourcesList = true }
        compose.waitForIdle()
        browseToHelp(6)
        val file = audio("selection-scroll-first")
        dispatch(launchFile(), file)
        awaitPreview(file)
        compose.waitForIdle()
        finishPendingReveal()
        compose.onNodeWithText(app.getString(R.string.library_play_preview)).assertIsDisplayed()
        val firstId = requireNotNull(model.uiState.value.selected?.entry).queueEntryId
        assertTrue(playedPreviews.isEmpty())

        browseToHelp(7)
        val anchor = helpBounds()
        compose.runOnIdle { model.persistSelectedAccess() }
        compose.waitUntil(5_000L) { Shadows.shadowOf(Looper.getMainLooper()).idle(); !model.uiState.value.working }
        compose.waitForIdle()
        assertEquals(firstId, model.uiState.value.selected?.entry?.queueEntryId)
        assertHelpAnchor(anchor)

        compose.runOnIdle { commandPending = true }
        compose.waitForIdle()
        assertHelpAnchor(anchor)
        val prepared = model.uiState.value
        // A retired or non-audio selection has no playable row; that absence must not reset the saved anchor.
        for (absent in listOf(prepared.copy(selected = null),
            prepared.copy(selected = prepared.selected?.copy(entry = null, metadata = null)))) {
            compose.runOnIdle { displayOverride = absent }
            compose.waitForIdle()
            assertHelpAnchor(anchor)
            compose.runOnIdle { displayOverride = prepared }
            compose.waitForIdle()
            assertHelpAnchor(anchor)
        }
        compose.runOnIdle { displayOverride = null; commandPending = false }
        recreateHost(freshSourcesOwner = false)
        compose.waitForIdle()
        assertHelpAnchor(anchor)
        compose.onNodeWithText(app.getString(R.string.library_play_preview)).assertIsNotDisplayed()

        compose.runOnIdle { sourcesPane = false }
        compose.waitForIdle()
        val second = audio("selection-scroll-second")
        dispatch(launchFile(), second)
        awaitPreview(second)
        assertTrue(firstId != model.uiState.value.selected?.entry?.queueEntryId)
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnUiThread { sourcesPane = true }
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            // Await a bound viewport with a real request; only this fixture advances the independent scroll scheduler.
            compose.waitUntil(5_000L) {
                compose.mainClock.advanceTimeByFrame()
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                var pending = false
                compose.runOnUiThread {
                    actualList?.let { list ->
                        val ready = ReflectionHelpers.getField<CompletableDeferred<*>>(list, "readyLayout")
                        pending = ready.isCompleted && !ready.isCancelled &&
                            ReflectionHelpers.getField<Job?>(list, "requestJob")?.isActive == true
                    }
                }
                pending
            }
            compose.runOnUiThread {
                val list = requireNotNull(actualList)
                val pendingScroll = requireNotNull(ReflectionHelpers.getField<Job?>(list, "requestJob"))
                assertTrue(pendingScroll.isActive)
                val previousEpoch = list.layoutBindingEpoch
                val geometry = ReflectionHelpers.getField<MutableState<Any?>>(list, "geometryKey\$delegate").value
                // Keep the real reveal suspended, then retire its entrance viewport through production configuration.
                list.configure(list.transforms, ReflectionHelpers.getField<Int>(list, "viewportHeight"),
                    geometry, Any(), true,
                    ReflectionHelpers.getField<Any>(list, "owner"), { true })
                assertTrue(pendingScroll.isCancelled)
                assertTrue(previousEpoch !== list.layoutBindingEpoch)
            }
            compose.mainClock.advanceTimeBy(480L)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.waitForIdle()
        finishPendingReveal()
        compose.onNodeWithText(app.getString(R.string.library_play_preview)).assertIsDisplayed()
        assertTrue(playedPreviews.isEmpty())
        assertEquals(0L, runBlocking { app.library.overview().sourceCount })
    }

    @Test(timeout = 40_000L)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun latestExternalInputWaitsForItsRealHostAndRevealsPlayBeforeTheOldQueueStatus(): Unit {
        installSourcesPicker(app, SourcesPickerKind.FILE)
        compose.runOnIdle {
            sourcesHost = SourcesHostPage.SETTINGS
            testSourcesList = true
            pendingPlaybackStatus = ProbeUiState(queueIssue = QueuePlaybackIssue.CONFLICT)
        }
        awaitReady()
        compose.waitForIdle()
        val intermediate = audio("host-switch-intermediate")
        val latest = audio("host-switch-latest")
        compose.runOnIdle {
            // The new logical host is selected before the previous host's START effect is disposed.
            model.notePageSelected(true, library.navigation.value, SourcesHostPage.LIBRARY)
            model.selected(LocalSourceKind.DOCUMENT, intermediate.uri, 0)
            model.selected(LocalSourceKind.DOCUMENT, latest.uri, 0)
            // Late START and STOP from the old host cannot retire the latest logical input.
            model.onVisible(library.navigation.value, SourcesHostPage.SETTINGS)
            model.onHidden(library.navigation.value, SourcesHostPage.SETTINGS)
            assertEquals(0, intermediate.provider.queryReads)
            assertEquals(0, latest.provider.queryReads)
            assertTrue(model.uiState.value.awaitingPickerForeground)
            assertNull(model.uiState.value.selected)
            sourcesHost = SourcesHostPage.LIBRARY
        }
        awaitPreview(latest)
        compose.waitForIdle()
        finishPendingReveal()
        compose.onNodeWithText(app.getString(R.string.library_play_preview)).assertIsDisplayed()
        assertEquals("sources:play-selection", visibleKeys.firstOrNull { it.toString().startsWith("sources:") })
        assertEquals(0, intermediate.provider.queryReads)
        assertTrue(latest.provider.queryReads > 0)
        assertFalse(model.uiState.value.awaitingPickerForeground)
        assertTrue(playedPreviews.isEmpty())
        assertEquals(0L, runBlocking { app.library.overview().sourceCount })
        assertNull(app.scans.state.value)

        val stoppedIntermediate = audio("same-host-stopped-intermediate")
        val resumedLatest = audio("same-host-resumed-latest")
        val retainedNavigation = library.navigation.value
        val previousReads = latest.provider.queryReads
        compose.runOnUiThread {
            checkNotNull(controller).pause().stop()
            model.selected(LocalSourceKind.DOCUMENT, stoppedIntermediate.uri, 0)
            model.selected(LocalSourceKind.DOCUMENT, resumedLatest.uri, 0)
        }
        assertTrue(model.uiState.value.awaitingPickerForeground)
        assertNull(model.uiState.value.selected)
        assertEquals(0, stoppedIntermediate.provider.queryReads)
        assertEquals(0, resumedLatest.provider.queryReads)
        assertTrue(library.navigation.value === retainedNavigation)
        compose.runOnUiThread { checkNotNull(controller).start().resume().visible() }
        awaitPreview(resumedLatest)
        finishPendingReveal()
        assertTrue(library.navigation.value === retainedNavigation)
        assertEquals(0, stoppedIntermediate.provider.queryReads)
        assertEquals(previousReads, latest.provider.queryReads)
        assertTrue(resumedLatest.provider.queryReads > 0)
        assertFalse(model.uiState.value.awaitingPickerForeground)
        assertTrue(playedPreviews.isEmpty())
        assertEquals(0L, runBlocking { app.library.overview().sourceCount })
        assertNull(app.scans.state.value)

        // The real parent renderer remains available after the preview; no error is discarded.
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.playback_reload_queue)).assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.library_play_preview)).performClick()
        compose.waitUntil(5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !model.uiState.value.working && playedPreviews.size == 1
        }
        assertEquals(1, playedPreviews.size)
    }

    private fun createModels() {
        model = ViewModelProvider(store, viewModelFactory {
            initializer { SourcesViewModel(app, saved) }
        })[SourcesViewModel::class.java]
        library = ViewModelProvider(store, viewModelFactory {
            initializer { LibraryViewModel(app, SavedStateHandle()) }
        })[LibraryViewModel::class.java]
        library.show(LibraryScreen.SOURCES)
    }

    private fun mountHost(state: Bundle?) {
        val host = Robolectric.buildActivity(ComponentActivity::class.java)
        controller = host
        host.create(state)
        val exact = host.get()
        currentActivity = exact
        val sources = model
        val navigationModel = library
        exact.setContent {
            val navigation by navigationModel.navigation.collectAsStateWithLifecycle()
            val sourceState by sources.uiState.collectAsStateWithLifecycle()
            val pages = rememberSaveableStateHolder()
            val entries = rememberSourcesEntryLaunchers(sources, exact,
                synchronizeRoute = { sources.notePageSelected(true, navigationModel.navigation.value, sourcesHost) },
                isCurrent = { currentActivity === exact })
            SideEffect { launchers.set(entries) }
            val currentHost = sourcesHost
            LifecycleStartEffect(navigation, currentHost) {
                if (currentActivity === exact) {
                    sources.notePageSelected(true, navigationModel.navigation.value, sourcesHost)
                    sources.onVisible(navigation, currentHost)
                }
                onStopOrDispose { if (currentActivity === exact) sources.onHidden(navigation, currentHost) }
            }
            if (testSourcesList) ProbeTheme {
                var origin by remember { mutableStateOf<Offset?>(null) }
                Box(Modifier.size(192.dp).onGloballyPositioned {
                    val next = it.positionInWindow()
                    if (origin != next) origin = next
                }) {
                    val edge = remember(origin) { origin?.let { position ->
                        WatchRowEdgeContext(BackgroundRoundClip(position.x + 96f, position.y + 96f, 96f), { true })
                    } }
                    CompositionLocalProvider(LocalWatchRowEdgeContext provides edge) {
                        ProbePaneTransition(sourcesPane, true, contentKey = { it }, isReturning = { _, destination -> destination }) { shown, active ->
                            if (shown) pages.SaveableStateProvider("sources") {
                                val display = displayOverride ?: sourceState
                                val list = rememberWatchListState(scrollScope)
                                SideEffect { actualList = list }
                                ProbePageContent(ScreenShape.ROUND, "sources" to 0L, active, navigation, null,
                                    revealFirstItemId = display.playPreviewSelection?.entry?.queueEntryId,
                                    watchListState = list,
                                    onVisibleKeys = { visibleKeys = it }, compactRows = true,
                                    headerTitle = app.getString(R.string.library_sources),
                                    headerLeftLabel = app.getString(R.string.probe_back), onHeaderLeft = {}) {
                                    sourcesContent(display, sources, commandPending, onPlayPreview = { playedPreviews += it },
                                        onChooseFile = {}, onChooseTree = {}, onMediaStore = {}, onPermissionSettings = {},
                                        onHelp = {}, onTransfer = {}, playbackStatus = {
                                            pendingPlaybackStatus?.let { sourcePlaybackStatus(it, onCancel = {}, onRetryQueue = {}) }
                                        })
                                }
                            } else WatchText("Library home")
                        }
                    }
                }
            }
        }
        host.start()
        if (state != null) host.restoreInstanceState(state)
        host.postCreate(state).resume().visible()
    }

    private fun browseToHelp(index: Int) {
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(index)
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.help_title)).assertIsDisplayed()
    }

    private fun finishPendingReveal() {
        try {
            compose.waitUntil(5_000L) {
                compose.runOnUiThread { scrollDispatcher.scheduler.runCurrent() }
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                actualList != null && ReflectionHelpers.getField<Job?>(requireNotNull(actualList), "requestJob")?.isCompleted != false
            }
            compose.waitForIdle()
        } catch (timeout: ComposeTimeoutException) {
            var state = "visibleKeys=[], requestActive=unknown, transforms=unknown, layoutReady=unknown, listAttached=false"
            compose.runOnUiThread {
                actualList?.let { list ->
                    val active = ReflectionHelpers.getField<Job?>(list, "requestJob")?.isActive == true
                    val ready = ReflectionHelpers.getField<CompletableDeferred<*>>(list, "readyLayout").isCompleted
                    state = "visibleKeys=${list.visibleKeys}, requestActive=$active, transforms=${list.transforms}, layoutReady=$ready"
                }
            }
            throw AssertionError("Pending reveal did not finish: $state", timeout)
        }
    }

    private fun helpBounds(): Rect = compose.onNodeWithText(app.getString(R.string.help_title))
        .assertIsDisplayed().fetchSemanticsNode().boundsInRoot

    private fun assertHelpAnchor(previous: Rect) {
        val current = helpBounds()
        assertEquals("Help position changed: before=$previous, after=$current, layoutKeys=$visibleKeys",
            previous.top, current.top, 1f)
    }

    private fun recreateHost(freshSourcesOwner: Boolean) {
        compose.runOnUiThread {
            val state = Bundle()
            val old = checkNotNull(controller)
            old.pause().stop().saveInstanceState(state)
            // Freeze the same parcel boundary before outgoing saveable holders finish disposal.
            val parcel = Parcel.obtain()
            val restoredState = try {
                parcel.writeBundle(state)
                parcel.setDataPosition(0)
                requireNotNull(parcel.readBundle(app.classLoader))
            } finally {
                parcel.recycle()
            }
            currentActivity = null
            launchers.set(null)
            old.destroy()
            if (freshSourcesOwner) {
                val restored = SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) })
                store.clear()
                store = ViewModelStore()
                saved = restored
                createModels()
            }
            mountHost(restoredState)
        }
        awaitReady()
    }

    private fun launchFile(): ShadowActivity.IntentForResult {
        compose.runOnIdle { checkNotNull(launchers.get()).chooseFile() }
        return requireNotNull(Shadows.shadowOf(activity).nextStartedActivityForResult)
    }

    private fun dispatch(started: ShadowActivity.IntentForResult, file: Audio) {
        compose.runOnUiThread {
            assertTrue(activity.activityResultRegistry.dispatchResult(started.requestCode, Activity.RESULT_OK, Intent().setData(file.uri)))
        }
    }

    private fun awaitReady() {
        compose.waitUntil(5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            launchers.get() != null && !model.uiState.value.working && model.uiState.value.rules != null
        }
    }

    private fun awaitPreview(file: Audio) {
        compose.waitUntil(5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !model.uiState.value.working && model.uiState.value.selected?.observation?.source?.uri == file.uri.toString()
        }
    }

    private fun audio(name: String): Audio {
        val file = File(app.cacheDir, "$name.mp3").apply { writeBytes(ByteArray(64) { 3 }) }
        return Audio(android.net.Uri.parse("content://sources.$name/audio"), fixtureAudioProvider("sources.$name", file))
    }

    private data class Audio(val uri: android.net.Uri, val provider: FixtureAudioProvider)
}
