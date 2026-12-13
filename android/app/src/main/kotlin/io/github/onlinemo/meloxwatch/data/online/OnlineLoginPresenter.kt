package io.github.onlinemo.meloxwatch.data.online

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import io.github.onlinemo.meloxwatch.data.auth.QrLoginController
import io.github.onlinemo.meloxwatch.data.auth.QrLoginPhase
import io.github.onlinemo.meloxwatch.data.auth.SessionRepository
import io.github.onlinemo.meloxwatch.data.auth.SessionSnapshot
import io.github.onlinemo.meloxwatch.data.auth.AuthIssue
import io.github.onlinemo.meloxwatch.data.netease.NeteaseLoginApi
import io.github.onlinemo.meloxwatch.data.lyrics.online.OnlineLyricsIssue
import io.github.onlinemo.meloxwatch.model.OnlineCatalogIssue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** QR payloads stay in the data layer. The page receives only bounded pixels and fixed status codes. */
internal class OnlineQrGrid(val edge: Int, private val modules: BooleanArray) {
    init { require(edge in 21..185 && modules.size == edge * edge) }
    operator fun get(x: Int, y: Int): Boolean = modules[y * edge + x]
    override fun toString(): String = "OnlineQrGrid(redacted)"
}

internal data class OnlineLoginSnapshot(
    val phase: QrLoginPhase = QrLoginPhase.HIDDEN,
    val generation: Long = 0L,
    val grid: OnlineQrGrid? = null,
    val issue: OnlineCatalogIssue? = null,
) {
    override fun toString(): String = "OnlineLoginSnapshot(phase=$phase, issue=$issue, redacted)"
}

internal class OnlineLoginPresenter(
    api: NeteaseLoginApi,
    private val sessions: SessionRepository,
    private val scope: CoroutineScope,
    private val searchHistory: OnlineSearchHistory? = null,
    private val clearLyricsAccount: suspend (String) -> OnlineLyricsIssue? = { null },
) : AutoCloseable {
    @Volatile var lyricsCleanupIssue: OnlineLyricsIssue? = null
        private set
    private val controller = QrLoginController(api, sessions, scope)
    private val mutableHistoryCleanup = MutableStateFlow<OnlineSearchHistoryCleanup?>(null)
    val historyCleanup = mutableHistoryCleanup.asStateFlow()
    private val historyCleanupMemory = Any()
    private var historyCleanupOwner: HistoryCleanupOwner? = null
    // A successful newer logout must also prevent an older, lyric-delayed failure from returning.
    private var historyCleanupGeneration = Long.MIN_VALUE
    // Register the initial account before construction can return to an account switch.
    private val accountCleanup = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        var previous = sessions.snapshot.value
        sessions.snapshot.collect { current ->
            val old = previous
            previous = current
            val oldAccount = old.account
            val oldHistory = OnlineSearchHistoryScope.of(old)
            val clearHistory = oldHistory.lineageId != null && !oldHistory.sameLineage(OnlineSearchHistoryScope.of(current)) &&
                current.issue != AuthIssue.CLOSED
            if (clearHistory) searchHistory?.retireAccount(old)
            if (oldAccount != null && oldAccount != current.account && current.issue != AuthIssue.CLOSED) {
                withContext(NonCancellable) { lyricsCleanupIssue = cleanupAccount(oldAccount.accountId) }
            }
            if (clearHistory) withContext(NonCancellable) { cleanupHistory(old) }
        }
    }
    val state: Flow<OnlineLoginSnapshot> = controller.state
        .distinctUntilChangedBy { Triple(it.phase, it.generation, it.issue) }.map { value ->
        currentCoroutineContext().ensureActive()
        val grid = if (value.phase in QR_VISIBLE) value.qr?.let { key ->
            try { OnlineQrEncoder.encode(key.content()) }
            catch (_: Exception) { null }
        } else null
        currentCoroutineContext().ensureActive()
        OnlineLoginSnapshot(value.phase, value.generation, grid,
            value.issue?.let(::authCatalogIssue) ?: if (value.phase in QR_VISIBLE && grid == null) OnlineCatalogIssue.INVALID_RESPONSE else null)
    }.flowOn(Dispatchers.Default)
    fun enter(online: Boolean) = controller.enter(online)
    fun leave() = controller.leave()
    fun refresh() = controller.refresh()
    fun networkChanged(online: Boolean) = controller.networkChanged(online)
    fun logout(): Job {
        val captured = sessions.snapshot.value
        val accountId = captured.account?.accountId
        searchHistory?.retireAccount(captured)
        lyricsCleanupIssue = null
        val logout = controller.logout()
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Navigation may cancel its waiter, but the explicit logout still completes account
            // persistence and the captured account's bounded lyric/search cleanup before releasing this job.
            withContext(NonCancellable) {
                logout.join()
                if (accountId != null) lyricsCleanupIssue = cleanupAccount(accountId)
                cleanupHistory(captured)
            }
        }
    }
    fun retryHistoryCleanup(expected: OnlineSearchHistoryCleanup): Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        withContext(NonCancellable) {
            cleanupHistory(expected.snapshot, expected)
        }
    }
    private suspend fun cleanupHistory(snapshot: SessionSnapshot, expected: OnlineSearchHistoryCleanup? = null) {
        val history = searchHistory ?: return
        val (owner, leader) = reserveHistoryCleanup(snapshot, expected) ?: return
        if (leader) finishHistoryCleanup(history, snapshot, owner)
        else {
            joinHistoryCleanup(owner)
            // Joining a pre-existing operation does not consume the captured retry's actual cleanup.
            if (expected != null) {
                val (retryOwner, retryLeader) = reserveHistoryCleanup(snapshot, expected) ?: return
                if (retryLeader) finishHistoryCleanup(history, snapshot, retryOwner)
                else joinHistoryCleanup(retryOwner)
            }
        }
    }
    private fun reserveHistoryCleanup(snapshot: SessionSnapshot, expected: OnlineSearchHistoryCleanup?): Pair<HistoryCleanupOwner, Boolean>? {
        val target = OnlineSearchHistoryScope.of(snapshot)
        return synchronized(historyCleanupMemory) {
            if (expected != null && mutableHistoryCleanup.value !== expected) return@synchronized null
            if (target.accountHash == null || target.lineageId == null) return@synchronized null
            historyCleanupGeneration = maxOf(historyCleanupGeneration, snapshot.generation)
            val old = historyCleanupOwner
            if (old != null) {
                if (!old.scope.sameLineage(target) || old.followers >= 2) {
                    publishHistoryCleanup(snapshot, target, OnlineSearchHistoryIssue.BUSY)
                    return@synchronized null
                }
                old.followers += 1
                old to false
            } else HistoryCleanupOwner(target).also { historyCleanupOwner = it } to true
        }
    }
    private suspend fun joinHistoryCleanup(owner: HistoryCleanupOwner) {
        try { withTimeoutOrNull(2_000L) { owner.finished.await() } }
        finally { synchronized(historyCleanupMemory) { owner.followers -= 1 } }
    }
    private suspend fun finishHistoryCleanup(history: OnlineSearchHistory, snapshot: SessionSnapshot, owner: HistoryCleanupOwner) {
        var issue: OnlineSearchHistoryIssue? = null
        var completed = false
        try {
            issue = history.clearAccount(snapshot)
            completed = true
        } finally {
            synchronized(historyCleanupMemory) {
                if (completed) publishHistoryCleanup(snapshot, owner.scope, issue)
                if (historyCleanupOwner === owner) historyCleanupOwner = null
                owner.finished.complete(Unit)
            }
        }
    }
    /** Called only with historyCleanupMemory held, including rejected admissions. */
    private fun publishHistoryCleanup(snapshot: SessionSnapshot, target: OnlineSearchHistoryScope, issue: OnlineSearchHistoryIssue?) {
        historyCleanupGeneration = maxOf(historyCleanupGeneration, snapshot.generation)
        val old = mutableHistoryCleanup.value
        val sameLineage = old != null && OnlineSearchHistoryScope.of(old.snapshot).sameLineage(target)
        if (issue == null) {
            if (sameLineage) mutableHistoryCleanup.value = null
        } else if (!sameLineage && snapshot.generation >= historyCleanupGeneration) {
            mutableHistoryCleanup.value = OnlineSearchHistoryCleanup(snapshot, issue)
        }
    }
    private class HistoryCleanupOwner(val scope: OnlineSearchHistoryScope) {
        val finished = CompletableDeferred<Unit>()
        var followers = 0
    }
    private suspend fun cleanupAccount(accountId: String): OnlineLyricsIssue? = try { clearLyricsAccount(accountId) }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { OnlineLyricsIssue.READ_FAILED }
    catch (_: OutOfMemoryError) { OnlineLyricsIssue.MEMORY_LIMIT }

    override fun close() {
        try { controller.close() } finally { accountCleanup.cancel() }
    }

    companion object {
        private val QR_VISIBLE = setOf(QrLoginPhase.WAITING_SCAN, QrLoginPhase.WAITING_CONFIRMATION)
    }
}

/** ZXing core 3.5.3 is an explicit QR dependency; it has no network, Android service or storage integration. */
internal object OnlineQrEncoder {
    fun encode(value: String): OnlineQrGrid {
        require(value.length in 1..2048)
        val matrix = QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, 0, 0,
            mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                EncodeHintType.MARGIN to 4))
        require(matrix.width == matrix.height && matrix.width in 21..185)
        return OnlineQrGrid(matrix.width, BooleanArray(matrix.width * matrix.height) { index ->
            matrix[index % matrix.width, index / matrix.width]
        })
    }
}
