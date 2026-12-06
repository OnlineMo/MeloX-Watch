package io.github.onlinemo.meloxwatch.ui.library

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityOptionsCompat
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.ui.lyrics.library.LibraryLyricsPickerRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], manifest = Config.NONE)
class LibraryLyricsLaunchOwnerTest {
    @Test fun aLateChooserResultKeepsItsLaunchedTicketAcrossRestoreAndCannotBeAssignedToTheNewRequest() {
        val first = LibraryLyricsPickerRequest("chooser-a", TrackKey(TrackKey.LOCAL_PROVIDER, "track-a"))
        val second = LibraryLyricsPickerRequest("chooser-b", TrackKey(TrackKey.LOCAL_PROVIDER, "track-b"), export = true)
        var owner = LibraryLyricsLaunchOwner()
        var actualRequestCode = 0
        var launches = 0
        val delivered = mutableListOf<String>()
        val accepted = mutableListOf<String>()
        var current = first
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                actualRequestCode = requestCode
                launches++
            }
        }
        val launcher = registry.register("lyrics-launch-regression", ActivityResultContracts.StartActivityForResult()) {
            val launched = owner.takeResult()
            if (launched != null) {
                delivered += launched.requestId
                if (launched == current && it.resultCode == Activity.RESULT_OK) accepted += launched.requestId
            }
        }
        assertTrue(owner.reserve(first))
        launcher.launch(Intent(Intent.ACTION_OPEN_DOCUMENT))
        val saved = Bundle().also(owner::save)
        owner = LibraryLyricsLaunchOwner().also { it.restore(saved) }
        current = second
        assertFalse(owner.reserve(second))
        assertEquals(1, launches)
        assertTrue(registry.dispatchResult(actualRequestCode, Activity.RESULT_OK,
            Intent().setData(Uri.parse("content://lyrics-launch-fixture/document/first"))))
        assertEquals(listOf(first.requestId), delivered)
        assertTrue(accepted.isEmpty())
        assertTrue(owner.reserve(second))
        launcher.launch(Intent(Intent.ACTION_CREATE_DOCUMENT))
        assertTrue(registry.dispatchResult(actualRequestCode, Activity.RESULT_OK,
            Intent().setData(Uri.parse("content://lyrics-launch-fixture/document/second"))))
        assertEquals(listOf(first.requestId, second.requestId), delivered)
        assertEquals(listOf(second.requestId), accepted)
        assertEquals(2, launches)
        launcher.unregister()
    }
}
