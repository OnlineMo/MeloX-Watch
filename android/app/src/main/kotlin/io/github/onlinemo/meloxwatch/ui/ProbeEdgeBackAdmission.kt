package io.github.onlinemo.meloxwatch.ui

import androidx.annotation.MainThread
import androidx.compose.runtime.mutableStateOf

/** These identities contain no navigation history, media handle or device address. */
internal class ProbeEdgeBackScope(val route: ProbePage, val activity: Any, val source: Any, val window: Any) {
    fun matches(other: ProbeEdgeBackScope): Boolean = route == other.route && activity === other.activity &&
        source === other.source && window === other.window
}

/** One current surface visit owns retirement and restoration, including a same-frame cancellation. */
@MainThread
internal class ProbeEdgeBackAdmission(
    private val readScope: () -> ProbeEdgeBackScope?,
    private val blocked: () -> Boolean,
    private val hideUi: (Any) -> Unit,
    private val restoreUi: () -> Unit,
    private val dispatchBack: () -> Unit,
    private val releaseInput: (Any) -> Unit = {},
) : AutoCloseable {
    private class Visit(val scope: ProbeEdgeBackScope, val selection: ProbePageRuntime.SelectionBinding) {
        var dispatching = false
    }
    private val current = mutableStateOf<Visit?>(null)
    private val epoch = mutableStateOf<Any>(Any())
    private var closed = false
    val isInProgress: Boolean get() = current.value != null
    val uiEpoch: Any get() = epoch.value
    val available: Boolean get() = !closed && readScope() != null

    fun begin(selection: ProbePageRuntime.SelectionBinding): Any? {
        if (closed || current.value != null || blocked()) return null
        val scope = readScope() ?: return null
        if (!selection.selectedNow(scope.route)) return null
        val visit = Visit(scope, selection)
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
        return !closed && token === visit && visit.selection.isCurrent && visit.scope.matches(actual)
    }

    fun cancel(token: Any) {
        val visit = current.value ?: return
        if (visit !== token) return
        current.value = null
        epoch.value = Any()
        try { visit.selection.refresh() }
        finally {
            try { releaseInput(token) } finally { if (!closed) restoreUi() }
        }
    }

    fun complete(token: Any) {
        val visit = current.value ?: return
        if (visit !== token) return
        try {
            if (isCurrent(token)) {
                // Producer callbacks during dispatch must not restore UI before the dispatcher returns.
                visit.dispatching = true
                dispatchBack()
            }
        } finally {
            visit.dispatching = false
            cancel(token)
        }
    }

    fun recheck() {
        val visit = current.value ?: return
        if (!visit.dispatching && !isCurrent(visit)) cancel(visit)
    }

    override fun close() {
        if (closed) return
        closed = true
        val visit = current.value
        current.value = null
        if (visit != null) {
            epoch.value = Any()
            try { visit.selection.refresh() } finally { releaseInput(visit) }
        }
    }
}
