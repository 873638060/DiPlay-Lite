package com.shilapi.xcertplay.media

import org.junit.Assert.*
import org.junit.Test

class DecoderRuntimeFallbackTest {
    @Test fun consecutiveFailuresDisableTuningUntilNewDecoderOwner() {
        val p = DecoderRuntimeFallback()
        assertFalse(p.onFailure(true)); assertTrue(p.onFailure(true))
        p.onOutput()
        assertTrue(p.disabled); assertFalse(p.onFailure(true))
        assertFalse(DecoderRuntimeFallback().disabled)
    }
    @Test fun healthyOutputAndUntunedFailuresDoNotDisableTuning() {
        val p = DecoderRuntimeFallback()
        repeat(3) { assertFalse(p.onFailure(true)); p.onOutput() }
        repeat(3) { assertFalse(p.onFailure(false)) }
        assertFalse(p.disabled)
    }
}
