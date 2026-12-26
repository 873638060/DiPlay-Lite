package com.shilapi.xcertplay.airplay

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class RustShadowTest {
    private class Stub : MediaObserver {
        override fun abiVersion() = 2
        override fun observeRead(expected: Int, sequence: Int, readNs: Long) = 0L
        override fun frameExcess(sourcePrev: Long, source: Long, arrivalPrev: Long, arrival: Long): Long =
            throw UnsatisfiedLinkError()
    }

    @Test fun loadAndSymbolFailuresNeverChangeTheMediaPath() {
        assertNull(RustShadow.load { throw UnsatisfiedLinkError() })
        assertNull(RustShadow.load { throw SecurityException() })
        assertNull(RustShadow.load { Stub() })
        val shadow = RustShadow(Stub())
        shadow.read(1, 1, 2, 0, late = false, longRead = false)
        assertTrue(shadow.take().contains("rustDiff=1"))
        shadow.frame(1, 2, 3, 4, 0)
        assertTrue(shadow.take().contains("rustShadow=unavailable rustChecked=0 rustDiff=0"))
    }

    private fun hostShadow(): RustShadow {
        val path = System.getProperty("diplay.rustTestLibrary")
        assumeTrue("Host JNI comparison needs DIPLAY_RUST_TEST_LIBRARY", path != null)
        val observer = RustShadow.load {
            System.load(path!!)
            RustBindings
        }
        return RustShadow(checkNotNull(observer) { "Host JNI failed to load or ABI mismatch" })
    }

    @Test fun hostJniMatchesKotlinAcrossWrapGapsAndWindows() {
        val shadow = hostShadow()
        shadow.read(65535, 249_999_999, 0, 0, late = false, longRead = false)
        shadow.read(65535, 250_000_000, 0, 0, late = true, longRead = true)
        assertEquals(" rustShadow=v1 rustChecked=2 rustDiff=0", shadow.take())
        shadow.read(3, 350_000_000, 4, 3, late = false, longRead = true)
        shadow.read(32772, 2, 4, 0, late = true, longRead = false)
        shadow.frame(5, 10, 1, 50_000_006, 50_000_000)
        shadow.frame(5, 10, 1, 50_000_005, 0)
        assertEquals(" rustShadow=v1 rustChecked=4 rustDiff=0", shadow.take())
        assertEquals(-1L, RustBindings.observeRead(65536, 1, 5))
    }

    @Test fun realReceiversCompareTheSameMetadataAndReportOnlyOncePerWindow() {
        assumeTrue("Needs the Rust build and host JNI library",
            com.shilapi.xcertplay.shared.BuildConfig.RUST_SHADOW &&
                System.getProperty("diplay.rustTestLibrary") != null)
        val lines = mutableListOf<String>()
        var now = 1L
        val stats = StreamReceiveStats("audio", lines::add, shadow = hostShadow()) { now }
        for (seq in listOf(65535, 0, 3, 2, 4)) {
            stats.reading()
            now += 250_000_000L
            stats.received(48, seq)
            stats.processed()
        }
        stats.flush(ended = true)
        assertTrue(lines.single().contains("seqForwardGaps=2 lateOrDuplicate=1"))
        assertTrue(lines.single().contains("rustShadow=v1 rustChecked=5 rustDiff=0"))
        val timeline = ScreenFrameTimeline(lines::add, shadow = hostShadow())
        timeline.frame(1, 1, 1, 0, 0, 0)
        timeline.frame(33_333_334, 300_000_001, 2, 1, 2, 0)
        timeline.frame(0, 5_000_000_001, 3, 1, 2, 0)
        val summary = lines.single { it.startsWith("Video timeline stats") }
        assertTrue(summary.contains("intervalExcessMaxMs=266 rustShadow=v1 rustChecked=2 rustDiff=0"))
    }
}
