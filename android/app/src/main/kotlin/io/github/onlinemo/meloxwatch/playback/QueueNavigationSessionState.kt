package io.github.onlinemo.meloxwatch.playback

import android.os.Bundle

/** This owner survives its own track change; queue/current-item checks belong to each request. */
data class QueueNavigationSessionState(val sessionId: String? = null, val backendGeneration: Long? = null) {
    init {
        require((sessionId == null) == (backendGeneration == null))
        require(sessionId == null || sessionId.isNotBlank() && sessionId.length <= 128)
        require(backendGeneration == null || backendGeneration >= 0L)
    }

    fun toSessionExtras(): Bundle = Bundle().apply {
        putInt(SCHEMA, 1)
        sessionId?.let { putString(SESSION, it) }
        backendGeneration?.let { putLong(BACKEND, it) }
    }

    companion object {
        private const val PREFIX = "io.github.onlinemo.meloxwatch.navigation."
        private const val SCHEMA = PREFIX + "schema"
        private const val SESSION = PREFIX + "session"
        private const val BACKEND = PREFIX + "backend"

        @Suppress("DEPRECATION")
        fun fromSessionExtras(extras: Bundle): QueueNavigationSessionState? {
            return try {
                if (extras.get(SCHEMA) != 1) null
                else if (!extras.containsKey(SESSION) && !extras.containsKey(BACKEND)) QueueNavigationSessionState()
                else QueueNavigationSessionState(extras.get(SESSION) as? String ?: return null,
                    extras.get(BACKEND) as? Long ?: return null)
            } catch (_: IllegalArgumentException) { null }
        }
    }
}
