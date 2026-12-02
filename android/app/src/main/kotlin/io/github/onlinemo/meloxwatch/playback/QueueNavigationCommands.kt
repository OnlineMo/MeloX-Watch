package io.github.onlinemo.meloxwatch.playback

import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.SessionCommand
import io.github.onlinemo.meloxwatch.model.QueueNavigationBinding
import io.github.onlinemo.meloxwatch.model.QueueNavigationReceipt
import io.github.onlinemo.meloxwatch.model.QueueNavigationRequest

/** Same-UID navigation has its own strict protocol; legacy seek and portable fields stay intact. */
@androidx.annotation.OptIn(UnstableApi::class)
object QueueNavigationCommands {
    private const val PREFIX = "io.github.onlinemo.meloxwatch."
    val read = SessionCommand(PREFIX + "READ_NAVIGATION", Bundle.EMPTY)
    val navigate = SessionCommand(PREFIX + "NAVIGATE_QUEUE", Bundle.EMPTY)
    private const val SCHEMA = "schema"
    private const val SESSION = "session"
    private const val BACKEND = "backend_generation"
    private const val GENERATION = "generation"
    private const val REVISION = "revision"
    private const val ENTRY = "entry"
    private const val ORDER = "order"
    private const val COUNT = "count"
    private const val CYCLE = "cycle"
    private const val OPERATION = "operation"
    private const val DIRECTION = "direction"
    private const val REQUEST = "request"
    private const val AFTER = "after"
    private const val CHANGED = "changed"
    private const val EXPECTED_AFTER = "expected_after"
    private val BINDING_FIELDS = setOf(SCHEMA, SESSION, BACKEND, GENERATION, REVISION, ENTRY, ORDER, COUNT, CYCLE)

    fun readArguments(expectedAfter: QueueNavigationBinding? = null): Bundle = Bundle().apply {
        putInt(SCHEMA, 1)
        expectedAfter?.let { putBundle(EXPECTED_AFTER, bindingArguments(it)) }
    }

    /** Initial reads permit recovery navigation; completion reads bind their exact ACK after-image. */
    fun validateReadArguments(arguments: Bundle): QueueNavigationBinding? {
        val completion = arguments.containsKey(EXPECTED_AFTER)
        val fields = if (completion) setOf(SCHEMA, EXPECTED_AFTER) else setOf(SCHEMA)
        require(arguments.keySet() == fields && arguments.value<Int>(SCHEMA) == 1)
        return if (completion) readBinding(arguments.value<Bundle>(EXPECTED_AFTER)) else null
    }

    fun bindingArguments(binding: QueueNavigationBinding): Bundle = Bundle().apply {
        putInt(SCHEMA, 1)
        putString(SESSION, binding.sessionId)
        putLong(BACKEND, binding.backendGeneration)
        putString(GENERATION, binding.generationId)
        putLong(REVISION, binding.queueRevision)
        putString(ENTRY, binding.queueEntryId)
        putLong(ORDER, binding.playbackOrder)
        putLong(COUNT, binding.entryCount)
        putLong(CYCLE, binding.playbackCycle)
    }

    fun readBinding(arguments: Bundle): QueueNavigationBinding = readBinding(arguments, BINDING_FIELDS)

    private fun readBinding(arguments: Bundle, fields: Set<String>): QueueNavigationBinding {
        require(arguments.keySet() == fields && arguments.value<Int>(SCHEMA) == 1)
        return QueueNavigationBinding(arguments.value(SESSION), arguments.value(BACKEND), arguments.value(GENERATION),
            arguments.value(REVISION), arguments.value(ENTRY), arguments.value(ORDER), arguments.value(COUNT), arguments.value(CYCLE))
    }

    fun requestArguments(request: QueueNavigationRequest): Bundle = bindingArguments(request.binding).apply {
        putString(OPERATION, request.operationId)
        putInt(DIRECTION, request.direction)
    }

    fun readRequest(arguments: Bundle): QueueNavigationRequest = QueueNavigationRequest(arguments.value(OPERATION),
        readBinding(arguments, BINDING_FIELDS + setOf(OPERATION, DIRECTION)), arguments.value(DIRECTION))

    fun receiptArguments(receipt: QueueNavigationReceipt): Bundle = Bundle().apply {
        putInt(SCHEMA, 1)
        putBundle(REQUEST, requestArguments(receipt.request))
        putBundle(AFTER, bindingArguments(receipt.after))
        putBoolean(CHANGED, receipt.changed)
    }

    fun readReceipt(arguments: Bundle): QueueNavigationReceipt {
        require(arguments.keySet() == setOf(SCHEMA, REQUEST, AFTER, CHANGED) && arguments.value<Int>(SCHEMA) == 1)
        return QueueNavigationReceipt(readRequest(arguments.value(REQUEST)), readBinding(arguments.value(AFTER)), arguments.value(CHANGED))
    }

    @Suppress("DEPRECATION")
    private inline fun <reified T> Bundle.value(key: String): T = get(key) as? T
        ?: throw IllegalArgumentException("Invalid navigation command field")
}
