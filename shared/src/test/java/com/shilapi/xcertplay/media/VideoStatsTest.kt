package com.shilapi.xcertplay.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VideoStatsTest {
    @Test fun outputReadoutCountsSubmittedFramesAndIgnoresDiagnosticWindowResets() {
        var now = 1_000_000_000L
        val stats = VideoStats(nanoTime = { now })
        stats.setOutputSize(1280, 720)
        assertNull(stats.outputSnapshot())
        stats.onRendered()
        val first = stats.outputSnapshot()!!
        assertEquals(1280, first.width)
        assertEquals(720, first.height)

        stats.reset()
        repeat(90) { stats.onReceived(150) }
        repeat(60) { stats.onRendered() }
        now += 2_000_000_000L
        val active = stats.outputSnapshot()!!
        assertEquals(30.0, active.framesPerSecondSince(first)!!, 0.001)

        now += 1_000_000_000L
        assertEquals(0.0, stats.outputSnapshot()!!.framesPerSecondSince(active)!!, 0.001)

        stats.setOutputSize(1024, 600)
        assertNull(stats.outputSnapshot())
        stats.onRendered()
        assertNull(stats.outputSnapshot()!!.framesPerSecondSince(active))
        stats.setOutputSize(0, 0)
        assertNull(stats.outputSnapshot())
    }

    @Test fun longArrivalGapsAreEvidenceEvenIfScreenCouldBeStatic() {
        var now = 1_000_000_000L
        val stats = VideoStats(nanoTime = { now })
        stats.onReceived(20)
        now += 3_200_000_000L
        stats.onReceived(20)
        now += 2_000_000_000L
        assertTrue(stats.logIfDue()!!.contains("maxGap=3200ms"))
    }

    @Test fun readoutAveragesOnlyMatchedFramesWithinTheSampleWindow() {
        var now = 1_000_000_000L
        val stats = VideoStats(nanoTime = { now })
        stats.setOutputSize(1024, 600)
        stats.onRendered(decodeNanos = 9_000_000L)
        val previous = stats.outputSnapshot()!!
        stats.onRendered(decodeNanos = 12_000_000L)
        stats.reset()
        stats.onRendered()
        stats.onRendered(decodeNanos = 18_000_000L)
        now += 1_000_000_000L
        val current = stats.outputSnapshot()!!
        assertEquals(3.0, current.framesPerSecondSince(previous)!!, 0.001)
        assertEquals(15.0, current.delayMillisSince(previous)!!, 0.001)
        assertNull(current.delayMillisSince(current))
        stats.setOutputSize(800, 480)
        stats.onRendered(decodeNanos = 7_000_000L)
        assertNull(stats.outputSnapshot()!!.delayMillisSince(current))
    }


    @Test
    fun logsIdleStatsWhenFramesStopArriving() {
        var simulatedNow = 1_000_000_000L
        val stats = VideoStats(label = "", nanoTime = { simulatedNow })

        stats.onReceived(1000)
        stats.onRendered()

        // Pass first 5s window which had 1 received frame
        simulatedNow += 5_500_000_000L
        val activeLog = stats.logIfDue()
        assertNotNull(activeLog)
        assertTrue(activeLog!!.contains("video stats"))

        // Next 5s window with 0 received frames triggers idle log
        simulatedNow += 5_500_000_000L
        val idleLog = stats.logIfDue()
        assertNotNull(idleLog)
        assertTrue(idleLog!!.contains("idle rx=0.0fps shown=0.0fps"))
        assertTrue(idleLog.contains("lastRx="))
        assertTrue(idleLog.contains("lastShown="))
        assertTrue(stats.lastArrivalMsAgo >= 11_000)
        assertTrue(stats.lastRenderedMsAgo >= 11_000)
    }

    @Test
    fun returnsNegativeOneWhenNoFramesEverArrived() {
        val stats = VideoStats(label = "", nanoTime = { 10_000_000_000L })
        assertEquals(-1L, stats.lastArrivalMsAgo)
        assertEquals(-1L, stats.lastRenderedMsAgo)
    }
}
