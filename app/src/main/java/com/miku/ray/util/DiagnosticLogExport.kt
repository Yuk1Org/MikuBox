package com.miku.ray.util

import android.content.Context
import android.os.Build
import android.os.Process
import com.miku.ray.BuildConfig
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Single source of truth for MikuBox diagnostic log and crash exports.
 *
 * Includes device/runtime metadata, chronological app + logcat lines, and
 * persisted mihomo core logs (`core.log.1`, `core.log`, `core-stderr.log`)
 * written by the Go bridge so exports remain actionable even after Android's
 * logcat ring buffer rolls over or the previous session crashed.
 */
object DiagnosticLogExport {
    private const val CORE_HOME_DIR = "mihomo"
    private const val CORE_LOG_NAME = "core.log"
    private const val CORE_LOG_PREV_NAME = "core.log.1"
    private const val CORE_STDERR_NAME = "core-stderr.log"
    private const val MAX_CORE_LOG_TAIL_BYTES = 512L * 1024L
    private const val MAX_STDERR_TAIL_BYTES = 128L * 1024L

    fun logcatFileName(date: Date = Date()): String =
        "MikuBox_logcat_${fileTimestamp(date)}.txt"

    fun crashFileName(date: Date = Date()): String =
        "MikuBox_crash_${fileTimestamp(date)}.txt"

    fun buildLogcatReport(
        context: Context,
        chronologicalLines: List<String>,
        activeFilter: String = "",
        usedFallback: Boolean = false,
        date: Date = Date(),
    ): String = buildString {
        appendHeader(
            date = date,
            extra = buildList {
                add("LogSource: ${if (usedFallback) "in-process-fallback" else "merged-app-and-logcat"}")
                add("Lines: ${chronologicalLines.size}")
                if (activeFilter.isNotBlank()) add("ActiveFilter (full log exported): $activeFilter")
            },
        )
        appendLine()
        appendLine("======= APP & LOGCAT LOG =======")
        appendLine(chronologicalLines.joinToString("\n"))
        appendCoreLogs(File(context.filesDir, CORE_HOME_DIR))
    }

    fun buildCrashReport(
        context: Context,
        thread: Thread,
        throwable: Throwable,
        chronologicalLines: List<String>,
        date: Date = Date(),
    ): String = buildString {
        appendHeader(
            date = date,
            extra = listOf("Lines: ${chronologicalLines.size}"),
        )
        appendLine()
        appendLine("======= CRASH =======")
        appendLine("Thread: $thread")
        appendLine(throwable.stackTraceToString())
        appendLine()
        appendLine("======= RECENT LOG =======")
        appendLine(chronologicalLines.joinToString("\n"))
        appendCoreLogs(File(context.filesDir, CORE_HOME_DIR))
    }

    private fun StringBuilder.appendHeader(date: Date, extra: List<String>) {
        appendLine("MikuBox ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        appendLine("Date: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(date)}")
        appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString(", ")}")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("PID: ${Process.myPid()}")
        appendLine("AppLogLevel: ${LogUtil.currentLevelName()}")
        extra.forEach { appendLine(it) }
    }

    private fun StringBuilder.appendCoreLogs(coreHome: File) {
        appendFileSection("CORE LOG (PREVIOUS)", File(coreHome, CORE_LOG_PREV_NAME), MAX_CORE_LOG_TAIL_BYTES)
        appendFileSection("CORE LOG", File(coreHome, CORE_LOG_NAME), MAX_CORE_LOG_TAIL_BYTES)
        appendFileSection("CORE STDERR", File(coreHome, CORE_STDERR_NAME), MAX_STDERR_TAIL_BYTES)
    }

    private fun StringBuilder.appendFileSection(title: String, file: File, maxBytes: Long) {
        val tail = readTailUtf8(file, maxBytes) ?: return
        if (tail.text.isBlank()) return
        appendLine()
        appendLine("======= $title =======")
        if (tail.truncated) {
            appendLine("... [truncated to last ${maxBytes / 1024} KiB of ${tail.totalBytes} bytes] ...")
        }
        append(tail.text)
        if (!tail.text.endsWith('\n')) appendLine()
    }

    private data class TailResult(
        val text: String,
        val totalBytes: Long,
        val truncated: Boolean,
    )

    private fun readTailUtf8(file: File, maxBytes: Long): TailResult? {
        if (!file.isFile) return null
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val length = raf.length()
                if (length <= 0L) return null
                val truncated = length > maxBytes
                val toRead = minOf(length, maxBytes).toInt()
                if (truncated) {
                    raf.seek(length - toRead)
                }
                val bytes = ByteArray(toRead)
                raf.readFully(bytes)
                TailResult(String(bytes, Charsets.UTF_8), length, truncated)
            }
        }.getOrNull()
    }

    private fun fileTimestamp(date: Date): String =
        SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(date)
}
