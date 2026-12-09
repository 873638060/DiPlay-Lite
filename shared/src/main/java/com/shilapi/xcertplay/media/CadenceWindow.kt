package com.shilapi.xcertplay.media

/** Bounded timing samples. Owner supplies synchronization; no per-frame allocation or I/O. */
internal class CadenceWindow(private val capacity: Int = 1024) {
    private val values = LongArray(capacity)
    private var stored = 0
    private var count = 0
    private var max = 0L
    private var ge50 = 0
    private var ge100 = 0
    private var lt5 = 0
    fun add(ns: Long) {
        if (ns < 0) return
        if (stored < capacity) values[stored++] = ns / 1000
        count++
        max = maxOf(max, ns / 1000)
        if (ns >= 50_000_000L) ge50++
        if (ns >= 100_000_000L) ge100++
        if (ns < 5_000_000L) lt5++
    }
    fun take(): String {
        val sorted = values.copyOf(stored).also { it.sort() }
        fun p(percent: Int) = if (stored == 0) -1L else sorted[(stored - 1) * percent / 100]
        val result = "n=$count sampled=$stored p50Us=${p(50)} p90Us=${p(90)} p99Us=${p(99)} " +
            "maxUs=$max ge50=$ge50 ge100=$ge100 lt5=$lt5"
        clear()
        return result
    }
    fun clear() { stored = 0; count = 0; max = 0; ge50 = 0; ge100 = 0; lt5 = 0 }
}
