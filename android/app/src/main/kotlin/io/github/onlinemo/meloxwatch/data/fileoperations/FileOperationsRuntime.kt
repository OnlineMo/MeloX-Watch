package io.github.onlinemo.meloxwatch.data.fileoperations

import android.content.Context
import android.os.CancellationSignal
import android.os.SystemClock
import io.github.onlinemo.meloxwatch.data.cue.CueScanStore
import io.github.onlinemo.meloxwatch.data.library.LibraryException
import io.github.onlinemo.meloxwatch.data.library.LibraryIssue
import io.github.onlinemo.meloxwatch.data.library.LibraryMutationStore
import io.github.onlinemo.meloxwatch.data.library.LocalReadDescriptor
import io.github.onlinemo.meloxwatch.data.library.RoomLocalLibraryRepository
import io.github.onlinemo.meloxwatch.data.local.LocalProviderIo
import io.github.onlinemo.meloxwatch.data.local.SourceReadException
import io.github.onlinemo.meloxwatch.data.local.SourceReadIssue
import io.github.onlinemo.meloxwatch.data.local.AndroidLocalSources
import io.github.onlinemo.meloxwatch.data.local.AudioTagReader
import io.github.onlinemo.meloxwatch.data.local.AudioTextTags
import io.github.onlinemo.meloxwatch.data.queue.RoomQueueStore
import io.github.onlinemo.meloxwatch.data.storage.FileStoragePhysical
import io.github.onlinemo.meloxwatch.data.storage.StorageCategory
import io.github.onlinemo.meloxwatch.data.storage.StorageIssue
import io.github.onlinemo.meloxwatch.data.storage.combineStorage
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.playback.PlaybackEngineReleaseGuard
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

sealed interface FileOperationsState {
    data object Loading : FileOperationsState
    data class Ready(val recoveryRequired: Boolean) : FileOperationsState
    data class Unavailable(val issue: FileOperationIssue, val priorJournalAbsent: Boolean) : FileOperationsState
}

/** 同一应用运行时向文件、扫描及来源命令提供同一日志与 guard。 */
class FileOperationsRuntime(
    private val context: Context,
    private val library: RoomLocalLibraryRepository,
    private val queues: RoomQueueStore,
    private val io: LocalProviderIo,
    private val host: FileOperationPlaybackHost,
    private val cancelScan: suspend (String) -> Unit,
    private val validateRead: suspend (LocalReadDescriptor) -> LocalReadDescriptor,
    private val requireFileMutationReady: () -> Unit,
    private val progressScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val relatedLyricsSources: io.github.onlinemo.meloxwatch.data.local.LocalSourceAccess = AndroidLocalSources(context, io),
) {
    private data class Components(val journal: FileOperationJournal, val guard: FileOperationMutationGuard,
        val library: RoomFileOperationLibrary, val repository: FileOperationsRepository, val selections: FileSelectionDraftOwner)
    private val opening = Mutex()
    private val openingAdmission = Any()
    private var activeOpening: CompletableDeferred<Result<Components>>? = null
    @Volatile private var components: Components? = null
    private val mutableState = MutableStateFlow<FileOperationsState>(FileOperationsState.Loading)
    val state = mutableState.asStateFlow()
    private val mutableProgress = MutableStateFlow<FileOperationProgress?>(null)
    val progress = mutableProgress.asStateFlow()
    private var progressObserver: Job? = null
    val systemDeletion = FileSystemDeletionOwner()
    private var systemDeletionCoordination: Job? = null
    @Volatile private var closed = false
    val mutations: LibraryMutationStore = FileOperationGuardedMutationStore(library) { initialized().guard }
    val cueMutations: CueScanStore get() = mutations as CueScanStore

    /** 启动仅打开/校验私有日志，不枚举外部音乐目录，也不恢复执行草稿。 */
    suspend fun initialize(): FileOperationsState {
        initialized()
        refreshState()
        return mutableState.value
    }

    suspend fun prepare(operationId: String, selection: FileSelectionToken, command: FileOperationCommand, source: FileSelectionPageSource) =
        initialized().repository.prepare(operationId, selection, command, source)
    suspend fun prepareSourceRemoval(operationId: String, sourceId: String, expectedAuthEpoch: Long) =
        initialized().repository.prepareSourceRemoval(operationId, sourceId, expectedAuthEpoch)
    suspend fun confirm(confirmation: FileOperationConfirmation) = initialized().repository.confirm(confirmation)
    suspend fun retry(confirmation: FileOperationConfirmation) = initialized().repository.retry(confirmation)
    suspend fun sourceDeletionPreview(operationId: String) = initialized().repository.sourceDeletionPreview(operationId)
    suspend fun recover(operationId: String): FileOperationProgress {
        val ready = initialized()
        val repository = ready.repository
        val receipt = (systemDeletion.pendingReceipt() ?: systemDeletion.pendingObservation())?.takeIf { it.operationId == operationId }
        if (receipt != null) {
            coordinateSystemDeletionReceipt(receipt).join()
            (mutableState.value as? FileOperationsState.Unavailable)?.let { throw FileOperationException(it.issue) }
            if (receipt.state in setOf(FileSystemDeletionState.CALLER_LOST, FileSystemDeletionState.LAUNCHED,
                    FileSystemDeletionState.REMOVAL_OBSERVED)) return repository.readProgress(operationId)
        }
        return repository.recover(operationId).also { synchronizeSystemDeletion(ready.journal) }
    }
    suspend fun recoveryBinding(operationId: String, unitKey: String, action: FileRecoveryAction) = initialized().repository.recoveryBinding(operationId, unitKey, action)
    suspend fun restoreOriginal(confirmation: FileRecoveryConfirmation) = initialized().repository.restoreOriginal(confirmation)
    suspend fun discardStaging(confirmation: FileRecoveryConfirmation) = initialized().repository.discardStaging(confirmation)
    suspend fun restoreIndex(operationId: String) = initialized().repository.restoreIndex(operationId)
    suspend fun readProgress(operationId: String) = initialized().repository.readProgress(operationId)
    suspend fun operationPreview(operationId: String) = initialized().repository.operationPreview(operationId)
    internal suspend fun hasOperation(operationId: String) = initialized().repository.hasOperation(operationId)
    suspend fun tagDifferences(operationId: String, unitKey: String) = initialized().repository.tagDifferences(operationId, unitKey)
    suspend fun readTagFields(selected: FileSelectedTrack, viewRevision: Long): FileTagReadResult {
        if (viewRevision < 0L || viewRevision > library.overview().revision) throw FileOperationException(FileOperationIssue.SOURCE_CHANGED)
        return initialized().repository.readTagFields(selected) { descriptor ->
            val before = validateRead(descriptor)
            val result = try {
                val facts = readTagsFromDescriptor(before) { input, signal -> AudioTagFileCodec().inspect(input, signal) }
                FileTagReadResult(selected, facts.values, writableFormat = true)
            } catch (unsupported: FileOperationException) {
                if (unsupported.issue != FileOperationIssue.UNSUPPORTED_FORMAT) throw unsupported
                val tags = readTagsFromDescriptor(before, AudioTagReader::readText)
                FileTagReadResult(selected, textTagFields(tags), writableFormat = false)
            }
            if (validateRead(descriptor) != before) throw FileOperationException(FileOperationIssue.SOURCE_CHANGED)
            result
        }
    }

    suspend fun commitTrackDisplayName(key: TrackKey, expectedRevision: Long, name: String?, stillCurrent: () -> Boolean): io.github.onlinemo.meloxwatch.data.library.TrackDisplayNameSnapshot {
        val ready = initialized()
        return ready.guard.originalMutation {
            requireFileMutationReady()
            if (!stillCurrent()) throw LibraryException(LibraryIssue.CONFLICT)
            library.commitTrackDisplayName(key, expectedRevision, name, stillCurrent)
        }
    }

    private suspend fun <T> readTagsFromDescriptor(descriptor: LocalReadDescriptor, read: (java.io.InputStream, CancellationSignal) -> T): T =
        io.read { signal ->
            context.contentResolver.openAssetFileDescriptor(AndroidLocalSources.contentUri(descriptor.location.uri), "r", signal)?.use { file ->
                file.createInputStream().use { read(it, signal) }
            } ?: throw SourceReadException(SourceReadIssue.SOURCE_UNAVAILABLE)
        }

    private fun textTagFields(tags: AudioTextTags): Map<AudioTagField, List<String>?> = java.util.Collections.unmodifiableMap(mapOf(
        AudioTagField.TITLE to tags.title?.let(::listOf),
        AudioTagField.ARTISTS to tags.artists.takeIf { it.isNotEmpty() }?.toList(),
        AudioTagField.ALBUM to tags.album?.let(::listOf),
        AudioTagField.ALBUM_ARTIST to tags.albumArtist?.let(::listOf),
        AudioTagField.TRACK_NUMBER to tags.trackNumber?.let(::listOf),
        AudioTagField.DISC_NUMBER to tags.discNumber?.let(::listOf),
        AudioTagField.YEAR to tags.year?.let(::listOf),
        AudioTagField.GENRE to tags.genre?.let(::listOf),
    ).mapValues { (_, values) -> values?.let { java.util.Collections.unmodifiableList(it) } })
    suspend fun items(operationId: String, afterOrdinal: Long? = null, limit: Int = FileOperationLimits.PAGE_SIZE) = initialized().repository.items(operationId, afterOrdinal, limit)
    suspend fun pending(afterOperationId: String? = null, limit: Int = FileOperationLimits.PAGE_SIZE) = initialized().repository.pending(afterOperationId, limit)
    suspend fun ignoredTracks(afterTrackId: String? = null, limit: Int = FileOperationLimits.PAGE_SIZE) = initialized().library.ignoredTracks(afterTrackId, limit)
    fun systemDeletionReturned(savedTicket: String?, resultCode: Int): Job? {
        val detached = systemDeletion.returned(savedTicket, resultCode) ?: return null
        return coordinateSystemDeletionReceipt(detached)
    }
    fun restoreSystemDeletionTicket(savedTicket: String?) {
        systemDeletion.restoreSavedTicket(savedTicket)
        if (!systemDeletion.hasLaunchedConfirmation) systemDeletion.pendingReceipt()?.let(::coordinateSystemDeletionReceipt)
    }
    private fun coordinateSystemDeletionReceipt(receipt: FileSystemDeletionTicket): Job {
        systemDeletionCoordination?.takeIf { it.isActive }?.let { return it }
        val coordination = progressScope.launch(start = CoroutineStart.LAZY) {
            var processed: FileSystemDeletionTicket? = null
            var completed = false
            try {
                systemDeletion.awaitOperationSettled(receipt)
                val ready = initialized()
                ready.repository.coordinateSystemDeletionResult(receipt)
                systemDeletion.acknowledgeReceipt(receipt)
                processed = receipt
                val returnedWhileObserving = systemDeletion.pendingReceipt()
                if (returnedWhileObserving != null && returnedWhileObserving != receipt &&
                    returnedWhileObserving.state != FileSystemDeletionState.CALLER_LOST) {
                    // 一张未知票据至多接纳一次真实返回；观察期间到达的回执紧接着协调，不建循环。
                    systemDeletion.awaitOperationSettled(returnedWhileObserving)
                    ready.repository.coordinateSystemDeletionResult(returnedWhileObserving)
                    systemDeletion.acknowledgeReceipt(returnedWhileObserving)
                    processed = returnedWhileObserving
                }
                synchronizeSystemDeletion(ready.journal)
                completed = true
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                mutableState.value = FileOperationsState.Unavailable(
                    (failure as? FileOperationException)?.issue ?: FileOperationIssue.RECOVERY_REQUIRED, priorJournalAbsent = false)
                host.updateRecoveryBlock(true)
            }
            finally {
                if (systemDeletionCoordination === currentCoroutineContext()[Job]) systemDeletionCoordination = null
                val next = systemDeletion.pendingReceipt()
                if (completed && next != null && next != processed &&
                    next.state in setOf(FileSystemDeletionState.ACCEPTED, FileSystemDeletionState.REJECTED)) {
                    // 最后一次 journal await 期间抵达的单次真实回执仍需协调；失败不会自动重试。
                    coordinateSystemDeletionReceipt(next)
                }
            }
        }
        systemDeletionCoordination = coordination
        coordination.start()
        return coordination
    }
    suspend fun restoreIgnoredTrack(key: TrackKey) {
        val ready = initialized()
        ready.guard.originalMutation {
            requireFileMutationReady()
            ready.library.restoreIndex(ready.library.ignoredTarget(key))
            io.read { ready.journal.indexIgnore(key)?.let(ready.journal::clearIndexIgnore) }
        }
    }
    suspend fun openSelectionDraft(fromViewId: String) = initialized().selections.open(fromViewId)
    suspend fun toggleSelectionDraft(draft: FileSelectionDraft, key: TrackKey) = initialized().selections.toggle(draft, key)
    suspend fun selectAllDraft(draft: FileSelectionDraft, selected: Boolean) = initialized().selections.selectAll(draft, selected)
    suspend fun selectionMembership(draft: FileSelectionDraft, keys: List<TrackKey>) = initialized().selections.membership(draft, keys)
    suspend fun selectionProducer(draft: FileSelectionDraft) = initialized().selections.producer(draft)
    suspend fun selectionDraftPage(draft: FileSelectionDraft, after: io.github.onlinemo.meloxwatch.data.library.LibraryCursor? = null,
        before: io.github.onlinemo.meloxwatch.data.library.LibraryCursor? = null) = initialized().selections.page(draft, after, before)
    suspend fun closeSelectionDraft(draft: FileSelectionDraft) = initialized().selections.close(draft)
    suspend fun hasPendingSource(sourceId: String): Boolean {
        val ready = initialized()
        return io.read { ready.journal.hasPendingSource(sourceId) }
    }
    suspend fun storageReferencePage(afterLocationId: String? = null) = initialized().library.storageReferencePage(afterLocationId)

    /** 仅统计已记录的恢复角色；移动发布目标是已完成音频，不能统计成可清理暂存。 */
    suspend fun measureRecoveryStorage(): StorageCategory {
        val ready = initialized()
        var total = StorageCategory(0L, 0L)
        var afterOperation: String? = null
        while (true) {
            val records = io.read { ready.journal.pending(afterOperation) }
            if (records.isEmpty()) return total
            for (record in records) {
                var afterUnit: Long? = null
                while (true) {
                    val page = io.read { ready.journal.items(record.operationId, afterUnit) }
                    if (page.isEmpty()) break
                    for (item in page) {
                        val staged = item.artifacts.staged?.takeUnless { it.proof.inode == item.artifacts.published?.proof?.inode &&
                            it.proof.device == item.artifacts.published?.proof?.device }
                        val documents = listOfNotNull(staged, item.artifacts.originalBackup)
                        for (document in documents) {
                            val measurement = try {
                                val bytes = io.read { signal -> FileStoragePhysical.recovery(context, document, signal) }
                                if (bytes == null) StorageCategory(null, 0L, 1L, StorageIssue.INCOMPLETE) else StorageCategory(bytes, 1L)
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { StorageCategory(null, 0L, 1L, StorageIssue.UNAVAILABLE) }
                            total = combineStorage(total, measurement)
                        }
                        if (item.artifacts.stagingName != null && item.artifacts.staged == null && item.artifacts.published == null &&
                            item.phase in setOf(FileItemPhase.STAGING, FileItemPhase.APPLYING, FileItemPhase.NEEDS_RECOVERY)) {
                            total = combineStorage(total, StorageCategory(null, 0L, 1L, StorageIssue.INCOMPLETE))
                        }
                    }
                    afterUnit = page.last().ordinal
                }
            }
            afterOperation = records.last().operationId
        }
    }

    /** 持有实际接入本运行时的文件/扫描/来源写入围栏；其他数据库写者需各自接入恢复 barrier。 */
    suspend fun <T> withExclusiveLibraryMutation(requireNoPending: Boolean = true, action: suspend () -> T): T =
        initialized(initializeLibrary = false).repository.withExclusiveLibraryMutation(requireNoPending, action)
    /** 服务确认关闭后持有从未分配播放器的真实原生租约；结束不重建服务或自动发声。 */
    suspend fun <T> withClosedPlayback(action: suspend (FilePlaybackReservation) -> T): T = initialized(initializeLibrary = false).repository.withClosedPlayback(action)
    suspend fun clearIndexUndoAfterLibraryReplacement() = initialized(initializeLibrary = false).repository.clearIndexUndoAfterLibraryReplacement()

    /** Owner shutdown preserves the journal bytes and never closes an admitted original mutation. */
    internal suspend fun closeForOwner() {
        if (!opening.tryLock()) throw FileOperationException(FileOperationIssue.BUSY)
        try { withContext(NonCancellable) {
            val ready = components
            if (ready != null) ready.guard.originalMutation {
                io.read { ready.journal.close() }
                components = null
            }
            progressObserver?.cancelAndJoin(); progressObserver = null
            closed = true
            host.updateRecoveryBlock(true)
        } } finally { opening.unlock() }
    }

    /** 队列可保留明确忽略的曲目关系，但不能绕过来源、内容 revision 或授权校验。 */
    suspend fun retainedRead(trackKey: TrackKey, locationId: String, revision: Long): LocalReadDescriptor? =
        initialized().library.retainedRead(trackKey, locationId, revision)

    suspend fun assertPlaybackReadable() {
        try {
            initialized(awaitOpening = true)
            refreshState()
        }
        catch (failure: FileOperationException) {
            val known = mutableState.value
            if (known is FileOperationsState.Unavailable && known.priorJournalAbsent) return
            throw LibraryException(LibraryIssue.RECOVERY_REQUIRED, failure)
        }
        withContext(Dispatchers.Main.immediate) {
            if (host.isReadBlocked()) throw LibraryException(LibraryIssue.RECOVERY_REQUIRED)
        }
    }

    /** 未知系统删除只隔离原位置/URI；真实资源释放、旧暂存和其它未协调工作仍阻断全局。 */
    suspend fun assertPlaybackTargetReadable(locationId: String?, uri: String) {
        assertPlaybackReadable()
        val ready = components ?: throw FileOperationException(FileOperationIssue.RECOVERY_REQUIRED)
        if (io.read { ready.journal.hasPendingPlaybackTarget(locationId, uri) }) {
            throw FileOperationException(FileOperationIssue.RECOVERY_REQUIRED)
        }
    }

    private suspend fun initialized(initializeLibrary: Boolean = true, awaitOpening: Boolean = false): Components {
        if (closed) throw FileOperationException(FileOperationIssue.STORAGE_UNAVAILABLE)
        components?.let { return it }
        val proposed = CompletableDeferred<Result<Components>>()
        val receipt = synchronized(openingAdmission) {
            if (opening.tryLock()) proposed.also { activeOpening = it } else activeOpening
        }
        if (receipt !== proposed) {
            if (!awaitOpening || receipt == null) throw FileOperationException(FileOperationIssue.BUSY)
            // Only playback reads join an existing opening. LP-11's backup-actions -> file guard
            // entry and ordinary mutations retain immediate rejection to preserve their lock order.
            val joined = withTimeoutOrNull(JOURNAL_ADMISSION_WAIT_MS) { receipt.await() }
                ?: throw FileOperationException(FileOperationIssue.BUSY)
            val ready = joined.getOrThrow()
            if (closed) throw FileOperationException(FileOperationIssue.STORAGE_UNAVAILABLE)
            return ready
        }
        var openingOutcome: Result<Components>? = null
        var priorAbsent = false
        val admissionContext = currentCoroutineContext()
        try {
            if (closed) throw FileOperationException(FileOperationIssue.STORAGE_UNAVAILABLE)
            components?.let { return it.also { ready -> openingOutcome = Result.success(ready) } }
            return withContext(NonCancellable) {
                // Pending LP-11 recovery must close/checkpoint playback before its exclusive ticket.
                // These hooks open the existing file journal/guard without an early main writer.
                if (initializeLibrary) library.initialize()
                val journal = journalRead(admissionContext = admissionContext, abandoned = FileOperationJournal::close) {
                    val file = File(context.noBackupFilesDir, SqliteFileOperationJournal.FILE_NAME)
                    priorAbsent = try {
                        Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                        false
                    } catch (_: NoSuchFileException) {
                        Files.readAttributes(context.noBackupFilesDir.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).isDirectory
                    }
                    SqliteFileOperationJournal.open(context)
                }
                try {
                    val guard = FileOperationMutationGuard(journal, io)
                    val bridge = RoomFileOperationLibrary(library, cancelScan)
                    val queueReferences = RoomFileOperationQueueReferences(library, bridge, queues, validateRead, journal, io)
                    val repository = FileOperationsRepository(bridge, journal, io, guard,
                        RoutingFileOperationAdapter(SafOriginalFileAdapter(context), AppCopyDeletionAdapter(context), MediaStoreOriginalDeletionAdapter(context)),
                        ServiceClosingFileOperationGate(host), queueReferences, requireFileMutationReady, ::refreshState, systemDeletion,
                        FileRelatedLyricsResolver(relatedLyricsSources)::resolve)
                    synchronizeSystemDeletion(journal)
                    Components(journal, guard, bridge, repository, FileSelectionDraftOwner(library, journal, io)).also {
                        components = it
                        progressObserver = progressScope.launch { repository.progress.collect { value -> mutableProgress.value = value } }
                    }
                } catch (failure: Throwable) {
                    try { journalRead { journal.close() } }
                    catch (closing: Throwable) { if (closing !== failure) failure.addSuppressed(closing) }
                    throw failure
                }
            }.also { openingOutcome = Result.success(it) }
        } catch (failure: CancellationException) { openingOutcome = Result.failure(failure); throw failure }
        catch (failure: Exception) {
            val issue = (failure as? FileOperationException)?.issue ?: if (failure is SourceReadException && io.isAdmissionBusy(failure))
                FileOperationIssue.BUSY else FileOperationIssue.RECOVERY_REQUIRED
            val rejected = FileOperationException(issue, failure)
            openingOutcome = Result.failure(rejected)
            mutableState.value = FileOperationsState.Unavailable(issue, priorAbsent)
            try { withContext(NonCancellable) {
                host.updateRecoveryBlock(!priorAbsent || PlaybackEngineReleaseGuard.process.hasUnconfirmedRelease())
            } } catch (reporting: Throwable) { if (reporting !== rejected) rejected.addSuppressed(reporting) }
            throw rejected
        } catch (failure: Throwable) { openingOutcome = Result.failure(failure); throw failure }
        finally {
            // Retire the active field before resuming bound waiters; later retries own a new receipt.
            synchronized(openingAdmission) {
                if (activeOpening === proposed) activeOpening = null
                opening.unlock()
            }
            proposed.complete(checkNotNull(openingOutcome))
        }
    }

    private suspend fun refreshState() {
        val admissionContext = currentCoroutineContext()
        withContext(NonCancellable) {
            val ready = components ?: return@withContext
            try {
                val snapshot = journalRead(admissionContext = admissionContext) {
                    JournalReadiness(ready.journal.pendingSystemDeletion(), ready.journal.hasUncoordinatedWork(),
                        ready.journal.hasUncoordinatedPlaybackWork())
                }
                withContext(Dispatchers.Main.immediate) { systemDeletion.restoreJournalTicket(snapshot.ticket) }
                val blocked = snapshot.playbackBlocked || PlaybackEngineReleaseGuard.process.hasUnconfirmedRelease() ||
                    withContext(Dispatchers.Main.immediate) { host.hasUnconfirmedClosure() }
                mutableState.value = FileOperationsState.Ready(snapshot.pending || blocked)
                host.updateRecoveryBlock(blocked)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                val issue = (failure as? FileOperationException)?.issue ?: if (failure is SourceReadException && io.isAdmissionBusy(failure))
                    FileOperationIssue.BUSY else FileOperationIssue.RECOVERY_REQUIRED
                mutableState.value = FileOperationsState.Unavailable(issue, priorJournalAbsent = false)
                host.updateRecoveryBlock(true)
                throw FileOperationException(issue, failure)
            }
        }
    }

    private suspend fun synchronizeSystemDeletion(journal: FileOperationJournal) {
        val ticket = journalRead { journal.pendingSystemDeletion() }
        withContext(Dispatchers.Main.immediate) { systemDeletion.restoreJournalTicket(ticket) }
    }

    private data class JournalReadiness(val ticket: FileSystemDeletionTicket?, val pending: Boolean, val playbackBlocked: Boolean)

    /** Only a rejected physical admission can wait; an admitted action and its failure run once. */
    private suspend fun <T> journalRead(
        admissionContext: CoroutineContext? = null,
        abandoned: (T) -> Unit = {},
        action: (CancellationSignal) -> T,
    ): T {
        val waitingContext = admissionContext ?: currentCoroutineContext()
        val deadline = SystemClock.elapsedRealtime() + JOURNAL_ADMISSION_WAIT_MS
        var conflicts = 0
        while (true) {
            waitingContext.ensureActive()
            try {
                return io.read(abandoned = abandoned, admitted = { waitingContext.ensureActive() }, action = action)
            }
            catch (failure: SourceReadException) {
                if (!io.isAdmissionBusy(failure)) throw failure
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (++conflicts >= JOURNAL_ADMISSION_CONFLICTS || remaining <= 0L) throw failure
                // The deadline covers passive admission only, never journal execution or close.
                val retired = withContext(waitingContext) {
                    withTimeoutOrNull(remaining) { io.awaitIdle(); yield(); true }
                }
                if (retired != true) throw failure
            }
        }
    }

    private companion object {
        const val JOURNAL_ADMISSION_WAIT_MS = 8_000L
        const val JOURNAL_ADMISSION_CONFLICTS = 8
    }
}
