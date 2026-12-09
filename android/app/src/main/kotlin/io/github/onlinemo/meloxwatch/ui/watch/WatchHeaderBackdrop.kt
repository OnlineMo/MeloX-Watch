package io.github.onlinemo.meloxwatch.ui.watch

import android.graphics.Bitmap
import android.graphics.Picture
import android.os.Build
import android.os.CancellationSignal
import androidx.annotation.MainThread
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.draw
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.data.local.LocalProviderIo
import io.github.onlinemo.meloxwatch.data.local.SourceReadException
import io.github.onlinemo.meloxwatch.data.themes.ThemeBitmapLease
import io.github.onlinemo.meloxwatch.data.themes.ThemeBitmapOwner
import io.github.onlinemo.meloxwatch.data.themes.ThemeBitmapReservation
import io.github.onlinemo.meloxwatch.data.themes.backgroundKey
import io.github.onlinemo.meloxwatch.ui.ProbeEdgeBackDrawing
import io.github.onlinemo.meloxwatch.ui.ProbeEdgeBackRecordedProvider
import io.github.onlinemo.meloxwatch.ui.ProbeEdgeBackRecordedHold
import io.github.onlinemo.meloxwatch.ui.ProbeEdgeBackScope
import io.github.onlinemo.meloxwatch.ui.ProbePageRuntime
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchAppearance
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeFonts
import io.github.onlinemo.meloxwatch.ui.themes.boxBlurRgb
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 既有页面退休回调同步关闭宿主；实际呈现资源跨字体/主题换代保留到新绘制完成。 */
@MainThread
internal class WatchHeaderBackdropHost(
    val page: ProbePageRuntime.PageBinding?,
    val drawing: ProbeEdgeBackDrawing,
    private val readScope: () -> ProbeEdgeBackScope?,
) : AutoCloseable, ProbeEdgeBackRecordedProvider {
    // Retirement rejects old draws immediately and removes their source node at the next composition.
    private var retired by mutableStateOf(false)
    val isRetired: Boolean get() = retired
    private var owner: WatchHeaderBackdrop? = null
    private var presented: HeaderStrip? = null
    private var presentedHold: AutoCloseable? = null
    private var decorationOwner: WatchToastBackdrop? = null
    private var decorationPresented: WatchToastBackdrop? = null
    private var toastPresentation: WatchToastPresentation? = null
    fun scope(): ProbeEdgeBackScope? = readScope().takeIf { !retired && page?.visibleNow == true }
    fun bind(next: WatchHeaderBackdrop): Boolean {
        if (scope() == null) return false
        if (owner !== next) { owner?.close(); owner = next }
        return true
    }
    fun detach(exact: WatchHeaderBackdrop) { if (owner === exact) owner = null }
    fun isPresented(frame: HeaderStrip?): Boolean = presented === frame
    fun didDraw(frame: HeaderStrip, hold: AutoCloseable) {
        val previous = presentedHold
        presented = frame; presentedHold = hold
        previous?.close()
    }
    fun didDrawStatic() {
        val previous = presentedHold
        presented = null; presentedHold = null
        previous?.close()
    }
    fun bindDecoration(next: WatchToastBackdrop): Boolean {
        if (scope() == null) return false
        if (decorationOwner !== next) { decorationOwner?.close(); decorationOwner = next }
        return true
    }
    fun bindToastPresentation(exact: WatchToastPresentation): Boolean {
        if (scope() == null) return false
        toastPresentation = exact
        exact.bindScene(this)
        return true
    }
    fun detachToastPresentation(exact: WatchToastPresentation) {
        exact.detachScene(this)
        if (toastPresentation === exact) toastPresentation = null
    }
    fun detachDecoration(exact: WatchToastBackdrop) { if (decorationOwner === exact) decorationOwner = null }
    fun didDrawDecoration(exact: WatchToastBackdrop) {
        if (decorationPresented === exact) return
        decorationPresented?.clearPresentation()
        decorationPresented = exact
    }
    fun didDrawDecorationStatic() {
        decorationPresented?.clearPresentation()
        decorationPresented = null
    }
    override fun pin(): ProbeEdgeBackRecordedHold? {
        if (scope() == null) return null
        val exact = presented
        if (exact?.valid == false) return null
        val hold = exact?.retain()
        val decoration = decorationPresented?.pin()
        if (decoration?.valid == false) {
            hold?.close()
            try { decoration.releaseUnadmitted() } finally { decoration.close() }
            return null
        }
        val toast = toastPresentation
        val toastMessage = toast?.message
        val decorationSource = decorationOwner
        toast?.freezeMotion(this)
        decorationSource?.freezeBlur()
        owner?.freezeBlur()
        val open = AtomicBoolean(true)
        return object : ProbeEdgeBackRecordedHold {
            override val valid: Boolean get() = open.get() && (exact?.valid != false) && decoration?.valid != false
            override fun releaseUnadmitted() {
                owner?.resumeBlur(); decoration?.releaseUnadmitted(); decorationSource?.resumeBlur()
                toast?.resumeMotion(toastMessage, this@WatchHeaderBackdropHost)
            }
            override fun retainAfterParentClearFailure() {
                if (open.compareAndSet(true, false)) {
                    try { WatchHeaderBackdropFailure.retain(hold) }
                    finally { decoration?.retainAfterParentClearFailure() }
                }
            }
            override fun close() { if (open.compareAndSet(true, false)) {
                try { hold?.close() } finally { decoration?.close() }
            } }
        }
    }
    override fun close() {
        retired = true
        toastPresentation?.freezeMotion(this); toastPresentation = null
        try { owner?.close(); decorationOwner?.close() }
        finally {
            owner = null; decorationOwner = null
            presented = null; presentedHold?.close(); presentedHold = null
            didDrawDecorationStatic()
        }
    }
}

/** 清父指令失败时仅保留唯一资源 pin；异常状态限本进程，后继统一使用静态渐隐。 */
@MainThread
internal object WatchHeaderBackdropFailure {
    var disabled by mutableStateOf(false)
        private set
    private var retained: AutoCloseable? = null
    fun retain(exact: AutoCloseable?) {
        disabled = true
        if (exact == null) return
        check(retained == null || retained === exact)
        retained = exact
    }
}

/** 所有页面在分配前共用一个实际采样槽，只保留一个最新 dirty owner。 */
@MainThread
private object HeaderCaptureSlot {
    private var ticket: Any? = null
    private var waiting: WatchHeaderBackdrop? = null
    fun acquire(owner: WatchHeaderBackdrop): Any? {
        if (ticket != null) { waiting = owner; return null }
        waiting = null
        return Any().also { ticket = it }
    }
    fun retire(owner: WatchHeaderBackdrop) { if (waiting === owner) waiting = null }
    fun finish(exact: Any) {
        if (ticket !== exact) return
        ticket = null
        val next = waiting; waiting = null
        next?.captureAvailable()
    }
}

internal val LocalWatchHeaderBackdropHost = staticCompositionLocalOf<WatchHeaderBackdropHost?> { null }
private val LocalHeaderSource = staticCompositionLocalOf<WatchHeaderBackdrop?> { null }

@Composable
internal fun rememberWatchHeaderBackdrop(topInset: Dp, list: Any,
    enabled: Boolean): WatchHeaderBackdrop? {
    val host = LocalWatchHeaderBackdropHost.current
    val powerSave = LocalWatchPowerSnapshot.current.powerSaveMode == true
    val appearance = LocalWatchAppearance.current
    if (!enabled || !appearance.dynamicBlurEnabled || powerSave || WatchHeaderBackdropFailure.disabled || Build.VERSION.SDK_INT < 28 ||
        host == null || host.isRetired || host.scope() == null) return null
    val app = LocalContext.current.applicationContext as? MeloXApplication ?: return null
    val graphics = LocalGraphicsContext.current
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val configuration = LocalConfiguration.current
    val window = LocalWindowInfo.current.containerSize
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    val parentScope = rememberCoroutineScope()
    val height = topInset + watchSpacing(8.dp)
    val sigma = with(density) { watchSpacing(7.dp).toPx() }
    val active = height.value.isFinite() && height > 0.dp && sigma.isFinite() && sigma > 0f
    val owner = remember(host, app, graphics, density, direction, configuration, window, colors, fonts,
        appearance, height, sigma, list, active) {
        if (!active) null else WatchHeaderBackdrop(host, app.localProviderIo,
            app.themeBitmaps, graphics, parentScope, colors.background, with(density) { height.toPx() },
            sigma, Build.VERSION.SDK_INT >= 31)
    }
    DisposableEffect(owner) {
        if (owner != null && !host.bind(owner)) owner.close()
        onDispose { owner?.close(); owner?.let(host::detach) }
    }
    return owner
}

/** 实际列表继承软件采样所有者；原生路径通过子层依赖更新，不安装此观察。 */
@Composable
internal fun watchHeaderBackdropListContent(list: WatchListState, visible: Boolean,
    horizontalAlignment: Alignment.Horizontal, content: LazyListScope.() -> Unit): LazyListScope.() -> Unit {
    val owner = LocalHeaderSource.current
    if (owner != null && visible) LaunchedEffect(owner, list) {
        snapshotFlow { headerListStamp(list) }.distinctUntilChanged().collect { owner.noteLayout() }
    }
    return headerBackdropItems(horizontalAlignment, content)
}

/** 仅采样此列表兄弟层，固定标题、时钟与按钮位于来源树外。 */
@Composable
internal fun WatchHeaderBackdropSource(owner: WatchHeaderBackdrop?,
    content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalHeaderSource provides owner?.takeUnless { it.native }) {
        Box(Modifier.fillMaxSize().then(if (owner == null) Modifier else
            Modifier.graphicsLayer().then(HeaderSourceElement(owner)))) { content() }
    }
}

@Composable
internal fun Modifier.watchHeaderBackdropChanges(): Modifier {
    val owner = LocalHeaderSource.current
    return (if (owner == null) this else then(HeaderChangesElement(owner))).watchToastBackdropChanges()
}

/** 保留项目 key、原惰性父填充 scope、垂直顺序和实际列表的横向对齐。 */
internal fun headerBackdropItems(horizontalAlignment: Alignment.Horizontal,
    content: LazyListScope.() -> Unit): LazyListScope.() -> Unit {
    // 页头及提示条共用恒定行包装，采样启停只改变绘制观察。
    return { HeaderItemScope(this, horizontalAlignment).apply(content) }
}

private class HeaderItemScope(private val target: LazyListScope,
    private val horizontalAlignment: Alignment.Horizontal) : LazyListScope {
    override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
        target.item(key, contentType) {
            val original = this
            Column(Modifier.fillMaxWidth().watchHeaderBackdropChanges(), horizontalAlignment = this@HeaderItemScope.horizontalAlignment) { content(original) }
        }
    }
    override fun items(count: Int, key: ((Int) -> Any)?, contentType: (Int) -> Any?,
        itemContent: @Composable LazyItemScope.(Int) -> Unit) {
        target.items(count, key, contentType) { index ->
            val original = this
            Column(Modifier.fillMaxWidth().watchHeaderBackdropChanges(), horizontalAlignment = this@HeaderItemScope.horizontalAlignment) { itemContent(original, index) }
        }
    }
    override fun stickyHeader(key: Any?, contentType: Any?, content: @Composable LazyItemScope.(Int) -> Unit) {
        target.stickyHeader(key, contentType) { index ->
            val original = this
            Column(Modifier.fillMaxWidth().watchHeaderBackdropChanges(), horizontalAlignment = this@HeaderItemScope.horizontalAlignment) {
                content(original, index)
            }
        }
    }
}

private data class HeaderItemStamp(val key: Any, val index: Int, val offset: Int,
    val measured: Int, val transformed: Int)
private data class HeaderListStamp(val transforms: Boolean, val items: List<HeaderItemStamp>)
private fun headerListStamp(list: WatchListState): HeaderListStamp = if (list.transforms)
    HeaderListStamp(true, list.transformed.layoutInfo.visibleItems.map {
        HeaderItemStamp(it.key, it.index, it.offset, it.measuredHeight, it.transformedHeight)
    }) else HeaderListStamp(false, list.plain.layoutInfo.visibleItemsInfo.map {
        HeaderItemStamp(it.key, it.index, it.offset, it.size, it.size)
    })

private data class HeaderSourceElement(val owner: WatchHeaderBackdrop) : ModifierNodeElement<HeaderSourceNode>() {
    override fun create() = HeaderSourceNode(owner)
    override fun update(node: HeaderSourceNode) { node.updateOwner(owner) }
    override fun InspectorInfo.inspectableProperties() { name = "watchHeaderSource" }
}
private class HeaderSourceNode(var owner: WatchHeaderBackdrop) : Modifier.Node(), DrawModifierNode {
    private val invalidate = { invalidateDraw() }
    fun updateOwner(next: WatchHeaderBackdrop) {
        if (owner === next) return
        if (isAttached) owner.detachSource(invalidate)
        owner = next
        if (isAttached) owner.attachSource(invalidate)
    }
    override fun onAttach() { owner.attachSource(invalidate) }
    override fun onDetach() { owner.detachSource(invalidate) }
    override fun ContentDrawScope.draw() { owner.drawSource(this) }
}
private data class HeaderChangesElement(val owner: WatchHeaderBackdrop) : ModifierNodeElement<HeaderChangesNode>() {
    override fun create() = HeaderChangesNode(owner)
    override fun update(node: HeaderChangesNode) { node.owner = owner }
    override fun InspectorInfo.inspectableProperties() { name = "watchHeaderSourceChanges" }
}
private class HeaderChangesNode(var owner: WatchHeaderBackdrop) : Modifier.Node(), DrawModifierNode {
    override fun ContentDrawScope.draw() { drawContent(); owner.noteChildDraw() }
}

internal fun Modifier.headerBackdropOverlay(owner: WatchHeaderBackdrop): Modifier =
    then(HeaderParentHoldElement(owner)).graphicsLayer().then(HeaderOverlayElement(owner))
private data class HeaderParentHoldElement(val owner: WatchHeaderBackdrop) : ModifierNodeElement<HeaderParentHoldNode>() {
    override fun create() = HeaderParentHoldNode(owner)
    override fun update(node: HeaderParentHoldNode) { node.owner = owner }
    override fun InspectorInfo.inspectableProperties() { name = "watchHeaderFrameHold" }
}
private class HeaderParentHoldNode(var owner: WatchHeaderBackdrop) : Modifier.Node(), DrawModifierNode {
    override fun ContentDrawScope.draw() { drawContent(); owner.noteFrameProvider() }
}
private data class HeaderOverlayElement(val owner: WatchHeaderBackdrop) : ModifierNodeElement<HeaderOverlayNode>() {
    override fun create() = HeaderOverlayNode(owner)
    override fun update(node: HeaderOverlayNode) { node.updateOwner(owner) }
    override fun InspectorInfo.inspectableProperties() { name = "watchHeaderBackdrop" }
}
private class HeaderOverlayNode(var owner: WatchHeaderBackdrop) : Modifier.Node(), DrawModifierNode {
    private val invalidate = { invalidateDraw() }
    fun updateOwner(next: WatchHeaderBackdrop) {
        if (owner === next) return
        if (isAttached) owner.detachOverlay(invalidate)
        owner = next
        if (isAttached) owner.attachOverlay(invalidate)
    }
    override fun onAttach() { owner.attachOverlay(invalidate) }
    override fun onDetach() { owner.detachOverlay(invalidate) }
    override fun ContentDrawScope.draw() { if (!owner.drawOverlay(this)) drawContent() }
}

/** 当前结果、实际显示与返回 pin 共用一个底层 bitmap lease，仅增加内部持有。 */
internal abstract class HeaderStrip : AutoCloseable {
    private val references = AtomicInteger(1)
    @Volatile var rejected = false
    val valid: Boolean get() = !rejected && references.get() > 0
    fun retain(): AutoCloseable {
        check(valid)
        references.incrementAndGet()
        val open = AtomicBoolean(true)
        return AutoCloseable { if (open.compareAndSet(true, false)) close() }
    }
    override fun close() { if (references.decrementAndGet() == 0) dispose() }
    protected abstract fun dispose()
    abstract fun draw(scope: DrawScope)
}

private class BitmapHeaderStrip(private val lease: ThemeBitmapLease, private val originalWidth: Int,
    private val originalHeight: Int) : HeaderStrip() {
    private val image = lease.bitmap.asImageBitmap()
    override fun draw(scope: DrawScope) { with(scope) {
        drawImage(image, dstSize = IntSize(originalWidth, originalHeight), filterQuality = FilterQuality.Low)
    } }
    override fun dispose() { lease.close(); lease.owner.discardUnused(lease.key) }
}

private class NativeHeaderStrip(private val graphics: GraphicsContext,
    val source: GraphicsLayer, private val blur: GraphicsLayer, private val output: GraphicsLayer,
    private val sampleScale: Float) : HeaderStrip() {
    override fun draw(scope: DrawScope) { with(scope) {
        scale(1f / sampleScale, 1f / sampleScale, Offset.Zero) { drawLayer(output) }
    } }
    override fun dispose() {
        // 原生父层使用计数保留子依赖；退休只 release，不清仍被父层持有的指令。
        graphics.releaseGraphicsLayer(output)
        graphics.releaseGraphicsLayer(blur)
        graphics.releaseGraphicsLayer(source)
    }
}

private data class HeaderGeometry(val size: IntSize, val density: Density, val direction: LayoutDirection,
    val height: Int, val sampleWidth: Int, val sampleHeight: Int, val sampleOutputHeight: Int,
    val scale: Float, val radius: Int, val sigma: Float) {
    val sampleSize: IntSize get() = IntSize(sampleWidth, sampleHeight)
    val outputSize: IntSize get() = IntSize(sampleWidth, sampleOutputHeight)
}

/** 一个最新 dirty 标志和一个实际 CPU 操作，不缓存 Picture 队列或启动视觉时钟。 */
@MainThread
internal class WatchHeaderBackdrop(
    private val host: WatchHeaderBackdropHost,
    private val io: LocalProviderIo,
    private val bitmaps: ThemeBitmapOwner,
    private val graphics: GraphicsContext,
    parent: CoroutineScope,
    private val background: Color,
    private val heightPx: Float,
    private val sigmaPx: Float,
    val native: Boolean,
) : AutoCloseable {
    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    private val admittedScope = host.scope()
    private var retired = false
    private var claimed = false
    private var dirty = true
    private var insideSource = false
    private var insidePicture = false
    private var geometry: HeaderGeometry? = null
    private var generation = Any()
    private var current: HeaderStrip? = null
    private var sourceInvalidate: (() -> Unit)? = null
    private var overlayInvalidate: (() -> Unit)? = null
    private var actualJob: Job? = null
    private var actualTicket: Any? = null
    private var idleWake: Job? = null
    private var idleTicket: Any? = null
    private val bitmapKey = backgroundKey("header-backdrop-v1", host.page?.route?.name.orEmpty(),
        UUID.randomUUID().toString())
    private fun active(): Boolean {
        return visibleOwner() && !WatchHeaderBackdropFailure.disabled
    }
    private fun visibleOwner(): Boolean {
        val actual = host.scope() ?: return false
        return !retired && !claimed && admittedScope?.matches(actual) == true
    }
    fun attachSource(invalidate: () -> Unit) { sourceInvalidate = invalidate }
    fun detachSource(invalidate: () -> Unit) { if (sourceInvalidate === invalidate) sourceInvalidate = null }
    fun attachOverlay(invalidate: () -> Unit) { overlayInvalidate = invalidate }
    fun detachOverlay(invalidate: () -> Unit) { if (overlayInvalidate === invalidate) overlayInvalidate = null }
    fun noteLayout() {
        if (active()) { dirty = true; sourceInvalidate?.invoke() }
    }
    fun noteChildDraw() {
        if (!native && !insidePicture && active()) {
            dirty = true
            if (!insideSource) sourceInvalidate?.invoke()
        }
    }

    fun drawSource(draw: ContentDrawScope) {
        if (!active()) {
            if (visibleOwner()) draw.drawContent() else current?.rejected = true
            return
        }
        val next = geometryFor(draw) ?: run { draw.drawContent(); return }
        if (current?.valid == false) { current?.close(); current = null; dirty = true }
        if (geometry != next) {
            generation = Any(); geometry = next; dirty = true
            actualJob?.cancel(); idleWake?.cancel(); idleWake = null
            current?.close(); current = null
        }
        insideSource = true
        try {
            if (native) drawNativeSource(draw, next) else {
                draw.drawContent()
                // 新 CPU 结果必须真正替换显示条带，才允许下一次分配，避免第三张输出。
                if (dirty && actualJob == null && idleWake == null && (current == null || host.isPresented(current))) capturePicture(draw, next)
            }
        } finally { insideSource = false }
    }

    private fun drawNativeSource(draw: ContentDrawScope, exact: HeaderGeometry) {
        var frame = current as? NativeHeaderStrip
        if (frame == null) {
            frame = nativeStrip(draw, exact) ?: run { draw.drawContent(); return }
            publish(frame)
        } else recordNativeSource(draw, exact, frame)
        with(draw) { drawLayer(frame.source) }
    }

    private fun recordNativeSource(draw: ContentDrawScope, exact: HeaderGeometry,
        captured: NativeHeaderStrip, initial: Boolean = false) {
        with(draw) {
            captured.source.record(size = exact.size) {
                // HWUI can recreate commands after drawSource returns; the current visible
                // source continues to own that live body through the same frame identity.
                if (active() && (current === captured || initial && current == null) && geometry == exact) {
                    drawRect(background)
                    draw.drawContent()
                } else captured.rejected = true
            }
        }
    }

    private fun nativeStrip(draw: ContentDrawScope, exact: HeaderGeometry): NativeHeaderStrip? {
        val layers = ArrayList<GraphicsLayer>(3)
        try {
            val source = graphics.createGraphicsLayer().also(layers::add)
            val blur = graphics.createGraphicsLayer().also(layers::add)
            val output = graphics.createGraphicsLayer().also(layers::add)
            val frame = NativeHeaderStrip(graphics, source, blur, output, exact.scale)
            recordNativeSource(draw, exact, frame, initial = true)
            blur.clip = true
            blur.renderEffect = BlurEffect(max(0.01f, (exact.sigma - 0.5f) / 0.57735f),
                max(0.01f, (exact.sigma - 0.5f) / 0.57735f), TileMode.Clamp)
            blur.record(exact.density, exact.direction, exact.sampleSize) {
                scale(exact.scale, exact.scale, Offset.Zero) { drawLayer(source) }
            }
            output.clip = true
            output.compositingStrategy = CompositingStrategy.Offscreen
            output.record(exact.density, exact.direction, exact.outputSize) {
                drawLayer(blur)
                drawRect(Brush.verticalGradient(listOf(background.copy(alpha = background.alpha * 0.78f),
                    background.copy(alpha = 0f)), endY = exact.sampleOutputHeight.toFloat()))
                drawRect(Brush.verticalGradient(colorStops = arrayOf(0f to Color.White, 0.6f to Color.White,
                    1f to Color.Transparent), endY = exact.sampleOutputHeight.toFloat()), blendMode = BlendMode.DstIn)
            }
            return frame
        } catch (_: RuntimeException) {
            // 分配拒绝后沿现有静态渐隐回退，不另建渲染管线。
        } catch (_: OutOfMemoryError) {
            // 只释放本次未呈现层；旧资源可能仍由正常父层或返回 pin 持有。
        }
        layers.asReversed().forEach { try { graphics.releaseGraphicsLayer(it) } catch (_: RuntimeException) { } }
        return null
    }

    private fun geometryFor(draw: DrawScope): HeaderGeometry? {
        val width = draw.size.width.roundToInt()
        val fullHeight = draw.size.height.roundToInt()
        if (width <= 0 || fullHeight <= 0) return null
        val height = min(fullHeight, ceil(heightPx.toDouble()).toInt()).coerceAtLeast(1)
        val support = ceil(sigmaPx * 3.0).toInt() + 3
        val sampledHeight = min(fullHeight, height + support)
        val scale = watchBackdropSampleScale(width.toFloat(), sampledHeight.toFloat(), sigmaPx)
        val sw = max(1, (width * scale).toInt())
        val sh = max(1, (sampledHeight * scale).toInt())
        val outHeight = min(sh, max(1, (height * scale).toInt()))
        if (sw.toLong() * sh > 262144L) return null
        val sigma = sigmaPx * scale
        val radius = max(1, ((sqrt(1f + 4f * sigma * sigma) - 1f) / 2f).roundToInt())
        return HeaderGeometry(IntSize(width, fullHeight), Density(draw.density, draw.fontScale), draw.layoutDirection,
            height, sw, sh, outHeight, scale, radius, sigma)
    }

    private fun capturePicture(draw: ContentDrawScope, exact: HeaderGeometry) {
        if (Build.VERSION.SDK_INT < 28) return
        val slot = HeaderCaptureSlot.acquire(this) ?: return
        val pixels = exact.sampleWidth.toLong() * exact.sampleHeight
        val outputPixels = exact.sampleWidth.toLong() * exact.sampleOutputHeight
        var work: ThemeBitmapReservation? = null
        var publication: ThemeBitmapReservation? = null
        val picture = try { Picture() }
        catch (_: RuntimeException) { HeaderCaptureSlot.finish(slot); return }
        catch (_: OutOfMemoryError) { HeaderCaptureSlot.finish(slot); return }
        var recorded = false
        var transferred = false
        try {
            work = bitmaps.reserve(pixels * 12L)
            publication = bitmaps.reserve(outputPixels * 4L)
            val canvas = picture.beginRecording(exact.sampleWidth, exact.sampleHeight)
            try {
                canvas.drawColor(background.toArgb())
                canvas.scale(exact.scale, exact.scale)
                insidePicture = true
                try {
                    draw.draw(exact.density, exact.direction, Canvas(canvas),
                        Size(exact.size.width.toFloat(), exact.size.height.toFloat()), graphicsLayer = null) { draw.drawContent() }
                } finally { insidePicture = false }
            } finally { picture.endRecording() }
            recorded = true
            if (picture.requiresHardwareAcceleration() || !active()) return
            val capture = HeaderPicture(picture, checkNotNull(work), checkNotNull(publication))
            work = null; publication = null
            transferred = true
            try { submit(capture, exact, generation, slot) }
            catch (failure: Throwable) {
                if (actualTicket !== slot) {
                    try { capture.close() } finally { HeaderCaptureSlot.finish(slot) }
                }
                throw failure
            }
        } catch (_: Exception) {
            showStaticAfterFailure(generation)
            // 软件指令或有界配额拒绝时继续绘制静态渐隐。
        } catch (_: OutOfMemoryError) {
            // 尚未发表的采样由实际 worker 清理，取消发起者不能提前释放。
        } finally {
            if (!transferred) {
                try { if (work != null || publication != null || recorded) clearPicture(picture) }
                finally { work?.close(); publication?.close(); HeaderCaptureSlot.finish(slot) }
            }
        }
    }

    private fun submit(capture: HeaderPicture, exact: HeaderGeometry, epoch: Any, ticket: Any) {
        val entered = AtomicBoolean(false)
        val tracker = io.trackReads()
        dirty = false
        val job = try { scope.launch(tracker, start = kotlinx.coroutines.CoroutineStart.LAZY) {
            var retryWhenIdle = false
            var unpublished: HeaderStrip? = null
            try {
                val result = io.read(abandoned = HeaderStrip::close,
                    failed = { if (!entered.get()) capture.close() }) { signal ->
                    entered.set(true)
                    try { renderPicture(capture, exact, signal) }
                    finally { capture.close() }
                }
                unpublished = result
                currentCoroutineContext().ensureActive()
                if (active() && generation === epoch && geometry == exact) { publish(result); unpublished = null }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: SourceReadException) {
                retryWhenIdle = io.isAdmissionBusy(failure)
                showStaticAfterFailure(epoch)
            }
            catch (_: Exception) { showStaticAfterFailure(epoch) }
            finally {
                unpublished?.close()
                // continuation 取消不代表 native raster 已退出；精确退休回执完成后才放槽。
                withContext(NonCancellable) {
                    tracker.awaitRetired()
                    try { capture.close() }
                    finally {
                        withContext(Dispatchers.Main.immediate) {
                            if (actualTicket === ticket) { actualTicket = null; actualJob = null }
                            HeaderCaptureSlot.finish(ticket)
                            if (active()) {
                                if (retryWhenIdle) wakeOnceAfterIdle() else if (dirty) sourceInvalidate?.invoke()
                            }
                        }
                    }
                }
            }
        } } catch (failure: Throwable) {
            try { capture.close() } finally { HeaderCaptureSlot.finish(ticket) }
            throw failure
        }
        actualTicket = ticket
        actualJob = job
        try { job.invokeOnCompletion { if (actualTicket === ticket) { actualTicket = null; actualJob = null } } }
        catch (failure: Throwable) {
            job.cancel()
            try { capture.close() }
            finally { actualTicket = null; actualJob = null; HeaderCaptureSlot.finish(ticket) }
            throw failure
        }
        if (!job.start()) {
            try { capture.close() }
            finally {
                if (actualTicket === ticket) { actualTicket = null; actualJob = null }
                HeaderCaptureSlot.finish(ticket)
            }
        }
    }

    private fun wakeOnceAfterIdle() {
        dirty = true
        if (idleWake != null) return
        val ticket = Any()
        val wake = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            io.awaitIdle()
            if (idleTicket === ticket) { idleTicket = null; idleWake = null }
            if (active() && dirty) sourceInvalidate?.invoke()
        }
        idleTicket = ticket
        idleWake = wake
        wake.invokeOnCompletion { if (idleTicket === ticket) { idleTicket = null; idleWake = null } }
        wake.start()
    }

    private fun showStaticAfterFailure(epoch: Any) {
        if (!active() || generation !== epoch) return
        val previous = current
        current = null
        previous?.close()
        overlayInvalidate?.invoke()
    }

    private fun renderPicture(capture: HeaderPicture, exact: HeaderGeometry,
        signal: CancellationSignal): HeaderStrip {
        if (Build.VERSION.SDK_INT < 28) throw IllegalStateException("Software backdrop requires API 28")
        var raster: Bitmap? = null
        var result: Bitmap? = null
        try {
            signal.throwIfCanceled()
            raster = Bitmap.createBitmap(capture.picture, exact.sampleWidth, exact.sampleHeight, Bitmap.Config.ARGB_8888)
            signal.throwIfCanceled()
            val pixels = IntArray(exact.sampleWidth * exact.sampleHeight)
            val scratch = IntArray(pixels.size)
            raster.getPixels(pixels, 0, exact.sampleWidth, 0, 0, exact.sampleWidth, exact.sampleHeight)
            repeat(3) {
                boxBlurRgb(pixels, scratch, exact.sampleWidth, exact.sampleHeight, exact.radius, true, signal)
                boxBlurRgb(scratch, pixels, exact.sampleWidth, exact.sampleHeight, exact.radius, false, signal)
            }
            val base = background.toArgb()
            for (y in 0 until exact.sampleOutputHeight) {
                signal.throwIfCanceled()
                val fraction = (y + 0.5f) / exact.sampleOutputHeight
                val mask = if (fraction <= 0.6f) 1f else ((1f - fraction) / 0.4f).coerceIn(0f, 1f)
                val tint = 0.78f * (1f - fraction)
                val alpha = (mask * 255f).roundToInt()
                for (x in 0 until exact.sampleWidth) {
                    val index = y * exact.sampleWidth + x
                    val pixel = pixels[index]
                    fun channel(shift: Int): Int = (((pixel ushr shift and 255) * (1f - tint) +
                        (base ushr shift and 255) * tint).roundToInt()).coerceIn(0, 255)
                    pixels[index] = (alpha shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
                }
            }
            signal.throwIfCanceled()
            result = Bitmap.createBitmap(pixels, 0, exact.sampleWidth, exact.sampleWidth,
                exact.sampleOutputHeight, Bitmap.Config.ARGB_8888)
            signal.throwIfCanceled()
            val lease = bitmaps.publish(bitmapKey, checkNotNull(result), capture.publication)
            result = null
            try { return BitmapHeaderStrip(lease, exact.size.width, exact.height) }
            catch (failure: Throwable) {
                lease.close(); bitmaps.discardUnused(bitmapKey)
                throw failure
            }
        } finally {
            // 未发表的 raster/result 从未进入提交帧，实际工作退出时可在此 recycle。
            raster?.recycle(); result?.recycle()
        }
    }

    private fun publish(frame: HeaderStrip) {
        val previous = current
        current = frame
        previous?.close()
        overlayInvalidate?.invoke()
    }

    fun drawOverlay(draw: DrawScope): Boolean {
        val exact = current ?: return false
        if (!exact.valid || !active()) return false
        val hold = if (!host.isPresented(exact)) exact.retain() else null
        try { exact.draw(draw) }
        catch (_: RuntimeException) {
            hold?.close(); exact.rejected = true; sourceInvalidate?.invoke()
            return false
        }
        if (!exact.valid) { hold?.close(); sourceInvalidate?.invoke(); return false }
        if (hold != null) {
            host.didDraw(exact, hold)
        }
        if (!native && dirty && actualJob == null && idleWake == null) sourceInvalidate?.invoke()
        return true
    }

    fun noteFrameProvider() {
        if (active()) host.drawing.noteProviderForRecording(host)
    }

    fun freezeBlur() {
        claimed = true; dirty = false
        actualJob?.cancel(); idleWake?.cancel(); idleWake = null
        HeaderCaptureSlot.retire(this)
    }
    fun resumeBlur() {
        claimed = false
        captureAvailable()
    }
    fun captureAvailable() {
        if (active()) { dirty = true; sourceInvalidate?.invoke() }
    }

    override fun close() {
        if (retired) return
        retired = true; dirty = false; generation = Any()
        actualJob?.cancel(); idleWake?.cancel(); idleWake = null
        HeaderCaptureSlot.retire(this)
        sourceInvalidate = null; overlayInvalidate = null
        current?.close(); current = null
        scope.coroutineContext[Job]?.cancel()
    }
}

private class HeaderPicture(val picture: Picture, val work: ThemeBitmapReservation,
    val publication: ThemeBitmapReservation) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try { clearPicture(picture) } finally { work.close(); publication.close() }
    }
}
private fun clearPicture(picture: Picture) {
    // 此 API 区间 Picture.close 是隐藏方法；仅在实际 raster 退出后用公开录制重置指令。
    picture.beginRecording(1, 1)
    picture.endRecording()
}
