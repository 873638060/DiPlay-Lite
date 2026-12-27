package com.shilapi.xcertplay

import com.shilapi.xcertplay.airplay.AirPlayContact
import com.shilapi.xcertplay.airplay.AirPlayListenerIdentity
import com.shilapi.xcertplay.airplay.AirPlayTcpAccepted
import com.shilapi.xcertplay.media.*
import com.shilapi.xcertplay.network.WirelessStartupFailure
import com.shilapi.xcertplay.orchestration.*
import com.shilapi.xcertplay.orchestration.SessionEvent.*
import java.lang.management.ManagementFactory
import java.time.Instant
import java.util.ArrayDeque
import java.util.SplittableRandom
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// Headless workload. All timestamps used by policies are deterministic synthetic values.
// No device transport, media payloads, Android classes, decoders or audio devices are started.
private const val CYCLES = 1_000
private const val PACKETS = 100_000
private const val FRAMES = 100_000
private const val TOUCHES = 10_000
private const val MILLION = 1_000_000L

private fun sessions(seed: Long): Long {
    val rng = SplittableRandom(seed)
    val failure: (String) -> Unit = { line ->
        if ("unavailable" in line || "diff=0 " !in line) throw AssertionError(line)
    }
    fun observer(domain: String) = checkNotNull(RecoveryShadow.create(domain, failure) {})
    val retry = observer("retry")
    val tcp = observer("tcp")
    val reconnect = observer("reconnect")
    val policy = ReconnectPolicy(reconnect)
    var checked = 0L
    repeat(CYCLES) { cycle ->
        // Explicit state witnesses, never copied from Rust's return value.
        val session = checkNotNull(SessionShadow.create(failure) {})
        var generation = 0
        var events = 0L
        fun step(event: SessionEvent, phase: Int, token: Int = 0, pending: Int = 0, wait: Boolean = false,
                 accept: Boolean = true, owner: Boolean = true, blocked: Boolean = false, old: Boolean = false) {
            val source = if (old) generation - 1 else generation
            if (accept && (event == STOP || event == RESTART)) generation++
            session.observe(event, source, token, !owner, blocked, accept, generation, phase, wait, pending)
            events++
        }

        val id = rng.nextInt(1, SessionShadow.MAX_TOKEN)
        step(WAIT_WIFI, SessionShadow.READY, wait = true)
        step(WIFI_ON, SessionShadow.READY, wait = true, blocked = true, accept = false)
        step(WIFI_ON, SessionShadow.READY)
        step(BIND, SessionShadow.BOUND)
        step(ACTIVE, SessionShadow.ACTIVE)
        step(ENDED, SessionShadow.ACTIVE, owner = false, accept = false)
        step(ENDED, SessionShadow.BOUND)
        step(ARM_RETRY, SessionShadow.BOUND, token = id, pending = id)
        step(FIRE_RETRY, SessionShadow.BOUND, token = id + 1, pending = id, accept = false)
        if (rng.nextBoolean()) {
            step(CANCEL_RETRY, SessionShadow.BOUND, token = id)
            step(ACTIVE, SessionShadow.ACTIVE)
            step(FIRE_RETRY, SessionShadow.ACTIVE, token = id, accept = false)
            step(ENDED, SessionShadow.BOUND)
            step(ARM_RETRY, SessionShadow.BOUND, token = id, pending = id)
        }
        step(FIRE_RETRY, SessionShadow.BOUND, token = id)
        step(RESTART, SessionShadow.CLOSING)
        step(CLOSED, SessionShadow.CLOSING, old = true, accept = false)
        step(CLOSED, SessionShadow.READY)
        step(BIND, SessionShadow.BOUND)
        step(ACTIVE, SessionShadow.ACTIVE)
        step(ENDED, SessionShadow.ACTIVE, old = true, accept = false)
        step(STOP, SessionShadow.STOPPED)
        step(RESTART, SessionShadow.STOPPED, accept = false)
        step(BIND, SessionShadow.STOPPED, old = true, accept = false)
        check(session.checked == events && session.differences == 0L)
        checked += events

        // Real reconnect gates and delays. Verify stale ownership, duplicate and veto handling.
        val veto = rng.nextInt(7)
        val gate = policy.gate(veto != 0, veto != 1, veto == 2, veto == 3, veto == 4, veto == 5, veto == 6)
        check(gate == when (veto) {
            in 0..1 -> ReconnectPolicy.Gate.STALE
            2 -> ReconnectPolicy.Gate.DEFER_MENU
            else -> ReconnectPolicy.Gate.BLOCKED
        })
        check(policy.gate(true, true, false, false, false, false, false) == ReconnectPolicy.Gate.ALLOW)
        val tunnel = rng.nextBoolean()
        val attempt = rng.nextInt(32)
        check(policy.delayMillis(attempt, tunnel) ==
            if (tunnel) 15_000L else minOf(30_000L, 2_000L shl attempt))

        val budget = WirelessStartupRetryBudget(retry)
        check(budget.nextDelayMillis(WirelessStartupFailure.HOTSPOT_CONFIGURATION) == null)
        for (delay in longArrayOf(2000, 4000, 8000, 16000, 30000)) check(budget.nextDelayMillis() == delay)
        check(budget.nextDelayMillis() == null)
        val now = rng.nextLong(1_000_000)
        check(budget.firstFrame(session, now))
        check(!budget.resetIfStable(session, now + 59999))
        check(!budget.resetIfStable(Any(), now + 60000))
        check(budget.resetIfStable(session, now + 60000))
        budget.disconnected()
        check(budget.nextDelayMillis() == 2000L)
        budget.manualRetry()
        check(budget.retries == 0)

        // Fake the clock and the scheduler only. Keep callbacks after cancellation to exercise
        // the real stale-generation guard. Identical values must not merge two accepted sockets.
        val owner = AirPlayListenerIdentity(cycle)
        val mode = rng.nextInt(6)
        val callbacks = ArrayList<() -> Unit>()
        var alive = 0
        var timeouts = 0
        var time = now
        val watch = FirstTcpWatchdog(owner, { delay, action ->
            check(delay in 0L..30000L)
            callbacks.add(action)
            alive++
            var cancelled = false
            val cancel: () -> Unit = {
                check(!cancelled)
                cancelled = true
                alive--
            }
            cancel
        }, { timeouts++ }, { time * MILLION }, noActivityTimeoutMillis = 12_000,
            hasPeerActivity = { mode == 1 }, shadow = tcp)
        watch.startSessionSent(now * MILLION)
        check(callbacks.size == 2)
        val socket = AirPlayTcpAccepted(owner, false, now * MILLION)
        check(!watch.accepted(socket.copy(internal = true)))
        check(!watch.accepted(socket.copy(listener = AirPlayListenerIdentity(cycle))))
        if (mode < 2) {
            time += 12_000
            alive-- // the early timer fired, so the scheduler no longer holds it
            callbacks[1]()
            check(timeouts == if (mode == 1) 0 else 1)
            time += 18_000
            callbacks[0]()
        } else {
            val second = socket.copy()
            check(watch.accepted(socket) && watch.accepted(second))
            watch.onTcpClosedBeforeEstablished(socket)
            watch.onTcpClosedBeforeEstablished(socket.copy())
            check(callbacks.size == 2)
            watch.onTcpClosedBeforeEstablished(second)
            check(callbacks.size == 3)
            callbacks[0]()
            callbacks[1]()
            check(timeouts == 0)
            when (mode) {
                3 -> check(watch.sessionEstablished())
                4 -> check(watch.terminate())
                5 -> check(watch.accepted(socket.copy()))
            }
            time += 5000
            callbacks[2]()
        }
        watch.terminate()
        callbacks.forEach { it() }
        check(alive == 0 && watch.terminated)
        check(timeouts == if (mode < 3) 1 else 0)
    }
    for (observer in listOf(retry, tcp, reconnect)) {
        check(observer.checked >= CYCLES * 3L && observer.differences == 0L)
        checked += observer.checked
    }
    return checked
}

private fun navigation(seed: Long) {
    val rng = SplittableRandom(seed)
    var delivered = 0
    var gapSum = 0
    var previous = -1
    val order = PromptOrder<Int>(onGap = { gapSum += it }) { seq ->
        if (previous != -1) check(((seq - previous) and 0xffff) in 1..19)
        previous = seq
        delivered++
    }
    var seq = 65530
    var latePairs = 0
    var expectedLoss = 0
    var now = 0L
    repeat(PACKETS / 5) {
        // Five packets: first, reversed pair (timely or late), duplicate, gap.
        order.offer(seq, seq, now)
        val first = (seq + 1) and 0xffff
        val second = (seq + 2) and 0xffff
        now += MILLION
        order.offer(second, second, now)
        order.flush(now + MILLION)
        val pairMs = rng.nextInt(1, 17)
        if (pairMs > 10) {
            latePairs++
            expectedLoss++
            order.flush(now + 10 * MILLION)
        }
        now += pairMs * MILLION
        order.offer(first, first, now)
        order.offer(second, second, now)
        val gap = rng.nextInt(2, 19)
        expectedLoss += gap
        val last = (seq + 3 + gap) and 0xffff
        order.offer(last, last, now + MILLION)
        seq = (last + 1) and 0xffff
        now += 2 * MILLION
    }
    order.flush(now, ending = true)
    check(order.repaired == PACKETS / 5 - latePairs)
    check(order.duplicates == PACKETS / 5 + latePairs)
    check(order.missing == expectedLoss && gapSum == expectedLoss)
    check(delivered + order.duplicates == PACKETS)
}

private fun video(seed: Long) {
    val rng = SplittableRandom(seed)
    val burst = WirelessVideoBurst()
    val queue = VideoDecodeQueue(maxFrames = 8, maxBytes = 512)
    val expected = ArrayDeque<VideoJob>()
    val shapes = listOf(16, 32, 64, 128, 512, 513).map { ByteArray(it) }
    var bytes = 0
    var now = 0L
    var resyncs = 0
    fun take() {
        val frame = queue.poll(0)
        check(frame === expected.pollFirst())
        if (frame is VideoJob.Frame) bytes -= frame.nalus.size
        if (frame === VideoJob.Resync) resyncs++
    }
    repeat(FRAMES) { i ->
        val gap = if (i % 29 == 0) rng.nextLong(249, 351) else rng.nextLong(40)
        now += gap
        burst.input(now, gap)
        val n = rng.nextInt(5)
        val sinceShown = rng.nextLong(18)
        if (burst.skip(now, n, sinceShown)) check(n >= 2 && sinceShown <= 11L)
        val payload = shapes[if (i % 67 == 0) 5 else rng.nextInt(5)]
        val frame = VideoJob.Frame(payload, receivedNs = now * MILLION)
        val age = 800 * MILLION + rng.nextInt(3) - 1
        check(frame.isOverAge(frame.receivedNs + age, 800 * MILLION) == (age > 800 * MILLION))
        queue.offer(frame)
        val count = expected.size - if (expected.peekFirst() === VideoJob.Resync) 1 else 0
        if (bytes + payload.size > 512 || count >= 8) {
            expected.clear()
            expected.add(VideoJob.Resync)
            bytes = 0
        }
        if (payload.size <= 512) {
            bytes += payload.size
            expected.add(frame)
        }
        if (rng.nextBoolean()) take()
        if (i % 101 == 0) while (expected.isNotEmpty()) take()
    }
    while (expected.isNotEmpty()) take()
    check(bytes == 0 && resyncs > 0 && queue.drain().isEmpty() && queue.poll(0) == null)
}

private fun touches(seed: Long) {
    val rng = SplittableRandom(seed)
    val coalescer = TouchMoveCoalescer()
    repeat(TOUCHES / 10) { cycle ->
        val a = AirPlayContact(cycle, rng.nextDouble(), 0.5, true)
        val b = AirPlayContact(-cycle - 1, rng.nextDouble(), 0.5, true)
        val first = listOf(a)
        val last = listOf(a.copy(y = rng.nextDouble()))
        val pair = listOf(a, b)
        val swapped = listOf(b, a)
        val immediate = TouchMoveCoalescer.Action.SendImmediately
        check(coalescer.submit(first) === immediate)
        val id = (coalescer.submit(first) as TouchMoveCoalescer.Action.ScheduleMove).generation
        check(coalescer.submit(last) === TouchMoveCoalescer.Action.Coalesced)
        check(coalescer.takePendingMove(id - 1) == null && coalescer.takePendingMove(id) === last)
        check(coalescer.submit(first) is TouchMoveCoalescer.Action.ScheduleMove)
        check(coalescer.submit(pair) === immediate)
        val id2 = (coalescer.submit(pair) as TouchMoveCoalescer.Action.ScheduleMove).generation
        check(coalescer.takePendingMove(id) == null)
        check(coalescer.submit(swapped) === immediate)
        check(coalescer.takePendingMove(id2) == null)
        check(coalescer.submit(swapped) is TouchMoveCoalescer.Action.ScheduleMove)
        check(coalescer.submit(listOf(b.copy(down = false), a.copy(down = false))) === immediate)
        check(coalescer.submit(emptyList()) === immediate)
        check(coalescer.takePendingMove(id2 + 1) == null)
    }
}

fun main(args: Array<String>) {
    val target = args[0].toLong()
    val minutes = args[1].toLong()
    val pause = args[2].toLong()
    val seed = args[3].toLong()
    MediaDiagnostics.start()
    check(MediaDiagnostics.reducer != null) { "JNI unavailable" }
    val observers = listOfNotNull(MediaShadow.navigation, MediaShadow.video, MediaShadow.touch)
    check(observers.size == 3)
    val pool = Executors.newFixedThreadPool(4) { job -> Thread(job, "replay-worker").apply { isDaemon = true } }
    val body = ManagementFactory.getMemoryMXBean()
    val threads = ManagementFactory.getThreadMXBean()
    val collectors = ManagementFactory.getGarbageCollectorMXBeans()
    val os = ManagementFactory.getOperatingSystemMXBean() as? com.sun.management.OperatingSystemMXBean
    val start = System.nanoTime()
    val wallStart = Instant.now()
    var batch = 0L
    var wireless = 0L
    var slowest = 0L
    var lastReport = 0L
    var maxHeap = 0L
    val counts = LongArray(3)
    fun elapsed() = (System.nanoTime() - start) / MILLION
    fun snapshot(label: String) {
        val countsTotal = wireless + observers.sumOf { it.checked }
        val gcRuns = collectors.sumOf { it.collectionCount }
        val heapKiB = body.heapMemoryUsage.used / 1024
        print("$label utc=" + Instant.now() + " elapsedMs=" + elapsed())
        print(" batches=$batch sessions=" + batch * CYCLES + " reconnect=" + batch * CYCLES)
        print(" navPackets=" + batch * PACKETS + " videoFrames=" + batch * FRAMES + " touchEvents=" + batch * TOUCHES)
        print(" checks=$countsTotal wirelessChecks=$wireless navChecks=" + observers[0].checked)
        print(" videoChecks=" + observers[1].checked + " touchChecks=" + observers[2].checked)
        print(" diff=0 heapKiB=$heapKiB peakSampledKiB=$maxHeap gcRuns=$gcRuns")
        print(" threads=" + threads.threadCount + " peakThreads=" + threads.peakThreadCount)
        println(" processCpuMs=" + (os?.processCpuTime ?: 0L) / MILLION + " slowestBatchMs=$slowest")
    }
    println("START utc=$wallStart seed=$seed minBatches=$target minMinutes=$minutes pauseMs=$pause " +
        "jvm=" + System.getProperty("java.version") + " heapLimitMiB=" + body.heapMemoryUsage.max / 1048576)
    try {
        do {
            val base = seed + batch * 4
            val before = System.nanoTime()
            val tasks = listOf(
                Callable { sessions(base) },
                Callable { navigation(base + 1); 0L },
                Callable { video(base + 2); 0L },
                Callable { touches(base + 3); 0L }
            )
            try {
                for (future in pool.invokeAll(tasks, 120, TimeUnit.SECONDS)) wireless += future.get()
                check(MediaDiagnostics.reducer != null)
                val floors = intArrayOf(PACKETS, FRAMES, TOUCHES)
                for ((i, obs) in observers.withIndex()) {
                    check(obs.differences == 0L && obs.checked - counts[i] >= floors[i]) { obs.summary() }
                    counts[i] = obs.checked
                }
            } catch (error: Throwable) {
                System.err.println("FAIL batch=$batch replaySeed=$base")
                throw error
            }
            batch++
            slowest = maxOf(slowest, (System.nanoTime() - before) / MILLION)
            maxHeap = maxOf(maxHeap, body.heapMemoryUsage.used / 1024)
            if (batch == 1L || elapsed() - lastReport >= 60_000) {
                snapshot("HEARTBEAT")
                lastReport = elapsed()
            }
            if (batch >= target && elapsed() >= minutes * 60_000L) break
            if (pause > 0L) Thread.sleep(pause)
        } while (true)
    } finally {
        pool.shutdownNow()
        check(pool.awaitTermination(5, TimeUnit.SECONDS))
    }
    snapshot("PASS")
}
