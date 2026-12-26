package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.airplay.AirPlayContact
import com.shilapi.xcertplay.airplay.ScreenPayloadQueue
import com.shilapi.xcertplay.airplay.VideoCodec
import com.shilapi.xcertplay.media.TouchMoveCoalescer.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PresentationShadowTest {
    private fun observe(domain: MediaShadow?, checks: Long, exercise: () -> Unit) {
        val observer = hostMediaShadow(domain)
        val before = observer.checked
        val differences = observer.differences
        exercise()
        assertEquals(checks, observer.checked - before)
        assertEquals(0L, observer.differences - differences)
    }

    @Test fun decodeLimitKeepsControlJobsAndSignalsRecoveryBeforeAccepting() = observe(MediaShadow.video, 5) {
        val queue = VideoDecodeQueue(maxFrames = 2, maxBytes = 4)
        val config = VideoJob.Config(VideoCodec.H264, byteArrayOf(1))
        val next = VideoJob.Frame(ByteArray(1))
        queue.offer(config)
        queue.offer(VideoJob.Frame(ByteArray(2)))
        queue.offer(VideoJob.StreamChanged)
        queue.offer(VideoJob.Frame(ByteArray(2)))
        queue.offer(next)
        assertSame(config, queue.poll(0))
        assertSame(VideoJob.StreamChanged, queue.poll(0))
        assertSame(VideoJob.Resync, queue.poll(0))
        queue.offer(VideoJob.Frame(ByteArray(4)))
        assertSame(VideoJob.Resync, queue.poll(0))
        queue.offer(VideoJob.Frame(ByteArray(5)))
        assertEquals(listOf(VideoJob.Resync), queue.drain())
    }

    @Test fun expiredPictureBreaksReferencesUntilAKeyframeIsActuallyQueued() = observe(MediaShadow.video, 8) {
        val predicted = byteArrayOf(0, 0, 0, 1, 0x41, 1)
        val idr = byteArrayOf(0, 0, 0, 1, 0x65, 1)
        val chain = VideoReferenceChain()
        val job = VideoJob.Frame(predicted, receivedNs = 1)
        assertFalse(job.isOverAge(800_000_001, 800_000_000))
        assertTrue(job.isOverAge(800_000_002, 800_000_000))
        assertFalse(job.copy(receivedNs = Long.MAX_VALUE).isOverAge(Long.MIN_VALUE, 1))
        assertFalse(chain.accepts(predicted, VideoCodec.H264))
        assertTrue(chain.accepts(idr, VideoCodec.H264))
        assertFalse(chain.accepts(predicted, VideoCodec.H264))
        chain.onQueued()
        assertTrue(chain.accepts(predicted, VideoCodec.H264))
        chain.onReferenceLost()
        assertFalse(chain.accepts(predicted, VideoCodec.H264))
    }

    @Test fun payloadLimitUsesBothSlotsAndBytesEvenWithZeroTimeout() = observe(MediaShadow.video, 8) {
        val queue = ScreenPayloadQueue<Int>(2, 4) { it }
        assertTrue(queue.offer(3, 0))
        assertFalse(queue.offer(2, 0))
        assertTrue(queue.offer(1, 0))
        assertFalse(queue.offer(0, 0))
        assertEquals(3, queue.take())
        assertTrue(queue.offer(3, null))
        assertFalse(queue.offer(5, null))
        assertFalse(queue.offer(-1, null))
        queue.close()
        assertFalse(queue.offer(1, null))
        assertNull(queue.take())
    }

    @Test fun wirelessSkipsAtMostTwoAndDoesNotExtendTheWindowOnShortGaps() = observe(MediaShadow.video, 12) {
        val burst = WirelessVideoBurst()
        burst.input(300, 249)
        assertFalse(burst.skip(301, 2, 0))
        burst.input(600, 250)
        assertFalse(burst.skip(601, 1, 0))
        assertFalse(burst.skip(602, 2, 12))
        assertFalse(burst.skip(603, 2, -1))
        assertTrue(burst.skip(604, 2, 0))
        assertTrue(burst.skip(799, 2, 11))
        assertFalse(burst.skip(799, 2, 0))
        burst.input(1000, 250)
        burst.input(1100, 100)
        assertFalse(burst.skip(1200, 2, 0))
    }

    @Test fun staleCallbackCannotTakeTheNextGesturesLatestCoordinates() = observe(MediaShadow.touch, 10) {
        val input = TouchMoveCoalescer()
        val finger = AirPlayContact(id = 1, x = 0.1, y = 0.4, down = true)
        val latest = listOf(finger.copy(x = 0.9))
        assertSame(Action.SendImmediately, input.submit(listOf(finger)))
        val old = input.submit(listOf(finger.copy(x = 0.2))) as Action.ScheduleMove
        assertSame(Action.SendImmediately, input.submit(listOf(finger.copy(down = false))))
        assertSame(Action.SendImmediately, input.submit(listOf(finger)))
        val current = input.submit(listOf(finger.copy(x = 0.7))) as Action.ScheduleMove
        assertSame(Action.Coalesced, input.submit(latest))
        assertNull(input.takePendingMove(old.generation))
        assertSame(latest, input.takePendingMove(current.generation))
        assertNull(input.takePendingMove(current.generation))
        assertSame(Action.SendImmediately, input.submit(emptyList()))
    }

    // Also run in ordinary builds. Signature storage must be independent of the caller's list.
    @Test fun orderedPointerChangesAndRepeatedLiftAreNotMoves() {
        val input = TouchMoveCoalescer()
        val first = AirPlayContact(id = Int.MIN_VALUE, x = 0.1, y = 0.2, down = true)
        val second = first.copy(id = 0)
        val contacts = mutableListOf(first, second)
        assertSame(Action.SendImmediately, input.submit(contacts))
        val old = input.submit(contacts) as Action.ScheduleMove
        contacts.reverse()
        assertSame(Action.SendImmediately, input.submit(contacts))
        assertNull(input.takePendingMove(old.generation))
        contacts[0] = second.copy(down = false)
        assertSame(Action.SendImmediately, input.submit(contacts))
        val scheduled = input.submit(contacts) as Action.ScheduleMove
        assertSame(contacts, input.takePendingMove(scheduled.generation))
        val next = input.submit(contacts) as Action.ScheduleMove
        assertEquals(scheduled.generation, next.generation)
        contacts[1] = first.copy(down = false)
        assertSame(Action.SendImmediately, input.submit(contacts))
        assertSame(Action.SendImmediately, input.submit(contacts))
        assertNull(input.takePendingMove(next.generation))
    }
}
