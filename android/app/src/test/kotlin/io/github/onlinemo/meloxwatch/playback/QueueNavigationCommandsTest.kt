package io.github.onlinemo.meloxwatch.playback

import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import io.github.onlinemo.meloxwatch.model.QueueNavigationBinding
import io.github.onlinemo.meloxwatch.model.QueueNavigationReceipt
import io.github.onlinemo.meloxwatch.model.QueueNavigationRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], manifest = Config.NONE)
class QueueNavigationCommandsTest {
    @Test fun navigationRoundTripsWithoutDurationOrSeekPreview() {
        val request = QueueNavigationRequest("operation", BEFORE, 1)
        val receipt = QueueNavigationReceipt(request, BEFORE.copy(queueEntryId = "next", playbackOrder = 8L, playbackCycle = 4L), true)
        assertEquals(BEFORE, QueueNavigationCommands.readBinding(QueueNavigationCommands.bindingArguments(BEFORE)))
        assertEquals(request, QueueNavigationCommands.readRequest(QueueNavigationCommands.requestArguments(request)))
        assertEquals(receipt, QueueNavigationCommands.readReceipt(QueueNavigationCommands.receiptArguments(receipt)))
        assertEquals(QueueNavigationReceipt(request, BEFORE, false), QueueNavigationCommands.readReceipt(
            QueueNavigationCommands.receiptArguments(QueueNavigationReceipt(request, BEFORE, false))))
    }

    @Test fun missingExtraWrongTypesAndInvalidDirectionsAreRejected() {
        val valid = QueueNavigationCommands.requestArguments(QueueNavigationRequest("operation", BEFORE, -1))
        val malformed = listOf(Bundle(valid).apply { remove("entry") }, Bundle(valid).apply { putLong("direction", 1L) },
            Bundle(valid).apply { putInt("direction", 0) }, Bundle(valid).apply { putLong("count", 7L) },
            Bundle(valid).apply { putString("session", "") }, Bundle(valid).apply { putBoolean("extra", true) })
        malformed.forEach { assertThrows(IllegalArgumentException::class.java) { QueueNavigationCommands.readRequest(it) } }
        assertThrows(IllegalArgumentException::class.java) {
            QueueNavigationCommands.validateReadArguments(Bundle().apply { putLong("schema", 1L) })
        }
    }

    @Test fun receiptsRejectAReplacementOwnerOrAFalseChangedClaim() {
        val request = QueueNavigationRequest("operation", BEFORE, 1)
        assertThrows(IllegalArgumentException::class.java) { QueueNavigationReceipt(request, BEFORE.copy(sessionId = "replacement"), false) }
        assertThrows(IllegalArgumentException::class.java) { QueueNavigationReceipt(request, BEFORE, true) }
        assertThrows(IllegalArgumentException::class.java) { QueueNavigationReceipt(request, BEFORE.copy(playbackCycle = 4L), false) }
        assertThrows(IllegalArgumentException::class.java) {
            QueueNavigationReceipt(request, BEFORE.copy(queueEntryId = "next", playbackOrder = 8L), true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            QueueNavigationReceipt(request, BEFORE.copy(queueEntryId = "next", playbackOrder = 9L, playbackCycle = 4L), true)
        }
    }

    @Test fun completionReadStrictlyBindsTheExpectedAfterWhileInitialReadKeepsItsShape() {
        assertEquals(setOf("schema"), QueueNavigationCommands.readArguments().keySet())
        assertEquals(null, QueueNavigationCommands.validateReadArguments(QueueNavigationCommands.readArguments()))
        val after = BEFORE.copy(queueEntryId = "next", playbackOrder = 8L, playbackCycle = 4L)
        val valid = QueueNavigationCommands.readArguments(after)
        assertEquals(after, QueueNavigationCommands.validateReadArguments(valid))
        val malformed = listOf(Bundle(valid).apply { putString("expected_after", "wrong-type") },
            Bundle(valid).apply { putBoolean("extra", true) }, Bundle(valid).apply { remove("schema") },
            Bundle(valid).apply { putBundle("expected_after", QueueNavigationCommands.bindingArguments(after).apply { remove("cycle") }) },
            Bundle(valid).apply { putBundle("expected_after", QueueNavigationCommands.bindingArguments(after).apply { putBoolean("extra", true) }) })
        malformed.forEach { assertThrows(IllegalArgumentException::class.java) { QueueNavigationCommands.validateReadArguments(it) } }
    }

    private companion object {
        val BEFORE = QueueNavigationBinding("session", 2L, "queue", 3L, "current", 7L, 40_000L, 3L)
    }
}
