package com.shilapi.xcertplay

/** Main-thread sampler. Keep saved preferences separate from this surface's temporary quality level. */
internal class OriginalFrameBudget(private val generation: Boolean, private val scaling: Boolean) {
    enum class Mode { FULL, ORIGINALS, LINEAR }

    @Volatile var mode = Mode.FULL
        private set
    private var bad = 0
    private var good = 0
    private var retryAt = 0L
    private var retries = 0

    fun sample(nowMs: Long, active: Boolean, decoded: Long, originals: Long, drag: Long, late: Int,
        blockedSwaps: Int = 0) {
        // Exclude sparse maps, switches and windows dominated by deliberate touch bypass.
        if (!active || decoded < 20 || drag * 2 >= decoded) {
            bad = 0
            good = 0
            return
        }
        // At 15 fps the intentional midpoint delay alone can be 33 ms.
        val overloaded = originals * 10 < decoded * 9 || (decoded >= 36 && late >= 3 && late * 4 >= originals)
        bad = if (overloaded) bad + 1 else 0
        good = if (!overloaded && originals * 20 >= decoded * 19 && late <= 1) good + 1 else 0
        // Severe backpressure: waiting two more windows for each individual effect costs originals.
        if (blockedSwaps >= 3 && originals * 3 < decoded * 2 && (generation || scaling)) {
            mode = if (scaling) Mode.LINEAR else Mode.ORIGINALS
            retryAt = nowMs + 20_000L
            bad = 0
        } else if (bad >= 2) {
            mode = when {
                mode == Mode.FULL && generation -> Mode.ORIGINALS
                scaling -> Mode.LINEAR
                else -> Mode.ORIGINALS
            }
            retryAt = nowMs + 20_000L
            bad = 0
        } else if (mode != Mode.FULL && good >= 3 && nowMs >= retryAt && retries < 2) {
            mode = if (mode == Mode.LINEAR && generation) Mode.ORIGINALS else Mode.FULL
            retries++
            good = 0
            retryAt = nowMs + 20_000L
        }
    }
}

/** Bounded timings. Caller holds the renderer presentation lock. Sort only at the two-second tick. */
internal class StageTimings {
    private val micros = IntArray(180)
    private var index = 0
    private var count = 0
    fun add(nanos: Long) {
        micros[index] = (nanos / 1_000L).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        index = (index + 1) % micros.size
        count = minOf(count + 1, micros.size)
    }

    fun summaryAndReset(): String {
        if (count == 0) return "-"
        micros.sort(0, count)
        val result = "${micros[(count - 1) / 2]}/${micros[(count * 95 - 1) / 100]}"
        index = 0
        count = 0
        return result
    }
}
