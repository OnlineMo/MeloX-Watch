package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScrollProgress
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnState
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import io.github.onlinemo.meloxwatch.data.themes.BackgroundRoundClip
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchAppearance
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** Input belongs to a current visible control with a usable touch area. */
internal class WatchItemInteraction(val enabled: Boolean, private val readCurrent: () -> Boolean) {
    fun allowsInput(): Boolean = enabled && readCurrent()
}

internal val LocalWatchItemInteraction = staticCompositionLocalOf<WatchItemInteraction?> { null }

internal val LocalWatchListItemVisible = staticCompositionLocalOf<((Any, Rect?) -> Boolean)?> { null }

/** Both saved states belong to the same page; changing layout does not create a navigation owner. */
internal class WatchListState(
    internal val plain: LazyListState,
    internal val transformed: TransformingLazyColumnState,
    private val lastActualMode: MutableState<Boolean?>,
    private val scope: CoroutineScope,
) {
    private class LayoutBinding(val owner: Any, val transforms: Boolean, val geometry: Any?,
        val viewport: Any, val isPresentedNow: () -> Boolean, val precedingLayoutInfo: Any)
    private class AnchorMeasurement(val binding: LayoutBinding, val generation: Any,
        val layoutInfo: Any, val width: Int, val height: Int)
    private var anchorGeneration by mutableStateOf<Any>(Any())
    private var anchorMeasurement by mutableStateOf<AnchorMeasurement?>(null)
    internal val anchorPlacementEpoch: Any get() = anchorGeneration
    internal var transforms by mutableStateOf(false)
        private set
    internal var layoutBindingEpoch by mutableStateOf<Any>(Any())
        private set
    private var geometryKey by mutableStateOf<Any?>(null)
    private var viewportKey: Any? = null
    private var viewportHeight = 1
    private var owner: Any? = null
    private var isPresentedNow: () -> Boolean = { false }
    private var layoutBinding: LayoutBinding? = null
    // Configuration readiness selects the engine; its public scroll waits for actual first layout.
    private var readyLayout = CompletableDeferred<LayoutBinding>()
    private var requestJob: Job? = null
    val scrollable: ScrollableState get() = if (transforms) transformed else plain
    val visibleKeys: List<Any> get() = if (transforms) transformed.layoutInfo.visibleItems.map { it.key }
        else plain.layoutInfo.visibleItemsInfo.map { it.key }

    private fun anchorLayoutInfo(transform: Boolean): Any =
        if (transform) transformed.layoutInfo else plain.layoutInfo

    /** Snapshot reads precede every early return, including the first unbound composition. */
    internal fun visibleAnchor(): WatchListAnchor? {
        val generation = anchorGeneration
        val measured = anchorMeasurement
        val binding = layoutBinding ?: return null
        if (measured == null || measured.binding !== binding || measured.generation !== generation ||
            binding.owner !== owner || binding.transforms != transforms || binding.viewport !== viewportKey ||
            binding.geometry !== geometryKey || !binding.isPresentedNow() ||
            anchorLayoutInfo(transforms) === binding.precedingLayoutInfo) return null
        return if (transforms) {
            if (transformed.layoutInfo.visibleItems.none { it.measuredHeight > 0 && it.transformedHeight > 0 }) null
            else WatchListAnchor(true, transformed.anchorItemIndex, transformed.anchorItemScrollOffset,
                measured.width, measured.height)
        } else {
            if (plain.layoutInfo.visibleItemsInfo.none { it.size > 0 }) null
            else WatchListAnchor(false, plain.firstVisibleItemIndex, plain.firstVisibleItemScrollOffset,
                measured.width, measured.height)
        }
    }

    /** A configured binding is not measurement proof; only its matching measure and placement can publish. */
    internal fun noteAnchorPlacement(capturedGeneration: Any?, owner: Any, viewport: Any,
        transform: Boolean, geometry: Any?, layoutInfo: Any?, width: Int, height: Int) {
        val binding = layoutBinding ?: return
        if (capturedGeneration !== anchorGeneration || binding.owner !== owner || this.owner !== owner ||
            binding.viewport !== viewport || viewportKey !== viewport || binding.transforms != transform ||
            transforms != transform || binding.geometry !== geometry || geometryKey !== geometry ||
            !binding.isPresentedNow() || width <= 0 || height <= 0 || layoutInfo == null ||
            layoutInfo !== anchorLayoutInfo(transform) || layoutInfo === binding.precedingLayoutInfo) return
        val measured = if (transform) transformed.layoutInfo.visibleItems.any {
            it.measuredHeight > 0 && it.transformedHeight > 0
        } else plain.layoutInfo.visibleItemsInfo.any { it.size > 0 }
        if (!measured) return
        val current = anchorMeasurement
        if (current != null && current.binding === binding && current.generation === capturedGeneration &&
            current.layoutInfo === layoutInfo && current.width == width && current.height == height) return
        anchorMeasurement = AnchorMeasurement(binding, anchorGeneration, layoutInfo, width, height)
    }

    internal fun measuredAnchorLayoutInfo(transform: Boolean): Any = anchorLayoutInfo(transform)

    /** Hidden target drawing checks the real engine's restored coordinate, without granting a live binding. */
    internal fun matchesDrawingAnchor(anchor: WatchListAnchor): Boolean {
        if (transforms != anchor.transformed || viewportHeight != anchor.viewportHeight) return false
        return if (transforms) transformed.layoutInfo.visibleItems.any {
            it.measuredHeight > 0 && it.transformedHeight > 0
        } && transformed.anchorItemIndex == anchor.index && transformed.anchorItemScrollOffset == anchor.scrollOffset
        else plain.layoutInfo.visibleItemsInfo.any { it.size > 0 } &&
            plain.firstVisibleItemIndex == anchor.index && plain.firstVisibleItemScrollOffset == anchor.scrollOffset
    }

    internal fun itemVisible(key: Any, drawBounds: Rect?): Boolean {
        if (!isPresentedNow() || drawBounds == null || drawBounds.isEmpty) return false
        val geometry = geometryKey as? WatchListGeometry
        geometry?.circle?.let { circle ->
            val dx = circle.centerX - circle.centerX.coerceIn(drawBounds.left, drawBounds.right)
            val dy = circle.centerY - circle.centerY.coerceIn(drawBounds.top, drawBounds.bottom)
            if (dx * dx + dy * dy >= circle.radius * circle.radius) return false
        }
        return if (transforms) {
            if (geometry == null) return false
            transformed.layoutInfo.visibleItems.any {
                it.key == key && it.transformedHeight > 0 && it.offset < viewportHeight && it.offset + it.transformedHeight > 0 &&
                    geometry.alpha(it.measuredHeight, it.offset, it.transformedHeight, it.contentType !== WatchStaticListItem) > 0f
            }
        } else plain.layoutInfo.visibleItemsInfo.any {
            it.key == key && it.size > 0 && it.offset < viewportHeight && it.offset + it.size > 0
        }
    }

    internal fun configure(transform: Boolean, height: Int, geometry: Any?, viewport: Any, commitMode: Boolean,
        owner: Any, isPresentedNow: () -> Boolean) {
        viewportHeight = height.coerceAtLeast(1)
        val previous = lastActualMode.value
        var handoffIndex: Int? = null
        if (commitMode && previous != null && previous != transform) {
            // Only the live bounded window is inspected; geometry changes may adjust pixel offsets.
            if (transform) {
                val anchor = plain.layoutInfo.visibleItemsInfo.firstOrNull()
                val index = anchor?.let { item ->
                    transformed.layoutInfo.visibleItems.firstOrNull { it.key == item.key }?.index ?: item.index
                } ?: plain.firstVisibleItemIndex
                handoffIndex = index
            } else {
                val anchor = transformed.layoutInfo.visibleItems.firstOrNull { it.offset >= 0 }
                    ?: transformed.layoutInfo.visibleItems.firstOrNull()
                val index = anchor?.let { item ->
                    plain.layoutInfo.visibleItemsInfo.firstOrNull { it.key == item.key }?.index ?: item.index
                } ?: transformed.anchorItemIndex
                handoffIndex = index
            }
        }
        val current = layoutBinding
        if (this.owner != null && this.owner !== owner || current != null && (!commitMode ||
            current.transforms != transform || current.geometry !== geometry || current.viewport !== viewport)) retire()
        // An explicit reset awaiting this first binding wins over restoring an older engine anchor.
        val retainExplicitRequest = layoutBinding == null && requestJob?.isActive == true
        this.owner = owner
        this.isPresentedNow = isPresentedNow
        if (commitMode) lastActualMode.value = transform
        transforms = transform
        geometryKey = geometry
        viewportKey = viewport
        if (commitMode) {
            val binding = layoutBinding ?: LayoutBinding(owner, transform, geometry, viewport,
                isPresentedNow, anchorLayoutInfo(transform)).also {
                    layoutBinding = it
                    anchorMeasurement = null
                    anchorGeneration = Any()
                }
            readyLayout.complete(binding)
        }
        if (!retainExplicitRequest) handoffIndex?.let(::requestScrollToItem)
    }
    internal fun matchesGeometry(geometry: Any): Boolean = geometryKey === geometry

    internal fun detach(owner: Any) {
        if (this.owner === owner || this.owner == null) {
            retire()
            transforms = false
            geometryKey = null
        }
    }

    private fun retire() {
        val hadBinding = owner != null || layoutBinding != null
        requestJob?.cancel()
        requestJob = null
        readyLayout.cancel()
        readyLayout = CompletableDeferred()
        layoutBinding = null
        anchorMeasurement = null
        anchorGeneration = Any()
        viewportKey = null
        owner = null
        isPresentedNow = { false }
        if (hadBinding) layoutBindingEpoch = Any()
    }

    suspend fun scrollToItem(index: Int) {
        currentCoroutineContext().ensureActive()
        val job = enqueueScroll(index, awaitInitialBinding = true)
            ?: throw CancellationException("Watch page is not presented")
        try {
            job.join()
            if (job.isCancelled) throw CancellationException("Watch scroll request retired")
        } catch (cancelled: CancellationException) {
            // Retire this caller's request without canceling a later replacement in the shared slot.
            job.cancel()
            throw cancelled
        }
    }

    fun requestScrollToItem(index: Int) {
        enqueueScroll(index)
    }

    private fun enqueueScroll(index: Int, awaitInitialBinding: Boolean = false): Job? {
        require(index >= 0)
        val requestOwner = owner
        if (requestOwner == null && !awaitInitialBinding) return null
        val presented = if (requestOwner != null) isPresentedNow else null
        if (presented != null && !presented()) return null
        val ready = readyLayout
        requestJob?.cancel()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            withTimeout(1_000L) {
                // Await one configuration binding without a frame poll or hidden observer.
                val binding = ready.await()
                val boundOwner = requestOwner ?: binding.owner
                val boundPresentation = presented ?: binding.isPresentedNow
                fun fresh(): Boolean = owner === boundOwner && readyLayout === ready && layoutBinding === binding &&
                    binding.owner === boundOwner && transforms == binding.transforms && geometryKey === binding.geometry &&
                    viewportKey === binding.viewport && boundPresentation() && isPresentedNow()
                if (!fresh()) throw CancellationException("Watch scroll binding retired")
                // Wear 1.5's non-suspending request does not invalidate this same-range measurement.
                if (binding.transforms) transformed.scrollToItem(index, if (index == 0) viewportHeight else 0)
                else plain.scrollToItem(index)
                if (!fresh()) throw CancellationException("Watch scroll binding retired")
            }
        }
        requestJob = job
        job.invokeOnCompletion { if (requestJob === job) requestJob = null }
        job.start()
        return job
    }
}

@Composable
internal fun rememberWatchListState(scrollScope: CoroutineScope? = null): WatchListState {
    val plain = rememberLazyListState()
    val transformed = rememberTransformingLazyColumnState(
        initialAnchorItemScrollOffset = LocalWindowInfo.current.containerSize.height.coerceAtLeast(1))
    val lastActualMode = rememberSaveable { mutableStateOf<Boolean?>(null) }
    val scope = scrollScope ?: rememberCoroutineScope()
    return remember(plain, transformed, lastActualMode, scope) { WatchListState(plain, transformed, lastActualMode, scope) }
}

/** This separate UI state initializes from one verified primitive; no live saveable key is entered or changed. */
@Composable
internal fun rememberWatchBackSceneListState(anchor: WatchListAnchor): WatchListState {
    val plain = rememberLazyListState(initialFirstVisibleItemIndex = if (anchor.transformed) 0 else anchor.index,
        initialFirstVisibleItemScrollOffset = if (anchor.transformed) 0 else anchor.scrollOffset)
    val transformed = rememberTransformingLazyColumnState(initialAnchorItemIndex = if (anchor.transformed) anchor.index else 0,
        initialAnchorItemScrollOffset = if (anchor.transformed) anchor.scrollOffset else
            LocalWindowInfo.current.containerSize.height.coerceAtLeast(1))
    val mode = remember { mutableStateOf<Boolean?>(anchor.transformed) }
    val scope = rememberCoroutineScope()
    return remember(plain, transformed, mode, scope) { WatchListState(plain, transformed, mode, scope) }
}

internal data class WatchListGeometry(
    val circle: BackgroundRoundClip,
    val origin: Offset,
    val width: Float,
    val height: Float,
    val sample: Float,
    val inset: Float,
    val touchGap: Float,
) {
    private fun rawAt(center: Double, measuredHeight: Int): Double =
        watchReferenceRowRawScale(circle, center, measuredHeight, width, sample, inset)

    // Oversized content stays readable; ordinary multiline rows keep the same reference curve.
    fun scales(measuredHeight: Int): Boolean = measuredHeight > 0 && measuredHeight <= height && width > 0f

    fun height(measuredHeight: Int, progress: TransformingLazyColumnItemScrollProgress, rowScales: Boolean): Int {
        if (!rowScales || !scales(measuredHeight) || progress.isUnspecified) return measuredHeight.coerceAtLeast(1)
        val top = progress.topOffsetFraction.toDouble() * height
        val bottom = progress.bottomOffsetFraction.toDouble() * height
        if (!top.isFinite() || !bottom.isFinite()) return measuredHeight
        // Measure progress comes from integer offsets; undo the fraction conversion before solving either edge.
        val topPixel = top.roundToInt().toDouble()
        val bottomPixel = bottom.roundToInt().toDouble()
        val originalCenter = origin.y + (topPixel + bottomPixel) / 2.0
        if (rawAt(originalCenter, measuredHeight) > 0.985) return measuredHeight
        // A full-size center anchor makes the outside top/bottom choice independent of measurement direction.
        val fromBottom = originalCenter < circle.centerY
        val edge = if (fromBottom) bottomPixel else topPixel
        return watchReferenceRowHeight(circle, origin.y + edge, fromBottom,
            measuredHeight, width, sample, inset)
    }

    fun alpha(measuredHeight: Int, offset: Int, presentedHeight: Int, rowScales: Boolean): Float =
        if (!rowScales || !scales(measuredHeight)) 1f
        else watchReferenceRowAlpha(rawAt(origin.y + offset + presentedHeight / 2.0, measuredHeight))

    fun measuredAlpha(measuredHeight: Int, progress: TransformingLazyColumnItemScrollProgress,
        presentedHeight: Int, rowScales: Boolean): Float {
        if (!rowScales || !scales(measuredHeight) || progress.isUnspecified) return 1f
        val top = progress.topOffsetFraction.toDouble() * height
        val bottom = progress.bottomOffsetFraction.toDouble() * height
        if (!top.isFinite() || !bottom.isFinite()) return 1f
        val topPixel = top.roundToInt().toDouble()
        val bottomPixel = bottom.roundToInt().toDouble()
        val originalCenter = origin.y + (topPixel + bottomPixel) / 2.0
        val center = if (originalCenter < circle.centerY) bottomPixel - presentedHeight / 2.0
            else topPixel + presentedHeight / 2.0
        return watchReferenceRowAlpha(rawAt(origin.y + center, measuredHeight))
    }

    fun hasTouchArea(bounds: Rect, minimum: Float): Boolean {
        // Near-full rows may use their half of the fixed gap; adjacent targets never overlap.
        val extra = ((minimum - bounds.height) / 2f).coerceAtLeast(0f)
        if (extra * 2f > touchGap) return false
        val left = maxOf(bounds.left, origin.x)
        val right = minOf(bounds.right, origin.x + width)
        val top = maxOf(bounds.top - extra, origin.y)
        val bottom = minOf(bounds.bottom + extra, origin.y + height)
        if (right - left < minimum || bottom - top < minimum) return false
        // A square nearest the physical circle center gives the widest usable clipped area.
        // The height check can round up while subtracting minimum rounds down by one ULP.
        // Preserve the accepted zero-width interval instead of throwing during a draw.
        val lastTouchTop = maxOf(top, bottom - minimum)
        val touchTop = (circle.centerY - minimum / 2f).coerceIn(top, lastTouchTop)
        val distance = maxOf(kotlin.math.abs(touchTop - circle.centerY),
            kotlin.math.abs(touchTop + minimum - circle.centerY))
        if (distance >= circle.radius) return false
        val halfChord = sqrt(circle.radius * circle.radius - distance * distance)
        return minOf(right, circle.centerX + halfChord) - maxOf(left, circle.centerX - halfChord) >= minimum
    }
}

/** Actual engine coordinates only; unknown bindings never manufacture an index or offset. */
internal data class WatchListAnchor(val transformed: Boolean, val index: Int, val scrollOffset: Int,
    val viewportWidth: Int, val viewportHeight: Int)

private class WatchAnchorPlacement {
    var generation: Any? = null
    var layoutInfo: Any? = null
    var width = 0
    var height = 0
}

/** Measurement captures its generation before placement; an old node cannot stamp a replacement binding. */
@Composable
private fun Modifier.watchAnchorPlacement(state: WatchListState, owner: Any, viewport: Any,
    transform: Boolean, geometry: Any?): Modifier {
    val frame = remember(state, owner, viewport, transform, geometry) { WatchAnchorPlacement() }
    return layout { measurable, constraints ->
        val generation = state.anchorPlacementEpoch
        val placeable = measurable.measure(constraints)
        frame.generation = generation
        // The projection flow observes scroll changes; this outer measurement does not.
        frame.layoutInfo = Snapshot.withoutReadObservation { state.measuredAnchorLayoutInfo(transform) }
        frame.width = placeable.width
        frame.height = placeable.height
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }.onGloballyPositioned { coordinates ->
        if (coordinates.isAttached && coordinates.size.width == frame.width && coordinates.size.height == frame.height) {
            state.noteAnchorPlacement(frame.generation, owner, viewport, transform, geometry,
                frame.layoutInfo, frame.width, frame.height)
        }
    }
}

private data class WatchRowMeasurement(val original: Int, val height: Int, val alpha: Float)

private class WatchRowDrawFrame(previous: WatchRowDrawFrame?) {
    // A geometry handoff copies the last drawn values; a retired native frame keeps its own object.
    var original: Int = previous?.original ?: 0
    var height: Int = previous?.height ?: 0
    var alpha: Float = previous?.alpha ?: 1f
    var scale: Float = previous?.scale ?: 1f
    var measurement by mutableStateOf<WatchRowMeasurement?>(null)
}

private class WatchRowDrawMemory {
    var latest: WatchRowDrawFrame? = null
}

/** The standard library owns visible-item measurement, fixed gaps and the center anchor. */
@Composable
internal fun WatchTransformingList(
    state: WatchListState,
    modifier: Modifier = Modifier,
    allowTransform: Boolean,
    visible: Boolean,
    ownerKey: Any?,
    onInputFocus: (Boolean, Boolean) -> Unit = { _, _ -> },
    isPresentedNow: () -> Boolean = { visible },
    contentPadding: PaddingValues,
    verticalArrangement: Arrangement.Vertical,
    horizontalAlignment: Alignment.Horizontal = Alignment.CenterHorizontally,
    captureAnchor: Boolean = false,
    content: LazyListScope.() -> Unit,
) {
    val circle = LocalWatchRowEdgeContext.current?.circleInWindow
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val edgeScalingEnabled = LocalWatchAppearance.current.edgeScalingEnabled
    val staticDrawing by rememberUpdatedState(LocalWatchPlaybackDrawing.current)
    val sample = with(density) { watchSpacing(15.dp).toPx() }
    val inset = with(density) { watchSpacing(8.dp).toPx() }
    val touchGap = with(density) { verticalArrangement.spacing.toPx() }.coerceAtLeast(0f)
    var origin by remember { mutableStateOf<Offset?>(null) }
    val window = LocalWindowInfo.current.containerSize
    var savedOrigin by rememberSaveable { mutableStateOf<FloatArray?>(null) }
    val owner = remember(state, ownerKey) { Any() }
    DisposableEffect(state, owner, visible) {
        onDispose { state.detach(owner) }
    }
    BoxWithConstraints(modifier.onGloballyPositioned { coordinates ->
        val next = coordinates.positionInWindow()
        if (coordinates.isAttached && next.x.isFinite() && next.y.isFinite()) {
            if ((visible || staticDrawing || origin == null) && origin != next) origin = next
            if (visible && isPresentedNow() && next.x >= 0f && next.y >= 0f &&
                next.x + coordinates.size.width <= window.width + 1f &&
                next.y + coordinates.size.height <= window.height + 1f) {
                val recorded = floatArrayOf(next.x, next.y, coordinates.size.width.toFloat(), coordinates.size.height.toFloat(),
                    window.width.toFloat(), window.height.toFloat(), density.density, density.fontScale, direction.ordinal.toFloat())
                if (savedOrigin?.contentEquals(recorded) != true) savedOrigin = recorded
            }
        }
    }) {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        // A returning page uses its measured geometry immediately, with the same saved list anchor.
        val restoredOrigin = savedOrigin?.takeIf { record -> record.size == 9 && record.all { it.isFinite() } &&
            record[2] == width && record[3] == height && record[4] == window.width.toFloat() && record[5] == window.height.toFloat() &&
            record[6] == density.density && record[7] == density.fontScale && record[8] == direction.ordinal.toFloat()
        }?.let { Offset(it[0], it[1]) }
        val actualOrigin = origin ?: restoredOrigin
        val leftPadding = with(density) { contentPadding.calculateLeftPadding(direction).roundToPx().toFloat() }
        val rightPadding = with(density) { contentPadding.calculateRightPadding(direction).roundToPx().toFloat() }
        val itemWidth = (width - leftPadding - rightPadding).coerceAtLeast(0f)
        val needsGeometry = allowTransform && edgeScalingEnabled && density.fontScale <= 1f
        val geometry = remember(needsGeometry, circle, actualOrigin, itemWidth, height, sample, inset, leftPadding, touchGap) {
            if (needsGeometry && circle != null && actualOrigin != null && itemWidth > 0f && height > 0f)
                WatchListGeometry(circle, actualOrigin + Offset(leftPadding, 0f), itemWidth, height, sample, inset, touchGap) else null
        }
        val viewport = remember(actualOrigin, constraints, contentPadding, density, direction) { Any() }
        val transform = needsGeometry && geometry != null
        val sourceContent = watchHeaderBackdropListContent(state, visible,
            if (transform) Alignment.Start else horizontalAlignment,
            watchToastBackdropListContent(state, visible, content))
        // A first-frame fallback cannot replace the saved engine before its origin is available.
        val commitMode = visible && actualOrigin != null && (!needsGeometry || geometry != null)
        SideEffect { state.configure(transform, constraints.maxHeight, geometry, viewport, commitMode, owner, isPresentedNow) }
        val rotaryInput = if (LocalWatchBackSceneDrawing.current) Modifier else {
            val rotary = rememberWatchRotaryScroll(if (transform) state.transformed else state.plain, visible)
            Modifier.watchRotaryInput(visible, ownerKey to transform, onInputFocus, onScroll = rotary)
        }
        val input = if (captureAnchor && visible) rotaryInput.watchAnchorPlacement(state, owner, viewport, transform, geometry)
            else rotaryInput
        // The item root is the sole transform. Descendant surfaces never clear or scale the parent.
        CompositionLocalProvider(LocalWatchRowEdgeContext provides null,
            LocalWatchListItemVisible provides state::itemVisible) {
            if (transform) {
                val parentHeight = (height - with(density) {
                    contentPadding.calculateTopPadding().toPx() + contentPadding.calculateBottomPadding().toPx()
                }).roundToInt().coerceAtLeast(0)
                TransformingLazyColumn(modifier = input, state = state.transformed,
                    contentPadding = contentPadding, verticalArrangement = verticalArrangement,
                    horizontalAlignment = horizontalAlignment, rotaryScrollableBehavior = null) {
                    WatchTransformingScope(this, state, requireNotNull(geometry), itemWidth.roundToInt(),
                        parentHeight, isPresentedNow, { isPresentedNow() || staticDrawing }).apply(sourceContent)
                }
            } else LazyColumn(modifier = input, state = state.plain, contentPadding = contentPadding,
                verticalArrangement = verticalArrangement, horizontalAlignment = horizontalAlignment, content = sourceContent)
        }
    }
}

/** Only delegates the existing item intervals; no full list or extra provider work is materialized. */
private class WatchTransformingScope(
    private val target: TransformingLazyColumnScope,
    private val state: WatchListState,
    private val geometry: WatchListGeometry,
    private val parentWidth: Int,
    private val parentHeight: Int,
    private val isPresentedNow: () -> Boolean,
    private val isDrawingNow: () -> Boolean,
) : LazyListScope {
    private var nextIndex = 0

    override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
        val index = nextIndex
        nextIndex = Math.addExact(nextIndex, 1)
        target.item(key, contentType) {
            val scope = this
            WatchTransformingItem(scope, state, index, key, geometry, isPresentedNow, isDrawingNow,
                rowScales = contentType !== WatchStaticListItem, interactive = contentType !== WatchTextListItem) {
                content(WatchViewportItemScope(scope, parentWidth, parentHeight))
            }
        }
    }

    override fun items(count: Int, key: ((Int) -> Any)?, contentType: (Int) -> Any?, itemContent: @Composable LazyItemScope.(Int) -> Unit) {
        require(count >= 0)
        val first = nextIndex
        nextIndex = Math.addExact(nextIndex, count)
        target.items(count, key, contentType) { index ->
            val scope = this
            val rowType = contentType?.invoke(index)
            WatchTransformingItem(scope, state, first + index, key?.invoke(index), geometry, isPresentedNow, isDrawingNow,
                rowScales = rowType !== WatchStaticListItem, interactive = rowType !== WatchTextListItem) {
                itemContent(WatchViewportItemScope(scope, parentWidth, parentHeight), index)
            }
        }
    }
}

@Composable
private fun WatchTransformingItem(
    itemScope: TransformingLazyColumnItemScope,
    state: WatchListState,
    index: Int,
    key: Any?,
    geometry: WatchListGeometry,
    isPresentedNow: () -> Boolean,
    isDrawingNow: () -> Boolean,
    rowScales: Boolean,
    interactive: Boolean,
    content: @Composable () -> Unit,
) {
    val memory = remember(state, index, key, rowScales, interactive) { WatchRowDrawMemory() }
    val frame = remember(state, index, key, geometry, rowScales, interactive) { WatchRowDrawFrame(memory.latest) }
    SideEffect { memory.latest = frame }
    var coordinates by remember(state, index, key, geometry, rowScales, interactive) { mutableStateOf<LayoutCoordinates?>(null) }
    var placedBounds by remember(state, index, key, geometry, rowScales, interactive) { mutableStateOf<Rect?>(null) }
    val parentViewConfiguration = LocalViewConfiguration.current
    val minimumTouchSize = DpSize(maxOf(48.dp, parentViewConfiguration.minimumTouchTargetSize.width),
        maxOf(48.dp, parentViewConfiguration.minimumTouchTargetSize.height))
    val minimumTouchTarget = with(LocalDensity.current) { maxOf(minimumTouchSize.width, minimumTouchSize.height).toPx() }
    val viewConfiguration = remember(parentViewConfiguration, frame, minimumTouchSize) {
        object : ViewConfiguration by parentViewConfiguration {
            // Hit testing runs in the unscaled item; compensate with the actual committed draw scale.
            override val minimumTouchTargetSize: DpSize
                get() {
                    val scale = frame.scale.takeIf { it.isFinite() && it > 0f } ?: 1f
                    return DpSize(minimumTouchSize.width / scale, minimumTouchSize.height / scale)
                }
        }
    }
    fun liveBounds(): Rect? {
        val placed = coordinates?.takeIf { it.isAttached } ?: return null
        return try { placed.boundsInWindow() } catch (_: IllegalStateException) { null }
    }
    fun currentVisibleContent(bounds: Rect?): Boolean {
        if (!state.transforms || !state.matchesGeometry(geometry) || !isPresentedNow()) return false
        val current = state.transformed.layoutInfo.visibleItems.firstOrNull { it.index == index } ?: return false
        if ((key != null && key != current.key) || current.measuredHeight <= 0 ||
            (current.contentType !== WatchStaticListItem) != rowScales ||
            (current.contentType !== WatchTextListItem) != interactive) return false
        if (coordinates?.isAttached != true || bounds == null || !state.itemVisible(current.key, bounds)) return false
        return !rowScales || !interactive ||
            geometry.hasTouchArea(bounds, minimumTouchTarget)
    }
    val enabled by remember(state, index, key, geometry, isPresentedNow, rowScales, interactive, minimumTouchTarget) {
        derivedStateOf { currentVisibleContent(placedBounds) }
    }
    val interaction = remember(enabled, state, index, key, geometry, isPresentedNow, rowScales, interactive, minimumTouchTarget) {
        WatchItemInteraction(enabled && interactive) { interactive && currentVisibleContent(liveBounds()) }
    }
    val transformed = with(itemScope) {
        Modifier.transformedHeight { measured, progress ->
            val presentedHeight = geometry.height(measured, progress, rowScales)
            if (state.transforms && state.matchesGeometry(geometry) && isDrawingNow()) {
                // The same item measurement drives drawing even while the pointer remains down.
                // Only the layer reads this state; it cannot schedule composition or another measure.
                frame.measurement = WatchRowMeasurement(measured, presentedHeight,
                    geometry.measuredAlpha(measured, progress, presentedHeight, rowScales))
            }
            presentedHeight
        }
    }.graphicsLayer {
        val originalHeight = size.height.roundToInt()
        if (state.transforms && state.matchesGeometry(geometry) && isDrawingNow()) {
            val measured = frame.measurement?.takeIf { it.original == originalHeight }
            val current = state.transformed.layoutInfo.visibleItems.firstOrNull {
                it.index == index && (key == null || key == it.key)
            }
            if (measured != null) {
                frame.original = originalHeight
                frame.height = measured.height
                frame.alpha = measured.alpha
            } else if (current != null && current.measuredHeight == originalHeight &&
                (current.contentType !== WatchStaticListItem) == rowScales &&
                (current.contentType !== WatchTextListItem) == interactive) {
                frame.original = originalHeight
                frame.height = current.transformedHeight
                frame.alpha = geometry.alpha(current.measuredHeight, current.offset, current.transformedHeight, rowScales)
            }
        }
        // Layout and drawing use the same committed integer height; retired display lists keep their last drawn values.
        val target = if (frame.original == originalHeight) frame.height else originalHeight
        val scale = if (originalHeight > 0) target.toFloat() / originalHeight else 1f
        frame.scale = scale
        alpha = if (frame.original == originalHeight) frame.alpha else 1f
        scaleX = scale
        scaleY = scale
        transformOrigin = TransformOrigin(0.5f, 0f)
        val half = size.width * scale / 2f
        val center = (geometry.circle.centerX - geometry.origin.x).coerceIn(half, size.width - half)
        translationX = center - size.width / 2f
    }
    CompositionLocalProvider(LocalViewConfiguration provides viewConfiguration) {
        Column(Modifier.fillMaxWidth().then(transformed).onGloballyPositioned { placed ->
            if (placed.isAttached) {
                if (coordinates !== placed) coordinates = placed
                val bounds = liveBounds()
                if (placedBounds != bounds) placedBounds = bounds
            }
        }
            .then(if (enabled) Modifier else Modifier.clearAndSetSemantics { })) {
            CompositionLocalProvider(LocalWatchItemInteraction provides interaction, content = content)
        }
    }
}

/** Retains LazyItemScope parent-fill contracts and delegates explicit animation to the actual list. */
private class WatchViewportItemScope(
    private val scope: TransformingLazyColumnItemScope,
    private val width: Int,
    private val height: Int,
) : LazyItemScope {
    override fun Modifier.fillParentMaxSize(fraction: Float): Modifier = parentSize(fraction, width, height)
    override fun Modifier.fillParentMaxWidth(fraction: Float): Modifier = parentSize(fraction, width, null)
    override fun Modifier.fillParentMaxHeight(fraction: Float): Modifier = parentSize(fraction, null, height)
    override fun Modifier.animateItem(fadeInSpec: FiniteAnimationSpec<Float>?, placementSpec: FiniteAnimationSpec<IntOffset>?,
        fadeOutSpec: FiniteAnimationSpec<Float>?): Modifier = with(scope) {
        this@animateItem.animateItem(fadeInSpec, placementSpec, fadeOutSpec)
    }

    private fun Modifier.parentSize(fraction: Float, width: Int?, height: Int?): Modifier {
        require(fraction.isFinite() && fraction in 0f..1f)
        return layout { measurable, constraints ->
            val fixedWidth = width?.let { (it * fraction).roundToInt() }
            val fixedHeight = height?.let { (it * fraction).roundToInt() }
            val child = measurable.measure(Constraints(
                minWidth = fixedWidth ?: constraints.minWidth, maxWidth = fixedWidth ?: constraints.maxWidth,
                minHeight = fixedHeight ?: constraints.minHeight, maxHeight = fixedHeight ?: constraints.maxHeight))
            layout(child.width, child.height) { child.place(0, 0) }
        }
    }
}
