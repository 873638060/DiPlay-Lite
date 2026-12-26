package com.shilapi.xcertplay.media

/** Shared teardown signal. The audio worker owns all AudioTrack and decoder operations. */
internal class PromptTail {
    @Volatile private var startNs: Long? = null
    val ending get() = startNs != null
    fun finish(now: Long) { startNs = now }
    fun expired(now: Long) = startNs?.let { now - it >= 480_000_000L } == true
    fun finished(now: Long, empty: Boolean, pendingBytes: Long): Boolean =
        expired(now) || (empty && pendingBytes == 0L && startNs?.let { now - it >= 40_000_000L } == true)
}

/** Hold just one authenticated payload for a reversed pair. No waiting on in-order packets or bursts of loss. */
internal class PromptOrder<T : Any>(
    private val holdNs: Long = 10_000_000L,
    private val onGap: (Int) -> Unit = {},
    private val deliver: (T) -> Unit,
) {
    var missing = 0
        private set
    private var expected = -1
    private var pending: T? = null
    private var pendingSeq = 0
    private var heldAt = 0L
    var repaired = 0
        private set
    var duplicates = 0
        private set

    fun offer(seq: Int, item: T, now: Long) {
        if (pending != null) {
            if (seq == expected && now - heldAt <= holdNs) {
                emit(seq, item)
                repaired++
                flush(now, ending = true)
                return
            }
            flush(now, ending = true)
        }
        val delta = if (expected == -1) 0 else (seq - expected) and 0xffff
        when (delta) {
            1 -> {
                pending = item
                pendingSeq = seq
                heldAt = now
            }
            in 0xffc0..0xffff -> duplicates++
            else -> emit(seq, item)
        }
    }

    fun flush(now: Long, ending: Boolean = false) {
        val item = pending ?: return
        if (!ending && now - heldAt < holdNs) return
        pending = null
        emit(pendingSeq, item)
    }

    private fun emit(seq: Int, item: T) {
        if (expected >= 0) {
            val gap = (seq - expected) and 0xffff
            if (gap in 1..0x7fff) {
                missing += gap
                onGap(gap)
            }
        }
        expected = (seq + 1) and 0xffff
        deliver(item)
    }
}

/**
 * Preserves timeline cadence across UDP packet loss in navigation prompts by fading out the last
 * decoded PCM frame and padding bounded silence for longer gaps, avoiding abrupt clicks and
 * compressed syllables. Cannot synthesize lost speech.
 */
internal class PromptGapConcealer {
    private var lastFrame = ByteArray(0)
    private var lastLength = 0
    private var workBuffer = ByteArray(0)
    private var silenceBuffer = ByteArray(0)
    var concealedPackets = 0
        private set

    fun recordFrame(pcm: ByteArray, offset: Int, length: Int) {
        if (length < 2 || length > MAX_FRAME_BYTES) return
        val aligned = length and 1.inv()
        if (lastFrame.size < aligned) lastFrame = ByteArray(aligned)
        pcm.copyInto(lastFrame, destinationOffset = 0, startIndex = offset, endIndex = offset + aligned)
        lastLength = aligned
    }

    fun conceal(missingPackets: Int, emit: (ByteArray, Int) -> Unit): Int {
        if (missingPackets <= 0 || lastLength < 2) return 0
        val count = minOf(missingPackets, MAX_CONCEAL_PACKETS)
        val length = lastLength
        if (workBuffer.size < length) workBuffer = ByteArray(length)
        if (silenceBuffer.size < length) silenceBuffer = ByteArray(length)
        if (missingPackets <= SHORT_GAP_MAX_PACKETS) {
            for (index in 0 until count) {
                when (index) {
                    0 -> {
                        fillFaded(length, startGain = 0.60, endGain = 0.20)
                        emit(workBuffer, length)
                    }
                    1 -> {
                        fillFaded(length, startGain = 0.20, endGain = 0.0)
                        emit(workBuffer, length)
                    }
                    else -> emit(silenceBuffer, length)
                }
            }
        } else {
            fillFaded(length, startGain = 0.50, endGain = 0.0)
            emit(workBuffer, length)
            for (index in 1 until count) {
                emit(silenceBuffer, length)
            }
        }
        concealedPackets += count
        return count
    }

    private fun fillFaded(length: Int, startGain: Double, endGain: Double) {
        val sampleCount = length / 2
        val denom = maxOf(1, sampleCount - 1).toDouble()
        var byteIndex = 0
        for (s in 0 until sampleCount) {
            val gain = startGain + (endGain - startGain) * (s / denom)
            val sample = (lastFrame[byteIndex].toInt() and 0xff) or (lastFrame[byteIndex + 1].toInt() shl 8)
            val scaled = (sample * gain).toInt().coerceIn(-32768, 32767)
            workBuffer[byteIndex] = (scaled and 0xff).toByte()
            workBuffer[byteIndex + 1] = ((scaled shr 8) and 0xff).toByte()
            byteIndex += 2
        }
    }

    internal companion object {
        internal const val SHORT_GAP_MAX_PACKETS = 3
        internal const val MAX_CONCEAL_PACKETS = 10
        private const val MAX_FRAME_BYTES = 16_384
    }
}

/** Shared only by prompts from this media sink. Never change a playing track's threshold. */
internal class PromptLossWindow {
    @Volatile private var lastMs: Long? = null
    private val totalMissing = java.util.concurrent.atomic.AtomicInteger()
    private val totalConcealed = java.util.concurrent.atomic.AtomicInteger()

    fun note(nowMs: Long) { lastMs = nowMs }

    fun noteLoss(nowMs: Long, missingDelta: Int, concealedDelta: Int) {
        lastMs = nowMs
        if (missingDelta > 0) totalMissing.addAndGet(missingDelta)
        if (concealedDelta > 0) totalConcealed.addAndGet(concealedDelta)
    }

    fun snapshot(): Pair<Int, Int> = totalMissing.get() to totalConcealed.get()

    fun active(nowMs: Long) = lastMs?.let { nowMs - it in 0L until 30_000L } == true
}
