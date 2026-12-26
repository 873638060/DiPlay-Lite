package com.shilapi.xcertplay.media

/** Decoder worker only. Preserve the compressed reference chain and the first resumed picture. */
internal class WirelessVideoBurst {
    private var untilMs = Long.MIN_VALUE
    private var remaining = 0

    fun input(nowMs: Long, gapMs: Long) {
        val rearm = gapMs >= 250
        if (rearm) {
            untilMs = nowMs + 200
            remaining = 2
        }
        // A short gap leaves any existing budget alone. A rearm reports both window and budget.
        MediaShadow.video?.check(
            23, if (rearm) ((untilMs - nowMs) shl 8) or remaining.toLong() else 0L, a = gapMs,
        )
    }

    fun skip(nowMs: Long, newerInputs: Int, sinceShownMs: Long): Boolean {
        val skip = remaining > 0 && nowMs < untilMs && newerInputs >= 2 && sinceShownMs in 0L..11L
        MediaShadow.video?.check(
            24, if (skip) 1L else 0L, flags = remaining,
            a = nowMs, b = untilMs, c = newerInputs.toLong(), d = sinceShownMs,
        )
        if (skip) remaining--
        return skip
    }
}
