package com.shilapi.xcertplay

/** Watches presentation only while the current renderer has a visible, receiving video stream. */
internal class VideoPresentationWatchdog {
    private var observedPresentationMs = 0L
    private var waitingSinceMs: Long? = null

    fun stalled(nowMs: Long, receiving: Boolean, lastPresentationMs: Long): Boolean {
        if (!receiving) {
            reset()
            return false
        }
        if (lastPresentationMs != observedPresentationMs) {
            observedPresentationMs = lastPresentationMs
            waitingSinceMs = null
        }
        val start = waitingSinceMs ?: nowMs.also { waitingSinceMs = it }
        return nowMs - start >= 5_000L
    }

    fun reset() {
        waitingSinceMs = null
        observedPresentationMs = 0L
    }
}
