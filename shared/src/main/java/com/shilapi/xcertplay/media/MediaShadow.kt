package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.shared.BuildConfig
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal fun interface PolicyReducer {
    fun decide(kind: Int, flags: Int, a: Long, b: Long, c: Long, d: Long): Long
}

internal object PolicyBindings : PolicyReducer {
    external override fun decide(kind: Int, flags: Int, a: Long, b: Long, c: Long, d: Long): Long
}

/** Process counters across receiver threads. No callbacks or I/O inside a queue lock. */
internal class MediaShadow(private val domain: String) {
    private val count = AtomicLong()
    private val failures = AtomicLong()
    private val firstDifference = AtomicReference<String?>()
    val checked: Long get() = count.get()
    val differences: Long get() = failures.get()

    fun check(kind: Int, actual: Long, flags: Int = 0, a: Long = 0, b: Long = 0, c: Long = 0, d: Long = 0) {
        val reducer = MediaDiagnostics.reducer ?: return
        val result = try {
            reducer.decide(kind, flags, a, b, c, d)
        } catch (_: LinkageError) {
            MediaDiagnostics.disable()
            return
        } catch (_: SecurityException) {
            MediaDiagnostics.disable()
            return
        }
        count.incrementAndGet()
        if (result < 0L || result != actual) {
            if (failures.incrementAndGet() == 1L) {
                firstDifference.set(" replay=[media $kind $flags $a $b $c $d $actual] rust=$result")
            }
        }
    }

    fun summary(): String {
        val diff = differences
        return "domain=$domain checked=$checked diff=$diff" + firstDifference.get().orEmpty()
    }

    companion object {
        val navigation = if (BuildConfig.RUST_SHADOW) MediaShadow("navigation") else null
        val video = if (BuildConfig.RUST_SHADOW) MediaShadow("video") else null
        val touch = if (BuildConfig.RUST_SHADOW) MediaShadow("touch") else null
        val link = if (BuildConfig.RUST_SHADOW) MediaShadow("link") else null
    }
}

/** Load before connecting. Once disabled, a native observer cannot repeatedly interrupt a stream. */
object MediaDiagnostics {
    @Volatile internal var reducer: PolicyReducer? = null
        private set
    @Volatile private var started = false

    fun start() {
        if (BuildConfig.RUST_SHADOW) initialize { System.loadLibrary("diplay_core") }
    }

    @Synchronized internal fun initialize(loader: () -> Unit) {
        if (started || !BuildConfig.RUST_SHADOW) return
        started = true
        reducer = load(loader, PolicyBindings)
    }

    internal fun load(loader: () -> Unit, candidate: PolicyReducer): PolicyReducer? = try {
        loader()
        candidate.takeIf {
            // Older ABI 1 observers lack the combined navigation rule.
            it.decide(0, 0, 0, 0, 0, 0) == 1L && it.decide(9, 0, -1, 0, 0, 0) == 4L
        }
    } catch (_: LinkageError) {
        null
    } catch (_: SecurityException) {
        null
    }

    internal fun disable() { reducer = null }

    /** Snapshot on Activity creation. An existing process may already have media samples. */
    fun baseline(): String? {
        if (!BuildConfig.RUST_SHADOW) return null
        return "DiPlay mediaBase navigation=${checkNotNull(MediaShadow.navigation).checked}" +
            " video=${checkNotNull(MediaShadow.video).checked}" +
            " touch=${checkNotNull(MediaShadow.touch).checked}" +
            " link=${checkNotNull(MediaShadow.link).checked}"
    }

    /** Low-frequency diagnostic path only. Counters never reset on read. */
    fun report(log: (String) -> Unit) {
        if (!started) return
        val status = if (reducer == null) "unavailable" else "v1"
        listOfNotNull(MediaShadow.navigation, MediaShadow.video, MediaShadow.touch, MediaShadow.link).forEach {
            log("rustMedia=$status ${it.summary()}")
        }
    }
}
