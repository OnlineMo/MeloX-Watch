package io.github.onlinemo.meloxwatch.ui.watch

import android.graphics.Bitmap
import android.graphics.Picture
import android.os.Build
import android.os.CancellationSignal
import androidx.annotation.MainThread
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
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
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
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
import io.github.onlinemo.meloxwatch.ui.ProbeEdgeBackRecordedProvider
import io.github.onlinemo.meloxwatch.ui.ProbeEdgeBackRecordedHold
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchAppearance
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeFonts
import io.github.onlinemo.meloxwatch.ui.themes.boxBlurRgb
import java.util.concurrent.atomic.AtomicBoolean
import java.util.UUID
import kotlin.math.floor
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

internal val LocalWatchToastSource = staticCompositionLocalOf<WatchToastBackdrop?> { null }

@Composable
internal fun rememberWatchToastBackdrop(presentation: WatchToastPresentation,
    message: WatchToastMessage): WatchToastBackdrop? {
    val host = LocalWatchHeaderBackdropHost.current
    val appearance = LocalWatchAppearance.current
    val powerSave = LocalWatchPowerSnapshot.current.powerSaveMode == true
    if (!appearance.dynamicBlurEnabled || powerSave || WatchHeaderBackdropFailure.disabled ||
        Build.VERSION.SDK_INT < 28 || host == null || host.page?.visibleNow != true || !presentation.blurAllowedNow()) return null
    val app = LocalContext.current.applicationContext as? MeloXApplication ?: return null
    val graphics = LocalGraphicsContext.current
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val configuration = LocalConfiguration.current
    val window = LocalWindowInfo.current.containerSize
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    val parent = rememberCoroutineScope()
    val sigma = with(density) { watchSpacing(14.dp).toPx() }
    val movement = with(density) { watchSpacing(6.dp).toPx() }
    val owner = remember(host, presentation, message, app, graphics, density, direction, configuration,
        window, colors, fonts, appearance, sigma, movement) {
        WatchToastBackdrop(host, app.localProviderIo, app.themeBitmaps, graphics, parent,
            colors.background, sigma, movement, presentation, message, Build.VERSION.SDK_INT >= 31)
    }
    DisposableEffect(owner) {
        if (host.bindDecoration(owner)) presentation.bindBackdrop(owner) else owner.close()
        onDispose { owner.close(); host.detachDecoration(owner); presentation.detachBackdrop(owner) }
    }
    return owner
}

/** 装饰捕获也受共同bitmap配额约束，实际退休前只保留一个最新等待者。 */
@MainThread
private object ToastCaptureSlot {
    private var ticket: Any? = null
    private var waiting: WatchToastBackdrop? = null
    fun acquire(owner: WatchToastBackdrop): Any? {
        if (ticket != null) { waiting = owner; return null }
        waiting = null
        return Any().also { ticket = it }
    }
    fun retire(owner: WatchToastBackdrop) { if (waiting === owner) waiting = null }
    fun finish(exact: Any) {
        if (ticket !== exact) return
        ticket = null
        val next = waiting; waiting = null
        next?.captureAvailable()
    }
}

@MainThread
private object WatchToastBackdropFailure {
    private var retained: AutoCloseable? = null
    fun retain(exact: AutoCloseable) {
        check(retained == null || retained === exact)
        retained = exact
    }
}

internal fun Modifier.toastBackdropSource(owner: WatchToastBackdrop?): Modifier =
    if (owner == null) this else graphicsLayer().then(ToastSourceElement(owner))
private data class ToastSourceElement(val owner: WatchToastBackdrop) : ModifierNodeElement<ToastSourceNode>() {
    override fun create() = ToastSourceNode(owner)
    override fun update(node: ToastSourceNode) { node.updateOwner(owner) }
    override fun InspectorInfo.inspectableProperties() { name = "watchToastSource" }
}
private class ToastSourceNode(var owner: WatchToastBackdrop) : Modifier.Node(), DrawModifierNode {
    private val invalidate = { invalidateDraw() }
    fun updateOwner(next: WatchToastBackdrop) {
        if (owner === next) return
        if (isAttached) owner.detachSource(invalidate)
        owner = next
        if (isAttached) owner.attachSource(invalidate)
    }
    override fun onAttach() { owner.attachSource(invalidate) }
    override fun onDetach() { owner.detachSource(invalidate) }
    override fun ContentDrawScope.draw() { owner.drawSource(this) }
}
internal fun Modifier.toastFrameProvider(owner: WatchToastBackdrop?): Modifier =
    if (owner == null) this else then(ToastProviderElement(owner))
private data class ToastProviderElement(val owner: WatchToastBackdrop) : ModifierNodeElement<ToastProviderNode>() {
    override fun create() = ToastProviderNode(owner)
    override fun update(node: ToastProviderNode) { node.owner = owner }
    override fun InspectorInfo.inspectableProperties() { name = "watchToastFrameHold" }
}
private class ToastProviderNode(var owner: WatchToastBackdrop) : Modifier.Node(), DrawModifierNode {
    override fun ContentDrawScope.draw() { drawContent(); owner.noteFrameProvider() }
}
internal fun Modifier.toastBackdropOverlay(owner: WatchToastBackdrop?, visual: () -> WatchToastVisual): Modifier =
    if (owner == null) this else then(ToastOverlayElement(owner, visual))
private data class ToastOverlayElement(val owner: WatchToastBackdrop, val visual: () -> WatchToastVisual) :
    ModifierNodeElement<ToastOverlayNode>() {
    override fun create() = ToastOverlayNode(owner, visual)
    override fun update(node: ToastOverlayNode) { node.update(owner, visual) }
    override fun InspectorInfo.inspectableProperties() { name = "watchToastBackdrop" }
}
private class ToastOverlayNode(var owner: WatchToastBackdrop, var visual: () -> WatchToastVisual) : Modifier.Node(), DrawModifierNode {
    private val invalidate = { invalidateDraw() }
    fun update(next: WatchToastBackdrop, frame: () -> WatchToastVisual) {
        if (owner !== next) {
            if (isAttached) owner.detachOverlay(invalidate)
            owner = next
            if (isAttached) owner.attachOverlay(invalidate)
        }
        visual = frame
    }
    override fun onAttach() { owner.attachOverlay(invalidate) }
    override fun onDetach() { owner.detachOverlay(invalidate) }
    override fun ContentDrawScope.draw() {
        val blurred = owner.drawOverlay(this, visual())
        drawContent()
        if (!blurred) owner.didDrawStatic()
    }
}

internal fun Modifier.toastSceneStatic(host: WatchHeaderBackdropHost?): Modifier =
    if (host == null) this else then(ToastStaticElement(host))
private data class ToastStaticElement(val host: WatchHeaderBackdropHost) : ModifierNodeElement<ToastStaticNode>() {
    override fun create() = ToastStaticNode(host)
    override fun update(node: ToastStaticNode) { node.host = host }
    override fun InspectorInfo.inspectableProperties() { name = "watchToastRetiredFrame" }
}
private class ToastStaticNode(var host: WatchHeaderBackdropHost) : Modifier.Node(), DrawModifierNode {
    override fun ContentDrawScope.draw() { drawContent(); host.didDrawDecorationStatic() }
}

@Composable
internal fun Modifier.watchToastBackdropChanges(): Modifier {
    val owner = LocalWatchToastSource.current ?: return this
    return then(ToastChangesElement(owner))
}
private data class ToastChangesElement(val owner: WatchToastBackdrop) : ModifierNodeElement<ToastChangesNode>() {
    override fun create() = ToastChangesNode(owner)
    override fun update(node: ToastChangesNode) { node.owner = owner }
    override fun InspectorInfo.inspectableProperties() { name = "watchToastSourceChanges" }
}
private class ToastChangesNode(var owner: WatchToastBackdrop) : Modifier.Node(), DrawModifierNode {
    override fun ContentDrawScope.draw() { drawContent(); owner.noteChildDraw() }
}

@Composable
internal fun watchToastBackdropListContent(list: WatchListState, visible: Boolean,
    content: LazyListScope.() -> Unit): LazyListScope.() -> Unit {
    val owner = LocalWatchToastSource.current
    if (visible && owner != null) LaunchedEffect(owner, list) {
        snapshotFlow {
            if (list.transforms) list.transformed.layoutInfo.visibleItems.map {
                listOf(it.key, it.index, it.offset, it.measuredHeight, it.transformedHeight)
            } else list.plain.layoutInfo.visibleItemsInfo.map { listOf(it.key, it.index, it.offset, it.size) }
        }.distinctUntilChanged().collect { owner.noteLayout() }
    }
    // 行绘制通知沿同一页头包装传递，不再添加第二个条件组合层。
    return content
}

private class BitmapToastStrip(private val lease: ThemeBitmapLease, private val roi: Rect) : HeaderStrip() {
    private val image = lease.bitmap.asImageBitmap()
    override fun draw(scope: DrawScope) { with(scope) {
        translate(roi.left, roi.top) {
            drawImage(image, dstSize = IntSize(roi.width.roundToInt(), roi.height.roundToInt()), filterQuality = FilterQuality.Low)
        }
    } }
    override fun dispose() { lease.close(); lease.owner.discardUnused(lease.key) }
}
private class NativeToastStrip(private val graphics: GraphicsContext, val source: GraphicsLayer,
    private val blur: GraphicsLayer, private val output: GraphicsLayer, private val geometry: ToastGeometry) : HeaderStrip() {
    override fun draw(scope: DrawScope) { with(scope) {
        translate(geometry.roi.left, geometry.roi.top) {
            scale(1f / geometry.scale, 1f / geometry.scale, Offset.Zero) { drawLayer(output) }
        }
    } }
    override fun dispose() {
        graphics.releaseGraphicsLayer(output)
        graphics.releaseGraphicsLayer(blur)
        graphics.releaseGraphicsLayer(source)
    }
}
private data class ToastGeometry(val size: IntSize, val density: Density, val direction: LayoutDirection,
    val roi: Rect, val sampleWidth: Int, val sampleHeight: Int, val scale: Float, val radius: Int, val sigma: Float) {
    val sampleSize: IntSize get() = IntSize(sampleWidth, sampleHeight)
}

/** 一个最新 dirty 标志和一个实际 CPU 操作，不缓存 Picture 队列或启动视觉时钟。 */
@MainThread
internal class WatchToastBackdrop(
    private val host: WatchHeaderBackdropHost,
    private val io: LocalProviderIo,
    private val bitmaps: ThemeBitmapOwner,
    private val graphics: GraphicsContext,
    parent: CoroutineScope,
    private val background: Color,
    private val sigmaPx: Float,
    private val movementPx: Float,
    private val presentation: WatchToastPresentation,
    private val message: WatchToastMessage,
    val native: Boolean,
) : AutoCloseable, ProbeEdgeBackRecordedProvider {
    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    private val admittedScope = host.scope()
    private var retired = false
    private var claimed = false
    private var dirty = true
    private var insideSource = false
    private var insidePicture = false
    private var geometry: ToastGeometry? = null
    private var generation = Any()
    private var current: HeaderStrip? = null
    private var rect = Rect.Zero
    private var presented: HeaderStrip? = null
    private var presentedHold: AutoCloseable? = null
    private var sourceInvalidate: (() -> Unit)? = null
    private var overlayInvalidate: (() -> Unit)? = null
    private var actualJob: Job? = null
    private var actualTicket: Any? = null
    private var idleWake: Job? = null
    private var idleTicket: Any? = null
    private val bitmapKey = backgroundKey("toast-backdrop-v1", host.page?.route?.name.orEmpty(),
        UUID.randomUUID().toString())
    private fun active(): Boolean {
        return visibleOwner() && !WatchHeaderBackdropFailure.disabled
    }
    private fun visibleOwner(): Boolean {
        val actual = host.scope() ?: return false
        return !retired && !claimed && presentation.message === message && presentation.blurAllowedNow() && admittedScope?.matches(actual) == true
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
            if (!visibleOwner()) current?.rejected = true
            draw.drawContent()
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
                if (dirty && actualJob == null && idleWake == null && (current == null || isPresented(current))) capturePicture(draw, next)
            }
        } finally { insideSource = false }
    }

    private fun drawNativeSource(draw: ContentDrawScope, exact: ToastGeometry) {
        var frame = current as? NativeToastStrip
        if (frame == null) {
            frame = nativeStrip(draw, exact) ?: run { draw.drawContent(); return }
            publish(frame)
        } else recordNativeSource(draw, exact, frame)
        with(draw) { drawLayer(frame.source) }
    }

    private fun recordNativeSource(draw: ContentDrawScope, exact: ToastGeometry,
        captured: NativeToastStrip, initial: Boolean = false) {
        with(draw) {
            captured.source.record(size = exact.size) {
                if (insideSource && active() && (current === captured || initial && current == null) && geometry == exact) {
                    draw.drawContent()
                } else captured.rejected = true
            }
        }
    }

    private fun nativeStrip(draw: ContentDrawScope, exact: ToastGeometry): NativeToastStrip? {
        val layers = ArrayList<GraphicsLayer>(3)
        try {
            val source = graphics.createGraphicsLayer().also(layers::add)
            val blur = graphics.createGraphicsLayer().also(layers::add)
            val output = graphics.createGraphicsLayer().also(layers::add)
            val frame = NativeToastStrip(graphics, source, blur, output, exact)
            recordNativeSource(draw, exact, frame, initial = true)
            blur.clip = true
            val radius = max(0.01f, (exact.sigma - 0.5f) / 0.57735f)
            blur.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
            blur.record(exact.density, exact.direction, exact.sampleSize) {
                scale(exact.scale, exact.scale, Offset.Zero) {
                    translate(-exact.roi.left, -exact.roi.top) { drawLayer(source) }
                }
            }
            output.clip = true
            output.record(exact.density, exact.direction, exact.sampleSize) { drawLayer(blur) }
            return frame
        } catch (_: RuntimeException) {
            // 配额或渲染拒绝只使用同一Toast表面，不建立额外渲染管线。
        } catch (_: OutOfMemoryError) {
            // 本次未呈现层与仍被父层引用的旧层分别退休。
        }
        layers.asReversed().forEach { try { graphics.releaseGraphicsLayer(it) } catch (_: RuntimeException) { } }
        return null
    }

    fun setRect(next: Rect) {
        if (rect == next) return
        rect = next
        noteLayout()
    }
    private fun geometryFor(draw: DrawScope): ToastGeometry? {
        val width = draw.size.width.roundToInt()
        val height = draw.size.height.roundToInt()
        if (width <= 0 || height <= 0 || rect.isEmpty || !rect.left.isFinite() || !rect.top.isFinite() ||
            !rect.right.isFinite() || !rect.bottom.isFinite()) return null
        val support = ceil(sigmaPx * 3.0).toInt() + 3
        val roi = Rect(floor((rect.left - support).toDouble()).toFloat().coerceAtLeast(0f),
            floor((rect.top - support).toDouble()).toFloat().coerceAtLeast(0f),
            ceil((rect.right + support).toDouble()).toFloat().coerceAtMost(width.toFloat()),
            ceil((rect.bottom + support + movementPx).toDouble()).toFloat().coerceAtMost(height.toFloat()))
        if (roi.isEmpty) return null
        val scale = watchBackdropSampleScale(roi.width, roi.height, sigmaPx)
        val sw = max(1, (roi.width * scale).toInt())
        val sh = max(1, (roi.height * scale).toInt())
        if (sw.toLong() * sh > 262144L) return null
        val sigma = sigmaPx * scale
        val radius = max(1, ((sqrt(1f + 4f * sigma * sigma) - 1f) / 2f).roundToInt())
        return ToastGeometry(IntSize(width, height), Density(draw.density, draw.fontScale), draw.layoutDirection,
            roi, sw, sh, scale, radius, sigma)
    }

    private fun capturePicture(draw: ContentDrawScope, exact: ToastGeometry) {
        if (Build.VERSION.SDK_INT < 28) return
        val slot = ToastCaptureSlot.acquire(this) ?: return
        val pixels = exact.sampleWidth.toLong() * exact.sampleHeight
        val outputPixels = exact.sampleWidth.toLong() * exact.sampleHeight
        var work: ThemeBitmapReservation? = null
        var publication: ThemeBitmapReservation? = null
        val picture = try { Picture() }
        catch (_: RuntimeException) { ToastCaptureSlot.finish(slot); return }
        catch (_: OutOfMemoryError) { ToastCaptureSlot.finish(slot); return }
        var recorded = false
        var transferred = false
        try {
            work = bitmaps.reserve(pixels * 12L)
            publication = bitmaps.reserve(outputPixels * 4L)
            val canvas = picture.beginRecording(exact.sampleWidth, exact.sampleHeight)
            try {
                canvas.drawColor(background.toArgb())
                canvas.scale(exact.scale, exact.scale)
                canvas.translate(-exact.roi.left, -exact.roi.top)
                insidePicture = true
                try {
                    draw.draw(exact.density, exact.direction, Canvas(canvas),
                        Size(exact.size.width.toFloat(), exact.size.height.toFloat()), graphicsLayer = null) { draw.drawContent() }
                } finally { insidePicture = false }
            } finally { picture.endRecording() }
            recorded = true
            if (picture.requiresHardwareAcceleration() || !active()) return
            val capture = ToastPicture(picture, checkNotNull(work), checkNotNull(publication))
            work = null; publication = null
            transferred = true
            try { submit(capture, exact, generation, slot) }
            catch (failure: Throwable) {
                if (actualTicket !== slot) {
                    try { capture.close() } finally { ToastCaptureSlot.finish(slot) }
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
                try { if (work != null || publication != null || recorded) clearToastPicture(picture) }
                finally { work?.close(); publication?.close(); ToastCaptureSlot.finish(slot) }
            }
        }
    }

    private fun submit(capture: ToastPicture, exact: ToastGeometry, epoch: Any, ticket: Any) {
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
                            ToastCaptureSlot.finish(ticket)
                            if (active()) {
                                if (retryWhenIdle) wakeOnceAfterIdle() else if (dirty) sourceInvalidate?.invoke()
                            }
                        }
                    }
                }
            }
        } } catch (failure: Throwable) {
            try { capture.close() } finally { ToastCaptureSlot.finish(ticket) }
            throw failure
        }
        actualTicket = ticket
        actualJob = job
        try { job.invokeOnCompletion { if (actualTicket === ticket) { actualTicket = null; actualJob = null } } }
        catch (failure: Throwable) {
            job.cancel()
            try { capture.close() }
            finally { actualTicket = null; actualJob = null; ToastCaptureSlot.finish(ticket) }
            throw failure
        }
        if (!job.start()) {
            try { capture.close() }
            finally {
                if (actualTicket === ticket) { actualTicket = null; actualJob = null }
                ToastCaptureSlot.finish(ticket)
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

    private fun renderPicture(capture: ToastPicture, exact: ToastGeometry,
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
            signal.throwIfCanceled()
            result = Bitmap.createBitmap(pixels, 0, exact.sampleWidth, exact.sampleWidth,
                exact.sampleHeight, Bitmap.Config.ARGB_8888)
            signal.throwIfCanceled()
            val lease = bitmaps.publish(bitmapKey, checkNotNull(result), capture.publication)
            result = null
            try { return BitmapToastStrip(lease, exact.roi) }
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

    private fun isPresented(frame: HeaderStrip?): Boolean = presented === frame
    private fun didDraw(frame: HeaderStrip, hold: AutoCloseable) {
        val previous = presentedHold
        presented = frame; presentedHold = hold
        previous?.close()
        host.didDrawDecoration(this)
    }
    fun clearPresentation() {
        val previous = presentedHold
        presented = null; presentedHold = null
        previous?.close()
    }
    fun drawOverlay(draw: DrawScope, visual: WatchToastVisual): Boolean {
        val exact = current ?: return false
        if (!exact.valid || !active() || rect.isEmpty) return false
        val hold = if (!isPresented(exact)) exact.retain() else null
        try {
            with(draw) {
                val center = Offset(size.width / 2f, size.height / 2f)
                translate(center.x, center.y) {
                    scale(1f / visual.scale, 1f / visual.scale, Offset.Zero) {
                        translate(-rect.left - center.x, -rect.top - center.y - visual.offsetY) { exact.draw(this) }
                    }
                }
            }
        } catch (_: RuntimeException) {
            hold?.close(); exact.rejected = true; sourceInvalidate?.invoke()
            return false
        }
        if (!exact.valid) { hold?.close(); sourceInvalidate?.invoke(); return false }
        if (hold != null) didDraw(exact, hold) else host.didDrawDecoration(this)
        if (!native && dirty && actualJob == null && idleWake == null) sourceInvalidate?.invoke()
        return true
    }
    fun noteFrameProvider() {
        if (active()) host.drawing.noteProviderForRecording(host)
    }
    fun didDrawStatic() { host.didDrawDecorationStatic() }
    override fun pin(): ProbeEdgeBackRecordedHold? {
        val exact = presented ?: return null
        if (!exact.valid) return object : ProbeEdgeBackRecordedHold {
            override val valid = false
            override fun releaseUnadmitted() = Unit
            override fun retainAfterParentClearFailure() = Unit
            override fun close() = Unit
        }
        val hold = exact.retain()
        freezeBlur()
        val open = AtomicBoolean(true)
        return object : ProbeEdgeBackRecordedHold {
            override val valid: Boolean get() = open.get() && exact.valid
            override fun releaseUnadmitted() { resumeBlur() }
            override fun retainAfterParentClearFailure() {
                if (open.compareAndSet(true, false)) WatchToastBackdropFailure.retain(hold)
            }
            override fun close() { if (open.compareAndSet(true, false)) hold.close() }
        }
    }

    fun freezeBlur() {
        claimed = true; dirty = false
        actualJob?.cancel(); idleWake?.cancel(); idleWake = null
        ToastCaptureSlot.retire(this)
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
        ToastCaptureSlot.retire(this)
        sourceInvalidate = null; overlayInvalidate = null
        current?.close(); current = null
        scope.coroutineContext[Job]?.cancel()
    }
}

private class ToastPicture(val picture: Picture, val work: ThemeBitmapReservation,
    val publication: ThemeBitmapReservation) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try { clearToastPicture(picture) } finally { work.close(); publication.close() }
    }
}
private fun clearToastPicture(picture: Picture) {
    // 此 API 区间 Picture.close 是隐藏方法；仅在实际 raster 退出后用公开录制重置指令。
    picture.beginRecording(1, 1)
    picture.endRecording()
}
