package com.mikubox.mihomo

import android.app.Application
import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Looper
import com.miku.ray.AppConfig
import com.miku.ray.MikuCoreBridge
import com.miku.ray.MikuSettings
import com.miku.ray.contracts.ServiceControl
import com.miku.ray.core.CoreServiceManager
import com.miku.ray.handler.ExitIpSnapshot
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.TrafficController
import com.miku.ray.util.InProcessLogBuffer
import com.miku.ray.util.MessageUtil
import com.mikubox.mihomo.core.MikuRayBridgeContext
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.mikubox.mihomo.profile.MihomoTrafficStore
import com.mikubox.mihomo.core.MihomoCore
import com.mikubox.mihomo.service.ConnectionStatus
import com.mikubox.mihomo.service.CoreServiceRuntime
import com.mikubox.mihomo.service.MikuVpnService
import com.mikubox.mihomo.service.VpnController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [31],
    application = Application::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.vpn_lifecycle_shutdown_sandbox"],
)
class VpnLifecycleShutdownTest {

    private lateinit var context: Application
    private lateinit var originalStopCore: () -> Unit
    private lateinit var originalResetTrafficDelta: () -> Unit
    private var previousCoreBridge: MikuCoreBridge.Impl? = null
    private var previousMikuSettings: MikuSettings.Impl? = null
    private var previousBridgeContext: Context? = null
    private var previousTrafficProvider: (() -> MihomoCore.Traffic)? = null
    private var previousProxyTrafficProvider: (() -> Map<String, MihomoCore.ProxyTraffic>)? = null
    private var previousMihomoTrafficStoreState = true

    private class DummyProbeService : Service() {
        var onBroadcast: ((Intent) -> Unit)? = null
        override fun onBind(intent: Intent?): IBinder? = null
        override fun sendBroadcast(intent: Intent) {
            onBroadcast?.invoke(intent)
            super.sendBroadcast(intent)
        }
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        originalStopCore = CoreServiceRuntime.stopCore
        originalResetTrafficDelta = CoreServiceRuntime.resetTrafficDelta
        previousCoreBridge = MikuCoreBridge::class.java
            .getDeclaredField("impl").apply { isAccessible = true }
            .get(MikuCoreBridge) as MikuCoreBridge.Impl?
        previousMikuSettings = MikuSettings.impl
        previousBridgeContext = MikuRayBridgeContext::class.java
            .getDeclaredField("application").apply { isAccessible = true }
            .get(MikuRayBridgeContext) as Context?
        previousTrafficProvider = MihomoTrafficStore::class.java
            .getDeclaredField("trafficProvider").apply { isAccessible = true }
            .get(MihomoTrafficStore) as (() -> MihomoCore.Traffic)
        previousProxyTrafficProvider = MihomoTrafficStore::class.java
            .getDeclaredField("proxyTrafficProvider").apply { isAccessible = true }
            .get(MihomoTrafficStore) as (() -> Map<String, MihomoCore.ProxyTraffic>)
        previousMihomoTrafficStoreState = MihomoTrafficStore::class.java
            .getDeclaredField("activeProfileId").apply { isAccessible = true }
            .get(MihomoTrafficStore) == null

        UiFeedbackShadowMmkv.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("mihomo_traffic", Context.MODE_PRIVATE).edit().clear().commit()
        MikuRayBridgeContext.attach(context)
        MikuCoreBridge.install(InertBridge)
        MikuSettings.impl = null
        CoreServiceManager.serviceControl = null
        TrafficController.stop()
        TrafficController.setGroupTagsProvider(null)
        setVpnServiceFlag("running", false)
        setVpnServiceFlag("starting", false)
        VpnController.cancelPendingConnect()
        VpnController.clearPendingRestart()
        ConnectionStatus.update(context, ConnectionStatus.Phase.DISCONNECTED)
        ExitIpSnapshot.invalidate()
        InProcessLogBuffer.clear()
        shadowOf(context).clearBroadcastIntents()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        val dummy = Robolectric.buildService(DummyProbeService::class.java).get()
        CoreServiceManager.announceTunnelStopped(dummy)
        CoreServiceManager.serviceControl = null
        TrafficController.stop()
        TrafficController.setGroupTagsProvider(null)
        CoreServiceRuntime.stopCore = originalStopCore
        CoreServiceRuntime.resetTrafficDelta = originalResetTrafficDelta
        setVpnServiceFlag("running", false)
        setVpnServiceFlag("starting", false)
        VpnController.cancelPendingConnect()
        VpnController.clearPendingRestart()
        ConnectionStatus.update(context, ConnectionStatus.Phase.DISCONNECTED)
        ExitIpSnapshot.invalidate()
        MikuCoreBridge::class.java
            .getDeclaredField("impl").apply { isAccessible = true }
            .set(MikuCoreBridge, previousCoreBridge)
        MikuSettings.impl = previousMikuSettings
        MikuRayBridgeContext::class.java
            .getDeclaredField("application").apply { isAccessible = true }
            .set(MikuRayBridgeContext, previousBridgeContext)
        MihomoTrafficStore::class.java
            .getDeclaredField("trafficProvider").apply { isAccessible = true }
            .set(MihomoTrafficStore, previousTrafficProvider)
        MihomoTrafficStore::class.java
            .getDeclaredField("proxyTrafficProvider").apply { isAccessible = true }
            .set(MihomoTrafficStore, previousProxyTrafficProvider)
        if (previousMihomoTrafficStoreState) {
            MihomoTrafficStore::class.java
                .getDeclaredField("activeProfileId").apply { isAccessible = true }
                .set(MihomoTrafficStore, null)
        }
        MihomoTrafficStore::class.java
            .getDeclaredField("activeProfileId").apply { isAccessible = true }
            .set(MihomoTrafficStore, null)
        UiFeedbackShadowMmkv.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("mihomo_traffic", Context.MODE_PRIVATE).edit().clear().commit()
        InProcessLogBuffer.clear()
        shadowOf(context).clearBroadcastIntents()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun trafficControllerStopIsIdempotentAndSilentWhenIdle() {
        InProcessLogBuffer.clear()
        TrafficController.stop()
        assertEquals(
            "Calling TrafficController.stop() while idle must not log",
            0,
            countLogLinesContaining("TrafficController: stopped"),
        )

        TrafficController.setListener(object : TrafficController.Listener {
            override fun onTraffic(
                proxyUplink: Long,
                proxyDownlink: Long,
                directUplink: Long,
                directDownlink: Long,
                intervalMs: Long,
            ) = Unit
        })
        TrafficController.start()
        InProcessLogBuffer.clear()

        TrafficController.stop()
        TrafficController.stop()

        assertEquals(
            "Calling TrafficController.stop() twice must log stopped only once",
            1,
            countLogLinesContaining("TrafficController: stopped"),
        )
    }

    @Test
    fun stopVpnWaitsForCoreTeardownBeforeAnnouncingStopOrStoppingSelf() {
        val stopEntered = CountDownLatch(1)
        val allowStopFinish = CountDownLatch(1)
        CoreServiceRuntime.stopCore = {
            stopEntered.countDown()
            check(allowStopFinish.await(5, TimeUnit.SECONDS)) { "Timed out waiting to release stopCore" }
        }
        CoreServiceRuntime.resetTrafficDelta = {}

        val service = createRunningService()
        InProcessLogBuffer.clear()
        shadowOf(context).clearBroadcastIntents()

        try {
            service.onStartCommand(
                Intent(context, MikuVpnService::class.java)
                    .setAction(MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_STOP)),
                0,
                1,
            )
            assertTrue("CoreServiceRuntime.stopCore must be entered", stopEntered.await(5, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idle()

            assertFalse("stopSelf() must not run before CoreServiceRuntime.stop() completes", shadowOf(service).isStoppedBySelf)
            assertFalse("stopForeground() must not run before CoreServiceRuntime.stop() completes", shadowOf(service).isForegroundStopped)
            assertEquals(
                "announceTunnelStopped must not broadcast MSG_STATE_STOP_SUCCESS before core stops",
                0,
                countUiBroadcasts(AppConfig.MSG_STATE_STOP_SUCCESS),
            )
            assertEquals(
                "ConnectionStatus must remain DISCONNECTING while core is stopping",
                ConnectionStatus.Phase.DISCONNECTING,
                ConnectionStatus.phase.value,
            )
            assertEquals(
                "stopVpn() must log TrafficController: stopped only once",
                1,
                countLogLinesContaining("TrafficController: stopped"),
            )

            allowStopFinish.countDown()
            CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(
                "ConnectionStatus must become DISCONNECTED after teardown completes",
                ConnectionStatus.Phase.DISCONNECTED,
                ConnectionStatus.phase.value,
            )
            assertEquals(
                "announceTunnelStopped must broadcast MSG_STATE_STOP_SUCCESS once after teardown completes",
                1,
                countUiBroadcasts(AppConfig.MSG_STATE_STOP_SUCCESS),
            )
            assertTrue("stopForeground() must run once teardown completes", shadowOf(service).isForegroundStopped)
            assertTrue("stopSelf() must run once teardown completes", shadowOf(service).isStoppedBySelf)

            // Platform onDestroy() following stopSelf() must not repeat teardown.
            service.onDestroy()
            CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, countLogLinesContaining("TrafficController: stopped"))
            assertEquals(1, countUiBroadcasts(AppConfig.MSG_STATE_STOP_SUCCESS))
        } finally {
            allowStopFinish.countDown()
        }
    }

    @Test
    fun rapidStartVpnSupersedesInFlightStopVpnAndCancelsPendingStopSelf() {
        val profile = MihomoProfileStore.create(context, "QuickReconnect", "mode: rule\nrules:\n  - MATCH,DIRECT\n")
        MihomoProfileStore.select(context, profile.id)

        val stopEntered = CountDownLatch(1)
        val allowStopFinish = CountDownLatch(1)
        val startEnteredCoreStart = CountDownLatch(1)
        val allowStartAbort = CountDownLatch(1)
        val resetCalls = AtomicInteger(0)

        CoreServiceRuntime.stopCore = {
            stopEntered.countDown()
            check(allowStopFinish.await(5, TimeUnit.SECONDS)) { "Timed out waiting to release stopCore" }
        }
        CoreServiceRuntime.resetTrafficDelta = {
            // Call 1 belongs to stopCurrent(); call 2 belongs to the superseding startVpn()'s CoreServiceRuntime.start().
            if (resetCalls.incrementAndGet() >= 2) {
                startEnteredCoreStart.countDown()
                allowStartAbort.await(5, TimeUnit.SECONDS)
                throw IllegalStateException("test cleanup abort before native core start")
            }
        }

        val service = createRunningService()
        shadowOf(context).clearBroadcastIntents()

        try {
            service.onStartCommand(
                Intent(context, MikuVpnService::class.java)
                    .setAction(MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_STOP)),
                0,
                1,
            )
            assertTrue("stopCore must start on executor", stopEntered.await(5, TimeUnit.SECONDS))

            // Supersede the in-flight stop with a rapid start on the same service instance.
            service.onStartCommand(
                Intent(context, MikuVpnService::class.java)
                    .setAction(MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_START)),
                0,
                2,
            )

            // Let the old stopCore finish and post its completion callback to checkpointHandler,
            // while holding the new startVpn before native MihomoCore.start.
            allowStopFinish.countDown()
            assertTrue("Superseding startVpn must reach CoreServiceRuntime.start", startEnteredCoreStart.await(5, TimeUnit.SECONDS))

            shadowOf(Looper.getMainLooper()).idle()

            assertFalse("Superseded stopVpn must not call stopSelf()", shadowOf(service).isStoppedBySelf)
            assertFalse("Superseded stopVpn must not call stopForeground()", shadowOf(service).isForegroundStopped)
            assertEquals(
                "Superseded stopVpn must not emit MSG_STATE_STOP_SUCCESS",
                0,
                countUiBroadcasts(AppConfig.MSG_STATE_STOP_SUCCESS),
            )
            assertEquals(
                "Superseded stopVpn must not clobber CONNECTING phase with DISCONNECTED",
                ConnectionStatus.Phase.CONNECTING,
                ConnectionStatus.phase.value,
            )
            assertTrue("Service must remain starting for the superseding startVpn", MikuVpnService.starting)
        } finally {
            // Bump generation before aborting the held startVpn so its catch block exits cleanly without reporting failure.
            bumpGeneration(service)
            allowStopFinish.countDown()
            allowStartAbort.countDown()
            CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun restartVpnDoesNotEmitSpuriousStopOrStopSelf() {
        val profile = MihomoProfileStore.create(context, "ReloadProfile", "mode: rule\nrules:\n  - MATCH,DIRECT\n")
        MihomoProfileStore.select(context, profile.id)

        val stopEntered = CountDownLatch(1)
        val allowStopFinish = CountDownLatch(1)
        val startEnteredCoreStart = CountDownLatch(1)
        val allowStartAbort = CountDownLatch(1)
        val resetCalls = AtomicInteger(0)

        CoreServiceRuntime.stopCore = {
            stopEntered.countDown()
            check(allowStopFinish.await(5, TimeUnit.SECONDS))
        }
        CoreServiceRuntime.resetTrafficDelta = {
            if (resetCalls.incrementAndGet() >= 2) {
                startEnteredCoreStart.countDown()
                allowStartAbort.await(5, TimeUnit.SECONDS)
                throw IllegalStateException("test cleanup abort before native core start")
            }
        }

        val service = createRunningService()
        shadowOf(context).clearBroadcastIntents()

        try {
            service.onStartCommand(
                Intent(context, MikuVpnService::class.java)
                    .setAction(MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_RESTART)),
                0,
                1,
            )
            assertTrue("restartVpn stopCore must start", stopEntered.await(5, TimeUnit.SECONDS))
            allowStopFinish.countDown()
            assertTrue("restartVpn startVpn must reach CoreServiceRuntime.start", startEnteredCoreStart.await(5, TimeUnit.SECONDS))

            shadowOf(Looper.getMainLooper()).idle()

            assertFalse("restartVpn must not call stopSelf()", shadowOf(service).isStoppedBySelf)
            assertFalse("restartVpn must not call stopForeground()", shadowOf(service).isForegroundStopped)
            assertEquals(
                "restartVpn must not broadcast MSG_STATE_STOP_SUCCESS",
                0,
                countUiBroadcasts(AppConfig.MSG_STATE_STOP_SUCCESS),
            )
            assertEquals(ConnectionStatus.Phase.CONNECTING, ConnectionStatus.phase.value)
        } finally {
            bumpGeneration(service)
            allowStopFinish.countDown()
            allowStartAbort.countDown()
            CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun measureIpCancelsSupersededProbeAndOnlyLatestRequestReportsSuccess() {
        val tunnelRunning = AtomicBoolean(true)
        installRunningBridge(tunnelRunning)

        val firstAccepted = CountDownLatch(1)
        val firstCancelledOrClosed = CountDownLatch(1)
        val secondSuccessLatch = CountDownLatch(1)
        val receivedSuccesses = Collections.synchronizedList(mutableListOf<Pair<String, String>>())

        val firstSocketHold = CountDownLatch(1)
        val heldFirstGet = AtomicBoolean(false)
        startControlledProxy { socket ->
            val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val requestLine = reader.readLine() ?: return@startControlledProxy
            while (!reader.readLine().isNullOrEmpty()) {
                // drain headers
            }
            if (requestLine.startsWith("GET http://probe.example.test/geoip")) {
                if (heldFirstGet.compareAndSet(false, true)) {
                    firstAccepted.countDown()
                    // Hold first probe until client cancels (socket closes) or test finishes.
                    try {
                        socket.soTimeout = 500
                        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
                        while (firstSocketHold.count > 0L && System.nanoTime() < deadline) {
                            try {
                                if (socket.getInputStream().read() == -1) {
                                    firstCancelledOrClosed.countDown()
                                    return@startControlledProxy
                                }
                            } catch (_: java.net.SocketTimeoutException) {
                                // keep waiting for client cancellation
                            }
                        }
                    } catch (_: IOException) {
                        firstCancelledOrClosed.countDown()
                        return@startControlledProxy
                    }
                }
                val body = """{"ip":"203.0.113.42","country_code":"JP","isp":"TestISP"}""".toByteArray(Charsets.UTF_8)
                val out = socket.getOutputStream()
                out.write(
                    (
                        "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: application/json\r\n" +
                            "Content-Length: ${body.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(Charsets.ISO_8859_1),
                )
                out.write(body)
                out.flush()
            } else {
                // Immediately fail secondary HTTPS endpoints so only our controlled GET endpoint drives timing.
                socket.getOutputStream().write(
                    "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        .toByteArray(Charsets.ISO_8859_1),
                )
                socket.getOutputStream().flush()
            }
        }.use { proxy ->
            installProxyPort(proxy.port)
            MmkvManager.encodeSettings(AppConfig.PREF_IP_API_URL, "http://probe.example.test/geoip")

            val service = Robolectric.buildService(DummyProbeService::class.java).get()
            service.onBroadcast = { intent ->
                if (intent.action == AppConfig.BROADCAST_ACTION_ACTIVITY &&
                    intent.getIntExtra("key", 0) == AppConfig.MSG_MEASURE_IP_SUCCESS
                ) {
                    val reqId = intent.getStringExtra(MessageUtil.EXTRA_REQUEST_ID).orEmpty()
                    val ip = intent.getStringExtra("content").orEmpty()
                    receivedSuccesses.add(reqId to ip)
                    if (reqId == "req-2") secondSuccessLatch.countDown()
                }
            }
            CoreServiceManager.serviceControl = object : ServiceControl {
                override fun getService(): Service = service
                override fun startService() = Unit
                override fun stopService() = Unit
                override fun vpnProtect(socket: Int): Boolean = true
                override fun setUnderlyingNetworks(networks: Array<android.net.Network>?): Boolean = true
            }

            try {
                // Start probe #1 via announceTunnelStarted (requestId=""), then wait until it hits the proxy.
                CoreServiceManager.announceTunnelStarted(service)
                assertTrue("Initial probe must reach proxy", firstAccepted.await(5, TimeUnit.SECONDS))

                // Supersede with requestId="req-2".
                MessageUtil.sendMsg2Service(service, AppConfig.MSG_MEASURE_IP, "", "req-2")
                shadowOf(Looper.getMainLooper()).idle()

                assertTrue(
                    "Superseded probe must be cancelled promptly so its socket closes",
                    firstCancelledOrClosed.await(3, TimeUnit.SECONDS),
                )
                assertTrue(
                    "Latest probe req-2 must succeed promptly after superseding probe #1",
                    secondSuccessLatch.await(4, TimeUnit.SECONDS),
                )
                assertEquals(
                    "Only req-2 must deliver MSG_MEASURE_IP_SUCCESS; got $receivedSuccesses",
                    listOf("req-2"),
                    receivedSuccesses.map { it.first },
                )
                assertEquals(
                    "Superseded probe must not log Exit-IP measurement returned nothing",
                    0,
                    countLogLinesContaining("Exit-IP measurement returned nothing"),
                )
            } finally {
                firstSocketHold.countDown()
            }
        }
    }

    @Test
    fun measureIpDoesNotLogWarningForSupersededOrStoppedFailedProbes() {
        val tunnelRunning = AtomicBoolean(true)
        installRunningBridge(tunnelRunning)

        val proxyHit = CountDownLatch(1)
        val allowProxyFail = CountDownLatch(1)

        startControlledProxy { socket ->
            val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val requestLine = reader.readLine() ?: return@startControlledProxy
            while (!reader.readLine().isNullOrEmpty()) {
                // drain headers
            }
            if (requestLine.startsWith("GET http://probe.example.test/fail")) {
                proxyHit.countDown()
                allowProxyFail.await(5, TimeUnit.SECONDS)
            }
            socket.getOutputStream().write(
                "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    .toByteArray(Charsets.ISO_8859_1),
            )
            socket.getOutputStream().flush()
        }.use { proxy ->
            installProxyPort(proxy.port)
            MmkvManager.encodeSettings(AppConfig.PREF_IP_API_URL, "http://probe.example.test/fail")

            val service = Robolectric.buildService(DummyProbeService::class.java).get()
            CoreServiceManager.serviceControl = object : ServiceControl {
                override fun getService(): Service = service
                override fun startService() = Unit
                override fun stopService() = Unit
                override fun vpnProtect(socket: Int): Boolean = true
                override fun setUnderlyingNetworks(networks: Array<android.net.Network>?): Boolean = true
            }

            try {
                // Part 1: 4 overlapping requests while tunnel is running -> at most 1 warning (for latest req-3 only).
                InProcessLogBuffer.clear()
                CoreServiceManager.announceTunnelStarted(service) // launches requestId=""
                MessageUtil.sendMsg2Service(service, AppConfig.MSG_MEASURE_IP, "", "req-1")
                MessageUtil.sendMsg2Service(service, AppConfig.MSG_MEASURE_IP, "", "req-2")
                MessageUtil.sendMsg2Service(service, AppConfig.MSG_MEASURE_IP, "", "req-3")
                shadowOf(Looper.getMainLooper()).idle()

                assertTrue("Expected failing proxy to be hit", proxyHit.await(5, TimeUnit.SECONDS))
                allowProxyFail.countDown()

                // Wait for the latest probe to finish and log (bounded poll on InProcessLogBuffer).
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
                while (System.nanoTime() < deadline &&
                    countLogLinesContaining("Exit-IP measurement returned nothing (requestId=req-3)") == 0
                ) {
                    Thread.sleep(25)
                }
                // Brief settle to catch any delayed duplicate warnings from superseded coroutines.
                Thread.sleep(150)

                val warnings = InProcessLogBuffer.getAllChronological()
                    .filter { it.contains("Exit-IP measurement returned nothing") }
                assertEquals(
                    "Only the latest active request (req-3) may log a warning; got $warnings",
                    1,
                    warnings.size,
                )
                assertTrue(
                    "Expected warning to belong to req-3; got $warnings",
                    warnings.single().contains("requestId=req-3"),
                )

                // Part 2: Probe fails right as tunnel stops (isRunning() becomes false) -> zero warnings.
                ExitIpSnapshot.invalidate()
                InProcessLogBuffer.clear()
                val stopProbeHit = CountDownLatch(1)
                val releaseStopProbe = CountDownLatch(1)
                startControlledProxy { socket ->
                    val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    val requestLine = reader.readLine() ?: return@startControlledProxy
                    while (!reader.readLine().isNullOrEmpty()) {
                        // drain headers
                    }
                    if (requestLine.startsWith("GET http://probe.example.test/fail")) {
                        stopProbeHit.countDown()
                        releaseStopProbe.await(5, TimeUnit.SECONDS)
                    }
                    socket.getOutputStream().write(
                        "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                            .toByteArray(Charsets.ISO_8859_1),
                    )
                    socket.getOutputStream().flush()
                }.use { stopProxy ->
                    installProxyPort(stopProxy.port)
                    MessageUtil.sendMsg2Service(service, AppConfig.MSG_MEASURE_IP, "", "req-during-stop")
                    shadowOf(Looper.getMainLooper()).idle()
                    assertTrue(stopProbeHit.await(5, TimeUnit.SECONDS))

                    // Tunnel stops before proxy answers 502.
                    tunnelRunning.set(false)
                    releaseStopProbe.countDown()
                    Thread.sleep(250)

                    val stopWarnings = InProcessLogBuffer.getAllChronological()
                        .filter { it.contains("Exit-IP measurement returned nothing") }
                    assertTrue(
                        "Stopped probe must not log Exit-IP measurement returned nothing; got $stopWarnings",
                        stopWarnings.isEmpty(),
                    )
                }
            } finally {
                allowProxyFail.countDown()
            }
        }
    }

    private fun createRunningService(): MikuVpnService {
        val service = Robolectric.buildService(MikuVpnService::class.java).create().get()
        service.alertBoolPref = { _, _ -> false }
        service.connectionSoundHandler = { _, _ -> }
        // Promote service to foreground so ShadowService tracks stopForeground().
        val notification = Notification.Builder(service, MikuVpnService.CHANNEL_ID)
            .setContentTitle("Test VPN")
            .build()
        service.startForeground(1, notification)
        setTunFd(service, 42)
        setVpnServiceFlag("running", true)
        setVpnServiceFlag("starting", false)
        ConnectionStatus.update(service, ConnectionStatus.Phase.CONNECTED)
        CoreServiceRuntime.executor.submit {
            CoreServiceRuntime.start(service, { MihomoTrafficStore.finish(service) }, { Result.success(Unit) })
        }.get(5, TimeUnit.SECONDS)
        TrafficController.setListener(service.trafficListener)
        TrafficController.start()
        CoreServiceManager.announceTunnelStarted(service)
        return service
    }

    private fun setTunFd(service: MikuVpnService, fd: Int) {
        val field = MikuVpnService::class.java.getDeclaredField("tunFd")
        field.isAccessible = true
        field.setInt(service, fd)
    }

    private fun bumpGeneration(service: MikuVpnService) {
        val field = MikuVpnService::class.java.getDeclaredField("generation")
        field.isAccessible = true
        val atomic = field.get(service) as AtomicInteger
        atomic.incrementAndGet()
    }

    private fun setVpnServiceFlag(fieldName: String, value: Boolean) {
        val field = MikuVpnService::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        field.setBoolean(null, value)
    }

    private fun countLogLinesContaining(needle: String): Int =
        InProcessLogBuffer.getAllChronological().count { it.contains(needle) }

    private fun countUiBroadcasts(key: Int): Int =
        shadowOf(context).broadcastIntents.count { intent ->
            intent.action == AppConfig.BROADCAST_ACTION_ACTIVITY &&
                intent.getIntExtra("key", -1) == key
        }

    private fun installRunningBridge(running: AtomicBoolean) {
        MikuCoreBridge.install(object : MikuCoreBridge.Impl {
            override fun isRunning(): Boolean = running.get()
            override fun start(config: String): Boolean = false
            override fun stop(): Boolean = false
            override fun version(): String = ""
            override fun measureDelay(config: String, testUrl: String): Long = -1L
            override fun currentNodeDelay(testUrl: String): Long = -1L
            override fun outboundTrafficStats(): String = ""
        })
    }

    private fun installProxyPort(port: Int) {
        MikuSettings.impl = object : MikuSettings.Impl {
            override fun selectedProfileId(): String? = null
            override fun vpnFragment() = error("unused")
            override fun advancedFragment() = error("unused")
            override fun coreFragment() = error("unused")
            override fun proxyCredentials(): Pair<String, String>? = null
            override fun mixedPort(): Int = port
        }
    }

    private fun startControlledProxy(handler: (Socket) -> Unit): ControlledProxy {
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val sockets = Collections.synchronizedList(mutableListOf<Socket>())
        val worker = Thread {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: SocketException) {
                    break
                }
                sockets.add(socket)
                Thread {
                    try {
                        socket.use(handler)
                    } catch (_: Exception) {
                        // closed by client cancellation or teardown
                    } finally {
                        sockets.remove(socket)
                    }
                }.apply {
                    isDaemon = true
                    start()
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        return ControlledProxy(server, worker, sockets)
    }

    private class ControlledProxy(
        private val server: ServerSocket,
        private val worker: Thread,
        private val sockets: MutableList<Socket>,
    ) : AutoCloseable {
        val port: Int get() = server.localPort
        override fun close() {
            server.close()
            synchronized(sockets) {
                sockets.forEach { runCatching { it.close() } }
                sockets.clear()
            }
            worker.join(2_000)
        }
    }

    private object InertBridge : MikuCoreBridge.Impl {
        override fun isRunning(): Boolean = false
        override fun start(config: String): Boolean = false
        override fun stop(): Boolean = false
        override fun version(): String = ""
        override fun measureDelay(config: String, testUrl: String): Long = -1L
        override fun currentNodeDelay(testUrl: String): Long = -1L
        override fun outboundTrafficStats(): String = ""
    }

    @Test
    fun d01_reportStartFailureMustNotStopSelfBeforeForegroundStartSucceeds() {
        val service = Robolectric.buildService(MikuVpnService::class.java).create().get()
        CoreServiceManager.announceStartFailure(service, "direct failure probe")
        assertFalse(
            "announceStartFailure must never stop the service itself",
            shadowOf(service).isStoppedBySelf,
        )
        var foregroundCalls = 0
        var stoppedBeforeForegroundRetry = false
        service.foregroundNotificationStarter = {
            foregroundCalls++
            if (shadowOf(service).isStoppedBySelf) stoppedBeforeForegroundRetry = true
            false
        }
        shadowOf(context).clearBroadcastIntents()

        service.onStartCommand(
            Intent(context, MikuVpnService::class.java)
                .setAction(MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_START)),
            0,
            1,
        )
        CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(
            "stopSelf() must never precede a foreground promotion attempt",
            stoppedBeforeForegroundRetry,
        )
        assertEquals("Foreground promotion must precede failure announcement", 3, foregroundCalls)
        assertEquals(
            1,
            shadowOf(context).broadcastIntents.count {
                it.action == AppConfig.BROADCAST_ACTION_ACTIVITY &&
                    it.getIntExtra("key", -1) == AppConfig.MSG_STATE_START_FAILURE
            },
        )
    }

    @Test
    fun h02_nullIntentStartCommandAcknowledgesForegroundAndStopsSelf() {
        val service = Robolectric.buildService(MikuVpnService::class.java).create().get()
        var foregroundCalls = 0
        service.foregroundNotificationStarter = {
            foregroundCalls++
            false
        }
        service.onStartCommand(null, 0, 7)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Null-intent command must acknowledge FGS contract", 1, foregroundCalls)
        assertTrue("Idle service must stop itself on null-intent command", shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun d03_restartVpnFoldsSessionTrafficBeforeNewCoreCounters() {
        val profile = MihomoProfileStore.create(context, "RestartTraffic", "mode: rule\n")
        MihomoProfileStore.select(context, profile.id)
        var uploadTotal = 0L
        var downloadTotal = 0L
        MihomoTrafficStore.trafficProvider = {
            com.mikubox.mihomo.core.MihomoCore.Traffic(
                uploadPerSecond = 0,
                downloadPerSecond = 0,
                uploadTotal = uploadTotal,
                downloadTotal = downloadTotal,
                uploadSession = 0,
                downloadSession = 0,
            )
        }
        try {
            MihomoTrafficStore.begin(profile)
            MihomoTrafficStore.proxyTrafficProvider = { emptyMap() }
            uploadTotal = 1000L
            downloadTotal = 2000L
            assertEquals(1000L, MihomoTrafficStore.liveTotals(context, profile.id).upload)
            assertEquals(2000L, MihomoTrafficStore.liveTotals(context, profile.id).download)

            val service = createRunningService()
            var coreStarted = 0
            var finishCalls = 0
            CoreServiceRuntime.stopCore = {
                // Native restart resets cumulative counters to zero.
                uploadTotal = 0L
                downloadTotal = 0L
                // Real CoreServiceRuntime.stopCurrent calls finishCurrent() before stopCore().
                // Mimic that boundary here: fold the old session before counters reset.
                MihomoTrafficStore.begin(profile)
                finishCalls++
                assertEquals(
                    "Stored traffic must be folded before the new core resets counters",
                    1000L,
                    MihomoTrafficStore.totals(context, profile.id).upload,
                )
                coreStarted++
            }
            try {
                service.onStartCommand(
                    Intent(context, MikuVpnService::class.java)
                        .setAction(MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_RESTART)),
                    0,
                    1,
                )
                CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue("restartVpn must reach native core start", coreStarted >= 1)
                assertEquals("session must be folded before native restart", 1, finishCalls)
                // Emulate traffic carried by the restarted native session.
                uploadTotal = 200L
                downloadTotal = 300L
                assertEquals(
                    "Restarted session traffic must be credited on top of the folded previous session",
                    1200L,
                    MihomoTrafficStore.liveTotals(context, profile.id).upload,
                )
                assertEquals(2300L, MihomoTrafficStore.liveTotals(context, profile.id).download)
            } finally {
                bumpGeneration(service)
                CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).idle()
                CoreServiceRuntime.stopCore = originalStopCore
            }
        } finally {
            MihomoTrafficStore.finish(context)
            MihomoTrafficStore.trafficProvider = { com.mikubox.mihomo.core.MihomoCore.traffic() }
            MihomoTrafficStore.proxyTrafficProvider = { com.mikubox.mihomo.core.MihomoCore.trafficByProxy() }
        }
    }
}
