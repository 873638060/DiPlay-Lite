package com.shilapi.xcertplay

import android.os.Build
import android.os.Debug
import android.os.Process

internal data class SmoothnessLoad(val cpuMs: Long, val gcCount: Long, val blockingGcMs: Long, val heapKiB: Long)

/** Called by the existing two-second UI heartbeat; expensive reads happen only once per window. */
internal class SmoothnessLoadMonitor(private val read: () -> SmoothnessLoad = ::readSmoothnessLoad) {
    private var previous: SmoothnessLoad? = null
    private var startMs = 0L
    private var lastTick = -1L
    private var maxUiDelay = 0L
    fun reset() { previous = null; lastTick = -1; maxUiDelay = 0 }
    fun tick(nowMs: Long): String? {
        if (lastTick >= 0) maxUiDelay = maxOf(maxUiDelay, nowMs - lastTick - 2_000)
        lastTick = nowMs
        val old = previous
        if (old != null && nowMs - startMs < 5_000) return null
        val current = read()
        previous = current
        val duration = nowMs - startMs
        val t0 = startMs
        startMs = nowMs
        if (old == null || duration <= 0) { maxUiDelay = 0; return null }
        fun delta(a: Long, b: Long) = if (a >= b && b >= 0) a - b else -1L
        val cpu = delta(current.cpuMs, old.cpuMs)
        val line = "Smoothness load t0Ms=$t0 t1Ms=$nowMs windowMs=$duration " +
            "processCpuPct=${if (cpu < 0) -1 else cpu * 100 / duration} " +
            "gcCount=${delta(current.gcCount, old.gcCount)} blockingGcMs=${delta(current.blockingGcMs, old.blockingGcMs)} " +
            "heapKiB=${current.heapKiB} uiTickDelayMs=$maxUiDelay"
        maxUiDelay = 0
        return line
    }
}

private fun readSmoothnessLoad(): SmoothnessLoad {
    fun runtimeStat(key: String): Long = if (Build.VERSION.SDK_INT >= 23) {
        runCatching { Debug.getRuntimeStat(key)?.toLongOrNull() ?: -1L }.getOrDefault(-1L)
    } else -1L
    val runtime = Runtime.getRuntime()
    return SmoothnessLoad(Process.getElapsedCpuTime(), runtimeStat("art.gc.gc-count"),
        runtimeStat("art.gc.blocking-gc-time"), (runtime.totalMemory() - runtime.freeMemory()) / 1024)
}
