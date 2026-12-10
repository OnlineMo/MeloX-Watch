package io.github.onlinemo.meloxwatch.ui.lyrics

import android.view.ViewGroup
import android.graphics.RenderNode
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.MeloXApplication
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
import io.github.onlinemo.meloxwatch.ui.ProbeEdgeBackDrawing
import io.github.onlinemo.meloxwatch.ui.ProbeEdgeBackRecordedHold
import io.github.onlinemo.meloxwatch.ui.ProbeEdgeBackRecordedProvider
import io.github.onlinemo.meloxwatch.ui.ProbeEdgeBackScope
import io.github.onlinemo.meloxwatch.ui.watch.WatchEdgeBackGeometry
import io.github.onlinemo.meloxwatch.ui.watch.WatchHeaderBackdrop
import io.github.onlinemo.meloxwatch.ui.watch.WatchHeaderBackdropHost
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchHeaderBackdropHost
import io.github.onlinemo.meloxwatch.ui.watch.WatchHeaderBackdropSource
import io.github.onlinemo.meloxwatch.ui.watch.rememberWatchHeaderBackdrop
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchBodyDrawn
import io.github.onlinemo.meloxwatch.ui.watch.WatchDisplayState
import io.github.onlinemo.meloxwatch.ui.watch.WatchIdleSurface
import io.github.onlinemo.meloxwatch.ui.watch.WatchIdleViewport
import io.github.onlinemo.meloxwatch.ui.watch.watchIdleBodyDraw
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchCheckRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchChoiceRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchSwitchRow
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchAppearance
import kotlin.math.hypot
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineScope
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
import org.robolectric.nativeruntime.RenderNodeNatives
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import androidx.wear.compose.foundation.LocalReduceMotion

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
        assertActualPlacement(LayoutDirection.Ltr, verifyTerminalStates = true)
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
            val layer = checkNotNull(ownedLayer)
            val drawing = WatchLyricsMotionDrawing(layer, { rootVisible }, { source })
            val node = RenderNode("lyrics-motion-boundary").apply { setPosition(0, 0, 192, 192) }
            var bodyDraws = 0
            var retirements = 0
            fun draw(page: ProbePageRuntime.PageBinding?, ready: Boolean, replayOnly: Boolean = false) {
                val native = node.beginRecording(192, 192)
                try {
                    assertTrue(native.isHardwareAccelerated)
                    val canvas = CanvasDrawScope()
                    val body = object : ContentDrawScope, DrawScope by canvas {
                        override fun drawContent() { bodyDraws++; drawRect(Color.Red) }
                    }
                    canvas.draw(Density(1f), LayoutDirection.Ltr, Canvas(native), Size(192f, 192f)) {
                        if (replayOnly) with(body) { drawLayer(layer) } else drawing.draw(body, page, ready)
                    }
                } finally { node.endRecording() }
            }
            fun recreateNativeCommands() {
                val native = nativeRenderNode(layer)
                assertTrue(native.hasDisplayList())
                discardNativeDisplayList(native)
                assertFalse(native.hasDisplayList())
                draw(null, false, replayOnly = true)
                assertTrue(native.hasDisplayList())
            }
            try {
                val original = fixture.page()
                checkNotNull(original.installUiWork { retirements++ })
                assertFalse(drawing.hasRetainedFrame)
                draw(original, true)
                assertTrue(drawing.hasRetainedFrame)
                assertEquals(1, bodyDraws)
                recreateNativeCommands()
                assertEquals(2, bodyDraws)
                assertTrue(drawing.hasRetainedFrame)
                drawing.beginMotion()
                moving = true
                fixture.selection.invalidate()
                assertFalse(original.visibleNow)
                assertEquals(1, retirements)
                draw(original, false)
                assertTrue(drawing.hasRetainedFrame)
                assertEquals(2, bodyDraws)
                drawing.settle(ProbePage.PLAYBACK)
                assertTrue(drawing.hasRetainedFrame)
                drawing.beginMotion()
                draw(null, false)
                assertTrue(drawing.hasRetainedFrame)
                assertEquals(2, bodyDraws)
                drawing.settle(ProbePage.LYRICS)
                moving = false
                fixture.selection.refresh()
                val successor = fixture.page()
                draw(successor, true)
                assertEquals(3, bodyDraws)
                assertTrue(drawing.hasRetainedFrame)
                recreateNativeCommands()
                assertEquals(4, bodyDraws)
                val edgePin = checkNotNull(drawing.pinForEdgeBack())
                try {
                    assertTrue(edgePin.valid)
                    recreateNativeCommands()
                    assertEquals(4, bodyDraws)
                    assertFalse(edgePin.valid)
                } finally { edgePin.close() }
                draw(successor, true)
                assertEquals(5, bodyDraws)
                drawing.beginMotion()
                drawing.settle(ProbePage.LYRICS)
                // Awaiting remains a held frame even before this visible binding retires.
                recreateNativeCommands()
                assertEquals(5, bodyDraws)
                assertFalse(drawing.hasRetainedFrame)
                draw(successor, true)
                assertEquals(6, bodyDraws)
                drawing.beginMotion()
                recreateNativeCommands()
                assertEquals(6, bodyDraws)
                assertFalse(drawing.hasRetainedFrame)
                drawing.settle(ProbePage.LYRICS)
                draw(successor, true)
                assertEquals(7, bodyDraws)
                rootVisible = false
                recreateNativeCommands()
                assertEquals(7, bodyDraws)
                rootVisible = true
                draw(successor, true)
                assertEquals(8, bodyDraws)
                successor.close()
                recreateNativeCommands()
                assertEquals(8, bodyDraws)
                val current = fixture.page()
                draw(current, true)
                assertEquals(9, bodyDraws)
                assertTrue(drawing.hasRetainedFrame)
                source = source.copy(identity = source.identity.copy(sourceGeneration = 8L))
                recreateNativeCommands()
                assertEquals(9, bodyDraws)
                assertFalse(drawing.hasRetainedFrame)
                drawing.beginMotion()
                draw(null, false)
                assertFalse(drawing.hasRetainedFrame)
                assertEquals(9, bodyDraws)
                rootVisible = false
                draw(current, true)
                assertEquals(9, bodyDraws)
            } finally { drawing.close(); discardNativeDisplayList(node); fixture.close() }
        }
    }

    @Test(timeout = 60_000L)
    fun nativeEdgeFrameRepaintsItsVisiblePageButCannotReadLiveContentAfterClaimOrHide() {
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
            val layer = checkNotNull(ownedLayer)
            val fixture = ProbePageRuntimeTestFixture()
            val page = fixture.page()
            val source = ProbeEdgeBackScope(page.route, Any(), Any(), Any())
            var rootVisible = true
            val drawing = ProbeEdgeBackDrawing(layer, { source.takeIf { rootVisible } })
            val geometry = WatchEdgeBackGeometry(192.0, 192.0, 20.0)
            val parent = RenderNode("edge-frame-boundary").apply { setPosition(0, 0, 192, 192) }
            try {
                val nativeLayer = nativeRenderNode(layer)
                var bodyDraws = 0
                var pinned = 0
                var released = 0
                var lost = 0
                val firstProvider = object : ProbeEdgeBackRecordedProvider {
                    override fun pin(): ProbeEdgeBackRecordedHold {
                        pinned++
                        return object : ProbeEdgeBackRecordedHold {
                            private var open = true
                            override val valid: Boolean get() = open
                            override fun releaseUnadmitted() = Unit
                            override fun retainAfterParentClearFailure() = error("Unexpected parent clear failure")
                            override fun close() { if (open) { open = false; released++ } }
                        }
                    }
                }
                val secondProvider = object : ProbeEdgeBackRecordedProvider {
                    override fun pin(): ProbeEdgeBackRecordedHold = firstProvider.pin()
                }
                var provider: ProbeEdgeBackRecordedProvider? = null
                fun onHardwareCanvas(action: ContentDrawScope.() -> Unit) {
                    val native = parent.beginRecording(192, 192)
                    try {
                        assertTrue(native.isHardwareAccelerated)
                        val canvas = CanvasDrawScope()
                        val body = object : ContentDrawScope, DrawScope by canvas {
                            override fun drawContent() {
                                bodyDraws++
                                provider?.let(drawing::notePlaybackProviderForRecording)
                                drawRect(Color.Red)
                            }
                        }
                        canvas.draw(Density(1f), LayoutDirection.Ltr, Canvas(native), Size(192f, 192f)) {
                            body.action()
                        }
                    } finally { parent.endRecording() }
                }
                fun drawNormal() {
                    drawing.notePresented(page)
                    onHardwareCanvas { drawing.draw(this, fixture.selection, geometry, false, 0f) { error("Normal frame lost") } }
                }
                fun recreateNativeCommands() {
                    assertTrue(nativeLayer.hasDisplayList())
                    discardNativeDisplayList(nativeLayer)
                    assertFalse(nativeLayer.hasDisplayList())
                    onHardwareCanvas { drawLayer(layer) }
                    assertTrue(nativeLayer.hasDisplayList())
                }
                drawNormal()
                assertEquals(1, bodyDraws)
                assertEquals(null, drawing.claim(fixture.selection, geometry) { true })
                provider = firstProvider
                recreateNativeCommands()
                assertEquals(2, bodyDraws)
                val restored = checkNotNull(drawing.claim(fixture.selection, geometry) { true })
                assertTrue(restored.valid)
                assertEquals(1, pinned)
                restored.releaseUnadmitted()
                assertEquals(1, released)
                recreateNativeCommands()
                assertEquals(3, bodyDraws)
                // Conflicting resource registration rejects only the cache, never visible content.
                provider = secondProvider
                recreateNativeCommands()
                assertEquals(4, bodyDraws)
                assertEquals(null, drawing.claim(fixture.selection, geometry) { true })
                recreateNativeCommands()
                assertEquals(5, bodyDraws)
                drawNormal()
                assertEquals(6, bodyDraws)
                val frozen = checkNotNull(drawing.claim(fixture.selection, geometry) { true })
                assertTrue(frozen.valid)
                provider = firstProvider
                discardNativeDisplayList(nativeLayer)
                onHardwareCanvas {
                    drawing.draw(this, fixture.selection, geometry, true, 24f) {
                        lost++
                        it.close()
                    }
                }
                assertEquals(6, bodyDraws)
                assertEquals(1, lost)
                assertFalse(frozen.valid)
                assertEquals(2, released)
                drawNormal()
                assertEquals(7, bodyDraws)
                rootVisible = false
                recreateNativeCommands()
                assertEquals(7, bodyDraws)
                rootVisible = true
                drawNormal()
                assertEquals(8, bodyDraws)
                page.close()
                recreateNativeCommands()
                assertEquals(8, bodyDraws)
            } finally { drawing.close(); discardNativeDisplayList(parent); fixture.close() }
        }
    }

    @Test(timeout = 60_000L)
    @Config(sdk = [32], application = MeloXApplication::class)
    fun nativeHeaderSourceRepaintsAfterNativeDiscardAndRejectsHeldHiddenAndRetiredBodies() {
        var ownedLayer: GraphicsLayer? = null
        var ownedGraphics: GraphicsContext? = null
        var ownedScope: CoroutineScope? = null
        compose.runOnUiThread {
            hostActivity.setContent {
                val layer = rememberGraphicsLayer()
                val graphics = LocalGraphicsContext.current
                val scope = rememberCoroutineScope()
                SideEffect { ownedLayer = layer; ownedGraphics = graphics; ownedScope = scope }
                Box(Modifier.fillMaxSize())
            }
        }
        compose.waitForIdle()
        compose.runOnIdle {
            val fixture = ProbePageRuntimeTestFixture()
            val page = fixture.page()
            val original = ProbeEdgeBackScope(page.route, Any(), Any(), Any())
            var actual: ProbeEdgeBackScope? = original
            val drawing = ProbeEdgeBackDrawing(checkNotNull(ownedLayer), { actual })
            val host = WatchHeaderBackdropHost(page, drawing, { actual })
            val app = hostActivity.application as MeloXApplication
            val owner = WatchHeaderBackdrop(host, app.localProviderIo, app.themeBitmaps,
                checkNotNull(ownedGraphics), checkNotNull(ownedScope), Color.Black, 40f, 7f, native = true)
            val parent = RenderNode("header-source-boundary").apply { setPosition(0, 0, 192, 192) }
            var bodyDraws = 0
            fun onHardwareCanvas(action: ContentDrawScope.() -> Unit) {
                val native = parent.beginRecording(192, 192)
                try {
                    assertTrue(native.isHardwareAccelerated)
                    val canvas = CanvasDrawScope()
                    val body = object : ContentDrawScope, DrawScope by canvas {
                        override fun drawContent() { bodyDraws++; drawRect(Color.Red) }
                    }
                    canvas.draw(Density(1f), LayoutDirection.Ltr, Canvas(native), Size(192f, 192f)) {
                        body.action()
                    }
                } finally { parent.endRecording() }
            }
            fun sourceLayer(): GraphicsLayer {
                val frame = WatchHeaderBackdrop::class.java.getDeclaredField("current").apply {
                    isAccessible = true
                }.get(owner)
                return checkNotNull(frame).javaClass.getDeclaredField("source").apply {
                    isAccessible = true
                }.get(frame) as GraphicsLayer
            }
            fun drawNormal() { onHardwareCanvas { owner.drawSource(this) } }
            fun recreateNativeCommands() {
                val layer = sourceLayer()
                val node = nativeRenderNode(layer)
                assertTrue(node.hasDisplayList())
                discardNativeDisplayList(node)
                assertFalse(node.hasDisplayList())
                onHardwareCanvas { drawLayer(layer) }
                assertTrue(node.hasDisplayList())
            }
            try {
                assertTrue(host.bind(owner))
                drawNormal()
                assertEquals(1, bodyDraws)
                recreateNativeCommands()
                assertEquals(2, bodyDraws)
                owner.freezeBlur()
                recreateNativeCommands()
                assertEquals(2, bodyDraws)
                owner.resumeBlur()
                drawNormal()
                assertEquals(3, bodyDraws)
                actual = null
                recreateNativeCommands()
                assertEquals(3, bodyDraws)
                actual = original
                drawNormal()
                assertEquals(4, bodyDraws)
                actual = ProbeEdgeBackScope(original.route, original.activity, Any(), original.window)
                recreateNativeCommands()
                assertEquals(4, bodyDraws)
                actual = original
                drawNormal()
                assertEquals(5, bodyDraws)
                page.close()
                recreateNativeCommands()
                assertEquals(5, bodyDraws)
            } finally { host.close(); drawing.close(); discardNativeDisplayList(parent); fixture.close() }
        }

        var uiFixture: ProbePageRuntimeTestFixture? = null
        var uiPage: ProbePageRuntime.PageBinding? = null
        var uiDrawing: ProbeEdgeBackDrawing? = null
        var firstHost: WatchHeaderBackdropHost? = null
        var replacementHost by mutableStateOf<WatchHeaderBackdropHost?>(null)
        var returnedOwner: WatchHeaderBackdrop? = null
        var firstOwner: WatchHeaderBackdrop? = null
        var sourceScope: ProbeEdgeBackScope? = null
        try {
            compose.runOnUiThread {
                val fixture = ProbePageRuntimeTestFixture()
                val page = fixture.page()
                uiFixture = fixture
                uiPage = page
                sourceScope = ProbeEdgeBackScope(page.route, Any(), Any(), Any())
                hostActivity.setContent {
                    val layer = rememberGraphicsLayer()
                    val drawing = remember(layer) { ProbeEdgeBackDrawing(layer, { sourceScope }) }
                    val originalHost = remember(page, drawing) { WatchHeaderBackdropHost(page, drawing, { sourceScope }) }
                    val host = replacementHost ?: originalHost
                    CompositionLocalProvider(LocalWatchHeaderBackdropHost provides host,
                        LocalWatchAppearance provides AppearanceOptions()) {
                        val owner = rememberWatchHeaderBackdrop(40.dp, Unit, enabled = true)
                        SideEffect { uiDrawing = drawing; firstHost = originalHost; returnedOwner = owner }
                        WatchHeaderBackdropSource(owner) {
                            Box(Modifier.fillMaxSize().testTag("active-header-source")
                                .drawWithContent { drawRect(Color.Red); drawContent() })
                        }
                    }
                }
            }
            compose.waitForIdle()
            compose.runOnIdle {
                firstOwner = checkNotNull(returnedOwner)
                assertTrue(checkNotNull(firstOwner).native)
                checkNotNull(firstHost).close()
                // The page remains admitted; host retirement alone must remove its source modifier.
                assertTrue(checkNotNull(uiPage).visibleNow)
            }
            compose.waitForIdle()
            compose.onNodeWithTag("active-header-source").assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(null, returnedOwner)
                assertTrue(checkNotNull(firstHost).isRetired)
                val view = hostActivity.window.decorView
                val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height,
                    android.graphics.Bitmap.Config.ARGB_8888)
                try {
                    view.draw(android.graphics.Canvas(bitmap))
                    assertEquals(android.graphics.Color.RED, bitmap.getPixel(view.width / 2, view.height / 2))
                } finally { bitmap.recycle() }
                replacementHost = WatchHeaderBackdropHost(checkNotNull(uiPage), checkNotNull(uiDrawing), { sourceScope })
            }
            compose.waitForIdle()
            compose.runOnIdle {
                val next = checkNotNull(returnedOwner)
                assertTrue(next.native)
                assertTrue(next !== firstOwner)
                assertFalse(checkNotNull(replacementHost).isRetired)
            }
        } finally {
            compose.runOnUiThread {
                firstHost?.close(); replacementHost?.close(); uiDrawing?.close(); uiFixture?.close()
            }
        }
    }

    @Test(timeout = 60_000L)
    @Config(sdk = [32])
    fun nativeWakeCoverWaitsForAnAdmittedBodyAndRejectsOldDrawTokensAndDifferentPanes() {
        lateinit var fixture: ProbePageRuntimeTestFixture
        lateinit var viewport: WatchIdleViewport
        var fixtureCreated = false
        var viewportCreated = false
        var externalMotion by mutableStateOf(false)
        var page by mutableStateOf<ProbePageRuntime.PageBinding?>(null)
        var scene by mutableStateOf<Any?>(null)
        var display by mutableStateOf(WatchDisplayState.ACTIVE)
        var color by mutableStateOf(Color.Red)
        var bodyDraws = 0
        var lastAttemptedToken: Any? = null
        var retainedWakeDraw: (() -> Unit)? = null
        var confirmedPage: ProbePageRuntime.PageBinding? = null
        var confirmedToken: Any? = null
        var confirmedAfterDraws = 0
        var firstToken: Any? = null
        var firstFrame: android.graphics.Bitmap? = null
        var secondToken: Any? = null
        var secondFrame: android.graphics.Bitmap? = null
        fun centerPixel(): Int {
            val view = hostActivity.window.decorView
            val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height,
                android.graphics.Bitmap.Config.ARGB_8888)
            try {
                view.draw(android.graphics.Canvas(bitmap))
                return bitmap.getPixel(view.width / 2, view.height / 2)
            } finally { bitmap.recycle() }
        }
        try {
            compose.runOnUiThread {
                fixture = ProbePageRuntimeTestFixture { externalMotion }
                fixtureCreated = true
                page = fixture.page()
                scene = listOf(ProbePageRuntime.SourceStamp.of(fixture.state), "pane-a")
                viewport = WatchIdleViewport(hostActivity.window.decorView)
                viewportCreated = true
                hostActivity.setContent {
                    val drawnScene = scene
                    val token = viewport.pendingWake(drawnScene)
                    val exactPage = page
                    val drawnWindow = exactPage?.windowEpoch
                    val visible = exactPage?.visibleNow == true
                    val complete = {
                        lastAttemptedToken = token
                        if (token != null && exactPage?.visibleNow == true && display == WatchDisplayState.ACTIVE &&
                            fixture.runtime.windowEpoch.value === drawnWindow && scene == drawnScene) {
                            val before = viewport.frame
                            viewport.didDrawBody(token, drawnScene)
                            if (before != null && viewport.frame == null) {
                                confirmedPage = exactPage
                                confirmedToken = token
                                confirmedAfterDraws = bodyDraws
                            }
                        }
                    }
                    SideEffect { if (token != null && visible && retainedWakeDraw == null) retainedWakeDraw = complete }
                    CompositionLocalProvider(LocalWatchBodyDrawn provides complete, LocalReduceMotion provides true) {
                        Box(Modifier.fillMaxSize()) {
                            LazyColumn(Modifier.fillMaxSize().watchIdleBodyDraw(visible)
                                .drawWithContent { drawContent(); bodyDraws++ }) {
                                item { Box(Modifier.fillMaxWidth().height(192.dp)
                                    .background(if (visible) color else Color.Black)) }
                            }
                            WatchIdleSurface(display, true, viewport, drawnScene)
                        }
                    }
                }
            }
            compose.waitForIdle()
            compose.runOnIdle {
                assertEquals(android.graphics.Color.RED, centerPixel())
                viewport.capture(scene)
                firstFrame = checkNotNull(viewport.frame)
                assertEquals(android.graphics.Color.RED, checkNotNull(firstFrame).getPixel(
                    checkNotNull(firstFrame).width / 2, checkNotNull(firstFrame).height / 2))
                externalMotion = true
                fixture.selection.invalidate()
                page = null
                display = WatchDisplayState.DIMMED
            }
            compose.waitForIdle()
            compose.runOnIdle {
                viewport.beginWake(scene)
                firstToken = checkNotNull(viewport.pendingWake(scene))
                display = WatchDisplayState.ACTIVE
            }
            compose.waitForIdle()
            compose.runOnIdle {
                assertEquals(null, fixture.runtime.bindPage(io.github.onlinemo.meloxwatch.ui.ProbePresentedPageKind.LYRICS,
                    fixture.selection))
                assertTrue(viewport.frame === firstFrame)
                assertEquals(android.graphics.Color.RED, centerPixel())
                externalMotion = false
                fixture.selection.refresh()
                page = fixture.page()
                color = Color.Blue
            }
            compose.waitForIdle()
            compose.runOnIdle {
                val firstAdmitted = checkNotNull(page)
                assertTrue(firstAdmitted.visibleNow)
                val beforeFirstLiveDraws = bodyDraws
                val firstLivePixel = centerPixel()
                assertEquals(null, viewport.frame)
                assertTrue(confirmedPage === firstAdmitted)
                assertTrue(confirmedToken === firstToken)
                assertTrue(confirmedAfterDraws > beforeFirstLiveDraws)
                assertEquals(android.graphics.Color.BLUE, firstLivePixel)

                viewport.capture(scene)
                secondFrame = checkNotNull(viewport.frame)
                assertEquals(android.graphics.Color.BLUE, checkNotNull(secondFrame).getPixel(
                    checkNotNull(secondFrame).width / 2, checkNotNull(secondFrame).height / 2))
                viewport.beginWake(scene)
                secondToken = checkNotNull(viewport.pendingWake(scene))
                assertTrue(secondToken !== firstToken)
                val beforeDraws = bodyDraws
                assertEquals(android.graphics.Color.BLUE, centerPixel())
                // Retain the actual first-wake closure, then finish its delayed native body while that Page is still admitted.
                val delayed = RenderNode("wake-body-token").apply { setPosition(0, 0, 192, 192) }
                try {
                    val native = delayed.beginRecording(192, 192)
                    try {
                        assertTrue(native.isHardwareAccelerated)
                        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(native), Size(192f, 192f)) {
                            drawRect(Color.Blue)
                            bodyDraws++
                            checkNotNull(retainedWakeDraw).invoke()
                        }
                    } finally { delayed.endRecording() }
                } finally { discardNativeDisplayList(delayed) }
                assertTrue(bodyDraws > beforeDraws)
                assertTrue(lastAttemptedToken === firstToken)
                assertTrue(viewport.frame === secondFrame)
                assertTrue(viewport.pendingWake(scene) === secondToken)
                externalMotion = true
                fixture.selection.invalidate()
                page = null
                assertFalse(firstAdmitted.visibleNow)
            }
            compose.waitForIdle()
            compose.runOnIdle {
                assertTrue(viewport.frame === secondFrame)
                assertEquals(android.graphics.Color.BLUE, centerPixel())
                externalMotion = false
                fixture.selection.refresh()
                page = fixture.page()
            }
            compose.waitForIdle()
            compose.runOnIdle {
                val secondAdmitted = checkNotNull(page)
                assertTrue(secondAdmitted.visibleNow)
                val beforeSecondLiveDraws = bodyDraws
                val secondLivePixel = centerPixel()
                assertEquals(null, viewport.frame)
                assertTrue(confirmedPage === secondAdmitted)
                assertTrue(confirmedToken === secondToken)
                assertTrue(confirmedAfterDraws > beforeSecondLiveDraws)
                assertEquals(android.graphics.Color.BLUE, secondLivePixel)
                viewport.capture(scene)
                viewport.beginWake(scene)
                scene = listOf(ProbePageRuntime.SourceStamp.of(fixture.state), "pane-b")
                color = Color.Green
                assertEquals(null, viewport.visibleFrame(scene, active = true))
                viewport.sceneChanged(scene)
                assertEquals(null, viewport.frame)
            }
            compose.waitForIdle()
            compose.runOnIdle { assertEquals(android.graphics.Color.GREEN, centerPixel()) }
        } finally {
            compose.runOnUiThread { if (viewportCreated) viewport.close(); if (fixtureCreated) fixture.close() }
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

    /** Access the locked Compose layer's platform commands without replacing its draw callback. */
    private fun nativeRenderNode(layer: GraphicsLayer): RenderNode {
        val implementation = GraphicsLayer::class.java.getDeclaredField("impl").apply {
            isAccessible = true
        }.get(layer)
        return implementation.javaClass.getDeclaredField("renderNode").apply {
            isAccessible = true
        }.get(implementation) as RenderNode
    }

    /** The API 30 shadow's nSetDisplayList is a no-op. Use the same real native discard as
     * its API 31 implementation, without replacing Compose's callback or its validity flag. */
    private fun discardNativeDisplayList(node: RenderNode) {
        val pointer = RenderNode::class.java.getDeclaredField("mNativeRenderNode").apply {
            isAccessible = true
        }.getLong(node)
        check(pointer != 0L)
        RenderNodeNatives.nDiscardDisplayList(pointer)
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

    private fun assertActualPlacement(direction: LayoutDirection, verifyTerminalStates: Boolean = false) {
        val document = runBlocking { LocalLyricsParser().parse("[00:01]$LYRIC\n[00:02]Next".toByteArray()) }
        val identity = LyricsPageIdentity(TrackKey("local", "placement-track"), "queue", "entry", 1L)
        var content by mutableStateOf<LyricsPageContent>(LyricsPageContent.Ready(document))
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
                        WatchLyricsPage(identity, content, 1_000L, 60_000L,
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
        if (verifyTerminalStates) {
            val empty = runBlocking { LocalLyricsParser().parse(ByteArray(0)) }
            val states = listOf(
                LyricsPageContent.Missing to R.string.lyrics_status_local_missing,
                LyricsPageContent.Ready(empty) to R.string.lyrics_empty,
                LyricsPageContent.Failed(LyricsPageFailure.READ_FAILED) to R.string.lyrics_read_failed,
            )
            for ((index, terminal) in states.withIndex()) {
                compose.runOnIdle { content = terminal.first }
                compose.waitForIdle()
                // The inset fallback keeps its header at index zero; compose the status body before finding descendants.
                compose.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
                compose.onNodeWithText(hostActivity.getString(terminal.second)).performScrollTo().assertIsDisplayed()
                val retry = hostActivity.getString(R.string.lyrics_retry)
                compose.onNodeWithText(retry).assertDoesNotExist()
                compose.onNodeWithContentDescription(retry).assertDoesNotExist()
                val action = compose.onNodeWithText(hostActivity.getString(R.string.lyrics_settings))
                    .performScrollTo().assertIsDisplayed()
                assertInside(viewport, bounds(action))
                action.performTouchInput { click() }
                compose.runOnIdle {
                    assertEquals(index + 2, settingsCalls)
                    assertEquals(1, previews.size)
                }
            }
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
