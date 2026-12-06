package io.github.onlinemo.meloxwatch.ui.lyrics

import android.view.ViewGroup
import android.graphics.RenderNode
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.lyrics.LocalLyricsParser
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsClockMapping
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayState
import io.github.onlinemo.meloxwatch.data.themes.AppearanceOptions
import io.github.onlinemo.meloxwatch.model.ScreenShape
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.ui.watch.WatchLyricsPage
import io.github.onlinemo.meloxwatch.ui.watch.WatchLyricsMotionDrawing
import io.github.onlinemo.meloxwatch.ui.watch.WatchLyricsMotionScope
import io.github.onlinemo.meloxwatch.ui.lyrics.entry.LyricsDrawingSource
import io.github.onlinemo.meloxwatch.ui.ProbePage
import io.github.onlinemo.meloxwatch.ui.ProbePageRuntime
import io.github.onlinemo.meloxwatch.ui.ProbePageRuntimeTestFixture
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchCheckRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchChoiceRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchSwitchRow
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchAppearance
import kotlin.math.hypot
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/** Actual page placement and touch targets; pure geometry does not cover an RTL parent origin. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "en-rUS-w192dp-h192dp-round-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class WatchLyricsPagePlacementTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var controller: ActivityController<ComponentActivity>? = null
    private val hostActivity: ComponentActivity get() = checkNotNull(controller).get()

    @Before
    fun createHostWithinTheComposeRule() {
        compose.runOnUiThread {
            val host = Robolectric.buildActivity(ComponentActivity::class.java)
            controller = host
            host.setup()
            WindowCompat.setDecorFitsSystemWindows(host.get().window, false)
        }
    }

    @After
    fun retireHostBeforeTheComposeRuleFinishes() {
        compose.runOnUiThread {
            try {
                // close follows the actual lifecycle even when setup or an assertion failed.
                controller?.close()
            } finally {
                controller = null
            }
        }
    }

    @Test
    fun ltrRoundPageKeepsTextAndToolbarActionsReachableWithAsymmetricInsets() {
        assertActualPlacement(LayoutDirection.Ltr)
    }

    @Test
    fun rtlRoundPageKeepsTextAndToolbarActionsReachableWithAsymmetricInsets() {
        assertActualPlacement(LayoutDirection.Rtl)
    }

    @Test(timeout = 60_000L)
    fun anActuallyRecordedLyricsViewportSurvivesBothDirectionsAfterTheOriginalPageRetires() {
        var ownedLayer: GraphicsLayer? = null
        compose.runOnUiThread {
            hostActivity.setContent {
                val layer = rememberGraphicsLayer()
                SideEffect { ownedLayer = layer }
                Box(Modifier.fillMaxSize())
            }
        }
        compose.waitForIdle()
        compose.runOnIdle {
            var moving = false
            var rootVisible = true
            var source = WatchLyricsMotionScope(LyricsDrawingSource("queue", 1L, "entry", 7L),
                LyricsDisplayState.Loading, AppearanceOptions(), null, 3L, Any(), LyricsClockMapping(), false)
            val fixture = ProbePageRuntimeTestFixture { moving }
            val drawing = WatchLyricsMotionDrawing(checkNotNull(ownedLayer), { rootVisible }, { source })
            val node = RenderNode("lyrics-motion-boundary").apply { setPosition(0, 0, 192, 192) }
            var bodyDraws = 0
            var retirements = 0
            fun draw(page: ProbePageRuntime.PageBinding?, ready: Boolean) {
                val native = node.beginRecording(192, 192)
                try {
                    assertTrue(native.isHardwareAccelerated)
                    val canvas = CanvasDrawScope()
                    val body = object : ContentDrawScope, DrawScope by canvas {
                        override fun drawContent() { bodyDraws++; drawRect(Color.Red) }
                    }
                    canvas.draw(Density(1f), LayoutDirection.Ltr, Canvas(native), Size(192f, 192f)) {
                        drawing.draw(body, page, ready)
                    }
                } finally { node.endRecording() }
            }
            try {
                val original = fixture.page()
                checkNotNull(original.installUiWork { retirements++ })
                assertFalse(drawing.hasRetainedFrame)
                draw(original, true)
                assertTrue(drawing.hasRetainedFrame)
                assertEquals(1, bodyDraws)
                drawing.beginMotion()
                moving = true
                fixture.selection.invalidate()
                assertFalse(original.visibleNow)
                assertEquals(1, retirements)
                draw(original, false)
                assertTrue(drawing.hasRetainedFrame)
                assertEquals(1, bodyDraws)
                drawing.settle(ProbePage.PLAYBACK)
                assertTrue(drawing.hasRetainedFrame)
                drawing.beginMotion()
                draw(null, false)
                assertTrue(drawing.hasRetainedFrame)
                assertEquals(1, bodyDraws)
                drawing.settle(ProbePage.LYRICS)
                moving = false
                fixture.selection.refresh()
                val successor = fixture.page()
                draw(successor, true)
                assertEquals(2, bodyDraws)
                assertTrue(drawing.hasRetainedFrame)
                source = source.copy(identity = source.identity.copy(sourceGeneration = 8L))
                drawing.beginMotion()
                draw(null, false)
                assertFalse(drawing.hasRetainedFrame)
                assertEquals(2, bodyDraws)
                rootVisible = false
                draw(successor, true)
                assertEquals(2, bodyDraws)
            } finally { drawing.close(); node.discardDisplayList(); fixture.close() }
        }
    }

    @Test
    fun narrowWatchRowsKeepTextAndPointerTargetsAtLargestApplicationSpacing(): Unit {
        assertWatchControlWidth(48f)
    }

    @Test
    fun regularWidthWatchRowsKeepTextAndPointerTargetsWithLargeFonts(): Unit {
        assertWatchControlWidth(160f)
    }

    private fun assertWatchControlWidth(width: Float) {
        for (kind in 0..3) {
            var calls = 0
            compose.runOnUiThread {
                hostActivity.setContent {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, 2f),
                        LocalWatchAppearance provides AppearanceOptions(scalePercent = 120)) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Box(Modifier.width(width.dp)) {
                                when (kind) {
                                    0 -> WatchCheckRow(CONTROL_LABEL, checked = false) { calls++ }
                                    1 -> WatchSwitchRow(CONTROL_LABEL, checked = false) { calls++ }
                                    2 -> WatchChoiceRow(CONTROL_LABEL, selected = false) { calls++ }
                                    else -> WatchActionRow(CONTROL_LABEL) { calls++ }
                                }
                            }
                        }
                    }
                }
            }
            compose.waitForIdle()
            val label = compose.onNodeWithText(CONTROL_LABEL, useUnmergedTree = true).assertIsDisplayed()
            val action = compose.onNode(hasText(CONTROL_LABEL) and hasClickAction()).assertIsDisplayed()
            val text = bounds(label)
            val target = bounds(action)
            assertEquals(width, target.width, TOLERANCE)
            assertTrue(target.height >= 48f - TOLERANCE)
            assertTrue(text.width >= 48f - TOLERANCE)
            assertInside(target, text)
            // 真实触控交付检查共用整行仍只发送一次原回调。
            action.performTouchInput { click() }
            compose.runOnIdle { assertEquals(1, calls) }
        }
    }

    private fun assertActualPlacement(direction: LayoutDirection) {
        val document = runBlocking { LocalLyricsParser().parse("[00:01]$LYRIC\n[00:02]Next".toByteArray()) }
        val identity = LyricsPageIdentity(TrackKey("local", "placement-track"), "queue", "entry", 1L)
        var captured: WindowSnapshot? = null
        var backCalls = 0
        var settingsCalls = 0
        val previews = ArrayList<LyricsPlayPreview>()
        compose.runOnUiThread {
            hostActivity.setContent {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    val density = LocalDensity.current
                    val window = LocalWindowInfo.current.containerSize
                    val insets = WindowInsets.safeDrawing.union(WindowInsets.ime)
                    val snapshot = with(density) {
                        WindowSnapshot(window.width.toDp().value, window.height.toDp().value,
                            insets.getLeft(this, direction).toDp().value, insets.getTop(this).toDp().value,
                            insets.getRight(this, direction).toDp().value, insets.getBottom(this).toDp().value)
                    }
                    SideEffect { captured = snapshot }
                    MaterialTheme {
                        WatchLyricsPage(identity, LyricsPageContent.Ready(document), 1_000L, 60_000L,
                            ScreenShape.ROUND, visible = true,
                            options = LyricsDisplayOptions(alignment = LyricsAlignment.START), canSeek = true,
                            onPreviewPlayFromLine = { previews += it }, onBack = { backCalls++ },
                            onSettings = { settingsCalls++ }, modifier = Modifier.testTag(PAGE_TAG))
                    }
                }
            }
        }
        compose.runOnUiThread {
            val content = hostActivity.findViewById<ViewGroup>(android.R.id.content)
            check(content.childCount > 0)
            val fixture = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(12, 8, 8, 14))
                .setVisible(WindowInsetsCompat.Type.systemBars(), true)
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.NONE)
                .setVisible(WindowInsetsCompat.Type.ime(), false)
                .build()
            // Fix the outer host input while retaining Compose's own inset listener and layout.
            ViewCompat.setOnApplyWindowInsetsListener(content) { _, _ -> fixture }
            ViewCompat.dispatchApplyWindowInsets(content, fixture)
        }
        compose.waitForIdle()
        val window = compose.runOnIdle { checkNotNull(captured) }
        // Verify the real host/insets before using them as the bounds oracle.
        assertEquals(192f, window.width, TOLERANCE)
        assertEquals(192f, window.height, TOLERANCE)
        assertEquals(12f, window.left, TOLERANCE)
        assertEquals(8f, window.top, TOLERANCE)
        assertEquals(8f, window.right, TOLERANCE)
        assertEquals(14f, window.bottom, TOLERANCE)
        val page = bounds(compose.onNodeWithTag(PAGE_TAG))
        assertEquals(0f, page.left, TOLERANCE)
        assertEquals(0f, page.top, TOLERANCE)
        assertEquals(window.width, page.width, TOLERANCE)
        assertEquals(window.height, page.height, TOLERANCE)
        val viewport = Rect(window.left, window.top, window.width - window.right, window.height - window.bottom)
        val back = compose.onNodeWithContentDescription(hostActivity.getString(R.string.lyrics_back))
        val settings = compose.onNodeWithContentDescription(hostActivity.getString(R.string.lyrics_settings))
        for (action in listOf(back, settings)) {
            action.assertIsDisplayed()
            val target = bounds(action)
            assertInside(viewport, target)
            assertEquals(48f, target.width, TOLERANCE)
            assertEquals(48f, target.height, TOLERANCE)
            assertTrue(hypot((target.center.x - page.center.x).toDouble(),
                (target.center.y - page.center.y).toDouble()) + 24.0 <= page.width / 2.0 - 8.0 + TOLERANCE)
        }
        val line = compose.onNode(hasText(LYRIC) and hasClickAction()).assertIsDisplayed()
        val reading = bounds(line)
        assertTrue(reading.left >= viewport.left - TOLERANCE && reading.right <= viewport.right + TOLERANCE)
        assertTrue(reading.width >= 96f - TOLERANCE)
        assertTrue(reading.center.y in viewport.top..viewport.bottom)
        assertTrue(hypot((reading.center.x - page.center.x).toDouble(),
            (reading.center.y - page.center.y).toDouble()) <= page.width / 2.0 - 8.0 + TOLERANCE)

        // Pointer delivery also proves reachability; a semantics-only click could bypass clipping.
        back.performTouchInput { click() }
        settings.performTouchInput { click() }
        line.performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, backCalls)
            assertEquals(1, settingsCalls)
            assertEquals(1, previews.size)
            assertEquals(identity, previews.single().identity)
            assertEquals(document.documentId, previews.single().target.documentId)
            assertEquals(1_000L, previews.single().target.mediaPositionMs)
        }
    }

    private fun bounds(node: SemanticsNodeInteraction): Rect {
        val measured = node.getUnclippedBoundsInRoot()
        return Rect(measured.left.value, measured.top.value, measured.right.value, measured.bottom.value)
    }

    private fun assertInside(viewport: Rect, target: Rect) {
        assertTrue(target.left >= viewport.left - TOLERANCE && target.top >= viewport.top - TOLERANCE)
        assertTrue(target.right <= viewport.right + TOLERANCE && target.bottom <= viewport.bottom + TOLERANCE)
    }

    private data class WindowSnapshot(
        val width: Float,
        val height: Float,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    )

    companion object {
        private const val LYRIC = "أغنية"
        private const val CONTROL_LABEL = "字"
        private const val PAGE_TAG = "placement:lyrics"
        private const val TOLERANCE = 0.75f
    }
}
