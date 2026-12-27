package com.shilapi.xcertplay.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationPolicyShadowTest {
    private fun observe(checks: Long, exercise: () -> Unit) {
        val observer = hostMediaShadow(MediaShadow.navigation)
        val before = observer.checked
        val differences = observer.differences
        exercise()
        assertEquals(checks, observer.checked - before)
        assertEquals(0L, observer.differences - differences)
    }

    @Test fun inOrderPacketsCrossJniOnceEachIncludingWrapAndForwardGaps() = observe(65_539) {
        var delivered = 0
        val order = PromptOrder<Int> { delivered++ }
        repeat(65_538) { order.offer(it and 65535, it, it.toLong()) }
        order.offer(5, 5, 65_538L)
        assertEquals(65_539, delivered)
        assertEquals(3, order.missing)
    }

    @Test fun reversedPairRepairsAtTheDeadlineAndWraps() = observe(9) {
        val delivered = mutableListOf<Int>()
        val order = PromptOrder<Int> { delivered.add(it) }
        order.offer(65534, 65534, 0)
        order.offer(0, 0, 1)
        order.flush(10_000_000)
        assertEquals(listOf(65534), delivered)
        order.offer(65535, 65535, 10_000_001)
        order.offer(0, 0, 10_000_002)
        order.offer(1, 1, 10_000_003)
        assertEquals(listOf(65534, 65535, 0, 1), delivered)
        assertEquals(1, order.duplicates)
        assertEquals(1, order.repaired)
        assertEquals(0, order.missing)
    }

    @Test fun latePairTimeoutAndExplicitEndReportGapsBeforeDelivery() = observe(13) {
        val events = mutableListOf<Int>()
        val order = PromptOrder<Int>(onGap = { events.add(-it) }) { events.add(it) }
        order.offer(1, 1, 0)
        order.offer(3, 3, 1)
        order.offer(2, 2, 10_000_002)
        order.offer(5, 5, 11_000_000)
        order.flush(21_000_000)
        order.offer(7, 7, 22_000_000)
        order.flush(22_000_000, ending = true)
        order.offer(12, 12, 23_000_000)
        assertEquals(listOf(1, -1, 3, -1, 5, -1, 7, -4, 12), events)
        assertEquals(1, order.duplicates)
        assertEquals(0, order.repaired)
        assertEquals(7, order.missing)
    }

    @Test fun concealmentRequiresAnAlignedFrameAndCapsLongLoss() = observe(5) {
        val concealer = PromptGapConcealer()
        var writes = 0
        fun conceal(count: Int) = concealer.conceal(count) { _, length ->
            assertEquals(2, length)
            writes++
        }
        assertEquals(0, conceal(2))
        concealer.recordFrame(byteArrayOf(1, 2, 3), 0, 3)
        assertEquals(0, conceal(0))
        assertEquals(3, conceal(3))
        assertEquals(4, conceal(4))
        assertEquals(10, conceal(16))
        assertEquals(17, writes)
        assertEquals(writes, concealer.concealedPackets)
    }

    @Test fun onlyArmedTailsCheckDrainAndTheHardDeadline() = observe(10) {
        val tail = PromptTail()
        assertFalse(tail.finished(0, true, 0))
        tail.finish(10)
        assertFalse(tail.finished(40_000_009, true, 0))
        assertFalse(tail.finished(40_000_010, false, 0))
        assertFalse(tail.finished(40_000_010, true, 1))
        assertTrue(tail.finished(40_000_010, true, 0))
        assertFalse(tail.expired(480_000_009))
        assertTrue(tail.finished(480_000_010, false, 800))
    }

    @Test fun lossWindowUsesTheLatestObservationAndExpiresAtThirtySeconds() = observe(5) {
        val window = PromptLossWindow()
        assertFalse(window.active(0))
        window.noteLoss(100, 4, 3)
        assertFalse(window.active(99))
        assertTrue(window.active(100))
        window.note(200)
        assertTrue(window.active(30_199))
        assertFalse(window.active(30_200))
        assertEquals(4 to 3, window.snapshot())
    }
}
