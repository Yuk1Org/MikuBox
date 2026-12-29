package com.mikubox.mihomo

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.RouteInfo
import android.os.Handler
import android.os.Looper
import com.miku.ray.AppConfig
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.SpeedtestManager
import com.miku.ray.handler.TrafficController
import com.mikubox.mihomo.core.AndroidNetworkBridge
import com.mikubox.mihomo.core.AndroidVpnSettings
import com.mikubox.mihomo.core.CoreOverrides
import com.mikubox.mihomo.core.MihomoCore
import com.mikubox.mihomo.core.MikuRayBridgeContext
import com.mikubox.mihomo.core.MikuRayRoutingMode
import com.mikubox.mihomo.core.VpnRoutes
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.mikubox.mihomo.profile.MihomoTrafficStore
import com.mikubox.mihomo.service.AndroidVpnRouteReadinessHandle
import com.mikubox.mihomo.service.ConnectionStatus
import com.mikubox.mihomo.service.CoreServiceRuntime
import com.mikubox.mihomo.service.ExactLinkAddress
import com.mikubox.mihomo.service.MikuVpnService
import com.mikubox.mihomo.service.ObservedLinkProperties
import com.mikubox.mihomo.service.ObservedRoute
import com.mikubox.mihomo.service.RoutePrefix
import com.mikubox.mihomo.service.VpnController
import com.mikubox.mihomo.service.VpnRouteExpectation
import com.mikubox.mihomo.service.VpnRouteReadinessHandle
import com.mikubox.mihomo.service.VpnRouteReadinessTracker
import com.mikubox.mihomo.service.VpnRouteReadyEvent
import com.mikubox.mihomo.service.isLegacyUnicastRoute
import java.net.ConnectException
import java.net.InetAddress
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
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
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [UiFeedbackShadowMmkv::class])
class VpnRouteReadinessTest {
    private lateinit var context: Application

    private lateinit var origStartCore: (android.content.Context, String, Int, String, String, String) -> Result<Unit>
    private lateinit var origAttachTun: (Int) -> Result<Unit>
    private lateinit var origStopCore: () -> Unit
    private lateinit var origResetDelta: () -> Unit
    private lateinit var origTraffic: () -> MihomoCore.Traffic
    private lateinit var origDnsFn: (List<String>) -> Unit
    private lateinit var origTrafficProvider: () -> MihomoCore.Traffic
    private lateinit var origProxyTrafficProvider: () -> Map<String, MihomoCore.ProxyTraffic>
    private lateinit var origProbeClient: OkHttpClient
    private lateinit var origSetModeFn: (String) -> Boolean
    private lateinit var origSelectExitFn: (String) -> Boolean
    private lateinit var origSelectProxyFn: (String, String) -> Boolean
    private lateinit var origProxiesProvider: () -> Map<String, MihomoCore.Proxy>
    private lateinit var origGroupOrderProvider: () -> List<String>
    private var origBridgeApplication: android.content.Context? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        origStartCore = CoreServiceRuntime.startCore
        origAttachTun = CoreServiceRuntime.attachTun
        origStopCore = CoreServiceRuntime.stopCore
        origResetDelta = CoreServiceRuntime.resetTrafficDelta
        origTraffic = CoreServiceRuntime.traffic
        origDnsFn = AndroidNetworkBridge.updateSystemDnsFn
        origTrafficProvider = MihomoTrafficStore.trafficProvider
        origProxyTrafficProvider = MihomoTrafficStore.proxyTrafficProvider
        origProbeClient = SpeedtestManager.probeClient
        origSetModeFn = MikuRayRoutingMode.setModeFn
        origSelectExitFn = MikuRayRoutingMode.selectGlobalExitFn
        origSelectProxyFn = MikuRayRoutingMode.selectProxyFn
        origProxiesProvider = MikuRayRoutingMode.proxiesProvider
        origGroupOrderProvider = MikuRayRoutingMode.groupOrderProvider
        origBridgeApplication = MikuRayBridgeContext.application

        VpnController.clearPendingRestart()
        VpnController.cancelPendingConnect()
        TrafficController.stop()
        setCompanionFlag("starting", false)
        setCompanionFlag("running", false)
        ConnectionStatus.update(context, ConnectionStatus.Phase.DISCONNECTED)
        shadowOf(context).clearBroadcastIntents()
        shadowOf(context).clearStartedServices()
        MmkvManager.encodeSettings(AppConfig.PREF_VPN_BYPASS_LAN, "2")
        CoreOverrides.setExtra(context, "vpn.ipv6-inbound", "false")

        AndroidNetworkBridge.updateSystemDnsFn = {}
        CoreServiceRuntime.startCore = { _, _, _, _, _, _ -> Result.success(Unit) }
        CoreServiceRuntime.attachTun = { Result.success(Unit) }
        CoreServiceRuntime.stopCore = {}
        CoreServiceRuntime.resetTrafficDelta = {}
        CoreServiceRuntime.traffic = { MihomoCore.Traffic(0, 0, 0, 0, 0, 0) }
        MihomoTrafficStore.trafficProvider = { MihomoCore.Traffic(0, 0, 0, 0, 0, 0) }
        MihomoTrafficStore.proxyTrafficProvider = { emptyMap() }
        MikuRayRoutingMode.setModeFn = { true }
        MikuRayRoutingMode.selectGlobalExitFn = { true }
        MikuRayRoutingMode.selectProxyFn = { _, _ -> true }
        MikuRayRoutingMode.proxiesProvider = { emptyMap() }
        MikuRayRoutingMode.groupOrderProvider = { emptyList() }
        MikuRayBridgeContext.attach(context)
        SpeedtestManager.probeClient = OkHttpClient.Builder()
            .addInterceptor { throw ConnectException("offline") }
            .build()
    }

    @After
    fun tearDown() {
        VpnController.clearPendingRestart()
        VpnController.cancelPendingConnect()
        TrafficController.stop()
        CoreServiceRuntime.executor.submit { CoreServiceRuntime.stopCore = {}; AndroidNetworkBridge.stop() }
            .get(5, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()

        CoreServiceRuntime.startCore = origStartCore
        CoreServiceRuntime.attachTun = origAttachTun
        CoreServiceRuntime.stopCore = origStopCore
        CoreServiceRuntime.resetTrafficDelta = origResetDelta
        CoreServiceRuntime.traffic = origTraffic
        AndroidNetworkBridge.updateSystemDnsFn = origDnsFn
        MihomoTrafficStore.trafficProvider = origTrafficProvider
        MihomoTrafficStore.proxyTrafficProvider = origProxyTrafficProvider
        MikuRayRoutingMode.setModeFn = origSetModeFn
        MikuRayRoutingMode.selectGlobalExitFn = origSelectExitFn
        MikuRayRoutingMode.selectProxyFn = origSelectProxyFn
        MikuRayRoutingMode.proxiesProvider = origProxiesProvider
        MikuRayRoutingMode.groupOrderProvider = origGroupOrderProvider
        MikuRayBridgeContext::class.java.getDeclaredField("application")
            .apply { isAccessible = true }
            .set(MikuRayBridgeContext, origBridgeApplication)
        SpeedtestManager.probeClient = origProbeClient

        setCompanionFlag("starting", false)
        setCompanionFlag("running", false)
        ConnectionStatus.update(context, ConnectionStatus.Phase.DISCONNECTED)
        shadowOf(context).clearBroadcastIntents()
        shadowOf(context).clearStartedServices()
    }

    // ── Matcher tests ──────────────────────────────────────────────────────

    @Test
    fun routeMatcherCoversDefaultDualStackIpv4OnlySplitAndCustomRoutes() {
        // Dual-stack default routes
        val dualSpec = MikuVpnService.TunSpec(
            ipv4Address = "10.10.14.1",
            ipv6Address = "fd00:1::1",
            dnsServers = listOf("1.1.1.1"),
            routes = listOf("0.0.0.0/0", "::/0"),
        )
        val dualExpect = VpnRouteExpectation.fromTunSpec(dualSpec)
        val dualLp = observedLp(
            iface = "tun0",
            addresses = listOf("10.10.14.1/30", "fd00:1::1/126"),
            routes = listOf(
                observedRoute("0.0.0.0/0", "tun0", isUnicast = true, isDefault = true),
                observedRoute("::/0", "tun0", isUnicast = true, isDefault = true),
                observedRoute("10.10.14.0/30", "tun0", isUnicast = true, isDefault = false),
            ),
        )
        assertTrue(dualExpect.matches(dualLp))

        // Missing ::/0 unicast (only unreachable present) fails dual-stack expectation.
        val missingV6Lp = observedLp(
            iface = "tun0",
            addresses = listOf("10.10.14.1/30", "fd00:1::1/126"),
            routes = listOf(
                observedRoute("0.0.0.0/0", "tun0", isUnicast = true, isDefault = true),
                observedRoute("::/0", null, isUnicast = false, isDefault = false),
            ),
        )
        assertFalse(dualExpect.matches(missingV6Lp))

        // IPv4-only ignores ::/0 unreachable.
        val v4OnlySpec = dualSpec.copy(ipv6Address = null, routes = listOf("0.0.0.0/0"))
        val v4OnlyExpect = VpnRouteExpectation.fromTunSpec(v4OnlySpec)
        val v4OnlyLp = observedLp(
            iface = "tun0",
            addresses = listOf("10.10.14.1/30"),
            routes = listOf(
                observedRoute("0.0.0.0/0", "tun0", isUnicast = true, isDefault = true),
                observedRoute("::/0", null, isUnicast = false, isDefault = false),
                observedRoute("10.10.14.0/30", "tun0", isUnicast = true, isDefault = false),
            ),
        )
        assertTrue(v4OnlyExpect.matches(v4OnlyLp))

        // bypassLan="1" split public CIDRs (no 0.0.0.0/0).
        MmkvManager.encodeSettings(AppConfig.PREF_VPN_BYPASS_LAN, "1")
        val splitRoutes = VpnRoutes.selected(context, "mode: rule\n", ipv6 = true)
        assertFalse(splitRoutes.contains("0.0.0.0/0"))
        assertTrue(splitRoutes.containsAll(AndroidVpnSettings.publicRoutes()))
        assertTrue(splitRoutes.contains("2000::/3"))
        val splitExpect = VpnRouteExpectation.fromTunSpec(
            dualSpec.copy(routes = splitRoutes),
        )
        val fullSplitLp = observedLp(
            iface = "tun0",
            addresses = listOf("10.10.14.1/30", "fd00:1::1/126"),
            routes = splitRoutes.map { observedRoute(it, "tun0", isUnicast = true, isDefault = false) },
        )
        assertTrue(splitExpect.matches(fullSplitLp))

        // Drop a single split CIDR -> must not match.
        val partialSplitLp = fullSplitLp.copy(routes = fullSplitLp.routes.dropLast(1))
        assertFalse(splitExpect.matches(partialSplitLp))

        // Custom / profile routes with host-bit normalization.
        val customExpect = VpnRouteExpectation.fromTunSpec(
            v4OnlySpec.copy(routes = listOf("198.18.0.1/15", "2001:0db8::1/32")),
        )
        val normalizedLp = observedLp(
            iface = "tun0",
            addresses = listOf("10.10.14.1/30"),
            routes = listOf(
                observedRoute("198.18.0.0/15", "tun0", isUnicast = true, isDefault = false),
                observedRoute("2001:db8::/32", "tun0", isUnicast = true, isDefault = false),
            ),
        )
        assertTrue(customExpect.matches(normalizedLp))
        assertEquals(RoutePrefix.parseCidr("198.18.0.1/15"), RoutePrefix.parseCidr("198.18.0.0/15"))
        assertEquals(RoutePrefix.parseCidr("2001:0db8::1/32"), RoutePrefix.parseCidr("2001:db8::/32"))
        assertFalse(RoutePrefix.parseCidr("0.0.0.0/0") == RoutePrefix.parseCidr("::/0"))

        // bypassLan="3" custom routes.
        MmkvManager.encodeSettings(AppConfig.PREF_VPN_BYPASS_LAN, "3")
        VpnRoutes.setCustom(context, "10.0.2.2/32, 1.1.1.1/32")
        val mode3Routes = VpnRoutes.selected(context, "mode: rule\n", ipv6 = false)
        val mode3Expect = VpnRouteExpectation.fromTunSpec(v4OnlySpec.copy(routes = mode3Routes))
        assertTrue(
            mode3Expect.matches(
                observedLp(
                    iface = "tun0",
                    addresses = listOf("10.10.14.1/30"),
                    routes = listOf(
                        observedRoute("10.0.2.2/32", "tun0", isUnicast = true, isDefault = false),
                        observedRoute("1.1.1.1/32", "tun0", isUnicast = true, isDefault = false),
                    ),
                ),
            ),
        )
        assertFalse(
            mode3Expect.matches(
                observedLp(
                    iface = "tun0",
                    addresses = listOf("10.10.14.1/30"),
                    routes = listOf(observedRoute("10.0.2.2/32", "tun0", isUnicast = true, isDefault = false)),
                ),
            ),
        )

        // bypassLan="0" with tun.route-address host bits masked.
        MmkvManager.encodeSettings(AppConfig.PREF_VPN_BYPASS_LAN, "0")
        val mode0Routes = VpnRoutes.selected(
            context,
            "tun:\n  route-address:\n    - 198.18.0.1/15\n",
            ipv6 = false,
        )
        val mode0Expect = VpnRouteExpectation.fromTunSpec(v4OnlySpec.copy(routes = mode0Routes))
        assertTrue(
            mode0Expect.matches(
                observedLp(
                    iface = "tun0",
                    addresses = listOf("10.10.14.1/30"),
                    routes = listOf(observedRoute("198.18.0.0/15", "tun0", isUnicast = true, isDefault = false)),
                ),
            ),
        )
    }

    @Test
    fun routeMatcherRejectsMissingInterfaceWrongAddressPartialAndNonUnicastRoutes() {
        val expect = VpnRouteExpectation.fromTunSpec(
            MikuVpnService.TunSpec(
                ipv4Address = "10.10.14.1",
                ipv6Address = null,
                dnsServers = listOf("1.1.1.1"),
                routes = listOf("0.0.0.0/0"),
            ),
        )
        val validRoute = observedRoute("0.0.0.0/0", "tun0", isUnicast = true, isDefault = true)

        // Blank / missing interface.
        assertFalse(expect.matches(observedLp(null, listOf("10.10.14.1/30"), listOf(validRoute))))
        assertFalse(expect.matches(observedLp("  ", listOf("10.10.14.1/30"), listOf(validRoute))))

        // Wrong link address or wrong prefix length (unmasked comparison).
        assertFalse(expect.matches(observedLp("tun0", listOf("10.10.14.2/30"), listOf(validRoute))))
        assertFalse(expect.matches(observedLp("tun0", listOf("10.10.14.0/30"), listOf(validRoute))))
        assertFalse(expect.matches(observedLp("tun0", listOf("10.10.14.1/24"), listOf(validRoute))))

        // Route bound to a different interface.
        assertFalse(
            expect.matches(
                observedLp("tun0", listOf("10.10.14.1/30"), listOf(observedRoute("0.0.0.0/0", "wlan0", true, true))),
            ),
        )

        // Non-unicast / excluded / unreachable route.
        assertFalse(
            expect.matches(
                observedLp("tun0", listOf("10.10.14.1/30"), listOf(observedRoute("0.0.0.0/0", "tun0", false, false))),
            ),
        )

        // Default route without isDefaultRoute flag.
        assertFalse(
            expect.matches(
                observedLp("tun0", listOf("10.10.14.1/30"), listOf(observedRoute("0.0.0.0/0", "tun0", true, false))),
            ),
        )

        // Split halves 0.0.0.0/1 + 128.0.0.0/1 do not satisfy literal 0.0.0.0/0.
        assertFalse(
            expect.matches(
                observedLp(
                    "tun0",
                    listOf("10.10.14.1/30"),
                    listOf(
                        observedRoute("0.0.0.0/1", "tun0", true, false),
                        observedRoute("128.0.0.0/1", "tun0", true, false),
                    ),
                ),
            ),
        )
    }

    @Test
    fun legacyUnicastRouteFiltersNonUnicastTextAndBlankInterface() {
        val unicast = newRouteInfo("0.0.0.0/0", "tun0", RouteInfo.RTN_UNICAST)
        val unreachable = newRouteInfo("::/0", "tun0", RouteInfo.RTN_UNREACHABLE)
        val thrown = newRouteInfo("10.0.0.0/8", "tun0", RouteInfo.RTN_THROW)
        val noIface = newRouteInfo("0.0.0.0/0", null, RouteInfo.RTN_UNICAST)
        assertTrue(isLegacyUnicastRoute(unicast))
        assertFalse(isLegacyUnicastRoute(unreachable))
        assertFalse(isLegacyUnicastRoute(thrown))
        assertFalse(isLegacyUnicastRoute(noIface))
    }

    // ── Tracker state machine tests ────────────────────────────────────────

    @Test
    fun trackerIgnoresPreExistingVpnAndPreEstablishCallbacksAndHandlesFastPublication() {
        val unregisters = AtomicInteger()
        val events = CopyOnWriteArrayList<VpnRouteReadyEvent<String>>()
        val expect = VpnRouteExpectation.fromTunSpec(defaultV4Spec())
        val tracker = VpnRouteReadinessTracker<String>(expect) { unregisters.incrementAndGet() }
        val matchingLp = observedLp(
            iface = "tun0",
            addresses = listOf("10.10.14.1/30"),
            routes = listOf(observedRoute("0.0.0.0/0", "tun0", isUnicast = true, isDefault = true)),
        )

        tracker.markRegistered(preExistingVpns = setOf("old-vpn"))
        // Callback arriving before beginEstablish() is treated as pre-existing.
        tracker.onAvailable("early-stale")
        tracker.onCapabilitiesChanged("early-stale", isVpn = true)
        tracker.onLinkPropertiesChanged("early-stale", matchingLp)

        assertTrue(tracker.beginEstablish())

        // Both ignored networks fail to trigger readiness even if fully matching.
        tracker.onCapabilitiesChanged("old-vpn", isVpn = true)
        tracker.onLinkPropertiesChanged("old-vpn", matchingLp)
        tracker.onLinkPropertiesChanged("early-stale", matchingLp)
        tracker.arm { events.add(it) }
        assertTrue(events.isEmpty())
        assertEquals(0, unregisters.get())

        // Fast publication: new session matches before arm() on a second tracker.
        val fastUnreg = AtomicInteger()
        val fastEvents = CopyOnWriteArrayList<VpnRouteReadyEvent<String>>()
        val fastTracker = VpnRouteReadinessTracker<String>(expect) { fastUnreg.incrementAndGet() }
        fastTracker.markRegistered(preExistingVpns = setOf("old-vpn"))
        fastTracker.beginEstablish()
        fastTracker.onLinkPropertiesChanged("new-vpn", matchingLp) { true }
        assertTrue(fastEvents.isEmpty())
        fastTracker.arm { fastEvents.add(it) }
        assertEquals(listOf(VpnRouteReadyEvent("new-vpn", "tun0")), fastEvents)
        assertEquals(1, fastUnreg.get())

        // Duplicate callbacks after READY never fire again.
        fastTracker.onCapabilitiesChanged("new-vpn", isVpn = true)
        fastTracker.onLinkPropertiesChanged("new-vpn", matchingLp)
        fastTracker.cancel()
        assertEquals(1, fastEvents.size)
        assertEquals(1, fastUnreg.get())
    }

    @Test
    fun trackerOnLostAndRouteRegressionClearReadinessBeforeArm() {
        val unreg = AtomicInteger()
        val events = CopyOnWriteArrayList<VpnRouteReadyEvent<String>>()
        val expect = VpnRouteExpectation.fromTunSpec(defaultV4Spec())
        val matchingLp = observedLp(
            iface = "tun0",
            addresses = listOf("10.10.14.1/30"),
            routes = listOf(observedRoute("0.0.0.0/0", "tun0", isUnicast = true, isDefault = true)),
        )
        val partialLp = matchingLp.copy(routes = emptyList())
        val tracker = VpnRouteReadinessTracker<String>(expect) { unreg.incrementAndGet() }
        tracker.markRegistered(emptySet())
        tracker.beginEstablish()

        // Match, then lose before arm -> arm must not publish.
        tracker.onCapabilitiesChanged("vpn-1", isVpn = true)
        tracker.onLinkPropertiesChanged("vpn-1", matchingLp)
        tracker.onLost("vpn-1")
        tracker.arm { events.add(it) }
        assertTrue(events.isEmpty())

        // Match, then regress to partial routes BEFORE arm -> arm must not publish.
        val regTracker = VpnRouteReadinessTracker<String>(expect) { unreg.incrementAndGet() }
        regTracker.markRegistered(emptySet())
        regTracker.beginEstablish()
        regTracker.onCapabilitiesChanged("vpn-2", isVpn = true)
        regTracker.onLinkPropertiesChanged("vpn-2", matchingLp)
        regTracker.onLinkPropertiesChanged("vpn-2", partialLp)
        regTracker.arm { events.add(it) }
        assertTrue(events.isEmpty())

        // Full update arrives on vpn-2 -> single-shot publish + single unregister.
        regTracker.onLinkPropertiesChanged("vpn-2", matchingLp)
        regTracker.onLinkPropertiesChanged("vpn-2", matchingLp)
        assertEquals(listOf(VpnRouteReadyEvent("vpn-2", "tun0")), events)
        assertEquals(1, unreg.get())
    }

    @Test
    fun androidHandleIgnoresPreExistingVpnAndMatchesLinkPropertiesAndCapabilities() {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val shadowCm = shadowOf(cm)
        val oldVpn = newNetwork(100)
        val newVpn = newNetwork(101)
        val vpnCaps = NetworkCapabilities().apply {
            val shadowCaps = Shadow.extract<ShadowNetworkCapabilities>(this)
            shadowCaps.addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        }
        val matchingLp = LinkProperties().apply {
            interfaceName = "tun0"
            setLinkAddresses(listOf(newLinkAddress("10.10.14.1/30")))
            addRoute(newRouteInfo("0.0.0.0/0", "tun0", RouteInfo.RTN_UNICAST))
            addRoute(newRouteInfo("::/0", "tun0", RouteInfo.RTN_UNREACHABLE))
        }
        val excludedLp = LinkProperties().apply {
            interfaceName = "tun0"
            setLinkAddresses(listOf(newLinkAddress("10.10.14.1/30")))
            addRoute(newRouteInfo("0.0.0.0/0", "tun0", RouteInfo.RTN_THROW))
        }
        shadowCm.addNetwork(
            oldVpn,
            org.robolectric.shadows.ShadowNetworkInfo.newInstance(
                android.net.NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_VPN,
                0,
                true,
                android.net.NetworkInfo.State.CONNECTED,
            ),
        )
        shadowCm.setNetworkCapabilities(oldVpn, vpnCaps)

        val handle = AndroidVpnRouteReadinessHandle(
            connectivityManager = cm,
            handler = Handler(Looper.getMainLooper()),
            expectation = VpnRouteExpectation.fromTunSpec(defaultV4Spec()),
        )
        handle.register()
        handle.beginEstablish()
        val events = CopyOnWriteArrayList<VpnRouteReadyEvent<Network>>()
        handle.arm { events.add(it) }

        val callbacks = shadowCm.networkCallbacks.toList()
        assertEquals(1, callbacks.size)
        val cb = callbacks.single()

        // Pre-existing VPN must be ignored.
        cb.onCapabilitiesChanged(oldVpn, vpnCaps)
        cb.onLinkPropertiesChanged(oldVpn, matchingLp)
        assertTrue(events.isEmpty())

        // Excluded/throw route must not trigger ready.
        cb.onCapabilitiesChanged(newVpn, vpnCaps)
        cb.onLinkPropertiesChanged(newVpn, excludedLp)
        assertTrue(events.isEmpty())

        // Valid unicast default route on new VPN publishes and unregisters.
        cb.onLinkPropertiesChanged(newVpn, matchingLp)
        assertEquals(listOf(VpnRouteReadyEvent(newVpn, "tun0")), events)
        assertTrue(shadowCm.networkCallbacks.isEmpty())
    }

    @Test
    fun androidHandleFailsClosedWhenConnectivityManagerIsNull() {
        val handle = AndroidVpnRouteReadinessHandle(
            connectivityManager = null,
            handler = Handler(Looper.getMainLooper()),
            expectation = VpnRouteExpectation.fromTunSpec(defaultV4Spec()),
        )
        val err = runCatching { handle.register() }.exceptionOrNull()
        assertNotNull(err)
    }

    // ── MikuVpnService integration tests ───────────────────────────────────

    @Test
    fun serviceHoldsConnectingUntilRoutesReadyThenPublishesAllSurfacesAndReplaysRestart() {
        val profile = MihomoProfileStore.create(context, "GateProfile", "mode: rule\nrules:\n  - MATCH,DIRECT\n")
        MihomoProfileStore.select(context, profile.id)
        val handle = FakeRouteHandle()
        val sounds = CopyOnWriteArrayList<Boolean>()
        val service = createService(handle, sounds)

        service.onStartCommand(startIntent(), 0, 1)
        drainExecutorAndMain()

        // Attached, but routes not ready yet -> all three surfaces MUST stay unpublished.
        assertTrue(handle.registered)
        assertTrue(handle.establishBegun)
        assertTrue(handle.armed)
        assertFalse(handle.cancelled)
        assertTrue(MikuVpnService.starting)
        assertFalse(MikuVpnService.running)
        assertEquals(ConnectionStatus.Phase.CONNECTING, ConnectionStatus.phase.value)
        assertEquals(0, countUiBroadcasts(AppConfig.MSG_STATE_START_SUCCESS))
        assertTrue(sounds.isEmpty())

        // Queue a restart while waiting on route readiness.
        VpnController.restart(context)

        // Fire route readiness (and a duplicate callback) -> publish strictly once.
        val vpn = newNetwork(201)
        handle.emitReady(vpn, "tun0")
        handle.emitReady(vpn, "tun0")
        drainExecutorAndMain()

        assertFalse(MikuVpnService.starting)
        assertTrue(MikuVpnService.running)
        assertEquals(ConnectionStatus.Phase.CONNECTED, ConnectionStatus.phase.value)
        assertEquals(1, countUiBroadcasts(AppConfig.MSG_STATE_START_SUCCESS))
        assertEquals(listOf(true), sounds)

        // Queued restart replays after debounce.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        val restartIntent = shadowOf(context).nextStartedService
        assertNotNull("Restart queued during route wait must replay after connect", restartIntent)
        assertEquals(
            MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_RESTART),
            restartIntent!!.action,
        )

        service.onStartCommand(stopIntent(), 0, 2)
        drainExecutorAndMain()
        assertEquals(ConnectionStatus.Phase.DISCONNECTED, ConnectionStatus.phase.value)
    }

    @Test
    fun stopDuringRouteWaitCancelsCallbackTearsDownCoreAndNeverPublishesConnected() {
        val profile = MihomoProfileStore.create(context, "StopDuringWait", "mode: rule\nrules:\n  - MATCH,DIRECT\n")
        MihomoProfileStore.select(context, profile.id)
        val handle = FakeRouteHandle()
        val sounds = CopyOnWriteArrayList<Boolean>()
        val stopCalls = AtomicInteger()
        CoreServiceRuntime.stopCore = { stopCalls.incrementAndGet() }
        val service = createService(handle, sounds)

        service.onStartCommand(startIntent(), 0, 1)
        drainExecutorAndMain()
        assertTrue(handle.armed)
        assertTrue(MikuVpnService.starting)
        assertFalse(MikuVpnService.running)

        // Queue a restart and then stop before route readiness completes.
        VpnController.restart(context)
        service.onStartCommand(stopIntent(), 0, 2)
        // Late callback after stop must be ignored.
        handle.emitReady(newNetwork(202), "tun0")
        drainExecutorAndMain()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))

        assertTrue(handle.cancelled)
        assertEquals(1, stopCalls.get())
        assertFalse(MikuVpnService.starting)
        assertFalse(MikuVpnService.running)
        assertEquals(ConnectionStatus.Phase.DISCONNECTED, ConnectionStatus.phase.value)
        assertEquals(0, countUiBroadcasts(AppConfig.MSG_STATE_START_SUCCESS))
        assertEquals(0, countUiBroadcasts(AppConfig.MSG_STATE_STOP_SUCCESS))
        assertTrue("No connect or disconnect sound when stopped during route wait", sounds.isEmpty())
        assertNull("Stop during route wait must cancel queued restart", shadowOf(context).nextStartedService)
    }

    @Test
    fun revokeDestroyAndTimeoutDuringRouteWaitCancelAndNeverPublishConnected() {
        val profile = MihomoProfileStore.create(context, "AbortCases", "mode: rule\nrules:\n  - MATCH,DIRECT\n")
        MihomoProfileStore.select(context, profile.id)

        // 1. Timeout
        run {
            val handle = FakeRouteHandle()
            val service = createService(handle, CopyOnWriteArrayList())
            val stops = AtomicInteger()
            CoreServiceRuntime.stopCore = { stops.incrementAndGet() }
            service.onStartCommand(startIntent(), 0, 1)
            drainExecutorAndMain()
            assertTrue("Timeout case must reach route wait", handle.armed)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(46_000))
            drainExecutorAndMain()
            drainExecutorAndMain()
            assertTrue(handle.cancelled)
            assertEquals(1, stops.get())
            assertFalse(MikuVpnService.starting)
            assertFalse(MikuVpnService.running)
            assertEquals(ConnectionStatus.Phase.DISCONNECTED, ConnectionStatus.phase.value)
            assertEquals(0, countUiBroadcasts(AppConfig.MSG_STATE_START_SUCCESS))
            assertEquals(1, countUiBroadcasts(AppConfig.MSG_STATE_START_FAILURE))
        }

        // 2. Revoke
        shadowOf(context).clearBroadcastIntents()
        run {
            val handle = FakeRouteHandle()
            val service = createService(handle, CopyOnWriteArrayList())
            val stops = AtomicInteger()
            CoreServiceRuntime.stopCore = { stops.incrementAndGet() }
            service.onStartCommand(startIntent(), 0, 2)
            drainExecutorAndMain()
            assertTrue("Revoke case must reach route wait", handle.armed)
            service.onRevoke()
            drainExecutorAndMain()
            assertTrue(handle.cancelled)
            assertEquals(1, stops.get())
            assertFalse(MikuVpnService.running)
            assertEquals(ConnectionStatus.Phase.DISCONNECTED, ConnectionStatus.phase.value)
            assertEquals(0, countUiBroadcasts(AppConfig.MSG_STATE_START_SUCCESS))
        }

        // 3. Destroy
        shadowOf(context).clearBroadcastIntents()
        run {
            val handle = FakeRouteHandle()
            val service = createService(handle, CopyOnWriteArrayList())
            val stops = AtomicInteger()
            CoreServiceRuntime.stopCore = { stops.incrementAndGet() }
            service.onStartCommand(startIntent(), 0, 3)
            drainExecutorAndMain()
            assertTrue("Destroy case must reach route wait", handle.armed)
            service.onDestroy()
            drainExecutorAndMain()
            assertTrue(handle.cancelled)
            assertEquals(1, stops.get())
            assertFalse(MikuVpnService.running)
            assertEquals(ConnectionStatus.Phase.DISCONNECTED, ConnectionStatus.phase.value)
            assertEquals(0, countUiBroadcasts(AppConfig.MSG_STATE_START_SUCCESS))
        }
    }

    @Test
    fun staleGenerationWaiterCallbackCannotPublishOrCancelNewerSession() {
        val profile = MihomoProfileStore.create(context, "StaleGen", "mode: rule\nrules:\n  - MATCH,DIRECT\n")
        MihomoProfileStore.select(context, profile.id)
        val handles = CopyOnWriteArrayList<FakeRouteHandle>()
        val service = Robolectric.buildService(MikuVpnService::class.java).create().get()
        service.alertBoolPref = { _, d -> d }
        service.connectionSoundHandler = { _, _ -> }
        service.tunnelEstablisher = { 42 }
        service.tunnelCloser = {}
        service.routeReadinessFactory = { FakeRouteHandle().also { handles.add(it) } }

        service.onStartCommand(startIntent(), 0, 1)
        drainExecutorAndMain()
        assertEquals(1, handles.size)
        val first = handles[0]
        val leakedFirstCallback = first.capturedCallback
        assertNotNull(leakedFirstCallback)

        // Stop session 1 and start session 2.
        service.onStartCommand(stopIntent(), 0, 2)
        drainExecutorAndMain()
        service.onStartCommand(startIntent(), 0, 3)
        drainExecutorAndMain()
        assertEquals(2, handles.size)
        val second = handles[1]
        assertTrue(first.cancelled)
        assertFalse(second.cancelled)

        // Invoke the stale generation's captured callback directly.
        leakedFirstCallback!!.invoke(VpnRouteReadyEvent(newNetwork(301), "tun0"))
        drainExecutorAndMain()
        assertTrue("New session must remain CONNECTING after stale callback", MikuVpnService.starting)
        assertFalse("Stale callback must never publish running=true", MikuVpnService.running)
        assertFalse("Stale callback must never cancel newer waiter", second.cancelled)
        assertEquals(0, countUiBroadcasts(AppConfig.MSG_STATE_START_SUCCESS))

        // Session 2's own callback publishes CONNECTED once.
        second.emitReady(newNetwork(302), "tun0")
        drainExecutorAndMain()
        assertTrue(MikuVpnService.running)
        assertEquals(ConnectionStatus.Phase.CONNECTED, ConnectionStatus.phase.value)
        assertEquals(1, countUiBroadcasts(AppConfig.MSG_STATE_START_SUCCESS))

        service.onStartCommand(stopIntent(), 0, 4)
        drainExecutorAndMain()
    }

    @Test
    fun attachTunFailureCancelsRouteWaiterAndNeverPublishesConnected() {
        val profile = MihomoProfileStore.create(context, "AttachFail", "mode: rule\nrules:\n  - MATCH,DIRECT\n")
        MihomoProfileStore.select(context, profile.id)
        val handle = FakeRouteHandle()
        val closed = CopyOnWriteArrayList<Int>()
        CoreServiceRuntime.attachTun = { Result.failure(IllegalStateException("attach failed")) }
        val service = createService(handle, CopyOnWriteArrayList()).apply {
            tunnelCloser = { fd -> closed.add(fd) }
        }

        service.onStartCommand(startIntent(), 0, 1)
        drainExecutorAndMain()
        drainExecutorAndMain()

        assertTrue(handle.registered)
        assertTrue(handle.establishBegun)
        assertTrue(handle.cancelled)
        assertEquals(listOf(42), closed)
        assertFalse(MikuVpnService.running)
        assertFalse(MikuVpnService.starting)
        assertEquals(ConnectionStatus.Phase.DISCONNECTED, ConnectionStatus.phase.value)
        assertEquals(0, countUiBroadcasts(AppConfig.MSG_STATE_START_SUCCESS))
        assertEquals(1, countUiBroadcasts(AppConfig.MSG_STATE_START_FAILURE))
    }

    @Test
    fun androidHandleCancelBeforeRegisterPreventsCallbackLeak() {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val shadowCm = shadowOf(cm)
        val handle = AndroidVpnRouteReadinessHandle(
            connectivityManager = cm,
            handler = Handler(Looper.getMainLooper()),
            expectation = VpnRouteExpectation.fromTunSpec(defaultV4Spec()),
        )
        handle.cancel()
        val err = runCatching { handle.register() }.exceptionOrNull()
        assertNotNull(err)
        assertTrue(shadowCm.networkCallbacks.isEmpty())
    }

    @Test
    fun servicePassesSessionTunSpecToRouteWaiterFactory() {
        val profile = MihomoProfileStore.create(context, "BypassLanSpec", "mode: rule\nrules:\n  - MATCH,DIRECT\n")
        MihomoProfileStore.select(context, profile.id)
        MmkvManager.encodeSettings(AppConfig.PREF_VPN_BYPASS_LAN, "1")
        CoreOverrides.setExtra(context, "vpn.ipv6-inbound", "true")
        val seenSpecs = CopyOnWriteArrayList<MikuVpnService.TunSpec>()
        val handle = FakeRouteHandle()
        val service = createService(handle, CopyOnWriteArrayList()).apply {
            routeReadinessFactory = { spec ->
                seenSpecs.add(spec)
                handle
            }
        }
        service.onStartCommand(startIntent(), 0, 1)
        drainExecutorAndMain()
        assertEquals(1, seenSpecs.size)
        val spec = seenSpecs.single()
        assertFalse(spec.routes.contains("0.0.0.0/0"))
        assertTrue(spec.routes.containsAll(AndroidVpnSettings.publicRoutes()))
        assertTrue(spec.routes.contains("2000::/3"))
        assertNotNull(spec.ipv6Address)
        service.onStartCommand(stopIntent(), 0, 2)
        drainExecutorAndMain()
    }

    // ── Helpers ────────────────────────────────────────────────────────────

    private class FakeRouteHandle : VpnRouteReadinessHandle {
        @Volatile var registered = false
        @Volatile var establishBegun = false
        @Volatile var armed = false
        @Volatile var cancelled = false
        @Volatile var capturedCallback: ((VpnRouteReadyEvent<Network>) -> Unit)? = null
        private val fired = AtomicInteger()

        override fun register() { registered = true }
        override fun beginEstablish() { establishBegun = true }
        override fun arm(onReady: (VpnRouteReadyEvent<Network>) -> Unit) {
            armed = true
            capturedCallback = onReady
        }
        override fun cancel() { cancelled = true }

        fun emitReady(network: Network, iface: String) {
            if (cancelled) return
            if (fired.compareAndSet(0, 1)) {
                capturedCallback?.invoke(VpnRouteReadyEvent(network, iface))
            }
        }
    }

    private fun createService(
        handle: VpnRouteReadinessHandle,
        sounds: MutableList<Boolean>,
    ): MikuVpnService = Robolectric.buildService(MikuVpnService::class.java).create().get().also { service ->
        service.alertBoolPref = { _, d -> d }
        service.connectionSoundHandler = { _, connected -> sounds.add(connected) }
        service.tunnelEstablisher = { 42 }
        service.tunnelCloser = {}
        service.routeReadinessFactory = { handle }
    }

    private fun startIntent() = Intent(context, MikuVpnService::class.java)
        .setAction(MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_START))

    private fun stopIntent() = Intent(context, MikuVpnService::class.java)
        .setAction(MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_STOP))

    private fun drainExecutorAndMain() {
        CoreServiceRuntime.executor.submit {}.get(5, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun countUiBroadcasts(key: Int): Int =
        shadowOf(context).broadcastIntents.count { intent ->
            intent.action == AppConfig.BROADCAST_ACTION_ACTIVITY &&
                intent.getIntExtra("key", -1) == key
        }

    private fun setCompanionFlag(name: String, value: Boolean) {
        MikuVpnService::class.java.getDeclaredField(name).apply { isAccessible = true }.setBoolean(null, value)
    }

    private fun defaultV4Spec() = MikuVpnService.TunSpec(
        ipv4Address = "10.10.14.1",
        ipv6Address = null,
        dnsServers = listOf("1.1.1.1"),
        routes = listOf("0.0.0.0/0"),
    )

    private fun observedLp(
        iface: String?,
        addresses: List<String>,
        routes: List<ObservedRoute>,
    ) = ObservedLinkProperties(
        interfaceName = iface,
        linkAddresses = addresses.mapTo(LinkedHashSet()) { entry ->
            ExactLinkAddress.parse(entry.substringBefore('/'), entry.substringAfter('/').toInt())
        },
        routes = routes,
    )

    private fun observedRoute(
        cidr: String,
        iface: String?,
        isUnicast: Boolean,
        isDefault: Boolean,
    ) = ObservedRoute(
        destination = RoutePrefix.parseCidr(cidr),
        interfaceName = iface,
        isUnicast = isUnicast,
        isDefaultRoute = isDefault,
    )

    private fun newNetwork(netId: Int): Network =
        Network::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .newInstance(netId)

    private fun newLinkAddress(cidr: String): LinkAddress =
        LinkAddress::class.java.getDeclaredConstructor(String::class.java)
            .apply { isAccessible = true }
            .newInstance(cidr)

    private fun newRouteInfo(cidr: String, iface: String?, type: Int): RouteInfo {
        val prefix = IpPrefix::class.java.getDeclaredConstructor(String::class.java)
            .apply { isAccessible = true }
            .newInstance(cidr)
        return RouteInfo::class.java.getDeclaredConstructor(
            IpPrefix::class.java,
            InetAddress::class.java,
            String::class.java,
            Int::class.javaPrimitiveType,
        ).apply { isAccessible = true }.newInstance(prefix, null, iface, type)
    }
}
