package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.fragment.app.FragmentHostCallback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.recyclerview.widget.RecyclerView
import com.miku.ray.AngApplication
import com.miku.ray.MikuProfiles
import com.miku.ray.MikuSubscriptions
import com.miku.ray.R
import com.miku.ray.handler.MmkvManager
import com.miku.ray.dto.entities.SubscriptionCache
import com.miku.ray.dto.entities.SubscriptionItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.ui.main.GroupServerFragment
import com.miku.ray.ui.main.MainActivity
import com.miku.ray.ui.main.MainRepository
import com.miku.ray.ui.main.MainViewModel
import com.miku.ray.ui.server.ServerAnytlsActivity
import com.miku.ray.ui.server.ServerVmessActivity
import com.miku.ray.ui.subscription.SubSettingActivity
import com.mikubox.mihomo.core.MikuRayBridgeContext
import com.mikubox.mihomo.core.MikuRayProfiles
import com.mikubox.mihomo.core.MikuRaySubscriptions
import com.mikubox.mihomo.profile.MihomoProfileImporter
import com.mikubox.mihomo.profile.MihomoProfileStore
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28],
    application = com.mikubox.mihomo.TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.schemes_sub_refresh_sandbox"],
)
class SchemesAndSubRefreshTest {
    private lateinit var context: Context
    private var previousSubscriptionsImpl: MikuSubscriptions.Impl? = null
    private var previousProfilesImpl: MikuProfiles.Impl? = null
    private var previousBridgeContext: Context? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(context as Application)
            .grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        UiFeedbackShadowMmkv.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        previousSubscriptionsImpl = readField(MikuSubscriptions, "impl") as MikuSubscriptions.Impl?
        previousProfilesImpl = readField(MikuProfiles, "impl") as MikuProfiles.Impl?
        previousBridgeContext = readField(MikuRayBridgeContext, "application") as Context?
    }

    @After
    fun tearDown() {
        writeField(MikuSubscriptions, "impl", previousSubscriptionsImpl)
        writeField(MikuProfiles, "impl", previousProfilesImpl)
        writeField(MikuRayBridgeContext, "application", previousBridgeContext)
        UiFeedbackShadowMmkv.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun importUriAcceptsWireguardAnytlsAndHysteria2WithoutContentResolverFallback() {
        val wireguardUri = Uri.parse(
            "wireguard://privKey123@wg.example.com:51820?publickey=pubKey456&address=172.16.0.2/32#WG%20Node",
        )
        val anytlsUri = Uri.parse(
            "anytls://secret-pass@anytls.example.com:8443?sni=cdn.example.com&insecure=1#AnyTLS%20Node",
        )
        val hysteria2Uri = Uri.parse(
            "hysteria2://hy2-pass@hy2.example.com:443?sni=hy2.example.com#Hy2%20Node",
        )

        val wgProfile = MihomoProfileImporter.importUri(context, wireguardUri)
        val wgProxy = parseSingleProxy(wgProfile.config)
        assertEquals("WG Node", wgProfile.name)
        assertEquals("wireguard", wgProxy["type"])
        assertEquals("wg.example.com", wgProxy["server"])
        assertEquals(51820, wgProxy["port"])
        assertEquals("privKey123", wgProxy["private-key"])
        assertEquals("pubKey456", wgProxy["public-key"])
        assertEquals("172.16.0.2/32", wgProxy["ip"])

        val anytlsProfile = MihomoProfileImporter.importUri(context, anytlsUri)
        val anytlsProxy = parseSingleProxy(anytlsProfile.config)
        assertEquals("AnyTLS Node", anytlsProfile.name)
        assertEquals("anytls", anytlsProxy["type"])
        assertEquals("anytls.example.com", anytlsProxy["server"])
        assertEquals(8443, anytlsProxy["port"])
        assertEquals("secret-pass", anytlsProxy["password"])
        assertEquals("cdn.example.com", anytlsProxy["sni"])
        assertEquals(true, anytlsProxy["skip-cert-verify"])

        val hy2Profile = MihomoProfileImporter.importUri(context, hysteria2Uri)
        val hy2Proxy = parseSingleProxy(hy2Profile.config)
        assertEquals("Hy2 Node", hy2Profile.name)
        assertEquals("hysteria2", hy2Proxy["type"])
        assertEquals("hy2.example.com", hy2Proxy["server"])
        assertEquals(443, hy2Proxy["port"])
        assertEquals("hy2-pass", hy2Proxy["password"])
        assertEquals("hy2.example.com", hy2Proxy["sni"])

        assertEquals(3, MihomoProfileStore.profiles(context).size)
    }

    @Test
    fun importUriAcceptsUppercaseWireguardUnderTurkishLocale() {
        val previousLocale = Locale.getDefault()
        Locale.setDefault(Locale("tr", "TR"))
        try {
            val uri = Uri.parse(
                "WIREGUARD://privKey123@wg.example.com:51820?publickey=pubKey456&address=172.16.0.2/32#TR%20Node",
            )
            val profile = MihomoProfileImporter.importUri(context, uri)
            val proxy = parseSingleProxy(profile.config)
            assertEquals("TR Node", profile.name)
            assertEquals("wireguard", proxy["type"])
            assertEquals("wg.example.com", proxy["server"])
            assertEquals(51820, proxy["port"])
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun manifestDeclaresWireguardAnytlsAndHysteria2ViewIntentSchemes() {
        val manifestFile = File("src/main/AndroidManifest.xml")
        assertTrue("Manifest file must exist: ${manifestFile.path}", manifestFile.isFile)
        val doc = DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(manifestFile)
        val androidNs = "http://schemas.android.com/apk/res/android"
        val activities = doc.getElementsByTagName("activity")
        var importActivity: Element? = null
        for (i in 0 until activities.length) {
            val element = activities.item(i) as Element
            val name = element.getAttributeNS(androidNs, "name")
            if (name == ".service.MihomoImportActivity" || name == "com.mikubox.mihomo.service.MihomoImportActivity") {
                importActivity = element
                break
            }
        }
        assertNotNull("MihomoImportActivity must be declared in AndroidManifest.xml", importActivity)

        val declaredSchemes = mutableSetOf<String>()
        val filters = importActivity!!.getElementsByTagName("intent-filter")
        for (i in 0 until filters.length) {
            val filter = filters.item(i) as Element
            val actions = filter.getElementsByTagName("action")
            val hasView = (0 until actions.length).any {
                (actions.item(it) as Element).getAttributeNS(androidNs, "name") == Intent.ACTION_VIEW
            }
            if (!hasView) continue
            val dataNodes = filter.getElementsByTagName("data")
            for (j in 0 until dataNodes.length) {
                val scheme = (dataNodes.item(j) as Element).getAttributeNS(androidNs, "scheme")
                if (scheme.isNotBlank()) declaredSchemes += scheme
            }
        }

        val requiredSchemes = listOf("wireguard", "anytls", "hysteria2")
        for (scheme in requiredSchemes) {
            assertTrue(
                "AndroidManifest.xml MihomoImportActivity VIEW filter must declare scheme '$scheme' (found: $declaredSchemes)",
                scheme in declaredSchemes,
            )
            val resolved = context.packageManager.queryIntentActivities(
                Intent(Intent.ACTION_VIEW, Uri.parse("$scheme://node.example.com:443#test"))
                    .addCategory(Intent.CATEGORY_BROWSABLE)
                    .setPackage(context.packageName),
                0,
            )
            assertTrue(
                "Merged manifest must resolve $scheme:// to MihomoImportActivity",
                resolved.any { it.activityInfo.name == "com.mikubox.mihomo.service.MihomoImportActivity" },
            )
        }
    }

    @Test
    fun groupServerFragmentDispatchesAnytlsEditToServerAnytlsActivity() {
        writeField(MikuProfiles, "impl", null)
        val profile = com.miku.ray.dto.entities.ProfileItem.create(EConfigType.ANYTLS).apply {
            remarks = "AnyTLS Node"
            subscriptionId = "group-1"
            server = "anytls.example"
            serverPort = "443"
            password = "secret"
        }
        MmkvManager.encodeSubsList(mutableListOf("group-1"))
        MmkvManager.encodeServerConfig("anytls-guid", profile)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val mainActivity = controller.get()
            val fragment = GroupServerFragment.newInstance("group-1")
            mainActivity.supportFragmentManager.beginTransaction()
                .add(android.R.id.content, fragment, "test-group-1")
                .commitNow()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val recycler = fragment.requireView().findViewById<RecyclerView>(R.id.recycler_view)
            // MainRecyclerAdapter always appends 1 footer row (data.size + 1).
            waitUntil { recycler.adapter?.itemCount == 2 }
            recycler.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            )
            recycler.layout(0, 0, 1080, 1920)
            val row = recycler.findViewHolderForAdapterPosition(0)!!.itemView
            row.findViewById<View>(R.id.layout_edit).performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val started = Shadows.shadowOf(context as Application).nextStartedActivity
            assertNotNull("Clicking edit on an ANYTLS row must start its editor activity", started)
            assertNotEquals(
                "ANYTLS must not fall through to ServerVmessActivity",
                ServerVmessActivity::class.java.name,
                started.component?.className,
            )
            assertEquals(ServerAnytlsActivity::class.java.name, started.component?.className)
            assertEquals("anytls-guid", started.getStringExtra("guid"))
            assertEquals(EConfigType.ANYTLS.value, started.getIntExtra("createConfigType", -1))
            assertEquals("group-1", started.getStringExtra("subscriptionId"))
            assertFalse(started.getBooleanExtra("isRunning", true))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun subSettingActivityPreservesUpdateWhenConnectedOnlyWhenTogglingAutoUpdate() {
        MikuRayBridgeContext.attach(context)
        MikuSubscriptions.install(MikuRaySubscriptions)

        val profile = MihomoProfileStore.createSubscription(
            context = context,
            name = "Connected Only",
            url = "https://example.com/sub",
            intervalMinutes = 120L,
            updateWhenConnectedOnly = true,
            updateThroughProxy = true,
        )

        val controller = Robolectric.buildActivity(SubSettingActivity::class.java).setup()
        try {
            val activity = controller.get()
            val recycler = activity.findViewById<RecyclerView>(R.id.recycler_view)
            fun layoutRecycler() {
                recycler.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
                )
                recycler.layout(0, 0, 1080, 1920)
            }
            waitUntil { recycler.adapter?.itemCount == 1 }
            layoutRecycler()
            val firstToggle = recycler.findViewHolderForAdapterPosition(0)!!.itemView
                .findViewById<android.widget.CompoundButton>(R.id.chk_enable)
            assertTrue("Initial auto-update switch must be checked", firstToggle.isChecked)

            firstToggle.performClick()
            waitUntil {
                layoutRecycler()
                !MikuSubscriptions.list().single { it.id == profile.id }.autoUpdate &&
                    recycler.findViewHolderForAdapterPosition(0)?.itemView
                        ?.findViewById<android.widget.CompoundButton>(R.id.chk_enable)?.isChecked == false
            }
            val afterDisable = MikuSubscriptions.list().single { it.id == profile.id }
            assertFalse(afterDisable.autoUpdate)
            assertEquals(0L, afterDisable.intervalMinutes)
            assertTrue(afterDisable.throughProxy)
            assertTrue(
                "Disabling auto-update must preserve updateWhenConnectedOnly",
                afterDisable.updateWhenConnectedOnly,
            )

            val secondToggle = recycler.findViewHolderForAdapterPosition(0)!!.itemView
                .findViewById<android.widget.CompoundButton>(R.id.chk_enable)
            assertFalse("Switch must reflect disabled auto-update before re-enabling", secondToggle.isChecked)
            secondToggle.performClick()
            waitUntil { MikuSubscriptions.list().single { it.id == profile.id }.autoUpdate }
            val afterEnable = MikuSubscriptions.list().single { it.id == profile.id }
            assertTrue(afterEnable.autoUpdate)
            assertTrue(afterEnable.intervalMinutes >= 15L)
            assertTrue(afterEnable.throughProxy)
            assertTrue(
                "Re-enabling auto-update must preserve updateWhenConnectedOnly",
                afterEnable.updateWhenConnectedOnly,
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun waitUntil(timeoutMs: Long = 10_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(20L)
        }
        throw AssertionError("Timed out after ${timeoutMs}ms waiting for condition")
    }

    @Test
    fun mainRepositoryUpdateConfigViaSubRefreshesOnlyTargetedSubscription() = withPathRecordingServer { baseUrl, paths ->
        MikuRayBridgeContext.attach(context)
        MikuSubscriptions.install(MikuRaySubscriptions)
        MikuProfiles.install(MikuRayProfiles)

        val subA = MihomoProfileStore.createSubscription(context, "Sub A", "$baseUrl/sub-a", 0)
        val subB = MihomoProfileStore.createSubscription(context, "Sub B", "$baseUrl/sub-b", 0)

        val repo = MainRepository(TestAngApplication(context))
        try {
            val result = repo.updateConfigViaSub(
                SubscriptionCache(
                    guid = subA.id,
                    subscription = SubscriptionItem(remarks = subA.name, url = subA.subscriptionUrl.orEmpty()),
                ),
            )
            assertEquals(1, result.configCount)
            assertEquals(1, result.successCount)
            assertEquals(0, result.failureCount)
            assertEquals("Only subscription A should be requested", listOf("/sub-a"), paths.toList())
            assertTrue(MihomoProfileStore.profiles(context).single { it.id == subA.id }.config.isNotBlank())
            assertTrue(MihomoProfileStore.profiles(context).single { it.id == subB.id }.config.isBlank())
        } finally {
            repo.close()
        }
    }

    @Test
    fun mainRepositoryUpdateConfigViaSubMatchesUrlWithRemarksAndSkipsUnknownOrDisabled() =
        withPathRecordingServer { baseUrl, paths ->
            MikuRayBridgeContext.attach(context)
            MikuSubscriptions.install(MikuRaySubscriptions)
            MikuProfiles.install(MikuRayProfiles)

            val subC = MihomoProfileStore.createSubscription(context, "Team C", "$baseUrl/shared", 0)
            val subD = MihomoProfileStore.createSubscription(context, "Team D", "$baseUrl/shared", 0)

            val repo = MainRepository(TestAngApplication(context))
            try {
                val unknown = repo.updateConfigViaSub(
                    SubscriptionCache(
                        guid = "missing-id",
                        subscription = SubscriptionItem(remarks = "Missing", url = "$baseUrl/missing"),
                    ),
                )
                assertEquals(1, unknown.skipCount)
                assertEquals(0, unknown.successCount)
                assertTrue(paths.isEmpty())

                val disabled = repo.updateConfigViaSub(
                    SubscriptionCache(
                        guid = subC.id,
                        subscription = SubscriptionItem(
                            remarks = subC.name,
                            url = subC.subscriptionUrl.orEmpty(),
                            enabled = false,
                        ),
                    ),
                )
                assertEquals(1, disabled.skipCount)
                assertEquals(0, disabled.successCount)
                assertTrue(paths.isEmpty())

                val targeted = repo.updateConfigViaSub(
                    SubscriptionCache(
                        guid = "stale-guid",
                        subscription = SubscriptionItem(remarks = subC.name, url = subC.subscriptionUrl.orEmpty()),
                    ),
                )
                assertEquals(1, targeted.configCount)
                assertEquals(1, targeted.successCount)
                assertEquals(listOf("/shared"), paths.toList())
                assertTrue(MihomoProfileStore.profiles(context).single { it.id == subC.id }.config.isNotBlank())
                assertTrue(MihomoProfileStore.profiles(context).single { it.id == subD.id }.config.isBlank())
            } finally {
                repo.close()
            }
        }

    @Test
    fun mainRepositoryUpdateConfigViaSubRejectsMismatchedRemarksOnUniqueUrlAndAmbiguousUrl() =
        withPathRecordingServer { baseUrl, paths ->
            MikuRayBridgeContext.attach(context)
            MikuSubscriptions.install(MikuRaySubscriptions)
            MikuProfiles.install(MikuRayProfiles)

            val subA = MihomoProfileStore.createSubscription(context, "Sub A", "$baseUrl/sub-a", 0)
            MihomoProfileStore.createSubscription(context, "Team C", "$baseUrl/shared", 0)
            MihomoProfileStore.createSubscription(context, "Team D", "$baseUrl/shared", 0)

            val repo = MainRepository(TestAngApplication(context))
            try {
                val mismatched = repo.updateConfigViaSub(
                    SubscriptionCache(
                        guid = "stale-guid",
                        subscription = SubscriptionItem(remarks = "Wrong Name", url = subA.subscriptionUrl.orEmpty()),
                    ),
                )
                assertEquals(1, mismatched.skipCount)
                assertEquals(0, mismatched.successCount)
                assertTrue(paths.isEmpty())

                val ambiguous = repo.updateConfigViaSub(
                    SubscriptionCache(
                        guid = "stale-guid",
                        subscription = SubscriptionItem(remarks = "", url = "$baseUrl/shared"),
                    ),
                )
                assertEquals(1, ambiguous.skipCount)
                assertEquals(0, ambiguous.successCount)
                assertTrue(paths.isEmpty())

                val blankRemarksUniqueUrl = repo.updateConfigViaSub(
                    SubscriptionCache(
                        guid = "stale-guid",
                        subscription = SubscriptionItem(remarks = "", url = subA.subscriptionUrl.orEmpty()),
                    ),
                )
                assertEquals(1, blankRemarksUniqueUrl.configCount)
                assertEquals(1, blankRemarksUniqueUrl.successCount)
                assertEquals(listOf("/sub-a"), paths.toList())
            } finally {
                repo.close()
            }
        }

    @Test
    fun mainRepositoryUpdateConfigViaSubReturnsFailureOnRefreshFalseAndException() {
        MikuProfiles.install(MikuRayProfiles)
        val entry = MikuSubscriptions.Subscription(
            id = "sub-1",
            name = "Sub 1",
            url = "https://example.com/sub-1",
            autoUpdate = false,
            intervalMinutes = 0L,
            throughProxy = false,
            updateWhenConnectedOnly = false,
            lastUpdatedMillis = 0L,
        )
        val cache = SubscriptionCache(
            guid = entry.id,
            subscription = SubscriptionItem(remarks = entry.name, url = entry.url),
        )
        val repo = MainRepository(TestAngApplication(context))
        try {
            MikuSubscriptions.install(object : MikuSubscriptions.Impl {
                override fun list() = listOf(entry)
                override fun upsert(
                    id: String?, name: String, url: String, autoUpdate: Boolean,
                    intervalMinutes: Long, throughProxy: Boolean, updateWhenConnectedOnly: Boolean,
                ): String? = null
                override fun remove(id: String) = Unit
                override fun refresh(id: String): Boolean = false
            })
            val returnedFalse = repo.updateConfigViaSub(cache)
            assertEquals(1, returnedFalse.configCount)
            assertEquals(0, returnedFalse.successCount)
            assertEquals(1, returnedFalse.failureCount)

            MikuSubscriptions.install(object : MikuSubscriptions.Impl {
                override fun list() = listOf(entry)
                override fun upsert(
                    id: String?, name: String, url: String, autoUpdate: Boolean,
                    intervalMinutes: Long, throughProxy: Boolean, updateWhenConnectedOnly: Boolean,
                ): String? = null
                override fun remove(id: String) = Unit
                override fun refresh(id: String): Boolean = error("refresh boom")
            })
            val refreshThrew = repo.updateConfigViaSub(cache)
            assertEquals(1, refreshThrew.configCount)
            assertEquals(0, refreshThrew.successCount)
            assertEquals(1, refreshThrew.failureCount)

            MikuSubscriptions.install(object : MikuSubscriptions.Impl {
                override fun list(): List<MikuSubscriptions.Subscription> = error("list boom")
                override fun upsert(
                    id: String?, name: String, url: String, autoUpdate: Boolean,
                    intervalMinutes: Long, throughProxy: Boolean, updateWhenConnectedOnly: Boolean,
                ): String? = null
                override fun remove(id: String) = Unit
                override fun refresh(id: String): Boolean = true
            })
            val listThrew = repo.updateConfigViaSub(cache)
            assertEquals(1, listThrew.configCount)
            assertEquals(0, listThrew.successCount)
            assertEquals(1, listThrew.failureCount)
        } finally {
            repo.close()
        }
    }

    private fun parseSingleProxy(yamlText: String): Map<*, *> {
        val doc = Yaml(SafeConstructor(LoaderOptions())).load<Map<*, *>>(yamlText)
        val proxies = doc["proxies"] as? List<*>
        assertNotNull("Config YAML must contain proxies list:\n$yamlText", proxies)
        assertEquals("Config YAML must contain exactly one proxy:\n$yamlText", 1, proxies!!.size)
        return proxies.single() as Map<*, *>
    }

    private fun withPathRecordingServer(test: (String, CopyOnWriteArrayList<String>) -> Unit) {
        val paths = CopyOnWriteArrayList<String>()
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val worker = Thread {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: SocketException) {
                    break
                }
                socket.use {
                    it.soTimeout = 5000
                    val reader = it.getInputStream().bufferedReader()
                    val requestLine = reader.readLine().orEmpty()
                    val path = requestLine.split(' ').getOrNull(1).orEmpty()
                    if (path.isNotEmpty()) paths += path
                    while (!reader.readLine().isNullOrEmpty()) {
                        // consume headers
                    }
                    val body = "mode: rule\nrules:\n  - MATCH,DIRECT\n".toByteArray()
                    val response = "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                    it.getOutputStream().apply {
                        write(response.toByteArray())
                        write(body)
                        flush()
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            test("http://127.0.0.1:${server.localPort}", paths)
        } finally {
            server.close()
            worker.join(1000)
        }
    }

    private class TestAngApplication(base: Context) : AngApplication() {
        init {
            attachBaseContext(base)
        }
    }

    private fun readField(target: Any, name: String): Any? {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            try {
                return cls.getDeclaredField(name).apply { isAccessible = true }.get(target)
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            }
        }
        throw NoSuchFieldException("Field '$name' not found on ${target.javaClass.name}")
    }

    private fun writeField(target: Any, name: String, value: Any?) {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            try {
                cls.getDeclaredField(name).apply { isAccessible = true }.set(target, value)
                return
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            }
        }
        throw NoSuchFieldException("Field '$name' not found on ${target.javaClass.name}")
    }
}
