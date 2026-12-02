package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext

/**
 * begin 在第一次 consume 前同步领取唯一外部 token、置 busy 并退休原 selection。
 * isCurrent 核对原 route/Window/Activity/selection 身份，不读取被 begin 退休的 PageBinding。
 * cancel/complete 各自同步结清传入的精确 token；只有 complete 可调用现有返回 dispatcher。
 * begin 拒绝或抛错须自行撤回未交付的 token；所有回调均在当前 UI 线程调用。
 * settle 只接正常 UP，true 表示原 token 由视觉收尾持有；取消事件继续直接 cancel。
 */
internal class WatchEdgeBackCallbacks(
    val begin: () -> Any?,
    val isCurrent: (Any) -> Boolean,
    val cancel: (Any) -> Unit,
    val complete: (Any) -> Unit,
    val drag: (Any, Double) -> Unit = { _, _ -> },
    val settle: ((Any, Boolean, () -> Boolean) -> Boolean)? = null,
)

/**
 * 仅识别当前 surface 的返回意图，不挂前页、不建导航栈或第二份 busy 状态。
 * epoch 是 route/Window/selection 身份；不能传 begin 主动更换的 selection.currentEpoch。
 * enabled 控制范围准入，idle busy 由 begin 检查，不能由本次 token 的 busy 将 enabled 置假。
 */
@Composable
internal fun Modifier.watchEdgeBackInput(
    enabled: Boolean,
    epoch: Any?,
    geometry: WatchEdgeBackGeometry?,
    callbacks: WatchEdgeBackCallbacks,
): Modifier {
    val currentEnabled by rememberUpdatedState(enabled)
    val currentEpoch by rememberUpdatedState(epoch)
    val currentGeometry by rememberUpdatedState(geometry)
    val currentCallbacks by rememberUpdatedState(callbacks)
    return pointerInput(enabled, epoch, geometry) {
        if (!enabled || epoch == null || geometry == null) return@pointerInput
        val pointerJob = currentCoroutineContext()[Job]
        awaitEachGesture {
            awaitWatchEdgeBackGesture(geometry,
                eligible = { pointerJob?.isActive != false && currentEnabled && currentEpoch === epoch && currentGeometry == geometry },
                currentCallbacks = { currentCallbacks })
        }
    }
}

/** 首触点捕获回调及几何；替换后的回调不能接管已开始的 pointer sequence。 */
internal suspend fun AwaitPointerEventScope.awaitWatchEdgeBackGesture(
    geometry: WatchEdgeBackGeometry,
    eligible: () -> Boolean,
    currentCallbacks: () -> WatchEdgeBackCallbacks,
) {
    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    val gestureSize = size
    if (!eligible() || down.isConsumed || currentEvent.changes.size != 1 ||
        geometry.widthPx != gestureSize.width.toDouble() || geometry.heightPx != gestureSize.height.toDouble() ||
        !geometry.acceptsStart(down.position.x.toDouble(), down.position.y.toDouble())) return
    val policy = WatchEdgeBackPointerPolicy(geometry, viewConfiguration.touchSlop.toDouble(),
        down.position.x.toDouble(), down.position.y.toDouble())
    val handlers = currentCallbacks()
    var owner: Any? = null
    try {
        // DOWN 的 Main 消费只是点击候选；后续位置消费才表明控件已接管运动。
        if (!awaitUnconsumedEdgeBackEvent(down.id, gestureSize, eligible, firstDown = true)) return
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            val captured = owner
            if (!eligible() || size != gestureSize || captured != null && !handlers.isCurrent(captured) ||
                !change.pressed && !change.previousPressed) break
            when (policy.update(change.position.x.toDouble(), change.position.y.toDouble(), change.pressed,
                change.isConsumed, event.changes.size != 1)) {
                WatchEdgeBackAction.WAIT -> if (!awaitUnconsumedEdgeBackEvent(down.id, gestureSize, eligible)) break
                WatchEdgeBackAction.CLAIM -> {
                    // 子级 slider、滚动和已触发长按先处理 Main；未消费的同帧 Final 才领取返回。
                    if (!awaitUnconsumedEdgeBackEvent(down.id, gestureSize, eligible)) break
                    val claimChange = currentEvent.changes.single()
                    val admitted = handlers.begin() ?: break
                    owner = admitted
                    // begin 可能同步重入导航；必须先完成原资源退休并仍持有资格，再消费。
                    if (!eligible() || !handlers.isCurrent(admitted)) break
                    handlers.drag(admitted, policy.distancePx)
                    if (!eligible() || !handlers.isCurrent(admitted)) break
                    claimChange.consume()
                }
                WatchEdgeBackAction.DRAG -> {
                    if (captured == null) break
                    handlers.drag(captured, policy.distancePx)
                    if (!eligible() || !handlers.isCurrent(captured)) break
                    change.consume()
                }
                WatchEdgeBackAction.COMPLETE -> {
                    if (captured == null) break
                    handlers.drag(captured, policy.distancePx)
                    if (!eligible() || !handlers.isCurrent(captured)) break
                    change.consume()
                    val settle = handlers.settle
                    if (settle != null) {
                        if (settle(captured, true, eligible)) owner = null
                    } else {
                        owner = null
                        handlers.complete(captured)
                    }
                    break
                }
                WatchEdgeBackAction.CANCEL -> {
                    if (captured != null && policy.normalRelease) {
                        handlers.drag(captured, policy.distancePx)
                        if (!eligible() || !handlers.isCurrent(captured)) break
                        change.consume()
                        if (handlers.settle?.invoke(captured, false, eligible) == true) owner = null
                    }
                    break
                }
            }
        }
    } finally {
        // scope 取消、失焦/隐藏、几何和 owner 换代只能退休旧 token，不能转成完成。
        owner?.let(handlers.cancel)
    }
}

private suspend fun AwaitPointerEventScope.awaitUnconsumedEdgeBackEvent(
    pointerId: PointerId,
    gestureSize: IntSize,
    eligible: () -> Boolean,
    firstDown: Boolean = false,
): Boolean {
    val event = awaitPointerEvent(PointerEventPass.Final)
    val change = event.changes.singleOrNull() ?: return false
    return eligible() && size == gestureSize && change.id == pointerId &&
        watchEdgeBackFinalAvailable(change.isConsumed, firstDown, change.pressed, change.previousPressed)
}
