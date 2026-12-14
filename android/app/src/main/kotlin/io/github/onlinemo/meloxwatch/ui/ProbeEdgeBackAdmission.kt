package io.github.onlinemo.meloxwatch.ui

import androidx.annotation.MainThread
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.mutableFloatStateOf
import io.github.onlinemo.meloxwatch.ui.watch.WatchEdgeBackGeometry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import androidx.compose.runtime.mutableStateOf

internal enum class ProbeEdgeBackDestination { PAGE_BACK, LEAVE_ROOT }

/** These identities contain no navigation history, media handle or device address. */
internal class ProbeEdgeBackScope(val route: ProbePage, val activity: Any, val source: Any, val window: Any,
    val destination: ProbeEdgeBackDestination = ProbeEdgeBackDestination.PAGE_BACK,
    val pane: ProbePaneVisit? = null) {
    fun matches(other: ProbeEdgeBackScope): Boolean = route == other.route && activity === other.activity &&
        source === other.source && window === other.window && destination == other.destination && pane == other.pane
}

/** One current surface visit owns retirement and restoration, including a same-frame cancellation. */
@MainThread
internal class ProbeEdgeBackAdmission(
    private val readScope: () -> ProbeEdgeBackScope?,
    private val blocked: () -> Boolean,
    private val hideUi: (Any) -> Unit,
    private val restoreUi: () -> Unit,
    private val dispatchBack: (Any) -> Unit,
    private val releaseInput: (Any) -> Unit = {},
    private val dispatchRoot: ((Any) -> Boolean)? = null,
    private val handoffBackScene: (ProbeStaticBackScene, ProbeEdgeBackScope) -> Boolean = { _, _ -> false },
    private val onBackCompleted: (ProbeEdgeBackScope, ProbeEdgeBackScope) -> Unit = { _, _ -> },
) : AutoCloseable {
    private class Visit(val scope: ProbeEdgeBackScope, val selection: ProbePageRuntime.SelectionBinding,
        val geometry: WatchEdgeBackGeometry?, val surface: ProbeEdgeBackSurfaceLease?,
        var backScene: ProbeStaticBackScene?) {
        var dispatching = false
        var departing = false
        var settling = false
        var settlement: Job? = null
        var releaseEligible: (() -> Boolean)? = null
    }
    private val current = mutableStateOf<Visit?>(null)
    private val displacement = mutableFloatStateOf(0f)
    private val epoch = mutableStateOf<Any>(Any())
    private var closed = false
    val isInProgress: Boolean get() = current.value != null
    val isDispatchingBack: Boolean get() = current.value?.dispatching == true
    val awaitingDeparture: Boolean get() = current.value?.departing == true
    val uiEpoch: Any get() = epoch.value
    val backScene: ProbeStaticBackScene? get() = current.value?.backScene
    val available: Boolean get() = !closed && readScope() != null
    /** A replaced source/window cannot draw a cached displacement before its recheck runs. */
    val offsetPx: Float get() {
        val visit = current.value ?: return 0f
        // Missing target pixels keep the valid front still; the same Visit still judges the
        // real drag distance and dispatches Back without exposing an invented black target.
        if (visit.surface != null && visit.scope.destination == ProbeEdgeBackDestination.PAGE_BACK && visit.backScene == null) return 0f
        return if (isCurrent(visit) && visit.backScene?.ready != false) displacement.floatValue else 0f
    }

    fun currentDrawingScope(): ProbeEdgeBackScope? = if (closed) null else readScope()

    fun onDrawingLost(surface: ProbeEdgeBackSurfaceLease) {
        val visit = current.value ?: return
        if (!visit.dispatching && !visit.departing && visit.surface === surface) cancel(visit)
    }

    fun onBackSceneLost(scene: ProbeStaticBackScene) {
        val visit = current.value ?: return
        if (!visit.dispatching && !visit.departing && visit.backScene === scene) cancel(visit)
    }

    fun begin(selection: ProbePageRuntime.SelectionBinding, geometry: WatchEdgeBackGeometry? = null,
        surface: ProbeEdgeBackSurfaceLease? = null, backScene: ProbeStaticBackScene? = null): Any? {
        if (closed || current.value != null || blocked()) return null
        if (geometry != null && (!geometry.isValid || !geometry.widthPx.toFloat().isFinite())) return null
        val scope = readScope() ?: return null
        if (!selection.selectedNow(scope.route)) return null
        if (surface != null && !surface.matches(scope, selection, geometry)) return null
        if (backScene != null && !backScene.matches(scope, selection, geometry)) return null
        val visit = Visit(scope, selection, geometry, surface, backScene)
        displacement.floatValue = 0f
        current.value = visit
        epoch.value = Any()
        try {
            try { hideUi(visit) } finally {
                if (current.value === visit) {
                    try { selection.invalidate() } finally { selection.refresh() }
                }
            }
            if (current.value !== visit) return null
            if (isCurrent(visit)) return visit
            cancel(visit)
            return null
        } catch (failure: Throwable) {
            try { cancel(visit) } catch (closing: Throwable) { failure.addSuppressed(closing) }
            throw failure
        }
    }

    fun isCurrent(token: Any): Boolean {
        val visit = current.value ?: return false
        val actual = readScope() ?: return false
        return !closed && token === visit && visit.selection.isCurrent && visit.scope.matches(actual) &&
            visit.surface?.valid != false && visit.backScene?.valid != false && visit.releaseEligible?.invoke() != false
    }

    fun drag(token: Any, distancePx: Double): Boolean {
        val visit = current.value ?: return false
        if (visit !== token || visit.settling || visit.dispatching || visit.departing) return false
        if (!writeOffset(visit, distancePx.toFloat())) {
            cancel(token)
            return false
        }
        return true
    }

    /** Only a normal pointer release transfers its exact visit to this short visual settlement. */
    fun settle(token: Any, navigate: Boolean, scope: CoroutineScope,
        eligible: () -> Boolean = { true },
        animation: suspend (Float, Float, (Float) -> Unit) -> Unit = ::animateEdgeBackOffset): Boolean {
        val visit = current.value ?: return false
        val width = visit.geometry?.widthPx?.toFloat() ?: return false
        if (visit !== token || visit.settling || visit.dispatching || visit.departing || !isCurrent(token) || !scope.isActive || !eligible()) return false
        if (visit.backScene?.ready == false) {
            // A quick release cannot expose an unrecorded target or dispatch a blind page return.
            cancel(visit)
            return true
        }
        val from = displacement.floatValue
        val target = if (navigate) width else 0f
        visit.settling = true
        visit.releaseEligible = { eligible() && scope.isActive }
        if (from == target) {
            // An already reached endpoint has no visual work to retain.
            if (navigate) complete(visit) else cancel(visit)
            return true
        }
        // UNDISPATCHED enters finally even if the composition scope was just cancelled.
        // The job cell is installed only if this same visit still owns a suspended animation.
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var releasedNormally = false
            try {
                currentCoroutineContext().ensureActive()
                animation(from, target) { value ->
                    if (!writeOffset(visit, value)) throw CancellationException("Edge back visit changed")
                }
                currentCoroutineContext().ensureActive()
                if (current.value === visit && isCurrent(visit)) {
                    releasedNormally = true
                    visit.settling = false
                    visit.settlement = null
                    if (navigate) complete(visit) else cancel(visit)
                }
            } finally {
                if (!releasedNormally) cancel(visit)
            }
        }
        if (current.value === visit && visit.settling) visit.settlement = job
        return true
    }

    fun onGeometryChanged(geometry: WatchEdgeBackGeometry?) {
        val visit = current.value ?: return
        if (!visit.dispatching && !visit.departing && visit.geometry != null && visit.geometry != geometry) cancel(visit)
    }

    private fun writeOffset(visit: Visit, value: Float): Boolean {
        val width = visit.geometry?.widthPx?.toFloat() ?: return false
        if (!value.isFinite() || current.value !== visit || visit.dispatching || !isCurrent(visit)) return false
        displacement.floatValue = value.coerceIn(0f, width)
        return true
    }

    fun cancel(token: Any) {
        val visit = current.value ?: return
        if (visit !== token) return
        current.value = null
        displacement.floatValue = 0f
        visit.settling = false
        visit.releaseEligible = null
        visit.settlement?.cancel()
        visit.settlement = null
        epoch.value = Any()
        try {
            try { visit.backScene?.close() } finally { visit.surface?.close() }
        } finally {
            try { visit.selection.refresh() }
            finally {
                try { releaseInput(token) } finally { if (!closed) restoreUi() }
            }
        }
    }

    fun complete(token: Any) {
        val visit = current.value ?: return
        if (visit !== token || visit.dispatching || visit.departing) return
        try {
            if (isCurrent(token)) {
                // Producer callbacks during dispatch must not restore UI before the dispatcher returns.
                if (visit.backScene?.ready == false) return
                visit.dispatching = true
                if (visit.scope.destination == ProbeEdgeBackDestination.LEAVE_ROOT) {
                    visit.departing = dispatchRoot?.invoke(visit) == true
                } else {
                    dispatchBack(visit)
                    val scene = visit.backScene
                    val actual = readScope()
                    // The gesture already reached its endpoint, even when no retained target can hand off.
                    if (actual != null && (actual.route != visit.scope.route || actual.pane != visit.scope.pane) &&
                        actual.activity === visit.scope.activity && actual.window === visit.scope.window) {
                        onBackCompleted(visit.scope, actual)
                    }
                    // 原 dispatcher 已成功选择父页；交接只保留同一静态图，不重发导航或恢复旧页面。
                    if (scene != null && actual != null && handoffBackScene(scene, actual)) visit.backScene = null
                }
            }
        } finally {
            visit.dispatching = false
            if (visit.departing) recheck() else cancel(token)
        }
    }

    fun recheck() {
        val visit = current.value ?: return
        if (visit.dispatching) return
        if (visit.departing) {
            // Request submission is not lifecycle acknowledgement. A changed media/source can
            // revoke the drawing, but cannot reopen input before the Window actually leaves.
            if (readScope() == null) cancel(visit)
        } else if (!isCurrent(visit)) cancel(visit)
    }

    override fun close() {
        if (closed) return
        closed = true
        val visit = current.value
        current.value = null
        displacement.floatValue = 0f
        visit?.settling = false
        visit?.releaseEligible = null
        visit?.settlement?.cancel()
        visit?.settlement = null
        if (visit != null) {
            epoch.value = Any()
            try {
                try { visit.backScene?.close() } finally { visit.surface?.close() }
            } finally {
                try { visit.selection.refresh() } finally { releaseInput(visit) }
            }
        }
    }
}

/** Public Compose animation uses the owning composition's frame clock and system motion scale. */
private suspend fun animateEdgeBackOffset(from: Float, to: Float, frame: (Float) -> Unit) {
    animate(initialValue = from, targetValue = to,
        animationSpec = tween(durationMillis = 300, easing = CubicBezierEasing(0.2f, 0.9f, 0.25f, 1f))) { value, _ ->
        frame(value)
    }
}
