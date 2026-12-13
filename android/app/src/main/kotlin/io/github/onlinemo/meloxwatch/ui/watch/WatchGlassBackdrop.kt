package io.github.onlinemo.meloxwatch.ui.watch

import android.graphics.Bitmap
import android.os.CancellationSignal
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.LayoutCoordinates
import io.github.onlinemo.meloxwatch.data.local.LocalProviderIo
import io.github.onlinemo.meloxwatch.data.themes.BackgroundViewport
import io.github.onlinemo.meloxwatch.data.themes.ThemeBitmapLease
import io.github.onlinemo.meloxwatch.data.themes.ThemeBitmapOwner
import io.github.onlinemo.meloxwatch.data.themes.backgroundKey
import io.github.onlinemo.meloxwatch.ui.themes.PlaybackBackgroundDisplay
import io.github.onlinemo.meloxwatch.ui.themes.boxBlurRgb
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal val LocalWatchGlassBackdrop = staticCompositionLocalOf<WatchGlassBackdrop?> { null }
internal val LocalWatchGlassDim = staticCompositionLocalOf { 0f }
internal val LocalWatchGlassMotion = staticCompositionLocalOf<() -> Float> { { 0f } }

/** 仅复用已画出的静态背景；不采集封面、文字或其它前景。 */
@MainThread
internal class WatchGlassBackdrop(
    private val io: LocalProviderIo,
    private val bitmaps: ThemeBitmapOwner,
    private val scope: CoroutineScope,
    private val canPresent: () -> Boolean,
) : AutoCloseable {
    internal data class Scene(val image: ThemeBitmapLease?, val viewport: BackgroundViewport,
        val coordinates: LayoutCoordinates?, val mask: Int, val baseColor: Int, val sigmaPx: Float)
    internal class Frame(val key: String, val lease: ThemeBitmapLease) : AutoCloseable {
        val image: ImageBitmap = lease.bitmap.asImageBitmap()
        override fun close() = lease.close()
    }
    internal data class Drawing(val scene: Scene, val frame: Frame?, val retained: Boolean = false)
    private data class Request(val scene: Scene, val key: String, val width: Int, val height: Int,
        val radiusX: Int, val radiusY: Int)

    private var scene by mutableStateOf<Scene?>(null)
    private var ready by mutableStateOf<Frame?>(null)
    private var enabled by mutableStateOf(true)
    private var closed = false
    private var frozen = false
    private var generation = Any()
    private var request: Request? = null
    private var completedKey: String? = null
    private var job: Job? = null
    private var presented: Drawing? = null
    private var presentedPin: AutoCloseable? = null
    private var held by mutableStateOf<Hold?>(null)

    fun noteBackground(display: PlaybackBackgroundDisplay, readingMask: Int?,
        coordinates: LayoutCoordinates?, sigmaPx: Float) {
        if (closed || held != null || !canPresent()) return
        val viewport = display.request?.viewport ?: return
        val image = display.frame?.image?.takeIf { display.visible && readingMask != null && !it.bitmap.isRecycled }
        val next = Scene(image, viewport, coordinates,
            if (image == null) 0 else maxOf(display.darkMaskPercent, checkNotNull(readingMask)),
            display.frame?.baseColor ?: display.palette?.background ?: 0xff000000.toInt(), sigmaPx)
        if (scene == next) return
        val old = scene
        // 场景变化统一退休旧呈现；单个控件暂未拿到坐标不能撤销其它控件的同帧 pin。
        presentedPin?.close(); presentedPin = null; presented = null
        scene = next
        if (old?.image?.key != next.image?.key || old?.viewport != next.viewport || old?.sigmaPx != sigmaPx) {
            generation = Any()
            job?.cancel()
            ready?.close(); ready = null
            completedKey = null
            request = makeRequest(next)
        } else request = request?.copy(scene = next)
        schedule()
    }

    val drawing: Drawing? get() {
        held?.let { return it.drawing.copy(retained = true) }
        if (closed || !enabled) return null
        if (!canPresent()) { hide(); return null }
        val exact = scene ?: return null
        return Drawing(exact, ready?.takeIf { it.key == request?.key })
    }

    fun didDraw(drawing: Drawing) {
        if (held != null || closed || !enabled || drawing.scene != scene ||
            drawing.frame?.key != request?.key || presented == drawing) return
        val pin = drawing.frame?.lease?.retain()
        if (drawing.frame != null && pin == null) return
        val previous = presentedPin
        presented = drawing; presentedPin = pin
        previous?.close()
    }

    fun updateEnabled(value: Boolean) {
        if (closed || enabled == value) return
        enabled = value
        if (!value) {
            generation = Any(); job?.cancel(); completedKey = null
            ready?.close(); ready = null
            presentedPin?.close(); presentedPin = null; presented = null
        } else schedule()
    }

    fun freeze() {
        frozen = true
        generation = Any()
        if (job != null) completedKey = null
        job?.cancel()
    }
    fun resume() { if (!closed && held == null) { frozen = false; schedule() } }

    /** 唯一 playback provider 的现有 EdgeHold 接走已呈现 pin，不能新占 provider 槽。 */
    fun pin(): Hold? {
        freeze()
        if (held != null) return null
        val exact = presented?.takeIf { it.scene == scene && it.frame?.key == request?.key } ?: return null
        val pin = presentedPin
        if (exact.frame != null && pin == null) return null
        presentedPin = null
        return Hold(exact, pin).also { held = it }
    }

    inner class Hold internal constructor(val drawing: Drawing, private var pin: AutoCloseable?) : AutoCloseable {
        private var open = true
        val valid: Boolean get() = open && held === this && drawing.frame?.lease?.bitmap?.isRecycled != true
        fun releaseUnadmitted() {
            if (!valid || closed) return
            presented = drawing; presentedPin = pin; pin = null
            held = null; frozen = false
            schedule()
        }
        override fun close() {
            if (!open) return
            open = false
            if (held === this) held = null
            pin?.close(); pin = null
        }
    }

    fun hide() {
        frozen = false
        generation = Any(); job?.cancel()
        request = null; completedKey = null; scene = null
        ready?.close(); ready = null
        presentedPin?.close(); presentedPin = null
        presented = null
    }
    override fun close() { if (!closed) { closed = true; hide() } }

    private fun makeRequest(scene: Scene): Request? {
        val image = scene.image ?: return null
        val bitmap = image.bitmap
        if (!scene.sigmaPx.isFinite() || scene.sigmaPx <= 0f) return null
        val scale = minOf(1f, 192f / max(bitmap.width, bitmap.height))
        val width = max(1, (bitmap.width * scale).roundToInt())
        val height = max(1, (bitmap.height * scale).roundToInt())
        fun radius(sigma: Float) = max(1, ((sqrt(1f + 4f * sigma * sigma) - 1f) / 2f).roundToInt())
        val rx = radius(scene.sigmaPx * width / scene.viewport.widthPx)
        val ry = radius(scene.sigmaPx * height / scene.viewport.heightPx)
        return Request(scene, backgroundKey("watch-glass-background-v1", image.key,
            width.toString(), height.toString(), rx.toString(), ry.toString()), width, height, rx, ry)
    }

    private fun schedule() {
        val exact = request ?: return
        if (closed || !enabled || frozen || held != null || job != null || completedKey == exact.key || !canPresent()) return
        completedKey = exact.key
        if (ready?.key == exact.key) return
        val cached = try { bitmaps.acquire(exact.key) } catch (_: Exception) { return }
        if (cached != null) {
            try { ready = Frame(exact.key, cached) }
            catch (_: OutOfMemoryError) { cached.close() }
            return
        }
        val pin = exact.scene.image?.retain() ?: return
        val epoch = generation
        val retirement = io.trackReads()
        val pending = scope.launch(retirement, start = CoroutineStart.LAZY) {
            var unpublished: ThemeBitmapLease? = null
            try {
                // 音频/元数据已占用同一 IO 时只等一次；隐藏和换源仍由原 job 取消。
                if (withTimeoutOrNull(3_000) { io.awaitIdle(); true } != true || closed || !enabled ||
                    frozen || generation !== epoch || !canPresent()) return@launch
                val result = io.read(abandoned = ThemeBitmapLease::close, failed = { pin.close() }) { signal ->
                    try { render(exact, signal) } finally { pin.close() }
                }
                unpublished = result
                currentCoroutineContext().ensureActive()
                if (!closed && enabled && !frozen && generation === epoch && request?.key == exact.key && canPresent()) {
                    ready?.close(); ready = Frame(exact.key, result); unpublished = null
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* 保留原透明材质；容量拒绝不轮询或自动重试。 */ }
            catch (_: OutOfMemoryError) { /* 原缓存限额内的实际分配仍可被系统拒绝。 */ }
            finally {
                unpublished?.close()
                withContext(NonCancellable) { retirement.awaitRetired() }
                pin.close()
                job = null
                if (generation !== epoch) schedule()
            }
        }
        job = pending
        if (!pending.start()) { pin.close(); job = null }
    }

    private fun render(request: Request, signal: CancellationSignal): ThemeBitmapLease {
        val source = checkNotNull(request.scene.image).bitmap
        val count = request.width * request.height
        val work = bitmaps.reserve(source.width.toLong() * source.height * 4L + count * 8L)
        var result: Bitmap? = null
        try {
            signal.throwIfCanceled()
            val pixels = IntArray(source.width * source.height)
            source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
            val output = IntArray(count)
            val scratch = IntArray(count)
            for (y in 0 until request.height) {
                signal.throwIfCanceled()
                val sy = minOf(source.height - 1, ((y + 0.5f) * source.height / request.height).toInt())
                for (x in 0 until request.width) {
                    val sx = minOf(source.width - 1, ((x + 0.5f) * source.width / request.width).toInt())
                    output[y * request.width + x] = pixels[sy * source.width + sx]
                }
            }
            repeat(3) {
                boxBlurRgb(output, scratch, request.width, request.height, request.radiusX, true, signal)
                boxBlurRgb(scratch, output, request.width, request.height, request.radiusY, false, signal)
            }
            val publication = bitmaps.reserve(count * 4L)
            try {
                signal.throwIfCanceled()
                result = Bitmap.createBitmap(output, request.width, request.height, Bitmap.Config.ARGB_8888)
                signal.throwIfCanceled()
                val lease = bitmaps.publish(request.key, checkNotNull(result), publication)
                result = null
                return lease
            } finally { publication.close() }
        } finally { result?.recycle(); work.close() }
    }
}

/** 遮罩先变暗再提高饱和度；组合矩阵避免中途 RGB 裁饱和擦掉阅读保护。 */
internal fun watchGlassColorMatrix(mask: Int, dim: Float): ColorMatrix {
    val light = (1f - mask.coerceIn(0, 100) / 100f) * (1f - dim.coerceIn(0f, 1f))
    val saturation = 1.6f
    val red = (1f - saturation) * 0.213f
    val green = (1f - saturation) * 0.715f
    val blue = (1f - saturation) * 0.072f
    return ColorMatrix(floatArrayOf((red + saturation) * light, green * light, blue * light, 0f, 0f,
        red * light, (green + saturation) * light, blue * light, 0f, 0f,
        red * light, green * light, (blue + saturation) * light, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
}
