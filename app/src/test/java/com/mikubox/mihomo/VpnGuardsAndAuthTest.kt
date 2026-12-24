package com.mikubox.mihomo

import android.app.Activity
import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.miku.ray.AppConfig
import com.miku.ray.MikuCoreBridge
import com.miku.ray.MikuSettings
import com.miku.ray.core.CoreServiceManager
import com.miku.ray.handler.ExitIpSnapshot
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.SpeedtestManager
import com.miku.ray.handler.raceExitIpProbes
import com.mikubox.mihomo.core.CoreOverrides
import com.mikubox.mihomo.core.MihomoCoreSettings
import com.mikubox.mihomo.core.MikuRayBridgeContext
import com.mikubox.mihomo.core.MikuRayCoreBridge
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.mikubox.mihomo.profile.MihomoSubscriptionUpdater
import com.mikubox.mihomo.service.ConnectionStatus
import com.mikubox.mihomo.service.MikuVpnService
import com.mikubox.mihomo.service.VpnController
import com.mikubox.mihomo.service.VpnRequestActivity
import com.tencent.mmkv.MMKV
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.KeyStore
import java.time.Duration
import java.util.Base64
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient

@Implements(MMKV::class)
class ShadowAuthMmkv {
    @Implementation
    fun decodeString(key: String): String? = values[key]

    @Implementation
    fun decodeString(key: String, defaultValue: String?): String? = values[key] ?: defaultValue

    @Implementation
    fun encode(key: String, value: String?): Boolean {
        if (value == null) values.remove(key) else values[key] = value
        return true
    }

    @Implementation
    fun decodeBool(key: String, defaultValue: Boolean): Boolean = boolValues[key] ?: defaultValue

    @Implementation
    fun encode(key: String, value: Boolean): Boolean {
        boolValues[key] = value
        return true
    }

    companion object {
        val values = mutableMapOf<String, String>()
        val boolValues = mutableMapOf<String, Boolean>()

        fun reset() {
            values.clear()
            boolValues.clear()
        }

        @JvmStatic
        @Implementation
        fun mmkvWithID(mmapID: String, mode: Int): MMKV = Shadow.newInstanceOf(MMKV::class.java)
    }
}

@Implements(MikuVpnService.Companion::class)
class ShadowMikuVpnServiceCompanion {
    @Implementation
    fun start(context: Context, source: String): Boolean {
        calls.incrementAndGet()
        overrideStart?.let { return it(context, source) }
        if (MikuVpnService.running) return true
        ConnectionStatus.update(context, ConnectionStatus.Phase.CONNECTING)
        ContextCompat.startForegroundService(
            context,
            Intent(context, MikuVpnService::class.java).apply {
                action = MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_START)
                putExtra(MikuVpnService.EXTRA_START_SOURCE, source)
            },
        )
        return true
    }

    companion object {
        val calls = AtomicInteger()
        var overrideStart: ((Context, String) -> Boolean)? = null

        fun reset() {
            calls.set(0)
            overrideStart = null
        }
    }
}

@Implements(VpnService::class)
class ShadowTestVpnService {
    companion object {
        var prepareResult: Intent? = null

        @JvmStatic
        @Implementation
        fun prepare(context: Context): Intent? = prepareResult
    }
}

@Implements(ActivityCompat::class)
class ShadowTestActivityCompat {
    companion object {
        var startActivityFailure: RuntimeException? = null

        @JvmStatic
        @Implementation
        fun startActivityForResult(
            activity: Activity,
            intent: Intent,
            requestCode: Int,
            options: Bundle?,
        ) {
            startActivityFailure?.let { throw it }
            activity.startActivityForResult(intent, requestCode, options)
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [31],
    application = Application::class,
    shadows = [
        ShadowAuthMmkv::class,
        ShadowMikuVpnServiceCompanion::class,
        ShadowTestVpnService::class,
        ShadowTestActivityCompat::class,
    ],
    instrumentedPackages = ["com.mikubox.mihomo.test.vpn_guards_sandbox"],
)
class VpnGuardsAndAuthTest {
    private lateinit var context: Application
    private var previousMikuSettings: MikuSettings.Impl? = null
    private var previousCoreBridge: MikuCoreBridge.Impl? = null
    private var previousBridgeContext: Context? = null

    private class DummyProbeService : Service() {
        var onBroadcast: ((Intent) -> Unit)? = null
        override fun onBind(intent: Intent?): IBinder? = null
        override fun sendBroadcast(intent: Intent) {
            onBroadcast?.invoke(intent)
        }
    }

    private class TestContextWrapper(
        base: Context,
        private val onStartActivity: ((Intent) -> Unit)? = null,
        private val onStartForegroundService: ((Intent) -> android.content.ComponentName?)? = null,
    ) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun startActivity(intent: Intent) {
            onStartActivity?.invoke(intent) ?: super.startActivity(intent)
        }

        override fun startForegroundService(service: Intent): android.content.ComponentName? =
            onStartForegroundService?.invoke(service) ?: super.startForegroundService(service)
    }

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        previousMikuSettings = MikuSettings.impl
        previousCoreBridge = MikuCoreBridge::class.java
            .getDeclaredField("impl").apply { isAccessible = true }
            .get(MikuCoreBridge) as MikuCoreBridge.Impl?
        previousBridgeContext = MikuRayBridgeContext::class.java
            .getDeclaredField("application").apply { isAccessible = true }
            .get(MikuRayBridgeContext) as Context?
        ShadowAuthMmkv.reset()
        ShadowMikuVpnServiceCompanion.reset()
        ShadowTestVpnService.prepareResult = null
        ShadowTestActivityCompat.startActivityFailure = null
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
        MikuRayBridgeContext.attach(context)
        setVpnServiceFlag("running", false)
        setVpnServiceFlag("starting", false)
        VpnController.cancelPendingConnect()
        VpnController.clearPendingRestart()
        ConnectionStatus.update(context, ConnectionStatus.Phase.DISCONNECTED)
        ExitIpSnapshot.invalidate()
        MikuCoreBridge.install(MikuRayCoreBridge)
        MikuSettings.impl = null
        shadowOf(context).clearStartedServices()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        val dummy = Robolectric.buildService(DummyProbeService::class.java).get()
        CoreServiceManager.announceTunnelStopped(dummy)
        setVpnServiceFlag("running", false)
        setVpnServiceFlag("starting", false)
        VpnController.cancelPendingConnect()
        VpnController.clearPendingRestart()
        ConnectionStatus.update(context, ConnectionStatus.Phase.DISCONNECTED)
        ExitIpSnapshot.invalidate()
        MikuCoreBridge::class.java
            .getDeclaredField("impl").apply { isAccessible = true }
            .set(MikuCoreBridge, previousCoreBridge)
        MikuRayBridgeContext::class.java
            .getDeclaredField("application").apply { isAccessible = true }
            .set(MikuRayBridgeContext, previousBridgeContext)
        MikuSettings.impl = previousMikuSettings
        ShadowAuthMmkv.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
        ShadowMikuVpnServiceCompanion.reset()
        ShadowTestVpnService.prepareResult = null
        ShadowTestActivityCompat.startActivityFailure = null
        shadowOf(context).clearStartedServices()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun setVpnServiceFlag(fieldName: String, value: Boolean) {
        val field = MikuVpnService::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        field.setBoolean(null, value)
    }

    private fun installProxySettings(port: Int) {
        MikuSettings.impl = object : MikuSettings.Impl {
            override fun selectedProfileId(): String? = MihomoProfileStore.selected(context)?.id
            override fun vpnFragment() = error("unused")
            override fun advancedFragment() = error("unused")
            override fun coreFragment() = error("unused")
            override fun proxyCredentials(): Pair<String, String>? = CoreOverrides.proxyCredentials(context)
            override fun mixedPort(): Int = port
        }
    }

    private fun startAuthProxyServer(
        expectedBasicToken: String,
        responseBody: String,
        responseCode: Int = 200,
    ): ProxyServerHandle {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val activeSockets = Collections.synchronizedList(mutableListOf<Socket>())
        val seenAuthHeaders = Collections.synchronizedList(mutableListOf<String?>())
        val statusCodes = Collections.synchronizedList(mutableListOf<Int>())
        val worker = Thread {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: SocketException) {
                    break
                }
                activeSockets.add(socket)
                try {
                    socket.use { sock ->
                        sock.soTimeout = 5_000
                        try {
                            val reader = sock.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                            val requestLine = reader.readLine() ?: return@use
                            var authHeader: String? = null
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                                if (line.startsWith("Proxy-Authorization:", ignoreCase = true)) {
                                    authHeader = line.substringAfter(':').trim()
                                }
                            }
                            seenAuthHeaders.add(authHeader)
                            val out = sock.getOutputStream()
                            if (authHeader != expectedBasicToken) {
                                statusCodes.add(407)
                                val body = "Proxy auth required for $requestLine".toByteArray(Charsets.UTF_8)
                                out.write(
                                    (
                                        "HTTP/1.1 407 Proxy Authentication Required\r\n" +
                                            "Proxy-Authenticate: Basic realm=\"mikubox\"\r\n" +
                                            "Content-Length: ${body.size}\r\n" +
                                            "Connection: close\r\n\r\n"
                                        ).toByteArray(Charsets.ISO_8859_1),
                                )
                                out.write(body)
                            } else {
                                statusCodes.add(responseCode)
                                val body = responseBody.toByteArray(Charsets.UTF_8)
                                out.write(
                                    (
                                        "HTTP/1.1 $responseCode OK\r\n" +
                                            "Content-Type: text/plain; charset=utf-8\r\n" +
                                            "Content-Length: ${body.size}\r\n" +
                                            "Connection: close\r\n\r\n"
                                        ).toByteArray(Charsets.ISO_8859_1),
                                )
                                out.write(body)
                            }
                            out.flush()
                        } catch (_: IOException) {
                            // ignore client disconnects
                        }
                    }
                } finally {
                    activeSockets.remove(socket)
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        return ProxyServerHandle(server, worker, activeSockets, seenAuthHeaders, statusCodes)
    }

    private class ProxyServerHandle(
        private val server: ServerSocket,
        private val worker: Thread,
        private val activeSockets: MutableList<Socket>,
        val seenAuthHeaders: MutableList<String?>,
        val statusCodes: MutableList<Int>,
    ) : AutoCloseable {
        val port: Int get() = server.localPort
        override fun close() {
            server.close()
            synchronized(activeSockets) {
                activeSockets.forEach { runCatching { it.close() } }
                activeSockets.clear()
            }
            worker.join(2_000)
        }
    }

    private fun readHttpHeaderBlock(input: InputStream): List<String>? {
        val buffer = ArrayList<Int>(256)
        while (buffer.size < 16_384) {
            val b = input.read()
            if (b == -1) return null
            buffer.add(b)
            val n = buffer.size
            if (n >= 4 &&
                buffer[n - 4] == '\r'.code &&
                buffer[n - 3] == '\n'.code &&
                buffer[n - 2] == '\r'.code &&
                buffer[n - 1] == '\n'.code
            ) {
                val text = String(buffer.toIntArray().map { it.toByte() }.toByteArray(), Charsets.ISO_8859_1)
                return text.split("\r\n").filter { it.isNotEmpty() }
            }
        }
        return null
    }

    private fun pipeBytes(input: InputStream, output: OutputStream) {
        try {
            val buf = ByteArray(4096)
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                output.write(buf, 0, read)
                output.flush()
            }
        } catch (_: IOException) {
            // tunnel closed
        }
    }

    private fun startConnectProxyServer(
        expectedBasicToken: String,
        tunnelTargetPort: Int? = null,
    ): ConnectProxyHandle {
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val activeSockets = Collections.synchronizedList(mutableListOf<Socket>())
        val seenConnectAuthHeaders = Collections.synchronizedList(mutableListOf<String?>())
        val sawTlsClientHello = AtomicBoolean(false)
        val workerThreads = Collections.synchronizedList(mutableListOf<Thread>())
        val acceptThread = Thread {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: SocketException) {
                    break
                }
                activeSockets.add(socket)
                val clientThread = Thread {
                    try {
                        socket.use { sock ->
                            sock.soTimeout = 10_000
                            val input = sock.getInputStream()
                            val out = sock.getOutputStream()
                            val lines = readHttpHeaderBlock(input) ?: return@use
                            if (!lines.first().startsWith("CONNECT ", ignoreCase = true)) return@use
                            val authHeader = lines.drop(1)
                                .firstOrNull { it.startsWith("Proxy-Authorization:", ignoreCase = true) }
                                ?.substringAfter(':')
                                ?.trim()
                            seenConnectAuthHeaders.add(authHeader)
                            if (authHeader != expectedBasicToken) {
                                out.write(
                                    (
                                        "HTTP/1.1 407 Proxy Authentication Required\r\n" +
                                            "Proxy-Authenticate: Basic realm=\"mikubox\"\r\n" +
                                            "Content-Length: 0\r\n" +
                                            "Connection: close\r\n\r\n"
                                        ).toByteArray(Charsets.ISO_8859_1),
                                )
                                out.flush()
                                return@use
                            }
                            out.write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                            out.flush()
                            if (tunnelTargetPort == null) {
                                if (input.read() == 0x16) {
                                    sawTlsClientHello.set(true)
                                }
                                return@use
                            }
                            // The tunneled TLS handshake and HTTP exchange are
                            // bounded by OkHttp's own timeouts; a short socket
                            // timeout here can abort them under a slow CI runner.
                            sock.soTimeout = 0
                            val upstream = Socket("127.0.0.1", tunnelTargetPort)
                            activeSockets.add(upstream)
                            try {
                                upstream.use { target ->
                                    val clientToOrigin = Thread {
                                        pipeBytes(input, target.getOutputStream())
                                        runCatching { target.shutdownOutput() }
                                    }.apply {
                                        isDaemon = true
                                        start()
                                    }
                                    pipeBytes(target.getInputStream(), out)
                                    runCatching { sock.shutdownOutput() }
                                    clientToOrigin.join(5_000)
                                }
                            } finally {
                                activeSockets.remove(upstream)
                            }
                        }
                    } catch (_: IOException) {
                        // closed
                    } finally {
                        activeSockets.remove(socket)
                    }
                }.apply {
                    isDaemon = true
                    start()
                }
                workerThreads.add(clientThread)
            }
        }.apply {
            isDaemon = true
            start()
        }
        return ConnectProxyHandle(server, acceptThread, activeSockets, workerThreads, seenConnectAuthHeaders, sawTlsClientHello)
    }

    private class ConnectProxyHandle(
        private val server: ServerSocket,
        private val acceptThread: Thread,
        private val activeSockets: MutableList<Socket>,
        private val workerThreads: MutableList<Thread>,
        val seenConnectAuthHeaders: MutableList<String?>,
        val sawTlsClientHello: AtomicBoolean,
    ) : AutoCloseable {
        val port: Int get() = server.localPort
        override fun close() {
            server.close()
            synchronized(activeSockets) {
                activeSockets.forEach { runCatching { it.close() } }
                activeSockets.clear()
            }
            acceptThread.join(2_000)
            synchronized(workerThreads) {
                workerThreads.forEach { it.join(1_000) }
                workerThreads.clear()
            }
        }
    }

    private fun createSelfSignedTlsPair(): Pair<SSLContext, X509TrustManager> {
        val keystoreFile = File.createTempFile("mikubox-test-tls-", ".p12", context.cacheDir)
        keystoreFile.delete()
        val password = "changeit".toCharArray()
        val keytool = File(System.getProperty("java.home"), "bin/keytool").absolutePath
        try {
            val process = ProcessBuilder(
                keytool,
                "-genkeypair",
                "-alias", "test",
                "-keyalg", "RSA",
                "-keysize", "2048",
                "-storetype", "PKCS12",
                "-keystore", keystoreFile.absolutePath,
                "-storepass", String(password),
                "-dname", "CN=127.0.0.1",
                "-ext", "SAN=ip:127.0.0.1",
                "-validity", "1",
            ).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { "keytool failed: $output" }
            val keyStore = KeyStore.getInstance("PKCS12")
            keystoreFile.inputStream().use { keyStore.load(it, password) }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(keyStore, password)
            }
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(keyStore)
            }
            val trustManager = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
            val sslContext = SSLContext.getInstance("TLS").apply {
                init(kmf.keyManagers, arrayOf(trustManager), null)
            }
            return sslContext to trustManager
        } finally {
            keystoreFile.delete()
        }
    }

    private fun startHangingProxyServer(): HangingServer {
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val sockets = Collections.synchronizedList(mutableListOf<Socket>())
        val release = CountDownLatch(1)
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
                        socket.use { release.await(20_000L, TimeUnit.MILLISECONDS) }
                    } catch (_: Exception) {
                        // closed by teardown or client cancel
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
        return HangingServer(server, worker, sockets, release)
    }

    private class HangingServer(
        private val server: ServerSocket,
        private val worker: Thread,
        private val sockets: MutableList<Socket>,
        private val release: CountDownLatch,
    ) : AutoCloseable {
        val port: Int get() = server.localPort
        override fun close() {
            release.countDown()
            server.close()
            synchronized(sockets) {
                sockets.forEach { runCatching { it.close() } }
                sockets.clear()
            }
            worker.join(2_000)
        }
    }

    @Test
    fun restartWithUnknownProfileIdReturnsFalseAndRestoresMirror() {
        val valid = MihomoProfileStore.create(context, "Valid", "mode: rule\nrules:\n  - MATCH,DIRECT\n")
        MihomoProfileStore.select(context, valid.id)
        MmkvManager.setSelectServer("stale-deleted-id")
        setVpnServiceFlag("starting", true)

        val result = MikuRayCoreBridge.restart()

        assertFalse("restart() must return false for unknown profile id", result)
        assertEquals("MMKV mirror must be restored to valid profile", valid.id, MmkvManager.getSelectServer())
    }

    @Test
    fun vpnControllerStartNowResetsStatusOnActivityLaunchFailures() {
        ShadowTestVpnService.prepareResult = Intent("android.net.VpnService.CONFIRM")
        val failures = listOf(
            ActivityNotFoundException("no consent dialog"),
            SecurityException("denied"),
            IllegalStateException("bad state"),
        )
        for (failure in failures) {
            ConnectionStatus.update(context, ConnectionStatus.Phase.DISCONNECTED)
            val wrapper = TestContextWrapper(
                base = context,
                onStartActivity = { throw failure },
            )

            VpnController.connect(wrapper, source = "test")

            assertEquals(
                "ConnectionStatus must reset to DISCONNECTED after ${failure.javaClass.simpleName}",
                ConnectionStatus.Phase.DISCONNECTED,
                ConnectionStatus.phase.value,
            )
        }
    }

    @Test
    fun vpnControllerStartNowResetsStatusOnServiceFailuresAndFalseReturn() {
        val failures = listOf(
            ForegroundServiceStartNotAllowedException("bg start blocked"),
            ActivityNotFoundException("missing service"),
            SecurityException("permission denied"),
            IllegalStateException("cannot start"),
        )
        for (failure in failures) {
            ConnectionStatus.update(context, ConnectionStatus.Phase.DISCONNECTED)
            ShadowMikuVpnServiceCompanion.overrideStart = { _, _ -> throw failure }

            VpnController.connect(context, source = "test")

            assertEquals(
                "ConnectionStatus must reset to DISCONNECTED after ${failure.javaClass.simpleName}",
                ConnectionStatus.Phase.DISCONNECTED,
                ConnectionStatus.phase.value,
            )
        }

        ConnectionStatus.update(context, ConnectionStatus.Phase.DISCONNECTED)
        ShadowMikuVpnServiceCompanion.overrideStart = { _, _ -> false }
        VpnController.connect(context, source = "test")
        assertEquals(
            "ConnectionStatus must reset to DISCONNECTED when MikuVpnService.start() returns false",
            ConnectionStatus.Phase.DISCONNECTED,
            ConnectionStatus.phase.value,
        )
    }

    @Test
    fun vpnRequestActivityResetsStatusOnServiceFailuresAndFalseReturn() {
        val failures = listOf(
            ForegroundServiceStartNotAllowedException("bg start blocked"),
            ActivityNotFoundException("missing service"),
            SecurityException("permission denied"),
            IllegalStateException("cannot start"),
        )
        for (failure in failures) {
            ConnectionStatus.update(context, ConnectionStatus.Phase.CONNECTING)
            ShadowMikuVpnServiceCompanion.overrideStart = { _, _ -> throw failure }

            val controller = Robolectric.buildActivity(VpnRequestActivity::class.java).create()
            val activity = controller.get()

            assertEquals(
                "ConnectionStatus must reset to DISCONNECTED after ${failure.javaClass.simpleName}",
                ConnectionStatus.Phase.DISCONNECTED,
                ConnectionStatus.phase.value,
            )
            assertTrue("VpnRequestActivity must finish after start failure", activity.isFinishing)
        }

        ConnectionStatus.update(context, ConnectionStatus.Phase.CONNECTING)
        ShadowMikuVpnServiceCompanion.overrideStart = { _, _ -> false }
        val activity = Robolectric.buildActivity(VpnRequestActivity::class.java).create().get()
        assertEquals(
            "ConnectionStatus must reset to DISCONNECTED when MikuVpnService.start() returns false",
            ConnectionStatus.Phase.DISCONNECTED,
            ConnectionStatus.phase.value,
        )
        assertTrue("VpnRequestActivity must finish when start returns false", activity.isFinishing)
    }

    @Test
    fun vpnRequestActivityResetsStatusWhenConsentLaunchThrows() {
        ShadowTestVpnService.prepareResult = Intent("android.net.VpnService.CONFIRM")
        ShadowTestActivityCompat.startActivityFailure = ActivityNotFoundException("no consent dialog")
        ConnectionStatus.update(context, ConnectionStatus.Phase.CONNECTING)

        val activity = Robolectric.buildActivity(VpnRequestActivity::class.java).create().get()

        assertEquals(
            "ConnectionStatus must reset to DISCONNECTED when consent launch fails",
            ConnectionStatus.Phase.DISCONNECTED,
            ConnectionStatus.phase.value,
        )
        assertTrue("VpnRequestActivity must finish when consent launch fails", activity.isFinishing)
    }

    @Test
    fun vpnRequestActivityDoesNotClobberActiveTunnelConnectionStatus() {
        setVpnServiceFlag("running", true)
        ConnectionStatus.update(context, ConnectionStatus.Phase.CONNECTED)
        ShadowMikuVpnServiceCompanion.overrideStart = { _, _ -> throw IllegalStateException("late failure") }

        val activity = Robolectric.buildActivity(VpnRequestActivity::class.java).create().get()

        assertEquals(
            "Active tunnel CONNECTED status must not be clobbered on concurrent failure",
            ConnectionStatus.Phase.CONNECTED,
            ConnectionStatus.phase.value,
        )
        assertTrue(activity.isFinishing)
    }

    @Test
    fun dequeuedCancelledPendingRestartDoesNotFire() {
        setVpnServiceFlag("running", true)
        val expectedRestartAction = MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_RESTART)

        VpnController.restart(context)
        val field = VpnController::class.java.getDeclaredField("pendingRestart")
        field.isAccessible = true
        val dequeued = field.get(VpnController) as Runnable
        VpnController.disconnect(context)
        shadowOf(context).clearStartedServices()

        // Simulate quick reconnect followed by an already-dequeued Runnable running.
        setVpnServiceFlag("running", true)
        dequeued.run()

        val startedActions = mutableListOf<String?>()
        while (true) {
            val next = shadowOf(context).nextStartedService ?: break
            startedActions.add(next.action)
        }
        assertFalse(
            "Already-dequeued cancelled restart must not dispatch $expectedRestartAction; got $startedActions",
            expectedRestartAction in startedActions,
        )
    }

    @Test
    fun disconnectCancelsPendingRestartAcrossQuickReconnect() {
        setVpnServiceFlag("running", true)
        val expectedRestartAction = MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_RESTART)

        VpnController.restart(context)
        VpnController.disconnect(context)
        shadowOf(context).clearStartedServices()

        // Simulate a quick reconnect before the 1200ms restart debounce fires.
        setVpnServiceFlag("running", true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500L))

        val startedActions = mutableListOf<String?>()
        while (true) {
            val next = shadowOf(context).nextStartedService ?: break
            startedActions.add(next.action)
        }
        assertFalse(
            "disconnect() must cancel pendingRestart so quick reconnect does not trigger $expectedRestartAction; got $startedActions",
            expectedRestartAction in startedActions,
        )
    }

    @Test
    fun currentNodeDelaySendsBasicProxyAuthorizationAndReturns200() {
        val token = "Basic " + Base64.getEncoder().encodeToString("alice:s3cret".toByteArray(Charsets.ISO_8859_1))
        CoreOverrides.setExtra(context, "authentication", "alice:s3cret")
        setVpnServiceFlag("running", true)

        startAuthProxyServer(expectedBasicToken = token, responseBody = "", responseCode = 204).use { proxy ->
            installProxySettings(proxy.port)

            val delay = MikuRayCoreBridge.currentNodeDelay("http://probe.example.test/generate_204")

            assertTrue("Expected positive delay via authenticated proxy, got $delay (statuses=${proxy.statusCodes})", delay > 0L)
            assertTrue("Expected proxy to receive Basic Proxy-Authorization, got ${proxy.seenAuthHeaders}", proxy.seenAuthHeaders.all { it == token })
            assertFalse("Proxy must not return 407, got ${proxy.statusCodes}", 407 in proxy.statusCodes)
        }
    }

    @Test
    fun currentNodeDelayStopsAfterSingle407WhenProxyCredentialsMismatch() {
        val expectedToken = "Basic " + Base64.getEncoder().encodeToString("alice:correct".toByteArray(Charsets.ISO_8859_1))
        CoreOverrides.setExtra(context, "authentication", "alice:wrong")
        setVpnServiceFlag("running", true)

        startAuthProxyServer(expectedBasicToken = expectedToken, responseBody = "", responseCode = 204).use { proxy ->
            installProxySettings(proxy.port)

            val delay = MikuRayCoreBridge.currentNodeDelay("http://probe.example.test/generate_204")

            assertEquals(-1L, delay)
            assertEquals("Must not loop on rejected credentials", listOf(407), proxy.statusCodes)
        }
    }

    @Test
    fun proxiedSubscriptionUpdateSendsBasicProxyAuthorizationAndReturns200() {
        val token = "Basic " + Base64.getEncoder().encodeToString("alice:s3cret".toByteArray(Charsets.ISO_8859_1))
        CoreOverrides.setExtra(context, "authentication", "alice:s3cret")
        setVpnServiceFlag("running", true)
        val yaml = """
            mode: rule
            proxies:
              - name: AuthNode
                type: direct
            rules:
              - MATCH,AuthNode
        """.trimIndent()

        startAuthProxyServer(expectedBasicToken = token, responseBody = yaml, responseCode = 200).use { proxy ->
            installProxySettings(proxy.port)
            val profile = MihomoProfileStore.createSubscription(
                context = context,
                name = "AuthSub",
                url = "http://sub.example.test/config.yaml",
                intervalMinutes = 0,
                updateThroughProxy = true,
            )

            val result = MihomoSubscriptionUpdater.update(context, profile)

            assertEquals(listOf("AuthNode"), result.added)
            assertTrue("Expected proxy to receive Basic Proxy-Authorization, got ${proxy.seenAuthHeaders}", proxy.seenAuthHeaders.all { it == token })
            assertFalse("Proxy must not return 407, got ${proxy.statusCodes}", 407 in proxy.statusCodes)
            val saved = MihomoProfileStore.profiles(context).single { it.id == profile.id }.config
            assertTrue("Updated profile must contain AuthNode", saved.contains("AuthNode"))
        }
    }

    @Test
    fun proxiedSubscriptionUpdateAuthenticatesHttpsConnectWithoutLeakingAuthToOrigin() {
        val creds = "üser:p@ss:word"
        val expectedToken = "Basic " + Base64.getEncoder().encodeToString(creds.toByteArray(Charsets.UTF_8))
        CoreOverrides.setExtra(context, "authentication", creds)
        setVpnServiceFlag("running", true)
        val yaml = "mode: rule\nrules:\n  - MATCH,DIRECT\n"
        val (sslContext, trustManager) = createSelfSignedTlsPair()
        val originServer = sslContext.serverSocketFactory.createServerSocket(0, 8, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
        val originSawProxyAuth = AtomicBoolean(false)
        val originHandled = CountDownLatch(1)
        val originError = AtomicReference<Throwable?>(null)
        val originWorker = Thread {
            while (!originServer.isClosed) {
                val accepted = try {
                    originServer.accept()
                } catch (_: IOException) {
                    break
                }
                try {
                    accepted.use { sock ->
                        val lines = readHttpHeaderBlock(sock.getInputStream()) ?: return@use
                        if (lines.any { it.startsWith("Proxy-Authorization:", ignoreCase = true) }) {
                            originSawProxyAuth.set(true)
                        }
                        val body = yaml.toByteArray(Charsets.UTF_8)
                        val out = sock.getOutputStream()
                        out.write(
                            (
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: text/plain; charset=utf-8\r\n" +
                                    "Content-Length: ${body.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(Charsets.ISO_8859_1),
                        )
                        out.write(body)
                        out.flush()
                        originHandled.countDown()
                    }
                } catch (error: IOException) {
                    originError.compareAndSet(null, error)
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            startConnectProxyServer(expectedBasicToken = expectedToken, tunnelTargetPort = originServer.localPort).use { proxy ->
                installProxySettings(proxy.port)
                val tlsClient = OkHttpClient.Builder()
                    .sslSocketFactory(sslContext.socketFactory, trustManager)
                    .build()

                val fetched = try {
                    MihomoSubscriptionUpdater.fetch(
                        context = context,
                        initialUrl = "https://127.0.0.1:${originServer.localPort}/config.yaml",
                        throughProxy = true,
                        baseClient = tlsClient,
                    )
                } catch (error: IOException) {
                    originError.get()?.let(error::addSuppressed)
                    val probeState = "connectAuthHeaders=${proxy.seenConnectAuthHeaders}; " +
                        "originHandled=${originHandled.count}; " +
                        "originError=${originError.get()?.let { "${it.javaClass.name}: ${it.message}" } ?: "none"}"
                    throw AssertionError(
                        "Proxied HTTPS fetch failed: ${error.javaClass.name}: ${error.message}; $probeState",
                        error,
                    )
                }

                assertEquals(yaml, fetched)
                assertTrue("Origin must have handled TLS request", originHandled.await(3, TimeUnit.SECONDS))
                assertEquals(
                    "Expected OkHttp proxyAuthenticator to send UTF-8 Basic auth on CONNECT",
                    listOf(expectedToken),
                    proxy.seenConnectAuthHeaders,
                )
                assertFalse("Proxy-Authorization must not leak to HTTPS origin server", originSawProxyAuth.get())
            }
        } finally {
            originServer.close()
            originWorker.join(2_000)
        }
    }

    @Test
    fun currentNodeDelayAuthenticatesHttpsConnectWithUtf8AndColonPassword() {
        val creds = "üser:p@ss:word"
        val expectedToken = "Basic " + Base64.getEncoder().encodeToString(creds.toByteArray(Charsets.UTF_8))
        CoreOverrides.setExtra(context, "authentication", creds)
        setVpnServiceFlag("running", true)

        startConnectProxyServer(expectedBasicToken = expectedToken).use { proxy ->
            installProxySettings(proxy.port)

            MikuRayCoreBridge.currentNodeDelay("https://probe.example.test/generate_204")

            assertEquals(
                "Expected OkHttp proxyAuthenticator to send UTF-8 Basic auth on CONNECT",
                listOf(expectedToken),
                proxy.seenConnectAuthHeaders,
            )
            assertTrue("Expected TLS ClientHello after authenticated CONNECT", proxy.sawTlsClientHello.get())
        }
    }

    @Test
    fun speedtestGetRemoteIPInfoAuthenticatesHttpsConnectWithUtf8AndColonPassword() {
        val creds = "üser:p@ss:word"
        val expectedToken = "Basic " + Base64.getEncoder().encodeToString(creds.toByteArray(Charsets.UTF_8))
        CoreOverrides.setExtra(context, "authentication", creds)
        MmkvManager.encodeSettings(AppConfig.PREF_IP_API_URL, "https://probe.example.test/geoip")

        startConnectProxyServer(expectedBasicToken = expectedToken).use { proxy ->
            installProxySettings(proxy.port)

            runBlocking { SpeedtestManager.getRemoteIPInfo(direct = false) }

            assertTrue(
                "Expected CONNECT proxy to receive UTF-8 Basic auth after 407; got ${proxy.seenConnectAuthHeaders}",
                proxy.seenConnectAuthHeaders.contains(expectedToken),
            )
            assertTrue("Expected TLS ClientHello after authenticated CONNECT", proxy.sawTlsClientHello.get())
        }
    }

    @Test
    fun speedtestGetRemoteIPInfoReturnsNullWithinProbeWindowWhenProxyHangs() {
        startHangingProxyServer().use { hanging ->
            installProxySettings(hanging.port)
            MmkvManager.encodeSettings(AppConfig.PREF_IP_API_URL, "http://probe.example.test/geoip")

            val startNs = System.nanoTime()
            val result = runBlocking { SpeedtestManager.getRemoteIPInfo(direct = false) }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

            assertNull("Hanging proxy probe must return null", result)
            assertTrue(
                "getRemoteIPInfo must return within PROBE_WINDOW_MS (5000ms + slack), took ${elapsedMs}ms",
                elapsedMs < 6_500L,
            )
        }
    }

    @Test
    fun speedtestGetRemoteIPInfoReturnsNullWithinProbeWindowOnDripFeedBody() {
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val sockets = Collections.synchronizedList(mutableListOf<Socket>())
        val release = CountDownLatch(1)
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
                        socket.use { sock ->
                            val reader = sock.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                            while (!reader.readLine().isNullOrEmpty()) {
                                // consume request headers
                            }
                            val out = sock.getOutputStream()
                            out.write(
                                "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n{"
                                    .toByteArray(Charsets.ISO_8859_1),
                            )
                            out.flush()
                            repeat(6) {
                                if (release.await(2_000L, TimeUnit.MILLISECONDS)) return@use
                                out.write(" ".toByteArray(Charsets.ISO_8859_1))
                                out.flush()
                            }
                        }
                    } catch (_: Exception) {
                        // client cancelled or teardown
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
        try {
            installProxySettings(server.localPort)
            MmkvManager.encodeSettings(AppConfig.PREF_IP_API_URL, "http://probe.example.test/geoip")

            val startNs = System.nanoTime()
            val result = runBlocking { SpeedtestManager.getRemoteIPInfo(direct = false) }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

            assertNull("Drip-feeding proxy probe must return null", result)
            assertTrue(
                "getRemoteIPInfo must return within PROBE_WINDOW_MS (5000ms + slack) on drip-feed body, took ${elapsedMs}ms",
                elapsedMs < 6_500L,
            )
        } finally {
            release.countDown()
            server.close()
            synchronized(sockets) {
                sockets.forEach { runCatching { it.close() } }
                sockets.clear()
            }
            worker.join(2_000)
        }
    }

    @Test
    fun connectionTestResultReturnsWithinWindowWhenBridgeCallsHang() {
        val service = Robolectric.buildService(DummyProbeService::class.java).get()
        MmkvManager.encodeSettings(AppConfig.PREF_DELAY_TEST_URL, "http://hang.example.test/generate_204")
        val latch = CountDownLatch(1)
        val release = CountDownLatch(1)
        val received = AtomicReference<String?>(null)
        service.onBroadcast = { intent ->
            if (intent.action == AppConfig.BROADCAST_ACTION_ACTIVITY &&
                intent.getIntExtra("key", 0) == AppConfig.MSG_MEASURE_DELAY_SUCCESS
            ) {
                received.set(intent.getStringExtra("content"))
                latch.countDown()
            }
        }
        MikuCoreBridge.install(object : MikuCoreBridge.Impl {
            override fun isRunning(): Boolean = true
            override fun start(config: String): Boolean = false
            override fun stop(): Boolean = false
            override fun version(): String = ""
            override fun measureDelay(config: String, testUrl: String): Long = -1L
            override fun currentNodeDelay(testUrl: String): Long {
                val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
                while (release.count > 0L && System.nanoTime() < deadlineNs) {
                    try {
                        if (release.await(200L, TimeUnit.MILLISECONDS)) break
                    } catch (_: InterruptedException) {
                        // Simulate non-cancellable synchronous I/O.
                    }
                }
                return -1L
            }

            override fun outboundTrafficStats(): String = ""
        })
        try {
            val startNs = System.nanoTime()
            CoreServiceManager.announceTunnelStarted(service)
            val completed = latch.await(8_500L, TimeUnit.MILLISECONDS)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

            assertTrue(
                "connectionTestResult must emit MSG_MEASURE_DELAY_SUCCESS within CONNECTION_TEST_WINDOW_MS (7000ms + slack), waited ${elapsedMs}ms",
                completed,
            )
            assertNotNull("Expected non-null error message", received.get())
            assertTrue(
                "Expected error message naming hang.example.test, got '${received.get()}'",
                received.get()!!.contains("hang.example.test"),
            )
        } finally {
            release.countDown()
        }
    }

    @Test
    fun exitIpProbeRacePrefersGeoIpArrivingInsideGraceWindowOverFastBareIp() {
        val round = runBlocking {
            raceExitIpProbes(
                urls = listOf("https://api.ipify.org?format=json", "https://api.ip.sb/geoip"),
                windowMs = 5_000L,
                geoGraceMs = 600L,
                hasGeoInfo = { !it.country_code.isNullOrBlank() || !it.isp.isNullOrBlank() },
                fetch = { endpoint ->
                    if (endpoint.contains("ipify")) {
                        """{"ip":"203.0.113.10"}"""
                    } else {
                        kotlinx.coroutines.delay(120L)
                        """{"ip":"203.0.113.10","country_code":"JP","isp":"ExampleISP"}"""
                    }
                },
            )
        }
        val winner = round.winner
        assertNotNull("Expected a winner from exit-IP race", winner)
        assertEquals("JP", winner!!.first.country_code)
        assertEquals("ExampleISP", winner.first.isp)
        assertEquals("203.0.113.10", winner.second)
    }

    @Test
    fun exitIpProbeRaceFallsBackToBareIpWhenGeoIpExceedsGraceWindow() {
        val release = CountDownLatch(1)
        try {
            val startNs = System.nanoTime()
            val round = runBlocking {
                raceExitIpProbes(
                    urls = listOf("https://api.ipify.org?format=json", "https://api.ip.sb/geoip"),
                    windowMs = 5_000L,
                    geoGraceMs = 250L,
                    hasGeoInfo = { !it.country_code.isNullOrBlank() || !it.isp.isNullOrBlank() },
                    fetch = { endpoint ->
                        if (endpoint.contains("ipify")) {
                            """{"ip":"203.0.113.11"}"""
                        } else {
                            val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                            while (release.count > 0L && System.nanoTime() < deadlineNs) {
                                try {
                                    if (release.await(200L, TimeUnit.MILLISECONDS)) break
                                } catch (_: InterruptedException) {
                                    // Simulate non-cancellable blocking I/O.
                                }
                            }
                            """{"ip":"203.0.113.11","country_code":"US"}"""
                        }
                    },
                )
            }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            assertNotNull("Expected bare-IP fallback winner", round.winner)
            assertEquals("203.0.113.11", round.winner!!.second)
            assertTrue("Expected fallback shortly after grace window (250ms), took ${elapsedMs}ms", elapsedMs < 1_500L)
        } finally {
            release.countDown()
        }
    }

    private object NoOpBridge : MikuCoreBridge.Impl {
        override fun isRunning(): Boolean = false
        override fun start(config: String): Boolean = false
        override fun stop(): Boolean = false
        override fun version(): String = ""
        override fun measureDelay(config: String, testUrl: String): Long = -1L
        override fun currentNodeDelay(testUrl: String): Long = -1L
        override fun outboundTrafficStats(): String = ""
    }
}
