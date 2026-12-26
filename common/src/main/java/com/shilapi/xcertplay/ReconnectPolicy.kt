package com.shilapi.xcertplay

import com.shilapi.xcertplay.orchestration.RecoveryShadow

/** Pure checks shared by initial scheduling and the delayed callback. Android owns the timer. */
internal class ReconnectPolicy(private val shadow: RecoveryShadow? = null) {
    enum class Gate(val code: Long) { STALE(0), DEFER_MENU(1), BLOCKED(2), ALLOW(3) }

    fun gate(
        owner: Boolean, current: Boolean, menu: Boolean, stopping: Boolean,
        resetting: Boolean, exhausted: Boolean, scheduled: Boolean,
    ): Gate {
        val result = when {
            !owner || !current -> Gate.STALE
            menu -> Gate.DEFER_MENU
            stopping || resetting || exhausted || scheduled -> Gate.BLOCKED
            else -> Gate.ALLOW
        }
        shadow?.check(40, result.code, flags =
            (if (owner) 1 else 0) or (if (current) 2 else 0) or (if (menu) 4 else 0) or
            (if (stopping) 8 else 0) or (if (resetting) 16 else 0) or
            (if (exhausted) 32 else 0) or (if (scheduled) 64 else 0))
        return result
    }

    fun delayMillis(attempts: Int, tunnel: Boolean): Long {
        val delay = if (tunnel) 15_000L else (2_000L * (1L shl attempts.coerceAtMost(4))).coerceAtMost(30_000L)
        shadow?.check(41, delay, flags = if (tunnel) 1 else 0, a = attempts.toLong())
        return delay
    }
}
