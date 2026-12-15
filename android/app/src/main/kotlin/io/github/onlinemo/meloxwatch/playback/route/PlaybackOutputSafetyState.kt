package io.github.onlinemo.meloxwatch.playback.route

import android.os.Bundle
import androidx.media3.session.SessionCommand
import java.util.UUID

enum class PlaybackOutputSafetyIssue { CONFIRM_OUTPUT, HEADPHONES_DISCONNECTED, OUTPUT_CHANGED, OBSERVATION_UNAVAILABLE }

/** 确认票据只在本次服务/后端存活；会话不公开设备 id、地址或设备名。 */
data class PlaybackOutputSafetyState(
    val issue: PlaybackOutputSafetyIssue? = null,
    val confirmationId: String? = null,
    val deviceObservationAvailable: Boolean = false,
    val actualOutputKnown: Boolean = false,
    val expectedOutputKnown: Boolean = false,
) {
    init { require(confirmationId == null || validOutputConfirmation(confirmationId)) }

    fun toSessionExtras(): Bundle = Bundle().apply {
        putInt(PREFIX + "schema", 1)
        putString(PREFIX + "issue", issue?.name)
        putString(PREFIX + "confirmation", confirmationId)
        putBoolean(PREFIX + "devices", deviceObservationAvailable)
        putBoolean(PREFIX + "actual", actualOutputKnown)
        putBoolean(PREFIX + "expected", expectedOutputKnown)
    }

    companion object {
        private const val PREFIX = "io.github.onlinemo.meloxwatch.outputSafety."
        private val FIELDS = setOf(PREFIX + "schema", PREFIX + "issue", PREFIX + "confirmation", PREFIX + "devices", PREFIX + "actual", PREFIX + "expected")

        fun fromSessionExtras(extras: Bundle): PlaybackOutputSafetyState? = try {
            require(extras.keySet().filter { it.startsWith(PREFIX) }.toSet() == FIELDS)
            require(extras.rawValue(PREFIX + "schema") == 1)
            val issue = extras.rawValue(PREFIX + "issue")
            val confirmation = extras.rawValue(PREFIX + "confirmation")
            require(issue == null || issue is String)
            require(confirmation == null || confirmation is String)
            val available = extras.rawValue(PREFIX + "devices")
            val actual = extras.rawValue(PREFIX + "actual")
            val expected = extras.rawValue(PREFIX + "expected")
            require(available is Boolean && actual is Boolean && expected is Boolean)
            PlaybackOutputSafetyState((issue as String?)?.let(PlaybackOutputSafetyIssue::valueOf), confirmation as String?, available, actual, expected)
        } catch (_: RuntimeException) { null }

        @Suppress("DEPRECATION")
        private fun Bundle.rawValue(key: String): Any? = get(key)
    }
}

object PlaybackOutputSafetyCommands {
    val confirmAndPlay = SessionCommand("io.github.onlinemo.meloxwatch.CONFIRM_OUTPUT_AND_PLAY", Bundle.EMPTY)
    val refreshPending = SessionCommand("io.github.onlinemo.meloxwatch.REFRESH_OUTPUT_CONFIRMATION", Bundle.EMPTY)

    fun refreshArguments(confirmationId: String): Bundle = arguments(confirmationId)

    fun readRefresh(arguments: Bundle): String = read(arguments)

    fun arguments(confirmationId: String): Bundle = Bundle().apply {
        require(validOutputConfirmation(confirmationId))
        putInt("schema", 1)
        putString("confirmation", confirmationId)
    }

    fun read(arguments: Bundle): String {
        require(arguments.keySet() == setOf("schema", "confirmation"))
        @Suppress("DEPRECATION") val schema = arguments.get("schema")
        @Suppress("DEPRECATION") val token = arguments.get("confirmation")
        require(schema is Int && schema == 1 && token is String && validOutputConfirmation(token))
        return token
    }
}

private fun validOutputConfirmation(value: String): Boolean = value.length == 36 && try {
    UUID.fromString(value).toString() == value
} catch (_: IllegalArgumentException) { false }
