package com.shilapi.xcertplay.media

import org.junit.Assert.*
import org.junit.Test

class Api23RebufferTest {
    @Test fun confirmsSustainedDrainAndResetsAfterPlaybackPauses() {
        val b = AudioBufferProgress(4)
        b.written(4000)
        assertFalse(b.shouldRebufferApi23(true, true, true, 999, 0))
        assertFalse(b.shouldRebufferApi23(true, true, true, 1000, 1))
        assertFalse(b.shouldRebufferApi23(true, true, true, 1000, 99_000_000))
        assertTrue(b.shouldRebufferApi23(true, true, true, 1000, 100_000_001))
        assertFalse(b.shouldRebufferApi23(true, false, true, 1000, 200_000_000))
        assertFalse(b.shouldRebufferApi23(true, true, true, 1000, 300_000_000))
    }

    @Test fun newPcmOrCompressedPacketCancelsConfirmation() {
        val b = AudioBufferProgress(4)
        assertFalse(b.shouldRebufferApi23(true, true, true, 0, 0))
        assertFalse(b.shouldRebufferApi23(true, true, false, 0, 100_000_000))
        assertFalse(b.shouldRebufferApi23(true, true, true, 0, 200_000_000))
        b.written(400)
        assertFalse(b.shouldRebufferApi23(true, true, true, 0, 400_000_000))
        assertFalse(b.shouldRebufferApi23(true, true, true, 100, 500_000_000))
        assertTrue(b.shouldRebufferApi23(true, true, true, 100, 600_000_000))
    }

    @Test fun speechAndCallsNeverRebuffer() {
        val b = AudioBufferProgress(2)
        assertFalse(b.shouldRebufferApi23(false, true, true, 0, 0))
        assertFalse(b.shouldRebufferApi23(false, true, true, 0, 1_000_000_000))
    }
}
