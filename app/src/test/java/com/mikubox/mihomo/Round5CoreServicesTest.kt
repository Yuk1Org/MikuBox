package com.mikubox.mihomo

import android.app.ActivityManager
import android.app.Application
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import androidx.work.Configuration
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
import com.miku.ray.handler.SpeedtestManager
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
import com.mikubox.mihomo.core.MihomoCoreSettings
import com.mikubox.mihomo.core.MikuRayBridgeContext
import com.mikubox.mihomo.core.MikuRayProfileSync
import com.mikubox.mihomo.core.MikuRayRoutingMode
import com.mikubox.mihomo.profile.MihomoProfileStore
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
    private lateinit var previousApp: AngApplication
    private lateinit var previousProbeClient: OkHttpClient
    private lateinit var originalSelectProxyFn: (String, String) -> Boolean
    private lateinit var originalSetModeFn: (String) -> Boolean
    private lateinit var originalSelectGlobalExitFn: (String) -> Boolean
    private var previousCoreBridge: MikuCoreBridge.Impl? = null
    private var previousRoutingImpl: MikuRouting.Impl? = null
    private var previousDiagnosticsImpl: MikuDiagnostics.Impl? = null
    private var previousProfilesImpl: MikuProfiles.Impl? = null
    private var previousSettingsImpl: MikuSettings.Impl? = null
    private var previousBridgeContext: Context? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        previousApp = AngApplication.application
        previousProbeClient = SpeedtestManager.probeClient
        originalSelectProxyFn = MikuRayRoutingMode.selectProxyFn
        originalSetModeFn = MikuRayRoutingMode.setModeFn
        originalSelectGlobalExitFn = MikuRayRoutingMode.selectGlobalExitFn
        previousCoreBridge = MikuCoreBridge::class.java
            .getDeclaredField("impl").apply { isAccessible = true }
            .get(MikuCoreBridge) as MikuCoreBridge.Impl?
        previousRoutingImpl = MikuRouting.impl
        previousDiagnosticsImpl = MikuDiagnostics.impl
        previousProfilesImpl = MikuProfiles.impl
        previousSettingsImpl = MikuSettings.impl
        previousBridgeContext = MikuRayBridgeContext::class.java
            .getDeclaredField("application").apply { isAccessible = true }
            .get(MikuRayBridgeContext) as Context?

        Round4ShadowMmkv.reset()
        clearPrefs()
        ShadowDialog.reset()
        MikuRayBridgeContext.attach(context)
        MikuCoreBridge.install(StoppedBridge)
        MikuRouting.impl = MikuRayRoutingMode
        MikuDiagnostics.impl = null
        MikuProfiles::class.java.getDeclaredField("impl").apply { isAccessible = true }.set(MikuProfiles, null)
        MikuSettings.impl = null
        MikuRayRoutingMode.onStopped()
        setVpnServiceRunning(false)
        ExitIpSnapshot.invalidate()
        shadowOf(context).clearBroadcastIntents()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        AngApplication.application = previousApp
        SpeedtestManager.probeClient = previousProbeClient
        MikuRayRoutingMode.selectProxyFn = originalSelectProxyFn
        MikuRayRoutingMode.setModeFn = originalSetModeFn
        MikuRayRoutingMode.selectGlobalExitFn = originalSelectGlobalExitFn
        MikuRayRoutingMode.onStopped()
        MikuCoreBridge::class.java
            .getDeclaredField("impl").apply { isAccessible = true }
            .set(MikuCoreBridge, previousCoreBridge)
        MikuRouting.impl = previousRoutingImpl
        MikuDiagnostics.impl = previousDiagnosticsImpl
        MikuProfiles::class.java.getDeclaredField("impl").apply { isAccessible = true }.set(MikuProfiles, previousProfilesImpl)
        MikuSettings.impl = previousSettingsImpl
        MikuRayBridgeContext::class.java
            .getDeclaredField("application").apply { isAccessible = true }
            .set(MikuRayBridgeContext, previousBridgeContext)
        setVpnServiceRunning(false)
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

    private fun setVpnServiceRunning(value: Boolean) {
        MikuVpnService::class.java.getDeclaredField("running")
            .apply { isAccessible = true }
            .setBoolean(null, value)
    }

    // ── P-01 & P-06 ────────────────────────────────────────────────────────

    @Test
    fun p01AndP06_workManagerUsesMainProcessAndMikuAppSkipsMainInitInProbeProcesses() {
        val attach = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
        val isMainMethod = AngApplication::class.java.getDeclaredMethod("isMainProcess")
            .apply { isAccessible = true }
        val configField = AngApplication::class.java.getDeclaredField("workManagerConfiguration")
            .apply { isAccessible = true }

        val baseApp = AngApplication()
        attach.invoke(baseApp, context)
        val wmConfig = configField.get(baseApp) as Configuration
        assertNull(
            "WorkManager defaultProcessName must not target nonexistent :bg process",
            wmConfig.defaultProcessName,
        )
        assertTrue(isMainMethod.invoke(baseApp) as Boolean)

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mikuApp = MikuApp()
        attach.invoke(mikuApp, context)

        shadowOf(am).setProcesses(
            listOf(
                ActivityManager.RunningAppProcessInfo(
                    "${context.packageName}:probe_delay",
                    Process.myPid(),
                    arrayOf(context.packageName),
                ),
            ),
        )
        assertFalse(isMainMethod.invoke(mikuApp) as Boolean)

        shadowOf(am).setProcesses(
            listOf(
                ActivityManager.RunningAppProcessInfo(
                    "${context.packageName}:probe_country",
                    Process.myPid(),
                    arrayOf(context.packageName),
                ),
            ),
        )
        assertFalse(isMainMethod.invoke(mikuApp) as Boolean)

        shadowOf(am).setProcesses(
            listOf(
                ActivityManager.RunningAppProcessInfo(
                    context.packageName,
                    Process.myPid(),
                    arrayOf(context.packageName),
                ),
            ),
        )
        assertTrue(isMainMethod.invoke(mikuApp) as Boolean)
    }

    // ── P-02 ───────────────────────────────────────────────────────────────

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

        DnsOverrides.setFallbackIpCidr(context, "192.168.0.1/24")
        assertFalse(
            "Invalid CIDR rejected by VpnRoutes.parse must be omitted from dns.fallback-filter",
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
        MikuRayRoutingMode.setModeFn = { m -> modeCalls.add(m); true }
        MikuRayRoutingMode.selectGlobalExitFn = { e -> exitCalls.add(e); true }
        MikuRayRoutingMode.selectProxyFn = { g, m -> groupCalls.add(g to m); true }

        // Superseded start must not flip activeProfileId or coreReady.
        MikuRayRoutingMode.onStarted(context, profile.id) { false }
        assertNull(MikuRayRoutingMode.activeProfileId())
        assertTrue(modeCalls.isEmpty())

        // Core is started while MikuCoreBridge.isRunning() is STILL false (main-thread post handoff window).
        MikuCoreBridge.install(StoppedBridge)
        MikuRayRoutingMode.onStarted(context, profile.id) { true }
        assertEquals(profile.id, MikuRayRoutingMode.activeProfileId())

        assertTrue(MikuRayRoutingMode.mode("global"))
        assertTrue(MikuRayRoutingMode.exit("Tokyo"))
        assertTrue(MikuRayRoutingMode.selectGroupMember("Auto", "Osaka", profile.id))

        assertEquals(listOf("global"), modeCalls)
        assertEquals(listOf("Tokyo"), exitCalls)
        assertEquals(listOf("Auto" to "Osaka"), groupCalls)

        // Concurrent mode() call during onStarted() must wait for stateLock and then apply live.
        MikuRayRoutingMode.onStopped()
        modeCalls.clear()
        MihomoCoreSettings.setMode(context, MihomoCoreSettings.ProxyMode.RULE)
        val inOnStarted = CountDownLatch(1)
        val releaseOnStarted = CountDownLatch(1)
        val modeFinished = CountDownLatch(1)
        MikuRayRoutingMode.setModeFn = { m ->
            modeCalls.add(m)
            if (m == "rule") {
                inOnStarted.countDown()
                check(releaseOnStarted.await(5, TimeUnit.SECONDS))
            }
            true
        }
        val starter = Thread {
            MikuRayRoutingMode.onStarted(context, profile.id)
        }
        starter.start()
        assertTrue(inOnStarted.await(5, TimeUnit.SECONDS))
        val writer = Thread {
            assertTrue(MikuRayRoutingMode.mode("direct"))
            modeFinished.countDown()
        }
        writer.start()
        assertFalse("mode() must serialize behind onStarted()", modeFinished.await(150, TimeUnit.MILLISECONDS))
        releaseOnStarted.countDown()
        assertTrue(modeFinished.await(5, TimeUnit.SECONDS))
        starter.join(5_000)
        assertEquals(listOf("rule", "direct"), modeCalls)

        // After onStopped(), mode() persists without calling live core.
        MikuRayRoutingMode.onStopped()
        modeCalls.clear()
        assertTrue(MikuRayRoutingMode.mode("global"))
        assertTrue(modeCalls.isEmpty())
    }

    @Test
    fun p07_routingModeCacheStoresSha256HashAndInvalidatesLegacyRawConfig() {
        val yaml = """
            proxies:
              - {name: LocalNode, type: socks5, server: 127.0.0.1, port: 1080}
        """.trimIndent()
        val profile = MihomoProfileStore.create(context, "Cache", yaml)
        MihomoProfileStore.select(context, profile.id)

        val saveCache = MikuRayRoutingMode::class.java.getDeclaredMethod(
            "saveCache",
            String::class.java,
            String::class.java,
            List::class.java,
        ).apply { isAccessible = true }
        saveCache.invoke(MikuRayRoutingMode, profile.id, yaml, listOf(MikuRouting.Exit("ProviderNode", false)))

        val prefs = context.getSharedPreferences("mihomo_routing_choices", Context.MODE_PRIVATE)
        val stored = JSONObject(prefs.getString("cache:${profile.id}", "{}")!!)
        assertFalse("Cache must not store raw YAML config", stored.has("config"))
        val hash = stored.getString("configHash")
        assertTrue("Expected 64-char SHA-256 hex digest, got $hash", hash.matches(Regex("[0-9a-f]{64}")))
        assertFalse(stored.toString().contains("LocalNode"))

        val offlineState = MikuRayRoutingMode.state()
        assertEquals(listOf("ProviderNode"), offlineState.options.map { it.name })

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
    }

    // ── P-04, N-05 (service side), N-11 ────────────────────────────────────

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
            override fun get(id: String): MikuProfiles.Profile? =
                if (id == "cc-1") MikuProfiles.Profile("cc-1", "N1", "mode: rule\nrules:\n  - MATCH,DIRECT\n") else null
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

            // Throwing detach() and duplicate onDestroy() must decrement activeInstances exactly once.
            // With 2 live instances each, double-decrement would drop activeInstances from 2 to 0 instead of 1.
            detachThrows = true
            val coreActiveField = CoreTestService::class.java.getDeclaredField("activeInstances").apply { isAccessible = true }
            val countryActiveField = CountryCodeTestService::class.java.getDeclaredField("activeInstances").apply { isAccessible = true }
            val coreActive = coreActiveField.get(null) as AtomicInteger
            val countryActive = countryActiveField.get(null) as AtomicInteger
            val coreBefore = coreActive.get()
            val countryBefore = countryActive.get()
            assertTrue("Expected at least 2 active CoreTestService instances", coreBefore >= 2)
            assertTrue("Expected at least 2 active CountryCodeTestService instances", countryBefore >= 2)

            assertThrows(IllegalStateException::class.java) { coreService.onDestroy() }
            assertThrows(IllegalStateException::class.java) { coreService.onDestroy() }
            assertEquals(coreBefore - 1, coreActive.get())

            assertThrows(IllegalStateException::class.java) { countryService.onDestroy() }
            assertThrows(IllegalStateException::class.java) { countryService.onDestroy() }
            assertEquals(countryBefore - 1, countryActive.get())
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
        setVpnServiceRunning(false)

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
        MikuCoreBridge.install(object : MikuCoreBridge.Impl by RunningBridge {
            override fun currentNodeDelay(testUrl: String): Long {
                if (callCount.incrementAndGet() == 1) {
                    firstEntered.countDown()
                    releaseFirst.await(5, TimeUnit.SECONDS)
                }
                return 55L
            }
        })

        MikuRayProfileSync.refreshRowDetails(context)
        assertTrue(firstEntered.await(5, TimeUnit.SECONDS))
        repeat(4) { MikuRayProfileSync.refreshRowDetails(context) }
        assertEquals("Overlapping refreshRowDetails calls must not stack probe threads", 1, callCount.get())

        releaseFirst.countDown()
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline &&
            MmkvManager.decodeServerAffiliationInfo(profile.id)?.testDelayMillis != 55L
        ) {
            Thread.yield()
        }
        assertEquals(55L, MmkvManager.decodeServerAffiliationInfo(profile.id)?.testDelayMillis)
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
        // Put ExitIpSnapshot into backoff so getRemoteIPInfoOutcome returns SuppressedByBackoff.
        assertEquals(ExitIpSnapshot.Outcome.Failed, ExitIpSnapshot.getOutcome { null })
        assertTrue(ExitIpSnapshot.isBackoffActive())

        val service = Robolectric.buildService(MikuVpnService::class.java).create().get()
        val maybeRefresh = MikuVpnService::class.java.getDeclaredMethod("maybeRefreshExitIp", Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
        val failuresField = MikuVpnService::class.java.getDeclaredField("exitIpFailures").apply { isAccessible = true }
        val fetchedAtField = MikuVpnService::class.java.getDeclaredField("exitIpFetchedAt").apply { isAccessible = true }
        val scopeField = MikuVpnService::class.java.getDeclaredField("statsScope").apply { isAccessible = true }
        val scope = scopeField.get(service) as CoroutineScope

        val backoffStartFetchedAt = SystemClock.elapsedRealtime() - 20_000L
        fetchedAtField.setLong(service, backoffStartFetchedAt)
        maybeRefresh.invoke(service, 0)
        assertTrue("Expected maybeRefreshExitIp to pass cooldown and launch probe", fetchedAtField.getLong(service) > backoffStartFetchedAt)
        scope.coroutineContext[Job]!!.children.toList().forEach { it.join() }
        assertEquals("SuppressedByBackoff must not increment exitIpFailures", 0, failuresField.getInt(service))

        // Actual Failed outcome must increment exitIpFailures.
        ExitIpSnapshot.invalidate()
        MikuCoreBridge.install(RunningBridge)
        MikuSettings.impl = object : MikuSettings.Impl {
            override fun selectedProfileId(): String? = null
            override fun vpnFragment() = error("unused")
            override fun advancedFragment() = error("unused")
            override fun coreFragment() = error("unused")
            override fun proxyCredentials(): Pair<String, String>? = null
            override fun mixedPort(): Int = 10808
        }
        SpeedtestManager.probeClient = OkHttpClient.Builder()
            .addInterceptor { _ -> throw ConnectException("offline") }
            .build()
        val failStartFetchedAt = SystemClock.elapsedRealtime() - 20_000L
        fetchedAtField.setLong(service, failStartFetchedAt)
        maybeRefresh.invoke(service, 0)
        assertTrue("Expected maybeRefreshExitIp to pass cooldown and launch probe", fetchedAtField.getLong(service) > failStartFetchedAt)
        scope.coroutineContext[Job]!!.children.toList().forEach { it.join() }
        assertEquals("Actual Failed outcome must increment exitIpFailures", 1, failuresField.getInt(service))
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
    fun n04_mmkvManagerIndexAndSubscriptionMutatorsAcquireMainLock() {
        val subId = "lock-sub"
        val mainLocks = Round4ShadowMmkv.lockCounts.getOrPut("MAIN") { AtomicInteger(0) }
        val mainDepth = Round4ShadowMmkv.lockDepth.getOrPut("MAIN") { AtomicInteger(0) }

        fun assertAcquiresMainLock(label: String, block: () -> Unit) {
            val before = mainLocks.get()
            block()
            assertTrue("$label must acquire MAIN profile index lock", mainLocks.get() > before)
            assertEquals("$label must release MAIN profile index lock", 0, mainDepth.get())
        }

        assertAcquiresMainLock("encodeSubscription") {
            MmkvManager.encodeSubscription(subId, SubscriptionItem(remarks = "S"))
        }
        assertAcquiresMainLock("encodeServerList") {
            MmkvManager.encodeServerList(mutableListOf("g1", "g2"), subId)
        }
        assertAcquiresMainLock("saveOriginServerList") {
            MmkvManager.saveOriginServerList(subId)
        }
        assertAcquiresMainLock("restoreOriginServerList") {
            assertTrue(MmkvManager.restoreOriginServerList(subId))
        }
        assertAcquiresMainLock("removeFromOriginServerList") {
            MmkvManager.saveOriginServerList(subId)
            MmkvManager.removeFromOriginServerList(listOf("g1"), subId)
        }
        assertAcquiresMainLock("removeSubscription") {
            MmkvManager.removeSubscription(subId)
        }
    }

    // ── N-14 ───────────────────────────────────────────────────────────────

    @Test
    fun n14_groupFileRejectsNullProfileConfigType() {
        val json = """{"type":"group","name":"g","profiles":[{"profile":{"remarks":"ok","configType":null}}]}"""
        val encrypted = MikuRayFileCrypto.encrypt(json, "pw")
        assertThrows(MikuRayFileCrypto.MikuRayCryptoException::class.java) {
            MikuRayGroupFileManager.decryptPayloadFromFile(encrypted, "pw")
        }
    }

    // ── O-04 ───────────────────────────────────────────────────────────────

    @Test
    fun o04_updateCheckerHandlesMissingGsonFieldsWithoutNpe() {
        val sparseRelease = JsonUtil.fromJsonSafe(
            """{"tag_name":"v2.0.0"}""",
            GitHubRelease::class.java,
        )
        assertNotNull(sparseRelease)
        val missingVersion = JsonUtil.fromJsonSafe("""{}""", ReleaseVersionFile::class.java)
        assertNotNull(missingVersion)
        assertNull(missingVersion!!.versionCode)

        val fallbackResult = UpdateCheckerManager.evaluateRelease(
            latestRelease = sparseRelease,
            installedVersion = "1.0.0",
            installedCode = 10L,
            abi = "arm64-v8a",
            fetchVersionJson = { null },
        )
        assertTrue(fallbackResult.hasUpdate)
        assertEquals("2.0.0", fallbackResult.latestVersion)
        assertEquals("", fallbackResult.releaseNotes)
        assertTrue(fallbackResult.releaseUrl.orEmpty().isNotBlank())
        assertFalse(fallbackResult.isPreRelease)

        val nullTagWithVersionJson = JsonUtil.fromJsonSafe(
            """{"assets":[null,{"name":"version.json","browser_download_url":"https://example.com/version.json"},{"name":null}]}""",
            GitHubRelease::class.java,
        )
        val versionDriven = UpdateCheckerManager.evaluateRelease(
            latestRelease = nullTagWithVersionJson,
            installedVersion = "1.0.0",
            installedCode = 10L,
            abi = "arm64-v8a",
            fetchVersionJson = { """{"versionCode":99}""" },
        )
        assertTrue(versionDriven.hasUpdate)
        assertEquals("", versionDriven.latestVersion)
        assertEquals("", versionDriven.releaseNotes)
        assertFalse(versionDriven.isPreRelease)

        val missingVersionCodeFallback = UpdateCheckerManager.evaluateRelease(
            latestRelease = JsonUtil.fromJsonSafe(
                """{"tag_name":"v2.1.0","assets":[{"name":"version.json","browser_download_url":"https://example.com/version.json"}]}""",
                GitHubRelease::class.java,
            ),
            installedVersion = "1.0.0",
            installedCode = 10L,
            abi = "arm64-v8a",
            fetchVersionJson = { """{}""" },
        )
        assertTrue(
            "Missing versionCode in version.json must fall back to SemVer comparison",
            missingVersionCodeFallback.hasUpdate,
        )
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
}
