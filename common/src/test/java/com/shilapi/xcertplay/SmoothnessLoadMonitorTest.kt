package com.shilapi.xcertplay

import org.junit.Assert.*
import org.junit.Test

class SmoothnessLoadMonitorTest {
    @Test fun reportsCpuCoreEquivalentPercentAndGcDeltasWithoutFrequentReads() {
        var calls = 0
        val monitor = SmoothnessLoadMonitor {
            calls++
            if (calls == 1) SmoothnessLoad(100, 2, 5, 1000) else SmoothnessLoad(12100, 5, 40, 2000)
        }
        assertNull(monitor.tick(1000)); assertNull(monitor.tick(3000)); assertNull(monitor.tick(5000))
        val line = monitor.tick(7000)!!
        assertEquals(2, calls)
        assertTrue(line.contains("processCpuPct=200"))
        assertTrue(line.contains("gcCount=3 blockingGcMs=35"))
        assertTrue(line.contains("uiTickDelayMs=0"))
    }
    @Test fun delayedUiAndMissingCountersAreExplicitAndResetDropsOldSession() {
        val monitor = SmoothnessLoadMonitor { SmoothnessLoad(0, -1, -1, 50) }
        monitor.tick(1000)
        val line = monitor.tick(8000)!!
        assertTrue(line.contains("gcCount=-1 blockingGcMs=-1"))
        assertTrue(line.contains("uiTickDelayMs=5000"))
        monitor.reset()
        assertNull(monitor.tick(100000))
    }
}
