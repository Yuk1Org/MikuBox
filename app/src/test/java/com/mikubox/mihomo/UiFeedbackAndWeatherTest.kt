package com.mikubox.mihomo

import android.app.Application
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
import com.miku.ray.ui.main.GroupServerFragment
import com.miku.ray.ui.main.MainActivity
import com.miku.ray.ui.perappproxy.PerAppProxyActivity
import com.miku.ray.ui.preference.activity.AboutUpdateActivity
import com.miku.ray.ui.preference.activity.BannerSettingsActivity
import com.miku.ray.ui.shortcut.TaskerActivity
import com.miku.ray.ui.splash.SplashActivity
import com.miku.ray.ui.subscription.SubEditActivity
import com.miku.ray.ui.subscription.SubSettingActivity
import com.miku.ray.ui.weather.DailyForecastItem
import com.miku.ray.ui.weather.HourlyForecastItem
import com.miku.ray.ui.weather.WeatherDailyAdapter
import com.miku.ray.ui.weather.WeatherForecastActivity
import com.miku.ray.ui.weather.WeatherHelper
import com.miku.ray.ui.weather.WeatherHourlyAdapter
import com.miku.ray.util.JsonUtil
import com.miku.ray.util.TestProgressDialogController
import com.mikubox.mihomo.profile.MihomoSubscriptionUpdater
import com.tencent.mmkv.MMKV
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.util.Locale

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
    }

    @Test
    fun weatherForecastActivityAndAdaptersHonorFahrenheitAndCelsiusPreferences() {
        val entry = WeatherHelper.WeatherCacheEntry(
            latitude = 0.0,
            longitude = 0.0,
            fetchedAtEpochMs = System.currentTimeMillis(),
            temperatureCelsius = 20.0,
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
            hourlyTemperatureCelsius = listOf(22.0),
            hourlyWeatherCode = listOf(0),
            hourlyPrecipitationProbability = listOf(10),
            hourlyIsDay = listOf(1),
            dailyDateIso = listOf("2099-01-01", "2099-01-02"),
            dailyWeatherCode = listOf(0, 1),
            dailyTemperatureMaxCelsius = listOf(25.0, 26.0),
            dailyTemperatureMinCelsius = listOf(15.0, 14.0),
            dailyPrecipitationProbabilityMax = listOf(10, 20),
        )
        MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_CACHE_ENTRY, JsonUtil.toJson(entry))

        // Fahrenheit
        MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_USE_CELSIUS, "false")
        assertFalse(WeatherHelper.isCelsius())
        val fActivity = Robolectric.buildActivity(WeatherForecastActivity::class.java).setup().get()
        assertEquals("68°", fActivity.findViewById<TextView>(R.id.tvForecastCurrentTemp).text.toString())
        assertTrue(fActivity.findViewById<TextView>(R.id.tvForecastFeelsLike).text.toString().contains("64°"))
        val fMaxMin = fActivity.findViewById<TextView>(R.id.tvForecastMaxMin).text.toString()
        assertTrue("Expected 77° in $fMaxMin", fMaxMin.contains("77°"))
        assertTrue("Expected 59° in $fMaxMin", fMaxMin.contains("59°"))
        val fSummary = fActivity.findViewById<TextView>(R.id.tvForecastSummary).text.toString()
        assertTrue("Expected 77° in $fSummary", fSummary.contains("77°"))
        assertTrue("Expected 59° in $fSummary", fSummary.contains("59°"))

        val fDetails = fActivity.findViewById<RecyclerView>(R.id.recyclerForecastDetails)
        val fDewHolder = fDetails.adapter!!.createViewHolder(FrameLayout(fActivity), 0)
        fDetails.adapter!!.onBindViewHolder(fDewHolder, 1)
        assertEquals("50°", fDewHolder.itemView.findViewById<TextView>(R.id.tvDetailValue).text.toString())

        val hourlyAdapter = WeatherHourlyAdapter(
            fActivity,
            listOf(HourlyForecastItem("Now", "Fri", tempCelsius = 22, precipProbability = 0, iconRes = 0, isNow = true)),
        )
        val fHourlyHolder = hourlyAdapter.onCreateViewHolder(FrameLayout(fActivity), 0)
        hourlyAdapter.onBindViewHolder(fHourlyHolder, 0)
        assertEquals("72°", fHourlyHolder.tvTemp.text.toString())

        val dailyAdapter = WeatherDailyAdapter(
            fActivity,
            listOf(DailyForecastItem("Today", maxTempCelsius = 25, minTempCelsius = 15, precipProbability = 0, iconRes = 0)),
        )
        val fDailyHolder = dailyAdapter.onCreateViewHolder(FrameLayout(fActivity), 0)
        dailyAdapter.onBindViewHolder(fDailyHolder, 0)
        assertEquals("77°", fDailyHolder.tvMax.text.toString())
        assertEquals("59°", fDailyHolder.tvMin.text.toString())

        // Celsius
        MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_USE_CELSIUS, "true")
        assertTrue(WeatherHelper.isCelsius())
        val cActivity = Robolectric.buildActivity(WeatherForecastActivity::class.java).setup().get()
        assertEquals("20°", cActivity.findViewById<TextView>(R.id.tvForecastCurrentTemp).text.toString())
        assertTrue(cActivity.findViewById<TextView>(R.id.tvForecastFeelsLike).text.toString().contains("18°"))
        val cMaxMin = cActivity.findViewById<TextView>(R.id.tvForecastMaxMin).text.toString()
        assertTrue("Expected 25° in $cMaxMin", cMaxMin.contains("25°"))
        assertTrue("Expected 15° in $cMaxMin", cMaxMin.contains("15°"))

        val cHourlyHolder = hourlyAdapter.onCreateViewHolder(FrameLayout(cActivity), 0)
        hourlyAdapter.onBindViewHolder(cHourlyHolder, 0)
        assertEquals("22°", cHourlyHolder.tvTemp.text.toString())

        val cDailyHolder = dailyAdapter.onCreateViewHolder(FrameLayout(cActivity), 0)
        dailyAdapter.onBindViewHolder(cDailyHolder, 0)
        assertEquals("25°", cDailyHolder.tvMax.text.toString())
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
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = controller.get()
        val expectedNoServer = activity.getString(R.string.widget_no_server_selected)
        val wrongFileChooser = activity.getString(R.string.title_file_chooser)
        val wrongProxyExport = activity.getString(R.string.menu_item_export_proxy_app)

        // startV2Ray with no server selected
        val startV2Ray = MainActivity::class.java.getDeclaredMethod("startV2Ray").apply { isAccessible = true }
        startV2Ray.invoke(activity)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(expectedNoServer, latestSnackbarMessage(activity))
        assertNotEquals(wrongFileChooser, latestSnackbarMessage(activity))

        // locateSelectedServer with no server selected
        activity.locateSelectedServer()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(expectedNoServer, latestSnackbarMessage(activity))
        assertNotEquals(wrongFileChooser, latestSnackbarMessage(activity))

        // togglePinSelected with no server selected
        val togglePin = MainActivity::class.java.getDeclaredMethod("togglePinSelected").apply { isAccessible = true }
        togglePin.invoke(activity)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(expectedNoServer, latestSnackbarMessage(activity))

        // share_qrcode with missing guid shows error instead of silent catch / empty dialog
        activity.onShareOptionClicked(R.id.share_qrcode, "missing-guid")
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(activity.getString(R.string.toast_failure), latestSnackbarMessage(activity))

        // share_clipboard failure uses toast_failure instead of menu_item_export_proxy_app
        activity.onShareOptionClicked(R.id.share_clipboard, "missing-guid")
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(activity.getString(R.string.toast_failure), latestSnackbarMessage(activity))
        assertNotEquals(wrongProxyExport, latestSnackbarMessage(activity))

        // share_full_clipboard failure uses toast_failure instead of menu_item_export_proxy_app
        activity.onShareOptionClicked(R.id.share_full_clipboard, "missing-guid")
        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            latestSnackbarMessage(activity) == activity.getString(R.string.toast_failure)
        }
        assertNotEquals(wrongProxyExport, latestSnackbarMessage(activity))

        // readContentFromUri with unreadable URI shows error feedback
        val readContent = MainActivity::class.java.getDeclaredMethod("readContentFromUri", Uri::class.java)
            .apply { isAccessible = true }
        readContent.invoke(activity, Uri.parse("file:///does-not-exist-${System.nanoTime()}.yaml"))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val unreadableMsg = latestSnackbarMessage(activity)
        assertNotNull("readContentFromUri must show error feedback on failure", unreadableMsg)
        assertTrue(unreadableMsg!!.isNotBlank())

        // readBytesWithLimit stops immediately past MAX_IMPORT_FILE_BYTES (matches MAX_SUBSCRIPTION_BYTES)
        assertEquals(MihomoSubscriptionUpdater.MAX_SUBSCRIPTION_BYTES, MainActivity.MAX_IMPORT_FILE_BYTES)
        val readBytes = MainActivity::class.java.getDeclaredMethod("readBytesWithLimit", InputStream::class.java, Long::class.java)
            .apply { isAccessible = true }
        val limit = MainActivity.MAX_IMPORT_FILE_BYTES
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
        val thrown = runCatching { readBytes.invoke(activity, hugeStream, limit) }.exceptionOrNull()
        assertTrue(
            "Expected IOException for oversize stream but got $thrown",
            thrown?.cause is java.io.IOException && thrown.cause?.message?.contains("size limit") == true,
        )
        assertTrue("Read too many bytes: ${bytesRead.get()}", bytesRead.get() <= limit + 1L)

        // Small valid stream round-trips cleanly
        val payload = "proxies: []\n".toByteArray(Charsets.UTF_8)
        val readBack = readBytes.invoke(activity, ByteArrayInputStream(payload), limit) as ByteArray
        assertEquals("proxies: []\n", String(readBack, Charsets.UTF_8))

        controller.pause().stop().destroy()
    }

    @Test
    fun mainActivityUsesAppConfigTelegramUrlAndGroupServerFragmentUsesNoServerString() {
        val mainSource = File("src/main/java/com/miku/ray/ui/main/MainActivity.kt").readText()
        assertTrue("MainActivity must reference AppConfig.TG_CHANNEL_URL", mainSource.contains("AppConfig.TG_CHANNEL_URL"))
        assertFalse(
            "MainActivity must not hardcode the Telegram channel URL",
            mainSource.contains("https://t.me/uwuowoumuchannel"),
        )
        assertFalse(
            "MainActivity must not use title_file_chooser for missing selection",
            mainSource.contains("R.string.title_file_chooser"),
        )
        assertFalse(
            "MainActivity must not use menu_item_export_proxy_app",
            mainSource.contains("R.string.menu_item_export_proxy_app"),
        )

        val groupSource = File("src/main/java/com/miku/ray/ui/main/GroupServerFragment.kt").readText()
        assertFalse(
            "GroupServerFragment must not use title_file_chooser",
            groupSource.contains("R.string.title_file_chooser"),
        )
        assertTrue(
            "GroupServerFragment must use widget_no_server_selected",
            groupSource.contains("R.string.widget_no_server_selected"),
        )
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

        // Unreadable stream throws IOException instead of leaving a 0-byte file
        val bannerSave = BannerSettingsActivity.BannerSettingsFragment::class.java
            .getDeclaredMethod("saveBannerFile", Uri::class.java, String::class.java, String::class.java, kotlin.coroutines.Continuation::class.java)
            .apply { isAccessible = true }
        val saveOutcome = runCatching {
            kotlinx.coroutines.runBlocking {
                kotlin.coroutines.suspendCoroutine<Uri> { cont ->
                    bannerSave.invoke(
                        bannerFragment,
                        Uri.parse("file:///missing-${System.nanoTime()}.jpg"),
                        "test_banner_",
                        "jpg",
                        cont,
                    )
                }
            }
        }
        assertTrue("Expected unreadable banner stream to fail", saveOutcome.isFailure)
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

    private fun waitUntil(timeoutMs: Long = 3000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20L)
        }
    }
}
