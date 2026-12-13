package io.github.onlinemo.meloxwatch.ui

import android.app.Activity
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.annotation.MainThread

/**
 * Requests the current task to move into the background after checking the exact current Visit once.
 * A successful request still waits for real focus/lifecycle retirement in that same Visit.
 * Expected launch failures reject that Visit so its existing owner can restore the page.
 * A rejected task move falls back to the system HOME role without naming a launcher or opening recents.
 */
@MainThread
@SuppressLint("WearRecents")
internal fun requestAndroidWatchHome(activity: Activity, eligible: () -> Boolean): Boolean {
    if (!eligible()) return false
    // Task backgrounding avoids depending on an OEM HOME resolver and preserves the playback service.
    try {
        if (activity.moveTaskToBack(true)) return true
    } catch (_: SecurityException) {
        // The system HOME role remains a supported fallback when this task cannot be moved.
    }
    val home = Intent(Intent.ACTION_MAIN).apply {
        addCategory(Intent.CATEGORY_HOME)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return try {
        activity.startActivity(home)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
