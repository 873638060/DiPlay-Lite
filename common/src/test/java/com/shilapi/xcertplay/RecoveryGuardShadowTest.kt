package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Test

class RecoveryGuardShadowTest {
    @Test fun silenceRearmsOnActivityAndCarriesRestartCooldownAcrossOwners() {
        val observer = hostRecovery("silence")
        val guard = WirelessSilenceGuard(observer)
        val first = Any()
        val second = Any()
        val wait = WirelessSilenceGuard.Action.WAIT
        val probe = WirelessSilenceGuard.Action.PROBE
        val restart = WirelessSilenceGuard.Action.RESTART
        assertEquals(wait, guard.check(first, 0, 0))
        assertEquals(wait, guard.check(first, 5_999, 0))
        assertEquals(probe, guard.check(first, 6_000, 0))
        assertEquals(wait, guard.check(first, 8_500, 8_000))
        assertEquals(probe, guard.check(first, 14_500, 8_000))
        assertEquals(probe, guard.check(first, 17_000, 8_000))
        assertEquals(restart, guard.check(first, 19_500, 8_000))
        assertEquals(wait, guard.check(first, 24_000, 8_000))
        assertEquals(wait, guard.check(second, 25_000, 8_000))
        assertEquals(probe, guard.check(second, 31_000, 8_000))
        assertEquals(probe, guard.check(second, 33_500, 8_000))
        assertEquals(wait, guard.check(second, 109_499, 8_000))
        assertEquals(restart, guard.check(second, 109_500, 8_000))
        guard.disarm()
        assertEquals(wait, guard.check(second, 150_000, 8_000))
        assertEquals(14L, observer.checked)
        assertEquals(0L, observer.differences)
    }

    @Test fun coalescedDragsKeepOriginalDeadlineAndOnlyReportMissingPictures() {
        val observer = hostRecovery("video")
        val guard = VideoDemandGuard(observer)
        val session = Any()
        val wait = VideoDemandGuard.Action.WAIT
        val probe = VideoDemandGuard.Action.PROBE
        guard.demand(session, 0, -1)
        repeat(500) { guard.demand(session, it + 1L, -1) }
        assertEquals(2L, observer.checked)
        assertEquals(wait, guard.check(session, 3_999, -1))
        assertEquals(probe, guard.check(session, 4_000, -1))
        assertEquals(probe, guard.check(session, 8_000, -1))
        assertEquals(VideoDemandGuard.Action.REPORT, guard.check(session, 12_000, -1))
        guard.demand(session, 101_999, 77)
        guard.demand(session, 102_000, 77)
        assertEquals(probe, guard.check(session, 106_000, 77))
        assertEquals(wait, guard.check(session, 110_000, 78))
        guard.demand(session, 111_000, 78)
        assertEquals(wait, guard.check(Any(), 115_000, 78))
        guard.demand(session, 116_000, 78)
        guard.disarm()
        assertEquals(wait, guard.check(session, 120_000, 78))
        assertEquals(14L, observer.checked)
        assertEquals(0L, observer.differences)
    }
}
