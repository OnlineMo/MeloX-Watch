package io.github.onlinemo.meloxwatch.ui

import androidx.annotation.MainThread
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.wear.compose.foundation.LocalReduceMotion
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.themes.AppearanceOptions
import io.github.onlinemo.meloxwatch.data.themes.BackgroundRoundClip
import io.github.onlinemo.meloxwatch.model.ScreenShape
import io.github.onlinemo.meloxwatch.ui.lyrics.LyricsFonts
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchAppearance
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeFonts
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeIcons
import io.github.onlinemo.meloxwatch.ui.themes.WatchThemeColors
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchBackSceneDrawing
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchHeaderBackdropHost
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchPlaybackDrawing
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchPlaybackVisualMemory
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchPowerSnapshot
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchRowEdgeContext
import io.github.onlinemo.meloxwatch.ui.watch.WatchEdgeBackGeometry
import io.github.onlinemo.meloxwatch.ui.watch.WatchHeaderBackdropFailure
import io.github.onlinemo.meloxwatch.ui.watch.WatchListAnchor
import io.github.onlinemo.meloxwatch.ui.watch.WatchPowerSnapshot
import io.github.onlinemo.meloxwatch.ui.watch.WatchRowEdgeContext
import io.github.onlinemo.meloxwatch.ui.watch.rememberWatchBackSceneListState

/** 静态首片没有状态正文投影；实际父页会显示该正文时，保留原返回路径。 */
internal fun ProbeUiState.hasStaticBackOperationStatus(): Boolean = notice != null || fileIssue != null ||
    (queueIssue ?: sessionQueueIssue) != null || startupRecoveryRequired || listeningIssue != null || isReading

/** Two primitive projections come only from actual live roots; no ancestor pixel or saveable slot is kept. */
@MainThread
internal class ProbeStaticBackAnchors {
    private val entries = HashMap<ProbePage, WatchListAnchor>(2)
    fun note(page: ProbePage, anchor: WatchListAnchor?) {
        if (page !in PARENTS || anchor == null) return
        if (anchor.index < 0 || anchor.viewportWidth <= 0 || anchor.viewportHeight <= 0) return
        entries[page] = anchor
    }
    fun read(page: ProbePage): WatchListAnchor? = entries[page]
    fun forget(page: ProbePage) { entries.remove(page) }
    companion object { private val PARENTS = setOf(ProbePage.SETTINGS, ProbePage.SETTINGS_PLAYER) }
}

/** All display values are captured before the front owner retires. Custom resource targets are excluded by admission. */
internal data class ProbeStaticBackValues(
    val target: ProbePage,
    val anchor: WatchListAnchor,
    val screenShape: ScreenShape,
    val physicalCircle: BackgroundRoundClip?,
    val fullWindowCircle: BackgroundRoundClip?,
    val fonts: LyricsFonts,
    val colors: WatchThemeColors,
    val appearance: AppearanceOptions,
    val power: WatchPowerSnapshot,
)

/** One Visit gets a Preparing/Ready native drawing, with no PageBinding, view model, loader or input owner. */
@MainThread
internal class ProbeStaticBackScene(
    private val scope: ProbeEdgeBackScope,
    private val selection: ProbePageRuntime.SelectionBinding,
    private val geometry: WatchEdgeBackGeometry,
    val values: ProbeStaticBackValues,
    private val graphics: GraphicsContext,
    private var layer: GraphicsLayer?,
    private val readScope: () -> ProbeEdgeBackScope?,
    private val stillTarget: () -> Boolean,
    private val stillContext: () -> Boolean,
    private val bitmap: ImageBitmap? = null,
    private val targetAnchor: WatchListAnchor? = values.anchor,
    private val targetPaneKey: Any? = null,
) : AutoCloseable {
    private var open = true
    private var recordRejected = false
    private var handedOff = false
    private var handoffScope: ProbeEdgeBackScope? = null
    private var liveSelection: ProbePageRuntime.SelectionBinding? = null
    private var liveAnchor: WatchListAnchor? = null
    private var livePane: ProbePaneVisit? = null
    private val returnTransition = scope.route to values.target
    val completedReturn: Pair<ProbePage, ProbePage>? get() =
        if (handedOff) returnTransition else null
    private var recordedDensity: Density? = null
    private var recordedDirection: LayoutDirection? = null
    private var recordedSize: IntSize? = null
    var ready by mutableStateOf(false)
        private set
    val hasBitmap: Boolean get() = bitmap != null
    val isPaneScene: Boolean get() = targetPaneKey != null
    val valid: Boolean get() {
        val actual = readScope() ?: return false
        val sameVisit = if (handedOff) handoffScope?.matches(actual) == true && stillContext()
            else scope.matches(actual) && selection.isCurrent && stillTarget()
        return open && !recordRejected && layer?.isReleased == false && sameVisit
    }

    fun matches(actual: ProbeEdgeBackScope, selected: ProbePageRuntime.SelectionBinding,
        viewport: WatchEdgeBackGeometry?): Boolean = valid && scope.matches(actual) &&
        selection === selected && geometry == viewport

    /** 完成手势之后只接受同一资源与窗口中的真实父页；失败仍由原 Visit 清理。 */
    fun beginHandoff(actual: ProbeEdgeBackScope): Boolean {
        if (!open || !ready || recordRejected || layer?.isReleased != false || handedOff ||
            actual.route != values.target || targetPaneKey != null && actual.pane?.key != targetPaneKey || scope.activity !== actual.activity ||
            scope.window !== actual.window || !stillContext()) return false
        // route 本身会更换 SourceStamp；只在原 dispatcher 交回真实父页时记录新代次，随后继续严格失效。
        handoffScope = actual
        handedOff = true
        return true
    }

    fun noteLiveTarget(page: ProbePage, selected: ProbePageRuntime.SelectionBinding?, anchor: WatchListAnchor?,
        pane: ProbePaneVisit? = null) {
        if (!handedOff || page != values.target || selected?.selectedNow(page) != true || !valid) return
        if (targetPaneKey != null && pane != handoffScope?.pane) return
        liveSelection = selected
        liveAnchor = anchor
        livePane = pane
    }

    /** 真实父列表已经测量并绘制到保存位置，才能移除上层静态图；选择参数来自实际 route 容器。 */
    fun targetWasDrawn(page: ProbePage, selected: ProbePageRuntime.SelectionBinding?, pane: ProbePaneVisit? = null): Boolean =
        handedOff && valid && page == values.target && selected != null && selected === liveSelection &&
            selected.selectedNow(page) && (targetAnchor == null || liveAnchor == targetAnchor) &&
            (targetPaneKey == null || pane == handoffScope?.pane && livePane == pane)

    /** Recording and an actual native draw must both succeed before the front can expose any pixels. */
    fun draw(draw: ContentDrawScope, targetLaidOut: () -> Boolean, onLost: (ProbeStaticBackScene) -> Unit) =
        draw(draw, targetLaidOut, 0f, onLost)

    fun draw(draw: ContentDrawScope, targetLaidOut: () -> Boolean, progress: Float,
        onLost: (ProbeStaticBackScene) -> Unit) {
        val actualLayer = layer
        if (!valid || actualLayer == null || !draw.drawContext.canvas.nativeCanvas.isHardwareAccelerated ||
            draw.size.width.toDouble() != geometry.widthPx || draw.size.height.toDouble() != geometry.heightPx) {
            onLost(this)
            return
        }
        if (!ready && bitmap == null && !targetLaidOut()) return
        try {
            if (!ready) {
                recordedDensity = Density(draw.density, draw.fontScale)
                recordedDirection = draw.layoutDirection
                recordedSize = IntSize(draw.size.width.toInt(), draw.size.height.toInt())
                with(draw) {
                    actualLayer.record(size = requireNotNull(recordedSize)) {
                        // A native re-record traverses this immutable target tree, never a replacement live page.
                        if (valid && bitmap != null) drawImage(bitmap, dstSize = requireNotNull(recordedSize))
                        else if (valid && targetLaidOut()) draw.drawContent() else recordRejected = true
                    }
                }
            }
            if (!valid || recordRejected) { onLost(this); return }
            val fraction = if (handedOff) 1f else progress.coerceIn(0f, 1f)
            actualLayer.translationX = -geometry.widthPx.toFloat() * 0.26f * (1f - fraction)
            actualLayer.scaleX = 0.94f + 0.06f * fraction
            actualLayer.scaleY = actualLayer.scaleX
            actualLayer.alpha = 0.35f + 0.65f * fraction
            with(draw) { drawLayer(actualLayer) }
            if (!valid || recordRejected) onLost(this) else ready = true
        } catch (_: RuntimeException) {
            recordRejected = true
            onLost(this)
        }
    }

    override fun close() {
        if (!open) return
        open = false
        ready = false
        val actualLayer = layer
        layer = null
        val density = recordedDensity
        val direction = recordedDirection
        val size = recordedSize
        if (actualLayer == null || actualLayer.isReleased) return
        try {
            if (density != null && direction != null && size != null) actualLayer.record(density, direction, size) { }
            graphics.releaseGraphicsLayer(actualLayer)
        } catch (_: RuntimeException) {
            // The front's existing failure pin must remain untouched; quarantine this one native sibling separately.
            layer = actualLayer
            quarantine(this)
        }
    }

    companion object {
        private var failedGraph: ProbeStaticBackScene? = null
        private var failed by mutableStateOf(false)
        val canPrepare: Boolean get() = !failed
        private fun quarantine(scene: ProbeStaticBackScene) {
            failed = true
            check(failedGraph == null || failedGraph === scene)
            failedGraph = scene
            // Static fallback is shared, but the existing sole front/provider pin is never replaced.
            WatchHeaderBackdropFailure.retain(null)
        }
    }
}

/** This sibling draws before the translated front. It never enters a live/exit SaveableStateProvider key. */
@Composable
internal fun ProbeStaticBackSceneSurface(scene: ProbeStaticBackScene, onLost: (ProbeStaticBackScene) -> Unit) =
    ProbeStaticBackSceneSurface(scene, 0f, onLost)

@Composable
internal fun ProbeStaticBackSceneSurface(scene: ProbeStaticBackScene,
    progress: Float,
    onLost: (ProbeStaticBackScene) -> Unit) {
    val values = scene.values
    if (scene.hasBitmap) {
        Box(Modifier.fillMaxSize().clearAndSetSemantics { }.focusProperties { canFocus = false }
            .onPreviewKeyEvent { true }.pointerInput(scene) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }.drawWithContent { scene.draw(this, { true }, progress, onLost) })
        return
    }
    val listState = rememberWatchBackSceneListState(values.anchor)
    val protectsRoundRows = values.screenShape == ScreenShape.ROUND ||
        androidx.compose.ui.platform.LocalConfiguration.current.isScreenRound
    val rows = values.fullWindowCircle?.takeIf { protectsRoundRows }?.let { WatchRowEdgeContext(it) { false } }
    CompositionLocalProvider(LocalProbePageDrawing provides true, LocalWatchPlaybackDrawing provides true,
        LocalWatchBackSceneDrawing provides true, LocalWatchPlaybackVisualMemory provides null,
        LocalWatchHeaderBackdropHost provides null, LocalWatchThemeIcons provides null,
        LocalWatchThemeFonts provides values.fonts, LocalWatchThemeColors provides values.colors,
        LocalWatchAppearance provides values.appearance, LocalWatchPowerSnapshot provides values.power,
        LocalWatchRowEdgeContext provides rows, LocalReduceMotion provides true) {
        Box(Modifier.fillMaxSize().clearAndSetSemantics { }.focusProperties { canFocus = false }
            .onPreviewKeyEvent { true }.pointerInput(scene) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }.drawWithContent {
                scene.draw(this, { listState.matchesDrawingAnchor(values.anchor) }, progress, onLost)
            }) {
            ProbePageContent(values.screenShape, resetScroll = null, visible = false, ownerKey = scene,
                physicalCircle = values.physicalCircle, watchListState = listState, compactRows = true,
                headerTitle = stringResource(if (values.target == ProbePage.SETTINGS)
                    R.string.playback_settings else R.string.watch_settings_player),
                headerLeftLabel = stringResource(R.string.probe_back), onHeaderLeft = {},
                headerMayUse = { false }) {
                probeStaticSettingsRows(values.target, enabled = true, onNavigate = {}, onAppearance = {})
            }
        }
    }
}
