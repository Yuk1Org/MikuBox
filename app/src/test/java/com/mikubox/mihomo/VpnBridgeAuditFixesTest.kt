package com.mikubox.mihomo

import android.app.ActivityManager
import android.app.Application
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Looper
import android.os.Process
import androidx.fragment.app.FragmentActivity
import androidx.preference.EditTextPreference
import androidx.preference.SwitchPreferenceCompat
import com.miku.ray.AppConfig
import com.miku.ray.MikuCoreBridge
import com.miku.ray.MikuRouting
import com.miku.ray.R
import com.miku.ray.core.CoreServiceManager
import com.miku.ray.dto.OutboundTrafficStat
import com.miku.ray.handler.ExitIpSnapshot
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.SettingsManager
import com.miku.ray.handler.TrafficController
import com.miku.ray.util.InProcessLogBuffer
import com.miku.ray.util.MessageUtil
import com.mikubox.mihomo.core.AndroidNetworkBridge
import com.mikubox.mihomo.core.AndroidVpnSettings
import com.mikubox.mihomo.core.CoreOverrides
import com.mikubox.mihomo.core.DnsOverrides
import com.mikubox.mihomo.core.MihomoCore
import com.mikubox.mihomo.core.MihomoCoreSettings
import com.mikubox.mihomo.core.MihomoDnsSettings
import com.mikubox.mihomo.core.MihomoSettingsFragment
import com.mikubox.mihomo.core.MihomoTrafficDelta
import com.mikubox.mihomo.core.MihomoVpnSettingsFragment
import com.mikubox.mihomo.core.MikuRayBridgeContext
import com.mikubox.mihomo.core.MikuRayProfileSync
import com.mikubox.mihomo.core.MikuRayRoutingMode
import com.mikubox.mihomo.core.NativeProfileProbe
import com.mikubox.mihomo.core.VpnRoutes
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.mikubox.mihomo.profile.MihomoTrafficStore
import com.mikubox.mihomo.service.ConnectionStatus
import com.mikubox.mihomo.service.CoreServiceRuntime
import com.mikubox.mihomo.service.MikuVpnService
import com.mikubox.mihomo.service.VpnController
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.yaml.snakeyaml.Yaml
import java.lang.reflect.Modifier
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [31],
    application = Application::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.vpn_bridge_audit_fixes_sandbox"],
)
class VpnBridgeAuditFixesTest {

    private lateinit var context: Application
    private lateinit var originalStopCore: () -> Unit
    private lateinit var originalResetTrafficDelta: () -> Unit
    private lateinit var originalSelectProxyFn: (String, String) -> Boolean
    private lateinit var originalUpdateSystemDnsFn: (List<String>) -> Unit
    private var previousCoreBridge: MikuCoreBridge.Impl? = null
    private var previousRoutingImpl: MikuRouting.Impl? = null
    private var previousBridgeContext: Context? = null

    private class RecordingVpnService : VpnService() {
        val underlyingHistory = mutableListOf<List<Network>>()
        override fun setUnderlyingNetworks(networks: Array<Network>?): Boolean {
            underlyingHistory.add(networks?.toList().orEmpty())
            return true
        }
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        originalStopCore = CoreServiceRuntime.stopCore
        originalResetTrafficDelta = CoreServiceRuntime.resetTrafficDelta
        originalSelectProxyFn = MikuRayRoutingMode.selectProxyFn
        originalUpdateSystemDnsFn = AndroidNetworkBridge.updateSystemDnsFn
        previousCoreBridge = MikuCoreBridge::class.java
            .getDeclaredField("impl").apply { isAccessible = true }
            .get(MikuCoreBridge) as MikuCoreBridge.Impl?
        previousRoutingImpl = MikuRouting.impl
        previousBridgeContext = MikuRayBridgeContext::class.java
            .getDeclaredField("application").apply { isAccessible = true }
            .get(MikuRayBridgeContext) as Context?

        UiFeedbackShadowMmkv.reset()
        clearAllPrefs()
        MikuRayBridgeContext.attach(context)
        MikuCoreBridge.install(InertBridge)
        MikuRouting.impl = MikuRayRoutingMode
        MikuRayRoutingMode.onStopped()
        MihomoCoreSettings.clearSessionMixedPort()
        CoreServiceManager.serviceControl = null
        TrafficController.stop()
        TrafficController.setGroupTagsProvider(null)
        TrafficController.setExternalProfileTrafficOwner(false)
        MihomoTrafficDelta.reset()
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
        AndroidNetworkBridge.stop()
        AndroidNetworkBridge.updateSystemDnsFn = originalUpdateSystemDnsFn
        MikuRayRoutingMode.selectProxyFn = originalSelectProxyFn
        MikuRayRoutingMode.onStopped()
        MihomoCoreSettings.clearSessionMixedPort()
        CoreServiceManager.serviceControl = null
        TrafficController.stop()
        TrafficController.setGroupTagsProvider(null)
        TrafficController.setExternalProfileTrafficOwner(false)
        CoreServiceRuntime.stopCore = originalStopCore
        CoreServiceRuntime.resetTrafficDelta = originalResetTrafficDelta
        MihomoTrafficDelta.reset()
        setVpnServiceFlag("running", false)
        setVpnServiceFlag("starting", false)
        VpnController.cancelPendingConnect()
        VpnController.clearPendingRestart()
        ConnectionStatus.update(context, ConnectionStatus.Phase.DISCONNECTED)
        ExitIpSnapshot.invalidate()
        MikuCoreBridge::class.java
            .getDeclaredField("impl").apply { isAccessible = true }
            .set(MikuCoreBridge, previousCoreBridge)
        MikuRouting.impl = previousRoutingImpl
        MikuRayBridgeContext::class.java
            .getDeclaredField("application").apply { isAccessible = true }
            .set(MikuRayBridgeContext, previousBridgeContext)
        UiFeedbackShadowMmkv.reset()
        clearAllPrefs()
        InProcessLogBuffer.clear()
        shadowOf(context).clearBroadcastIntents()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun clearAllPrefs() {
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

    // ── A-01 (P0) ──────────────────────────────────────────────────────────

    @Test
    fun a01_controlReceiverUnregistersOnFailureAndDestroyAndReRegistersOnNewService() {
        MikuCoreBridge.install(RunningBridge)
        val service1 = Robolectric.buildService(MikuVpnService::class.java).create().get()
        CoreServiceManager.announceTunnelStarted(service1)
        assertTrue(
            "Control receiver must be registered after announceTunnelStarted",
            shadowOf(context).hasReceiverForIntent(Intent(AppConfig.BROADCAST_ACTION_SERVICE)),
        )

        // Simulate failed restart: announceStartFailure + onDestroy without announceTunnelStopped.
        CoreServiceManager.announceStartFailure(service1, "invalid custom route")
        assertFalse(
            "announceStartFailure must unregister controlReceiver to avoid IntentReceiverLeaked",
            shadowOf(context).hasReceiverForIntent(Intent(AppConfig.BROADCAST_ACTION_SERVICE)),
        )

        // Also verify onDestroy cleans up even if announceStartFailure wasn't called.
        CoreServiceManager.announceTunnelStarted(service1)
        assertTrue(shadowOf(context).hasReceiverForIntent(Intent(AppConfig.BROADCAST_ACTION_SERVICE)))
        service1.onDestroy()
        assertFalse(
            "MikuVpnService.onDestroy() must unregister controlReceiver",
            shadowOf(context).hasReceiverForIntent(Intent(AppConfig.BROADCAST_ACTION_SERVICE)),
        )

        // Fresh service instance connects and must receive control broadcasts.
        val service2 = Robolectric.buildService(MikuVpnService::class.java).create().get()
        CoreServiceManager.announceTunnelStarted(service2)
        shadowOf(context).clearBroadcastIntents()

        MessageUtil.sendMsg2Service(service2, AppConfig.MSG_REGISTER_CLIENT, "")
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(
            "MSG_REGISTER_CLIENT must receive MSG_STATE_RUNNING on new service after prior start failure",
            1,
            countUiBroadcasts(AppConfig.MSG_STATE_RUNNING),
        )
        CoreServiceManager.announceTunnelStopped(service2)
    }

    // ── A-02 (P0) ──────────────────────────────────────────────────────────

    @Test
    fun a02_duplicateStopDuringTeardownDoesNotStickStatusInDisconnecting() {
        val stopEntered = CountDownLatch(1)
        val allowStopFinish = CountDownLatch(1)
        CoreServiceRuntime.stopCore = {
            stopEntered.countDown()
            check(allowStopFinish.await(5, TimeUnit.SECONDS))
        }
        CoreServiceRuntime.resetTrafficDelta = {}

        val service = createRunningService()
        try {
            // First stop starts teardown and holds CoreServiceRuntime.stopCore.
            MikuVpnService.stop(context, source = "ui-1")
            service.onStartCommand(
                Intent(context, MikuVpnService::class.java)
                    .setAction(MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_STOP)),
                0,
                1,
            )
            assertTrue(stopEntered.await(5, TimeUnit.SECONDS))

            // Second concurrent stop while teardown is still in flight.
            MikuVpnService.stop(context, source = "ui-2")
            service.onStartCommand(
                Intent(context, MikuVpnService::class.java)
                    .setAction(MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_STOP)),
                0,
                2,
            )

            allowStopFinish.countDown()
            CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(
                "Duplicate stop() must still finish in DISCONNECTED, not stay stuck in DISCONNECTING",
                ConnectionStatus.Phase.DISCONNECTED,
                ConnectionStatus.phase.value,
            )
        } finally {
            allowStopFinish.countDown()
        }
    }

    // ── A-03 (P1) ──────────────────────────────────────────────────────────

    @Test
    fun a03_startServiceWhileRunningDoesNotSpinDeferralReplayLoop() {
        val service = createRunningService()
        InProcessLogBuffer.clear()

        service.startService()
        CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
        CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()

        val deferredCount = InProcessLogBuffer.getAllChronological()
            .count { it.contains("start deferred") }
        assertEquals(
            "Calling startService() while already running must not trigger deferral replay loop",
            0,
            deferredCount,
        )
    }

    // ── A-04 (P1) ──────────────────────────────────────────────────────────

    @Test
    fun a04_applyUnderlyingNetworkReAppliesPhysicalNetworkAfterEstablish() {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val wifi = ShadowNetwork.newInstance(301)
        val caps = ShadowNetworkCapabilities.newInstance().apply {
            shadowOf(this).apply {
                addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            }
        }
        shadowOf(cm).addNetwork(wifi, null)
        shadowOf(cm).setNetworkCapabilities(wifi, caps)
        shadowOf(cm).setLinkProperties(wifi, LinkProperties())
        AndroidNetworkBridge.updateSystemDnsFn = {}

        val vpn = Robolectric.buildService(RecordingVpnService::class.java).create().get()
        AndroidNetworkBridge.start(vpn)
        assertEquals("start() applies initial underlying network", listOf(listOf(wifi)), vpn.underlyingHistory)

        // Simulate establishTun() completing: applyUnderlyingNetwork must invoke setUnderlyingNetworks again.
        vpn.underlyingHistory.clear()
        AndroidNetworkBridge.applyUnderlyingNetwork(vpn)
        assertEquals(
            "applyUnderlyingNetwork must push the active physical network after establishTun()",
            listOf(listOf(wifi)),
            vpn.underlyingHistory,
        )

        // A non-owner service must be ignored.
        val other = Robolectric.buildService(RecordingVpnService::class.java).create().get()
        AndroidNetworkBridge.applyUnderlyingNetwork(other)
        assertTrue(other.underlyingHistory.isEmpty())
    }

    // ── A-05 (P1) ──────────────────────────────────────────────────────────

    @Test
    fun a05_trafficDeltaDoesNotEmitPhantomTrafficForCollidingTags() {
        val rejectInput = mapOf(
            "REJECT" to MihomoCore.ProxyTraffic(1000, 100),
            "REJECT-DROP" to MihomoCore.ProxyTraffic(200, 50),
        )
        val firstReject = MihomoTrafficDelta.take(rejectInput)
        val firstRejectArr = JSONArray(firstReject)
        val firstRejectUp = (0 until firstRejectArr.length())
            .map { firstRejectArr.getJSONObject(it) }
            .first { it.getString("tag") == AppConfig.TAG_BLOCKED && it.getString("direction") == AppConfig.UPLINK }
            .getLong("value")
        assertEquals("First tick must sum REJECT + REJECT-DROP", 1200L, firstRejectUp)
        assertEquals(
            "Second tick with unchanged REJECT + REJECT-DROP must emit no phantom traffic",
            "",
            MihomoTrafficDelta.take(rejectInput),
        )

        MihomoTrafficDelta.reset()
        val directInput = mapOf(
            "DIRECT" to MihomoCore.ProxyTraffic(10_000, 0),
            "direct" to MihomoCore.ProxyTraffic(500, 0),
        )
        val firstDirect = JSONArray(MihomoTrafficDelta.take(directInput))
        assertEquals(1, firstDirect.length())
        assertEquals(10_500L, firstDirect.getJSONObject(0).getLong("value"))
        assertEquals(
            "Second tick with unchanged DIRECT + direct must emit no phantom traffic",
            "",
            MihomoTrafficDelta.take(directInput),
        )
    }

    // ── A-06 (P1) ──────────────────────────────────────────────────────────

    @Test
    fun a06_liveDelayAndTrafficAttributeToActiveProfileAndStopClearsActiveProfile() {
        val profileA = MihomoProfileStore.create(context, "ProfileA", "mode: rule\nrules:\n  - MATCH,DIRECT\n")
        val profileB = MihomoProfileStore.create(context, "ProfileB", "mode: rule\nrules:\n  - MATCH,DIRECT\n")
        MihomoProfileStore.select(context, profileA.id)
        MikuRayProfileSync.sync(context)

        // Start tunnel on Profile A, then tap Profile B in UI without reconnecting.
        MikuRayRoutingMode.onStarted(context, profileA.id)
        MihomoProfileStore.select(context, profileB.id)
        MmkvManager.setSelectServer(profileB.id)

        val done = CountDownLatch(1)
        MikuCoreBridge.install(object : MikuCoreBridge.Impl by RunningBridge {
            override fun currentNodeDelay(testUrl: String): Long {
                done.countDown()
                return 88L
            }
        })

        MikuRayProfileSync.refreshRowDetails(context)
        assertTrue(done.await(5, TimeUnit.SECONDS))
        val deadline = System.currentTimeMillis() + 2_000
        while (System.currentTimeMillis() < deadline &&
            MmkvManager.decodeServerAffiliationInfo(profileA.id)?.testDelayMillis != 88L
        ) {
            Thread.sleep(20)
        }

        assertEquals(88L, MmkvManager.decodeServerAffiliationInfo(profileA.id)?.testDelayMillis)
        assertNull(
            "UI-selected profileB must not receive profileA's measured delay",
            MmkvManager.decodeServerAffiliationInfo(profileB.id)?.testDelayMillis?.takeIf { it > 0L },
        )

        // TrafficController attributes to activeProfileId (profileA) when not externally owned.
        MmkvManager.encodeSettings(AppConfig.PREF_TRAFFIC_ENABLED, true)
        TrafficController.tickForTest(
            now = 5_000L,
            statsProvider = {
                listOf(
                    OutboundTrafficStat("HK-01", AppConfig.UPLINK, 500L),
                    OutboundTrafficStat("HK-01", AppConfig.DOWNLINK, 1_500L),
                )
            },
        )
        assertNull(
            "UI-selected profileB must not receive profileA's traffic",
            MmkvManager.decodeServerAffiliationInfo(profileB.id)?.takeIf { it.uplinkTotal > 0L || it.downlinkTotal > 0L },
        )
        assertEquals(500L, MmkvManager.decodeServerAffiliationInfo(profileA.id)?.uplinkTotal)
        assertEquals(1_500L, MmkvManager.decodeServerAffiliationInfo(profileA.id)?.downlinkTotal)

        // When MikuRayProfileSync owns row traffic, TrafficController skips conflicting addProfileTraffic writes,
        // and refreshRowTraffic writes profileA's totals (even after reset to 0/0) without touching profileB.
        TrafficController.setExternalProfileTrafficOwner(true)
        TrafficController.tickForTest(
            now = 8_000L,
            statsProvider = { listOf(OutboundTrafficStat("HK-01", AppConfig.UPLINK, 999L)) },
        )
        assertEquals(
            "TrafficController must not double-write profile traffic when MikuRayProfileSync owns row traffic",
            500L,
            MmkvManager.decodeServerAffiliationInfo(profileA.id)?.uplinkTotal,
        )

        // refreshRowTraffic syncs liveTotals for profileA (0/0 after reset clears stale MMKV values).
        MikuRayProfileSync.refreshRowTraffic(context)
        assertEquals(0L, MmkvManager.decodeServerAffiliationInfo(profileA.id)?.uplinkTotal)
        assertEquals(0L, MmkvManager.decodeServerAffiliationInfo(profileA.id)?.downlinkTotal)

        // Stopping VPN service must clear MikuRayRoutingMode.activeProfileId().
        CoreServiceRuntime.stopCore = {}
        CoreServiceRuntime.resetTrafficDelta = {}
        val service = createRunningService()
        MikuRayRoutingMode.onStarted(context, profileA.id)
        service.onStartCommand(
            Intent(context, MikuVpnService::class.java)
                .setAction(MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_STOP)),
            0,
            1,
        )
        CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull("activeProfileId() must be cleared on stopCore()", MikuRayRoutingMode.activeProfileId())
    }

    // ── A-07 (P1) ──────────────────────────────────────────────────────────

    @Test
    fun a07_probePrepareIgnoresStalePreferredExitAndStripsRespectRules() {
        val yaml = """
            dns:
              enable: true
              respect-rules: true
              nameserver:
                - 1.1.1.1
            proxies:
              - {name: Tokyo, type: socks5, server: 127.0.0.1, port: 1080}
            proxy-groups:
              - {name: Proxy, type: select, proxies: [Tokyo]}
            rules:
              - MATCH,Proxy
        """.trimIndent()

        val (prepared, target) = NativeProfileProbe.prepare(yaml, 18080, preferredExit = "DeletedNode")
        assertEquals("Stale preferredExit must be ignored in favor of valid local group", "Proxy", target)
        assertFalse("Prepared YAML must not reference DeletedNode", prepared.contains("DeletedNode"))

        val parsed = Yaml().load<Map<String, Any?>>(prepared)
        val dns = parsed["dns"] as? Map<*, *>
        assertNotNull(dns)
        assertFalse("dns.respect-rules must be stripped in one-shot global probe", dns!!.containsKey("respect-rules"))
    }

    @Test
    fun a07_probeUnbindsProcessNetworkWhenPrepareThrowsAndLockIsInterruptible() {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        shadowOf(am).setProcesses(
            listOf(
                ActivityManager.RunningAppProcessInfo(
                    "${context.packageName}:probe_delay",
                    Process.myPid(),
                    arrayOf(context.packageName),
                ),
            ),
        )
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val wifi = ShadowNetwork.newInstance(200)
        val caps = ShadowNetworkCapabilities.newInstance().apply {
            shadowOf(this).apply {
                addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            }
        }
        shadowOf(cm).addNetwork(wifi, null)
        shadowOf(cm).setNetworkCapabilities(wifi, caps)
        shadowOf(cm).setLinkProperties(wifi, LinkProperties())
        cm.bindProcessToNetwork(null)

        assertThrows(Throwable::class.java) {
            NativeProfileProbe.delay("- not_a_map", "https://cp.cloudflare.com")
        }
        assertNull(
            "Process network binding must be cleared in finally even when prepare() throws",
            cm.boundNetworkForProcess,
        )

        // Verify lock wait is interruptible (lockInterruptibly) rather than uninterruptible withLock.
        val lockField = NativeProfileProbe::class.java.getDeclaredField("lock").apply { isAccessible = true }
        val lock = lockField.get(NativeProfileProbe) as ReentrantLock
        val thrown = AtomicReference<Throwable?>()
        val started = CountDownLatch(1)
        val finished = CountDownLatch(1)
        lock.lock()
        try {
            val waiter = Thread {
                started.countDown()
                try {
                    NativeProfileProbe.delay("mode: rule", "https://cp.cloudflare.com")
                } catch (t: Throwable) {
                    thrown.set(t)
                } finally {
                    finished.countDown()
                }
            }
            waiter.start()
            assertTrue(started.await(2, TimeUnit.SECONDS))
            Thread.sleep(50)
            waiter.interrupt()
            assertTrue("Blocked probe thread must abort promptly on interrupt", finished.await(2, TimeUnit.SECONDS))
            assertTrue("Expected InterruptedException, got ${thrown.get()}", thrown.get() is InterruptedException)
        } finally {
            lock.unlock()
        }
    }

    // ── A-08 (P1) ──────────────────────────────────────────────────────────

    @Test
    fun a08_vpnRoutesAndEstablishTunSplitDnsAndUseStartupConfig() {
        assertThrows(IllegalArgumentException::class.java) {
            VpnRoutes.parse("[2001:db8::]/32")
        }
        assertThrows(IllegalArgumentException::class.java) {
            VpnRoutes.parse("::ffff:c000:0200/120")
        }

        // Custom mode with only IPv6 routes and ipv6=false must throw instead of silent 0-route bypass.
        MmkvManager.encodeSettings(AppConfig.PREF_VPN_BYPASS_LAN, "3")
        VpnRoutes.setCustom(context, "2000::/3")
        assertThrows(IllegalArgumentException::class.java) {
            VpnRoutes.selected(context, "", ipv6 = false)
        }

        // Profile mode with only IPv6 routes and ipv6=false must fall back to 0.0.0.0/0.
        MmkvManager.encodeSettings(AppConfig.PREF_VPN_BYPASS_LAN, "0")
        val v6OnlyProfile = """
            tun:
              inet6-route-address:
                - 2000::/3
        """.trimIndent()
        assertEquals(listOf("0.0.0.0/0"), VpnRoutes.selected(context, v6OnlyProfile, ipv6 = false))

        // Profile mode with null entry and host bits in CIDR must skip null and mask host bits.
        val hostBitProfile = """
            tun:
              route-address:
                - null
                - 198.18.0.1/15
        """.trimIndent()
        assertEquals(listOf("198.18.0.0/15"), VpnRoutes.selected(context, hostBitProfile, ipv6 = false))

        // Verify buildTunSpec(config) splits IPv4/IPv6 DNS without double-add and uses startup config snapshot.
        val service = Robolectric.buildService(MikuVpnService::class.java).create().get()
        val otherProfile = MihomoProfileStore.create(
            context,
            "Other",
            "tun:\n  route-address:\n    - 10.0.0.0/8\n",
        )
        MihomoProfileStore.select(context, otherProfile.id)
        MmkvManager.encodeSettings(AppConfig.PREF_VPN_BYPASS_LAN, "0")
        MmkvManager.encodeSettings(AppConfig.PREF_VPN_DNS, "1.1.1.1,2606:4700:4700::1111")

        // IPv6 inbound OFF: only IPv4 DNS added, startup config route used (not otherProfile's 10.0.0.0/8).
        CoreOverrides.setExtra(context, "vpn.ipv6-inbound", "false")
        val v4OnlySpec = service.buildTunSpec(hostBitProfile)
        assertEquals(listOf("1.1.1.1"), v4OnlySpec.dnsServers)
        assertEquals(listOf("198.18.0.0/15"), v4OnlySpec.routes)
        assertNull(v4OnlySpec.ipv6Address)

        // IPv6 inbound ON: IPv4 DNS once + IPv6 DNS once (no duplicate).
        CoreOverrides.setExtra(context, "vpn.ipv6-inbound", "true")
        val dualStackSpec = service.buildTunSpec(hostBitProfile)
        assertEquals(listOf("1.1.1.1", "2606:4700:4700::1111"), dualStackSpec.dnsServers)
        assertNotNull(dualStackSpec.ipv6Address)
    }

    // ── A-09 (P1) ──────────────────────────────────────────────────────────

    @Test
    fun a09_dnsOverridesPreservesSpacesAndCoreOverridesSurvivesMalformedJson() {
        DnsOverrides.setNameserver(context, "https://dns.google/dns-query#My Proxy, 1.1.1.1#Fast Group")
        val ns = DnsOverrides.json(context).getJSONArray("nameserver")
        assertEquals(2, ns.length())
        assertEquals("https://dns.google/dns-query#My Proxy", ns.getString(0))
        assertEquals("1.1.1.1#Fast Group", ns.getString(1))

        CoreOverrides.setExtra(context, "hosts", "{invalid")
        CoreOverrides.setExtra(context, "dns.nameserver-policy", "{invalid")
        assertFalse(CoreOverrides.coreJson(context).has("hosts"))
        assertFalse(DnsOverrides.json(context).has("nameserver-policy"))

        // Non-string/non-string-array values must be rejected in MihomoSettingsFragment.
        val host = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        host.setTheme(R.style.AppThemeBase)
        val fragment = MihomoSettingsFragment()
        host.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()

        val hostsPref = fragment.findPreference<EditTextPreference>("hosts")!!
        val policyPref = fragment.findPreference<EditTextPreference>("dns.nameserver-policy")!!
        val fakeIpPref = fragment.findPreference<EditTextPreference>("dns.fake-ip-range")!!

        assertFalse(hostsPref.onPreferenceChangeListener!!.onPreferenceChange(hostsPref, """{"a.com": 123}"""))
        assertFalse(policyPref.onPreferenceChangeListener!!.onPreferenceChange(policyPref, """{"a.com": {"nested": "x"}}"""))
        assertTrue(hostsPref.onPreferenceChangeListener!!.onPreferenceChange(hostsPref, """{"a.com": ["1.2.3.4", "5.6.7.8"]}"""))
        assertFalse(fakeIpPref.onPreferenceChangeListener!!.onPreferenceChange(fakeIpPref, "not-a-cidr"))
        assertFalse(fakeIpPref.onPreferenceChangeListener!!.onPreferenceChange(fakeIpPref, "fc00::/18"))
        assertTrue(fakeIpPref.onPreferenceChangeListener!!.onPreferenceChange(fakeIpPref, "198.18.0.1/16"))
    }

    // ── A-10 (P1) ──────────────────────────────────────────────────────────

    @Test
    fun a10_dnsHijackOmittedWhenUnsetAndInlineDisabledDnsDetected() {
        assertFalse(
            "Fresh prefs must not emit tun.dns-hijack override",
            CoreOverrides.tunJson(context).has("dns-hijack"),
        )
        CoreOverrides.setDnsHijack(context, "")
        assertEquals(0, CoreOverrides.tunJson(context).getJSONArray("dns-hijack").length())

        assertFalse(MihomoDnsSettings.configHasUsableDns("dns: {enable: false}\nproxies: []"))
        assertFalse(MihomoDnsSettings.configHasUsableDns("dns:\n  enable: \"false\"\n  nameserver: [1.1.1.1]"))
        assertFalse(MihomoDnsSettings.configHasDns("dns: # comment\nmode: rule"))
        assertTrue(MihomoDnsSettings.configHasUsableDns("dns:\n  enable: true\n  nameserver: [1.1.1.1]"))
    }

    // ── A-12 (P2) ──────────────────────────────────────────────────────────

    @Test
    fun a12_ensureDefaultSettingsDoesNotClobberDelayTestUrlOrEmptyVpnDns() {
        SettingsManager.initApp(context)
        assertEquals(
            "Unset delay test URL must remain MihomoCoreSettings.DEFAULT_TEST_URL",
            MihomoCoreSettings.DEFAULT_TEST_URL,
            MihomoCoreSettings.testUrl(context),
        )

        MmkvManager.encodeSettings(AppConfig.PREF_VPN_DNS, "")
        SettingsManager.initApp(context)
        assertTrue(
            "Explicitly cleared PREF_VPN_DNS must remain empty",
            AndroidVpnSettings.tunDnsServers(context).isEmpty(),
        )
    }

    // ── A-13 (P2) ──────────────────────────────────────────────────────────

    @Test
    fun a13_ipv6SwitchVisuallySyncsUnsetIpv6InboundSwitch() {
        val host = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        host.setTheme(R.style.AppThemeBase)
        val fragment = MihomoVpnSettingsFragment()
        host.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()

        val ipv6Pref = fragment.findPreference<SwitchPreferenceCompat>("ipv6")!!
        val inboundPref = fragment.findPreference<SwitchPreferenceCompat>("vpn.ipv6-inbound")!!
        assertFalse(ipv6Pref.isChecked)
        assertFalse(inboundPref.isChecked)

        assertTrue(ipv6Pref.onPreferenceChangeListener!!.onPreferenceChange(ipv6Pref, true))
        assertEquals(
            "Unset vpn.ipv6-inbound switch must stay visually synced with ipv6",
            AndroidVpnSettings.ipv6Inbound(context),
            inboundPref.isChecked,
        )
    }

    // ── A-14 (P2) ──────────────────────────────────────────────────────────

    @Test
    fun a14_statsScopeIsVolatileAndForegroundFailureReportsStartFailure() {
        val field = MikuVpnService::class.java.getDeclaredField("statsScope")
        assertTrue(
            "MikuVpnService.statsScope must be @Volatile",
            Modifier.isVolatile(field.modifiers),
        )

        val service = Robolectric.buildService(MikuVpnService::class.java).create().get()
        service.foregroundNotificationStarter = { false }
        shadowOf(context).clearBroadcastIntents()

        service.onStartCommand(
            Intent(context, MikuVpnService::class.java)
                .setAction(MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_START)),
            0,
            1,
        )
        CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(
            "Double foreground-notification failure must broadcast MSG_STATE_START_FAILURE",
            1,
            countUiBroadcasts(AppConfig.MSG_STATE_START_FAILURE),
        )
    }

    // ── A-15 (P2) ──────────────────────────────────────────────────────────

    @Test
    fun a15_routingModeHandlesCorruptCacheRejectsNonSelectableAndAppliesLiveRace() {
        val yaml = """
            proxies:
              - {name: Tokyo, type: socks5, server: 127.0.0.1, port: 1080}
              - {name: Osaka, type: socks5, server: 127.0.0.1, port: 1080}
            proxy-groups:
              - {name: Balance, type: load-balance, proxies: [Tokyo, Osaka]}
              - {name: Chain, type: relay, proxies: [Tokyo, Osaka]}
              - {name: Auto, type: url-test, proxies: [Tokyo, Osaka]}
        """.trimIndent()
        val profile = MihomoProfileStore.create(context, "Sub", yaml)
        MihomoProfileStore.select(context, profile.id)

        // Corrupt cache entry must fall back to configuredOptions without throwing JSONException.
        context.getSharedPreferences("mihomo_routing_choices", Context.MODE_PRIVATE).edit()
            .putString("cache:${profile.id}", JSONObject().put("config", yaml).put("options", JSONArray().put("bad")).toString())
            .commit()
        val state = MikuRayRoutingMode.state()
        assertTrue("Corrupt cache must fall back to configured options", state.options.any { it.name == "Tokyo" })

        // load-balance and relay must not be pinnable/selectable.
        assertFalse(MikuRayRoutingMode.selectGroupMember("Balance", "Tokyo", profile.id))
        assertFalse(MikuRayRoutingMode.selectGroupMember("Chain", "Tokyo", profile.id))
        assertTrue(MikuRayRoutingMode.selectGroupMember("Auto", "Tokyo", profile.id))

        // Post-commit live re-check: tunnel becomes running between pre-commit check and post-commit re-check.
        val appliedLive = mutableListOf<Pair<String, String>>()
        MikuRayRoutingMode.selectProxyFn = { g, m ->
            appliedLive.add(g to m)
            true
        }
        MikuRayRoutingMode.onStarted(context, profile.id)
        appliedLive.clear()
        var callCount = 0
        MikuCoreBridge.install(object : MikuCoreBridge.Impl by InertBridge {
            // Calls 1 (groups()) and 2 (runningAtCheck) see false; call 3 (post-commit re-check) sees true.
            override fun isRunning(): Boolean = (++callCount) >= 3
        })
        assertTrue(MikuRayRoutingMode.selectGroupMember("Auto", "Osaka", profile.id))
        assertEquals(
            "Post-commit live re-check must apply group selection to running core",
            listOf("Auto" to "Osaka"),
            appliedLive,
        )
    }

    // ── A-16 (P2) ──────────────────────────────────────────────────────────

    @Test
    fun a16_sessionMixedPortAndBridgeSystemDnsResetOnStop() {
        CoreServiceRuntime.stopCore = {}
        CoreServiceRuntime.resetTrafficDelta = {}

        MmkvManager.encodeSettings(AppConfig.PREF_DYNAMIC_SOCKS_PORT, true)
        MihomoCoreSettings.prepareMixedPort(context)
        val dynamicPort = MihomoCoreSettings.listeningPort(context)
        assertTrue(dynamicPort in 1..65535)

        val owner = Any()
        CoreServiceRuntime.start(owner, action = { Result.success(Unit) })
        CoreServiceRuntime.stop(owner)

        MmkvManager.encodeSettings(AppConfig.PREF_DYNAMIC_SOCKS_PORT, false)
        CoreOverrides.setMixedPort(context, 10809)
        assertEquals(
            "After core stop, listeningPort() must reflect newly configured mixed-port instead of stale sessionMixedPort",
            10809,
            MihomoCoreSettings.listeningPort(context),
        )

        // AndroidNetworkBridge.stop() must push empty DNS list to clear Go's stale systemResolver
        // and reset lastDns so a subsequent start on a network with empty DNS still updates Go.
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val wifi = ShadowNetwork.newInstance(302)
        val caps = ShadowNetworkCapabilities.newInstance().apply {
            shadowOf(this).apply {
                addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            }
        }
        val lpWithDns = LinkProperties().apply {
            setDnsServers(listOf(InetAddress.getByName("8.8.8.8")))
        }
        shadowOf(cm).addNetwork(wifi, null)
        shadowOf(cm).setNetworkCapabilities(wifi, caps)
        shadowOf(cm).setLinkProperties(wifi, lpWithDns)

        val pushedDns = mutableListOf<List<String>>()
        AndroidNetworkBridge.updateSystemDnsFn = { servers -> pushedDns.add(servers) }

        val vpn = Robolectric.buildService(RecordingVpnService::class.java).create().get()
        AndroidNetworkBridge.start(vpn)
        assertEquals(listOf(listOf("8.8.8.8")), pushedDns)

        AndroidNetworkBridge.stop(vpn)
        assertEquals(
            "AndroidNetworkBridge.stop() must clear Go system DNS with emptyList()",
            listOf(listOf("8.8.8.8"), emptyList()),
            pushedDns,
        )

        // Next session starts with empty DNS servers -> must still push emptyList() (lastDns was null).
        pushedDns.clear()
        shadowOf(cm).setLinkProperties(wifi, LinkProperties())
        AndroidNetworkBridge.start(vpn)
        assertEquals(listOf(emptyList<String>()), pushedDns)
    }

    // ── Helpers ────────────────────────────────────────────────────────────

    private fun createRunningService(): MikuVpnService {
        val service = Robolectric.buildService(MikuVpnService::class.java).create().get()
        service.alertBoolPref = { _, _ -> false }
        service.connectionSoundHandler = { _, _ -> }
        val notification = Notification.Builder(service, MikuVpnService.CHANNEL_ID)
            .setContentTitle("Test VPN")
            .build()
        service.startForeground(1, notification)
        MikuVpnService::class.java.getDeclaredField("tunFd").apply { isAccessible = true }.setInt(service, 42)
        setVpnServiceFlag("running", true)
        setVpnServiceFlag("starting", false)
        ConnectionStatus.update(service, ConnectionStatus.Phase.CONNECTED)
        CoreServiceRuntime.executor.submit {
            CoreServiceRuntime.start(service, action = { Result.success(Unit) })
        }.get(5, TimeUnit.SECONDS)
        TrafficController.setListener(service.trafficListener)
        TrafficController.start()
        CoreServiceManager.announceTunnelStarted(service)
        return service
    }

    private fun setVpnServiceFlag(fieldName: String, value: Boolean) {
        val field = MikuVpnService::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        field.setBoolean(null, value)
    }

    private fun countUiBroadcasts(key: Int): Int =
        shadowOf(context).broadcastIntents.count { intent ->
            intent.action == AppConfig.BROADCAST_ACTION_ACTIVITY &&
                intent.getIntExtra("key", -1) == key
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

    private object RunningBridge : MikuCoreBridge.Impl {
        override fun isRunning(): Boolean = true
        override fun start(config: String): Boolean = false
        override fun stop(): Boolean = false
        override fun version(): String = ""
        override fun measureDelay(config: String, testUrl: String): Long = -1L
        override fun currentNodeDelay(testUrl: String): Long = -1L
        override fun outboundTrafficStats(): String = ""
    }
    @Test
    fun onStartCommandAlwaysSatisfiesForegroundContractBeforeEarlyReturnOrStop() {
        val service = Robolectric.buildService(MikuVpnService::class.java).create().get()
        service.alertBoolPref = { _, _ -> false }
        service.connectionSoundHandler = { _, _ -> }
        CoreServiceRuntime.stopCore = {}
        CoreServiceRuntime.resetTrafficDelta = {}

        val cases = listOf(
            Triple(MikuVpnService.ACTION_STOP, false, false),
            Triple(MikuVpnService.ACTION_STOP, true, false),
            Triple(MikuVpnService.ACTION_RESTART, false, true),
            Triple(MikuVpnService.ACTION_RESTART, false, false),
            Triple(MikuVpnService.ACTION_REFRESH, false, false),
            Triple(MikuVpnService.ACTION_REFRESH, false, true),
            Triple(MikuVpnService.ACTION_START, false, true),
        )
        for ((action, running, starting) in cases) {
            var foregroundCalls = 0
            service.foregroundNotificationStarter = { foregroundCalls++; true }
            service.javaClass.getDeclaredField("running").apply { isAccessible = true }.setBoolean(service, running)
            service.javaClass.getDeclaredField("starting").apply { isAccessible = true }.setBoolean(service, starting)
            service.javaClass.getDeclaredField("stopping").apply { isAccessible = true }.setBoolean(service, false)
            val field = MikuVpnService::class.java.getDeclaredField("tunFd").apply { isAccessible = true }
            val hasTun = action == MikuVpnService.ACTION_RESTART && running == false && starting == false
            field.setInt(service, if (hasTun) 42 else com.mikubox.mihomo.core.MihomoCore.NO_TUN)
            if (hasTun) {
                CoreServiceRuntime.executor.submit {
                    CoreServiceRuntime.start(service, action = { Result.success(Unit) })
                }.get(5, TimeUnit.SECONDS)
            }

            service.onStartCommand(
                Intent(context, MikuVpnService::class.java)
                    .setAction(MikuVpnService.vpnAction(context.packageName, action)),
                0,
                100,
            )
            assertTrue(
                "action=$action (running=$running, starting=$starting) must call startForeground before returning",
                foregroundCalls >= 1,
            )
        }
        service.javaClass.getDeclaredField("running").apply { isAccessible = true }.setBoolean(service, false)
        service.javaClass.getDeclaredField("starting").apply { isAccessible = true }.setBoolean(service, false)
        service.javaClass.getDeclaredField("stopping").apply { isAccessible = true }.setBoolean(service, false)
    }
}
