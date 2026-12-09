package com.shilapi.xcertplay.airplay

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
        if (size !in 0..maxBytes) return false
        var remaining = timeoutMs?.let(TimeUnit.MILLISECONDS::toNanos)
        while (!closed && (items.size >= capacity || size > maxBytes - bytes)) {
            if (remaining == null) changed.await()
            else if (remaining <= 0) return false
            else remaining = changed.awaitNanos(remaining)
        }
        if (closed) return false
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
