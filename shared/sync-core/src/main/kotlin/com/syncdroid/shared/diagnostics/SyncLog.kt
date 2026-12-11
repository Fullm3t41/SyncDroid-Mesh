package com.syncdroid.shared.diagnostics

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.coroutines.cancellation.CancellationException

/**
 * A small sync log kept on the device, so a failed or interrupted sync can be read back afterwards.
 * Platform notifications and status lines disappear; this file does not. It holds the current log
 * and one previous log of at most [maxBytes] each, and stays on the device.
 */
class SyncEventLog(
    private val file: Path,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val clock: () -> Instant = Instant::now,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    val location: Path get() = file

    fun append(level: String, message: String, error: Throwable? = null) {
        val line = buildString {
            append(TIMESTAMP.format(clock().atZone(zone)))
            append(' ').append(level.padEnd(5)).append(' ')
            append(message.singleLine())
            if (error != null) append(": ").append(describe(error))
            append('\n')
        }.toByteArray(StandardCharsets.UTF_8)
        // Logging must never be the reason a sync fails.
        runCatching {
            synchronized(LOCK) {
                Files.createDirectories(file.parent)
                if (Files.isRegularFile(file) && Files.size(file) + line.size > maxBytes) {
                    Files.move(file, previousFile(), StandardCopyOption.REPLACE_EXISTING)
                }
                Files.write(file, line, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
            }
        }
    }

    private fun previousFile(): Path = file.resolveSibling(file.fileName.toString() + ".1")

    companion object {
        const val DEFAULT_MAX_BYTES = 512L * 1024
        private val LOCK = Any()
        private val TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS xxx")
        private const val MAX_CAUSES = 4
        private const val MAX_FRAMES = 6

        /** The exception, its causes and the first frames of its stack, on one line. */
        internal fun describe(error: Throwable): String = buildString {
            var current: Throwable? = error
            var depth = 0
            while (current != null && depth < MAX_CAUSES) {
                if (depth > 0) append(" <- ")
                append(current.javaClass.simpleName.ifEmpty { current.javaClass.name })
                current.message?.takeIf(String::isNotBlank)?.let { append(" (").append(it.singleLine()).append(')') }
                current = current.cause?.takeIf { it !== current }
                depth++
            }
            val frames = error.stackTrace.take(MAX_FRAMES)
            if (frames.isNotEmpty()) {
                append(" at ")
                append(frames.joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" })
            }
        }

        private fun String.singleLine(): String = replace('\n', ' ').replace('\r', ' ')
    }
}

/**
 * Process-wide entry point. Nothing is written until [install] is called, so tests and tools that
 * never install a log are unaffected.
 *
 * A failure usually passes through several layers on its way out. Each exception is written once,
 * by whichever layer reports it first, so every layer can report what it sees.
 */
object SyncLog {
    @Volatile
    private var sink: SyncEventLog? = null
    private val written = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Throwable, Boolean>())
    private val repeating = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()

    /** Where the log is being written, or null when none is installed. */
    val location: Path? get() = sink?.location

    fun install(file: Path) {
        if (sink?.location == file) return
        sink = SyncEventLog(file)
    }

    internal fun installForTest(log: SyncEventLog?) {
        sink = log
        written.clear()
        repeating.clear()
    }

    fun info(message: String) {
        sink?.append("INFO", message)
    }

    fun warn(message: String, error: Throwable? = null) = write("WARN", message, error)

    fun error(message: String, error: Throwable? = null) = write("ERROR", message, error)

    /**
     * For a failure that is retried every few seconds, such as a peer that keeps refusing a
     * connection: written when it first happens, when its cause changes, and at most every
     * [REPEAT_INTERVAL_MILLIS] while it lasts.
     */
    fun warnRepeating(key: String, message: String, error: Throwable, nowMillis: Long = System.currentTimeMillis()) {
        if (error is CancellationException || sink == null) return
        val signature = "${error.javaClass.name}:${error.message}"
        val last = repeating[key]
        if (last != null && last.first == signature && nowMillis - last.second < REPEAT_INTERVAL_MILLIS) {
            written[error] = true
            return
        }
        repeating[key] = signature to nowMillis
        write("WARN", message, error)
    }

    /** Forgets a repeating failure once the thing that was failing has worked again. */
    fun clearRepeating(key: String) {
        repeating.remove(key)
    }

    private fun write(level: String, message: String, error: Throwable?) {
        val log = sink ?: return
        if (error is CancellationException) return
        if (error != null && written.put(error, true) != null) return
        log.append(level, message, error)
    }

    const val REPEAT_INTERVAL_MILLIS = 10 * 60 * 1000L
}
