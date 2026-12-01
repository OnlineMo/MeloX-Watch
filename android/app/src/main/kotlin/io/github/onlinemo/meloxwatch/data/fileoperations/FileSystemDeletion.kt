package io.github.onlinemo.meloxwatch.data.fileoperations

import android.app.Activity
import android.app.PendingIntent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class FileSystemDeletionMode { AUTHORIZE_RETRY, EXECUTE_DELETE }
enum class FileSystemDeletionState { PREPARED, LAUNCHED, ACCEPTED, REJECTED, LAUNCH_FAILED, CALLER_LOST, REMOVAL_OBSERVED }

/** 私有日志只保存原对象票据；系统 PendingIntent 不进入日志、备份或 SavedState。 */
data class FileSystemDeletionTicket(
    val operationId: String,
    val unitKey: String,
    val binding: String,
    val attemptId: String,
    val mode: FileSystemDeletionMode,
    val state: FileSystemDeletionState = FileSystemDeletionState.PREPARED,
) {
    init {
        fileOperationId(operationId)
        fileOperationId(attemptId)
        require(unitKey.isNotBlank() && unitKey.length <= 8192)
        require(binding.matches(Regex("[0-9a-f]{64}")))
    }
    fun sameRequest(other: FileSystemDeletionTicket): Boolean = copy(state = other.state) == other
}

internal fun fileSystemDeletionBinding(record: FileOperationRecord, item: FileOperationItem): String {
    require(record.command.kind == FileOperationKind.DELETE_ORIGINAL && record.operationId == item.operationId)
    return fileOperationDigest(JSONObject().apply {
        put("role", "media-store-original-deletion-v1")
        put("operation", record.operationId)
        put("command", record.commandBinding)
        put("preview", checkNotNull(record.previewBinding))
        put("target", JSONObject(FileOperationCodec.target(item.target)))
    }.toString().toByteArray(Charsets.UTF_8))
}

internal class FileSystemDeletionRequired(val intent: PendingIntent, val mode: FileSystemDeletionMode) :
    FileOperationException(FileOperationIssue.CONFIRMATION_REQUIRED)

data class FileSystemDeletionRequest(val ticket: FileSystemDeletionTicket, val intent: PendingIntent)
data class FileSystemDeletionOutcome(val accepted: Boolean, val retired: Boolean, val launchFailed: Boolean = false,
    val resultUnknown: Boolean = false)

interface FileSystemDeletionGate {
    suspend fun confirm(request: FileSystemDeletionRequest, beforeLaunch: suspend () -> Unit,
        onReturned: suspend (FileSystemDeletionOutcome) -> Unit)
    fun operationSettled(operationId: String) = Unit
}

internal object UnavailableFileSystemDeletionGate : FileSystemDeletionGate {
    override suspend fun confirm(request: FileSystemDeletionRequest, beforeLaunch: suspend () -> Unit,
        onReturned: suspend (FileSystemDeletionOutcome) -> Unit): Unit =
        throw FileOperationException(FileOperationIssue.CONFIRMATION_REQUIRED)
}

/** 一个应用只持一张系统票据；等待对话框不占物理 worker，也不释放原件或播放器围栏。 */
class FileSystemDeletionOwner : FileSystemDeletionGate {
    private class Pending(val request: FileSystemDeletionRequest, val beforeLaunch: suspend () -> Unit) {
        val result = CompletableDeferred<FileSystemDeletionOutcome>()
        var launched = false
        var retired = false
        var launching: Job? = null
        var callerLost = false
        val settled = CompletableDeferred<Unit>()
    }

    private var pending: Pending? = null
    private var retiring: Pending? = null
    private var restored: FileSystemDeletionTicket? = null
    private var receiptReceived = false
    private val mutableRequest = MutableStateFlow<FileSystemDeletionRequest?>(null)
    val request = mutableRequest.asStateFlow()
    private var presentation: Presentation? = null
    val hasLaunchedConfirmation: Boolean get() = pending?.launched == true
    val awaitingPlatformResult: Boolean get() = pending?.let { it.launched && !it.result.isCompleted } == true ||
        restored?.state in setOf(FileSystemDeletionState.LAUNCHED, FileSystemDeletionState.CALLER_LOST, FileSystemDeletionState.REMOVAL_OBSERVED)

    inner class Presentation internal constructor(private val scope: CoroutineScope,
        private val eligible: () -> Boolean, private val launchIntent: (PendingIntent) -> Unit) : AutoCloseable {
        private var closed = false
        internal fun refresh() {
            val active = pending ?: return
            if (closed || presentation !== this || active.launched || active.launching?.isActive == true ||
                active.result.isCompleted || active.retired || !eligible()) return
            active.launching = scope.launch {
                try {
                    active.beforeLaunch()
                    if (closed || presentation !== this@Presentation || pending !== active || active.retired || !eligible()) {
                        active.result.complete(FileSystemDeletionOutcome(false, true, launchFailed = true))
                        return@launch
                    }
                    // 标记必须早于平台 launch；失焦回调不能取消刚发起的系统请求。
                    active.launched = true
                    try { launchIntent(active.request.intent) }
                    catch (_: Exception) {
                        active.launched = false
                        active.result.complete(FileSystemDeletionOutcome(false, active.retired, launchFailed = true))
                    }
                } catch (cancelled: CancellationException) {
                    if (!active.launched) active.result.complete(FileSystemDeletionOutcome(false, true, launchFailed = true))
                    throw cancelled
                } catch (failure: Exception) { active.result.completeExceptionally(failure) }
            }
        }

        fun closeForRecreation() = close(retainLaunched = true)
        override fun close() = close(retainLaunched = false)
        private fun close(retainLaunched: Boolean) {
            if (closed) return
            closed = true
            if (presentation === this) presentation = null
            pending?.takeUnless { it.launched }?.let {
                it.retired = true
                it.launching?.cancel()
                it.result.complete(FileSystemDeletionOutcome(false, true, launchFailed = true))
            }
            if (!retainLaunched) pending?.takeIf { it.launched && !it.result.isCompleted }?.let {
                it.retired = true
                it.callerLost = true
                restored = it.request.ticket.copy(state = FileSystemDeletionState.CALLER_LOST)
                // Caller 退出只记录未知；不伪造系统返回，也不继续旧授权的重试。
                it.result.complete(FileSystemDeletionOutcome(false, true, resultUnknown = true))
            }
        }
    }

    fun bindPresentation(scope: CoroutineScope, eligible: () -> Boolean,
        launch: (PendingIntent) -> Unit): Presentation {
        presentation?.close()
        return Presentation(scope, eligible, launch).also { presentation = it; it.refresh() }
    }

    /** 原页面退休撤销后续授权重试；已发起的系统删除仍等待真实返回并协调。 */
    fun retire() {
        pending?.let { active ->
            active.retired = true
            if (!active.launched) {
                active.launching?.cancel()
                active.result.complete(FileSystemDeletionOutcome(false, true, launchFailed = true))
            }
        }
    }

    fun visibilityChanged() { presentation?.refresh() }

    override suspend fun confirm(request: FileSystemDeletionRequest, beforeLaunch: suspend () -> Unit,
        onReturned: suspend (FileSystemDeletionOutcome) -> Unit): Unit = withContext(Dispatchers.Main.immediate) {
        if (pending != null || retiring != null || restored != null || presentation == null) throw FileOperationException(FileOperationIssue.BUSY)
        require(request.ticket.state == FileSystemDeletionState.PREPARED)
        val active = Pending(request, beforeLaunch)
        pending = active
        mutableRequest.value = request
        try {
            presentation?.refresh()
            val outcome = try { active.result.await() }
            catch (cancelled: CancellationException) {
                active.retired = true
                if (!active.launched) {
                    finishUnlaunched(active, cancelled, onReturned)
                    throw cancelled
                }
                withContext(NonCancellable) { active.result.await() }
            } catch (failure: Exception) {
                active.retired = true
                if (!active.launched) finishUnlaunched(active, failure, onReturned)
                throw failure
            }
            val retired = active.retired || !currentCoroutineContext().isActive
            // 返回后的日志和真实结果协调属于已接纳动作的收尾，页面取消不能截断。
            withContext(NonCancellable) { onReturned(outcome.copy(retired = retired || outcome.retired)) }
            val processedState = when { outcome.resultUnknown -> FileSystemDeletionState.CALLER_LOST
                outcome.launchFailed -> FileSystemDeletionState.LAUNCH_FAILED
                outcome.accepted -> FileSystemDeletionState.ACCEPTED
                else -> FileSystemDeletionState.REJECTED }
            acknowledgeReceipt(request.ticket.copy(state = processedState))
        } finally {
            if (pending === active) { pending = null; mutableRequest.value = null }
            if (active.callerLost || restored?.sameRequest(active.request.ticket) == true) retiring = active
            else active.settled.complete(Unit)
        }
    }

    override fun operationSettled(operationId: String) {
        val active = retiring?.takeIf { it.request.ticket.operationId == operationId } ?: return
        if (retiring === active) retiring = null
        active.settled.complete(Unit)
    }

    suspend fun awaitOperationSettled(ticket: FileSystemDeletionTicket) = withContext(Dispatchers.Main.immediate) {
        val active = pending ?: retiring
        if (active != null && active.request.ticket.sameRequest(ticket)) {
            withContext(NonCancellable) { active.settled.await() }
        }
    }

    private suspend fun finishUnlaunched(active: Pending, primary: Exception,
        onReturned: suspend (FileSystemDeletionOutcome) -> Unit) = withContext(NonCancellable) {
        try {
            active.launching?.cancelAndJoin()
            onReturned(FileSystemDeletionOutcome(false, true, launchFailed = true))
        } catch (cleanup: Exception) { if (cleanup !== primary) primary.addSuppressed(cleanup) }
    }

    /** 固定 ActivityResult registry key 的单次返回；重复返回不能授权另一张票据。 */
    fun returned(savedTicket: String?, resultCode: Int): FileSystemDeletionTicket? {
        if (savedTicket == null || savedTicket.length > FileOperationLimits.JOURNAL_ROW_BYTES) return null
        val binding = try { FileOperationCodec.systemDeletion(JSONObject(savedTicket)) } catch (_: Exception) { return null }
        if (binding.state !in setOf(FileSystemDeletionState.LAUNCHED, FileSystemDeletionState.CALLER_LOST, FileSystemDeletionState.REMOVAL_OBSERVED)) return null
        val active = pending ?: retiring
        if (active != null) {
            if (!active.request.ticket.sameRequest(binding) || !active.launched) return null
            if (restored?.takeIf { it.sameRequest(binding) }?.state in setOf(FileSystemDeletionState.ACCEPTED, FileSystemDeletionState.REJECTED)) return null
            val receipt = binding.copy(state = if (resultCode == Activity.RESULT_OK) FileSystemDeletionState.ACCEPTED else FileSystemDeletionState.REJECTED)
            if (!active.result.isCompleted) {
                restored = receipt
                receiptReceived = true
                active.result.complete(FileSystemDeletionOutcome(resultCode == Activity.RESULT_OK, active.retired))
            } else if (active.callerLost) {
                restored = receipt
                receiptReceived = true
                return receipt
            }
            return null
        }
        val detached = restored ?: return null
        if (detached.state !in setOf(FileSystemDeletionState.LAUNCHED, FileSystemDeletionState.CALLER_LOST, FileSystemDeletionState.REMOVAL_OBSERVED) ||
            !detached.sameRequest(binding)) return null
        return detached.copy(state = if (resultCode == Activity.RESULT_OK) FileSystemDeletionState.ACCEPTED else FileSystemDeletionState.REJECTED)
            .also { restored = it; receiptReceived = true }
    }

    fun savedTicket(): String? = (restored ?: pending?.takeIf { it.launched }?.request?.ticket?.copy(state = FileSystemDeletionState.LAUNCHED))
        ?.let { FileOperationCodec.systemDeletion(it).toString() }

    fun pendingReceipt(): FileSystemDeletionTicket? = restored?.takeIf {
        it.state in setOf(FileSystemDeletionState.ACCEPTED, FileSystemDeletionState.REJECTED, FileSystemDeletionState.CALLER_LOST)
    }

    fun pendingObservation(): FileSystemDeletionTicket? = restored?.takeIf {
        it.state in setOf(FileSystemDeletionState.LAUNCHED, FileSystemDeletionState.REMOVAL_OBSERVED)
    }

    fun acknowledgeReceipt(ticket: FileSystemDeletionTicket) {
        if (ticket.state !in setOf(FileSystemDeletionState.ACCEPTED, FileSystemDeletionState.REJECTED, FileSystemDeletionState.LAUNCH_FAILED)) return
        if (restored == ticket) { restored = null; receiptReceived = false }
    }

    /** 生产 Activity 的 registry 槽只保留仍待真实结果的原绑定。 */
    fun registryTicket(saved: String?): String? {
        if (!awaitingPlatformResult || saved == null || saved.length > FileOperationLimits.JOURNAL_ROW_BYTES) return null
        val ticket = try { FileOperationCodec.systemDeletion(JSONObject(saved)) } catch (_: Exception) { return null }
        val canonical = (pending ?: retiring)?.request?.ticket ?: restored ?: return null
        return saved.takeIf { canonical.sameRequest(ticket) }
    }

    /** 日志决定容量和恢复身份；已有真实回执不得被同一票据的旧持久阶段覆盖。 */
    fun restoreJournalTicket(ticket: FileSystemDeletionTicket?) {
        val active = pending ?: retiring
        if (active != null) {
            if (ticket != null && !active.request.ticket.sameRequest(ticket)) throw FileOperationException(FileOperationIssue.RECOVERY_REQUIRED)
            return
        }
        val received = restored
        if (receiptReceived && received != null &&
            received.state in setOf(FileSystemDeletionState.ACCEPTED, FileSystemDeletionState.REJECTED)) {
            if (ticket != null && !received.sameRequest(ticket)) throw FileOperationException(FileOperationIssue.RECOVERY_REQUIRED)
            return
        }
        restored = ticket
        receiptReceived = false
    }

    /** 进程重建只接纳迟到结果；恢复票据永不发起新的系统请求。 */
    fun restoreSavedTicket(value: String?) {
        if (value == null || pending != null || restored != null || value.length > FileOperationLimits.JOURNAL_ROW_BYTES) return
        val ticket = try { FileOperationCodec.systemDeletion(JSONObject(value)) } catch (_: Exception) { return }
        if (ticket.state in setOf(FileSystemDeletionState.LAUNCHED, FileSystemDeletionState.ACCEPTED, FileSystemDeletionState.REJECTED,
                FileSystemDeletionState.CALLER_LOST, FileSystemDeletionState.REMOVAL_OBSERVED)) {
            restored = ticket
            receiptReceived = ticket.state in setOf(FileSystemDeletionState.ACCEPTED, FileSystemDeletionState.REJECTED)
        }
    }
}
