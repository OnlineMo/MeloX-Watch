package io.github.onlinemo.meloxwatch.playback.route

import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.SessionCommand
import java.util.UUID

enum class OutputSelectionIssue { UNAVAILABLE, UNSUPPORTED, BUSY, STALE, EXPIRED, REJECTED }
enum class OutputSelectionKind { DEFAULT, SPEAKER, HEADPHONES, BLUETOOTH, USB, OTHER }

/** Names remain in same-UID command replies and visible UI, never in session extras or diagnostics. */
class OutputSelectionOption(val token: String, val name: String, val kind: OutputSelectionKind) {
    init { require(outputToken(token) && name.length <= 256 && name.none(Character::isISOControl)) }
    override fun toString(): String = "<local-output-option>"
}

class OutputSelectionSnapshot(val sessionId: String, val backendGeneration: Long, val inventoryToken: String,
    val options: List<OutputSelectionOption>, val requestedToken: String?, val actualToken: String?,
    val lastRequestId: String?, val selectable: Boolean) {
    init {
        require(outputToken(sessionId) && backendGeneration >= 0L && outputToken(inventoryToken))
        require(options.size in 1..65 && options.map { it.token }.distinct().size == options.size)
        require(requestedToken == null || options.any { it.token == requestedToken })
        require(actualToken == null || options.any { it.token == actualToken })
        require(lastRequestId == null || outputToken(lastRequestId))
    }
    override fun toString(): String = "<local-output-snapshot>"
}

data class OutputSelectionRequest(val sessionId: String, val backendGeneration: Long,
    val inventoryToken: String, val targetToken: String, val operationId: String) {
    init { require(outputToken(sessionId) && backendGeneration >= 0L && outputToken(inventoryToken) &&
        outputToken(targetToken) && outputToken(operationId)) }
}

/** Submitted preference is distinct from a playing backend's observed route. */
class OutputSelectionReply(val snapshot: OutputSelectionSnapshot? = null, val issue: OutputSelectionIssue? = null,
    val submittedRequestId: String? = null) {
    init { require(submittedRequestId == null || outputToken(submittedRequestId)) }
    override fun toString(): String = "<local-output-reply>"
}

@androidx.annotation.OptIn(UnstableApi::class)
object OutputSelectionCommands {
    val read = SessionCommand("io.github.onlinemo.meloxwatch.READ_OUTPUT_SELECTION", Bundle.EMPTY)
    val request = SessionCommand("io.github.onlinemo.meloxwatch.REQUEST_OUTPUT_SELECTION", Bundle.EMPTY)

    fun readArguments(): Bundle = Bundle().apply { putInt("schema", 1) }
    fun validateRead(arguments: Bundle) { require(arguments.keySet() == setOf("schema") && arguments.field<Int>("schema") == 1) }
    fun requestArguments(request: OutputSelectionRequest): Bundle = Bundle().apply {
        putInt("schema", 1); putString("session", request.sessionId); putLong("backend", request.backendGeneration)
        putString("inventory", request.inventoryToken); putString("target", request.targetToken); putString("operation", request.operationId)
    }
    fun readRequest(arguments: Bundle): OutputSelectionRequest {
        require(arguments.keySet() == setOf("schema", "session", "backend", "inventory", "target", "operation") && arguments.field<Int>("schema") == 1)
        return OutputSelectionRequest(arguments.field("session"), arguments.field("backend"), arguments.field("inventory"),
            arguments.field("target"), arguments.field("operation"))
    }
    fun replyArguments(reply: OutputSelectionReply): Bundle = Bundle().apply {
        putInt("schema", 1); putString("issue", reply.issue?.name); putString("submitted", reply.submittedRequestId)
        putBundle("snapshot", reply.snapshot?.let { snapshot -> Bundle().apply {
            putString("session", snapshot.sessionId); putLong("backend", snapshot.backendGeneration); putString("inventory", snapshot.inventoryToken)
            putString("requested", snapshot.requestedToken); putString("actual", snapshot.actualToken); putString("last_request", snapshot.lastRequestId)
            putBoolean("selectable", snapshot.selectable)
            putParcelableArrayList("options", ArrayList(snapshot.options.map { option -> Bundle().apply {
                putString("token", option.token); putString("name", option.name); putString("kind", option.kind.name)
            } }))
        } })
    }
    fun readReply(arguments: Bundle): OutputSelectionReply {
        require(arguments.keySet() == setOf("schema", "issue", "submitted", "snapshot") && arguments.field<Int>("schema") == 1)
        val issue = arguments.optional<String>("issue")?.let(OutputSelectionIssue::valueOf)
        val snapshot = arguments.optional<Bundle>("snapshot")?.let { value ->
            require(value.keySet() == setOf("session", "backend", "inventory", "requested", "actual", "last_request", "selectable", "options"))
            val options = value.field<ArrayList<*>>("options")
            require(options.size in 1..65)
            OutputSelectionSnapshot(value.field("session"), value.field("backend"), value.field("inventory"), options.map { raw ->
                require(raw is Bundle && raw.keySet() == setOf("token", "name", "kind"))
                OutputSelectionOption(raw.field("token"), raw.field("name"), OutputSelectionKind.valueOf(raw.field("kind")))
            }, value.optional("requested"), value.optional("actual"), value.optional("last_request"), value.field("selectable"))
        }
        return OutputSelectionReply(snapshot, issue, arguments.optional("submitted"))
    }
    @Suppress("DEPRECATION") private inline fun <reified T> Bundle.field(key: String): T = get(key) as? T
        ?: throw IllegalArgumentException("Invalid output selection field")
    @Suppress("DEPRECATION") private inline fun <reified T> Bundle.optional(key: String): T? {
        val raw = get(key); require(raw == null || raw is T); return raw as T?
    }
}

internal fun outputToken(value: String): Boolean = value.length == 36 && try {
    UUID.fromString(value).toString() == value
} catch (_: IllegalArgumentException) { false }
