package com.shilapi.xcertplay

/** Called on the UI thread only while projection is visible. Any peer traffic cancels probing. */
internal class WirelessSilenceGuard {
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
