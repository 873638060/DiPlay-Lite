package com.shilapi.xcertplay.media

/** Visit each accepted PCM16-LE sample once. An odd trailing byte has no complete sample. */
internal inline fun scanPcm16Peak(
    data: ByteArray, offset: Int, length: Int, observe: (byteIndex: Int, magnitude: Int) -> Unit,
): Int {
    var peak = 0
    var i = offset
    val end = offset + length - 1
    while (i < end) {
        val sample = (data[i].toInt() and 0xff) or (data[i + 1].toInt() shl 8)
        val magnitude = if (sample < 0) -sample else sample
        if (magnitude > peak) peak = magnitude
        observe(i, magnitude)
        i += 2
    }
    return peak
}

/**
 * One prompt, owned solely by its AudioRenderer worker. Never retain PCM or infer audibility.
 * Count only writes accepted by the track, including any faded concealment. The signal threshold
 * matches the navigation focus gate. Distances refer to frame ends on the track's own timeline.
 */
internal class PromptTailDiagnostics(private val sampleRate: Int, private val frameBytes: Int) {
    private var offered = 0L
    private var written = 0L
    private var signalFrame = 0L
    private var aligned = true
    private var inZeroStreak = false
    private var zeroStartNs = 0L
    private var longestZeroNs = 0L

    var result: Result? = null
        private set

    data class Result(
        val reason: String,
        val pendingBytes: Long,
        val tailHeadFrames: Long,
        val tailSignalFrame: Long,
        val tailSignalMs: Long,
        val unwrittenBytes: Long,
        val zeroStreakMs: Long,
    ) {
        fun fields(): String = "tailHeadFrames=$tailHeadFrames tailSignalFrame=$tailSignalFrame " +
            "tailSignalMs=$tailSignalMs unwrittenBytes=$unwrittenBytes zeroStreakMs=$zeroStreakMs"
    }

    /** Once per PCM chunk, including chunks stopped during a partial write or a blocked retry. */
    fun offer(length: Int) {
        offered += length
    }

    /** Called once per non-blocking write. Returns the same peak used by the window counters. */
    fun write(data: ByteArray, offset: Int, count: Int, startedNs: Long): Int {
        if (count == 0) {
            if (!inZeroStreak) zeroStartNs = startedNs
            inZeroStreak = true
            return 0
        }
        endZeroStreak(startedNs)
        if (count < 0) return 0
        if (count % frameBytes != 0) aligned = false
        var lastSignalByte = -1
        val peak = scanPcm16Peak(data, offset, count) { index, magnitude ->
            if (magnitude > 16) lastSignalByte = index - offset
        }
        if (lastSignalByte >= 0) signalFrame = (written + lastSignalByte) / frameBytes + 1
        written += count
        return peak
    }

    // Stop timing the blocked write even if the next packet arrives much later.
    fun endZeroStreak(nowNs: Long) {
        if (inZeroStreak) longestZeroNs = maxOf(longestZeroNs, nowNs - zeroStartNs)
        inZeroStreak = false
    }

    /** Freeze the first decision and playback sample. Cleanup can run after the deadline. */
    fun finish(reason: String, rawHead: Int?, nowNs: Long): Result {
        result?.let { return it }
        endZeroStreak(nowNs)
        val frames = written / frameBytes
        // A prompt has one fresh track. A head beyond the writes or an ambiguous wrap is unknown.
        val head = if (rawHead == null) -1L else rawHead.toLong() and 0xffff_ffffL
        val known = aligned && frames <= 0xffff_ffffL && head in 0..frames
        val signalMs = if (!known || written == 0L || sampleRate <= 0) -1L else {
            val remaining = (signalFrame - head).coerceAtLeast(0L)
            (remaining * 1000L + sampleRate - 1) / sampleRate
        }
        return Result(
            reason,
            pendingBytes = if (known) written - head * frameBytes else 0L,
            tailHeadFrames = if (known) head else -1L,
            tailSignalFrame = if (aligned && written > 0L) signalFrame else -1L,
            tailSignalMs = signalMs,
            unwrittenBytes = (offered - written).coerceAtLeast(0L),
            zeroStreakMs = longestZeroNs / 1_000_000L,
        ).also { result = it }
    }
}
