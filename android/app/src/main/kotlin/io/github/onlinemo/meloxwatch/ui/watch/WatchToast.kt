package io.github.onlinemo.meloxwatch.ui.watch

import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.LocalReduceMotion
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeFonts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val WATCH_TOAST_DURATION_MS = 3200L

internal class WatchToastMessage(val id: String, val text: String, val startedAt: Long,
    val acknowledge: () -> Unit)

/** 单条最新消息属于实际窗口；隐藏同步退休，内部页面切换不重启期限。 */
@MainThread
internal class WatchToastPresentation(private val canPresent: () -> Boolean,
    private val canBlur: () -> Boolean) : AutoCloseable {
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var timer: Job? = null
    private var animation: Job? = null
    private var sceneOwner: Any? = null
    private var lastVisual = WatchToastVisual(0f, 0.94f, 0f)
    var motionFrozen by mutableStateOf(false)
        private set
    private var closed = false
    private var backdrop: WatchToastBackdrop? = null
    var message by mutableStateOf<WatchToastMessage?>(null)
        private set

    fun submit(id: String, text: String, acknowledge: () -> Unit) {
        if (message?.id == id) return
        if (closed || !canPresent()) { acknowledge(); return }
        hide()
        motionFrozen = false
        lastVisual = WatchToastVisual(0f, 0.94f, 0f)
        val next = WatchToastMessage(id, text, SystemClock.uptimeMillis(), acknowledge)
        message = next
        timer = scope.launch { delay(WATCH_TOAST_DURATION_MS); if (message === next) hide() }
    }
    fun bindBackdrop(next: WatchToastBackdrop) {
        if (closed || message == null || !canPresent()) { next.close(); return }
        if (backdrop !== next) { backdrop?.close(); backdrop = next }
    }
    fun detachBackdrop(exact: WatchToastBackdrop) { if (backdrop === exact) backdrop = null }
    fun visibilityChanged() { if (!canPresent()) hide() }
    fun blurAllowedNow(): Boolean = !closed && canPresent() && canBlur()
    fun policyChanged() { if (!blurAllowedNow()) { backdrop?.close(); backdrop = null } }
    fun bindAnimation(exact: Job): AutoCloseable {
        animation?.cancel()
        animation = exact
        if (motionFrozen || closed || !canPresent()) exact.cancel()
        return AutoCloseable { if (animation === exact) animation = null }
    }
    fun presentedVisual(next: WatchToastVisual): WatchToastVisual {
        if (motionFrozen) return lastVisual
        lastVisual = next
        return next
    }
    fun bindScene(owner: Any) { sceneOwner = owner }
    fun detachScene(owner: Any) { if (sceneOwner === owner) sceneOwner = null }
    fun freezeMotion(owner: Any) {
        if (sceneOwner !== owner) return
        motionFrozen = true
        animation?.cancel(); animation = null
    }
    fun resumeMotion(exact: WatchToastMessage?, owner: Any) {
        if (!closed && sceneOwner === owner && exact != null && message === exact && canPresent()) motionFrozen = false
    }
    fun hide() {
        val previous = message
        message = null
        timer?.cancel(); timer = null
        animation?.cancel(); animation = null
        sceneOwner = null
        backdrop?.close(); backdrop = null
        previous?.acknowledge?.invoke()
    }
    override fun close() {
        if (closed) return
        closed = true
        hide()
        scope.coroutineContext[Job]?.cancel()
    }
}

internal data class WatchToastVisual(val alpha: Float, val scale: Float, val offsetY: Float)
private val ToastEasing = CubicBezierEasing(0.2f, 0.9f, 0.25f, 1f)

/** 同一窗口只运行一个可见动画；省电及减少动态保留原期限并静态呈现。 */
@Composable
internal fun rememberWatchToastVisual(presentation: WatchToastPresentation, motionAllowed: Boolean): () -> WatchToastVisual {
    val message = presentation.message
    val reduced = LocalReduceMotion.current
    val moving = motionAllowed && !reduced && !presentation.motionFrozen
    val progress = remember(presentation, message) { Animatable(0f) }
    val movement = with(LocalDensity.current) { watchSpacing(6.dp).toPx() }
    LaunchedEffect(message, moving) {
        if (message == null || !moving) return@LaunchedEffect
        val binding = presentation.bindAnimation(checkNotNull(currentCoroutineContext()[Job]))
        try {
            val elapsed = (SystemClock.uptimeMillis() - message.startedAt).coerceIn(0L, WATCH_TOAST_DURATION_MS)
            progress.snapTo(elapsed.toFloat() / WATCH_TOAST_DURATION_MS)
            if (elapsed < WATCH_TOAST_DURATION_MS) progress.animateTo(1f,
                tween((WATCH_TOAST_DURATION_MS - elapsed).toInt(), easing = LinearEasing))
        } finally { binding.close() }
    }
    return {
        presentation.presentedVisual(if (!moving) WatchToastVisual(1f, 1f, 0f) else {
            val fraction = progress.value.coerceIn(0f, 1f)
            val entrance = ToastEasing.transform((fraction / 0.08f).coerceIn(0f, 1f))
            val exit = ToastEasing.transform(((fraction - 0.88f) / 0.12f).coerceIn(0f, 1f))
            WatchToastVisual(entrance * (1f - exit), 0.94f + 0.06f * entrance, movement * (1f - entrance))
        })
    }
}

/** Toast与来源树互为兄弟，背景采样不会包含文字或再次采样自身。 */
@Composable
internal fun WatchToastScene(presentation: WatchToastPresentation, visible: Boolean, round: Boolean,
    visual: () -> WatchToastVisual, content: @Composable () -> Unit) {
    val message = presentation.message.takeIf { visible }
    val host = LocalWatchHeaderBackdropHost.current
    val backdrop = if (message == null) null else rememberWatchToastBackdrop(presentation, message)
    DisposableEffect(host, presentation, message) {
        if (message != null) host?.let { if (it.bindToastPresentation(presentation)) presentation.resumeMotion(message, it) }
        onDispose { host?.detachToastPresentation(presentation) }
    }
    var sceneSize by remember(presentation) { mutableStateOf(IntSize.Zero) }
    var toastSize by remember(presentation, message?.id) { mutableStateOf(IntSize.Zero) }
    val bottomRatio = if (round) 0.17f else 0.115f
    val bottomPx = sceneSize.width * bottomRatio
    val left = (sceneSize.width - toastSize.width) / 2f
    val top = sceneSize.height - bottomPx - toastSize.height
    val rect = Rect(left, top, left + toastSize.width, top + toastSize.height)
    DisposableEffect(backdrop) { onDispose { backdrop?.close(); backdrop?.let(presentation::detachBackdrop) } }
    androidx.compose.runtime.SideEffect { backdrop?.setRect(rect) }
    BoxWithConstraints(Modifier.fillMaxSize().onSizeChanged { sceneSize = it }
        .then(if (backdrop == null) Modifier.toastSceneStatic(host) else Modifier)) {
        val bottom = maxWidth * bottomRatio
        CompositionLocalProvider(LocalWatchToastSource provides backdrop?.takeUnless { it.native }) {
            Box(Modifier.fillMaxSize().toastBackdropSource(backdrop)) { content() }
        }
        // 页面内容保留同一组合位置，消息替换和到期不能重建列表或观察所有者。
        if (message != null) {
            val fonts = LocalWatchThemeFonts.current
            val shape = RoundedCornerShape(watchSpacing(13.dp))
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = bottom)
                .widthIn(max = maxWidth * 0.88f).onSizeChanged { toastSize = it }
                .toastFrameProvider(backdrop).graphicsLayer {
                    val frame = visual()
                    alpha = frame.alpha; scaleX = frame.scale; scaleY = frame.scale
                    translationY = frame.offsetY
                    this.shape = shape; clip = true
                }.toastBackdropOverlay(backdrop, visual)
                .background(Color(0xFF1C1C20).copy(alpha = 0.86f))
                .semantics { liveRegion = LiveRegionMode.Polite }
                .padding(horizontal = watchSpacing(11.dp), vertical = watchSpacing(6.dp))) {
                Text(message.text, color = Color.White, fontFamily = fonts.originalFamily,
                    fontWeight = fonts.originalWeight, fontSize = 11.5.sp * io.github.onlinemo.meloxwatch.ui.themes.LocalWatchAppearance.current.scale,
                    lineHeight = 15.sp * io.github.onlinemo.meloxwatch.ui.themes.LocalWatchAppearance.current.scale,
                    textAlign = TextAlign.Center)
            }
        }
    }
}
