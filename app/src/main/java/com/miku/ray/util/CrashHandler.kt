package com.miku.ray.util

import android.content.ClipData
import android.content.Intent
import android.os.Process
import android.util.Log
import androidx.core.content.FileProvider
import com.miku.ray.AngApplication
import com.miku.ray.BuildConfig
import com.miku.ray.R
import java.io.File
import java.util.Date

/**
 * Ported from NekoBoxForAndroid's io.nekohasekai.sagernet.utils.CrashHandler.
 *
 * Instead of NekoBox's ProcessPhoenix + BlankActivity + SendLog detour, this
 * writes the crash report straight to a file and reuses the same
 * FileProvider ("${applicationId}.cache") and share-sheet flow
 * LogcatActivity.shareLogcat() already uses, so the log can be shared
 * immediately from the crash itself.
 */
object CrashHandler : Thread.UncaughtExceptionHandler {
    private const val SHARED_LOG_RETENTION_MS = 3_600_000L

    fun install() {
        Thread.setDefaultUncaughtExceptionHandler(this)
    }

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        try {
            Log.e(thread.toString(), throwable.stackTraceToString())
        } catch (_: Exception) {
        }

        try {
            LogUtil.e(message = "Uncaught exception on $thread", throwable = throwable)
        } catch (_: Exception) {
        }

        try {
            shareCrashLog(thread, throwable)
        } catch (_: Exception) {
        }

        // Give the share sheet a moment to actually launch before the process dies.
        try {
            Thread.sleep(1000L)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }

        Process.killProcess(Process.myPid())
        System.exit(10)
    }

    private fun shareCrashLog(thread: Thread, throwable: Throwable) {
        val app = AngApplication.application
        val now = Date()
        val report = DiagnosticLogExport.buildCrashReport(
            context = app,
            thread = thread,
            throwable = throwable,
            chronologicalLines = InProcessLogBuffer.getAllChronological(),
            date = now,
        )

        val shareDir = File(app.cacheDir, "shared_logs").apply { mkdirs() }
        val cutoff = now.time - SHARED_LOG_RETENTION_MS
        shareDir.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) {
                file.delete()
            }
        }

        val logFile = File(shareDir, DiagnosticLogExport.crashFileName(now))
        logFile.writeText(report, Charsets.UTF_8)

        val uri = FileProvider.getUriForFile(app, "${BuildConfig.APPLICATION_ID}.cache", logFile)

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, logFile.name)
            putExtra(Intent.EXTRA_TITLE, logFile.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            clipData = ClipData.newUri(app.contentResolver, logFile.name, uri)
        }

        app.startActivity(
            Intent.createChooser(shareIntent, app.getString(R.string.logcat_share))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
