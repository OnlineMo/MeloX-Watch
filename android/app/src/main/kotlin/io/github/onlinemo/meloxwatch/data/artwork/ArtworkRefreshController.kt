package io.github.onlinemo.meloxwatch.data.artwork

import io.github.onlinemo.meloxwatch.data.library.LocalReadDescriptor
import io.github.onlinemo.meloxwatch.data.library.LibraryCursor
import io.github.onlinemo.meloxwatch.data.library.LibraryException
import io.github.onlinemo.meloxwatch.data.library.LibraryIssue
import io.github.onlinemo.meloxwatch.data.library.LibraryLimits
import io.github.onlinemo.meloxwatch.data.library.LibraryQuery
import io.github.onlinemo.meloxwatch.data.library.LibrarySort
import io.github.onlinemo.meloxwatch.data.library.LibraryViewToken
import io.github.onlinemo.meloxwatch.data.library.LocalLibraryRepository
import io.github.onlinemo.meloxwatch.data.local.LocalProviderIo
import io.github.onlinemo.meloxwatch.data.local.SourceReadException
import io.github.onlinemo.meloxwatch.data.local.SourceReadIssue
import io.github.onlinemo.meloxwatch.model.ArtworkReadPath
import io.github.onlinemo.meloxwatch.model.CoverRefreshScope
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

data class ArtworkRefreshRequest(
    val refreshId: String,
    val targets: List<LocalReadDescriptor>,
    val path: ArtworkReadPath,
    val targetPx: Int,
    val view: LibraryViewToken? = null,
    val scope: CoverRefreshScope = CoverRefreshScope.CURRENT,
) {
    val total: Long get() = view?.totalCount ?: targets.size.toLong()
}
enum class ArtworkRefreshPhase { RUNNING, STOPPING, COMPLETED, CANCELLED, PAUSED_BACKGROUND, FAILED }
data class ArtworkRefreshState(
    val refreshId: String,
    val phase: ArtworkRefreshPhase,
    val total: Long,
    val processed: Long = 0,
    val updated: Long = 0,
    val missing: Long = 0,
    val failed: Long = 0,
    val issue: ArtworkIssue? = null,
)

/** Confirmation freezes one range; database windows and the artwork gate bound actual extraction. */
class ArtworkRefreshController(
    private val artwork: LocalArtworkRepository,
    private val io: LocalProviderIo,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val library: LocalLibraryRepository? = null,
    private val validateRead: suspend (LocalReadDescriptor) -> LocalReadDescriptor = { it },
) {
    private val lock = Any()
    private val startLock = Mutex()
    private var preview: ArtworkRefreshRequest? = null
    private var active: Active? = null
    @Volatile private var backgrounded = false
    private val mutableState = MutableStateFlow<ArtworkRefreshState?>(null)
    val state: StateFlow<ArtworkRefreshState?> = mutableState.asStateFlow()

    fun prepareVisible(targets: List<LocalReadDescriptor>, path: ArtworkReadPath, targetPx: Int = 96): ArtworkRefreshRequest {
        if (targets.isEmpty() || targets.size > ArtworkLimits.VISIBLE_REFRESH_ITEMS || targetPx !in 1..ArtworkLimits.OUTPUT_EDGE) {
            throw ArtworkException(ArtworkIssue.INVALID_IMAGE)
        }
        val frozen = targets.distinctBy { artworkKey(it, path, targetPx) }.toList()
        val request = ArtworkRefreshRequest(UUID.randomUUID().toString(), frozen, path, targetPx)
        synchronized(lock) {
            if (active != null || preview?.view != null) throw ArtworkException(ArtworkIssue.BUSY)
            preview = request
        }
        return request
    }

    /** A separate UI lease keeps refresh independent of the browsing and queue producers. */
    suspend fun prepareRange(query: LibraryQuery, sort: LibrarySort, refreshScope: CoverRefreshScope,
        path: ArtworkReadPath, targetPx: Int = 96): ArtworkRefreshRequest {
        val catalog = library ?: throw ArtworkException(ArtworkIssue.SOURCE_UNAVAILABLE)
        if (targetPx !in 1..ArtworkLimits.OUTPUT_EDGE) throw ArtworkException(ArtworkIssue.INVALID_IMAGE)
        if (!startLock.tryLock()) throw ArtworkException(ArtworkIssue.BUSY)
        var held: LibraryViewToken? = null
        try {
            synchronized(lock) {
                if (active != null || preview != null || backgrounded) throw ArtworkException(ArtworkIssue.BUSY)
            }
            val frozen = catalog.openView(query, sort)
            held = frozen
            currentCoroutineContext().ensureActive()
            if (frozen.totalCount == 0L) throw LibraryException(LibraryIssue.INVALID_INPUT)
            val request = ArtworkRefreshRequest(UUID.randomUUID().toString(), emptyList(), path, targetPx,
                frozen, refreshScope)
            synchronized(lock) {
                if (active != null || preview != null || backgrounded) throw ArtworkException(ArtworkIssue.BUSY)
                preview = request
            }
            held = null
            return request
        } finally {
            try { held?.let { withContext(NonCancellable) { catalog.closeView(it.viewId) } } }
            finally { startLock.unlock() }
        }
    }

    suspend fun discardPreview(refreshId: String? = null) {
        val retired = synchronized(lock) {
            preview?.takeIf { refreshId == null || it.refreshId == refreshId }?.also { preview = null }
        } ?: return
        closeRange(retired)
    }

    suspend fun start(confirmed: ArtworkRefreshRequest): String {
        if (!startLock.tryLock()) throw ArtworkException(ArtworkIssue.BUSY)
        try {
            confirmed.view?.let { (library ?: throw ArtworkException(ArtworkIssue.SOURCE_UNAVAILABLE)).validateView(it) }
            val task = synchronized(lock) {
                active?.let { if (it.request.refreshId == confirmed.refreshId) return it.request.refreshId else throw ArtworkException(ArtworkIssue.BUSY) }
                if (preview != confirmed || backgrounded) throw ArtworkException(ArtworkIssue.BUSY)
                preview = null
                Active(confirmed).also { task ->
                    task.job = scope.launch(start = CoroutineStart.LAZY) { task.entered.set(true); run(task) }
                    active = task
                }
            }
            task.job.invokeOnCompletion {
                if (!task.entered.get()) {
                    scope.launch(NonCancellable) {
                        var result = ArtworkRefreshState(confirmed.refreshId,
                            if (backgrounded) ArtworkRefreshPhase.PAUSED_BACKGROUND else task.terminal, confirmed.total)
                        try { closeRange(confirmed) }
                        catch (_: Exception) { result = result.copy(phase = ArtworkRefreshPhase.FAILED, issue = ArtworkIssue.CACHE_UNAVAILABLE) }
                        publish(task, result)
                        synchronized(lock) { if (active === task) active = null }
                    }
                }
            }
            publish(task, ArtworkRefreshState(confirmed.refreshId, ArtworkRefreshPhase.RUNNING, confirmed.total))
            task.job.start()
            return confirmed.refreshId
        } finally { startLock.unlock() }
    }

    suspend fun cancel(refreshId: String) {
        val task = synchronized(lock) { active?.takeIf { it.request.refreshId == refreshId } } ?: return
        if (!task.stopping.compareAndSet(false, true)) return
        stopAccepted(task, ArtworkRefreshPhase.CANCELLED)
    }

    fun onForeground() { backgrounded = false }
    fun onBackground() {
        backgrounded = true
        val task = synchronized(lock) { active } ?: return
        if (!task.stopping.compareAndSet(false, true)) return
        scope.launch { stopAccepted(task, ArtworkRefreshPhase.PAUSED_BACKGROUND) }
    }

    private fun stopAccepted(task: Active, terminal: ArtworkRefreshPhase) {
        task.terminal = terminal
        publish(task, (mutableState.value ?: ArtworkRefreshState(task.request.refreshId, ArtworkRefreshPhase.RUNNING,
            task.request.total)).copy(phase = ArtworkRefreshPhase.STOPPING))
        task.job.cancel(CancellationException("Artwork refresh stopped"))
    }

    private suspend fun run(task: Active) {
        val request = task.request
        var state = ArtworkRefreshState(request.refreshId, ArtworkRefreshPhase.RUNNING, request.total)
        suspend fun refreshTarget(resolve: suspend () -> LocalReadDescriptor) {
            currentCoroutineContext().ensureActive()
            if (backgrounded || task.stopping.get()) throw CancellationException("Artwork refresh hidden")
            try {
                val lease = artwork.acquire(validateRead(resolve()), request.path, request.targetPx, ArtworkPriority.REFRESH, refresh = true)
                lease?.close()
                state = if (lease == null) state.copy(processed = state.processed + 1, missing = state.missing + 1)
                    else state.copy(processed = state.processed + 1, updated = state.updated + 1)
            } catch (error: ArtworkException) {
                state = state.copy(processed = state.processed + 1, failed = state.failed + 1, issue = error.issue)
            } catch (error: SourceReadException) {
                val issue = if (error.issue in setOf(SourceReadIssue.PERMISSION_DENIED, SourceReadIssue.PERMISSION_REVOKED))
                    ArtworkIssue.PERMISSION_DENIED else ArtworkIssue.SOURCE_UNAVAILABLE
                state = state.copy(processed = state.processed + 1, failed = state.failed + 1, issue = issue)
            } catch (error: LibraryException) {
                val issue = if (error.issue == LibraryIssue.PERMISSION_REVOKED) ArtworkIssue.PERMISSION_DENIED else ArtworkIssue.SOURCE_UNAVAILABLE
                state = state.copy(processed = state.processed + 1, failed = state.failed + 1, issue = issue)
            }
            publish(task, state)
        }
        try {
            val frozen = request.view
            if (frozen == null) {
                for (target in request.targets) refreshTarget { target }
            } else {
                val catalog = checkNotNull(library)
                var cursor: LibraryCursor? = null
                do {
                    currentCoroutineContext().ensureActive()
                    if (backgrounded || task.stopping.get()) throw CancellationException("Artwork refresh hidden")
                    val page = catalog.page(frozen, cursor, LibraryLimits.PAGE_SIZE)
                    if (page.view != frozen || page.tracks.isEmpty() || page.nextCursor == cursor && cursor != null) {
                        throw LibraryException(LibraryIssue.INCOMPLETE)
                    }
                    for (track in page.tracks) refreshTarget {
                        val location = track.location ?: throw LibraryException(LibraryIssue.SOURCE_UNAVAILABLE)
                        catalog.resolveLocalRead(track.trackKey, location.locationId, location.contentRevision)
                    }
                    cursor = page.nextCursor
                } while (cursor != null)
                if (state.processed != request.total) throw LibraryException(LibraryIssue.INCOMPLETE)
            }
            state = state.copy(phase = ArtworkRefreshPhase.COMPLETED)
        } catch (error: CancellationException) {
            state = state.copy(phase = if (backgrounded) ArtworkRefreshPhase.PAUSED_BACKGROUND else task.terminal)
        } catch (_: Exception) {
            state = state.copy(phase = ArtworkRefreshPhase.FAILED, issue = ArtworkIssue.SOURCE_UNAVAILABLE)
        } finally {
            withContext(NonCancellable) {
                try { io.awaitIdle(); closeRange(request) }
                catch (_: Exception) { state = state.copy(phase = ArtworkRefreshPhase.FAILED, issue = ArtworkIssue.CACHE_UNAVAILABLE) }
                publish(task, state)
                synchronized(lock) { if (active === task) active = null }
            }
        }
    }

    private suspend fun closeRange(request: ArtworkRefreshRequest) {
        request.view?.let { view -> withContext(NonCancellable) { checkNotNull(library).closeView(view.viewId) } }
    }

    private fun publish(task: Active, state: ArtworkRefreshState) {
        synchronized(lock) {
            if (active === task && (!task.stopping.get() || state.phase != ArtworkRefreshPhase.RUNNING)) mutableState.value = state
        }
    }

    private class Active(val request: ArtworkRefreshRequest) {
        lateinit var job: Job
        val stopping = AtomicBoolean(false)
        val entered = AtomicBoolean(false)
        @Volatile var terminal = ArtworkRefreshPhase.CANCELLED
    }
}
