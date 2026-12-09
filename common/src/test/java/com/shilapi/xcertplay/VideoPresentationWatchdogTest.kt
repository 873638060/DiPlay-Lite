package com.shilapi.xcertplay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoPresentationWatchdogTest {
    @Test fun negotiationTimeDoesNotCountTowardPresentationStall() {
        val watchdog = VideoPresentationWatchdog()
        assertFalse(watchdog.stalled(1, receiving = false, lastPresentationMs = 0))
        assertFalse(watchdog.stalled(5_204, receiving = true, lastPresentationMs = 0))
        assertFalse(watchdog.stalled(7_204, receiving = true, lastPresentationMs = 0))
        assertTrue(watchdog.stalled(11_204, receiving = true, lastPresentationMs = 0))
    }

    @Test fun presentationAndReceiveInterruptionsStartNewWaits() {
        val watchdog = VideoPresentationWatchdog()
        assertFalse(watchdog.stalled(1_000, receiving = true, lastPresentationMs = 0))
        assertFalse(watchdog.stalled(5_000, receiving = true, lastPresentationMs = 4_994))
        assertFalse(watchdog.stalled(9_500, receiving = false, lastPresentationMs = 4_994))
        assertFalse(watchdog.stalled(10_000, receiving = true, lastPresentationMs = 4_994))
        watchdog.reset()
        assertFalse(watchdog.stalled(15_000, receiving = true, lastPresentationMs = 0))
    }
}
