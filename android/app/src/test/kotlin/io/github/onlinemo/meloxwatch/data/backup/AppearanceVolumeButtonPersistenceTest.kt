package io.github.onlinemo.meloxwatch.data.backup

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.onlinemo.meloxwatch.data.fonts.LyricsFontBackupAccess
import io.github.onlinemo.meloxwatch.data.themes.AppearanceOptions
import io.github.onlinemo.meloxwatch.data.themes.AppearanceSaveResult
import io.github.onlinemo.meloxwatch.ui.themes.AppearanceOperation
import io.github.onlinemo.meloxwatch.ui.themes.AppearanceViewModel
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.annotation.SQLiteMode

/** 外观编辑和 portable 恢复共用真实 DataStore；重建只恢复草稿，不重放保存。 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [26], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@OptIn(ExperimentalCoroutinesApi::class)
class AppearanceVolumeButtonPersistenceTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var root: File
    private lateinit var fixture: NativeBackupFixture
    private var opened = false
    private val models = ViewModelStore()
    private val appearanceFile: File get() = File(root, "preferences/appearance.preferences_pb")

    @Before fun open() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        root = temporary.newFolder("app")
        openFixture()
    }

    @After fun close() {
        try {
            models.clear()
            runBlocking { if (opened) fixture.close() }
        } finally { opened = false; Dispatchers.resetMain() }
    }

    @Test(timeout = 60_000L)
    fun physicalEmptyAndCompleteLegacyVersionTwoKeepDefaultVolumeAndOriginalBytes() = runBlocking {
        val existed = appearanceFile.exists()
        val originalEmpty = if (existed) appearanceFile.readBytes() else null
        val empty = checkNotNull(fixture.appearance.read().settings)
        assertEquals(AppearanceOptions(), empty.options)
        assertTrue(empty.options.showVolumeButton)
        assertTrue(empty.options.edgeScalingEnabled)
        val unchanged = fixture.appearance.compareAndSet(empty.revision, empty.options) as AppearanceSaveResult.Saved
        assertEquals(empty, unchanged.snapshot.settings)
        assertEquals(existed, appearanceFile.exists())
        if (originalEmpty != null) assertArrayEquals(originalEmpty, appearanceFile.readBytes())

        fixture.close()
        opened = false
        val legacy = AppearanceBackgroundLegacyFixtures.appearancePreferences().toMutablePreferences().apply {
            this[intPreferencesKey("schema")] = 2
            this[booleanPreferencesKey("shrink_paused")] = true
            this[booleanPreferencesKey("show_artist")] = false
        }
        val original = Buffer().let { PreferencesSerializer.writeTo(legacy, it); it.readByteArray() }
        appearanceFile.writeBytes(original)
        openFixture()
        val expected = AppearanceBackgroundLegacyFixtures.appearance.copy(options =
            AppearanceBackgroundLegacyFixtures.appearance.options.copy(shrinkPaused = true, showArtist = false))
        assertEquals(expected, fixture.appearance.read().settings)
        assertTrue(expected.options.edgeScalingEnabled)
        val same = fixture.appearance.compareAndSet(expected.revision, expected.options) as AppearanceSaveResult.Saved
        assertEquals(expected, same.snapshot.settings)
        assertArrayEquals(original, appearanceFile.readBytes())
        reopenFixture()
        assertEquals(expected, fixture.appearance.read().settings)
        assertArrayEquals(original, appearanceFile.readBytes())
    }

    @Test(timeout = 60_000L)
    fun editorDraftRebuildSaveAndPortableRestorePreserveVolumeAndAllPriorAppearanceFields() = runBlocking {
        val originalOptions = AppearanceBackgroundLegacyFixtures.appearance.options.copy(shrinkPaused = true, showArtist = false)
        val initial = checkNotNull(fixture.appearance.read().settings)
        val seeded = fixture.appearance.compareAndSet(initial.revision, originalOptions) as AppearanceSaveResult.Saved
        val revision = checkNotNull(seeded.snapshot.settings).revision
        val originalBytes = appearanceFile.readBytes()
        val legacyDraft = arrayListOf(revision.toString(), "110", "4", "7", "true", "false", "ENGLISH")
        val oldHandle = SavedStateHandle(mapOf(DRAFT_KEY to legacyDraft))
        var model = createModel(oldHandle)
        activate(model)
        assertTrue(model.state.value.draftAppearance.showVolumeButton)
        assertTrue(model.state.value.draftAppearance.edgeScalingEnabled)
        assertEquals(legacyDraft, oldHandle.get<List<String>>(DRAFT_KEY))
        assertArrayEquals(originalBytes, appearanceFile.readBytes())
        models.clear()

        val versionTwoDraft = arrayListOf("2").apply {
            addAll(legacyDraft); add("true"); add("false")
        }
        var saved = SavedStateHandle(mapOf(DRAFT_KEY to versionTwoDraft))
        model = createModel(saved)
        activate(model)
        assertEquals(originalOptions, model.state.value.draftAppearance)
        assertEquals(versionTwoDraft, saved.get<List<String>>(DRAFT_KEY))
        assertTrue(model.changeAppearance(model.state.value.draftAppearance.copy(showVolumeButton = false)))
        val proposal = checkNotNull(saved.get<List<String>>(DRAFT_KEY))
        assertEquals(11, proposal.size)
        assertEquals("3", proposal[0])
        assertEquals("false", proposal[10])
        assertArrayEquals(originalBytes, appearanceFile.readBytes())
        saved = SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) })
        models.clear()
        model = createModel(saved)
        activate(model)
        val hidden = originalOptions.copy(showVolumeButton = false)
        assertEquals(hidden, model.state.value.draftAppearance)
        assertEquals(revision, model.state.value.appearanceBaseRevision)
        assertArrayEquals(originalBytes, appearanceFile.readBytes())
        assertTrue(model.saveAppearance())
        withTimeout(10_000L) { model.state.first { !it.busy && it.savedFeedback == AppearanceOperation.SAVE_APPEARANCE } }
        assertEquals(hidden, fixture.appearance.read().effective)
        assertEquals(3, nativePreferences()[intPreferencesKey("schema")])
        assertNull(saved.get<Any>(DRAFT_KEY))
        models.clear()
        reopenFixture()
        assertEquals(hidden, fixture.appearance.read().effective)

        withNative { fonts ->
            val before = fixture.configurations.read("appearance", fonts)
            val visibleTarget = BackupPreferencesCodec.appearance(originalOptions)
            val visible = fixture.configurations.compareAndSet(before, visibleTarget, fonts)
            assertEquals(before.revision + 1L, visible.revision)
            assertTrue(visible.record.sameContent(visibleTarget))
            assertEquals(originalOptions, fixture.appearance.read().effective)
            assertEquals(2, nativePreferences()[intPreferencesKey("schema")])
            val hiddenTarget = BackupPreferencesCodec.appearance(hidden)
            val restored = fixture.configurations.compareAndSet(visible, hiddenTarget, fonts)
            assertEquals(visible.revision + 1L, restored.revision)
            assertTrue(restored.record.sameContent(hiddenTarget))
            val unchanged = appearanceFile.readBytes()
            assertEquals(restored.revision, fixture.configurations.compareAndSet(restored, hiddenTarget, fonts).revision)
            assertArrayEquals(unchanged, appearanceFile.readBytes())
        }
        reopenFixture()
        assertEquals(hidden, fixture.appearance.read().effective)
        assertEquals(3, nativePreferences()[intPreferencesKey("schema")])
    }

    @Test(timeout = 60_000L)
    fun dynamicBlurOffSurvivesDraftRecreationRealSaveAndPortableRestoreWithoutChangingBackground() = runBlocking {
        val original = AppearanceBackgroundLegacyFixtures.appearance.options.copy(shrinkPaused = true,
            showArtist = false, showVolumeButton = false)
        val initial = checkNotNull(fixture.appearance.read().settings)
        val seeded = fixture.appearance.compareAndSet(initial.revision, original) as AppearanceSaveResult.Saved
        val revision = checkNotNull(seeded.snapshot.settings).revision
        val originalBytes = appearanceFile.readBytes()
        val background = fixture.background.read()
        var saved = SavedStateHandle()
        var model = createModel(saved)
        activate(model)
        val disabled = original.copy(dynamicBlurEnabled = false)
        assertTrue(model.changeAppearance(disabled))
        val proposal = checkNotNull(saved.get<List<String>>(DRAFT_KEY))
        assertEquals(12, proposal.size)
        assertEquals("4", proposal[0])
        assertEquals("false", proposal[11])
        assertArrayEquals(originalBytes, appearanceFile.readBytes())
        saved = SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) })
        models.clear()
        model = createModel(saved)
        activate(model)
        assertEquals(disabled, model.state.value.draftAppearance)
        assertEquals(revision, model.state.value.appearanceBaseRevision)
        assertTrue(model.state.value.appearance.effective.dynamicBlurEnabled)
        assertArrayEquals(originalBytes, appearanceFile.readBytes())
        assertTrue(model.saveAppearance())
        withTimeout(10_000L) { model.state.first { !it.busy && it.savedFeedback == AppearanceOperation.SAVE_APPEARANCE } }
        assertEquals(disabled, fixture.appearance.read().effective)
        assertEquals(4, nativePreferences()[intPreferencesKey("schema")])
        assertEquals(false, nativePreferences()[booleanPreferencesKey("dynamic_blur_enabled")])
        assertNull(saved.get<Any>(DRAFT_KEY))
        models.clear()
        reopenFixture()
        assertFalse(fixture.appearance.read().effective.dynamicBlurEnabled)

        withNative { fonts ->
            val before = fixture.configurations.read("appearance", fonts)
            val enabledRecord = BackupPreferencesCodec.appearance(original)
            val enabled = fixture.configurations.compareAndSet(before, enabledRecord, fonts)
            assertTrue(enabled.record.sameContent(enabledRecord))
            assertEquals(original, fixture.appearance.read().effective)
            assertEquals(3, nativePreferences()[intPreferencesKey("schema")])
            val disabledRecord = BackupPreferencesCodec.appearance(disabled)
            val restored = fixture.configurations.compareAndSet(enabled, disabledRecord, fonts)
            assertTrue(restored.record.sameContent(disabledRecord))
            val bytes = appearanceFile.readBytes()
            assertEquals(restored.revision, fixture.configurations.compareAndSet(restored, disabledRecord, fonts).revision)
            assertArrayEquals(bytes, appearanceFile.readBytes())
        }
        reopenFixture()
        assertEquals(disabled, fixture.appearance.read().effective)
        assertEquals(background, fixture.background.read())
    }

    @Test(timeout = 60_000L)
    fun queuePlacementSurvivesDraftRecreationRealSaveAndPortableRestoreWithDisplayPolicy() = runBlocking {
        val original = AppearanceBackgroundLegacyFixtures.appearance.options.copy(globalHapticsEnabled = false,
            alwaysOnDisplay = false, theaterMode = true, dynamicBlurEnabled = false)
        val initial = checkNotNull(fixture.appearance.read().settings)
        val seeded = fixture.appearance.compareAndSet(initial.revision, original) as AppearanceSaveResult.Saved
        val revision = checkNotNull(seeded.snapshot.settings).revision
        val originalBytes = appearanceFile.readBytes()
        val background = fixture.background.read()
        var saved = SavedStateHandle()
        var model = createModel(saved)
        activate(model)
        val reordered = original.copy(queueAfterLyrics = true)
        assertTrue(model.changeAppearance(reordered))
        val draft = checkNotNull(saved.get<List<String>>(DRAFT_KEY))
        assertEquals(19, draft.size)
        assertEquals("7", draft[0])
        assertEquals("true", draft[18])
        assertArrayEquals(originalBytes, appearanceFile.readBytes())
        saved = SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) })
        models.clear()
        model = createModel(saved)
        activate(model)
        assertEquals(reordered, model.state.value.draftAppearance)
        assertEquals(revision, model.state.value.appearanceBaseRevision)
        assertFalse(model.state.value.appearance.effective.queueAfterLyrics)
        assertArrayEquals(originalBytes, appearanceFile.readBytes())
        assertTrue(model.saveAppearance())
        withTimeout(10_000L) { model.state.first { !it.busy && it.savedFeedback == AppearanceOperation.SAVE_APPEARANCE } }
        assertEquals(reordered, fixture.appearance.read().effective)
        assertEquals(7, nativePreferences()[intPreferencesKey("schema")])
        assertNull(saved.get<Any>(DRAFT_KEY))
        models.clear()
        reopenFixture()
        assertEquals(reordered, fixture.appearance.read().effective)
        withNative { fonts ->
            val before = fixture.configurations.read("appearance", fonts)
            val originalRecord = BackupPreferencesCodec.appearance(original)
            val restoredOriginal = fixture.configurations.compareAndSet(before, originalRecord, fonts)
            assertTrue(restoredOriginal.record.sameContent(originalRecord))
            assertEquals(6, nativePreferences()[intPreferencesKey("schema")])
            val reorderedRecord = BackupPreferencesCodec.appearance(reordered)
            val restored = fixture.configurations.compareAndSet(restoredOriginal, reorderedRecord, fonts)
            assertTrue(restored.record.sameContent(reorderedRecord))
            val bytes = appearanceFile.readBytes()
            assertEquals(restored.revision, fixture.configurations.compareAndSet(restored, reorderedRecord, fonts).revision)
            assertArrayEquals(bytes, appearanceFile.readBytes())
        }
        reopenFixture()
        assertEquals(reordered, fixture.appearance.read().effective)
        assertEquals(background, fixture.background.read())
    }

    @Test(timeout = 60_000L)
    fun edgeScalingOffSurvivesDraftRecreationSaveAndPortableRestoreWithThemeAndBackground() = runBlocking {
        val original = AppearanceBackgroundLegacyFixtures.appearance.options.copy(
            shrinkPaused = true, showArtist = false, queueAfterLyrics = true)
        val initial = checkNotNull(fixture.appearance.read().settings)
        val seeded = fixture.appearance.compareAndSet(initial.revision, original) as AppearanceSaveResult.Saved
        val revision = checkNotNull(seeded.snapshot.settings).revision
        val originalBytes = appearanceFile.readBytes()
        val background = fixture.background.read()
        val theme = fixture.themes.read()
        var saved = SavedStateHandle()
        var model = createModel(saved)
        activate(model)
        val disabled = original.copy(edgeScalingEnabled = false)
        assertTrue(model.changeAppearance(disabled))
        val draft = checkNotNull(saved.get<List<String>>(DRAFT_KEY))
        assertEquals(20, draft.size)
        assertEquals("8", draft[0])
        assertEquals("true", draft[18])
        assertEquals("false", draft[19])
        assertArrayEquals(originalBytes, appearanceFile.readBytes())
        saved = SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) })
        models.clear()
        model = createModel(saved)
        activate(model)
        assertEquals(disabled, model.state.value.draftAppearance)
        assertEquals(revision, model.state.value.appearanceBaseRevision)
        assertTrue(model.state.value.appearance.effective.edgeScalingEnabled)
        assertArrayEquals(originalBytes, appearanceFile.readBytes())
        assertTrue(model.saveAppearance())
        withTimeout(10_000L) { model.state.first { !it.busy && it.savedFeedback == AppearanceOperation.SAVE_APPEARANCE } }
        assertEquals(disabled, fixture.appearance.read().effective)
        assertEquals(8, nativePreferences()[intPreferencesKey("schema")])
        assertEquals(false, nativePreferences()[booleanPreferencesKey("edge_scaling_enabled")])
        assertNull(saved.get<Any>(DRAFT_KEY))
        models.clear()
        reopenFixture()
        assertEquals(disabled, fixture.appearance.read().effective)
        withNative { fonts ->
            val before = fixture.configurations.read("appearance", fonts)
            val enabledRecord = BackupPreferencesCodec.appearance(original)
            assertEquals(BackupCell.Integer(7L), enabledRecord.values["appearanceVersion"])
            assertNull(enabledRecord.values["edgeScalingEnabled"])
            val enabled = fixture.configurations.compareAndSet(before, enabledRecord, fonts)
            assertTrue(enabled.record.sameContent(enabledRecord))
            assertEquals(original, fixture.appearance.read().effective)
            assertEquals(7, nativePreferences()[intPreferencesKey("schema")])
            assertNull(nativePreferences()[booleanPreferencesKey("edge_scaling_enabled")])
            val disabledRecord = BackupPreferencesCodec.appearance(disabled)
            assertEquals(BackupCell.Integer(8L), disabledRecord.values["appearanceVersion"])
            assertEquals(BackupCell.Flag(false), disabledRecord.values["edgeScalingEnabled"])
            val restored = fixture.configurations.compareAndSet(enabled, disabledRecord, fonts)
            assertTrue(restored.record.sameContent(disabledRecord))
            val bytes = appearanceFile.readBytes()
            assertEquals(restored.revision, fixture.configurations.compareAndSet(restored, disabledRecord, fonts).revision)
            assertArrayEquals(bytes, appearanceFile.readBytes())
        }
        reopenFixture()
        assertEquals(disabled, fixture.appearance.read().effective)
        assertEquals(background, fixture.background.read())
        val reopenedTheme = fixture.themes.read()
        assertEquals(theme.revision, reopenedTheme.revision)
        assertEquals(theme.selected, reopenedTheme.selected)
        assertEquals(theme.previous, reopenedTheme.previous)
        assertEquals(theme.installed, reopenedTheme.installed)
    }

    private fun createModel(saved: SavedStateHandle): AppearanceViewModel = ViewModelProvider(models, viewModelFactory {
        initializer { AppearanceViewModel(fixture.appearance, fixture.themes, fixture.background, fixture.io, saved) }
    })[AppearanceViewModel::class.java]

    private suspend fun activate(model: AppearanceViewModel) {
        model.setEditorVisible(true)
        model.setForeground(true)
        withTimeout(10_000L) { model.state.first { it.editable } }
    }

    private suspend fun nativePreferences(): Preferences =
        PreferencesSerializer.readFrom(Buffer().write(appearanceFile.readBytes()))

    private suspend fun openFixture() {
        fixture = NativeBackupFixture(RuntimeEnvironment.getApplication() as Context, root)
        opened = true
        check(withTimeout(20_000L) { fixture.coordinator.initializeStorage() } is BackupStartupState.Ready)
    }

    private suspend fun reopenFixture() {
        fixture.close()
        opened = false
        openFixture()
    }

    private suspend fun <T> withNative(action: suspend (LyricsFontBackupAccess) -> T): T =
        withTimeout(10_000L) { acquireNative(action) }

    private suspend fun <T> acquireNative(action: suspend (LyricsFontBackupAccess) -> T): T {
        while (true) {
            var entered = false
            try {
                return fixture.barrier.exclusively {
                    entered = true
                    fixture.fonts.withSettings(action)
                }
            } catch (failure: BackupException) {
                if (entered || failure.issue != BackupIssue.BUSY) throw failure
            }
            delay(5L)
        }
    }

    private companion object { const val DRAFT_KEY = "appearance.editor.draft-v1" }
}
