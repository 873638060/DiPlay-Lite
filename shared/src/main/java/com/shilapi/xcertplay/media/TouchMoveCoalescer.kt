package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.airplay.AirPlayContact

/**
 * Coalesces consecutive pure touch-move updates so a busy wireless event socket
 * sends only the latest pointer coordinates instead of draining a stale backlog.
 * Press, lift, pointer-count, and cancel transitions are never dropped.
 */
class TouchMoveCoalescer {
    private val lock = Any()
    // Keep an exact, ordered snapshot. MOVE updates do not allocate a list/pair per contact.
    private var signature = LongArray(0)
    private var signatureSize = -1
    private var pendingMove: List<AirPlayContact>? = null
    private var generation = 0L
    private var moveTask: Action.ScheduleMove? = null

    sealed interface Action {
        data object SendImmediately : Action
        data class ScheduleMove(val generation: Long) : Action
        data object Coalesced : Action
    }

    fun submit(contacts: List<AirPlayContact>): Action = synchronized(lock) {
        val previousSize = signatureSize
        val count = contacts.size
        if (signature.size < count) signature = LongArray(count)
        var downCount = 0
        var changed = 0
        for (i in 0 until count) {
            val contact = contacts[i]
            if (contact.down) downCount++
            val pointer = (contact.id.toLong() shl 1) or (if (contact.down) 1L else 0L)
            if (count == previousSize && signature[i] != pointer) changed++
            signature[i] = pointer
        }
        signatureSize = count
        val hadPending = pendingMove != null
        val isPureMove = downCount > 0 && count == previousSize && changed == 0
        val action = if (isPureMove) {
            pendingMove = contacts
            if (hadPending) Action.Coalesced
            else moveTask ?: Action.ScheduleMove(generation).also { moveTask = it }
        } else {
            // Invalidate the queued task as well as its coordinates at a gesture boundary.
            generation++
            pendingMove = null
            moveTask = null
            Action.SendImmediately
        }
        MediaShadow.touch?.check(
            40, when (action) {
                Action.SendImmediately -> 0L
                is Action.ScheduleMove -> 1L
                Action.Coalesced -> 2L
            },
            flags = if (hadPending) 1 else 0, a = previousSize.toLong(), b = count.toLong(),
            c = downCount.toLong(), d = changed.toLong(),
        )
        action
    }

    fun takePendingMove(expectedGeneration: Long): List<AirPlayContact>? = synchronized(lock) {
        val next = pendingMove
        val stale = expectedGeneration != generation
        MediaShadow.touch?.check(
            41, when {
                stale -> 0L
                next == null -> 1L
                else -> 2L
            },
            flags = if (next == null) 0 else 1, a = expectedGeneration, b = generation,
        )
        if (stale) return@synchronized null
        pendingMove = null
        next
    }
}
