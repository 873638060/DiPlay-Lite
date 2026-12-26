package com.shilapi.xcertplay

import com.shilapi.xcertplay.orchestration.RecoveryShadow

/** Called on the UI thread only while projection is visible. Any peer traffic cancels probing. */
internal class WirelessSilenceGuard(private val shadow: RecoveryShadow? = null) {
    enum class Action { WAIT, PROBE, RESTART }
    private var owner: Any? = null
    private var lastActivity = -1L
    private var nextCheck = 0L
    private var attempts = 0
    private var lastRestart: Long? = null

    fun disarm() {
        owner = null
    }

    fun check(session: Any, now: Long, activity: Long): Action {
        val observer = shadow ?: return advance(session, now, activity)
        val sameOwner = owner === session
        val flags = (attempts shl 1) or (if (sameOwner) 1 else 0)
        val previous = lastActivity
        val deadline = nextCheck
        val restart = lastRestart ?: -1L
        val action = advance(session, now, activity)
        val actual = when (action) {
            Action.WAIT -> if (!sameOwner || previous != activity) GuardDecision.arm(nextCheck - now) else 0L
            Action.PROBE -> GuardDecision.probe(nextCheck - now)
            Action.RESTART -> GuardDecision.restart(RESTART_COOLDOWN_MS)
        }
        observer.check(GuardDecision.SILENCE_CHECK, actual, flags, now, activity, previous, deadline, restart)
        return action
    }

    private fun advance(session: Any, now: Long, activity: Long): Action {
        if (owner !== session || lastActivity != activity) {
            owner = session
            lastActivity = activity
            attempts = 0
            nextCheck = now + INITIAL_SILENCE_MS
        }
        if (now < nextCheck || attempts >= 3) return Action.WAIT
        if (attempts == 2 && lastRestart?.let { now - it < RESTART_COOLDOWN_MS } == true) return Action.WAIT
        attempts++
        nextCheck = now + PROBE_INTERVAL_MS
        if (attempts <= 2) return Action.PROBE
        lastRestart = now
        return Action.RESTART
    }

    internal companion object {
        internal const val INITIAL_SILENCE_MS = 6_000L
        internal const val PROBE_INTERVAL_MS = 2_500L
        internal const val RESTART_COOLDOWN_MS = 90_000L
    }
}

/** R2 guard wire values in guards.rs. The low three bits encode the action. */
internal object GuardDecision {
    const val SILENCE_CHECK = 10
    const val VIDEO_DEMAND = 20
    const val VIDEO_CHECK = 21
    const val CANCEL = 5L
    fun probe(delay: Long) = (delay shl 3) or 1L
    fun restart(cooldown: Long) = (cooldown shl 3) or 2L
    fun arm(delay: Long) = (delay shl 3) or 3L
    fun report(cooldown: Long) = (cooldown shl 3) or 4L
}
