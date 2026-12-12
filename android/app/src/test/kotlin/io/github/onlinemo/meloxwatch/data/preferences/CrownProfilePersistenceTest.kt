package io.github.onlinemo.meloxwatch.data.preferences

import androidx.datastore.preferences.core.intPreferencesKey
import io.github.onlinemo.meloxwatch.model.PlaybackControlsPreferences
import io.github.onlinemo.meloxwatch.model.RotaryAction
import io.github.onlinemo.meloxwatch.model.RotaryOrientation
import io.github.onlinemo.meloxwatch.model.ScreenShape
import io.github.onlinemo.meloxwatch.model.UserPreferences
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CrownProfilePersistenceTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test(timeout = 30_000L)
    fun schemaEightRemainsUnknownUntilExplicitCrownOnlySaveAndRealFileReopen() = runBlocking {
        for (rotaryEnabled in listOf(true, false)) {
            val file = File(temporary.newFolder(), "player.preferences_pb")
            val expected = UserPreferences(revision = 17L, restorePosition = false, screenShape = ScreenShape.ROUND,
                playbackSpeedTenths = 17, gaplessPlayback = false, mediaButtonsEnabled = false,
                audioFocusManagement = false, bluetoothLyricsEnabled = true, metadataLookupEnabled = true,
                controls = PlaybackControlsPreferences(rotaryEnabled = rotaryEnabled, rotaryAction = RotaryAction.TRACK,
                    rotaryOrientation = RotaryOrientation.REVERSED, rotaryHaptics = true, showMainProgress = false))
            val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                createUserPreferencesDataStore(writer) { file }.updateData {
                    PreferencesCodec.encode(expected).toMutablePreferences().apply {
                        this[intPreferencesKey("schema_version")] = 8
                    }
                }
            } finally { writer.coroutineContext[Job]?.cancelAndJoin() }
            val original = file.readBytes()
            val first = Session(file)
            val saved = try {
                val ready = first.ready()
                assertEquals(expected, ready.preferences)
                assertNull(ready.recovery)
                assertNull(ready.preferences.hasCrown)
                assertArrayEquals(original, file.readBytes())
                val result = first.repository.save(ready.preferences.revision,
                    ready.preferences.asDraft().copy(hasCrown = false)) as PreferencesWriteResult.Saved
                assertEquals(expected.copy(revision = 18L, hasCrown = false), result.preferences)
                result.preferences
            } finally { first.close() }
            val second = Session(file)
            try {
                assertEquals(saved, second.ready().preferences)
                val confirmed = file.readBytes()
                assertTrue(second.repository.save(saved.revision, saved.asDraft()) is PreferencesWriteResult.Unchanged)
                assertTrue(second.repository.save(17L, expected.asDraft().copy(hasCrown = true)) is PreferencesWriteResult.Conflict)
                assertArrayEquals(confirmed, file.readBytes())
                // 同一 DataStore 的临时写入失败保留已确认的 false；仅后续明确保存才能提交 true。
                val scratch = File(file.absolutePath + ".tmp")
                assertTrue(scratch.mkdir())
                val blocker = File(scratch, "write-blocker").apply { writeText("owned crown preference write fault") }
                try {
                    val failed = second.repository.save(saved.revision, saved.asDraft().copy(hasCrown = true)) as PreferencesWriteResult.Failed
                    assertEquals(PreferencesFailure.IO, failed.failure)
                    assertEquals(saved, failed.current)
                    assertEquals(saved, second.ready().preferences)
                    assertArrayEquals(confirmed, file.readBytes())
                } finally {
                    assertTrue(blocker.delete())
                    assertTrue(scratch.delete())
                }
                val changed = second.repository.save(saved.revision, saved.asDraft().copy(hasCrown = true)) as PreferencesWriteResult.Saved
                assertEquals(saved.copy(revision = 19L, hasCrown = true), changed.preferences)
            } finally { second.close() }
            val reopened = Session(file)
            try { assertEquals(saved.copy(revision = 19L, hasCrown = true), reopened.ready().preferences) }
            finally { reopened.close() }
        }
    }

    private class Session(file: File) {
        private val actor = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val observer = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = DataStoreUserPreferencesRepository(createUserPreferencesDataStore(actor) { file }, observer)
        suspend fun ready(): PreferencesState.Ready = withTimeout(10_000L) {
            repository.state.filterIsInstance<PreferencesState.Ready>().first()
        }
        suspend fun close() {
            observer.coroutineContext[Job]?.cancelAndJoin()
            actor.coroutineContext[Job]?.cancelAndJoin()
        }
    }
}
