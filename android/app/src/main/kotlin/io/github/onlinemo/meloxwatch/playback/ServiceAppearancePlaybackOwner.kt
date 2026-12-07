package io.github.onlinemo.meloxwatch.playback

import androidx.media3.common.util.UnstableApi
import io.github.onlinemo.meloxwatch.data.themes.AppearancePreferencesStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Saved theater intent follows the single service, including screen-off playback and backend changes. */
@UnstableApi
internal class ServiceAppearancePlaybackOwner(
    private val store: AppearancePreferencesStore,
    private val applyTheaterMode: (Boolean) -> Boolean,
    private val scope: CoroutineScope,
) {
    private var observer: Job? = null
    private var closed = false

    suspend fun initialize() {
        withContext(Dispatchers.IO) { store.read() }
        if (closed) throw CancellationException("Playback appearance owner retired")
        val snapshot = store.state.value
        check(snapshot.issue == null)
        val saved = checkNotNull(snapshot.settings)
        check(applyTheaterMode(saved.options.theaterMode))
    }

    fun observe() {
        if (closed || observer != null) return
        observer = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            store.state.map { if (it.issue == null) it.settings?.options?.theaterMode else null }
                .distinctUntilChanged().collect { saved ->
                // A failed read is not a new command to unmute a previously confirmed setting.
                if (!closed && saved != null) applyTheaterMode(saved)
            }
        }
    }

    fun close() {
        closed = true
        observer?.cancel()
        observer = null
    }
}
