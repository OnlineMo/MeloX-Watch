package io.github.onlinemo.meloxwatch.model

/** Navigation binds the full queue before-image without depending on duration or seek support. */
data class QueueNavigationBinding(
    val sessionId: String,
    val backendGeneration: Long,
    val generationId: String,
    val queueRevision: Long,
    val queueEntryId: String,
    val playbackOrder: Long,
    val entryCount: Long,
    val playbackCycle: Long,
) {
    init {
        require(listOf(sessionId, generationId, queueEntryId).all { it.isNotBlank() && it.length <= 128 })
        require(backendGeneration >= 0L && queueRevision >= 0L && playbackCycle >= 0L)
        require(entryCount > 0L && playbackOrder in 0L until entryCount)
    }
}

data class QueueNavigationRequest(val operationId: String, val binding: QueueNavigationBinding, val direction: Int) {
    init {
        require(operationId.isNotBlank() && operationId.length <= 128)
        require(direction == -1 || direction == 1)
    }
}

/** A receipt records actual completion; a boundary does not become a successful track change. */
data class QueueNavigationReceipt(val request: QueueNavigationRequest, val after: QueueNavigationBinding, val changed: Boolean) {
    init {
        val before = request.binding
        require(after.sessionId == before.sessionId && after.backendGeneration == before.backendGeneration &&
            after.generationId == before.generationId && after.queueRevision == before.queueRevision && after.entryCount == before.entryCount)
        require(changed == (after.queueEntryId != before.queueEntryId))
        require(changed || after == before)
        if (changed) {
            val target = if (request.direction > 0) {
                if (before.playbackOrder == before.entryCount - 1L) 0L else before.playbackOrder + 1L
            } else {
                if (before.playbackOrder == 0L) before.entryCount - 1L else before.playbackOrder - 1L
            }
            require(before.entryCount > 1L && before.playbackCycle < Long.MAX_VALUE &&
                after.playbackCycle == before.playbackCycle + 1L && after.playbackOrder == target)
        }
    }
}
