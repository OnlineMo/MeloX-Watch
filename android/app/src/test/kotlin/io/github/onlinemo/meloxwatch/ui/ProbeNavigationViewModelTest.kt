package io.github.onlinemo.meloxwatch.ui

import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.onlinemo.meloxwatch.MeloXApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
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
