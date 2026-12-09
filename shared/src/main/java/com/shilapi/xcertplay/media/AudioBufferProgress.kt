package com.shilapi.xcertplay.media

/** Tracks the unsigned AudioTrack head across wrap without flushing already queued sound. */
internal class AudioBufferProgress(private val frameBytes: Int) {
    private var writtenBytes = 0L
    private var playedFrames = 0L
    private var lastHead = 0L
    private var emptySinceNs: Long? = null

    /** API 23 has no hardware underrun counter. Confirm sustained starvation, not one empty sample. */
    fun shouldRebufferApi23(isMedia: Boolean, playing: Boolean, compressedQueueEmpty: Boolean,
        rawHead: Int, nowNs: Long): Boolean {
        if (!isMedia || !playing || !compressedQueueEmpty || queuedBytes(rawHead) != 0L) {
            emptySinceNs = null
            return false
        }
        val since = emptySinceNs
        if (since == null) {
            emptySinceNs = nowNs
            return false
        }
        return nowNs - since >= 100_000_000L
    }

    fun written(bytes: Int) { writtenBytes += bytes }

    fun queuedBytes(rawHead: Int): Long {
        val head = rawHead.toLong() and 0xffff_ffffL
        playedFrames += (head - lastHead) and 0xffff_ffffL
        lastHead = head
        return (writtenBytes - playedFrames * frameBytes).coerceAtLeast(0)
    }

    fun shouldRebuffer(isMedia: Boolean, playing: Boolean, underrunSinceStart: Boolean,
        compressedQueueEmpty: Boolean, rawHead: Int): Boolean =
        isMedia && playing && underrunSinceStart && compressedQueueEmpty && queuedBytes(rawHead) == 0L
}
