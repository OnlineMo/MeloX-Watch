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
        assertEquals(Intent.ACTION_MAIN, intent.action)
        assertEquals(setOf(Intent.CATEGORY_HOME), intent.categories)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, intent.flags)
        assertNull(intent.component)
        assertNull(intent.`package`)
        assertNull(intent.data)
        assertFalse(activity.isFinishing)
    }

    @Test fun rejectedVisitDoesNotLaunchHome() {
        val activity = activity()
        var checks = 0

        assertFalse(requestAndroidWatchHome(activity) { checks++; false })

        assertEquals(1, checks)
        assertEquals(0, activity.launches)
        assertNull(activity.requested)
        assertFalse(activity.isFinishing)
    }

    @Test fun unavailableOrDeniedHomeReturnsRejectionForTheExistingVisitOwner() {
        for (failure in listOf(ActivityNotFoundException(), SecurityException())) {
            val activity = activity().apply { launchFailure = failure }

            assertFalse(requestAndroidWatchHome(activity) { true })

            assertEquals(1, activity.launches)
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
    }
}
