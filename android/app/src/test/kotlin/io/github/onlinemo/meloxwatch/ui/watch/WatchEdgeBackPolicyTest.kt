package io.github.onlinemo.meloxwatch.ui.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchEdgeBackPolicyTest {
    private val rectangular = WatchEdgeBackGeometry(200.0, 200.0, 20.0)
    private fun pointer(x: Double = 5.0, y: Double = 100.0) =
        WatchEdgeBackPointerPolicy(rectangular, 8.0, x, y)

    @Test fun eligibilityBelongsToTheOriginalDownAndInvalidGeometryNeverFallsBack() {
        assertTrue(watchEdgeBackFinalAvailable(consumed = true, firstDown = true, pressed = true, previousPressed = false))
        assertFalse(watchEdgeBackFinalAvailable(consumed = true, firstDown = false, pressed = true, previousPressed = true))
        assertFalse(watchEdgeBackFinalAvailable(consumed = true, firstDown = false, pressed = false, previousPressed = true))
        assertTrue(rectangular.acceptsStart(5.0, 100.0))
        assertFalse(rectangular.acceptsStart(25.0, 100.0))
        val fromContent = pointer(25.0)
        assertEquals(WatchEdgeBackAction.CANCEL, fromContent.update(30.0, 100.0, true))
        assertEquals(WatchEdgeBackAction.WAIT, fromContent.update(15.0, 100.0, true))
        assertFalse(rectangular.copy(widthPx = 0.0).acceptsStart(0.0, 100.0))
        assertFalse(rectangular.copy(edgeWidthPx = 100.0).acceptsStart(5.0, 100.0))
        assertFalse(rectangular.copy(circle = WatchEdgeBackCircle(100.0, 100.0, Double.NaN)).acceptsStart(5.0, 100.0))
    }

    @Test fun aRoundWindowUsesItsVisibleLeftArcAndRejectsTheHiddenCornersAndTopCenter() {
        val round = rectangular.copy(edgeWidthPx = 12.0, circle = WatchEdgeBackCircle(100.0, 100.0, 100.0))
        assertTrue(round.acceptsStart(45.0, 20.0))
        assertTrue(round.acceptsStart(5.0, 100.0))
        assertFalse(round.acceptsStart(5.0, 20.0))
        assertFalse(round.acceptsStart(100.0, 0.0))
        assertFalse(round.acceptsStart(155.0, 20.0))
        assertFalse(round.acceptsStart(60.0, 20.0))
    }

    @Test fun verticalTiesAndReverseSlopYieldPermanentlyBeforeHorizontalOwnership() {
        val vertical = pointer()
        assertEquals(WatchEdgeBackAction.CANCEL, vertical.update(10.0, 112.0, true))
        assertEquals(WatchEdgeBackAction.WAIT, vertical.update(100.0, 100.0, true))
        val tied = pointer()
        assertEquals(WatchEdgeBackAction.CANCEL, tied.update(15.0, 110.0, true))
        val reverse = pointer(15.0)
        assertEquals(WatchEdgeBackAction.CANCEL, reverse.update(5.0, 100.0, true))
        assertEquals(WatchEdgeBackAction.WAIT, reverse.update(100.0, 100.0, false))
    }

    @Test fun aHeldDragCanCompleteOnlyOnceAndAnUpOnlyJumpCannotSupplyTheDistance() {
        val held = pointer()
        assertEquals(WatchEdgeBackAction.WAIT, held.update(13.0, 100.0, true))
        assertEquals(WatchEdgeBackAction.CLAIM, held.update(15.0, 100.0, true))
        assertEquals(WatchEdgeBackAction.DRAG, held.update(115.0, 102.0, true))
        assertEquals(WatchEdgeBackAction.COMPLETE, held.update(120.0, 102.0, false))
        assertTrue(held.normalRelease)
        assertEquals(110.0, held.distancePx, 0.0)
        assertEquals(WatchEdgeBackAction.WAIT, held.update(120.0, 102.0, false))
        val half = pointer()
        half.update(15.0, 100.0, true)
        assertEquals(WatchEdgeBackAction.DRAG, half.update(105.0, 100.0, true))
        assertEquals(WatchEdgeBackAction.CANCEL, half.update(105.0, 100.0, false))
        val beyond = pointer()
        assertEquals(WatchEdgeBackAction.CLAIM, beyond.update(106.0, 100.0, true))
        assertEquals(WatchEdgeBackAction.COMPLETE, beyond.update(106.0, 100.0, false))
        val upJump = pointer()
        assertEquals(WatchEdgeBackAction.CLAIM, upJump.update(15.0, 100.0, true))
        assertEquals(WatchEdgeBackAction.CANCEL, upJump.update(130.0, 100.0, false))
        assertTrue(upJump.normalRelease)
        assertEquals(10.0, upJump.distancePx, 0.0)
        val tap = pointer()
        assertEquals(WatchEdgeBackAction.CANCEL, tap.update(85.0, 100.0, false))
    }

    @Test fun cancellationConsumptionAndAnotherPointerNeverReleaseAnAlreadyLongDrag() {
        val cancelled = pointer()
        assertEquals(WatchEdgeBackAction.CLAIM, cancelled.update(80.0, 100.0, true))
        assertEquals(WatchEdgeBackAction.CANCEL, cancelled.cancel())
        assertFalse(cancelled.normalRelease)
        assertEquals(WatchEdgeBackAction.WAIT, cancelled.update(90.0, 100.0, false))
        val consumed = pointer()
        consumed.update(80.0, 100.0, true)
        assertEquals(WatchEdgeBackAction.CANCEL, consumed.update(90.0, 100.0, false, consumed = true))
        assertFalse(consumed.normalRelease)
        val second = pointer()
        second.update(80.0, 100.0, true)
        assertEquals(WatchEdgeBackAction.CANCEL, second.update(90.0, 100.0, true, anotherPointer = true))
        assertEquals(WatchEdgeBackAction.WAIT, second.update(90.0, 100.0, false))
    }

    @Test fun retreatOrLeavingTheActualWindowCancelsWithoutANewCompletionPath() {
        val retreat = pointer()
        retreat.update(130.0, 100.0, true)
        assertEquals(WatchEdgeBackAction.CANCEL, retreat.update(105.0, 100.0, false))
        val outside = pointer()
        outside.update(80.0, 100.0, true)
        assertEquals(WatchEdgeBackAction.CANCEL, outside.update(201.0, 100.0, true))
        assertEquals(WatchEdgeBackAction.WAIT, outside.update(90.0, 100.0, false))
        val invalid = pointer()
        assertEquals(WatchEdgeBackAction.CANCEL, invalid.update(Double.NaN, 100.0, true))
    }
}
