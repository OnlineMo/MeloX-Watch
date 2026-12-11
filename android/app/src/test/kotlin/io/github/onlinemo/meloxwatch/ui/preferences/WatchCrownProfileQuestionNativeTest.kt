package io.github.onlinemo.meloxwatch.ui.preferences

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.unit.dp
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.preferences.PreferencesFailure
import io.github.onlinemo.meloxwatch.data.preferences.PreferencesState
import io.github.onlinemo.meloxwatch.model.ScreenShape
import io.github.onlinemo.meloxwatch.model.UserPreferences
import io.github.onlinemo.meloxwatch.ui.ProbeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "en-rUS-w260dp-h260dp-round-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class WatchCrownProfileQuestionNativeTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test(timeout = 30_000L)
    fun realRowsRejectPendingHiddenAndRetiredCallbacksAndReloadDoesNotReplayAChoice() {
        val confirmed = UserPreferences(revision = 4L, screenShape = ScreenShape.ROUND)
        var state by mutableStateOf(PreferencesEditorState(storage = PreferencesState.Ready(confirmed)))
        var visit by mutableStateOf(0)
        var presented = true
        val answers = mutableListOf<Boolean>()
        var reloads = 0
        var reads = 0
        val controller = Robolectric.buildActivity(ComponentActivity::class.java)
        try {
            compose.runOnUiThread {
                controller.setup()
                controller.get().setContent {
                    ProbeTheme {
                        Box(Modifier.size(260.dp)) {
                            key(visit) {
                                WatchCrownProfileQuestion(state, confirmed.screenShape, null, ownerKey = visit,
                                    visible = true, isPresentedNow = { presented }, onAnswer = {
                                        answers += it
                                        state = state.copy(isSaving = true)
                                    }, onReload = {
                                        reloads++
                                        state = state.copy(crownProfileConflict = null, crownProfileFailure = null)
                                    }, onRetryRead = { reads++ })
                            }
                        }
                    }
                }
            }
            val resources = controller.get().resources
            val absent = resources.getString(R.string.watch_crown_profile_absent)
            compose.waitForIdle()
            compose.runOnIdle { assertEquals(emptyList<Boolean>(), answers) }
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(3)
            val oldClick = checkNotNull(compose.onNodeWithText(absent).fetchSemanticsNode()
                .config[SemanticsActions.OnClick].action)
            compose.onNodeWithText(absent).performTouchInput { click(center) }
            compose.runOnIdle { oldClick() }
            compose.onNodeWithText(absent).assertIsNotEnabled()
            compose.runOnIdle { assertEquals(listOf(false), answers) }

            compose.runOnIdle {
                state = state.copy(isSaving = false, crownProfileFailure = PreferencesFailure.IO)
                presented = false
            }
            compose.waitForIdle()
            compose.runOnIdle { oldClick() }
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(4)
            compose.onNodeWithText(resources.getString(R.string.watch_crown_profile_save_failure)).assertExists()
            compose.runOnIdle {
                assertEquals(listOf(false), answers)
                state = state.copy(crownProfileFailure = null, crownProfileConflict = confirmed)
                presented = true
            }
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(5)
            compose.onNodeWithText(resources.getString(R.string.prefs_reload_current)).performTouchInput { click(center) }
            compose.runOnIdle {
                assertEquals(1, reloads)
                assertEquals(listOf(false), answers)
                visit++
            }
            compose.waitForIdle()
            compose.runOnIdle { oldClick() }
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(3)
            compose.onNodeWithText(absent).performTouchInput { click(center) }
            compose.runOnIdle {
                assertEquals(listOf(false, false), answers)
                assertEquals(0, reads)
            }
        } finally {
            compose.runOnUiThread { controller.close() }
        }
    }
}
