package com.shilapi.xcertplay

import com.shilapi.xcertplay.ReconnectPolicy.Gate
import org.junit.Assert.assertEquals
import org.junit.Test

class ReconnectPolicyTest {
    @Test fun ownershipAndGenerationTakePrecedenceOverPendingMenuAndRetry() {
        val policy = ReconnectPolicy()
        assertEquals(Gate.STALE, policy.gate(false, true, true, false, false, false, false))
        assertEquals(Gate.STALE, policy.gate(true, false, true, false, false, false, false))
        assertEquals(Gate.DEFER_MENU, policy.gate(true, true, true, false, false, false, true))
        assertEquals(Gate.BLOCKED, policy.gate(true, true, false, true, false, false, false))
        assertEquals(Gate.BLOCKED, policy.gate(true, true, false, false, true, false, false))
        assertEquals(Gate.BLOCKED, policy.gate(true, true, false, false, false, true, false))
        assertEquals(Gate.BLOCKED, policy.gate(true, true, false, false, false, false, true))
        assertEquals(Gate.ALLOW, policy.gate(true, true, false, false, false, false, false))
        assertEquals(15_000L, policy.delayMillis(0, true))
        assertEquals(30_000L, policy.delayMillis(Int.MAX_VALUE, false))
    }

    @Test fun nativeAndKotlinAgreeForEveryGateAndOverlappingBackoffModes() {
        val shadow = hostRecovery("reconnect")
        val policy = ReconnectPolicy(shadow)
        for (flags in 0..127) {
            fun bit(mask: Int) = flags and mask != 0
            policy.gate(bit(1), bit(2), bit(4), bit(8), bit(16), bit(32), bit(64))
        }
        for (attempt in listOf(0, 1, 2, 3, 4, 5, Int.MAX_VALUE)) {
            policy.delayMillis(attempt, false)
            policy.delayMillis(attempt, true)
        }
        assertEquals(142L, shadow.checked)
        assertEquals(0L, shadow.differences)
    }
}
