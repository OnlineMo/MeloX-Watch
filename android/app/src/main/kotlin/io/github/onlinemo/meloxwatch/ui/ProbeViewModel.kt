package io.github.onlinemo.meloxwatch.ui

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionError
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.data.backup.BackupException
import io.github.onlinemo.meloxwatch.data.backup.BackupIssue
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationException
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationIssue
import io.github.onlinemo.meloxwatch.data.ProbeAccess
import io.github.onlinemo.meloxwatch.data.ProbeAudio
import io.github.onlinemo.meloxwatch.data.ProbeDocument
import io.github.onlinemo.meloxwatch.data.ProbeFileIssue
import io.github.onlinemo.meloxwatch.data.ProbeFileResult
import io.github.onlinemo.meloxwatch.data.ProbeFiles
import io.github.onlinemo.meloxwatch.data.ProbeTreeSample
import io.github.onlinemo.meloxwatch.data.queue.QueueStoreException
import io.github.onlinemo.meloxwatch.data.listening.ListeningIssue
import io.github.onlinemo.meloxwatch.data.preferences.PreferencesState
import io.github.onlinemo.meloxwatch.model.LocalAccess
import io.github.onlinemo.meloxwatch.model.LocalLocationReference
import io.github.onlinemo.meloxwatch.model.QueueEntry
import io.github.onlinemo.meloxwatch.model.QueueMutationRequest
import io.github.onlinemo.meloxwatch.model.QueueSeekBinding
import io.github.onlinemo.meloxwatch.model.QueueSeekRequest
import io.github.onlinemo.meloxwatch.model.QueueSnapshot
import io.github.onlinemo.meloxwatch.model.PlaybackControlsPreferences
import io.github.onlinemo.meloxwatch.model.PlaybackBackendKind
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.playback.PlaybackCommands
import io.github.onlinemo.meloxwatch.playback.OnlineQueueCommand
import io.github.onlinemo.meloxwatch.playback.OnlineQueueCommands
import io.github.onlinemo.meloxwatch.model.OnlineCatalogIssue
import io.github.onlinemo.meloxwatch.ui.online.OnlineQueueSubmission
import io.github.onlinemo.meloxwatch.ui.online.onlineQueueSubmission
import io.github.onlinemo.meloxwatch.playback.PlaybackBackendState
import io.github.onlinemo.meloxwatch.playback.LibraryQueueCommand
import io.github.onlinemo.meloxwatch.playback.PlaylistQueueCommand
import io.github.onlinemo.meloxwatch.playback.ProbePlaybackService
import io.github.onlinemo.meloxwatch.playback.QueuePlaybackIssue
import io.github.onlinemo.meloxwatch.playback.QueueSeekSessionState
import io.github.onlinemo.meloxwatch.model.RotaryAction
import io.github.onlinemo.meloxwatch.playback.QueueNavigationSessionState
import io.github.onlinemo.meloxwatch.ui.playback.QueueNavigationClientContext
import io.github.onlinemo.meloxwatch.ui.playback.ServiceQueueNavigationClient
import io.github.onlinemo.meloxwatch.playback.input.RotaryAppliedStep
import io.github.onlinemo.meloxwatch.playback.input.AndroidRotaryHaptics
import io.github.onlinemo.meloxwatch.playback.input.RotaryInputContext
import io.github.onlinemo.meloxwatch.playback.input.RotaryStep
import io.github.onlinemo.meloxwatch.ui.playback.PlaybackPageInput
import io.github.onlinemo.meloxwatch.ui.playback.PlaybackPageInputContext
import io.github.onlinemo.meloxwatch.ui.playback.PlaybackVolumeMode
import io.github.onlinemo.meloxwatch.ui.playback.PlaybackVolumeModeContext
import io.github.onlinemo.meloxwatch.ui.playback.OutputConfirmationClientContext
import io.github.onlinemo.meloxwatch.ui.playback.ServiceOutputConfirmationClient
import io.github.onlinemo.meloxwatch.playback.route.MediaVolumeSnapshot
import io.github.onlinemo.meloxwatch.playback.route.PlaybackRouteSessionState
import io.github.onlinemo.meloxwatch.playback.route.PlaybackOutputSafetyCommands
import io.github.onlinemo.meloxwatch.playback.route.PlaybackOutputSafetyState
import io.github.onlinemo.meloxwatch.ui.playback.MediaVolumeClientContext
import io.github.onlinemo.meloxwatch.ui.playback.ServiceMediaVolumeClient
import io.github.onlinemo.meloxwatch.ui.playback.ServiceOutputSelectionClient
import io.github.onlinemo.meloxwatch.ui.playback.OutputSelectionClientContext
import io.github.onlinemo.meloxwatch.ui.playback.AndroidOutputSelectionObservation
import io.github.onlinemo.meloxwatch.ui.playback.ServiceMediaVolumeHost
import io.github.onlinemo.meloxwatch.ui.playback.mediaVolumeInputAvailable
import io.github.onlinemo.meloxwatch.ui.playback.playbackPendingForMediaVolume
import io.github.onlinemo.meloxwatch.playback.sleep.SleepTimerCommands
import io.github.onlinemo.meloxwatch.playback.sleep.SleepTimerEndMode
import io.github.onlinemo.meloxwatch.playback.sleep.SleepTimerSessionState
import io.github.onlinemo.meloxwatch.ui.playlists.PlaylistUiIssue
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import kotlinx.coroutines.Job
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

enum class ProbePage {
    HOME,
    LISTEN_NOW,
    RADIO,
    SEARCH,
    ONLINE,
    METING,
    MEDIA,
    TREE,
    INPUT,
    PLAYBACK,
    PLAYBACK_ACTIONS,
    PLAYBACK_DETAILS,
    LYRICS,
    LYRICS_OPTIONS,
    LYRICS_OFFSET,
    LYRICS_ASSOCIATION,
    LYRICS_SETTINGS,
    LYRICS_FONTS,
    LOCAL_LYRICS_LOOKUP,
    LOCAL_ARTWORK_LOOKUP,
    APPEARANCE,
    TRANSFER,
    DEVICE,
    SETTINGS,
    SETTINGS_PLAYER,
    SETTINGS_APPEARANCE,
    SETTINGS_LYRICS,
    SETTINGS_LIBRARY,
    SETTINGS_WATCH,
    SETTINGS_DATA,
    SETTINGS_AUDIO,
    SETTINGS_PLAYBACK,
    SETTINGS_CONTROLS,
    SETTINGS_BATTERY,
    DSP,
    QUEUE,
    LIBRARY,
    PLAYLISTS,
    SEEK,
    VOLUME,
    OUTPUT,
    SLEEP_TIMER,
    SLEEP_TIMER_NOTIFICATIONS,
    HELP,
    BACKUP,
}

enum class ProbeNotice {
    READING,
    READY,
    CANCELLED,
    TIMEOUT,
    NO_DOCUMENT_PICKER,
    NO_TREE_PICKER,
    PERMISSION_DENIED,
    CONNECTION_FAILED,
    COMMAND_REJECTED,
    BACKGROUND_START_DENIED,
}

data class ProbePlaybackState(
    val isConnected: Boolean = false,
    val hasMedia: Boolean = false,
    val mediaId: String? = null,
    val title: String? = null,
    val isPlaying: Boolean = false,
    val playWhenReady: Boolean = false,
    val playbackState: Int = Player.STATE_IDLE,
    val positionMs: Long = 0L,
    val durationMs: Long? = null,
    val canSeek: Boolean = false,
    val hasError: Boolean = false,
    val hasPrevious: Boolean = false,
    val hasNext: Boolean = false,
    val artist: String? = null,
    val album: String? = null,
)

enum class SleepTimerCommandIssue { CONNECTION, BUSY, CONFLICT, INVALID_INPUT, FAILED }

data class ProbeUiState(
    val page: ProbePage = ProbePage.PLAYBACK,
    val selectedAudio: ProbeAudio? = null,
    val selectedQueueEntry: QueueEntry? = null,
    val mediaSample: List<ProbeDocument> = emptyList(),
    val treeSample: ProbeTreeSample? = null,
    val isReading: Boolean = false,
    val notice: ProbeNotice? = null,
    val fileIssue: ProbeFileIssue? = null,
    val needsPermissionSettings: Boolean = false,
    val hasDocumentPicker: Boolean = false,
    val hasTreePicker: Boolean = false,
    val playback: ProbePlaybackState = ProbePlaybackState(),
    val playbackCommandPending: Boolean = false,
    val queueIssue: QueuePlaybackIssue? = null,
    val sessionQueueIssue: QueuePlaybackIssue? = null,
    val startupRecoveryRequired: Boolean = false,
    val listeningIssue: ListeningIssue? = null,
    val backend: PlaybackBackendState? = null,
    val outputSafety: PlaybackOutputSafetyState? = null,
    val seekAuthority: QueueSeekSessionState? = null,
    val inputControls: PlaybackControlsPreferences = PlaybackControlsPreferences(),
    val controlsStateKey: String = "loading",
    val settingsRevision: Long = 0L,
    val inputFocusEpoch: String? = null,
    val sleepTimer: SleepTimerSessionState? = null,
    val sleepTimerElapsedMs: Long = 0L,
    val sleepTimerCommandPending: Boolean = false,
    val sleepTimerCommandIssue: SleepTimerCommandIssue? = null,
    val nowPlayingScrollRequest: String? = null,
)

/**
 * 页面只拥有来源检查任务和 MediaController 连接，服务仍是唯一播放状态所有者。
 * Media3 的连接与命令始终在主 Looper；读文件在 ProbeFiles 的 IO 通道执行。
 */
@androidx.annotation.OptIn(UnstableApi::class)
class ProbeViewModel(
    application: Application,
    private val savedStateHandle: SavedStateHandle,
) : AndroidViewModel(application) {
    private val files = ProbeFiles(application)
    private val queues = (application as MeloXApplication).queues

    private suspend fun requireLocalStorageReady() {
        val application = getApplication<MeloXApplication>()
        application.requireBackupStorageReady()
        application.fileOperations.initialize()
    }
    private val restoredPage = restoredProbePage(savedStateHandle.get<Any>(KEY_PAGE) as? String)
    private var navigationBookmarks = ProbeNavigationBookmarks.restore(
        savedStateHandle.get<Any>(KEY_MENU_RETURN) as? String,
        savedStateHandle.get<Any>(KEY_CONTROL_RETURN) as? String,
        savedStateHandle.get<Any>(KEY_LYRICS_RETURN) as? String,
        savedStateHandle.get<Any>(KEY_SETTINGS_RETURN) as? String,
        savedStateHandle.get<Any>(KEY_DETAILS_RETURN) as? String,
        savedStateHandle.get<Any>(KEY_LIBRARY_RETURN) as? String,
        savedStateHandle.get<Any>(KEY_PLAYLISTS_RETURN) as? String,
        savedStateHandle.get<Any>(KEY_TOOLS_RETURN) as? String,
        savedStateHandle.get<Any>(KEY_QUEUE_RETURN) as? String,
        savedStateHandle.get<Any>(KEY_ONLINE_RETURN) as? String,
        appearance = if (savedStateHandle.contains(KEY_APPEARANCE_RETURN))
            savedStateHandle.get<Any>(KEY_APPEARANCE_RETURN) as? String ?: "" else null,
        dsp = if (savedStateHandle.contains(KEY_DSP_RETURN))
            savedStateHandle.get<Any>(KEY_DSP_RETURN) as? String ?: "" else null,
        meting = if (savedStateHandle.contains(KEY_METING_RETURN))
            savedStateHandle.get<Any>(KEY_METING_RETURN) as? String ?: "" else null,
        lyricsDisplay = if (savedStateHandle.contains(KEY_LYRICS_DISPLAY_RETURN))
            savedStateHandle.get<Any>(KEY_LYRICS_DISPLAY_RETURN) as? String ?: "" else null,
        audioSettings = savedStateHandle.get<Any>(KEY_AUDIO_SETTINGS_RETURN) as? String,
        playbackSettings = savedStateHandle.get<Any>(KEY_PLAYBACK_SETTINGS_RETURN) as? String,
        controlsSettings = savedStateHandle.get<Any>(KEY_CONTROLS_SETTINGS_RETURN) as? String,
        fonts = savedStateHandle.get<Any>(KEY_FONTS_RETURN) as? String,
    )
    private val _uiState = MutableStateFlow(ProbeUiState(page = restoredPage))
    val uiState = _uiState.asStateFlow()
    private val uiPresentation = ProbeUiPresentation()
    private data class VolumeMotionScope(val mediaId: String, val connectionGeneration: Long,
        val backend: PlaybackBackendKind, val backendGeneration: Long, val route: PlaybackRouteSessionState,
        val controlsStateKey: String, val settingsRevision: Long)
    private class PageMotion(val token: Any, val presentation: ProbeUiPresentation.Binding,
        val volumeScope: VolumeMotionScope?, var volumeIntent: PlaybackVolumeMode.MotionIntent? = null)
    private data class PendingVolumeReturn(val scope: VolumeMotionScope, val intent: PlaybackVolumeMode.MotionIntent)
    private var pageMotion: PageMotion? = null
    private var pendingVolumeReturn: PendingVolumeReturn? = null
    private val mutablePlaybackVolumeReturnPending = MutableStateFlow(false)
    internal val playbackVolumeReturnPending = mutablePlaybackVolumeReturnPending.asStateFlow()
    private var pageInputPresentation: ProbeUiPresentation.Binding? = null
    internal val pageMotionBlocked: Boolean get() = pageMotion != null || pageInputPresentation?.isCurrent == false
    private val lyricsChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private var lyricsSeekVisibility: LyricsSeekVisibility? = null

    @androidx.annotation.MainThread
    internal fun bindUiPresentation(update: (ProbeUiState) -> Unit, retire: () -> Unit): ProbeUiPresentation.Binding =
        bindUiPresentation(update, retire, null)

    @androidx.annotation.MainThread
    internal fun bindUiPresentation(update: (ProbeUiState) -> Unit, retire: () -> Unit,
        beforeNavigate: ((ProbePage, ProbePage, () -> Unit) -> Boolean)?): ProbeUiPresentation.Binding =
        uiPresentation.bind(_uiState.value, update, {
            try {
                pageMotion?.takeIf { !it.presentation.isCurrent }?.let { endPageMotion(it.token) }
            } finally {
                try { retire() } finally { outputConfirmation.contextChanged() }
            }
        }, beforeNavigate).also { pageInputPresentation = it; outputConfirmation.contextChanged() }

    /** Motion revokes input admission without changing the actual Window or focus records. */
    @androidx.annotation.MainThread
    internal fun beginPageMotion(token: Any, presentation: ProbeUiPresentation.Binding): Boolean {
        if (!presentation.isCurrent || pageMotion != null) return false
        val scope = volumeMotionScope()
        val waiting = currentPendingVolumeReturn()?.takeIf { it.scope == scope }
        val motion = PageMotion(token, presentation, scope, waiting?.intent)
        clearPendingVolumeReturn()
        pageMotion = motion
        motion.volumeIntent = volumeMode.suspendForMotion() ?: motion.volumeIntent
        if (pageMotion !== motion || !presentation.isCurrent) {
            if (pageMotion === motion) endPageMotion(token)
            return false
        }
        refreshPageMotionInput()
        return true
    }

    @androidx.annotation.MainThread
    internal fun endPageMotion(token: Any): Boolean {
        val motion = pageMotion?.takeIf { it.token === token } ?: return false
        pageMotion = null
        if (motion.presentation.isCurrent && motion.volumeScope != null && motion.volumeScope == volumeMotionScope())
            motion.volumeIntent?.let { retainPendingVolumeReturn(motion.volumeScope, it) }
        refreshPageMotionInput {
            resumePendingVolumeReturn()
        }
        return true
    }

    private fun refreshPageMotionInput(onFreshContext: () -> Unit = {}) {
        inputFocusToken = UUID.randomUUID().toString()
        publishUiState { it.copy(inputFocusEpoch = inputFocusToken) }
        // Existing invalidation retains each original future's slot until its real completion.
        playbackInput.invalidate()
        mediaVolume.invalidate()
        synchronizePlaybackVolumeMode()
        onFreshContext()
        updateVolumeVisibility()
        updateProgressSampling()
    }

    @androidx.annotation.MainThread
    private fun publishUiState(change: (ProbeUiState) -> ProbeUiState) {
        _uiState.update(change)
        synchronizePlaybackVolumeMode()
        currentPendingVolumeReturn()
        mediaOutput.contextChanged()
        if (!_uiState.value.playback.isPlaying) mediaOutput.clearActualOutput()
        // All producers, including file results and controller disconnection, share this path.
        try { uiPresentation.update(_uiState.value) } finally { outputConfirmation.contextChanged() }
        lyricsChanges.tryEmit(Unit)
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingVolumeReturnDeadline: Runnable? = null
    private val mainExecutor = Executor { command -> mainHandler.post(command) }
    private var connectionFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var connectionGeneration = 0L
    internal val playbackConnectionGeneration: Long get() = connectionGeneration
    private var seekPositionEpoch = 0L
    private val seekPositionChanges = MutableStateFlow<SeekPositionChange?>(null)
    private var volumeConnectionRetryRequired = false
    private var fileGeneration = 0L
    private var fileJob: Job? = null
    private var progressJob: Job? = null
    private var isForeground = false
    private var playbackCommandJob: Job? = null
    internal val playbackCommandBusy: Boolean get() = playbackCommandJob != null
    private var playbackCommandGeneration = 0L
    private var pendingPlaylistCommand: PendingPlaylistCommand? = null
    private var sleepTimerCommandJob: Job? = null
    private var sleepTimerCommandGeneration = 0L
    private var windowFocused = false
    private var windowPresented = false
    private var playbackInputFocused = false
    private var rotaryInputFocused = false
    private var playbackListHasPriority = true
    private var inputFocusToken = UUID.randomUUID().toString()
    private val outputConfirmation = ServiceOutputConfirmationClient(::outputConfirmationContext,
        { _uiState.value.outputSafety?.confirmationId }) { expected, command, arguments ->
        val active = controller
        if (active?.isConnected == true && outputConfirmationContext() == expected &&
            _uiState.value.outputSafety?.confirmationId == PlaybackOutputSafetyCommands.readRefresh(arguments))
            active.sendCustomCommand(command, arguments)
        else null
    }
    private val rotaryHaptics = AndroidRotaryHaptics(getApplication<Application>())
    private val volumeHost = ServiceMediaVolumeHost(::mediaVolumeContext)
    val mediaVolume = ServiceMediaVolumeClient(viewModelScope, ::mediaVolumeContext,
        volumeHost::dispatch, onSnapshotSettled = ::onMediaVolumeObserved, onUnsettledReply = ::onUnsettledVolumeReply)
    private val outputObservation = AndroidOutputSelectionObservation(getApplication<Application>())
    val mediaOutput = ServiceOutputSelectionClient(viewModelScope, ::outputSelectionContext,
        dispatch = { expected, command, arguments ->
            val active = controller
            if (active?.isConnected == true && outputSelectionContext() == expected) active.sendCustomCommand(command, arguments)
            else null
        }, onUnsettledReply = ::onUnsettledVolumeReply, observeDevices = outputObservation::observe)
    private val trackInput = ServiceQueueNavigationClient(::queueNavigationContext,
        { expected, command, arguments ->
            val active = controller
            if (active?.isConnected == true && queueNavigationContext() == expected) active.sendCustomCommand(command, arguments)
            else null
        }, ::onUnsettledVolumeReply)
    val playbackInput = PlaybackPageInput(viewModelScope, ::playbackInputContext, ::acquireSeekBinding,
        ::isSeekBindingCurrent, ::dispatchSeek, ::applyRotaryVolume, ::onRotaryApplied, trackInput::rotary, ::applyTemporaryRotaryVolume)
    private val volumeMode = PlaybackVolumeMode(viewModelScope, ::playbackVolumeModeContext, onChanged = {
        playbackInput.invalidate()
        mediaVolume.invalidate()
        updateVolumeVisibility()
    })
    val playbackVolumeMode = volumeMode.active
    private var lastObservedMediaVolume: Int? = null

    private var lastObservedMediaVolumeContext: PlaybackVolumeModeContext? = null

    fun togglePlaybackVolumeMode() {
        if (_uiState.value.page != ProbePage.PLAYBACK || !isForeground || !windowFocused || !windowPresented) return
        if (currentPendingVolumeReturn() != null) {
            clearPendingVolumeReturn()
            return
        }
        // Scrolling details or an unavailable inline owner keeps the explicit volume controls reachable.
        if (playbackVolumeModeContext().ownerId == null) showPage(ProbePage.VOLUME) else volumeMode.toggle()
    }
    fun keepPlaybackVolumeMode() {
        clearPendingVolumeReturn()
        volumeMode.keep()
    }
    internal fun dismissPlaybackVolumeMode() {
        clearPendingVolumeReturn()
        if (_uiState.value.page == ProbePage.PLAYBACK && isForeground && volumeMode.active.value) volumeMode.toggle()
    }

    /** Lyrics sample this same controller on Main; they never create another player or clock. */
    val lyricsPlayback = object : io.github.onlinemo.meloxwatch.ui.lyrics.entry.LyricsPlaybackPort {
        override val changes = lyricsChanges
        override val busy: Boolean get() = playbackCommandBusy || _uiState.value.playbackCommandPending ||
            _uiState.value.sleepTimerCommandPending || mediaVolume.busy || mediaOutput.busy || playbackInput.rotaryPending.value ||
            playbackInput.mainState.value.phase != io.github.onlinemo.meloxwatch.ui.playback.PlaybackProgressInputPhase.IDLE ||
            playbackInput.independentState.value.phase != io.github.onlinemo.meloxwatch.ui.playback.PlaybackProgressInputPhase.IDLE

        override fun clock(): io.github.onlinemo.meloxwatch.ui.lyrics.entry.LyricsMediaClock? {
            check(Looper.myLooper() == Looper.getMainLooper())
            val active = controller ?: return null
            if (!isForeground || !windowFocused || !active.isConnected) return null
            return try {
                val entryId = active.currentMediaItem?.mediaId?.takeIf(String::isNotBlank) ?: return null
                val speed = active.playbackParameters.speed
                if (!speed.isFinite() || speed <= 0f) return null
                io.github.onlinemo.meloxwatch.ui.lyrics.entry.LyricsMediaClock(entryId,
                    active.currentPosition.coerceAtLeast(0L), active.duration.takeIf { it >= 0L },
                    active.isPlaying, speed, active.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
            } catch (_: RuntimeException) { null }
        }

        override suspend fun acquireSeekBinding(): QueueSeekBinding? =
            if (lyricsSeekVisible()) this@ProbeViewModel.acquireSeekBinding() else null

        override fun isSeekBindingCurrent(binding: QueueSeekBinding): Boolean =
            lyricsSeekVisible() && this@ProbeViewModel.isSeekBindingCurrent(binding)

        override suspend fun dispatchSeek(request: QueueSeekRequest): Boolean =
            lyricsSeekVisible() && this@ProbeViewModel.dispatchSeek(request)
    }

    /** Root binds the actual settled page before starting the lyrics observer. */
    internal fun bindLyricsSeekVisibility(readActual: () -> Boolean): AutoCloseable {
        lyricsSeekVisibility?.close()
        return LyricsSeekVisibility(readActual).also { lyricsSeekVisibility = it }
    }

    private inner class LyricsSeekVisibility(private val readActual: () -> Boolean) : AutoCloseable {
        private var open = true
        val visible: Boolean get() = open && lyricsSeekVisibility === this && readActual()
        override fun close() {
            if (!open) return
            open = false
            if (lyricsSeekVisibility === this) lyricsSeekVisibility = null
        }
    }

    private fun lyricsSeekVisible(): Boolean = isForeground && windowFocused &&
        _uiState.value.page == ProbePage.LYRICS && lyricsSeekVisibility?.visible == true

    init {
        viewModelScope.launch {
            (application as MeloXApplication).preferences.state.collect { storage ->
                val saved = when (storage) {
                    is PreferencesState.Ready -> storage.preferences
                    is PreferencesState.Unavailable -> storage.lastKnown
                    PreferencesState.Loading -> null
                }
                val status = when (storage) {
                    is PreferencesState.Ready -> "ready:${storage.canWrite}:${storage.recovery}"
                    is PreferencesState.Unavailable -> "unavailable:${storage.failure}"
                    PreferencesState.Loading -> "loading"
                }
                val controls = saved?.controls ?: PlaybackControlsPreferences()
                publishUiState { it.copy(inputControls = controls, settingsRevision = saved?.revision ?: 0L,
                    controlsStateKey = "$status:${saved?.revision}:$controls") }
                playbackInput.contextChanged()
                mediaVolume.contextChanged()
            }
        }
    }

    private fun createPlayerListener(active: MediaController): Player.Listener {
        val generation = connectionGeneration
        return object : Player.Listener {
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (controller !== active || connectionGeneration != generation || !isForeground ||
                    reason != Player.DISCONTINUITY_REASON_SEEK) return
                seekPositionEpoch += 1L
                seekPositionChanges.value = SeekPositionChange(generation, seekPositionEpoch,
                    newPosition.mediaItem?.mediaId, newPosition.positionMs)
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (player !== active || controller !== active || connectionGeneration != generation || !isForeground) return
                capturePlayback()
            }
        }
    }

    val audioPermission: String
        get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    fun onForeground() {
        if (isForeground) return
        isForeground = true
        updateVolumeVisibility()
        refreshCapabilities()
        if (!volumeConnectionRetryRequired) connectController()
    }

    private fun connectController() {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (!isForeground || controller != null || connectionFuture != null || !volumeHost.canConnect) return
        connectionGeneration += 1L
        val generation = connectionGeneration
        val token = SessionToken(getApplication(), ComponentName(getApplication(), ProbePlaybackService::class.java))
        val connectionListener = object : MediaController.Listener {
            override fun onDisconnected(disconnected: MediaController) {
                if (generation != connectionGeneration || !isForeground || controller !== disconnected) return
                retireControllerConnection(generation, requireRetry = true)
            }

            override fun onError(activeController: MediaController, sessionError: SessionError) {
                if (generation != connectionGeneration || !isForeground || controller !== activeController) return
                if (sessionError.message.startsWith("QUEUE_")) {
                    // 服务当前故障由快照处理；事件不能留下已清除的命令错误副本。
                    capturePlayback()
                    return
                }
                if (sessionError.message.startsWith("LISTENING_")) {
                    val issue = ListeningIssue.entries.firstOrNull { it.name == sessionError.message.removePrefix("LISTENING_") }
                        ?: ListeningIssue.STORAGE_UNAVAILABLE
                    publishUiState { it.copy(listeningIssue = issue) }
                    return
                }
                val backgroundDenied = sessionError.code == SessionError.ERROR_INVALID_STATE &&
                    sessionError.message == "BACKGROUND_START_DENIED"
                publishUiState { state ->
                    state.copy(
                        notice = if (backgroundDenied) ProbeNotice.BACKGROUND_START_DENIED
                        else ProbeNotice.COMMAND_REJECTED,
                    )
                }
            }

            override fun onExtrasChanged(activeController: MediaController, extras: Bundle) {
                if (generation != connectionGeneration || !isForeground || controller !== activeController) return
                capturePlayback()
                if (_uiState.value.page == ProbePage.SLEEP_TIMER) updateProgressSampling()
            }
        }
        val future = try {
            MediaController.Builder(getApplication(), token).setApplicationLooper(Looper.getMainLooper())
                .setListener(connectionListener).buildAsync()
        } catch (_: RuntimeException) {
            volumeConnectionRetryRequired = true
            publishUiState { it.copy(notice = ProbeNotice.CONNECTION_FAILED) }
            return
        }
        connectionFuture = future
        var connectedController: MediaController? = null
        var connectedPlayerListener: Player.Listener? = null
        val controllerGeneration = generation
        volumeHost.attach(object : ServiceMediaVolumeHost.Connection {
            override val generation = controllerGeneration
            override val applicationLooper: Looper
                get() = connectedController?.applicationLooper ?: Looper.getMainLooper()
            override val connected: Boolean get() = connectedController?.isConnected == true
            override fun send(command: SessionCommand, arguments: Bundle): ListenableFuture<SessionResult> =
                checkNotNull(connectedController).sendCustomCommand(command, arguments)
            override fun release() {
                try { connectedPlayerListener?.let { connectedController?.removeListener(it) } }
                finally { MediaController.releaseFuture(future) }
            }
        })
        future.addListener({
            if (generation != connectionGeneration || !isForeground || connectionFuture !== future || future.isCancelled) return@addListener
            try {
                val connected = future.get()
                connectedController = connected
                controller = connected
                createPlayerListener(connected).also { listener ->
                    connectedPlayerListener = listener
                    connected.addListener(listener)
                }
                capturePlayback()
                updateVolumeVisibility()
                updateProgressSampling()
                if (_uiState.value.page == ProbePage.SLEEP_TIMER) refreshSleepTimer()
            } catch (_: ExecutionException) {
                retireControllerConnection(generation, requireRetry = true)
            } catch (_: CancellationException) {
                // releaseFuture 负责取消的连接；旧页面不消费其结果。
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                retireControllerConnection(generation, requireRetry = true)
            }
        }, mainExecutor)
    }

    /** A timeout retires a controller connection, while the visible lifecycle and retry intent remain. */
    private fun onUnsettledVolumeReply(generation: Long) {
        if (generation == connectionGeneration) retireControllerConnection(generation, requireRetry = true)
    }

    private fun retireControllerConnection(generation: Long, requireRetry: Boolean) {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (generation != connectionGeneration) return
        val future = connectionFuture
        connectionGeneration += 1L
        connectionFuture = null
        controller = null
        seekPositionChanges.value = null
        volumeConnectionRetryRequired = volumeConnectionRetryRequired || requireRetry
        rejectPlaylistCommand(if (requireRetry) PlaylistUiIssue.SOURCE_UNAVAILABLE else PlaylistUiIssue.BUSY)
        playbackCommandGeneration += 1L
        playbackCommandJob?.cancel()
        progressJob?.cancel()
        progressJob = null
        playbackInput.invalidate()
        mediaVolume.contextChanged()
        retireSleepTimerCommand()
        publishUiState { state ->
            state.copy(playback = state.playback.copy(isConnected = false), playbackCommandPending = false,
                backend = null, outputSafety = null, seekAuthority = null, sleepTimer = null, sleepTimerCommandPending = false,
                sessionQueueIssue = null,
                notice = if (requireRetry) ProbeNotice.CONNECTION_FAILED else state.notice)
        }
        try {
            if (!volumeHost.release(generation)) future?.let { MediaController.releaseFuture(it) }
        } catch (_: RuntimeException) {
            // Keep the exact failed release in volumeHost. Only a deliberate retry may retry cleanup.
            volumeConnectionRetryRequired = true
            publishUiState { it.copy(notice = ProbeNotice.CONNECTION_FAILED) }
        }
    }

    private fun retryControllerConnection(): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (!isForeground || !windowFocused) return false
        val retiring = volumeHost.retiringGeneration
        if (retiring != null) try {
            volumeHost.release(retiring)
        } catch (_: RuntimeException) {
            publishUiState { it.copy(notice = ProbeNotice.CONNECTION_FAILED) }
            return false
        }
        volumeConnectionRetryRequired = false
        connectController()
        return controller != null || connectionFuture != null
    }

    fun refreshMediaVolume() {
        if (!isForeground || !windowFocused || _uiState.value.page !in setOf(ProbePage.PLAYBACK, ProbePage.VOLUME)) return
        if (controller == null && connectionFuture == null && !retryControllerConnection()) return
        mediaVolume.refresh()
    }

    fun onBackground() {
        isForeground = false
        windowPresented = false
        outputConfirmation.onHidden()
        inputFocusToken = UUID.randomUUID().toString()
        var publicationFailure: Throwable? = null
        try { publishUiState { it.copy(inputFocusEpoch = inputFocusToken, nowPlayingScrollRequest = null) } }
        catch (failure: Throwable) { publicationFailure = failure }
        // A synchronous presentation failure must still enter the original background retirement path.
        try {
            retireControllerConnection(connectionGeneration, requireRetry = false)
            mediaVolume.onHidden()
            if (_uiState.value.isReading) cancelFileRead()
        } catch (failure: Throwable) {
            val original = publicationFailure ?: throw failure
            if (original !== failure) original.addSuppressed(failure)
        }
        publicationFailure?.let { throw it }
    }

    fun openMenu() {
        val from = _uiState.value.page
        if (from == ProbePage.HOME) return
        navigationBookmarks = navigationBookmarks.openMenu(from)
        showPage(ProbePage.HOME)
    }

    internal fun canUsePage(page: ProbePage): Boolean =
        _uiState.value.page == page && isForeground && windowFocused && windowPresented && !pageMotionBlocked

    fun closeMenu() {
        if (_uiState.value.page != ProbePage.HOME) return
        val destination = navigationBookmarks.menuReturn
        // 已消费的入口不能再次成为设置返回菜单后的目标；其余固定父页关系继续保留。
        navigationBookmarks = navigationBookmarks.copy(menuReturn = ProbePage.PLAYBACK)
        changePage(destination, recordEntry = false)
    }

    internal fun libraryReturnsToSearch(): Boolean =
        navigationBookmarks.parentOf(ProbePage.LIBRARY) == ProbePage.SEARCH

    internal fun staticBackParent(expected: ProbePage): ProbePage? {
        if (_uiState.value.page != expected || expected !in setOf(ProbePage.SETTINGS_PLAYER,
                ProbePage.SETTINGS_AUDIO, ProbePage.SETTINGS_PLAYBACK, ProbePage.SETTINGS_CONTROLS)) return null
        return navigationBookmarks.parentOf(expected).takeIf {
            it == ProbePage.SETTINGS || it == ProbePage.SETTINGS_PLAYER
        }
    }

    internal fun backParent(expected: ProbePage): ProbePage? =
        navigationBookmarks.parentOf(expected).takeIf { _uiState.value.page == expected && it != expected }

    fun returnFromPage() {
        val page = _uiState.value.page
        if (page == ProbePage.HOME) closeMenu() else changePage(navigationBookmarks.parentOf(page), recordEntry = false)
    }

    private fun saveNavigationBookmarks() {
        savedStateHandle[KEY_MENU_RETURN] = navigationBookmarks.menuReturn.name
        savedStateHandle[KEY_CONTROL_RETURN] = navigationBookmarks.controlReturn.name
        savedStateHandle[KEY_LYRICS_RETURN] = navigationBookmarks.lyricsReturn.name
        savedStateHandle[KEY_APPEARANCE_RETURN] = navigationBookmarks.appearanceReturn.name
        savedStateHandle[KEY_DSP_RETURN] = navigationBookmarks.dspReturn.name
        savedStateHandle[KEY_METING_RETURN] = navigationBookmarks.metingReturn.name
        savedStateHandle[KEY_LYRICS_DISPLAY_RETURN] = navigationBookmarks.lyricsDisplayReturn.name
        savedStateHandle[KEY_AUDIO_SETTINGS_RETURN] = navigationBookmarks.audioSettingsReturn.name
        savedStateHandle[KEY_PLAYBACK_SETTINGS_RETURN] = navigationBookmarks.playbackSettingsReturn.name
        savedStateHandle[KEY_CONTROLS_SETTINGS_RETURN] = navigationBookmarks.controlsSettingsReturn.name
        savedStateHandle[KEY_FONTS_RETURN] = navigationBookmarks.fontsReturn.name
        savedStateHandle[KEY_DETAILS_RETURN] = navigationBookmarks.detailsReturn.name
        savedStateHandle[KEY_LIBRARY_RETURN] = navigationBookmarks.libraryReturn.name
        savedStateHandle[KEY_PLAYLISTS_RETURN] = navigationBookmarks.playlistsReturn.name
        savedStateHandle[KEY_TOOLS_RETURN] = navigationBookmarks.toolsReturn.name
        savedStateHandle[KEY_QUEUE_RETURN] = navigationBookmarks.queueReturn.name
        savedStateHandle[KEY_ONLINE_RETURN] = navigationBookmarks.onlineReturn.name
    }

    fun showPage(page: ProbePage) = changePage(page, recordEntry = true)

    /** 外观与菜单后代保留控件页输入；播放根和固定父页循环结束保留。 */
    fun keepsPreferencesDraftForAppearance(): Boolean {
        if (navigationBookmarks.parentOf(ProbePage.APPEARANCE) != ProbePage.SETTINGS_CONTROLS) return false
        var ancestor = _uiState.value.page
        val visited = mutableSetOf<ProbePage>()
        while (visited.add(ancestor)) {
            if (ancestor == ProbePage.APPEARANCE) return true
            // PLAYBACK 的默认父页为 HOME；不能沿陈旧菜单来源重新进入外观分支。
            if (ancestor == ProbePage.PLAYBACK) return false
            ancestor = navigationBookmarks.parentOf(ancestor)
        }
        return false
    }

    /** Returning to an existing parent must not replace that parent's own entry relationship. */
    private fun changePage(page: ProbePage, recordEntry: Boolean, visualCaptured: Boolean = false) {
        val currentState = _uiState.value
        // 连点同一入口不重放采集、输入退休或页面副作用。
        if (currentState.page == page) return
        if (recordEntry && !visualCaptured &&
            !(currentState.page.isPlaybackPager() && page.isPlaybackPager()) &&
            uiPresentation.beforeNavigate(currentState.page, page) {
                if (_uiState.value.page == currentState.page) changePage(page, recordEntry, visualCaptured = true)
            }) return
        if (recordEntry) navigationBookmarks = navigationBookmarks.entering(currentState.page, page)
        saveNavigationBookmarks()
        if (currentState.page != page) {
            retirePageInputFocus()
        }
        if (currentState.page != page && currentState.isReading) {
            // 离页使检查代次失效；不合作的provider晚到结果不能导航回播放页。
            cancelFileRead()
        }
        savedStateHandle[KEY_PAGE] = page.name
        // Leaving the route retires a selected-file viewport request before another normal return.
        publishUiState { state -> state.copy(page = page,
            nowPlayingScrollRequest = if (page == ProbePage.PLAYBACK) state.nowPlayingScrollRequest else null) }
        playbackInput.contextChanged()
        updateVolumeVisibility()
        updateProgressSampling()
        if (page == ProbePage.SLEEP_TIMER && isForeground) refreshSleepTimer()
    }

    fun armSleepTimer(minutes: Int, mode: SleepTimerEndMode, expectedGeneration: String?, onAccepted: () -> Unit) {
        startSleepTimerCommand(SleepTimerCommands.arm,
            SleepTimerCommands.armArguments(minutes, mode, expectedGeneration), onAccepted = onAccepted)
    }

    /** Cancellation has its own slot and never waits for queue/provider work or an old timer receipt. */
    fun cancelSleepTimer(expectedGeneration: String?) {
        startSleepTimerCommand(SleepTimerCommands.cancel, SleepTimerCommands.expectedArguments(expectedGeneration),
            replacePending = true)
    }

    fun retrySleepTimerPersistence(expectedGeneration: String?) {
        startSleepTimerCommand(SleepTimerCommands.retrySave, SleepTimerCommands.expectedArguments(expectedGeneration))
    }

    fun refreshSleepTimer() {
        startSleepTimerCommand(SleepTimerCommands.refresh, SleepTimerCommands.refreshArguments())
    }

    private fun startSleepTimerCommand(command: SessionCommand, arguments: Bundle, replacePending: Boolean = false,
        onAccepted: () -> Unit = {}) {
        val active = controller
        if (!isForeground || active == null || !active.isConnected) {
            publishUiState { it.copy(sleepTimerCommandIssue = SleepTimerCommandIssue.CONNECTION) }
            return
        }
        if (mediaOutput.busy || sleepTimerCommandJob?.isActive == true && !replacePending) {
            publishUiState { it.copy(sleepTimerCommandIssue = SleepTimerCommandIssue.BUSY) }
            return
        }
        retireSleepTimerCommand()
        val generation = sleepTimerCommandGeneration
        publishUiState { it.copy(sleepTimerCommandPending = true, sleepTimerCommandIssue = null) }
        val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                val result = awaitResult(active.sendCustomCommand(command, arguments))
                if (generation != sleepTimerCommandGeneration || controller !== active || !isForeground) return@launch
                capturePlayback()
                val issue = when {
                    result.resultCode == SessionResult.RESULT_SUCCESS -> null
                    result.resultCode == SessionError.ERROR_BAD_VALUE -> SleepTimerCommandIssue.INVALID_INPUT
                    PlaybackCommands.readFailureCode(result.extras) == "CONFLICT" -> SleepTimerCommandIssue.CONFLICT
                    PlaybackCommands.readFailureCode(result.extras) == "BUSY" -> SleepTimerCommandIssue.BUSY
                    else -> SleepTimerCommandIssue.FAILED
                }
                publishUiState { it.copy(sleepTimerCommandIssue = issue) }
                if (issue == null && _uiState.value.page == ProbePage.SLEEP_TIMER) onAccepted()
                updateProgressSampling()
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Exception) {
                if (generation == sleepTimerCommandGeneration && controller === active && isForeground) {
                    capturePlayback()
                    publishUiState { it.copy(sleepTimerCommandIssue = SleepTimerCommandIssue.FAILED) }
                }
            } finally {
                if (generation == sleepTimerCommandGeneration) {
                    sleepTimerCommandJob = null
                    publishUiState { it.copy(sleepTimerCommandPending = false) }
                }
            }
        }
        sleepTimerCommandJob = job
        job.start()
    }

    private fun retireSleepTimerCommand() {
        sleepTimerCommandGeneration += 1L
        sleepTimerCommandJob?.cancel()
        sleepTimerCommandJob = null
    }

    fun reconnectPlayback() {
        if (!isForeground || !windowFocused) return
        retireControllerConnection(connectionGeneration, requireRetry = false)
        if (retryControllerConnection()) mediaVolume.refresh()
    }

    /** The current Activity bridges actual resumed/focused/interactive/unlocked window visibility. */
    internal fun setWindowPresented(presented: Boolean) {
        if (windowPresented == presented) return
        windowPresented = presented
        inputFocusToken = UUID.randomUUID().toString()
        publishUiState { it.copy(inputFocusEpoch = inputFocusToken,
            nowPlayingScrollRequest = if (presented) it.nowPlayingScrollRequest else null) }
        playbackInput.contextChanged()
        updateVolumeVisibility()
        updateProgressSampling()
    }

    fun setWindowFocused(focused: Boolean) {
        if (windowFocused == focused) return
        windowFocused = focused
        inputFocusToken = UUID.randomUUID().toString()
        publishUiState { it.copy(inputFocusEpoch = inputFocusToken,
            nowPlayingScrollRequest = if (focused) it.nowPlayingScrollRequest else null) }
        playbackInput.invalidate()
        mediaVolume.invalidate()
        updateVolumeVisibility()
        updateProgressSampling()
    }

    private fun retirePageInputFocus() {
        playbackInputFocused = false
        rotaryInputFocused = false
        playbackListHasPriority = true
        inputFocusToken = UUID.randomUUID().toString()
        publishUiState { it.copy(inputFocusEpoch = inputFocusToken) }
        playbackInput.invalidate()
        mediaVolume.invalidate()
    }

    fun setPlaybackInputFocused(page: ProbePage, focused: Boolean, rotaryFocused: Boolean) {
        if (_uiState.value.page != page) return
        if (playbackInputFocused == focused && rotaryInputFocused == rotaryFocused) return
        playbackInputFocused = focused
        rotaryInputFocused = rotaryFocused
        inputFocusToken = UUID.randomUUID().toString()
        publishUiState { it.copy(inputFocusEpoch = inputFocusToken) }
        playbackInput.invalidate()
        mediaVolume.invalidate()
        if (focused) resumePendingVolumeReturn()
        updateVolumeVisibility()
        updateProgressSampling()
    }

    fun setPlaybackListPriority(page: ProbePage, priority: Boolean) {
        if (_uiState.value.page != page || playbackListHasPriority == priority) return
        playbackListHasPriority = priority
        synchronizePlaybackVolumeMode()
        playbackInput.contextChanged()
        mediaVolume.contextChanged()
        if (!priority) resumePendingVolumeReturn()
    }

    fun pickerCancelled() {
        publishUiState { state -> state.copy(notice = ProbeNotice.CANCELLED, fileIssue = null) }
    }

    fun noPicker(isTree: Boolean) {
        publishUiState { state ->
            state.copy(notice = if (isTree) ProbeNotice.NO_TREE_PICKER else ProbeNotice.NO_DOCUMENT_PICKER)
        }
    }

    fun permissionDenied(permanently: Boolean) {
        publishUiState { state ->
            state.copy(
                notice = ProbeNotice.PERMISSION_DENIED,
                fileIssue = null,
                needsPermissionSettings = permanently,
            )
        }
    }

    fun hasAudioPermission(): Boolean =
        getApplication<Application>().checkSelfPermission(audioPermission) == PackageManager.PERMISSION_GRANTED

    fun readMediaSample() {
        if (!hasAudioPermission()) {
            permissionDenied(permanently = false)
            return
        }
        showPage(ProbePage.MEDIA)
        startFileRead(
            operation = { files.mediaSample() },
            applyResult = { state, documents -> state.copy(mediaSample = documents, needsPermissionSettings = false) },
        )
    }

    fun readTreeSample(uri: Uri, flags: Int) {
        showPage(ProbePage.TREE)
        startFileRead(
            operation = { files.treeSample(uri, flags) },
            applyResult = { state, sample -> state.copy(treeSample = sample) },
        )
    }

    fun selectDocument(uri: Uri, flags: Int) = selectAudio(uri, grantUri = uri, flags = flags)

    fun selectMedia(document: ProbeDocument) = selectAudio(document.uri, usesMediaPermission = true)

    fun selectTreeAudio(document: ProbeDocument) {
        val sample = _uiState.value.treeSample ?: return
        selectAudio(document.uri, sample.treeUri, sample.grantFlags)
    }

    fun persistSelectedAccess() {
        val selected = _uiState.value.selectedAudio ?: return
        if (selected.access == ProbeAccess.MEDIA_PERMISSION) return
        startFileRead(
            operation = { files.persistReadAccess(selected.grantUri, selected.grantFlags) },
            applyResult = { state, access ->
                val current = state.selectedAudio
                if (current == null || current.mediaId != selected.mediaId) {
                    state
                } else {
                    state.copy(
                        selectedAudio = current.copy(access = access),
                        selectedQueueEntry = state.selectedQueueEntry?.withAccess(access),
                    )
                }
            },
        )
    }

    fun persistTreeAccess() {
        val sample = _uiState.value.treeSample ?: return
        startFileRead(
            operation = { files.persistReadAccess(sample.treeUri, sample.grantFlags) },
            applyResult = { state, access ->
                val currentSample = state.treeSample
                if (currentSample == null || currentSample.treeUri != sample.treeUri) {
                    state
                } else {
                    val selected = state.selectedAudio
                    state.copy(
                        treeSample = currentSample.copy(access = access),
                        selectedAudio = if (selected?.grantUri == sample.treeUri) selected.copy(access = access)
                        else selected,
                        selectedQueueEntry = if (selected?.grantUri == sample.treeUri) {
                            state.selectedQueueEntry?.withAccess(access)
                        } else {
                            state.selectedQueueEntry
                        },
                    )
                }
            },
        )
    }

    fun playSelection() {
        val activeController = controller ?: return
        val selected = _uiState.value.selectedQueueEntry
        if (_uiState.value.isReading || playbackCommandBusy || _uiState.value.playbackCommandPending || mediaOutput.busy) return
        if (selected != null && activeController.currentMediaItem?.mediaId != selected.queueEntryId) {
            val selectionGeneration = fileGeneration
            val selectionInputEpoch = inputFocusToken
            startQueueCommand(onAccepted = {
                val current = _uiState.value
                // The original Actions/window visit owns navigation; reentry cannot revive its receipt.
                if (inputFocusToken == selectionInputEpoch && windowFocused && windowPresented &&
                    fileGeneration == selectionGeneration && current.selectedQueueEntry?.queueEntryId == selected.queueEntryId &&
                    current.page == ProbePage.PLAYBACK_ACTIONS) {
                    publishUiState { it.copy(nowPlayingScrollRequest = UUID.randomUUID().toString()) }
                    showPage(ProbePage.PLAYBACK)
                }
            }) {
                val saved = queues.snapshot()
                // 发布后的音源失败重试当前实例；持久操作重放不会重新装载播放器。
                if (saved?.entryCount == 1L && saved.currentEntryId == selected.queueEntryId) {
                    PlaybackCommands.selectEntry to PlaybackCommands.selectionArguments(saved, selected.queueEntryId)
                } else {
                    PlaybackCommands.replaceLocal to PlaybackCommands.localArguments(
                        selected,
                        saved,
                        "selection:${UUID.randomUUID()}",
                    )
                }
            }
            return
        }
        resumeCurrent()
    }

    /** A delayed composition cannot consume a request after its actual route or window retires. */
    internal fun isNowPlayingScrollRequestCurrent(requestId: String): Boolean {
        val state = _uiState.value
        return isForeground && windowFocused && windowPresented &&
            state.page == ProbePage.PLAYBACK && state.nowPlayingScrollRequest == requestId
    }

    /** Transport resumes the current session item; another browsed document remains a separate choice. */
    fun resumeCurrent() {
        val activeController = controller ?: return
        if (!isForeground || playbackCommandBusy || _uiState.value.playbackCommandPending || mediaOutput.busy || activeController.currentMediaItem == null) return
        playbackInput.invalidate()
        try {
            publishUiState { state -> state.copy(queueIssue = null) }
            // 服务把恢复/尾部重播和本次播放意图作为同一命令；预先prepare/seek会异步抢占它。
            activeController.play()
        } catch (_: IllegalStateException) {
            publishUiState { state -> state.copy(notice = ProbeNotice.COMMAND_REJECTED) }
        }
        capturePlayback()
    }

    /** A settings test addresses the existing current item, never a different browsed document or queue selection. */
    internal suspend fun requestCurrentPlayback(expectedEntry: QueueEntry): Boolean =
        kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
            val active = controller ?: return@withContext false
            if (!isForeground || !active.isConnected || playbackCommandJob != null || mediaOutput.busy || _uiState.value.playbackCommandPending ||
                active.currentMediaItem?.mediaId != expectedEntry.queueEntryId || !active.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)) {
                return@withContext false
            }
            playbackInput.invalidate()
            try {
                publishUiState { it.copy(queueIssue = null) }
                active.play()
                capturePlayback()
                true
            } catch (_: IllegalStateException) {
                publishUiState { it.copy(notice = ProbeNotice.COMMAND_REJECTED) }
                false
            }
        }

    fun selectQueueEntry(snapshot: QueueSnapshot, entryId: String) {
        if (playbackCommandBusy || _uiState.value.playbackCommandPending || mediaOutput.busy) return
        publishUiState { state -> state.copy(selectedAudio = null, selectedQueueEntry = null) }
        showPage(ProbePage.PLAYBACK)
        startQueueCommand(PlaybackCommands.selectEntry) { PlaybackCommands.selectionArguments(snapshot, entryId) }
    }

    fun retryQueueRestore() = startQueueCommand(PlaybackCommands.retryRestore) { Bundle.EMPTY }

    fun confirmOutputAndPlay(token: String) {
        val state = _uiState.value
        if (!isForeground || !windowFocused || !windowPresented ||
            state.page !in setOf(ProbePage.PLAYBACK, ProbePage.PLAYBACK_ACTIONS) || state.outputSafety?.confirmationId != token) return
        val origin = inputFocusToken
        startQueueCommand(PlaybackOutputSafetyCommands.confirmAndPlay) {
            if (!windowFocused || !windowPresented || inputFocusToken != origin ||
                _uiState.value.page != state.page || _uiState.value.outputSafety?.confirmationId != token) {
                throw kotlinx.coroutines.CancellationException("Output confirmation retired")
            }
            PlaybackOutputSafetyCommands.arguments(token)
        }
    }

    private fun outputConfirmationContext(): OutputConfirmationClientContext {
        val state = _uiState.value
        val visible = (state.page == ProbePage.PLAYBACK || state.page == ProbePage.PLAYBACK_ACTIONS) &&
            canUsePage(state.page) && controller?.isConnected == true && !state.playbackCommandPending
        return OutputConfirmationClientContext(connectionGeneration,
            "${state.page.name}:$inputFocusToken".takeIf { visible }, state.outputSafety?.confirmationId != null)
    }

    fun playLibraryView(command: LibraryQueueCommand, mayNavigate: () -> Boolean) {
        val origin = _uiState.value.page
        val originInput = inputFocusToken
        val originPresentation = pageInputPresentation
        publishUiState { it.copy(selectedAudio = null, selectedQueueEntry = null) }
        startQueueCommand(onAccepted = {
            // Queue acceptance still settles its original future; only the retired visit loses navigation.
            if (inputFocusToken == originInput && canUsePage(origin) &&
                (originPresentation == null || pageInputPresentation === originPresentation && originPresentation.isCurrent) &&
                mayNavigate()) showPage(ProbePage.PLAYBACK)
        }) {
            PlaybackCommands.replaceLibraryView to PlaybackCommands.libraryArguments(command)
        }
    }

    /** Shares the existing UI command slot and controller; cancellation also reaches the service-owned ticket. */
    internal suspend fun submitOnlineQueue(command: OnlineQueueCommand): OnlineQueueSubmission =
        kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
            val active = controller
            if (active == null || !isForeground) return@withContext OnlineQueueSubmission(playbackIssue = QueuePlaybackIssue.SOURCE_UNAVAILABLE)
            if (playbackCommandJob != null || mediaOutput.busy) return@withContext OnlineQueueSubmission(catalogIssue = OnlineCatalogIssue.BUSY)
            val caller = checkNotNull(kotlinx.coroutines.currentCoroutineContext()[Job])
            playbackInput.invalidate()
            mediaVolume.invalidate()
            playbackCommandGeneration += 1L
            val generation = playbackCommandGeneration
            playbackCommandJob = caller
            publishUiState { it.copy(playbackCommandPending = true, queueIssue = null) }
            var acknowledged = false
            try {
                val result = awaitResult(active.sendCustomCommand(OnlineQueueCommands.play, OnlineQueueCommands.arguments(command)))
                if (generation != playbackCommandGeneration || controller !== active || !isForeground) {
                    throw kotlinx.coroutines.CancellationException("Online command presentation changed")
                }
                acknowledged = true
                capturePlayback()
                onlineQueueSubmission(result, command.operationId)
            } finally {
                if (!acknowledged) (getApplication<Application>() as MeloXApplication).onlineQueues.cancel(command.operationId)
                if (playbackCommandJob === caller) playbackCommandJob = null
                if (generation == playbackCommandGeneration) {
                    publishUiState { it.copy(playbackCommandPending = false) }
                    mediaVolume.contextChanged()
                }
            }
        }

    internal fun canStartRadio(): Boolean = canUsePage(ProbePage.RADIO) && controller?.isConnected == true &&
        !playbackCommandBusy && !mediaOutput.busy

    /** 电台使用原控制器和写命令槽；原operation ACK才可导航，发送后取消由原暂停意图处理。 */
    internal suspend fun submitRadioQueue(command: LibraryQueueCommand): QueuePlaybackIssue? =
        kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
            val active = controller
            if (active == null || !canUsePage(ProbePage.RADIO)) return@withContext QueuePlaybackIssue.SOURCE_UNAVAILABLE
            if (playbackCommandJob != null || mediaOutput.busy) return@withContext QueuePlaybackIssue.BUSY
            playbackInput.invalidate()
            mediaVolume.invalidate()
            playbackCommandGeneration += 1L
            val generation = playbackCommandGeneration
            val marker = Job()
            var dispatched = false
            playbackCommandJob = marker
            try {
                publishUiState { it.copy(playbackCommandPending = true, queueIssue = null) }
                mediaVolume.contextChanged()
                requireLocalStorageReady()
                currentCoroutineContext().ensureActive()
                if (generation != playbackCommandGeneration || controller !== active || !canUsePage(ProbePage.RADIO)) {
                    throw kotlinx.coroutines.CancellationException("Radio presentation retired")
                }
                val future = active.sendCustomCommand(PlaybackCommands.replaceLibraryView, PlaybackCommands.libraryArguments(command))
                dispatched = true
                val result = awaitRadioResult(future, marker)
                if (generation != playbackCommandGeneration || controller !== active || !canUsePage(ProbePage.RADIO)) {
                    throw kotlinx.coroutines.CancellationException("Radio result retired")
                }
                val issue = radioCommandResultIssue(result, command.operationId)
                publishUiState { it.copy(queueIssue = issue) }
                capturePlayback()
                issue
            } finally {
                // 未发送时没有远端结果要等；发送后的marker仅由原Future listener释放。
                if (!dispatched) finishRadioCommand(marker)
            }
        }

    private suspend fun awaitRadioResult(future: ListenableFuture<SessionResult>, marker: CompletableJob): SessionResult =
        suspendCancellableCoroutine { continuation ->
            future.addListener({
                val result: Result<SessionResult> = try { Result.success(future.get()) }
                catch (error: Exception) { Result.failure(error) }
                val settled: Result<SessionResult> = try {
                    finishRadioCommand(marker)
                    result
                }
                catch (error: Exception) { Result.failure(error) }
                if (continuation.isActive) continuation.resumeWith(settled)
            }, mainExecutor)
            // 调用方取消只退休ACK等待；原会话Future保持可观察，marker取消也不提前让出共同槽。
        }

    private fun finishRadioCommand(marker: CompletableJob) {
        if (playbackCommandJob !== marker) return
        playbackCommandJob = null
        marker.complete()
        try { publishUiState { it.copy(playbackCommandPending = false) } }
        finally {
            playbackInput.contextChanged()
            mediaVolume.contextChanged()
        }
    }

    fun playPlaylistView(command: PlaylistQueueCommand, onResult: (PlaylistUiIssue?) -> Unit) {
        if (controller == null || !isForeground) {
            onResult(PlaylistUiIssue.SOURCE_UNAVAILABLE)
            return
        }
        if (playbackCommandJob != null || pendingPlaylistCommand != null || mediaOutput.busy) {
            onResult(PlaylistUiIssue.BUSY)
            return
        }
        pendingPlaylistCommand = PendingPlaylistCommand(command.operationId, onResult)
        publishUiState { it.copy(selectedAudio = null, selectedQueueEntry = null) }
        startQueueCommand(
            onFailure = { code -> completePlaylistCommand(command.operationId, playlistCommandIssue(code)) },
            onResult = { result ->
                val issue = playlistCommandResultIssue(result, command.operationId)
                if (issue != null && result.resultCode == SessionResult.RESULT_SUCCESS) {
                    publishUiState { it.copy(queueIssue = QueuePlaybackIssue.SOURCE_CHANGED) }
                }
                // ACK先交给仍可见的意图所有者；导航后隐藏页面会丢弃该运行时草稿。
                if (completePlaylistCommand(command.operationId, issue) && issue == null) showPage(ProbePage.PLAYBACK)
            },
        ) {
            PlaybackCommands.playlistQueue to PlaybackCommands.playlistArguments(command)
        }
    }

    private fun completePlaylistCommand(operationId: String, issue: PlaylistUiIssue?): Boolean {
        val pending = pendingPlaylistCommand ?: return false
        if (pending.operationId != operationId) return false
        pendingPlaylistCommand = null
        pending.onResult(issue)
        return true
    }

    private fun rejectPlaylistCommand(issue: PlaylistUiIssue) {
        val pending = pendingPlaylistCommand ?: return
        completePlaylistCommand(pending.operationId, issue)
    }

    fun editQueue(request: QueueMutationRequest, onAccepted: () -> Unit) {
        startQueueCommand(onAccepted = { onAccepted() }) {
            PlaybackCommands.mutateQueue to PlaybackCommands.mutationArguments(request)
        }
    }

    /** 来源明确播放先提交原命令槽，再显示播放器状态；回执不重新导航。 */
    fun playSourcePreview(entry: QueueEntry) {
        val origin = _uiState.value.page
        val originInput = inputFocusToken
        val originPresentation = pageInputPresentation
        if (!canUsePage(origin)) return
        val expectedGeneration = playbackCommandGeneration + 1L
        startQueueCommand { temporaryEntryCommand(entry) }
        if (playbackCommandGeneration == expectedGeneration && inputFocusToken == originInput && canUsePage(origin) &&
            (originPresentation == null || pageInputPresentation === originPresentation && originPresentation.isCurrent)) {
            showPage(ProbePage.PLAYBACK)
        }
    }

    fun playTemporaryEntry(entry: QueueEntry) {
        val origin = _uiState.value.page
        val originInput = inputFocusToken
        val originPresentation = pageInputPresentation
        startQueueCommand(onAccepted = {
            if (inputFocusToken == originInput && canUsePage(origin) &&
                (originPresentation == null || pageInputPresentation === originPresentation && originPresentation.isCurrent)) {
                showPage(ProbePage.PLAYBACK)
            }
        }) { temporaryEntryCommand(entry) }
    }

    private suspend fun temporaryEntryCommand(entry: QueueEntry): Pair<SessionCommand, Bundle> =
        PlaybackCommands.replaceLocal to PlaybackCommands.localArguments(entry, queues.snapshot(), "preview:${UUID.randomUUID()}")

    fun previous() {
        if (playbackCommandBusy || mediaOutput.busy) return
        val active = controller ?: return
        playbackInput.invalidate()
        if (active.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)) active.seekToPreviousMediaItem()
        capturePlayback()
    }

    fun next() {
        if (playbackCommandBusy || mediaOutput.busy) return
        val active = controller ?: return
        playbackInput.invalidate()
        if (active.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)) active.seekToNextMediaItem()
        capturePlayback()
    }

    private fun startQueueCommand(command: SessionCommand, arguments: suspend () -> Bundle) =
        startQueueCommand { command to arguments() }

    private fun startQueueCommand(onAccepted: (SessionResult) -> Unit = {}, onFailure: (String) -> Unit = {},
        onResult: ((SessionResult) -> Unit)? = null, request: suspend () -> Pair<SessionCommand, Bundle>) {
        val active = controller
        if (active == null || !isForeground) {
            publishUiState { state -> state.copy(queueIssue = QueuePlaybackIssue.SOURCE_UNAVAILABLE) }
            onFailure("SOURCE_UNAVAILABLE")
            return
        }
        if (playbackCommandJob != null || mediaOutput.busy) {
            publishUiState { state -> state.copy(queueIssue = QueuePlaybackIssue.BUSY) }
            onFailure("BUSY")
            return
        }
        playbackInput.invalidate()
        mediaVolume.invalidate()
        playbackCommandGeneration += 1L
        val generation = playbackCommandGeneration
        publishUiState { state -> state.copy(playbackCommandPending = true, queueIssue = null) }
        mediaVolume.contextChanged()
        val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                requireLocalStorageReady()
                val (command, args) = request()
                if (generation != playbackCommandGeneration || controller !== active || !isForeground) return@launch
                val result = awaitResult(active.sendCustomCommand(command, args))
                if (generation != playbackCommandGeneration || controller !== active || !isForeground) return@launch
                // This refusal retains the service's output ticket, not a queue-recovery error.
                val outputConfirmationRejected = command == PlaybackOutputSafetyCommands.confirmAndPlay &&
                    result.resultCode == SessionError.ERROR_INVALID_STATE &&
                    PlaybackCommands.readFailureCode(result.extras) == "CONFLICT"
                publishUiState { state ->
                    state.copy(queueIssue = if (result.resultCode == SessionResult.RESULT_SUCCESS || outputConfirmationRejected) state.queueIssue else {
                        queueIssue(PlaybackCommands.readFailureCode(result.extras))
                    })
                }
                capturePlayback()
                if (onResult != null) onResult(result)
                else if (result.resultCode == SessionResult.RESULT_SUCCESS) onAccepted(result)
                else onFailure(PlaybackCommands.readFailureCode(result.extras) ?: "SOURCE_UNAVAILABLE")
            } catch (error: kotlinx.coroutines.CancellationException) {
                if (generation == playbackCommandGeneration) onFailure("CANCELLED")
                throw error
            } catch (error: BackupException) {
                if (generation == playbackCommandGeneration) {
                    val code = if (error.issue == BackupIssue.BUSY) "BUSY" else "RECOVERY_REQUIRED"
                    publishUiState { state -> state.copy(queueIssue = queueIssue(code)) }
                    onFailure(code)
                }
            } catch (error: FileOperationException) {
                if (generation == playbackCommandGeneration) {
                    publishUiState { state -> state.copy(queueIssue = queueIssue(error.issue.name)) }
                    onFailure(error.issue.name)
                }
            } catch (error: QueueStoreException) {
                if (generation == playbackCommandGeneration) {
                    publishUiState { state -> state.copy(queueIssue = queueIssue(error.issue.name)) }
                    onFailure(error.issue.name)
                }
            } catch (_: Exception) {
                if (generation == playbackCommandGeneration) {
                    publishUiState { state -> state.copy(queueIssue = QueuePlaybackIssue.SOURCE_UNAVAILABLE) }
                    onFailure("SOURCE_UNAVAILABLE")
                }
            } finally {
                if (generation == playbackCommandGeneration) {
                    publishUiState { state -> state.copy(playbackCommandPending = false) }
                    mediaVolume.contextChanged()
                    mediaVolume.sample()
                }
            }
        }
        playbackCommandJob = job
        job.invokeOnCompletion { if (playbackCommandJob === job) playbackCommandJob = null }
        job.start()
    }

    private suspend fun awaitResult(future: ListenableFuture<SessionResult>): SessionResult =
        suspendCancellableCoroutine { continuation ->
            future.addListener({
                if (continuation.isActive) {
                    try {
                        continuation.resumeWith(Result.success(future.get()))
                    } catch (error: Exception) {
                        continuation.resumeWith(Result.failure(error))
                    }
                }
            }, mainExecutor)
            continuation.invokeOnCancellation { future.cancel(false) }
        }

    fun pause() {
        rejectPlaylistCommand(PlaylistUiIssue.BUSY)
        playbackCommandGeneration += 1L
        playbackCommandJob?.cancel()
        playbackInput.invalidate()
        mediaVolume.invalidate()
        publishUiState { state ->
            state.copy(
                playbackCommandPending = false,
                notice = if (state.playbackCommandPending) ProbeNotice.CANCELLED else state.notice,
            )
        }
        try {
            // 已暂停的会话也接收暂停意图，阻止晚到的队列提交自动播放。
            controller?.pause()
        } catch (_: IllegalStateException) {
            publishUiState { state -> state.copy(notice = ProbeNotice.COMMAND_REJECTED) }
        }
        capturePlayback()
    }

    private fun playbackInputContext(): PlaybackPageInputContext {
        val state = _uiState.value
        return PlaybackPageInputContext(state.seekAuthority?.ownerId,
            inputFocusToken.takeIf { windowFocused && playbackInputFocused && !pageMotionBlocked },
            isForeground && windowFocused && !pageMotionBlocked,
            state.page == ProbePage.PLAYBACK && !pageMotionBlocked,
            (state.page == ProbePage.SEEK || state.page == ProbePage.HOME && windowPresented) && !pageMotionBlocked,
            playbackPendingForMediaVolume(state.playbackCommandPending || playbackCommandBusy || mediaOutput.busy, mediaVolume.busy, playbackInput.ownsRotaryVolume),
            state.playback.positionMs, state.playback.durationMs,
            state.inputControls, state.controlsStateKey, state.settingsRevision, playbackListHasPriority, rotaryInputFocused,
            if (state.inputControls.rotaryAction == RotaryAction.TRACK) queueNavigationContext().serviceOwnerId else null,
            volumeMode.token)
    }

    private fun playbackVolumeModeContext(): PlaybackVolumeModeContext {
        val state = _uiState.value
        val active = controller
        val extras = active?.sessionExtras
        val navigation = extras?.let(QueueNavigationSessionState::fromSessionExtras)
        val backend = extras?.let(PlaybackBackendState::fromSessionExtras)
        // Non-editable playback child controls retain page input focus and its admitted rotary scope.
        val available = isForeground && windowFocused && windowPresented && playbackInputFocused && !pageMotionBlocked &&
            state.page == ProbePage.PLAYBACK && !playbackListHasPriority && active?.isConnected == true &&
            navigation?.sessionId != null && backend?.actualBackend != null && backend.switching != true &&
            backend.generation == navigation.backendGeneration && !playbackCommandBusy
        val owner = if (available) "${connectionGeneration}:${navigation.sessionId}:${backend.generation}:${state.controlsStateKey}:${state.settingsRevision}" else null
        return PlaybackVolumeModeContext(owner, state.inputControls)
    }

    private fun volumeMotionScope(): VolumeMotionScope? {
        val state = _uiState.value
        val active = controller ?: return null
        if (state.page != ProbePage.PLAYBACK || !isForeground || !windowFocused || !windowPresented ||
            pageInputPresentation?.isCurrent == false ||
            !active.isConnected || state.playback.hasError || state.queueIssue != null || state.sessionQueueIssue != null ||
            state.startupRecoveryRequired || state.fileIssue != null || state.listeningIssue != null || state.isReading ||
            state.playbackCommandPending || playbackCommandBusy || state.outputSafety?.issue != null) return null
        val mediaId = state.playback.mediaId ?: return null
        if (active.currentMediaItem?.mediaId != mediaId) return null
        val backend = PlaybackBackendState.fromSessionExtras(active.sessionExtras) ?: return null
        val kind = backend.actualBackend ?: return null
        if (backend.switching || backend.issue != null || backend.speed.pending || backend.speed.issue != null) return null
        val route = PlaybackRouteSessionState.fromSessionExtras(active.sessionExtras) ?: return null
        return VolumeMotionScope(mediaId, connectionGeneration, kind, backend.generation, route,
            state.controlsStateKey, state.settingsRevision)
    }

    private fun retainPendingVolumeReturn(scope: VolumeMotionScope, intent: PlaybackVolumeMode.MotionIntent) {
        clearPendingVolumeReturn()
        if (pendingVolumeReturn != null) return
        if (volumeMode.motionIntentRemaining(intent) == null) return
        val waiting = PendingVolumeReturn(scope, intent)
        val deadline = Runnable { clearPendingVolumeReturn(waiting) }
        pendingVolumeReturn = waiting
        pendingVolumeReturnDeadline = deadline
        mutablePlaybackVolumeReturnPending.value = true
        // Synchronous display observers may close or replace the intention before scheduling.
        if (pendingVolumeReturn !== waiting || pendingVolumeReturnDeadline !== deadline) return
        val remaining = volumeMode.motionIntentRemaining(intent)
        if (remaining == null) {
            clearPendingVolumeReturn(waiting)
            return
        }
        if (!mainHandler.postDelayed(deadline, remaining)) clearPendingVolumeReturn(waiting)
    }

    /** Fresh focus admits a new owner only after the old input and READ have been invalidated. */
    private fun resumePendingVolumeReturn() {
        val waiting = currentPendingVolumeReturn() ?: return
        if (playbackVolumeModeContext().ownerId == null) return
        if (volumeMode.resumeAfterMotion(waiting.intent) || volumeMode.motionIntentRemaining(waiting.intent) == null)
            clearPendingVolumeReturn(waiting)
    }

    private fun currentPendingVolumeReturn(): PendingVolumeReturn? {
        val waiting = pendingVolumeReturn ?: return null
        if (pageMotionBlocked || waiting.scope != volumeMotionScope() || mediaVolume.state.value.readFailed ||
            volumeMode.motionIntentRemaining(waiting.intent) == null) {
            clearPendingVolumeReturn(waiting)
            return null
        }
        return waiting
    }

    private fun clearPendingVolumeReturn(expected: PendingVolumeReturn? = null) {
        if (expected != null && pendingVolumeReturn !== expected) return
        pendingVolumeReturnDeadline?.let(mainHandler::removeCallbacks)
        pendingVolumeReturnDeadline = null
        pendingVolumeReturn = null
        mutablePlaybackVolumeReturnPending.value = false
    }

    private fun synchronizePlaybackVolumeMode() {
        val context = playbackVolumeModeContext()
        if (context != lastObservedMediaVolumeContext) {
            lastObservedMediaVolumeContext = context
            lastObservedMediaVolume = null
        }
        volumeMode.contextChanged()
    }

    private fun onMediaVolumeObserved(snapshot: MediaVolumeSnapshot) {
        synchronizePlaybackVolumeMode()
        val previous = lastObservedMediaVolume
        lastObservedMediaVolume = snapshot.values.current
        if (lastObservedMediaVolumeContext?.ownerId != null && previous != null && previous != snapshot.values.current) volumeMode.keep()
    }

    private fun queueNavigationContext(): QueueNavigationClientContext {
        val state = _uiState.value
        val active = controller
        val navigation = active?.sessionExtras?.let(QueueNavigationSessionState::fromSessionExtras)
        val backend = active?.sessionExtras?.let(PlaybackBackendState::fromSessionExtras)
        val eligible = isForeground && windowFocused && playbackInputFocused && rotaryInputFocused && !pageMotionBlocked &&
            state.page == ProbePage.PLAYBACK && !playbackListHasPriority && active?.isConnected == true &&
            backend?.switching != true && backend?.generation == navigation?.backendGeneration &&
            !state.playbackCommandPending && !playbackCommandBusy && !mediaVolume.busy && !mediaOutput.busy
        val inputOwner = inputFocusToken.takeIf { eligible }
            ?.let { "$it:${state.controlsStateKey}:${state.settingsRevision}" }
        return QueueNavigationClientContext(connectionGeneration, navigation?.sessionId, navigation?.backendGeneration,
            inputOwner, eligible, state.inputControls)
    }

    private suspend fun acquireSeekBinding(): QueueSeekBinding? {
        val active = controller ?: return null
        if (!isForeground || playbackCommandBusy || pageMotionBlocked || !active.isConnected) return null
        val result = withTimeoutOrNull(INPUT_COMMAND_TIMEOUT_MS) {
            awaitResult(active.sendCustomCommand(PlaybackCommands.beginSeek, PlaybackCommands.beginSeekArguments()))
        } ?: return null
        if (controller !== active || !isForeground || pageMotionBlocked || result.resultCode != SessionResult.RESULT_SUCCESS) return null
        capturePlayback()
        return PlaybackCommands.readSeekBinding(result.extras).takeIf(::isSeekBindingCurrent)
    }

    /** Validate existing service extras; requesting another binding would replace the preview. */
    private fun isSeekBindingCurrent(binding: QueueSeekBinding): Boolean {
        val active = controller ?: return false
        val authority = QueueSeekSessionState.fromSessionExtras(active.sessionExtras) ?: return false
        val state = _uiState.value
        return isForeground && !playbackCommandBusy && !pageMotionBlocked && active.isConnected && authority.ownerId != null && authority.previewId == binding.previewId &&
            state.seekAuthority?.ownerId == authority.ownerId && state.playback.mediaId == binding.queueEntryId &&
            state.playback.durationMs == binding.durationMs && state.backend?.let {
                !it.switching && it.actualBackend != null && it.generation == binding.backendGeneration
            } == true
    }

    private suspend fun dispatchSeek(request: QueueSeekRequest): Boolean {
        val active = controller ?: return false
        if (!isSeekBindingCurrent(request.binding)) return false
        val generation = connectionGeneration
        val owner = QueueSeekSessionState.fromSessionExtras(active.sessionExtras)?.ownerId ?: return false
        val positionEpoch = seekPositionEpoch
        val settled = withTimeoutOrNull(INPUT_COMMAND_TIMEOUT_MS) {
            val result = awaitResult(active.sendCustomCommand(PlaybackCommands.seekQueue, PlaybackCommands.seekArguments(request)))
            if (result.resultCode != SessionResult.RESULT_SUCCESS || !isSeekReplyOwnerCurrent(active, generation, owner, request.binding)) return@withTimeoutOrNull false
            val receipt = PlaybackCommands.readSeekReceipt(result.extras)
            if (receipt.request != request) return@withTimeoutOrNull false
            // The original reply and its actual SEEK event share one deadline. Old controller
            // clocks cannot replace the preview; approximate seeks use their completed position.
            seekPositionChanges.first { change ->
                change != null && change.connectionGeneration == generation && change.epoch > positionEpoch &&
                    change.mediaId == request.binding.queueEntryId && change.positionMs == receipt.positionMs
            }
            if (!isSeekReplyOwnerCurrent(active, generation, owner, request.binding)) return@withTimeoutOrNull false
            capturePlayback()
            isSeekReplyOwnerCurrent(active, generation, owner, request.binding)
        } ?: return false
        return settled
    }

    private fun isSeekReplyOwnerCurrent(active: MediaController, generation: Long, owner: String, binding: QueueSeekBinding): Boolean {
        if (controller !== active || connectionGeneration != generation || !isForeground || pageMotionBlocked ||
            !active.isConnected || playbackCommandBusy) return false
        val extras = active.sessionExtras
        val backend = PlaybackBackendState.fromSessionExtras(extras) ?: return false
        return QueueSeekSessionState.fromSessionExtras(extras)?.ownerId == owner &&
            active.currentMediaItem?.mediaId == binding.queueEntryId && active.duration == binding.durationMs &&
            !backend.switching && backend.actualBackend != null && backend.generation == binding.backendGeneration
    }

    private fun outputSelectionContext(): OutputSelectionClientContext {
        val state = _uiState.value
        val active = controller
        val navigation = active?.sessionExtras?.let(QueueNavigationSessionState::fromSessionExtras)
        val backend = active?.sessionExtras?.let(PlaybackBackendState::fromSessionExtras)
        val eligible = canUsePage(ProbePage.OUTPUT) && active?.isConnected == true && backend?.switching != true &&
            backend?.generation == navigation?.backendGeneration && !state.playbackCommandPending && !playbackCommandBusy &&
            !state.sleepTimerCommandPending && !mediaVolume.busy && !playbackInput.busy
        return OutputSelectionClientContext(connectionGeneration, navigation?.sessionId, navigation?.backendGeneration,
            inputFocusToken.takeIf { eligible }, eligible)
    }

    private fun mediaVolumeContext(): MediaVolumeClientContext {
        val state = _uiState.value
        val active = controller
        // Parse the current controller extras at dispatch, even if its listener has not run yet.
        val extras = active?.sessionExtras
        val backend = extras?.let { PlaybackBackendState.fromSessionExtras(it) }
        val route = extras?.let { PlaybackRouteSessionState.fromSessionExtras(it) } ?: PlaybackRouteSessionState()
        val pageVisible = state.page in setOf(ProbePage.PLAYBACK, ProbePage.VOLUME) && !pageMotionBlocked
        val owner = inputFocusToken.takeIf { isForeground && windowFocused && playbackInputFocused && pageVisible }
            ?.let { "${state.page.name}:$it:${state.controlsStateKey}:${state.settingsRevision}:${volumeMode.token.takeIf { state.page == ProbePage.PLAYBACK }}" }
        return MediaVolumeClientContext(connectionGeneration, owner, backend?.generation, route,
            mediaVolumeInputAvailable(foreground = isForeground && !pageMotionBlocked, windowFocused = windowFocused,
                inputFocused = playbackInputFocused, pageVisible = pageVisible, connected = active?.isConnected == true,
                backendSwitching = backend?.switching == true, playbackPending = state.playbackCommandPending || playbackCommandBusy || mediaOutput.busy,
                inputBusy = playbackInput.busy, ownsRotaryVolume = playbackInput.ownsRotaryVolume))
    }

    private suspend fun applyRotaryVolume(step: RotaryStep): Boolean = mediaVolume.rotary(step)

    private suspend fun applyTemporaryRotaryVolume(step: RotaryStep, captured: PlaybackPageInputContext): Boolean {
        synchronizePlaybackVolumeMode()
        currentCoroutineContext().ensureActive()
        val actual = playbackInputContext()
        if (captured.temporaryVolumeModeToken == null || actual.temporaryVolumeModeToken != captured.temporaryVolumeModeToken ||
            actual.focusToken != captured.focusToken || actual.controlsStateKey != captured.controlsStateKey ||
            actual.settingsRevision != captured.settingsRevision || actual.controls != captured.controls ||
            !actual.foreground || !actual.mainVisible || !actual.rotaryFocused || actual.listHasPriority || actual.commandPending) return false
        val expected = mediaVolumeContext()
        val owner = "PLAYBACK:${captured.focusToken}:${captured.controlsStateKey}:${captured.settingsRevision}:${captured.temporaryVolumeModeToken}"
        if (!expected.eligible || expected.ownerId != owner) return false
        currentCoroutineContext().ensureActive()
        return mediaVolume.rotary(step, expected)
    }

    private fun updateVolumeVisibility() {
        if (isForeground && windowFocused && windowPresented && !pageMotionBlocked &&
            _uiState.value.page in setOf(ProbePage.PLAYBACK, ProbePage.VOLUME)) mediaVolume.onVisible()
        else mediaVolume.onHidden()
    }

    private fun onRotaryApplied(applied: RotaryAppliedStep, context: RotaryInputContext) {
        rotaryHaptics.onApplied(applied, context) { _uiState.value.inputControls.rotaryHaptics }
    }

    fun cancelFileRead() {
        fileGeneration += 1L
        fileJob?.cancel()
        fileJob = null
        publishUiState { state -> state.copy(isReading = false, notice = ProbeNotice.CANCELLED, fileIssue = null) }
    }

    private fun selectAudio(
        uri: Uri,
        grantUri: Uri = uri,
        flags: Int = 0,
        usesMediaPermission: Boolean = false,
    ) {
        publishUiState { it.copy(nowPlayingScrollRequest = null) }
        startFileRead(
            operation = { files.inspectAudio(uri, grantUri, flags, usesMediaPermission) },
            applyResult = { state, audio ->
                state.copy(selectedAudio = audio, selectedQueueEntry = audio.queueEntry(), page = ProbePage.PLAYBACK_ACTIONS)
            },
        )
    }

    private fun <T> startFileRead(
        operation: suspend () -> ProbeFileResult<T>,
        applyResult: (ProbeUiState, T) -> ProbeUiState,
    ) {
        fileGeneration += 1L
        val generation = fileGeneration
        fileJob?.cancel()
        publishUiState { state -> state.copy(isReading = true, notice = ProbeNotice.READING, fileIssue = null) }
        fileJob = viewModelScope.launch {
            try {
                val result = withTimeoutOrNull(FILE_CHECK_TIMEOUT_MS) {
                    requireLocalStorageReady()
                    operation()
                }
                if (generation != fileGeneration) return@launch
                if (result == null) {
                    publishUiState { state -> state.copy(isReading = false, notice = ProbeNotice.TIMEOUT) }
                    return@launch
                }
                val previousPage = _uiState.value.page
                publishUiState { state ->
                    when (result) {
                        is ProbeFileResult.Success -> applyResult(state, result.value).copy(
                            isReading = false,
                            notice = ProbeNotice.READY,
                        )
                        is ProbeFileResult.Failure -> state.copy(
                            isReading = false,
                            notice = null,
                            fileIssue = result.issue,
                        )
                    }
                }
                if (_uiState.value.page != previousPage) retirePageInputFocus()
                playbackInput.contextChanged()
                savedStateHandle[KEY_PAGE] = _uiState.value.page.name
                updateVolumeVisibility()
                updateProgressSampling()
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (failure: Exception) {
                if (generation == fileGeneration) {
                    val busy = (failure as? BackupException)?.issue == BackupIssue.BUSY ||
                        (failure as? FileOperationException)?.issue == FileOperationIssue.BUSY
                    publishUiState { state -> state.copy(isReading = false, notice = null,
                        fileIssue = if (busy) ProbeFileIssue.SOURCE_BUSY else ProbeFileIssue.SOURCE_UNAVAILABLE) }
                }
            }
        }
    }

    private fun refreshCapabilities() {
        val application = getApplication<Application>()
        val document = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*")
        val tree = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        publishUiState { state ->
            state.copy(
                hasDocumentPicker = document.resolveActivity(application.packageManager) != null,
                hasTreePicker = tree.resolveActivity(application.packageManager) != null,
            )
        }
    }

    private fun capturePlayback() {
        val activeController = controller ?: return
        val durationMs = activeController.duration.takeIf { duration -> duration != C.TIME_UNSET && duration > 0L }
        // 与库内字段上限一致，先截取再转换，避免超大标签扩大前台采样成本。
        val album = arrayOf(activeController.mediaMetadata.albumTitle,
            activeController.currentMediaItem?.mediaMetadata?.albumTitle).firstNotNullOfOrNull { value ->
            value?.let { field ->
                var end = minOf(field.length, 4096)
                if (end > 0 && end < field.length && Character.isHighSurrogate(field[end - 1]) &&
                    Character.isLowSurrogate(field[end])) end--
                field.subSequence(0, end).toString().takeIf(String::isNotBlank)
            }
        }
        val playback = ProbePlaybackState(
            isConnected = activeController.isConnected,
            hasMedia = activeController.currentMediaItem != null,
            mediaId = activeController.currentMediaItem?.mediaId,
            title = activeController.mediaMetadata.title?.toString(),
            isPlaying = activeController.isPlaying,
            playWhenReady = activeController.playWhenReady,
            playbackState = activeController.playbackState,
            positionMs = activeController.currentPosition.coerceAtLeast(0L),
            durationMs = durationMs,
            canSeek = durationMs != null && durationMs > 0L &&
                activeController.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM),
            hasError = activeController.playerError != null,
            hasPrevious = activeController.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM),
            hasNext = activeController.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM),
            artist = activeController.mediaMetadata.artist?.toString(),
            album = album,
        )
        val backendState = PlaybackBackendState.fromSessionExtras(activeController.sessionExtras)
        val startupRecoveryRequired = activeController.sessionExtras.getBoolean(PlaybackCommands.STARTUP_RECOVERY_REQUIRED)
        val sessionQueueIssue = PlaybackCommands.readSessionQueueIssue(activeController.sessionExtras)
        publishUiState { state ->
            state.copy(playback = playback, backend = backendState,
                startupRecoveryRequired = startupRecoveryRequired,
                sessionQueueIssue = sessionQueueIssue,
                outputSafety = PlaybackOutputSafetyState.fromSessionExtras(activeController.sessionExtras),
                seekAuthority = QueueSeekSessionState.fromSessionExtras(activeController.sessionExtras),
                sleepTimer = SleepTimerSessionState.fromSessionExtras(activeController.sessionExtras),
                sleepTimerElapsedMs = SystemClock.elapsedRealtime())
        }
        playbackInput.contextChanged()
        mediaVolume.contextChanged()
    }

    private fun updateProgressSampling() {
        progressJob?.cancel()
        progressJob = null
        if (!isForeground || !windowFocused || !windowPresented || pageMotionBlocked || controller == null) return
        val page = _uiState.value.page
        if (page !in setOf(ProbePage.HOME, ProbePage.PLAYBACK, ProbePage.SEEK, ProbePage.VOLUME, ProbePage.SLEEP_TIMER)) return
        if (page == ProbePage.HOME && (!windowPresented || !playbackInputFocused)) return
        progressJob = viewModelScope.launch {
            while (isActive) {
                capturePlayback()
                if (page != ProbePage.SLEEP_TIMER) {
                    if (page == ProbePage.VOLUME) mediaVolume.sample()
                    delay(PROGRESS_SAMPLE_INTERVAL_MS)
                }
                else {
                    val timer = _uiState.value.sleepTimer ?: break
                    val remaining = (timer.deadlineElapsedMs ?: break) - SystemClock.elapsedRealtime()
                    if (!timer.active || timer.waitingForTrackEnd || remaining <= 0L) break
                    // Only the visible timer page updates its minute bucket; hidden UI owns no ticker.
                    delay((remaining % 60_000L).takeIf { it > 0L } ?: 60_000L)
                }
            }
        }
    }

    override fun onCleared() {
        outputConfirmation.close()
        clearPendingVolumeReturn()
        lyricsSeekVisibility?.close()
        uiPresentation.close()
        onBackground()
        playbackInput.close()
        mediaOutput.close()
        mediaVolume.close()
        volumeMode.close()
        super.onCleared()
    }

    companion object {
        private const val KEY_PAGE = "navigation.page"
        private const val KEY_MENU_RETURN = "navigation.menuReturn"
        private const val KEY_CONTROL_RETURN = "navigation.controlReturn"
        private const val KEY_LYRICS_RETURN = "navigation.lyricsReturn"
        private const val KEY_SETTINGS_RETURN = "navigation.settingsReturn"
        private const val KEY_APPEARANCE_RETURN = "navigation.appearanceReturn"
        private const val KEY_DSP_RETURN = "navigation.dspReturn"
        private const val KEY_METING_RETURN = "navigation.metingReturn"
        private const val KEY_LYRICS_DISPLAY_RETURN = "navigation.lyricsDisplayReturn"
        private const val KEY_AUDIO_SETTINGS_RETURN = "navigation.audioSettingsReturn"
        private const val KEY_PLAYBACK_SETTINGS_RETURN = "navigation.playbackSettingsReturn"
        private const val KEY_CONTROLS_SETTINGS_RETURN = "navigation.controlsSettingsReturn"
        private const val KEY_FONTS_RETURN = "navigation.fontsReturn"
        private const val KEY_DETAILS_RETURN = "navigation.detailsReturn"
        private const val KEY_LIBRARY_RETURN = "navigation.libraryReturn"
        private const val KEY_PLAYLISTS_RETURN = "navigation.playlistsReturn"
        private const val KEY_TOOLS_RETURN = "navigation.toolsReturn"
        private const val KEY_QUEUE_RETURN = "navigation.queueReturn"
        private const val KEY_ONLINE_RETURN = "navigation.onlineReturn"
        private const val FILE_CHECK_TIMEOUT_MS = 8000L
        private const val PROGRESS_SAMPLE_INTERVAL_MS = 1000L
        private const val INPUT_COMMAND_TIMEOUT_MS = 12_000L
    }

    private data class PendingPlaylistCommand(val operationId: String, val onResult: (PlaylistUiIssue?) -> Unit)
    private data class SeekPositionChange(val connectionGeneration: Long, val epoch: Long, val mediaId: String?, val positionMs: Long)
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun playlistCommandResultIssue(result: SessionResult, operationId: String): PlaylistUiIssue? {
    return try {
        if (PlaybackCommands.readReceiptOperation(result.extras) != operationId) PlaylistUiIssue.SOURCE_CHANGED
        else if (result.resultCode == SessionResult.RESULT_SUCCESS) null
        else if (result.resultCode == SessionError.ERROR_BAD_VALUE) PlaylistUiIssue.INVALID_INPUT
        else {
            // A malformed issue on a matching receipt does not identify another operation.
            val code = try { PlaybackCommands.readFailureCode(result.extras) }
            catch (_: RuntimeException) { null }
            playlistCommandIssue(code)
        }
    } catch (_: RuntimeException) {
        PlaylistUiIssue.SOURCE_CHANGED
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun radioCommandResultIssue(result: SessionResult, operationId: String): QueuePlaybackIssue? = try {
    if (PlaybackCommands.readReceiptOperation(result.extras) != operationId) QueuePlaybackIssue.SOURCE_CHANGED
    else if (result.resultCode == SessionResult.RESULT_SUCCESS) null
    else queueIssue(PlaybackCommands.readFailureCode(result.extras))
} catch (_: RuntimeException) { QueuePlaybackIssue.SOURCE_CHANGED }

private fun playlistCommandIssue(code: String?): PlaylistUiIssue = when (code) {
    "INCOMPLETE" -> PlaylistUiIssue.INCOMPLETE_SCAN
    "REVISION_EXHAUSTED" -> PlaylistUiIssue.RECOVERY_REQUIRED
    "CANCELLED", "NOT_READY" -> PlaylistUiIssue.BUSY
    "PERMISSION_DENIED", "FILE_MISSING", "LOCATION_MISSING", "CLOSED", "OUTPUT_ERROR" -> PlaylistUiIssue.SOURCE_UNAVAILABLE
    else -> PlaylistUiIssue.entries.firstOrNull { it.name == code } ?: PlaylistUiIssue.SOURCE_UNAVAILABLE
}

private fun ProbeAudio.queueEntry(): QueueEntry = QueueEntry(
    queueEntryId = UUID.randomUUID().toString(),
    trackKey = TrackKey.newLocal(),
    originalOrder = 0L,
    playbackOrder = 0L,
    displayName = displayName,
    durationMs = durationMs,
    location = LocalLocationReference(
        locationId = UUID.randomUUID().toString(),
        uri = uri.toString(),
        grantUri = grantUri.toString(),
        grantFlags = grantFlags,
        access = localAccess(access),
    ),
)

private fun QueueEntry.withAccess(access: ProbeAccess): QueueEntry =
    copy(location = location?.copy(access = localAccess(access)))

private fun localAccess(access: ProbeAccess): LocalAccess = when (access) {
    ProbeAccess.TEMPORARY -> LocalAccess.TEMPORARY
    ProbeAccess.PERSISTED -> LocalAccess.PERSISTED
    ProbeAccess.MEDIA_PERMISSION -> LocalAccess.MEDIA_PERMISSION
    ProbeAccess.PERSISTENCE_REJECTED -> LocalAccess.PERSISTENCE_REJECTED
}

private fun queueIssue(name: String?): QueuePlaybackIssue =
    QueuePlaybackIssue.entries.firstOrNull { it.name == name } ?: QueuePlaybackIssue.SOURCE_UNAVAILABLE
