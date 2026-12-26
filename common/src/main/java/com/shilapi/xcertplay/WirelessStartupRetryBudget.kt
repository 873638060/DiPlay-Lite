package com.shilapi.xcertplay

import com.shilapi.xcertplay.network.WirelessStartupFailure
import com.shilapi.xcertplay.network.WirelessStartupPolicy
import com.shilapi.xcertplay.orchestration.RecoveryShadow

internal class WirelessStartupRetryBudget(private val shadow: RecoveryShadow? = null) {
    var retries = 0
        private set
    private var frameSession: Any? = null
    private var firstFrameMillis = 0L

    fun nextDelayMillis(failure: WirelessStartupFailure = WirelessStartupFailure.FIRST_TCP_TIMEOUT): Long? {
        val before = retries
        val configuration = failure == WirelessStartupFailure.HOTSPOT_CONFIGURATION
        val delay = if (configuration || retries >= WirelessStartupPolicy.MAX_STARTUP_RETRIES) null
            else (2_000L * (1L shl retries++)).coerceAtMost(30_000L)
        shadow?.check(FAILURE, outcome(delay ?: 0L), flags = if (configuration) 1 else 0, a = before.toLong())
        return delay
    }

    fun firstFrame(session: Any, nowMillis: Long): Boolean {
        val same = frameSession === session
        if (!same) {
            frameSession = session
            firstFrameMillis = nowMillis
        }
        shadow?.check(FIRST_FRAME, outcome(if (!same) 1L else 0L), flags = if (same) 1 else 0,
            now = nowMillis, a = retries.toLong())
        return !same
    }

    fun resetIfStable(session: Any, nowMillis: Long): Boolean {
        val before = retries
        val same = frameSession === session
        val stable = same && nowMillis - firstFrameMillis >= WirelessStartupPolicy.STABLE_SESSION_MILLIS
        if (stable) retries = 0
        shadow?.check(STABLE, outcome(if (stable) 1L else 0L), flags = if (same) 1 else 0,
            now = nowMillis, a = before.toLong(), b = firstFrameMillis)
        return stable
    }

    fun disconnected() = clearSession(manual = false)
    fun manualRetry() = clearSession(manual = true)

    private fun clearSession(manual: Boolean) {
        val before = retries
        frameSession = null
        if (manual) retries = 0
        shadow?.check(if (manual) MANUAL_RETRY else DISCONNECTED,
            outcome(if (frameSession != null) 1L else 0L), a = before.toLong())
    }

    // Low three bits hold the resulting retry count. See diplay-core/src/retry.rs.
    private fun outcome(value: Long) = (value shl 3) or retries.toLong()

    private companion object {
        const val FAILURE = 1
        const val FIRST_FRAME = 2
        const val STABLE = 3
        const val DISCONNECTED = 4
        const val MANUAL_RETRY = 5
    }
}
