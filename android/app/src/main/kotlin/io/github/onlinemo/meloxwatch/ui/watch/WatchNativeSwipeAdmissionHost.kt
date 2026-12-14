package io.github.onlinemo.meloxwatch.ui.watch

import android.content.Context
import android.view.MotionEvent
import android.widget.FrameLayout

/** Native ancestors receive only an admission hint; Compose retains all gesture and navigation work. */
internal class WatchNativeSwipeAdmissionHost @JvmOverloads constructor(
    context: Context,
    private val hasInternalBackTarget: () -> Boolean = { true },
    private val appOwnsSwipe: () -> Boolean = { false },
) : FrameLayout(context) {
    private var protectedSequence = false

    override fun canScrollHorizontally(direction: Int): Boolean =
        hasInternalBackTarget() || super.canScrollHorizontally(direction)

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            protectedSequence = hasInternalBackTarget() || appOwnsSwipe()
            if (protectedSequence) super.requestDisallowInterceptTouchEvent(true)
        }
        return try { super.dispatchTouchEvent(event) }
        finally {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                protectedSequence = false
                super.requestDisallowInterceptTouchEvent(false)
            }
        }
    }

    /** A child may release its own drag; that cannot transfer this same sequence to window dismissal. */
    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        super.requestDisallowInterceptTouchEvent(disallowIntercept || protectedSequence)
    }
}
