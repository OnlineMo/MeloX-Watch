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
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.LocalReduceMotion
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScrollProgress
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnState
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import io.github.onlinemo.meloxwatch.data.themes.BackgroundRoundClip
import kotlin.math.roundToInt

/** Preview is a drawing state; it cannot authorize a smaller or stale control. */
internal class WatchItemInteraction(val enabled: Boolean, private val readCurrent: () -> Boolean) {
    fun allowsInput(): Boolean = enabled && readCurrent()
}

internal val LocalWatchItemInteraction = staticCompositionLocalOf<WatchItemInteraction?> { null }

/** Both saved states belong to the same page; changing layout does not create a navigation owner. */
internal class WatchListState(
    internal val plain: LazyListState,
    internal val transformed: TransformingLazyColumnState,
    private val lastActualMode: MutableState<Boolean?>,
) {
    internal var transforms by mutableStateOf(false)
        private set
    private var geometryKey by mutableStateOf<Any?>(null)
    private var viewportHeight = 1
    val scrollable: ScrollableState get() = if (transforms) transformed else plain
    val visibleKeys: List<Any> get() = if (transforms) transformed.layoutInfo.visibleItems.map { it.key }
        else plain.layoutInfo.visibleItemsInfo.map { it.key }

    internal fun configure(transform: Boolean, height: Int, geometry: Any?, commitMode: Boolean) {
        viewportHeight = height.coerceAtLeast(1)
        val previous = lastActualMode.value
        if (commitMode && previous != null && previous != transform) {
            // Only the live bounded window is inspected; geometry changes may adjust pixel offsets.
            if (transform) {
                val anchor = plain.layoutInfo.visibleItemsInfo.firstOrNull()
                val index = anchor?.let { item ->
                    transformed.layoutInfo.visibleItems.firstOrNull { it.key == item.key }?.index ?: item.index
                } ?: plain.firstVisibleItemIndex
                transformed.requestScrollToItem(index, if (index == 0) viewportHeight else 0)
            } else {
                val anchor = transformed.layoutInfo.visibleItems.firstOrNull { it.offset >= 0 }
                    ?: transformed.layoutInfo.visibleItems.firstOrNull()
                val index = anchor?.let { item ->
                    plain.layoutInfo.visibleItemsInfo.firstOrNull { it.key == item.key }?.index ?: item.index
                } ?: transformed.anchorItemIndex
                plain.requestScrollToItem(index)
            }
        }
        if (commitMode) lastActualMode.value = transform
        transforms = transform
        geometryKey = geometry
    }
    internal fun matchesGeometry(geometry: Any): Boolean = geometryKey === geometry

    suspend fun scrollToItem(index: Int) {
        if (lastActualMode.value == true) transformed.scrollToItem(index, if (index == 0) viewportHeight else 0)
        else plain.scrollToItem(index)
    }

    fun requestScrollToItem(index: Int) {
        // Overscroll the first anchor, then let the library align its actual height to beforePadding.
        if (lastActualMode.value == true) transformed.requestScrollToItem(index, if (index == 0) viewportHeight else 0)
        else plain.requestScrollToItem(index)
    }
}

@Composable
internal fun rememberWatchListState(): WatchListState {
    val plain = rememberLazyListState()
    val transformed = rememberTransformingLazyColumnState(
        initialAnchorItemScrollOffset = LocalWindowInfo.current.containerSize.height.coerceAtLeast(1))
    val lastActualMode = rememberSaveable { mutableStateOf<Boolean?>(null) }
    return remember(plain, transformed, lastActualMode) { WatchListState(plain, transformed, lastActualMode) }
}

private data class WatchListGeometry(
    val circle: BackgroundRoundClip,
    val origin: Offset,
    val width: Float,
    val height: Float,
    val sample: Float,
    val inset: Float,
) {
    fun height(measuredHeight: Int, progress: TransformingLazyColumnItemScrollProgress): Int {
        // A long compound form keeps its original scrolling height and every independent control.
        if (measuredHeight <= 0 || measuredHeight > height || progress.isUnspecified) return measuredHeight.coerceAtLeast(1)
        val top = progress.topOffsetFraction * height
        if (!top.isFinite() || width <= 0f) return measuredHeight
        val bounds = watchRowSurfaceBounds(circle,
            Rect(origin.x, origin.y + top, origin.x + width, origin.y + top + measuredHeight), sample, inset)
        val scale = (bounds.width / width).coerceIn(0.5f, 1f)
        return maxOf(1, (measuredHeight * scale).roundToInt())
    }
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
    content: LazyListScope.() -> Unit,
) {
    val circle = LocalWatchRowEdgeContext.current?.circleInWindow
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val reduceMotion = LocalReduceMotion.current
    val sample = with(density) { watchSpacing(15.dp).toPx() }
    val inset = with(density) { watchSpacing(8.dp).toPx() }
    var origin by remember { mutableStateOf<Offset?>(null) }
    BoxWithConstraints(modifier.onGloballyPositioned { coordinates ->
        val next = coordinates.positionInWindow()
        if (coordinates.isAttached && next.x.isFinite() && next.y.isFinite() && origin != next) origin = next
    }) {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        val actualOrigin = origin
        val leftPadding = with(density) { contentPadding.calculateLeftPadding(direction).toPx() }
        val rightPadding = with(density) { contentPadding.calculateRightPadding(direction).toPx() }
        val itemWidth = (width - leftPadding - rightPadding).coerceAtLeast(0f)
        val geometry = remember(circle, actualOrigin, itemWidth, height, sample, inset, leftPadding) {
            if (circle != null && actualOrigin != null && itemWidth > 0f && height > 0f)
                WatchListGeometry(circle, actualOrigin + Offset(leftPadding, 0f), itemWidth, height, sample, inset) else null
        }
        val needsGeometry = allowTransform && !reduceMotion && density.fontScale <= 1f
        val transform = visible && needsGeometry && geometry != null
        // A first-frame fallback cannot replace the saved engine before its origin is available.
        val commitMode = visible && (!needsGeometry || geometry != null)
        SideEffect { state.configure(transform, constraints.maxHeight, geometry, commitMode) }
        val rotary = rememberWatchRotaryScroll(if (transform) state.transformed else state.plain, visible)
        val input = Modifier.watchRotaryInput(visible, ownerKey, onInputFocus, rotary)
        // The item root is the sole transform. Descendant surfaces never clear or scale the parent.
        CompositionLocalProvider(LocalWatchRowEdgeContext provides null) {
            if (transform) {
                val parentHeight = (height - with(density) {
                    contentPadding.calculateTopPadding().toPx() + contentPadding.calculateBottomPadding().toPx()
                }).roundToInt().coerceAtLeast(0)
                TransformingLazyColumn(modifier = input, state = state.transformed,
                    contentPadding = contentPadding, verticalArrangement = verticalArrangement,
                    horizontalAlignment = horizontalAlignment, rotaryScrollableBehavior = null) {
                    WatchTransformingScope(this, state, requireNotNull(geometry), itemWidth.roundToInt(),
                        parentHeight, isPresentedNow).apply(content)
                }
            } else LazyColumn(modifier = input, state = state.plain, contentPadding = contentPadding,
                verticalArrangement = verticalArrangement, horizontalAlignment = horizontalAlignment, content = content)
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
) : LazyListScope {
    private var nextIndex = 0

    override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
        val index = nextIndex
        nextIndex = Math.addExact(nextIndex, 1)
        target.item(key, contentType) {
            val scope = this
            WatchTransformingItem(scope, state, index, key, geometry, isPresentedNow) {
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
            WatchTransformingItem(scope, state, first + index, key?.invoke(index), geometry, isPresentedNow) {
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
    content: @Composable () -> Unit,
) {
    fun currentFullSize(): Boolean {
        if (!state.transforms || !state.matchesGeometry(geometry) || !isPresentedNow()) return false
        val current = state.transformed.layoutInfo.visibleItems.firstOrNull { it.index == index } ?: return false
        return (key == null || key == current.key) && current.measuredHeight > 0 &&
            current.transformedHeight == current.measuredHeight
    }
    val enabled by remember(state, index, key, geometry, isPresentedNow) { derivedStateOf { currentFullSize() } }
    val interaction = remember(enabled, state, index, key, geometry, isPresentedNow) {
        WatchItemInteraction(enabled, ::currentFullSize)
    }
    val transformed = with(itemScope) {
        Modifier.transformedHeight { measured, progress -> geometry.height(measured, progress) }
    }.graphicsLayer {
        val originalHeight = size.height.roundToInt()
        val target = geometry.height(originalHeight, with(itemScope) { scrollProgress })
        val scale = if (originalHeight > 0) target.toFloat() / originalHeight else 1f
        scaleX = scale
        scaleY = scale
        transformOrigin = TransformOrigin(0.5f, 0f)
        val half = size.width * scale / 2f
        val center = (geometry.circle.centerX - geometry.origin.x).coerceIn(half, size.width - half)
        translationX = center - size.width / 2f
    }
    Column(Modifier.fillMaxWidth().then(transformed)
        .then(if (enabled) Modifier else Modifier.clearAndSetSemantics { })) {
        CompositionLocalProvider(LocalWatchItemInteraction provides interaction, content = content)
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
