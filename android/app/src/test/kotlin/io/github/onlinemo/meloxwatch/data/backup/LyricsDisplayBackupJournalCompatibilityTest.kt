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

    @Test(timeout = 30_000L)
    fun persistedLegacyAppearanceAndBackgroundBeforeTargetsAndAcknowledgmentsKeepTheirExactBytes() {
        val root = BackupPrivateDirectory.open(temporary.newFolder())
        var journal = BackupRestoreJournal.open(root)
        try {
            val beforeBytes = mapOf("appearance" to AppearanceBackgroundLegacyFixtures.appearancePortable(),
                "background" to AppearanceBackgroundLegacyFixtures.backgroundPortable())
            val targetBytes = mapOf("appearance" to AppearanceBackgroundLegacyFixtures.appearanceTarget(),
                "background" to AppearanceBackgroundLegacyFixtures.backgroundTarget())
            val revisions = mapOf("appearance" to 41L, "background" to 51L)
            val configurations = BackupTestFixtures.preferences() + beforeBytes.mapValues { (key, bytes) ->
                BackupConfigVersion(revisions.getValue(key), BackupJsonCodec.readRecord(bytes))
            }
            val incoming = root.newGeneration()
            val before = root.newGeneration()
            journal.registerGeneration(incoming.ownership())
            journal.registerGeneration(before.ownership())
            val run = BackupRestoreRun(stableUuid("appearance-background-compat-run", incoming.root.name),
                stableUuid("appearance-background-compat-export", incoming.root.name), BackupTestFixtures.ARCHIVE_SHA256,
                incoming.root.name, before.root.name, setOf(BackupScope.PREFERENCES), BackupMergeMode.REPLACE_SELECTED,
                "1".repeat(64))
            journal.begin(run, configurations, ThemeStorageRecords.encode(ThemeCatalog()))
            val targets = configurations.mapValues { (key, value) -> targetBytes[key]?.let { bytes -> BackupJsonCodec.readRecord(bytes) } ?: value.record }
            journal.configureTargets(run.id, targets)
            for (key in beforeBytes.keys) journal.planConfig(run.id, BackupConfigDirection.FORWARD,
                configurations.getValue(key), targets.getValue(key))
            val originals = beforeBytes.keys.associateWith { key -> payloads(root, key).also { saved ->
                assertArrayEquals(beforeBytes.getValue(key), saved.getValue("beforePayload"))
                assertArrayEquals(beforeBytes.getValue(key), saved.getValue("attemptBefore"))
                assertArrayEquals(targetBytes.getValue(key), saved.getValue("forwardPayload"))
                assertArrayEquals(targetBytes.getValue(key), saved.getValue("attemptTarget"))
            } }
            journal.close()
            journal = BackupRestoreJournal.open(root)
            for (key in beforeBytes.keys) {
                val pending = journal.configs().single { it.key == key }
                assertEquals(revisions.getValue(key), pending.before.revision)
                assertNull(pending.confirmedRevision)
                assertTrue(pending.before.record.sameContent(configurations.getValue(key).record))
                assertTrue(pending.attemptTarget!!.sameContent(targets.getValue(key)))
                assertPayloadsEqual(originals.getValue(key), payloads(root, key))
                journal.confirmConfig(run.id, BackupConfigVersion(revisions.getValue(key) + 1L, targets.getValue(key)))
            }
            journal.close()
            journal = BackupRestoreJournal.open(root)
            for (key in beforeBytes.keys) {
                assertEquals(revisions.getValue(key) + 1L, journal.configs().single { it.key == key }.confirmedRevision)
                assertPayloadsEqual(originals.getValue(key), payloads(root, key))
            }
            assertEquals(run.archiveSha256, journal.readRun()!!.archiveSha256)
        } finally { journal.close() }
    }

    @Test(timeout = 30_000L)
    fun volumeButtonForwardAndRollbackRetainVersionTwoAndThreeJournalImages() {
        val root = BackupPrivateDirectory.open(temporary.newFolder())
        var journal = BackupRestoreJournal.open(root)
        try {
            val options = AppearanceBackgroundLegacyFixtures.appearance.options.copy(shrinkPaused = true, showArtist = false)
            val before = BackupConfigVersion(41L, BackupPreferencesCodec.appearance(options))
            val target = BackupPreferencesCodec.appearance(options.copy(showVolumeButton = false))
            assertEquals(BackupCell.Integer(2L), before.record.values["appearanceVersion"])
            assertEquals(BackupCell.Integer(3L), target.values["appearanceVersion"])
            val configurations = BackupTestFixtures.preferences() + ("appearance" to before)
            val incoming = root.newGeneration()
            val baseline = root.newGeneration()
            journal.registerGeneration(incoming.ownership())
            journal.registerGeneration(baseline.ownership())
            val run = BackupRestoreRun(stableUuid("volume-appearance-run", incoming.root.name),
                stableUuid("volume-appearance-export", incoming.root.name), BackupTestFixtures.ARCHIVE_SHA256,
                incoming.root.name, baseline.root.name, setOf(BackupScope.PREFERENCES), BackupMergeMode.REPLACE_SELECTED,
                "1".repeat(64))
            journal.begin(run, configurations, ThemeStorageRecords.encode(ThemeCatalog()))
            journal.configureTargets(run.id, configurations.mapValues { if (it.key == "appearance") target else it.value.record })
            journal.planConfig(run.id, BackupConfigDirection.FORWARD, before, target)
            val originals = payloads(root, "appearance")
            assertArrayEquals(BackupJsonCodec.record(before.record), originals.getValue("beforePayload"))
            assertArrayEquals(BackupJsonCodec.record(target), originals.getValue("forwardPayload"))
            journal.close()
            journal = BackupRestoreJournal.open(root)
            val pending = journal.configs().single { it.key == "appearance" }
            assertNull(pending.confirmedRevision)
            assertTrue(pending.before.record.sameContent(before.record))
            assertTrue(pending.attemptTarget!!.sameContent(target))
            assertPayloadsEqual(originals, payloads(root, "appearance"))
            val accepted = BackupConfigVersion(42L, target)
            journal.confirmConfig(run.id, accepted)
            journal.beginRollback(run.id)
            journal.planConfig(run.id, BackupConfigDirection.ROLLBACK, accepted, before.record)
            journal.confirmConfig(run.id, BackupConfigVersion(43L, before.record))
            journal.close()
            journal = BackupRestoreJournal.open(root)
            val restored = journal.configs().single { it.key == "appearance" }
            assertEquals(BackupConfigDirection.ROLLBACK, restored.direction)
            assertEquals(43L, restored.confirmedRevision)
            assertTrue(restored.attemptTarget!!.sameContent(before.record))
            assertArrayEquals(originals.getValue("beforePayload"), payloads(root, "appearance").getValue("beforePayload"))
            assertArrayEquals(originals.getValue("forwardPayload"), payloads(root, "appearance").getValue("forwardPayload"))
        } finally { journal.close() }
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

    private fun payloads(root: BackupPrivateDirectory, key: String = "lyrics-display"): Map<String, ByteArray> =
        BundledSQLiteDriver().open(root.child("restore.db").absolutePath).use { connection ->
            connection.prepare("SELECT beforePayload,forwardPayload,attemptBefore,attemptTarget FROM config_steps WHERE configKey=?").use {
                it.bindText(1, key)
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
