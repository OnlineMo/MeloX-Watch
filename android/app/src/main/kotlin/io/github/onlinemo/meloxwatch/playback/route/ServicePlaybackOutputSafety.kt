package io.github.onlinemo.meloxwatch.playback.route

import android.os.Looper
import android.os.SystemClock
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 服务主 Looper 上的一份输出许可；暂停仍由原协调器取消意图、保存位置和退休准备任务。 */
internal class ServicePlaybackOutputSafety(
    private val devices: PlaybackOutputDevices,
    private val onPause: () -> Unit,
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    private val onInventoryChanged: () -> Unit = {},
) {
    private data class Confirmation(val token: String, val epoch: Any, val inventory: Map<Int, PlaybackOutputKind>?, val issuedElapsedMs: Long)

    private val mutableState = MutableStateFlow(PlaybackOutputSafetyState())
    val state = mutableState.asStateFlow()

    /** 复用已核实的实际输出与设备表，仅投影匿名类别，不触发平台读取。 */
    fun actualOutputKind(): PlaybackOutputKind {
        checkMain()
        return if (!closed && routeArmed && !routeDraining && !routeInactive && expectedOutputValid())
            lastOutput?.kind ?: PlaybackOutputKind.UNKNOWN else PlaybackOutputKind.UNKNOWN
    }
    private var backend: Any? = null
    private var epoch = Any()
    private var removal: RoutingListenerRemoval? = null
    private var removalUnconfirmed = false
    private var registered = false
    private var inventory: Map<Int, PlaybackOutputKind>? = null
    private var confirmation: Confirmation? = null
    private var permittedEpoch: Any? = null
    private var permittedInventory: Map<Int, PlaybackOutputKind>? = null
    private var lastOutput: PlaybackOutputDevice? = null
    private var preferredDeviceId: Int? = null
    private var routeArmed = false
    private var routeDraining = false
    private var routeInactive = false
    private var closed = false
    private var interrupting = false
    private var currentIssue: PlaybackOutputSafetyIssue? = null

    fun bindBackend(identity: Any?) {
        checkMain()
        if (closed) return
        epoch = Any()
        backend = identity
        registered = false
        confirmation = null
        permittedEpoch = null
        lastOutput = null
        preferredDeviceId = null
        routeArmed = false
        routeDraining = false
        routeInactive = false
        val old = removal
        removal = null
        try { old?.remove() } catch (_: RuntimeException) { removalUnconfirmed = true }
        inventory = if (identity != null) readInventory() else null
        if (identity != null && !removalUnconfirmed) {
            val boundEpoch = epoch
            try {
                removal = devices.observe { removed -> deviceChanged(boundEpoch, removed) }
                registered = true
            } catch (_: RuntimeException) {
                registered = false
                removalUnconfirmed = true
            }
        }
        publish(null)
    }

    /** 暂停保留的是已验证的预期输出；本次新读设备表与连续监听只核验该证据没有失效。 */
    fun requestPlay(): Boolean {
        checkMain()
        if (closed || backend == null) return false
        val boundEpoch = epoch
        val fresh = readInventory()
        if (closed || epoch !== boundEpoch) return false
        inventory = fresh
        if (!expectedOutputValid()) {
            lastOutput = null
            routeArmed = false
        }
        if (expectedOutputValid()) {
            permittedEpoch = epoch
            permittedInventory = fresh
            confirmation = null
            publish(null)
            return true
        }
        if (permittedEpoch === epoch && permittedInventory == fresh) return true
        permittedEpoch = null
        offer(if (registered && fresh != null) PlaybackOutputSafetyIssue.CONFIRM_OUTPUT else PlaybackOutputSafetyIssue.OBSERVATION_UNAVAILABLE)
        return false
    }

    fun confirmOutput(token: String): Boolean {
        checkMain()
        val pending = confirmation ?: return false
        if (closed || backend == null || pending.token != token || pending.epoch !== epoch) return false
        if (!confirmationLive(pending, elapsedRealtime())) {
            confirmation = null
            offer(PlaybackOutputSafetyIssue.CONFIRM_OUTPUT)
            return false
        }
        val fresh = readInventory()
        if (pending.epoch !== epoch || fresh != pending.inventory || !confirmationLive(pending, elapsedRealtime())) {
            inventory = fresh
            confirmation = null
            offer(PlaybackOutputSafetyIssue.CONFIRM_OUTPUT)
            return false
        }
        inventory = fresh
        permittedEpoch = epoch
        permittedInventory = fresh
        confirmation = null
        // 新确认允许重新选择输出；旧耳机身份不能把明确恢复立即当作再次断开。
        lastOutput = null
        routeArmed = false
        routeDraining = false
        routeInactive = false
        publish(null)
        return true
    }

    /** Refreshing a visible prompt retires its old ticket; it never permits or starts playback. */
    fun refreshPendingConfirmation(token: String) {
        checkMain()
        val pending = confirmation ?: return
        if (closed || backend == null || pending.token != token || pending.epoch !== epoch) return
        val now = elapsedRealtime()
        // Ten-second visible reads keep fresh tickets stable and renew only the aging half of the lifetime.
        if (confirmationLive(pending, now) && now - pending.issuedElapsedMs < CONFIRMATION_TTL_MS / 2L) return
        val boundEpoch = epoch
        val fresh = readInventory()
        if (closed || backend == null || epoch !== boundEpoch || confirmation !== pending) return
        inventory = fresh
        confirmation = null
        offer(if (registered && fresh != null) PlaybackOutputSafetyIssue.CONFIRM_OUTPUT
            else PlaybackOutputSafetyIssue.OBSERVATION_UNAVAILABLE)
    }

    fun userPause() {
        checkMain()
        // 发声和焦点意图由原暂停路径撤销；连续监听下的已核实输出不因暂停而丢失。
        permittedEpoch = null
        confirmation = null
        routeArmed = false
        routeDraining = false
        routeInactive = false
        if (!expectedOutputValid()) lastOutput = null
        publish(null)
    }

    /** An explicit preference change cannot borrow the previously observed output permission. */
    fun preferenceChanged(expectedDeviceId: Int? = null) {
        checkMain()
        require(expectedDeviceId == null || expectedDeviceId > 0)
        preferredDeviceId = expectedDeviceId
        permittedEpoch = null
        permittedInventory = null
        confirmation = null
        lastOutput = null
        routeArmed = false
        routeDraining = false
        routeInactive = false
        publish(null)
    }

    fun userIntentChanged() {
        checkMain()
        // 旧未确认票据不能跨选曲/seek；已确认输出许可不建立任何自动恢复意图。
        confirmation = null
        publish()
    }

    fun noisy() {
        checkMain()
        if (!closed && backend != null) interrupt(PlaybackOutputSafetyIssue.HEADPHONES_DISCONNECTED)
    }

    fun actualRouteChanged(deviceId: Int?, playing: Boolean, observationFailed: Boolean = false, endOfStreamDraining: Boolean = false,
        confirmedInactive: Boolean = false) {
        checkMain()
        if (closed || backend == null || interrupting) return
        routeDraining = playing && endOfStreamDraining && deviceId == null
        routeInactive = !playing && confirmedInactive && deviceId == null
        if (observationFailed) {
            interrupt(PlaybackOutputSafetyIssue.OBSERVATION_UNAVAILABLE)
            return
        }
        if (routeDraining) {
            // 已确认的 EOS/STOPPED 仍排尾；保留警戒，恢复播放必须重新观察真路由。
            publish()
            return
        }
        if (routeInactive) {
            // 原生 inactive 不提供输出身份；保留警戒，后续 PLAYING/null 仍须暂停。
            publish()
            return
        }
        if (!playing) {
            // 内部换窗口、焦点暂失和准备阶段不发声；其未知路由不能取消自身准备。
            routeArmed = false
            publish()
            return
        }
        val output = deviceId?.let { id -> inventory?.get(id)?.takeIf { it != PlaybackOutputKind.UNKNOWN }?.let { PlaybackOutputDevice(id, it) } }
        val preferred = preferredDeviceId
        if (preferred != null && deviceId != null && deviceId != preferred) {
            interrupt(PlaybackOutputSafetyIssue.OUTPUT_CHANGED)
            return
        }
        val previous = lastOutput
        if (previous != null &&
            (output != null && output.id != previous.id || output == null && routeArmed)) {
            interrupt(if (output == null) PlaybackOutputSafetyIssue.OBSERVATION_UNAVAILABLE else PlaybackOutputSafetyIssue.OUTPUT_CHANGED)
            return
        }
        if (output != null) {
            lastOutput = output
            routeArmed = true
        }
        publish()
    }

    fun close() {
        checkMain()
        if (closed) return
        bindBackend(null)
        closed = true
    }

    private fun deviceChanged(boundEpoch: Any, removed: List<PlaybackOutputDevice>?) {
        checkMain()
        if (closed || backend == null || boundEpoch !== epoch) return
        onInventoryChanged()
        if (removed == null) {
            inventory = null
            interrupt(PlaybackOutputSafetyIssue.OBSERVATION_UNAVAILABLE)
            return
        }
        val removedPersonal = removed.filter { it.kind != PlaybackOutputKind.SPEAKER }
        inventory = readInventory()
        val previous = lastOutput
        if (removedPersonal.any { previous == null || it.id == previous.id }) {
            interrupt(PlaybackOutputSafetyIssue.HEADPHONES_DISCONNECTED)
        } else if (inventory == null && (permittedEpoch === epoch || previous != null)) {
            interrupt(PlaybackOutputSafetyIssue.OBSERVATION_UNAVAILABLE)
        } else if (previous != null && !expectedOutputValid()) {
            interrupt(PlaybackOutputSafetyIssue.OUTPUT_CHANGED)
        } else if (confirmation != null) {
            offer(if (registered && inventory != null) PlaybackOutputSafetyIssue.CONFIRM_OUTPUT else PlaybackOutputSafetyIssue.OBSERVATION_UNAVAILABLE)
        } else publish()
    }

    private fun interrupt(issue: PlaybackOutputSafetyIssue) {
        if (interrupting) return
        permittedEpoch = null
        confirmation = null
        routeArmed = false
        routeDraining = false
        routeInactive = false
        lastOutput = null
        interrupting = true
        val result = try {
            onPause()
            issue
        } catch (_: RuntimeException) { PlaybackOutputSafetyIssue.OBSERVATION_UNAVAILABLE }
        finally { interrupting = false }
        // 回调完成后才发新确认，原暂停 hook 不会抹掉本次原因与票据。
        if (!closed && backend != null) offer(result)
    }

    private fun offer(issue: PlaybackOutputSafetyIssue) {
        val now = elapsedRealtime()
        // 重看或重复 Play 不续期；到期与单调时间倒退只能换发票据，不能复活旧确认。
        confirmation = confirmation?.takeIf {
            it.epoch === epoch && it.inventory == inventory && confirmationLive(it, now)
        } ?: Confirmation(UUID.randomUUID().toString(), epoch, inventory, now)
        publish(if (issue == PlaybackOutputSafetyIssue.CONFIRM_OUTPUT) currentIssue ?: issue else issue)
    }

    private fun readInventory(): Map<Int, PlaybackOutputKind>? = try {
        val list = devices.read()
        require(list.size <= 64 && list.all { it.id > 0 } && list.map { it.id }.distinct().size == list.size)
        list.associate { it.id to it.kind }
    } catch (_: RuntimeException) { null }

    private fun expectedOutputValid(): Boolean = registered && lastOutput?.let { inventory?.get(it.id) == it.kind } == true

    private fun confirmationLive(value: Confirmation, now: Long): Boolean =
        value.issuedElapsedMs >= 0L && now >= value.issuedElapsedMs && now - value.issuedElapsedMs < CONFIRMATION_TTL_MS

    private fun publish(issue: PlaybackOutputSafetyIssue? = currentIssue) {
        currentIssue = issue
        mutableState.value = PlaybackOutputSafetyState(issue, confirmation?.token, registered && inventory != null,
            routeArmed && !routeDraining && !routeInactive,
            expectedOutputKnown = expectedOutputValid())
    }

    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper())

    companion object { const val CONFIRMATION_TTL_MS = 30_000L }
}
