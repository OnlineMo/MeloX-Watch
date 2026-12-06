package io.github.onlinemo.meloxwatch.playback

import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionResult
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.google.common.util.concurrent.ListenableFuture
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.data.backup.BackupStartupState
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationsState
import io.github.onlinemo.meloxwatch.data.fileoperations.SqliteFileOperationJournal
import io.github.onlinemo.meloxwatch.data.library.LibraryException
import io.github.onlinemo.meloxwatch.data.library.LibraryIssue
import io.github.onlinemo.meloxwatch.data.local.fixtureAudioProvider
import io.github.onlinemo.meloxwatch.data.queue.QueueInputPage
import io.github.onlinemo.meloxwatch.data.queue.QueuePageSource
import io.github.onlinemo.meloxwatch.data.queue.QueueReplacementRequest
import io.github.onlinemo.meloxwatch.model.FrozenQueueView
import io.github.onlinemo.meloxwatch.model.LocalAccess
import io.github.onlinemo.meloxwatch.model.LocalLocationReference
import io.github.onlinemo.meloxwatch.model.QueueEntry
import io.github.onlinemo.meloxwatch.model.QueueMode
import io.github.onlinemo.meloxwatch.model.QueueRepeatMode
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.playback.dsp.ServiceDspSettingsOwner
import io.github.onlinemo.meloxwatch.playback.sleep.ServiceSleepTimer
import io.github.onlinemo.meloxwatch.ui.ProbeViewModel
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.util.ReflectionHelpers

/** 真实 App startup、Service callback 与 host 围栏；空队列不构成解码或设备播放证据。 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE, application = MeloXApplication::class)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ProbePlaybackStartupRecoveryTest {
    private lateinit var application: MeloXApplication
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val controllers = mutableListOf<MediaController>()
    private var serviceController: ServiceController<ProbePlaybackService>? = null

    /** Pause an actual admitted worker; releasing it executes the original journal operation once. */
    private class PausedJournalDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher() {
        private val pauseNext = AtomicBoolean(true)
        private var worker: Pair<CoroutineContext, Runnable>? = null
        val held = CompletableDeferred<Unit>()
        val executed = AtomicInteger()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            val counted = Runnable { executed.incrementAndGet(); block.run() }
            if (pauseNext.getAndSet(false)) {
                synchronized(this) { worker = context to counted }
                held.complete(Unit)
            } else delegate.dispatch(context, counted)
        }

        fun release() {
            val pending = synchronized(this) { worker.also { worker = null } } ?: return
            delegate.dispatch(pending.first, pending.second)
        }
    }

    @Before fun awaitActualApplicationStartup() = runBlocking {
        application = RuntimeEnvironment.getApplication() as MeloXApplication
        Shadows.shadowOf(application).grantPermissions(
            application.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
        )
        pumpUntil("application.backups.ready") { application.backups.startup.value !is BackupStartupState.Loading }
        assertTrue(application.backups.startup.value is BackupStartupState.Ready)
    }

    @After fun closeActualOwners() = runBlocking {
        try {
            controllers.forEach(MediaController::release)
            serviceController?.let { controller ->
                val service = controller.get()
                controller.destroy()
                val closing = field<Deferred<Unit>>(service, "closing")
                pumpUntil("cleanup.service") { closing.isCompleted }
                closing.await()
            }
            fromIo("cleanup.backups") { application.backups.closeForOwner() }
            fromIo("cleanup.fileJournal") { application.fileOperations.closeForOwner() }
        } finally {
            application.onTerminate()
            ioScope.cancel()
        }
    }

    @Test
    fun aLateControllerReadsTheCurrentLocalRestoreFailureWithoutReplayingItOrDiscardingTheQueue(): Unit = runBlocking {
        val audio = File(application.cacheDir, "restore-queue-fixture.audio").apply { writeBytes(byteArrayOf(1)) }
        val provider = fixtureAudioProvider("restore-queue-fixture", audio).apply { denied = true }
        val view = FrozenQueueView("restore-queue-fixture", 0L, 2L)
        val entries = (0L..1L).map { order ->
            QueueEntry("restore-instance-$order", TrackKey(TrackKey.LOCAL_PROVIDER, "restore-track"), order, order,
                displayName = "Restore fixture", durationMs = 3000L,
                location = LocalLocationReference("restore-location", "content://restore-queue-fixture/audio",
                    grantFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION, access = LocalAccess.TEMPORARY))
        }
        val saved = fromIo("queue.seed") {
            application.queues.replace(QueueReplacementRequest("restore-seed", null, 0L, view,
                mode = QueueMode(repeat = QueueRepeatMode.SINGLE, cycleLimit = 2), initialPositionMs = 1234L),
                QueuePageSource { offset, limit -> QueueInputPage(view, offset, entries.drop(offset.toInt()).take(limit)) }).snapshot
        }
        val service = createService()
        awaitInitialization(service)
        val session = field<MediaSession>(service, "mediaSession")
        val coordinator = field<QueuePlaybackCoordinator>(service, "coordinator")
        assertTrue(field<Boolean>(service, "initializationComplete"))
        assertFalse(session.sessionExtras.getBoolean(PlaybackCommands.STARTUP_RECOVERY_REQUIRED))
        assertEquals(QueuePlaybackIssue.PERMISSION_DENIED, coordinator.state.value.failure?.issue)
        assertNull(session.player.currentMediaItem)
        assertFalse(session.player.playWhenReady)
        assertEquals(saved, fromIo("queue.preserved") { application.queues.snapshot() })
        assertEquals(entries, fromIo("queue.completeRows") { application.queues.page(saved.generationId, 0L) })
        val readsAfterFailure = provider.queryReads to provider.audioReads

        // The failure predates this real connection; its current snapshot supplies the reason.
        val controller = connect(session)
        assertEquals(QueuePlaybackIssue.PERMISSION_DENIED, PlaybackCommands.readSessionQueueIssue(controller.sessionExtras))
        assertEquals(QueuePlaybackIssue.RECOVERY_REQUIRED, PlaybackCommands.readSessionQueueIssue(
            Bundle(controller.sessionExtras).apply { putInt(PlaybackCommands.SESSION_QUEUE_ISSUE, 1) }))
        val models = ViewModelStore()
        val model = ViewModelProvider(models, viewModelFactory {
            initializer { ProbeViewModel(application, SavedStateHandle()) }
        })[ProbeViewModel::class.java]
        try {
            // Bind the real ViewModel to the already connected session, avoiding another service.
            ReflectionHelpers.setField(model, "controller", controller)
            ReflectionHelpers.setField(model, "isForeground", true)
            ReflectionHelpers.callInstanceMethod<Void?>(model, "capturePlayback")
            assertEquals(QueuePlaybackIssue.PERMISSION_DENIED, model.uiState.value.sessionQueueIssue)
            assertNull(model.uiState.value.queueIssue)
            assertFalse(model.uiState.value.playback.hasMedia)
            assertEquals(readsAfterFailure, provider.queryReads to provider.audioReads)
            model.pickerCancelled()
            assertEquals(QueuePlaybackIssue.PERMISSION_DENIED, model.uiState.value.sessionQueueIssue)
            assertEquals(saved, fromIo("queue.cancelPreserved") { application.queues.snapshot() })

            // An explicit fixture queue edit permits a successful paused restore of an empty queue.
            val empty = FrozenQueueView("restore-explicit-empty", 0L, 0L)
            fromIo("queue.explicitEmpty") {
                application.queues.replace(QueueReplacementRequest("restore-clear", saved.generationId,
                    saved.queueRevision, empty, allowEmpty = true), QueuePageSource { offset, _ ->
                    QueueInputPage(empty, offset, emptyList())
                })
            }
            assertEquals(SessionResult.RESULT_SUCCESS, awaitFuture("queue.restoreAfterEdit",
                controller.sendCustomCommand(PlaybackCommands.retryRestore, Bundle.EMPTY)).resultCode)
            pumpUntil("controller.queueFailureCleared") {
                !controller.sessionExtras.containsKey(PlaybackCommands.SESSION_QUEUE_ISSUE)
            }
            ReflectionHelpers.callInstanceMethod<Void?>(model, "capturePlayback")
            assertNull(model.uiState.value.sessionQueueIssue)
            assertNull(PlaybackCommands.readSessionQueueIssue(controller.sessionExtras))
            assertNull(coordinator.state.value.failure)
            assertSame(session, field<MediaSession>(service, "mediaSession"))
            assertFalse(session.player.playWhenReady)
            assertEquals(readsAfterFailure, provider.queryReads to provider.audioReads)
        } finally { models.clear() }
    }

    @Test
    fun anUnavailableBackupGateCanRetryAllMissingServiceStagesOnTheSamePausedSession() = runBlocking {
        // 不伪造首个 Deferred：真实 startup 已完成，当前恢复状态独立失效。
        application.backupMutationBarrier.requireRecovery()
        assertTrue(application.filePlaybackHost.isReadBlocked())
        val service = createService()
        awaitInitialization(service)
        val session = field<MediaSession>(service, "mediaSession")
        val owner = field<ServicePlaybackOwner>(service, "playbackOwner")
        val timer = field<ServiceSleepTimer>(service, "sleepTimer")
        val dsp = field<ServiceDspSettingsOwner>(service, "dspSettingsOwner")
        val controller = connect(session)
        assertTrue(controller.sessionExtras.getBoolean(PlaybackCommands.STARTUP_RECOVERY_REQUIRED))
        assertFalse(field<Boolean>(service, "initializationComplete"))
        assertFalse(field<Boolean>(owner, "preferencesInitialized"))
        assertFalse(timer.state.value.initialized)
        assertFalse(controller.availableCommands.contains(Player.COMMAND_PLAY_PAUSE))
        assertFalse(session.player.playWhenReady)

        // 无 pending run 的显式恢复不关闭或重建既有 MediaSession。
        val recovered = fromIo("backup.retry") { application.backups.initializeStorage() }
        assertTrue(recovered is BackupStartupState.Ready && !recovered.recoveredPendingRun)
        assertSame(session, field<MediaSession>(service, "mediaSession"))
        assertTrue("file journal 尚未 loaded，恢复命令仍须能进入自己的读围栏",
            application.filePlaybackHost.isReadBlocked())
        val result = awaitFuture("retryRestore.first", controller.sendCustomCommand(PlaybackCommands.retryRestore, Bundle.EMPTY))
        assertEquals(SessionResult.RESULT_SUCCESS, result.resultCode)
        assertTrue(field<Boolean>(service, "initializationComplete"))
        assertTrue(field<Boolean>(owner, "preferencesInitialized"))
        assertTrue(timer.state.value.initialized)
        assertFalse(application.filePlaybackHost.isReadBlocked())
        pumpUntil("controller.startupRecoveryCleared") {
            !controller.sessionExtras.getBoolean(PlaybackCommands.STARTUP_RECOVERY_REQUIRED)
        }
        pumpUntil("controller.playCommands") { controller.availableCommands.contains(Player.COMMAND_PLAY_PAUSE) }
        assertSame(owner, field<ServicePlaybackOwner>(service, "playbackOwner"))
        assertSame(session, field<MediaSession>(service, "mediaSession"))
        assertFalse(session.player.playWhenReady)

        val timerLease = field<Any?>(timer, "lease")
        assertNotNull(timerLease)
        val dspObserver = field<Job>(dsp, "observer")
        val preferencesObserver = field<Job>(owner, "preferenceObserver")
        val startup = field<Any>(service, "playbackStartup")
        val bootId = field<String?>(startup, "bootId")
        val generation = owner.state.value.generation
        assertTrue(field<Boolean>(startup, "bootIdentityRead"))
        assertEquals(SessionResult.RESULT_SUCCESS,
            awaitFuture("retryRestore.idempotent", controller.sendCustomCommand(PlaybackCommands.retryRestore, Bundle.EMPTY)).resultCode)
        assertSame(timerLease, field<Any?>(timer, "lease"))
        assertSame(dspObserver, field<Job>(dsp, "observer"))
        assertSame(preferencesObserver, field<Job>(owner, "preferenceObserver"))
        assertEquals(bootId, field<String?>(startup, "bootId"))
        assertEquals(generation, owner.state.value.generation)
        assertSame(session, field<MediaSession>(service, "mediaSession"))
        assertFalse(session.player.playWhenReady)
        assertNull(field<Job?>(service, "activeCommand"))
    }

    @Test
    fun aReservedStartupAllocatesNothingAndTheSameServiceRebuildsOnlyAfterTheHostAllowsReads() = runBlocking {
        val controllerInfo = connectedControllerInfo()
        fromIo("fileJournal.prime") { application.fileOperations.assertPlaybackReadable() }
        val host = application.filePlaybackHost
        host.reserve()
        try {
            val service = createService()
            assertNull(field<MediaSession?>(service, "mediaSession"))
            assertNull(field<ServicePlaybackOwner?>(service, "playbackOwner"))
            assertNull(field<ServiceDspSettingsOwner?>(service, "dspSettingsOwner"))
            assertNull(field<ServiceSleepTimer?>(service, "sleepTimer"))
            assertTrue(field<Boolean>(service, "resourcesClosed"))
            assertNull(service.onGetSession(controllerInfo))
            assertTrue(host.isReadBlocked())
        } finally {
            host.leave()
        }
        val service = checkNotNull(serviceController).get()
        val session = service.onGetSession(controllerInfo)
        assertNotNull(session)
        awaitInitialization(service)
        val owner = field<ServicePlaybackOwner>(service, "playbackOwner")
        assertTrue(field<Boolean>(service, "initializationComplete"))
        assertFalse(field<Boolean>(service, "resourcesClosed"))
        assertTrue(host.allowsOwner(service))
        assertSame(session, service.onGetSession(controllerInfo))
        assertSame(owner, field<ServicePlaybackOwner>(service, "playbackOwner"))
        assertFalse(checkNotNull(session).player.playWhenReady)
    }

    @Test
    fun firstServiceStartupJoinsTheActualConcurrentJournalOpeningWithoutReloadQueue() = runBlocking {
        assertStartupWaitsForActualJournal(prime = false)
    }

    @Test
    fun firstServiceStartupWaitsForReadAdmissionWhileAnotherJournalRefreshOwnsTheChannel() = runBlocking {
        assertStartupWaitsForActualJournal(prime = true)
    }

    private suspend fun assertStartupWaitsForActualJournal(prime: Boolean) {
        if (prime) fromIo("fileJournal.prime") { application.fileOperations.initialize() }
        val io = application.localProviderIo
        val originalDispatcher = field<CoroutineDispatcher>(io, "dispatcher")
        val paused = PausedJournalDispatcher(originalDispatcher)
        ReflectionHelpers.setField(io, "dispatcher", paused)
        val opening = ioScope.async { application.fileOperations.initialize() }
        try {
            pumpUntil("fileJournal.workerHeld") { paused.held.isCompleted }
            val abandoned = ioScope.async(start = CoroutineStart.UNDISPATCHED) {
                application.fileOperations.assertPlaybackReadable()
            }
            val completed = CompletableDeferred<Throwable?>()
            abandoned.invokeOnCompletion { completed.complete(it) }
            val cancellation = CancellationException("Explicit startup read cancellation")
            abandoned.cancel(cancellation)
            pumpUntil("fileJournal.cancelledWaiter") { abandoned.isCompleted && completed.isCompleted }
            // Completion retains the original cause; await may copy it while recovering its stack.
            assertSame(cancellation, completed.await())
            try { abandoned.await(); throw AssertionError("The cancelled reader cannot complete") }
            catch (_: CancellationException) { Unit }
            assertFalse(opening.isCompleted)
            assertEquals(0, paused.executed.get())

            val service = createService()
            val session = field<MediaSession>(service, "mediaSession")
            val owner = field<ServicePlaybackOwner>(service, "playbackOwner")
            pumpUntil("fileJournal.serviceWaiting") { initializationStage() == "FILE_JOURNAL" }
            assertFalse(opening.isCompleted)
            assertFalse(field<Boolean>(service, "initializationComplete"))
            assertFalse(field<Job>(service, "initialization").isCompleted)
            assertFalse(session.player.playWhenReady)
            assertNull(session.player.currentMediaItem)

            paused.release()
            pumpUntil("fileJournal.originalOpening") { opening.isCompleted }
            assertEquals(FileOperationsState.Ready(false), opening.await())
            awaitInitialization(service)
            assertTrue(field<Boolean>(service, "initializationComplete"))
            assertFalse(application.filePlaybackHost.isReadBlocked())
            assertSame(session, field<MediaSession>(service, "mediaSession"))
            assertSame(owner, field<ServicePlaybackOwner>(service, "playbackOwner"))
            assertFalse(session.player.playWhenReady)
            assertNull(session.player.currentMediaItem)
            assertFalse(session.sessionExtras.getBoolean(PlaybackCommands.STARTUP_RECOVERY_REQUIRED))
        } finally {
            try {
                paused.release()
                pumpUntil("fileJournal.originalRetired") { opening.isCompleted }
                opening.await()
            } finally { ReflectionHelpers.setField(io, "dispatcher", originalDispatcher) }
        }
    }

    @Test
    fun aFailedConcurrentOpeningKeepsItsOriginalFailureAndThePlaybackWaiterDoesNotReopenIt() = runBlocking {
        val journalFile = File(application.noBackupFilesDir, SqliteFileOperationJournal.FILE_NAME)
        val connection = BundledSQLiteDriver().open(journalFile.absolutePath)
        try { connection.prepare("PRAGMA user_version=2").use { it.step() } }
        finally { connection.close() }
        val io = application.localProviderIo
        val originalDispatcher = field<CoroutineDispatcher>(io, "dispatcher")
        val paused = PausedJournalDispatcher(originalDispatcher)
        ReflectionHelpers.setField(io, "dispatcher", paused)
        val opening = ioScope.async { runCatching { application.fileOperations.initialize() } }
        var waiter: Deferred<Result<Unit>>? = null
        try {
            pumpUntil("fileJournal.failedWorkerHeld") { paused.held.isCompleted }
            waiter = ioScope.async(start = CoroutineStart.UNDISPATCHED) {
                runCatching { application.fileOperations.assertPlaybackReadable() }
            }
            assertFalse(opening.isCompleted)
            assertFalse(checkNotNull(waiter).isCompleted)
            paused.release()
            pumpUntil("fileJournal.failedOpening") { opening.isCompleted && checkNotNull(waiter).isCompleted }
            val original = checkNotNull(opening.await().exceptionOrNull())
            val rejected = checkNotNull(checkNotNull(waiter).await().exceptionOrNull()) as LibraryException
            assertEquals(LibraryIssue.RECOVERY_REQUIRED, rejected.issue)
            assertSame(original, rejected.cause)
            assertEquals(1, paused.executed.get())
            assertTrue(application.filePlaybackHost.isReadBlocked())
            assertTrue(application.fileOperations.state.value is FileOperationsState.Unavailable)
            assertTrue(journalFile.isFile)
        } finally {
            try {
                paused.release()
                pumpUntil("fileJournal.failedOwnersRetired") { opening.isCompleted && waiter?.isCompleted != false }
                opening.await()
                waiter?.await()
            } finally { ReflectionHelpers.setField(io, "dispatcher", originalDispatcher) }
        }
    }

    private fun createService(): ProbePlaybackService {
        check(serviceController == null)
        return Robolectric.buildService(ProbePlaybackService::class.java).create().also {
            serviceController = it
        }.get()
    }

    private suspend fun awaitInitialization(service: ProbePlaybackService) {
        val initialization = field<Job>(service, "initialization")
        pumpUntil("service.initialization") { initialization.isCompleted }
        initialization.join()
    }

    private suspend fun connect(session: MediaSession): MediaController =
        awaitFuture("controller.connect", MediaController.Builder(application, session.token).buildAsync()).also(controllers::add)

    /** 获取实际连接身份使用无原生资源的暂停门面，随后退出该 fixture 会话。 */
    private suspend fun connectedControllerInfo(): MediaSession.ControllerInfo {
        val player = QuarantinedPlaybackBackend(PlaybackEngineReleaseGuard())
        val session = MediaSession.Builder(application, player).build()
        try {
            val controller = connect(session)
            pumpUntil("fixture.controllerIdentity") { session.connectedControllers.isNotEmpty() }
            return session.connectedControllers.single().also { controller.release() }
        } finally {
            session.release()
            player.release()
        }
    }

    private suspend fun <T> fromIo(stage: String, action: suspend () -> T): T {
        val work = ioScope.async { action() }
        pumpUntil(stage) { work.isCompleted }
        return work.await()
    }

    private suspend fun <T> awaitFuture(stage: String, future: ListenableFuture<T>): T {
        pumpUntil(stage) { future.isDone }
        return future.get()
    }

    /** 原等待驱动和期限保持；完整输出标记区分控制器回执与实际初始化停点。 */
    private suspend fun pumpUntil(stage: String, complete: () -> Boolean) {
        reportWait(stage, "start")
        var observedInitialization = initializationStage()
        try {
            withTimeout(20_000L) {
                while (!complete()) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    val currentInitialization = initializationStage()
                    if (currentInitialization != observedInitialization) {
                        observedInitialization = currentInitialization
                        reportWait(stage, "initialization")
                    }
                    delay(1L)
                }
                Shadows.shadowOf(Looper.getMainLooper()).idle()
            }
            reportWait(stage, "end")
        } catch (timeout: TimeoutCancellationException) {
            val diagnostic = "MELOX_PROBE_TIMEOUT wait=$stage " + waitSnapshot()
            println(diagnostic)
            timeout.addSuppressed(IllegalStateException(diagnostic))
            throw timeout
        }
    }

    private fun initializationStage(): String {
        val service = serviceController?.get() ?: return "NO_SERVICE"
        val startup = field<Any?>(service, "playbackStartup") ?: return "NO_OWNER"
        return field(startup, "stage")
    }

    private fun jobState(job: Job?): String = if (job == null) "none" else
        "active:${job.isActive},completed:${job.isCompleted},cancelled:${job.isCancelled}"

    /** 只记录固定阶段、布尔状态与调度时间；诊断读取失败继续保留原等待异常。 */
    private fun waitSnapshot(): String = runCatching {
        val service = serviceController?.get()
        val initialization = service?.let { field<Job?>(it, "initialization") }
        val command = service?.let { field<Job?>(it, "activeCommand") }
        val completed = service?.let { field<Boolean>(it, "initializationComplete") }
        val preferences = application.preferences
        val preferencesBarrierMatches = field<Any?>(preferences, "backupBarrier") === application.backupMutationBarrier
        val nextMainTaskMs = Shadows.shadowOf(Looper.getMainLooper()).nextScheduledTaskTime.toMillis()
        "stage=${initializationStage()} initialization=${jobState(initialization)} command=${jobState(command)} " +
            "complete=$completed preferences=${preferences.state.value.javaClass.simpleName} " +
            "preferencesBarrierMatches=$preferencesBarrierMatches " +
            "backup=${application.backups.startup.value.javaClass.simpleName} " +
            "barrier=${application.backupMutationBarrier.state.value.name} " +
            "files=${application.fileOperations.state.value.javaClass.simpleName} " +
            "readBlocked=${application.filePlaybackHost.isReadBlocked()} " +
            "uptimeMs=${SystemClock.uptimeMillis()} nextMainTaskMs=$nextMainTaskMs"
    }.getOrElse { "snapshotUnavailable=${it.javaClass.simpleName}" }

    private fun reportWait(stage: String, event: String) {
        println("MELOX_PROBE_STAGE wait=$stage event=$event " + waitSnapshot())
    }

    private fun <T> field(owner: Any, name: String): T = ReflectionHelpers.getField(owner, name)
}
