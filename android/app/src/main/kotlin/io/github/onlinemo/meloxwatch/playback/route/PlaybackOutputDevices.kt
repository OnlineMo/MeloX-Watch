package io.github.onlinemo.meloxwatch.playback.route

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler

internal enum class PlaybackOutputKind { PERSONAL, SPEAKER, UNKNOWN }

/** 设备表只解释真实后端返回的 id；已连接设备列表本身不证明当前输出。 */
internal data class PlaybackOutputDevice(val id: Int, val kind: PlaybackOutputKind)

internal interface PlaybackOutputDevices {
    fun read(): List<PlaybackOutputDevice>
    fun observe(changed: (List<PlaybackOutputDevice>?) -> Unit): RoutingListenerRemoval
}

internal class AndroidPlaybackOutputDevices(context: Context, private val handler: Handler) : PlaybackOutputDevices {
    private val audio = checkNotNull(context.getSystemService(AudioManager::class.java))

    override fun read(): List<PlaybackOutputDevice> = bounded(audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS))

    override fun observe(changed: (List<PlaybackOutputDevice>?) -> Unit): RoutingListenerRemoval {
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = changed(emptyList())
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                // 超额返回转成观测失败，由服务安全门暂停；不截断为成功的设备集合。
                val removed = try { bounded(removedDevices) } catch (_: RuntimeException) { null }
                changed(removed)
            }
        }
        try { audio.registerAudioDeviceCallback(callback, handler) }
        catch (failure: RuntimeException) {
            try { audio.unregisterAudioDeviceCallback(callback) } catch (_: RuntimeException) { }
            throw failure
        }
        return RoutingListenerRemoval { audio.unregisterAudioDeviceCallback(callback) }
    }

    private fun bounded(devices: Array<out AudioDeviceInfo>): List<PlaybackOutputDevice> {
        require(devices.size <= MAX_OUTPUT_DEVICES)
        return devices.filter { it.isSink && it.id > 0 }.map {
            PlaybackOutputDevice(it.id, when (it.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
                AudioDeviceInfo.TYPE_BLE_HEADSET -> PlaybackOutputKind.PERSONAL
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> PlaybackOutputKind.SPEAKER
                else -> PlaybackOutputKind.UNKNOWN
            })
        }
    }

    companion object { private const val MAX_OUTPUT_DEVICES = 64 }
}
