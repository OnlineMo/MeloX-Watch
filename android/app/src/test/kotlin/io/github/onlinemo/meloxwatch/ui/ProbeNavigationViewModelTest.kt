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
