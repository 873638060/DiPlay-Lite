package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.shared.BuildConfig
import org.junit.Assert.*
import org.junit.Test

class RecoveryShadowTest {
    @Test fun disabledBuildNeverLoadsAndMissingLibraryStopsAfterOneAttempt() {
        var loads = 0
        val lines = mutableListOf<String>()
        val shadow = RecoveryShadow.create("test", lines::add) { loads++; throw UnsatisfiedLinkError() }
        repeat(3) { shadow?.check(40, 0) }
        if (BuildConfig.RUST_SHADOW) {
            assertEquals(1, loads)
            assertTrue(lines.single().contains("rustRecovery=unavailable"))
            assertEquals(0L, shadow!!.checked)
        } else {
            assertNull(shadow)
            assertEquals(0, loads)
            assertTrue(lines.isEmpty())
        }
    }

    @Test fun wrongAbiMissingSymbolAndDeniedLoadDoNotRunRecovery() {
        for (mode in 0..2) {
            val logs = mutableListOf<String>()
            val shadow = RecoveryShadow("retry", logs::add, RecoveryDecider { kind, _, _, _, _, _, _ ->
                if (mode == 0) 2L else if (kind == 0) 1L else throw UnsatisfiedLinkError()
            }) { if (mode == 2) throw SecurityException() }
            repeat(3) { shadow.check(1, 0) }
            assertEquals(0L, shadow.checked)
            assertTrue(logs.single().contains("unavailable"))
        }
    }

    @Test fun mismatchesAreCountedWithoutFloodingTheLogOrPassingTheKotlinResultToRust() {
        val logs = mutableListOf<String>()
        val shadow = RecoveryShadow("video", logs::add, RecoveryDecider { kind, flags, now, a, b, c, d ->
            if (kind == 0) 1L else {
                assertEquals(listOf(3L, 100L, 20L, 2L, 5L, 0L), listOf(flags.toLong(), now, a, b, c, d))
                -1L
            }
        }) {}
        repeat(100) { shadow.check(21, 8L, 3, 100, 20, 2, 5) }
        assertEquals(100L, shadow.checked)
        assertEquals(100L, shadow.differences)
        assertEquals(6, logs.size)
        assertTrue(logs.first().contains("kotlin=8 rust=-1"))
        assertTrue(logs.first().contains("replay=[recovery 21 3 100 20 2 5 0 8]"))
        assertTrue(logs.last().contains("checked=90 diff=90"))
    }

    @Test fun brokenDiagnosticWriterCannotBlockRecovery() {
        val shadow = RecoveryShadow("retry", { error("no log") }, RecoveryDecider { _, _, _, _, _, _, _ -> 1L }) {}
        shadow.check(2, 1)
        assertEquals(1L, shadow.checked)
        assertEquals(0L, shadow.differences)
    }
}
