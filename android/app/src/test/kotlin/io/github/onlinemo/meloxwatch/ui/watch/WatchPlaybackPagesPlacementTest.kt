package io.github.onlinemo.meloxwatch.ui.watch

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import io.github.onlinemo.meloxwatch.ui.ProbePage
import io.github.onlinemo.meloxwatch.ui.ProbePageSelectionSnapshot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

/** The real pager retains keyed child state while its physical route positions change. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "en-rUS-w192dp-h192dp-round-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class WatchPlaybackPagesPlacementTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var controller: ActivityController<ComponentActivity>? = null
    private var page by mutableStateOf(ProbePage.LYRICS)
    private var queueAfterLyrics by mutableStateOf(false)
    private var selected by mutableStateOf(true)
    private val states = mutableMapOf<ProbePage, LazyListState>()
    private val navigated = mutableListOf<ProbePage>()
    private var selection: (() -> ProbePageSelectionSnapshot)? = null

    @After fun closeHost() {
        compose.runOnUiThread { controller?.close(); controller = null }
    }

    @Test(timeout = 60_000L)
    fun reorderKeepsSelectedRouteAndBothScrollPositionsAcrossHiddenReturnAndRealSwipe() {
        compose.runOnUiThread {
            val host = Robolectric.buildActivity(ComponentActivity::class.java)
            controller = host
            host.setup()
            host.get().setContent {
                Box(Modifier.size(192.dp).testTag("pager")) {
                    WatchPlaybackPages(page, true, onPage = { page = it; navigated += it },
                        queueAfterLyrics = queueAfterLyrics, selected = selected,
                        bindPresentation = { selection = it; null }) { route, _ ->
                        val state = rememberLazyListState()
                        SideEffect { states[route] = state }
                        LazyColumn(Modifier.fillMaxSize().testTag(route.name), state = state) {
                            items(40) { BasicText("${route.name}:$it", Modifier.size(160.dp, 48.dp)) }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag(ProbePage.LYRICS.name).performScrollToIndex(8)
        compose.runOnIdle { page = ProbePage.QUEUE }
        compose.waitForIdle()
        compose.onNodeWithTag(ProbePage.QUEUE.name).performScrollToIndex(5)
        compose.runOnIdle { selected = false; queueAfterLyrics = true }
        compose.waitForIdle()
        compose.runOnIdle { selected = true }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(ProbePage.QUEUE, page)
            assertEquals(5, checkNotNull(states[ProbePage.QUEUE]).firstVisibleItemIndex)
            assertTrue(navigated.isEmpty())
            assertEquals(ProbePage.QUEUE, checkNotNull(selection).invoke().route)
            assertTrue(checkNotNull(selection).invoke().current)
        }
        compose.onNodeWithTag("pager").performTouchInput { swipeRight() }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(ProbePage.LYRICS, page)
            assertEquals(8, checkNotNull(states[ProbePage.LYRICS]).firstVisibleItemIndex)
            assertEquals(listOf(ProbePage.LYRICS), navigated)
            queueAfterLyrics = false
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(ProbePage.LYRICS, page)
            assertEquals(8, checkNotNull(states[ProbePage.LYRICS]).firstVisibleItemIndex)
            assertEquals(listOf(ProbePage.LYRICS), navigated)
        }
        compose.onNodeWithTag("pager").performTouchInput { swipeRight() }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(ProbePage.PLAYBACK, page) }
        compose.onNodeWithTag("pager").performTouchInput { swipeRight() }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(ProbePage.QUEUE, page)
            assertEquals(5, checkNotNull(states[ProbePage.QUEUE]).firstVisibleItemIndex)
            assertEquals(listOf(ProbePage.LYRICS, ProbePage.PLAYBACK, ProbePage.QUEUE), navigated)
        }
    }
}
