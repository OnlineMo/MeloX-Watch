package io.github.onlinemo.meloxwatch.playback.route

import io.github.onlinemo.meloxwatch.playback.PlaybackEngineReleaseGuard
import java.util.UUID
import java.util.concurrent.Executor

internal fun interface RoutingListenerRemoval {
    fun remove()
}

/** 只观察已归现有后端所有的对象，不负责创建、播放或释放它。 */
internal interface ActualRoutingSource {
    val objectIdentity: Any
    fun playingDeviceId(): Int?
    fun readRouting(): ActualRoutingRead = ActualRoutingRead(playingDeviceId())
    fun initializedAndStopped(): Boolean = false
    fun addRoutingListener(changed: () -> Unit): RoutingListenerRemoval
}

internal data class ActualRoutingRead(val deviceId: Int? = null, val confirmedInactive: Boolean = false)

internal data class PlaybackRouteSafetyObservation(
    val deviceId: Int?,
    val endOfStreamDraining: Boolean,
    val failed: Boolean,
    val confirmedInactive: Boolean = false,
)

internal class PlaybackAudioRoute(
    private val lease: PlaybackEngineReleaseGuard.Lease,
    private val releaseGuard: PlaybackEngineReleaseGuard,
    private val callbackExecutor: Executor,
    private val onChanged: () -> Unit = {},
) {
    internal class TrackTicket internal constructor(
        internal val owner: PlaybackAudioRoute,
        internal val lease: PlaybackEngineReleaseGuard.Lease,
        internal val sourceEpoch: Any,
    )

    private class Observation(val ticket: TrackTicket, val source: ActualRoutingSource) {
        val identity = source.objectIdentity
        var removal: RoutingListenerRemoval? = null
        var registered = false
        var removalStarted = false
    }

    private class ReadFailure(val lease: PlaybackEngineReleaseGuard.Lease, val sourceEpoch: Any, val ticket: TrackTicket)
    private data class Publication(val state: PlaybackRouteSessionState, val draining: Boolean, val inactive: Boolean, val listenerFailed: Boolean, val readFailed: Boolean,
        val pendingReadFailure: ReadFailure?)

    private val lock = Any()
    private var sourceEpoch = Any()
    private var queryEpoch = Any()
    private var currentTicket: TrackTicket? = null
    private var endOfStreamTicket: TrackTicket? = null
    private var endOfStreamDraining = false
    private var nativeInactive = false
    private var observation: Observation? = null
    private var nativeObservation: Observation? = null
    private var pendingObservation: Observation? = null
    private var playbackActive = false
    private var renderingActive = true
    private var closed = false
    private var listenerFailed = false
    private var readFailed = false
    private var pendingReadFailure: ReadFailure? = null
    private var routedDeviceId: Int? = null
    private var state = PlaybackRouteSessionState()
    private var published = Publication(state, endOfStreamDraining, nativeInactive, listenerFailed, readFailed, null)
    private var publishPending = false

    fun cachedState(): PlaybackRouteSessionState = synchronized(lock) { state }

    /** 设备身份只供同一服务安全门解释，不加入会话或持久数据。 */
    fun cachedDeviceId(): Int? = if (!leaseUsable()) null else synchronized(lock) {
        routedDeviceId.takeIf { state.known && playbackActive && renderingActive && !closed }
    }

    fun safetyObservationFailed(): Boolean = !leaseUsable() || synchronized(lock) {
        listenerFailed || readFailed || pendingReadFailureLocked() != null
    }

    /** EOS 只绑定调用前的真轨道票据；排尾不提供设备身份或恢复许可。 */
    fun beginEndOfStream() {
        synchronized(lock) {
            endOfStreamTicket = observation?.takeIf {
                currentLocked(it.ticket) && it.registered && playbackActive && renderingActive
            }?.ticket
        }
    }

    fun cancelEndOfStream() {
        synchronized(lock) {
            endOfStreamTicket = null
            if (endOfStreamDraining) retireConfidenceLocked()
        }
        publish()
    }

    /** 主线程消费前重查原生状态；缓存的排尾或 inactive 不能豁免后来的 PLAYING/null。 */
    fun readSafetyObservation(): PlaybackRouteSafetyObservation {
        val readable = synchronized(lock) {
            !listenerFailed && !readFailed && pendingReadFailureLocked() == null
        }
        if (readable) read()
        val usable = leaseUsable()
        return synchronized(lock) {
            val active = usable && !closed && playbackActive && renderingActive
            PlaybackRouteSafetyObservation(
                routedDeviceId.takeIf { active && state.known },
                active && endOfStreamDraining && endOfStreamTicket?.let { currentLocked(it) } == true,
                !usable || listenerFailed || readFailed || pendingReadFailureLocked() != null,
                active && nativeInactive,
            )
        }
    }

    /** 主线程的暂停门禁独立于播放线程；迟到的 sink.play 不能重新打开它。 */
    fun setPlaybackActive(active: Boolean) {
        synchronized(lock) {
            if (playbackActive != active) {
                playbackActive = active
                endOfStreamTicket = null
                retireConfidenceLocked()
            }
        }
        publish()
        if (active) read()
    }

    fun setRenderingActive(active: Boolean) {
        synchronized(lock) {
            if (renderingActive != active) {
                renderingActive = active
                endOfStreamTicket = null
                retireConfidenceLocked()
            }
        }
        publish()
        if (active) read()
    }

    /** 在平台分配前发票据；分配期间换来源/后端时，返回的旧对象不能恢复观察。 */
    fun beginTrack(): TrackTicket? {
        if (!leaseUsable()) {
            close()
            return null
        }
        val previous: Observation?
        val ticket: TrackTicket?
        synchronized(lock) {
            previous = observation
            observation = null
            pendingObservation = null
            endOfStreamTicket = null
            readFailed = false
            pendingReadFailure = null
            retireConfidenceLocked()
            ticket = if (closed || listenerFailed) null else TrackTicket(this, lease, sourceEpoch)
            currentTicket = ticket
        }
        remove(previous)
        publish()
        return ticket
    }

    /** 可复用的同一 AudioTrack 也换 listener 票据，拒绝旧来源已入队的回调。 */
    fun sourceChanged(keepSource: Boolean = false) {
        val previous: Observation?
        val ticket: TrackTicket?
        val sourceToKeep: ActualRoutingSource?
        synchronized(lock) {
            sourceEpoch = Any()
            endOfStreamTicket = null
            readFailed = false
            pendingReadFailure = null
            sourceToKeep = if (keepSource) observation?.source ?: pendingObservation?.source else null
            previous = observation
            observation = null
            pendingObservation = null
            retireConfidenceLocked()
            ticket = if (sourceToKeep != null && !closed && !listenerFailed) {
                TrackTicket(this, lease, sourceEpoch)
            } else null
            currentTicket = ticket
        }
        remove(previous)
        publish()
        if (ticket != null && sourceToKeep != null) observe(ticket, sourceToKeep)
    }

    fun observe(ticket: TrackTicket, source: ActualRoutingSource) {
        if (!leaseUsable()) {
            close()
            return
        }
        val candidate = Observation(ticket, source)
        val admitted = synchronized(lock) {
            if (!currentLocked(ticket) || observation != null) {
                false
            } else if (nativeObservation != null) {
                // 注册或移除未返回时只保留最新意图，不能累计未确认的原生 listener。
                pendingObservation = candidate
                false
            } else {
                observation = candidate
                nativeObservation = candidate
                pendingObservation = null
                true
            }
        }
        if (!admitted) return
        register(candidate)
        read()
    }

    private fun register(candidate: Observation) {
        val removal = try {
            candidate.source.addRoutingListener { routingChanged(candidate) }
        } catch (_: RuntimeException) {
            failListener()
            return
        }
        val accepted = synchronized(lock) {
            candidate.removal = removal
            if (observation !== candidate || nativeObservation !== candidate || !currentLocked(candidate.ticket)) {
                false
            } else {
                candidate.registered = true
                true
            }
        }
        if (!accepted) {
            remove(candidate)
        }
    }

    /** 每次提交都同步核真对象；缓存的会话身份不替代这次查询。 */
    fun read(): PlaybackRouteSessionState {
        if (!leaseUsable()) {
            close()
            return PlaybackRouteSessionState()
        }
        observePending()
        val current: Observation?
        val epoch: Any
        synchronized(lock) {
            current = observation?.takeIf {
                currentLocked(it.ticket) && it.registered && playbackActive && renderingActive
            }
            epoch = queryEpoch
            if (current == null) retireConfidenceLocked()
        }
        if (current == null) {
            publish()
            return PlaybackRouteSessionState()
        }
        var queryFailed = false
        var draining = false
        var inactive = false
        val device = try {
            val native = current.source.readRouting()
            inactive = native.confirmedInactive && native.deviceId == null
            native.deviceId?.takeIf { it > 0 }.also { device ->
                if (device == null && synchronized(lock) { endOfStreamTicket === current.ticket }) {
                    draining = current.source.initializedAndStopped()
                }
            }
        } catch (_: RuntimeException) {
            queryFailed = true
            null
        }
        if (!leaseUsable()) {
            close()
            return PlaybackRouteSessionState()
        }
        val result = synchronized(lock) {
            if (observation !== current || !currentLocked(current.ticket) ||
                !current.registered || !playbackActive || !renderingActive) {
                PlaybackRouteSessionState()
            } else if (queryFailed) {
                // 同票据的新成功读可换 queryEpoch，但不能抹掉该真对象稍后返回的故障。
                readFailed = true
                pendingReadFailure = ReadFailure(lease, sourceEpoch, current.ticket)
                retireConfidenceLocked()
                state
            } else if (queryEpoch !== epoch) {
                PlaybackRouteSessionState()
            } else if (device == null) {
                readFailed = false
                retireConfidenceLocked()
                endOfStreamDraining = draining && endOfStreamTicket === current.ticket
                nativeInactive = inactive
                state
            } else {
                readFailed = false
                endOfStreamDraining = false
                nativeInactive = false
                if (!state.known || routedDeviceId != device) {
                    queryEpoch = Any()
                    routedDeviceId = device
                    state = PlaybackRouteSessionState(UUID.randomUUID().toString(), true)
                }
                state
            }
        }
        publish()
        return result
    }

    /** 原生释放成功与否不影响退役；观察者从不释放播放器或 AudioTrack。 */
    fun close() {
        val previous = synchronized(lock) {
            closed = true
            playbackActive = false
            currentTicket = null
            endOfStreamTicket = null
            pendingObservation = null
            pendingReadFailure = null
            retireConfidenceLocked()
            observation.also { observation = null }
        }
        remove(previous)
        publish()
    }

    private fun routingChanged(candidate: Observation) {
        if (!leaseUsable()) {
            close()
            return
        }
        val admitted = synchronized(lock) {
            if (observation !== candidate || observation?.identity !== candidate.identity ||
                !currentLocked(candidate.ticket) || !candidate.registered) {
                false
            } else {
                // 同 id 通知也退役，不能把已观察到的 A→B→A 当成未改变。
                retireConfidenceLocked()
                true
            }
        }
        if (admitted) {
            publish()
            read()
        }
    }

    private fun currentLocked(ticket: TrackTicket): Boolean = !closed && !listenerFailed &&
        ticket.owner === this && ticket.lease === lease && ticket.sourceEpoch === sourceEpoch &&
        currentTicket === ticket

    private fun leaseUsable(): Boolean = releaseGuard.isRetained(lease) &&
        !releaseGuard.releaseStarted(lease) && !releaseGuard.hasUnconfirmedRelease()

    private fun retireConfidenceLocked() {
        queryEpoch = Any()
        routedDeviceId = null
        endOfStreamDraining = false
        nativeInactive = false
        state = PlaybackRouteSessionState()
    }

    private fun remove(previous: Observation?) {
        if (previous == null) return
        val removal = synchronized(lock) {
            if (nativeObservation !== previous || previous.removalStarted) null
            else previous.removal?.also { previous.removalStarted = true }
        } ?: return
        try {
            removal.remove()
        } catch (_: RuntimeException) {
            failListener()
            return
        }
        synchronized(lock) {
            if (nativeObservation === previous) nativeObservation = null
        }
    }

    private fun observePending() {
        val candidate = synchronized(lock) {
            val pending = pendingObservation
            if (pending == null || nativeObservation != null || observation != null) {
                null
            } else if (!currentLocked(pending.ticket)) {
                pendingObservation = null
                null
            } else {
                pendingObservation = null
                observation = pending
                nativeObservation = pending
                pending
            }
        }
        if (candidate != null) register(candidate)
    }

    private fun failListener() {
        synchronized(lock) {
            // 未确认移除时不在同一后端累加 listener；播放继续，绝对草稿保持不可用。
            listenerFailed = true
            currentTicket = null
            pendingObservation = null
            pendingReadFailure = null
            retireConfidenceLocked()
            observation = null
        }
        publish()
    }

    private fun publish() {
        val schedule = synchronized(lock) {
            if (publishPending || published == publicationLocked()) {
                false
            } else {
                publishPending = true
                true
            }
        }
        if (!schedule) return
        try {
            callbackExecutor.execute {
                val captured = synchronized(lock) {
                    publishPending = false
                    val current = publicationLocked()
                    if (published == current) {
                        null
                    } else {
                        published = current
                        current
                    }
                }
                try {
                    if (captured != null) {
                        // 成功读回也不能在服务读取前抹掉故障；回调返回后只确认捕获的原标记。
                        onChanged()
                        acknowledgeReadFailure(captured.pendingReadFailure)
                    }
                } catch (_: RuntimeException) {
                    // 回调未成功返回不确认故障，保留读取入口；不在播放线程循环重试。
                }
            }
        } catch (_: RuntimeException) {
            synchronized(lock) { publishPending = false }
        }
    }

    private fun pendingReadFailureLocked(): ReadFailure? = pendingReadFailure?.takeIf {
        !closed && it.lease === lease && it.sourceEpoch === sourceEpoch && it.ticket === currentTicket
    }

    private fun acknowledgeReadFailure(captured: ReadFailure?) {
        if (captured == null) return
        synchronized(lock) {
            // 新读失败会换标记，新来源会换票据；旧回调不能确认它们。
            if (pendingReadFailure === captured && pendingReadFailureLocked() === captured) pendingReadFailure = null
        }
    }

    /** 未报告故障是有界的一份身份标记；unknown 与成功读回不能吞掉它。 */
    private fun publicationLocked(): Publication = Publication(state, endOfStreamDraining, nativeInactive, listenerFailed, readFailed, pendingReadFailureLocked())
}
