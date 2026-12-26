package com.shilapi.xcertplay

import com.shilapi.xcertplay.network.WirelessStartupFailure
import org.junit.Assert.*
import org.junit.Test

class WirelessStartupRetryBudgetTest {
    @Test fun stopsAfterFiveRetriesWithExistingBackoff() {
        val budget = WirelessStartupRetryBudget()
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L), List(5) { budget.nextDelayMillis() })
        assertNull(budget.nextDelayMillis())
        assertEquals(5, budget.retries)
        budget.manualRetry()
        assertEquals(2_000L, budget.nextDelayMillis())
    }

    @Test fun onlyContinuousVideoSessionResetsBudget() {
        val budget = WirelessStartupRetryBudget()
        budget.nextDelayMillis()
        val one = Any()
        assertFalse(budget.resetIfStable(one, 120_000))
        assertTrue(budget.firstFrame(one, 100))
        assertFalse(budget.firstFrame(one, 200))
        assertFalse(budget.resetIfStable(one, 60_099))
        budget.disconnected()
        assertFalse(budget.resetIfStable(one, 60_100))
        val two = Any()
        assertTrue(budget.firstFrame(two, 70_000))
        assertFalse(budget.resetIfStable(one, 130_000))
        assertTrue(budget.resetIfStable(two, 130_000))
        assertEquals(0, budget.retries)
    }

    @Test fun configurationStopsImmediatelyWithoutConsumingAnAttempt() {
        val budget = WirelessStartupRetryBudget()
        assertNull(budget.nextDelayMillis(WirelessStartupFailure.HOTSPOT_CONFIGURATION))
        assertEquals(2_000L, budget.nextDelayMillis(WirelessStartupFailure.HOTSPOT_NOT_READY))
        assertNull(budget.nextDelayMillis(WirelessStartupFailure.HOTSPOT_CONFIGURATION))
        assertEquals(4_000L, budget.nextDelayMillis(WirelessStartupFailure.FIRST_TCP_TIMEOUT))
        assertEquals(2, budget.retries)
    }

    @Test fun nativeDecisionsMatchAcrossFailuresOwnershipChangesAndManualReset() {
        val shadow = hostRecovery("retry")
        val budget = WirelessStartupRetryBudget(shadow)
        val one = Any()
        val two = Any()
        assertNull(budget.nextDelayMillis(WirelessStartupFailure.HOTSPOT_CONFIGURATION))
        assertEquals(2_000L, budget.nextDelayMillis(WirelessStartupFailure.HOTSPOT_NOT_READY))
        assertTrue(budget.firstFrame(one, 100))
        assertFalse(budget.firstFrame(one, 150))
        assertFalse(budget.resetIfStable(one, 60_099))
        assertTrue(budget.firstFrame(two, 60_100))
        assertFalse(budget.resetIfStable(one, 120_100))
        assertTrue(budget.resetIfStable(two, 120_100))
        assertEquals(0, budget.retries)
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L), List(5) { budget.nextDelayMillis() })
        budget.disconnected()
        assertFalse(budget.resetIfStable(two, 180_100))
        assertNull(budget.nextDelayMillis())
        budget.manualRetry()
        assertEquals(2_000L, budget.nextDelayMillis())
        assertEquals(18L, shadow.checked)
        assertEquals(0L, shadow.differences)
    }
}
