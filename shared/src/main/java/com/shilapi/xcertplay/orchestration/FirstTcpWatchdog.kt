package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.airplay.AirPlayListenerIdentity
import com.shilapi.xcertplay.airplay.AirPlayTcpAccepted
import com.shilapi.xcertplay.network.WirelessStartupPolicy

internal class FirstTcpWatchdog(
    val listener: AirPlayListenerIdentity,
    private val schedule: (Long, () -> Unit) -> (() -> Unit),
    private val onTimeout: () -> Unit,
    private val nowNanos: () -> Long = System::nanoTime,
    private val timeoutMillis: Long = WirelessStartupPolicy.FIRST_TCP_MILLIS,
    private val noActivityTimeoutMillis: Long? = null,
    private val hasPeerActivity: () -> Boolean = { true },
    private val log: (String) -> Unit = {},
) {
    @Volatile var terminated = false
        private set
    private var firstStartNanos: Long? = null
    private var firstAcceptNanos: Long? = null
    private var success = false
    private var cancelTimer: (() -> Unit)? = null
    private var cancelNoActivityTimer: (() -> Unit)? = null

    @Synchronized fun startSessionSent(sentAtNanos: Long) {
        if (terminated || firstStartNanos != null) return
        firstStartNanos = sentAtNanos
        log("StartSession atNs=$sentAtNanos")
        if (success || firstAcceptNanos != null) return
        val elapsedMillis = (nowNanos() - sentAtNanos) / 1_000_000
        val remaining = (timeoutMillis - elapsedMillis).coerceAtLeast(0)
        cancelTimer = schedule(remaining, ::expire)
        val early = noActivityTimeoutMillis
        if (early != null && early in 1 until timeoutMillis) {
            val earlyRemaining = (early - elapsedMillis).coerceAtLeast(0)
            cancelNoActivityTimer = schedule(earlyRemaining, ::expireIfNoActivity)
        }
    }

    @Synchronized fun accepted(event: AirPlayTcpAccepted): Boolean {
        if (terminated || event.listener !== listener || event.internal) return false
        if (firstAcceptNanos == null) {
            firstAcceptNanos = event.acceptedAtNanos
            log("first TCP atNs=${event.acceptedAtNanos}")
        }
        cancel()
        return true
    }

    @Synchronized fun sessionEstablished(): Boolean {
        if (terminated) return false
        if (!success) log("session established atNs=${nowNanos()}")
        success = true
        cancel()
        return true
    }

    @Synchronized fun terminate(): Boolean {
        if (terminated) return false
        terminated = true
        cancel()
        return true
    }

    @Synchronized fun onTcpClosedBeforeEstablished(graceMillis: Long = 5000L) {
        if (terminated || success) return
        log("TCP closed before session established; rearming watchdog with graceMillis=$graceMillis")
        firstAcceptNanos = null
        cancel()
        cancelTimer = schedule(graceMillis, ::expire)
    }

    private fun expireIfNoActivity() {
        val shouldExpire = synchronized(this) {
            if (terminated || success || firstAcceptNanos != null || firstStartNanos == null) return
            cancelNoActivityTimer = null
            if (hasPeerActivity()) {
                log("first TCP no-activity check saw peer activity; waiting full timeout")
                false
            } else {
                terminated = true
                cancelTimer?.invoke()
                cancelTimer = null
                log("first TCP no-activity timeout atNs=${nowNanos()} startNs=$firstStartNanos")
                true
            }
        }
        if (shouldExpire) onTimeout()
    }

    private fun expire() {
        synchronized(this) {
            if (terminated || success || firstAcceptNanos != null || firstStartNanos == null) return
            terminated = true
            cancel()
            log("first TCP timeout atNs=${nowNanos()} startNs=$firstStartNanos")
        }
        onTimeout()
    }

    private fun cancel() {
        cancelTimer?.invoke()
        cancelTimer = null
        cancelNoActivityTimer?.invoke()
        cancelNoActivityTimer = null
    }
}
