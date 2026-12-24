package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.content.res.Resources
import android.graphics.Typeface
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.materialswitch.MaterialSwitch
import com.miku.ray.AppConfig
import com.miku.ray.MikuRouting
import com.miku.ray.R
import com.miku.ray.handler.ExitIpSnapshot
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.SettingsChangeManager
import com.miku.ray.ui.checkupdate.CheckUpdateActivity
import com.miku.ray.ui.main.ExitPickerPanel
import com.miku.ray.ui.preference.activity.AlertSettingsActivity
import com.miku.ray.ui.preference.activity.BannerSettingsActivity
import com.miku.ray.ui.preference.activity.HomeSettingsActivity
import com.miku.ray.ui.preference.activity.UiSettingsActivity
import com.miku.ray.util.IndicatorStyle
import com.miku.ray.util.getColorAttr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowResources
import org.robolectric.util.ReflectionHelpers
import org.xmlpull.v1.XmlPullParser
import java.util.concurrent.atomic.AtomicInteger

@Implements(Resources::class)
class IndicatorStringOverrideShadowResources : ShadowResources() {
    @RealObject
    private lateinit var realResources: Resources

    @Implementation
    fun getString(id: Int): String {
        return overrides[id] ?: Shadow.directlyOn(
            realResources,
            Resources::class.java,
            "getString",
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType!!, id),
        )
    }

    companion object {
        val overrides = mutableMapOf<Int, String>()

        fun clear() {
            overrides.clear()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [31],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class, IndicatorStringOverrideShadowResources::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.indicator_style_ui_settings_sandbox"],
)
class IndicatorStyleAndUiSettingsTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(context as Application)
            .grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        UiFeedbackShadowMmkv.reset()
        ShadowDialog.reset()
        IndicatorStringOverrideShadowResources.clear()
        ExitIpSnapshot.invalidate()
    }

    @After
    fun tearDown() {
        UiFeedbackShadowMmkv.reset()
        ShadowDialog.reset()
        IndicatorStringOverrideShadowResources.clear()
        ExitIpSnapshot.invalidate()
    }

    @Test
    fun bannerSettingsIndicatorStyleOpensBottomSheetAndNotifiesOnSelection() {
        val controller = Robolectric.buildActivity(BannerSettingsActivity::class.java).setup()
        val activity = controller.get()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val fragment = activity.supportFragmentManager.findFragmentById(R.id.settings_container)
            as BannerSettingsActivity.BannerSettingsFragment
        val indicatorPref = fragment.findPreference<Preference>(AppConfig.PREF_INDICATOR_STYLE)
        assertNotNull("pref_indicator_style must exist", indicatorPref)
        assertTrue("pref_indicator_style should be enabled by default", indicatorPref!!.isEnabled)

        val notifications = AtomicInteger(0)
        val scope = CoroutineScope(Dispatchers.Unconfined)
        scope.launch {
            SettingsChangeManager.uiCustomizationChanged.collect {
                notifications.incrementAndGet()
            }
        }
        try {
            performPreferenceClick(indicatorPref)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val dialog = ShadowDialog.getLatestDialog() as? BottomSheetDialog
            assertNotNull("Clicking pref_indicator_style must show IndicatorStyleBottomSheet", dialog)
            assertTrue("IndicatorStyleBottomSheet dialog must be showing", dialog!!.isShowing)

            val recycler = dialog.findViewById<RecyclerView>(R.id.recyclerStyle)
            assertNotNull("IndicatorStyleBottomSheet must contain recyclerStyle", recycler)
            val adapter = recycler!!.adapter
            assertNotNull("recyclerStyle must have an adapter", adapter)
            assertTrue("Adapter should expose indicator style choices", adapter!!.itemCount >= 2)

            val holder = adapter.onCreateViewHolder(FrameLayout(activity), adapter.getItemViewType(1))
            @Suppress("UNCHECKED_CAST")
            (adapter as RecyclerView.Adapter<RecyclerView.ViewHolder>).onBindViewHolder(holder, 1)
            holder.itemView.performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals(
                IndicatorStyle.entries[1].name,
                MmkvManager.decodeSettingsString(AppConfig.PREF_INDICATOR_STYLE),
            )
            assertEquals(
                "Selecting an indicator style must notify SettingsChangeManager",
                1,
                notifications.get(),
            )
            assertFalse("Dialog must dismiss after selecting a style", dialog.isShowing)
        } finally {
            scope.cancel()
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun uiSettingsNightModeChoiceUpdatesTrueBlackCorrectly() {
        val controller = Robolectric.buildActivity(UiSettingsActivity::class.java).setup()
        val activity = controller.get()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        try {
            val fragment = activity.supportFragmentManager.findFragmentById(R.id.settings_container)
                as UiSettingsActivity.UiSettingsFragment
            val nightTheme = fragment.findPreference<ListPreference>(AppConfig.PREF_UI_MODE_NIGHT)!!
            val trueBlack = fragment.findPreference<SwitchPreferenceCompat>(AppConfig.PREF_TRUE_BLACK)!!

            // Mode "2" = Dark -> trueBlack must be enabled.
            assertTrue(nightTheme.onPreferenceChangeListener!!.onPreferenceChange(nightTheme, "2"))
            assertTrue("Dark mode ('2') must enable trueBlack", trueBlack.isEnabled)
            assertEquals(activity.getString(R.string.summary_pref_true_black), trueBlack.summary.toString())

            trueBlack.isChecked = true
            MmkvManager.encodeSettings(AppConfig.PREF_TRUE_BLACK, true)

            // Mode "1" = Light -> trueBlack must be disabled and unchecked.
            assertTrue(nightTheme.onPreferenceChangeListener!!.onPreferenceChange(nightTheme, "1"))
            assertFalse("Light mode ('1') must disable trueBlack", trueBlack.isEnabled)
            assertFalse("Light mode ('1') must uncheck trueBlack", trueBlack.isChecked)
            assertFalse(MmkvManager.decodeSettingsBool(AppConfig.PREF_TRUE_BLACK, true))
            assertEquals(
                activity.getString(R.string.pref_true_black_only_in_night_mode),
                trueBlack.summary.toString(),
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun uiSettingsDynamicColorChangeRespectsDisableHomeBannerFlag() {
        val controller = Robolectric.buildActivity(UiSettingsActivity::class.java).setup()
        val activity = controller.get()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        try {
            val fragment = activity.supportFragmentManager.findFragmentById(R.id.settings_container)
                as UiSettingsActivity.UiSettingsFragment
            val dynamicColor = fragment.findPreference<SwitchPreferenceCompat>(AppConfig.PREF_DYNAMIC_COLOR)!!
            val dynamicColorBanner = fragment.findPreference<SwitchPreferenceCompat>(AppConfig.PREF_DYNAMIC_COLOR_BANNER)!!
            val appTheme = fragment.findPreference<Preference>(AppConfig.PREF_APP_THEME)!!

            // Case 1: Home banner is NOT disabled -> turning off dynamicColor re-enables dynamicColorBanner.
            MmkvManager.encodeSettings(AppConfig.PREF_DISABLE_HOME_BANNER, false)
            assertTrue(dynamicColor.onPreferenceChangeListener!!.onPreferenceChange(dynamicColor, true))
            assertFalse("Enabling dynamicColor must disable dynamicColorBanner", dynamicColorBanner.isEnabled)
            assertFalse("Enabling dynamicColor must disable appTheme", appTheme.isEnabled)

            assertTrue(dynamicColor.onPreferenceChangeListener!!.onPreferenceChange(dynamicColor, false))
            assertTrue(
                "Disabling dynamicColor with home banner active must enable dynamicColorBanner",
                dynamicColorBanner.isEnabled,
            )
            assertTrue("Disabling dynamicColor must enable appTheme", appTheme.isEnabled)

            // Case 2: Home banner IS disabled -> turning off dynamicColor must keep dynamicColorBanner disabled.
            MmkvManager.encodeSettings(AppConfig.PREF_DISABLE_HOME_BANNER, true)
            assertTrue(dynamicColor.onPreferenceChangeListener!!.onPreferenceChange(dynamicColor, false))
            assertFalse(
                "Disabling dynamicColor while home banner is disabled must keep dynamicColorBanner disabled",
                dynamicColorBanner.isEnabled,
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun homeSettingsShowIspInfoDefaultsTrueAndInvalidatesExitIpSnapshotOnChange() {
        assertEquals(
            "pref_ui_home.xml default for pref_show_isp_info must match SpeedtestManager (true)",
            "true",
            prefDefaultValueFromXml(R.xml.pref_ui_home, AppConfig.PREF_SHOW_ISP_INFO),
        )

        val controller = Robolectric.buildActivity(HomeSettingsActivity::class.java).setup()
        val activity = controller.get()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        try {
            val fragment = activity.supportFragmentManager.findFragmentById(R.id.settings_container)
                as HomeSettingsActivity.HomeSettingsFragment
            val showIspInfo = fragment.findPreference<SwitchPreferenceCompat>(AppConfig.PREF_SHOW_ISP_INFO)!!

            assertTrue("Fresh install showIspInfo switch must be checked", showIspInfo.isChecked)

            runBlocking {
                ExitIpSnapshot.get { "(US) 1.2.3.4 · ExampleISP" }
            }
            assertNotNull("Precondition: ExitIpSnapshot should hold cached value", ExitIpSnapshot.current())

            performPreferenceClick(showIspInfo)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertFalse("Clicking showIspInfo must uncheck it", showIspInfo.isChecked)
            assertFalse(MmkvManager.decodeSettingsBool(AppConfig.PREF_SHOW_ISP_INFO, true))
            assertNull("Toggling pref_show_isp_info must invalidate ExitIpSnapshot", ExitIpSnapshot.current())

            runBlocking {
                ExitIpSnapshot.get { "(US) 1.2.3.4" }
            }
            assertNotNull(ExitIpSnapshot.current())

            performPreferenceClick(showIspInfo)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertTrue("Clicking showIspInfo again must re-check it", showIspInfo.isChecked)
            assertTrue(MmkvManager.decodeSettingsBool(AppConfig.PREF_SHOW_ISP_INFO, false))
            assertNull("Re-enabling pref_show_isp_info must invalidate ExitIpSnapshot", ExitIpSnapshot.current())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun checkUpdateCardClickTogglesPreReleaseSwitchAndPersistsSetting() {
        MmkvManager.encodeSettings(AppConfig.PREF_CHECK_UPDATE_PRE_RELEASE, false)
        val controller = Robolectric.buildActivity(CheckUpdateActivity::class.java).create().start().resume()
        val activity = controller.get()

        try {
            val card = activity.findViewById<View>(R.id.check_update_card)
            val preReleaseSwitch = activity.findViewById<MaterialSwitch>(R.id.check_pre_release)
            assertFalse("Switch starts unchecked", preReleaseSwitch.isChecked)

            card.performClick()
            assertTrue("Clicking check_update_card must check check_pre_release", preReleaseSwitch.isChecked)
            assertTrue(MmkvManager.decodeSettingsBool(AppConfig.PREF_CHECK_UPDATE_PRE_RELEASE, false))

            card.performClick()
            assertFalse("Clicking check_update_card again must uncheck check_pre_release", preReleaseSwitch.isChecked)
            assertFalse(MmkvManager.decodeSettingsBool(AppConfig.PREF_CHECK_UPDATE_PRE_RELEASE, true))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun exitPickerCategoryPillsUpdateTextColorAndTypefaceOnSelectionChange() {
        val themedContext = RuntimeEnvironment.getApplication().apply { setTheme(R.style.AppThemeBase) }
        val onAccent = themedContext.getColorAttr(com.google.android.material.R.attr.colorOnPrimary)
        val variant = themedContext.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        assertNotEquals("Test precondition: onAccent and variant colors must differ", onAccent, variant)

        val state = MikuRouting.State(
            mode = "global",
            exit = null,
            options = listOf(
                MikuRouting.Exit("HK Group", group = true, delay = 20, type = "Selector"),
                MikuRouting.Exit("JP Node", group = false, delay = 30, type = "VLESS"),
            ),
        )
        val panel = ExitPickerPanel(themedContext, state, emptyMap()) {}
        val categoryRow = panel.getChildAt(1) as LinearLayout
        val allPill = categoryRow.getChildAt(0) as TextView
        val groupsPill = categoryRow.getChildAt(1) as TextView
        val nodesPill = categoryRow.getChildAt(2) as TextView

        // Initial state: All selected.
        assertPillVisualState("All (initial)", allPill, selected = true, onAccent = onAccent, variant = variant)
        assertPillVisualState("Groups (initial)", groupsPill, selected = false, onAccent = onAccent, variant = variant)
        assertPillVisualState("Nodes (initial)", nodesPill, selected = false, onAccent = onAccent, variant = variant)

        // Click Groups.
        groupsPill.performClick()
        assertPillVisualState("All (after Groups)", allPill, selected = false, onAccent = onAccent, variant = variant)
        assertPillVisualState("Groups (after Groups)", groupsPill, selected = true, onAccent = onAccent, variant = variant)
        assertPillVisualState("Nodes (after Groups)", nodesPill, selected = false, onAccent = onAccent, variant = variant)

        // Click Nodes.
        nodesPill.performClick()
        assertPillVisualState("All (after Nodes)", allPill, selected = false, onAccent = onAccent, variant = variant)
        assertPillVisualState("Groups (after Nodes)", groupsPill, selected = false, onAccent = onAccent, variant = variant)
        assertPillVisualState("Nodes (after Nodes)", nodesPill, selected = true, onAccent = onAccent, variant = variant)

        // Click back to All.
        allPill.performClick()
        assertPillVisualState("All (after All)", allPill, selected = true, onAccent = onAccent, variant = variant)
        assertPillVisualState("Groups (after All)", groupsPill, selected = false, onAccent = onAccent, variant = variant)
        assertPillVisualState("Nodes (after All)", nodesPill, selected = false, onAccent = onAccent, variant = variant)
    }

    @Test
    fun alertSettingsCustomSoundSummaryUsesDistinctConnectAndDisconnectStrings() {
        val connectSentinel = "CONNECT_DEFAULT_SENTINEL"
        val disconnectSentinel = "DISCONNECT_DEFAULT_SENTINEL"
        IndicatorStringOverrideShadowResources.overrides[R.string.summary_pref_custom_connect_sound] = connectSentinel
        IndicatorStringOverrideShadowResources.overrides[R.string.summary_pref_custom_disconnect_sound] = disconnectSentinel

        val controller = Robolectric.buildActivity(AlertSettingsActivity::class.java).setup()
        val activity = controller.get()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        try {
            val fragment = activity.supportFragmentManager.findFragmentById(R.id.settings_container)
                as AlertSettingsActivity.AlertSettingsFragment
            val connectPref = fragment.findPreference<Preference>("action_pick_custom_connect_sound")!!
            val disconnectPref = fragment.findPreference<Preference>("action_pick_custom_disconnect_sound")!!

            assertEquals(connectSentinel, connectPref.summary.toString())
            assertEquals(disconnectSentinel, disconnectPref.summary.toString())
        } finally {
            controller.pause().stop().destroy()
        }

        // Also verify file basename display when custom URIs are saved.
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI, "file:///data/user/0/sounds/connect_chime.m4a")
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_DISCONNECT_SOUND_URI, "file:///data/user/0/sounds/disconnect_chime.m4a")
        val controller2 = Robolectric.buildActivity(AlertSettingsActivity::class.java).setup()
        val activity2 = controller2.get()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        try {
            val fragment2 = activity2.supportFragmentManager.findFragmentById(R.id.settings_container)
                as AlertSettingsActivity.AlertSettingsFragment
            val connectPref2 = fragment2.findPreference<Preference>("action_pick_custom_connect_sound")!!
            val disconnectPref2 = fragment2.findPreference<Preference>("action_pick_custom_disconnect_sound")!!

            assertEquals("connect_chime.m4a", connectPref2.summary.toString())
            assertEquals("disconnect_chime.m4a", disconnectPref2.summary.toString())
        } finally {
            controller2.pause().stop().destroy()
        }
    }

    @Test
    fun bannerSettingsCharacterDefaultAndMaintainerRebrandAreAligned() {
        assertEquals(
            "pref_settings.xml default for pref_banner_settings_character must match AppConfig",
            AppConfig.PREF_BANNER_SETTINGS_CHARACTER_DEFAULT,
            prefDefaultValueFromXml(R.xml.pref_settings, AppConfig.PREF_BANNER_SETTINGS_CHARACTER),
        )

        val title = context.getString(R.string.uwu_maintainer_title)
        val summary = context.getString(R.string.uwu_maintainer_summary)
        val combined = "$title\n$summary"
        assertFalse("Maintainer card must not reference upstream HatsuneMikuUwU: $combined", combined.contains("HatsuneMikuUwU"))
        assertTrue("Maintainer card must mention Yuk1Org: $combined", combined.contains("Yuk1Org"))
        assertTrue("Maintainer card must mention MikuBox: $combined", combined.contains("MikuBox"))
        assertTrue(
            "Maintainer card must mention https://github.com/Yuk1Org/MikuBox: $combined",
            combined.contains("https://github.com/Yuk1Org/MikuBox"),
        )
    }

    private fun assertPillVisualState(
        label: String,
        pill: TextView,
        selected: Boolean,
        onAccent: Int,
        variant: Int,
    ) {
        assertEquals("$label isSelected", selected, pill.isSelected)
        assertEquals("$label textColor", if (selected) onAccent else variant, pill.currentTextColor)
        assertEquals(
            "$label typeface.style",
            if (selected) Typeface.BOLD else Typeface.NORMAL,
            pill.typeface?.style ?: Typeface.NORMAL,
        )
    }

    private fun performPreferenceClick(preference: Preference) {
        Preference::class.java.getDeclaredMethod("performClick").apply {
            isAccessible = true
        }.invoke(preference)
    }

    private fun prefDefaultValueFromXml(xmlResId: Int, prefKey: String): String? {
        val parser = context.resources.getXml(xmlResId)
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
}
