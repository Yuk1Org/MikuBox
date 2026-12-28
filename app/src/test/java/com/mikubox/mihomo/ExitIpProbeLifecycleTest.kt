package com.mikubox.mihomo

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import androidx.core.content.ContextCompat
import com.miku.ray.AngApplication
import com.miku.ray.AppConfig
import com.miku.ray.MikuCoreBridge
import com.miku.ray.MikuSettings
import com.miku.ray.handler.ExitIpSnapshot
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.ProbeFetchResult
import com.miku.ray.handler.SpeedtestManager
import com.miku.ray.handler.probeRoundFailureLine
import com.miku.ray.handler.raceExitIpProbeResults
import com.miku.ray.ui.main.MainViewModel
import com.tencent.mmkv.MMKV
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.SocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow

@Implements(MMKV::class)
class ExitIpProbeShadowMmkv {
    @RealObject
    lateinit var realObject: MMKV

    private fun store(): MutableMap<String, Any?> {
        val id = instanceIds[realObject] ?: DEFAULT_ID
        return stores.getOrPut(id) { mutableMapOf() }
    }

    @Implementation
    fun allKeys(): Array<String> = store().keys.toTypedArray()

    @Implementation
    fun containsKey(key: String): Boolean = store().containsKey(key)

    @Implementation
    fun removeValueForKey(key: String) {
        store().remove(key)
    }

    @Implementation
    fun removeValuesForKeys(keys: Array<String>) {
        keys.forEach { store().remove(it) }
    }

    @Implementation
    fun clearAll() {
        store().clear()
    }

    @Implementation
    fun encode(key: String, value: String?): Boolean {
        if (value == null) store().remove(key) else store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Boolean): Boolean {
        store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Int): Boolean {
        store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Long): Boolean {
        store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Float): Boolean {
        store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Set<String>?): Boolean {
        if (value == null) store().remove(key) else store()[key] = value.toMutableSet()
        return true
    }

    @Implementation
    fun decodeString(key: String): String? = store()[key] as? String

    @Implementation
    fun decodeString(key: String, defaultValue: String?): String? =
        (store()[key] as? String) ?: defaultValue

    @Implementation
    fun decodeBool(key: String): Boolean = (store()[key] as? Boolean) ?: false

    @Implementation
    fun decodeBool(key: String, defaultValue: Boolean): Boolean =
        (store()[key] as? Boolean) ?: defaultValue

    @Implementation
    fun decodeInt(key: String): Int = (store()[key] as? Int) ?: 0

    @Implementation
    fun decodeInt(key: String, defaultValue: Int): Int = (store()[key] as? Int) ?: defaultValue

    @Implementation
    fun decodeLong(key: String): Long = (store()[key] as? Long) ?: 0L

    @Implementation
    fun decodeLong(key: String, defaultValue: Long): Long = (store()[key] as? Long) ?: defaultValue

    @Implementation
    fun decodeFloat(key: String): Float = (store()[key] as? Float) ?: 0f

    @Implementation
    fun decodeFloat(key: String, defaultValue: Float): Float = (store()[key] as? Float) ?: defaultValue

    @Implementation
    @Suppress("UNCHECKED_CAST")
    fun decodeStringSet(key: String): Set<String>? = (store()[key] as? Set<String>)?.toMutableSet()

    @Implementation
    @Suppress("UNCHECKED_CAST")
    fun decodeStringSet(key: String, defaultValue: Set<String>?): Set<String>? =
        (store()[key] as? Set<String>)?.toMutableSet() ?: defaultValue

    companion object {
        private const val DEFAULT_ID = "DEFAULT"
        private val stores = mutableMapOf<String, MutableMap<String, Any?>>()
        private val instanceIds = java.util.WeakHashMap<MMKV, String>()

        fun reset() {
            stores.values.forEach { it.clear() }
        }

        @JvmStatic
        @Implementation
        fun mmkvWithID(mmapID: String, mode: Int): MMKV {
            val instance = Shadow.newInstanceOf(MMKV::class.java)
            instanceIds[instance] = mmapID
            stores.getOrPut(mmapID) { mutableMapOf() }
            return instance
        }
    }
}

class ExitIpProbeTestApplication : AngApplication() {
    override fun onCreate() {
        // Skip native MMKV initialization in Robolectric; ExitIpProbeShadowMmkv backs MmkvManager calls.
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [31],
    application = ExitIpProbeTestApplication::class,
    shadows = [ExitIpProbeShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.exit_ip_probe_lifecycle_sandbox"],
)
class ExitIpProbeLifecycleTest {
    private lateinit var app: AngApplication
    private lateinit var previousProbeClient: OkHttpClient
    private var previousMikuSettings: MikuSettings.Impl? = null
    private var previousCoreBridge: MikuCoreBridge.Impl? = null

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication() as AngApplication
        Shadows.shadowOf(app)
            .grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        ExitIpProbeShadowMmkv.reset()
        ExitIpSnapshot.invalidate()
        previousProbeClient = SpeedtestManager.probeClient
        previousMikuSettings = MikuSettings.impl
        previousCoreBridge = MikuCoreBridge::class.java
            .getDeclaredField("impl").apply { isAccessible = true }
            .get(MikuCoreBridge) as MikuCoreBridge.Impl?
        MikuSettings.impl = null
    }

    @After
    fun tearDown() {
        SpeedtestManager.probeClient = previousProbeClient
        MikuSettings.impl = previousMikuSettings
        previousCoreBridge?.let { MikuCoreBridge.install(it) }
        ExitIpSnapshot.invalidate()
        ExitIpProbeShadowMmkv.reset()
    }

    private fun installCoreBridge(running: () -> Boolean, connecting: () -> Boolean = { false }) {
        MikuCoreBridge.install(object : MikuCoreBridge.Impl {
            override fun isRunning(): Boolean = running()
            override fun isConnecting(): Boolean = connecting()
            override fun start(config: String): Boolean = false
            override fun stop(): Boolean = false
            override fun version(): String = "test"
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

    @Test
    fun fetchProbeContentDirectUsesNoProxyIgnoringDeadSystemProxySelector() {
        val bodyText = """{"ip":"198.51.100.42"}"""
        val origin = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val deadPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val originRequests = AtomicInteger(0)
        val serverThread = Thread {
            while (!origin.isClosed) {
                val sock = try {
                    origin.accept()
                } catch (_: SocketException) {
                    break
                }
                try {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        while (!reader.readLine().isNullOrEmpty()) {
                            // consume headers
                        }
                        originRequests.incrementAndGet()
                        val bytes = bodyText.toByteArray(Charsets.UTF_8)
                        val out = s.getOutputStream()
                        out.write(
                            (
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: application/json\r\n" +
                                    "Content-Length: ${bytes.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(Charsets.ISO_8859_1),
                        )
                        out.write(bytes)
                        out.flush()
                    }
                } catch (_: IOException) {
                    // closed
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        val httpSelectorCalls = AtomicInteger(0)
        val observedRouteProxy = java.util.concurrent.atomic.AtomicReference<Proxy?>(null)
        val previousSelector = ProxySelector.getDefault()
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> {
                if (uri?.scheme == "http" || uri?.scheme == "https") {
                    httpSelectorCalls.incrementAndGet()
                }
                return listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", deadPort)))
            }

            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
        })

        try {
            val baseClient = OkHttpClient.Builder()
                .addNetworkInterceptor { chain ->
                    observedRouteProxy.set(chain.connection()?.route()?.proxy)
                    chain.proceed(chain.request())
                }
                .build()
            val content = runBlocking {
                SpeedtestManager.fetchProbeContent(
                    url = "http://127.0.0.1:${origin.localPort}/ip",
                    timeoutMs = 3_000,
                    httpPort = 0,
                    proxyUsername = null,
                    proxyPassword = null,
                    clientBase = baseClient,
                )
            }
            assertEquals("Direct probe must reach origin directly without hitting dead proxy", bodyText, content)
            assertEquals("Origin server must receive the direct request", 1, originRequests.get())
            assertEquals("OkHttp route must explicitly use Proxy.NO_PROXY", Proxy.NO_PROXY, observedRouteProxy.get())
            assertEquals("Direct probe must bypass default HTTP ProxySelector", 0, httpSelectorCalls.get())
        } finally {
            ProxySelector.setDefault(previousSelector)
            origin.close()
            serverThread.join(2_000)
        }
    }

    @Test
    fun probeRoundFailureLinePreservesActualFailureReasonsInsteadOfOpaqueNoContent() {
        val round = runBlocking {
            raceExitIpProbeResults(
                urls = listOf(
                    "https://timeout.example/ip",
                    "https://badgw.example/geoip",
                    "https://refused.example/json",
                ),
                windowMs = 2_000L,
                geoGraceMs = 200L,
                hasGeoInfo = { !it.country_code.isNullOrBlank() },
                fetch = { endpoint ->
                    when {
                        endpoint.contains("timeout.example") -> ProbeFetchResult(null, "timeout")
                        endpoint.contains("badgw.example") -> ProbeFetchResult(null, "HTTP 502")
                        else -> ProbeFetchResult(null, "ConnectException")
                    }
                },
            )
        }
        assertNull(round.winner)
        val line = probeRoundFailureLine(
            direct = false,
            httpPort = 10808,
            tunnelRunning = true,
            tunnelConnecting = false,
            outcomes = round.outcomes,
        )
        assertTrue("Expected timeout reason in: $line", line.contains("timeout.example=timeout"))
        assertTrue("Expected HTTP 502 reason in: $line", line.contains("badgw.example=HTTP 502"))
        assertTrue("Expected ConnectException reason in: $line", line.contains("refused.example=ConnectException"))
        assertFalse("Must not fall back to opaque 'no content': $line", line.contains("no content"))

        // Verify end-to-end fetchRemoteIPInfo records exact OkHttp failure causes into lastFailureDetail.
        MmkvManager.encodeSettings(AppConfig.PREF_IP_API_URL, "https://configured.example/geoip")
        installProxyPort(10808)
        installCoreBridge(running = { true })
        SpeedtestManager.probeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                when (chain.request().url.host) {
                    "api.ipify.org" -> throw InterruptedIOException("timeout")
                    "api.ip.sb" -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(502)
                        .message("Bad Gateway")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                    else -> throw ConnectException("Failed to connect to /127.0.0.1:10808")
                }
            }
            .build()

        val result = runBlocking { SpeedtestManager.getRemoteIPInfo(direct = false) }
        assertNull(result)
        val detail = SpeedtestManager.lastFailureDetail
        assertNotNull("Tunnel probe failure must populate lastFailureDetail", detail)
        assertTrue("Expected api.ipify.org=timeout in: $detail", detail!!.contains("api.ipify.org=timeout"))
        assertTrue("Expected api.ip.sb=HTTP 502 in: $detail", detail.contains("api.ip.sb=HTTP 502"))
        assertTrue("Expected configured.example=ConnectException in: $detail", detail.contains("configured.example=ConnectException"))
        assertFalse("Must not lose failure reasons to 'no content': $detail", detail.contains("no content"))
    }

    @Test
    fun directProbeFailureDoesNotClobberTunnelLastFailureDetail() {
        MmkvManager.encodeSettings(AppConfig.PREF_IP_API_URL, "https://probe.example/geoip")
        installProxyPort(10808)
        installCoreBridge(running = { true })

        // 1) Failing tunnel probe sets lastFailureDetail.
        SpeedtestManager.probeClient = OkHttpClient.Builder()
            .addInterceptor { _ -> throw SocketTimeoutException("Read timed out") }
            .build()
        assertNull(runBlocking { SpeedtestManager.getRemoteIPInfo(direct = false) })
        val tunnelDetail = SpeedtestManager.lastFailureDetail
        assertNotNull(tunnelDetail)
        assertTrue("Expected tunnel path in: $tunnelDetail", tunnelDetail!!.contains("core inbound 127.0.0.1:10808"))
        assertTrue("Expected timeout in: $tunnelDetail", tunnelDetail.contains("timeout"))

        // 2) Failing direct probe must NOT overwrite tunnel lastFailureDetail.
        SpeedtestManager.probeClient = OkHttpClient.Builder()
            .addInterceptor { _ -> throw ConnectException("Network unreachable") }
            .build()
        assertNull(runBlocking { SpeedtestManager.getRemoteIPInfo(direct = true) })
        assertEquals(
            "Direct probe failure must not clobber tunnel lastFailureDetail",
            tunnelDetail,
            SpeedtestManager.lastFailureDetail,
        )

        // 3) Succeeding direct probe must also preserve tunnel lastFailureDetail.
        SpeedtestManager.probeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"ip":"198.51.100.8","country_code":"US"}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        assertNotNull(runBlocking { SpeedtestManager.getRemoteIPInfo(direct = true) })
        assertEquals(
            "Direct probe success must not clobber tunnel lastFailureDetail",
            tunnelDetail,
            SpeedtestManager.lastFailureDetail,
        )

        // 4) Succeeding tunnel probe clears tunnel lastFailureDetail.
        ExitIpSnapshot.invalidate()
        assertNotNull(runBlocking { SpeedtestManager.getRemoteIPInfo(direct = false) })
        assertNull("Tunnel probe success must clear lastFailureDetail", SpeedtestManager.lastFailureDetail)
    }

    @Test
    fun queuedTunnelProbeReturnsCleanlyWithoutDialingOnceTunnelStops() = runBlocking {
        MmkvManager.encodeSettings(AppConfig.PREF_IP_API_URL, "https://probe.example/geoip")
        installProxyPort(10808)
        val running = AtomicBoolean(true)
        installCoreBridge(running = { running.get() })

        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val secondDialed = AtomicBoolean(false)
        val attempt = AtomicInteger(0)

        SpeedtestManager.probeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val callNum = attempt.incrementAndGet()
                if (callNum <= 3) {
                    firstEntered.complete(Unit)
                    runBlocking { releaseFirst.await() }
                } else {
                    secondDialed.set(true)
                }
                throw ConnectException("simulated failure")
            }
            .build()

        val first = async(Dispatchers.IO) { SpeedtestManager.getRemoteIPInfo(direct = false) }
        firstEntered.await()

        // Queue a second tunnel probe while the tunnel is still running: UNDISPATCHED
        // runs synchronously up to ExitIpSnapshot's mutex suspension point so the
        // probe is genuinely queued before the tunnel stops.
        val queued = async(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            SpeedtestManager.getRemoteIPInfo(direct = false)
        }

        // Stop the tunnel and invalidate the snapshot before releasing the first probe.
        running.set(false)
        ExitIpSnapshot.invalidate()
        releaseFirst.complete(Unit)

        assertNull(first.await())
        assertNull(queued.await())
        assertFalse(
            "Queued tunnel probe must not dial once the tunnel has stopped",
            secondDialed.get(),
        )
    }

    @Test
    fun exitIpSnapshotGetOutcomeDistinguishesValueFailedAndSuppressedByBackoff() = runBlocking {
        ExitIpSnapshot.invalidate()
        assertFalse(ExitIpSnapshot.isBackoffActive())
        assertEquals(0L, ExitIpSnapshot.remainingBackoffMs())

        // Failed probe triggers backoff and returns Outcome.Failed.
        val failed = ExitIpSnapshot.getOutcome { null }
        assertEquals(ExitIpSnapshot.Outcome.Failed, failed)
        assertTrue("Backoff should be active immediately after failure", ExitIpSnapshot.isBackoffActive())
        assertTrue("Remaining backoff should be positive", ExitIpSnapshot.remainingBackoffMs() > 0L)

        // Subsequent call during backoff returns SuppressedByBackoff without invoking fetch.
        val fetchCalledDuringBackoff = AtomicBoolean(false)
        val suppressed = ExitIpSnapshot.getOutcome {
            fetchCalledDuringBackoff.set(true)
            "(US) 203.0.113.1"
        }
        assertEquals(ExitIpSnapshot.Outcome.SuppressedByBackoff, suppressed)
        assertFalse("Fetch lambda must not run during backoff", fetchCalledDuringBackoff.get())

        // Advancing clock past 15s lifts backoff.
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(16))
        assertFalse("Backoff should expire after retryDelayMs(1)=15s", ExitIpSnapshot.isBackoffActive())
        assertEquals(0L, ExitIpSnapshot.remainingBackoffMs())

        // Successful fetch returns Outcome.Value and caches it.
        val value = ExitIpSnapshot.getOutcome { "(JP) 203.0.113.9" }
        assertEquals(ExitIpSnapshot.Outcome.Value("(JP) 203.0.113.9"), value)
        assertFalse(ExitIpSnapshot.isBackoffActive())

        val cached = ExitIpSnapshot.getOutcome { error("cached value must be reused") }
        assertEquals(ExitIpSnapshot.Outcome.Value("(JP) 203.0.113.9"), cached)
    }

    @Test
    fun mainViewModelCancelsDirectIpJobOnTunnelStartAndOnCleared() {
        val probeStarted = CountDownLatch(1)
        val probeCancelled = CountDownLatch(1)
        SpeedtestManager.probeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                probeStarted.countDown()
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (System.nanoTime() < deadline) {
                    if (chain.call().isCanceled()) {
                        probeCancelled.countDown()
                        throw IOException("canceled")
                    }
                    try {
                        Thread.sleep(20)
                    } catch (_: InterruptedException) {
                        probeCancelled.countDown()
                        throw IOException("interrupted")
                    }
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"ip":"198.51.100.77","country_code":"US"}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val viewModel = MainViewModel(app)
        try {
            assertFalse(viewModel.isRunning.value)
            viewModel.fetchCurrentIp()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Direct IP probe should start while disconnected", probeStarted.await(3, TimeUnit.SECONDS))

            val directJobField = MainViewModel::class.java.getDeclaredField("directIpJob").apply { isAccessible = true }
            val pendingJobField = MainViewModel::class.java.getDeclaredField("pendingIpRefreshJob").apply { isAccessible = true }
            val directJob = directJobField.get(viewModel) as? Job
            assertNotNull("directIpJob should be active while probing", directJob)
            assertTrue("directIpJob should be active before tunnel start", directJob!!.isActive)

            // Transition tunnel to running via MSG_STATE_START_SUCCESS.
            sendActivityEvent(AppConfig.MSG_STATE_START_SUCCESS)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertTrue("ViewModel must reflect running state", viewModel.isRunning.value)
            assertTrue("directIpJob must be cancelled on tunnel start", directJob.isCancelled)
            assertTrue("In-flight OkHttp direct probe call must be cancelled", probeCancelled.await(3, TimeUnit.SECONDS))
            assertEquals("Direct IP must not leak into running state", "", viewModel.ipResultText.value)

            // Transition tunnel to stopped -> schedules pendingIpRefreshJob (500ms delay), then onCleared cancels it.
            sendActivityEvent(AppConfig.MSG_STATE_STOP_SUCCESS)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse(viewModel.isRunning.value)
            val pendingJob = pendingJobField.get(viewModel) as? Job
            assertNotNull("Stop transition should schedule direct probe refresh", pendingJob)
            assertTrue("pendingIpRefreshJob should be active before onCleared", pendingJob!!.isActive)

            val onClearedMethod = MainViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }
            onClearedMethod.invoke(viewModel)
            assertTrue("pendingIpRefreshJob must be cancelled in onCleared", pendingJob.isCancelled)
        } finally {
            runCatching {
                MainViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(viewModel)
            }
        }
    }

    @Test
    fun mainViewModelSuppressesMeasureIpRetrySpamDuringExitIpSnapshotBackoff() {
        SpeedtestManager.probeClient = OkHttpClient.Builder()
            .addInterceptor { _ -> throw ConnectException("offline test stub") }
            .build()
        val measureIpCount = AtomicInteger(0)
        val serviceReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.getIntExtra("key", 0) == AppConfig.MSG_MEASURE_IP) {
                    measureIpCount.incrementAndGet()
                }
            }
        }
        ContextCompat.registerReceiver(
            app,
            serviceReceiver,
            IntentFilter(AppConfig.BROADCAST_ACTION_SERVICE),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        val viewModel = MainViewModel(app)
        try {
            // Put ExitIpSnapshot into its 15s backoff window.
            runBlocking {
                assertEquals(ExitIpSnapshot.Outcome.Failed, ExitIpSnapshot.getOutcome { null })
            }
            assertTrue(ExitIpSnapshot.isBackoffActive())

            // Move ViewModel to running state and trigger fetchCurrentIp().
            sendActivityEvent(AppConfig.MSG_STATE_RUNNING)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(viewModel.isRunning.value)

            viewModel.fetchCurrentIp()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            // Advance 12 seconds in 3s increments — still inside the 15s backoff window.
            repeat(4) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
            }
            assertEquals(
                "MainViewModel must not spam MSG_MEASURE_IP during ExitIpSnapshot backoff",
                0,
                measureIpCount.get(),
            )

            // Advance 4 more seconds (total 16s > 15s backoff) -> backoff expires and one probe fires.
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
            assertEquals(
                "MainViewModel should send one MSG_MEASURE_IP once backoff expires",
                1,
                measureIpCount.get(),
            )

            // Stop tunnel -> cancels pending tunnel retry job so no further MSG_MEASURE_IP broadcasts fire.
            sendActivityEvent(AppConfig.MSG_STATE_STOP_SUCCESS)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse(viewModel.isRunning.value)
            val countAfterStop = measureIpCount.get()
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
            assertEquals(
                "Stopping the tunnel must cancel pending tunnel IP retries",
                countAfterStop,
                measureIpCount.get(),
            )
        } finally {
            runCatching {
                MainViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(viewModel)
            }
            runCatching { app.unregisterReceiver(serviceReceiver) }
        }
    }

    private fun sendActivityEvent(key: Int) {
        val intent = Intent(AppConfig.BROADCAST_ACTION_ACTIVITY).apply {
            setPackage(app.packageName)
            putExtra("key", key)
        }
        app.sendBroadcast(intent)
    }
}
