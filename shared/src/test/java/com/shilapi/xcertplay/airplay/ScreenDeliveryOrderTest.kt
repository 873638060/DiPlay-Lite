package com.shilapi.xcertplay.airplay

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class ScreenDeliveryOrderTest {
    @Test fun overflowAndConfigCannotOvertakeAlreadyQueuedFrames() {
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val dropped = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val events = Collections.synchronizedList(mutableListOf<String>())
        val screen = ScreenStream(ByteArray(32), onDiagnostic = {
            if (it.contains("decrypt queue full")) dropped.countDown()
        })
        try {
            val port = screen.listen(object : ScreenStream.Listener {
                override fun onFrame(naluBytes: ByteArray) {
                    val n = naluBytes[0].toInt()
                    events.add("frame$n")
                    if (n == 0) { entered.countDown(); unblock.await(5, TimeUnit.SECONDS) }
                    if (n == 12) finished.countDown()
                }
                override fun onConfig(codecData: ByteArray) { events.add("config") }
                override fun onFrameDropped() { events.add("lost") }
            })
            Socket("127.0.0.1", port).use { socket ->
                fun send(opcode: Int, n: Int) {
                    val header = ByteArray(128).also { it[0] = 1; it[4] = opcode.toByte() }
                    socket.getOutputStream().write(header + byteArrayOf(n.toByte()))
                }
                send(0, 0)
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                for (n in 1..11) send(0, n)
                assertTrue(dropped.await(5, TimeUnit.SECONDS))
                // A full queue must backpressure config instead of delivering it on the reader.
                send(1, 1)
                send(0, 12)
                unblock.countDown()
                assertTrue(finished.await(5, TimeUnit.SECONDS))
                assertEquals((0..10).map { "frame$it" } + listOf("config", "lost", "frame12"), events.toList())
            }
        } finally { unblock.countDown(); screen.close() }
    }

    @Test fun lossIsReportedOnlyBeforeTheNextDeliveredNonce() {
        val sequence = ScreenSequenceTracker()
        assertFalse(sequence.hasGapBefore(0))
        assertFalse(sequence.hasGapBefore(1))
        assertTrue(sequence.hasGapBefore(3))
        assertFalse(sequence.hasGapBefore(4))
        assertTrue(ScreenSequenceTracker().hasGapBefore(2))
    }

    @Test fun timelineComparesIntervalsAcrossDifferentClockOrigins() {
        val lines = mutableListOf<String>()
        val t = ScreenFrameTimeline(lines::add)
        t.frame(900_000_000_000L, 1_000_000_000L, 1, 900_000_000L, 990_000_000L, 0)
        t.frame(900_030_000_000L, 4_000_000_000L, 2, 1_010_000_000L, 3_960_000_000L, 3_990_000_000L,
            firstReadEndNs = 3_950_000_000L, touchTotal = 4)
        t.frame(902_030_000_000L, 6_000_000_000L, 3, 4_010_000_000L, 5_980_000_000L, 0)
        assertEquals(8, lines.size)
        assertTrue(lines[0].contains("arrivalMaxMs=3000"))
        assertTrue(lines[0].contains("intervalExcessMaxMs=2970"))
        val source = lines.single { "stage=pairedSourceGap " in it }
        assertTrue(source.contains("frame=3") && source.contains("sourceUs=2000000 arrivalUs=2000000 excessUs=0"))
        val arrival = lines.single { "stage=pairedArrivalExcess " in it }
        assertTrue(arrival.contains("frame=2") && arrival.contains("sourceUs=30000 arrivalUs=3000000 excessUs=2970000"))
        assertTrue(arrival.contains("beforeReadUs=10000 headerReadUs=2950000 bodyReadUs=40000 lastTouchAgeUs=10000"))
        assertTrue(arrival.contains("firstReadUs=2940000 remainingHeaderUs=10000 touchesInGap=4"))
        assertTrue(lines.single { "stage=pairedTouchGap " in it }.contains("frame=2"))
        assertTrue(lines.single { "stage=touchArrivalGap " in it }.contains("n=1"))
    }

    @Test fun timelineKeepsTouchGapWithInvalidSourceAndIgnoresUnfinishedSend() {
        val lines = mutableListOf<String>()
        val timeline = ScreenFrameTimeline(lines::add)
        timeline.frame(0, 1_000_000_000L, 1, 900_000_000L, 990_000_000L, 0)
        timeline.frame(0, 3_000_000_000L, 2, 1_010_000_000L, 2_990_000_000L, 2_999_000_000L,
            touchTotal = 1, touchSendNs = 2_000_000L)
        timeline.frame(0, 4_000_000_000L, 3, 3_002_000_000L, 3_980_000_000L, 2_999_000_000L,
            touchTotal = 1, touchSendNs = 2_000_000L)
        timeline.frame(0, 6_000_000_000L, 4, 4_010_000_000L, 5_980_000_000L, 2_999_000_000L,
            touchTotal = 1, touchSendNs = 2_000_000L)
        val gap = lines.single { "stage=pairedTouchGap " in it }
        assertTrue(gap.contains("frame=3") && gap.contains("sourceUs=-1 arrivalUs=1000000 excessUs=-1"))
        assertTrue(gap.contains("touchesInGap=1") && gap.contains("touchSendUs=2000"))
    }
}
