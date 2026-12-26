package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Test

class SwapPressureTest {
    @Test fun repeatedBlockedSwapsAndHeavyLossBypassBothPasses() {
        val budget = OriginalFrameBudget(true, true)
        budget.sample(2000, true, 42, 20, 0, 0, 1)
        assertEquals(OriginalFrameBudget.Mode.FULL, budget.mode)
        budget.sample(4000, true, 42, 20, 0, 0, 3)
        assertEquals(OriginalFrameBudget.Mode.LINEAR, budget.mode)
        repeat(3) { budget.sample(24000, true, 42, 42, 0, 0) }
        assertEquals(OriginalFrameBudget.Mode.ORIGINALS, budget.mode)
    }
}
