package io.github.onlinemo.meloxwatch.data.local

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** 绘制保帧共享原租约，直到最后一个 pin 结束才归还原缓存预算。 */
internal class MemoryLeasePins(private val release: () -> Unit) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    private val references = AtomicInteger(1)

    fun retain(): AutoCloseable? {
        while (!closed.get()) {
            val count = references.get()
            if (count <= 0 || count == Int.MAX_VALUE) return null
            if (!references.compareAndSet(count, count + 1)) continue
            val pinClosed = AtomicBoolean(false)
            return AutoCloseable { if (pinClosed.compareAndSet(false, true)) releaseReference() }
        }
        return null
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) releaseReference()
    }

    private fun releaseReference() {
        if (references.decrementAndGet() == 0) release()
    }
}
