package com.shilapi.xcertplay.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyWifiScanPauseSessionTest {
    private class Fixture {
        val keys = listOf("k1", "k2", "k3")
        val paused = mapOf("k1" to "600000", "k2" to "600000", "k3" to "0")
        val settings = linkedMapOf<String, String?>("k1" to "15000", "k2" to null, "k3" to "1")
        var journal: Map<String, String?>? = null
        var failWriteOnKey: String? = null
        var failReadOnKey: String? = null
        var ignoredWrite: String? = null
        var lostReply: String? = null
        var accessError: String? = null
        var failJournal = false
        var failRestore = false
        val writes = mutableListOf<Pair<String, String?>>()

        fun session() = LegacyWifiScanPauseSession(
            keys = keys,
            pausedValues = paused,
            readSetting = { key ->
                check(failReadOnKey != key)
                settings[key]
            },
            writeSetting = { key, value ->
                assertTrue("Journal must include each key before writing", key in journal.orEmpty())
                if (failRestore && value == journal?.get(key)) return@LegacyWifiScanPauseSession false
                if (failWriteOnKey == key && value == paused[key]) return@LegacyWifiScanPauseSession false
                writes.add(key to value)
                if (key != ignoredWrite) settings[key] = value
                key != lostReply || value != paused[key]
            },
            loadJournal = { journal },
            saveJournal = { saved ->
                if (failJournal) return@LegacyWifiScanPauseSession false
                journal = saved?.let(::LinkedHashMap)
                true
            },
            accessFailure = { accessError },
        )
    }

    @Test
    fun onlyAndroid6NonLanBackendsAreEligible() {
        for (backend in WirelessHotspotBackend.entries) {
            assertEquals(backend != WirelessHotspotBackend.EXISTING_WIFI, LegacyWifiScanPause.eligible(backend, 23))
            assertFalse(LegacyWifiScanPause.eligible(backend, 22))
            assertFalse(LegacyWifiScanPause.eligible(backend, 24))
            assertFalse(LegacyWifiScanPause.eligible(backend, 29))
        }
    }

    @Test
    fun pausesAndRestoresOriginalValuesIncludingAbsentKeys() {
        val fixture = Fixture()
        val session = fixture.session()
        val first = Any()
        val second = Any()

        assertTrue(session.acquire(first) { true })
        assertTrue(session.acquire(second) { true })
        assertEquals("600000", fixture.settings["k1"])
        assertEquals("600000", fixture.settings["k2"])
        assertEquals("0", fixture.settings["k3"])
        assertTrue(fixture.journal != null)

        assertTrue(session.release(first))
        assertEquals("600000", fixture.settings["k1"])
        assertFalse(session.recoveryPending())

        assertTrue(session.release(second))
        assertEquals("15000", fixture.settings["k1"])
        assertNull(fixture.settings["k2"])
        assertEquals("1", fixture.settings["k3"])
        assertNull(fixture.journal)
    }

    @Test
    fun partialWriteFailureRollsBackToOriginalValues() {
        val fixture = Fixture().apply { failWriteOnKey = "k2" }
        val session = fixture.session()
        assertFalse(session.acquire(Any()) { true })
        assertEquals("15000", fixture.settings["k1"])
        assertNull(fixture.settings["k2"])
        assertEquals("1", fixture.settings["k3"])
        assertNull(fixture.journal)
        assertEquals("write_failed", session.pauseResult)
        assertEquals(listOf("k1" to "600000", "k1" to "15000"), fixture.writes)
    }

    @Test
    fun missingAccessCreatesNeitherJournalNorRestoreRetries() {
        val fixture = Fixture().apply { accessError = "adb_not_approved" }
        val session = fixture.session()
        assertFalse(session.acquire(Any()) { true })
        assertEquals("adb_not_approved", session.pauseResult)
        assertNull(fixture.journal)
        assertTrue(fixture.writes.isEmpty())
        assertFalse(session.recoveryPending())
    }

    @Test
    fun failedReadIsNeverRestoredAsAbsent() {
        val fixture = Fixture().apply { failReadOnKey = "k2" }
        val session = fixture.session()
        assertFalse(session.acquire(Any()) { true })
        assertEquals("read_failed", session.pauseResult)
        assertEquals("15000", fixture.settings["k1"])
        assertTrue(fixture.writes.isEmpty())
        assertNull(fixture.journal)
    }

    @Test
    fun unsupportedOriginalIsNeverSentToTheWriter() {
        val fixture = Fixture().apply { settings["k3"] = "vendor-default" }
        val session = fixture.session()
        assertFalse(session.acquire(Any()) { true })
        assertEquals("unsupported_value", session.pauseResult)
        assertTrue(fixture.writes.isEmpty())
        assertNull(fixture.journal)
    }

    @Test
    fun noMutationWithoutDurableSnapshot() {
        val fixture = Fixture().apply { failJournal = true }
        val session = fixture.session()
        assertFalse(session.acquire(Any()) { true })
        assertEquals("journal_failed", session.pauseResult)
        assertTrue(fixture.writes.isEmpty())
        assertFalse(session.recoveryPending())
    }

    @Test
    fun alreadyMatchingKeysAndUserChangesAreLeftAlone() {
        val fixture = Fixture().apply { settings["k1"] = "600000" }
        val session = fixture.session()
        val owner = Any()
        assertTrue(session.acquire(owner) { true })
        assertEquals(setOf("k2", "k3"), fixture.journal?.keys)
        fixture.settings["k2"] = "27000"
        assertTrue(session.release(owner))
        assertEquals("external_change_kept", session.restoreResult)
        assertEquals("27000", fixture.settings["k2"])
        assertEquals("1", fixture.settings["k3"])
        assertFalse(fixture.writes.any { it.first == "k1" })
        assertFalse(session.recoveryPending())
    }

    @Test
    fun lostWriteReplyRollsBackTheActualChange() {
        val fixture = Fixture().apply { lostReply = "k2" }
        val session = fixture.session()
        assertFalse(session.acquire(Any()) { true })
        assertEquals("15000", fixture.settings["k1"])
        assertNull(fixture.settings["k2"])
        assertNull(fixture.journal)
    }

    @Test
    fun acknowledgedButIgnoredWriteCannotReportSuccess() {
        val fixture = Fixture().apply { ignoredWrite = "k1" }
        val session = fixture.session()
        assertFalse(session.acquire(Any()) { true })
        assertEquals("readback_failed", session.pauseResult)
        assertFalse(session.recoveryPending())
        assertEquals(1, fixture.writes.size)
    }

    @Test
    fun ignoredRestoreIsRetriedWithoutReplayingFinishedKeys() {
        val fixture = Fixture()
        val session = fixture.session()
        val owner = Any()
        assertTrue(session.acquire(owner) { true })
        fixture.ignoredWrite = "k2"
        assertFalse(session.release(owner))
        assertEquals("readback_failed", session.restoreResult)
        assertTrue(session.recoveryPending())
        assertEquals(setOf("k2", "k3"), fixture.journal?.keys)
        fixture.settings["k1"] = "600000"
        fixture.ignoredWrite = null
        assertTrue(fixture.session().recover())
        assertEquals("600000", fixture.settings["k1"])
        assertNull(fixture.settings["k2"])
        assertEquals("1", fixture.settings["k3"])
        assertNull(fixture.journal)
    }

    @Test
    fun failedRecoveryCannotBeOverwrittenByNewLease() {
        val fixture = Fixture()
        assertTrue(fixture.session().acquire(Any()) { true })
        val original = fixture.journal
        fixture.failRestore = true
        val next = fixture.session()
        assertFalse(next.acquire(Any()) { true })
        assertEquals("restore_pending", next.pauseResult)
        assertEquals("write_failed", next.restoreResult)
        assertEquals(original, fixture.journal)
        assertTrue(next.recoveryPending())
        fixture.failRestore = false
        assertTrue(next.recover())
        assertNull(fixture.journal)
    }

    @Test
    fun unchangedLegacyJournalCanBeClearedEvenWithoutAccess() {
        val fixture = Fixture().apply {
            journal = settings.toMap()
            accessError = "adb_unreachable"
        }
        val session = fixture.session()
        assertTrue(session.recover())
        assertTrue(fixture.writes.isEmpty())
        assertFalse(session.recoveryPending())
    }

    @Test
    fun leaseClosedDuringAcquireRollsBack() {
        val fixture = Fixture()
        val session = fixture.session()
        assertFalse(session.acquire(Any()) { fixture.writes.isEmpty() })
        assertEquals("cancelled", session.pauseResult)
        assertEquals("15000", fixture.settings["k1"])
        assertNull(fixture.journal)
    }

    @Test
    fun crashRecoveryRestoresJournaledSettingsOnNextProcess() {
        val fixture = Fixture()
        assertTrue(fixture.session().acquire(Any()) { true })
        val nextProcess = fixture.session()
        assertTrue(nextProcess.recoveryPending())
        assertTrue(nextProcess.recover())
        assertEquals("15000", fixture.settings["k1"])
        assertNull(fixture.settings["k2"])
        assertEquals("1", fixture.settings["k3"])
        assertFalse(nextProcess.recoveryPending())
    }
}
