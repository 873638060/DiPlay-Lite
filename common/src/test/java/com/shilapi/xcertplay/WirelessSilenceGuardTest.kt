package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Test
import com.shilapi.xcertplay.WirelessSilenceGuard.Action.*

class WirelessSilenceGuardTest {
    private val guard = WirelessSilenceGuard()
    private val session = Any()

    @Test fun silenceRequiresTwoProbesAndOnlyOneRestart() {
        assertEquals(WAIT, guard.check(session, 0, 0))
        assertEquals(PROBE, guard.check(session, 12_000, 0))
        assertEquals(PROBE, guard.check(session, 16_000, 0))
        assertEquals(RESTART, guard.check(session, 20_000, 0))
        assertEquals(WAIT, guard.check(session, 120_000, 0))
    }

    @Test fun repliesSessionReplacementAndLeavingProjectionCancelProbes() {
        guard.check(session, 0, 0)
        assertEquals(PROBE, guard.check(session, 12_000, 0))
        assertEquals(WAIT, guard.check(session, 16_000, 14_000))
        assertEquals(PROBE, guard.check(session, 28_000, 14_000))
        guard.disarm()
        assertEquals(WAIT, guard.check(session, 60_000, 14_000))
        assertEquals(WAIT, guard.check(Any(), 80_000, 14_000))
    }
}
