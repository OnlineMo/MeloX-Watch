package io.github.onlinemo.meloxwatch.ui.library

import android.os.Bundle
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.ui.lyrics.library.LibraryLyricsPickerRequest

/** 一份未返回的系统选择器只保留其实际启动票据，当前歌词请求不能替换它。 */
internal class LibraryLyricsLaunchOwner {
    private var launched: LibraryLyricsPickerRequest? = null

    fun reserve(request: LibraryLyricsPickerRequest): Boolean {
        if (launched != null) return false
        launched = request
        return true
    }
    fun takeResult(): LibraryLyricsPickerRequest? = launched.also { launched = null }
    fun launchFailed(requestId: String) { if (launched?.requestId == requestId) launched = null }
    fun save(out: Bundle) {
        launched?.let { request -> out.putBundle(STATE_KEY, Bundle().apply {
            putString("request", request.requestId)
            putString("track", request.trackKey.trackId)
            putBoolean("export", request.export)
        }) }
    }
    fun restore(saved: Bundle?) {
        val ticket = saved?.getBundle(STATE_KEY) ?: return
        val request = ticket.getString("request")?.takeIf { it.length in 1..128 && it.isNotBlank() } ?: return
        val track = ticket.getString("track")?.takeIf { it.length in 1..128 && it.isNotBlank() } ?: return
        launched = LibraryLyricsPickerRequest(request, TrackKey(TrackKey.LOCAL_PROVIDER, track), ticket.getBoolean("export"))
    }
    private companion object { const val STATE_KEY = "melox-library-lyrics-launch-v1" }
}
