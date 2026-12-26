package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarPlayFrameGenerationTest {
    @Test fun fastSourcesSkipInterpolationOnTheCarPanel() {
        assertTrue(CarPlayFrameGeneration.noSpareRefresh(16_666_667L, 57.44f))
        assertTrue(CarPlayFrameGeneration.noSpareRefresh(22_222_222L, 57.44f))
        assertFalse(CarPlayFrameGeneration.noSpareRefresh(33_333_333L, 57.44f))
        assertFalse(CarPlayFrameGeneration.noSpareRefresh(16_666_667L, 120f))
        assertFalse(CarPlayFrameGeneration.noSpareRefresh(16_666_667L, 0f))
    }

    @Test fun originalsHavePriorityDuringMoveAndItsResponseWindow() {
        assertFalse(CarPlayFrameGeneration.prioritizeOriginal(-1, 1_000))
        assertTrue(CarPlayFrameGeneration.prioritizeOriginal(1_000, 1_000))
        assertTrue(CarPlayFrameGeneration.prioritizeOriginal(1_000, 1_150))
        assertFalse(CarPlayFrameGeneration.prioritizeOriginal(1_000, 1_151))
    }

    @Test fun midpointFollowsSourceCadence() {
        for (fps in listOf(15, 30, 45, 60)) {
            val gap = 1_000_000_000L / fps
            assertEquals(gap / 2, CarPlayFrameGeneration.delayNanos(gap, gap))
        }
    }

    @Test fun deliveryJitterKeepsTheSourceMidpoint() {
        assertEquals(16_666_666L, CarPlayFrameGeneration.delayNanos(33_333_333L, 3_000_000L))
        assertEquals(16_666_666L, CarPlayFrameGeneration.delayNanos(33_333_333L, 61_000_000L))
        assertEquals(8_333_333L, CarPlayFrameGeneration.delayNanos(16_666_666L, 44_000_000L))
    }

    @Test fun timestampDiscontinuitiesDoNotCreateExtraFrames() {
        assertNull(CarPlayFrameGeneration.delayNanos(0L, 33_000_000L))
        assertNull(CarPlayFrameGeneration.delayNanos(-33_000_000L, 33_000_000L))
        assertNull(CarPlayFrameGeneration.delayNanos(4_000_000L, 16_000_000L))
        assertNull(CarPlayFrameGeneration.delayNanos(180_000_000L, 180_000_000L))
        assertNull(CarPlayFrameGeneration.delayNanos(33_333_333L, 1_000_000L))
        assertNull(CarPlayFrameGeneration.delayNanos(33_333_333L, 100_000_000L))
    }
}
