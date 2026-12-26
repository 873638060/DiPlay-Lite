package com.shilapi.xcertplay.airplay

import com.shilapi.xcertplay.shared.BuildConfig

/** ABI 1. Primitive metadata only. No buffers, callbacks, session handles or device IO. */
internal interface MediaObserver {
    fun abiVersion(): Int
    fun observeRead(expected: Int, sequence: Int, readNs: Long): Long
    fun frameExcess(sourcePrev: Long, source: Long, arrivalPrev: Long, arrival: Long): Long
}

internal object RustBindings : MediaObserver {
    external override fun abiVersion(): Int
    external override fun observeRead(expected: Int, sequence: Int, readNs: Long): Long
    external override fun frameExcess(sourcePrev: Long, source: Long, arrivalPrev: Long, arrival: Long): Long
}

/** Owned by a single receiver. Shadow output is diagnostic only; Kotlin stays authoritative. */
internal class RustShadow(private var observer: MediaObserver?) {
    private var expected = -1
    private var checked = 0
    private var differences = 0

    fun read(sequence: Int, readNs: Long, next: Int, missing: Int, late: Boolean, longRead: Boolean) {
        val core = observer ?: return
        val bits = try {
            core.observeRead(expected, sequence, readNs)
        } catch (_: LinkageError) {
            observer = null
            return
        }
        checked++
        if (bits < 0) {
            differences++
            return
        }
        // Low 17 bits store next + 1, then a 15-bit gap, late and long-read flags.
        expected = (bits and 0x1ffff).toInt() - 1
        if (expected != next || ((bits ushr 17) and 0x7fff).toInt() != missing ||
            (bits and (1L shl 32) != 0L) != late || (bits and (1L shl 33) != 0L) != longRead) {
            differences++
        }
    }

    fun frame(sourcePrev: Long, source: Long, arrivalPrev: Long, arrival: Long, excess: Long) {
        val core = observer ?: return
        val result = try {
            core.frameExcess(sourcePrev, source, arrivalPrev, arrival)
        } catch (_: LinkageError) {
            observer = null
            return
        }
        checked++
        if (result != excess) differences++
    }

    fun take(): String {
        val state = if (observer == null) "unavailable" else "v1"
        val message = " rustShadow=$state rustChecked=$checked rustDiff=$differences"
        checked = 0
        differences = 0
        return message
    }

    companion object {
        private val native by lazy {
            load {
                System.loadLibrary("diplay_core")
                RustBindings
            }
        }

        internal fun load(loader: () -> MediaObserver): MediaObserver? = try {
            loader().takeIf { it.abiVersion() == 1 }
        } catch (_: LinkageError) {
            null
        } catch (_: SecurityException) {
            null
        }

        fun create(): RustShadow? = if (BuildConfig.RUST_SHADOW) RustShadow(native) else null
    }
}
