package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.preference.ListPreference
import androidx.preference.PreferenceFragmentCompat
import androidx.recyclerview.widget.RecyclerView
import com.miku.ray.R
import com.miku.ray.ui.main.ProxyMemberAdapter
import com.mikubox.mihomo.core.CoreOverrides
import com.mikubox.mihomo.core.MihomoCoreSettings
import org.json.JSONObject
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
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28],
    application = Application::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.tun_prefs_sandbox"],
)
class TunPrefsAndAdapterTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        UiFeedbackShadowMmkv.reset()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("mihomo_core_settings", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun tunNatAndIcmpPreferencesPersistAndEmitOverridesJson() {
        val fragment = hostVpnPreferencesFragment()
        val ctx = fragment.requireContext()
        bindVpnPreferences(fragment)

        val natPref = fragment.findPreference<ListPreference>("tun.endpoint-independent-nat")
        val icmpPref = fragment.findPreference<ListPreference>("tun.disable-icmp-forwarding")
        assertNotNull("pref_vpn_settings.xml must declare tun.endpoint-independent-nat", natPref)
        assertNotNull("pref_vpn_settings.xml must declare tun.disable-icmp-forwarding", icmpPref)
        assertFalse("NAT title must not be blank", natPref!!.title.isNullOrBlank())
        assertFalse("ICMP title must not be blank", icmpPref!!.title.isNullOrBlank())

        // Default state: follow profile (UNSET), omitted from tun overrides JSON.
        assertEquals(CoreOverrides.UNSET.toString(), natPref.value)
        assertEquals(CoreOverrides.UNSET.toString(), icmpPref.value)
        val defaultTun = JSONObject(MihomoCoreSettings.overridesJson(ctx)).getJSONObject("tun")
        assertFalse(defaultTun.has("endpoint-independent-nat"))
        assertFalse(defaultTun.has("disable-icmp-forwarding"))

        // Verify tri-state labels and values.
        val expectedValues = listOf(
            CoreOverrides.UNSET.toString(),
            CoreOverrides.ON.toString(),
            CoreOverrides.OFF.toString(),
        )
        assertEquals(expectedValues, natPref.entryValues.map(CharSequence::toString))
        assertEquals(expectedValues, icmpPref.entryValues.map(CharSequence::toString))
        val expectedLabels = listOf(
            ctx.getString(R.string.mihomo_follow_profile),
            ctx.getString(R.string.mihomo_enabled),
            ctx.getString(R.string.mihomo_disabled),
        )
        assertEquals(expectedLabels, natPref.entries.map(CharSequence::toString))
        assertEquals(expectedLabels, icmpPref.entries.map(CharSequence::toString))

        // Turn NAT ON while ICMP stays UNSET: only NAT emits true.
        assertTrue(natPref.onPreferenceChangeListener!!.onPreferenceChange(natPref, CoreOverrides.ON.toString()))
        assertEquals(CoreOverrides.ON, CoreOverrides.endpointIndependentNat(ctx))
        assertEquals(CoreOverrides.UNSET, CoreOverrides.disableIcmpForwarding(ctx))
        val natOnTun = JSONObject(MihomoCoreSettings.overridesJson(ctx)).getJSONObject("tun")
        assertTrue("endpoint-independent-nat must be boolean true", natOnTun.get("endpoint-independent-nat") == java.lang.Boolean.TRUE)
        assertFalse(natOnTun.has("disable-icmp-forwarding"))

        // Turn ICMP OFF while NAT stays ON: NAT true, ICMP false.
        assertTrue(icmpPref.onPreferenceChangeListener!!.onPreferenceChange(icmpPref, CoreOverrides.OFF.toString()))
        assertEquals(CoreOverrides.ON, CoreOverrides.endpointIndependentNat(ctx))
        assertEquals(CoreOverrides.OFF, CoreOverrides.disableIcmpForwarding(ctx))
        val bothSetTun = JSONObject(MihomoCoreSettings.overridesJson(ctx)).getJSONObject("tun")
        assertTrue(bothSetTun.get("endpoint-independent-nat") == java.lang.Boolean.TRUE)
        assertTrue(bothSetTun.get("disable-icmp-forwarding") == java.lang.Boolean.FALSE)

        // Flip NAT OFF and ICMP ON.
        assertTrue(natPref.onPreferenceChangeListener!!.onPreferenceChange(natPref, CoreOverrides.OFF.toString()))
        assertTrue(icmpPref.onPreferenceChangeListener!!.onPreferenceChange(icmpPref, CoreOverrides.ON.toString()))
        val flippedTun = JSONObject(MihomoCoreSettings.overridesJson(ctx)).getJSONObject("tun")
        assertTrue(flippedTun.get("endpoint-independent-nat") == java.lang.Boolean.FALSE)
        assertTrue(flippedTun.get("disable-icmp-forwarding") == java.lang.Boolean.TRUE)

        // Reset both back to UNSET: both keys disappear from tun overrides JSON.
        assertTrue(natPref.onPreferenceChangeListener!!.onPreferenceChange(natPref, CoreOverrides.UNSET.toString()))
        assertTrue(icmpPref.onPreferenceChangeListener!!.onPreferenceChange(icmpPref, CoreOverrides.UNSET.toString()))
        assertEquals(CoreOverrides.UNSET, CoreOverrides.endpointIndependentNat(ctx))
        assertEquals(CoreOverrides.UNSET, CoreOverrides.disableIcmpForwarding(ctx))
        val resetTun = JSONObject(MihomoCoreSettings.overridesJson(ctx)).getJSONObject("tun")
        assertFalse(resetTun.has("endpoint-independent-nat"))
        assertFalse(resetTun.has("disable-icmp-forwarding"))
    }

    @Test
    fun tunNatAndIcmpPreferencesRestoreSavedStateAndHaveLocalizedTitles() {
        CoreOverrides.setEndpointIndependentNat(context, CoreOverrides.OFF)
        CoreOverrides.setDisableIcmpForwarding(context, CoreOverrides.ON)

        val fragment = hostVpnPreferencesFragment()
        val ctx = fragment.requireContext()
        bindVpnPreferences(fragment)

        val natPref = fragment.findPreference<ListPreference>("tun.endpoint-independent-nat")
        val icmpPref = fragment.findPreference<ListPreference>("tun.disable-icmp-forwarding")
        assertNotNull("pref_vpn_settings.xml must declare tun.endpoint-independent-nat", natPref)
        assertNotNull("pref_vpn_settings.xml must declare tun.disable-icmp-forwarding", icmpPref)
        assertEquals(CoreOverrides.OFF.toString(), natPref!!.value)
        assertEquals(ctx.getString(R.string.mihomo_disabled), natPref.summary?.toString())
        assertEquals(CoreOverrides.ON.toString(), icmpPref!!.value)
        assertEquals(ctx.getString(R.string.mihomo_enabled), icmpPref.summary?.toString())

        val expectedTranslations = mapOf(
            Locale.ENGLISH to
                ("Endpoint-independent NAT (TUN)" to "Disable ICMP forwarding (TUN)"),
            Locale.SIMPLIFIED_CHINESE to
                ("端点独立 NAT（TUN）" to "禁用 ICMP 转发（TUN）"),
            Locale.forLanguageTag("in") to
                ("NAT independen endpoint (TUN)" to "Nonaktifkan penerusan ICMP (TUN)"),
            Locale.forLanguageTag("ru") to
                ("NAT, независимый от конечной точки (TUN)" to "Отключить пересылку ICMP (TUN)"),
        )
        for ((locale, expected) in expectedTranslations) {
            val localized = context.createConfigurationContext(
                Configuration(context.resources.configuration).apply { setLocale(locale) },
            )
            assertEquals(
                "Missing/wrong mihomo_endpoint_independent_nat string for $locale",
                expected.first,
                localized.getString(R.string.mihomo_endpoint_independent_nat),
            )
            assertEquals(
                "Missing/wrong mihomo_disable_icmp_forwarding string for $locale",
                expected.second,
                localized.getString(R.string.mihomo_disable_icmp_forwarding),
            )
        }
    }

    @Test
    fun proxyMemberAdapterUpdateProbeUpdatesDisplayedLatencyAndState() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        activity.setTheme(R.style.AppThemeBase)
        val parent = FrameLayout(activity)
        val adapter = ProxyMemberAdapter(onPick = {}, onTest = {})

        val changedPositions = mutableListOf<Int>()
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
                for (offset in 0 until itemCount) {
                    changedPositions += positionStart + offset
                }
            }
        })

        adapter.submit(
            members = listOf(
                ProxyMemberAdapter.Member(name = "Alpha", type = "VLESS", delay = 120),
                ProxyMemberAdapter.Member(name = "Beta", type = "SS", delay = 80),
            ),
            selected = "Alpha",
            regions = emptyMap(),
        )

        val alphaHolder = adapter.onCreateViewHolder(parent, 0)
        val betaHolder = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(alphaHolder, 0)
        adapter.onBindViewHolder(betaHolder, 1)
        assertEquals("120ms", alphaHolder.itemView.findViewById<TextView>(R.id.member_delay).text.toString())
        assertEquals("80ms", betaHolder.itemView.findViewById<TextView>(R.id.member_delay).text.toString())

        // Probe running state shows ellipsis on target row only.
        changedPositions.clear()
        adapter.updateProbe("Alpha", ProxyMemberAdapter.TESTING)
        assertEquals(listOf(0), changedPositions)
        adapter.onBindViewHolder(alphaHolder, 0)
        adapter.onBindViewHolder(betaHolder, 1)
        val alphaDelay = alphaHolder.itemView.findViewById<TextView>(R.id.member_delay)
        assertEquals(View.VISIBLE, alphaDelay.visibility)
        assertEquals("…", alphaDelay.text.toString())
        assertEquals("80ms", betaHolder.itemView.findViewById<TextView>(R.id.member_delay).text.toString())

        // Positive latency replaces previous value and core history.
        changedPositions.clear()
        adapter.updateProbe("Alpha", 42)
        assertEquals(listOf(0), changedPositions)
        adapter.onBindViewHolder(alphaHolder, 0)
        assertEquals(View.VISIBLE, alphaDelay.visibility)
        assertEquals("42ms", alphaDelay.text.toString())

        // Failure state renders an em dash.
        changedPositions.clear()
        adapter.updateProbe("Beta", -1)
        assertEquals(listOf(1), changedPositions)
        adapter.onBindViewHolder(betaHolder, 1)
        val betaDelay = betaHolder.itemView.findViewById<TextView>(R.id.member_delay)
        assertEquals(View.VISIBLE, betaDelay.visibility)
        assertEquals("—", betaDelay.text.toString())
        assertEquals("42ms", alphaHolder.itemView.findViewById<TextView>(R.id.member_delay).text.toString())

        // Unknown member name is a no-op.
        changedPositions.clear()
        adapter.updateProbe("Missing", 15)
        assertTrue(changedPositions.isEmpty())
    }

    private fun bindVpnPreferences(fragment: PreferenceFragmentCompat) {
        val bindingsClass = Class.forName("com.mikubox.mihomo.core.MihomoPreferenceBindings")
        val ctor = bindingsClass.getDeclaredConstructor(PreferenceFragmentCompat::class.java).apply {
            isAccessible = true
        }
        val bindings = ctor.newInstance(fragment)
        bindingsClass.getDeclaredMethod("bindVpn").apply { isAccessible = true }.invoke(bindings)
    }

    private fun hostVpnPreferencesFragment(): PreferenceFragmentCompat {
        val host = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        host.setTheme(R.style.AppThemeBase)
        val fragment = VpnXmlTestFragment()
        host.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        return fragment
    }

    class VpnXmlTestFragment : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            addPreferencesFromResource(R.xml.pref_vpn_settings)
        }
    }
}
