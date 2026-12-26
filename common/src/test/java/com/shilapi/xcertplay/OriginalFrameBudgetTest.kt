package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Test
import com.shilapi.xcertplay.OriginalFrameBudget.Mode

class OriginalFrameBudgetTest {
    @Test fun twoBadWindowsForEachStepAndBoundedRecovery() {
        val g = OriginalFrameBudget(true, true)
        fun bad() = g.sample(4_000, true, 42, 20, 0, 0)
        fun good(at: Long) = g.sample(at, true, 60, 59, 0, 0)
        bad()
        assertEquals(Mode.FULL, g.mode)
        bad()
        assertEquals(Mode.ORIGINALS, g.mode)
        repeat(2) { bad() }
        assertEquals(Mode.LINEAR, g.mode)
        repeat(3) { good(23_999) }
        assertEquals(Mode.LINEAR, g.mode)
        good(24_000)
        assertEquals(Mode.ORIGINALS, g.mode)
        repeat(3) { good(45_000) }
        assertEquals(Mode.FULL, g.mode)
        repeat(2) { bad() }
        repeat(15) { good(90_000) }
        assertEquals(Mode.ORIGINALS, g.mode)
    }

    @Test fun isolatedDropsStaticScreensDragAndBackgroundCannotTriggerDegradation() {
        val g = OriginalFrameBudget(false, true)
        repeat(3) {
            g.sample(0, true, 60, 20, 0, 0)
            g.sample(0, false, 60, 0, 0, 0)
            g.sample(0, true, 10, 1, 0, 1)
            g.sample(0, true, 60, 32, 30, 17)
        }
        assertEquals(Mode.FULL, g.mode)
        repeat(2) { g.sample(0, true, 60, 60, 0, 15) }
        assertEquals(Mode.LINEAR, g.mode)
    }

    @Test fun timingSamplesAreBoundedAndResetBetweenWindows() {
        val times = StageTimings()
        repeat(180) { times.add(999999999) }
        repeat(180) { times.add((it + 1) * 1000L) }
        assertEquals("90/171", times.summaryAndReset())
        assertEquals("-", times.summaryAndReset())
    }
}
