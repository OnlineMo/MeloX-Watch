package io.github.onlinemo.meloxwatch.ui.watch

import io.github.onlinemo.meloxwatch.data.themes.AppearanceOptions
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchManualPowerModeTest {
    @Test
    fun lowBatteryInitializationManualOverrideRecoveryAndUnknownBatteryFollowDistinctEvents() {
        val defaults = AppearanceOptions()
        val mode = WatchManualPowerMode()
        mode.update(defaults, 15)
        assertTrue(mode.state.value.enabled)
        assertTrue(mode.state.value.automaticallyEnabled)

        mode.selectManual(false, 1L)
        mode.acknowledgeManual()
        mode.update(defaults, 14)
        assertFalse(mode.state.value.enabled)
        mode.update(defaults, 30)
        assertFalse(mode.state.value.enabled)
        mode.update(defaults, 15)
        assertTrue(mode.state.value.enabled)
        assertTrue(mode.state.value.automaticallyEnabled)

        mode.selectManual(true, 1L)
        mode.reconcile(defaults.copy(lowPowerMode = true), 30, 2L,
            editorVisible = true, working = false, failed = false, saveSucceeded = true)
        assertTrue(mode.state.value.enabled)
        assertFalse(mode.state.value.automaticallyEnabled)

        val unknown = WatchManualPowerMode()
        unknown.update(defaults, null)
        assertFalse(unknown.state.value.enabled)
        assertFalse(unknown.state.value.automaticallyEnabled)
        unknown.update(defaults.copy(lowPowerMode = true), null)
        assertTrue(unknown.state.value.enabled)
        assertFalse(unknown.state.value.automaticallyEnabled)

        val failed = WatchManualPowerMode()
        failed.reconcile(defaults, 60, 7L, editorVisible = true, working = false, failed = false)
        failed.selectManual(true, 7L)
        failed.reconcile(defaults, 60, 7L, editorVisible = true, working = true, failed = false)
        assertTrue(failed.state.value.enabled)
        failed.reconcile(defaults, 60, 7L, editorVisible = true, working = false, failed = true)
        assertFalse(failed.state.value.enabled)
        assertFalse(failed.state.value.automaticallyEnabled)

        val cancelled = WatchManualPowerMode()
        cancelled.update(defaults, 15)
        cancelled.selectManual(false, 9L)
        assertFalse(cancelled.state.value.enabled)
        cancelled.reconcile(defaults, 15, 9L, editorVisible = false, working = false, failed = false)
        assertTrue(cancelled.state.value.enabled)
        assertTrue(cancelled.state.value.automaticallyEnabled)

        val noWrite = WatchManualPowerMode()
        noWrite.update(defaults, 15)
        noWrite.selectManual(false, 9L)
        noWrite.acknowledgeManual()
        noWrite.reconcile(defaults, 14, 9L, editorVisible = true, working = false, failed = false)
        assertFalse(noWrite.state.value.enabled)
        assertFalse(noWrite.state.value.automaticallyEnabled)
        noWrite.update(defaults, 30)
        noWrite.update(defaults, 15)
        assertTrue(noWrite.state.value.enabled)
        assertTrue(noWrite.state.value.automaticallyEnabled)

        val reread = WatchManualPowerMode()
        reread.update(defaults, 60)
        reread.selectManual(true, 12L)
        reread.reconcile(defaults, 60, 12L, editorVisible = true, working = false, failed = false, requiresRead = true)
        assertFalse(reread.state.value.enabled)
    }
}
