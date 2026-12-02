package io.github.onlinemo.meloxwatch.data.backup

import android.os.CancellationSignal
import io.github.onlinemo.meloxwatch.data.local.LocalProviderIo
import io.github.onlinemo.meloxwatch.data.local.SourceReadException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Only recovery of an already accepted run calls this action. The caller has verified the original
 * journal/resource ownership and committed main digest; the unchanged archive hash binds that run.
 * No operation, owner or queue survives this caller. Original config_steps receipts stay untouched.
 */
internal suspend fun recoverLegacyDisplayEmptyCas(
    journal: BackupRestoreJournal,
    configurations: BackupNativeConfigBridge,
    io: LocalProviderIo,
    direction: BackupConfigDirection,
    verifiedArchiveSha256: String,
): BackupLegacyDisplayEmptyCas? {
    currentCoroutineContext().ensureActive()
    val run = legacyDisplayJournalIo(io) { it.throwIfCanceled(); journal.readRun() }
        ?: throw BackupException(BackupIssue.RECOVERY_REQUIRED)
    if (run.archiveSha256 != verifiedArchiveSha256) throw BackupException(BackupIssue.RECOVERY_REQUIRED)
    val existing = legacyDisplayJournalIo(io) { it.throwIfCanceled(); journal.legacyDisplayEmptyCas() }
    val planned = if (existing != null) existing else {
        if (!legacyDisplayJournalIo(io) { it.throwIfCanceled(); journal.canPlanLegacyDisplayEmptyCas(run.id, direction) }) return null
        val empty = configurations.readLyricsDisplaySnapshot()
        if (empty.persisted || empty.preferences.revision != 0L) return null
        val before = BackupConfigVersion(empty.preferences.revision, BackupPreferencesCodec.display(empty.preferences))
        legacyDisplayJournalIo(io) { it.throwIfCanceled();
            journal.planLegacyDisplayEmptyCas(run.id, direction, before, verifiedArchiveSha256)
        }
    }
    if (planned.direction != direction) throw BackupException(BackupIssue.RECOVERY_REQUIRED)
    val snapshot = configurations.readLyricsDisplaySnapshot()
    val current = BackupConfigVersion(snapshot.preferences.revision, BackupPreferencesCodec.display(snapshot.preferences))
    val accepted = when {
        snapshot.persisted && current.revision == 1L && current.record.sameContent(planned.attemptTarget) -> current
        planned.confirmedRevision == null && !snapshot.persisted && current.revision == 0L &&
            current.record.sameContent(planned.attemptBefore.record) -> configurations.materializeLegacyEmptyDisplay(planned.attemptBefore)
        else -> throw BackupException(BackupIssue.RECOVERY_REQUIRED)
    }
    legacyDisplayJournalIo(io) { it.throwIfCanceled(); journal.confirmLegacyDisplayEmptyCas(run.id, accepted) }
    return legacyDisplayJournalIo(io) { it.throwIfCanceled(); journal.legacyDisplayEmptyCas() }
        ?.takeIf { it.confirms(accepted, direction) } ?: throw BackupException(BackupIssue.RECOVERY_REQUIRED)
}

/** 同既有 journal IO 准入一样等真实 worker 退出，不让取消提前释放文件所有者。 */
private suspend fun <T> legacyDisplayJournalIo(io: LocalProviderIo, action: (CancellationSignal) -> T): T {
    val admitted = AtomicBoolean(false)
    try { return io.read(admitted = { admitted.set(true) }, action = action) }
    catch (failure: SourceReadException) { throw (failure.cause as? BackupException) ?: failure }
    finally { if (admitted.get()) withContext(NonCancellable) { io.awaitIdle() } }
}
