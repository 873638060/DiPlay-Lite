package com.shilapi.xcertplay.media

import org.junit.Assert.*
import org.junit.Test

class PromptTailDiagnosticsTest {
    private fun pcm(vararg samples: Int) = ByteArray(samples.size * 2) { index ->
        (samples[index / 2] shr ((index % 2) * 8)).toByte()
    }

    @Test fun timedOutWritesDoNotCountTheIdleGapUntilTheNextPacket() {
        val stats = PromptTailDiagnostics(48_000, 2)
        val data = pcm(300)
        stats.offer(2)
        stats.write(data, 0, 0, 0L)
        stats.write(data, 0, 0, 650_000_000L)
        stats.endZeroStreak(650_000_000L)
        stats.offer(2)
        stats.write(data, 0, 2, 2_000_000_000L)
        val result = stats.finish("drained", 1, 2_001_000_000L)
        assertEquals(650L, result.zeroStreakMs)
        assertEquals(2L, result.unwrittenBytes)
    }

    @Test fun drainingBeforeDeadlineIsNotReclassifiedDuringCleanup() {
        val tail = PromptTail()
        val stats = PromptTailDiagnostics(48_000, 2)
        val bytes = pcm(800)
        stats.offer(bytes.size)
        stats.write(bytes, 0, bytes.size, 0)
        tail.finish(0)
        val now = 479_000_000L
        assertTrue(tail.finished(now, true, 0))
        val end = stats.finish(if (tail.expired(now)) "deadline" else "drained", 1, now)
        assertTrue(tail.expired(481_000_000L))
        assertSame(end, stats.finish("deadline", 0, 481_000_000L))
        assertEquals("drained", end.reason)
        assertEquals(1L, end.tailHeadFrames)
        assertEquals(0L, end.tailSignalMs)
    }

    @Test fun pendingSilenceAndLowLevelNoiseDoNotCountAsRemainingSignal() {
        val stats = PromptTailDiagnostics(48_000, 2)
        val bytes = pcm(17, 0, -16, 16, -1)
        stats.offer(bytes.size)
        assertEquals(17, stats.write(bytes, 0, bytes.size, 0))
        val end = stats.finish("deadline", 1, 480_000_000L)
        assertEquals(8L, end.pendingBytes)
        assertEquals(1L, end.tailSignalFrame)
        assertEquals(0L, end.tailSignalMs)
        assertEquals(0L, end.unwrittenBytes)
    }

    @Test fun stereoUsesLastActiveChannelAndExclusiveFrameEndAcrossPartialWrites() {
        val stats = PromptTailDiagnostics(1_000, 4)
        val data = pcm(300, 0, 0, -200, 0, 0, -32768, 0, 0, 400)
        stats.offer(16)
        assertEquals(200, stats.write(data, 2, 8, 0))
        assertEquals(32768, stats.write(data, 10, 4, 100))
        assertEquals(0, stats.write(data, 14, 4, 200))
        val end = stats.finish("deadline", 1, 480_000_000L)
        assertEquals(3L, end.tailSignalFrame)
        assertEquals(2L, end.tailSignalMs)
        assertEquals(12L, end.pendingBytes)
        assertEquals(0L, end.unwrittenBytes)
    }

    @Test fun deadlineDuringZeroWritesSeparatesUnwrittenBytesFromQueuedFrames() {
        val stats = PromptTailDiagnostics(48_000, 2)
        val data = pcm(-17, 0, 1_200)
        stats.offer(data.size)
        stats.write(data, 0, 2, 0)
        stats.write(data, 2, 0, 10_000_000L)
        stats.write(data, 2, 2, 16_000_000L)
        stats.write(data, 4, 0, 450_000_000L)
        stats.write(data, 4, 0, 476_000_000L)
        val end = stats.finish("deadline", 0, 480_000_000L)
        assertEquals(2L, end.unwrittenBytes)
        assertEquals(4L, end.pendingBytes)
        assertEquals(30L, end.zeroStreakMs)
        assertEquals(1L, end.tailSignalFrame)
        assertEquals(1L, end.tailSignalMs)
    }

    @Test fun failedWriteDoesNotConsumeSamplesOrLeaveAStreakRunning() {
        val stats = PromptTailDiagnostics(48_000, 2)
        val data = pcm(1_200, 300)
        stats.offer(data.size)
        stats.write(data, 0, 0, 0)
        stats.write(data, 0, -3, 12_000_000L)
        stats.offer(2)
        stats.write(data, 0, 2, 90_000_000L)
        val end = stats.finish("error", null, 170_000_000L)
        assertEquals("error", end.reason)
        assertEquals(4L, end.unwrittenBytes)
        assertEquals(12L, end.zeroStreakMs)
        assertEquals(-1L, end.tailHeadFrames)
        assertEquals(-1L, end.tailSignalMs)
    }

    @Test fun missingOrImplausibleTrackEvidenceStaysUnknown() {
        val data = pcm(1_000)
        for (head in listOf(null, -1, 4)) {
            val stats = PromptTailDiagnostics(48_000, 2)
            stats.offer(data.size)
            stats.write(data, 0, data.size, 100)
            assertEquals(-1L, stats.finish("deadline", head, 500).tailSignalMs)
        }
        val empty = PromptTailDiagnostics(48_000, 2).finish("cancelled", 0, 0)
        assertEquals(-1L, empty.tailSignalMs)
        val partialFrame = PromptTailDiagnostics(48_000, 4)
        partialFrame.offer(data.size)
        partialFrame.write(data, 0, data.size, 0)
        assertEquals(-1L, partialFrame.finish("deadline", 0, 0).tailSignalMs)
    }

    @Test fun newPromptDoesNotInheritCancelledSignalOrCounters() {
        val cancelled = PromptTailDiagnostics(48_000, 2)
        cancelled.offer(4)
        cancelled.write(pcm(1_000), 0, 2, 0)
        cancelled.write(pcm(0), 0, 0, 50_000_000L)
        val old = cancelled.finish("cancelled", 0, 100_000_000L)
        assertEquals(50L, old.zeroStreakMs)
        assertEquals(2L, old.unwrittenBytes)
        val next = PromptTailDiagnostics(48_000, 2)
        next.offer(2)
        next.write(pcm(0), 0, 2, 0)
        assertEquals("tailHeadFrames=0 tailSignalFrame=0 tailSignalMs=0 unwrittenBytes=0 zeroStreakMs=0",
            next.finish("deadline", 0, 100).fields())
    }

    @Test fun singlePassPeakMatchesExistingWindowMetricAcrossOffsetsAndChunkBoundaries() {
        val random = java.util.Random(3561)
        val stats = PromptTailDiagnostics(48_000, 2)
        val buffer = ByteArray(384)
        var totalFrames = 0L
        var signalFrame = 0L
        repeat(500) { chunk ->
            random.nextBytes(buffer)
            val offset = random.nextInt(8)
            val frames = random.nextInt(176) + 1
            val count = frames * 2
            val muted = random.nextInt(frames + 1)
            buffer.fill(0, offset + count - muted * 2, offset + count)
            for (frame in 0 until frames) {
                val index = offset + frame * 2
                if (pcm16Peak(buffer, index, 2) > 16) signalFrame = totalFrames + frame + 1
            }
            stats.offer(count)
            assertEquals(pcm16Peak(buffer, offset, count), stats.write(buffer, offset, count, chunk.toLong()))
            totalFrames += frames
        }
        val end = stats.finish("deadline", 0, 500)
        assertEquals(totalFrames * 2L, end.pendingBytes)
        assertEquals(signalFrame, end.tailSignalFrame)
        assertEquals((signalFrame + 47) / 48, end.tailSignalMs)
    }
}
