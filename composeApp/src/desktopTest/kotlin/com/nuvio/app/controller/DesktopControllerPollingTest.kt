package com.nuvio.app.controller

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopControllerPollingTest {
    @Test
    fun connectedControllersRetainLowLatencyPolling() {
        assertEquals(8L, controllerPollDelayMillis(hasController = true, millisUntilScan = 1_000L))
    }

    @Test
    fun idlePollingWaitsUntilTheNextRescan() {
        assertEquals(1_000L, controllerPollDelayMillis(hasController = false, millisUntilScan = 1_000L))
        assertEquals(256L, controllerPollDelayMillis(hasController = false, millisUntilScan = 256L))
        assertEquals(1L, controllerPollDelayMillis(hasController = false, millisUntilScan = -4L))
    }

    @Test
    fun sdlTriggersUseTheNonnegativeControllerAxisRange() {
        assertFalse(isSdlTriggerPressed(0))
        assertFalse(isSdlTriggerPressed(3_500))
        assertFalse(isSdlTriggerPressed(18_021))
        assertTrue(isSdlTriggerPressed(18_022))
        assertTrue(isSdlTriggerPressed(Short.MAX_VALUE))
    }
}
