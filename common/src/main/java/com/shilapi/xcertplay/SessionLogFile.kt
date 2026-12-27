package com.shilapi.xcertplay

import com.shilapi.xcertplay.shared.BuildConfig
import java.io.Closeable
import java.io.File

/** Bounded, private diagnostics. Each write is redacted before touching storage. */
internal class SessionLogFile(val file: File) : Closeable {
    private val lock = Any()
    private var closed = false
    private var sessionHeader = ""
    fun reset(header: String) = synchronized(lock) {
        if (!closed) {
            file.parentFile?.mkdirs()
            rotate()
            sessionHeader = DiagnosticRedactor.redactLines(header).joinToString("\n")
            file.writeText("")
            append(header)
        }
    }
    fun append(line: String) = synchronized(lock) {
        if (closed) return@synchronized
        // Crash records arrive as one multi-line entry; redact line by line so the
        // stack trace survives instead of being dropped as a whole.
        val safeLines = DiagnosticRedactor.redactLines(line)
        if (safeLines.isEmpty()) return@synchronized
        runCatching {
            for (safe in safeLines) {
                if (file.length() > MAX_BYTES) {
                    rotate()
                    file.writeText(sessionHeader + "\n")
                }
                file.appendText(safe + "\n")
            }
        }
        Unit
    }
    /** The last snapshot and close share the writer lock so delayed entries cannot follow it. */
    fun finish(lastEntry: String) = synchronized(lock) {
        try {
            append(lastEntry)
        } finally {
            closed = true
        }
    }

    private fun rotate() {
        if (!file.exists() || file.length() == 0L) return
        for (index in ARCHIVE_NAMES.lastIndex downTo 1) {
            val source = File(file.parentFile, ARCHIVE_NAMES[index - 1])
            val destination = File(file.parentFile, ARCHIVE_NAMES[index])
            if (source.exists()) source.copyTo(destination, overwrite = true)
        }
        file.copyTo(File(file.parentFile, ARCHIVE_NAMES.first()), overwrite = true)
    }
    override fun close() = synchronized(lock) { closed = true }
    companion object {
        fun variant(code: Int, detailed: Boolean): String {
            val mode = if (BuildConfig.RUST_SHADOW) "rust-shadow" else "standard"
            return "DiPlay variant=$mode code=$code revision=${BuildConfig.DIPLAY_REVISION} detailed=$detailed"
        }

        const val MAX_BYTES = 512 * 1024L
        private val ARCHIVE_NAMES = listOf("previous.log") + (2..7).map { "previous-$it.log" }
        val REPORT_NAMES = ARCHIVE_NAMES.reversed() + "diplay.log"
    }
}
