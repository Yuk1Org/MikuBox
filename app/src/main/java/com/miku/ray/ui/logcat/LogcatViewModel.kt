package com.miku.ray.ui.logcat

import com.miku.ray.util.waitForCompat

import android.os.Process
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.miku.ray.AppConfig
import com.miku.ray.AppConfig.ANG_PACKAGE
import com.miku.ray.util.InProcessLogBuffer
import com.miku.ray.util.LogEntry
import com.miku.ray.util.LogUtil
import java.io.IOException
import java.util.Calendar
import java.util.Collections
import java.util.TimeZone
import java.util.concurrent.TimeUnit

class LogcatViewModel : ViewModel() {

    companion object {
        /**
         * The tag this app's core and VPN service log under.
         *
         * It is not in [ownTags] on purpose: those lines are dropped when they
         * come from this process, because the in-process buffer is assumed to
         * hold them — but the mihomo core logs straight to logcat and never
         * reaches that buffer, so its lines are the ones worth reading here.
         */
        private const val CORE_TAG = "MikuBox"
        private const val MAX_LOGCAT_LINES = 10_000
        private const val MAX_LOGCAT_BYTES = 2 * 1024 * 1024
        private val ONE_DAY_MS = TimeUnit.DAYS.toMillis(1)
        private val TS_PATTERN = Regex("""^(\d{2})-(\d{2})\s(\d{2}):(\d{2}):(\d{2})\.(\d{3})$""")
    }

    @Volatile
    private var logsetsAll: List<String> = emptyList()
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()
    @Volatile
    private var currentFilter: String = ""

    @Volatile
    var usedFallback: Boolean = false
    private set

    fun getAll(): List<String> = _logs.value

    fun getAllUnfiltered(): List<String> = logsetsAll

    fun currentFilter(): String = currentFilter

    private val ownTags = setOf(ANG_PACKAGE, AppConfig.TAG, LogUtil.TAG_CORE)

    fun loadLogcat() {
        val bufferLines = InProcessLogBuffer.getAll()
        val myPid = Process.myPid().toString()

        val systemLines = (tryLogcatProcessBuilder() ?: tryLogcatPidOnly())
        ?.filter { line ->
            val entry = LogEntry.parse(line)
            val tag = entry.tag
            val pid = entry.meta.substringBefore('/').trim()
            tag.isEmpty() || tag !in ownTags || pid != myPid
        }
        .orEmpty()

        usedFallback = systemLines.isEmpty() && bufferLines.isNotEmpty()

        logsetsAll = Collections.unmodifiableList(mergeByTimestamp(bufferLines, systemLines))
        applyFilter()
    }

    @androidx.annotation.VisibleForTesting
    fun mergeByTimestamp(
        a: List<String>,
        b: List<String>,
        referenceTimeMillis: Long = System.currentTimeMillis(),
    ): List<String> {
        if (a.isEmpty() && b.isEmpty()) return emptyList()
        val combined = if (a.isEmpty()) b else if (b.isEmpty()) a else a + b
        return combined.sortedByDescending { parseTimestampMillis(LogEntry.parse(it).timestamp, referenceTimeMillis) }
    }

    private fun parseTimestampMillis(timestamp: String, referenceTimeMillis: Long): Long {
        val match = TS_PATTERN.matchEntire(timestamp) ?: return Long.MIN_VALUE
        val (mmStr, ddStr, hhStr, minStr, ssStr, msStr) = match.destructured
        val month = mmStr.toInt() - 1
        val day = ddStr.toInt()
        val hour = hhStr.toInt()
        val minute = minStr.toInt()
        val second = ssStr.toInt()
        val millis = msStr.toInt()

        val utc = TimeZone.getTimeZone("UTC")
        val refCal = Calendar.getInstance(utc).apply { timeInMillis = referenceTimeMillis }
        val refYear = refCal.get(Calendar.YEAR)
        val maxFutureMillis = referenceTimeMillis + ONE_DAY_MS

        fun candidateMillis(year: Int): Long? = try {
            Calendar.getInstance(utc).apply {
                isLenient = false
                clear()
                set(year, month, day, hour, minute, second)
                set(Calendar.MILLISECOND, millis)
            }.timeInMillis
        } catch (_: IllegalArgumentException) {
            null
        }

        for (year in refYear + 1 downTo refYear - 4) {
            val candidate = candidateMillis(year) ?: continue
            if (candidate <= maxFutureMillis) return candidate
        }
        return Long.MIN_VALUE
    }

    private fun tryLogcatProcessBuilder(): List<String>? {
        return try {
            val process = ProcessBuilder(
                "logcat", "-d", "-v", "time",
                "-s", "GoLog,${LogUtil.TAG_CORE},$ANG_PACKAGE,${AppConfig.TAG},$CORE_TAG,AndroidRuntime,System.err,VpnService"
            )
            .redirectErrorStream(true)
            .start()

            readLinesWithin(process)
        } catch (e: IOException) {
            LogUtil.w(AppConfig.TAG, "logcat ProcessBuilder failed: ${e.message}")
            null
        } catch (e: SecurityException) {
            LogUtil.w(AppConfig.TAG, "logcat ProcessBuilder blocked: ${e.message}")
            null
        }
    }

    private fun tryLogcatPidOnly(): List<String>? {
        return try {
            val pid = Process.myPid().toString()
            val process = ProcessBuilder("logcat", "-d", "-v", "time", "--pid=$pid")
            .redirectErrorStream(true)
            .start()

            readLinesWithin(process)
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "logcat --pid fallback failed: ${e.message}")
            null
        }
    }

    /**
     * Drains the process while it runs. Waiting for the exit before reading
     * deadlocks once the output outgrows the pipe buffer (logcat blocks on its
     * write, the wait times out, and the whole dump is thrown away), which is
     * what a busy session's core log always does.
     */
    @androidx.annotation.VisibleForTesting
    fun readLinesWithin(process: java.lang.Process): List<String>? {
        val ring = ArrayDeque<String>()
        var totalBytes = 0L
        val lock = Any()
        val reader = Thread({
            runCatching {
                process.inputStream.bufferedReader().forEachLine { line ->
                    val cappedLine = if (line.length > MAX_LOGCAT_BYTES) line.take(MAX_LOGCAT_BYTES) else line
                    val lineBytes = cappedLine.length.toLong() + 1L
                    synchronized(lock) {
                        ring.addLast(cappedLine)
                        totalBytes += lineBytes
                        while (ring.size > MAX_LOGCAT_LINES || (totalBytes > MAX_LOGCAT_BYTES && ring.size > 1)) {
                            val dropped = ring.removeFirst()
                            totalBytes -= dropped.length.toLong() + 1L
                        }
                    }
                }
            }
        }, "logcat-reader").apply { isDaemon = true; start() }
        reader.join(TimeUnit.SECONDS.toMillis(5))
        if (reader.isAlive) {
            process.destroy()
            return null
        }
        process.waitForCompat(1, TimeUnit.SECONDS)
        return synchronized(lock) { ring.toList() }.takeIf { it.isNotEmpty() }?.reversed()
    }

    fun clearLogcat() {
        try {
            val process = ProcessBuilder("logcat", "-c")
            .redirectErrorStream(true)
            .start()
            process.waitForCompat(3, TimeUnit.SECONDS)
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "logcat clear failed: ${e.message}")
        }
        InProcessLogBuffer.clear()
        logsetsAll = emptyList()
        _logs.value = emptyList()
    }

    fun filter(content: String?) {
        currentFilter = content?.trim() ?: ""
        applyFilter()
    }

    private fun applyFilter() {
        val snapshot = logsetsAll
        val filter = currentFilter
        _logs.value = if (filter.isEmpty()) {
            snapshot
        } else {
            Collections.unmodifiableList(snapshot.filter { it.contains(filter, ignoreCase = true) })
        }
    }
}
