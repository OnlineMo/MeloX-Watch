package io.github.onlinemo.meloxwatch.ui.radio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.onlinemo.meloxwatch.data.backup.BackupException
import io.github.onlinemo.meloxwatch.data.backup.BackupIssue
import io.github.onlinemo.meloxwatch.data.library.LibraryException
import io.github.onlinemo.meloxwatch.data.library.LibraryIssue
import io.github.onlinemo.meloxwatch.data.library.LibraryQuery
import io.github.onlinemo.meloxwatch.data.library.LibrarySort
import io.github.onlinemo.meloxwatch.data.library.LibrarySortField
import io.github.onlinemo.meloxwatch.data.library.LibraryViewToken
import io.github.onlinemo.meloxwatch.data.library.LocalLibraryRepository
import io.github.onlinemo.meloxwatch.data.queue.QueueStore
import io.github.onlinemo.meloxwatch.data.queue.QueueStoreException
import io.github.onlinemo.meloxwatch.model.QueueMode
import io.github.onlinemo.meloxwatch.model.QueueRepeatMode
import io.github.onlinemo.meloxwatch.playback.LibraryQueueAction
import io.github.onlinemo.meloxwatch.playback.LibraryQueueCommand
import io.github.onlinemo.meloxwatch.playback.QueuePlaybackIssue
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

enum class LocalRadioPool { ALL, RECENT }

internal fun LocalRadioPool.query(nowEpochMs: Long): LibraryQuery = LibraryQuery(
    readableOnly = true,
    addedSinceEpochMs = if (this == LocalRadioPool.RECENT) maxOf(0L, nowEpochMs.coerceAtLeast(0L) - 30L * 24L * 60L * 60L * 1000L) else null,
)

data class LocalRadioConfirmation(val pool: LocalRadioPool, val command: LibraryQueueCommand)
data class LocalRadioState(
    val confirmation: LocalRadioConfirmation? = null,
    val working: Boolean = false,
    val submitting: Boolean = false,
    val cleanupPending: Boolean = false,
    val emptyPool: LocalRadioPool? = null,
    val issue: QueuePlaybackIssue? = null,
    val cancelled: Boolean = false,
)

/** 页面只冻结真实库视图；完整分页、随机排列和音频仍归唯一服务及原发布事务。 */
internal class LocalRadioViewModel(
    private val library: LocalLibraryRepository,
    private val queues: QueueStore,
    private val awaitStorage: suspend () -> Unit,
    private val closeView: suspend (String) -> Unit,
    private val mayAct: () -> Boolean,
    private val submit: suspend (LibraryQueueCommand) -> QueuePlaybackIssue?,
    private val cancelSubmitted: () -> Unit,
    private val onAccepted: () -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val mutableState = MutableStateFlow(LocalRadioState())
    val state = mutableState.asStateFlow()
    private var visible = false
    private var epoch = 0L
    private var job: Job? = null
    private var lease: LibraryViewToken? = null
    private var cancelRequested = false
    private data class AcceptedIntent(val epoch: Long, val operationId: String)
    private var currentOperationId: String? = null
    private var pendingAccepted: AcceptedIntent? = null

    fun setVisible(value: Boolean) {
        if (visible == value) return
        visible = value
        if (!value) cancel()
    }

    fun prepare(pool: LocalRadioPool) {
        if (!visible || !mayAct() || job != null || lease != null) return
        val token = ++epoch
        cancelRequested = false
        currentOperationId = null
        pendingAccepted = null
        mutableState.value = LocalRadioState(working = true)
        val task = viewModelScope.launch(start = CoroutineStart.LAZY) {
            var retained = false
            try {
                awaitStorage()
                lease = library.openView(pool.query(clock()), LibrarySort(LibrarySortField.TITLE))
                val view = checkNotNull(lease)
                val before = queues.snapshot()
                currentCoroutineContext().ensureActive()
                if (!visible || token != epoch || !mayAct()) throw CancellationException("Radio preview retired")
                if (view.totalCount == 0L) mutableState.update { it.copy(emptyPool = pool) }
                else {
                    val command = LibraryQueueCommand(view.viewId, UUID.randomUUID().toString(),
                        before?.generationId, before?.queueRevision ?: 0L, selected = null,
                        viewRevision = view.revision, viewCount = view.totalCount, selectedOriginalOrder = null,
                        expectedCurrentEntryId = before?.currentEntryId,
                        mode = QueueMode(shuffle = true, repeat = QueueRepeatMode.LIST),
                        action = LibraryQueueAction.REPLACE_SHUFFLE_POOL)
                    currentOperationId = command.operationId
                    mutableState.update { it.copy(confirmation = LocalRadioConfirmation(pool, command)) }
                    retained = true
                }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { if (token == epoch) mutableState.update { it.copy(issue = radioFailure(error)) } }
            finally { if (!retained) releaseView() }
        }
        own(task)
    }

    fun confirm(operationId: String) {
        val draft = mutableState.value.confirmation ?: return
        if (!visible || !mayAct() || job != null || draft.command.operationId != operationId ||
            currentOperationId != operationId || lease == null) return
        val token = epoch
        cancelRequested = false
        pendingAccepted = null
        mutableState.update { it.copy(working = true, submitting = true, issue = null, cancelled = false) }
        val task = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val issue = submit(draft.command)
                currentCoroutineContext().ensureActive()
                if (!visible || token != epoch) throw CancellationException("Radio acknowledgement retired")
                pendingAccepted = if (issue == null) AcceptedIntent(token, operationId) else null
                mutableState.update { it.copy(confirmation = null, issue = issue) }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { if (token == epoch) mutableState.update { it.copy(confirmation = null, issue = radioFailure(error)) } }
            finally { releaseView() }
        }
        own(task)
    }

    fun cancel() {
        pendingAccepted = null
        currentOperationId = null
        if (cancelRequested && job != null) return
        val pending = mutableState.value
        if (job == null && lease == null && pending.confirmation == null) return
        cancelRequested = true
        epoch += 1L
        mutableState.update { it.copy(confirmation = null, cancelled = true) }
        try {
            // 发送后取消显式暂停，覆盖原Future已完成但页面还未接到ACK的竞态。
            if (pending.submitting) cancelSubmitted()
        } finally {
            val active = job
            if (active != null) active.cancel()
            else startCleanup()
        }
    }

    fun back(): Boolean {
        if (job != null || lease != null || mutableState.value.confirmation != null) {
            cancel()
            return true
        }
        return false
    }

    fun retryCleanup() {
        if (visible && job == null && lease != null && mutableState.value.cleanupPending) startCleanup()
    }

    private fun startCleanup() {
        if (job != null || lease == null) return
        mutableState.update { it.copy(working = true, confirmation = null) }
        // 仅有界关闭覆写父取消；沿用应用2.5秒关闭路径，失败保留准确lease供重试。
        own(viewModelScope.launch(NonCancellable, start = CoroutineStart.LAZY) { releaseView() })
    }

    private fun own(task: Job) {
        job = task
        task.invokeOnCompletion {
            if (job === task) {
                job = null
                mutableState.update { it.copy(working = false, submitting = false) }
                settleAccepted()
            }
        }
        task.start()
    }

    private fun settleAccepted() {
        val accepted = pendingAccepted ?: return
        if (accepted.epoch != epoch || accepted.operationId != currentOperationId || !visible) {
            pendingAccepted = null
            return
        }
        if (job != null || lease != null || mutableState.value.cleanupPending) return
        pendingAccepted = null
        currentOperationId = null
        // 清理成功才消费原ACK；清理重试不重新提交，取消或离页已撤销该意图。
        if (mayAct()) onAccepted()
    }

    private suspend fun releaseView() = withContext(NonCancellable) {
        val view = lease ?: return@withContext
        try {
            closeView(view.viewId)
            if (lease === view) lease = null
            mutableState.update { it.copy(cleanupPending = false) }
        } catch (_: Exception) {
            mutableState.update { it.copy(cleanupPending = true, confirmation = null) }
        }
    }

    override fun onCleared() {
        visible = false
        cancel()
        super.onCleared()
    }
}

private fun radioFailure(error: Exception): QueuePlaybackIssue = when (error) {
    is BackupException -> if (error.issue == BackupIssue.BUSY) QueuePlaybackIssue.BUSY else QueuePlaybackIssue.RECOVERY_REQUIRED
    is LibraryException -> when (error.issue) {
        LibraryIssue.BUSY -> QueuePlaybackIssue.BUSY
        LibraryIssue.CONFLICT -> QueuePlaybackIssue.CONFLICT
        LibraryIssue.VIEW_EXPIRED, LibraryIssue.SOURCE_CHANGED -> QueuePlaybackIssue.SOURCE_CHANGED
        LibraryIssue.STORAGE_FULL -> QueuePlaybackIssue.STORAGE_FULL
        LibraryIssue.RECOVERY_REQUIRED -> QueuePlaybackIssue.RECOVERY_REQUIRED
        LibraryIssue.PERMISSION_REVOKED -> QueuePlaybackIssue.PERMISSION_DENIED
        LibraryIssue.FILE_MISSING -> QueuePlaybackIssue.FILE_MISSING
        else -> QueuePlaybackIssue.SOURCE_UNAVAILABLE
    }
    is QueueStoreException -> QueuePlaybackIssue.entries.firstOrNull { it.name == error.issue.name }
        ?: QueuePlaybackIssue.SOURCE_UNAVAILABLE
    else -> QueuePlaybackIssue.SOURCE_UNAVAILABLE
}
