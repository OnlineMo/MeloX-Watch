package io.github.onlinemo.meloxwatch.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.runtime.SideEffect
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.wear.compose.foundation.LocalReduceMotion

internal fun ProbePage.isPlaybackPager(): Boolean = this in setOf(ProbePage.QUEUE, ProbePage.PLAYBACK, ProbePage.LYRICS)

/** 三页共用一个导航身份；菜单层沿最终参考过渡，退出层只绘制而不取得页面工作所有权。 */
@Composable
internal fun ProbeNavigationTransition(
    page: ProbePage,
    presented: Boolean,
    returning: Pair<ProbePage, ProbePage>?,
    completedReturn: Pair<ProbePage, ProbePage>? = null,
    onSettled: (Boolean) -> Unit = {},
    onTransform: ((ProbePage, ProbePage, Boolean, Boolean) -> Unit)? = null,
    content: @Composable (ProbePage, Boolean) -> Unit,
) {
    ProbePaneTransition(page, presented,
        contentKey = { if (it.isPlaybackPager()) ProbePage.PLAYBACK else it },
        isReturning = { from, destination -> returning == (from to destination) || destination.isPlaybackPager() && !from.isPlaybackPager() },
        skipTransition = { from, to -> completedReturn == (from to to) },
        onSettled = onSettled, onTransform = onTransform, content = content)
}

/** 内层路由保存原状态快照；一个固定槽只给当前层工作和输入所有权。 */
@Composable
internal fun <T> ProbePaneTransition(
    target: T,
    presented: Boolean,
    contentKey: (T) -> Any,
    isReturning: (T, T) -> Boolean,
    skipTransition: (T, T) -> Boolean = { _, _ -> false },
    onSettled: (Boolean) -> Unit = {},
    onTransform: ((T, T, Boolean, Boolean) -> Unit)? = null,
    content: @Composable (T, Boolean) -> Unit,
) {
    val reduced = LocalReduceMotion.current
    val spatial = CubicBezierEasing(0.2f, 0.9f, 0.25f, 1f)
    val leaving = CubicBezierEasing(0.4f, 0.1f, 0.6f, 1f)
    val opacity = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)
    val transition = updateTransition(target, label = "watch-navigation-state")
    SideEffect { onSettled(!transition.isRunning && transition.currentState == transition.targetState) }
    transition.AnimatedContent(modifier = Modifier.fillMaxSize(),
        contentKey = contentKey,
        transitionSpec = {
            val back = isReturning(initialState, targetState)
            val instant = !presented || reduced || skipTransition(initialState, targetState)
            onTransform?.invoke(initialState, targetState, back, instant)
            // Hidden and reduced-motion frames keep the same page composition and scroll owner.
            // 已完成的同一手势已把目标绘制到终点；普通按钮返回继续采用完整过渡。
            val transform = if (instant) {
                EnterTransition.None togetherWith ExitTransition.None
            } else if (back) {
                (slideInHorizontally(tween(400, easing = spatial)) { -(it * 0.26f).toInt() } +
                    scaleIn(tween(400, easing = spatial), initialScale = 0.94f) +
                    fadeIn(tween(400, easing = spatial))) togetherWith
                    slideOutHorizontally(tween(360, easing = leaving)) { it }
            } else {
                slideInHorizontally(tween(440, easing = spatial)) { it } togetherWith
                    (slideOutHorizontally(tween(440, easing = spatial)) { -(it * 0.26f).toInt() } +
                        scaleOut(tween(440, easing = spatial), targetScale = 0.94f) +
                        fadeOut(tween(300, easing = opacity)))
            }
            transform.apply {
                targetContentZIndex = if (back) -1f else 1f
            }.using(null)
        }) { route ->
        val selected = contentKey(route) == contentKey(target)
        val active = presented && selected
        val input = if (active) Modifier else Modifier.clearAndSetSemantics { }
            .focusProperties { canFocus = false }.onPreviewKeyEvent { true }.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
        CompositionLocalProvider(io.github.onlinemo.meloxwatch.ui.watch.LocalWatchPlaybackDrawing provides
            (io.github.onlinemo.meloxwatch.ui.watch.LocalWatchPlaybackDrawing.current || presented && !selected)) {
            Box(Modifier.fillMaxSize().then(input)) { content(route, active) }
        }
    }
}
