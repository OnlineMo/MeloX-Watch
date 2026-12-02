package io.github.onlinemo.meloxwatch.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real selection retirement and UI restoration share the production admission, without a frame wait. */
class ProbeEdgeBackAdmissionTest {
    @Test(timeout = 10_000L)
    fun sameFrameCancellationAndDispatcherCompletionKeepOneExactRetirementOwner() {
        var admission: ProbeEdgeBackAdmission? = null
        val fixture = ProbePageRuntimeTestFixture { admission?.isInProgress == true }
        var wideVisible = true
        var backs = 0
        var source: Any = fixture.runtime.sourceEpoch.value
        val activity = Any()
        try {
            admission = ProbeEdgeBackAdmission(
                readScope = { ProbeEdgeBackScope(fixture.state.page, activity, source, fixture.runtime.windowEpoch.value) },
                blocked = { false }, hideUi = { _ -> wideVisible = false }, restoreUi = { wideVisible = true },
                dispatchBack = {
                    assertTrue(checkNotNull(admission).isInProgress)
                    assertFalse(wideVisible)
                    backs++
                    source = Any()
                    checkNotNull(admission).recheck()
                    assertTrue(checkNotNull(admission).isInProgress)
                    assertFalse(wideVisible)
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
        } finally {
            admission?.close()
            fixture.close()
        }
    }
}
