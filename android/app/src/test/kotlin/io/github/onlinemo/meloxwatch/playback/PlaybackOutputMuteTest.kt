package io.github.onlinemo.meloxwatch.playback

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.media3.common.util.UnstableApi
import io.github.onlinemo.meloxwatch.data.themes.AppearanceOptions
import io.github.onlinemo.meloxwatch.data.themes.AppearancePreferencesCodec
import io.github.onlinemo.meloxwatch.data.themes.AppearancePreferencesStore
import io.github.onlinemo.meloxwatch.data.themes.AppearanceSaveResult
import io.github.onlinemo.meloxwatch.data.themes.AppearanceSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackOutputMuteTest {
    @Test fun repeatedMuteAndFailedWritesRetainTheOriginalOutputLevel(): Unit = runBlocking {
        var volume = 0.35f
        var reject = false
        val writes = mutableListOf<Float>()
        val gate = PlaybackOutputMute({ volume }) { requested ->
            writes += requested
            if (reject) throw IllegalStateException("Output unavailable")
            volume = requested
        }
        gate.setMuted(true)
        gate.setMuted(true)
        assertEquals(listOf(0f), writes)
        assertEquals(0f, volume, 0f)
        reject = true
        try { gate.setMuted(false); fail("A rejected output change must propagate") }
        catch (_: IllegalStateException) { }
        reject = false
        gate.setMuted(false)
        assertEquals(0.35f, volume, 0f)

        gate.setMuted(false)
        assertEquals(listOf(0f, 0.35f, 0.35f), writes)
        reject = true
        try { gate.setMuted(true); fail("A rejected mute must propagate") }
        catch (_: IllegalStateException) { }
        reject = false
        gate.setMuted(true)
        gate.setMuted(false)
        assertEquals(0.35f, volume, 0f)

        val valid = AppearancePreferencesCodec.encode(AppearanceSettings(options = AppearanceOptions(theaterMode = true)))
        val store = object : AppearancePreferencesStore {
            override val state = MutableStateFlow(AppearancePreferencesCodec.decode(valid))
            override suspend fun read() = state.value
            override suspend fun compareAndSet(expectedRevision: Long, replacement: AppearanceOptions): AppearanceSaveResult =
                error("No preference writes are expected")
            override suspend fun recoverDefaults(expectedRecoveryToken: String): AppearanceSaveResult =
                error("No recovery writes are expected")
        }
        val observerScope = CoroutineScope(coroutineContext + Job())
        val commands = mutableListOf<Boolean>()
        val owner = ServiceAppearancePlaybackOwner(store, { mode -> commands += mode; gate.setMuted(mode); true }, observerScope)
        try {
            owner.initialize()
            owner.observe()
            assertEquals(0f, volume, 0f)
            val damaged = valid.toMutablePreferences().apply { remove(booleanPreferencesKey("theater_mode")) }
            store.state.value = AppearancePreferencesCodec.decode(damaged)
            yield()
            assertEquals(0f, volume, 0f)
            assertEquals(listOf(true, true), commands)
            store.state.value = AppearancePreferencesCodec.decode(AppearancePreferencesCodec.encode(AppearanceSettings()))
            yield()
            assertEquals(0.35f, volume, 0f)
            owner.close()
            store.state.value = AppearancePreferencesCodec.decode(valid)
            yield()
            assertEquals(0.35f, volume, 0f)
            assertEquals(listOf(true, true, false), commands)
        } finally { owner.close(); observerScope.cancel() }
    }
}
