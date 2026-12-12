package io.github.onlinemo.meloxwatch.data.lyrics

/**
 * One application owner reserves the shared local/online 8 MiB, including parsing and validation.
 * The visible page and its worker retain the same reservation. A hidden page may transfer one
 * bounded immutable result into it; a different owner evicts that result before acquiring memory.
 * Cancelled physical work keeps its reference until cleanup ends, so another owner cannot overlap.
 * Online cache text stays on bounded disk and is parsed only inside this reservation.
 */
class LyricsMemoryOwner(private val limitBytes: Long = LyricsLimits.ACCOUNTED_BYTES) {
    init { require(limitBytes in 1L..LyricsLimits.ACCOUNTED_BYTES) }
    private val memory = Any()
    private var active: Reservation? = null

    internal class Reservation(val identity: Any, var references: Int = 0, var cached: Any? = null)

    fun acquire(identity: Any): Lease? = synchronized(memory) {
        var selected = active
        if (selected != null && selected.identity !== identity) {
            if (selected.references != 0) return@synchronized null
            selected.cached = null
            active = null
            selected = null
        }
        val reservation = selected ?: Reservation(identity).also { active = it }
        retain(reservation)
    }

    fun clearCached(identity: Any) = synchronized(memory) {
        val selected = active?.takeIf { it.identity === identity } ?: return@synchronized
        selected.cached = null
        if (selected.references == 0) active = null
    }

    private fun retain(reservation: Reservation): Lease {
        check(active === reservation && reservation.references < MAX_REFERENCES)
        reservation.references++
        return Lease(this, reservation)
    }

    class Lease internal constructor(private val owner: LyricsMemoryOwner, private val reservation: Reservation) : AutoCloseable {
        private var open = true
        val maxAccountedBytes: Long get() = owner.limitBytes

        fun retain(): Lease = synchronized(owner.memory) {
            check(open)
            owner.retain(reservation)
        }

        /** Transfer the sole cache reference to current work before validation or a cold read. */
        fun takeCached(): Any? = synchronized(owner.memory) {
            check(open && owner.active === reservation)
            reservation.cached.also { reservation.cached = null }
        }

        /** The supplied bound includes the document, translation index and validation scratch. */
        fun retainCached(value: Any, accountedBytes: Long): Boolean = synchronized(owner.memory) {
            check(open && owner.active === reservation)
            if (accountedBytes !in 1L..owner.limitBytes) return@synchronized false
            reservation.cached = value
            true
        }

        override fun close() = synchronized(owner.memory) {
            if (!open) return@synchronized
            open = false
            check(owner.active === reservation && reservation.references > 0)
            if (--reservation.references == 0 && reservation.cached == null) owner.active = null
        }
    }

    private companion object { const val MAX_REFERENCES = 32 }
}
