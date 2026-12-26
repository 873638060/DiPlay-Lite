package com.shilapi.xcertplay.media

/** Decoder worker only. Preserve the compressed reference chain and the first resumed picture. */
internal class WirelessVideoBurst {
    private var untilMs = Long.MIN_VALUE
    private var remaining = 0
    fun input(nowMs: Long, gapMs: Long) {
        if (gapMs < 250) return
        untilMs = nowMs + 200
        remaining = 2
    }

    fun skip(nowMs: Long, newerInputs: Int, sinceShownMs: Long): Boolean {
        if (remaining == 0 || nowMs >= untilMs || newerInputs < 2 || sinceShownMs !in 0L..11L) return false
        remaining--
        return true
    }
}
