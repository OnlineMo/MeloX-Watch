package io.github.onlinemo.meloxwatch.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.Process
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.ProbeFileIssue
import io.github.onlinemo.meloxwatch.data.backup.BackupStartupState
import io.github.onlinemo.meloxwatch.data.local.FixtureAudioProvider
import io.github.onlinemo.meloxwatch.data.local.fixtureAudioProvider
import io.github.onlinemo.meloxwatch.model.ArtworkReadPath
import io.github.onlinemo.meloxwatch.model.PlaybackBackendKind
import io.github.onlinemo.meloxwatch.model.QueueMode
import io.github.onlinemo.meloxwatch.model.QueueRepeatMode
import io.github.onlinemo.meloxwatch.model.QueueSeekBinding
import io.github.onlinemo.meloxwatch.model.QueueSeekReceipt
import io.github.onlinemo.meloxwatch.model.ScreenShape
import io.github.onlinemo.meloxwatch.playback.LibraryQueueAction
import io.github.onlinemo.meloxwatch.playback.LibraryQueueCommand
import io.github.onlinemo.meloxwatch.playback.PlaybackCommands
import io.github.onlinemo.meloxwatch.playback.PlaybackBackendState
import io.github.onlinemo.meloxwatch.playback.QueuePlaybackIssue
import io.github.onlinemo.meloxwatch.playback.QueueSeekSessionState
import io.github.onlinemo.meloxwatch.playback.QueueNavigationSessionState
import io.github.onlinemo.meloxwatch.playback.route.MediaVolumeCommands
import io.github.onlinemo.meloxwatch.playback.route.MediaVolumeResult
import io.github.onlinemo.meloxwatch.playback.route.MediaVolumeSnapshot
import io.github.onlinemo.meloxwatch.playback.route.MusicVolumeValues
import io.github.onlinemo.meloxwatch.playback.route.PlaybackRouteSessionState
import io.github.onlinemo.meloxwatch.playback.route.PlaybackOutputSafetyCommands
import io.github.onlinemo.meloxwatch.playback.route.PlaybackOutputSafetyIssue
import io.github.onlinemo.meloxwatch.playback.route.PlaybackOutputSafetyState
import io.github.onlinemo.meloxwatch.playback.input.SeekGestureSurface
import io.github.onlinemo.meloxwatch.ui.playback.PlaybackProgressInputPhase
import io.github.onlinemo.meloxwatch.ui.playback.ServiceMediaVolumeClient
import io.github.onlinemo.meloxwatch.ui.playback.MediaVolumeClientContext
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistEntryUiState
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchPlaybackDrawing
import io.github.onlinemo.meloxwatch.ui.watch.WatchNowPlayingPage
import io.github.onlinemo.meloxwatch.ui.watch.WatchText
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.util.ReflectionHelpers

/** Actual selection reads and Actions viewport; decoder facts and session replies are controlled boundaries. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], manifest = Config.NONE, application = MeloXApplication::class,
    qualifiers = "en-rUS-w192dp-h192dp-round-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class WatchPickedAudioFlowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var app: MeloXApplication
    private val store = ViewModelStore()
    private lateinit var model: ProbeViewModel
    private lateinit var player: ReplyPlayer
    private lateinit var session: MediaSession
    private lateinit var controller: MediaController
    private lateinit var controllerPlayerListener: Player.Listener
    private var host: ActivityController<ComponentActivity>? = null
    private var visible by mutableStateOf(true)
    private var pending: PendingReply? = null
    private var commandCount = 0
    private var activeSeekBinding: QueueSeekBinding? = null
    private val releases = mutableListOf<CountDownLatch>()

    @Before fun createActualOwners() {
        app = RuntimeEnvironment.getApplication() as MeloXApplication
        Shadows.shadowOf(app).grantPermissions(app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        await { app.backups.startup.value !is BackupStartupState.Loading }
        assertTrue(app.backups.startup.value is BackupStartupState.Ready)
        var connection: ListenableFuture<MediaController>? = null
        compose.runOnUiThread {
            model = ViewModelProvider(store, viewModelFactory {
                initializer { ProbeViewModel(app, SavedStateHandle()) }
            })[ProbeViewModel::class.java]
            player = ReplyPlayer()
            session = MediaSession.Builder(app, player).setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
                    MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(SessionCommands.Builder().add(PlaybackCommands.replaceLocal)
                            .add(PlaybackCommands.replaceLibraryView).add(PlaybackCommands.beginSeek).add(PlaybackCommands.seekQueue)
                            .add(PlaybackOutputSafetyCommands.confirmAndPlay).add(PlaybackCommands.retryRestore).build())
                        .setAvailablePlayerCommands(player.availableCommands).build()

                override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
                    if (customCommand == PlaybackCommands.beginSeek) {
                        PlaybackCommands.readBeginSeek(args)
                        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS,
                            PlaybackCommands.seekBindingArguments(checkNotNull(activeSeekBinding))))
                    }
                    check(customCommand in setOf(PlaybackCommands.replaceLocal, PlaybackCommands.replaceLibraryView,
                        PlaybackCommands.seekQueue, PlaybackOutputSafetyCommands.confirmAndPlay, PlaybackCommands.retryRestore) && pending == null)
                    commandCount++
                    return SettableFuture.create<SessionResult>().also { pending = PendingReply(customCommand, Bundle(args), it) }
                }
            }).build()
            connection = MediaController.Builder(app, session.token).buildAsync()
        }
        await { checkNotNull(connection).isDone }
        compose.runOnUiThread {
            controller = checkNotNull(connection).get()
            // Connect the actual VM to this explicit in-process session, avoiding a second Service owner.
            ReflectionHelpers.setField(model, "controller", controller)
            ReflectionHelpers.setField(model, "isForeground", true)
            controllerPlayerListener = ReflectionHelpers.callInstanceMethod(model, "createPlayerListener",
                ReflectionHelpers.ClassParameter.from(MediaController::class.java, controller))
            controller.addListener(controllerPlayerListener)
            model.setWindowPresented(true)
            model.setWindowFocused(true)
            captureCurrent()
            model.showPage(ProbePage.PLAYBACK_ACTIONS)
            host = Robolectric.buildActivity(ComponentActivity::class.java).also { it.setup() }
            checkNotNull(host).get().setContent {
                val state by model.uiState.collectAsStateWithLifecycle()
                val pages = rememberSaveableStateHolder()
                ProbeTheme {
                    pages.SaveableStateProvider(state.page.name) {
                        if (state.page == ProbePage.PLAYBACK_ACTIONS) {
                            PlaybackActionsPage(ScreenShape.ROUND, state, model, visible, { visible }, null,
                                onBack = model::returnFromPage) {
                                Column { repeat(24) { WatchText("Ordinary action $it") } }
                            }
                        } else if (state.page == ProbePage.PLAYBACK) {
                            val density = LocalDensity.current
                            // Retained hero scrolling belongs to the large-font fallback; the regular reference has one page.
                            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.3f)) {
                                WatchNowPlayingPage(ScreenShape.ROUND,
                                    state.playback.title ?: app.getString(R.string.watch_choose_music), null,
                                    app.getString(R.string.watch_open_menu), model::openMenu,
                                    volumeLabel = app.getString(R.string.input_media_volume_title),
                                    onVolume = { model.showPage(ProbePage.VOLUME) },
                                    artwork = { size -> Box(Modifier.size(size)) },
                                    transport = { size, horizontal, reference -> WatchTransport(state, model, size, horizontal, reference) },
                                    visible = visible, scrollRequest = state.nowPlayingScrollRequest,
                                    isScrollRequestCurrent = model::isNowPlayingScrollRequestCurrent) {
                                    repeat(24) { WatchText("Ordinary hero action $it") }
                                }
                            }
                        } else WatchText(state.page.name)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @After fun closeActualOwners(): Unit = runBlocking {
        releases.forEach(CountDownLatch::countDown)
        compose.runOnUiThread {
            host?.close()
            host = null
            store.clear()
            controller.release()
            session.release()
            player.release()
        }
        await { !physicalReadOccupied() }
        val closingScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val closing = closingScope.async { app.backups.closeForOwner(); app.fileOperations.closeForOwner() }
            await { closing.isCompleted }
            closing.await()
        } finally {
            closingScope.cancel()
            ShadowMediaMetadataRetriever.reset()
        }
    }

    @Test(timeout = 40_000L)
    fun aFirstUnboundPlayerKeepsTheLaunchMarkAndThenReplaysOnlyItsAdmittedFrame() {
        val retained = NowPlayingDrawingValues(PlaylistEntryUiState())
        val chooseMusic = app.getString(R.string.watch_choose_music)
        val menu = app.getString(R.string.watch_open_menu)
        val unavailablePicker = app.getString(R.string.probe_no_document_picker)
        val theme = app.themes.state.value
        val oldCommands = commandCount
        compose.runOnUiThread {
            visible = false
            model.showPage(ProbePage.PLAYBACK)
            checkNotNull(host).get().setContent {
                val state by model.uiState.collectAsStateWithLifecycle()
                ProbeTheme {
                    CompositionLocalProvider(LocalWatchPlaybackDrawing provides true) {
                        NowPlayingContent(ScreenShape.ROUND, state, model, PlaylistEntryUiState(),
                            ArtworkReadPath.SYSTEM_THUMBNAIL, 0L, visible, retained, null,
                            visibleNow = { visible }, onMenu = model::openMenu, theme = theme)
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(chooseMusic).assertIsNotDisplayed()
        compose.onNodeWithContentDescription(menu).assertIsNotDisplayed()
        compose.runOnIdle { visible = true }
        compose.waitForIdle()
        compose.onNodeWithText(chooseMusic).assertIsDisplayed()
        compose.onNodeWithContentDescription(menu).assertIsDisplayed()
        compose.runOnIdle {
            visible = false
            model.noPicker(isTree = false)
        }
        compose.waitForIdle()
        compose.onNodeWithText(chooseMusic).assertIsDisplayed()
        compose.onNodeWithText(unavailablePicker).assertIsNotDisplayed()
        compose.runOnIdle { visible = true }
        compose.waitForIdle()
        compose.onNodeWithText(unavailablePicker).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(chooseMusic).assertIsNotDisplayed()
        compose.runOnIdle {
            assertEquals(oldCommands, commandCount)
            assertEquals(0, player.playRequests)
        }
        val route = PlaybackRouteSessionState(UUID.randomUUID().toString(), true)
        var volumeContext = MediaVolumeClientContext(model.playbackConnectionGeneration,
            "visible-volume", 3L, route, true)
        val reads = mutableListOf<SettableFuture<SessionResult>>()
        var contextReads = 0
        val volume = ServiceMediaVolumeClient(model.viewModelScope, {
            contextReads++
            val focused = ReflectionHelpers.getField<Boolean>(model, "playbackInputFocused") && !model.pageMotionBlocked
            volumeContext.copy(ownerId = volumeContext.ownerId.takeIf { focused }, eligible = volumeContext.eligible && focused)
        }, { _, command, arguments ->
            check(command == MediaVolumeCommands.read)
            MediaVolumeCommands.readRead(arguments)
            SettableFuture.create<SessionResult>().also(reads::add)
        }, { throw AssertionError("The controlled read must settle before its original deadline") })
        fun readReply(index: Int) = SessionResult(SessionResult.RESULT_SUCCESS, MediaVolumeCommands.resultArguments(
            MediaVolumeResult(MediaVolumeSnapshot(MusicVolumeValues(index, 0, 10, false, false, false), route))))
        compose.runOnIdle {
            assertFalse(model.mediaVolume.busy)
            model.mediaVolume.close()
            ReflectionHelpers.setField(model, "mediaVolume", volume)
            model.pickerCancelled()
            player.current("volume-drawing-entry", "Volume drawing track", false)
            session.setSessionExtras(PlaybackBackendState(actualBackend = PlaybackBackendKind.MEDIA3,
                generation = 3L).toSessionExtras().apply {
                putAll(QueueNavigationSessionState("volume-drawing-session", 3L).toSessionExtras())
                putAll(route.toSessionExtras())
            })
        }
        await { PlaybackBackendState.fromSessionExtras(controller.sessionExtras)?.generation == 3L }
        compose.runOnIdle {
            captureCurrent()
            model.setPlaybackInputFocused(ProbePage.PLAYBACK, true, true)
            model.setPlaybackListPriority(ProbePage.PLAYBACK, false)
        }
        await { reads.isNotEmpty() }
        compose.runOnIdle { assertTrue(reads.last().set(readReply(4))) }
        await { volume.state.value.current == 4 && !volume.busy }
        compose.runOnIdle { model.togglePlaybackVolumeMode() }
        await { reads.last().isDone.not() }
        compose.runOnIdle { assertTrue(reads.last().set(readReply(4))) }
        await { volume.state.value.current == 4 && !volume.busy }
        val forty = app.getString(R.string.watch_volume_percent, 40)
        compose.onNodeWithText(forty).assertIsDisplayed()
        val presentation = model.bindUiPresentation({}, {})
        val motion = Any()
        compose.runOnIdle {
            assertTrue(model.beginPageMotion(motion, presentation))
            visible = false
        }
        compose.waitForIdle()
        compose.onNodeWithText(forty).assertIsDisplayed()
        compose.runOnIdle {
            volumeContext = volumeContext.copy(ownerId = "returned-volume")
            model.setPlaybackInputFocused(ProbePage.PLAYBACK, false, false)
            val beforeReturnReads = reads.size
            assertTrue(model.endPageMotion(motion))
            assertFalse(model.playbackVolumeMode.value)
            assertTrue(model.playbackVolumeReturnPending.value)
            assertEquals(beforeReturnReads, reads.size)
            assertNull(volume.state.value.snapshot)
            visible = true
        }
        // This direct content fixture has no outer page focus host; deliver its fresh return callback.
        compose.runOnIdle { model.setPlaybackInputFocused(ProbePage.PLAYBACK, true, true) }
        await { model.playbackVolumeMode.value && !model.playbackVolumeReturnPending.value && volume.state.value.readPending }
        compose.waitForIdle()
        compose.onNodeWithText(forty).assertIsDisplayed()
        compose.runOnIdle {
            assertNull(volume.state.value.snapshot)
            assertFalse(volume.state.value.absoluteAdjustable)
            assertNull(retained.volume.ownerId)
            assertNull(retained.volume.gestureId)
            assertEquals(4, retained.volumeRead?.values?.current)
            assertTrue(reads.last().set(readReply(8)))
        }
        await { volume.state.value.current == 8 && !volume.busy }
        compose.waitForIdle()
        compose.onNodeWithText(forty).assertIsNotDisplayed()
        val eighty = app.getString(R.string.watch_volume_percent, 80)
        compose.onNodeWithText(eighty).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(8, retained.volumeRead?.values?.current)
            assertTrue(model.playbackVolumeMode.value)
            model.togglePlaybackVolumeMode()
        }
        await { volume.state.value.readPending }
        compose.onNodeWithText(eighty).assertIsNotDisplayed()
        compose.runOnIdle {
            assertFalse(model.playbackVolumeMode.value)
            assertTrue(reads.last().set(readReply(8)))
        }
        await { volume.state.value.current == 8 && !volume.busy }
        compose.runOnIdle { model.togglePlaybackVolumeMode() }
        await { volume.state.value.readPending }
        compose.onNodeWithText(eighty).assertIsDisplayed()
        compose.runOnIdle { assertTrue(reads.last().set(SessionResult(SessionError.ERROR_INVALID_STATE))) }
        await { !volume.busy }
        compose.waitForIdle()
        compose.onNodeWithText(eighty).assertIsNotDisplayed()
        compose.runOnIdle {
            assertNull(retained.volumeRead)
            assertFalse(model.playbackVolumeMode.value)
            val beforeReads = reads.size
            volume.onHidden()
            val beforeContext = contextReads
            assertNull(volume.drawingContext())
            assertEquals(beforeContext, contextReads)
            volume.refresh()
            volume.sample()
            assertEquals(beforeReads, reads.size)
            presentation.close()
        }
    }

    @Test(timeout = 40_000L)
    fun aSuccessfulSelectionIsVisibleBeforeRetainedActionsAndDoesNotChangeTheCurrentSession() {
        for (existing in listOf(false, true)) {
            compose.runOnIdle {
                player.current(if (existing) "old-entry" else null, "Old current track", existing)
                captureCurrent()
            }
            await { model.uiState.value.playback.mediaId == if (existing) "old-entry" else null }
            val oldPlayback = model.uiState.value.playback
            val oldCommands = commandCount
            val oldGrants = app.contentResolver.persistedUriPermissions.toList()
            browseOrdinaryActions()
            val file = audio(if (existing) "picked-existing" else "picked-empty")
            choose(file)
            awaitSelection(file)
            compose.onNodeWithText(file.name).assertIsDisplayed()
            compose.onNodeWithText(PLAY_SELECTED).assertIsEnabled().performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Keep file read access").assertIsEnabled().performScrollTo().assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(ProbePage.PLAYBACK_ACTIONS, model.uiState.value.page)
                assertEquals(oldPlayback, model.uiState.value.playback)
                assertEquals(oldCommands, commandCount)
                assertEquals(0, player.playRequests)
                assertEquals(oldGrants, app.contentResolver.persistedUriPermissions.toList())
            }
            browseOrdinaryActions()
            compose.runOnIdle { model.persistSelectedAccess() }
            await { !model.uiState.value.isReading }
            compose.onNodeWithText(file.name).assertIsNotDisplayed()
            compose.runOnIdle { visible = false; model.setWindowFocused(false) }
            compose.waitForIdle()
            compose.runOnIdle { visible = true; model.setWindowFocused(true); model.pickerCancelled() }
            compose.waitForIdle()
            compose.onNodeWithText(file.name).assertIsNotDisplayed()
            assertEquals(ProbePage.PLAYBACK_ACTIONS, model.uiState.value.page)
            compose.runOnIdle { model.showPage(ProbePage.HOME) }
            compose.waitForIdle()
            compose.runOnIdle { model.showPage(ProbePage.PLAYBACK_ACTIONS) }
            compose.waitForIdle()
            compose.onNodeWithText(file.name).assertIsNotDisplayed()
        }
    }

    @Test(timeout = 40_000L)
    fun aTemporaryPlaybackRequestWithoutAControllerReportsItsRejectionAndKeepsTheCurrentState() {
        val file = audio("picked-disconnected-preview")
        choose(file)
        awaitSelection(file)
        val entry = checkNotNull(model.uiState.value.selectedQueueEntry)
        val oldCommands = commandCount
        compose.runOnIdle { model.onBackground() }
        compose.waitForIdle()
        val retiredState = model.uiState.value
        compose.runOnIdle {
            assertNull(ReflectionHelpers.getField<MediaController?>(model, "controller"))
            model.playTemporaryEntry(entry)
            assertEquals(QueuePlaybackIssue.SOURCE_UNAVAILABLE, model.uiState.value.queueIssue)
            assertEquals(retiredState.page, model.uiState.value.page)
            assertEquals(retiredState.playback, model.uiState.value.playback)
            assertEquals(entry, model.uiState.value.selectedQueueEntry)
            assertEquals(oldCommands, commandCount)
            assertNull(pending)
            assertFalse(model.uiState.value.playbackCommandPending)
            assertNull(model.uiState.value.nowPlayingScrollRequest)
        }
    }

    @Test(timeout = 40_000L)
    fun aBusyTemporaryPlaybackRequestReportsItsRejectionWithoutRetiringThePendingCommand() {
        val first = audio("picked-pending-preview")
        choose(first)
        awaitSelection(first)
        val firstEntry = checkNotNull(model.uiState.value.selectedQueueEntry)
        val second = audio("picked-rejected-preview")
        choose(second)
        awaitSelection(second)
        val secondEntry = checkNotNull(model.uiState.value.selectedQueueEntry)
        val oldPlayback = model.uiState.value.playback
        val oldCommands = commandCount
        compose.runOnIdle { model.playTemporaryEntry(firstEntry) }
        await { pending != null }
        val firstReply = checkNotNull(pending)
        compose.runOnIdle {
            model.playTemporaryEntry(secondEntry)
            assertEquals(QueuePlaybackIssue.BUSY, model.uiState.value.queueIssue)
            assertSame(firstReply, pending)
            assertFalse(firstReply.result.isDone)
            assertFalse(firstReply.result.isCancelled)
            assertEquals(oldCommands + 1, commandCount)
            assertTrue(model.uiState.value.playbackCommandPending)
            assertEquals(ProbePage.PLAYBACK_ACTIONS, model.uiState.value.page)
            assertEquals(oldPlayback, model.uiState.value.playback)
            assertNull(model.uiState.value.nowPlayingScrollRequest)
            reply(accepted = true)
        }
        await { !model.uiState.value.playbackCommandPending && model.uiState.value.page == ProbePage.PLAYBACK &&
            model.uiState.value.playback.mediaId == firstEntry.queueEntryId }
        compose.runOnIdle {
            assertEquals(firstEntry.queueEntryId, controller.currentMediaItem?.mediaId)
            assertTrue(controller.playWhenReady)
            assertTrue(firstReply.result.isDone)
            assertFalse(firstReply.result.isCancelled)
            assertEquals(oldCommands + 1, commandCount)
            assertNull(pending)
        }
        for (origin in listOf(12_000L, 40_000L)) for (eventFirst in listOf(false, true)) {
            val owner = UUID.randomUUID().toString()
            val binding = QueueSeekBinding(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                3L, "seek-queue", 2L, firstEntry.queueEntryId, "seek-location", 1L, 60_000L)
            compose.runOnIdle {
                activeSeekBinding = binding
                player.current(firstEntry.queueEntryId, "Current seek track", false)
                player.position(origin)
                session.setSessionExtras(PlaybackBackendState(
                    actualBackend = PlaybackBackendKind.MEDIA3, generation = 3L).toSessionExtras().apply {
                    putAll(QueueSeekSessionState(owner, binding.previewId).toSessionExtras())
                })
            }
            await { QueueSeekSessionState.fromSessionExtras(controller.sessionExtras)?.ownerId == owner }
            compose.runOnIdle {
                captureCurrent()
                model.setPlaybackInputFocused(ProbePage.PLAYBACK, true, true)
                assertTrue(model.playbackInput.setProgress(SeekGestureSurface.MAIN_PROGRESS, 0.5))
            }
            await { pending?.command == PlaybackCommands.seekQueue }
            val seekReply = checkNotNull(pending)
            val request = PlaybackCommands.readSeek(seekReply.args)
            val actual = 29_760L
            compose.runOnIdle {
                assertEquals(30_000L, model.playbackInput.mainState.value.previewPositionMs)
                if (eventFirst) player.position(actual, Player.DISCONTINUITY_REASON_SEEK)
            }
            if (eventFirst) await { model.uiState.value.playback.positionMs == actual }
            compose.runOnIdle {
                pending = null
                seekReply.result.set(SessionResult(SessionResult.RESULT_SUCCESS, PlaybackCommands.seekReceiptArguments(
                    QueueSeekReceipt(request, actual))))
            }
            if (!eventFirst) {
                compose.waitForIdle()
                compose.runOnIdle {
                    assertEquals(PlaybackProgressInputPhase.COMMITTING,
                        model.playbackInput.mainState.value.phase)
                    assertEquals(30_000L, model.playbackInput.mainState.value.previewPositionMs)
                    assertEquals(origin, model.uiState.value.playback.positionMs)
                    player.position(origin + 1_000L)
                }
                await { model.uiState.value.playback.positionMs == origin + 1_000L }
                compose.runOnIdle {
                    assertEquals(30_000L, model.playbackInput.mainState.value.previewPositionMs)
                    player.position(actual, Player.DISCONTINUITY_REASON_SEEK)
                }
            }
            await { model.playbackInput.mainState.value.phase == PlaybackProgressInputPhase.IDLE }
            compose.runOnIdle {
                assertEquals(actual, model.uiState.value.playback.positionMs)
                assertNull(model.playbackInput.mainState.value.previewPositionMs)
                assertEquals(request, PlaybackCommands.readSeekReceipt(seekReply.result.get().extras).request)
                assertNull(pending)
            }
        }
    }

    @Test(timeout = 40_000L)
    fun aSourcePreviewOpensPlaybackWhileItsRealReplyIsHeldAndALateReplyCannotPullBackTheLaterRoute() {
        for (leaveBeforeReply in listOf(false, true)) {
            val file = audio(if (leaveBeforeReply) "source-preview-late-reply" else "source-preview-held-reply")
            compose.runOnIdle { model.showPage(ProbePage.PLAYBACK_ACTIONS) }
            choose(file)
            awaitSelection(file)
            val entry = checkNotNull(model.uiState.value.selectedQueueEntry)
            val previousMedia = controller.currentMediaItem?.mediaId
            val previousCommands = commandCount
            val previousGrants = app.contentResolver.persistedUriPermissions.toList()
            compose.runOnIdle {
                model.showPage(ProbePage.LIBRARY)
                model.playSourcePreview(entry)
                assertEquals(ProbePage.PLAYBACK, model.uiState.value.page)
            }
            await { pending != null }
            val request = checkNotNull(pending)
            compose.runOnIdle {
                assertTrue(model.uiState.value.playbackCommandPending)
                assertEquals(previousCommands + 1, commandCount)
                assertEquals(previousMedia, controller.currentMediaItem?.mediaId)
                assertFalse(request.result.isDone)
                assertFalse(request.result.isCancelled)
                assertEquals(previousGrants, app.contentResolver.persistedUriPermissions.toList())
                if (leaveBeforeReply) model.returnFromPage()
                val laterPage = model.uiState.value.page
                if (leaveBeforeReply) assertEquals(ProbePage.HOME, laterPage)
                reply(accepted = true)
            }
            await { !model.uiState.value.playbackCommandPending && model.uiState.value.playback.mediaId == entry.queueEntryId }
            compose.runOnIdle {
                assertEquals(if (leaveBeforeReply) ProbePage.HOME else ProbePage.PLAYBACK, model.uiState.value.page)
                assertTrue(request.result.isDone)
                assertFalse(request.result.isCancelled)
                assertEquals(entry.queueEntryId, controller.currentMediaItem?.mediaId)
                assertEquals(previousCommands + 1, commandCount)
                assertEquals(previousGrants, app.contentResolver.persistedUriPermissions.toList())
                assertNull(pending)
                assertNull(model.uiState.value.nowPlayingScrollRequest)
            }
        }
    }

    @Test(timeout = 40_000L)
    fun onlyAnAcceptedExplicitSelectionCommandReturnsToTheHeroAndALaterRouteKeepsItsAuthority() {
        for (existing in listOf(false, true)) {
            compose.runOnIdle {
                player.current(if (existing) "prior-acceptance" else null, "Prior current track", existing)
                captureCurrent()
                model.showPage(ProbePage.PLAYBACK_ACTIONS)
            }
            await { model.uiState.value.playback.mediaId == if (existing) "prior-acceptance" else null }
            compose.runOnIdle { model.showPage(ProbePage.PLAYBACK) }
            compose.waitForIdle()
            browseHeroDetails()
            compose.runOnIdle { model.showPage(ProbePage.PLAYBACK_ACTIONS) }
            compose.waitForIdle()
            compose.runOnIdle { model.showPage(ProbePage.PLAYBACK) }
            compose.waitForIdle()
            assertHeroKeepsDetails()
            compose.runOnIdle { model.showPage(ProbePage.PLAYBACK_ACTIONS) }
            val file = audio(if (existing) "picked-acceptance-existing" else "picked-acceptance-empty")
            choose(file)
            awaitSelection(file)
            val oldPlayback = model.uiState.value.playback
            clickPlaySelection()
            await { pending != null }
            assertEquals(ProbePage.PLAYBACK_ACTIONS, model.uiState.value.page)
            assertEquals(oldPlayback, model.uiState.value.playback)
            compose.runOnIdle { reply(accepted = false) }
            await { !model.uiState.value.playbackCommandPending }
            assertEquals(ProbePage.PLAYBACK_ACTIONS, model.uiState.value.page)
            assertNull(model.uiState.value.nowPlayingScrollRequest)
            assertNotNull(model.uiState.value.queueIssue)
            compose.runOnIdle { model.showPage(ProbePage.PLAYBACK) }
            compose.waitForIdle()
            assertHeroKeepsDetails()
            compose.runOnIdle { model.showPage(ProbePage.PLAYBACK_ACTIONS) }
            clickPlaySelection()
            await { pending != null }
            val expected = checkNotNull(model.uiState.value.selectedQueueEntry).queueEntryId
            compose.runOnIdle { reply(accepted = true) }
            await { model.uiState.value.page == ProbePage.PLAYBACK && model.uiState.value.playback.mediaId == expected }
            assertTrue(model.uiState.value.playback.hasMedia)
            assertNotNull(model.uiState.value.nowPlayingScrollRequest)
            compose.waitForIdle()
            heroTransport().assertIsDisplayed().assertIsEnabled()
            compose.runOnIdle { assertEquals(expected, controller.currentMediaItem?.mediaId) }
            browseHeroDetails()
            compose.runOnIdle { visible = false; model.setWindowFocused(false) }
            compose.waitForIdle()
            compose.runOnIdle { visible = true; model.setWindowFocused(true) }
            compose.waitForIdle()
            assertHeroKeepsDetails()
            compose.runOnIdle { model.showPage(ProbePage.PLAYBACK_ACTIONS); model.persistSelectedAccess() }
            await { !model.uiState.value.isReading }
            compose.runOnIdle { model.pickerCancelled(); model.showPage(ProbePage.PLAYBACK) }
            compose.waitForIdle()
            assertHeroKeepsDetails()
        }

        val later = audio("picked-later-route")
        compose.runOnIdle { model.showPage(ProbePage.PLAYBACK_ACTIONS) }
        choose(later)
        awaitSelection(later)
        clickPlaySelection()
        await { pending != null }
        compose.runOnIdle { model.showPage(ProbePage.HOME); reply(accepted = true) }
        await { !model.uiState.value.playbackCommandPending }
        assertEquals(ProbePage.HOME, model.uiState.value.page)
        assertNull(model.uiState.value.nowPlayingScrollRequest)
        compose.runOnIdle { model.showPage(ProbePage.PLAYBACK) }
        compose.waitForIdle()
        assertHeroKeepsDetails()

        val reentered = audio("picked-reentered-actions")
        compose.runOnIdle { model.showPage(ProbePage.PLAYBACK_ACTIONS) }
        choose(reentered)
        awaitSelection(reentered)
        clickPlaySelection()
        await { pending != null }
        browseOrdinaryActions()
        compose.runOnIdle { model.showPage(ProbePage.HOME) }
        compose.waitForIdle()
        compose.runOnIdle { model.showPage(ProbePage.PLAYBACK_ACTIONS) }
        compose.waitForIdle()
        compose.onNodeWithText("Ordinary action 0").assertIsDisplayed()
        compose.runOnIdle { reply(accepted = true) }
        await { !model.uiState.value.playbackCommandPending &&
            model.uiState.value.playback.mediaId == model.uiState.value.selectedQueueEntry?.queueEntryId }
        assertEquals(ProbePage.PLAYBACK_ACTIONS, model.uiState.value.page)
        assertNull(model.uiState.value.nowPlayingScrollRequest)
        compose.onNodeWithText("Ordinary action 0").assertIsDisplayed()
        compose.onNodeWithText(reentered.name).assertIsNotDisplayed()
        compose.runOnIdle {
            assertEquals(model.uiState.value.selectedQueueEntry?.queueEntryId, controller.currentMediaItem?.mediaId)
            assertTrue(controller.playWhenReady)
        }

        for (retirement in listOf("focus-loss", "focus-roundtrip", "runtime-roundtrip")) {
            val retiredWindow = audio("picked-$retirement")
            choose(retiredWindow)
            awaitSelection(retiredWindow)
            clickPlaySelection()
            await { pending != null }
            browseOrdinaryActions()
            compose.runOnIdle {
                if (retirement == "runtime-roundtrip") {
                    model.setWindowPresented(false)
                    model.setWindowPresented(true)
                } else {
                    model.setWindowFocused(false)
                    if (retirement == "focus-roundtrip") model.setWindowFocused(true)
                }
                reply(accepted = true)
            }
            await { !model.uiState.value.playbackCommandPending &&
                model.uiState.value.playback.mediaId == model.uiState.value.selectedQueueEntry?.queueEntryId }
            compose.runOnIdle { model.setWindowFocused(true) }
            compose.waitForIdle()
            assertEquals(ProbePage.PLAYBACK_ACTIONS, model.uiState.value.page)
            assertNull(model.uiState.value.nowPlayingScrollRequest)
            compose.onNodeWithText("Ordinary action 0").assertIsDisplayed()
            compose.onNodeWithText(retiredWindow.name).assertIsNotDisplayed()
            compose.runOnIdle {
                assertEquals(model.uiState.value.selectedQueueEntry?.queueEntryId, controller.currentMediaItem?.mediaId)
                assertTrue(controller.playWhenReady)
            }
        }

        for (retirement in listOf("focus", "runtime", "background")) {
            compose.runOnIdle { model.showPage(ProbePage.PLAYBACK) }
            compose.waitForIdle()
            browseHeroDetails()
            compose.runOnIdle { model.showPage(ProbePage.PLAYBACK_ACTIONS) }
            val notYetPresented = audio("picked-unconsumed-$retirement")
            choose(notYetPresented)
            awaitSelection(notYetPresented)
            clickPlaySelection()
            await { pending != null }
            // Delay only the page renderer; the original window remains valid until the retirement below.
            compose.runOnIdle { visible = false }
            compose.waitForIdle()
            compose.runOnIdle { reply(accepted = true) }
            await { model.uiState.value.page == ProbePage.PLAYBACK && !model.uiState.value.playbackCommandPending &&
                model.uiState.value.playback.mediaId == model.uiState.value.selectedQueueEntry?.queueEntryId }
            val unconsumed = checkNotNull(model.uiState.value.nowPlayingScrollRequest)
            compose.runOnIdle {
                assertTrue(model.isNowPlayingScrollRequestCurrent(unconsumed))
                when (retirement) {
                    "focus" -> model.setWindowFocused(false)
                    "runtime" -> model.setWindowPresented(false)
                    else -> model.onBackground()
                }
                assertNull(model.uiState.value.nowPlayingScrollRequest)
                assertFalse(model.isNowPlayingScrollRequestCurrent(unconsumed))
                if (retirement == "background") {
                    assertFalse(ReflectionHelpers.getField<Boolean>(model, "windowPresented"))
                    ReflectionHelpers.setField(model, "controller", controller)
                    ReflectionHelpers.setField(model, "isForeground", true)
                    controller.removeListener(controllerPlayerListener)
                    controllerPlayerListener = ReflectionHelpers.callInstanceMethod(model, "createPlayerListener",
                        ReflectionHelpers.ClassParameter.from(MediaController::class.java, controller))
                    controller.addListener(controllerPlayerListener)
                    model.setWindowPresented(true)
                    captureCurrent()
                } else if (retirement == "runtime") model.setWindowPresented(true)
                else model.setWindowFocused(true)
                visible = true
            }
            compose.waitForIdle()
            assertEquals(ProbePage.PLAYBACK, model.uiState.value.page)
            assertNull(model.uiState.value.nowPlayingScrollRequest)
            assertHeroKeepsDetails()
            compose.runOnIdle {
                assertFalse(model.isNowPlayingScrollRequestCurrent(unconsumed))
                assertEquals(model.uiState.value.selectedQueueEntry?.queueEntryId, controller.currentMediaItem?.mediaId)
                assertTrue(controller.playWhenReady)
            }
        }

        for (origin in listOf(ProbePage.LIBRARY, ProbePage.SEARCH)) {
            val beforeCommands = commandCount
            val command = LibraryQueueCommand(
                viewId = "library-ack-view-${origin.name}", operationId = "library-ack-old-${origin.name}",
                expectedGenerationId = null, expectedQueueRevision = 0L, selected = null,
                viewRevision = 1L, viewCount = 205L, selectedOriginalOrder = null,
                expectedCurrentEntryId = null, mode = QueueMode(), action = LibraryQueueAction.REPLACE_COMPLETE_LIST,
            )
            compose.runOnIdle {
                model.showPage(origin)
                model.playLibraryView(command) { true }
            }
            await { pending != null }
            val originalReply = checkNotNull(pending)
            val originalSlot = ReflectionHelpers.getField<Job?>(model, "playbackCommandJob")
            val inputEpoch = model.uiState.value.inputFocusEpoch
            assertNotNull(originalSlot)
            var receiptPage = origin
            compose.runOnIdle {
                model.returnFromPage()
                assertFalse(model.uiState.value.page == origin)
                if (origin == ProbePage.SEARCH) model.showPage(origin)
                receiptPage = model.uiState.value.page
                assertFalse(inputEpoch == model.uiState.value.inputFocusEpoch)
                assertTrue(model.playbackCommandBusy)
                assertTrue(model.uiState.value.playbackCommandPending)
                assertSame(originalSlot, ReflectionHelpers.getField<Job?>(model, "playbackCommandJob"))
                assertSame(originalReply, pending)
                assertFalse(originalReply.result.isDone)
                assertFalse(originalReply.result.isCancelled)
                model.retryQueueRestore()
                assertEquals(QueuePlaybackIssue.BUSY, model.uiState.value.queueIssue)
                assertEquals(beforeCommands + 1, commandCount)
                reply(accepted = true)
            }
            await { !model.playbackCommandBusy && !model.uiState.value.playbackCommandPending }
            assertEquals(receiptPage, model.uiState.value.page)
            assertNull(model.uiState.value.nowPlayingScrollRequest)
            assertTrue(originalReply.result.isDone)
            assertFalse(originalReply.result.isCancelled)
            assertNull(ReflectionHelpers.getField<Job?>(model, "playbackCommandJob"))

            compose.runOnIdle {
                model.showPage(origin)
                model.playLibraryView(command.copy(operationId = "library-ack-new-${origin.name}")) { true }
            }
            await { pending != null }
            compose.runOnIdle {
                assertEquals(beforeCommands + 2, commandCount)
                player.current("library-ack-playing-${origin.name}", "Accepted library track", true)
                captureCurrent()
                reply(accepted = true)
            }
            await { model.uiState.value.page == ProbePage.PLAYBACK && !model.playbackCommandBusy &&
                !model.uiState.value.playbackCommandPending }
            assertEquals("library-ack-playing-${origin.name}", model.uiState.value.playback.mediaId)
        }

        val oldOutputTicket = UUID.randomUUID().toString()
        val newOutputTicket = UUID.randomUUID().toString()
        val beforeOutputCommands = commandCount
        compose.runOnIdle {
            player.current("output-confirmation-entry", "Output confirmation track", false)
            session.setSessionExtras(PlaybackOutputSafetyState(PlaybackOutputSafetyIssue.CONFIRM_OUTPUT,
                oldOutputTicket).toSessionExtras())
            model.showPage(ProbePage.PLAYBACK_ACTIONS)
        }
        await { PlaybackOutputSafetyState.fromSessionExtras(controller.sessionExtras)?.confirmationId == oldOutputTicket }
        compose.runOnIdle {
            captureCurrent()
            assertEquals(oldOutputTicket, model.uiState.value.outputSafety?.confirmationId)
            model.confirmOutputAndPlay(oldOutputTicket)
        }
        await { pending != null }
        val outputReply = checkNotNull(pending)
        compose.runOnIdle {
            assertEquals(PlaybackOutputSafetyCommands.confirmAndPlay, outputReply.command)
            assertEquals(oldOutputTicket, PlaybackOutputSafetyCommands.read(outputReply.args))
            session.setSessionExtras(PlaybackOutputSafetyState(PlaybackOutputSafetyIssue.CONFIRM_OUTPUT,
                newOutputTicket).toSessionExtras())
        }
        await { PlaybackOutputSafetyState.fromSessionExtras(controller.sessionExtras)?.confirmationId == newOutputTicket }
        compose.runOnIdle {
            // The real command completion must read back extras; no manual VM capture of this ticket.
            pending = null
            outputReply.result.set(SessionResult(SessionError.ERROR_INVALID_STATE, Bundle().apply {
                putString(PlaybackCommands.FAILURE, "CONFLICT")
            }))
        }
        await { !model.playbackCommandBusy && !model.uiState.value.playbackCommandPending }
        compose.runOnIdle {
            assertNull(model.uiState.value.queueIssue)
            assertEquals(newOutputTicket, model.uiState.value.outputSafety?.confirmationId)
            assertEquals(PlaybackOutputSafetyIssue.CONFIRM_OUTPUT, model.uiState.value.outputSafety?.issue)
            assertFalse(model.uiState.value.playback.isPlaying)
            assertFalse(controller.playWhenReady)
            assertEquals(beforeOutputCommands + 1, commandCount)
            model.confirmOutputAndPlay(oldOutputTicket)
            assertEquals(beforeOutputCommands + 1, commandCount)
            assertNull(pending)
            model.retryQueueRestore()
        }
        await { pending != null }
        compose.runOnIdle {
            val queueReply = checkNotNull(pending)
            assertEquals(PlaybackCommands.retryRestore, queueReply.command)
            pending = null
            queueReply.result.set(SessionResult(SessionError.ERROR_INVALID_STATE, Bundle().apply {
                putString(PlaybackCommands.FAILURE, "CONFLICT")
            }))
        }
        await { !model.playbackCommandBusy && !model.uiState.value.playbackCommandPending }
        assertEquals(QueuePlaybackIssue.CONFLICT, model.uiState.value.queueIssue)
        assertEquals(newOutputTicket, model.uiState.value.outputSafety?.confirmationId)
        assertEquals(beforeOutputCommands + 2, commandCount)
    }

    @Test(timeout = 40_000L)
    fun failuresCancellationAndANewerReadRetireNavigationWithoutResettingOrdinaryActions() {
        val first = audio("picked-kept")
        choose(first)
        awaitSelection(first)
        browseOrdinaryActions()
        compose.runOnIdle { model.pickerCancelled() }
        compose.waitForIdle()
        compose.onNodeWithText(first.name).assertIsNotDisplayed()
        val denied = audio("picked-denied").also { it.provider.openDenied = true }
        choose(denied)
        await { !model.uiState.value.isReading && model.uiState.value.fileIssue == ProbeFileIssue.PERMISSION_DENIED }
        assertEquals(ProbePage.PLAYBACK_ACTIONS, model.uiState.value.page)
        assertEquals(first.uri, model.uiState.value.selectedAudio?.uri)
        compose.onNodeWithText(first.name).assertIsNotDisplayed()

        compose.runOnIdle { model.playSelection() }
        await { pending != null }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1).also(releases::add)
        val newer = audio("picked-newer").also { file ->
            file.provider.beforeQuery = { entered.countDown(); check(release.await(8, TimeUnit.SECONDS)) }
        }
        choose(newer)
        await { entered.count == 0L }
        compose.runOnIdle { reply(accepted = true) }
        await { !model.uiState.value.playbackCommandPending }
        assertEquals(ProbePage.PLAYBACK_ACTIONS, model.uiState.value.page)
        assertNull(model.uiState.value.nowPlayingScrollRequest)
        assertTrue(model.uiState.value.isReading)
        release.countDown()
        awaitSelection(newer)
        compose.onNodeWithText(newer.name).assertIsDisplayed()

        val finalEntered = CountDownLatch(1)
        val finalRelease = CountDownLatch(1).also(releases::add)
        val retired = audio("picked-retired").also { file ->
            file.provider.beforeQuery = { finalEntered.countDown(); check(finalRelease.await(8, TimeUnit.SECONDS)) }
        }
        choose(retired)
        await { finalEntered.count == 0L }
        compose.runOnIdle { model.showPage(ProbePage.HOME) }
        finalRelease.countDown()
        await { !physicalReadOccupied() }
        assertEquals(ProbePage.HOME, model.uiState.value.page)
        assertEquals(newer.uri, model.uiState.value.selectedAudio?.uri)
        assertNull(pending)
        assertFalse(model.uiState.value.isReading)
    }

    @Test(timeout = 30_000L)
    fun aCancelledRadioSubmissionKeepsTheCommonSlotUntilTheOriginalSessionReplySettles() {
        val requests = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val command = LibraryQueueCommand(
            viewId = "radio-slot-view", operationId = "radio-slot-first",
            expectedGenerationId = null, expectedQueueRevision = 0L, selected = null,
            viewRevision = 1L, viewCount = 205L, selectedOriginalOrder = null,
            expectedCurrentEntryId = null, mode = QueueMode(shuffle = true, repeat = QueueRepeatMode.LIST),
            action = LibraryQueueAction.REPLACE_SHUFFLE_POOL,
        )
        lateinit var caller: Job
        var firstResultDelivered = false
        try {
            compose.runOnIdle {
                model.showPage(ProbePage.RADIO)
                assertTrue(model.canStartRadio())
                caller = requests.launch {
                    model.submitRadioQueue(command)
                    firstResultDelivered = true
                }
            }
            await { pending != null }
            val originalReply = checkNotNull(pending)
            val originalSlot = ReflectionHelpers.getField<Job?>(model, "playbackCommandJob")
            assertNotNull(originalSlot)
            compose.runOnIdle {
                assertTrue(model.playbackCommandBusy)
                model.pause()
                caller.cancel()
                assertTrue(caller.isCancelled)
                assertTrue(model.playbackCommandBusy)
                assertSame(originalSlot, ReflectionHelpers.getField<Job?>(model, "playbackCommandJob"))
                assertFalse(originalReply.result.isDone)
                assertFalse(originalReply.result.isCancelled)
                assertFalse(model.uiState.value.playbackCommandPending)
                model.retryQueueRestore()
                assertEquals(QueuePlaybackIssue.BUSY, model.uiState.value.queueIssue)
                assertEquals(1, commandCount)
                assertSame(originalReply, pending)
                model.setWindowPresented(false)
                model.showPage(ProbePage.HOME)
                model.setWindowPresented(true)
                model.showPage(ProbePage.RADIO)
                assertFalse(model.canStartRadio())
                assertTrue(model.playbackCommandBusy)
            }
            compose.runOnIdle { reply(accepted = true) }
            await { caller.isCompleted && !model.playbackCommandBusy }
            compose.runOnIdle {
                assertFalse(firstResultDelivered)
                assertEquals(ProbePage.RADIO, model.uiState.value.page)
                assertNull(model.uiState.value.nowPlayingScrollRequest)
                assertEquals(QueuePlaybackIssue.BUSY, model.uiState.value.queueIssue)
                assertTrue(originalReply.result.isDone)
                assertFalse(originalReply.result.isCancelled)
                assertNull(ReflectionHelpers.getField<Job?>(model, "playbackCommandJob"))
                assertTrue(model.canStartRadio())
            }
            lateinit var next: Deferred<QueuePlaybackIssue?>
            compose.runOnIdle {
                next = requests.async { model.submitRadioQueue(command.copy(operationId = "radio-slot-next")) }
            }
            await { pending != null }
            compose.runOnIdle {
                assertEquals(2, commandCount)
                assertTrue(model.playbackCommandBusy)
                reply(accepted = true)
            }
            await { next.isCompleted && !model.playbackCommandBusy }
            assertNull(runBlocking { next.await() })
            assertEquals(ProbePage.RADIO, model.uiState.value.page)
        } finally {
            compose.runOnIdle {
                pending?.result?.set(SessionResult(SessionError.ERROR_BAD_VALUE))
                pending = null
            }
            requests.cancel()
        }
    }

    private fun browseOrdinaryActions() {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Ordinary action 0"))
        compose.waitForIdle()
        compose.onNodeWithText("Ordinary action 0").assertIsDisplayed()
    }

    private fun heroTransport() = compose.onNodeWithContentDescription(app.getString(
        if (model.uiState.value.playback.isPlaying) R.string.probe_pause else R.string.probe_play))

    private fun browseHeroDetails() {
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
        compose.waitForIdle()
        assertHeroKeepsDetails()
    }

    private fun assertHeroKeepsDetails() {
        compose.onNodeWithText("Ordinary hero action 0").assertIsDisplayed()
        heroTransport().assertIsNotDisplayed()
    }

    private fun choose(file: Audio) = compose.runOnIdle { model.selectDocument(file.uri, READ) }

    private fun awaitSelection(file: Audio) {
        await { !model.uiState.value.isReading && model.uiState.value.selectedAudio?.uri == file.uri }
        compose.waitForIdle()
    }

    private fun clickPlaySelection() {
        compose.onNodeWithText(PLAY_SELECTED).performScrollTo().assertIsEnabled().performClick()
    }

    private fun reply(accepted: Boolean) {
        val request = checkNotNull(pending)
        if (request.command == PlaybackCommands.replaceLibraryView) {
            val command = PlaybackCommands.readLibrary(request.args)
            val extras = PlaybackCommands.operationReceiptArguments(command.operationId)
            if (!accepted) extras.putString(PlaybackCommands.FAILURE, "SOURCE_UNAVAILABLE")
            pending = null
            request.result.set(SessionResult(if (accepted) SessionResult.RESULT_SUCCESS else SessionError.ERROR_BAD_VALUE, extras))
            return
        }
        val command = PlaybackCommands.readLocal(request.args)
        val entry = runBlocking { command.source.read(0L, 1).entries.single() }
        val extras = PlaybackCommands.operationReceiptArguments(command.request.operationId)
        if (accepted) player.current(entry.queueEntryId, checkNotNull(entry.displayName), true)
        else extras.putString(PlaybackCommands.FAILURE, "SOURCE_UNAVAILABLE")
        pending = null
        request.result.set(SessionResult(if (accepted) SessionResult.RESULT_SUCCESS else SessionError.ERROR_BAD_VALUE, extras))
    }

    private fun audio(name: String): Audio {
        val file = File(app.cacheDir, "$name.mp3").apply { writeBytes(ByteArray(64) { 3 }) }
        val uri = Uri.parse("content://picked-flow.$name/audio")
        val provider = fixtureAudioProvider(checkNotNull(uri.authority), file)
        app.grantUriPermission(app.packageName, uri, READ)
        assertEquals(PackageManager.PERMISSION_GRANTED, app.checkUriPermission(uri, Process.myPid(), Process.myUid(), READ))
        ShadowMediaMetadataRetriever.addMetadata(uri.toString(), MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO, "yes")
        ShadowMediaMetadataRetriever.addMetadata(uri.toString(), MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO, "no")
        ShadowMediaMetadataRetriever.addMetadata(uri.toString(), MediaMetadataRetriever.METADATA_KEY_DURATION, "60000")
        return Audio(uri, file.name, provider)
    }

    private fun captureCurrent() {
        ReflectionHelpers.callInstanceMethod<Void?>(model, "capturePlayback")
    }

    private fun physicalReadOccupied(): Boolean {
        val files = ReflectionHelpers.getField<Any>(model, "files")
        val channel = ReflectionHelpers.getField<Any>(files, "readChannel")
        return ReflectionHelpers.getField<AtomicBoolean>(channel, "occupied").get()
    }

    private fun await(done: () -> Boolean) {
        compose.waitUntil(10_000L) { Shadows.shadowOf(Looper.getMainLooper()).idle(); done() }
    }

    private data class Audio(val uri: Uri, val name: String, val provider: FixtureAudioProvider)
    private data class PendingReply(val command: SessionCommand, val args: Bundle, val result: SettableFuture<SessionResult>)

    private class ReplyPlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        private var item: MediaItem? = null
        private var playing = false
        private var closed = false
        private var positionMs = 0L
        private var discontinuity: Int? = null
        var playRequests = 0
            private set

        override fun getState(): State {
            val media = item
            val position = positionMs
            val state = State.Builder().setAvailableCommands(if (closed) Player.Commands.EMPTY else COMMANDS)
                .setPlaylist(media?.let { listOf(MediaItemData.Builder(it.mediaId).setMediaItem(it).setDurationUs(60_000_000L).setIsSeekable(true).build()) }
                    ?: emptyList())
                .setCurrentMediaItemIndex(if (media == null) C.INDEX_UNSET else 0)
                .setPlaybackState(if (media == null || closed) Player.STATE_IDLE else Player.STATE_READY)
                .setPlayWhenReady(playing && !closed, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setContentPositionMs(PositionSupplier { position })
            discontinuity?.let { state.setPositionDiscontinuity(it, positionMs) }
            return state.build().also { discontinuity = null }
        }

        fun current(id: String?, title: String, play: Boolean) {
            item = id?.let { MediaItem.Builder().setMediaId(it).setMediaMetadata(MediaMetadata.Builder().setTitle(title).build()).build() }
            playing = play
            invalidateState()
        }

        fun position(value: Long, reason: Int? = null) {
            positionMs = value
            discontinuity = reason
            invalidateState()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            playRequests++
            playing = playWhenReady
            return Futures.immediateFuture(Unit)
        }

        override fun handleRelease(): ListenableFuture<*> {
            closed = true
            playing = false
            return Futures.immediateFuture(Unit)
        }

        companion object {
            private val COMMANDS = Player.Commands.Builder().addAll(Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM).build()
        }
    }

    companion object {
        private const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION
        private const val PLAY_SELECTED = "Replace queue with this file and play"
    }
}
