package com.shilapi.xcertplay.media

/** Decoder-worker state for one surface. A UI refresh has one short retry until output resumes. */
internal class PictureRequestWindow {
    private var lastRequest = 0L
    private var requested = false
    private var retryAt = 0L
    private var pendingRetry = false
    private var submittedSinceRequest = false

    fun reset() {
        requested = false
        pendingRetry = false
        submittedSinceRequest = false
    }

    fun request(now: Long, interval: Long): Boolean {
        if (requested && now - lastRequest < interval) return false
        lastRequest = now
        requested = true
        submittedSinceRequest = false
        return true
    }

    fun refresh(now: Long): Boolean {
        val sent = request(now, 1_000_000_000L)
        if (!submittedSinceRequest && !pendingRetry) {
            pendingRetry = true
            retryAt = lastRequest + 350_000_000L
        }
        return sent
    }

    fun retry(now: Long): Boolean {
        if (!pendingRetry || now < retryAt) return false
        pendingRetry = false
        return request(now, 350_000_000L)
    }

    fun submitted() {
        submittedSinceRequest = true
        pendingRetry = false
    }
}
