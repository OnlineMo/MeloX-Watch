package io.github.onlinemo.meloxwatch.data.library.relink

import io.github.onlinemo.meloxwatch.data.backup.BackupMutationBarrier
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationsRuntime
import io.github.onlinemo.meloxwatch.data.library.LibraryException
import io.github.onlinemo.meloxwatch.data.library.LibraryIssue
import io.github.onlinemo.meloxwatch.data.local.LocalProviderIo
import io.github.onlinemo.meloxwatch.data.queue.RoomQueueStore
import io.github.onlinemo.meloxwatch.model.TrackKey
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/** One explicit intent owns a bounded preview; file bytes and URI retention stay separate. */
internal class LocalMissingLocationRelinker(
    private val store: RoomLocalRelinkStore,
    private val queues: RoomQueueStore,
    private val files: FileOperationsRuntime,
    private val barrier: BackupMutationBarrier,
    private val io: LocalProviderIo,
    private val verifier: LocalRelinkTargetVerifier,
) {
    private val owner = Mutex()
    private val pending = AtomicReference<Intent?>(null)
    private val lastCommitted = AtomicReference<LocalRelinkReceipt?>(null)
    private sealed interface Intent { val token: String }
    private data class Relink(override val token: String, val input: LocalRelinkInput,
        val snapshot: RoomLocalRelinkStore.Snapshot) : Intent
    private data class Undo(override val token: String, val operationId: String,
        val snapshot: RoomLocalRelinkStore.Snapshot) : Intent

    suspend fun prepare(key: TrackKey, selected: LocalRelinkInput, isCurrent: () -> Boolean): LocalRelinkPreview = owned {
        pending.set(null)
        files.withExclusiveLibraryMutation {
            withOwnReads {
                val checked = verifier.verify(selected)
                requireCurrent(isCurrent)
                val snapshot = store.snapshot(key, checked)
                requireCurrent(isCurrent)
                val token = UUID.randomUUID().toString()
                val intent = Relink(token, checked, snapshot)
                pending.set(intent)
                LocalRelinkPreview(token, key, snapshot.originalTitle,
                    checked.metadata.title ?: checked.observation.root.displayName,
                    snapshot.match, snapshot.oldLocations, snapshot.otherTargetTracks, snapshot.queueEntries,
                    snapshot.playlistReferences, snapshot.favoriteReferences, snapshot.historyReferences)
            }
        }
    }

    suspend fun confirm(preview: LocalRelinkPreview, playbackPauseAccepted: Boolean,
        unverifiedContentAccepted: Boolean, isCurrent: () -> Boolean): LocalRelinkReceipt = owned {
        acknowledge(preview.token, preview.trackKey, undo = false) {
            val intent = pending.get() as? Relink
            if (intent == null || intent.token != preview.token) {
                return@acknowledge store.receipt(preview.token)?.takeIf { it.trackKey == preview.trackKey }
                    ?: throw LibraryException(LibraryIssue.CONFLICT)
            }
            if (!playbackPauseAccepted || intent.snapshot.match != LocalRelinkMatch.VERIFIED_MATCH && !unverifiedContentAccepted) {
                throw LibraryException(LibraryIssue.INVALID_INPUT)
            }
            requireCurrent(isCurrent)
            maintenance {
                withOwnReads {
                    val checked = verifier.verify(intent.input)
                    requireCurrent(isCurrent)
                    if (pending.get() !== intent) throw CancellationException("Relink intent retired")
                    // Once admitted, the exact transaction/receipt finish before maintenance releases.
                    // A late cancellation cannot report a committed operation as uncommitted.
                    withContext(NonCancellable) {
                        store.apply(intent.token, intent.snapshot, checked).also {
                            lastCommitted.set(it)
                            pending.compareAndSet(intent, null)
                        }
                    }
                }
            }
        }
    }

    suspend fun prepareUndo(operationId: String, isCurrent: () -> Boolean): LocalRelinkUndoPreview = owned {
        pending.set(null)
        files.withExclusiveLibraryMutation {
            val (operation, snapshot) = store.prepareUndo(operationId)
            requireCurrent(isCurrent)
            val token = UUID.randomUUID().toString()
            pending.set(Undo(token, operationId, snapshot))
            LocalRelinkUndoPreview(token, operationId, snapshot.trackKey, operation.beforeDisplayTitle,
                snapshot.originalTitle, operation.oldLocations, snapshot.queueEntries)
        }
    }

    suspend fun confirmUndo(preview: LocalRelinkUndoPreview, playbackPauseAccepted: Boolean,
        isCurrent: () -> Boolean): LocalRelinkReceipt = owned {
        acknowledge(preview.operationId, preview.trackKey, undo = true) {
            val intent = pending.get() as? Undo
            if (intent == null || intent.token != preview.token || intent.operationId != preview.operationId) {
                val receipt = store.receipt(preview.operationId)
                return@acknowledge receipt?.takeIf { it.undone && it.trackKey == preview.trackKey }
                    ?: throw LibraryException(LibraryIssue.CONFLICT)
            }
            if (!playbackPauseAccepted) throw LibraryException(LibraryIssue.INVALID_INPUT)
            requireCurrent(isCurrent)
            maintenance {
                requireCurrent(isCurrent)
                if (pending.get() !== intent) throw CancellationException("Relink undo intent retired")
                withContext(NonCancellable) {
                    store.undo(intent.operationId, intent.snapshot).also {
                        lastCommitted.set(it)
                        pending.compareAndSet(intent, null)
                    }
                }
            }
        }
    }

    fun discard() { pending.set(null) }
    suspend fun history(key: TrackKey, after: String? = null) = store.history(key, after)

    /** Read the durable result when a cancelled outer continuation loses the native acknowledgement. */
    private suspend fun acknowledge(operationId: String, key: TrackKey, undo: Boolean,
        action: suspend () -> LocalRelinkReceipt): LocalRelinkReceipt {
        try { return action() }
        catch (cancelled: CancellationException) {
            lastCommitted.get()?.takeIf { it.operationId == operationId && it.trackKey == key && (!undo || it.undone) }
                ?.let { return it }
            val committed = withContext(NonCancellable) { store.receipt(operationId) }
            if (committed != null && committed.trackKey == key && (!undo || committed.undone)) return committed
            throw cancelled
        }
    }

    private suspend fun <T> maintenance(action: suspend () -> T): T = files.withExclusiveLibraryMutation {
        files.withClosedPlayback { reservation ->
            queues.withFileLibraryRestore(reservation) {
                barrier.exclusively {
                    reservation.requireClosedResources()
                    action().also { reservation.requireClosedResources() }
                }
            }
        }
    }

    private suspend fun <T> withOwnReads(action: suspend () -> T): T {
        val retirement = io.trackReads()
        try { return withContext(retirement) { action() } }
        finally { withContext(NonCancellable) { retirement.awaitRetired() } }
    }
    private suspend fun requireCurrent(isCurrent: () -> Boolean) {
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) throw CancellationException("Relink route retired")
    }
    private suspend fun <T> owned(action: suspend () -> T): T {
        if (!owner.tryLock()) throw LibraryException(LibraryIssue.BUSY)
        try { return action() } finally { owner.unlock() }
    }
}
