package com.shilapi.xcertplay.media

/** Diagnostic link between the touch uplink and the next video frame, read by [VideoStats]. */
internal object TouchLatencyProbe {
    data class Sent(val startNs: Long, val durationNs: Long, val total: Long)
    @Volatile var latest = Sent(0L, 0L, 0L)
        private set
    @Volatile private var pendingTouchNs = 0L
    @Volatile var maxSendNs = 0L

    @Synchronized fun onTouchSent(sentAtNs: Long, sendDurationNs: Long) {
        latest = Sent(sentAtNs, sendDurationNs, latest.total + 1)
        if (pendingTouchNs == 0L) pendingTouchNs = sentAtNs
        if (sendDurationNs > maxSendNs) maxSendNs = sendDurationNs
    }

    /** Returns touch-to-frame latency for the first frame after a touch, or -1. */
    fun onFrame(nowNs: Long): Long {
        val touch = pendingTouchNs
        if (touch == 0L) return -1
        pendingTouchNs = 0L
        return nowNs - touch
    }
}
