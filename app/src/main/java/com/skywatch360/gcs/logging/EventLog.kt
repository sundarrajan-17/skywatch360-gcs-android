package com.skywatch360.gcs.logging

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

enum class LogLevel { DEBUG, INFO, WARN, CRITICAL }

enum class LogCategory { APP, MAVLINK, COMMAND, CAMERA, VIDEO, TARGET, FOLLOW, SAFETY, TERRAIN, MISSION, SETTINGS }

data class LogEntry(val wallTimeMs: Long, val level: LogLevel, val category: LogCategory, val message: String) {
    fun format(): String = "${isoUtc(wallTimeMs)} ${level.name.padEnd(8)} ${category.name.padEnd(8)} $message"
}

fun isoUtc(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        .format(Date(ms))

interface LogSink {
    fun write(entry: LogEntry)
}

/**
 * Bounded in-memory event log. The ring buffer caps memory for long flights; an optional
 * [LogSink] persists entries (see [RotatingFileLogSink], which caps disk use).
 */
class EventLog(private val capacity: Int = 2000, private val sink: LogSink? = null) {
    private val buffer = ArrayDeque<LogEntry>(capacity)
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    fun log(level: LogLevel, category: LogCategory, message: String) {
        val entry = LogEntry(System.currentTimeMillis(), level, category, message)
        synchronized(buffer) {
            if (buffer.size >= capacity) buffer.removeFirst()
            buffer.addLast(entry)
            _entries.value = buffer.toList()
        }
        sink?.write(entry)
    }

    fun info(category: LogCategory, message: String) = log(LogLevel.INFO, category, message)
    fun warn(category: LogCategory, message: String) = log(LogLevel.WARN, category, message)
    fun critical(category: LogCategory, message: String) = log(LogLevel.CRITICAL, category, message)
    fun debug(category: LogCategory, message: String) = log(LogLevel.DEBUG, category, message)
}

/** Writes on a single background thread; rotates at [maxBytes] and keeps at most [maxFiles] files. */
class RotatingFileLogSink(
    private val dir: File,
    private val maxBytes: Long = 2L * 1024 * 1024,
    private val maxFiles: Int = 5,
) : LogSink {
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "skywatch-log").apply { isDaemon = true } }
    private val current = File(dir, "skywatch.log")

    override fun write(entry: LogEntry) {
        executor.execute {
            runCatching {
                dir.mkdirs()
                if (current.length() > maxBytes) rotate()
                FileWriter(current, true).use { it.write(entry.format() + "\n") }
            }
        }
    }

    private fun rotate() {
        File(dir, "skywatch.${maxFiles - 1}.log").delete()
        for (i in maxFiles - 2 downTo 1) {
            File(dir, "skywatch.$i.log").takeIf { it.exists() }?.renameTo(File(dir, "skywatch.${i + 1}.log"))
        }
        current.renameTo(File(dir, "skywatch.1.log"))
    }

    fun logFiles(): List<File> = dir.listFiles { f -> f.name.endsWith(".log") }?.sortedBy { it.name } ?: emptyList()
}
