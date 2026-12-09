package com.shilapi.xcertplay

/** UI-thread only. A touch expects a new picture; control/audio traffic is not that picture. */
internal class VideoDemandGuard {
    enum class Action { WAIT, PROBE, REPORT }
    private var owner: Any? = null
    private var demandedAt = -1L
    private var baselineRx = -1L
    private var stage = 0
    private var nextCheck = 0L
    private var cooldownUntil = 0L
    fun disarm() { owner = null; demandedAt = -1L; stage = 0 }
    fun demand(session: Any, now: Long, videoRx: Long) {
        if (owner !== session) { disarm(); owner = session; cooldownUntil = 0 }
        if (demandedAt >= 0 || now < cooldownUntil) return
        demandedAt = now; baselineRx = videoRx; nextCheck = now + 4_000; stage = 0
    }
    fun check(session: Any, now: Long, videoRx: Long): Action {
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
