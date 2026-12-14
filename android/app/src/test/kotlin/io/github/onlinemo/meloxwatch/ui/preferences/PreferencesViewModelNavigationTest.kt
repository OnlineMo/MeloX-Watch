package io.github.onlinemo.meloxwatch.ui.preferences

import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.ui.ProbePaneNavigationCapture
import io.github.onlinemo.meloxwatch.ui.ProbePaneVisit
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE, application = MeloXApplication::class)
@LooperMode(LooperMode.Mode.PAUSED)
class PreferencesViewModelNavigationTest {
    private val store = ViewModelStore()

    @After fun releaseEditor() {
        store.clear()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test(timeout = 15_000L)
    fun captureRetainsTheSourceAndRejectsRetiredDraftsBindingsAndPickerTickets() = runBlocking {
        val model = ViewModelProvider(store, viewModelFactory {
            initializer { PreferencesViewModel(RuntimeEnvironment.getApplication() as MeloXApplication, SavedStateHandle()) }
        })[PreferencesViewModel::class.java]
        model.enterEditor()
        awaitEditable(model)
        var continuation: () -> Unit = {}
        var reject: () -> Unit = {}
        var targetVisit: ProbePaneVisit? = null
        var deferEntry = true
        val returned = mutableListOf<Pair<ProbePaneVisit, ProbePaneVisit>>()
        val capture = object : ProbePaneNavigationCapture {
            override fun beforeEnter(from: ProbePaneVisit, target: ProbePaneVisit, parentKey: Any,
                onRejected: () -> Unit, resume: () -> Unit): Boolean {
                assertEquals(model.backPreviewPane, from)
                assertEquals(from.key, parentKey)
                targetVisit = target
                continuation = resume
                reject = onRejected
                return deferEntry
            }
            override fun returned(from: ProbePaneVisit, target: ProbePaneVisit) { returned += from to target }
        }
        val firstBinding = model.bindBackPreviewNavigation(capture)
        val root = model.backPreviewPane
        model.openPicker(PreferencesPicker.SONG_TAP)
        assertNull(model.uiState.value.picker)
        assertEquals(root, model.backPreviewPane)
        firstBinding.close()
        continuation()
        assertNull(model.uiState.value.picker)
        val binding = model.bindBackPreviewNavigation(capture)
        try {
            model.openPicker(PreferencesPicker.SONG_TAP)
            firstBinding.close()
            continuation()
            val firstPicker = checkNotNull(model.uiState.value.picker)
            assertEquals(targetVisit, model.backPreviewPane)
            continuation()
            assertSame(firstPicker, model.uiState.value.picker)
            model.closePicker(firstPicker)
            assertEquals(1, returned.size)
            assertEquals(model.backPreviewPane, returned.single().second)
            model.openPicker(PreferencesPicker.SONG_TAP)
            continuation()
            val secondPicker = checkNotNull(model.uiState.value.picker)
            model.closePicker(firstPicker)
            assertSame(secondPicker, model.uiState.value.picker)
            model.closePicker(secondPicker)

            model.openPicker(PreferencesPicker.BACKEND)
            val retiredContinuation = continuation
            val retiredRejection = reject
            model.clearDraft()
            retiredContinuation()
            assertNull(model.uiState.value.picker)
            model.enterEditor()
            awaitEditable(model)
            model.openPicker(PreferencesPicker.SONG_TAP)
            retiredRejection()
            retiredContinuation()
            assertNull(model.uiState.value.picker)
            continuation()
            model.closePicker()

            model.openPicker(PreferencesPicker.BACKEND)
            model.requestReset()
            model.cancelReset()
            continuation()
            assertNull(model.uiState.value.picker)
            model.openPicker(PreferencesPicker.SONG_TAP)
            reject()
            continuation()
            assertNull(model.uiState.value.picker)
            deferEntry = false
            model.openPicker(PreferencesPicker.BACKEND)
            assertEquals(PreferencesPicker.BACKEND, model.uiState.value.picker?.kind)
            assertTrue(model.uiState.value.canEdit)
            model.closePicker()
            assertNull(model.uiState.value.picker)
            assertEquals(4, returned.size)
        } finally {
            binding.close()
        }
    }

    private suspend fun awaitEditable(model: PreferencesViewModel) = withTimeout(5_000L) {
        while (!model.uiState.value.canEdit) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(1L)
        }
    }
}
