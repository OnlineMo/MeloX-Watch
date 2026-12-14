package io.github.onlinemo.meloxwatch.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.onlinemo.meloxwatch.ui.watch.WatchEdgeBackGeometry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/** Real selection retirement and UI restoration share the production admission, without a frame wait. */
class ProbeEdgeBackAdmissionTest {
    @Test(timeout = 10_000L)
    fun innerReturnCompletesOnlyAfterTheExactPaneChangesAndRejectsAnOldForeground() {
        var admission: ProbeEdgeBackAdmission? = null
        val fixture = ProbePageRuntimeTestFixture { admission?.isInProgress == true }
        val activity = Any()
        var pane = ProbePaneVisit("child", Any())
        val completed = ArrayList<Pair<ProbePaneVisit?, ProbePaneVisit?>>()
        var returnPane = true
        try {
            admission = ProbeEdgeBackAdmission(
                readScope = { ProbeEdgeBackScope(fixture.state.page, activity, fixture.runtime.sourceEpoch.value,
                    fixture.runtime.windowEpoch.value, pane = pane) },
                blocked = { false }, hideUi = {}, restoreUi = {},
                dispatchBack = { if (returnPane) pane = ProbePaneVisit("parent", Any()) },
                onBackCompleted = { from, actual -> completed.add(from.pane to actual.pane) })
            val owner = checkNotNull(admission)
            val from = pane
            owner.complete(checkNotNull(owner.begin(fixture.selection)))
            assertEquals(listOf(from to pane), completed)
            val stale = checkNotNull(owner.begin(fixture.selection))
            pane = ProbePaneVisit("other", Any())
            assertFalse(owner.isCurrent(stale))
            owner.complete(stale)
            assertEquals(1, completed.size)
            returnPane = false
            owner.complete(checkNotNull(owner.begin(fixture.selection)))
            assertEquals(1, completed.size)
        } finally { admission?.close(); fixture.close() }
    }

    @Test(timeout = 10_000L)
    fun sameFrameCancellationAndDispatcherCompletionKeepOneExactRetirementOwner() {
        var admission: ProbeEdgeBackAdmission? = null
        val fixture = ProbePageRuntimeTestFixture { admission?.isInProgress == true }
        var wideVisible = true
        var backs = 0
        var source: Any = fixture.runtime.sourceEpoch.value
        val activity = Any()
        var windowVisible = true
        var destination = ProbeEdgeBackDestination.PAGE_BACK
        var rootAccepted = false
        var rootRequests = 0
        try {
            admission = ProbeEdgeBackAdmission(
                readScope = { if (windowVisible) ProbeEdgeBackScope(fixture.state.page, activity, source,
                    fixture.runtime.windowEpoch.value, destination) else null },
                blocked = { false }, hideUi = { _ -> wideVisible = false }, restoreUi = { wideVisible = windowVisible },
                dispatchBack = {
                    assertTrue(checkNotNull(admission).isInProgress)
                    assertFalse(wideVisible)
                    backs++
                    source = Any()
                    checkNotNull(admission).recheck()
                    assertTrue(checkNotNull(admission).isInProgress)
                    assertFalse(wideVisible)
                }, dispatchRoot = {
                    assertTrue(checkNotNull(admission).isInProgress)
                    assertFalse(wideVisible)
                    rootRequests++
                    rootAccepted
                })
            val owner = checkNotNull(admission)
            var drops = 0
            val first = fixture.page()
            first.installOverviewObservers { assertFalse(first.visibleNow); drops++ }
            val cancel = checkNotNull(owner.begin(fixture.selection))
            assertEquals(1, drops)
            assertFalse(wideVisible)
            assertNull(fixture.runtime.bindPage(ProbePresentedPageKind.LYRICS, fixture.selection))
            owner.cancel(cancel)
            assertTrue(wideVisible)
            assertFalse(owner.isInProgress)
            assertEquals(0, backs)
            val next = fixture.page()
            next.installOverviewObservers { drops++ }
            val complete = checkNotNull(owner.begin(fixture.selection))
            assertEquals(2, drops)
            assertFalse(wideVisible)
            owner.complete(complete)
            assertEquals(1, backs)
            assertTrue(wideVisible)
            assertFalse(owner.isInProgress)
            owner.cancel(cancel)
            owner.complete(complete)
            assertEquals(1, backs)
            assertNotNull(fixture.page())
            destination = ProbeEdgeBackDestination.LEAVE_ROOT
            val rejected = checkNotNull(owner.begin(fixture.selection))
            owner.complete(rejected)
            assertEquals(1, rootRequests)
            assertFalse(owner.isInProgress)
            assertTrue(wideVisible)
            rootAccepted = true
            val departing = checkNotNull(owner.begin(fixture.selection))
            owner.complete(departing)
            assertTrue(owner.awaitingDeparture)
            assertFalse(wideVisible)
            owner.complete(departing)
            assertEquals(2, rootRequests)
            source = Any()
            owner.recheck()
            assertTrue(owner.awaitingDeparture)
            assertFalse(wideVisible)
            windowVisible = false
            owner.recheck()
            assertFalse(owner.isInProgress)
            assertFalse(wideVisible)
            windowVisible = true
            val staleRoot = checkNotNull(owner.begin(fixture.selection))
            destination = ProbeEdgeBackDestination.PAGE_BACK
            owner.complete(staleRoot)
            assertFalse(owner.isInProgress)
            assertTrue(wideVisible)
            assertEquals(2, rootRequests)
            assertEquals(1, backs)
        } finally {
            admission?.close()
            fixture.close()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test(timeout = 10_000L)
    fun normalSettlementsKeepTheSameVisitUntilReturnOrTheSingleDispatcherHasFinished() = runTest {
        var admission: ProbeEdgeBackAdmission? = null
        val fixture = ProbePageRuntimeTestFixture { admission?.isInProgress == true }
        var wideVisible = true
        var backs = 0
        var source: Any = fixture.runtime.sourceEpoch.value
        val activity = Any()
        val geometry = WatchEdgeBackGeometry(200.0, 200.0, 20.0)
        val returnGate = CompletableDeferred<Unit>()
        val completeGate = CompletableDeferred<Unit>()
        try {
            admission = ProbeEdgeBackAdmission(
                readScope = { ProbeEdgeBackScope(fixture.state.page, activity, source, fixture.runtime.windowEpoch.value) },
                blocked = { false }, hideUi = { wideVisible = false }, restoreUi = { wideVisible = true },
                dispatchBack = {
                    assertTrue(checkNotNull(admission).isInProgress)
                    assertFalse(wideVisible)
                    backs++
                    source = Any()
                    checkNotNull(admission).recheck()
                    checkNotNull(admission).onGeometryChanged(geometry.copy(widthPx = 201.0))
                    assertTrue(checkNotNull(admission).isInProgress)
                    assertFalse(wideVisible)
                })
            val owner = checkNotNull(admission)
            val short = checkNotNull(owner.begin(fixture.selection, geometry))
            assertTrue(owner.drag(short, 25.0))
            assertTrue(owner.settle(short, navigate = false, scope = this) { from, to, frame ->
                assertEquals(25f, from, 0f)
                assertEquals(0f, to, 0f)
                frame(12f)
                returnGate.await()
                frame(to)
            })
            assertTrue(owner.isInProgress)
            assertEquals(12f, owner.offsetPx, 0f)
            assertFalse(wideVisible)
            assertNull(owner.begin(fixture.selection, geometry))
            returnGate.complete(Unit)
            runCurrent()
            assertFalse(owner.isInProgress)
            assertEquals(0f, owner.offsetPx, 0f)
            assertTrue(wideVisible)
            assertEquals(0, backs)
            val forward = checkNotNull(owner.begin(fixture.selection, geometry))
            assertTrue(owner.drag(forward, 90.0))
            assertTrue(owner.settle(forward, navigate = true, scope = this) { from, to, frame ->
                assertEquals(90f, from, 0f)
                assertEquals(200f, to, 0f)
                frame(170f)
                completeGate.await()
                frame(to)
            })
            assertTrue(owner.isInProgress)
            assertEquals(0, backs)
            completeGate.complete(Unit)
            runCurrent()
            assertEquals(1, backs)
            assertEquals(0f, owner.offsetPx, 0f)
            assertFalse(owner.isInProgress)
            assertTrue(wideVisible)
            owner.cancel(short)
            owner.complete(forward)
            assertEquals(1, backs)
        } finally {
            returnGate.complete(Unit)
            completeGate.complete(Unit)
            admission?.close()
            runCurrent()
            fixture.close()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test(timeout = 10_000L)
    fun geometryLossAndScopeCancellationClearImmediatelyAndOldFramesCannotTouchAnotherVisit() = runTest {
        var admission: ProbeEdgeBackAdmission? = null
        val fixture = ProbePageRuntimeTestFixture { admission?.isInProgress == true }
        val activity = Any()
        val geometry = WatchEdgeBackGeometry(200.0, 200.0, 20.0)
        var wideVisible = true
        var backs = 0
        val lateGate = CompletableDeferred<Unit>()
        val eligibilityGate = CompletableDeferred<Unit>()
        val scopeGate = CompletableDeferred<Unit>()
        val animations = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            admission = ProbeEdgeBackAdmission(
                readScope = { ProbeEdgeBackScope(fixture.state.page, activity, fixture.runtime.sourceEpoch.value, fixture.runtime.windowEpoch.value) },
                blocked = { false }, hideUi = { wideVisible = false }, restoreUi = { wideVisible = true }, dispatchBack = { backs++ })
            val owner = checkNotNull(admission)
            val old = checkNotNull(owner.begin(fixture.selection, geometry))
            owner.drag(old, 90.0)
            owner.settle(old, navigate = true, scope = animations) { _, _, frame ->
                frame(120f)
                withContext(NonCancellable) { lateGate.await(); frame(180f) }
            }
            owner.onGeometryChanged(geometry.copy(widthPx = 201.0))
            assertEquals(0f, owner.offsetPx, 0f)
            assertFalse(owner.isInProgress)
            assertTrue(wideVisible)
            val current = checkNotNull(owner.begin(fixture.selection, geometry))
            owner.drag(current, 20.0)
            lateGate.complete(Unit)
            runCurrent()
            assertEquals(20f, owner.offsetPx, 0f)
            assertTrue(owner.isCurrent(current))
            assertEquals(0, backs)
            owner.cancel(current)
            var eligible = true
            val retiredInput = checkNotNull(owner.begin(fixture.selection, geometry))
            owner.drag(retiredInput, 80.0)
            owner.settle(retiredInput, navigate = true, scope = animations, eligible = { eligible }) { _, _, frame ->
                frame(140f)
                eligibilityGate.await()
            }
            eligible = false
            assertEquals(0f, owner.offsetPx, 0f)
            owner.recheck()
            runCurrent()
            assertFalse(owner.isInProgress)
            assertTrue(wideVisible)
            assertEquals(0, backs)
            val cancelled = checkNotNull(owner.begin(fixture.selection, geometry))
            owner.drag(cancelled, 75.0)
            owner.settle(cancelled, navigate = true, scope = animations) { _, _, frame ->
                frame(130f)
                scopeGate.await()
            }
            animations.cancel()
            assertEquals(0f, owner.offsetPx, 0f)
            runCurrent()
            assertEquals(0f, owner.offsetPx, 0f)
            assertFalse(owner.isInProgress)
            assertTrue(wideVisible)
            assertEquals(0, backs)
        } finally {
            lateGate.complete(Unit)
            eligibilityGate.complete(Unit)
            scopeGate.complete(Unit)
            admission?.close()
            animations.cancel()
            runCurrent()
            fixture.close()
        }
    }
}
