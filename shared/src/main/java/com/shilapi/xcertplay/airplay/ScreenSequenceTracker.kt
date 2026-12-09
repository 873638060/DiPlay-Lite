package com.shilapi.xcertplay.airplay

/** Consume on the decrypt worker, so a lost frame cannot invalidate an older queued IDR. */
internal class ScreenSequenceTracker {
    private var expected = 0L
    fun hasGapBefore(nonce: Long): Boolean {
        val gap = nonce != expected
        expected = nonce + 1
        return gap
    }
}
