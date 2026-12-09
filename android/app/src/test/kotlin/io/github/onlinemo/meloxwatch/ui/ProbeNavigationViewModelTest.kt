package io.github.onlinemo.meloxwatch.ui

import android.content.ComponentName
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.playback.ProbePlaybackService
import io.github.onlinemo.meloxwatch.playback.input.SeekGestureSurface
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** 实际页面所有者消费菜单入口；系统返回手势和设备触区另作界面验收。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE, application = MeloXApplication::class)
@LooperMode(LooperMode.Mode.PAUSED)
class ProbeNavigationViewModelTest {
    private var store = ViewModelStore()

    @After
    fun clearPageOwner(): Unit {
        store.clear()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test(timeout = 15_000L)
    fun pageMotionRetainsRealFocusAndOnlyItsExactTokenCanRestoreInputAdmission(): Unit {
        val app = RuntimeEnvironment.getApplication() as MeloXApplication
        // Window/input ownership does not require a service; bind refusal avoids an unspecified callback.
        Shadows.shadowOf(app).declareComponentUnbindable(ComponentName(app, ProbePlaybackService::class.java))
        val model = createModel(SavedStateHandle())
        val presentation = model.bindUiPresentation(update = {}, retire = {})
        try {
            model.onForeground()
            model.setWindowFocused(true)
            model.setWindowPresented(true)
            model.showPage(ProbePage.HOME)
            model.setPlaybackInputFocused(ProbePage.HOME, focused = true, rotaryFocused = true)
            assertTrue(model.canUsePage(ProbePage.HOME))
            assertTrue(model.playbackInput.progressContext(SeekGestureSurface.INDEPENDENT_CONTROLS).foreground)
            assertFalse(model.playbackInput.progressContext(SeekGestureSurface.MAIN_PROGRESS).foreground)
            val originalEpoch = model.uiState.value.inputFocusEpoch
            val first = Any()
            assertTrue(model.beginPageMotion(first, presentation))
            assertTrue(model.pageMotionBlocked)
            assertFalse(model.canUsePage(ProbePage.HOME))
            assertFalse(model.playbackInput.progressContext(SeekGestureSurface.INDEPENDENT_CONTROLS).foreground)
            assertFalse(model.beginPageMotion(Any(), presentation))
            assertFalse(model.endPageMotion(Any()))
            assertTrue(model.endPageMotion(first))
            assertTrue(model.canUsePage(ProbePage.HOME))
            assertTrue(model.playbackInput.progressContext(SeekGestureSurface.INDEPENDENT_CONTROLS).foreground)
            assertFalse(originalEpoch == model.uiState.value.inputFocusEpoch)
            val second = Any()
            assertTrue(model.beginPageMotion(second, presentation))
            model.setWindowFocused(false)
            assertFalse(model.endPageMotion(first))
            assertTrue(model.endPageMotion(second))
            assertFalse(model.canUsePage(ProbePage.HOME))
            model.setWindowFocused(true)
            assertTrue(model.canUsePage(ProbePage.HOME))
        } finally {
            try { model.onBackground() }
            finally { presentation.close() }
        }
    }

    @Test(timeout = 15_000L)
    fun unifiedSearchDetailAndListenHistoryRetainTheirExactParentsAfterRebuild(): Unit {
        for (source in listOf(ProbePage.SEARCH, ProbePage.LISTEN_NOW)) {
            var saved = SavedStateHandle()
            var model = createModel(saved)
            model.openMenu()
            model.showPage(source)
            model.showPage(ProbePage.LIBRARY)
            assertEquals(source == ProbePage.SEARCH, model.libraryReturnsToSearch())
            saved = snapshot(saved)
            recreateOwner()
            model = createModel(saved)
            assertEquals(source == ProbePage.SEARCH, model.libraryReturnsToSearch())
            model.returnFromPage()
            assertEquals(source, model.uiState.value.page)
            model.returnFromPage()
            assertEquals(ProbePage.HOME, model.uiState.value.page)
            model.returnFromPage()
            assertEquals(ProbePage.PLAYBACK, model.uiState.value.page)
            assertFalse(model.uiState.value.playback.isPlaying)
            assertFalse(model.uiState.value.playbackCommandPending)
            recreateOwner()
        }
    }

    @Test(timeout = 15_000L)
    fun closingNestedMenuLetsBackReachPlaybackWithoutReplayingItsOrigin(): Unit {
        val saved = SavedStateHandle()
        val model = createModel(saved)
        val originalPlayback = model.uiState.value.playback
        val routes = mutableListOf<ProbePage>()
        val binding = model.bindUiPresentation(update = { state ->
            if (routes.lastOrNull() != state.page) routes += state.page
        }, retire = {})
        try {
            model.openMenu()
            model.showPage(ProbePage.SETTINGS)
            model.showPage(ProbePage.LYRICS_OPTIONS)
            model.openMenu()
            val opened = model.uiState.value
            model.openMenu()
            assertSame(opened, model.uiState.value)
            model.closeMenu()
            assertEquals(ProbePage.LYRICS_OPTIONS, model.uiState.value.page)
            val closed = model.uiState.value
            model.closeMenu()
            assertSame(closed, model.uiState.value)
            model.returnFromPage()
            assertEquals(ProbePage.SETTINGS, model.uiState.value.page)
            model.returnFromPage()
            assertEquals(ProbePage.HOME, model.uiState.value.page)
            model.returnFromPage()
            assertEquals(ProbePage.PLAYBACK, model.uiState.value.page)
            assertEquals(listOf(
                ProbePage.PLAYBACK, ProbePage.HOME, ProbePage.SETTINGS,
                ProbePage.LYRICS_OPTIONS, ProbePage.HOME, ProbePage.LYRICS_OPTIONS,
                ProbePage.SETTINGS, ProbePage.HOME, ProbePage.PLAYBACK,
            ), routes)
            assertEquals(originalPlayback, model.uiState.value.playback)
            assertFalse(model.uiState.value.playbackCommandPending)
        } finally {
            binding.close()
        }
    }

    @Test(timeout = 15_000L)
    fun restoredMenuReturnsOnceAndConsumedOriginStaysConsumedAfterAnotherRebuild(): Unit {
        var saved = SavedStateHandle()
        var model = createModel(saved)
        model.openMenu()
        model.showPage(ProbePage.SETTINGS)
        model.showPage(ProbePage.LYRICS_OPTIONS)
        model.openMenu()
        saved = snapshot(saved)
        recreateOwner()
        model = createModel(saved)
        assertEquals(ProbePage.HOME, model.uiState.value.page)
        model.closeMenu()
        assertEquals(ProbePage.LYRICS_OPTIONS, model.uiState.value.page)
        saved = snapshot(saved)
        recreateOwner()
        model = createModel(saved)
        assertEquals(ProbePage.LYRICS_OPTIONS, model.uiState.value.page)
        model.returnFromPage()
        assertEquals(ProbePage.SETTINGS, model.uiState.value.page)
        model.returnFromPage()
        assertEquals(ProbePage.HOME, model.uiState.value.page)
        model.returnFromPage()
        assertEquals(ProbePage.PLAYBACK, model.uiState.value.page)
        assertFalse(model.uiState.value.playback.isPlaying)
        assertFalse(model.uiState.value.playbackCommandPending)
    }

    @Test(timeout = 15_000L)
    fun audioControlsReturnThroughTheirExactSettingsParentsWithoutPlaybackCommands(): Unit {
        val model = createModel(SavedStateHandle())
        val originalPlayback = model.uiState.value.playback
        for (control in listOf(ProbePage.VOLUME, ProbePage.DSP)) {
            val routes = mutableListOf<ProbePage>()
            val binding = model.bindUiPresentation(update = { state ->
                if (routes.lastOrNull() != state.page) routes += state.page
            }, retire = {})
            try {
                model.openMenu()
                model.showPage(ProbePage.SETTINGS)
                model.showPage(ProbePage.SETTINGS_PLAYER)
                model.showPage(ProbePage.SETTINGS_AUDIO)
                model.showPage(control)
                assertEquals(control, model.uiState.value.page)
                for (parent in listOf(ProbePage.SETTINGS_AUDIO, ProbePage.SETTINGS_PLAYER,
                    ProbePage.SETTINGS, ProbePage.HOME, ProbePage.PLAYBACK)) {
                    model.returnFromPage()
                    assertEquals(parent, model.uiState.value.page)
                }
                assertEquals(listOf(ProbePage.PLAYBACK, ProbePage.HOME, ProbePage.SETTINGS,
                    ProbePage.SETTINGS_PLAYER, ProbePage.SETTINGS_AUDIO, control, ProbePage.SETTINGS_AUDIO,
                    ProbePage.SETTINGS_PLAYER, ProbePage.SETTINGS, ProbePage.HOME, ProbePage.PLAYBACK), routes)
                assertEquals(originalPlayback, model.uiState.value.playback)
                assertFalse(model.uiState.value.playbackCommandPending)
            } finally {
                binding.close()
            }
        }
    }

    @Test(timeout = 15_000L)
    fun rebuildingNestedAudioSettingsRetainsTheControlAndGroupReturnPaths(): Unit {
        var saved = SavedStateHandle()
        var model = createModel(saved)
        model.openMenu()
        model.showPage(ProbePage.SETTINGS)
        model.showPage(ProbePage.SETTINGS_PLAYER)
        model.showPage(ProbePage.SETTINGS_AUDIO)
        model.showPage(ProbePage.DSP)
        saved = snapshot(saved)
        recreateOwner()
        model = createModel(saved)
        assertEquals(ProbePage.DSP, model.uiState.value.page)
        model.returnFromPage()
        assertEquals(ProbePage.SETTINGS_AUDIO, model.uiState.value.page)
        saved = snapshot(saved)
        recreateOwner()
        model = createModel(saved)
        assertEquals(ProbePage.SETTINGS_AUDIO, model.uiState.value.page)
        for (parent in listOf(ProbePage.SETTINGS_PLAYER, ProbePage.SETTINGS, ProbePage.HOME, ProbePage.PLAYBACK)) {
            model.returnFromPage()
            assertEquals(parent, model.uiState.value.page)
        }
        assertFalse(model.uiState.value.playback.isPlaying)
        assertFalse(model.uiState.value.playbackCommandPending)
    }

    @Test(timeout = 15_000L)
    fun restoringLyricsDisplayKeepsBothItsEntryAndTheOriginalLyricsReturn(): Unit {
        var saved = SavedStateHandle()
        var model = createModel(saved)
        val originalPlayback = model.uiState.value.playback
        model.showPage(ProbePage.LYRICS)
        model.showPage(ProbePage.LYRICS_OPTIONS)
        model.showPage(ProbePage.LYRICS_FONTS)
        model.returnFromPage()
        assertEquals(ProbePage.LYRICS_OPTIONS, model.uiState.value.page)
        model.showPage(ProbePage.LYRICS_SETTINGS)
        saved = snapshot(saved)
        recreateOwner()
        model = createModel(saved)
        assertEquals(ProbePage.LYRICS_SETTINGS, model.uiState.value.page)
        assertFalse(model.keepsPreferencesDraftForAppearance())
        model.showPage(ProbePage.LYRICS_FONTS)
        saved = snapshot(saved)
        recreateOwner()
        model = createModel(saved)
        assertEquals(ProbePage.LYRICS_FONTS, model.uiState.value.page)
        assertFalse(model.keepsPreferencesDraftForAppearance())
        for ((editor, groups) in listOf(
            ProbePage.APPEARANCE to listOf(ProbePage.SETTINGS_APPEARANCE),
            ProbePage.DSP to listOf(ProbePage.SETTINGS_PLAYER, ProbePage.SETTINGS_AUDIO),
        )) {
            model.openMenu()
            model.showPage(ProbePage.SETTINGS)
            assertFalse(model.keepsPreferencesDraftForAppearance())
            groups.forEach {
                model.showPage(it)
                assertFalse(model.keepsPreferencesDraftForAppearance())
            }
            model.showPage(editor)
            assertFalse(model.keepsPreferencesDraftForAppearance())
            saved = snapshot(saved)
            recreateOwner()
            model = createModel(saved)
            assertEquals(editor, model.uiState.value.page)
            assertFalse(model.keepsPreferencesDraftForAppearance())
            for (parent in groups.reversed() + listOf(ProbePage.SETTINGS, ProbePage.HOME)) {
                model.returnFromPage()
                assertEquals(parent, model.uiState.value.page)
            }
            model.closeMenu()
            assertEquals(ProbePage.LYRICS_FONTS, model.uiState.value.page)
            assertFalse(model.keepsPreferencesDraftForAppearance())
        }
        model.returnFromPage()
        assertEquals(ProbePage.LYRICS_SETTINGS, model.uiState.value.page)
        model.returnFromPage()
        assertEquals(ProbePage.LYRICS_OPTIONS, model.uiState.value.page)
        model.returnFromPage()
        assertEquals(ProbePage.LYRICS, model.uiState.value.page)

        model.showPage(ProbePage.LYRICS_OPTIONS)
        model.openMenu()
        model.showPage(ProbePage.SETTINGS)
        model.showPage(ProbePage.SETTINGS_LYRICS)
        model.showPage(ProbePage.LYRICS_SETTINGS)
        saved = snapshot(saved)
        recreateOwner()
        model = createModel(saved)
        assertEquals(ProbePage.LYRICS_SETTINGS, model.uiState.value.page)
        for (parent in listOf(ProbePage.SETTINGS_LYRICS, ProbePage.SETTINGS, ProbePage.HOME)) {
            model.returnFromPage()
            assertEquals(parent, model.uiState.value.page)
        }
        model.closeMenu()
        assertEquals(ProbePage.LYRICS_OPTIONS, model.uiState.value.page)
        model.returnFromPage()
        assertEquals(ProbePage.LYRICS, model.uiState.value.page)
        model.returnFromPage()
        assertEquals(ProbePage.PLAYBACK, model.uiState.value.page)
        assertEquals(originalPlayback, model.uiState.value.playback)
        assertFalse(model.uiState.value.playbackCommandPending)
        recreateOwner()
        model = createModel(SavedStateHandle(mapOf(
            "navigation.page" to ProbePage.LYRICS_SETTINGS.name,
            "navigation.settingsReturn" to ProbePage.LYRICS_OPTIONS.name,
            "navigation.lyricsReturn" to ProbePage.LYRICS.name,
        )))
        model.returnFromPage()
        assertEquals(ProbePage.LYRICS_OPTIONS, model.uiState.value.page)
        model.returnFromPage()
        assertEquals(ProbePage.LYRICS, model.uiState.value.page)
        recreateOwner()
        model = createModel(SavedStateHandle(mapOf(
            "navigation.page" to ProbePage.LYRICS_SETTINGS.name,
            "navigation.settingsReturn" to ProbePage.SETTINGS_LYRICS.name,
            "navigation.lyricsDisplayReturn" to null,
        )))
        model.returnFromPage()
        assertEquals(ProbePage.LYRICS_OPTIONS, model.uiState.value.page)
        assertFalse(model.uiState.value.playbackCommandPending)
        recreateOwner()
        saved = SavedStateHandle()
        model = createModel(saved)
        model.openMenu()
        model.showPage(ProbePage.SETTINGS)
        model.showPage(ProbePage.LYRICS_SETTINGS)
        model.showPage(ProbePage.LYRICS_FONTS)
        saved = snapshot(saved)
        recreateOwner()
        model = createModel(saved)
        assertEquals(ProbePage.LYRICS_FONTS, model.uiState.value.page)
        for (parent in listOf(ProbePage.LYRICS_SETTINGS, ProbePage.SETTINGS, ProbePage.HOME, ProbePage.PLAYBACK)) {
            model.returnFromPage()
            assertEquals(parent, model.uiState.value.page)
            assertFalse(model.keepsPreferencesDraftForAppearance())
        }
        assertFalse(model.uiState.value.playbackCommandPending)
    }

    @Test(timeout = 15_000L)
    fun restoringAppearanceAndItsMenuKeepsTheControlsSettingsParent(): Unit {
        var saved = SavedStateHandle()
        var model = createModel(saved)
        val originalPlayback = model.uiState.value.playback
        model.openMenu()
        model.showPage(ProbePage.SETTINGS)
        model.showPage(ProbePage.SETTINGS_CONTROLS)
        model.showPage(ProbePage.APPEARANCE)
        assertTrue(model.keepsPreferencesDraftForAppearance())
        model.openMenu()
        assertTrue(model.keepsPreferencesDraftForAppearance())
        saved = snapshot(saved)
        recreateOwner()
        model = createModel(saved)
        assertEquals(ProbePage.HOME, model.uiState.value.page)
        assertTrue(model.keepsPreferencesDraftForAppearance())
        model.closeMenu()
        assertEquals(ProbePage.APPEARANCE, model.uiState.value.page)
        assertTrue(model.keepsPreferencesDraftForAppearance())
        saved = snapshot(saved)
        recreateOwner()
        model = createModel(saved)
        assertEquals(ProbePage.APPEARANCE, model.uiState.value.page)
        assertTrue(model.keepsPreferencesDraftForAppearance())
        for ((editor, groups) in listOf(
            ProbePage.LYRICS_SETTINGS to emptyList(),
            ProbePage.DSP to listOf(ProbePage.SETTINGS_PLAYER, ProbePage.SETTINGS_AUDIO),
            ProbePage.METING to listOf(ProbePage.SETTINGS_LIBRARY),
            ProbePage.QUEUE to listOf(ProbePage.SETTINGS_PLAYER, ProbePage.SETTINGS_PLAYBACK),
            ProbePage.HELP to emptyList(),
        )) {
            model.openMenu()
            assertTrue(model.keepsPreferencesDraftForAppearance())
            model.showPage(ProbePage.SETTINGS)
            assertTrue(model.keepsPreferencesDraftForAppearance())
            groups.forEach {
                model.showPage(it)
                assertTrue(model.keepsPreferencesDraftForAppearance())
            }
            model.showPage(editor)
            assertTrue(model.keepsPreferencesDraftForAppearance())
            val presented = if (editor == ProbePage.LYRICS_SETTINGS) {
                model.showPage(ProbePage.LYRICS_FONTS)
                assertTrue(model.keepsPreferencesDraftForAppearance())
                ProbePage.LYRICS_FONTS
            } else editor
            saved = snapshot(saved)
            recreateOwner()
            model = createModel(saved)
            assertEquals(presented, model.uiState.value.page)
            assertTrue(model.keepsPreferencesDraftForAppearance())
            if (presented == ProbePage.LYRICS_FONTS) {
                model.returnFromPage()
                assertEquals(ProbePage.LYRICS_SETTINGS, model.uiState.value.page)
                assertTrue(model.keepsPreferencesDraftForAppearance())
            }
            for (parent in groups.reversed() + listOf(ProbePage.SETTINGS, ProbePage.HOME)) {
                model.returnFromPage()
                assertEquals(parent, model.uiState.value.page)
                assertTrue(model.keepsPreferencesDraftForAppearance())
            }
            assertTrue(model.keepsPreferencesDraftForAppearance())
            model.closeMenu()
            assertEquals(ProbePage.APPEARANCE, model.uiState.value.page)
            assertTrue(model.keepsPreferencesDraftForAppearance())
        }
        for (parent in listOf(ProbePage.SETTINGS_CONTROLS, ProbePage.SETTINGS, ProbePage.HOME, ProbePage.PLAYBACK)) {
            model.returnFromPage()
            assertEquals(parent, model.uiState.value.page)
            assertFalse(model.keepsPreferencesDraftForAppearance())
        }
        assertEquals(originalPlayback, model.uiState.value.playback)
        assertFalse(model.uiState.value.playbackCommandPending)
        val legacy = ProbeNavigationBookmarks.restore(null, null, null, ProbePage.SETTINGS_AUDIO.name)
        val invalid = ProbeNavigationBookmarks.restore(null, null, null, ProbePage.SETTINGS_AUDIO.name,
            appearance = ProbePage.PLAYBACK.name, dsp = ProbePage.PLAYBACK.name,
            meting = ProbePage.PLAYBACK.name, lyricsDisplay = ProbePage.PLAYBACK.name,
            audioSettings = ProbePage.PLAYBACK.name, playbackSettings = ProbePage.PLAYBACK.name,
            controlsSettings = ProbePage.PLAYBACK.name, fonts = ProbePage.PLAYBACK.name)
        val invalidLegacy = ProbeNavigationBookmarks.restore(null, null, null, ProbePage.PLAYBACK.name)
        for (editor in listOf(ProbePage.APPEARANCE, ProbePage.DSP, ProbePage.METING)) {
            assertEquals(ProbePage.SETTINGS_AUDIO, legacy.parentOf(editor))
            assertEquals(ProbePage.SETTINGS, invalid.parentOf(editor))
            assertEquals(ProbePage.SETTINGS, invalidLegacy.parentOf(editor))
        }
        assertEquals(ProbePage.LYRICS_OPTIONS, invalid.parentOf(ProbePage.LYRICS_SETTINGS))
        assertEquals(ProbePage.LYRICS_OPTIONS, invalid.parentOf(ProbePage.LYRICS_FONTS))
        assertEquals(ProbePage.LYRICS_OPTIONS, legacy.parentOf(ProbePage.LYRICS_FONTS))
        val preferenceEditors = listOf(ProbePage.SETTINGS_AUDIO, ProbePage.SETTINGS_PLAYBACK, ProbePage.SETTINGS_CONTROLS)
        var independentPreferences = ProbeNavigationBookmarks()
        for (editor in preferenceEditors) {
            independentPreferences = independentPreferences.entering(ProbePage.SETTINGS, editor)
            assertEquals(ProbePage.SETTINGS_PLAYER, legacy.parentOf(editor))
            assertEquals(ProbePage.SETTINGS_PLAYER, invalid.parentOf(editor))
        }
        independentPreferences = independentPreferences.entering(ProbePage.SETTINGS_PLAYER, ProbePage.SETTINGS_PLAYBACK)
        val restoredPreferences = ProbeNavigationBookmarks.restore(null, null, null, null,
            audioSettings = independentPreferences.audioSettingsReturn.name,
            playbackSettings = independentPreferences.playbackSettingsReturn.name,
            controlsSettings = independentPreferences.controlsSettingsReturn.name)
        assertEquals(ProbePage.SETTINGS, restoredPreferences.parentOf(ProbePage.SETTINGS_AUDIO))
        assertEquals(ProbePage.SETTINGS_PLAYER, restoredPreferences.parentOf(ProbePage.SETTINGS_PLAYBACK))
        assertEquals(ProbePage.SETTINGS, restoredPreferences.parentOf(ProbePage.SETTINGS_CONTROLS))
        val oldDisplayDefault = ProbeNavigationBookmarks.restore(null, null, null, ProbePage.SETTINGS.name)
        val rootDisplay = ProbeNavigationBookmarks.restore(null, null, null, ProbePage.SETTINGS.name,
            lyricsDisplay = ProbePage.SETTINGS.name)
        assertEquals(ProbePage.LYRICS_OPTIONS, oldDisplayDefault.parentOf(ProbePage.LYRICS_SETTINGS))
        assertEquals(ProbePage.SETTINGS, rootDisplay.parentOf(ProbePage.LYRICS_SETTINGS))
        recreateOwner()
        model = createModel(SavedStateHandle(mapOf(
            "navigation.page" to ProbePage.PLAYBACK.name,
            "navigation.menuReturn" to ProbePage.APPEARANCE.name,
            "navigation.appearanceReturn" to ProbePage.SETTINGS_CONTROLS.name,
        )))
        assertFalse(model.keepsPreferencesDraftForAppearance())
        model.showPage(ProbePage.LYRICS)
        assertFalse(model.keepsPreferencesDraftForAppearance())
        recreateOwner()
        model = createModel(SavedStateHandle(mapOf(
            "navigation.page" to ProbePage.HOME.name,
            "navigation.menuReturn" to ProbePage.DSP.name,
            "navigation.dspReturn" to ProbePage.SETTINGS_AUDIO.name,
            "navigation.appearanceReturn" to ProbePage.SETTINGS_CONTROLS.name,
        )))
        assertFalse(model.keepsPreferencesDraftForAppearance())
    }

    @Test(timeout = 15_000L)
    fun nestedQueueAndLibraryReturnsKeepTheirSettingsOriginsAfterRebuild(): Unit {
        var saved = SavedStateHandle()
        var model = createModel(saved)
        model.openMenu()
        model.showPage(ProbePage.SETTINGS)
        model.showPage(ProbePage.SETTINGS_PLAYER)
        model.showPage(ProbePage.SETTINGS_PLAYBACK)
        model.showPage(ProbePage.QUEUE)
        model.openMenu()
        model.closeMenu()
        assertEquals(ProbePage.QUEUE, model.uiState.value.page)
        model.openMenu()
        model.showPage(ProbePage.VOLUME)
        model.returnFromPage()
        assertEquals(ProbePage.HOME, model.uiState.value.page)
        saved = snapshot(saved)
        recreateOwner()
        model = createModel(saved)
        assertEquals(ProbePage.HOME, model.uiState.value.page)
        model.closeMenu()
        assertEquals(ProbePage.QUEUE, model.uiState.value.page)
        saved = snapshot(saved)
        recreateOwner()
        model = createModel(saved)
        assertEquals(ProbePage.QUEUE, model.uiState.value.page)
        for (parent in listOf(ProbePage.SETTINGS_PLAYBACK, ProbePage.SETTINGS_PLAYER,
            ProbePage.SETTINGS, ProbePage.HOME, ProbePage.PLAYBACK)) {
            model.returnFromPage()
            assertEquals(parent, model.uiState.value.page)
        }
        model.openMenu()
        model.showPage(ProbePage.SETTINGS)
        model.showPage(ProbePage.SETTINGS_LIBRARY)
        model.showPage(ProbePage.LIBRARY)
        model.showPage(ProbePage.PLAYLISTS)
        for (parent in listOf(ProbePage.LIBRARY, ProbePage.SETTINGS_LIBRARY,
            ProbePage.SETTINGS, ProbePage.HOME, ProbePage.PLAYBACK)) {
            model.returnFromPage()
            assertEquals(parent, model.uiState.value.page)
        }
        assertFalse(model.uiState.value.playback.isPlaying)
        assertFalse(model.uiState.value.playbackCommandPending)
    }

    @Test(timeout = 15_000L)
    fun restoringOnlineMetingReturnsPreservesTheLibraryAndItsOwnSettingsParent(): Unit {
        var saved = SavedStateHandle()
        var model = createModel(saved)
        model.openMenu()
        model.showPage(ProbePage.SETTINGS)
        model.showPage(ProbePage.SETTINGS_LIBRARY)
        model.showPage(ProbePage.LIBRARY)
        model.showPage(ProbePage.ONLINE)
        assertEquals(ProbePage.ONLINE, model.uiState.value.page)
        model.showPage(ProbePage.METING)
        saved = snapshot(saved)
        recreateOwner()
        model = createModel(saved)
        assertEquals(ProbePage.METING, model.uiState.value.page)
        model.returnFromPage()
        assertEquals(ProbePage.ONLINE, model.uiState.value.page)
        saved = snapshot(saved)
        recreateOwner()
        model = createModel(saved)
        assertEquals(ProbePage.ONLINE, model.uiState.value.page)
        model.returnFromPage()
        assertEquals(ProbePage.LIBRARY, model.uiState.value.page)
        model.returnFromPage()
        assertEquals(ProbePage.SETTINGS_LIBRARY, model.uiState.value.page)
        assertFalse(model.uiState.value.playback.isPlaying)
        assertFalse(model.uiState.value.playbackCommandPending)
    }

    private fun createModel(saved: SavedStateHandle): ProbeViewModel = ViewModelProvider(store, viewModelFactory {
        initializer { ProbeViewModel(RuntimeEnvironment.getApplication() as MeloXApplication, saved) }
    })[ProbeViewModel::class.java]

    private fun snapshot(saved: SavedStateHandle): SavedStateHandle =
        SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) })

    private fun recreateOwner() {
        store.clear()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        store = ViewModelStore()
    }
}
