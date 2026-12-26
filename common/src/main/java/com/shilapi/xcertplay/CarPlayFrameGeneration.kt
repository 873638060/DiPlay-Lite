package com.shilapi.xcertplay

internal object CarPlayFrameGeneration {
    // Allow the last move's response to arrive before resuming frame generation.
    fun prioritizeOriginal(lastDragMs: Long, nowMs: Long): Boolean =
        lastDragMs >= 0 && nowMs - lastDragMs in 0L..150L

    // Permit small cadence drift (e.g. 30 fps video on a 57.44 Hz panel).
    fun noSpareRefresh(sourceGap: Long, hz: Float): Boolean =
        hz in 24f..240f && hasContinuousSource(sourceGap) && sourceGap * hz < 1_850_000_000f

    fun hasContinuousSource(sourceGap: Long): Boolean = sourceGap in 12_000_000L..75_000_000L

    // Network delivery can bunch frames with evenly spaced source timestamps. Keep only a short
    // bound on arrival jitter; the renderer gives a pending original priority over new work.
    fun delayNanos(sourceGap: Long, arrivalGap: Long): Long? =
        if (hasContinuousSource(sourceGap) && arrivalGap in 2_000_000L..75_000_000L) {
            sourceGap / 2
        } else null
}
