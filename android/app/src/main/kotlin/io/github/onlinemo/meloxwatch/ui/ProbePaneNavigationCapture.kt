package io.github.onlinemo.meloxwatch.ui

/** Keys describe logical panes; visit tokens distinguish reopening from an old callback. */
internal data class ProbePaneVisit(val key: Any, val token: Any)

internal interface ProbePaneNavigationCapture {
    /** Only explicit entry can defer while the actual source pane is still visible. */
    fun beforeEnter(from: ProbePaneVisit, target: ProbePaneVisit, parentKey: Any,
        onRejected: () -> Unit = {}, resume: () -> Unit): Boolean

    /** The model calls this after an actual return, never for a cancelled or rejected action. */
    fun returned(from: ProbePaneVisit, target: ProbePaneVisit)
}
