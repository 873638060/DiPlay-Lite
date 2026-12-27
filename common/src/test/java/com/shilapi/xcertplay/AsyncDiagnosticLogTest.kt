package com.shilapi.xcertplay

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class AsyncDiagnosticLogTest {
    @Test fun rotatedSegmentsRepeatBothSessionAndBuildIdentity() {
        val folder = Files.createTempDirectory("diplay-session-id").toFile()
        val log = SessionLogFile(folder.resolve("diplay.log"))
        try {
            val mode = if (com.shilapi.xcertplay.shared.BuildConfig.RUST_SHADOW) "rust-shadow" else "standard"
            val variant = SessionLogFile.variant(157, true)
            assertTrue(variant.matches(Regex("DiPlay variant=$mode code=157 revision=([0-9a-f]{12}|unknown) detailed=true")))
            val header = "DiPlay log started test pid=42 build=0.3.37 monoMs=1234\n$variant" +
                "\nDiPlay mediaBase navigation=1 video=2 touch=3 link=4"
            log.reset(header)
            log.file.appendText("x".repeat(SessionLogFile.MAX_BYTES.toInt()))
            log.finish("closed")
            assertEquals("$header\nclosed\n", log.file.readText())
            assertTrue(folder.resolve("previous.log").readText().startsWith("$header\n"))
            assertTrue(SessionLogFile.variant(157, false).endsWith("detailed=false"))
        } finally {
            log.close()
            folder.deleteRecursively()
        }
    }

    @Test fun finalCountersAreRedactedAndCannotBeFollowedByStaleQueuedEntries() {
        val folder = Files.createTempDirectory("diplay-finish-log").toFile()
        val log = SessionLogFile(folder.resolve("last.log"))
        try {
            log.reset("short session")
            AsyncDiagnosticLog.append(log, "rustMedia=v1 domain=video checked=1 diff=0")
            val entries = listOf("navigation", "video", "touch", "link").map {
                "rustMedia=v1 domain=$it checked=2 diff=0"
            }
            log.finish((entries + "token=private-token" + "Activity destroyed").joinToString("\n"))
            AsyncDiagnosticLog.append(log, "late")
            log.finish("second close")
            assertTrue(AsyncDiagnosticLog.awaitIdle(2_000))
            val lines = log.file.readLines()
            assertEquals(entries + "Activity destroyed", lines.takeLast(5))
            assertFalse(lines.any { it.contains("private-token") })
        } finally {
            log.close()
            folder.deleteRecursively()
        }
    }

    @Test fun queuedEvidenceIsRedactedAndTimestampedBeforeUsingItsCapturedFileTarget() {
        val folder = Files.createTempDirectory("diplay-async-log").toFile()
        val old = SessionLogFile(folder.resolve("old.log"))
        val current = SessionLogFile(folder.resolve("current.log"))
        try {
            old.reset("old session"); current.reset("current session")
            AsyncDiagnosticLog.append(old, "CONNECTION_DIAGNOSTIC attempt=1 teardown end elapsedMs=117", 0)
            AsyncDiagnosticLog.append(old, "Microphone: start type=telephony codec=OPUS peer=192.168.49.1", 0)
            AsyncDiagnosticLog.append(old, "CONNECTION_DIAGNOSTIC token=private-token", 0)
            AsyncDiagnosticLog.append(old, "Microphone: payload=private-audio", 0)
            assertTrue(AsyncDiagnosticLog.awaitIdle(2_000))
            val evidence = old.file.readText()
            assertTrue(evidence.contains("teardown end elapsedMs=117"))
            assertTrue(evidence.contains("Microphone: start type=telephony codec=OPUS peer=[ip]"))
            assertFalse(evidence.contains("192.168.49.1"))
            assertFalse(evidence.contains("private-token")); assertFalse(evidence.contains("private-audio"))
            assertFalse(current.file.readText().contains("teardown end"))
            assertEquals(4, evidence.lineSequence().count())
        } finally {
            old.close(); current.close(); folder.deleteRecursively()
        }
    }
}
