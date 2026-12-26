package com.shilapi.xcertplay

import com.shilapi.xcertplay.orchestration.RecoveryShadow

/** UI-thread only. A touch expects a new picture; control/audio traffic is not that picture. */
internal class VideoDemandGuard(private val shadow: RecoveryShadow? = null) {
    enum class Action { WAIT, PROBE, REPORT }
    private var owner: Any? = null
    private var demandedAt = -1L
    private var baselineRx = -1L
    private var stage = 0
    private var nextCheck = 0L
    private var cooldownUntil = 0L
    private var comparedIgnoredTouch = false

    fun disarm() { owner = null; demandedAt = -1L; stage = 0 }
    fun demand(session: Any, now: Long, videoRx: Long) {
        if (shadow == null) {
            arm(session, now, videoRx)
            return
        }
        val flags = if (owner === session) 1 else 0
        val previous = demandedAt
        val cooldown = cooldownUntil
        val armed = arm(session, now, videoRx)
        // A drag can produce hundreds of redundant MOVE events. Compare one ignored
        // touch per check interval, but always compare a newly armed demand.
        if (!armed && comparedIgnoredTouch) return
        comparedIgnoredTouch = !armed
        val actual = if (armed) GuardDecision.arm(nextCheck - now) else 0L
        shadow.check(GuardDecision.VIDEO_DEMAND, actual, flags, now, previous, cooldown)
    }

    private fun arm(session: Any, now: Long, videoRx: Long): Boolean {
        if (owner !== session) { disarm(); owner = session; cooldownUntil = 0 }
        if (demandedAt >= 0 || now < cooldownUntil) return false
        demandedAt = now; baselineRx = videoRx; nextCheck = now + 4_000; stage = 0
        return true
    }

    fun check(session: Any, now: Long, videoRx: Long): Action {
        val observer = shadow ?: return advance(session, now, videoRx)
        comparedIgnoredTouch = false
        val flags = (stage shl 1) or (if (owner === session) 1 else 0)
        val previous = demandedAt
        val deadline = nextCheck
        val action = advance(session, now, videoRx)
        val actual = when (action) {
            Action.WAIT -> if (previous >= 0 && demandedAt < 0) GuardDecision.CANCEL else 0L
            Action.PROBE -> GuardDecision.probe(nextCheck - now)
            Action.REPORT -> GuardDecision.report(cooldownUntil - now)
        }
        observer.check(GuardDecision.VIDEO_CHECK, actual, flags, now, videoRx, baselineRx, deadline, previous)
        return action
    }

    private fun advance(session: Any, now: Long, videoRx: Long): Action {
        if (owner !== session) { disarm(); return Action.WAIT }
        if (videoRx > baselineRx) { demandedAt = -1L; stage = 0; return Action.WAIT }
        if (demandedAt < 0 || now < nextCheck) return Action.WAIT
        nextCheck = now + 4_000
        if (stage++ < 2) return Action.PROBE
        demandedAt = -1L; cooldownUntil = now + 90_000
        // Never interrupt working music on an unacknowledged picture request alone.
        return Action.REPORT
    }
}
