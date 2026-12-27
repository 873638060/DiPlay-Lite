package com.shilapi.xcertplay.media

// Scalar snapshots shared with diplay-core/navigation.rs. All payloads stay on the audio worker.
private const val OFFER = 1
private const val REPAIR = 2
private const val FLUSH = 3
private const val EMIT = 4
private const val CONCEAL = 5
private const val DEADLINE = 6
private const val DRAIN = 7
private const val RECENT_LOSS = 8
private const val OFFER_AND_EMIT = 9

private fun Boolean.asDecision() = if (this) 1L else 0L

/** Shared teardown signal. The audio worker owns all AudioTrack and decoder operations. */
internal class PromptTail {
    @Volatile private var startNs: Long? = null
    val ending get() = startNs != null
    fun finish(now: Long) { startNs = now }
    fun expired(now: Long): Boolean {
        // The worker also polls this method for ordinary playback. Only observe an armed tail.
        val elapsed = now - (startNs ?: return false)
        val expired = elapsed >= 480_000_000L
        MediaShadow.navigation?.check(DEADLINE, expired.asDecision(), a = elapsed)
        return expired
    }

    fun finished(now: Long, empty: Boolean, pendingBytes: Long): Boolean {
        if (expired(now)) return true
        val elapsed = now - (startNs ?: return false)
        val drained = empty && pendingBytes == 0L && elapsed >= 40_000_000L
        MediaShadow.navigation?.check(DRAIN, drained.asDecision(), flags = if (empty) 1 else 0,
            a = elapsed, b = pendingBytes)
        return drained
    }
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
            val elapsed = now - heldAt
            val repair = seq == expected && elapsed <= holdNs
            MediaShadow.navigation?.check(REPAIR, repair.asDecision(), a = expected.toLong(),
                b = seq.toLong(), c = elapsed, d = holdNs)
            if (repair) {
                emit(seq, item)
                repaired++
                flush(now, ending = true)
                return
            }
            flush(now, ending = true)
        }
        val delta = if (expected == -1) 0 else (seq - expected) and 0xffff
        val action = when (delta) {
            1 -> HOLD
            in 0xffc0..0xffff -> DUPLICATE
            else -> DELIVER
        }
        if (action != DELIVER) {
            MediaShadow.navigation?.check(OFFER, action, a = expected.toLong(), b = seq.toLong())
        }
        when (action) {
            HOLD -> {
                pending = item
                pendingSeq = seq
                heldAt = now
            }
            DUPLICATE -> duplicates++
            else -> emit(seq, item, direct = true)
        }
    }

    fun flush(now: Long, ending: Boolean = false) {
        val item = pending ?: return
        val elapsed = now - heldAt
        val release = ending || elapsed >= holdNs
        MediaShadow.navigation?.check(FLUSH, release.asDecision(), flags = if (ending) 1 else 0,
            a = elapsed, b = holdNs)
        if (!release) return
        pending = null
        emit(pendingSeq, item)
    }

    private fun emit(seq: Int, item: T, direct: Boolean = false) {
        val prior = expected
        val delta = if (prior < 0) 0 else (seq - prior) and 0xffff
        val gap = if (delta in 1..0x7fff) delta else 0
        if (gap > 0) {
            missing += gap
            onGap(gap)
        }
        expected = (seq + 1) and 0xffff
        // For immediate delivery compare both decisions in one JNI call. A held packet's
        // original offer happened earlier, so repair and flush still compare EMIT alone.
        MediaShadow.navigation?.let { observer ->
            val result = (gap.toLong() shl 16) or expected.toLong()
            observer.check(if (direct) OFFER_AND_EMIT else EMIT,
                if (direct) result shl 2 else result, a = prior.toLong(), b = seq.toLong())
        }
        deliver(item)
    }

    private companion object {
        const val DELIVER = 0L
        const val HOLD = 1L
        const val DUPLICATE = 2L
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
        val length = lastLength
        val count = if (missingPackets <= 0 || length < 2) 0 else minOf(missingPackets, MAX_CONCEAL_PACKETS)
        val shortGap = missingPackets <= SHORT_GAP_MAX_PACKETS
        MediaShadow.navigation?.check(CONCEAL, (count.toLong() shl 1) or (count > 0 && shortGap).asDecision(),
            a = missingPackets.toLong(), b = length.toLong())
        if (count == 0) return 0
        if (workBuffer.size < length) workBuffer = ByteArray(length)
        if (silenceBuffer.size < length) silenceBuffer = ByteArray(length)
        if (shortGap) {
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

    fun active(nowMs: Long): Boolean {
        val last = lastMs
        val elapsed = if (last == null) 0L else nowMs - last
        val active = last != null && elapsed in 0L until 30_000L
        MediaShadow.navigation?.check(RECENT_LOSS, active.asDecision(), flags = if (last != null) 1 else 0,
            a = elapsed)
        return active
    }
}
