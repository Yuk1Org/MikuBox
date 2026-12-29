package com.mikubox.mihomo

import android.app.Activity
import android.app.Application
import android.os.Looper
import com.miku.ray.AppConfig
import com.miku.ray.extension.ForegroundActivityTracker
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.UpdateCheckerManager
import com.miku.ray.ui.checkupdate.CheckUpdateActivity
import com.mikubox.mihomo.service.VpnRequestActivity
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowApplication
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [31],
    application = Application::class,
    shadows = [Round4ShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.miku_app_auto_update_gate"],
)
class MikuAppAutoUpdateGateTest {
    private lateinit var context: Application
    private var previousHandler: Thread.UncaughtExceptionHandler? = null
    private lateinit var previousApiBase: String
    private var server: LocalHttpServer? = null
    private val requests = CopyOnWriteArrayList<String>()
    private val releaseResponse = CountDownLatch(1)
    private val requestStarted = CountDownLatch(1)
    private val holdResponse = AtomicBoolean(false)

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        previousApiBase = UpdateCheckerManager.apiBaseUrl
        Round4ShadowMmkv.reset()
        ShadowApplication.setProcessName(context.packageName)
        ShadowToast.reset()
        preloadRobolectricSqlite()
        requests.clear()
        holdResponse.set(false)
        server = LocalHttpServer { _, rawUri ->
            val path = rawUri.substringBefore('?')
            requests.add(path)
            requestStarted.countDown()
            if (holdResponse.get()) {
                releaseResponse.await(8, TimeUnit.SECONDS)
            }
            HttpReply(200, body = """{"tag_name":"v99.0.0"}""".toByteArray())
        }
        UpdateCheckerManager.apiBaseUrl = "http://127.0.0.1:${server!!.port}/releases"
    }

    @After
    fun tearDown() {
        releaseResponse.countDown()
        UpdateCheckerManager.apiBaseUrl = previousApiBase
        server?.close()
        Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        ShadowToast.reset()
        ForegroundActivityTracker.currentActivity?.let { ForegroundActivityTracker.onActivityPaused(it) }
    }

    @Test
    fun onCreateWithAutoCheckEnabledAndNoActivityDoesNotCheckOrToast() {
        MmkvManager.encodeSettings(AppConfig.PREF_AUTO_CHECK_UPDATE, true)
        val app = bootMainProcessApp()
        pumpUntilIdle(1_500)
        assertTrue(
            "Process creation alone must not hit the update API, saw $requests",
            requests.isEmpty(),
        )
        assertNull("Process creation alone must not show an update toast", ShadowToast.getTextOfLatestToast())
        assertTrue(app.isMainProcess())
    }

    @Test
    fun helperActivitiesDoNotTriggerLaunchAutoUpdateCheck() {
        MmkvManager.encodeSettings(AppConfig.PREF_AUTO_CHECK_UPDATE, true)
        val app = bootMainProcessApp()

        val vpn = Robolectric.buildActivity(VpnRequestActivity::class.java).create().get()
        resumeUi(app, vpn)
        pumpUntilIdle(800)
        assertTrue(
            "VpnRequestActivity must not start the launch auto-update check, saw $requests",
            requests.none { it.endsWith("/releases/latest") || it == "/releases/latest" },
        )

        val checkUpdate = Robolectric.buildActivity(CheckUpdateActivity::class.java).get()
        resumeUi(app, checkUpdate)
        pumpUntilIdle(800)
        assertTrue(
            "CheckUpdateActivity must not start the launch auto-update check, saw $requests",
            requests.none { it.contains("/releases/latest") },
        )
        assertNull(ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun normalActivityResumeChecksOncePerColdUiLaunch() {
        MmkvManager.encodeSettings(AppConfig.PREF_AUTO_CHECK_UPDATE, true)
        val app = bootMainProcessApp()
        val first = Robolectric.buildActivity(Activity::class.java).create().get()
        resumeUi(app, first)
        awaitRequestCount(1)

        val second = Robolectric.buildActivity(Activity::class.java).create().get()
        resumeUi(app, second)
        resumeUi(app, first)
        pumpUntilIdle(800)
        assertEquals(
            "Switching or re-resuming activities must not start a second launch check: $requests",
            1,
            latestReleaseRequests(),
        )
    }

    @Test
    fun toastIsSuppressedIfAppLeavesForegroundBeforeCheckResolves() {
        MmkvManager.encodeSettings(AppConfig.PREF_AUTO_CHECK_UPDATE, true)
        holdResponse.set(true)
        val app = bootMainProcessApp()
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        resumeUi(app, activity)
        assertTrue("Update request should start after a real UI resume", requestStarted.await(5, TimeUnit.SECONDS))

        pauseUi(app, activity)
        releaseResponse.countDown()
        pumpUntilIdle(1_500)
        assertNull(
            "Leaving the app before the update response returns must suppress the toast",
            ShadowToast.getTextOfLatestToast(),
        )
    }

    @Test
    fun toastIsShownWhenUpdateResolvesWhileStillForeground() {
        MmkvManager.encodeSettings(AppConfig.PREF_AUTO_CHECK_UPDATE, true)
        val app = bootMainProcessApp()
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        resumeUi(app, activity)
        awaitToastContaining("99.0.0")
        val toast = ShadowToast.getTextOfLatestToast().orEmpty()
        assertTrue("Foreground update toast must mention the new version, got '$toast'", toast.contains("99.0.0"))
    }

    private fun bootMainProcessApp(): MikuApp {
        val app = android.app.Instrumentation.newApplication(MikuApp::class.java, context) as MikuApp
        app.onCreate()
        return app
    }

    private fun resumeUi(app: MikuApp, activity: Activity) {
        ForegroundActivityTracker.onActivityResumed(activity)
        app.onActivityResumed(activity)
    }

    private fun pauseUi(app: MikuApp, activity: Activity) {
        app.onActivityPaused(activity)
        ForegroundActivityTracker.onActivityPaused(activity)
    }

    private fun latestReleaseRequests(): Int =
        requests.count { it.contains("/releases/latest") }

    private fun awaitRequestCount(expected: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (latestReleaseRequests() < expected && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals("Expected $expected launch update request(s), saw $requests", expected, latestReleaseRequests())
    }

    private fun awaitToastContaining(fragment: String) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            val toast = ShadowToast.getTextOfLatestToast().orEmpty()
            if (toast.contains(fragment)) return
            Thread.sleep(10)
        }
        throw AssertionError(
            "Expected update toast containing '$fragment', last='${ShadowToast.getTextOfLatestToast()}', requests=$requests",
        )
    }

    private fun pumpUntilIdle(durationMs: Long) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(durationMs)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private data class HttpReply(
        val code: Int,
        val body: ByteArray = ByteArray(0),
    )

    private class LocalHttpServer(
        private val handler: (method: String, rawUri: String) -> HttpReply,
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val executor = Executors.newCachedThreadPool()
        @Volatile private var closed = false
        val port: Int get() = socket.localPort

        init {
            executor.execute {
                while (!closed) {
                    val client = try {
                        socket.accept()
                    } catch (_: SocketException) {
                        break
                    }
                    executor.execute { handle(client) }
                }
            }
        }

        private fun handle(client: Socket) {
            client.use { connection ->
                val input = BufferedInputStream(connection.getInputStream())
                val headerBuf = ByteArrayOutputStream()
                var matched = 0
                while (matched < 4) {
                    val next = input.read()
                    if (next == -1) return
                    headerBuf.write(next)
                    matched = when {
                        matched == 0 && next == '\r'.code -> 1
                        matched == 1 && next == '\n'.code -> 2
                        matched == 2 && next == '\r'.code -> 3
                        matched == 3 && next == '\n'.code -> 4
                        next == '\r'.code -> 1
                        else -> 0
                    }
                }
                val lines = headerBuf.toString(Charsets.ISO_8859_1.name()).split("\r\n")
                val parts = lines.firstOrNull()?.split(" ") ?: return
                if (parts.size < 2) return
                val contentLength = lines.drop(1)
                    .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                    ?.substringAfter(':')
                    ?.trim()
                    ?.toIntOrNull() ?: 0
                var remaining = contentLength
                val sink = ByteArray(1024)
                while (remaining > 0) {
                    val read = input.read(sink, 0, minOf(remaining, sink.size))
                    if (read <= 0) break
                    remaining -= read
                }
                val reply = handler(parts[0], parts[1])
                val headerText = buildString {
                    append("HTTP/1.1 ${reply.code} OK\r\n")
                    append("Content-Length: ${reply.body.size}\r\nConnection: close\r\n\r\n")
                }
                val out = connection.getOutputStream()
                out.write(headerText.toByteArray(Charsets.ISO_8859_1))
                if (reply.body.isNotEmpty()) out.write(reply.body)
                out.flush()
            }
        }

        override fun close() {
            closed = true
            runCatching { socket.close() }
            executor.shutdownNow()
        }
    }
}
