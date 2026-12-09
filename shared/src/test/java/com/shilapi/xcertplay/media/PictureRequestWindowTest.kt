package com.shilapi.xcertplay.media

import org.junit.Assert.*
import org.junit.Test

class PictureRequestWindowTest {
    @Test fun focusAndResumeShareOneRefreshUntilOutputOrRetry() {
        val window = PictureRequestWindow()
        assertTrue(window.refresh(1))
        assertFalse(window.refresh(100_000_001))
        assertFalse(window.retry(300_000_001))
        assertTrue(window.retry(350_000_001))
        assertFalse(window.retry(800_000_001))
        window.reset()
        assertTrue(window.request(800_000_001, 1_000_000_000))
        assertFalse(window.refresh(810_000_001))
        window.submitted()
        assertFalse(window.refresh(900_000_001))
        assertFalse(window.retry(1_500_000_001))
    }
}
