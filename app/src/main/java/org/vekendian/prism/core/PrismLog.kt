package org.vekendian.prism.core

import android.util.Log
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Timestamped logger for Prism operations.
 *
 * Lines are buffered and flushed in batches so a 2000-file install doesn't
 * cost one `su` round trip per log line.
 */
class PrismLog(
    private val fs: PrismFs?,
    private val logPath: String?
) {
    private val lock = Any()
    private val buffer = StringBuilder()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun log(message: String) {
        val line = "[${timeFormat.format(Date())}] $message"
        Log.d(TAG, message)
        synchronized(lock) {
            buffer.append(line).append('\n')
            if (buffer.length > FLUSH_THRESHOLD) flushLocked()
        }
    }

    fun log(tag: String, message: String) = log("$tag: $message")

    fun error(tag: String, message: String, t: Throwable? = null) {
        val trace = if (t == null) "" else {
            val sw = StringWriter()
            t.printStackTrace(PrintWriter(sw))
            "\n$sw"
        }
        log("$tag: $message$trace")
    }

    fun flush() {
        synchronized(lock) { flushLocked() }
    }

    private fun flushLocked() {
        if (fs == null || logPath == null || buffer.isEmpty()) return
        val chunk = buffer.toString()
        buffer.setLength(0)
        fs.appendText(logPath, chunk)
    }

    /** Whole log file, tail-limited so the console never loads megabytes. */
    fun readLog(): String {
        flush()
        val path = logPath ?: return "No log file configured."
        val content = fs?.readText(path) ?: return "No log file at:\n$path"
        if (content.length <= MAX_READ) return content
        return "...(truncated, last $MAX_READ chars)...\n" + content.takeLast(MAX_READ)
    }

    companion object {
        private const val TAG = "Prism"
        private const val FLUSH_THRESHOLD = 8 * 1024
        private const val MAX_READ = 20_000
    }
}
