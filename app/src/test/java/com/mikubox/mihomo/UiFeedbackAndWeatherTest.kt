package com.mikubox.mihomo

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.view.menu.MenuBuilder
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.miku.ray.AngApplication
import com.miku.ray.AppConfig
import com.miku.ray.MikuSubscriptions
import com.miku.ray.R
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.bottomsheet.MoreMenuBottomSheet
import com.miku.ray.ui.main.MainRecyclerAdapter
import com.miku.ray.ui.main.MainViewModel
import com.miku.ray.ui.main.GroupServerFragment
import com.miku.ray.ui.main.MainActivity
import com.miku.ray.ui.perappproxy.PerAppProxyActivity
import com.miku.ray.ui.preference.activity.AboutUpdateActivity
import com.miku.ray.ui.preference.activity.BannerSettingsActivity
import com.miku.ray.ui.shortcut.TaskerActivity
import com.miku.ray.ui.splash.SplashActivity
import com.miku.ray.ui.subscription.SubEditActivity
import com.miku.ray.ui.subscription.SubSettingActivity
import com.miku.ray.ui.weather.WeatherDailyAdapter
import com.miku.ray.ui.weather.WeatherForecastActivity
import com.miku.ray.ui.weather.WeatherHelper
import com.miku.ray.ui.weather.WeatherHourlyAdapter
import com.miku.ray.util.JsonUtil
import com.miku.ray.util.TestProgressDialogController
import com.tencent.mmkv.MMKV
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong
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
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.util.Locale
import okio.buffer

@Implements(MMKV::class)
class UiFeedbackShadowMmkv {
    @RealObject
    lateinit var realObject: MMKV

    private fun store(): MutableMap<String, Any?> {
        val id = instanceIds[realObject] ?: DEFAULT_ID
        return stores.getOrPut(id) { mutableMapOf() }
    }

    @Implementation
    fun allKeys(): Array<String> = store().keys.toTypedArray()

    @Implementation
    fun containsKey(key: String): Boolean = store().containsKey(key)

    @Implementation
    fun removeValueForKey(key: String) {
        store().remove(key)
    }

    @Implementation
    fun removeValuesForKeys(keys: Array<String>) {
        keys.forEach { store().remove(it) }
    }

    @Implementation
    fun clearAll() {
        store().clear()
    }

    @Implementation
    fun encode(key: String, value: String?): Boolean {
        if (value == null) store().remove(key) else store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Boolean): Boolean {
        store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Int): Boolean {
        store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Long): Boolean {
        store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Float): Boolean {
        store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Set<String>?): Boolean {
        if (value == null) store().remove(key) else store()[key] = value.toMutableSet()
        return true
    }

    @Implementation
    fun decodeString(key: String): String? = store()[key] as? String

    @Implementation
    fun decodeString(key: String, defaultValue: String?): String? =
        (store()[key] as? String) ?: defaultValue

    @Implementation
    fun decodeBool(key: String): Boolean = (store()[key] as? Boolean) ?: false

    @Implementation
    fun decodeBool(key: String, defaultValue: Boolean): Boolean =
        (store()[key] as? Boolean) ?: defaultValue

    @Implementation
    fun decodeInt(key: String): Int = (store()[key] as? Int) ?: 0

    @Implementation
    fun decodeInt(key: String, defaultValue: Int): Int = (store()[key] as? Int) ?: defaultValue

    @Implementation
    fun decodeLong(key: String): Long = (store()[key] as? Long) ?: 0L

    @Implementation
    fun decodeLong(key: String, defaultValue: Long): Long = (store()[key] as? Long) ?: defaultValue

    @Implementation
    fun decodeFloat(key: String): Float = (store()[key] as? Float) ?: 0f

    @Implementation
    fun decodeFloat(key: String, defaultValue: Float): Float = (store()[key] as? Float) ?: defaultValue

    @Implementation
    @Suppress("UNCHECKED_CAST")
    fun decodeStringSet(key: String): Set<String>? = (store()[key] as? Set<String>)?.toMutableSet()

    @Implementation
    @Suppress("UNCHECKED_CAST")
    fun decodeStringSet(key: String, defaultValue: Set<String>?): Set<String>? =
        (store()[key] as? Set<String>)?.toMutableSet() ?: defaultValue

    companion object {
        private const val DEFAULT_ID = "DEFAULT"
        private val stores = mutableMapOf<String, MutableMap<String, Any?>>()
        private val instanceIds = java.util.WeakHashMap<MMKV, String>()

        fun reset() {
            stores.values.forEach { it.clear() }
        }

        @JvmStatic
        @Implementation
        fun mmkvWithID(mmapID: String, mode: Int): MMKV {
            val instance = Shadow.newInstanceOf(MMKV::class.java)
            instanceIds[instance] = mmapID
            stores.getOrPut(mmapID) { mutableMapOf() }
            return instance
        }
    }
}

class TestAngApplication : AngApplication() {
    override fun onCreate() {
        // Skip native MMKV initialization in Robolectric; UiFeedbackShadowMmkv backs MmkvManager calls.
        runCatching {
            androidx.work.WorkManager.initialize(
                this,
                androidx.work.Configuration.Builder().build(),
            )
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.ui_feedback_sandbox"],
)
class UiFeedbackAndWeatherTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(context as Application)
            .grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        UiFeedbackShadowMmkv.reset()
        ShadowToast.reset()
        ShadowDialog.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
        previousSubscriptionsImpl = readSubscriptionsImpl()
        MikuSubscriptions.install(object : MikuSubscriptions.Impl {
            override fun list(): List<MikuSubscriptions.Subscription> = emptyList()
            override fun upsert(
                id: String?,
                name: String,
                url: String,
                autoUpdate: Boolean,
                intervalMinutes: Long,
                throughProxy: Boolean,
                updateWhenConnectedOnly: Boolean,
            ): String? = null
            override fun remove(id: String) = Unit
            override fun refresh(id: String): Boolean = false
        })
    }

    private var previousSubscriptionsImpl: MikuSubscriptions.Impl? = null

    private fun readSubscriptionsImpl(): MikuSubscriptions.Impl? =
        MikuSubscriptions::class.java.getDeclaredField("impl").apply { isAccessible = true }.get(MikuSubscriptions) as MikuSubscriptions.Impl?

    private fun writeSubscriptionsImpl(impl: MikuSubscriptions.Impl?) {
        MikuSubscriptions::class.java.getDeclaredField("impl").apply { isAccessible = true }.set(MikuSubscriptions, impl)
    }

    @After
    fun tearDown() {
        writeSubscriptionsImpl(previousSubscriptionsImpl)
        UiFeedbackShadowMmkv.reset()
        ShadowToast.reset()
        ShadowDialog.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun weatherHelperFormatsCelsiusAndFahrenheitWithExactValues() {
        assertEquals("0°", WeatherHelper.formatTemperature(0.0, celsius = true))
        assertEquals("32°", WeatherHelper.formatTemperature(0.0, celsius = false))
        assertEquals("0°C", WeatherHelper.formatTemperature(0.0, celsius = true, includeUnit = true))
        assertEquals("32°F", WeatherHelper.formatTemperature(0.0, celsius = false, includeUnit = true))

        assertEquals("20°", WeatherHelper.formatTemperature(20.0, celsius = true))
        assertEquals("68°", WeatherHelper.formatTemperature(20.0, celsius = false))
        assertEquals("20°C", WeatherHelper.formatTemperature(20.0, celsius = true, includeUnit = true))
        assertEquals("68°F", WeatherHelper.formatTemperature(20.0, celsius = false, includeUnit = true))

        assertEquals("20°", WeatherHelper.formatTemperature(20.4, celsius = true))
        assertEquals("69°", WeatherHelper.formatTemperature(20.4, celsius = false))

        assertEquals("37°", WeatherHelper.formatTemperature(37.0, celsius = true))
        assertEquals("99°", WeatherHelper.formatTemperature(37.0, celsius = false))

        assertEquals("-40°", WeatherHelper.formatTemperature(-40.0, celsius = true))
        assertEquals("-40°", WeatherHelper.formatTemperature(-40.0, celsius = false))

        assertEquals("100°", WeatherHelper.formatTemperature(100.0, celsius = true))
        assertEquals("212°", WeatherHelper.formatTemperature(100.0, celsius = false))

        assertEquals("68°", WeatherHelper.formatTemperature(20, celsius = false))
        assertEquals("14°F", WeatherHelper.formatTemperature(-10, celsius = false, includeUnit = true))
        assertEquals("68°F", WeatherHelper.WeatherResult("", 0, 20).getTemperatureString(celsius = false))
        assertEquals("20°C", WeatherHelper.WeatherResult("", 0, 20).getTemperatureString(celsius = true))

        MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_USE_CELSIUS, "false")
        assertEquals("68°F", WeatherHelper.WeatherResult("", 0, 20).getTemperatureString())
        MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_USE_CELSIUS, "true")
        assertEquals("20°C", WeatherHelper.WeatherResult("", 0, 20).getTemperatureString())
    }

    @Test
    fun weatherForecastActivityAndAdaptersHonorFahrenheitAndCelsiusPreferences() {
        // 20.4°C = 68.72°F -> 69°F (would wrongly show 68°F if pre-rounded to 20°C)
        // 15.4°C = 59.72°F -> 60°F (would wrongly show 59°F if pre-rounded to 15°C)
        val entry = WeatherHelper.WeatherCacheEntry(
            latitude = 0.0,
            longitude = 0.0,
            fetchedAtEpochMs = System.currentTimeMillis(),
            temperatureCelsius = 20.4,
            apparentTemperatureCelsius = 18.0,
            relativeHumidity = 55,
            dewPointCelsius = 10.0,
            weatherCode = 0,
            windSpeedKmh = 10.0,
            windDirectionDeg = 90,
            pressureMsl = 1013.0,
            visibilityMeters = 10000.0,
            cloudCoverPercent = 10,
            windGustsKmh = 15.0,
            isDay = true,
            hourlyTimeIso = listOf("2099-01-01T12:00"),
            hourlyTemperatureCelsius = listOf(20.4),
            hourlyWeatherCode = listOf(0),
            hourlyPrecipitationProbability = listOf(10),
            hourlyIsDay = listOf(1),
            dailyDateIso = listOf("2099-01-01", "2099-01-02"),
            dailyWeatherCode = listOf(0, 1),
            dailyTemperatureMaxCelsius = listOf(20.4, 26.0),
            dailyTemperatureMinCelsius = listOf(15.4, 14.0),
            dailyPrecipitationProbabilityMax = listOf(10, 20),
        )
        MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_CACHE_ENTRY, JsonUtil.toJson(entry))

        // Fahrenheit
        MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_USE_CELSIUS, "false")
        assertFalse(WeatherHelper.isCelsius())
        val fActivity = Robolectric.buildActivity(WeatherForecastActivity::class.java).setup().get()
        assertEquals("69°", fActivity.findViewById<TextView>(R.id.tvForecastCurrentTemp).text.toString())
        assertTrue(fActivity.findViewById<TextView>(R.id.tvForecastFeelsLike).text.toString().contains("64°"))
        val fMaxMin = fActivity.findViewById<TextView>(R.id.tvForecastMaxMin).text.toString()
        assertTrue("Expected 69° in $fMaxMin", fMaxMin.contains("69°"))
        assertTrue("Expected 60° in $fMaxMin", fMaxMin.contains("60°"))
        val fSummary = fActivity.findViewById<TextView>(R.id.tvForecastSummary).text.toString()
        assertTrue("Expected 69° in $fSummary", fSummary.contains("69°"))
        assertTrue("Expected 60° in $fSummary", fSummary.contains("60°"))

        val fDetails = fActivity.findViewById<RecyclerView>(R.id.recyclerForecastDetails)
        val fDewHolder = fDetails.adapter!!.createViewHolder(FrameLayout(fActivity), 0)
        fDetails.adapter!!.onBindViewHolder(fDewHolder, 1)
        assertEquals("50°", fDewHolder.itemView.findViewById<TextView>(R.id.tvDetailValue).text.toString())

        val fHourlyAdapter = fActivity.findViewById<RecyclerView>(R.id.recyclerForecastHourly).adapter as WeatherHourlyAdapter
        val fHourlyHolder = fHourlyAdapter.onCreateViewHolder(FrameLayout(fActivity), 0)
        fHourlyAdapter.onBindViewHolder(fHourlyHolder, 0)
        assertEquals("69°", fHourlyHolder.tvTemp.text.toString())

        val fDailyAdapter = fActivity.findViewById<RecyclerView>(R.id.recyclerForecastDaily).adapter as WeatherDailyAdapter
        val fDailyHolder = fDailyAdapter.onCreateViewHolder(FrameLayout(fActivity), 0)
        fDailyAdapter.onBindViewHolder(fDailyHolder, 0)
        assertEquals("69°", fDailyHolder.tvMax.text.toString())
        assertEquals("60°", fDailyHolder.tvMin.text.toString())

        // Celsius
        MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_USE_CELSIUS, "true")
        assertTrue(WeatherHelper.isCelsius())
        val cActivity = Robolectric.buildActivity(WeatherForecastActivity::class.java).setup().get()
        assertEquals("20°", cActivity.findViewById<TextView>(R.id.tvForecastCurrentTemp).text.toString())
        assertTrue(cActivity.findViewById<TextView>(R.id.tvForecastFeelsLike).text.toString().contains("18°"))
        val cMaxMin = cActivity.findViewById<TextView>(R.id.tvForecastMaxMin).text.toString()
        assertTrue("Expected 20° in $cMaxMin", cMaxMin.contains("20°"))
        assertTrue("Expected 15° in $cMaxMin", cMaxMin.contains("15°"))

        val cHourlyAdapter = cActivity.findViewById<RecyclerView>(R.id.recyclerForecastHourly).adapter as WeatherHourlyAdapter
        val cHourlyHolder = cHourlyAdapter.onCreateViewHolder(FrameLayout(cActivity), 0)
        cHourlyAdapter.onBindViewHolder(cHourlyHolder, 0)
        assertEquals("20°", cHourlyHolder.tvTemp.text.toString())

        val cDailyAdapter = cActivity.findViewById<RecyclerView>(R.id.recyclerForecastDaily).adapter as WeatherDailyAdapter
        val cDailyHolder = cDailyAdapter.onCreateViewHolder(FrameLayout(cActivity), 0)
        cDailyAdapter.onBindViewHolder(cDailyHolder, 0)
        assertEquals("20°", cDailyHolder.tvMax.text.toString())
        assertEquals("15°", cDailyHolder.tvMin.text.toString())
    }

    @Test
    fun splashActivityDisplaysLivePackageManagerVersionInfo() {
        val packageInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_ACTIVITIES,
        ).apply {
            versionName = "9.8.7-test"
            @Suppress("DEPRECATION")
            versionCode = 98765
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                longVersionCode = 98765L
            }
        }
        Shadows.shadowOf(context.packageManager).installPackage(packageInfo)
        MmkvManager.encodeSettings(AppConfig.PREF_SHOW_SPLASH, true)

        val controller = Robolectric.buildActivity(SplashActivity::class.java).create()
        val versionText = controller.get().findViewById<TextView>(R.id.splash_version).text.toString()
        assertEquals("Version 9.8.7-test (98765)", versionText)
    }

    @Test
    fun subSettingActivityConfirmRemoveShowsSubscriptionNameAsDialogTitle() {
        MikuSubscriptions.install(object : MikuSubscriptions.Impl {
            override fun list(): List<MikuSubscriptions.Subscription> = listOf(
                MikuSubscriptions.Subscription(
                    id = "sub-1",
                    name = "Test Sub Alpha",
                    url = "https://example.com/sub.yaml",
                    autoUpdate = true,
                    intervalMinutes = 1440,
                    throughProxy = false,
                    updateWhenConnectedOnly = false,
                    lastUpdatedMillis = 0L,
                ),
            )
            override fun upsert(
                id: String?,
                name: String,
                url: String,
                autoUpdate: Boolean,
                intervalMinutes: Long,
                throughProxy: Boolean,
                updateWhenConnectedOnly: Boolean,
            ): String = id ?: "sub-1"
            override fun remove(id: String) = Unit
            override fun refresh(id: String): Boolean = true
        })

        val activity = Robolectric.buildActivity(SubSettingActivity::class.java).setup().get()
        val recycler = activity.findViewById<RecyclerView>(R.id.recycler_view)
        val adapter = recycler.adapter!!
        val holder = adapter.onCreateViewHolder(FrameLayout(activity), 0)
        adapter.onBindViewHolder(holder, 0)
        holder.itemView.findViewById<View>(R.id.layout_remove).performClick()

        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull("Delete confirmation dialog should be shown", dialog)
        val titleView = dialog.findViewById<TextView>(R.id.dialog_title)
        assertEquals("Test Sub Alpha", titleView.text.toString())
        val messageView = dialog.findViewById<TextView>(R.id.dialog_message)
        assertEquals(activity.getString(R.string.del_config_dialog_comfirm_message), messageView.text.toString())
    }

    @Test
    fun subEditActivityEmptyUrlShowsBlankUrlErrorInsteadOfNoSubscription() {
        val activity = Robolectric.buildActivity(SubEditActivity::class.java).setup().get()
        val urlField = activity.findViewById<EditText>(R.id.et_url)
        urlField.setText("   ")

        val menu = MenuBuilder(activity)
        val saveItem: MenuItem = menu.add(0, 0x3001, 0, android.R.string.ok)
        assertTrue(activity.onOptionsItemSelected(saveItem))

        val error = urlField.error?.toString()
        assertEquals(activity.getString(R.string.sub_url_blank), error)
        assertNotEquals(activity.getString(R.string.empty_subscription_list_title), error)
    }

    @Test
    fun taskerActivityConfirmFinishWithoutSelectionShowsErrorFeedback() {
        val activity = Robolectric.buildActivity(TaskerActivity::class.java).setup().get()
        val menu = MenuBuilder(activity)
        val saveItem: MenuItem = menu.add(0, R.id.save_config, 0, android.R.string.ok)
        assertTrue(activity.onOptionsItemSelected(saveItem))

        assertFalse("TaskerActivity must not finish without a selected item", activity.isFinishing)
        val toastText = latestToastText()
        assertNotNull("TaskerActivity must show error feedback when no item is selected", toastText)
        assertTrue(
            "Expected no-server-selected feedback but got: $toastText",
            toastText!!.contains(activity.getString(R.string.widget_no_server_selected)),
        )
    }

    @Test
    fun perAppProxyActivitySelectAutoReportsErrorOnFailureAndSuccessOnlyWhenApplied() {
        val googlePkg = PackageInfo().apply {
            packageName = "com.google.android.gm"
            applicationInfo = android.content.pm.ApplicationInfo().apply {
                packageName = "com.google.android.gm"
                nonLocalizedLabel = "Gmail"
            }
        }
        Shadows.shadowOf(context.packageManager).installPackage(googlePkg)

        val activity = Robolectric.buildActivity(PerAppProxyActivity::class.java).setup().get()
        val recycler = activity.findViewById<RecyclerView>(R.id.recycler_view)
        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            recycler.adapter != null && recycler.adapter!!.itemCount > 0
        }
        val chipPerApp = activity.findViewById<Chip>(R.id.chip_per_app_proxy)
        assertFalse(chipPerApp.isChecked)

        // Failure case: fetch returns null -> error shown, no toast_success, chip stays unchecked
        activity.packageListFetcher = { null }
        val failMenu = MenuBuilder(activity)
        val selectAutoItem = failMenu.add(0, R.id.select_proxy_app, 0, "auto")
        assertTrue(activity.onOptionsItemSelected(selectAutoItem))
        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            latestSnackbarMessage(activity) == activity.getString(R.string.toast_failure)
        }
        assertEquals(activity.getString(R.string.toast_failure), latestSnackbarMessage(activity))
        assertNotEquals(activity.getString(R.string.toast_success), latestSnackbarMessage(activity))
        assertFalse("Per-app proxy chip must stay unchecked when auto-select fails", chipPerApp.isChecked)

        // Success case: fetch returns list -> toast_success shown, chip checked
        activity.packageListFetcher = { "com.google.android.gm\n" }
        assertTrue(activity.onOptionsItemSelected(selectAutoItem))
        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            latestSnackbarMessage(activity) == activity.getString(R.string.toast_success)
        }
        assertEquals(activity.getString(R.string.toast_success), latestSnackbarMessage(activity))
        assertTrue("Per-app proxy chip should be checked after auto-select succeeds", chipPerApp.isChecked)
        val selected = MmkvManager.decodeSettingsStringSet(AppConfig.PREF_PER_APP_PROXY_SET).orEmpty()
        assertTrue("Matching package should be selected: $selected", "com.google.android.gm" in selected)
    }

    @Test
    fun perAppProxyClipboardImportFailureLeavesChipUnchecked() {
        val googlePkg = PackageInfo().apply {
            packageName = "com.google.android.gm"
            applicationInfo = android.content.pm.ApplicationInfo().apply {
                packageName = "com.google.android.gm"
                nonLocalizedLabel = "Gmail"
            }
        }
        Shadows.shadowOf(context.packageManager).installPackage(googlePkg)
        val activity = Robolectric.buildActivity(PerAppProxyActivity::class.java).setup().get()
        val recycler = activity.findViewById<RecyclerView>(R.id.recycler_view)
        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            recycler.adapter != null && recycler.adapter!!.itemCount > 0
        }
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("packages", "com.example.not.installed"))
        val chipPerApp = activity.findViewById<Chip>(R.id.chip_per_app_proxy)
        assertFalse(chipPerApp.isChecked)
        val menu = MenuBuilder(activity)
        val importItem = menu.add(0, R.id.import_proxy_app, 0, "import")

        assertTrue(activity.onOptionsItemSelected(importItem))
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(activity.getString(R.string.toast_failure), latestSnackbarMessage(activity))
        assertFalse("Failed clipboard import must not enable per-app proxy", chipPerApp.isChecked)
    }

    @Test
    fun perAppProxyClipboardImportMatchesExactPackageNameOnly() {
        val prefixPkg = PackageInfo().apply {
            packageName = "com.foo.bar"
            applicationInfo = android.content.pm.ApplicationInfo().apply {
                packageName = "com.foo.bar"
                nonLocalizedLabel = "Foo"
            }
        }
        val longerPkg = PackageInfo().apply {
            packageName = "com.foo.bar.extra"
            applicationInfo = android.content.pm.ApplicationInfo().apply {
                packageName = "com.foo.bar.extra"
                nonLocalizedLabel = "Foo Extra"
            }
        }
        Shadows.shadowOf(context.packageManager).installPackage(prefixPkg)
        Shadows.shadowOf(context.packageManager).installPackage(longerPkg)
        val activity = Robolectric.buildActivity(PerAppProxyActivity::class.java).setup().get()
        val recycler = activity.findViewById<RecyclerView>(R.id.recycler_view)
        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            recycler.adapter != null && recycler.adapter!!.itemCount >= 3
        }
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("packages", "false\ncom.foo.bar.extra"))
        val menu = MenuBuilder(activity)
        val importItem = menu.add(0, R.id.import_proxy_app, 0, "import")

        assertTrue(activity.onOptionsItemSelected(importItem))
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val loaded = (recycler.adapter as? com.miku.ray.ui.perappproxy.PerAppProxyAdapter)?.apps?.map { it.packageName }.orEmpty()
        val selected = MmkvManager.decodeSettingsStringSet(AppConfig.PREF_PER_APP_PROXY_SET).orEmpty()
        assertTrue("Both packages must load: $loaded", "com.foo.bar" in loaded && "com.foo.bar.extra" in loaded)
        assertTrue("Exact package must be selected: $selected", "com.foo.bar.extra" in selected)
        assertFalse("Prefix package must not be selected by a longer package token: $selected", "com.foo.bar" in selected)
    }

    @Test
    fun perAppProxyClipboardImportAfterSearchPreservesHiddenSelection() {
        val prefixPkg = PackageInfo().apply {
            packageName = "com.foo.bar"
            applicationInfo = android.content.pm.ApplicationInfo().apply {
                packageName = "com.foo.bar"
                nonLocalizedLabel = "Only Prefix"
            }
        }
        val longerPkg = PackageInfo().apply {
            packageName = "com.foo.bar.extra"
            applicationInfo = android.content.pm.ApplicationInfo().apply {
                packageName = "com.foo.bar.extra"
                nonLocalizedLabel = "Other App"
            }
        }
        Shadows.shadowOf(context.packageManager).installPackage(prefixPkg)
        Shadows.shadowOf(context.packageManager).installPackage(longerPkg)
        val activity = Robolectric.buildActivity(PerAppProxyActivity::class.java).setup().get()
        val recycler = activity.findViewById<RecyclerView>(R.id.recycler_view)
        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            recycler.adapter != null && recycler.adapter!!.itemCount >= 3
        }
        val preloaded = (recycler.adapter as? com.miku.ray.ui.perappproxy.PerAppProxyAdapter)
            ?.apps
            ?.firstOrNull { it.packageName == "com.foo.bar.extra" }
            ?: error("Selected fixture app should be loaded")
        preloaded.let { app ->
            (recycler.adapter as? com.miku.ray.ui.perappproxy.PerAppProxyAdapter)?.let { adapter ->
                val holder = adapter.onCreateViewHolder(FrameLayout(activity), adapter.getItemViewType(1))
                val index = adapter.apps.indexOf(app)
                @Suppress("UNCHECKED_CAST")
                (adapter as RecyclerView.Adapter<RecyclerView.ViewHolder>)
                    .onBindViewHolder(holder, index + 1)
                holder.itemView.performClick()
            }
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(
            "Fixture app should be selected before filtering",
            setOf("com.foo.bar.extra"),
            MmkvManager.decodeSettingsStringSet(AppConfig.PREF_PER_APP_PROXY_SET).orEmpty(),
        )
        val optionsMenu = MenuBuilder(activity)
        activity.onCreateOptionsMenu(optionsMenu)
        val searchView = optionsMenu.findItem(R.id.search_view)?.actionView as? androidx.appcompat.widget.SearchView
            ?: error("SearchView must be present")
        searchView.onActionViewExpanded()
        searchView.setQuery("Only Prefix", false)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val filtered = (recycler.adapter as? com.miku.ray.ui.perappproxy.PerAppProxyAdapter)?.apps?.map { it.packageName }.orEmpty()
        assertTrue("Search should keep matching apps: $filtered", "com.foo.bar" in filtered)
        assertFalse("Search should hide the non-matching selected app: $filtered", "com.foo.bar.extra" in filtered)

        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("packages", "false\ncom.foo.bar"))
        val menu = MenuBuilder(activity)
        val importItem = menu.add(0, R.id.import_proxy_app, 0, "import")
        assertTrue(activity.onOptionsItemSelected(importItem))
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val selected = MmkvManager.decodeSettingsStringSet(AppConfig.PREF_PER_APP_PROXY_SET).orEmpty()
        assertEquals(
            "Importing while filtered must preserve hidden selections and add the visible match",
            setOf("com.foo.bar", "com.foo.bar.extra"),
            selected,
        )
    }

    @Test
    fun mainActivityOnDestroyDismissesBothProgressDialogs() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = controller.get()

        val urlField = MainActivity::class.java.getDeclaredField("urlTestProgressDialog\$delegate").apply { isAccessible = true }
        val ccField = MainActivity::class.java.getDeclaredField("countryCodeProgressDialog\$delegate").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val urlDialog = (urlField.get(activity) as Lazy<TestProgressDialogController>).value
        @Suppress("UNCHECKED_CAST")
        val ccDialog = (ccField.get(activity) as Lazy<TestProgressDialogController>).value

        urlDialog.show(3)
        ccDialog.show(2)
        assertTrue(urlDialog.isShowing)
        assertTrue(ccDialog.isShowing)

        controller.pause().stop().destroy()
        assertFalse("urlTestProgressDialog must be dismissed in onDestroy", urlDialog.isShowing)
        assertFalse("countryCodeProgressDialog must be dismissed in onDestroy", ccDialog.isShowing)
    }

    @Test
    fun mainActivityFeedbackAndErrorPathsShowExpectedMessages() {
        fun withMainActivity(block: (MainActivity) -> Unit) {
            ShadowToast.reset()
            val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
            try {
                block(controller.get())
            } finally {
                controller.pause().stop().destroy()
            }
        }

        // startV2Ray with no server selected
        withMainActivity { activity ->
            val startV2Ray = MainActivity::class.java.getDeclaredMethod("startV2Ray").apply { isAccessible = true }
            startV2Ray.invoke(activity)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(activity.getString(R.string.widget_no_server_selected), latestSnackbarMessage(activity))
            assertNotEquals(activity.getString(R.string.title_file_chooser), latestSnackbarMessage(activity))
        }

        // locateSelectedServer with no server selected
        withMainActivity { activity ->
            activity.locateSelectedServer()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(activity.getString(R.string.widget_no_server_selected), latestSnackbarMessage(activity))
            assertNotEquals(activity.getString(R.string.title_file_chooser), latestSnackbarMessage(activity))
        }

        // togglePinSelected with no server selected
        withMainActivity { activity ->
            val togglePin = MainActivity::class.java.getDeclaredMethod("togglePinSelected").apply { isAccessible = true }
            togglePin.invoke(activity)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(activity.getString(R.string.widget_no_server_selected), latestSnackbarMessage(activity))
        }

        // share_qrcode with missing guid shows error instead of silent catch / empty dialog
        withMainActivity { activity ->
            activity.onShareOptionClicked(R.id.share_qrcode, "missing-guid")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(activity.getString(R.string.toast_failure), latestSnackbarMessage(activity))
        }

        // share_clipboard failure uses toast_failure instead of menu_item_export_proxy_app
        withMainActivity { activity ->
            activity.onShareOptionClicked(R.id.share_clipboard, "missing-guid")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(activity.getString(R.string.toast_failure), latestSnackbarMessage(activity))
            assertNotEquals(activity.getString(R.string.menu_item_export_proxy_app), latestSnackbarMessage(activity))
        }

        // share_full_clipboard failure uses toast_failure instead of menu_item_export_proxy_app
        withMainActivity { activity ->
            activity.onShareOptionClicked(R.id.share_full_clipboard, "missing-guid")
            waitUntil {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                latestSnackbarMessage(activity) == activity.getString(R.string.toast_failure)
            }
            assertEquals(activity.getString(R.string.toast_failure), latestSnackbarMessage(activity))
            assertNotEquals(activity.getString(R.string.menu_item_export_proxy_app), latestSnackbarMessage(activity))
        }

        // readContentFromUri with unreadable URI shows localized generic error (not raw exception message)
        withMainActivity { activity ->
            val readContent = MainActivity::class.java.getDeclaredMethod("readContentFromUri", Uri::class.java)
                .apply { isAccessible = true }
            readContent.invoke(activity, Uri.parse("file:///does-not-exist-${System.nanoTime()}.yaml"))
            waitUntil {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                latestSnackbarMessage(activity) == activity.getString(R.string.import_file_empty_or_unreadable)
            }
            assertEquals(
                activity.getString(R.string.import_file_empty_or_unreadable),
                latestSnackbarMessage(activity),
            )

            // readBytesWithLimit stops immediately past the supplied cap
            val limit = 64L * 1024L
            val bytesRead = AtomicLong(0L)
            val hugeStream = object : InputStream() {
                override fun read(): Int {
                    bytesRead.incrementAndGet()
                    return 'a'.code
                }
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    b.fill('a'.code.toByte(), off, off + len)
                    bytesRead.addAndGet(len.toLong())
                    return len
                }
            }
            val thrown = runCatching {
                val method = MainActivity::class.java.getDeclaredMethod(
                    "readBytesWithLimit",
                    InputStream::class.java,
                    java.lang.Long.TYPE,
                ).apply { isAccessible = true }
                method.invoke(activity, hugeStream, limit)
            }.exceptionOrNull()?.let { error ->
                (error as? java.lang.reflect.InvocationTargetException)?.cause ?: error
            }
            assertTrue(
                "Expected IOException for oversize stream but got $thrown",
                thrown is java.io.IOException && thrown.message?.contains("size limit") == true,
            )
            assertTrue("Read too many bytes: ${bytesRead.get()}", bytesRead.get() <= limit + 1L)

            // Small valid stream round-trips cleanly
            val payload = "proxies: []\n".toByteArray(Charsets.UTF_8)
            val readBytes = MainActivity::class.java.getDeclaredMethod(
                "readBytesWithLimit",
                InputStream::class.java,
                java.lang.Long.TYPE,
            ).apply { isAccessible = true }
            val readBack = readBytes.invoke(activity, ByteArrayInputStream(payload), limit) as ByteArray
            assertEquals("proxies: []\n", String(readBack, Charsets.UTF_8))
        }
    }

    @Test
    fun bannerAndAboutUpdateFragmentsReportCropAndSaveErrors() {
        val bannerActivity = Robolectric.buildActivity(BannerSettingsActivity::class.java).setup().get()
        val bannerFragment = bannerActivity.supportFragmentManager
            .findFragmentById(R.id.settings_container) as BannerSettingsActivity.BannerSettingsFragment
        val bannerErrorMethod = BannerSettingsActivity.BannerSettingsFragment::class.java
            .getDeclaredMethod("showImageError", Throwable::class.java)
            .apply { isAccessible = true }

        ShadowToast.reset()
        bannerErrorMethod.invoke(bannerFragment, null)
        assertEquals(bannerActivity.getString(R.string.toast_failure), latestToastText())

        ShadowToast.reset()
        bannerErrorMethod.invoke(bannerFragment, java.io.IOException("banner crop failed"))
        assertEquals("banner crop failed", latestToastText())

        val aboutActivity = Robolectric.buildActivity(AboutUpdateActivity::class.java).setup().get()
        val aboutFragment = aboutActivity.supportFragmentManager
            .findFragmentById(R.id.settings_container) as AboutUpdateActivity.AboutUpdateFragment
        val aboutErrorMethod = AboutUpdateActivity.AboutUpdateFragment::class.java
            .getDeclaredMethod("showImageError", Throwable::class.java)
            .apply { isAccessible = true }

        ShadowToast.reset()
        aboutErrorMethod.invoke(aboutFragment, null)
        assertEquals(aboutActivity.getString(R.string.toast_failure), latestToastText())

        ShadowToast.reset()
        aboutErrorMethod.invoke(aboutFragment, java.io.IOException("theme crop failed"))
        assertEquals("theme crop failed", latestToastText())

        // Unreadable stream throws IOException and leaves no temp/partial file behind
        val bannersDir = File(bannerActivity.filesDir, "banners")
        bannersDir.deleteRecursively()
        val bannerSave = BannerSettingsActivity.BannerSettingsFragment::class.java
            .getDeclaredMethod("saveBannerFile", Context::class.java, Uri::class.java, String::class.java, String::class.java, kotlin.coroutines.Continuation::class.java)
            .apply { isAccessible = true }
        val saveOutcome = runCatching {
            kotlinx.coroutines.runBlocking {
                kotlin.coroutines.suspendCoroutine<Uri> { cont ->
                    bannerSave.invoke(
                        bannerFragment,
                        bannerActivity.applicationContext,
                        Uri.parse("file:///missing-${System.nanoTime()}.jpg"),
                        "test_banner_",
                        "jpg",
                        cont,
                    )
                }
            }
        }
        assertTrue("Expected unreadable banner stream to fail", saveOutcome.isFailure)
        assertTrue(
            "Expected no leftover partial or temp banner files, found ${bannersDir.listFiles()?.map { it.name }}",
            bannersDir.listFiles().isNullOrEmpty(),
        )
    }

    @Test
    fun failedCustomBannerCharacterCopyPreservesExistingFile() {
        val settingsActivity = Robolectric.buildActivity(
            com.miku.ray.ui.preference.activity.SettingsActivity::class.java
        ).setup().get()
        val fragment = settingsActivity.supportFragmentManager
            .findFragmentById(R.id.settings_container) as com.miku.ray.ui.preference.activity.SettingsActivity.SettingsFragment
        val bannerDir = File(settingsActivity.filesDir, "banners").apply { mkdirs() }
        bannerDir.listFiles()?.forEach { it.delete() }
        val existing = File(bannerDir, "settings_character_old.image").apply {
            writeBytes("old-character".toByteArray())
        }
        MmkvManager.encodeSettings(
            AppConfig.PREF_CUSTOM_BANNER_SETTINGS_CHARACTER_URI,
            Uri.fromFile(existing).toString(),
        )
        val missing = Uri.parse("file:///missing-${System.nanoTime()}.png")
        val saveMethod = com.miku.ray.ui.preference.activity.SettingsActivity.SettingsFragment::class.java
            .getDeclaredMethod("saveCustomBannerCharacter", Context::class.java, Uri::class.java)
            .apply { isAccessible = true }

        val saved = try {
            saveMethod.invoke(fragment, settingsActivity.applicationContext, missing) as? String
        } catch (error: java.lang.reflect.InvocationTargetException) {
            throw error.cause ?: error
        }

        assertTrue("Unreadable image must not report a saved URI", saved == null)
        assertTrue("Previous custom character file must survive failed copy", existing.isFile)
        assertEquals("old-character", existing.readText())
    }

    @Test
    fun draggingAllServerTabDoesNotPretendToReorderWhenNoGroupIsSelected() {
        seedDraggableProfiles(listOf("A" to "Alpha", "B" to "Beta"))
        MmkvManager.encodeServerList(mutableListOf("A", "B"), "")
        val viewModel = MainViewModel(context as Application).apply { subscriptionId = "" }
        viewModel.reloadServerList(notify = false)
        assertEquals("Test fixture must start with deterministic order", listOf("A", "B"), viewModel.serversCache.map { it.guid })

        val adapter = MainRecyclerAdapter(viewModel, null)
        adapter.setData(viewModel.serversCache.toMutableList())
        val handled = adapter.onItemMove(0, 1)

        assertFalse("Dragging must be rejected when the all-servers tab cannot persist an order", handled)
        assertEquals("Rejected drag must not reorder the rendered rows", listOf("A", "B"), viewModel.serversCache.map { it.guid })
        val order0 = readPrivateField(adapter, "data") as List<*>
        assertEquals("Rejected drag must not reorder adapter data", listOf("A", "B"), order0.map { (it as com.miku.ray.dto.entities.ServersCache).guid })
    }

    @Test
    fun draggingGroupInSortedOrFilteredStateDoesNotCorruptRawOrder() {
        seedDraggableProfiles(listOf("Z" to "Zulu", "A" to "Alpha"))
        MmkvManager.encodeServerList(mutableListOf("Z", "A"), "group-sorted")
        MmkvManager.encodeSettings("${AppConfig.PREF_SERVER_ORDER}_group-sorted", 1)
        val viewModel = MainViewModel(context as Application).apply { subscriptionId = "group-sorted" }
        viewModel.reloadServerList(notify = false)
        assertEquals(listOf("A", "Z"), viewModel.serversCache.map { it.guid })

        val sortedAdapter = MainRecyclerAdapter(viewModel, null, "group-sorted")
        sortedAdapter.setData(viewModel.serversCache.toMutableList())
        assertFalse("Drag must not map a sorted row position onto raw storage", sortedAdapter.onItemMove(0, 1))
        assertEquals(listOf("Z", "A"), MmkvManager.decodeServerList("group-sorted"))
        assertEquals(listOf("A", "Z"), viewModel.serversCache.map { it.guid })

        MmkvManager.encodeSettings("${AppConfig.PREF_SERVER_ORDER}_group-sorted", 0)
        viewModel.keywordFilter = "example"
        viewModel.reloadServerList(notify = false)
        val filteredAdapter = MainRecyclerAdapter(viewModel, null, "group-sorted")
        filteredAdapter.setData(viewModel.serversCache.toMutableList())
        assertFalse("Drag must not reorder a filtered projection", filteredAdapter.onItemMove(0, 1))
        assertEquals(listOf("Z", "A"), MmkvManager.decodeServerList("group-sorted"))
    }

    @Test
    fun draggingOneGroupKeepsAnotherGroupCacheAndStorageIsolated() {
        seedDraggableProfiles(listOf("A1" to "A1", "A2" to "A2", "B1" to "B1", "B2" to "B2"))
        MmkvManager.encodeServerList(mutableListOf("A1", "A2"), "group-a")
        MmkvManager.encodeServerList(mutableListOf("B1", "B2"), "group-b")
        val viewModel = MainViewModel(context as Application).apply { subscriptionId = "group-b" }
        viewModel.reloadServerList(notify = false)
        val adapterA = MainRecyclerAdapter(viewModel, null, "group-a")
        adapterA.setData(viewModel.serversForGroup("group-a").value.toMutableList())

        assertTrue(adapterA.onItemMove(0, 1))

        assertEquals(listOf("A2", "A1"), MmkvManager.decodeServerList("group-a"))
        assertEquals(listOf("A2", "A1"), viewModel.serversForGroup("group-a").value.map { it.guid })
        assertEquals(listOf("B1", "B2"), MmkvManager.decodeServerList("group-b"))
        assertEquals(listOf("B1", "B2"), viewModel.serversCache.map { it.guid })
    }

    @Test
    fun pinnedProfileInAnotherGroupDoesNotDisableCurrentGroupDrag() {
        seedDraggableProfiles(listOf("A1" to "A1", "A2" to "A2", "B1" to "B1", "B2" to "B2"))
        MmkvManager.encodeServerList(mutableListOf("A1", "A2"), "group-a")
        MmkvManager.encodeServerList(mutableListOf("B1", "B2"), "group-b")
        assertTrue(MmkvManager.togglePinnedServer("B2"))
        val viewModel = MainViewModel(context as Application).apply { subscriptionId = "group-a" }
        viewModel.reloadServerList(notify = false)
        val adapter = MainRecyclerAdapter(viewModel, null, "group-a")
        adapter.setData(viewModel.serversCache.toMutableList())

        assertTrue("Pinning in another group must not freeze this group's order", adapter.onItemMove(0, 1))
        assertEquals(listOf("A2", "A1"), MmkvManager.decodeServerList("group-a"))
        assertEquals(listOf("B1", "B2"), MmkvManager.decodeServerList("group-b"))
    }

    @Test
    fun draggingPinnedGroupIsRejectedWithoutChangingStorage() {
        seedDraggableProfiles(listOf("A" to "A", "B" to "B"))
        MmkvManager.encodeServerList(mutableListOf("A", "B"), "group-pinned")
        assertTrue(MmkvManager.togglePinnedServer("B"))
        val viewModel = MainViewModel(context as Application).apply { subscriptionId = "group-pinned" }
        viewModel.reloadServerList(notify = false)
        val adapter = MainRecyclerAdapter(viewModel, null, "group-pinned")
        adapter.setData(viewModel.serversCache.toMutableList())

        assertFalse("Pinned rows must not be dragged through raw indices", adapter.onItemMove(0, 1))
        assertEquals(listOf("A", "B"), MmkvManager.decodeServerList("group-pinned"))
        assertEquals(listOf("B", "A"), viewModel.serversCache.map { it.guid })
    }

    private fun seedDraggableProfiles(entries: List<Pair<String, String>>) {
        entries.forEach { (guid, remarks) ->
            MmkvManager.encodeServerConfig(
                guid,
                com.miku.ray.dto.entities.ProfileItem(
                    remarks = remarks,
                    configType = com.miku.ray.enums.EConfigType.SHADOWSOCKS,
                    server = "${guid.lowercase()}.example",
                    serverPort = "443",
                    password = "x",
                    method = "aes-128-gcm",
                ),
            )
        }
    }

    @Test
    fun groupServerFragmentScrollToSelectedShowsNoServerSelected() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = controller.get()
        val fragment = GroupServerFragment.newInstance("default")
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment, "test-group-fragment")
            .commitNow()

        fragment.scrollToSelectedServer()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(activity.getString(R.string.widget_no_server_selected), latestSnackbarMessage(activity))
        assertNotEquals(activity.getString(R.string.title_file_chooser), latestSnackbarMessage(activity))
        controller.pause().stop().destroy()
    }

    @Test
    fun weatherGetBodyStopsReadingPastTwoMib() {
        val limit = 2L * 1024L * 1024L
        val overRead = java.util.concurrent.atomic.AtomicBoolean(false)
        val okClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val body = object : okhttp3.ResponseBody() {
                    override fun contentType() = null
                    override fun contentLength() = -1L
                    override fun source(): okio.BufferedSource {
                        var emitted = 0L
                        val src = object : okio.Source {
                            override fun read(sink: okio.Buffer, byteCount: Long): Long {
                                val target = limit + 256L * 1024L
                                if (emitted >= target) return -1L
                                val chunk = minOf(byteCount, 64L * 1024L, target - emitted)
                                emitted += chunk
                                if (emitted > limit + 64L * 1024L) overRead.set(true)
                                sink.write(ByteArray(chunk.toInt()) { 'w'.code.toByte() })
                                return chunk
                            }
                            override fun timeout() = okio.Timeout.NONE
                            override fun close() {}
                        }
                        return src.buffer()
                    }
                }
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body)
                    .build()
            }
            .build()

        val result = WeatherHelper.getBody("https://api.open-meteo.com/v1/forecast", okClient)
        assertTrue("Oversized weather body must return null, got length=${result?.length}", result == null)
        assertFalse("Must stop reading weather body immediately after 2 MiB", overRead.get())

        val validJson = """{"current":{"temperature_2m":23.5}}"""
        val normalClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(okhttp3.ResponseBody.create(null, validJson))
                    .build()
            }
            .build()
        assertEquals(validJson, WeatherHelper.getBody("https://api.open-meteo.com/v1/forecast", normalClient))
    }

    private fun readPrivateField(target: Any, name: String): Any? {
        val field = target.javaClass.getDeclaredField(name).apply { isAccessible = true }
        return field.get(target)
    }

    private fun latestToastText(): String? {
        val raw = ShadowToast.getTextOfLatestToast()
        if (!raw.isNullOrEmpty()) return raw
        val toastView = ShadowToast.getLatestToast()?.view ?: return null
        val texts = mutableListOf<String>()
        fun collect(view: View) {
            if (view is TextView && !view.text.isNullOrBlank()) texts.add(view.text.toString())
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) collect(view.getChildAt(i))
            }
        }
        collect(toastView)
        return texts.joinToString(" ").takeIf { it.isNotBlank() }
    }

    private fun latestSnackbarMessage(activity: android.app.Activity): String? {
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return latestToastText()
        val messages = mutableListOf<TextView>()
        fun collect(view: View) {
            if (view.id == R.id.tv_snackbar_message && view is TextView) {
                messages.add(view)
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) collect(view.getChildAt(i))
            }
        }
        collect(root)
        return messages.lastOrNull()?.text?.toString() ?: latestToastText()
    }

    private fun waitUntil(timeoutMs: Long = 10_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20L)
        }
        throw AssertionError("Timed out after ${timeoutMs}ms waiting for condition")
    }
}
