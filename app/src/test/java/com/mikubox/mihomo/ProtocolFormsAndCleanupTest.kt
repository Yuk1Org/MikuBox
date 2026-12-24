package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.textfield.TextInputLayout
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.dto.entities.AssetUrlItem
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.enums.NetworkType
import com.miku.ray.fmt.Hysteria2Fmt
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.SettingsManager
import com.miku.ray.ui.preference.activity.AdvancedSettingsActivity
import com.miku.ray.ui.preference.preferencesearch.PreferenceItem
import com.miku.ray.ui.preference.preferencesearch.SearchConfiguration
import com.miku.ray.ui.preference.preferencesearch.SummaryResolver
import com.miku.ray.ui.server.ServerAnytlsActivity
import com.miku.ray.ui.server.ServerHysteria2Activity
import com.miku.ray.ui.server.ServerShadowsocksActivity
import com.miku.ray.ui.server.ServerSocksActivity
import com.miku.ray.ui.server.ServerTrojanActivity
import com.miku.ray.ui.server.ServerVlessActivity
import com.miku.ray.ui.server.ServerVmessActivity
import com.miku.ray.ui.server.ServerWireguardActivity
import com.miku.ray.ui.userasset.UserAssetAdapter
import com.miku.ray.ui.userasset.UserAssetViewModel
import com.mikubox.mihomo.core.CoreOverrides
import com.mikubox.mihomo.core.MihomoAdvancedSettingsFragment
import com.mikubox.mihomo.core.MihomoVpnSettingsFragment
import com.mikubox.mihomo.profile.MihomoSubscriptionDecoder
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
import org.robolectric.annotation.Config
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.protocol_forms_cleanup_sandbox"],
)
class ProtocolFormsAndCleanupTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        UiFeedbackShadowMmkv.reset()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        UiFeedbackShadowMmkv.reset()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun countryCodeTimeoutParsesDecimalSecondsAndClampsRange() {
        MmkvManager.encodeSettings(AppConfig.PREF_COUNTRY_CODE_TIMEOUT, "3.5")
        assertEquals(3500, SettingsManager.getCountryCodeTestTimeout())

        MmkvManager.encodeSettings(AppConfig.PREF_COUNTRY_CODE_TIMEOUT, "1.25")
        assertEquals(1250, SettingsManager.getCountryCodeTestTimeout())

        MmkvManager.encodeSettings(AppConfig.PREF_COUNTRY_CODE_TIMEOUT, "0.2")
        assertEquals(1000, SettingsManager.getCountryCodeTestTimeout())

        MmkvManager.encodeSettings(AppConfig.PREF_COUNTRY_CODE_TIMEOUT, "30")
        assertEquals(15000, SettingsManager.getCountryCodeTestTimeout())

        for (invalid in listOf("", "abc", "0", "-3.5", "NaN")) {
            MmkvManager.encodeSettings(AppConfig.PREF_COUNTRY_CODE_TIMEOUT, invalid)
            assertEquals("Invalid timeout '$invalid' must fall back to 5000ms", 5000, SettingsManager.getCountryCodeTestTimeout())
        }

        MmkvManager.encodeSettings(AppConfig.PREF_COUNTRY_CODE_TIMEOUT, "3.5")
        val fragment = hostFragment(MihomoAdvancedSettingsFragment())
        val timeoutPref = fragment.findPreference<EditTextPreference>(AppConfig.PREF_COUNTRY_CODE_TIMEOUT)
        assertNotNull(timeoutPref)
        assertEquals("3.5", timeoutPref!!.summary?.toString())
        assertTrue(timeoutPref.onPreferenceChangeListener!!.onPreferenceChange(timeoutPref, "2.5"))
        assertEquals("2.5", timeoutPref.summary?.toString())
        assertFalse(timeoutPref.onPreferenceChangeListener!!.onPreferenceChange(timeoutPref, "not-a-number"))
    }

    @Test
    fun deadPreferencesAreAbsentFromXmlAndCoreOverrides() {
        val advanced = hostFragment(MihomoAdvancedSettingsFragment())
        assertNull(advanced.findPreference<Preference>("global-client-fingerprint"))
        assertNull(advanced.findPreference<Preference>(AppConfig.PREF_REAL_PING_CONCURRENCY))
        assertNull(advanced.findPreference<Preference>(AppConfig.PREF_IS_BOOTED))
        assertNotNull(advanced.findPreference<Preference>("tls-verification"))

        val vpn = hostFragment(MihomoVpnSettingsFragment())
        for (key in listOf(
            "on_demand",
            "on-demand.enabled",
            "on-demand.WIFI",
            "on-demand.CELLULAR",
            "on-demand.ETHERNET",
            "on-demand.OTHER",
            "on-demand.excluded",
            "on-demand.permission",
        )) {
            assertNull("Dead preference '$key' must not exist in pref_vpn_settings.xml", vpn.findPreference<Preference>(key))
        }

        // Legacy persisted client_fingerprint must never leak into CoreOverrides.coreJson.
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE)
            .edit()
            .putString("client_fingerprint", "CHROME")
            .commit()
        assertFalse(CoreOverrides.coreJson(context).has("global-client-fingerprint"))

        // Dead onModeHelpClicked handler must be removed from AdvancedSettingsActivity.
        assertTrue(
            AdvancedSettingsActivity::class.java.declaredMethods.none { it.name == "onModeHelpClicked" },
        )
    }

    @Test
    fun vpnBypassLanXmlMatchesAllFourRuntimeModesForSettingsSearch() {
        for (locale in listOf(Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE)) {
            val localized = localizedContext(locale)
            val expected = mapOf(
                "0" to localized.getString(R.string.mihomo_route_profile),
                "1" to localized.getString(R.string.mihomo_route_public),
                "2" to localized.getString(R.string.mihomo_route_all),
                "3" to localized.getString(R.string.mihomo_route_custom),
            )
            for ((value, label) in expected) {
                val summary = parsePreferenceSummary(localized, R.xml.pref_vpn_settings, AppConfig.PREF_VPN_BYPASS_LAN, value)
                assertEquals("Locale $locale mode $value must resolve summary", label, summary)
            }
        }
    }

    @Test
    fun hysteria2BandwidthAndPortHopRoundTripThroughUriAndDecoder() {
        val item = ProfileItem.create(EConfigType.HYSTERIA2).apply {
            remarks = "Hy2 Hop"
            server = "hy2.example.com"
            serverPort = "443"
            password = "secret-password"
            obfsPassword = "salamander-pass"
            portHopping = "10000-20000"
            portHoppingInterval = "25"
            bandwidthUp = "20 Mbps"
            bandwidthDown = "80 Mbps"
            sni = "hy2.example.com"
            alpn = "h3"
            pinnedCA256 = "AA:BB:CC"
            insecure = true
        }

        val uri = Hysteria2Fmt.toUri(item)
        val fullLink = EConfigType.HYSTERIA2.protocolScheme + uri

        val parsed = Hysteria2Fmt.parse(fullLink)
        assertEquals("10000-20000", parsed.portHopping)
        assertEquals("25", parsed.portHoppingInterval)
        assertEquals("20 Mbps", parsed.bandwidthUp)
        assertEquals("80 Mbps", parsed.bandwidthDown)
        assertEquals("salamander-pass", parsed.obfsPassword)
        assertEquals("AA:BB:CC", parsed.pinnedCA256)

        val proxy = decodeSingleProxy(fullLink)
        assertEquals("hysteria2", proxy["type"])
        assertEquals("10000-20000", proxy["ports"])
        assertEquals(25, proxy["hop-interval"])
        assertEquals("20 Mbps", proxy["up"])
        assertEquals("80 Mbps", proxy["down"])
        assertEquals("salamander", proxy["obfs"])
        assertEquals("salamander-pass", proxy["obfs-password"])
        assertEquals("AA:BB:CC", proxy["fingerprint"])
        assertEquals(listOf("h3"), proxy["alpn"])
        assertEquals(true, proxy["skip-cert-verify"])

        val rangeItem = item.copy(portHoppingInterval = "15-30")
        val rangeProxy = decodeSingleProxy(EConfigType.HYSTERIA2.protocolScheme + Hysteria2Fmt.toUri(rangeItem))
        assertEquals("15-30", rangeProxy["hop-interval"])
    }

    @Test
    fun serverProtocolFormsHideUnsupportedXrayControls() {
        val vmessTls = launchServerForm(
            ServerVmessActivity::class.java,
            ProfileItem.create(EConfigType.VMESS).apply {
                network = NetworkType.WS.type
                security = AppConfig.TLS
            },
        )
        assertViewOrAncestorGone(vmessTls.findViewById(R.id.lay_mux_enabled))
        assertUnsupportedTransportGone(vmessTls.window.decorView)
        assertUnsupportedTlsGone(vmessTls.window.decorView, allowPinnedCa256 = false, allowFingerprint = true, isReality = false)

        val vlessKcpReality = launchServerForm(
            ServerVlessActivity::class.java,
            ProfileItem.create(EConfigType.VLESS).apply {
                network = NetworkType.KCP.type
                security = AppConfig.REALITY
            },
        )
        assertViewOrAncestorGone(vlessKcpReality.findViewById(R.id.lay_mux_enabled))
        assertUnsupportedTransportGone(vlessKcpReality.window.decorView)
        assertUnsupportedTlsGone(vlessKcpReality.window.decorView, allowPinnedCa256 = false, allowFingerprint = true, isReality = true)

        val trojanXhttpTls = launchServerForm(
            ServerTrojanActivity::class.java,
            ProfileItem.create(EConfigType.TROJAN).apply {
                network = NetworkType.XHTTP.type
                security = AppConfig.TLS
            },
        )
        assertViewOrAncestorGone(trojanXhttpTls.findViewById(R.id.lay_mux_enabled))
        assertUnsupportedTransportGone(trojanXhttpTls.window.decorView)
        assertUnsupportedTlsGone(trojanXhttpTls.window.decorView, allowPinnedCa256 = false, allowFingerprint = true, isReality = false)

        val shadowsocks = launchServerForm(
            ServerShadowsocksActivity::class.java,
            ProfileItem.create(EConfigType.SHADOWSOCKS).apply {
                network = NetworkType.WS.type
                security = AppConfig.TLS
            },
        )
        assertViewOrAncestorGone(shadowsocks.findViewById(R.id.til_network))
        assertViewOrAncestorGone(shadowsocks.findViewById(R.id.lay_stream_security))
        assertViewOrAncestorGone(shadowsocks.findViewById(R.id.lay_mux_enabled))

        val socks = Robolectric.buildActivity(ServerSocksActivity::class.java).setup().get()
        assertViewOrAncestorGone(socks.findViewById(R.id.lay_mux_enabled))

        val wireguard = Robolectric.buildActivity(ServerWireguardActivity::class.java).setup().get()
        val wgFm = wireguard.findViewById<View>(R.id.et_fm)
        assertViewOrAncestorGone(wgFm)
        assertEquals(View.GONE, findAncestor<TextInputLayout>(wgFm)?.visibility)

        val anytls = launchServerForm(
            ServerAnytlsActivity::class.java,
            ProfileItem.create(EConfigType.ANYTLS).apply { security = AppConfig.TLS },
        )
        assertUnsupportedTlsGone(anytls.window.decorView, allowPinnedCa256 = false, allowFingerprint = true, isReality = false)

        val hy2 = launchServerForm(
            ServerHysteria2Activity::class.java,
            ProfileItem.create(EConfigType.HYSTERIA2).apply { security = AppConfig.TLS },
        )
        assertUnsupportedTlsGone(hy2.window.decorView, allowPinnedCa256 = true, allowFingerprint = false, isReality = false)
    }

    @Test
    fun userAssetAdapterDoesNotAttachNoOpCardClickListener() {
        val host = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        host.setTheme(R.style.AppThemeBase)
        val viewModel = UserAssetViewModel()
        runBlocking { viewModel.reload(AppConfig.GEO_FILES_SOURCES.first(), context.cacheDir).join() }

        val adapter = UserAssetAdapter(viewModel, null)
        assertTrue("Expected built-in geo assets in UserAssetViewModel", adapter.itemCount > 0)
        val holder = adapter.onCreateViewHolder(FrameLayout(host), 0)
        adapter.onBindViewHolder(holder, 0)

        assertFalse("layoutCard must not attach an empty no-op click listener", holder.binding.layoutCard.hasOnClickListeners())
    }

    private fun <T : android.app.Activity> launchServerForm(clazz: Class<T>, profile: ProfileItem): T {
        val guid = "test-${clazz.simpleName}-${System.nanoTime()}"
        MmkvManager.encodeServerConfig(guid, profile)
        val intent = Intent(context, clazz).putExtra("guid", guid)
        return Robolectric.buildActivity(clazz, intent).setup().get()
    }

    private fun assertUnsupportedTransportGone(root: View) {
        assertEquals("layout_kcp must be GONE", View.GONE, root.findViewById<View>(R.id.layout_kcp)?.visibility)
        assertEquals("layout_extra must be GONE", View.GONE, root.findViewById<View>(R.id.layout_extra)?.visibility)
        assertEquals("layout_fm must be GONE", View.GONE, root.findViewById<View>(R.id.layout_fm)?.visibility)
        assertEquals("layout_browser_dialer must be GONE", View.GONE, root.findViewById<View>(R.id.layout_browser_dialer)?.visibility)
    }

    private fun assertUnsupportedTlsGone(
        root: View,
        allowPinnedCa256: Boolean,
        allowFingerprint: Boolean,
        isReality: Boolean,
    ) {
        assertEquals(View.GONE, root.findViewById<View>(R.id.btn_pinned_ca256_action)?.visibility)
        assertEquals(View.GONE, root.findViewById<View>(R.id.lay_ech_config_list)?.visibility)
        root.findViewById<View>(R.id.lay_verify_peer_cert_by_name)?.let { assertEquals(View.GONE, it.visibility) }
        root.findViewById<View>(R.id.lay_mldsa65_verify)?.let { assertEquals(View.GONE, it.visibility) }
        assertEquals(
            if (allowPinnedCa256 && !isReality) View.VISIBLE else View.GONE,
            root.findViewById<View>(R.id.lay_pinned_ca256)?.visibility,
        )
        root.findViewById<View>(R.id.lay_stream_fingerprint)?.let {
            assertEquals(if (allowFingerprint) View.VISIBLE else View.GONE, it.visibility)
        }
    }

    private fun assertViewOrAncestorGone(view: View?) {
        assertNotNull("Expected view in inflated hierarchy", view)
        var current: View? = view
        var gone = false
        while (current != null) {
            if (current.visibility == View.GONE) {
                gone = true
                break
            }
            current = current.parent as? View
        }
        assertTrue("Expected view ${view!!.id} or one of its ancestors to be View.GONE", gone)
    }

    private inline fun <reified T : ViewGroup> findAncestor(view: View?): T? {
        var current = view?.parent
        while (current != null) {
            if (current is T) return current
            current = current.parent
        }
        return null
    }

    @Suppress("UNCHECKED_CAST")
    private fun decodeSingleProxy(link: String): Map<String, Any?> {
        val yaml = MihomoSubscriptionDecoder.toMihomoConfig(context, link)
        val doc = Yaml(SafeConstructor(LoaderOptions())).load<Any>(yaml) as Map<String, Any?>
        return (doc["proxies"] as List<Map<String, Any?>>).single()
    }

    private fun parsePreferenceSummary(ctx: Context, xmlResId: Int, targetKey: String, storedValue: String): String? {
        val searchConfigCtor = SearchConfiguration::class.java.getDeclaredConstructor().apply { isAccessible = true }
        val config = searchConfigCtor.newInstance()
        config.index(xmlResId)
        val getFiles = SearchConfiguration::class.java.getDeclaredMethod("getFiles").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val item = (getFiles.invoke(config) as List<SearchConfiguration.SearchIndexItem>).single()

        val parserClass = Class.forName("com.miku.ray.ui.preference.preferencesearch.PreferenceParser")
        val parser = parserClass.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(ctx)
        parserClass.getDeclaredMethod("setSummaryResolver", SummaryResolver::class.java)
            .apply { isAccessible = true }
            .invoke(parser, SummaryResolver { key -> if (key == targetKey) storedValue else null })
        parserClass.getDeclaredMethod(
            "addResourceFile",
            SearchConfiguration.SearchIndexItem::class.java,
            List::class.java,
        ).apply { isAccessible = true }.invoke(parser, item, emptyList<String>())

        val allEntriesField = parserClass.getDeclaredField("allEntries").apply { isAccessible = true }
        val keyField = PreferenceItem::class.java.getDeclaredField("key").apply { isAccessible = true }
        val summaryField = PreferenceItem::class.java.getDeclaredField("summary").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val entries = allEntriesField.get(parser) as List<PreferenceItem>
        val match = entries.single { keyField.get(it) == targetKey }
        return summaryField.get(match) as? String
    }

    private fun localizedContext(locale: Locale): Context {
        val config = Configuration(context.resources.configuration).apply { setLocale(locale) }
        return context.createConfigurationContext(config)
    }

    private fun <T : PreferenceFragmentCompat> hostFragment(fragment: T): T {
        val host = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        host.setTheme(R.style.AppThemeBase)
        host.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        return fragment
    }
}
