package com.mikubox.mihomo

import android.app.ActivityManager
import android.app.Application
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import androidx.appcompat.app.AppCompatDelegate
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.Data
import androidx.work.DefaultWorkerFactory
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.ProgressUpdater
import androidx.work.WorkerParameters
import androidx.work.impl.utils.taskexecutor.SerialExecutor
import androidx.work.impl.utils.taskexecutor.TaskExecutor
import com.google.common.util.concurrent.Futures
import com.miku.ray.AngApplication
import com.miku.ray.AppConfig
import com.miku.ray.MikuCoreBridge
import com.miku.ray.MikuDiagnostics
import com.miku.ray.MikuProfiles
import com.miku.ray.MikuRouting
import com.miku.ray.MikuSettings
import com.miku.ray.R
import com.miku.ray.dto.CountryCodeTestMessage
import com.miku.ray.dto.GitHubRelease
import com.miku.ray.dto.ReleaseVersionFile
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.dto.entities.SubscriptionItem
import com.miku.ray.dto.entities.WebDavConfig
import com.miku.ray.enums.EConfigType
import com.miku.ray.enums.NotificationChannelType
import com.miku.ray.fmt.ShadowsocksFmt
import com.miku.ray.handler.ExitIpSnapshot
import com.miku.ray.handler.MikuRayGroupFileManager
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.SettingsManager
import com.miku.ray.handler.SpeedtestManager
import com.miku.ray.handler.TrafficController
import com.miku.ray.handler.UpdateCheckerManager
import com.miku.ray.handler.WebDavManager
import com.miku.ray.helper.NotificationHelper
import com.miku.ray.service.CoreTestService
import com.miku.ray.service.CountryCodeTestService
import com.miku.ray.ui.server.ConfigDocument
import com.miku.ray.ui.server.VisualConfigEditor
import com.miku.ray.util.JsonUtil
import com.miku.ray.util.MessageUtil
import com.miku.ray.util.MikuRayFileCrypto
import com.mikubox.mihomo.core.DnsOverrides
import com.mikubox.mihomo.core.MihomoCore
import com.mikubox.mihomo.core.RoutingMode
import com.mikubox.mihomo.core.MihomoCoreSettings
import com.mikubox.mihomo.core.MikuRayBridgeContext
import com.mikubox.mihomo.core.MikuRayProfileSync
import com.mikubox.mihomo.core.MikuRayRoutingMode
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.mikubox.mihomo.profile.MihomoTrafficStore
import com.mikubox.mihomo.profile.MihomoSubscriptionDecoder
import com.mikubox.mihomo.profile.MihomoSubscriptionUpdater
import com.mikubox.mihomo.service.MikuVpnService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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
import org.robolectric.shadows.ShadowDialog
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ConnectException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [31],
    application = TestAngApplication::class,
    shadows = [Round4ShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.round5_core_services"],
)
class Round5CoreServicesTest {

    private lateinit var context: Application
    private var previousApp: AngApplication? = null
    private lateinit var previousProbeClient: OkHttpClient
    private lateinit var originalSelectProxyFn: (String, String) -> Boolean
    private lateinit var originalSetModeFn: (String) -> Boolean
    private lateinit var originalSelectGlobalExitFn: (String) -> Boolean
    private var previousRoutingImpl: MikuRouting.Impl? = null
    private var previousDiagnosticsImpl: MikuDiagnostics.Impl? = null
    private var previousProfilesImpl: MikuProfiles.Impl? = null
    private var previousSettingsImpl: MikuSettings.Impl? = null
    private val releaseBodies = java.util.concurrent.atomic.AtomicReference("{}")

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        previousApp = runCatching { AngApplication.application }.getOrNull()
        previousProbeClient = SpeedtestManager.probeClient
        originalSelectProxyFn = MikuRayRoutingMode.selectProxyFn
        originalSetModeFn = MikuRayRoutingMode.setModeFn
        originalSelectGlobalExitFn = MikuRayRoutingMode.selectGlobalExitFn
        previousRoutingImpl = MikuRouting.impl
        previousDiagnosticsImpl = MikuDiagnostics.impl
        previousProfilesImpl = MikuProfiles.impl
        previousSettingsImpl = MikuSettings.impl

        Round4ShadowMmkv.reset()
        clearPrefs()
        ShadowDialog.reset()
        MikuRayBridgeContext.attach(context)
        MikuCoreBridge.install(StoppedBridge)
        MikuRouting.impl = MikuRayRoutingMode
        MikuDiagnostics.impl = null
        MikuSettings.impl = null
        MikuRayRoutingMode.onStopped()
        ExitIpSnapshot.invalidate()
        shadowOf(context).clearBroadcastIntents()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        previousApp?.let { AngApplication.application = it }
        SpeedtestManager.probeClient = previousProbeClient
        MikuRayRoutingMode.selectProxyFn = originalSelectProxyFn
        MikuRayRoutingMode.setModeFn = originalSetModeFn
        MikuRayRoutingMode.selectGlobalExitFn = originalSelectGlobalExitFn
        MikuRayRoutingMode.onStopped()
        MikuCoreBridge.install(StoppedBridge)
        MikuRouting.impl = previousRoutingImpl
        MikuDiagnostics.impl = previousDiagnosticsImpl
        previousProfilesImpl?.let(MikuProfiles::install)
        MikuSettings.impl = previousSettingsImpl
        ExitIpSnapshot.invalidate()
        NotificationHelper.cancel(NotificationChannelType.CORE_TEST, context)
        NotificationHelper.cancel(NotificationChannelType.COUNTRY_CODE_TEST, context)
        ShadowDialog.reset()
        Round4ShadowMmkv.reset()
        clearPrefs()
        shadowOf(context).clearBroadcastIntents()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun clearPrefs() {
        listOf(
            "mihomo_profiles",
            "mihomo_core_settings",
            "mihomo_vpn_settings",
            "mihomo_traffic",
            "mihomo_routing_choices",
            "miku_core_overrides",
            "miku_dns_overrides",
            "miku_dns_settings",
            "miku_android_routes",
        ).forEach { name ->
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }


    // ── P-01 & P-06 ────────────────────────────────────────────────────────

    @Test
    @Config(
        sdk = [31],
        application = Application::class,
        shadows = [Round4ShadowMmkv::class],
        // Dedicated sandbox: WorkManager's initialization state is process-global
        // static state and must not leak in from other test sandboxes.
        instrumentedPackages = ["com.mikubox.mihomo.test.round5_process_identity"],
    )
    fun p01AndP06_workManagerUsesMainProcessAndMikuAppSkipsMainInitInProbeProcesses() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        try {
            p01AndP06Body()
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        }
    }

    private fun p01AndP06Body() {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        // Process identity must not depend on the ActivityManager process list:
        // an empty list is exactly the fail-open path the old detector had.
        shadowOf(am).setProcesses(emptyList())
        Round4ShadowMmkv.reset()
        clearPrefs()
        MmkvManager.encodeSettings(AppConfig.PREF_UI_MODE_NIGHT, "2")
        fun boot(processName: String): MikuApp {
            ShadowApplication.setProcessName(processName)
            preloadRobolectricSqlite()
            return (android.app.Instrumentation.newApplication(MikuApp::class.java, context) as MikuApp).also { app ->
                app.onCreate()
            }
        }

        // Unknown secondary process name: fail closed, no main-process init.
        boot("${context.packageName}:bg")
        assertFalse("Unknown process must not be treated as main", com.miku.ray.handler.AppProcessIdentity.isMainProcess(context))
        assertFalse("WorkManager must not be initialized in unknown process", WorkManager.isInitialized())
        assertNull("SettingsManager.initApp must not run in unknown process", MmkvManager.decodeSettingsString(AppConfig.PREF_MODE))
        assertFalse("Main-process seeding must not run in unknown process", MmkvManager.decodeSettingsBool("category_style_seeded", false))
        assertNotEquals(
            "Night mode must not be applied in unknown process",
            AppCompatDelegate.MODE_NIGHT_YES,
            AppCompatDelegate.getDefaultNightMode(),
        )
        assertNotNull("Process-level seam wiring still runs", MikuSettings.impl)

        // Unresolved/empty process name: also fail closed.
        ShadowApplication.setProcessName("")
        assertFalse("Empty process name must fail closed", com.miku.ray.handler.AppProcessIdentity.isMainProcess(context))
        ShadowApplication.setProcessName(context.packageName)

        // Probe processes: process-level seams only, no WorkManager/settings/seeding.
        for (probeName in listOf(":probe_delay", ":probe_country")) {
            boot("${context.packageName}$probeName")
            assertTrue("Expected probe detection for $probeName", com.mikubox.mihomo.core.NativeProfileProbe.isProbeProcess(context))
            assertFalse("WorkManager must not be initialized in $probeName", WorkManager.isInitialized())
            assertNull("SettingsManager.initApp must not run in $probeName", MmkvManager.decodeSettingsString(AppConfig.PREF_MODE))
            assertFalse("Main-process seeding must not run in $probeName", MmkvManager.decodeSettingsBool("category_style_seeded", false))
            assertFalse("Main-process subscription seeding must not run in $probeName", MmkvManager.decodeSettingsBool("traffic_line_seeded", false))
            assertNotEquals(
                "Night mode must not be applied in $probeName",
                AppCompatDelegate.MODE_NIGHT_YES,
                AppCompatDelegate.getDefaultNightMode(),
            )
            assertNotNull("Process-level seam wiring still runs in $probeName", MikuSettings.impl)
            assertEquals(MikuRouting.impl, MikuRayRoutingMode)
        }

        // Main process: full main-process initialization runs.
        boot(context.packageName)
        assertTrue("Main process must be identified as main", com.miku.ray.handler.AppProcessIdentity.isMainProcess(context))
        assertTrue("WorkManager must be initialized in main process", WorkManager.isInitialized())
        assertEquals("SettingsManager.initApp must run in main process", AppConfig.VPN, MmkvManager.decodeSettingsString(AppConfig.PREF_MODE))
        assertTrue("Main-process seeding must run in main process", MmkvManager.decodeSettingsBool("category_style_seeded", false))
        assertTrue("Traffic-line seeding must run in main process", MmkvManager.decodeSettingsBool("traffic_line_seeded", false))
        assertEquals(
            "Night mode must be applied in main process",
            AppCompatDelegate.MODE_NIGHT_YES,
            AppCompatDelegate.getDefaultNightMode(),
        )
        val wmConfig = runCatching { WorkManager.getInstance(context).configuration }.getOrNull()
        assertNotNull("WorkManager configuration must be readable after main init", wmConfig)
        assertNull("WorkManager defaultProcessName must not target nonexistent :bg process", wmConfig?.defaultProcessName)
        awaitWorkManagerStartup(context)
    }

    @Test
    fun staleDragCannotOverwriteSyncedProfile() {
        val group = com.mikubox.mihomo.profile.ProfileGroups.create(context, "Drag").id
        val a = MihomoProfileStore.create(context, "A", "rules: []", group)
        val b = MihomoProfileStore.create(context, "B", "rules: []", group)
        MikuRayProfileSync.sync(context)
        val model = com.miku.ray.ui.main.MainViewModel(context)
        val rows = model.serversForGroup(group)
        val before = rows.value.map { it.guid }
        assertEquals(setOf(a.id, b.id), before.toSet())
        val c = MihomoProfileStore.create(context, "C", "rules: []", group)
        val sync = java.util.concurrent.FutureTask { MikuRayProfileSync.sync(context) }
        val writer = Thread(sync)
        // The view model has read the index when it compares the adapter snapshot.
        val visible = object : AbstractList<String>() {
            override val size = before.size
            override fun get(index: Int): String {
                if (writer.state == Thread.State.NEW) writer.start()
                sync.get(5, TimeUnit.SECONDS)
                return before[index]
            }
        }
        val swapped = try {
            model.swapServer(group, 0, 1, visible)
        } finally {
            writer.join(5_000)
            assertFalse(writer.isAlive)
        }
        val expected = listOf(c.id) + before
        assertEquals("C", MmkvManager.decodeServerConfig(c.id)?.remarks)
        val index = MmkvManager.decodeServerList(group)
        val displayed = rows.value.map { it.guid }
        assertEquals("swap=$swapped index=$index visible=$displayed", expected, index)
        assertFalse(swapped)
        assertEquals(expected, displayed)
        assertTrue(model.swapServer(group, 0, 1, expected))
        val reordered = listOf(before.first(), c.id, before.last())
        assertEquals(reordered, rows.value.map { it.guid })
        assertEquals(reordered, MmkvManager.decodeServerList(group))

        val target = com.mikubox.mihomo.profile.ProfileGroups.create(context, "Target").id
        MihomoProfileStore.moveToGroup(context, c.id, target)
        MikuRayProfileSync.sync(context)
        assertEquals(before, MmkvManager.decodeServerList(group))
        assertEquals(listOf(c.id), MmkvManager.decodeServerList(target))
        assertEquals(target, MmkvManager.decodeServerConfig(c.id)?.subscriptionId)
    }

    // ── P-02 ───────────────────────────────────────────────────────────────

    @Test
    fun dnsPrefixesMatchMihomo() {
        val valid = listOf(
            "10.0.0.1/8", "2001:db8::1/64", "64:ff9b::192.0.2.0/120", "::ffff:192.0.2.1/120",
            "::/0", "1:2:3:4:5:6:7:8/128", "1:2:3:4:5:6:192.0.2.1/128", "255.255.255.255/32",
        )
        val invalid = listOf(
            "10.0.0.0/+8", "10.0.0.0/08", "10.0.0.0/-0", "::/129", "example.org/8",
            "::ffff:192.0.02.1/120", "1::2::3/64", "1:2:3:4:5:6:7:192.0.2.1/128",
            "::ffff:256.0.0.1/128", "::/064", "1:2:3:4:5:6:7::8/128", "fe80::1%eth0/64",
        )
        val mixed = (valid.take(2) + invalid + valid.drop(2)).joinToString(", ")
        DnsOverrides.setFallbackIpCidr(context, mixed)
        val actual = DnsOverrides.json(context).getJSONObject("fallback-filter").getJSONArray("ipcidr")
        assertEquals(valid, (0 until actual.length()).map { actual.getString(it) })
        assertTrue(DnsOverrides.isValidDnsCidrList(valid.joinToString(" ")))
        assertFalse(DnsOverrides.isValidDnsCidrList(mixed))
        invalid.forEach { assertFalse(it, DnsOverrides.isValidDnsCidrList(it)) }
    }

    @Test
    fun p02_dnsOverridesSerializesFallbackIpCidrWithVpnRoutesDelimiters() {
        val expected = listOf("192.168.0.0/16", "10.0.0.0/8")
        for (raw in listOf(
            "192.168.0.0/16 10.0.0.0/8",
            "192.168.0.0/16\t10.0.0.0/8",
            "192.168.0.0/16,\n  10.0.0.0/8",
        )) {
            DnsOverrides.setFallbackIpCidr(context, raw)
            val arr = DnsOverrides.json(context).getJSONObject("fallback-filter").getJSONArray("ipcidr")
            val actual = (0 until arr.length()).map { arr.getString(it) }
            assertEquals("Failed for raw=$raw", expected, actual)
        }

        // A DNS CIDR with host bits set is accepted by mihomo (Go netip.ParsePrefix accepts it);
        // it must not be rejected by Android VPN route canonicalisation rules.
        DnsOverrides.setFallbackIpCidr(context, "198.18.0.1/15")
        val hostBitsArr = DnsOverrides.json(context).getJSONObject("fallback-filter").getJSONArray("ipcidr")
        assertEquals(listOf("198.18.0.1/15"), (0 until hostBitsArr.length()).map { hostBitsArr.getString(it) })

        // One invalid token must not erase valid siblings in the same list.
        DnsOverrides.setFallbackIpCidr(context, "192.168.0.0/16, not-a-cidr, 10.0.0.0/8")
        val mixedArr = DnsOverrides.json(context).getJSONObject("fallback-filter").getJSONArray("ipcidr")
        assertEquals(listOf("192.168.0.0/16", "10.0.0.0/8"), (0 until mixedArr.length()).map { mixedArr.getString(it) })

        // A fully invalid list contributes no ipcidr key, and with no other fallback
        // fields set the fallback-filter object is omitted entirely.
        DnsOverrides.setFallbackIpCidr(context, "192.168.0.1/33")
        assertFalse(
            "Invalid CIDR must be omitted from dns.fallback-filter",
            DnsOverrides.json(context).has("fallback-filter"),
        )
    }

    // ── P-03 & P-07 ────────────────────────────────────────────────────────

    @Test
    fun p03_routingModeAppliesWritesDuringConnectRaceAndIgnoresSupersededOnStarted() {
        val yaml = """
            proxies:
              - {name: Tokyo, type: socks5, server: 127.0.0.1, port: 1080}
              - {name: Osaka, type: socks5, server: 127.0.0.1, port: 1080}
            proxy-groups:
              - {name: Auto, type: url-test, proxies: [Tokyo, Osaka]}
        """.trimIndent()
        val profile = MihomoProfileStore.create(context, "Race", yaml)
        MihomoProfileStore.select(context, profile.id)

        val modeCalls = CopyOnWriteArrayList<String>()
        val exitCalls = CopyOnWriteArrayList<String>()
        val groupCalls = CopyOnWriteArrayList<Pair<String, String>>()
        val proxies = mapOf(
            "GLOBAL" to MihomoCore.Proxy("GLOBAL", "Selector", "Tokyo", listOf("Tokyo", "Osaka", "Auto"), 0, true),
            "Auto" to MihomoCore.Proxy("Auto", "URLTest", "Tokyo", listOf("Tokyo", "Osaka"), 0, true),
            "Tokyo" to MihomoCore.Proxy("Tokyo", "Shadowsocks", null, emptyList(), 12, true),
            "Osaka" to MihomoCore.Proxy("Osaka", "Shadowsocks", null, emptyList(), 15, true),
        )
        val originalProxiesProvider = RoutingMode.proxiesProvider
        val originalModeProxies = MikuRayRoutingMode.proxiesProvider
        val originalGroupOrder = MikuRayRoutingMode.groupOrderProvider
        RoutingMode.proxiesProvider = { proxies }
        MikuRayRoutingMode.proxiesProvider = { proxies }
        MikuRayRoutingMode.groupOrderProvider = { listOf("Auto") }
        MikuRayRoutingMode.setModeFn = { m -> modeCalls.add(m); true }
        MikuRayRoutingMode.selectGlobalExitFn = { e -> exitCalls.add(e); true }
        MikuRayRoutingMode.selectProxyFn = { g, m -> groupCalls.add(g to m); true }
        MikuCoreBridge.install(RunningBridge)
        val startCoreFn = com.mikubox.mihomo.service.CoreServiceRuntime.startCore
        val attachTunFn = com.mikubox.mihomo.service.CoreServiceRuntime.attachTun
        val stopCoreFn = com.mikubox.mihomo.service.CoreServiceRuntime.stopCore
        val resetDeltaFn = com.mikubox.mihomo.service.CoreServiceRuntime.resetTrafficDelta
        val trafficFn = com.mikubox.mihomo.service.CoreServiceRuntime.traffic
        val dnsFn = com.mikubox.mihomo.core.AndroidNetworkBridge.updateSystemDnsFn
        val oldTrafficProvider = MihomoTrafficStore.trafficProvider
        val oldProxyTrafficProvider = MihomoTrafficStore.proxyTrafficProvider
        val oldProbeClient = SpeedtestManager.probeClient
        val service = Robolectric.buildService(MikuVpnService::class.java).create().get()
        val stopIntent = Intent(context, MikuVpnService::class.java)
            .setAction(MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_STOP))
        val startIntent = Intent(context, MikuVpnService::class.java)
            .setAction(MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_START))
        try {
            com.mikubox.mihomo.core.AndroidNetworkBridge.updateSystemDnsFn = {}
            com.mikubox.mihomo.service.CoreServiceRuntime.startCore = { _, _, _, _, _, _ -> Result.success(Unit) }
            com.mikubox.mihomo.service.CoreServiceRuntime.attachTun = { Result.success(Unit) }
            com.mikubox.mihomo.service.CoreServiceRuntime.stopCore = {}
            com.mikubox.mihomo.service.CoreServiceRuntime.resetTrafficDelta = {}
            com.mikubox.mihomo.service.CoreServiceRuntime.traffic = { MihomoCore.Traffic(0, 0, 0, 0, 0, 0) }
            MihomoTrafficStore.trafficProvider = { MihomoCore.Traffic(0, 0, 0, 0, 0, 0) }
            MihomoTrafficStore.proxyTrafficProvider = { emptyMap() }
            SpeedtestManager.probeClient = OkHttpClient.Builder().addInterceptor { throw ConnectException("offline") }.build()
            service.alertBoolPref = { _, d -> d }
            service.connectionSoundHandler = { _, _ -> }
            service.tunnelEstablisher = { 42 }
            service.tunnelCloser = {}
            service.routeReadinessFactory = { immediateRouteReadyHandle() }
            MihomoCoreSettings.setMode(context, MihomoCoreSettings.ProxyMode.RULE)

            // Superseded start: hold the routing state lock inside a public mode
            // call while MikuVpnService's start reaches its onStarted, then cancel by
            // incrementing the service generation (ACTION_STOP) before the lock frees.
            val lockEntered = CountDownLatch(1)
            val lockRelease = CountDownLatch(1)
            val blockerMode = java.util.concurrent.atomic.AtomicBoolean(true)
            MikuRayRoutingMode.setModeFn = { m ->
                if (blockerMode.get()) {
                    lockEntered.countDown()
                    check(lockRelease.await(5, TimeUnit.SECONDS))
                }
                modeCalls.add(m)
                true
            }
            val blocker = Thread { MikuRayRoutingMode.mode("rule") }
            blocker.start()
            assertTrue("Blocker must hold the routing state lock", lockEntered.await(5, TimeUnit.SECONDS))
            lateinit var startupThread: Thread
            val coreStarted = CountDownLatch(1)
            com.mikubox.mihomo.service.CoreServiceRuntime.startCore = { _, _, _, _, _, _ ->
                startupThread = Thread.currentThread()
                coreStarted.countDown()
                Result.success(Unit)
            }
            assertEquals(android.app.Service.START_NOT_STICKY, service.onStartCommand(startIntent, 0, 1))
            assertTrue("Start must reach core start", coreStarted.await(5, TimeUnit.SECONDS))
            // Let the start task move from the core-start return into onStarted, where
            // it blocks on the routing state lock held by the blocker.
            fun awaitRoutingContention(thread: Thread) {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                while (thread.state != Thread.State.BLOCKED) {
                    check(System.nanoTime() < deadline) { "Service command did not reach routing contention" }
                    Thread.sleep(1)
                }
            }
            awaitRoutingContention(startupThread)
            // Stop from another thread: stopCore bumps the service generation before
            // it blocks on the routing state lock, so the start becomes superseded
            // before it can enter onStarted.
            val stopThread = Thread { service.onStartCommand(stopIntent, 0, 2) }
            stopThread.start()
            awaitRoutingContention(stopThread)
            lockRelease.countDown()
            blocker.join(5_000)
            stopThread.join(5_000)
            blockerMode.set(false)
            com.mikubox.mihomo.service.CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull("Superseded start must not publish activeProfileId", MikuRayRoutingMode.activeProfileId())
            // The blocker itself applied "rule" while holding the lock; the superseded
            // service start added nothing on top of that.
            assertEquals("Superseded start must not apply the stored mode", listOf("rule"), modeCalls)
            modeCalls.clear()

            // Normal live start: MikuVpnService publishes the active profile through
            // MikuRayRoutingMode.onStarted and public routing writes apply live.
            MikuRayRoutingMode.selectGlobalExitFn = { e -> exitCalls.add(e); true }
            service.onStartCommand(startIntent, 0, 3)
            com.mikubox.mihomo.service.CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(profile.id, MikuRayRoutingMode.activeProfileId())
            assertEquals("The live start must apply the stored mode", listOf("rule"), modeCalls)
            assertTrue(MikuRayRoutingMode.mode("global"))
            assertTrue(MikuRayRoutingMode.exit("Tokyo"))
            assertTrue(MikuRayRoutingMode.selectGroupMember("Auto", "Osaka", profile.id))
            assertEquals(listOf("rule", "global"), modeCalls)
            assertEquals(listOf("Tokyo"), exitCalls)
            assertTrue("group selection must reach the live core: $groupCalls", groupCalls.contains("Auto" to "Osaka"))

            // Concurrent mode() during onStarted() must wait for stateLock and then apply live.
            val inOnStarted = CountDownLatch(1)
            val releaseOnStarted = CountDownLatch(1)
            val secondModeCalls = CopyOnWriteArrayList<String>()
            MikuRayRoutingMode.setModeFn = { m ->
                secondModeCalls.add(m)
                if (m == "rule") {
                    inOnStarted.countDown()
                    check(releaseOnStarted.await(5, TimeUnit.SECONDS))
                }
                true
            }
            MihomoCoreSettings.setMode(context, MihomoCoreSettings.ProxyMode.RULE)
            service.onStartCommand(stopIntent, 0, 4)
            com.mikubox.mihomo.service.CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            service.onStartCommand(startIntent, 0, 5)
            assertTrue(inOnStarted.await(5, TimeUnit.SECONDS))
            val modeFinished = CountDownLatch(1)
            val writer = Thread {
                assertTrue(MikuRayRoutingMode.mode("direct"))
                modeFinished.countDown()
            }
            writer.start()
            assertFalse("mode() must serialize behind onStarted()", modeFinished.await(150, TimeUnit.MILLISECONDS))
            releaseOnStarted.countDown()
            assertTrue(modeFinished.await(5, TimeUnit.SECONDS))
            com.mikubox.mihomo.service.CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(listOf("rule", "direct"), secondModeCalls)

            // After onStopped() with the core stopped, mode() persists without calling live core.
            MikuCoreBridge.install(StoppedBridge)
            MikuRayRoutingMode.onStopped()
            secondModeCalls.clear()
            assertTrue(MikuRayRoutingMode.mode("global"))
            assertTrue(secondModeCalls.isEmpty())
        } finally {
            com.mikubox.mihomo.service.CoreServiceRuntime.startCore = startCoreFn
            com.mikubox.mihomo.service.CoreServiceRuntime.attachTun = attachTunFn
            com.mikubox.mihomo.service.CoreServiceRuntime.stopCore = stopCoreFn
            com.mikubox.mihomo.service.CoreServiceRuntime.resetTrafficDelta = resetDeltaFn
            com.mikubox.mihomo.service.CoreServiceRuntime.traffic = trafficFn
            com.mikubox.mihomo.core.AndroidNetworkBridge.updateSystemDnsFn = dnsFn
            MihomoTrafficStore.trafficProvider = oldTrafficProvider
            MihomoTrafficStore.proxyTrafficProvider = oldProxyTrafficProvider
            SpeedtestManager.probeClient = oldProbeClient
            RoutingMode.proxiesProvider = originalProxiesProvider
            MikuRayRoutingMode.proxiesProvider = originalModeProxies
            MikuRayRoutingMode.groupOrderProvider = originalGroupOrder
            runCatching {
                service.onStartCommand(stopIntent, 0, 99)
                com.mikubox.mihomo.service.CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).idle()
            }
            TrafficController.stop()
        }
    }

    // ── P-04, N-05 (service side), N-11 ────────────────────────────────────

    @Test
    fun p07_routingModeCacheStoresSha256HashAndInvalidatesLegacyRawConfig() {
        val yaml = """
            proxies:
              - {name: LocalNode, type: socks5, server: 127.0.0.1, port: 1080}
        """.trimIndent()
        val profile = MihomoProfileStore.create(context, "Cache", yaml)
        MihomoProfileStore.select(context, profile.id)
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val liveProxies = java.util.concurrent.atomic.AtomicReference(
            mapOf(
                "GLOBAL" to MihomoCore.Proxy("GLOBAL", "Selector", "ProviderNode", listOf("ProviderNode", "LocalNode"), 0, true),
                "ProviderNode" to MihomoCore.Proxy("ProviderNode", "Shadowsocks", null, emptyList(), 20, true),
            ),
        )
        val originalRoutingProxies = RoutingMode.proxiesProvider
        RoutingMode.proxiesProvider = { liveProxies.get() }
        MikuRayRoutingMode.proxiesProvider = { liveProxies.get() }
        MikuCoreBridge.install(object : MikuCoreBridge.Impl by RunningBridge {
            override fun isRunning(): Boolean = running.get()
        })
        try {
            MikuRayRoutingMode.onStarted(context, profile.id)
            // Populate the cache through the public live state() path.
            val liveState = MikuRayRoutingMode.state()
            assertEquals(listOf("ProviderNode"), liveState.options.map { it.name })

            val prefs = context.getSharedPreferences("mihomo_routing_choices", Context.MODE_PRIVATE)
            val persisted = prefs.all.values.joinToString()
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(yaml.toByteArray()).joinToString("") { "%02x".format(it) }
            assertTrue(persisted.contains(digest))
            assertFalse(persisted.contains("LocalNode"))

            // Go offline: state() serves the provider option discovered for this config.
            running.set(false)
            val offlineState = MikuRayRoutingMode.state()
            assertEquals(listOf("ProviderNode"), offlineState.options.map { it.name })

            // Changing the profile config invalidates the old hash so provider-only cached exits disappear.
            MihomoProfileStore.update(context, profile.id) { current ->
                current.copy(config = yaml + "\n# changed\n")
            }
            val changedState = MikuRayRoutingMode.state()
            assertFalse(
                "Provider-only cached exit must disappear after profile config changes: ${changedState.options}",
                changedState.options.any { it.name == "ProviderNode" },
            )
            assertTrue(changedState.options.any { it.name == "LocalNode" })

            // Legacy entry with raw "config" and no "configHash" must be cleanly invalidated.
            prefs.edit()
                .putString(
                    "cache:${profile.id}",
                    JSONObject()
                        .put("config", yaml)
                        .put("options", JSONArray().put(JSONObject().put("name", "LegacyNode").put("group", false)))
                        .toString(),
                )
                .commit()
            val afterLegacy = MikuRayRoutingMode.state()
            assertFalse(afterLegacy.options.any { it.name == "LegacyNode" })
            assertTrue(afterLegacy.options.any { it.name == "LocalNode" })
        } finally {
            RoutingMode.proxiesProvider = originalRoutingProxies
            MikuRayRoutingMode.proxiesProvider = { MihomoCore.proxies() }
        }
    }

    @Test
    fun p04N05N11_probeServicesUseDistinctNotificationIdsIgnoreStaleCancelAndGuardOnDestroy() {
        assertNotEquals(
            NotificationChannelType.CORE_TEST.notificationId,
            NotificationChannelType.COUNTRY_CODE_TEST.notificationId,
        )
        assertNotEquals(
            NotificationChannelType.SUBSCRIPTION_UPDATE.notificationId,
            NotificationChannelType.COUNTRY_CODE_TEST.notificationId,
        )
        assertNotEquals(
            NotificationChannelType.CORE_TEST.channelId,
            NotificationChannelType.COUNTRY_CODE_TEST.channelId,
        )

        val coreController = Robolectric.buildService(CoreTestService::class.java).create()
        val coreController2 = Robolectric.buildService(CoreTestService::class.java).create()
        val countryController = Robolectric.buildService(CountryCodeTestService::class.java).create()
        val countryController2 = Robolectric.buildService(CountryCodeTestService::class.java).create()
        val enteredProbe = CountDownLatch(1)
        val releaseProbe = CountDownLatch(1)
        var detachThrows = false
        MikuProfiles.install(object : MikuProfiles.Impl {
            override fun list(): List<MikuProfiles.Profile> = emptyList()
            override fun routingEnabled(id: String): Boolean = true
            override fun disabledPolicies(id: String): Set<String> = emptySet()
            override fun setRoutingEnabled(id: String, enabled: Boolean) = Unit
            override fun setPolicyEnabled(id: String, policy: String, enabled: Boolean) = Unit
            override fun groups(): List<MikuProfiles.Group> = emptyList()
            override fun createGroup(name: String): MikuProfiles.Group = MikuProfiles.Group("g", name)
            override fun deleteGroup(id: String) = Unit
            override fun moveToGroup(id: String, groupId: String) = Unit
            override fun get(id: String): MikuProfiles.Profile? = when (id) {
                "cc-1" -> MikuProfiles.Profile("cc-1", "N1", "mode: rule\nrules:\n  - MATCH,DIRECT\n")
                "core-1" -> MikuProfiles.Profile("core-1", "C1", "mode: rule\nrules:\n  - MATCH,DIRECT\n")
                else -> null
            }
            override fun save(id: String?, name: String, content: String): String = id ?: "p"
            override fun saveShareLink(id: String?, name: String, shareLink: String, groupId: String?): String = id ?: "p"
            override fun importContent(content: String, groupId: String): Pair<Int, Int> = 0 to 0
            override fun remove(id: String) = Unit
            override fun select(id: String) = Unit
            override fun sync() = Unit
            override fun exportBackup(): String = "{}"
            override fun validateBackup(content: String) = Unit
            override fun restoreBackup(content: String) = Unit
        })
        MikuDiagnostics.impl = object : MikuDiagnostics.Impl {
            override fun delay(config: String, url: String): Long = -1L
            override fun tcp(config: String): Long = -1L
            override fun country(config: String): String? {
                enteredProbe.countDown()
                releaseProbe.await(5, TimeUnit.SECONDS)
                return "US"
            }

            override fun detach(service: Service) {
                if (detachThrows) throw IllegalStateException("detach boom")
            }
        }
        try {
            val coreService = coreController.get()
            coreService.onStartCommand(null, 0, 1)
            assertEquals(
                NotificationChannelType.CORE_TEST.notificationId,
                shadowOf(coreService).lastForegroundNotificationId,
            )

            // Seed one node so both probe services can start an active batch.
            MmkvManager.encodeSubscription("core-sub", SubscriptionItem(remarks = "Core"))
            MmkvManager.encodeServerConfig("core-1", ProfileItem(
                configType = EConfigType.SHADOWSOCKS,
                remarks = "core-1",
                subscriptionId = "core-sub",
            ))
            val coreBatchEntered = CountDownLatch(1)
            val coreBatchRelease = CountDownLatch(1)
            val originalDiagnostics = MikuDiagnostics.impl
            MikuDiagnostics.impl = object : MikuDiagnostics.Impl {
                override fun delay(config: String, url: String): Long {
                    coreBatchEntered.countDown()
                    coreBatchRelease.await(5, TimeUnit.SECONDS)
                    return 42L
                }
                override fun tcp(config: String): Long = -1L
                override fun country(config: String): String? {
                    enteredProbe.countDown()
                    releaseProbe.await(5, TimeUnit.SECONDS)
                    return "US"
                }

                override fun detach(service: Service) {
                    if (detachThrows) throw IllegalStateException("detach boom")
                }
            }
            // CoreTestService active batch: null and unknown intents must keep it
            // foregrounded and alive, and only an explicit cancel may end it.
            val coreBatch = coreController2.get()
            shadowOf(context).clearBroadcastIntents()
            coreBatch.onStartCommand(
                Intent(context, CoreTestService::class.java).putExtra(
                    "content",
                    com.miku.ray.dto.TestServiceMessage(
                        AppConfig.MSG_MEASURE_CONFIG_START,
                        testId = "core-batch",
                        subscriptionId = "core-sub",
                        serverGuids = listOf("core-1"),
                    ),
                ),
                0, 2,
            )
            assertTrue("CoreTestService worker must enter delay probe", coreBatchEntered.await(5, TimeUnit.SECONDS))
            assertEquals(
                NotificationChannelType.CORE_TEST.notificationId,
                shadowOf(coreBatch).lastForegroundNotificationId,
            )
            coreBatch.onStartCommand(null, 0, 3)
            coreBatch.onStartCommand(
                Intent(context, CoreTestService::class.java).putExtra(
                    "content",
                    com.miku.ray.dto.TestServiceMessage(9999),
                ),
                0, 4,
            )
            assertFalse("Spurious intents must not stop CoreTestService foreground", shadowOf(coreBatch).isForegroundStopped)
            assertFalse("Spurious intents must not stop CoreTestService", shadowOf(coreBatch).isStoppedBySelf)
            assertFalse(
                "Spurious intents must not emit MSG_MEASURE_CONFIG_FINISH",
                shadowOf(context).broadcastIntents.any { it.getIntExtra("key", -1) == AppConfig.MSG_MEASURE_CONFIG_FINISH },
            )
            coreBatch.onStartCommand(
                Intent(context, CoreTestService::class.java).putExtra(
                    "content",
                    com.miku.ray.dto.TestServiceMessage(AppConfig.MSG_MEASURE_CONFIG_CANCEL, testId = "core-batch"),
                ),
                0, 5,
            )
            assertTrue("Explicit cancel must stop CoreTestService foreground", shadowOf(coreBatch).isForegroundStopped)
            assertTrue("Explicit cancel must stop CoreTestService", shadowOf(coreBatch).isStoppedBySelf)
            assertTrue(
                "Explicit cancel must emit MSG_MEASURE_CONFIG_FINISH",
                shadowOf(context).broadcastIntents.any {
                    it.getIntExtra("key", -1) == AppConfig.MSG_MEASURE_CONFIG_FINISH
                },
            )
            coreBatchRelease.countDown()

            // Seed one node so CountryCodeTestService starts an active batch.
            val countryService = countryController.get()
            countryService.onStartCommand(
                Intent(context, CountryCodeTestService::class.java).putExtra(
                    "content",
                    CountryCodeTestMessage(
                        AppConfig.MSG_COUNTRY_CODE_START,
                        requestId = "batch-new",
                        serverGuids = listOf("cc-1"),
                    ),
                ),
                0,
                1,
            )
            assertTrue("CountryCodeTestService worker must enter country probe", enteredProbe.await(5, TimeUnit.SECONDS))
            assertEquals(
                NotificationChannelType.COUNTRY_CODE_TEST.notificationId,
                shadowOf(countryService).lastForegroundNotificationId,
            )

            // Stale cancel, null intent, and unknown key must NOT stop the active batch.
            shadowOf(context).clearBroadcastIntents()
            countryService.onStartCommand(
                Intent(context, CountryCodeTestService::class.java).putExtra(
                    "content",
                    CountryCodeTestMessage(AppConfig.MSG_COUNTRY_CODE_CANCEL, requestId = "batch-old"),
                ),
                0,
                2,
            )
            countryService.onStartCommand(null, 0, 3)
            countryService.onStartCommand(
                Intent(context, CountryCodeTestService::class.java).putExtra(
                    "content",
                    CountryCodeTestMessage(9999, requestId = "batch-unknown"),
                ),
                0,
                4,
            )
            assertFalse("Stale cancel / spurious intents must not stop foreground", shadowOf(countryService).isForegroundStopped)
            assertFalse("Stale cancel / spurious intents must not stop service", shadowOf(countryService).isStoppedBySelf)
            assertFalse(
                "Stale cancel must not emit MSG_COUNTRY_CODE_FINISH",
                shadowOf(context).broadcastIntents.any { it.getIntExtra("key", -1) == AppConfig.MSG_COUNTRY_CODE_FINISH },
            )

            // Matching cancel stops the active batch cleanly.
            countryService.onStartCommand(
                Intent(context, CountryCodeTestService::class.java).putExtra(
                    "content",
                    CountryCodeTestMessage(AppConfig.MSG_COUNTRY_CODE_CANCEL, requestId = "batch-new"),
                ),
                0,
                5,
            )
            assertTrue(shadowOf(countryService).isForegroundStopped)
            assertTrue(shadowOf(countryService).isStoppedBySelf)
            assertTrue(
                shadowOf(context).broadcastIntents.any {
                    it.getIntExtra("key", -1) == AppConfig.MSG_COUNTRY_CODE_FINISH &&
                        it.getStringExtra(MessageUtil.EXTRA_REQUEST_ID) == "batch-new"
                },
            )

            // Throwing detach() and duplicate onDestroy() must not schedule the
            // process kill while another instance is still alive, and destroying the
            // last live instance must schedule it.
            detachThrows = true
            val mainLooper = shadowOf(Looper.getMainLooper())
            mainLooper.idle()
            // Two CoreTestService instances are alive: destroying one twice (with a
            // throwing detach) must leave the other's kill unscheduled.
            assertThrows(IllegalStateException::class.java) { coreService.onDestroy() }
            assertThrows(IllegalStateException::class.java) { coreService.onDestroy() }
            assertTrue(
                "Kill must not be scheduled while another CoreTestService instance is alive",
                mainLooper.nextScheduledTaskTime.isZero,
            )
            detachThrows = false
            coreController2.destroy()
            assertFalse(
                "Destroying the last live CoreTestService must schedule the process kill",
                mainLooper.nextScheduledTaskTime.isZero,
            )
            // A new instance cancels the pending kill again and does not double-decrement
            // the older instance's accounting.
            val thirdCore = Robolectric.buildService(CoreTestService::class.java).create()
            assertTrue("New CoreTestService must cancel the pending kill", mainLooper.nextScheduledTaskTime.isZero)
            val thirdCoreHolder = thirdCore.get()
            thirdCore.destroy()
            mainLooper.idleFor(java.time.Duration.ofMillis(600))

            // CountryCodeTestService: the same behavior, with a kill only while a
            // diagnostics impl is installed.
            detachThrows = true
            assertThrows(IllegalStateException::class.java) { countryService.onDestroy() }
            assertThrows(IllegalStateException::class.java) { countryService.onDestroy() }
            assertTrue(
                "Kill must not be scheduled while another CountryCodeTestService instance is alive",
                mainLooper.nextScheduledTaskTime.isZero,
            )
            detachThrows = false
            countryController2.destroy()
            assertFalse(
                "Destroying the last live CountryCodeTestService must schedule the process kill",
                mainLooper.nextScheduledTaskTime.isZero,
            )
            val fourthCountry = Robolectric.buildService(CountryCodeTestService::class.java).create()
            assertTrue("New CountryCodeTestService must cancel the pending kill", mainLooper.nextScheduledTaskTime.isZero)
            val newestCountry = Robolectric.buildService(CountryCodeTestService::class.java).create()
            val olderCore = Robolectric.buildService(CoreTestService::class.java).create()
            val newestCore = Robolectric.buildService(CoreTestService::class.java).create()
            detachThrows = true
            repeat(2) { assertThrows(IllegalStateException::class.java) { newestCore.get().onDestroy() } }
            assertTrue("Duplicate destroy of newest core must leave older instance alive", mainLooper.nextScheduledTaskTime.isZero)
            detachThrows = false
            olderCore.destroy()
            assertFalse("Older core destroyed last must schedule a kill", mainLooper.nextScheduledTaskTime.isZero)
            mainLooper.runOneTask()
            assertTrue(mainLooper.nextScheduledTaskTime.isZero)
            detachThrows = true
            repeat(2) { assertThrows(IllegalStateException::class.java) { newestCountry.get().onDestroy() } }
            assertTrue("Duplicate destroy of newest country service must leave older instance alive", mainLooper.nextScheduledTaskTime.isZero)
            detachThrows = false
            fourthCountry.destroy()
            assertFalse("Older country service destroyed last must schedule a kill", mainLooper.nextScheduledTaskTime.isZero)
            mainLooper.runOneTask()
            assertTrue(mainLooper.nextScheduledTaskTime.isZero)
            MikuDiagnostics.impl = null
            Robolectric.buildService(CountryCodeTestService::class.java).create().destroy()
            mainLooper.idleFor(java.time.Duration.ofMillis(600))
            assertNotNull(thirdCoreHolder)
        } finally {
            detachThrows = false
            releaseProbe.countDown()
            MikuDiagnostics.impl = null
            runCatching { coreController2.destroy() }
            runCatching { countryController2.destroy() }
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    // ── P-05 & P-10 ────────────────────────────────────────────────────────

    @Test
    fun p05AndP10_updateWorkerSkipsProxyOnlyWhileDisconnectedAndRedactsBlockedError() {
        val secretUrl = "https://sub.example.com/api/v1/client/subscribe?token=SUPER_SECRET_TOKEN"
        val proxyOnly = MihomoProfileStore.createSubscription(
            context = context,
            name = "ProxyOnly",
            url = secretUrl,
            intervalMinutes = 60L,
            updateWhenConnectedOnly = false,
            updateThroughProxy = true,
        )
        MihomoProfileStore.update(
            context,
            proxyOnly.copy(config = "mode: rule\nrules:\n  - MATCH,DIRECT\n", updatedAtMillis = 0L),
        )

        val worker = createUpdateWorker(context)
        val result = runBlocking { worker.doWork() }
        assertEquals("Proxy-only subscription while disconnected must succeed (skip), not retry", ListenableWorker.Result.success(), result)
        val nm = context.getSystemService(NotificationManager::class.java)
        assertTrue("Ongoing update notification must not be posted when skipped", shadowOf(nm).allNotifications.isEmpty())

        val connectedOnly = MihomoProfileStore.createSubscription(
            context = context,
            name = "ConnectedOnly",
            url = secretUrl,
            intervalMinutes = 60L,
            updateWhenConnectedOnly = true,
            updateThroughProxy = false,
        )
        val err = assertThrows(MihomoSubscriptionUpdater.BlockedWhileDisconnected::class.java) {
            MihomoSubscriptionUpdater.update(context, connectedOnly)
        }
        assertTrue("Expected scheme+host in message: ${err.message}", err.message.orEmpty().contains("https://sub.example.com"))
        assertFalse("Path token must be redacted from BlockedWhileDisconnected", err.message.orEmpty().contains("SUPER_SECRET_TOKEN"))
        assertFalse("Path must be redacted from BlockedWhileDisconnected", err.message.orEmpty().contains("/api/v1/client/subscribe"))
    }

    // ── P-08 ───────────────────────────────────────────────────────────────

    @Test
    fun p08_refreshRowDetailsDeduplicatesOverlappingProbeThreads() {
        val profile = MihomoProfileStore.create(context, "Delay", "rules:\n  - MATCH,DIRECT\n")
        MihomoProfileStore.select(context, profile.id)
        MikuRayProfileSync.sync(context)
        MikuRayRoutingMode.onStarted(context, profile.id)

        val callCount = AtomicInteger(0)
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val pendingEntered = CountDownLatch(1)
        val releasePending = CountDownLatch(1)
        val laterEntered = CountDownLatch(1)
        val workers = CopyOnWriteArrayList<Thread>()
        fun joinWorkers() {
            workers.distinct().forEach {
                it.join(5_000)
                assertFalse("Delay probe must exit", it.isAlive)
            }
        }
        var routingRevision = 1L
        MikuCoreBridge.install(object : MikuCoreBridge.Impl by RunningBridge {
            override fun routingRevision(): Long = routingRevision
            override fun currentNodeDelay(testUrl: String): Long {
                workers.add(Thread.currentThread())
                return when (callCount.incrementAndGet()) {
                    1 -> {
                        firstEntered.countDown()
                        check(releaseFirst.await(10, TimeUnit.SECONDS))
                        55L
                    }
                    2 -> {
                        pendingEntered.countDown()
                        check(releasePending.await(10, TimeUnit.SECONDS))
                        66L
                    }
                    else -> {
                        laterEntered.countDown()
                        77L
                    }
                }
            }
        })
        try {
            MikuRayProfileSync.refreshRowDetails(context)
            assertTrue(firstEntered.await(5, TimeUnit.SECONDS))
            repeat(4) { MikuRayProfileSync.refreshRowDetails(context) }
            assertEquals(1, callCount.get())
            releaseFirst.countDown()
            assertTrue(pendingEntered.await(5, TimeUnit.SECONDS))
            assertEquals(55L, MmkvManager.decodeServerAffiliationInfo(profile.id)?.testDelayMillis)
            releasePending.countDown()
            joinWorkers()
            assertEquals(2, callCount.get())
            assertEquals(66L, MmkvManager.decodeServerAffiliationInfo(profile.id)?.testDelayMillis)

            MikuRayProfileSync.refreshRowDetails(context)
            assertTrue(laterEntered.await(5, TimeUnit.SECONDS))
            joinWorkers()
            assertEquals(3, callCount.get())
            assertEquals(77L, MmkvManager.decodeServerAffiliationInfo(profile.id)?.testDelayMillis)
        } finally {
            releaseFirst.countDown()
            releasePending.countDown()
            joinWorkers()
        }

        // A refresh arriving during a probe whose routing revision changed must
        // re-probe and publish the current node's delay instead of dropping it.
        val secondEntered = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        val routedCalls = AtomicInteger(0)
        MikuCoreBridge.install(object : MikuCoreBridge.Impl by RunningBridge {
            override fun routingRevision(): Long = routingRevision
            override fun currentNodeDelay(testUrl: String): Long {
                workers.add(Thread.currentThread())
                return if (routedCalls.incrementAndGet() == 1) {
                    secondEntered.countDown()
                    releaseSecond.await(5, TimeUnit.SECONDS)
                    41L
                } else {
                    88L
                }
            }
        })
        MmkvManager.encodeServerTestDelayMillis(profile.id, 0L)
        try {
            MikuRayProfileSync.refreshRowDetails(context)
            assertTrue(secondEntered.await(5, TimeUnit.SECONDS))
            routingRevision = 2L
            MikuRayProfileSync.refreshRowDetails(context)
        } finally {
            releaseSecond.countDown()
            joinWorkers()
        }
        assertEquals("Stale probe must not publish; follow-up must publish current delay", 88L,
            MmkvManager.decodeServerAffiliationInfo(profile.id)?.testDelayMillis)
        assertEquals("Exactly one follow-up probe for the routing change", 2, routedCalls.get())
    }

    @Test
    fun revisionChangeAloneReplacesStaleDelay() {
        val profile = MihomoProfileStore.create(context, "Revision", "rules: []")
        MihomoProfileStore.select(context, profile.id)
        MikuRayProfileSync.sync(context)
        MikuRayRoutingMode.onStarted(context, profile.id)
        val calls = AtomicInteger()
        val revision = AtomicInteger()
        val replacement = CountDownLatch(1)
        MikuCoreBridge.install(object : MikuCoreBridge.Impl by RunningBridge {
            override fun connectionRevision() = revision.get().toLong()
            override fun currentNodeDelay(testUrl: String): Long {
                if (calls.incrementAndGet() == 1) {
                    revision.incrementAndGet()
                    return 41L
                }
                replacement.countDown()
                return 89L
            }
        })
        MikuRayProfileSync.refreshRowDetails(context)
        assertTrue(replacement.await(3, TimeUnit.SECONDS))
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (System.nanoTime() < deadline && MmkvManager.decodeServerAffiliationInfo(profile.id)?.testDelayMillis != 89L) Thread.yield()
        assertEquals(89L, MmkvManager.decodeServerAffiliationInfo(profile.id)?.testDelayMillis)
        assertEquals(2, calls.get())
    }

    // ── P-09 & N-12 ────────────────────────────────────────────────────────

    @Test
    fun p09_decoderRejectsEmptyCredentialsForTrojanVlessHy2HysteriaAndTuic() {
        val invalid = listOf(
            "vless://@ex.com:443?security=tls#empty-uuid",
            "trojan://@ex.com:443#empty-trojan-pw",
            "hy2://@ex.com:443#empty-hy2-pw",
            "hysteria://ex.com:443#no-hy1-auth",
            "hysteria://@ex.com:443?auth=secret#empty-hy1-user",
            "tuic://@ex.com:443#empty-tuic-uuid",
        )
        for (link in invalid) {
            assertThrows("Expected rejection for $link", IllegalStateException::class.java) {
                MihomoSubscriptionDecoder.toMihomoConfig(context, link)
            }
        }
        val hy1QueryAuth = MihomoSubscriptionDecoder.toMihomoConfig(context, "hysteria://ex.com:443?auth=valid-auth#ok-hy1")
        assertTrue(hy1QueryAuth.contains("auth-str: 'valid-auth'"))
    }

    @Test
    fun n12_shadowsocksEscapesAndUnescapesSip003PluginDelimiters() {
        val trickyHost = "a.com;obfs=tls\\sub"
        val trickyPath = "/x;k=v\\z"
        val item = ProfileItem.create(EConfigType.SHADOWSOCKS).apply {
            remarks = "ObfsEdge"
            server = "example.com"
            serverPort = "8388"
            method = "aes-128-gcm"
            password = "pw"
            headerType = "http"
            host = trickyHost
            path = trickyPath
        }
        val link = "ss://${ShadowsocksFmt.toUri(item)}"

        val parsed = ShadowsocksFmt.parseSip002(link)
        assertNotNull(parsed)
        assertEquals("http", parsed!!.headerType)
        assertEquals(trickyHost, parsed.host)
        assertEquals(trickyPath, parsed.path)

        val yaml = MihomoSubscriptionDecoder.toMihomoConfig(context, link)
        @Suppress("UNCHECKED_CAST")
        val doc = Yaml(SafeConstructor(LoaderOptions())).load<Any>(yaml) as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val proxy = (doc["proxies"] as List<Map<String, Any?>>).single()
        assertEquals("obfs", proxy["plugin"])
        @Suppress("UNCHECKED_CAST")
        val opts = proxy["plugin-opts"] as Map<String, Any?>
        assertEquals("http", opts["mode"])
        assertEquals(trickyHost, opts["host"])
        assertEquals(trickyPath, opts["path"])

        // Escaped "obfs=http" inside obfs-host must not be misinterpreted when obfs=tls.
        val tlsLink = "ss://YWVzLTEyOC1nY206cHc@example.com:8388" +
            "?plugin=obfs-local%3Bobfs%3Dtls%3Bobfs-host%3Dobfs%5C%3Dhttp#NotHttp"
        val tlsParsed = ShadowsocksFmt.parseSip002(tlsLink)
        assertNotNull(tlsParsed)
        assertNull("Escaped obfs=http in obfs-host must not set headerType=http", tlsParsed!!.headerType)
    }

    // ── P-11 ───────────────────────────────────────────────────────────────

    @Test
    fun p11_maybeRefreshExitIpDoesNotCountSuppressedByBackoffAsFailure() = runBlocking {
        // Drive the real VPN service far enough to run its notification stats loop.
        MikuCoreBridge.install(RunningBridge)
        val profile = MihomoProfileStore.create(context, "ExitIp", "mode: rule\nrules:\n  - MATCH,DIRECT\n")
        MihomoProfileStore.select(context, profile.id)
        val startCoreFn = com.mikubox.mihomo.service.CoreServiceRuntime.startCore
        val attachTunFn = com.mikubox.mihomo.service.CoreServiceRuntime.attachTun
        val stopCoreFn = com.mikubox.mihomo.service.CoreServiceRuntime.stopCore
        val resetDeltaFn = com.mikubox.mihomo.service.CoreServiceRuntime.resetTrafficDelta
        val trafficFn = com.mikubox.mihomo.service.CoreServiceRuntime.traffic
        val dnsFn = com.mikubox.mihomo.core.AndroidNetworkBridge.updateSystemDnsFn
        val oldTrafficProvider = MihomoTrafficStore.trafficProvider
        val oldProxyTrafficProvider = MihomoTrafficStore.proxyTrafficProvider
        val oldModeProxies = MikuRayRoutingMode.proxiesProvider
        val oldGroupOrder = MikuRayRoutingMode.groupOrderProvider
        val oldRoutingProxies = RoutingMode.proxiesProvider
        val service = Robolectric.buildService(MikuVpnService::class.java).create().get()
        val startIntent = Intent(context, MikuVpnService::class.java)
            .setAction(MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_START))
        val stopIntent = Intent(context, MikuVpnService::class.java)
            .setAction(MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_STOP))
        val nm = context.getSystemService(NotificationManager::class.java)
        val phase = AtomicInteger(0)
        val probeCalls = AtomicInteger()
        try {
            com.mikubox.mihomo.core.AndroidNetworkBridge.updateSystemDnsFn = {}
            com.mikubox.mihomo.service.CoreServiceRuntime.startCore = { _, _, _, _, _, _ -> Result.success(Unit) }
            com.mikubox.mihomo.service.CoreServiceRuntime.attachTun = { Result.success(Unit) }
            com.mikubox.mihomo.service.CoreServiceRuntime.stopCore = {}
            com.mikubox.mihomo.service.CoreServiceRuntime.resetTrafficDelta = {}
            com.mikubox.mihomo.service.CoreServiceRuntime.traffic = { MihomoCore.Traffic(0, 0, 0, 0, 0, 0) }
            MihomoTrafficStore.trafficProvider = { MihomoCore.Traffic(0, 0, 0, 0, 0, 0) }
            MihomoTrafficStore.proxyTrafficProvider = { emptyMap() }
            val proxies = mapOf(
                "GLOBAL" to MihomoCore.Proxy("GLOBAL", "Selector", "DIRECT", listOf("DIRECT"), 0, true),
            )
            RoutingMode.proxiesProvider = { proxies }
            MikuRayRoutingMode.proxiesProvider = { proxies }
            MikuRayRoutingMode.groupOrderProvider = { emptyList() }
            MikuRayRoutingMode.selectGlobalExitFn = { true }
            MikuRayRoutingMode.setModeFn = { true }
            service.alertBoolPref = { _, d -> d }
            service.connectionSoundHandler = { _, _ -> }
            service.tunnelEstablisher = { 42 }
            service.tunnelCloser = {}
            service.routeReadinessFactory = { immediateRouteReadyHandle() }
            service.exitIpProbe = {
                ExitIpSnapshot.invalidate()
                if (phase.get() == 0) ExitIpSnapshot.getOutcome { null }
                ExitIpSnapshot.getOutcome { if (phase.get() == 2) "203.0.113.7" else null }
                    .also { probeCalls.incrementAndGet() }
            }
            ExitIpSnapshot.invalidate()
            assertEquals(android.app.Service.START_NOT_STICKY, service.onStartCommand(startIntent, 0, 1))
            com.mikubox.mihomo.service.CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            // The stats loop starts on the checkpoint handler; each beat probes
            // the exit unless cooldown or backoff suppresses it.
            fun awaitCondition(message: String, condition: () -> Boolean) {
                val deadline = System.currentTimeMillis() + 5_000L
                while (!condition()) {
                    if (System.currentTimeMillis() >= deadline) throw AssertionError(message)
                    shadowOf(Looper.getMainLooper()).idle()
                    Thread.sleep(10)
                }
            }
            fun beat() {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
                com.mikubox.mihomo.service.CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).idle()
            }
            fun nextProbe(): String {
                val previous = probeCalls.get()
                awaitCondition("Stats loop must run the exit-IP probe") {
                    beat()
                    probeCalls.get() > previous
                }
                beat()
                return requireNotNull(shadowOf(nm).getNotification(1).extras
                    .getCharSequence(android.app.Notification.EXTRA_BIG_TEXT)).toString()
            }
            val unresponsive = context.getString(com.mikubox.mihomo.R.string.vpn_exit_unresponsive)
            repeat(5) {
                val text = nextProbe()
                assertTrue(text, text.contains("…"))
                assertFalse(text.contains(unresponsive))
            }
            phase.set(1)
            repeat(2) { assertFalse(nextProbe().contains(unresponsive)) }
            assertTrue(nextProbe().contains(unresponsive))
            phase.set(2)
            assertTrue(nextProbe().contains("203.0.113.7"))
            assertTrue(shadowOf(context).broadcastIntents.any {
                it.getIntExtra("key", -1) == AppConfig.MSG_MEASURE_IP_SUCCESS &&
                    it.getStringExtra("content") == "203.0.113.7"
            })
        } finally {
            runCatching {
                service.onStartCommand(stopIntent, 0, 99)
                com.mikubox.mihomo.service.CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).idle()
            }
            com.mikubox.mihomo.service.CoreServiceRuntime.startCore = startCoreFn
            com.mikubox.mihomo.service.CoreServiceRuntime.attachTun = attachTunFn
            com.mikubox.mihomo.service.CoreServiceRuntime.stopCore = stopCoreFn
            com.mikubox.mihomo.service.CoreServiceRuntime.resetTrafficDelta = resetDeltaFn
            com.mikubox.mihomo.service.CoreServiceRuntime.traffic = trafficFn
            com.mikubox.mihomo.core.AndroidNetworkBridge.updateSystemDnsFn = dnsFn
            MihomoTrafficStore.trafficProvider = oldTrafficProvider
            MihomoTrafficStore.proxyTrafficProvider = oldProxyTrafficProvider
            MikuRayRoutingMode.proxiesProvider = oldModeProxies
            MikuRayRoutingMode.groupOrderProvider = oldGroupOrder
            RoutingMode.proxiesProvider = oldRoutingProxies
            ExitIpSnapshot.invalidate()
            TrafficController.stop()
        }
    }

    // ── N-01, N-08, N-09, N-10 ─────────────────────────────────────────────

    @Test
    fun n01N08N09N10_webDavRejects303WriteLimitsMkcolValidatesUrlAndPreservesDestOnRenameFailure() {
        val requests = CopyOnWriteArrayList<String>()
        val server = LocalHttpServer { method, rawUri ->
            val path = rawUri.substringBefore('?')
            requests.add("$method $path")
            when {
                method == "PUT" && path.startsWith("/r303/") ->
                    HttpReply(303, mapOf("Location" to "/target/file.zip"))
                method == "GET" && path.startsWith("/dl303/") ->
                    HttpReply(303, mapOf("Location" to "/target/file.zip"))
                method == "GET" && path == "/target/file.zip" ->
                    HttpReply(200, body = "redirected-get-ok".toByteArray(Charsets.UTF_8))
                method == "MKCOL" && path.startsWith("/r303/") ->
                    HttpReply(303, mapOf("Location" to "/target/dir"))
                method == "MKCOL" -> HttpReply(201)
                else -> HttpReply(200)
            }
        }
        val uploadFile = File.createTempFile("r5-dav-", ".zip").apply {
            writeText("zip-payload")
            deleteOnExit()
        }
        val tempDir = Files.createTempDirectory("r5-dav-dl-").toFile()
        try {
            val port = server.port

            // N-01: PUT and MKCOL must reject 303 method downgrade; GET still follows 303.
            WebDavManager.init(WebDavConfig("http://127.0.0.1:$port/r303", "u", "p", "backups"))
            assertFalse("PUT redirected with 303 must fail instead of returning true", runBlocking { WebDavManager.uploadFile(uploadFile, "file.zip") })
            assertTrue("PUT/MKCOL 303 must never GET redirect target: $requests", requests.none { it.startsWith("GET /target/") })

            val okDest = File(tempDir, "ok.zip")
            WebDavManager.init(WebDavConfig("http://127.0.0.1:$port/dl303", "u", "p", "backups"))
            assertTrue(runBlocking { WebDavManager.downloadFile("file.zip", okDest) })
            assertEquals("redirected-get-ok", okDest.readText())

            // N-08: ensureRemoteDirs only issues MKCOL for segments below baseUrl.
            requests.clear()
            WebDavManager.init(WebDavConfig("http://127.0.0.1:$port/remote.php/dav/files/alice/", "u", "p", "backups/sub"))
            assertTrue(runBlocking { WebDavManager.uploadFile(uploadFile, "b.zip") })
            val mkcolPaths = requests.filter { it.startsWith("MKCOL ") }
            assertEquals(
                listOf(
                    "MKCOL /remote.php/dav/files/alice/backups",
                    "MKCOL /remote.php/dav/files/alice/backups/sub",
                ),
                mkcolPaths,
            )

            // N-09: Reject fragment, whitespace-only segment, and double/triple-encoded traversal.
            assertFalse(WebDavManager.isValidConfig(WebDavConfig("https://dav.example.com/dav#frag", remoteBasePath = "backups")))
            assertFalse(WebDavManager.isValidConfig(WebDavConfig("https://dav.example.com/dav#", remoteBasePath = "backups")))
            assertFalse(WebDavManager.isValidConfig(WebDavConfig("https://dav.example.com/dav", remoteBasePath = "a/ /b")))
            assertFalse(WebDavManager.isValidConfig(WebDavConfig("https://dav.example.com/dav", remoteBasePath = "a/%20/b")))
            assertFalse(WebDavManager.isValidConfig(WebDavConfig("https://dav.example.com/dav", remoteBasePath = "%252e%252e/escape")))
            assertFalse(WebDavManager.isValidConfig(WebDavConfig("https://dav.example.com/dav", remoteBasePath = "%252f/escape")))
            assertFalse(WebDavManager.isValidConfig(WebDavConfig("https://dav.example.com/dav", remoteBasePath = "%255c/escape")))
            assertFalse(WebDavManager.isValidConfig(WebDavConfig("https://dav.example.com/dav", remoteBasePath = "%25%32%65%25%32%65/escape")))
            assertTrue(WebDavManager.isValidConfig(WebDavConfig("https://dav.example.com/dav", remoteBasePath = "%E4%B8%AD%E6%96%87")))

            // N-10: renameTo failure (non-empty destination directory) preserves destination and deletes temp file.
            val existingDir = File(tempDir, "dest-dir").apply { mkdirs() }
            val sentinel = File(existingDir, "keep.txt").apply { writeText("keep") }
            WebDavManager.init(WebDavConfig("http://127.0.0.1:$port/dl303", "u", "p", "backups"))
            assertFalse(runBlocking { WebDavManager.downloadFile("file.zip", existingDir) })
            assertEquals("keep", sentinel.readText())
            assertTrue("No .part_ temp files may remain", tempDir.listFiles().orEmpty().none { ".part_" in it.name })
        } finally {
            uploadFile.delete()
            tempDir.deleteRecursively()
            server.close()
        }
    }

    // ── N-02 & N-03 ────────────────────────────────────────────────────────

    @Test
    fun n02_visualConfigEditorClonesAliasedNodesOnEditWithoutMutatingSiblings() {
        val themed = ContextThemeWrapper(context, R.style.AppThemeBase)
        var latestYaml = ""
        val editor = VisualConfigEditor(themed) { latestYaml = it }
        editor.load(
            """
            ws_default: &ws
              path: /old
              headers: &hdr
                Host: a.example
            proxies:
              - name: p1
                type: vmess
                ws-opts: *ws
              - name: p2
                type: vmess
                ws-opts: *ws
            """.trimIndent(),
        )

        val proxiesLabel = themed.getString(R.string.profile_section_proxies)
        findClickableByContentDescriptionPrefix(editor, "$proxiesLabel,").performClick()
        findClickableByContentDescriptionPrefix(editor, "p1,").performClick()
        findClickableByContentDescriptionPrefix(editor, "ws-opts,").performClick()
        findClickableByContentDescriptionPrefix(editor, "headers,").performClick()
        findClickableByContentDescriptionPrefix(editor, "Host,").performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowDialog.getLatestDialog()
        val input = collectEditTexts(dialog.window?.decorView).single()
        input.setText("b.example")
        dialog.findViewById<Button>(android.R.id.button1).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val parsed = ConfigDocument.parse(latestYaml)
        @Suppress("UNCHECKED_CAST")
        val wsDefaultHeaders = ((parsed["ws_default"] as Map<String, Any?>)["headers"] as Map<String, Any?>)
        @Suppress("UNCHECKED_CAST")
        val proxies = parsed["proxies"] as List<Map<String, Any?>>
        @Suppress("UNCHECKED_CAST")
        val p1Headers = ((proxies[0]["ws-opts"] as Map<String, Any?>)["headers"] as Map<String, Any?>)
        @Suppress("UNCHECKED_CAST")
        val p2Headers = ((proxies[1]["ws-opts"] as Map<String, Any?>)["headers"] as Map<String, Any?>)

        assertEquals("b.example", p1Headers["Host"])
        assertEquals("a.example", p2Headers["Host"])
        assertEquals("a.example", wsDefaultHeaders["Host"])
    }

    @Test
    fun n02VisualConfigEditorClonesAliasedNodesOnRemoveReorderBooleanSwitchAndAddEntry() {
        val themed = ContextThemeWrapper(context, R.style.AppThemeBase)
        var latestYaml = ""
        val editor = VisualConfigEditor(themed) { latestYaml = it }
        val baseDoc = """
            ws_default: &ws
              tls: &tls
                enabled: true
              alpn-list: &alpn [h2, http/1.1]
            proxies:
              - name: p1
                type: vmess
                ws-opts: *ws
                alpn: *alpn
              - name: p2
                type: vmess
                ws-opts: *ws
                alpn: *alpn
        """.trimIndent()

        @Suppress("UNCHECKED_CAST")
        fun parseMaps() = ConfigDocument.parse(latestYaml).let { root ->
            val ws = root["ws_default"] as Map<String, Any?>
            val proxies = root["proxies"] as List<Map<String, Any?>>
            Triple(
                ((ws["tls"] as Map<String, Any?>)["enabled"]),
                ((proxies[0]["ws-opts"] as Map<String, Any?>)["tls"] as Map<String, Any?>)["enabled"],
                ((proxies[1]["ws-opts"] as Map<String, Any?>)["tls"] as Map<String, Any?>)["enabled"],
            )
        }
        @Suppress("UNCHECKED_CAST")
        fun parseAlpn(index: Int): List<String> {
            val root = ConfigDocument.parse(latestYaml)
            val proxies = root["proxies"] as List<Map<String, Any?>>
            return proxies[index]["alpn"] as List<String>
        }
        @Suppress("UNCHECKED_CAST")
        fun parseAnchorAlpn(): List<String> {
            val root = ConfigDocument.parse(latestYaml)
            val ws = root["ws_default"] as Map<String, Any?>
            return ws["alpn-list"] as List<String>
        }
        fun openPopupFor(descriptionPrefix: String): android.widget.ListView {
            findClickableByContentDescriptionPrefix(editor, descriptionPrefix).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val popup = shadowOf(context).latestPopupWindow
            assertNotNull("Popup menu for $descriptionPrefix must show", popup)
            val list = popup.contentView as android.widget.ListView
            return list
        }
        fun clickPopupItem(list: android.widget.ListView, itemIndex: Int) {
            list.performItemClick(
                list.adapter.getView(itemIndex, null, list),
                itemIndex,
                list.adapter.getItemId(itemIndex),
            )
            shadowOf(Looper.getMainLooper()).idle()
        }

        // Case A: boolean switch on an aliased map.
        editor.load(baseDoc)
        val proxiesLabel = themed.getString(R.string.profile_section_proxies)
        findClickableByContentDescriptionPrefix(editor, "$proxiesLabel,").performClick()
        findClickableByContentDescriptionPrefix(editor, "p1,").performClick()
        findClickableByContentDescriptionPrefix(editor, "ws-opts,").performClick()
        findClickableByContentDescriptionPrefix(editor, "tls,").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val switch = findSwitchByContentDescription(editor, "enabled")
        switch.toggle()
        shadowOf(Looper.getMainLooper()).idle()
        val (anchorTls, p1Tls, p2Tls) = parseMaps()
        assertEquals("p1 boolean edit must change p1", false, p1Tls)
        assertEquals("p1 boolean edit must not mutate the anchor", true, anchorTls)
        assertEquals("p1 boolean edit must not mutate the sibling", true, p2Tls)

        // Case B: remove a key from an aliased map.
        editor.load(baseDoc)
        findClickableByContentDescriptionPrefix(editor, "$proxiesLabel,").performClick()
        findClickableByContentDescriptionPrefix(editor, "p1,").performClick()
        findClickableByContentDescriptionPrefix(editor, "ws-opts,").performClick()
        findClickableByContentDescriptionPrefix(editor, "tls,").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val removeList = openPopupFor("Actions for enabled")
        clickPopupItem(removeList, 0) // Remove
        val p1TlsMap = ((ConfigDocument.parse(latestYaml)["proxies"] as List<Map<String, Any?>>)[0]["ws-opts"] as Map<String, Any?>)["tls"] as Map<String, Any?>
        assertFalse("Removed key must be gone from p1 alias copy", p1TlsMap.containsKey("enabled"))
        val anchorTlsMap = (ConfigDocument.parse(latestYaml)["ws_default"] as Map<String, Any?>)["tls"] as Map<String, Any?>
        assertTrue("Remove must not delete the anchor's key", anchorTlsMap.containsKey("enabled"))
        val p2TlsMap = ((ConfigDocument.parse(latestYaml)["proxies"] as List<Map<String, Any?>>)[1]["ws-opts"] as Map<String, Any?>)["tls"] as Map<String, Any?>
        assertTrue("Remove must not delete the sibling's key", p2TlsMap.containsKey("enabled"))

        // Case C: reorder a list inside an aliased node.
        editor.load(baseDoc)
        findClickableByContentDescriptionPrefix(editor, "$proxiesLabel,").performClick()
        findClickableByContentDescriptionPrefix(editor, "p1,").performClick()
        findClickableByContentDescriptionPrefix(editor, "alpn,").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val moveUpList = openPopupFor("Actions for http/1.1")
        clickPopupItem(moveUpList, 0) // Move up
        assertEquals("p1 list reorder must change p1 order", listOf("http/1.1", "h2"), parseAlpn(0))
        assertEquals("p1 list reorder must not mutate the sibling list", listOf("h2", "http/1.1"), parseAlpn(1))
        assertEquals("p1 list reorder must not mutate the anchor list", listOf("h2", "http/1.1"), parseAnchorAlpn())

        // Case D: add an entry to an aliased list.
        editor.load(baseDoc)
        findClickableByContentDescriptionPrefix(editor, "$proxiesLabel,").performClick()
        findClickableByContentDescriptionPrefix(editor, "p1,").performClick()
        findClickableByContentDescriptionPrefix(editor, "alpn,").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        findButtonByText(editor, themed.getString(R.string.profile_editor_add_item)).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val addDialog = ShadowDialog.getLatestDialog()
        val addInput = collectEditTexts(addDialog.window?.decorView).single()
        addInput.setText("ws-added")
        addDialog.findViewById<Button>(android.R.id.button1).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("p1 add-entry must append to p1", listOf("h2", "http/1.1", "ws-added"), parseAlpn(0))
        assertEquals("p1 add-entry must not append to the sibling", listOf("h2", "http/1.1"), parseAlpn(1))
        assertEquals("p1 add-entry must not append to the anchor", listOf("h2", "http/1.1"), parseAnchorAlpn())
    }

    private fun findSwitchByContentDescription(root: View, description: String): android.widget.CompoundButton {
        fun walk(v: View): android.widget.CompoundButton? {
            if (v is android.widget.CompoundButton && v.contentDescription?.toString() == description) return v
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))?.let { return it }
            }
            return null
        }
        return walk(root) ?: error("Switch with contentDescription '$description' not found")
    }

    private fun findButtonByText(root: View, label: String): Button {
        fun walk(v: View): Button? {
            if (v is Button && v.text?.toString() == label) return v
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))?.let { return it }
            }
            return null
        }
        return walk(root) ?: error("Button with text '$label' not found")
    }

    @Test
    fun n03_configDocumentRejectsDeepAnchorChainDepthBypass() {
        fun buildChain(anchors: Int, depthEach: Int): String = buildString {
            for (i in 0 until anchors) {
                append("a$i: &a$i ")
                repeat(depthEach) { append("{k: ") }
                append(if (i == 0) "leaf" else "*a${i - 1}")
                repeat(depthEach) { append("}") }
                append('\n')
            }
        }

        val twoAnchorBypass = buildChain(anchors = 2, depthEach = 35)
        val err1 = assertThrows(IllegalArgumentException::class.java) {
            ConfigDocument.parse(twoAnchorBypass)
        }
        assertTrue(err1.message.orEmpty().contains("maximum nesting depth"))

        val deepChain = buildChain(anchors = 40, depthEach = 40)
        val err2 = assertThrows(IllegalArgumentException::class.java) {
            ConfigDocument.parse(deepChain)
        }
        assertTrue(err2.message.orEmpty().contains("maximum nesting depth"))
    }

    // ── N-04 ───────────────────────────────────────────────────────────────

    @Test
    fun n04_mmkvManagerIndexAndSubscriptionMutatorsPreserveConsistentIndexUnderConcurrency() {
        // Concurrent public mutators of the profile index: adding subscriptions,
        // removing subscriptions, reordering subscriptions, registering servers
        // and saving/restoring origin snapshots. The decoded index, per-subscription
        // server lists, payloads and origin snapshots must stay mutually consistent,
        // regardless of interleaving.
        MmkvManager.encodeSubscription("first", SubscriptionItem(remarks = "first"))
        val readingOrder = CountDownLatch(1)
        val resumeOrder = CountDownLatch(1)
        val order = object : AbstractList<String>() {
            override val size = 1
            override fun get(index: Int): String {
                readingOrder.countDown()
                check(resumeOrder.await(10, TimeUnit.SECONDS))
                return "first"
            }
        }
        val reorder = java.util.concurrent.FutureTask { SettingsManager.saveSubscriptionsOrder(order) }
        Thread(reorder).start()
        assertTrue(readingOrder.await(5, TimeUnit.SECONDS))
        val addition = java.util.concurrent.FutureTask {
            MmkvManager.encodeSubscription("concurrent", SubscriptionItem(remarks = "concurrent"))
        }
        val writer = Thread(addition)
        try {
            writer.start()
            // The writer either completes against the old index or waits for the transaction.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!addition.isDone && writer.state != Thread.State.BLOCKED) {
                check(System.nanoTime() < deadline) { "Subscription writer did not reach the transaction" }
                Thread.sleep(1)
            }
        } finally {
            resumeOrder.countDown()
        }
        reorder.get(5, TimeUnit.SECONDS)
        addition.get(5, TimeUnit.SECONDS)
        assertEquals(listOf("first", "concurrent"), MmkvManager.decodeSubsList())
        assertEquals("concurrent", MmkvManager.decodeSubscription("concurrent")?.remarks)

        val seedSubs = (0 until 8).map { "seed-$it" }
        seedSubs.forEach { MmkvManager.encodeSubscription(it, SubscriptionItem(remarks = it)) }
        val seeds = seedSubs.map { sub ->
            val guid = "seed-node-$sub"
            MmkvManager.encodeServerConfig(guid, ProfileItem(configType = EConfigType.SHADOWSOCKS, remarks = guid, subscriptionId = sub))
            MmkvManager.saveOriginServerList(sub)
            sub to guid
        }
        val addedSubs = (0 until 16).map { "added-$it" }
        val addedServers = addedSubs.map { sub -> sub to "added-node-$sub" }
        val errors = CopyOnWriteArrayList<Throwable>()
        val start = CountDownLatch(1)
        val done = CountDownLatch(5)
        fun spawn(block: () -> Unit) {
            Thread {
                try {
                    start.await()
                    block()
                } catch (t: Throwable) {
                    errors.add(t)
                } finally {
                    done.countDown()
                }
            }.start()
        }
        // 1. Add new subscriptions and servers.
        spawn {
            addedSubs.forEach { sub ->
                MmkvManager.encodeSubscription(sub, SubscriptionItem(remarks = sub))
                val guid = "added-node-$sub"
                MmkvManager.encodeServerConfig(guid, ProfileItem(configType = EConfigType.SHADOWSOCKS, remarks = guid, subscriptionId = sub))
                MmkvManager.saveOriginServerList(sub)
            }
        }
        // 2. Reorder subscriptions concurrently (public SettingsManager path).
        spawn {
            repeat(50) { i ->
                val snapshot = MmkvManager.decodeSubsList()
                if (snapshot.isNotEmpty()) {
                    SettingsManager.saveSubscriptionsOrder(snapshot.reversed())
                }
            }
        }
        // 3. Save/restore origin snapshots concurrently.
        spawn {
            repeat(50) {
                seeds.forEach { (sub, _) -> MmkvManager.saveOriginServerList(sub) }
                seedSubs.forEach { sub -> MmkvManager.restoreOriginServerList(sub) }
            }
        }
        // 4. Concurrent server config adds for a dedicated sub.
        spawn {
            repeat(60) { i ->
                MmkvManager.encodeServerConfig("aux-node-$i", ProfileItem(
                    configType = EConfigType.SHADOWSOCKS,
                    remarks = "aux-$i",
                    subscriptionId = "aux-sub",
                ))
            }
        }
        // 5. Remove a subset of seeded subscriptions concurrently.
        val removedSubs = seedSubs.take(4)
        spawn {
            removedSubs.forEach { sub ->
                MmkvManager.removeSubscription(sub)
            }
        }
        start.countDown()
        assertTrue(done.await(20, TimeUnit.SECONDS))
        assertTrue("Concurrent mutators threw: $errors", errors.isEmpty())

        val finalSubs = MmkvManager.decodeSubsList()
        // Every added subscription survived the concurrent reorders/removals.
        addedSubs.forEach { sub ->
            assertTrue("Added subscription $sub must remain in SUB_IDS: $finalSubs", sub in finalSubs)
            assertNotNull("Added subscription $sub record must exist", MmkvManager.decodeSubscription(sub))
        }
        // Every added server is present in its subscription's decoded server list and payload.
        addedServers.forEach { (sub, guid) ->
            assertTrue("Added server $guid must be in subscription $sub list", guid in MmkvManager.decodeServerList(sub))
            assertEquals("Added server payload $guid must resolve", sub, MmkvManager.decodeServerConfig(guid)?.subscriptionId)
        }
        // Removed subscriptions have no record and no server payload left behind.
        removedSubs.forEach { sub ->
            assertFalse("Removed subscription $sub must be gone from SUB_IDS", sub in finalSubs)
            assertNull("Removed subscription $sub record must be gone", MmkvManager.decodeSubscription(sub))
            assertTrue("Removed subscription $sub server list must be empty", MmkvManager.decodeServerList(sub).isEmpty())
            assertNull(MmkvManager.decodeServerConfig("seed-node-$sub"))
            assertFalse(MmkvManager.getSelectServer() == "seed-node-$sub")
            assertFalse("Removed subscription $sub origin snapshot must be gone", MmkvManager.hasOriginServerList(sub))
        }
        // The auxiliary subscription's list contains every server written through
        // encodeServerConfig concurrently, and no duplicate ids.
        val auxList = MmkvManager.decodeServerList("aux-sub")
        assertEquals("Server list entries must stay distinct", auxList.size, auxList.toSet().size)
        repeat(60) { i ->
            assertTrue("Aux server aux-node-$i must remain listed", "aux-node-$i" in auxList)
        }
        // Origin snapshots of surviving seeded servers must still contain the exact members.
        seedSubs.drop(4).forEach { sub ->
            val originList = MmkvManager.decodeServerList(sub)
            val guid = "seed-node-$sub"
            assertTrue("Seeded server $guid must remain in $sub after restore/save race", guid in originList)
            assertEquals("Seeded server payload $guid must remain resolvable", sub, MmkvManager.decodeServerConfig(guid)?.subscriptionId)
        }
    }

    @Test
    fun deletingSubscriptionClearsOriginEvenWhenCurrentListChanged() {
        val sub = "changed"
        MmkvManager.encodeSubscription(sub, SubscriptionItem(remarks = sub))
        MmkvManager.encodeServerConfig("old", ProfileItem(configType = EConfigType.SHADOWSOCKS, subscriptionId = sub))
        MmkvManager.saveOriginServerList(sub)
        MmkvManager.encodeServerList(mutableListOf(), sub)
        MmkvManager.removeSubscription(sub)
        assertFalse(MmkvManager.hasOriginServerList(sub))
    }

    // ── N-14 ───────────────────────────────────────────────────────────────

    @Test
    fun n14_groupFileRejectsNullProfileConfigType() {
        // Missing/unknown configType must be rejected before a ProfileItem exists.
        val json = """{"type":"group","name":"g","profiles":[{"profile":{"remarks":"ok","configType":null}}]}"""
        val encrypted = MikuRayFileCrypto.encrypt(json, "pw")
        assertThrows(MikuRayFileCrypto.MikuRayCryptoException::class.java) {
            MikuRayGroupFileManager.decryptPayloadFromFile(encrypted, "pw")
        }
        // Unknown configType is rejected too.
        val unknown = """{"type":"group","name":"g","profiles":[{"profile":{"remarks":"ok","configType":"BOGUS"}}]}"""
        assertThrows(MikuRayFileCrypto.MikuRayCryptoException::class.java) {
            MikuRayGroupFileManager.decryptPayloadFromFile(MikuRayFileCrypto.encrypt(unknown, "pw"), "pw")
        }
        // Required non-null fields are enforced by the constructor, not by a null checklist.
        for (bad in listOf(
            """{"type":"group","name":"g","profiles":[{"profile":{"configType":"SHADOWSOCKS"}}]}""",
            """{"type":"group","name":"g","profiles":[{"profile":{"remarks":null,"configType":"SHADOWSOCKS"}}]}""",
            """{"type":"group","name":"g","profiles":[{"profile":{"remarks":"ok","configType":"SHADOWSOCKS"}}],"formatVersion":null}""",
        )) {
            assertThrows(MikuRayFileCrypto.MikuRayCryptoException::class.java) {
                MikuRayGroupFileManager.decryptPayloadFromFile(MikuRayFileCrypto.encrypt(bad, "pw"), "pw")
            }
        }
        // Missing optional fields get declared defaults through the real constructor
        // (remarks defaults to "", addedTime is non-zero, assets list is non-null).
        val profile = JsonUtil.fromJsonSafe(
            """{"configType":"SHADOWSOCKS","remark":"x"}""",
            ProfileItem::class.java,
        )
        assertNotNull(profile)
        assertEquals("", profile!!.remarks)
        assertTrue(profile.addedTime > 0L)
        // Gson deserialization of a full ProfileItem round-trips every field.
        val full = ProfileItem(
            configType = EConfigType.SHADOWSOCKS,
            remarks = "round",
            server = "example.com",
            serverPort = "443",
            password = "pw",
            method = "aes-128-gcm",
            host = "cdn.example.com",
            path = "/ws",
            insecure = true,
        )
        val roundTripped = JsonUtil.fromJsonSafe(JsonUtil.toJson(full), ProfileItem::class.java)
        assertEquals(full, roundTripped)
        assertEquals(full.remarks, roundTripped!!.remarks)
        assertEquals(true, roundTripped.insecure)
    }

    // ── O-04 ───────────────────────────────────────────────────────────────

    @Test
    fun o04_updateCheckerHandlesMissingGsonFieldsWithoutNpe() = runBlocking {
        // Drive the real public updater entrypoint with a local HTTP server
        // serving sparse release JSON, missing version.json and null asset entries.
        val requests = CopyOnWriteArrayList<String>()
        val versionBody = java.util.concurrent.atomic.AtomicReference("")
        val server = LocalHttpServer { method, rawUri ->
            val path = rawUri.substringBefore('?')
            requests.add("$method $path")
            when {
                path == "/valid/version.json" -> HttpReply(200, body = versionBody.get().toByteArray())
                path.endsWith("/version.json") -> HttpReply(404)
                else -> HttpReply(200, body = releaseBodies.get().toByteArray(Charsets.UTF_8))
            }
        }
        val oldApiBase = UpdateCheckerManager.apiBaseUrl
        try {
            val base = "http://127.0.0.1:${server.port}/releases"
            UpdateCheckerManager.apiBaseUrl = base
            // Capture the installed package version the updater compares against.
            val installed = context.packageManager.getPackageInfo(context.packageName, 0)
            val installedName = installed.versionName ?: ""
            val installedCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) installed.longVersionCode else installed.versionCode.toLong()

            // 1. Sparse release (only tag_name) with no version.json asset: version fallback,
            //    releaseNotes default "", releaseUrl falls back to the API latest URL, no pre-release.
            val sparse = """{"tag_name":"v99.0.0"}"""
            releaseBodies.set(sparse)
            val sparseResult = UpdateCheckerManager.checkForUpdate(context, includePreRelease = false)
            assertTrue("Sparse release must be parsed and detected as an update", sparseResult.hasUpdate)
            assertEquals("99.0.0", sparseResult.latestVersion)
            assertEquals("", sparseResult.releaseNotes)
            assertTrue(sparseResult.releaseUrl.orEmpty().startsWith(base))
            assertFalse(sparseResult.isPreRelease)
            assertTrue("GET latest must have been requested: $requests", requests.contains("GET /releases/latest"))

            // A missing version.json asset falls back to the tag even with sparse assets.
            requests.clear()
            releaseBodies.set(
                """{"tag_name":"v1.0.1","body":"notes","html_url":"https://example.com/r","prerelease":true,"assets":[null,{"name":"version.json","browser_download_url":"http://127.0.0.1:${server.port}/asset/version.json"},{"name":null}]}""",
            )
            val versionFallback = UpdateCheckerManager.checkForUpdate(context, includePreRelease = false)
            assertTrue(requests.contains("GET /asset/version.json"))
            assertTrue("Release without readable version.json falls back to SemVer", versionFallback.hasUpdate)
            assertEquals("1.0.1", versionFallback.latestVersion)
            assertEquals("notes", versionFallback.releaseNotes)
            assertTrue(versionFallback.isPreRelease)

            // 3. Release whose version.json has no versionCode falls back to SemVer.
            val missingCodeServer = LocalHttpServer { _, rawUri ->
                if (rawUri.endsWith("/version.json")) {
                    HttpReply(200, body = """{}""".toByteArray(Charsets.UTF_8))
                } else {
                    HttpReply(404)
                }
            }
            try {
                releaseBodies.set(
                    """{"tag_name":"v99.0.0","assets":[{"name":"version.json","browser_download_url":"http://127.0.0.1:${missingCodeServer.port}/version.json"}]}""",
                )
                val result = UpdateCheckerManager.checkForUpdate(context, includePreRelease = false)
                assertTrue(
                    "Missing versionCode in version.json must fall back to SemVer comparison (installed=$installedName/$installedCode)",
                    result.hasUpdate,
                )
                assertEquals("99.0.0", result.latestVersion)
            } finally {
                missingCodeServer.close()
            }

            requests.clear()
            versionBody.set("""{"versionCode":${installedCode + 1}}""")
            releaseBodies.set(
                """{"assets":[null,{"name":null},{"name":""},{"name":"version.json","browser_download_url":"http://127.0.0.1:${server.port}/valid/version.json"}]}""",
            )
            val versionDriven = UpdateCheckerManager.checkForUpdate(context, includePreRelease = false)
            assertTrue(requests.contains("GET /valid/version.json"))
            assertTrue("Higher versionCode must update without a tag", versionDriven.hasUpdate)
            assertEquals("", versionDriven.latestVersion)
            assertEquals("", versionDriven.releaseNotes)
            assertFalse(versionDriven.isPreRelease)

            // 4. Pre-release listing (array) with sparse first entry.
            releaseBodies.set("""[{"tag_name":"v99.0.1-beta"}]""")
            val preResult = UpdateCheckerManager.checkForUpdate(context, includePreRelease = true)
            assertTrue(preResult.hasUpdate)
            assertEquals("99.0.1-beta", preResult.latestVersion)
            assertTrue(requests.any { it.startsWith("GET /releases") })

            // Direct JSON checks for required fields (typed non-null defaults, null-safe).
            val release = JsonUtil.fromJsonSafe("""{"tag_name":"v2.0.0"}""", GitHubRelease::class.java)
            assertNotNull(release)
            assertEquals("v2.0.0", release!!.tagName)
            assertEquals("", release.htmlUrl)
            assertEquals("", release.body)
            assertTrue(release.assets.isEmpty())
            assertFalse(release.prerelease)
            assertNotNull(VersionJsonRef.of("""{}"""))
            assertNull(VersionJsonRef.of("""{}""")!!.versionCode)
            // An invalid element type fails closed to null rather than a half-built DTO.
            assertNull(JsonUtil.fromJsonSafe("""{"tag_name":123}""", GitHubRelease::class.java))
        } finally {
            UpdateCheckerManager.apiBaseUrl = oldApiBase
            server.close()
        }
    }

    private object VersionJsonRef {
        fun of(json: String) = JsonUtil.fromJsonSafe(json, com.miku.ray.dto.ReleaseVersionFile::class.java)
    }

    // ── Helpers ────────────────────────────────────────────────────────────

    private object StoppedBridge : MikuCoreBridge.Impl {
        override fun isRunning(): Boolean = false
        override fun start(config: String): Boolean = false
        override fun stop(): Boolean = false
        override fun version(): String = ""
        override fun measureDelay(config: String, testUrl: String): Long = -1L
        override fun currentNodeDelay(testUrl: String): Long = -1L
        override fun outboundTrafficStats(): String = ""
    }

    private object RunningBridge : MikuCoreBridge.Impl {
        override fun isRunning(): Boolean = true
        override fun start(config: String): Boolean = false
        override fun stop(): Boolean = false
        override fun version(): String = ""
        override fun measureDelay(config: String, testUrl: String): Long = -1L
        override fun currentNodeDelay(testUrl: String): Long = -1L
        override fun outboundTrafficStats(): String = ""
    }

    private data class HttpReply(
        val code: Int,
        val headers: Map<String, String> = emptyMap(),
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
            client.use { s ->
                val input = BufferedInputStream(s.getInputStream())
                val headerBuf = ByteArrayOutputStream()
                var matched = 0
                while (matched < 4) {
                    val b = input.read()
                    if (b == -1) return
                    headerBuf.write(b)
                    matched = when {
                        matched == 0 && b == '\r'.code -> 1
                        matched == 1 && b == '\n'.code -> 2
                        matched == 2 && b == '\r'.code -> 3
                        matched == 3 && b == '\n'.code -> 4
                        b == '\r'.code -> 1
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
                    val r = input.read(sink, 0, minOf(remaining, sink.size))
                    if (r <= 0) break
                    remaining -= r
                }
                val reply = handler(parts[0], parts[1])
                val reason = when (reply.code) {
                    201 -> "Created"
                    303 -> "See Other"
                    else -> "OK"
                }
                val headerText = buildString {
                    append("HTTP/1.1 ${reply.code} $reason\r\n")
                    reply.headers.forEach { (k, v) -> append("$k: $v\r\n") }
                    append("Content-Length: ${reply.body.size}\r\nConnection: close\r\n\r\n")
                }
                val out = s.getOutputStream()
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

    private fun createUpdateWorker(ctx: Context): MihomoSubscriptionUpdater.UpdateWorker {
        val executor = Executors.newSingleThreadExecutor()
        val serial = object : SerialExecutor {
            override fun execute(command: Runnable) = executor.execute(command)
            override fun hasPendingTasks(): Boolean = false
        }
        val taskExecutor = object : TaskExecutor {
            override fun getMainThreadExecutor(): Executor = Executor { it.run() }
            override fun getSerialTaskExecutor(): SerialExecutor = serial
        }
        val params = WorkerParameters(
            UUID.randomUUID(),
            Data.EMPTY,
            emptyList(),
            WorkerParameters.RuntimeExtras(),
            0,
            0,
            executor,
            Dispatchers.Default,
            taskExecutor,
            DefaultWorkerFactory,
            ProgressUpdater { _, _, _ -> Futures.immediateFuture(null) },
            ForegroundUpdater { _, _, _ -> Futures.immediateFuture(null) },
        )
        return MihomoSubscriptionUpdater.UpdateWorker(ctx, params)
    }

    private fun findClickableByContentDescriptionPrefix(root: View, prefix: String): View {
        val matches = mutableListOf<View>()
        fun walk(v: View) {
            val desc = v.contentDescription?.toString().orEmpty()
            if (v.isClickable && desc.startsWith(prefix)) matches.add(v)
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(root)
        return matches.firstOrNull()
            ?: error("Clickable view with contentDescription starting with '$prefix' not found")
    }

    private fun collectEditTexts(root: View?): List<EditText> {
        root ?: return emptyList()
        val out = mutableListOf<EditText>()
        fun walk(v: View) {
            if (v is EditText) out.add(v)
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(root)
        return out
    }

    private fun immediateRouteReadyHandle(): com.mikubox.mihomo.service.VpnRouteReadinessHandle =
        object : com.mikubox.mihomo.service.VpnRouteReadinessHandle {
            private var cancelled = false
            override fun register() = Unit
            override fun beginEstablish() = Unit
            override fun arm(onReady: (com.mikubox.mihomo.service.VpnRouteReadyEvent<android.net.Network>) -> Unit) {
                if (cancelled) return
                val network = android.net.Network::class.java
                    .getDeclaredConstructor(Int::class.javaPrimitiveType)
                    .apply { isAccessible = true }
                    .newInstance(9001)
                onReady(com.mikubox.mihomo.service.VpnRouteReadyEvent(network, "tun0"))
            }
            override fun cancel() { cancelled = true }
        }
}
