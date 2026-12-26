package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.airplay.RtspMessage
import com.shilapi.xcertplay.transport.Iap2LinkEngine
import org.junit.Assert.*
import org.junit.Test

class ProtocolShadowTest {
    @Test fun fragmentedAndCoalescedBodiesUseRemainingByteCount() {
        val header = "SET_PARAMETER / RTSP/1.0\r\nContent-Length: 4\r\n\r\n".toByteArray()
        val data = byteArrayOf(1, 2, 3, 4)
        val prefix = header + data.copyOf(3)
        val partial = RtspMessage.parseMessages(prefix)
        assertTrue(partial.messages.isEmpty())
        assertArrayEquals(prefix, partial.rest)
        val full = RtspMessage.parseMessages(partial.rest + 4.toByte() + header + data)
        assertEquals(2, full.messages.size)
        assertArrayEquals(data, full.messages.first().body)
        assertTrue(full.rest.isEmpty())
    }

    @Test fun impossibleMessageCannotStayInThePartialReadBuffer() {
        val longBody = "POST / RTSP/1.0\r\nContent-Length: 2147483647\r\n\r\n".toByteArray()
        val preceding = "OPTIONS * RTSP/1.0\r\n\r\n".toByteArray()
        for (input in listOf(longBody, preceding + longBody)) {
            assertThrows(IllegalArgumentException::class.java) { RtspMessage.parseMessages(input) }
        }
    }

    @Test fun rustChecksLiveLinkDecisionsAcrossWrapReorderAndAcknowledgement() {
        val observer = hostMediaShadow(MediaShadow.link)
        val before = observer.checked
        val engine = Iap2LinkEngine()
        engine.start(true, 0L)
        engine.takeOutput()
        val id = Iap2LinkEngine.CONTROL_SESSION_ID
        val sync = Iap2LinkEngine.SynchronizationPayload(8, 4096, 2000, 500, 4, 3,
            listOf(Iap2LinkEngine.SessionDescriptor(id, 0, 2)))
        engine.feed(packet(0xc0, 254, 99, 0, sync.encode()), 1L)
        assertTrue(engine.writable())
        while (engine.pollEvent() != null) Unit
        engine.takeOutput()
        engine.sendControl(byteArrayOf(5), 2L)
        val ack = engine.takeOutput()[5].toInt() and 0xff
        val second = packet(0x40, 0, ack, id, byteArrayOf(2))
        val first = packet(0x40, 255, ack, id, byteArrayOf(1))
        engine.feed(second.copyOf(5), 3L)
        engine.feed(second.copyOfRange(5, second.size) + first, 4L)
        assertEquals(0, engine.unacknowledgedCount())
        val seen = mutableListOf<Int>()
        while (true) {
            val event = engine.pollEvent() ?: break
            if (event is Iap2LinkEngine.Event.Control) seen.add(event.bytes.single().toInt())
        }
        assertEquals(listOf(1, 2), seen)
        assertTrue(observer.checked >= before + 3)
        val after = observer.checked
        fragmentedAndCoalescedBodiesUseRemainingByteCount()
        assertEquals(after + 3, observer.checked)
        assertEquals(0L, observer.differences)
    }

    private fun packet(control: Int, seq: Int, ack: Int, session: Int, body: ByteArray): ByteArray {
        val n = 10 + body.size
        val header = byteArrayOf(0xff.toByte(), 0x5a, (n ushr 8).toByte(), n.toByte(),
            control.toByte(), seq.toByte(), ack.toByte(), session.toByte())
        return header + checksum(header) + body + checksum(body)
    }

    private fun checksum(bytes: ByteArray) = (-bytes.sumOf { it.toInt() and 255 }).toByte()
}
