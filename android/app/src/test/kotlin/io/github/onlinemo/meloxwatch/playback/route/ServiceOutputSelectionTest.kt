package io.github.onlinemo.meloxwatch.playback.route

import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceOutputSelectionTest {
    @Test fun submittedPreferenceHasACompletionReadAndNeverInventsAnActualOutput() = runBlocking {
        val fixture = Fixture()
        val before = checkNotNull(fixture.selection.read().snapshot)
        val target = before.options.first { it.kind == OutputSelectionKind.HEADPHONES }
        val request = fixture.request(before, target.token)
        assertNull(before.requestedToken)
        assertNull(before.actualToken)
        assertEquals(request.operationId, fixture.selection.request(request).submittedRequestId)
        assertEquals(listOf("pause", "submit"), fixture.events)
        val after = checkNotNull(fixture.selection.read().snapshot)
        assertNotEquals(before.inventoryToken, after.inventoryToken)
        assertEquals(target.token, after.requestedToken)
        assertEquals(request.operationId, after.lastRequestId)
        assertNull(after.actualToken)
        fixture.backend = fixture.backend?.let { OutputSelectionBackend(it.identity, it.sessionId, it.generation, true, 2) }
        val observed = checkNotNull(fixture.selection.read().snapshot)
        assertEquals(observed.requestedToken, observed.actualToken)
        assertFalse(observed.toString().contains(target.name))
        assertFalse(target.toString().contains(target.name))
    }

    @Test fun expiredDeviceChangedAndReplacedBackendSelectionsHaveNoPauseOrWrite() = runBlocking {
        val fixture = Fixture()
        val old = checkNotNull(fixture.selection.read().snapshot)
        fixture.now = ServiceOutputSelection.INVENTORY_TTL_MS
        assertEquals(OutputSelectionIssue.EXPIRED, fixture.selection.request(fixture.request(old, old.options[1].token)).issue)
        val refreshed = checkNotNull(fixture.selection.read().snapshot)
        fixture.selection.devicesChanged()
        assertEquals(OutputSelectionIssue.STALE, fixture.selection.request(fixture.request(refreshed, refreshed.options[1].token)).issue)
        val replacement = checkNotNull(fixture.selection.read().snapshot)
        fixture.backend = fixture.backend?.let { OutputSelectionBackend(Any(), it.sessionId, it.generation + 1L, true, null) }
        assertEquals(OutputSelectionIssue.STALE, fixture.selection.request(fixture.request(replacement, replacement.options[1].token)).issue)
        assertTrue(fixture.events.isEmpty())
    }

    @Test fun anInFlightRequestRetainsItsSlotAndRejectsTheReplacedInventoryAfterSubmission() = runBlocking {
        val fixture = Fixture()
        val gate = CompletableDeferred<Boolean>()
        fixture.submitGate = gate
        val before = checkNotNull(fixture.selection.read().snapshot)
        val request = fixture.request(before, before.options[1].token)
        val task = async(start = CoroutineStart.UNDISPATCHED) { fixture.selection.request(request) }
        assertFalse(task.isCompleted)
        assertEquals(OutputSelectionIssue.BUSY, fixture.selection.read().issue)
        assertEquals(OutputSelectionIssue.BUSY, fixture.selection.request(request).issue)
        fixture.selection.devicesChanged()
        gate.complete(true)
        assertEquals(OutputSelectionIssue.STALE, task.await().issue)
        val fresh = checkNotNull(fixture.selection.read().snapshot)
        assertNull(fresh.lastRequestId)
        assertEquals(listOf("pause", "submit"), fixture.events)
    }

    private class Fixture {
        var now = 0L
        var backend: OutputSelectionBackend? = OutputSelectionBackend(Any(), UUID.randomUUID().toString(), 1L, true, null)
        val events = mutableListOf<String>()
        var submitGate: CompletableDeferred<Boolean>? = null
        val devices = listOf(OutputSelectionDevice(1, OutputSelectionKind.SPEAKER, "Local speaker", Any()),
            OutputSelectionDevice(2, OutputSelectionKind.HEADPHONES, "Local headphones", Any()))
        val selection = ServiceOutputSelection({ backend }, { devices }, { events += "pause" },
            { native, identity ->
                assertTrue(identity === backend?.identity)
                assertTrue(native == null || devices.any { it.native === native })
                events += "submit"
                submitGate?.await() ?: true
            }, { now })
        fun request(snapshot: OutputSelectionSnapshot, target: String) = OutputSelectionRequest(snapshot.sessionId,
            snapshot.backendGeneration, snapshot.inventoryToken, target, UUID.randomUUID().toString())
    }
}
