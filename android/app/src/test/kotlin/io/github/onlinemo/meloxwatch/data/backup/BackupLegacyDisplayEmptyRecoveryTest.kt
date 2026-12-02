package io.github.onlinemo.meloxwatch.data.backup

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayCodec
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayPreferences
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayWriteResult
import io.github.onlinemo.meloxwatch.data.themes.ThemeCatalog
import io.github.onlinemo.meloxwatch.data.themes.ThemeStorageRecords
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class BackupLegacyDisplayEmptyRecoveryTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var appRoot: File
    private var fixture: NativeBackupFixture? = null
    private var journal: BackupRestoreJournal? = null
    private lateinit var directory: BackupPrivateDirectory

    @Before fun openActualOwners(): Unit = runBlocking {
        appRoot = temporary.newFolder("app")
        fixture = openFixture()
    }

    @After fun closeActualOwners(): Unit = runBlocking {
        journal?.close()
        fixture?.close()
        Unit
    }

    @Test(timeout = 30_000L)
    fun anUnplannedLegacyEmptyBeforeGetsOneIndependentCasReceipt() = runBlocking {
        exercise(BackupRestorePhase.PREPARING, BackupConfigDirection.ROLLBACK)
    }

    @Test(timeout = 30_000L)
    fun aLegacyNoopAckZeroKeepsItsHistoryDuringRollbackCompatibility() = runBlocking {
        exercise(BackupRestorePhase.CONFIGURING, BackupConfigDirection.ROLLBACK)
    }

    @Test(timeout = 30_000L)
    fun aNondefaultForwardWithoutAnAttemptRemainsIntactWhenItsEmptyBeforeRollsBack() = runBlocking {
        val runtime = requireNotNull(fixture)
        val forward = BackupRecord(BackupRecordKind.PREFERENCE, "lyrics-display",
            oldDefaults().values + ("textSizeSp" to BackupCell.Decimal(24.0)))
        val run = pending(BackupRestorePhase.CONFIGURING, displayForwardWithoutAttempt = forward)
        val original = originalStep()
        assertNull(journal!!.configs().single { it.key == "lyrics-display" }.attemptBefore)
        runtime.barrier.exclusively {
            val marker = recoverLegacyDisplayEmptyCas(journal!!, runtime.configurations, runtime.io,
                BackupConfigDirection.ROLLBACK, run.archiveSha256)!!
            assertEquals(1L, marker.confirmedRevision)
            assertTrue(marker.attemptTarget.sameContent(oldDefaults()))
            assertEquals(LyricsDisplayPreferences(revision = 1L), runtime.configurations.readLyricsDisplaySnapshot().preferences)
        }
        assertOriginalStep(original, originalStep())
        reopen()
        assertTrue(journal!!.configs().single { it.key == "lyrics-display" }.forward!!.sameContent(forward))
        runtime.barrier.exclusively {
            assertEquals(1L, recoverLegacyDisplayEmptyCas(journal!!, runtime.configurations, runtime.io,
                BackupConfigDirection.ROLLBACK, run.archiveSha256)!!.confirmedRevision)
            assertEquals(LyricsDisplayPreferences(revision = 1L), runtime.configurations.readLyricsDisplaySnapshot().preferences)
        }
        assertOriginalStep(original, originalStep())
    }

    @Test(timeout = 30_000L)
    fun aMainPreparedRollbackAckReopensBeforeThePhaseTransitionAndFinishesWithItsOwnReceipt() = runBlocking {
        val runtime = requireNotNull(fixture)
        val run = pending(BackupRestorePhase.MAIN_PREPARED)
        val original = originalStep()
        runtime.barrier.exclusively {
            assertEquals(1L, recoverLegacyDisplayEmptyCas(journal!!, runtime.configurations, runtime.io,
                BackupConfigDirection.ROLLBACK, run.archiveSha256)!!.confirmedRevision)
        }
        assertOriginalStep(original, originalStep())
        reopen()
        assertEquals(BackupRestorePhase.MAIN_PREPARED, journal!!.readRun()!!.phase)
        runtime.barrier.exclusively {
            val saved = journal!!
            assertEquals(1L, recoverLegacyDisplayEmptyCas(saved, runtime.configurations, runtime.io,
                BackupConfigDirection.ROLLBACK, run.archiveSha256)!!.confirmedRevision)
            assertEquals(LyricsDisplayPreferences(revision = 1L), runtime.configurations.readLyricsDisplaySnapshot().preferences)
            saved.beginRollback(run.id)
            for (step in saved.configs().filter { it.key != "lyrics-display" }) {
                saved.planConfig(run.id, BackupConfigDirection.ROLLBACK, step.before, step.before.record)
                saved.confirmConfig(run.id, step.before)
            }
            saved.finishDirectionAfterLegacyDisplayEmptyCas(run.id, BackupConfigDirection.ROLLBACK, cleanup())
        }
        assertOriginalStep(original, originalStep())
        reopen()
        assertEquals(BackupRestorePhase.FINISHING_ROLLBACK, journal!!.readRun()!!.phase)
        assertEquals(1L, journal!!.legacyDisplayEmptyCas()!!.confirmedRevision)
        assertOriginalStep(original, originalStep())
        journal!!.clearFinished(run.id)
        reopen()
        assertNull(journal!!.readRun())
        assertNull(journal!!.legacyDisplayEmptyCas())
    }

    @Test(timeout = 30_000L)
    fun finishingForwardMaterializesTheAcceptedLegacyDefaultWithoutChangingAckZero() = runBlocking {
        exercise(BackupRestorePhase.FINISHING_FORWARD, BackupConfigDirection.FORWARD)
    }

    @Test(timeout = 30_000L)
    fun finishingRollbackMaterializesTheOldBeforeWithoutChangingAckZero() = runBlocking {
        exercise(BackupRestorePhase.FINISHING_ROLLBACK, BackupConfigDirection.ROLLBACK)
    }

    @Test(timeout = 30_000L)
    fun anActualCommitBeforeTheIndependentJournalAckIsReadBackWithoutAnotherWrite() = runBlocking {
        val runtime = requireNotNull(fixture)
        val run = pending(BackupRestorePhase.PREPARING)
        val saved = requireNotNull(journal)
        val original = originalStep()
        runtime.barrier.exclusively {
            val snapshot = runtime.configurations.readLyricsDisplaySnapshot()
            assertTrue(!snapshot.persisted)
            saved.planLegacyDisplayEmptyCas(run.id, BackupConfigDirection.ROLLBACK,
                BackupConfigVersion(snapshot.preferences.revision, BackupPreferencesCodec.display(snapshot.preferences)), run.archiveSha256)
            assertTrue(runtime.display.materializeLegacyEmptyForBackup() is LyricsDisplayWriteResult.Saved)
            assertNull(saved.legacyDisplayEmptyCas()!!.confirmedRevision)
        }
        reopen()
        runtime.barrier.exclusively {
            val confirmed = recoverLegacyDisplayEmptyCas(requireNotNull(journal), runtime.configurations, runtime.io,
                BackupConfigDirection.ROLLBACK, run.archiveSha256)!!
            assertEquals(1L, confirmed.confirmedRevision)
            assertEquals(LyricsDisplayPreferences(revision = 1L), runtime.configurations.readLyricsDisplaySnapshot().preferences)
            assertOriginalStep(original, originalStep())
        }
    }

    @Test(timeout = 30_000L)
    fun aPersistedReferenceAtTheSameRevisionNeverReceivesAnEmptyCompatibilityMarker() = runBlocking {
        fixture?.close()
        fixture = null
        val preferencesFile = File(appRoot, "preferences/lyrics-display.preferences_pb")
        checkNotNull(preferencesFile.parentFile).mkdirs()
        val seedScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val seed = PreferenceDataStoreFactory.create(scope = seedScope) { preferencesFile }
            seed.updateData { LyricsDisplayCodec.encode(LyricsDisplayPreferences.referenceDefaults()) }
        } finally { seedScope.coroutineContext[Job]!!.cancelAndJoin() }
        fixture = openFixture()
        val runtime = requireNotNull(fixture)
        val run = pending(BackupRestorePhase.CONFIGURING)
        val original = originalStep()
        val bytes = preferencesFile.readBytes()
        runtime.barrier.exclusively {
            val snapshot = runtime.configurations.readLyricsDisplaySnapshot()
            assertTrue(snapshot.persisted)
            assertEquals(0L, snapshot.preferences.revision)
            assertNull(recoverLegacyDisplayEmptyCas(requireNotNull(journal), runtime.configurations, runtime.io,
                BackupConfigDirection.ROLLBACK, run.archiveSha256))
            assertNull(requireNotNull(journal).legacyDisplayEmptyCas())
            assertEquals(LyricsDisplayPreferences.referenceDefaults(), runtime.configurations.readLyricsDisplaySnapshot().preferences)
        }
        assertArrayEquals(bytes, preferencesFile.readBytes())
        assertOriginalStep(original, originalStep())
    }

    @Test(timeout = 30_000L)
    fun aVerifiedV2JournalMigratesWithoutChangingAnyOriginalConfigColumn() = runBlocking {
        pending(BackupRestorePhase.CONFIGURING)
        val original = originalStep()
        journal!!.close(); journal = null
        raw { connection -> connection.execute("DROP TABLE legacy_display_empty_cas"); connection.execute("PRAGMA user_version=2") }
        reopen()
        assertOriginalStep(original, originalStep())
        assertNull(journal!!.legacyDisplayEmptyCas())
        raw { connection -> connection.prepare("PRAGMA user_version").use { assertTrue(it.step()); assertEquals(3L, it.getLong(0)) } }
    }

    @Test(timeout = 30_000L)
    fun damagedV2StateIsRejectedBeforeCreatingTheCompatibilityTableOrAdvancingVersion() = runBlocking {
        pending(BackupRestorePhase.PREPARING)
        journal!!.close(); journal = null
        raw { connection ->
            connection.execute("DROP TABLE legacy_display_empty_cas")
            connection.execute("PRAGMA user_version=2")
            connection.execute("DROP TABLE config_steps")
        }
        expectBackupIssue(BackupIssue.RECOVERY_REQUIRED) { BackupRestoreJournal.open(directory).close() }
        raw { connection ->
            connection.prepare("PRAGMA user_version").use { assertTrue(it.step()); assertEquals(2L, it.getLong(0)) }
            connection.prepare("SELECT COUNT(*) FROM sqlite_schema WHERE name IN ('config_steps','legacy_display_empty_cas')").use {
                assertTrue(it.step()); assertEquals(0L, it.getLong(0))
            }
        }
    }

    @Test(timeout = 30_000L)
    fun changingAnOldAckAfterCompatibilityPlanningInvalidatesItsOriginalColumnFingerprint() = runBlocking {
        val runtime = requireNotNull(fixture)
        val run = pending(BackupRestorePhase.CONFIGURING)
        runtime.barrier.exclusively {
            assertEquals(1L, recoverLegacyDisplayEmptyCas(journal!!, runtime.configurations, runtime.io,
                BackupConfigDirection.ROLLBACK, run.archiveSha256)!!.confirmedRevision)
        }
        journal!!.close(); journal = null
        raw { connection -> connection.execute("UPDATE config_steps SET confirmedRevision=1 WHERE configKey='lyrics-display'") }
        expectBackupIssue(BackupIssue.RECOVERY_REQUIRED) { BackupRestoreJournal.open(directory).close() }
        raw { connection -> connection.prepare("SELECT confirmedRevision FROM config_steps WHERE configKey='lyrics-display'").use {
            assertTrue(it.step()); assertEquals(1L, it.getLong(0))
        } }
    }

    @Test(timeout = 30_000L)
    fun anOrphanedIndependentCompatibilityReceiptNeverCreatesAFreshRun() = runBlocking {
        val runtime = requireNotNull(fixture)
        val run = pending(BackupRestorePhase.PREPARING)
        runtime.barrier.exclusively {
            recoverLegacyDisplayEmptyCas(journal!!, runtime.configurations, runtime.io,
                BackupConfigDirection.ROLLBACK, run.archiveSha256)
        }
        journal!!.close(); journal = null
        raw { connection ->
            connection.execute("DELETE FROM config_steps")
            connection.execute("DELETE FROM restore_run")
        }
        expectBackupIssue(BackupIssue.RECOVERY_REQUIRED) { BackupRestoreJournal.open(directory).close() }
        raw { connection -> connection.prepare("SELECT (SELECT COUNT(*) FROM restore_run),(SELECT COUNT(*) FROM legacy_display_empty_cas)").use {
            assertTrue(it.step()); assertEquals(0L, it.getLong(0)); assertEquals(1L, it.getLong(1))
        } }
    }

    @Test(timeout = 30_000L)
    fun mismatchedCompatibilityPhaseAndDirectionAreRejectedBeforeAnEmptyWrite() = runBlocking {
        val runtime = requireNotNull(fixture)
        val run = pending(BackupRestorePhase.PREPARING)
        runtime.barrier.exclusively {
            val empty = runtime.configurations.readLyricsDisplaySnapshot()
            assertTrue(!empty.persisted)
            journal!!.planLegacyDisplayEmptyCas(run.id, BackupConfigDirection.ROLLBACK,
                BackupConfigVersion(empty.preferences.revision, BackupPreferencesCodec.display(empty.preferences)), run.archiveSha256)
        }
        journal!!.close(); journal = null
        for (mutation in listOf("direction=0", "entryPhase=1")) {
            raw { connection ->
                connection.execute("UPDATE legacy_display_empty_cas SET direction=1,entryPhase=0")
                connection.execute("UPDATE legacy_display_empty_cas SET " + mutation)
            }
            expectBackupIssue(BackupIssue.RECOVERY_REQUIRED) { BackupRestoreJournal.open(directory).close() }
            runtime.barrier.exclusively {
                val empty = runtime.configurations.readLyricsDisplaySnapshot()
                assertTrue(!empty.persisted)
                assertEquals(LyricsDisplayPreferences.referenceDefaults(), empty.preferences)
            }
        }
    }

    private suspend fun exercise(phase: BackupRestorePhase, direction: BackupConfigDirection) {
        val runtime = requireNotNull(fixture)
        val run = pending(phase)
        val original = originalStep()
        runtime.barrier.exclusively {
            val empty = runtime.configurations.readLyricsDisplaySnapshot()
            assertTrue(!empty.persisted)
            assertEquals(LyricsDisplayPreferences.referenceDefaults(), empty.preferences)
            val marker = recoverLegacyDisplayEmptyCas(journal!!, runtime.configurations, runtime.io, direction, run.archiveSha256)!!
            assertEquals(1L, marker.confirmedRevision)
            assertEquals(direction, marker.direction)
            assertEquals(phase, marker.entryPhase)
            assertEquals(run.archiveSha256, marker.archiveSha256)
            val actual = runtime.configurations.readLyricsDisplaySnapshot()
            assertTrue(actual.persisted)
            assertEquals(LyricsDisplayPreferences(revision = 1L), actual.preferences)
        }
        assertOriginalStep(original, originalStep())
        assertEquals(if (phase == BackupRestorePhase.PREPARING) null else 0L,
            journal!!.configs().single { it.key == "lyrics-display" }.confirmedRevision)
        reopen()
        runtime.barrier.exclusively {
            val repeated = recoverLegacyDisplayEmptyCas(journal!!, runtime.configurations, runtime.io, direction, run.archiveSha256)!!
            assertEquals(1L, repeated.confirmedRevision)
            assertEquals(LyricsDisplayPreferences(revision = 1L), runtime.configurations.readLyricsDisplaySnapshot().preferences)
        }
        assertOriginalStep(original, originalStep())
    }

    private suspend fun openFixture(): NativeBackupFixture {
        val opened = NativeBackupFixture(RuntimeEnvironment.getApplication() as Context, appRoot)
        fixture = opened
        assertTrue(opened.coordinator.initializeStorage() is BackupStartupState.Ready)
        return opened
    }

    private fun pending(phase: BackupRestorePhase, displayForwardWithoutAttempt: BackupRecord? = null): BackupRestoreRun {
        directory = BackupPrivateDirectory.open(temporary.newFolder("journal"))
        val saved = BackupRestoreJournal.open(directory).also { journal = it }
        val incoming = directory.newGeneration()
        val before = directory.newGeneration()
        saved.registerGeneration(incoming.ownership()); saved.registerGeneration(before.ownership())
        val versions = BackupTestFixtures.preferences() + ("lyrics-display" to BackupConfigVersion(0L, oldDefaults()))
        val run = BackupRestoreRun(stableUuid("legacy-empty-run", incoming.root.name), stableUuid("legacy-empty-export", incoming.root.name),
            BackupTestFixtures.ARCHIVE_SHA256, incoming.root.name, before.root.name, setOf(BackupScope.PREFERENCES),
            BackupMergeMode.REPLACE_SELECTED, "1".repeat(64))
        saved.begin(run, versions, ThemeStorageRecords.encode(ThemeCatalog()))
        if (phase != BackupRestorePhase.PREPARING) {
            saved.configureTargets(run.id, versions.mapValues { (key, version) ->
                if (key == "lyrics-display") displayForwardWithoutAttempt ?: version.record else version.record
            })
            for ((key, version) in versions) {
                if (key == "lyrics-display" && displayForwardWithoutAttempt != null) continue
                saved.planConfig(run.id, BackupConfigDirection.FORWARD, version, version.record)
                saved.confirmConfig(run.id, version)
            }
        }
        if (phase in setOf(BackupRestorePhase.MAIN_PREPARED, BackupRestorePhase.FINISHING_FORWARD)) {
            val target = directory.newGeneration(); saved.registerGeneration(target.ownership())
            saved.prepareMain(run.id, target.root.name, "2".repeat(64), mapOf(
                "mainMissingReferences" to BackupCell.Integer(0), "resourceMissingReferences" to BackupCell.Integer(0)))
            if (phase == BackupRestorePhase.FINISHING_FORWARD) saved.finishDirection(run.id, BackupConfigDirection.FORWARD, cleanup())
        } else if (phase == BackupRestorePhase.FINISHING_ROLLBACK) {
            saved.beginRollback(run.id)
            for ((_, version) in versions) {
                saved.planConfig(run.id, BackupConfigDirection.ROLLBACK, version, version.record)
                saved.confirmConfig(run.id, version)
            }
            saved.finishDirection(run.id, BackupConfigDirection.ROLLBACK, cleanup())
        }
        assertEquals(phase, saved.readRun()!!.phase)
        return run
    }

    private fun oldDefaults() = BackupRecord(BackupRecordKind.PREFERENCE, "lyrics-display", mapOf(
        "textSizeSp" to BackupCell.Decimal(18.0), "blockSpacingDp" to BackupCell.Decimal(12.0),
        "alignment" to BackupCell.Text("CENTER"), "anchorFraction" to BackupCell.Decimal(0.5),
        "horizontalMarginDp" to BackupCell.Decimal(0.0), "showTranslation" to BackupCell.Flag(true),
        "emphasizeWords" to BackupCell.Flag(false), "legacyKeepScreenOn" to BackupCell.Flag(false)))

    private fun cleanup() = mapOf("themeCleanupRevision" to BackupCell.Integer(0), "themeCleanupAddedCount" to BackupCell.Integer(0))

    private fun reopen() {
        journal?.close()
        journal = BackupRestoreJournal.open(directory)
    }

    private class OriginalStep(val revisions: List<Long?>, val payloads: List<ByteArray?>)

    private fun originalStep(): OriginalStep = raw { connection ->
        connection.prepare("SELECT beforeRevision,direction,attemptRevision,confirmedRevision,beforePayload,forwardPayload,attemptBefore,attemptTarget FROM config_steps WHERE configKey='lyrics-display'").use { row ->
            check(row.step())
            OriginalStep((0..3).map { if (row.isNull(it)) null else row.getLong(it) },
                (4..7).map { if (row.isNull(it)) null else row.getBlob(it) })
        }
    }

    private fun assertOriginalStep(expected: OriginalStep, actual: OriginalStep) {
        assertEquals(expected.revisions, actual.revisions)
        for (index in expected.payloads.indices) {
            val before = expected.payloads[index]
            val after = actual.payloads[index]
            if (before == null) assertNull(after) else assertArrayEquals(before, after)
        }
    }

    private fun <T> raw(action: (androidx.sqlite.SQLiteConnection) -> T): T =
        BundledSQLiteDriver().open(directory.child("restore.db").absolutePath).use(action)
}
