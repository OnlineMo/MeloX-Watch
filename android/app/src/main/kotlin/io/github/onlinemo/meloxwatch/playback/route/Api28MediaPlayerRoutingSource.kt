package io.github.onlinemo.meloxwatch.playback.route

import android.media.AudioRouting
import android.media.AudioDeviceInfo
import android.media.MediaPlayer
import android.os.Handler
import androidx.annotation.RequiresApi

/** The API 28 call path is separate so API 26/27 never invoke MediaPlayer AudioRouting methods. */
@RequiresApi(28)
internal object Api28MediaPlayerPreferredOutput {
    fun set(player: MediaPlayer, device: AudioDeviceInfo?): Boolean = player.setPreferredDevice(device)
}

/** API 26/27 的调用路径不加载 MediaPlayer AudioRouting 操作。 */
@RequiresApi(28)
internal class Api28MediaPlayerRoutingSource(
    private val player: MediaPlayer,
    private val handler: Handler,
    private val stillCurrent: () -> Boolean,
) : ActualRoutingSource {
    override val objectIdentity: Any get() = player

    override fun playingDeviceId(): Int? = readRouting().deviceId

    override fun readRouting(): ActualRoutingRead {
        if (!stillCurrent()) return ActualRoutingRead()
        if (!player.isPlaying) return readInactive()
        val device = player.routedDevice
        if (!stillCurrent()) return ActualRoutingRead()
        if (!player.isPlaying) return readInactive()
        if (!stillCurrent()) return ActualRoutingRead()
        return ActualRoutingRead(device?.takeIf { it.isSink }?.id?.takeIf { it > 0 })
    }

    private fun readInactive(): ActualRoutingRead {
        // 原生完成先于主线程 completion；只确认此刻未发声，不猜 EOS 或改队列意图。
        val inactive = stillCurrent() && !player.isPlaying && stillCurrent()
        return ActualRoutingRead(confirmedInactive = inactive)
    }

    override fun addRoutingListener(changed: () -> Unit): RoutingListenerRemoval {
        val listener = AudioRouting.OnRoutingChangedListener { router -> if (router === player) changed() }
        try { player.addOnRoutingChangedListener(listener, handler) }
        catch (failure: RuntimeException) {
            try { player.removeOnRoutingChangedListener(listener) }
            catch (_: RuntimeException) { }
            throw failure
        }
        return RoutingListenerRemoval { player.removeOnRoutingChangedListener(listener) }
    }
}
