package com.shilapi.xcertplay.airplay

import com.shilapi.xcertplay.media.MediaShadow
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** One reader and one decrypt worker. Config and encrypted frames share the same FIFO. */
internal class ScreenPayloadQueue<T : Any>(
    private val capacity: Int,
    private val maxBytes: Int,
    private val sizeOf: (T) -> Int,
) {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val items = ArrayDeque<T>()
    private var bytes = 0
    private var closed = false

    fun offer(item: T, timeoutMs: Long?): Boolean = lock.withLock {
        val size = sizeOf(item)
        var remaining = if (timeoutMs == null) Long.MAX_VALUE else TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            val full = items.size >= capacity || size > maxBytes - bytes
            // A zero timeout still allows an immediate offer when there is space.
            val reject = closed || size !in 0..maxBytes || (full && remaining <= 0)
            MediaShadow.video?.check(
                25, when {
                    reject -> 2L
                    full -> 1L
                    else -> 0L
                },
                flags = (if (closed) 1 else 0) or (if (remaining <= 0L) 2 else 0),
                a = capacity.toLong() - items.size, b = maxBytes.toLong(), c = bytes.toLong(), d = size.toLong(),
            )
            if (reject) return false
            if (!full) break
            if (timeoutMs == null) changed.await() else remaining = changed.awaitNanos(remaining)
        }
        items.addLast(item)
        bytes += size
        changed.signalAll()
        true
    }

    fun take(): T? = lock.withLock {
        while (!closed && items.isEmpty()) changed.await()
        val item = items.pollFirst() ?: return null
        bytes -= sizeOf(item)
        changed.signalAll()
        item
    }

    fun close() = lock.withLock {
        closed = true
        items.clear()
        bytes = 0
        changed.signalAll()
    }
}
