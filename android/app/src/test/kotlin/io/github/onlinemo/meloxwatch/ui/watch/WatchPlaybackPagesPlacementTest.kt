package io.github.onlinemo.meloxwatch.ui.watch

import android.app.Application
import android.os.SystemClock
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import io.github.onlinemo.meloxwatch.model.PlaybackControlsPreferences
import io.github.onlinemo.meloxwatch.model.RotaryAction
import io.github.onlinemo.meloxwatch.model.ScreenShape
import io.github.onlinemo.meloxwatch.ui.playback.PlaybackPageInputContext
import io.github.onlinemo.meloxwatch.ui.playback.PlaybackPageInputTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import io.github.onlinemo.meloxwatch.ui.ProbePage
import io.github.onlinemo.meloxwatch.ui.ProbePageSelectionSnapshot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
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

    @Test(timeout = 60_000L)
    @Config(qualifiers = "en-rUS-w240dp-h240dp-round-mdpi")
    fun nativeRotaryAfterPlaybackButtonAndSliderFocusKeepsControlsAndPageOwnership() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controls = PlaybackControlsPreferences(rotaryEnabled = true, rotaryAction = RotaryAction.MEDIA_VOLUME)
        val fixture = PlaybackPageInputTest.Fixture(scope, initialContext = PlaybackPageInputContext(
            "service-owner", null, foreground = true, mainVisible = true, independentVisible = false,
            commandPending = false, positionMs = 10_000L, durationMs = 60_000L, controls = controls,
            controlsStateKey = "saved:normal:drag", settingsRevision = 1L, rotaryFocused = false))
        var visible by mutableStateOf(true)
        var presented = true
        var playbackDispatches = 0
        var childDispatches = 0
        val receivedSteps = mutableListOf<Double>()
        var nativeInputMode: InputModeManager? = null
        var viewport by mutableStateOf(240.dp)
        var playerFontScale by mutableStateOf(1.05f)
        var currentArtwork by mutableStateOf("Current cover")
        var activeArtwork = 0
        var maximumActiveArtwork = 0
        var artworkPixelLimit = 0f
        try {
            compose.runOnUiThread {
                val host = Robolectric.buildActivity(ComponentActivity::class.java)
                controller = host
                host.setup()
                WindowCompat.setDecorFitsSystemWindows(host.get().window, false)
                host.get().setContent {
                    val axisSteps = rememberRotaryAxisSteps()
                    val inputMode = LocalInputModeManager.current
                    val density = LocalDensity.current
                    SideEffect {
                        nativeInputMode = inputMode
                        artworkPixelLimit = with(density) { 82.dp.roundToPx().toFloat() }
                    }
                    // The supported font-scale fallback retains real scroll room for rejection checks.
                    CompositionLocalProvider(LocalDensity provides Density(density.density, playerFontScale)) {
                        Box(Modifier.size(viewport)) {
                            WatchNowPlayingPage(ScreenShape.ROUND, "Track", "Artist", "Menu", {}, "Volume", {},
                                artwork = { edge ->
                                    DisposableEffect(Unit) {
                                        activeArtwork++
                                        maximumActiveArtwork = maxOf(maximumActiveArtwork, activeArtwork)
                                        onDispose { activeArtwork-- }
                                    }
                                    BasicText(currentArtwork, Modifier.size(edge).testTag("current-artwork"))
                                }, transport = { _, _, _ ->
                                    WatchPlaybackVolumeRail(0.5, true, true, true, "rail-owner",
                                        "Volume button", "Volume slider", "50%", "Unavailable", 132.dp,
                                        onToggle = {}, onBegin = { null }, onDrag = { _, _ -> false },
                                        onRelease = { false }, onCancel = {}, onSetProgress = { false },
                                        modifier = Modifier.absoluteOffset(y = (-80).dp)
                                            .onRotaryScrollEvent { childDispatches++; false })
                                }, visible = visible, isPresentedNow = { presented },
                                onInputFocus = { within, rotary ->
                                    fixture.context = fixture.context.copy(focusToken = "page-focus".takeIf { within },
                                        rotaryFocused = rotary)
                                    fixture.input.contextChanged()
                                }, onListPriority = { priority ->
                                    fixture.context = fixture.context.copy(listHasPriority = priority)
                                    fixture.input.contextChanged()
                                }, onRotaryPlayback = { event ->
                                    playbackDispatches++
                                    axisSteps(event)?.let { steps ->
                                        receivedSteps += steps
                                        fixture.input.rotary(event.uptimeMillis, steps)
                                    } ?: false
                                }) {
                                    WatchCircleButton("Details button", WatchGlyph.INFO, onClick = {})
                                    repeat(8) { BasicText("Action $it", Modifier.size(160.dp, 48.dp)) }
                                }
                        }
                    }
                }
                host.get().window.decorView.dispatchWindowFocusChanged(true)
            }
            compose.waitForIdle()
            // Clickable buttons require non-touch mode; the real owner processes native callbacks.
            shadowOf(Looper.getMainLooper()).idle()
            compose.runOnUiThread {
                assertTrue(checkNotNull(nativeInputMode).requestInputMode(InputMode.Keyboard))
            }
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            compose.runOnIdle { assertEquals(InputMode.Keyboard, checkNotNull(nativeInputMode).inputMode) }
            assertPageAtTop()
            val button = compose.onNodeWithContentDescription("Volume button")
            button.performSemanticsAction(SemanticsActions.RequestFocus) { assertTrue(it()) }
            button.assertIsFocused()
            assertTrue(dispatchNativeRotary(1_000L))
            compose.waitForIdle()
            compose.runOnIdle {
                assertTrue(fixture.context.rotaryFocused)
                assertEquals(1, playbackDispatches)
                assertEquals(0, childDispatches)
                assertEquals(1, fixture.volumeSteps.size)
                assertEquals(if (receivedSteps.single() > 0.0) 1 else -1, fixture.volumeSteps.single().delta)
                assertTrue(fixture.client.requests.isEmpty())
                fixture.context = fixture.context.copy(controls = controls.copy(rotaryAction = RotaryAction.SEEK))
                fixture.input.contextChanged()
            }
            assertPageAtTop()
            val slider = compose.onNodeWithContentDescription("Volume slider")
            slider.performSemanticsAction(SemanticsActions.RequestFocus) { assertTrue(it()) }
            slider.assertIsFocused()
            assertTrue(dispatchNativeRotary(2_000L))
            compose.waitForIdle()
            compose.runOnIdle {
                assertTrue(fixture.context.rotaryFocused)
                assertEquals(2, playbackDispatches)
                assertEquals(0, childDispatches)
                assertEquals(1, fixture.volumeSteps.size)
                assertEquals(1, fixture.client.requests.size)
                assertEquals(10_000L + if (receivedSteps.last() > 0.0) 5_000L else -5_000L,
                    fixture.client.requests.single().positionMs)
                fixture.context = fixture.context.copy(listHasPriority = true)
                fixture.input.contextChanged()
            }
            assertPageAtTop()
            // A business-level list priority rejection cannot fall through into page scrolling.
            dispatchNativeRotary(3_000L)
            compose.waitForIdle()
            compose.runOnIdle {
                assertEquals(3, playbackDispatches)
                assertEquals(1, fixture.client.requests.size)
                assertEquals(1, fixture.volumeSteps.size)
                fixture.context = fixture.context.copy(listHasPriority = false,
                    controls = controls.copy(rotaryEnabled = false))
                fixture.input.contextChanged()
            }
            assertPageAtTop()
            dispatchNativeRotary(4_000L)
            compose.waitForIdle()
            compose.runOnIdle {
                assertEquals(4, playbackDispatches)
                assertEquals(1, fixture.client.requests.size)
                assertEquals(1, fixture.volumeSteps.size)
                fixture.context = fixture.context.copy(controls = controls)
                fixture.input.contextChanged()
            }
            assertPageAtTop()
            compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription("Details button"))
            val details = compose.onNodeWithContentDescription("Details button")
            details.performSemanticsAction(SemanticsActions.RequestFocus) { assertTrue(it()) }
            details.assertIsFocused()
            assertTrue(dispatchNativeRotary(5_000L))
            compose.waitForIdle()
            compose.runOnIdle {
                assertTrue(fixture.context.listHasPriority)
                assertEquals(4, playbackDispatches)
                assertEquals(1, fixture.client.requests.size)
                assertEquals(1, fixture.volumeSteps.size)
                presented = false
            }
            dispatchNativeRotary(6_000L)
            compose.runOnIdle { assertEquals(4, playbackDispatches); visible = false }
            compose.waitForIdle()
            dispatchNativeRotary(7_000L)
            compose.runOnIdle {
                assertEquals(4, playbackDispatches)
                assertFalse(fixture.context.rotaryFocused)
                assertEquals(1, fixture.client.requests.size)
                assertEquals(1, fixture.volumeSteps.size)
            }
            // Small windows and larger glyphs retain a separately scrollable cover/placeholder.
            for ((size, fontScale) in listOf(192.dp to 1f, 240.dp to 2f)) {
                compose.runOnIdle {
                    visible = true
                    presented = true
                    viewport = size
                    playerFontScale = fontScale
                    currentArtwork = "Current cover"
                }
                compose.waitForIdle()
                // The final details row places the preceding cover completely outside the viewport.
                compose.onNode(hasScrollAction()).performScrollToIndex(2)
                compose.onNodeWithText("Action 7").performScrollTo().assertIsDisplayed()
                compose.waitForIdle()
                compose.onNodeWithTag("current-artwork").assertDoesNotExist()
                compose.runOnIdle { assertEquals(0, activeArtwork) }
                compose.onNode(hasScrollAction()).performScrollToIndex(1)
                compose.waitForIdle()
                val cover = compose.onNodeWithTag("current-artwork").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                compose.runOnIdle {
                    assertTrue(cover.width > 0f && cover.width <= artworkPixelLimit)
                    assertTrue(cover.height > 0f && cover.height <= artworkPixelLimit)
                    assertEquals(1, activeArtwork)
                    currentArtwork = "Replacement cover"
                }
                compose.waitForIdle()
                compose.onNodeWithText("Replacement cover").assertIsDisplayed()
                compose.onNodeWithText("Current cover").assertDoesNotExist()
                compose.runOnIdle { currentArtwork = "No artwork" }
                compose.waitForIdle()
                compose.onNodeWithText("No artwork").assertIsDisplayed()
                compose.onNode(hasScrollAction()).performScrollToIndex(2)
                compose.onNodeWithText("Action 7").performScrollTo().assertIsDisplayed()
                compose.waitForIdle()
                compose.onNodeWithTag("current-artwork").assertDoesNotExist()
                compose.runOnIdle { assertEquals(0, activeArtwork); visible = false }
                compose.waitForIdle()
                compose.runOnIdle { assertEquals(0, activeArtwork) }
            }
            compose.runOnIdle { assertEquals(1, maximumActiveArtwork) }
        } finally {
            compose.runOnUiThread { runBlocking { fixture.close() }; scope.cancel() }
        }
    }

    private fun assertPageAtTop() {
        val range = compose.onNode(hasScrollAction()).fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange]
        compose.runOnIdle {
            assertTrue(range.maxValue() > 0f)
            assertEquals(0f, range.value(), 0f)
        }
    }

    private fun dispatchNativeRotary(elapsedMs: Long): Boolean {
        var consumed = false
        compose.runOnUiThread {
            val now = SystemClock.uptimeMillis() + elapsedMs
            val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1,
                arrayOf(MotionEvent.PointerProperties().apply {
                    id = 0; toolType = MotionEvent.TOOL_TYPE_UNKNOWN
                }), arrayOf(MotionEvent.PointerCoords().apply { setAxisValue(MotionEvent.AXIS_SCROLL, -1f) }),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_ROTARY_ENCODER, 0)
            try { consumed = checkNotNull(controller).get().window.decorView.dispatchGenericMotionEvent(event) }
            finally { event.recycle() }
        }
        return consumed
    }
}
