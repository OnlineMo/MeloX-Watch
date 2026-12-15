package io.github.onlinemo.meloxwatch.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import io.github.onlinemo.meloxwatch.data.preferences.PreferencesState
import io.github.onlinemo.meloxwatch.data.preferences.UserPreferencesRepository
import io.github.onlinemo.meloxwatch.data.local.LocalProviderIo
import io.github.onlinemo.meloxwatch.model.PlaybackBackendKind
import io.github.onlinemo.meloxwatch.model.UserPreferences
import io.github.onlinemo.meloxwatch.playback.route.AndroidMusicVolume
import io.github.onlinemo.meloxwatch.playback.route.AndroidOutputSelectionDevices
import io.github.onlinemo.meloxwatch.playback.route.OutputSelectionBackend
import io.github.onlinemo.meloxwatch.playback.route.OutputSelectionReply
import io.github.onlinemo.meloxwatch.playback.route.OutputSelectionRequest
import io.github.onlinemo.meloxwatch.playback.route.ServiceOutputSelection
import io.github.onlinemo.meloxwatch.playback.route.AndroidPlaybackOutputDevices
import io.github.onlinemo.meloxwatch.playback.route.PlaybackOutputDevices
import io.github.onlinemo.meloxwatch.playback.route.PlaybackOutputKind
import io.github.onlinemo.meloxwatch.playback.route.ServicePlaybackOutputSafety
import io.github.onlinemo.meloxwatch.playback.route.MediaVolumeResult
import io.github.onlinemo.meloxwatch.playback.route.MediaVolumeSetRequest
import io.github.onlinemo.meloxwatch.playback.route.MusicVolumePort
import io.github.onlinemo.meloxwatch.playback.route.PlaybackAudioRoute
import io.github.onlinemo.meloxwatch.playback.route.PlaybackRouteSessionState
import io.github.onlinemo.meloxwatch.playback.route.RoutingRenderersFactory
import io.github.onlinemo.meloxwatch.playback.route.ServiceMediaVolume
import io.github.onlinemo.meloxwatch.playback.route.ServiceMediaVolumeIssue
import io.github.onlinemo.meloxwatch.playback.resources.PlaybackDataSources
import io.github.onlinemo.meloxwatch.playback.resources.metadata.BoundedExtractorsFactory
import io.github.onlinemo.meloxwatch.playback.resources.metadata.InputAudioFormatObservation
import io.github.onlinemo.meloxwatch.data.about.AppVersion
import io.github.onlinemo.meloxwatch.data.formats.AudioAbi
import io.github.onlinemo.meloxwatch.data.formats.AudioFormatEnvironment
import io.github.onlinemo.meloxwatch.data.formats.AudioFormatObservation
import io.github.onlinemo.meloxwatch.data.formats.AudioFormatObservationStage
import io.github.onlinemo.meloxwatch.data.formats.AudioOutputRoute
import io.github.onlinemo.meloxwatch.BuildConfig
import io.github.onlinemo.meloxwatch.playback.resources.NoAutomaticPlaybackLoadRetry
import io.github.onlinemo.meloxwatch.playback.resources.RuntimePlaybackResources
import io.github.onlinemo.meloxwatch.playback.dsp.DspRuntime
import io.github.onlinemo.meloxwatch.playback.dsp.DspRuntimeIssue
import java.util.concurrent.Executor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * 服务在主线程创建并持有唯一后端，每个内核 lease 绑定一份实际路由观察者。
 *
 * 切换先释放旧实例和观察者，再重建目标或回退后端；对外状态不携带原生对象或设备身份。
 */
@UnstableApi
internal class ServicePlaybackOwner(
    context: Context,
    private val scope: CoroutineScope,
    private val preferences: UserPreferencesRepository,
    private val localIo: LocalProviderIo,
    ensureForeground: () -> Boolean,
    private val onFailure: (PlaybackBackendIssue) -> Unit,
    private val releaseGuard: PlaybackEngineReleaseGuard = PlaybackEngineReleaseGuard.process,
    musicVolumePort: MusicVolumePort = AndroidMusicVolume(context.applicationContext),
    runtimeResources: RuntimePlaybackResources = RuntimePlaybackResources(),
    private val mayCreateBackend: () -> Boolean = { true },
    private val dspRuntime: DspRuntime = DspRuntime(),
    outputDevices: PlaybackOutputDevices = AndroidPlaybackOutputDevices(context.applicationContext, Handler(Looper.getMainLooper())),
    private val onFormatObservation: (AudioFormatObservation?) -> Unit = {},
) {
    private class Backend(
        val kind: PlaybackBackendKind,
        val player: Player,
        val operations: PlaybackBackendOperations,
        val releaseGuard: PlaybackEngineReleaseGuard,
        val releaseLease: PlaybackEngineReleaseGuard.Lease,
        val route: PlaybackAudioRoute,
        val media3: Media3PlaybackOperations? = null,
        val system: SystemMediaPlayerAdapter? = null,
        val awaitCueResources: suspend () -> Unit = {},
    ) {
        val outputMute = PlaybackOutputMute({ player.volume }, { player.volume = it })
        private val release = ScheduledPlaybackRelease(releaseGuard, releaseLease, player,
            closeOperations = { media3?.close() },
            afterNativeRelease = awaitCueResources,
            releasePlayer = { if (system != null) system.releaseOwnedPlayer() else player.release() })

        fun releaseLater(): Deferred<Unit> {
                // 路由收尾失败也不能跳过唯一的原生释放轮次。
            try { route.close() } finally { release.start() }
            return release.start()
        }

        suspend fun releaseAndAwait() = withContext(NonCancellable) {
            var failure: Throwable? = null
            try { route.close() } catch (error: Throwable) { failure = error }
            try { release.start().await() }
            catch (error: Throwable) {
                val first = failure
                if (first == null) failure = error else if (first !== error) first.addSuppressed(error)
            }
            failure?.let { throw it }
        }
    }

    private val applicationContext = context.applicationContext.also { checkMain() }
    private val dataSources = PlaybackDataSources(applicationContext, runtimeResources)
    private val routeHandler = Handler(Looper.getMainLooper())
    private val routeExecutor = Executor { command -> routeHandler.post(command) }
    private val _state = MutableStateFlow(PlaybackBackendState())
    val state = _state.asStateFlow()
    private val _routeState = MutableStateFlow(PlaybackRouteSessionState())
    val routeState = _routeState.asStateFlow()
    private val mediaVolume = ServiceMediaVolume(musicVolumePort, ::readCurrentRoute)
    private var quarantined: Backend? = null
    private val pausedBackend = QuarantinedPlaybackBackend(releaseGuard)
    private val outputSelectionDevices = AndroidOutputSelectionDevices(applicationContext)
    private val outputSelection: ServiceOutputSelection = ServiceOutputSelection(::outputSelectionBackend, outputSelectionDevices::read,
        pause = {
            userPause()
            coordinator?.pauseForInterruption()
            outputSafety.preferenceChanged()
        }, submit = { native, identity ->
            val backend = active
            if (backend == null || backend !== identity || !hasUsableBackend) false
            else {
                val device = native?.let { it as AudioDeviceInfo }
                val accepted = backend.system?.requestPreferredOutput(device) ?: backend.media3?.requestPreferredOutput(device) ?: false
                if (accepted) outputSafety.preferenceChanged(device?.id)
                accepted
            }
        })
    private val outputSafety: ServicePlaybackOutputSafety = ServicePlaybackOutputSafety(outputDevices, ::pauseForOutputSafety,
        onInventoryChanged = outputSelection::devicesChanged)
    val outputSafetyState get() = outputSafety.state
    private var theaterMode = false
    private var outputPolicyFailed = false
    private var active: Backend? = createInitialBackend()
    private var coordinator: QueuePlaybackCoordinator? = null
    private var listening: ServiceListeningObserver? = null
    private var observer: Player.Listener? = null
    private var speedObserver: Job? = null
    private var preferenceObserver: Job? = null
    private var gaplessObserver: Job? = null
    // An explicit retry and the preference observer must not freeze the same queue concurrently.
    private val preferenceTransactions = Mutex()
    private var closed = false
    private var closingBackends: List<Backend> = emptyList()
    private var closingPreferenceObserver: Job? = null
    private var preferencesInitialized = false
    private var currentFormatObservation: AudioFormatObservation? = null
    private val formatBuild = AppVersion(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong())
    private val formatApi = Build.VERSION.SDK_INT
    private val formatAbi = AudioAbi.fromAndroidAbi(Build.SUPPORTED_ABIS.firstOrNull())
    var currentPreferences: UserPreferences = UserPreferences()
        private set
    private val focus = try { PlaybackAudioFocusOwner(applicationContext,
        player = { active?.player },
        backendGeneration = { _state.value.generation },
        ensureForeground = ensureForeground,
        pauseQueue = { coordinator?.pauseForInterruption() },
        checkpoint = { coordinator?.requestCheckpoint() },
        resumeQueue = { coordinator?.playFromSession() },
        onFailure = ::report,
        onNoisy = outputSafety::noisy,
    ) } catch (error: Exception) {
        val failed = active
        active = null
        preserveFailure(error) { failed?.releaseLater() }
        throw error
    }

    init {
        checkMain()
        try {
            _state.value = _state.value.copy(actualBackend = active?.kind, generation = 1L)
            active?.let(::bindObserver)
        } catch (error: Exception) {
            preserveFailure(error, outputSafety::close)
            preserveFailure(error, focus::close)
            preserveFailure(error, ::unbindObserver)
            val failed = active
            active = null
            preserveFailure(error) { failed?.releaseLater() }
            throw error
        }
    }

    val initialPlayer: Player get() = active?.player ?: pausedBackend
    val initialOperations: PlaybackBackendOperations get() = active?.operations ?: pausedBackend
    val hasUsableBackend: Boolean get() = !closed && active != null && !_state.value.switching && !releaseGuard.hasUnconfirmedRelease()

    fun attach(queues: QueuePlaybackCoordinator, statistics: ServiceListeningObserver) {
        checkMain()
        check(coordinator == null && listening == null)
        coordinator = queues
        listening = statistics
        gaplessObserver = scope.launch(Dispatchers.Main.immediate) {
            queues.state.map { it.gapless }.distinctUntilChanged().collect { actual ->
                if (!closed) _state.value = _state.value.copy(gaplessAvailable = actual.available, gaplessIssue = actual.issue)
            }
        }
    }

    /** 会话seek使用协调器的绑定代次；内部焦点/监听代次不与它混用。 */
    fun sessionExtras(): Bundle {
        checkMain()
        val queues = checkNotNull(coordinator)
        return _state.value.copy(generation = queues.sessionBackendGeneration()).toSessionExtras().apply {
            putAll(currentRouteSessionState().toSessionExtras())
            putAll(outputSafety.state.value.toSessionExtras())
        }
    }

    /** 主线程新读当前路由、媒体流约束和读回路由；关闭后不再访问平台。 */
    fun readMediaVolume(): MediaVolumeResult {
        checkMain()
        return if (closed) unavailableMediaVolume() else mediaVolume.read()
    }

    /** 主线程绝对值绑定请求快照；平台调用中路由仍可能变化，writeAttempted 不表示可回滚已写音量。 */
    fun setMediaVolume(request: MediaVolumeSetRequest): MediaVolumeResult {
        checkMain()
        return if (closed) unavailableMediaVolume() else mediaVolume.setAbsolute(request)
    }

    /** 主线程按本次新读媒体流增减一格；暂停或路由未知时也不触发播放。 */
    fun adjustMediaVolume(delta: Int): MediaVolumeResult {
        checkMain()
        require(delta == -1 || delta == 1)
        return if (closed) unavailableMediaVolume() else mediaVolume.adjust(delta)
    }

    fun readOutputSelection(): OutputSelectionReply {
        checkMain()
        return outputSelection.read()
    }

    suspend fun requestOutputSelection(request: OutputSelectionRequest): OutputSelectionReply {
        checkMain()
        return outputSelection.request(request)
    }

    private fun outputSelectionBackend(): OutputSelectionBackend? {
        val backend = active ?: return null
        val queues = coordinator ?: return null
        if (!hasUsableBackend || queues.state.value.preparing) return null
        val session = queues.navigationSessionState()
        val sessionId = session.sessionId ?: return null
        val generation = session.backendGeneration ?: return null
        readCurrentRoute()
        if (active !== backend || !hasUsableBackend) return null
        return OutputSelectionBackend(backend, sessionId, generation,
            backend.media3 != null || Build.VERSION.SDK_INT >= 28, backend.route.cachedDeviceId())
    }

    suspend fun initializePreferences() {
        val saved = preferences.state.first { it !is PreferencesState.Loading }
        applyPreferences(snapshot(saved))
        preferencesInitialized = true
    }

    fun observePreferences() {
        checkMain()
        if (closed || preferenceObserver != null) return
        preferenceObserver = scope.launch(Dispatchers.Main.immediate) {
            preferences.state.collectLatest { saved ->
                if (saved !is PreferencesState.Loading) {
                    val value = snapshot(saved)
                    if (value != currentPreferences) applyPreferences(value)
                }
            }
        }
    }

    fun requestPlay(): Boolean {
        checkMain()
        if (!hasUsableBackend || outputPolicyFailed || !preferencesInitialized || !outputSafety.requestPlay()) return false
        val accepted = focus.requestPlay()
        if (accepted) _state.value = _state.value.copy(issue =
            if (active?.kind == currentPreferences.playbackBackend) null else PlaybackBackendIssue.SWITCH_FAILED)
        active?.let(::updateRouteGate)
        return accepted
    }

    fun setTheaterMode(value: Boolean): Boolean {
        checkMain()
        if (closed) return false
        theaterMode = value
        return try {
            active?.outputMute?.setMuted(value)
            outputPolicyFailed = false
            if (_state.value.issue == PlaybackBackendIssue.OUTPUT_POLICY_FAILED) {
                _state.value = _state.value.copy(issue = null)
            }
            true
        } catch (_: RuntimeException) {
            outputPolicyFailed = true
            userPause()
            coordinator?.pauseForInterruption()
            report(PlaybackBackendIssue.OUTPUT_POLICY_FAILED)
            false
        }
    }

    fun confirmOutput(token: String): Boolean {
        checkMain()
        if (!hasUsableBackend || !preferencesInitialized || coordinator?.state?.value?.preparing != false) return false
        return outputSafety.confirmOutput(token)
    }

    fun refreshPendingOutputConfirmation(token: String) {
        checkMain()
        if (hasUsableBackend && preferencesInitialized) outputSafety.refreshPendingConfirmation(token)
    }

    private fun pauseForOutputSafety() {
        if (closed) return
        try { userPause() } finally { coordinator?.pauseForInterruption() }
    }

    fun userPause() {
        checkMain()
        outputSafety.userPause()
        active?.route?.setPlaybackActive(false)
        refreshRouteState()
        focus.userPause()
    }

    fun userIntentChanged() {
        outputSafety.userIntentChanged()
        focus.cancelResumeIntent()
    }

    fun foregroundDenied() {
        userPause()
        coordinator?.pauseForInterruption()
        report(PlaybackBackendIssue.FOREGROUND_DENIED)
    }

    /** True means this retry handled backend recovery, including a guarded rejection. */
    suspend fun retryBackendIfNeeded(): Boolean = withContext(Dispatchers.Main.immediate) {
        preferenceTransactions.withLock {
            if (closed) return@withLock false
            if (blockedByPriorRelease()) {
                report(PlaybackBackendIssue.SWITCH_FAILED)
                return@withLock true
            }
            val needsBackend = active == null || active?.kind != currentPreferences.playbackBackend || active?.player?.playerError != null
            if (needsBackend) applyPreferencesLocked(currentPreferences, forceRetry = true)
            needsBackend
        }
    }

    fun close() {
        checkMain()
        if (closed) return
        closed = true
        closingPreferenceObserver = preferenceObserver
        preferenceObserver?.cancel()
        preferenceObserver = null
        gaplessObserver?.cancel()
        gaplessObserver = null
        val previous = active
        val retained = quarantined
        closingBackends = listOfNotNull(previous, retained).distinct()
        var failure: Exception? = null
        fun attempt(operation: () -> Unit) {
            try { operation() }
            catch (error: Exception) {
                val first = failure
                if (first == null) failure = error else if (first !== error) first.addSuppressed(error)
            }
        }
        attempt(outputSafety::close)
        attempt { previous?.route?.close() }
        if (retained !== previous) attempt { retained?.route?.close() }
        refreshRouteState()
        attempt(focus::close)
        attempt { previous?.player?.pause() }
        attempt(::unbindObserver)
        active = null
        quarantined = null
        attempt { previous?.releaseLater() }
        if (retained !== previous) attempt { retained?.releaseLater() }
        attempt(pausedBackend::release)
        attempt(dataSources::close)
        dspRuntime.unavailable(DspRuntimeIssue.CLOSED)
        publishFormatObservation(null)
        _state.value = _state.value.copy(actualBackend = null, switching = false, issue = PlaybackBackendIssue.CLOSED,
            gaplessAvailable = false, generation = _state.value.generation + 1L)
        failure?.let { throw it }
    }

    /** 等待实际调度的原生完成；门面标志或另一个 owner 不能清除此租约。 */
    suspend fun awaitClosed() = withContext(NonCancellable + Dispatchers.Main.immediate) {
        check(closed)
        var failure: Throwable? = null
        try { closingPreferenceObserver?.join() }
        catch (error: Throwable) { failure = error }
        for (backend in closingBackends) {
            try { backend.releaseAndAwait() }
            catch (error: Throwable) {
                val first = failure
                if (first == null) failure = error else if (first !== error) first.addSuppressed(error)
            }
        }
        if (releaseGuard.hasUnconfirmedRelease()) {
            val error = PlaybackReleaseUnconfirmedException()
            val first = failure
            if (first == null) failure = error else first.addSuppressed(error)
        }
        failure?.let { throw it }
    }

    private suspend fun applyPreferences(saved: UserPreferences) = withContext(Dispatchers.Main.immediate) {
        preferenceTransactions.withLock { applyPreferencesLocked(saved, forceRetry = false) }
    }

    private suspend fun applyPreferencesLocked(saved: UserPreferences, forceRetry: Boolean) {
        if (closed) return
        val backendRequestChanged = saved.playbackBackend != currentPreferences.playbackBackend
        currentPreferences = saved
        _state.value = _state.value.copy(requestedBackend = saved.playbackBackend,
            gaplessRequested = saved.gaplessPlayback,
            speed = _state.value.speed.copy(requestedTenths = saved.playbackSpeedTenths))
        focus.setManagementEnabled(saved.audioFocusManagement)
        coordinator?.refreshContinuousBoundary()
        if (quarantined != null || blockedByPriorRelease()) {
            report(PlaybackBackendIssue.SWITCH_FAILED)
            return
        }
        val previous = active
        if (previous != null && previous.kind != saved.playbackBackend && (backendRequestChanged || forceRetry) ||
            previous == null && (backendRequestChanged || forceRetry) ||
            previous?.player?.playerError != null && forceRetry) {
            switchBackend(saved)
        } else if (backendRequestChanged && previous?.kind == saved.playbackBackend) {
            _state.value = _state.value.copy(issue = null)
        }
        val current = active ?: return
        applySpeed(current, saved.playbackSpeedTenths)
    }

    private suspend fun applySpeed(backend: Backend, tenths: Int) {
        if (closed || active !== backend) return
        val platform = backend.system
        if (platform != null) {
            platform.requestSpeed(tenths)
            _state.value = _state.value.copy(speed = platform.speedState.value)
            return
        }
        val operations = checkNotNull(backend.media3)
        val current = backend.player.playbackParameters
        if (kotlin.math.abs(current.speed - tenths / 10f) < 0.001f && current.pitch == 1f) {
            _state.value = _state.value.copy(speed = PlaybackSpeedState(tenths, current.speed, current.pitch))
            return
        }
        _state.value = _state.value.copy(speed = PlaybackSpeedState(tenths, current.speed, current.pitch, pending = true))
        try {
            val actual = operations.applyPlaybackParameters(tenths)
            if (!closed && active === backend) _state.value = _state.value.copy(speed = actual)
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) {
            if (!closed && active === backend) _state.value = _state.value.copy(
                speed = _state.value.speed.copy(pending = false, issue = PlaybackBackendIssue.SPEED_UNSUPPORTED),
            )
        }
    }

    private suspend fun switchBackend(saved: UserPreferences) {
        val queues = checkNotNull(coordinator)
        val statistics = checkNotNull(listening)
        var checkpoint: QueueBackendCheckpoint? = null
        var unbound = false
        val previous = active
        val entryId = queues.state.value.snapshot?.currentEntryId
        previous?.route?.setPlaybackActive(false)
        _state.value = _state.value.copy(switching = true, issue = null)
        refreshRouteState()
        try {
            val frozen = queues.freezeForBackendSwitch()
            checkpoint = frozen
            currentCoroutineContext().ensureActive()
            focus.unbindBackend()
            // The queue invalidates its backend binding before any listener removal or refresh
            // can fail. Mark this stage first so cleanup also covers a partially completed unbind.
            unbound = true
            queues.unbindBackendForSwitch(frozen)
            statistics.unbindBackend()
            unbindObserver()
            active = null
            _state.value = _state.value.copy(actualBackend = null, gaplessAvailable = false,
                generation = _state.value.generation + 1L)
            try { previous?.releaseAndAwait() }
            catch (error: Exception) {
                quarantined = previous
                throw error
            }
            currentCoroutineContext().ensureActive()
            if (closed) throw CancellationException("Playback service closed")
            val replacement = createBackend(saved.playbackBackend, saved.playbackSpeedTenths)
            active = replacement
            _state.value = _state.value.copy(actualBackend = replacement.kind)
            bindObserver(replacement)
            replacement.player.pause()
            // Restoration is paused throughout. Bind before it consumes the opaque token so
            // every fallible player/listener operation can still use the same failure cleanup.
            statistics.bindBackend(replacement.player)
            queues.restoreAfterBackendSwitch(replacement.player, replacement.operations, frozen)
            _state.value = _state.value.copy(switching = false, issue = null)
        } catch (error: Exception) {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                if (!unbound) {
                    preserveFailure(error) { if (!closed) checkpoint?.let(queues::cancelBackendSwitch) }
                    _state.value = _state.value.copy(switching = false)
                } else {
                    releaseSwitchBinding(queues, statistics, checkNotNull(checkpoint), error)
                }
            }
            val frozen = checkpoint
            if (unbound && frozen != null && !closed) {
                if (error !is CancellationException && quarantined == null && previous != null && !releaseGuard.blocksCreation()) {
                    // One bounded rollback rebuilds the old kind only after both prior instances
                    // have been released. It rechecks sources and restores paused through the same
                    // token; the user's saved requested kind remains unchanged and visible.
                    var restored = false
                    try {
                        currentCoroutineContext().ensureActive()
                        val fallback = createBackend(previous.kind, saved.playbackSpeedTenths)
                        active = fallback
                        _state.value = _state.value.copy(actualBackend = fallback.kind)
                        bindObserver(fallback)
                        fallback.player.pause()
                        statistics.bindBackend(fallback.player)
                        queues.restoreAfterBackendSwitch(fallback.player, fallback.operations, frozen)
                        _state.value = _state.value.copy(switching = false)
                        restored = true
                    } catch (fallbackError: Exception) {
                        withContext(NonCancellable + Dispatchers.Main.immediate) {
                            releaseSwitchBinding(queues, statistics, frozen, fallbackError)
                            preserveFailure(fallbackError) {
                                if (!closed) queues.failBackendSwitch(frozen,
                                    QueuePlaybackFailure(QueuePlaybackIssue.OUTPUT_ERROR, entryId))
                            }
                            _state.value = _state.value.copy(switching = false)
                        }
                        if (fallbackError is CancellationException) throw fallbackError
                    }
                    // A successful restore has consumed the token. Notification failure must
                    // propagate without sending that token through a second cleanup attempt.
                    if (restored) {
                        report(PlaybackBackendIssue.SWITCH_FAILED)
                        return
                    }
                    if (!closed) report(PlaybackBackendIssue.SWITCH_FAILED)
                } else {
                    withContext(NonCancellable + Dispatchers.Main.immediate) {
                        preserveFailure(error) {
                            if (!closed) queues.failBackendSwitch(frozen,
                                QueuePlaybackFailure(QueuePlaybackIssue.OUTPUT_ERROR, entryId))
                        }
                        _state.value = _state.value.copy(switching = false)
                        if (!closed) report(PlaybackBackendIssue.SWITCH_FAILED)
                    }
                }
            } else if (!closed) report(PlaybackBackendIssue.SWITCH_FAILED)
            if (error is CancellationException) throw error
        }
    }

    private suspend fun releaseSwitchBinding(
        queues: QueuePlaybackCoordinator,
        statistics: ServiceListeningObserver,
        checkpoint: QueueBackendCheckpoint,
        failure: Exception,
    ) {
        preserveFailure(failure) { if (!closed) queues.unbindBackendForSwitch(checkpoint) }
        preserveFailure(failure, statistics::unbindBackend)
        preserveFailure(failure, ::unbindObserver)
        val failed = active
        active = null
        try { failed?.releaseAndAwait() }
        catch (cleanup: Exception) {
            quarantined = failed
            if (cleanup !== failure) failure.addSuppressed(cleanup)
        }
        _state.value = _state.value.copy(actualBackend = null, gaplessAvailable = false,
            generation = _state.value.generation + 1L)
    }

    private fun preserveFailure(failure: Exception, cleanup: () -> Unit) {
        try { cleanup() }
        catch (error: Exception) { if (error !== failure) failure.addSuppressed(error) }
    }

    private fun bindObserver(backend: Backend) {
        outputSafety.bindBackend(backend)
        if (backend.kind == PlaybackBackendKind.SYSTEM_MEDIA_PLAYER) dspRuntime.unavailable(DspRuntimeIssue.BACKEND_UNSUPPORTED)
        val generation = _state.value.generation
        val listener = object : Player.Listener {
            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                if (!isCurrent(backend, generation) || backend.system != null) return
                _state.value = _state.value.copy(speed = _state.value.speed.copy(
                    actualSpeed = playbackParameters.speed, actualPitch = playbackParameters.pitch,
                ))
            }
            override fun onPlayerError(error: PlaybackException) {
                if (isCurrent(backend, generation)) {
                    publishFormatObservation(null)
                    backend.route.setPlaybackActive(false)
                    refreshRouteState()
                    focus.userPause()
                    report(PlaybackBackendIssue.SOURCE_UNAVAILABLE)
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (!isCurrent(backend, generation)) return
                // 自然换曲可以不经过服务命令；复用原生轨道时仍需新来源票据隔离其排队监听回调。
                if (backend.media3 != null) backend.route.sourceChanged(keepSource = true)
                updateRouteGate(backend)
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (isCurrent(backend, generation)) {
                    updateRouteGate(backend)
                    updateFormatObservation(backend)
                }
            }
        }
        observer = listener
        backend.player.addListener(listener)
        updateRouteGate(backend)
        backend.system?.let { platform ->
            speedObserver = scope.launch(Dispatchers.Main.immediate) {
                platform.speedState.collect { speed ->
                    if (isCurrent(backend, generation)) _state.value = _state.value.copy(speed = speed)
                }
            }
        }
    }

    private fun unbindObserver() {
        publishFormatObservation(null)
        outputSafety.bindBackend(null)
        speedObserver?.cancel()
        speedObserver = null
        val previous = active
        val listener = observer
        observer = null
        if (previous != null && listener != null) previous.player.removeListener(listener)
    }

    private fun isCurrent(backend: Backend, generation: Long): Boolean = !closed && active === backend && _state.value.generation == generation

    private fun updateRouteGate(backend: Backend) {
        val playing = try { backend.player.isPlaying && backend.player.playerError == null }
        catch (_: RuntimeException) { false }
        backend.route.setPlaybackActive(active === backend && hasUsableBackend && playing)
        refreshRouteState()
    }

    private fun readCurrentRoute(): PlaybackRouteSessionState {
        checkMain()
        val backend = active
        if (backend == null || !hasUsableBackend) {
            backend?.route?.setPlaybackActive(false)
            refreshRouteState()
            return PlaybackRouteSessionState()
        }
        updateRouteGate(backend)
        val fresh = backend.route.read()
        val current = if (active === backend && hasUsableBackend) fresh else PlaybackRouteSessionState()
        _routeState.value = current
        return current
    }

    private fun currentRouteSessionState(): PlaybackRouteSessionState =
        if (hasUsableBackend) active?.route?.cachedState() ?: PlaybackRouteSessionState() else PlaybackRouteSessionState()

    private fun refreshRouteState() {
        checkMain()
        val backend = active
        val playing = hasUsableBackend && try { backend?.player?.isPlaying == true } catch (_: RuntimeException) { false }
        val observed = if (hasUsableBackend) backend?.route?.readSafetyObservation() else null
        val current = active === backend && hasUsableBackend
        _routeState.value = currentRouteSessionState()
        outputSafety.actualRouteChanged(observed?.deviceId.takeIf { current }, playing && current && observed?.confirmedInactive != true,
            observationFailed = current && observed?.failed == true,
            endOfStreamDraining = current && observed?.endOfStreamDraining == true,
            confirmedInactive = playing && current && observed?.confirmedInactive == true)
        if (current && backend != null) updateFormatObservation(backend)
    }

    private fun updateFormatObservation(backend: Backend) {
        if (!hasUsableBackend || active !== backend || backend.system != null || backend.player.playerError != null) {
            publishFormatObservation(null)
            return
        }
        val uri = backend.player.currentMediaItem?.localConfiguration?.uri?.takeIf { it.scheme == "content" }
            ?: run { publishFormatObservation(null); return }
        val groups = backend.player.currentTracks.groups
        if (groups.size > 64) { publishFormatObservation(null); return }
        var observation: InputAudioFormatObservation? = null
        for (group in groups) {
            if (group.type != C.TRACK_TYPE_AUDIO || group.length > 32) continue
            for (index in 0 until group.length) {
                if (!group.isTrackSelected(index)) continue
                val metadata = group.getTrackFormat(index).metadata ?: continue
                if (metadata.length() > 256) continue
                for (entry in 0 until metadata.length()) {
                    val found = metadata[entry] as? InputAudioFormatObservation ?: continue
                    if (found.forSource(uri) == null) continue
                    if (observation != null) { publishFormatObservation(null); return }
                    observation = found
                }
            }
        }
        val parameters = observation?.forSource(uri) ?: run { publishFormatObservation(null); return }
        val outputKind = outputSafety.actualOutputKind()
        val stage = if (backend.player.isPlaying && outputSafety.state.value.actualOutputKnown &&
            outputKind != PlaybackOutputKind.UNKNOWN)
            AudioFormatObservationStage.PLAYBACK_STATE_OBSERVED else AudioFormatObservationStage.EXTRACTED
        val route = if (stage == AudioFormatObservationStage.PLAYBACK_STATE_OBSERVED)
            AudioOutputRoute.valueOf(outputKind.name) else AudioOutputRoute.UNKNOWN
        publishFormatObservation(AudioFormatObservation(parameters,
            AudioFormatEnvironment(formatBuild, formatApi, formatAbi, backend.kind, route), stage))
    }

    private fun publishFormatObservation(observation: AudioFormatObservation?) {
        if (currentFormatObservation == observation) return
        currentFormatObservation = observation
        onFormatObservation(observation)
    }

    private fun unavailableMediaVolume() = MediaVolumeResult(null, ServiceMediaVolumeIssue.UNAVAILABLE)

    private fun blockedByPriorRelease(): Boolean = releaseGuard.hasUnconfirmedRelease() || active == null && releaseGuard.blocksCreation()

    private fun createInitialBackend(): Backend? = try {
        // A ready saved choice avoids allocating and releasing the default engine at startup.
        // Loading keeps the existing paused initialization path and never waits on the UI thread.
        val saved = when (val value = preferences.state.value) {
            is PreferencesState.Ready -> value.preferences
            is PreferencesState.Unavailable -> value.lastKnown
            PreferencesState.Loading -> null
        }
        createBackend(saved?.playbackBackend ?: PlaybackBackendKind.MEDIA3,
            saved?.playbackSpeedTenths ?: 10)
    } catch (_: Exception) {
        dspRuntime.unavailable(DspRuntimeIssue.CLOSED)
        // The process guard must yield an inspectable paused service, not an onCreate crash.
        _state.value = _state.value.copy(actualBackend = null, issue = PlaybackBackendIssue.SWITCH_FAILED)
        null
    }

    private fun createBackend(kind: PlaybackBackendKind, speedTenths: Int): Backend {
        if (!mayCreateBackend()) throw PlaybackReleaseUnconfirmedException()
        val lease = releaseGuard.acquire()
        val route = PlaybackAudioRoute(lease, releaseGuard, routeExecutor, ::refreshRouteState)
        return try {
            createLeasedBackend(kind, speedTenths, lease, route)
        } catch (error: Exception) {
            route.close()
            // If allocation failed before an owned instance could be released, its resources are
            // unknown. A configuration failure with confirmed cleanup has already cleared lease.
            if (releaseGuard.isRetained(lease) && !releaseGuard.releaseStarted(lease)) releaseGuard.quarantine(lease)
            throw error
        }
    }

    private fun createLeasedBackend(
        kind: PlaybackBackendKind,
        speedTenths: Int,
        lease: PlaybackEngineReleaseGuard.Lease,
        route: PlaybackAudioRoute,
    ): Backend = when (kind) {
        PlaybackBackendKind.SYSTEM_MEDIA_PLAYER -> {
            val platform = SystemMediaPlayerAdapter(applicationContext, localIo, scope, route, speedTenths, remoteSources = dataSources)
            val backend = Backend(kind, platform, platform, releaseGuard, lease, route, system = platform,
                awaitCueResources = { withTimeout(5000L) { dataSources.awaitCueRetirement() } })
            try {
                platform.initializePlatform()
                backend.outputMute.setMuted(theaterMode)
                outputPolicyFailed = false
                backend
            } catch (error: Exception) {
                try { backend.releaseLater() }
                catch (cleanup: Exception) {
                    quarantined = backend
                    error.addSuppressed(cleanup)
                }
                throw error
            }
        }
        PlaybackBackendKind.MEDIA3 -> {
            val renderers = RoutingRenderersFactory(applicationContext, route, dspRuntime)
                .setEnableAudioFloatOutput(false).setEnableAudioTrackPlaybackParams(false)
            val player = ExoPlayer.Builder(applicationContext).setRenderersFactory(renderers)
                .setLoadControl(DefaultLoadControl.Builder()
                    .setBufferDurationsMs(5_000, 15_000, 1_000, 2_000)
                    .setTargetBufferBytes(4 * 1024 * 1024)
                    .setPrioritizeTimeOverSizeThresholds(false)
                    .setBackBuffer(0, false).build())
                .setMediaSourceFactory(RollingQueueMediaSourceFactory(DefaultMediaSourceFactory(dataSources, BoundedExtractorsFactory())
                    .setLoadErrorHandlingPolicy(NoAutomaticPlaybackLoadRetry())))
                .setReleaseTimeoutMs(1500L).build()
            val routedPlayer = RoutingPlaybackPlayer(player, route)
            val operations = Media3PlaybackOperations(routedPlayer, rollingQueueTailsEnabled = true)
            val backend = Backend(kind, routedPlayer, operations, releaseGuard, lease, route, media3 = operations,
                awaitCueResources = { withTimeout(5000L) { dataSources.awaitCueRetirement() } })
            try {
                player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), false)
                player.setHandleAudioBecomingNoisy(false)
                player.setWakeMode(C.WAKE_MODE_LOCAL)
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setAudioOffloadPreferences(TrackSelectionParameters.AudioOffloadPreferences.Builder()
                        .setAudioOffloadMode(TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED).build()).build()
                backend.outputMute.setMuted(theaterMode)
                outputPolicyFailed = false
                backend
            } catch (error: Exception) {
                try { backend.releaseLater() }
                catch (cleanup: Exception) {
                    quarantined = backend
                    error.addSuppressed(cleanup)
                }
                throw error
            }
        }
    }

    private fun snapshot(state: PreferencesState): UserPreferences = when (state) {
        is PreferencesState.Ready -> state.preferences
        is PreferencesState.Unavailable -> state.lastKnown ?: currentPreferences
        PreferencesState.Loading -> currentPreferences
    }

    private fun report(issue: PlaybackBackendIssue) {
        if (closed) return
        _state.value = _state.value.copy(issue = issue)
        onFailure(issue)
    }

    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper())
}
