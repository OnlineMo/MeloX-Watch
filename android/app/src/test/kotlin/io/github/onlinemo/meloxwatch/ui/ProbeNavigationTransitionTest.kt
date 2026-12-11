package io.github.onlinemo.meloxwatch.ui

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

/** 实际动画容器只跳过已经完成的返回手势；后续相同父页关系仍采用普通过渡。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "en-rUS-w192dp-h192dp-round-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class ProbeNavigationTransitionTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var controller: ActivityController<ComponentActivity>? = null
    private var page by mutableStateOf(ProbePage.SETTINGS_AUDIO)
    private var completedReturn by mutableStateOf<Pair<ProbePage, ProbePage>?>(null)
    private var settled = false
    private val transforms = mutableListOf<String>()

    @After fun closeHost() {
        compose.runOnUiThread { controller?.close(); controller = null }
    }

    @Test(timeout = 60_000L)
    fun completedGestureShowsFullTargetWithoutSuppressingFollowingOrdinaryReturn() {
        compose.runOnUiThread {
            val host = Robolectric.buildActivity(ComponentActivity::class.java)
            controller = host
            host.setup()
            host.get().setContent {
                Box(Modifier.size(192.dp).testTag("root")) {
                    ProbeNavigationTransition(page, presented = true,
                        returning = ProbePage.SETTINGS_AUDIO to ProbePage.SETTINGS,
                        completedReturn = completedReturn, onSettled = { settled = it },
                        onTransform = { initial, target, back, instant ->
                            if (transforms.size < 16) transforms += "$initial>$target back=$back instant=$instant"
                        }) { route, _ ->
                        BasicText(route.name, Modifier.fillMaxSize().testTag(route.name))
                    }
                }
            }
        }
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        compose.onNodeWithTag(ProbePage.SETTINGS_AUDIO.name).assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        val startTime = compose.mainClock.currentTime
        compose.runOnIdle {
            completedReturn = ProbePage.SETTINGS_AUDIO to ProbePage.SETTINGS
            page = ProbePage.SETTINGS
        }
        advanceAndDraw(32L)
        try {
            compose.onNodeWithTag(ProbePage.SETTINGS.name).assertIsDisplayed()
        } catch (failure: AssertionError) {
            fun placement(tag: String): String = runCatching {
                val selected = compose.onNodeWithTag(tag)
                val node = selected.fetchSemanticsNode()
                val parents = mutableListOf<Boolean>()
                var parent = node.layoutInfo.parentInfo
                while (parent != null && parents.size < 12) {
                    parents += parent.isPlaced
                    parent = parent.parentInfo
                }
                "$tag placed=${node.layoutInfo.isPlaced} parents=$parents " +
                    "clipped=${node.boundsInRoot} unclipped=${selected.getUnclippedBoundsInRoot()}"
            }.getOrElse { "$tag unavailable=${it.javaClass.simpleName}" }
            val window = checkNotNull(controller).get().window.decorView
            val visible = android.graphics.Rect()
            val shown = window.getGlobalVisibleRect(visible)
            throw AssertionError("native-transition elapsed=${compose.mainClock.currentTime - startTime} " +
                "page=$page completed=$completedReturn settled=$settled transforms=$transforms " +
                "${placement(ProbePage.SETTINGS.name)} ${placement("root")} " +
                "windowAttached=${window.isAttachedToWindow} windowShown=${window.isShown} " +
                "windowVisible=$shown visibleRect=$visible").apply { initCause(failure) }
        }
        compose.onNodeWithTag(ProbePage.SETTINGS_AUDIO.name).assertDoesNotExist()
        val target = compose.onNodeWithTag(ProbePage.SETTINGS.name).getUnclippedBoundsInRoot()
        val root = compose.onNodeWithTag("root").getUnclippedBoundsInRoot()
        assertEquals(root, target)
        compose.runOnIdle { assertTrue(settled); completedReturn = null; page = ProbePage.SETTINGS_AUDIO }
        advanceAndDraw(32L)
        compose.runOnIdle { assertFalse(settled) }
        advanceAndDraw(600L)
        compose.runOnIdle { assertTrue(settled); page = ProbePage.SETTINGS }
        advanceAndDraw(32L)
        compose.runOnIdle { assertFalse(settled) }
        advanceAndDraw(600L)
        compose.runOnIdle { assertTrue(settled) }
    }

    private fun advanceAndDraw(milliseconds: Long) {
        compose.mainClock.advanceTimeBy(milliseconds)
        // Compose 的手动时钟不排空 Android 的测量/绘制任务；每个断言观察同一帧的真实放置。
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }
}
