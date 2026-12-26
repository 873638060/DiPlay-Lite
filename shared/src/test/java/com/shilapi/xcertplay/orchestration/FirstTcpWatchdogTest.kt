package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.airplay.AirPlayListenerIdentity
import com.shilapi.xcertplay.airplay.AirPlayTcpAccepted
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class FirstTcpWatchdogTest {
    private var now = 0L
    private var deadline: Long? = null
    private var timer: (() -> Unit)? = null
    private var failures = 0
    private val identity = AirPlayListenerIdentity(7)
    private fun watchdog() = FirstTcpWatchdog(identity, { delay, action ->
        deadline = now + delay
        timer = action
        val cancel: () -> Unit = { deadline = null }
        cancel
    }, { failures++ }, { now * 1_000_000 })
    private fun event(owner: AirPlayListenerIdentity = identity, internal: Boolean = false) =
        AirPlayTcpAccepted(owner, internal, now * 1_000_000)

    @Test fun noSuccessfulStartSessionDoesNotArmTimer() {
        watchdog()
        now = 60_000
        assertNull(timer)
        assertEquals(0, failures)
    }

    @Test fun repeatedStartDoesNotExtendDeadline() {
        val watch = watchdog()
        watch.startSessionSent(0)
        now = 20_000
        watch.startSessionSent(now * 1_000_000)
        assertEquals(30_000L, deadline)
        now = 30_000
        timer!!()
        assertEquals(1, failures)
        assertTrue(watch.terminated)
        timer!!()
        assertEquals(1, failures)
    }

    @Test fun earlyAcceptAvoidsTimerAndDoesNotDeclareSessionActive() {
        val logs = mutableListOf<String>()
        val watch = FirstTcpWatchdog(identity, { _, _ -> error("Unexpected timer") }, {}, log = logs::add)
        assertTrue(watch.accepted(event()))
        watch.startSessionSent(1)
        assertFalse(logs.any { it.contains("session established") })
        assertFalse(watch.terminated)
    }

    @Test fun localProbeAndOtherListenerCannotCancelTimer() {
        val watch = watchdog()
        watch.startSessionSent(0)
        assertFalse(watch.accepted(event(internal = true)))
        assertFalse(watch.accepted(event(AirPlayListenerIdentity(6))))
        assertFalse(watch.accepted(event(AirPlayListenerIdentity(7))))
        now = 30_000
        timer!!()
        assertEquals(1, failures)
    }

    @Test fun acceptWinsAgainstAlreadyQueuedTimeout() {
        val watch = watchdog()
        watch.startSessionSent(0)
        now = 30_000
        assertTrue(watch.accepted(event()))
        timer!!()
        assertEquals(0, failures)
        assertFalse(watch.terminated)
    }

    @Test fun timeoutWinsAndLateAcceptCannotRevive() {
        val watch = watchdog()
        watch.startSessionSent(0)
        now = 30_000
        timer!!()
        assertFalse(watch.accepted(event()))
        assertFalse(watch.sessionEstablished())
        assertFalse(watch.terminate())
        assertEquals(1, failures)
    }

    @Test fun sessionSuccessAndUserCancellationInvalidateQueuedTimer() {
        for (success in listOf(true, false)) {
            val watch = watchdog()
            watch.startSessionSent(0)
            if (success) watch.sessionEstablished() else watch.terminate()
            now = 60_000
            timer!!()
            assertEquals(0, failures)
        }
    }

    @Test fun oldTimerCannotEndNewAttempt() {
        val old = watchdog()
        old.startSessionSent(0)
        val queued = timer!!
        old.terminate()
        val current = watchdog()
        current.startSessionSent(0)
        queued()
        assertFalse(current.terminated)
        assertEquals(0, failures)
    }

    @Test fun tcpClosedBeforeEstablishedRearmsTimeout() {
        val watch = watchdog()
        watch.startSessionSent(0)
        val connection = event()
        assertTrue(watch.accepted(connection))
        // Initially cancel() was called on accept
        assertNull(deadline)
        // TCP closes abruptly before session established (e.g. ECONNRESET)
        watch.onTcpClosedBeforeEstablished(connection, graceMillis = 5_000)
        assertEquals(now + 5_000L, deadline)
        now += 5_000L
        timer!!()
        assertEquals(1, failures)
        assertTrue(watch.terminated)
    }

    @Test fun establishedSessionIgnoresTcpClosedBeforeEstablished() {
        val watch = watchdog()
        watch.startSessionSent(0)
        val connection = event()
        assertTrue(watch.accepted(connection))
        assertTrue(watch.sessionEstablished())
        watch.onTcpClosedBeforeEstablished(connection, graceMillis = 5_000)
        assertNull(deadline)
        assertEquals(0, failures)
    }

    @Test fun bothCloseOrdersRearmOnceAfterLastRealConnectionEvenWithIdenticalTimestamps() {
        for (olderFirst in listOf(true, false)) {
            val watch = watchdog()
            watch.startSessionSent(0)
            val a = event()
            val b = event()
            assertEquals(a, b) // Identity must not depend on timestamp resolution.
            assertTrue(watch.accepted(a))
            assertTrue(watch.accepted(b))
            val first = if (olderFirst) a else b
            val last = if (olderFirst) b else a
            watch.onTcpClosedBeforeEstablished(first)
            watch.onTcpClosedBeforeEstablished(first)
            watch.onTcpClosedBeforeEstablished(event())
            assertNull(deadline)
            watch.onTcpClosedBeforeEstablished(last)
            val grace = timer
            assertEquals(now + 5_000L, deadline)
            watch.onTcpClosedBeforeEstablished(last)
            assertSame(grace, timer)
            watch.terminate()
        }
    }

    @Test fun unknownCloseCannotReplaceInitialTimeoutOrReviveAStoppedListener() {
        val watch = watchdog()
        watch.startSessionSent(0)
        val full = timer
        watch.onTcpClosedBeforeEstablished(event(internal = true))
        watch.onTcpClosedBeforeEstablished(event(AirPlayListenerIdentity(7)))
        assertSame(full, timer)
        val connected = event()
        assertTrue(watch.accepted(connected))
        assertTrue(watch.terminate())
        watch.onTcpClosedBeforeEstablished(connected)
        assertNull(deadline)
    }

    @Test fun cancelledFullEarlyAndGraceCallbacksCannotShortenNewGracePeriod() {
        val timers = mutableListOf<() -> Unit>()
        val watch = FirstTcpWatchdog(
            listener = identity,
            schedule = { _, action -> timers.add(action); { } },
            onTimeout = { failures++ },
            nowNanos = { 0L },
            noActivityTimeoutMillis = 12_000,
            hasPeerActivity = { error("A retired timer must not inspect discovery activity") },
        )
        watch.startSessionSent(0)
        repeat(2) {
            val connection = event()
            assertTrue(watch.accepted(connection))
            watch.onTcpClosedBeforeEstablished(connection)
        }
        assertEquals(4, timers.size)
        timers.dropLast(1).forEach { it() }
        assertFalse(watch.terminated)
        assertEquals(0, failures)
        timers.last()()
        timers.last()()
        assertTrue(watch.terminated)
        assertEquals(1, failures)
    }

    @Test fun startAfterEarlyTcpCloseSupersedesPriorGraceTimer() {
        val watch = watchdog()
        val connection = event()
        assertTrue(watch.accepted(connection))
        watch.onTcpClosedBeforeEstablished(connection)
        val grace = timer!!
        watch.startSessionSent(0)
        assertEquals(30_000L, deadline)
        grace()
        assertFalse(watch.terminated)
        timer!!()
        assertEquals(1, failures)
    }

    @Test fun hostJniChecksDeadlinesActivityCancellationAndLateEvents() {
        val comparison = hostRecovery("tcp")
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
        var samples = 0
        var peer = true
        fun create() = FirstTcpWatchdog(
            listener = identity,
            schedule = { delay, action -> scheduled.add(delay to action); { } },
            onTimeout = { failures++ },
            nowNanos = { now * 1_000_000L },
            noActivityTimeoutMillis = 12_000,
            hasPeerActivity = { samples++; peer },
            shadow = comparison,
        )
        val watch = create()
        now = 5_000
        watch.startSessionSent(1_000_000_001L)
        watch.startSessionSent(2_000_000_000L)
        assertEquals(listOf(26_001L, 8_001L), scheduled.map { it.first })
        assertFalse(watch.accepted(event(internal = true)))
        assertFalse(watch.accepted(event(AirPlayListenerIdentity(7))))
        scheduled[1].second()
        val a = event()
        val b = event()
        assertTrue(watch.accepted(a))
        assertTrue(watch.accepted(b))
        val beforeClose = comparison.checked
        watch.onTcpClosedBeforeEstablished(a)
        assertEquals(beforeClose, comparison.checked)
        watch.onTcpClosedBeforeEstablished(b)
        assertEquals(beforeClose + 1L, comparison.checked)
        assertEquals(5_000L, scheduled.last().first)
        scheduled.first().second()
        assertFalse(watch.terminated)
        scheduled.last().second()
        assertFalse(watch.sessionEstablished())
        assertFalse(watch.terminate())
        assertEquals(1, failures)
        assertEquals(1, samples)

        val early = create()
        peer = false
        now = 32_000
        early.startSessionSent(0)
        assertEquals(listOf(0L, 0L), scheduled.takeLast(2).map { it.first })
        scheduled.last().second()
        assertTrue(early.terminated)
        assertEquals(2, failures)
        assertEquals(2, samples)

        val completed = create()
        val accepted = event()
        assertTrue(completed.accepted(accepted))
        completed.startSessionSent(0)
        assertTrue(completed.sessionEstablished())
        completed.onTcpClosedBeforeEstablished(accepted)
        assertTrue(completed.terminate())
        assertFalse(completed.accepted(event()))
        assertEquals(5, scheduled.size)
        assertTrue(comparison.checked >= 18L)
        assertEquals(0L, comparison.differences)
    }

    @Test fun noActivityTimeoutFiresEarlyWhenPeerShowsNoDiscoveryActivity() {
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
        val watch = FirstTcpWatchdog(
            listener = identity,
            schedule = { delay, action ->
                scheduled.add((now + delay) to action)
                val cancel: () -> Unit = {}
                cancel
            },
            onTimeout = { failures++ },
            nowNanos = { now * 1_000_000 },
            timeoutMillis = 30_000L,
            noActivityTimeoutMillis = 12_000L,
            hasPeerActivity = { false },
        )
        watch.startSessionSent(0)
        assertEquals(listOf(30_000L, 12_000L), scheduled.map { it.first })
        now = 12_000L
        scheduled[1].second()
        assertEquals(1, failures)
        assertTrue(watch.terminated)
        now = 30_000L
        scheduled[0].second()
        assertEquals(1, failures)
    }

    @Test fun noActivityCheckWaitsFullTimeoutWhenPeerDiscoveryIsActive() {
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
        val watch = FirstTcpWatchdog(
            listener = identity,
            schedule = { delay, action ->
                scheduled.add((now + delay) to action)
                val cancel: () -> Unit = {}
                cancel
            },
            onTimeout = { failures++ },
            nowNanos = { now * 1_000_000 },
            timeoutMillis = 30_000L,
            noActivityTimeoutMillis = 12_000L,
            hasPeerActivity = { true },
        )
        watch.startSessionSent(0)
        now = 12_000L
        scheduled[1].second()
        assertEquals(0, failures)
        assertFalse(watch.terminated)
        now = 30_000L
        scheduled[0].second()
        assertEquals(1, failures)
        assertTrue(watch.terminated)
    }

    @Test fun concurrentAcceptAndTimeoutHaveExactlyOneOutcome() {
        repeat(50) {
            lateinit var expire: () -> Unit
            val outcomes = AtomicInteger()
            val watch = FirstTcpWatchdog(identity, { _, action -> expire = action; {} }, { outcomes.incrementAndGet() })
            watch.startSessionSent(0)
            val start = CountDownLatch(1)
            val tcp = thread { start.await(); if (watch.accepted(event())) outcomes.incrementAndGet() }
            val timeout = thread { start.await(); expire() }
            start.countDown()
            tcp.join(2_000); timeout.join(2_000)
            assertFalse(tcp.isAlive); assertFalse(timeout.isAlive)
            assertEquals(1, outcomes.get())
        }
    }
}
