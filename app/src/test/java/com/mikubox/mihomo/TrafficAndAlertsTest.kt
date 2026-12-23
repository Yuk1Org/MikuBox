package com.mikubox.mihomo

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import com.miku.ray.AppConfig
import com.miku.ray.MikuCoreBridge
import com.miku.ray.dto.OutboundTrafficStat
import com.miku.ray.handler.ExitIpSnapshot
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.TrafficController
import com.mikubox.mihomo.core.MihomoCore
import com.mikubox.mihomo.core.MihomoTrafficDelta
import com.mikubox.mihomo.core.MikuRayCoreBridge
import com.mikubox.mihomo.core.resolveTrafficGroupNames
import com.mikubox.mihomo.service.MikuVpnService
import com.mikubox.mihomo.service.notifyConnectionSound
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28],
    application = Application::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.traffic_and_alerts_sandbox"],
)
class TrafficAndAlertsTest {

    private lateinit var context: Context
    private lateinit var originalLocale: Locale

    @Before
    fun setUp() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        context = RuntimeEnvironment.getApplication()
        UiFeedbackShadowMmkv.reset()
        TrafficController.stop()
        TrafficController.setGroupTagsProvider(null)
        MikuRayCoreBridge.invalidateTrafficGroupCache()
        ExitIpSnapshot.invalidate()
    }

    @After
    fun tearDown() {
        MmkvManager.clearTotalTrafficDataAndHistory()
        TrafficController.stop()
        TrafficController.setGroupTagsProvider(null)
        MikuRayCoreBridge.trafficDeltaProvider = { MihomoTrafficDelta.take() }
        MikuRayCoreBridge.proxiesProvider = { MihomoCore.proxies() }
        MikuRayCoreBridge.groupOrderProvider = { MihomoCore.groupOrder() }
        MikuRayCoreBridge.invalidateTrafficGroupCache()
        ExitIpSnapshot.invalidate()
        MikuCoreBridge.install(InertBridge)
        Locale.setDefault(originalLocale)
    }

    @Test
    fun multiHopChainTrafficIsCountedOnceAcrossCoreBridgeSeam() {
        val rawStats = """
            GLOBAL,uplink,1000
            GLOBAL,downlink,2000
            SELECT,uplink,1000
            SELECT,downlink,2000
            AUTO,uplink,1000
            AUTO,downlink,2000
            HK-01,uplink,1000
            HK-01,downlink,2000
            direct,uplink,300
            direct,downlink,400
            block,uplink,999
        """.trimIndent()
        val proxyLoads = AtomicInteger(0)
        MikuRayCoreBridge.trafficDeltaProvider = { rawStats }
        MikuRayCoreBridge.proxiesProvider = {
            proxyLoads.incrementAndGet()
            mapOf(
                "GLOBAL" to MihomoCore.Proxy("GLOBAL", "Selector", "SELECT", listOf("SELECT", "HK-01"), 0, true),
                "SELECT" to MihomoCore.Proxy("SELECT", "Selector", "AUTO", listOf("AUTO"), 0, true),
                "HK-01" to MihomoCore.Proxy("HK-01", "Shadowsocks", null, emptyList(), 42, true),
            )
        }
        MikuRayCoreBridge.groupOrderProvider = { listOf("SELECT", "AUTO") }
        MikuCoreBridge.install(MikuRayCoreBridge)

        var recorded: List<Long>? = null
        TrafficController.setListener(object : TrafficController.Listener {
            override fun onTraffic(
                proxyUplink: Long,
                proxyDownlink: Long,
                directUplink: Long,
                directDownlink: Long,
                intervalMs: Long,
            ) {
                recorded = listOf(proxyUplink, proxyDownlink, directUplink, directDownlink, intervalMs)
            }
        })

        val result = TrafficController.dispatchTick(now = 4_000L)
        assertNotNull(result)
        assertEquals(listOf(1_000L, 2_000L, 300L, 400L, 3_000L), recorded)
        assertEquals(1, proxyLoads.get())

        // Cached group names are reused until explicitly invalidated.
        TrafficController.dispatchTick(now = 7_000L)
        assertEquals(1, proxyLoads.get())

        // After invalidation, a newly introduced group name is fetched and filtered.
        MikuRayCoreBridge.proxiesProvider = {
            proxyLoads.incrementAndGet()
            mapOf(
                "GLOBAL" to MihomoCore.Proxy("GLOBAL", "Selector", "NEW_GROUP", listOf("NEW_GROUP", "HK-01"), 0, true),
                "NEW_GROUP" to MihomoCore.Proxy("NEW_GROUP", "URLTest", "HK-01", listOf("HK-01"), 0, true),
                "HK-01" to MihomoCore.Proxy("HK-01", "Shadowsocks", null, emptyList(), 42, true),
            )
        }
        MikuRayCoreBridge.groupOrderProvider = { listOf("NEW_GROUP") }
        MikuRayCoreBridge.trafficDeltaProvider = {
            """
                NEW_GROUP,uplink,750
                HK-01,uplink,750
            """.trimIndent()
        }
        MikuRayCoreBridge.invalidateTrafficGroupCache()
        val afterInvalidation = TrafficController.dispatchTick(now = 10_000L)
        assertEquals(2, proxyLoads.get())
        assertEquals(750L, afterInvalidation!!.first.proxyUplink)
    }

    @Test
    fun trafficTickCountsDirectBytesInDailyAndAllTimeUsage() {
        MmkvManager.clearTotalTrafficDataAndHistory()
        com.miku.ray.util.SearchBarChipMode.save(com.miku.ray.util.SearchBarChipMode.TOTAL_TRAFFIC)
        val stats = listOf(
            OutboundTrafficStat("DIRECT", AppConfig.UPLINK, 1_000L),
            OutboundTrafficStat("DIRECT", AppConfig.DOWNLINK, 2_500L),
        )

        TrafficController.tickForTest(now = 10_000L, statsProvider = { stats })

        assertEquals(1_000L to 2_500L, MmkvManager.getTodayTrafficDetail())
        assertEquals(1_000L to 2_500L, MmkvManager.getTotalTrafficDetail())
    }

    @Test
    fun trafficControllerExcludesGroupTagsNormalizesBuiltinsAndSumsLeaves() {
        val stats = listOf(
            OutboundTrafficStat("GLOBAL", AppConfig.UPLINK, 2_000L),
            OutboundTrafficStat("SELECT", AppConfig.UPLINK, 2_000L),
            OutboundTrafficStat("AUTO", AppConfig.UPLINK, 1_000L),
            OutboundTrafficStat("HK-01", AppConfig.UPLINK, 1_000L),
            OutboundTrafficStat("JP-01", AppConfig.UPLINK, 1_000L),
            OutboundTrafficStat("HK-01", AppConfig.DOWNLINK, 500L),
            OutboundTrafficStat("JP-01", AppConfig.DOWNLINK, 700L),
            OutboundTrafficStat("DIRECT", AppConfig.UPLINK, 250L),
            OutboundTrafficStat("direct", AppConfig.DOWNLINK, 350L),
            OutboundTrafficStat("REJECT", AppConfig.UPLINK, 999L),
            OutboundTrafficStat("REJECT-DROP", AppConfig.DOWNLINK, 888L),
            OutboundTrafficStat(AppConfig.TAG_BLOCKED, AppConfig.UPLINK, 777L),
        )
        val totals = TrafficController.aggregateOutboundStats(
            stats = stats,
            groupTags = setOf("SELECT", "AUTO"),
        )
        assertEquals(2_000L, totals.proxyUplink)
        assertEquals(1_200L, totals.proxyDownlink)
        assertEquals(250L, totals.directUplink)
        assertEquals(350L, totals.directDownlink)
    }

    @Test
    fun resolveTrafficGroupNamesClassifiesGroupsAndPreservesLeaves() {
        val proxies = mapOf(
            "GLOBAL" to MihomoCore.Proxy("GLOBAL", "Selector", "SELECT", listOf("SELECT", "HK-01"), 0, true),
            "SELECT" to MihomoCore.Proxy("SELECT", "Selector", "AUTO", listOf("AUTO"), 0, true),
            "EMPTY_GROUP" to MihomoCore.Proxy("EMPTY_GROUP", "Fallback", null, emptyList(), 0, false),
            "HK-01" to MihomoCore.Proxy("HK-01", "Shadowsocks", null, emptyList(), 42, true),
            "DIRECT" to MihomoCore.Proxy("DIRECT", "Direct", null, emptyList(), 0, true),
            "REJECT" to MihomoCore.Proxy("REJECT", "Reject", null, emptyList(), 0, false),
        )
        val groups = resolveTrafficGroupNames(proxies, groupOrder = listOf("AUTO"))
        assertTrue(groups.containsAll(listOf("GLOBAL", "SELECT", "AUTO", "EMPTY_GROUP")))
        assertFalse("HK-01" in groups)
        assertFalse("DIRECT" in groups)
        assertFalse("REJECT" in groups)
    }

    @Test
    fun sameMillisecondTicksProducePositiveIntervalAndExactGuardedSpeeds() {
        var firstInterval = 0L
        var secondInterval = 0L
        TrafficController.setGroupTagsProvider { setOf("GLOBAL", "SELECT") }
        TrafficController.setListener(object : TrafficController.Listener {
            private var count = 0
            override fun onTraffic(
                proxyUplink: Long,
                proxyDownlink: Long,
                directUplink: Long,
                directDownlink: Long,
                intervalMs: Long,
            ) {
                if (count++ == 0) firstInterval = intervalMs else secondInterval = intervalMs
            }
        })

        val stats = listOf(
            OutboundTrafficStat("GLOBAL", AppConfig.UPLINK, 500L),
            OutboundTrafficStat("SELECT", AppConfig.UPLINK, 500L),
            OutboundTrafficStat("HK-01", AppConfig.UPLINK, 500L),
        )
        val first = TrafficController.dispatchTick(now = 10_000L, statsProvider = { stats })!!
        val second = TrafficController.dispatchTick(now = 10_000L, statsProvider = { stats })!!
        assertEquals(3_000L, firstInterval)
        assertEquals(1L, secondInterval)
        assertEquals(500L, first.first.proxyUplink)
        assertEquals(500L, second.first.proxyUplink)

        assertEquals(0L, TrafficController.computeSpeedBps(bytes = 0L, intervalMs = 0L))
        assertEquals(1_000_000L, TrafficController.computeSpeedBps(bytes = 1_000L, intervalMs = 0L))
        assertEquals(1_000_000L, TrafficController.computeSpeedBps(bytes = 1_000L, intervalMs = -50L))
    }

    @Test
    fun sessionNotificationUsesSessionCountersNotProcessTotals() {
        val service = createService(
            prefs = mapOf(
                AppConfig.PREF_SPEED_ENABLED to false,
                AppConfig.PREF_SHOW_GROUP_NAME_NOTIFICATION to false,
                AppConfig.PREF_HIDE_DIRECT_TRAFFIC_NOTIFICATION to false,
            ),
            profileName = "Home",
            groupName = "Work",
        )
        val traffic = MihomoCore.Traffic(
            uploadPerSecond = 0L,
            downloadPerSecond = 0L,
            uploadTotal = 500L * 1024L * 1024L,
            downloadTotal = 900L * 1024L * 1024L,
            uploadSession = 1024L,
            downloadSession = 2048L,
        )
        service.updateStatsNotification(traffic, request = 0)

        val notification = postedNotification()
        val bigText = notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
        assertTrue("Expected session line in '$bigText'", bigText.contains("Session ↑1.0 KB ↓2.0 KB"))
        assertFalse("Must not display process-lifetime totals in '$bigText'", bigText.contains("Session ↑500.0 MB ↓900.0 MB"))
        assertEquals("Home", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    }

    @Test
    fun alertPrefsDefaultSpeedOnAndControlSpeedGroupAndDirectTraffic() {
        val traffic = MihomoCore.Traffic(
            uploadPerSecond = 0L,
            downloadPerSecond = 0L,
            uploadTotal = 10_000L,
            downloadTotal = 20_000L,
            uploadSession = 4_096L,
            downloadSession = 8_192L,
        )

        // 0. Preference XML and service default PREF_SPEED_ENABLED to true.
        assertEquals("true", prefDefaultValueFromXml(AppConfig.PREF_SPEED_ENABLED))
        val defaultPrefsService = createService(
            prefs = emptyMap(),
            profileName = "Tokyo",
            groupName = "Work",
            proxyUpBps = 1_000L,
            proxyDownBps = 2_000L,
            directUpBps = 300L,
            directDownBps = 400L,
        )
        defaultPrefsService.updateStatsNotification(traffic, request = 0)
        val defaultNotif = postedNotification()
        assertEquals("↑1.3 KB/s ↓2.3 KB/s", defaultNotif.extras.getCharSequence(Notification.EXTRA_TEXT).toString())

        // 1. Speed disabled suppresses live speed text and direct traffic stats.
        val speedOff = createService(
            prefs = mapOf(
                AppConfig.PREF_SPEED_ENABLED to false,
                AppConfig.PREF_SHOW_GROUP_NAME_NOTIFICATION to false,
                AppConfig.PREF_HIDE_DIRECT_TRAFFIC_NOTIFICATION to false,
            ),
            profileName = "Tokyo",
            groupName = "Work",
            proxyUpBps = 1_000L,
            proxyDownBps = 2_000L,
            directUpBps = 300L,
            directDownBps = 400L,
        )
        speedOff.updateStatsNotification(traffic, request = 0)
        val offNotif = postedNotification()
        assertEquals("Connected", offNotif.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        val offBigText = offNotif.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
        assertFalse(offBigText.contains("/s"))
        assertFalse(offBigText.contains("proxy:"))
        assertFalse(offBigText.contains("direct:"))

        // 2. Speed enabled + show group name + show direct traffic stays consistent across collapsed and expanded views.
        val allOn = createService(
            prefs = mapOf(
                AppConfig.PREF_SPEED_ENABLED to true,
                AppConfig.PREF_SHOW_GROUP_NAME_NOTIFICATION to true,
                AppConfig.PREF_HIDE_DIRECT_TRAFFIC_NOTIFICATION to false,
            ),
            profileName = "Tokyo",
            groupName = "Work",
            proxyUpBps = 1_000L,
            proxyDownBps = 2_000L,
            directUpBps = 300L,
            directDownBps = 400L,
        )
        allOn.updateStatsNotification(traffic, request = 0)
        val onNotif = postedNotification()
        assertEquals("Tokyo (Work)", onNotif.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("↑1.3 KB/s ↓2.3 KB/s", onNotif.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        val onBigText = onNotif.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
        assertTrue(onBigText.contains("proxy: ↑1.0 KB/s ↓2.0 KB/s"))
        assertTrue(onBigText.contains("direct: ↑300.0 B/s ↓400.0 B/s"))

        // 3. Speed enabled + hide direct traffic omits direct stats from text and expanded body.
        val hideDirect = createService(
            prefs = mapOf(
                AppConfig.PREF_SPEED_ENABLED to true,
                AppConfig.PREF_SHOW_GROUP_NAME_NOTIFICATION to true,
                AppConfig.PREF_HIDE_DIRECT_TRAFFIC_NOTIFICATION to true,
            ),
            profileName = "Tokyo",
            groupName = "Work",
            proxyUpBps = 1_000L,
            proxyDownBps = 2_000L,
            directUpBps = 300L,
            directDownBps = 400L,
        )
        hideDirect.updateStatsNotification(traffic, request = 0)
        val hideNotif = postedNotification()
        assertEquals("↑1.0 KB/s ↓2.0 KB/s", hideNotif.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        val hideBigText = hideNotif.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
        assertTrue(hideBigText.contains("proxy: ↑1.0 KB/s ↓2.0 KB/s"))
        assertFalse(hideBigText.contains("direct:"))
        assertFalse(hideBigText.contains("300.0 B/s"))
    }

    @Test
    fun soundOnConnectPreferenceGatesConnectAndDisconnectPlayback() {
        val connectCalls = AtomicInteger(0)
        val disconnectCalls = AtomicInteger(0)

        notifyConnectionSound(
            connected = true,
            soundEnabled = false,
            playConnect = { connectCalls.incrementAndGet() },
            playDisconnect = { disconnectCalls.incrementAndGet() },
        )
        notifyConnectionSound(
            connected = false,
            soundEnabled = false,
            playConnect = { connectCalls.incrementAndGet() },
            playDisconnect = { disconnectCalls.incrementAndGet() },
        )
        assertEquals(0, connectCalls.get())
        assertEquals(0, disconnectCalls.get())

        notifyConnectionSound(
            connected = true,
            soundEnabled = true,
            playConnect = { connectCalls.incrementAndGet() },
            playDisconnect = { disconnectCalls.incrementAndGet() },
        )
        notifyConnectionSound(
            connected = false,
            soundEnabled = true,
            playConnect = { connectCalls.incrementAndGet() },
            playDisconnect = { disconnectCalls.incrementAndGet() },
        )
        assertEquals(1, connectCalls.get())
        assertEquals(1, disconnectCalls.get())
    }

    @Test
    fun emitConnectionSoundRespectsSoundOnConnectPreference() {
        val events = mutableListOf<Boolean>()
        val service = createService(
            prefs = mapOf(AppConfig.PREF_SOUND_ON_CONNECT to true),
            onSound = { _, connected -> events.add(connected) },
        )

        service.emitConnectionSound(connected = true)
        service.emitConnectionSound(connected = false)
        assertEquals(listOf(true, false), events)

        events.clear()
        service.alertBoolPref = { key, default ->
            if (key == AppConfig.PREF_SOUND_ON_CONNECT) false else default
        }
        service.emitConnectionSound(connected = true)
        service.emitConnectionSound(connected = false)
        assertTrue(events.isEmpty())
    }

    private fun createService(
        prefs: Map<String, Boolean>,
        profileName: String? = null,
        groupName: String? = null,
        proxyUpBps: Long = 0L,
        proxyDownBps: Long = 0L,
        directUpBps: Long = 0L,
        directDownBps: Long = 0L,
        onSound: ((Context, Boolean) -> Unit)? = null,
    ): MikuVpnService {
        val service = Robolectric.buildService(MikuVpnService::class.java).create().get()
        service.alertBoolPref = { key, default -> prefs[key] ?: default }
        service.connectionSoundHandler = onSound ?: { _, _ -> }
        service.activeProfileName = profileName
        service.activeGroupName = groupName
        service.trafficListener.onTraffic(
            proxyUplink = proxyUpBps,
            proxyDownlink = proxyDownBps,
            directUplink = directUpBps,
            directDownlink = directDownBps,
            intervalMs = 1_000L,
        )
        return service
    }

    private fun prefDefaultValueFromXml(prefKey: String): String? {
        val parser = context.resources.getXml(R.xml.pref_ui_alerts)
        val androidNs = "http://schemas.android.com/apk/res/android"
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.getAttributeValue(androidNs, "key") == prefKey) {
                return parser.getAttributeValue(androidNs, "defaultValue")
            }
            event = parser.next()
        }
        return null
    }

    private fun postedNotification(): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)
        val notifications = shadowOf(manager).allNotifications
        assertEquals("Expected foreground stats notification to be posted", 1, notifications.size)
        return notifications.single()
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
}
