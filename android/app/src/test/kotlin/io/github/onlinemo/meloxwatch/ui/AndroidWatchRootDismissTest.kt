package io.github.onlinemo.meloxwatch.ui

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [26], manifest = Config.NONE)
class AndroidWatchRootDismissTest {
    class RecordingActivity : Activity() {
        var launches = 0
        var requested: Intent? = null
        var launchFailure: RuntimeException? = null
        var backgroundRequests = 0
        var backgroundAllowed: Boolean? = null
        var backgroundResult = false
        var backgroundFailure: RuntimeException? = null

        override fun moveTaskToBack(nonRoot: Boolean): Boolean {
            backgroundRequests++
            backgroundAllowed = nonRoot
            backgroundFailure?.let { throw it }
            return backgroundResult
        }

        override fun startActivity(intent: Intent) {
            launches++
            launchFailure?.let { throw it }
            requested = intent
        }
    }

    private fun activity(): RecordingActivity =
        Robolectric.buildActivity(RecordingActivity::class.java).create().get()

    @Test fun homeRequestUsesTheSystemRoleWithoutFinishingTheCurrentActivity() {
        val activity = activity()
        var checks = 0

        assertTrue(requestAndroidWatchHome(activity) { checks++; true })

        val intent = checkNotNull(activity.requested)
        assertEquals(1, checks)
        assertEquals(1, activity.launches)
        assertEquals(1, activity.backgroundRequests)
        assertEquals(true, activity.backgroundAllowed)
        assertEquals(Intent.ACTION_MAIN, intent.action)
        assertEquals(setOf(Intent.CATEGORY_HOME), intent.categories)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, intent.flags)
        assertNull(intent.component)
        assertNull(intent.`package`)
        assertNull(intent.data)
        assertFalse(activity.isFinishing)
        val moved = this@AndroidWatchRootDismissTest.activity().apply { backgroundResult = true }
        var movedChecks = 0
        assertTrue(requestAndroidWatchHome(moved) { movedChecks++; true })
        assertEquals(1, movedChecks)
        assertEquals(1, moved.backgroundRequests)
        assertEquals(true, moved.backgroundAllowed)
        assertEquals(0, moved.launches)
        assertNull(moved.requested)
        assertFalse(moved.isFinishing)
        val deniedMove = this@AndroidWatchRootDismissTest.activity().apply { backgroundFailure = SecurityException() }
        assertTrue(requestAndroidWatchHome(deniedMove) { true })
        assertEquals(1, deniedMove.backgroundRequests)
        assertEquals(1, deniedMove.launches)
    }

    @Test fun rejectedVisitDoesNotLaunchHome() {
        val activity = activity()
        var checks = 0

        assertFalse(requestAndroidWatchHome(activity) { checks++; false })

        assertEquals(1, checks)
        assertEquals(0, activity.launches)
        assertEquals(0, activity.backgroundRequests)
        assertNull(activity.requested)
        assertFalse(activity.isFinishing)
    }

    @Test fun unavailableOrDeniedHomeReturnsRejectionForTheExistingVisitOwner() {
        for (failure in listOf(ActivityNotFoundException(), SecurityException())) {
            val activity = activity().apply { launchFailure = failure }

            assertFalse(requestAndroidWatchHome(activity) { true })

            assertEquals(1, activity.launches)
            assertEquals(1, activity.backgroundRequests)
            assertNull(activity.requested)
            assertFalse(activity.isFinishing)
        }
    }

    @Test fun unexpectedLaunchFailureRemainsVisibleToTheVisitCleanup() {
        val failure = IllegalStateException("synthetic launch failure")
        val activity = activity().apply { launchFailure = failure }

        val actual = runCatching { requestAndroidWatchHome(activity) { true } }.exceptionOrNull()

        assertSame(failure, actual)
        assertEquals(1, activity.launches)
        assertFalse(activity.isFinishing)
        val failedMove = this@AndroidWatchRootDismissTest.activity().apply { backgroundFailure = failure }
        assertSame(failure, runCatching { requestAndroidWatchHome(failedMove) { true } }.exceptionOrNull())
        assertEquals(1, failedMove.backgroundRequests)
        assertEquals(0, failedMove.launches)
    }
}
