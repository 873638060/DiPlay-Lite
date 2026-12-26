package com.shilapi.xcertplay.media

import org.junit.Assert.*
import org.junit.Test

class WirelessRecoveryTest {
    @Test fun burstOnlySkipsRedundantOutputsAfterAGap() {
        val burst = WirelessVideoBurst()
        assertFalse(burst.skip(500, 3, 5))
        burst.input(600, 249)
        assertFalse(burst.skip(610, 2, 5))
        burst.input(1000, 300)
        assertFalse(burst.skip(1002, 4, 302))
        assertFalse(burst.skip(1003, 1, 1))
        assertTrue(burst.skip(1004, 3, 2))
        assertTrue(burst.skip(1006, 2, 4))
        assertFalse(burst.skip(1007, 2, 5))
        burst.input(1500, 300)
        assertFalse(burst.skip(1701, 4, 2))
    }

    @Test fun recoveryBufferExpiresAndLeavesMusicAlone() {
        val risk = PromptLossWindow()
        assertFalse(risk.active(0))
        risk.note(100)
        assertTrue(risk.active(29_999))
        assertFalse(risk.active(30_100))
        fun plan(media: Boolean) = MediaAudioBuffer.plan(media, 48000, 1, 4096, 300,
            navigation = true, recentLoss = true)
        assertEquals(13440, plan(false).startBytes)
        assertTrue(plan(false).trackBufferBytes >= 17280)
        assertEquals(28800, plan(true).startBytes)
    }

    @Test fun adjacentRepairSpansOnePacketIntervalButNeverWaitsForABurst() {
        val got = mutableListOf<Int>()
        val order = PromptOrder<Int>(holdNs = 32_000_000) { got.add(it) }
        order.offer(1, 1, 0)
        order.offer(3, 3, 1)
        order.flush(20_000_000)
        order.offer(2, 2, 22_000_000)
        order.offer(19, 19, 23_000_000)
        assertEquals(listOf(1, 2, 3, 19), got)
        assertEquals(1, order.repaired)
        assertEquals(15, order.missing)
    }
}
