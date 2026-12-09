package com.shilapi.xcertplay

import org.junit.Assert.*
import org.junit.Test

class VideoDemandGuardTest {
    @Test fun onlyTouchDemandsProbeAndReportsWithoutRestartingMusic() {
        val p = VideoDemandGuard(); val s = Any()
        assertEquals(VideoDemandGuard.Action.WAIT, p.check(s, 90000, 0))
        p.demand(s, 100000, 0)
        p.demand(s, 103000, 0) // repeated touches must not defer the deadline
        assertEquals(VideoDemandGuard.Action.PROBE, p.check(s, 104000, 0))
        assertEquals(VideoDemandGuard.Action.PROBE, p.check(s, 108000, 0))
        assertEquals(VideoDemandGuard.Action.REPORT, p.check(s, 112000, 0))
        p.demand(s, 113000, 0)
        assertEquals(VideoDemandGuard.Action.WAIT, p.check(s, 120000, 0))
    }
    @Test fun videoArrivalSessionReplacementAndHiddenSurfaceCancelDemand() {
        val p = VideoDemandGuard(); val s = Any()
        p.demand(s, 100, 10)
        assertEquals(VideoDemandGuard.Action.WAIT, p.check(s, 4100, 20))
        p.demand(s, 5000, 20); p.disarm()
        assertEquals(VideoDemandGuard.Action.WAIT, p.check(s, 10000, 20))
        p.demand(s, 12000, 20)
        assertEquals(VideoDemandGuard.Action.WAIT, p.check(Any(), 17000, 20))
    }
}
