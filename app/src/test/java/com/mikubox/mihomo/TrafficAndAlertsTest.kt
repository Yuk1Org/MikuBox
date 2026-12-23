package com.mikubox.mihomo

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import com.miku.ray.AppConfig
import com.miku.ray.MikuCoreBridge
import com.miku.ray.dto.OutboundTrafficStat
import com.miku.ray.extension.toSpeedString
import com.miku.ray.extension.toTrafficString
import com.miku.ray.handler.ExitIpSnapshot
import com.miku.ray.handler.TrafficController
import com.mikubox.mihomo.core.MihomoCore
import com.mikubox.mihomo.core.filterLeafTrafficStats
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class TrafficAndAlertsTest {

    private lateinit var context: Context
    private lateinit var defaultAlertBoolPref: (String, Boolean) -> Boolean
    private lateinit var defaultConnectionSoundHandler: (Context, Boolean) -> Unit

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        TrafficController.stop()
        TrafficController.setGroupTagsProvider(null)
        ExitIpSnapshot.invalidate()
        val probe = Robolectric.buildService(MikuVpnService::class.java).create().get()
        defaultAlertBoolPref = probe.alertBoolPref
        defaultConnectionSoundHandler = probe.connectionSoundHandler
    }

    @After
    fun tearDown() {
        TrafficController.stop()
        TrafficController.setGroupTagsProvider(null)
        ExitIpSnapshot.invalidate()
        MikuCoreBridge.install(InertBridge)
    }

    @Test
    fun multiHopChainTrafficIsCountedOnceAcrossCoreBridgeSeam() {
        val fakeStats = """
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
        val groupNames = setOf("GLOBAL", "SELECT", "AUTO")
        val filtered = filterLeafTrafficStats(fakeStats, groupNames)
        MikuCoreBridge.install(object : MikuCoreBridge.Impl by InertBridge {
            override fun outboundTrafficStats(): String = filtered
        })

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
    }

    @Test
    fun trafficControllerExcludesGroupTagsAndSumsDistinctLeafNodes() {
        val stats = listOf(
            OutboundTrafficStat("GLOBAL", AppConfig.UPLINK, 2_000L),
            OutboundTrafficStat("SELECT", AppConfig.UPLINK, 2_000L),
            OutboundTrafficStat("AUTO", AppConfig.UPLINK, 1_000L),
            OutboundTrafficStat("HK-01", AppConfig.UPLINK, 1_000L),
            OutboundTrafficStat("JP-01", AppConfig.UPLINK, 1_000L),
            OutboundTrafficStat("HK-01", AppConfig.DOWNLINK, 500L),
            OutboundTrafficStat("JP-01", AppConfig.DOWNLINK, 700L),
            OutboundTrafficStat(AppConfig.TAG_DIRECT, AppConfig.UPLINK, 250L),
            OutboundTrafficStat(AppConfig.TAG_DIRECT, AppConfig.DOWNLINK, 350L),
            OutboundTrafficStat(AppConfig.TAG_BLOCKED, AppConfig.UPLINK, 999L),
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
    fun sameMillisecondTicksProducePositiveIntervalAndFiniteSpeeds() {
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

        val zeroSpeed = TrafficController.computeSpeedBps(bytes = 0L, intervalMs = 0L)
        val finiteSpeed = TrafficController.computeSpeedBps(bytes = 1_000L, intervalMs = 0L)
        val negativeWindowSpeed = TrafficController.computeSpeedBps(bytes = 1_000L, intervalMs = -50L)
        assertEquals(0L, zeroSpeed)
        assertTrue(finiteSpeed > 0L && finiteSpeed < Long.MAX_VALUE)
        assertTrue(negativeWindowSpeed > 0L && negativeWindowSpeed < Long.MAX_VALUE)

        val text = TrafficController.formatSpeedText(upBytes = 1_000L, downBytes = 0L, intervalMs = 0L)
        assertFalse(text.contains("Infinity", ignoreCase = true))
        assertFalse(text.contains("NaN", ignoreCase = true))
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
        val expectedSession = service.getString(
            R.string.vpn_notification_session,
            1024L.toTrafficString(),
            2048L.toTrafficString(),
        )
        val forbiddenTotals = service.getString(
            R.string.vpn_notification_session,
            (500L * 1024L * 1024L).toTrafficString(),
            (900L * 1024L * 1024L).toTrafficString(),
        )
        assertTrue("Expected session line '$expectedSession' in '$bigText'", bigText.contains(expectedSession))
        assertFalse("Must not display process-lifetime totals '$forbiddenTotals' in '$bigText'", bigText.contains(forbiddenTotals))
        assertEquals("Home", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    }

    @Test
    fun alertPrefsControlSpeedTextGroupNameAndDirectTrafficVisibility() {
        val traffic = MihomoCore.Traffic(
            uploadPerSecond = 0L,
            downloadPerSecond = 0L,
            uploadTotal = 10_000L,
            downloadTotal = 20_000L,
            uploadSession = 4_096L,
            downloadSession = 8_192L,
        )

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
        assertEquals(
            speedOff.getString(R.string.vpn_notification_running),
            offNotif.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        val offBigText = offNotif.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
        assertFalse(offBigText.contains("/s"))
        assertFalse(offBigText.contains("${AppConfig.TAG_DIRECT}:"))

        // 2. Speed enabled + show group name + show direct traffic.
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
        val onBigText = onNotif.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
        assertTrue(onBigText.contains("${AppConfig.TAG_PROXY}:"))
        assertTrue(onBigText.contains(1_000L.toSpeedString()))
        assertTrue(onBigText.contains("${AppConfig.TAG_DIRECT}:"))
        assertTrue(onBigText.contains(300L.toSpeedString()))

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
        val hideText = hideNotif.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        val hideBigText = hideNotif.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
        assertTrue(hideText.contains(1_000L.toSpeedString()))
        assertFalse(hideText.contains(300L.toSpeedString()))
        assertTrue(hideBigText.contains("${AppConfig.TAG_PROXY}:"))
        assertFalse(hideBigText.contains("${AppConfig.TAG_DIRECT}:"))
        assertFalse(hideBigText.contains(300L.toSpeedString()))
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
    fun vpnServiceTriggersConnectionSoundOnlyWhenEnabledAndTunnelActive() {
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
        service.setNotificationContextForTest(
            profileName = profileName,
            groupName = groupName,
            proxyUpBps = proxyUpBps,
            proxyDownBps = proxyDownBps,
            directUpBps = directUpBps,
            directDownBps = directDownBps,
        )
        return service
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
