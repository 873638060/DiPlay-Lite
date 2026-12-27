package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.shared.BuildConfig
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

internal fun hostMediaShadow(observer: MediaShadow?): MediaShadow {
    val path = System.getProperty("diplay.rustTestLibrary")
    assumeTrue("requires Rust shadow and host JNI", BuildConfig.RUST_SHADOW && path != null)
    MediaDiagnostics.initialize { System.load(checkNotNull(path)) }
    assertNotNull(MediaDiagnostics.reducer)
    return checkNotNull(observer)
}

class MediaShadowTest {
    @Test fun repeatedSequenceWrapsAndInterleavedInputKeepTheDomainsIndependent() {
        val navigation = hostMediaShadow(MediaShadow.navigation)
        val video = hostMediaShadow(MediaShadow.video)
        val touch = hostMediaShadow(MediaShadow.touch)
        val counters = listOf(navigation, video, touch)
        val before = counters.map { it.checked }
        val order = PromptOrder<Int> {}
        val coalescer = TouchMoveCoalescer()
        val burst = WirelessVideoBurst()
        val finger = com.shilapi.xcertplay.airplay.AirPlayContact(id = 0, x = 0.1, y = 0.5, down = true)
        val random = java.util.Random(3561)
        var seq = 65530
        var ms = 0L
        repeat(20_000) { i ->
            val gap = random.nextInt(310).toLong()
            ms += gap
            seq = (seq + random.nextInt(12)) and 0xffff
            order.offer(seq, i, ms * 1_000_000L)
            if (i % 5 == 1) order.flush(ms * 1_000_000L + random.nextInt(20_000_000))
            burst.input(ms, gap)
            burst.skip(ms, random.nextInt(6), random.nextInt(18).toLong())
            val action = coalescer.submit(listOf(finger.copy(id = i / 50, down = i % 50 != 49)))
            if (action is TouchMoveCoalescer.Action.ScheduleMove) {
                assertNull(coalescer.takePendingMove(action.generation - 1))
                assertNotNull(coalescer.takePendingMove(action.generation))
            }
        }
        counters.forEachIndexed { index, observer ->
            assertTrue(observer.checked - before[index] >= 20_000L)
            assertEquals(observer.summary(), 0L, observer.differences)
        }
    }

    @Test fun incompatibleOrMissingBackendIsUnavailable() {
        val wrong = PolicyReducer { _, _, _, _, _, _ -> 2L }
        assertNull(MediaDiagnostics.load({}, wrong))
        val legacy = PolicyReducer { kind, _, _, _, _, _ -> if (kind == 0) 1L else -1L }
        assertNull(MediaDiagnostics.load({}, legacy))
        assertNull(MediaDiagnostics.load({ throw SecurityException() }, wrong))
        assertNull(MediaDiagnostics.load({ throw UnsatisfiedLinkError() }, wrong))
        assertNull(MediaDiagnostics.load({}) { _, _, _, _, _, _ -> throw UnsatisfiedLinkError() })
    }

    @Test fun activityBaselineCountsOnlyNewSamplesWithoutClearingCounters() {
        if (!BuildConfig.RUST_SHADOW) {
            assertNull(MediaDiagnostics.baseline())
            return
        }
        val navigation = hostMediaShadow(MediaShadow.navigation)
        fun current() = "DiPlay mediaBase navigation=${navigation.checked}" +
            " video=${checkNotNull(MediaShadow.video).checked}" +
            " touch=${checkNotNull(MediaShadow.touch).checked}" +
            " link=${checkNotNull(MediaShadow.link).checked}"
        val original = navigation.checked
        assertEquals(current(), MediaDiagnostics.baseline())
        navigation.check(9, 4L, a = -1L)
        val newHeader = MediaDiagnostics.baseline()
        assertEquals(original + 1, navigation.checked)
        assertEquals(current(), newHeader)
        assertEquals(newHeader, MediaDiagnostics.baseline())
    }

    @Test fun ordinaryBuildDoesNotLoadOrReport() {
        if (BuildConfig.RUST_SHADOW) return
        MediaDiagnostics.initialize { fail("ordinary build loaded native code") }
        MediaDiagnostics.report { fail("ordinary build logged a comparison") }
        assertNull(MediaShadow.navigation)
        assertNull(MediaShadow.video)
        assertNull(MediaShadow.touch)
        assertNull(MediaShadow.link)
    }

    @Test fun recordsOnlyFirstDifferenceAndKeepsNumericReplayInputs() {
        hostMediaShadow(MediaShadow.video)
        val isolated = MediaShadow("test")
        repeat(500) { isolated.check(999, it.toLong(), 0, -1L) }
        assertEquals(500L, isolated.differences)
        assertEquals("domain=test checked=500 diff=500 replay=[media 999 0 -1 0 0 0 0] rust=-1", isolated.summary())
        val lines = mutableListOf<String>()
        MediaDiagnostics.report(lines::add)
        assertEquals(4, lines.size)
        assertTrue(lines.all { it.startsWith("rustMedia=v1 ") && "diff=0" in it })
    }
}
