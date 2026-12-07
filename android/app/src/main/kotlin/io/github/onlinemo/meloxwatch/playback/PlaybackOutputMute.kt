package io.github.onlinemo.meloxwatch.playback

/** A mute changes only application output, retaining the volume needed when it is lifted. */
internal class PlaybackOutputMute(private val readVolume: () -> Float, private val writeVolume: (Float) -> Unit) {
    private var savedVolume: Float? = null
    private var muted = false

    fun setMuted(value: Boolean) {
        if (value) {
            if (muted) return
            if (savedVolume == null) savedVolume = readVolume().also { require(it.isFinite() && it in 0f..1f) }
            writeVolume(0f)
            muted = true
        } else {
            savedVolume?.let(writeVolume)
            savedVolume = null
            muted = false
        }
    }
}
