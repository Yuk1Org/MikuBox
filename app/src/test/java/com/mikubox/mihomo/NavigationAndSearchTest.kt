package com.mikubox.mihomo

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.service.quicksettings.TileService
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import androidx.fragment.app.FragmentActivity
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.ui.preference.activity.SettingsActivity
import com.miku.ray.ui.preference.preferencesearch.PreferenceItem
import com.miku.ray.ui.preference.preferencesearch.SearchConfiguration
import com.mikubox.mihomo.core.AutomationPreferences
import com.mikubox.mihomo.core.CoreOverrides
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class NavigationAndSearchTest {
    private lateinit var context: Context

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        ShadowToast.reset()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun scannerShortcutActivityIsRegisteredNonExportedAndDeadScannerActivityIsAbsent() {
        val pm = context.packageManager
        val shortcutInfo = pm.getActivityInfo(
            ComponentName(context, "com.miku.ray.ui.shortcut.ScScannerActivity"),
            0,
        )
        assertFalse("ScScannerActivity must not be exported", shortcutInfo.exported)
        assertTrue(
            "ScScannerActivity must exclude itself from recents",
            shortcutInfo.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0,
        )
        assertThrows(PackageManager.NameNotFoundException::class.java) {
            pm.getActivityInfo(ComponentName(context, "com.miku.ray.ui.ScannerActivity"), 0)
        }
    }

    @Test
    fun qsTilePreferencesResolvesToExportedRelayWhileMainActivityStaysNonExported() {
        val pm = context.packageManager
        // Debug builds intentionally overlay MainActivity exported=true via app/src/debug/AndroidManifest.xml,
        // so assert the release declaration in both main manifests directly.
        val appManifest = parseManifestActivity(File("src/main/AndroidManifest.xml"), "com.miku.ray.ui.main.MainActivity")
        assertNotNull("app/src/main/AndroidManifest.xml must declare MainActivity", appManifest)
        assertEquals("false", appManifest!!.getAttributeNS("http://schemas.android.com/apk/res/android", "exported"))

        val libManifest = parseManifestActivity(
            File("../mikuray-ui/src/main/AndroidManifest.xml"),
            "com.miku.ray.ui.main.MainActivity",
        )
        assertNotNull("mikuray-ui/src/main/AndroidManifest.xml must declare MainActivity", libManifest)
        assertEquals("false", libManifest!!.getAttributeNS("http://schemas.android.com/apk/res/android", "exported"))
        val mainFilters = libManifest.getElementsByTagName("action")
        for (i in 0 until mainFilters.length) {
            val action = (mainFilters.item(i) as org.w3c.dom.Element)
                .getAttributeNS("http://schemas.android.com/apk/res/android", "name")
            assertNotEquals(TileService.ACTION_QS_TILE_PREFERENCES, action)
        }

        val resolved = pm.queryIntentActivities(
            Intent(TileService.ACTION_QS_TILE_PREFERENCES).setPackage(context.packageName),
            0,
        )
        assertEquals("QS_TILE_PREFERENCES should resolve to one relay activity", 1, resolved.size)
        val relayInfo = resolved.single().activityInfo
        assertEquals("com.mikubox.mihomo.service.TilePreferencesActivity", relayInfo.name)
        assertTrue("QS_TILE_PREFERENCES relay must be exported", relayInfo.exported)

        val relayClass = Class.forName(relayInfo.name).asSubclass(Activity::class.java)
        val relay = Robolectric.buildActivity(relayClass).setup().get()
        assertTrue("Relay must finish immediately after forwarding", relay.isFinishing)
        val started = Shadows.shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
        assertNotNull("Relay must start SettingsActivity", started)
        assertEquals(SettingsActivity::class.java.name, started.component?.className)
    }

    @Test
    fun vpnPreviewCopyDropsStaleOnDemandWordingAcrossLocales() {
        val checks = listOf(
            Locale.ENGLISH to listOf("on-demand", "on demand"),
            Locale.SIMPLIFIED_CHINESE to listOf("按需连接", "按需"),
            Locale.forLanguageTag("in") to listOf("sesuai permintaan"),
            Locale.forLanguageTag("ru") to listOf("по требованию"),
        )
        for ((locale, forbidden) in checks) {
            val localized = localizedContext(locale)
            val text = localized.getString(R.string.mihomo_preview_vpn)
            for (phrase in forbidden) {
                assertFalse(
                    "Locale $locale mihomo_preview_vpn still mentions '$phrase': $text",
                    text.contains(phrase, ignoreCase = true),
                )
            }
        }
    }

    @Test
    fun scriptEmptyProfileToastsDoNotReuseOnDemandSetupMessage() {
        val fragment = hostAdvancedPreferencesFragment()
        val onDemandMessage = fragment.requireContext().getString(R.string.mihomo_on_demand_setup)
        AutomationPreferences.bindScript(fragment)

        ShadowToast.reset()
        fragment.findPreference<Preference>("script.source")!!.performClick()
        val editToast = ShadowToast.getTextOfLatestToast()
        assertNotNull("Empty-profile script edit should show a toast", editToast)
        assertNotEquals(onDemandMessage, editToast)
        assertEquals(fragment.requireContext().getString(R.string.mihomo_script_select_profile), editToast)

        ShadowToast.reset()
        fragment.findPreference<Preference>("script.bindings")!!.performClick()
        val bindingsToast = ShadowToast.getTextOfLatestToast()
        assertNotNull("Empty-profile script bindings should show a toast", bindingsToast)
        assertNotEquals(onDemandMessage, bindingsToast)
        assertEquals(fragment.requireContext().getString(com.mikubox.mihomo.R.string.tile_select_profile), bindingsToast)
    }

    @Test
    fun enablingExternalControllerImmediatelyRefreshesAddressAndSecretPreferences() {
        val fragment = hostAdvancedPreferencesFragment()
        val ctx = fragment.requireContext()
        val bindingsClass = Class.forName("com.mikubox.mihomo.core.MihomoPreferenceBindings")
        val ctor = bindingsClass.getDeclaredConstructor(PreferenceFragmentCompat::class.java).apply {
            isAccessible = true
        }
        val bindings = ctor.newInstance(fragment)
        bindingsClass.getDeclaredMethod("bindAdvanced").apply { isAccessible = true }.invoke(bindings)

        val controllerPref = fragment.findPreference<ListPreference>("external-controller")!!
        val addressPref = fragment.findPreference<EditTextPreference>("external-controller.address")!!
        val secretPref = fragment.findPreference<EditTextPreference>("external-controller.secret")!!

        assertEquals(ctx.getString(R.string.mihomo_follow_profile), secretPref.summary?.toString())
        assertTrue(secretPref.text.isNullOrEmpty())

        val accepted = controllerPref.onPreferenceChangeListener!!
            .onPreferenceChange(controllerPref, CoreOverrides.ON.toString())
        assertTrue(accepted)

        val generatedSecret = CoreOverrides.controllerSecret(ctx)
        assertTrue("Enabling controller should generate a secret", generatedSecret.isNotBlank())
        assertEquals(CoreOverrides.DEFAULT_CONTROLLER_ADDRESS, addressPref.text)
        assertEquals(CoreOverrides.DEFAULT_CONTROLLER_ADDRESS, addressPref.summary?.toString())
        assertEquals(generatedSecret, secretPref.text)
        assertEquals("••••••", secretPref.summary?.toString())
        val findProcessPref = fragment.findPreference<Preference>("find-process-mode")!!
        assertFalse(findProcessPref.isEnabled)
        assertEquals(ctx.getString(R.string.mihomo_process_requirement), findProcessPref.summary?.toString())
    }

    @Test
    fun settingsSearchExcludesHiddenOnDemandAndBootPreferences() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        // SettingsActivity uses a SearchConfiguration; invoke its configuration helper via
        // reflection so the test compiles before the fix and verifies the exact ignored keys.
        val searchConfigCtor = SearchConfiguration::class.java.getDeclaredConstructor().apply {
            isAccessible = true
        }
        val config = searchConfigCtor.newInstance()
        val companion = SettingsActivity::class.java.getDeclaredField("Companion").get(null)
        companion.javaClass.declaredMethods
            .single { it.name.startsWith("configureSearch") }
            .apply { isAccessible = true }
            .invoke(companion, config, activity)

        val parserClass = Class.forName("com.miku.ray.ui.preference.preferencesearch.PreferenceParser")
        val parser = parserClass.getDeclaredConstructor(Context::class.java).apply {
            isAccessible = true
        }.newInstance(activity)
        val addFile = parserClass.getDeclaredMethod(
            "addResourceFile",
            SearchConfiguration.SearchIndexItem::class.java,
        ).apply { isAccessible = true }
        val getFiles = SearchConfiguration::class.java.getDeclaredMethod("getFiles").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        val files = getFiles.invoke(config) as List<SearchConfiguration.SearchIndexItem>
        for (item in files) {
            addFile.invoke(parser, item)
        }
        val keyField = PreferenceItem::class.java.getDeclaredField("key").apply { isAccessible = true }
        val allEntriesField = parserClass.getDeclaredField("allEntries").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val indexedKeys = (allEntriesField.get(parser) as List<PreferenceItem>)
            .mapNotNull { keyField.get(it) as? String }
            .toSet()

        val hiddenKeys = listOf(
            "on_demand",
            "on-demand.enabled",
            "on-demand.WIFI",
            "on-demand.CELLULAR",
            "on-demand.ETHERNET",
            "on-demand.OTHER",
            "on-demand.excluded",
            "on-demand.permission",
            AppConfig.PREF_IS_BOOTED,
        )
        for (key in hiddenKeys) {
            assertFalse("Hidden preference '$key' must be excluded from search index", key in indexedKeys)
        }
        assertTrue("Visible VPN setting 'ipv6' must stay searchable", "ipv6" in indexedKeys)
        assertTrue("Visible advanced setting 'unified-delay' must stay searchable", "unified-delay" in indexedKeys)
    }

    private fun parseManifestActivity(file: File, name: String): org.w3c.dom.Element? {
        assertTrue("Manifest file must exist: ${file.path}", file.isFile)
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val doc = factory.newDocumentBuilder().parse(file)
        val activities = doc.getElementsByTagName("activity")
        for (i in 0 until activities.length) {
            val element = activities.item(i) as org.w3c.dom.Element
            if (element.getAttributeNS("http://schemas.android.com/apk/res/android", "name") == name) {
                return element
            }
        }
        return null
    }

    private fun localizedContext(locale: Locale): Context {
        val config = Configuration(context.resources.configuration).apply {
            setLocale(locale)
        }
        return context.createConfigurationContext(config)
    }

    private fun hostAdvancedPreferencesFragment(): PreferenceFragmentCompat {
        val host = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        host.setTheme(R.style.AppThemeBase)
        val fragment = AdvancedXmlTestFragment()
        host.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        return fragment
    }

    class AdvancedXmlTestFragment : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            addPreferencesFromResource(R.xml.pref_advanced_settings)
        }
    }
}
