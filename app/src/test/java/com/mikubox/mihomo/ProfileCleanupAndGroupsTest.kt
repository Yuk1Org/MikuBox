package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.MenuItem
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.miku.ray.AppConfig
import com.miku.ray.MikuCoreBridge
import com.miku.ray.MikuRouting
import com.miku.ray.R
import com.miku.ray.core.CoreServiceManager
import com.miku.ray.dto.OutboundTrafficStat
import com.miku.ray.dto.entities.WebDavConfig
import com.miku.ray.handler.TrafficController
import com.miku.ray.handler.WebDavManager
import com.miku.ray.ui.main.ProxyGroupsActivity
import com.miku.ray.util.InProcessLogBuffer
import com.mikubox.mihomo.core.MihomoCore
import com.mikubox.mihomo.core.MihomoTrafficDelta
import com.mikubox.mihomo.core.MikuRayCoreBridge
import com.mikubox.mihomo.core.MikuRayProfileDescription
import com.mikubox.mihomo.core.NativeProfileProbe
import com.mikubox.mihomo.profile.MihomoProfileStore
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
import org.robolectric.fakes.RoboMenuItem
import org.robolectric.shadow.api.Shadow
import java.io.File
import java.net.ServerSocket
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@Implements(MMKV::class)
class ShadowCleanupGroupsMmkv {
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

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = Application::class,
    shadows = [ShadowCleanupGroupsMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.cleanup_groups_sandbox"],
)
class ProfileCleanupAndGroupsTest {

    private lateinit var context: Context
    private lateinit var originalLocale: Locale

    @Before
    fun setUp() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        context = RuntimeEnvironment.getApplication()
        ShadowCleanupGroupsMmkv.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("mihomo_routing_choices", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("mihomo_traffic", Context.MODE_PRIVATE).edit().clear().commit()
        TrafficController.stop()
        TrafficController.setGroupTagsProvider(null)
        MihomoTrafficDelta.reset()
        MikuRayCoreBridge.invalidateTrafficGroupCache()
        MikuRouting.impl = null
        InProcessLogBuffer.clear()
    }

    @After
    fun tearDown() {
        TrafficController.stop()
        TrafficController.setGroupTagsProvider(null)
        MihomoTrafficDelta.reset()
        MikuRayCoreBridge.trafficDeltaProvider = { MihomoTrafficDelta.take() }
        MikuRayCoreBridge.proxiesProvider = { MihomoCore.proxies() }
        MikuRayCoreBridge.groupOrderProvider = { MihomoCore.groupOrder() }
        MikuRayCoreBridge.invalidateTrafficGroupCache()
        MikuCoreBridge.install(InertBridge)
        MikuRouting.impl = null
        InProcessLogBuffer.clear()
        ShadowCleanupGroupsMmkv.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("mihomo_routing_choices", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("mihomo_traffic", Context.MODE_PRIVATE).edit().clear().commit()
        Locale.setDefault(originalLocale)
    }

    @Test
    fun removingProfileDeletesOrphanedKeysWithoutTouchingSiblingProfile() {
        val target = MihomoProfileStore.create(context, "Target", "rules:\n  - MATCH,DIRECT")
        val sibling = MihomoProfileStore.create(context, "Sibling", "rules:\n  - MATCH,DIRECT")

        // Also seed a prefix-colliding profile id (siblingId starts with targetId)
        val profilePrefs = context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE)
        val routingPrefs = context.getSharedPreferences("mihomo_routing_choices", Context.MODE_PRIVATE)
        val trafficPrefs = context.getSharedPreferences("mihomo_traffic", Context.MODE_PRIVATE)

        val rawProfiles = org.json.JSONArray(profilePrefs.getString("profiles", "[]"))
        val prefixTargetId = "abc"
        val prefixSiblingId = "abc2"
        rawProfiles.put(
            org.json.JSONObject()
                .put("id", prefixTargetId)
                .put("name", "PrefixTarget")
                .put("config", "rules:\n  - MATCH,DIRECT"),
        )
        rawProfiles.put(
            org.json.JSONObject()
                .put("id", prefixSiblingId)
                .put("name", "PrefixSibling")
                .put("config", "rules:\n  - MATCH,DIRECT"),
        )
        profilePrefs.edit().putString("profiles", rawProfiles.toString()).commit()

        fun seedProfileState(id: String) {
            profilePrefs.edit()
                .putBoolean("routing:$id", false)
                .putStringSet("routing-policies:$id", setOf("Ads"))
                .commit()
            routingPrefs.edit()
                .putString("group:$id:Auto", "HK-01")
                .putString("group:$id:Pick", "JP-01")
                .putString("exit:$id", "HK-01")
                .putString("cache:$id", """{"config":"x","options":[]}""")
                .commit()
            trafficPrefs.edit()
                .putLong("$id.upload", 111L)
                .putLong("$id.download", 222L)
                .putString("$id.proxy", """{"HK-01":{"upload":111,"download":222}}""")
                .commit()
        }

        listOf(target.id, sibling.id, prefixTargetId, prefixSiblingId).forEach(::seedProfileState)

        MihomoProfileStore.remove(context, target.id)
        MihomoProfileStore.remove(context, prefixTargetId)

        for (removedId in listOf(target.id, prefixTargetId)) {
            assertFalse(profilePrefs.contains("routing:$removedId"))
            assertFalse(profilePrefs.contains("routing-policies:$removedId"))
            assertFalse(routingPrefs.contains("group:$removedId:Auto"))
            assertFalse(routingPrefs.contains("group:$removedId:Pick"))
            assertFalse(routingPrefs.contains("exit:$removedId"))
            assertFalse(routingPrefs.contains("cache:$removedId"))
            assertFalse(trafficPrefs.contains("$removedId.upload"))
            assertFalse(trafficPrefs.contains("$removedId.download"))
            assertFalse(trafficPrefs.contains("$removedId.proxy"))
        }

        for (keptId in listOf(sibling.id, prefixSiblingId)) {
            assertFalse(profilePrefs.getBoolean("routing:$keptId", true))
            assertEquals(setOf("Ads"), profilePrefs.getStringSet("routing-policies:$keptId", emptySet()))
            assertEquals("HK-01", routingPrefs.getString("group:$keptId:Auto", null))
            assertEquals("JP-01", routingPrefs.getString("group:$keptId:Pick", null))
            assertEquals("HK-01", routingPrefs.getString("exit:$keptId", null))
            assertEquals("""{"config":"x","options":[]}""", routingPrefs.getString("cache:$keptId", null))
            assertEquals(111L, trafficPrefs.getLong("$keptId.upload", 0L))
            assertEquals(222L, trafficPrefs.getLong("$keptId.download", 0L))
            assertEquals("""{"HK-01":{"upload":111,"download":222}}""", trafficPrefs.getString("$keptId.proxy", null))
        }
    }

    @Test
    fun commaInProxyAndGroupNamesPreservesTrafficDeltaThroughCoreBridgeSeam() {
        val groupName = "Asia, Auto"
        val leafName = "HK, Premium"
        val quotedNewlineLeaf = "SG, \"VIP\"\n2"

        var snapshot = mapOf(
            groupName to MihomoCore.ProxyTraffic(upload = 1_000L, download = 2_000L),
            leafName to MihomoCore.ProxyTraffic(upload = 1_000L, download = 2_000L),
            quotedNewlineLeaf to MihomoCore.ProxyTraffic(upload = 50L, download = 75L),
        )
        MikuRayCoreBridge.trafficDeltaProvider = { MihomoTrafficDelta.take(snapshot) }
        MikuRayCoreBridge.proxiesProvider = {
            mapOf(
                "GLOBAL" to MihomoCore.Proxy("GLOBAL", "Selector", groupName, listOf(groupName, leafName), 0, true),
                groupName to MihomoCore.Proxy(groupName, "URLTest", leafName, listOf(leafName), 0, true),
                leafName to MihomoCore.Proxy(leafName, "Shadowsocks", null, emptyList(), 35, true),
                quotedNewlineLeaf to MihomoCore.Proxy(quotedNewlineLeaf, "VLESS", null, emptyList(), 48, true),
            )
        }
        MikuRayCoreBridge.groupOrderProvider = { listOf(groupName) }
        MikuCoreBridge.install(MikuRayCoreBridge)

        val firstStats = CoreServiceManager.queryAllOutboundTrafficStats()
        assertEquals(
            listOf(
                OutboundTrafficStat(leafName, AppConfig.UPLINK, 1_000L),
                OutboundTrafficStat(leafName, AppConfig.DOWNLINK, 2_000L),
                OutboundTrafficStat(quotedNewlineLeaf, AppConfig.UPLINK, 50L),
                OutboundTrafficStat(quotedNewlineLeaf, AppConfig.DOWNLINK, 75L),
            ),
            firstStats,
        )

        snapshot = mapOf(
            groupName to MihomoCore.ProxyTraffic(upload = 1_250L, download = 2_400L),
            leafName to MihomoCore.ProxyTraffic(upload = 1_250L, download = 2_400L),
            quotedNewlineLeaf to MihomoCore.ProxyTraffic(upload = 50L, download = 75L),
        )
        val tick = TrafficController.dispatchTick(now = 4_000L)
        assertNotNull(tick)
        assertEquals(250L, tick!!.first.proxyUplink)
        assertEquals(400L, tick.first.proxyDownlink)

        // Legacy CSV lines with commas in tags remain safe too.
        MikuRayCoreBridge.trafficDeltaProvider = {
            """
                $groupName,uplink,500
                $leafName,uplink,500
                [HK] Node,downlink,120
            """.trimIndent()
        }
        assertEquals(
            listOf(
                OutboundTrafficStat(leafName, AppConfig.UPLINK, 500L),
                OutboundTrafficStat("[HK] Node", AppConfig.DOWNLINK, 120L),
            ),
            CoreServiceManager.queryAllOutboundTrafficStats(),
        )

        // Whitespace-formatted JSON arrays parse as JSON and drop null tag/direction entries.
        MikuRayCoreBridge.trafficDeltaProvider = {
            """
            [
              {"tag": "$groupName", "direction": "uplink", "value": 900},
              {"tag": "$leafName", "direction": "uplink", "value": 42},
              {"tag": null, "direction": "uplink", "value": 10},
              {"tag": "$leafName", "direction": null, "value": 10}
            ]
            """.trimIndent()
        }
        assertEquals(
            listOf(OutboundTrafficStat(leafName, AppConfig.UPLINK, 42L)),
            CoreServiceManager.queryAllOutboundTrafficStats(),
        )
    }

    @Test
    fun singleNodeParsesQuotedCommasColonsAndMultilineValues() {
        val quotedFlow = """
            # proxies: comment should be ignored
            proxies:
              - {type: trojan, name: "HK, type: vmess", server: "edge.example.com", port: 8443, network: "ws", tls: true, skip-cert-verify: true}
        """.trimIndent()
        val node = requireNotNull(MikuRayProfileDescription.singleNode(quotedFlow))
        assertEquals(com.miku.ray.enums.EConfigType.TROJAN, node.configType)
        assertEquals("edge.example.com", node.server)
        assertEquals("8443", node.port)
        assertEquals("ws", node.network)
        assertEquals("tls", node.security)
        assertTrue(node.insecure)

        val multilineFlow = """
            proxies:
              - {
                  name: "JP, Osaka: 01",
                  type: vless,
                  server: "osaka.example.com",
                  port: 443,
                  tls: true
                }
        """.trimIndent()
        val mlFlowNode = requireNotNull(MikuRayProfileDescription.singleNode(multilineFlow))
        assertEquals(com.miku.ray.enums.EConfigType.VLESS, mlFlowNode.configType)
        assertEquals("osaka.example.com", mlFlowNode.server)
        assertEquals("443", mlFlowNode.port)
        assertEquals("tls", mlFlowNode.security)

        val multilineBlock = """
            proxies:
              - name: >
                  Line one,
                  line two: ok
                type: shadowsocks
                server: |-
                  ml.example.com
                port: 8388
        """.trimIndent()
        val mlBlockNode = requireNotNull(MikuRayProfileDescription.singleNode(multilineBlock))
        assertEquals(com.miku.ray.enums.EConfigType.SHADOWSOCKS, mlBlockNode.configType)
        assertEquals("ml.example.com", mlBlockNode.server)
        assertEquals("8388", mlBlockNode.port)

        assertNull(MikuRayProfileDescription.singleNode("proxies: [unterminated"))
        assertNull(MikuRayProfileDescription.singleNode("proxies:\n  - {type: trojan, server: [a.example], port: 443}"))
        assertNull(MikuRayProfileDescription.singleNode("proxies:\n  - {type: trojan, server: {host: a.example}, port: 443}"))
        assertNull(MikuRayProfileDescription.singleNode("proxies:\n  - {type: [trojan], server: a.example, port: 443}"))
        assertNull(MikuRayProfileDescription.singleNode("proxies:\n  - {type: trojan, server: true, port: 443}"))
        val nonScalarOptional = requireNotNull(
            MikuRayProfileDescription.singleNode("proxies:\n  - {type: trojan, server: a.example, port: [443], network: {k: v}}"),
        )
        assertEquals("", nonScalarOptional.port)
        assertNull(nonScalarOptional.network)
    }

    @Test
    fun webDavEnsureRemoteDirsLogsMkcolFailures() = runBlocking {
        val closedPort = ServerSocket(0).use { it.localPort }
        WebDavManager.init(
            WebDavConfig(
                baseUrl = "http://127.0.0.1:$closedPort",
                remoteBasePath = "mikubox/backups",
                timeoutSeconds = 1L,
            ),
        )
        val tempFile = File.createTempFile("webdav-test-", ".txt").apply {
            writeText("hello")
            deleteOnExit()
        }
        try {
            val uploaded = WebDavManager.uploadFile(tempFile, "nested/backup.txt")
            assertFalse(uploaded)
            val logs = InProcessLogBuffer.getAll()
            assertTrue(
                "Expected WebDAV MKCOL failure to be logged, got: $logs",
                logs.any { it.contains("WebDAV MKCOL") },
            )
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun proxyGroupsPickRunsOffMainThreadAndTestGroupStreamsAndKeepsAutoFirst() {
        val selectOnMain = AtomicBoolean(true)
        val selectCalled = CountDownLatch(1)
        val slowGate = CountDownLatch(1)
        val selectedMember = AtomicReference<String?>(null)
        val group = MikuRouting.Group(
            name = "Auto",
            type = "url-test",
            members = listOf(
                MikuRouting.Exit("Fast", group = false, delay = -1, type = "VLESS"),
                MikuRouting.Exit("Slow", group = false, delay = -1, type = "VLESS"),
            ),
            selected = null,
            automatic = true,
            pinned = false,
        )

        MikuRouting.impl = object : MikuRouting.Impl {
            override fun state() = MikuRouting.State("rule", null, emptyList())
            override fun mode(value: String) = true
            override fun exit(name: String) = true
            override fun activeProfileId(): String = "p1"
            override fun groups(profileId: String?) = listOf(group)
            override fun selectGroupMember(group: String, member: String, profileId: String?): Boolean {
                selectOnMain.set(Looper.myLooper() == Looper.getMainLooper())
                selectedMember.set(member)
                selectCalled.countDown()
                return true
            }

            override fun delay(name: String): Int {
                return if (name == "Fast") {
                    25
                } else {
                    slowGate.await(1500, TimeUnit.MILLISECONDS)
                    180
                }
            }
        }

        val intent = Intent(context, ProxyGroupsActivity::class.java)
            .putExtra(ProxyGroupsActivity.EXTRA_PROFILE_ID, "p1")
        val controller = Robolectric.buildActivity(ProxyGroupsActivity::class.java, intent).setup()
        val activity = controller.get()
        val recycler = activity.findViewById<RecyclerView>(R.id.member_list)

        fun pumpUntil(timeoutMs: Long = 3_000L, condition: () -> Boolean): Boolean {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                recycler.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
                )
                recycler.layout(0, 0, 1080, 1920)
                if (condition()) return true
                Thread.sleep(10)
            }
            return condition()
        }

        fun rowTexts(): List<Pair<String, String>> = (0 until recycler.childCount).map { index ->
            val child = recycler.getChildAt(index)
            child.findViewById<TextView>(R.id.member_name).text.toString() to
                child.findViewById<TextView>(R.id.member_delay).text.toString()
        }

        assertTrue("Group rows should render", pumpUntil { recycler.adapter?.itemCount == 3 })

        // 1. pick() must execute selectGroupMember off the main thread.
        recycler.getChildAt(1).performClick()
        assertTrue("selectGroupMember should be invoked", pumpUntil { selectCalled.await(10, TimeUnit.MILLISECONDS) })
        assertFalse("selectGroupMember must not run on the main thread", selectOnMain.get())
        assertEquals("Fast", selectedMember.get())

        // 2. testGroup() must stream "Fast" delay onto screen before "Slow" finishes.
        val fastDelayText = activity.getString(R.string.proxy_delay_ms, 25)
        val slowDelayText = activity.getString(R.string.proxy_delay_ms, 180)
        val testItem: MenuItem = RoboMenuItem(R.id.action_test_delay)
        activity.onOptionsItemSelected(testItem)
        val fastStreamed = pumpUntil(timeoutMs = 800L) {
            rowTexts().any { (name, delay) -> name == "Fast" && delay == fastDelayText }
        }
        slowGate.countDown()
        assertTrue("Fast probe result must render before Slow finishes; rows=${rowTexts()}", fastStreamed)
        assertTrue(
            "Slow probe result should render after gate release; rows=${rowTexts()}",
            pumpUntil { rowTexts().any { (name, delay) -> name == "Slow" && delay == slowDelayText } },
        )

        // 3. Sorting by delay must keep the Automatic row at the top, not buried at Int.MAX_VALUE.
        val sortItem: MenuItem = RoboMenuItem(R.id.action_sort_delay)
        activity.onOptionsItemSelected(sortItem)
        val autoLabel = activity.getString(R.string.mihomo_groups_auto)
        assertTrue(
            "Automatic row must remain first when sorted by delay; rows=${rowTexts()}",
            pumpUntil {
                val rows = rowTexts()
                rows.size == 3 && rows[0].first == autoLabel && rows[1].first == "Fast" && rows[2].first == "Slow"
            },
        )
    }

    @Test
    fun proxyGroupsPickSerializesRapidTapsAndGuardsTabSwitch() {
        val firstStarted = CountDownLatch(1)
        val firstRelease = CountDownLatch(1)
        val inFlight = java.util.concurrent.atomic.AtomicInteger(0)
        val maxConcurrent = java.util.concurrent.atomic.AtomicInteger(0)
        val callOrder = java.util.Collections.synchronizedList(mutableListOf<String>())
        val selectedByGroup = java.util.concurrent.ConcurrentHashMap<String, String>()
        val autoGroup = MikuRouting.Group(
            name = "Auto",
            type = "url-test",
            members = listOf(
                MikuRouting.Exit("Fast", group = false, delay = 20, type = "VLESS"),
                MikuRouting.Exit("Slow", group = false, delay = 90, type = "VLESS"),
            ),
            selected = null,
            automatic = true,
            pinned = false,
        )
        val otherGroup = MikuRouting.Group(
            name = "Pick",
            type = "select",
            members = listOf(
                MikuRouting.Exit("Tokyo", group = false, delay = 40, type = "Trojan"),
            ),
            selected = "Tokyo",
            automatic = false,
            pinned = false,
        )

        MikuRouting.impl = object : MikuRouting.Impl {
            override fun state() = MikuRouting.State("rule", null, emptyList())
            override fun mode(value: String) = true
            override fun exit(name: String) = true
            override fun activeProfileId(): String = "p1"
            override fun groups(profileId: String?) = listOf(
                autoGroup.copy(selected = selectedByGroup["Auto"], pinned = selectedByGroup["Auto"] != null),
                otherGroup,
            )

            override fun selectGroupMember(group: String, member: String, profileId: String?): Boolean {
                val active = inFlight.incrementAndGet()
                maxConcurrent.accumulateAndGet(active, ::maxOf)
                try {
                    callOrder.add("$group:$member")
                    if (member == "Fast") {
                        firstStarted.countDown()
                        firstRelease.await(1500, TimeUnit.MILLISECONDS)
                    }
                    selectedByGroup[group] = member
                    return true
                } finally {
                    inFlight.decrementAndGet()
                }
            }

            override fun delay(name: String): Int = 10
        }

        val intent = Intent(context, ProxyGroupsActivity::class.java)
            .putExtra(ProxyGroupsActivity.EXTRA_PROFILE_ID, "p1")
        val activity = Robolectric.buildActivity(ProxyGroupsActivity::class.java, intent).setup().get()
        val recycler = activity.findViewById<RecyclerView>(R.id.member_list)
        val tabs = activity.findViewById<com.google.android.material.tabs.TabLayout>(R.id.group_tab)

        fun pumpUntil(timeoutMs: Long = 3_000L, condition: () -> Boolean): Boolean {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                recycler.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
                )
                recycler.layout(0, 0, 1080, 1920)
                if (condition()) return true
                Thread.sleep(10)
            }
            return condition()
        }

        fun rowNames(): List<String> = (0 until recycler.childCount).map { index ->
            recycler.getChildAt(index).findViewById<TextView>(R.id.member_name).text.toString()
        }

        assertTrue(pumpUntil { recycler.adapter?.itemCount == 3 })

        // Rapid taps on Fast then Slow must serialize without overlapping selectGroupMember calls.
        recycler.getChildAt(1).performClick()
        assertTrue(pumpUntil { firstStarted.await(10, TimeUnit.MILLISECONDS) })
        recycler.getChildAt(2).performClick()
        Thread.sleep(50)
        shadowOf(Looper.getMainLooper()).idle()
        firstRelease.countDown()

        assertTrue(pumpUntil { callOrder.size == 2 && selectedByGroup["Auto"] == "Slow" })
        assertEquals(listOf("Auto:Fast", "Auto:Slow"), callOrder.toList())
        assertEquals("Rapid pick() taps must not overlap", 1, maxConcurrent.get())

        // Switching tabs while a pick() is in flight must not overwrite the newly selected tab's rows.
        val tabSwitchStarted = CountDownLatch(1)
        val tabSwitchRelease = CountDownLatch(1)
        MikuRouting.impl = object : MikuRouting.Impl by MikuRouting.impl!! {
            override fun selectGroupMember(group: String, member: String, profileId: String?): Boolean {
                tabSwitchStarted.countDown()
                tabSwitchRelease.await(1500, TimeUnit.MILLISECONDS)
                selectedByGroup[group] = member
                return true
            }
        }
        recycler.getChildAt(1).performClick()
        assertTrue(pumpUntil { tabSwitchStarted.await(10, TimeUnit.MILLISECONDS) })
        tabs.getTabAt(1)!!.select()
        assertTrue(pumpUntil { rowNames() == listOf("Tokyo") })
        tabSwitchRelease.countDown()
        Thread.sleep(50)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("Tokyo"), rowNames())
    }

    @Test
    fun proxyGroupsPinnedAutomaticGroupSelectsOnlyPinnedMember() {
        val group = MikuRouting.Group(
            name = "Auto",
            type = "url-test",
            members = listOf(
                MikuRouting.Exit("Fast", group = false, delay = 20, type = "VLESS"),
                MikuRouting.Exit("Slow", group = false, delay = 90, type = "VLESS"),
            ),
            selected = "Fast",
            automatic = true,
            pinned = true,
        )
        MikuRouting.impl = object : MikuRouting.Impl {
            override fun state() = MikuRouting.State("rule", null, emptyList())
            override fun mode(value: String) = true
            override fun exit(name: String) = true
            override fun activeProfileId(): String = "p1"
            override fun groups(profileId: String?) = listOf(group)
            override fun selectGroupMember(group: String, member: String, profileId: String?): Boolean = true
            override fun delay(name: String): Int = 10
        }

        val intent = Intent(context, ProxyGroupsActivity::class.java)
            .putExtra(ProxyGroupsActivity.EXTRA_PROFILE_ID, "p1")
        val activity = Robolectric.buildActivity(ProxyGroupsActivity::class.java, intent).setup().get()
        val recycler = activity.findViewById<RecyclerView>(R.id.member_list)

        fun pumpUntil(timeoutMs: Long = 3_000L, condition: () -> Boolean): Boolean {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                recycler.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
                )
                recycler.layout(0, 0, 1080, 1920)
                if (condition()) return true
                Thread.sleep(10)
            }
            return condition()
        }

        assertTrue("Pinned automatic group should render all rows", pumpUntil { recycler.adapter?.itemCount == 3 })
        val selectedRows = (0 until recycler.childCount).filter { index ->
            recycler.getChildAt(index).findViewById<View>(R.id.member_check).visibility == View.VISIBLE
        }.map { index ->
            recycler.getChildAt(index).findViewById<TextView>(R.id.member_name).text.toString()
        }
        assertEquals(
            "A pinned automatic group must mark only its pinned member selected",
            listOf("Fast"),
            selectedRows,
        )
    }

    @Test
    fun proxyGroupsUnpinnedAutomaticGroupSelectsOnlyAutomatic() {
        val group = MikuRouting.Group(
            name = "Auto",
            type = "url-test",
            members = listOf(
                MikuRouting.Exit("Fast", group = false, delay = 20, type = "VLESS"),
                MikuRouting.Exit("Slow", group = false, delay = 90, type = "VLESS"),
            ),
            selected = "Fast",
            automatic = true,
            pinned = false,
        )
        MikuRouting.impl = object : MikuRouting.Impl {
            override fun state() = MikuRouting.State("rule", null, emptyList())
            override fun mode(value: String) = true
            override fun exit(name: String) = true
            override fun activeProfileId(): String = "p1"
            override fun groups(profileId: String?) = listOf(group)
            override fun selectGroupMember(group: String, member: String, profileId: String?): Boolean = true
            override fun delay(name: String): Int = 10
        }

        val intent = Intent(context, ProxyGroupsActivity::class.java)
            .putExtra(ProxyGroupsActivity.EXTRA_PROFILE_ID, "p1")
        val activity = Robolectric.buildActivity(ProxyGroupsActivity::class.java, intent).setup().get()
        val recycler = activity.findViewById<RecyclerView>(R.id.member_list)

        fun pumpUntil(timeoutMs: Long = 3_000L, condition: () -> Boolean): Boolean {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                recycler.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
                )
                recycler.layout(0, 0, 1080, 1920)
                if (condition()) return true
                Thread.sleep(10)
            }
            return condition()
        }

        assertTrue("Unpinned automatic group should render all rows", pumpUntil { recycler.adapter?.itemCount == 3 })
        val autoLabel = activity.getString(R.string.mihomo_groups_auto)
        val selectedRows = (0 until recycler.childCount).filter { index ->
            recycler.getChildAt(index).findViewById<View>(R.id.member_check).visibility == View.VISIBLE
        }.map { index ->
            recycler.getChildAt(index).findViewById<TextView>(R.id.member_name).text.toString()
        }
        assertEquals(
            "An unpinned automatic group must select only the Automatic row",
            listOf(autoLabel),
            selectedRows,
        )
    }

    @Test
    fun nativeProfileProbeSelectsUnderlyingNetworkByPriority() {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val shadowCm = shadowOf(cm)
        val vpn = org.robolectric.shadows.ShadowNetwork.newInstance(200)
        val cellular = org.robolectric.shadows.ShadowNetwork.newInstance(201)
        val wifi = org.robolectric.shadows.ShadowNetwork.newInstance(202)

        fun caps(transport: Int, validated: Boolean, isVpn: Boolean = false) =
            org.robolectric.shadows.ShadowNetworkCapabilities.newInstance().apply {
                shadowOf(this).apply {
                    addTransportType(transport)
                    addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    if (validated) addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    if (!isVpn) addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                }
            }

        shadowCm.clearAllNetworks()
        shadowCm.addNetwork(vpn, org.robolectric.shadows.ShadowNetworkInfo.newInstance(
            android.net.NetworkInfo.DetailedState.CONNECTED,
            android.net.ConnectivityManager.TYPE_VPN,
            0,
            true,
            android.net.NetworkInfo.State.CONNECTED,
        ))
        shadowCm.addNetwork(cellular, org.robolectric.shadows.ShadowNetworkInfo.newInstance(
            android.net.NetworkInfo.DetailedState.CONNECTED,
            android.net.ConnectivityManager.TYPE_MOBILE,
            0,
            true,
            android.net.NetworkInfo.State.CONNECTED,
        ))
        shadowCm.addNetwork(wifi, org.robolectric.shadows.ShadowNetworkInfo.newInstance(
            android.net.NetworkInfo.DetailedState.CONNECTED,
            android.net.ConnectivityManager.TYPE_WIFI,
            0,
            true,
            android.net.NetworkInfo.State.CONNECTED,
        ))
        shadowCm.setNetworkCapabilities(vpn, caps(android.net.NetworkCapabilities.TRANSPORT_VPN, validated = true, isVpn = true))
        shadowCm.setNetworkCapabilities(cellular, caps(android.net.NetworkCapabilities.TRANSPORT_CELLULAR, validated = false))
        shadowCm.setNetworkCapabilities(wifi, caps(android.net.NetworkCapabilities.TRANSPORT_WIFI, validated = true))
        shadowCm.setActiveNetworkInfo(cm.getNetworkInfo(vpn))

        assertEquals(
            "Must prefer validated Wi-Fi over unvalidated cellular and VPN",
            wifi,
            NativeProfileProbe.selectProbeNetwork(cm),
        )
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
