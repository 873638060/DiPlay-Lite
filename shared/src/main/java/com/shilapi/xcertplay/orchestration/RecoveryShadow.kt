package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.shared.BuildConfig

/** The ABI only transports scalar snapshots. No callbacks, object identities or session handles. */
internal fun interface RecoveryDecider {
    fun decide(kind: Int, flags: Int, now: Long, a: Long, b: Long, c: Long, d: Long): Long
}

internal object RecoveryBindings : RecoveryDecider {
    external override fun decide(kind: Int, flags: Int, now: Long, a: Long, b: Long, c: Long, d: Long): Long
}

/**
 * One observer per policy, serialized by that policy's UI thread or watchdog lock.
 * Only Kotlin can take action. A comparison never returns a decision to its caller.
 */
class RecoveryShadow internal constructor(
    private val domain: String,
    private val log: (String) -> Unit,
    private val backend: RecoveryDecider,
    private val loadLibrary: () -> Unit,
) {
    private var ready = false
    private var unavailable = false
    var checked = 0L
        private set
    var differences = 0L
        private set

    fun check(
        kind: Int, actual: Long, flags: Int = 0, now: Long = 0L,
        a: Long = 0L, b: Long = 0L, c: Long = 0L, d: Long = 0L,
    ) {
        if (unavailable) return
        val predicted = try {
            if (!ready) {
                loadLibrary()
                if (backend.decide(0, 0, 0, 0, 0, 0, 0) != 1L) return disable()
                ready = true
            }
            backend.decide(kind, flags, now, a, b, c, d)
        } catch (_: LinkageError) {
            return disable()
        } catch (_: SecurityException) {
            return disable()
        }
        checked++
        val mismatch = predicted < 0 || predicted != actual
        if (mismatch) differences++
        // Sample periodic liveness and touch checks. Bound repeated error output as well.
        if (mismatch && differences <= 3L) {
            // The replay line contains only numeric policy inputs, never a device ID or payload.
            report("v1", " kind=$kind kotlin=$actual rust=$predicted replay=[recovery $kind $flags $now $a $b $c $d $actual]")
        } else if (checked == 1L || checked % 30L == 0L || (kind !in 10..29 && !mismatch)) {
            report("v1", " kind=$kind")
        }
    }

    private fun disable() {
        unavailable = true
        report("unavailable", "")
    }

    private fun report(status: String, detail: String) {
        try {
            log("rustRecovery=$status domain=$domain checked=$checked diff=$differences$detail")
        } catch (_: Exception) {
            // Diagnostics must not interrupt recovery or hold a timer open on failure.
        }
    }

    companion object {
        fun create(
            domain: String,
            log: (String) -> Unit,
            loadLibrary: () -> Unit = { System.loadLibrary("diplay_core") },
        ): RecoveryShadow? = if (BuildConfig.RUST_SHADOW) {
            RecoveryShadow(domain, log, RecoveryBindings, loadLibrary)
        } else null
    }
}
