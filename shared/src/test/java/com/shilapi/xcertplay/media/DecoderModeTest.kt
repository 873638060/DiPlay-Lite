package com.shilapi.xcertplay.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecoderModeTest {
    @Test fun hevcHintIsOptInAndComponentSpecific() {
        val name = "OMX.MTK.VIDEO.DECODER.HEVC"
        assertFalse(allowMtkHint(23, "video/hevc", name, false))
        assertTrue(allowMtkHint(23, "video/hevc", name, true))
        assertFalse(allowMtkHint(24, "video/hevc", name, true))
        assertFalse(allowMtkHint(23, "video/hevc", "OMX.google.hevc.decoder", true))
        assertFalse(allowMtkHint(23, "video/avc", name, true))
        assertTrue(allowMtkHint(23, "video/avc", "OMX.MTK.VIDEO.DECODER.AVC", false))
    }

    @Test fun oneTrialStallRevertsForTheRestOfTheDecoderLifetime() {
        val guard = DecoderRuntimeFallback()
        assertTrue(guard.onFailure(true, experimental = true))
        guard.onOutput()
        assertTrue(guard.disabled)
    }
}
