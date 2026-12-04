package io.github.onlinemo.meloxwatch.ui.watch

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

/** Transient feedback must preserve the actual page owner and its scrolled list. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class,
    qualifiers = "en-rUS-w192dp-h192dp-round-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class WatchToastSceneTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var controller: ActivityController<ComponentActivity>? = null
    private lateinit var presentation: WatchToastPresentation
    private lateinit var pageOwner: Any
    private lateinit var list: LazyListState
    private var started = 0
    private var retired = 0
    private val acknowledged = mutableListOf<String>()

    @Before
    fun createHost() {
        compose.runOnUiThread {
            val host = Robolectric.buildActivity(ComponentActivity::class.java)
            controller = host
            host.setup()
            presentation = WatchToastPresentation(canPresent = { true }, canBlur = { false })
            host.get().setContent {
                WatchToastScene(presentation, visible = true, round = true,
                    visual = { WatchToastVisual(1f, 1f, 0f) }) {
                    val owner = remember { Any() }
                    val rows = rememberLazyListState()
                    DisposableEffect(owner) {
                        started++
                        onDispose { retired++ }
                    }
                    SideEffect { pageOwner = owner; list = rows }
                    LazyColumn(Modifier.fillMaxSize().testTag("toast-page-list"), state = rows) {
                        items(30) { index -> BasicText("Row $index", Modifier.height(32.dp)) }
                    }
                }
            }
        }
    }

    @After
    fun retireHost() {
        compose.runOnUiThread {
            try { if (::presentation.isInitialized) presentation.close(); controller?.close() }
            finally { controller = null }
        }
    }

    @Test
    fun showingReplacingAndHidingFeedbackPreservePageAndScroll() {
        compose.onNodeWithTag("toast-page-list").performScrollToIndex(12)
        val original = compose.runOnIdle { pageOwner to list }
        val scroll = compose.runOnIdle { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }
        assertEquals(12, scroll.first)

        fun assertPagePreserved() = compose.runOnIdle {
            assertSame(original.first, pageOwner)
            assertSame(original.second, list)
            assertEquals(scroll, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
            assertEquals(1, started)
            assertEquals(0, retired)
        }

        compose.runOnUiThread { presentation.submit("first", "First feedback") { acknowledged += "first" } }
        compose.onNodeWithText("First feedback").assertExists()
        assertPagePreserved()
        compose.runOnUiThread { presentation.submit("second", "Second feedback") { acknowledged += "second" } }
        compose.onNodeWithText("Second feedback").assertExists()
        compose.onNodeWithText("First feedback").assertDoesNotExist()
        assertPagePreserved()
        compose.runOnIdle { assertEquals(listOf("first"), acknowledged) }
        compose.runOnUiThread { presentation.hide() }
        compose.onNodeWithText("Second feedback").assertDoesNotExist()
        assertPagePreserved()
        compose.runOnIdle { assertEquals(listOf("first", "second"), acknowledged) }
    }
}
