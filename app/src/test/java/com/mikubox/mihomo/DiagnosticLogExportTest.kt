package com.mikubox.mihomo

import android.app.Application
import android.content.Intent
import com.miku.ray.ui.logcat.LogcatActivity
import com.miku.ray.util.DiagnosticLogExport
import com.miku.ray.util.InProcessLogBuffer
import com.miku.ray.util.LogPriority
import com.miku.ray.util.LogUtil
import java.io.File
import java.util.Date
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.diagnostic_log_export_sandbox"],
)
class DiagnosticLogExportTest {
    private lateinit var context: Application

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        UiFeedbackShadowMmkv.reset()
        InProcessLogBuffer.clear()
        File(context.filesDir, "mihomo").deleteRecursively()
        File(context.cacheDir, "shared_logs").deleteRecursively()
    }

    @After
    fun tearDown() {
        InProcessLogBuffer.clear()
        File(context.filesDir, "mihomo").deleteRecursively()
        File(context.cacheDir, "shared_logs").deleteRecursively()
        UiFeedbackShadowMmkv.reset()
    }

    @Test
    fun logcatAndCrashExportsUseMikuBoxBrandingAndEmbedPersistedCoreLogs() {
        val coreHome = File(context.filesDir, "mihomo").apply { mkdirs() }
        File(coreHome, "core.log.1").writeText("12-24 12:00:00.001 E/MikuBox: prev-session-boom\n")
        val hugeCoreLog = "x".repeat(600 * 1024) + "\n12-24 12:05:00.002 I/MikuBox: latest-core-line\n"
        File(coreHome, "core.log").writeText(hugeCoreLog)
        File(coreHome, "core-stderr.log").writeText("panic: test abort\n")

        InProcessLogBuffer.append(LogPriority.DEBUG, LogUtil.TAG_CORE, "first-event")
        InProcessLogBuffer.append(LogPriority.INFO, LogUtil.TAG_CORE, "second-event")
        assertEquals("MihomoCore", LogUtil.TAG_CORE)

        val date = Date(1798085000000L)
        val logcatName = DiagnosticLogExport.logcatFileName(date)
        val crashName = DiagnosticLogExport.crashFileName(date)
        assertTrue(logcatName.startsWith("MikuBox_logcat_"))
        assertTrue(crashName.startsWith("MikuBox_crash_"))
        assertFalse(logcatName.contains("MikuRay", ignoreCase = true))
        assertFalse(crashName.contains("MikuRay", ignoreCase = true))

        val lines = InProcessLogBuffer.getAllChronological()
        val report = DiagnosticLogExport.buildLogcatReport(
            context = context,
            chronologicalLines = lines,
            activeFilter = "filtered-term",
            date = date,
        )
        assertTrue(report.startsWith("MikuBox "))
        assertFalse(report.contains("MikuRay"))
        assertTrue(report.contains("AppLogLevel: "))
        assertTrue(report.contains("ActiveFilter (full log exported): filtered-term"))
        assertTrue(report.indexOf("first-event") in 0 until report.indexOf("second-event"))
        assertTrue(report.contains("CORE LOG (PREVIOUS)"))
        assertTrue(report.contains("prev-session-boom"))
        assertTrue(report.contains("truncated to last 512 KiB"))
        assertTrue(report.contains("latest-core-line"))
        assertTrue(report.contains("CORE STDERR"))
        assertTrue(report.contains("panic: test abort"))

        val crash = DiagnosticLogExport.buildCrashReport(
            context = context,
            thread = Thread.currentThread(),
            throwable = IllegalStateException("boom"),
            chronologicalLines = lines,
            date = date,
        )
        assertTrue(crash.startsWith("MikuBox "))
        assertFalse(crash.contains("MikuRay"))
        assertTrue(crash.contains("IllegalStateException: boom"))
        assertTrue(crash.contains("prev-session-boom"))
        assertTrue(crash.contains("latest-core-line"))
        assertTrue(crash.contains("panic: test abort"))
    }

    @Test
    fun logcatActivityShareExportsMikuBoxNamedFileWithCoreLogs() {
        val coreHome = File(context.filesDir, "mihomo").apply { mkdirs() }
        File(coreHome, "core.log").writeText("12-24 12:10:00.000 I/MikuBox: [Start] ready elapsedMs=12\n")
        File(coreHome, "core-stderr.log").writeText("stderr-entry\n")
        InProcessLogBuffer.append(LogPriority.DEBUG, LogUtil.TAG_CORE, "[Core] started elapsedMs=15")

        val controller = Robolectric.buildActivity(LogcatActivity::class.java).setup()
        try {
            val activity = controller.get()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            val menu = androidx.appcompat.view.menu.MenuBuilder(activity)
            activity.onCreateOptionsMenu(menu)
            val shareItem = menu.findItem(com.miku.ray.R.id.share_all)
            assertNotNull(shareItem)
            assertTrue(activity.onOptionsItemSelected(shareItem))

            val waitDeadline = System.currentTimeMillis() + 3_000L
            var started: Intent? = null
            while (System.currentTimeMillis() < waitDeadline) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                started = Shadows.shadowOf(context).nextStartedActivity
                if (started != null) break
                Thread.sleep(20L)
            }
            assertNotNull("Share chooser intent must launch", started)
            val inner = started!!.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            assertNotNull(inner)
            val subject = inner!!.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
            assertTrue("Expected MikuBox_logcat_ filename, got: $subject", subject.startsWith("MikuBox_logcat_"))
            val exported = File(File(context.cacheDir, "shared_logs"), subject)
            assertTrue("Exported log file must exist at $exported", exported.isFile)
            val content = exported.readText(Charsets.UTF_8)
            assertTrue(content.startsWith("MikuBox "))
            assertTrue(content.contains("[Start] ready elapsedMs=12"))
            assertTrue(content.contains("stderr-entry"))
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
