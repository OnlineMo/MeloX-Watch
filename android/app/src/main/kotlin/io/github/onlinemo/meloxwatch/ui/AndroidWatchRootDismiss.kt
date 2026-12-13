package io.github.onlinemo.meloxwatch.ui

import android.app.Activity
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.annotation.MainThread

/**
 * Requests the system HOME role after the caller checks the exact current Visit once.
 * A successful launch is only a request; the Visit waits for real focus/lifecycle retirement.
 * Expected launch failures reject that Visit so its existing owner can restore the page.
 * HOME uses its own system task across Android watch platforms; no recents UI is opened.
 */
@MainThread
@SuppressLint("WearRecents")
internal fun requestAndroidWatchHome(activity: Activity, eligible: () -> Boolean): Boolean {
    if (!eligible()) return false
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
