package io.github.onlinemo.meloxwatch.ui.watch

import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Real ViewGroup dispatch verifies that a child's release cannot admit native dismissal mid-sequence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], manifest = Config.NONE)
class WatchNativeSwipeAdmissionHostTest {
    @Test fun internalAndOwnedRootGesturesKeepNativeInterceptionWithTheOriginalOwner() {
        val context = RuntimeEnvironment.getApplication()
        var internalTarget = true
        var ownedRoot = false
        var interceptions = 0
        var childMoves = 0
        val parent = object : FrameLayout(context) {
            override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked != MotionEvent.ACTION_MOVE) return false
                interceptions++
                return true
            }
        }
        val host = WatchNativeSwipeAdmissionHost(context, { internalTarget }, { ownedRoot })
        val child = object : View(context) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                this.parent?.requestDisallowInterceptTouchEvent(false)
                if (event.actionMasked == MotionEvent.ACTION_MOVE) childMoves++
                return true
            }
        }
        parent.addView(host, FrameLayout.LayoutParams(192, 192))
        host.addView(child, FrameLayout.LayoutParams(192, 192))
        val exact = View.MeasureSpec.makeMeasureSpec(192, View.MeasureSpec.EXACTLY)
        parent.measure(exact, exact)
        parent.layout(0, 0, 192, 192)
        fun sequence(start: Long) {
            for ((offset, action, x) in listOf(Triple(0L, MotionEvent.ACTION_DOWN, 4f),
                Triple(20L, MotionEvent.ACTION_MOVE, 120f), Triple(40L, MotionEvent.ACTION_UP, 120f))) {
                val event = MotionEvent.obtain(start, start + offset, action, x, 96f, 0)
                try { parent.dispatchTouchEvent(event) } finally { event.recycle() }
            }
        }
        assertTrue(host.canScrollHorizontally(-1))
        sequence(100L)
        assertEquals(0, interceptions)
        assertEquals(1, childMoves)
        internalTarget = false
        ownedRoot = true
        assertFalse(host.canScrollHorizontally(-1))
        sequence(200L)
        assertEquals(0, interceptions)
        assertEquals(2, childMoves)
        ownedRoot = false
        sequence(300L)
        assertEquals(1, interceptions)
        assertEquals(2, childMoves)
    }
}
