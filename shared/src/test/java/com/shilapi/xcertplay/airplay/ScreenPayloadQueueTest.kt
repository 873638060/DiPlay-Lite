package com.shilapi.xcertplay.airplay

import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class ScreenPayloadQueueTest {
    @Test fun countAndBytesLimitTheSameOrderedQueue() {
        val queue = ScreenPayloadQueue<ByteArray>(2, 8) { it.size }
        val frame = ByteArray(6)
        val config = ByteArray(2)
        assertTrue(queue.offer(frame, 0))
        assertFalse(queue.offer(ByteArray(3), 0))
        assertTrue(queue.offer(config, null))
        assertFalse(queue.offer(ByteArray(0), 0))
        assertSame(frame, queue.take())
        assertTrue(queue.offer(frame, 0))
        assertSame(config, queue.take())
        assertSame(frame, queue.take())
    }

    @Test fun closeWakesBothProducerAndConsumer() {
        val full = ScreenPayloadQueue<Int>(1, 8) { it }
        val empty = ScreenPayloadQueue<Int>(1, 8) { it }
        assertTrue(full.offer(8, 0))
        val producer = FutureTask(Callable { full.offer(1, null) })
        val consumer = FutureTask(Callable { empty.take() })
        Thread(producer).apply { isDaemon = true; start() }
        Thread(consumer).apply { isDaemon = true; start() }
        full.close()
        empty.close()
        assertFalse(producer.get(1, TimeUnit.SECONDS))
        assertNull(consumer.get(1, TimeUnit.SECONDS))
        assertNull(full.take())
    }
}
