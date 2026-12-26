package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.shared.BuildConfig
import java.util.concurrent.atomic.AtomicLong

/** Stable event codes shared with diplay-core/session.rs. */
enum class SessionEvent(val code: Int) {
    BIND(1), ACTIVE(2), ENDED(3), WAIT_WIFI(4), WIFI_ON(5), ARM_RETRY(6),
    FIRE_RETRY(7), RESTART(8), CLOSED(9), STOP(10), CANCEL_RETRY(11)
}

internal fun interface SessionReducer {
    fun step(state: Long, event: Int, generation: Int, token: Int, flags: Int): Long
}

internal object SessionBindings : SessionReducer {
    external override fun step(state: Long, event: Int, generation: Int, token: Int, flags: Int): Long
}

/**
 * One serialized stream per host. The native reducer's previous output is its only state input.
 * Android's observed state and action are compared afterwards and never fed back into Rust.
 * No JNI handles survive a call. No transition is returned to the Android executor.
 */
class SessionShadow internal constructor(
    private val log: (String) -> Unit,
    private val loadLibrary: () -> Unit,
    private val reducer: SessionReducer,
) {
    private val host = ids.incrementAndGet()
    private var ready = false
    private var disabled = false
    private var state = 0L
    var checked = 0L
        private set
    var differences = 0L
        private set

    fun observe(
        event: SessionEvent, sourceGeneration: Int, token: Int, foreign: Boolean, blocked: Boolean,
        accepted: Boolean, generation: Int, phase: Int, waiting: Boolean, pendingToken: Int,
    ) {
        if (disabled) return
        val flags = (if (foreign) 1 else 0) or (if (blocked) 2 else 0)
        val before = state
        val result = try {
            if (!ready) {
                loadLibrary()
                if (reducer.step(0L, 0, 0, 0, 0) != 1L) return disable()
                ready = true
            }
            reducer.step(before, event.code, sourceGeneration, token, flags)
        } catch (_: LinkageError) {
            return disable()
        } catch (_: SecurityException) {
            return disable()
        }
        val observed = (generation.toLong() shl 28) or (pendingToken.toLong() shl 4) or
            (if (waiting) 8L else 0L) or phase.toLong()
        val expected = (observed shl 4) or (if (accepted) event.code.toLong() else 0L)
        checked++
        if (result < 0 || result != expected) differences++
        report("v1", " replay=[session $before ${event.code} $sourceGeneration $token $flags $expected] rust=$result")
        if (result < 0) return disable()
        state = result ushr 4
    }

    private fun disable() {
        disabled = true
        report("unavailable", "")
    }

    private fun report(status: String, details: String) {
        try {
            log("rustSession=$status host=$host checked=$checked diff=$differences$details")
        } catch (_: Exception) {
            // A closed diagnostic file must not interfere with a transition.
        }
    }

    companion object {
        const val READY = 0
        const val BOUND = 1
        const val ACTIVE = 2
        const val CLOSING = 3
        const val STOPPED = 4
        const val MAX_TOKEN = 0x00ff_ffff
        private val ids = AtomicLong()

        fun create(
            log: (String) -> Unit,
            loadLibrary: () -> Unit = { System.loadLibrary("diplay_core") },
        ): SessionShadow? = if (BuildConfig.RUST_SHADOW) {
            SessionShadow(log, loadLibrary, SessionBindings)
        } else null
    }
}
