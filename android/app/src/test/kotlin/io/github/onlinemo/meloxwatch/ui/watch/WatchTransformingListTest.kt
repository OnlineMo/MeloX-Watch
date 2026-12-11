package io.github.onlinemo.meloxwatch.ui.watch

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.wear.compose.foundation.LocalReduceMotion
import io.github.onlinemo.meloxwatch.data.themes.BackgroundRoundClip
import io.github.onlinemo.meloxwatch.data.themes.AppearanceOptions
import io.github.onlinemo.meloxwatch.ui.ProbePage
import io.github.onlinemo.meloxwatch.ui.ProbePageContent
import io.github.onlinemo.meloxwatch.ui.LocalProbePageDrawing
import io.github.onlinemo.meloxwatch.model.ScreenShape
import io.github.onlinemo.meloxwatch.ui.ProbePaneTransition
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchAppearance
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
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

/** Real list placement and physical input share the same transformed item root. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class,
    qualifiers = "en-rUS-w192dp-h192dp-round-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class WatchTransformingListTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var controller: ActivityController<ComponentActivity>? = null
    private lateinit var state: WatchListState
    private lateinit var viewport: LayoutCoordinates
    private val rows = mutableMapOf<Int, LayoutCoordinates>()
    private val actions = mutableListOf<Int>()
    private var edgeScalingEnabled by mutableStateOf(true)
    private var visible by mutableStateOf(true)
    private var presented by mutableStateOf(true)
    private var reducedMotion by mutableStateOf(false)
    private var paneMayUse = false
    private var paneDrawing = false
    private var rowKeyVersion by mutableStateOf(0)
    private var staticDrawing by mutableStateOf(false)
    private var viewportExtent by mutableStateOf(192)
    private var pageContentHost by mutableStateOf(false)
    private var currentFrameDrawing by mutableStateOf(false)
    private var frontCoordinates: LayoutCoordinates? = null
    private var frontPaints = 0

    @Before
    fun createHost() {
        compose.runOnUiThread {
            val host = Robolectric.buildActivity(ComponentActivity::class.java)
            controller = host
            host.setup()
            WindowCompat.setDecorFitsSystemWindows(host.get().window, false)
        }
    }

    @After
    fun retireHost() {
        compose.runOnUiThread {
            try { controller?.close() }
            finally { controller = null }
        }
    }

    @Test
    fun roundRowsStartAtTopKeepFourDpVisualGapsAndActivateOnlyAtFullSize() {
        compose.runOnUiThread {
            checkNotNull(controller).get().setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1f), LocalReduceMotion provides reducedMotion,
                    LocalWatchAppearance provides AppearanceOptions(edgeScalingEnabled = edgeScalingEnabled),
                    LocalWatchPlaybackDrawing provides staticDrawing, LocalProbePageDrawing provides currentFrameDrawing) {
                    var origin by remember { mutableStateOf<Offset?>(null) }
                    Box(Modifier.size(viewportExtent.dp).testTag("viewport").onGloballyPositioned {
                        viewport = it
                        val next = it.positionInWindow()
                        if (origin != next) origin = next
                    }, contentAlignment = Alignment.TopCenter) {
                        val edge = origin?.let { position -> WatchRowEdgeContext(
                            BackgroundRoundClip(position.x + viewportExtent / 2f,
                                position.y + viewportExtent / 2f, viewportExtent / 2f), { true }) }
                        if (pageContentHost) ProbePaneTransition(ProbePage.LIBRARY, presented,
                            contentKey = { it }, isReturning = { _, _ -> false }) { _, paneActive ->
                            ProbePageContent(ScreenShape.RECTANGULAR, resetScroll = null,
                                visible = visible && paneActive, ownerKey = "retained-front", physicalCircle = null,
                                allowTransform = false) {
                                item(key = "retained-front") {
                                    WatchContentRow(Modifier.testTag("retained-front").onGloballyPositioned { frontCoordinates = it }
                                        .drawWithContent { frontPaints++; drawContent() }, onClick = { actions += 99 }) {
                                        WatchText("Retained front")
                                    }
                                }
                            }
                        } else ProbePaneTransition(ProbePage.LIBRARY, presented, contentKey = { it }, isReturning = { _, _ -> false }) { _, paneActive ->
                            val listState = rememberWatchListState()
                            val drawing = LocalWatchPlaybackDrawing.current
                            SideEffect { state = listState; paneMayUse = paneActive; paneDrawing = drawing }
                            Box(Modifier.fillMaxHeight().width(192.dp), contentAlignment = Alignment.TopCenter) {
                                CompositionLocalProvider(LocalWatchRowEdgeContext provides edge) {
                                    WatchTransformingList(listState, Modifier.width(160.dp).fillMaxHeight(),
                                        allowTransform = true, visible = visible && paneActive, ownerKey = "round-gap-test",
                                        isPresentedNow = { visible && presented && paneActive },
                                        contentPadding = PaddingValues(vertical = 12.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        items(12, key = { if (it == 4 && rowKeyVersion != 0) "row:$it:$rowKeyVersion" else "row:$it" }) { index ->
                                            WatchContentRow(Modifier.testTag("row-action:$index").onGloballyPositioned { rows[index] = it },
                                                onClick = { actions += index }) { WatchText("Row $index") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(state.transforms)
            assertEquals("row:0", state.visibleKeys.first())
            val root = viewport.boundsInWindow()
            val first = bounds(0)
            assertEquals(root.top + 12f, first.top, 1.1f)
            assertTrue(first.height >= 26f && first.height < 48f)
            assertVisibleGaps(root)
        }
        clickVisualCenter(0)
        compose.runOnIdle { assertTrue(actions.isEmpty()) }

        // The library's accessibility scroll-to-index brings the item into its full-size center.
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(4)
        compose.waitForIdle()
        compose.runOnIdle {
            val center = bounds(4)
            assertTrue(center.width >= 48f && center.height >= 48f)
            assertEquals(52f, center.height, 0.1f)
            assertVisibleGaps(viewport.boundsInWindow())
        }
        clickVisualCenter(4)
        compose.runOnIdle { assertEquals(listOf(4), actions) }

        placeScaledControl()
        compose.runOnIdle {
            val item = state.transformed.layoutInfo.visibleItems.single { it.index == 4 }
            assertTrue(item.transformedHeight >= 48)
            assertTrue(item.transformedHeight.toFloat() / item.measuredHeight < 0.985f)
            assertTrue(bounds(4).height >= 48f && bounds(4).height < 52f)
            assertVisibleGaps(viewport.boundsInWindow())
        }
        compose.onNodeWithTag("row-action:4").assertIsEnabled().assertHasClickAction()
        clickVisualCenter(4)
        compose.runOnIdle { assertEquals(listOf(4, 4), actions) }

        val scaledPoint = visualCenter(4)
        compose.onNodeWithTag("viewport").performTouchInput {
            down(scaledPoint)
            moveTo(scaledPoint - Offset(0f, 40f))
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(state.transforms)
            assertTrue(state.scrollable.isScrollInProgress)
            assertMeasuredRows()
            assertVisibleGaps(viewport.boundsInWindow())
            assertEquals(listOf(4, 4), actions)
        }
        compose.onNodeWithTag("viewport").performTouchInput { up() }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(listOf(4, 4), actions) }

        placeScaledControl()
        lateinit var motionState: WatchListState
        compose.runOnIdle {
            motionState = state
            staticDrawing = true
            presented = false
            viewportExtent = 184
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertSame(motionState, state)
            assertFalse(paneMayUse)
            assertTrue(paneDrawing)
            assertTrue(state.transforms)
            assertEquals(184f, viewport.boundsInWindow().height, 0.1f)
            assertMeasuredRows()
            assertVisibleGaps(viewport.boundsInWindow())
        }
        compose.onNodeWithTag("row-action:4").assertDoesNotExist()
        clickVisualCenter(4)
        compose.runOnIdle {
            assertEquals(listOf(4, 4), actions)
            viewportExtent = 192
            presented = true
            staticDrawing = false
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertSame(motionState, state)
            assertTrue(paneMayUse)
            assertFalse(paneDrawing)
            assertMeasuredRows()
        }

        placeScaledControl()
        val hiddenPoint = visualCenter(4)
        lateinit var retainedState: WatchListState
        compose.onNodeWithTag("viewport").performTouchInput { down(hiddenPoint) }
        compose.runOnIdle { retainedState = state; presented = false }
        compose.waitForIdle()
        compose.runOnIdle {
            assertSame(retainedState, state)
            assertFalse(paneMayUse)
            assertFalse(paneDrawing)
        }
        compose.onNodeWithTag("row-action:4").assertDoesNotExist()
        compose.onNodeWithTag("viewport").performTouchInput { up() }
        compose.runOnIdle { assertEquals(listOf(4, 4), actions); presented = true }
        compose.waitForIdle()
        compose.runOnIdle {
            assertSame(retainedState, state)
            assertTrue(paneMayUse)
            assertTrue("row:4" in state.visibleKeys)
        }

        placeScaledControl()
        val replacedPoint = visualCenter(4)
        compose.onNodeWithTag("viewport").performTouchInput { down(replacedPoint) }
        compose.runOnIdle { rowKeyVersion = 1 }
        compose.waitForIdle()
        compose.onNodeWithTag("viewport").performTouchInput { up() }
        compose.runOnIdle { assertEquals(listOf(4, 4), actions) }

        placeScaledControl()
        val clippedPoint = visualCenter(4)
        compose.onNodeWithTag("viewport").performTouchInput { down(clippedPoint) }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(9)
        compose.waitForIdle()
        compose.onNodeWithTag("row-action:4").assertDoesNotExist()
        compose.onNodeWithTag("viewport").performTouchInput { up() }
        compose.runOnIdle { assertEquals(listOf(4, 4), actions); rowKeyVersion = 0 }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(4)
        compose.waitForIdle()

        var handoffIndex = 0
        compose.runOnIdle {
            handoffIndex = state.transformed.layoutInfo.visibleItems.first { it.offset >= 0 }.index
            edgeScalingEnabled = false
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(!state.transforms)
            assertEquals(handoffIndex, state.plain.firstVisibleItemIndex)
            state.plain.layoutInfo.visibleItemsInfo.zipWithNext().forEach { (above, below) ->
                assertEquals(4, below.offset - above.offset - above.size)
            }
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(7)
        compose.runOnIdle { edgeScalingEnabled = true }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(state.transforms)
            assertTrue("row:7" in state.visibleKeys)
        }

        compose.runOnIdle { retainedState = state; reducedMotion = true }
        compose.waitForIdle()
        compose.runOnIdle {
            assertSame(retainedState, state)
            assertTrue(state.transforms)
            assertTrue("row:7" in state.visibleKeys)
            reducedMotion = false
        }
        compose.waitForIdle()
        compose.runOnIdle { assertSame(retainedState, state); assertTrue("row:7" in state.visibleKeys) }

        compose.runOnIdle { visible = false }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(state.transforms)
            assertTrue("row:7" in state.visibleKeys)
            visible = true
        }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue("row:7" in state.visibleKeys) }

        compose.runOnUiThread { state.requestScrollToItem(0) }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals("row:0", state.visibleKeys.first())
            assertEquals(viewport.boundsInWindow().top + 12f, bounds(0).top, 1.1f)
        }

        // A readable row just below 48dp uses only its half of the fixed inter-row gap.
        compose.runOnUiThread {
            checkNotNull(controller).get().lifecycleScope.launch { state.transformed.scrollToItem(4, 40) }
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue(bounds(4).height >= 44f && bounds(4).height < 48f)
            assertVisibleGaps(viewport.boundsInWindow())
        }
        compose.onNodeWithTag("row-action:4").assertIsEnabled().assertHasClickAction()
        clickVisualCenter(4)
        compose.runOnIdle { assertEquals(listOf(4, 4, 4), actions) }
        var extendedPoint = Offset.Zero
        compose.runOnIdle {
            val row = bounds(4)
            val halfExtra = (48f - row.height) / 2f
            assertTrue(halfExtra > 0f && halfExtra <= 2f)
            extendedPoint = Offset(row.center.x, row.bottom + halfExtra / 2f) - viewport.positionInWindow()
        }
        compose.onNodeWithTag("viewport").performTouchInput { click(extendedPoint) }
        compose.runOnIdle { assertEquals(listOf(4, 4, 4, 4), actions) }

        // The real page host keeps its body while work/input is retired, then removes truly hidden content.
        var retainedPoint = Offset.Zero
        var previousPaints = 0
        compose.runOnIdle {
            pageContentHost = true
            visible = false
            presented = false
            staticDrawing = true
        }
        compose.waitForIdle()
        compose.runOnIdle {
            drawPageHost()
            assertTrue(frontCoordinates?.isAttached == true)
            assertTrue(frontPaints > 0)
            val front = checkNotNull(frontCoordinates).boundsInWindow()
            assertTrue(front.overlaps(viewport.boundsInWindow()))
            retainedPoint = front.center - viewport.positionInWindow()
            assertEquals(listOf(4, 4, 4, 4), actions)
        }
        compose.onNodeWithTag("retained-front").assertDoesNotExist()
        compose.onNodeWithTag("viewport").performTouchInput { click(retainedPoint) }
        compose.runOnIdle {
            assertEquals(listOf(4, 4, 4, 4), actions)
            previousPaints = frontPaints
            staticDrawing = false
        }
        compose.waitForIdle()
        compose.runOnIdle {
            drawPageHost()
            assertFalse(frontCoordinates?.isAttached == true)
            assertEquals(previousPaints, frontPaints)
        }
        compose.runOnIdle { previousPaints = frontPaints; currentFrameDrawing = true }
        compose.waitForIdle()
        compose.runOnIdle {
            drawPageHost()
            assertTrue(frontCoordinates?.isAttached == true)
            assertTrue(frontPaints > previousPaints)
            assertFalse(staticDrawing || visible || presented)
            val front = checkNotNull(frontCoordinates).boundsInWindow()
            assertTrue(front.overlaps(viewport.boundsInWindow()))
            retainedPoint = front.center - viewport.positionInWindow()
        }
        compose.onNodeWithTag("retained-front").assertDoesNotExist()
        compose.onNodeWithTag("viewport").performTouchInput { click(retainedPoint) }
        compose.runOnIdle {
            assertEquals(listOf(4, 4, 4, 4), actions)
            previousPaints = frontPaints
            currentFrameDrawing = false
        }
        compose.waitForIdle()
        compose.runOnIdle {
            drawPageHost()
            assertFalse(frontCoordinates?.isAttached == true)
            assertEquals(previousPaints, frontPaints)
        }
        compose.runOnIdle { visible = true; presented = true }
        compose.waitForIdle()
        compose.runOnIdle { drawPageHost() }
        compose.onNodeWithTag("retained-front").assertIsEnabled().assertHasClickAction().performClick()
        compose.runOnIdle { assertEquals(listOf(4, 4, 4, 4, 99), actions) }
    }

    private fun drawPageHost() {
        // Robolectric's Compose clock lays out the tree but does not run Android's draw pass.
        val view = checkNotNull(controller).get().window.decorView
        assertTrue(view.width > 0 && view.height > 0)
        val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        try { view.draw(android.graphics.Canvas(bitmap)) }
        finally { bitmap.recycle() }
    }

    private fun bounds(index: Int): Rect = checkNotNull(rows[index]).boundsInWindow()

    private fun drawBounds(coordinates: LayoutCoordinates): Rect {
        // Window-clipped fragments cannot prove the scale of a partly visible row.
        val start = coordinates.localToWindow(Offset.Zero)
        val end = coordinates.localToWindow(Offset(coordinates.size.width.toFloat(), coordinates.size.height.toFloat()))
        return Rect(start.x, start.y, end.x, end.y)
    }

    private fun assertMeasuredRows() {
        val root = viewport.boundsInWindow()
        var scaledRows = 0
        state.transformed.layoutInfo.visibleItems.forEach { item ->
            val row = rows[item.index]?.takeIf { it.isAttached }?.let(::drawBounds)
            if (row != null && row.overlaps(root) &&
                item.measuredHeight > 0 && item.transformedHeight > 0) {
                assertEquals(item.transformedHeight.toFloat(), row.height, 1.1f)
                assertEquals(160f * item.transformedHeight / item.measuredHeight, row.width, 1.1f)
                assertEquals(root.center.x, row.center.x, 1.1f)
                if (item.transformedHeight < item.measuredHeight) scaledRows++
            }
        }
        assertTrue(scaledRows > 0)
    }

    private fun assertVisibleGaps(root: Rect) {
        val visible = state.transformed.layoutInfo.visibleItems.mapNotNull { item ->
            rows[item.index]?.takeIf { it.isAttached }?.let(::drawBounds)
                ?.takeIf { it.top >= root.top && it.bottom <= root.bottom && it.height > 0f }
        }
        assertTrue(visible.size >= 3)
        visible.zipWithNext().forEach { (above, below) -> assertEquals(4f, below.top - above.bottom, 0.1f) }
    }

    private fun clickVisualCenter(index: Int) {
        val point = visualCenter(index)
        compose.onNodeWithTag("viewport").performTouchInput { click(point) }
    }

    private fun visualCenter(index: Int): Offset {
        var point = Offset.Zero
        compose.runOnIdle { point = bounds(index).center - viewport.positionInWindow() }
        return point
    }

    private fun placeScaledControl() {
        compose.runOnUiThread {
            checkNotNull(controller).get().lifecycleScope.launch { state.transformed.scrollToItem(4, 30) }
        }
        compose.waitForIdle()
    }
}
