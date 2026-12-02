package io.github.onlinemo.meloxwatch.ui.watch

import kotlin.math.abs
import kotlin.math.sqrt

/** 圆心、半径及命中位置均为当前 modifier 的局部像素坐标，不由机型或外观名称推定。 */
internal data class WatchEdgeBackCircle(val centerX: Double, val centerY: Double, val radius: Double) {
    val isValid: Boolean get() = centerX.isFinite() && centerY.isFinite() && radius.isFinite() &&
        radius > 0.0 && (radius * radius).isFinite()

    fun contains(x: Double, y: Double): Boolean {
        val dx = x - centerX
        val dy = y - centerY
        return isValid && dx * dx + dy * dy <= radius * radius
    }
}

/** 几何来自同一实际窗口；无效圆信息拒绝命中，不能静默变成矩形命中。 */
internal data class WatchEdgeBackGeometry(
    val widthPx: Double,
    val heightPx: Double,
    val edgeWidthPx: Double,
    val circle: WatchEdgeBackCircle? = null,
    val completionDistancePx: Double = widthPx * 0.3,
) {
    val isValid: Boolean get() = widthPx.isFinite() && heightPx.isFinite() && edgeWidthPx.isFinite() &&
        completionDistancePx.isFinite() && widthPx > 0.0 && heightPx > 0.0 && edgeWidthPx > 0.0 &&
        edgeWidthPx < widthPx / 2.0 && completionDistancePx > 0.0 && completionDistancePx <= widthPx &&
        circle?.isValid != false

    fun contains(x: Double, y: Double): Boolean = isValid && x.isFinite() && y.isFinite() &&
        x in 0.0..widthPx && y in 0.0..heightPx && (circle?.contains(x, y) ?: true)

    fun acceptsStart(x: Double, y: Double): Boolean {
        if (!contains(x, y)) return false
        val clip = circle ?: return x <= edgeWidthPx
        val dy = y - clip.centerY
        val left = maxOf(0.0, clip.centerX - sqrt(clip.radius * clip.radius - dy * dy))
        // 圆屏按该高度的左侧可触弧命中；顶部圆心和右半边不领取左缘返回。
        return x < clip.centerX && x >= left && x - left <= edgeWidthPx
    }
}

internal enum class WatchEdgeBackAction { WAIT, CLAIM, DRAG, COMPLETE, CANCEL }

/** A clickable may consume the initial DOWN candidate; consumed movement still belongs to its owner. */
internal fun watchEdgeBackFinalAvailable(consumed: Boolean, firstDown: Boolean, pressed: Boolean,
    previousPressed: Boolean): Boolean = !consumed || firstDown && pressed && !previousPressed

/** 一份首触点只参与一次仲裁；取消和完成均终结资格，up 的位置跳变不能补领完成。 */
internal class WatchEdgeBackPointerPolicy(
    private val geometry: WatchEdgeBackGeometry,
    private val slopPx: Double,
    private val downX: Double,
    private val downY: Double,
) {
    private val valid = slopPx.isFinite() && slopPx >= 0.0 &&
        slopPx < geometry.completionDistancePx && geometry.acceptsStart(downX, downY)
    private var claimed = false
    private var finished = false
    private var lastPressedDistance = 0.0
    var normalRelease: Boolean = false
        private set
    val distancePx: Double get() = if (valid) lastPressedDistance.coerceIn(0.0, geometry.widthPx) else 0.0

    fun update(
        x: Double,
        y: Double,
        pressed: Boolean,
        consumed: Boolean = false,
        anotherPointer: Boolean = false,
    ): WatchEdgeBackAction {
        if (finished) return WatchEdgeBackAction.WAIT
        if (!valid || !geometry.contains(x, y) || consumed || anotherPointer) return cancel()
        val horizontal = x - downX
        val vertical = abs(y - downY)
        if (claimed) {
            if (!pressed) {
                finished = true
                normalRelease = true
                val heldDistance = lastPressedDistance
                // A release may retreat, but its position jump cannot extend the held visual drag.
                lastPressedDistance = minOf(heldDistance, horizontal.coerceAtLeast(0.0))
                return if (heldDistance >= geometry.completionDistancePx &&
                    horizontal >= geometry.completionDistancePx) WatchEdgeBackAction.COMPLETE else WatchEdgeBackAction.CANCEL
            }
            lastPressedDistance = horizontal.coerceAtLeast(0.0)
            return WatchEdgeBackAction.DRAG
        }
        if (!pressed) return cancel()
        val horizontalDistance = abs(horizontal)
        if (vertical > slopPx && vertical >= horizontalDistance) return cancel()
        if (horizontalDistance > slopPx && horizontalDistance > vertical) {
            if (horizontal <= 0.0) return cancel()
            claimed = true
            lastPressedDistance = horizontal
            return WatchEdgeBackAction.CLAIM
        }
        return WatchEdgeBackAction.WAIT
    }

    fun cancel(): WatchEdgeBackAction {
        if (finished) return WatchEdgeBackAction.WAIT
        finished = true
        return WatchEdgeBackAction.CANCEL
    }
}
