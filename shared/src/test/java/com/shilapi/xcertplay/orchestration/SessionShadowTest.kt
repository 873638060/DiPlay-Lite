package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.shared.BuildConfig
import org.junit.Assert.*
import org.junit.Test

class SessionShadowTest {
    private fun SessionShadow.bind() = observe(SessionEvent.BIND, 0, 0, false, false, true, 0, 1, false, 0)

    @Test fun ordinaryBuildNeverLoadsAndMissingLibraryIsReportedOnce() {
        val logs = mutableListOf<String>()
        var attempts = 0
        val shadow = SessionShadow.create(logs::add) { attempts++; throw UnsatisfiedLinkError() }
        repeat(3) { shadow?.bind() }
        if (BuildConfig.RUST_SHADOW) {
            assertEquals(1, attempts)
            assertTrue(logs.single().contains("rustSession=unavailable"))
            assertEquals(0L, shadow!!.checked)
        } else {
            assertNull(shadow)
            assertEquals(0, attempts)
            assertTrue(logs.isEmpty())
        }
    }

    @Test fun mismatchesKeepRustStateAndNeverFeedBackTheObservedPhase() {
        val logs = mutableListOf<String>()
        val inputs = mutableListOf<Long>()
        val shadow = SessionShadow(logs::add, {}) { previous, event, _, _, _ ->
            if (event == 0) 1L else {
                inputs.add(previous)
                if (event == 1) 33L else 34L // Deliberately predict ACTIVE instead of BOUND on bind.
            }
        }
        shadow.bind()
        shadow.observe(SessionEvent.ACTIVE, 0, 0, false, false, true, 0, 2, false, 0)
        assertEquals(listOf(0L, 2L), inputs)
        assertTrue(logs.first().endsWith("diff=1 replay=[session 0 1 0 0 0 17] rust=33"))
        assertEquals(2L, shadow.checked)
        assertEquals(1L, shadow.differences)
    }

    @Test fun incompatibleAbiDeniedLoadMissingSymbolOrInvalidStepStopsOnlyThatHost() {
        for (mode in 0..3) {
            val lines = mutableListOf<String>()
            val shadow = SessionShadow(lines::add, { if (mode == 0) throw SecurityException() }) { _, event, _, _, _ ->
                when {
                    mode == 1 -> 2L
                    event == 0 -> 1L
                    mode == 2 -> throw UnsatisfiedLinkError()
                    else -> -1L
                }
            }
            repeat(4) { shadow.bind() }
            assertEquals(if (mode == 3) 1L else 0L, shadow.checked)
            assertEquals(1, lines.count { "unavailable" in it })
        }
    }

    @Test fun logFailureDoesNotBreakContinuityOrLeakStateBetweenHosts() {
        val inputs = mutableListOf<Long>()
        fun host() = SessionShadow({ error("closed log") }, {}) { state, event, _, _, _ ->
            if (event == 0) 1L else { inputs.add(state); 17L }
        }
        val a = host()
        val b = host()
        a.bind()
        b.bind()
        a.bind()
        assertEquals(listOf(0L, 0L, 1L), inputs)
    }
}
