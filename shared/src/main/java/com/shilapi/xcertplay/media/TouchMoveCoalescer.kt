package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.airplay.AirPlayContact

/**
 * Coalesces consecutive pure touch-move updates so a busy wireless event socket
 * sends only the latest pointer coordinates instead of draining a stale backlog.
 * Press, lift, pointer-count, and cancel transitions are never dropped.
 */
class TouchMoveCoalescer {
    private val lock = Any()
    private var lastSignature: List<Pair<Int, Boolean>>? = null
    private var pendingMove: List<AirPlayContact>? = null
    private var generation = 0L

    sealed interface Action {
        data object SendImmediately : Action
        data class ScheduleMove(val generation: Long) : Action
        data object Coalesced : Action
    }

    fun submit(contacts: List<AirPlayContact>): Action = synchronized(lock) {
        val signature = contacts.map { it.id to it.down }
        val isPureMove = contacts.any { it.down } && signature == lastSignature
        if (isPureMove) {
            val action = if (pendingMove == null) Action.ScheduleMove(generation) else Action.Coalesced
            pendingMove = contacts
            action
        } else {
            lastSignature = signature
            // Invalidate the queued task as well as its coordinates at a gesture boundary.
            generation++
            pendingMove = null
            Action.SendImmediately
        }
    }

    fun takePendingMove(expectedGeneration: Long): List<AirPlayContact>? = synchronized(lock) {
        if (expectedGeneration != generation) return@synchronized null
        val next = pendingMove
        pendingMove = null
        next
    }
}
