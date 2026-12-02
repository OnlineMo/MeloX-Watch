package io.github.onlinemo.meloxwatch.data.backup

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayPreferences
import io.github.onlinemo.meloxwatch.data.themes.ThemeCatalog
import io.github.onlinemo.meloxwatch.data.themes.ThemeStorageRecords
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class LyricsDisplayBackupJournalCompatibilityTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test(timeout = 30_000L)
    fun legacyPendingBeforeTargetAndAcknowledgmentSurviveReopenWithoutReencoding() {
        val root = BackupPrivateDirectory.open(temporary.newFolder())
        var journal = BackupRestoreJournal.open(root)
        try {
            val before = BackupConfigVersion(41L, legacyLyricsDisplayBackupRecord())
            val (run, configurations) = begin(root, journal, before)
            val target = legacyLyricsDisplayBackupRecord(textSizeSp = 22f)
            journal.configureTargets(run.id, configurations.mapValues { if (it.key == "lyrics-display") target else it.value.record })
            journal.planConfig(run.id, BackupConfigDirection.FORWARD, before, target)
            val originalPayloads = payloads(root)
            journal.close()
            journal = BackupRestoreJournal.open(root)
            val pending = journal.configs().single { it.key == "lyrics-display" }
            assertEquals(41L, pending.before.revision)
            assertEquals(41L, pending.attemptBefore!!.revision)
            assertNull(pending.confirmedRevision)
            assertTrue(pending.before.record.sameContent(before.record))
            assertTrue(pending.attemptTarget!!.sameContent(target))
            journal.confirmConfig(run.id, BackupConfigVersion(42L, target))
            journal.close()
            journal = BackupRestoreJournal.open(root)
            assertEquals(42L, journal.configs().single { it.key == "lyrics-display" }.confirmedRevision)
            assertEquals(run.archiveSha256, journal.readRun()!!.archiveSha256)
            assertPayloadsEqual(originalPayloads, payloads(root))
        } finally { journal.close() }
    }

    @Test(timeout = 30_000L)
    fun expandedForwardAndLegacyRollbackKeepTheOriginalBeforePayload() {
        val root = BackupPrivateDirectory.open(temporary.newFolder())
        var journal = BackupRestoreJournal.open(root)
        try {
            val before = BackupConfigVersion(41L, legacyLyricsDisplayBackupRecord())
            val (run, configurations) = begin(root, journal, before)
            val target = BackupPreferencesCodec.display(LyricsDisplayPreferences.referenceDefaults())
            journal.configureTargets(run.id, configurations.mapValues { if (it.key == "lyrics-display") target else it.value.record })
            journal.planConfig(run.id, BackupConfigDirection.FORWARD, before, target)
            val originals = payloads(root)
            journal.close()
            journal = BackupRestoreJournal.open(root)
            val pending = journal.configs().single { it.key == "lyrics-display" }
            assertTrue(pending.before.record.sameContent(before.record))
            assertTrue(pending.attemptTarget!!.sameContent(target))
            assertEquals(25, pending.attemptTarget!!.values.size)
            val accepted = BackupConfigVersion(42L, target)
            journal.confirmConfig(run.id, accepted)
            journal.beginRollback(run.id)
            journal.planConfig(run.id, BackupConfigDirection.ROLLBACK, accepted, before.record)
            journal.confirmConfig(run.id, BackupConfigVersion(43L, before.record))
            journal.close()
            journal = BackupRestoreJournal.open(root)
            val rolledBack = journal.configs().single { it.key == "lyrics-display" }
            assertEquals(BackupConfigDirection.ROLLBACK, rolledBack.direction)
            assertEquals(43L, rolledBack.confirmedRevision)
            assertTrue(rolledBack.attemptTarget!!.sameContent(before.record))
            assertEquals(8, rolledBack.attemptTarget!!.values.size)
            assertArrayEquals(originals.getValue("beforePayload"), payloads(root).getValue("beforePayload"))
            assertArrayEquals(originals.getValue("forwardPayload"), payloads(root).getValue("forwardPayload"))
            assertEquals(run.archiveSha256, journal.readRun()!!.archiveSha256)
        } finally { journal.close() }
    }

    @Test(timeout = 30_000L)
    fun damagedExpandedPendingPayloadBlocksRecoveryWithoutRepairingItsBytes() {
        val root = BackupPrivateDirectory.open(temporary.newFolder())
        BackupRestoreJournal.open(root).use { journal ->
            val before = BackupConfigVersion(41L, legacyLyricsDisplayBackupRecord())
            val (run, configurations) = begin(root, journal, before)
            val target = BackupPreferencesCodec.display(LyricsDisplayPreferences.referenceDefaults())
            journal.configureTargets(run.id, configurations.mapValues { if (it.key == "lyrics-display") target else it.value.record })
            journal.planConfig(run.id, BackupConfigDirection.FORWARD, before, target)
        }
        val original = payloads(root).getValue("forwardPayload")
        val changed = original.toString(Charsets.UTF_8).replace("\"advanceMs\":200", "\"advanceMs\":801").toByteArray(Charsets.UTF_8)
        assertFalse(original.contentEquals(changed))
        BundledSQLiteDriver().open(root.child("restore.db").absolutePath).use { connection ->
            connection.prepare("UPDATE config_steps SET forwardPayload=? WHERE configKey='lyrics-display'").use {
                it.bindBlob(1, changed); it.step()
            }
        }
        expectBackupIssue(BackupIssue.RECOVERY_REQUIRED) { BackupRestoreJournal.open(root).close() }
        assertArrayEquals(changed, payloads(root).getValue("forwardPayload"))
    }

    private fun begin(root: BackupPrivateDirectory, journal: BackupRestoreJournal,
        beforeDisplay: BackupConfigVersion): Pair<BackupRestoreRun, Map<String, BackupConfigVersion>> {
        val incoming = root.newGeneration()
        val before = root.newGeneration()
        journal.registerGeneration(incoming.ownership())
        journal.registerGeneration(before.ownership())
        val configurations = BackupTestFixtures.preferences() + ("lyrics-display" to beforeDisplay)
        val run = BackupRestoreRun(stableUuid("display-compat-run", incoming.root.name),
            stableUuid("display-compat-export", incoming.root.name), BackupTestFixtures.ARCHIVE_SHA256,
            incoming.root.name, before.root.name, setOf(BackupScope.PREFERENCES), BackupMergeMode.REPLACE_SELECTED,
            "1".repeat(64))
        journal.begin(run, configurations, ThemeStorageRecords.encode(ThemeCatalog()))
        return run to configurations
    }

    private fun payloads(root: BackupPrivateDirectory): Map<String, ByteArray> =
        BundledSQLiteDriver().open(root.child("restore.db").absolutePath).use { connection ->
            connection.prepare("SELECT beforePayload,forwardPayload,attemptBefore,attemptTarget FROM config_steps WHERE configKey='lyrics-display'").use {
                check(it.step())
                mapOf("beforePayload" to it.getBlob(0), "forwardPayload" to it.getBlob(1),
                    "attemptBefore" to it.getBlob(2), "attemptTarget" to it.getBlob(3))
            }
        }

    private fun assertPayloadsEqual(expected: Map<String, ByteArray>, actual: Map<String, ByteArray>) {
        assertEquals(expected.keys, actual.keys)
        for ((key, bytes) in expected) assertArrayEquals(bytes, actual.getValue(key))
    }
}
