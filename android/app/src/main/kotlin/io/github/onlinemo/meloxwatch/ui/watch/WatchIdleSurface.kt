package io.github.onlinemo.meloxwatch.ui.watch

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.annotation.MainThread
import androidx.core.graphics.createBitmap
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.wear.compose.foundation.LocalReduceMotion
import kotlin.math.roundToInt

/** 仅在前台闲置边界复制一帧；正常绘制不采样，也不持有页面、字体或媒体观察者。 */
@MainThread
internal class WatchIdleViewport(private val view: View) : AutoCloseable {
    var frame by mutableStateOf<Bitmap?>(null)
        private set
    private var capturing = false
    private var scene: Any? = null
    private var generation: Any? = null
    private var wake by mutableStateOf<Any?>(null)

    fun capture(currentScene: Any?) {
        if (capturing || view.width <= 0 || view.height <= 0) return
        capturing = true
        wake = null
        var pending: Bitmap? = null
        try {
            val scale = minOf(1f, 1024f / maxOf(view.width, view.height).toFloat())
            val width = (view.width * scale).roundToInt().coerceAtLeast(1)
            val height = (view.height * scale).roundToInt().coerceAtLeast(1)
            val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
            pending = bitmap
            val canvas = Canvas(bitmap)
            canvas.scale(scale, scale)
            view.draw(canvas)
            scene = currentScene
            generation = Any()
            frame = bitmap
            pending = null
        } catch (_: RuntimeException) {
            close()
        } catch (_: OutOfMemoryError) {
            close()
        } finally {
            pending?.recycle()
            capturing = false
        }
    }

    // 已提交的位图由最后一个显示列表自然释放；唤醒不 recycle 正在被 HWUI 读取的像素。
    fun beginWake(currentScene: Any?) {
        if (frame != null && currentScene != null && scene == currentScene) wake = generation
        else close()
    }

    fun sceneChanged(currentScene: Any?) { if (frame != null && scene != currentScene) close() }

    fun pendingWake(currentScene: Any?): Any? = wake.takeIf { frame != null && scene == currentScene }

    fun visibleFrame(currentScene: Any?, active: Boolean): Bitmap? =
        frame.takeIf { scene == currentScene && (!active || pendingWake(currentScene) != null) }

    /** Only the current scene's completed live draw can retire its wake cover. */
    fun didDrawBody(token: Any, currentScene: Any?) {
        if (wake === token && generation === token && scene == currentScene) close()
    }

    override fun close() { wake = null; frame = null; scene = null; generation = null }
}

internal val LocalWatchBodyDrawn = staticCompositionLocalOf<() -> Unit> { {} }

/** Install inside the live source; replaying a retained native layer cannot acknowledge a wake. */
@Composable
internal fun Modifier.watchIdleBodyDraw(enabled: Boolean): Modifier {
    val complete = LocalWatchBodyDrawn.current
    return drawWithContent { drawContent(); if (enabled) complete() }
}

@Composable
internal fun WatchIdleSurface(state: WatchDisplayState, hardwareVisible: Boolean, viewport: WatchIdleViewport,
    currentScene: Any?) {
    if (!hardwareVisible) {
        Box(Modifier.fillMaxSize().background(Color.Black).clearAndSetSemantics { })
        return
    }
    val reduced = LocalReduceMotion.current
    val dim by animateFloatAsState(if (state == WatchDisplayState.OFF) 1f
        else if (state == WatchDisplayState.DIMMED) 0.38f else 0f,
        tween(if (reduced) 0 else 600, easing = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)), label = "watch-idle-dim")
    if (hardwareVisible) {
        val bitmap = viewport.visibleFrame(currentScene, state == WatchDisplayState.ACTIVE)
        if (bitmap != null) Image(remember(bitmap) { bitmap.asImageBitmap() }, null,
            Modifier.fillMaxSize().drawWithContent {
                if (viewport.visibleFrame(currentScene, state == WatchDisplayState.ACTIVE) === bitmap) drawContent()
            }.clearAndSetSemantics { }, contentScale = ContentScale.FillBounds)
    }
    if (dim > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim)).clearAndSetSemantics { })
}
