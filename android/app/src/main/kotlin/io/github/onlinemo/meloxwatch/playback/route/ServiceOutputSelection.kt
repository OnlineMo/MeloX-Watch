package io.github.onlinemo.meloxwatch.playback.route

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock
import java.util.UUID

/** Native handles and names are bounded, local memory; their string form is deliberately redacted. */
internal class OutputSelectionDevice(val id: Int, val kind: OutputSelectionKind, val name: String, val native: Any) {
    override fun toString(): String = "<local-output-device>"
}

internal class OutputSelectionBackend(val identity: Any, val sessionId: String, val generation: Long,
    val selectable: Boolean, val actualDeviceId: Int?)

/** One snapshot authorizes one paused preference request for the same backend and device inventory. */
internal class ServiceOutputSelection(
    private val currentBackend: () -> OutputSelectionBackend?,
    private val devices: () -> List<OutputSelectionDevice>,
    private val pause: () -> Unit,
    private val submit: suspend (Any?, Any) -> Boolean,
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
) {
    private class Inventory(val backend: OutputSelectionBackend, val token: String,
        val issued: Long, val devices: List<OutputSelectionDevice>, val tokens: Map<Int, String>, val defaultToken: String, val epoch: Any)
    private var inventory: Inventory? = null
    private var preferenceOwner: Any? = null
    private var preferenceDevice: OutputSelectionDevice? = null
    private var hasPreference = false
    private var lastRequest: String? = null
    private var requesting = false
    private var deviceEpoch = Any()

    fun devicesChanged() { deviceEpoch = Any(); inventory = null }

    fun read(): OutputSelectionReply {
        val backend = currentBackend() ?: return OutputSelectionReply(issue = OutputSelectionIssue.UNAVAILABLE)
        if (requesting) return OutputSelectionReply(issue = OutputSelectionIssue.BUSY)
        val actual = readDevices() ?: return OutputSelectionReply(issue = OutputSelectionIssue.UNAVAILABLE)
        val previous = inventory
        val same = previous != null && previous.epoch === deviceEpoch && sameBackend(previous.backend, backend) && sameDevices(previous.devices, actual)
        val tokens = actual.associate { it.id to if (same) checkNotNull(previous).tokens.getValue(it.id) else token() }
        val value = Inventory(backend, token(), elapsedRealtime(), actual, tokens, if (same) checkNotNull(previous).defaultToken else token(), deviceEpoch)
        inventory = value
        if (preferenceOwner !== backend.identity) { preferenceOwner = null; preferenceDevice = null; hasPreference = false; lastRequest = null }
        val options = listOf(OutputSelectionOption(value.defaultToken, "", OutputSelectionKind.DEFAULT)) + actual.map {
            OutputSelectionOption(tokens.getValue(it.id), it.name, it.kind)
        }
        val requestedDevice = preferenceDevice
        val requested = if (!hasPreference) null else if (requestedDevice == null) value.defaultToken else
            actual.firstOrNull { sameDevices(listOf(requestedDevice), listOf(it)) }?.id?.let(tokens::get)
        return OutputSelectionReply(OutputSelectionSnapshot(backend.sessionId, backend.generation, value.token, options,
            requested, backend.actualDeviceId?.let(tokens::get), lastRequest, backend.selectable),
            issue = if (backend.selectable) null else OutputSelectionIssue.UNSUPPORTED)
    }

    suspend fun request(request: OutputSelectionRequest): OutputSelectionReply {
        if (requesting) return OutputSelectionReply(issue = OutputSelectionIssue.BUSY)
        val value = inventory ?: return OutputSelectionReply(issue = OutputSelectionIssue.STALE)
        val backend = currentBackend() ?: return OutputSelectionReply(issue = OutputSelectionIssue.UNAVAILABLE)
        if (value.epoch !== deviceEpoch || !sameBackend(value.backend, backend) || request.sessionId != backend.sessionId || request.backendGeneration != backend.generation ||
            request.inventoryToken != value.token) return OutputSelectionReply(issue = OutputSelectionIssue.STALE)
        if (!backend.selectable) return OutputSelectionReply(issue = OutputSelectionIssue.UNSUPPORTED)
        val now = elapsedRealtime()
        if (value.issued < 0L || now < value.issued || now - value.issued >= INVENTORY_TTL_MS) {
            inventory = null; return OutputSelectionReply(issue = OutputSelectionIssue.EXPIRED)
        }
        val actual = readDevices() ?: return OutputSelectionReply(issue = OutputSelectionIssue.UNAVAILABLE)
        if (!sameDevices(value.devices, actual)) { inventory = null; return OutputSelectionReply(issue = OutputSelectionIssue.STALE) }
        val device = actual.firstOrNull { value.tokens[it.id] == request.targetToken }
        if (device == null && request.targetToken != value.defaultToken) return OutputSelectionReply(issue = OutputSelectionIssue.STALE)
        requesting = true
        inventory = null
        try {
            // The existing pause also revokes focus/queue resume intent and old output permission.
            pause()
            if (value.epoch !== deviceEpoch || !sameBackend(backend, currentBackend())) return OutputSelectionReply(issue = OutputSelectionIssue.STALE)
            if (!submit(device?.native, backend.identity)) return OutputSelectionReply(issue = OutputSelectionIssue.REJECTED)
            if (value.epoch !== deviceEpoch || !sameBackend(backend, currentBackend())) return OutputSelectionReply(issue = OutputSelectionIssue.STALE)
            val after = readDevices() ?: return OutputSelectionReply(issue = OutputSelectionIssue.UNAVAILABLE)
            if (!sameDevices(actual, after)) return OutputSelectionReply(issue = OutputSelectionIssue.STALE)
            preferenceOwner = backend.identity; preferenceDevice = device; hasPreference = true; lastRequest = request.operationId
            // Preserve opaque device tokens for the mandatory completion read, without reviving the old request snapshot.
            inventory = Inventory(backend, token(), elapsedRealtime(), after, value.tokens, value.defaultToken, deviceEpoch)
            return OutputSelectionReply(submittedRequestId = request.operationId)
        } finally { requesting = false }
    }

    private fun readDevices(): List<OutputSelectionDevice>? = try {
        devices().also { list -> require(list.size <= 64 && list.all { it.id > 0 && it.kind != OutputSelectionKind.DEFAULT &&
            it.name.length <= 256 && it.name.none(Character::isISOControl) } && list.map { it.id }.distinct().size == list.size) }.sortedBy { it.id }
    } catch (_: RuntimeException) { null }
    private fun sameDevices(left: List<OutputSelectionDevice>, right: List<OutputSelectionDevice>): Boolean =
        left.size == right.size && left.zip(right).all { (a, b) -> a.id == b.id && a.kind == b.kind && a.name == b.name }
    private fun sameBackend(left: OutputSelectionBackend, right: OutputSelectionBackend?): Boolean = right != null &&
        left.identity === right.identity && left.sessionId == right.sessionId && left.generation == right.generation && right.selectable
    private fun token(): String = UUID.randomUUID().toString()
    companion object { const val INVENTORY_TTL_MS = 30_000L }
}

/** AudioManager sink inventory is distinct from the active backend's routedDevice observation. */
internal class AndroidOutputSelectionDevices(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    fun read(): List<OutputSelectionDevice> {
        val devices = checkNotNull(audio).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        require(devices.size <= 64)
        return devices.filter { it.isSink && it.id > 0 }.map { device ->
            val name = device.productName.toString().filterNot(Character::isISOControl).take(256)
            OutputSelectionDevice(device.id, when (device.type) {
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> OutputSelectionKind.SPEAKER
                AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> OutputSelectionKind.HEADPHONES
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_HEARING_AID -> OutputSelectionKind.BLUETOOTH
                AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_USB_HEADSET -> OutputSelectionKind.USB
                else -> OutputSelectionKind.OTHER
            }, name, device)
        }
    }
}
