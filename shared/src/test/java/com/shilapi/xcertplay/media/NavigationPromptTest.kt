package com.shilapi.xcertplay.media

import org.junit.Assert.*
import org.junit.Test

class NavigationPromptTest {
    @Test fun navigationGetsThreePacketsAndMediaKeepsItsOwnThreshold() {
        val nav = MediaAudioBuffer.plan(false, 48000, 1, 4096, 1000, navigation = true)
        assertEquals(5760, nav.startBytes)
        assertEquals(16384, nav.trackBufferBytes)
        assertEquals(4096, MediaAudioBuffer.plan(false, 48000, 1, 4096, 1000).startBytes)
        assertEquals(96000, MediaAudioBuffer.plan(true, 48000, 1, 4096, 1000, navigation = true).startBytes)
    }

    @Test fun normalEndWaitsForTrackButDoesNotHoldTheNextPrompt() {
        val tail = PromptTail()
        assertFalse(tail.finished(0, true, 0))
        tail.finish(10)
        assertFalse(tail.finished(40_000_010, false, 0))
        assertFalse(tail.finished(40_000_010, true, 1))
        assertTrue(tail.finished(40_000_010, true, 0))
        assertTrue(tail.expired(480_000_010))
        assertTrue(tail.finished(480_000_010, false, 800))
    }

    @Test fun repairsOneReversedPairAcrossWrapAndRejectsDuplicates() {
        val got = mutableListOf<Int>()
        val order = PromptOrder<Int> { got.add(it) }
        for (seq in listOf(65534, 0, 65535, 0, 1)) order.offer(seq, seq, 0)
        assertEquals(listOf(65534, 65535, 0, 1), got)
        assertEquals(1, order.repaired)
        assertEquals(1, order.duplicates)
    }

    @Test fun latePacketsCannotDelayLongGapsOrTheEndOfTheStream() {
        val got = mutableListOf<Int>()
        val order = PromptOrder<Int> { got.add(it) }
        order.offer(1, 1, 0)
        order.offer(3, 3, 1)
        order.flush(10_000_001)
        assertEquals(listOf(1, 3), got)
        order.offer(2, 2, 11_000_000)
        order.offer(21, 21, 12_000_000)
        order.offer(23, 23, 13_000_000)
        order.flush(13_000_000, ending = true)
        assertEquals(listOf(1, 3, 21, 23), got)
    }

    @Test fun gapConcealerFadesShortGapsAndPadsBoundedSilenceForLongGaps() {
        val concealer = PromptGapConcealer()
        val frame = ByteArray(16)
        for (i in 0 until 8) {
            val s = 10_000
            frame[i * 2] = (s and 0xff).toByte()
            frame[i * 2 + 1] = ((s shr 8) and 0xff).toByte()
        }
        concealer.recordFrame(frame, 0, frame.size)

        val shortOut = mutableListOf<ByteArray>()
        assertEquals(2, concealer.conceal(2) { buf, len -> shortOut.add(buf.copyOf(len)) })
        assertEquals(2, shortOut.size)
        val firstSample0 = (shortOut[0][0].toInt() and 0xff) or (shortOut[0][1].toInt() shl 8)
        val secondSampleEnd = (shortOut[1][14].toInt() and 0xff) or (shortOut[1][15].toInt() shl 8)
        assertEquals(6000, firstSample0)
        assertEquals(0, secondSampleEnd)

        val longOut = mutableListOf<ByteArray>()
        assertEquals(10, concealer.conceal(16) { buf, len -> longOut.add(buf.copyOf(len)) })
        assertEquals(10, longOut.size)
        assertTrue(longOut.drop(1).all { packet -> packet.all { it == 0.toByte() } })
        assertEquals(12, concealer.concealedPackets)
    }

    @Test fun orderReportsMissingGapBeforeDeliveringNextPacket() {
        val events = mutableListOf<String>()
        val order = PromptOrder<Int>(
            holdNs = 10_000_000L,
            onGap = { gap -> events.add("gap:$gap") },
            deliver = { item -> events.add("pkt:$item") },
        )
        order.offer(10, 10, 0)
        order.offer(15, 15, 1)
        assertEquals(listOf("pkt:10", "gap:4", "pkt:15"), events)
    }
}
