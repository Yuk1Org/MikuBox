package com.mikubox.mihomo

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import com.miku.ray.AppConfig
import com.miku.ray.MikuCoreBridge
import com.miku.ray.MikuProfiles
import com.miku.ray.MikuRouting
import com.miku.ray.MikuSubscriptions
import com.miku.ray.R
import com.miku.ray.contracts.MainAdapterListener
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.handler.AngConfigManager
import com.miku.ray.handler.MikuRayGroupFileManager
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.bottomsheet.ShareConfigBottomSheet
import com.miku.ray.ui.main.GroupServerFragment
import com.miku.ray.ui.main.MainActivity
import com.miku.ray.ui.main.MainViewModel
import com.miku.ray.ui.main.ProxyGroupsActivity
import com.miku.ray.ui.server.ServerCustomConfigActivity
import com.mikubox.mihomo.core.MikuRayBridgeContext
import com.mikubox.mihomo.core.MikuRayCoreBridge
import com.mikubox.mihomo.core.MikuRayProfileSync
import com.mikubox.mihomo.core.MikuRayProfiles
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.mikubox.mihomo.profile.MihomoTrafficStore
import com.mikubox.mihomo.profile.ProfileGroups
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import org.robolectric.fakes.RoboMenuItem
import org.robolectric.shadows.ShadowDialog
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.main_actions_and_dedup"],
)
class MainActionsAndDedupTest {
    private lateinit var context: Context
    private lateinit var application: TestAngApplication
    private lateinit var viewModel: MainViewModel
    private var previousProfilesImpl: MikuProfiles.Impl? = null
    private var previousSubscriptionsImpl: MikuSubscriptions.Impl? = null
    private var previousCoreBridgeImpl: MikuCoreBridge.Impl? = null
    private var previousRoutingImpl: MikuRouting.Impl? = null
    private var previousBridgeContext: Context? = null
    private val subscriptions = mutableListOf<MikuSubscriptions.Subscription>()

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        application = context as TestAngApplication
        previousProfilesImpl = readStaticField(MikuProfiles, "impl") as MikuProfiles.Impl?
        previousSubscriptionsImpl = readStaticField(MikuSubscriptions, "impl") as MikuSubscriptions.Impl?
        previousCoreBridgeImpl = readStaticField(MikuCoreBridge, "impl") as MikuCoreBridge.Impl?
        previousRoutingImpl = MikuRouting.impl
        previousBridgeContext = readStaticField(MikuRayBridgeContext, "application") as Context?
        shadowOf(context as Application)
            .grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        UiFeedbackShadowMmkv.reset()
        ShadowDialog.reset()
        clearStores()
        subscriptions.clear()
        MikuRayBridgeContext.attach(context)
        MikuProfiles.install(MikuRayProfiles)
        MikuCoreBridge.install(MikuRayCoreBridge)
        MikuSubscriptions.install(object : MikuSubscriptions.Impl {
            override fun list(): List<MikuSubscriptions.Subscription> = subscriptions.toList()
            override fun upsert(
                id: String?,
                name: String,
                url: String,
                autoUpdate: Boolean,
                intervalMinutes: Long,
                throughProxy: Boolean,
                updateWhenConnectedOnly: Boolean,
            ): String? = id
            override fun remove(id: String) = Unit
            override fun refresh(id: String): Boolean = false
        })
        viewModel = MainViewModel(application)
    }

    @After
    fun tearDown() {
        ShadowDialog.reset()
        UiFeedbackShadowMmkv.reset()
        clearStores()
        writeStaticField(MikuProfiles, "impl", previousProfilesImpl)
        writeStaticField(MikuSubscriptions, "impl", previousSubscriptionsImpl)
        writeStaticField(MikuCoreBridge, "impl", previousCoreBridgeImpl)
        MikuRouting.impl = previousRoutingImpl
        writeStaticField(MikuRayBridgeContext, "application", previousBridgeContext)
    }

    private fun clearStores() {
        listOf(
            "mihomo_profiles",
            "mihomo_routing_choices",
            "mihomo_traffic",
            "miku_core_overrides",
        ).forEach { name ->
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    private fun readStaticField(target: Any, name: String): Any? =
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target)

    private fun writeStaticField(target: Any, name: String, value: Any?) {
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(target, value)
    }

    private fun createSyncedProfile(
        name: String,
        config: String,
        groupId: String = AppConfig.DEFAULT_SUBSCRIPTION_ID,
    ): MihomoProfileStore.Profile {
        val profile = MihomoProfileStore.create(context, name, config, groupId)
        MikuRayProfileSync.sync(context)
        return profile
    }

    private fun clipboardText(): String {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        return cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
    }

    // 1. pref_confirm_remove default & ServerCustomConfigActivity + GroupServerFragment

    @Test
    fun groupServerFragmentConfirmRemoveDefaultsToTrueAndRespectsFalse() {
        val selected = createSyncedProfile("Selected", "mode: rule\nrules:\n  - MATCH,DIRECT\n")
        val target = createSyncedProfile("Target", "mode: rule\nrules:\n  - MATCH,DIRECT\n")
        MihomoProfileStore.select(context, selected.id)
        MikuRayProfileSync.sync(context)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            shadowOf(Looper.getMainLooper()).idle()
            val fragment = GroupServerFragment.newInstance(AppConfig.DEFAULT_SUBSCRIPTION_ID)
            activity.supportFragmentManager.beginTransaction()
                .add(android.R.id.content, fragment)
                .commitNow()
            shadowOf(Looper.getMainLooper()).idle()

            val removeMethod = GroupServerFragment::class.java
                .getDeclaredMethod("removeServer", String::class.java, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }

            // Unset PREF_CONFIRM_REMOVE must default to true (show confirmation dialog, do not delete immediately).
            ShadowDialog.reset()
            removeMethod.invoke(fragment, target.id, 0)
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull("Default pref_confirm_remove=true must open confirm dialog", ShadowDialog.getLatestDialog())
            assertNotNull("Target must remain until dialog confirmed", MmkvManager.decodeServerConfig(target.id))
            ShadowDialog.getLatestDialog()?.dismiss()

            // Explicit false must delete immediately without showing a confirmation dialog.
            MmkvManager.encodeSettings(AppConfig.PREF_CONFIRM_REMOVE, false)
            ShadowDialog.reset()
            removeMethod.invoke(fragment, target.id, 0)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull("pref_confirm_remove=false must skip confirm dialog", ShadowDialog.getLatestDialog())
            assertNull("Target must be deleted immediately", MmkvManager.decodeServerConfig(target.id))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun serverCustomConfigActivityDeleteHonorsConfirmRemovePreference() {
        val active = createSyncedProfile("Active", "mode: rule\nrules:\n  - MATCH,DIRECT\n")
        val first = createSyncedProfile("First", "mode: rule\nrules:\n  - MATCH,DIRECT\n")
        val second = createSyncedProfile("Second", "mode: rule\nrules:\n  - MATCH,DIRECT\n")
        assertEquals(active.id, MmkvManager.getSelectServer())

        // Selected profile cannot be deleted even when the service is stopped.
        val activeIntent = Intent(context, ServerCustomConfigActivity::class.java).putExtra("guid", active.id)
        val activeController = Robolectric.buildActivity(ServerCustomConfigActivity::class.java, activeIntent).setup()
        try {
            val activeActivity = activeController.get()
            ShadowDialog.reset()
            activeActivity.onOptionsItemSelected(RoboMenuItem(R.id.del_config))
            shadowOf(Looper.getMainLooper()).idle()
            assertNull("Selected profile must not open delete confirm dialog", ShadowDialog.getLatestDialog())
            assertNotNull("Selected profile must not be deleted", MihomoProfileStore.profiles(context).firstOrNull { it.id == active.id })
        } finally {
            activeController.pause().stop().destroy()
        }

        // Default (unset -> true): asks for confirmation before deleting.
        val intent1 = Intent(context, ServerCustomConfigActivity::class.java).putExtra("guid", first.id)
        val controller1 = Robolectric.buildActivity(ServerCustomConfigActivity::class.java, intent1).setup()
        try {
            val activity1 = controller1.get()
            ShadowDialog.reset()
            activity1.onOptionsItemSelected(RoboMenuItem(R.id.del_config))
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull("Default pref_confirm_remove=true must show confirm dialog", ShadowDialog.getLatestDialog())
            assertNotNull("Profile must not be deleted before confirmation", MihomoProfileStore.profiles(context).firstOrNull { it.id == first.id })
            ShadowDialog.getLatestDialog()?.dismiss()
        } finally {
            controller1.pause().stop().destroy()
        }

        // Disabled (false): deletes immediately without dialog.
        MmkvManager.encodeSettings(AppConfig.PREF_CONFIRM_REMOVE, false)
        val intent2 = Intent(context, ServerCustomConfigActivity::class.java).putExtra("guid", second.id)
        val controller2 = Robolectric.buildActivity(ServerCustomConfigActivity::class.java, intent2).setup()
        try {
            val activity2 = controller2.get()
            ShadowDialog.reset()
            activity2.onOptionsItemSelected(RoboMenuItem(R.id.del_config))
            shadowOf(Looper.getMainLooper()).idle()
            assertNull("pref_confirm_remove=false must not show confirm dialog", ShadowDialog.getLatestDialog())
            assertNull("Profile must be deleted immediately", MihomoProfileStore.profiles(context).firstOrNull { it.id == second.id })
            assertTrue("Activity must finish after immediate deletion", activity2.isFinishing)
        } finally {
            controller2.pause().stop().destroy()
        }
    }

    // 2. Canonical Mihomo deduplication

    @Test
    fun removeDuplicateServerUsesCanonicalYamlNotIncompleteMirroredProfileItem() {
        val singleA = """
            mode: rule
            proxies:
              - name: NodeA
                type: vless
                server: edge.example.com
                port: 443
                uuid: 11111111-1111-1111-1111-111111111111
                tls: true
                network: ws
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val singleB = """
            mode: rule
            proxies:
              - name: NodeB
                type: vless
                server: edge.example.com
                port: 443
                uuid: 22222222-2222-2222-2222-222222222222
                tls: true
                network: ws
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val multiNode1 = """
            mode: rule
            proxies:
              - {name: Alpha, type: trojan, server: a.example.com, port: 443, password: pw1}
              - {name: Beta, type: trojan, server: b.example.com, port: 443, password: pw2}
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val multiNode2 = multiNode1.replace("\n", "\r\n") + "\r\n  "

        val pA = createSyncedProfile("Distinct A", singleA)
        val pB = createSyncedProfile("Distinct B", singleB)
        val m1 = createSyncedProfile("Multi 1", multiNode1)
        val m2 = createSyncedProfile("Multi 2", multiNode2)

        viewModel.subscriptionId = ""
        viewModel.reloadServerList(notify = false)

        val removed = viewModel.removeDuplicateServer()
        assertEquals("Only the identical multi-node YAML duplicate should be removed", 1, removed)

        val remainingIds = MihomoProfileStore.profiles(context).map { it.id }.toSet()
        assertTrue("Distinct single-node profile A must be preserved", pA.id in remainingIds)
        assertTrue("Distinct single-node profile B must be preserved", pB.id in remainingIds)
        assertEquals(
            "Exactly one copy of the duplicate multi-node profile must remain",
            1,
            listOf(m1.id, m2.id).count { it in remainingIds },
        )
    }

    @Test
    fun profileItemEqualsDistinguishesConfigType() {
        val vmess = ProfileItem(
            configType = EConfigType.VMESS,
            server = "same.example.com",
            serverPort = "443",
            password = "uuid-1",
        )
        val vless = ProfileItem(
            configType = EConfigType.VLESS,
            server = "same.example.com",
            serverPort = "443",
            password = "uuid-1",
        )
        assertNotEquals("Different configType must not compare equal", vmess, vless)
    }

    // 3. export_all YAML separator & exact count

    @Test
    fun exportAllJoinsMihomoYamlWithDocumentSeparatorAndReturnsExactCount() {
        val yaml1 = """
            mode: rule
            proxies:
              - {name: P1, type: trojan, server: one.example.com, port: 443, password: secret1}
              - {name: P2, type: trojan, server: two.example.com, port: 443, password: secret2}
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val yaml2 = """
            mode: global
            proxies:
              - {name: P3, type: trojan, server: three.example.com, port: 443, password: secret3}
              - {name: P4, type: trojan, server: four.example.com, port: 443, password: secret4}
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val p1 = createSyncedProfile("Multi 1", yaml1)
        val p2 = createSyncedProfile("Multi 2", yaml2)

        val exported = AngConfigManager.shareNonCustomConfigsToClipboard(context, listOf(p1.id, p2.id))
        assertEquals("Must return exact config count, not line count", 2, exported)

        val clip = clipboardText()
        assertTrue("Multi-YAML export must separate documents with ---", clip.contains("\n---\n"))
        val docs = Yaml(SafeConstructor(LoaderOptions())).loadAll(clip).toList()
        assertEquals("Clipboard must parse as 2 valid YAML documents", 2, docs.size)
        assertEquals("rule", (docs[0] as Map<*, *>)["mode"])
        assertEquals("global", (docs[1] as Map<*, *>)["mode"])
    }

    @Test
    fun exportAllSingleNodeProfilesExportsConsistentUriListWithExactCount() {
        val trojanYaml = """
            mode: rule
            proxies:
              - name: Tokyo
                type: trojan
                server: jp.example.com
                port: 443
                password: secret
                sni: jp.example.com
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val ssYaml = """
            mode: rule
            proxies:
              - name: Singapore
                type: ss
                server: sg.example.com
                port: 8388
                cipher: aes-256-gcm
                password: sspwd
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val p1 = createSyncedProfile("Tokyo", trojanYaml)
        val p2 = createSyncedProfile("Singapore", ssYaml)

        val exported = AngConfigManager.shareNonCustomConfigsToClipboard(context, listOf(p1.id, p2.id))
        assertEquals(2, exported)

        val lines = clipboardText().lines().filter { it.isNotBlank() }
        assertEquals(2, lines.size)
        assertTrue("First line must be trojan URI, got ${lines[0]}", lines[0].startsWith("trojan://"))
        assertTrue("Second line must be ss URI, got ${lines[1]}", lines[1].startsWith("ss://"))
    }

    @Test
    fun exportAllMixedSingleNodeAndMultiNodeExportsConsistentMultiDocYaml() {
        val singleYaml = """
            mode: rule
            proxies:
              - {name: Solo, type: trojan, server: solo.example.com, port: 443, password: p1}
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val multiYaml = """
            mode: global
            proxies:
              - {name: A, type: trojan, server: a.example.com, port: 443, password: p1}
              - {name: B, type: trojan, server: b.example.com, port: 443, password: p2}
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val p1 = createSyncedProfile("Solo", singleYaml)
        val p2 = createSyncedProfile("Multi", multiYaml)

        val exported = AngConfigManager.shareNonCustomConfigsToClipboard(context, listOf(p1.id, p2.id))
        assertEquals(2, exported)

        val clip = clipboardText()
        assertTrue("Mixed export must use YAML document separator", clip.contains("\n---\n"))
        val docs = Yaml(SafeConstructor(LoaderOptions())).loadAll(clip).toList()
        assertEquals(2, docs.size)
        assertEquals("rule", (docs[0] as Map<*, *>)["mode"])
        assertEquals("global", (docs[1] as Map<*, *>)["mode"])
    }

    @Test
    fun removeDuplicateServerPreservesPinnedCopyAndRemovesUnpinnedCopy() {
        val dupYaml = "mode: rule\nrules:\n  - MATCH,DIRECT\n"
        val unpinned = createSyncedProfile("Unpinned", dupYaml)
        val pinned = createSyncedProfile("Pinned", dupYaml)
        assertTrue(MmkvManager.togglePinnedServer(pinned.id))

        viewModel.subscriptionId = ""
        viewModel.reloadServerList(notify = false)

        val removed = viewModel.removeDuplicateServer()
        assertEquals(1, removed)
        val remainingIds = MihomoProfileStore.profiles(context).map { it.id }
        assertEquals(listOf(pinned.id), remainingIds)
        assertFalse(unpinned.id in remainingIds)
    }

    // 4. share_clipboard vs share_full_clipboard & ShareConfigBottomSheet

    @Test
    fun shareClipboardCopiesRealUriForSingleNodeAndHidesForMultiNodeCustomYaml() {
        val singleNodeYaml = """
            mode: rule
            proxies:
              - name: VlessNode
                type: vless
                server: vless.example.com
                port: 443
                uuid: 11111111-1111-1111-1111-111111111111
                tls: true
                servername: vless.example.com
                network: ws
                ws-opts:
                  path: /ws
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val multiNodeYaml = """
            mode: rule
            proxies:
              - {name: A, type: trojan, server: a.example.com, port: 443, password: p1}
              - {name: B, type: trojan, server: b.example.com, port: 443, password: p2}
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val subUrl = "https://sub.example.com/feed.yaml"
        val single = createSyncedProfile("Single VLESS", singleNodeYaml)
        val multi = createSyncedProfile("Multi YAML", multiNodeYaml)
        val subProfile = createSyncedProfile("Sub Profile", multiNodeYaml)
        subscriptions += MikuSubscriptions.Subscription(
            id = subProfile.id,
            name = "Sub Profile",
            url = subUrl,
            autoUpdate = true,
            intervalMinutes = 60,
            throughProxy = false,
            lastUpdatedMillis = 1L,
        )

        // Single-node: share2Clipboard copies real vless:// URI, NOT raw YAML.
        assertEquals(0, AngConfigManager.share2Clipboard(context, single.id))
        val singleClip = clipboardText()
        assertTrue("Single-node share_clipboard must copy vless:// URI, got: $singleClip", singleClip.startsWith("vless://"))
        assertFalse("share_clipboard must never copy raw YAML", singleClip.contains("proxies:"))

        // Subscription: share2Clipboard copies subscription URL.
        assertEquals(0, AngConfigManager.share2Clipboard(context, subProfile.id))
        assertEquals(subUrl, clipboardText())

        // Hysteria2 single-node: hop-interval and bandwidth survive YAML -> share URI round-trip.
        val hy2Yaml = """
            mode: rule
            proxies:
              - name: Hy2Node
                type: hysteria2
                server: hy2.example.com
                port: 443
                password: hy2-password
                sni: hy2.example.com
                ports: 10000-20000
                hop-interval: 25
                up: 20 Mbps
                down: 80 Mbps
            rules:
              - MATCH,DIRECT
        """.trimIndent()
        val hy2 = createSyncedProfile("Single Hy2", hy2Yaml)
        assertEquals(0, AngConfigManager.share2Clipboard(context, hy2.id))
        val hy2Clip = clipboardText()
        assertTrue("Hy2 share_clipboard must copy hysteria2:// URI, got: $hy2Clip", hy2Clip.startsWith("hysteria2://"))
        val hy2Parsed = com.miku.ray.fmt.Hysteria2Fmt.parse(hy2Clip)
        assertEquals("10000-20000", hy2Parsed.portHopping)
        assertEquals("25", hy2Parsed.portHoppingInterval)
        assertEquals("20 Mbps", hy2Parsed.bandwidthUp)
        assertEquals("80 Mbps", hy2Parsed.bandwidthDown)

        // Multi-node non-subscription: share2Clipboard fails (-1) and never copies raw YAML.
        assertEquals(-1, AngConfigManager.share2Clipboard(context, multi.id))

        // share_full_clipboard copies full YAML.
        assertEquals(0, AngConfigManager.shareFullContent2Clipboard(context, multi.id))
        assertEquals(multiNodeYaml, clipboardText())

        // ShareConfigBottomSheet hides share_clipboard for multi-node custom YAML, shows it for single-node & subscription.
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()

            val multiSheet = ShareConfigBottomSheet.newInstance(multi.id, EConfigType.CUSTOM.value)
            multiSheet.showNow(activity.supportFragmentManager, "multi_sheet")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(
                "share_clipboard must be GONE when no share URI/URL is available",
                View.GONE,
                multiSheet.requireView().findViewById<View>(R.id.share_clipboard).visibility,
            )
            multiSheet.dismissNow()

            val singleSheet = ShareConfigBottomSheet.newInstance(single.id, EConfigType.VLESS.value)
            singleSheet.showNow(activity.supportFragmentManager, "single_sheet")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(
                "share_clipboard must be VISIBLE for single-node config with URI",
                View.VISIBLE,
                singleSheet.requireView().findViewById<View>(R.id.share_clipboard).visibility,
            )
            singleSheet.dismissNow()

            val subSheet = ShareConfigBottomSheet.newInstance(subProfile.id, EConfigType.CUSTOM.value)
            subSheet.showNow(activity.supportFragmentManager, "sub_sheet")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(
                "share_clipboard must be VISIBLE for subscription profile with URL",
                View.VISIBLE,
                subSheet.requireView().findViewById<View>(R.id.share_clipboard).visibility,
            )
            subSheet.dismissNow()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    // 5. "All" tab (subscriptionId == "") coercion bugs

    @Test
    fun allTabOperationsCoverEveryGroupInsteadOfCoercingToDefaultGroup() {
        val workGroup = ProfileGroups.create(context, "Work")
        val pDefault = createSyncedProfile("DefaultNode", "mode: rule\nrules:\n  - MATCH,DIRECT\n", AppConfig.DEFAULT_SUBSCRIPTION_ID)
        val pWork = createSyncedProfile("WorkNode", "mode: rule\nrules:\n  - MATCH,DIRECT\n", workGroup.id)

        // 5a. buildGroupExportPayload("", "All") must export profiles from ALL groups.
        val payload = MikuRayGroupFileManager.buildGroupExportPayload("", "All")
        assertNotNull(payload)
        assertEquals(
            "All-tab group export must include profiles from every group",
            setOf("DefaultNode", "WorkNode"),
            payload!!.profiles.map { it.profile.remarks }.toSet(),
        )

        // Seed delays, country codes, traffic, and daily/all-time history.
        MmkvManager.encodeServerTestDelayMillis(pDefault.id, 40L)
        MmkvManager.encodeServerTestDelayMillis(pWork.id, 80L)
        MmkvManager.encodeServerCountryCode(pDefault.id, "JP")
        MmkvManager.encodeServerCountryCode(pWork.id, "US")
        MmkvManager.addProfileTraffic(pDefault.id, 100L, 200L)
        MmkvManager.addProfileTraffic(pWork.id, 300L, 400L)
        MmkvManager.addTotalTrafficAllTime(5000L, 6000L)
        MmkvManager.addDailyTraffic(1000L, 2000L)
        context.getSharedPreferences("mihomo_traffic", Context.MODE_PRIVATE).edit()
            .putLong("${pDefault.id}.upload", 100L)
            .putLong("${pDefault.id}.download", 200L)
            .putLong("${pWork.id}.upload", 300L)
            .putLong("${pWork.id}.download", 400L)
            .commit()

        viewModel.subscriptionId = ""

        // 5b. resetGroupTraffic() on All tab resets ALL groups' profile traffic without wiping all-time/daily history.
        viewModel.resetGroupTraffic()
        assertEquals(MihomoTrafficStore.Totals(0, 0), MihomoTrafficStore.totals(context, pDefault.id))
        assertEquals(MihomoTrafficStore.Totals(0, 0), MihomoTrafficStore.totals(context, pWork.id))
        assertEquals(0L, MmkvManager.decodeServerAffiliationInfo(pDefault.id)?.uplinkTotal ?: 0L)
        assertEquals(0L, MmkvManager.decodeServerAffiliationInfo(pWork.id)?.uplinkTotal ?: 0L)
        assertEquals(5000L to 6000L, MmkvManager.getTotalTrafficDetail())
        assertEquals(1000L to 2000L, MmkvManager.getTodayTrafficDetail())

        // 5c. clearTestResultsForGroup() on All tab clears ALL groups' test delays.
        viewModel.clearTestResultsForGroup()
        assertEquals(0L, MmkvManager.decodeServerAffiliationInfo(pDefault.id)?.testDelayMillis ?: 0L)
        assertEquals(0L, MmkvManager.decodeServerAffiliationInfo(pWork.id)?.testDelayMillis ?: 0L)

        // 5d. clearCountryCodesForGroup() on All tab clears ALL groups' country codes.
        viewModel.clearCountryCodesForGroup()
        assertNull(MmkvManager.decodeServerAffiliationInfo(pDefault.id)?.countryCode)
        assertNull(MmkvManager.decodeServerAffiliationInfo(pWork.id)?.countryCode)
    }

    // 6. ProxyGroupsActivity & ProxyMemberAdapter offline/non-live probe guard

    @Test
    fun proxyGroupsHidesAndGuardsProbeWhenOfflineOrNonActiveProfile() {
        val delayCalls = AtomicInteger(0)
        val group = MikuRouting.Group(
            name = "Select",
            type = "select",
            members = listOf(
                MikuRouting.Exit("Fast", group = false, delay = -1, type = "VLESS"),
                MikuRouting.Exit("Slow", group = false, delay = -1, type = "VLESS"),
            ),
            selected = "Fast",
            automatic = false,
            pinned = false,
        )
        MikuRouting.impl = object : MikuRouting.Impl {
            override fun state() = MikuRouting.State("rule", null, emptyList())
            override fun mode(value: String) = true
            override fun exit(name: String) = true
            // Active profile is "other-profile", NOT "p1" -> !live!
            override fun activeProfileId(): String = "other-profile"
            override fun groups(profileId: String?) = listOf(group)
            override fun selectGroupMember(group: String, member: String, profileId: String?): Boolean = true
            override fun delay(name: String): Int {
                delayCalls.incrementAndGet()
                return 33
            }
        }

        val intent = Intent(context, ProxyGroupsActivity::class.java)
            .putExtra(ProxyGroupsActivity.EXTRA_PROFILE_ID, "p1")
        val controller = Robolectric.buildActivity(ProxyGroupsActivity::class.java, intent).setup()
        try {
            val activity = controller.get()
            val recycler = activity.findViewById<RecyclerView>(R.id.member_list)

            val deadline = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < deadline && recycler.adapter?.itemCount != 2) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            recycler.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            )
            recycler.layout(0, 0, 1080, 1920)

            assertEquals(2, recycler.childCount)
            val testBtn = recycler.getChildAt(0).findViewById<View>(R.id.member_test)
            assertNotEquals("member_test must be hidden when !live", View.VISIBLE, testBtn.visibility)
            assertFalse("member_test must be disabled when !live", testBtn.isEnabled)

            // Direct probe() call must also be guarded when !live.
            val probeMethod = ProxyGroupsActivity::class.java
                .getDeclaredMethod("probe", String::class.java)
                .apply { isAccessible = true }
            probeMethod.invoke(activity, "Fast")
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(100)
            assertEquals("probe() must not call impl.delay when !live", 0, delayCalls.get())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    // 7. Dead hook removal & GroupServerFragment reroute

    @Test
    fun deadHooksRemovedAndLegacyCompositeTypesRouteToCustomConfigEditor() {
        assertTrue(
            "MainAdapterListener must not declare dead onPinToggle",
            MainAdapterListener::class.java.declaredMethods.none { it.name == "onPinToggle" },
        )

        // Verify GroupServerFragment routes POLICYGROUP and PROXYCHAIN to ServerCustomConfigActivity when MikuProfiles.impl is null.
        writeStaticField(MikuProfiles, "impl", null)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val fragment = GroupServerFragment.newInstance(AppConfig.DEFAULT_SUBSCRIPTION_ID)
            activity.supportFragmentManager.beginTransaction()
                .add(android.R.id.content, fragment)
                .commitNow()
            shadowOf(Looper.getMainLooper()).idle()

            val editMethod = GroupServerFragment::class.java
                .getDeclaredMethod("editServer", String::class.java, ProfileItem::class.java)
                .apply { isAccessible = true }

            for (type in listOf(EConfigType.POLICYGROUP, EConfigType.PROXYCHAIN)) {
                shadowOf(application).clearNextStartedActivities()
                editMethod.invoke(fragment, "legacy-guid", ProfileItem(configType = type))
                val started = shadowOf(application).nextStartedActivity
                assertNotNull("Expected activity launch for $type", started)
                assertEquals(
                    ServerCustomConfigActivity::class.java.name,
                    started.component?.className,
                )
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
