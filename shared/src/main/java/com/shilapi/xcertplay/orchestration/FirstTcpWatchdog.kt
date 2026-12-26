package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.airplay.AirPlayListenerIdentity
import com.shilapi.xcertplay.airplay.AirPlayTcpAccepted
import com.shilapi.xcertplay.network.WirelessStartupPolicy
import java.util.Collections
import java.util.IdentityHashMap

internal class FirstTcpWatchdog(
    val listener: AirPlayListenerIdentity,
    private val schedule: (Long, () -> Unit) -> (() -> Unit),
    private val onTimeout: () -> Unit,
    private val nowNanos: () -> Long = System::nanoTime,
    private val timeoutMillis: Long = WirelessStartupPolicy.FIRST_TCP_MILLIS,
    private val noActivityTimeoutMillis: Long? = null,
    private val hasPeerActivity: () -> Boolean = { true },
    private val log: (String) -> Unit = {},
    private val shadow: RecoveryShadow? = RecoveryShadow.create("tcp", log),
) {
    @Volatile var terminated = false
        private set
    private var firstStartNanos: Long? = null
    private var firstAcceptNanos: Long? = null
    // A listener can accept several sockets at the same instant, including across IP families.
    // The event object, not its timestamp or structural equality, identifies the socket.
    private var pendingConnections: MutableSet<AirPlayTcpAccepted>? =
        Collections.newSetFromMap(IdentityHashMap<AirPlayTcpAccepted, Boolean>())
    private var success = false
    private var cancelTimer: (() -> Unit)? = null
    private var cancelNoActivityTimer: (() -> Unit)? = null
    private var timerGeneration = 0L

    // Only pre-event facts cross JNI. A zero result ignores the event, an armed timer
    // encodes delay + 1 (including immediate expiry), and boolean decisions use 0/1.
    private fun facts() = (if (terminated) STOPPED else 0) or
        (if (firstStartNanos != null) STARTED else 0) or
        (if (firstAcceptNanos != null) ACCEPTED else 0) or
        (if (success) ESTABLISHED else 0)

    @Synchronized fun startSessionSent(sentAtNanos: Long) {
        val before = if (shadow == null) 0 else facts()
        if (terminated || firstStartNanos != null) {
            shadow?.check(ARM_FULL, 0, before, b = timeoutMillis)
            return
        }
        firstStartNanos = sentAtNanos
        log("StartSession atNs=$sentAtNanos")
        if (success || firstAcceptNanos != null) {
            shadow?.check(ARM_FULL, 0, before, b = timeoutMillis)
            return
        }
        // A very early TCP connection may already have closed and armed a grace timer.
        if (cancelTimer != null) cancel()
        val generation = timerGeneration
        val now = nowNanos()
        val elapsedMillis = (now - sentAtNanos) / 1_000_000
        val remaining = (timeoutMillis - elapsedMillis).coerceAtLeast(0)
        cancelTimer = schedule(remaining) { expire(generation, early = false) }
        val early = noActivityTimeoutMillis ?: 0L
        val earlyRemaining = if (early in 1 until timeoutMillis) (early - elapsedMillis).coerceAtLeast(0) else null
        if (earlyRemaining != null) {
            cancelNoActivityTimer = schedule(earlyRemaining) { expire(generation, early = true) }
        }
        shadow?.check(ARM_FULL, remaining + 1, before, now, sentAtNanos, timeoutMillis)
        shadow?.check(ARM_EARLY, earlyRemaining?.plus(1L) ?: 0L, before, now, sentAtNanos, timeoutMillis, early)
    }

    @Synchronized fun accepted(event: AirPlayTcpAccepted): Boolean {
        val matches = event.listener === listener
        val accept = !terminated && matches && !event.internal
        shadow?.check(ACCEPT, if (accept) 1 else 0, facts() or
            (if (matches) SAME_LISTENER else 0) or (if (event.internal) INTERNAL else 0))
        if (!accept) return false
        pendingConnections?.add(event)
        if (firstAcceptNanos == null) {
            firstAcceptNanos = event.acceptedAtNanos
            log("first TCP atNs=${event.acceptedAtNanos}")
        }
        cancel()
        return true
    }

    @Synchronized fun sessionEstablished(): Boolean {
        shadow?.check(ESTABLISH, if (terminated) 0 else 1, facts())
        if (terminated) return false
        if (!success) log("session established atNs=${nowNanos()}")
        success = true
        pendingConnections = null
        cancel()
        return true
    }

    @Synchronized fun terminate(): Boolean {
        shadow?.check(TERMINATE, if (terminated) 0 else 1, facts())
        if (terminated) return false
        terminated = true
        pendingConnections = null
        cancel()
        return true
    }

    @Synchronized fun onTcpClosedBeforeEstablished(event: AirPlayTcpAccepted, graceMillis: Long = 5000L) {
        // Only the final known close is a watchdog event. A superseded socket, local probe
        // or repeated close cannot shorten another handshake or extend an existing grace.
        val waiting = pendingConnections ?: return
        if (!waiting.remove(event) || waiting.isNotEmpty()) return
        val rearm = !terminated && !success
        shadow?.check(ARM_GRACE, if (rearm) graceMillis + 1 else 0, facts(), a = graceMillis)
        if (!rearm) return
        log("TCP closed before session established; rearming watchdog with graceMillis=$graceMillis")
        firstAcceptNanos = null
        cancel()
        val generation = timerGeneration
        cancelTimer = schedule(graceMillis) { expire(generation, early = false) }
    }

    private fun expire(generation: Long, early: Boolean) {
        synchronized(this) {
            val pending = generation == timerGeneration && !terminated && !success &&
                firstAcceptNanos == null && firstStartNanos != null
            val activity = pending && early && hasPeerActivity()
            shadow?.check(if (early) EXPIRE_EARLY else EXPIRE_FULL,
                if (pending && !activity) 1 else 0, facts() or (if (activity) PEER_ACTIVITY else 0),
                a = generation, b = timerGeneration)
            if (!pending) return
            if (early) cancelNoActivityTimer = null
            if (activity) {
                log("first TCP no-activity check saw peer activity; waiting full timeout")
                return
            }
            terminated = true
            pendingConnections = null
            cancel()
            val reason = if (early) "no-activity timeout" else "timeout"
            log("first TCP $reason atNs=${nowNanos()} startNs=$firstStartNanos")
        }
        onTimeout()
    }

    private fun cancel() {
        // Cancelling a scheduled future cannot retract an already queued callback.
        // An accept followed by close clears firstAcceptNanos, but never revives its timers.
        timerGeneration++
        cancelTimer?.invoke()
        cancelTimer = null
        cancelNoActivityTimer?.invoke()
        cancelNoActivityTimer = null
    }

    // Keep these event and fact numbers in sync with diplay-core/src/tcp.rs.
    private companion object {
        const val ARM_FULL = 30
        const val ARM_EARLY = 31
        const val ACCEPT = 32
        const val ESTABLISH = 33
        const val TERMINATE = 34
        const val ARM_GRACE = 35
        const val EXPIRE_FULL = 36
        const val EXPIRE_EARLY = 37
        const val STOPPED = 1
        const val STARTED = 2
        const val ACCEPTED = 4
        const val ESTABLISHED = 8
        const val SAME_LISTENER = 16
        const val INTERNAL = 32
        const val PEER_ACTIVITY = 64
    }
}
