package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import com.google.android.material.slider.Slider
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.miku.ray.AppConfig
import com.miku.ray.MikuSettings
import com.miku.ray.R
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.SettingsManager
import com.miku.ray.particlesdrawable.contract.SceneConfiguration
import com.miku.ray.particlesdrawable.model.Scene
import com.miku.ray.ui.base.BaseActivity
import com.miku.ray.ui.dialog.BannerCharacterLayoutDialog
import com.miku.ray.ui.dialog.BannerHeightSliderDialog
import com.miku.ray.ui.dialog.BlurBottomIntensityDialog
import com.miku.ray.ui.dialog.BlurIntensityDialog
import com.miku.ray.ui.dialog.DpiSliderDialog
import com.miku.ray.ui.dialog.FontSizeSliderDialog
import com.miku.ray.ui.dialog.HeaderTopRowPaddingDialog
import com.miku.ray.ui.dialog.ParticlesSettingsDialog
import com.miku.ray.ui.dialog.SelectedBannerDimSliderDialog
import com.miku.ray.ui.dialog.SheetBannerDimSliderDialog
import com.miku.ray.ui.dialog.SnowflakesSettingsDialog
import com.miku.ray.ui.preference.activity.HomeSettingsActivity
import com.miku.ray.ui.weather.WeatherDailyAdapter
import com.miku.ray.ui.weather.WeatherForecastActivity
import com.miku.ray.ui.weather.WeatherHelper
import com.miku.ray.util.JsonUtil
import com.miku.ray.util.QrCodeExportDialog
import com.miku.ray.util.SearchBarChipMode
import com.miku.ray.util.SensorTextController
import com.miku.ray.util.ThemeShareManager
import com.miku.ray.util.UiPrefSpecs
import com.miku.ray.widget.SnowflakesView
import okhttp3.ConnectionSpec
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.AfterClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowDialog
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigDecimal
import java.math.MathContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.KeyStore
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt

class TestClampedBaseActivity : BaseActivity() {
    fun attachForTest(base: Context) = attachBaseContext(base)
}

class SliderDialogHostActivity : android.app.Activity()

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.round5_theme_weather_sandbox"],
)
class Round5ThemeWeatherTest {
    private lateinit var context: Application
    private var previousSettingsImpl: MikuSettings.Impl? = null

    companion object {
        private const val TEST_TRUSTSTORE_PASSWORD = "changeit"
        private var previousTrustStore: String? = null
        private var previousTrustStorePassword: String? = null
        private var previousTrustStoreType: String? = null
        private var testTrustStoreFile: File? = null
        private var trustStoreInstalled = false

        /** TLS context whose certificate is trusted by WeatherHelper's default client. */
        @JvmStatic
        lateinit var sharedTls: Pair<SSLContext, X509TrustManager>

        @JvmStatic
        @BeforeClass
        fun installDefaultTestTrustStore() {
            val file = File.createTempFile("mikubox-weather-trust-", ".p12")
            file.delete()
            sharedTls = createTestTlsPairIn(file, "weather-default")
            previousTrustStore = System.getProperty("javax.net.ssl.trustStore")
            previousTrustStorePassword = System.getProperty("javax.net.ssl.trustStorePassword")
            previousTrustStoreType = System.getProperty("javax.net.ssl.trustStoreType")
            System.setProperty("javax.net.ssl.trustStore", file.absolutePath)
            System.setProperty("javax.net.ssl.trustStorePassword", TEST_TRUSTSTORE_PASSWORD)
            System.setProperty("javax.net.ssl.trustStoreType", "PKCS12")
            testTrustStoreFile = file
            trustStoreInstalled = true
        }

        @JvmStatic
        @AfterClass
        fun restoreDefaultTestTrustStore() {
            if (!trustStoreInstalled) return
            restoreOrClearProperty("javax.net.ssl.trustStore", previousTrustStore)
            restoreOrClearProperty("javax.net.ssl.trustStorePassword", previousTrustStorePassword)
            restoreOrClearProperty("javax.net.ssl.trustStoreType", previousTrustStoreType)
            testTrustStoreFile?.delete()
            trustStoreInstalled = false
        }

        private fun restoreOrClearProperty(name: String, previous: String?) {
            if (previous == null) System.clearProperty(name) else System.setProperty(name, previous)
        }
    }

    private fun allocateLoopbackPort(): Int =
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(context).grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        UiFeedbackShadowMmkv.reset()
        previousSettingsImpl = MikuSettings.impl
        File(context.cacheDir, "shared_qr").deleteRecursively()
        listOf("banners", "sounds", "custom_font").forEach { dir ->
            File(context.filesDir, dir).deleteRecursively()
        }
    }

    @After
    fun tearDown() {
        MikuSettings.impl = previousSettingsImpl
        File(context.cacheDir, "shared_qr").deleteRecursively()
        listOf("banners", "sounds", "custom_font").forEach { dir ->
            File(context.filesDir, dir).deleteRecursively()
        }
        UiFeedbackShadowMmkv.reset()
    }

    private fun registerTheme(path: String, doc: JSONObject): Uri {
        val uri = Uri.parse("content://com.mikubox.mihomo.test.round5/$path")
        val bytes = doc.toString().toByteArray(Charsets.UTF_8)
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            ByteArrayInputStream(bytes)
        }
        return uri
    }

    /** Exact Material BaseSlider.valueLandsOnTick check using BigDecimal arithmetic. */
    private fun valueLandsOnTick(value: Float, valueFrom: Float, valueTo: Float, stepSize: Float): Boolean {
        if (!value.isFinite() || value < valueFrom || value > valueTo) return false
        val diff = BigDecimal(value.toString())
            .subtract(BigDecimal(valueFrom.toString()), MathContext.DECIMAL64)
        val quotient = diff.divide(BigDecimal(stepSize.toString()), MathContext.DECIMAL64).toDouble()
        return abs(round(quotient) - quotient) < 0.0001
    }

    @Test
    fun snapToStepHandlesClampingRoundingFloatDriftAndNonFiniteInputs() {
        assertEquals(0.55f, UiPrefSpecs.snapToStep(0.53f, 0.50f, 1.50f, 0.05f), 0f)
        assertEquals(1.3f, UiPrefSpecs.snapToStep(1.3f, 0.1f, 3.0f, 0.1f), 0f)
        assertEquals(1.1f, UiPrefSpecs.snapToStep(1.05f, 0.5f, 2.0f, 0.1f), 0f)
        assertEquals(2.5f, UiPrefSpecs.snapToStep(2.3f, 0f, 25f, 0.5f), 0f)
        assertEquals(175f, UiPrefSpecs.snapToStep(173f, 150f, 300f, 5f), 0f)
        assertEquals(0.50f, UiPrefSpecs.snapToStep(-5f, 0.50f, 1.50f, 0.05f), 0f)
        assertEquals(1.50f, UiPrefSpecs.snapToStep(99f, 0.50f, 1.50f, 0.05f), 0f)
        assertEquals(0.50f, UiPrefSpecs.snapToStep(Float.NaN, 0.50f, 1.50f, 0.05f), 0f)
        assertEquals(0.50f, UiPrefSpecs.snapToStep(Float.POSITIVE_INFINITY, 0.50f, 1.50f, 0.05f), 0f)
        assertEquals(0.50f, UiPrefSpecs.snapToStep(Float.NEGATIVE_INFINITY, 0.50f, 1.50f, 0.05f), 0f)
    }

    @Test
    fun themeImportClampsAndSnapsAllSliderPreferencesAndExtremeDpiAndFontScale() {
        val settings = JSONObject().apply {
            // Crafted off-step values from O-01
            put(AppConfig.PREF_BLUR_BOTTOM_RADIUS, JSONObject().put("type", "float").put("value", 2.3))
            put(AppConfig.PREF_BLUR_BOTTOM_ALPHA, JSONObject().put("type", "int").put("value", 250))
            put(AppConfig.PREF_BLUR_RADIUS, JSONObject().put("type", "int").put("value", 0))
            put(AppConfig.PREF_BLUR_ROUNDS, JSONObject().put("type", "int").put("value", 99))
            put(AppConfig.PREF_APP_FONT_SIZE, JSONObject().put("type", "float").put("value", 10000.0))
            put(AppConfig.PREF_HOME_BANNER_HEIGHT, JSONObject().put("type", "int").put("value", 173))
            put(AppConfig.PREF_HEADER_TOP_ROW_PADDING, JSONObject().put("type", "int").put("value", -20))
            put(AppConfig.PREF_SELECTED_BANNER_DIM, JSONObject().put("type", "int").put("value", 63))
            put(AppConfig.PREF_SHEET_BANNER_DIM, JSONObject().put("type", "int").put("value", 53))
            put(AppConfig.PREF_SNOWFLAKES_SPEED, JSONObject().put("type", "float").put("value", 0.3))
            put(AppConfig.PREF_SNOWFLAKES_COUNT, JSONObject().put("type", "int").put("value", 500))
            put(AppConfig.PREF_SNOWFLAKES_SIZE, JSONObject().put("type", "float").put("value", 1.05))
            put(AppConfig.PREF_SNOWFLAKES_OPACITY, JSONObject().put("type", "float").put("value", 0.12))
            put(AppConfig.PREF_SNOWFLAKES_LIFE, JSONObject().put("type", "float").put("value", 2.3))
            put(AppConfig.PREF_SNOWFLAKES_WIND, JSONObject().put("type", "float").put("value", 0.1))
            put(AppConfig.PREF_PARTICLES_FRAME_DELAY, JSONObject().put("type", "float").put("value", 10.3))
            put(AppConfig.PREF_PARTICLES_LINE_LENGTH, JSONObject().put("type", "float").put("value", 86.4))
            put(AppConfig.PREF_PARTICLES_LINE_THICKNESS, JSONObject().put("type", "float").put("value", 1.2))
            // Intentionally inverted min > max so import enforces min <= max
            put(AppConfig.PREF_PARTICLES_RADIUS_MAX, JSONObject().put("type", "float").put("value", 4.2))
            put(AppConfig.PREF_PARTICLES_RADIUS_MIN, JSONObject().put("type", "float").put("value", 7.3))
            put(AppConfig.PREF_PARTICLES_DENSITY, JSONObject().put("type", "float").put("value", 62.0))
            put(AppConfig.PREF_PARTICLES_SPEED_FACTOR, JSONObject().put("type", "float").put("value", 1.05))
            put(AppConfig.PREF_BANNER_CHARACTER_WIDTH, JSONObject().put("type", "float").put("value", 220.5))
            put(AppConfig.PREF_BANNER_CHARACTER_HEIGHT, JSONObject().put("type", "float").put("value", 999.0))
            put(AppConfig.PREF_BANNER_CHARACTER_MARGIN_TOP, JSONObject().put("type", "float").put("value", -200.4))
            put(AppConfig.PREF_BANNER_CHARACTER_MARGIN_BOTTOM, JSONObject().put("type", "float").put("value", 14.6))
            put(AppConfig.PREF_BANNER_CHARACTER_MARGIN_END, JSONObject().put("type", "float").put("value", -255.2))
            put(AppConfig.PREF_CUSTOM_DPI, JSONObject().put("type", "int").put("value", 1))
        }
        val doc = JSONObject()
            .put("format", "mikuray-ui-theme")
            .put("version", 1)
            .put("settings", settings)
            .put("assets", JSONArray())

        val result = ThemeShareManager.importFrom(context, registerTheme("clamped.mikutheme", doc))
        assertTrue("Expected Success, got $result", result is ThemeShareManager.ImportResult.Success)

        val floatChecks = listOf(
            Triple(AppConfig.PREF_BLUR_BOTTOM_RADIUS, 0f..25f, 0.5f),
            Triple(AppConfig.PREF_APP_FONT_SIZE, AppConfig.FONT_SIZE_MIN..AppConfig.FONT_SIZE_MAX, 0.05f),
            Triple(AppConfig.PREF_SNOWFLAKES_SPEED, AppConfig.SNOWFLAKES_SPEED_MIN..AppConfig.SNOWFLAKES_SPEED_MAX, 0.25f),
            Triple(AppConfig.PREF_SNOWFLAKES_SIZE, AppConfig.SNOWFLAKES_SIZE_MIN..AppConfig.SNOWFLAKES_SIZE_MAX, 0.1f),
            Triple(AppConfig.PREF_SNOWFLAKES_OPACITY, AppConfig.SNOWFLAKES_OPACITY_MIN..AppConfig.SNOWFLAKES_OPACITY_MAX, 0.05f),
            Triple(AppConfig.PREF_SNOWFLAKES_LIFE, AppConfig.SNOWFLAKES_LIFE_MIN..AppConfig.SNOWFLAKES_LIFE_MAX, 0.5f),
            Triple(AppConfig.PREF_SNOWFLAKES_WIND, AppConfig.SNOWFLAKES_WIND_MIN..AppConfig.SNOWFLAKES_WIND_MAX, 0.25f),
            Triple(AppConfig.PREF_PARTICLES_FRAME_DELAY, AppConfig.PARTICLES_FRAME_DELAY_MIN..AppConfig.PARTICLES_FRAME_DELAY_MAX, 1f),
            Triple(AppConfig.PREF_PARTICLES_LINE_LENGTH, AppConfig.PARTICLES_LINE_LENGTH_MIN..AppConfig.PARTICLES_LINE_LENGTH_MAX, 1f),
            Triple(AppConfig.PREF_PARTICLES_LINE_THICKNESS, AppConfig.PARTICLES_LINE_THICKNESS_MIN..AppConfig.PARTICLES_LINE_THICKNESS_MAX, 0.5f),
            Triple(AppConfig.PREF_PARTICLES_RADIUS_MAX, AppConfig.PARTICLES_RADIUS_MAX_MIN..AppConfig.PARTICLES_RADIUS_MAX_MAX, 0.5f),
            Triple(AppConfig.PREF_PARTICLES_RADIUS_MIN, AppConfig.PARTICLES_RADIUS_MIN_MIN..AppConfig.PARTICLES_RADIUS_MIN_MAX, 0.5f),
            Triple(AppConfig.PREF_PARTICLES_DENSITY, AppConfig.PARTICLES_DENSITY_MIN..AppConfig.PARTICLES_DENSITY_MAX, 5f),
            Triple(AppConfig.PREF_PARTICLES_SPEED_FACTOR, AppConfig.PARTICLES_SPEED_FACTOR_MIN..AppConfig.PARTICLES_SPEED_FACTOR_MAX, 0.1f),
            Triple(AppConfig.PREF_BANNER_CHARACTER_WIDTH, AppConfig.BANNER_CHARACTER_WIDTH_MIN..AppConfig.BANNER_CHARACTER_WIDTH_MAX, 1f),
            Triple(AppConfig.PREF_BANNER_CHARACTER_HEIGHT, AppConfig.BANNER_CHARACTER_HEIGHT_MIN..AppConfig.BANNER_CHARACTER_HEIGHT_MAX, 1f),
            Triple(AppConfig.PREF_BANNER_CHARACTER_MARGIN_TOP, AppConfig.BANNER_CHARACTER_MARGIN_TOP_MIN..AppConfig.BANNER_CHARACTER_MARGIN_TOP_MAX, 1f),
            Triple(AppConfig.PREF_BANNER_CHARACTER_MARGIN_BOTTOM, AppConfig.BANNER_CHARACTER_MARGIN_BOTTOM_MIN..AppConfig.BANNER_CHARACTER_MARGIN_BOTTOM_MAX, 1f),
            Triple(AppConfig.PREF_BANNER_CHARACTER_MARGIN_END, AppConfig.BANNER_CHARACTER_MARGIN_END_MIN..AppConfig.BANNER_CHARACTER_MARGIN_END_MAX, 1f),
        )
        for ((key, range, step) in floatChecks) {
            val actual = MmkvManager.decodeSettingsFloat(key, Float.NaN)
            assertTrue(
                "$key=$actual must lie on step $step within $range",
                valueLandsOnTick(actual, range.start, range.endInclusive, step),
            )
        }

        assertEquals(AppConfig.FONT_SIZE_MAX, MmkvManager.decodeSettingsFloat(AppConfig.PREF_APP_FONT_SIZE, -1f), 0f)
        assertTrue(
            "radius_min must be <= radius_max",
            MmkvManager.decodeSettingsFloat(AppConfig.PREF_PARTICLES_RADIUS_MIN, 99f) <=
                MmkvManager.decodeSettingsFloat(AppConfig.PREF_PARTICLES_RADIUS_MAX, -1f),
        )
        assertEquals(175, MmkvManager.decodeSettingsInt(AppConfig.PREF_HOME_BANNER_HEIGHT, -1))
        assertEquals(65, MmkvManager.decodeSettingsInt(AppConfig.PREF_SELECTED_BANNER_DIM, -1))
        assertEquals(55, MmkvManager.decodeSettingsInt(AppConfig.PREF_SHEET_BANNER_DIM, -1))
        assertEquals(100, MmkvManager.decodeSettingsInt(AppConfig.PREF_BLUR_BOTTOM_ALPHA, -1))
        assertEquals(2, MmkvManager.decodeSettingsInt(AppConfig.PREF_BLUR_RADIUS, -1))
        assertEquals(15, MmkvManager.decodeSettingsInt(AppConfig.PREF_BLUR_ROUNDS, -1))
        assertEquals(0, MmkvManager.decodeSettingsInt(AppConfig.PREF_HEADER_TOP_ROW_PADDING, -1))
        assertEquals(120, MmkvManager.decodeSettingsInt(AppConfig.PREF_SNOWFLAKES_COUNT, -1))

        val systemDpi = Resources.getSystem().displayMetrics.densityDpi
        val expectedMinDpi = (systemDpi * 0.75f).roundToInt().coerceAtLeast(1)
        val expectedMaxDpi = (systemDpi * 1.25f).roundToInt().coerceAtLeast(expectedMinDpi)
        assertEquals(expectedMinDpi, MmkvManager.decodeSettingsInt(AppConfig.PREF_CUSTOM_DPI, -1))

        // Upper-bound DPI clamp
        settings.put(AppConfig.PREF_CUSTOM_DPI, JSONObject().put("type", "int").put("value", 10000))
        val upperDoc = JSONObject()
            .put("format", "mikuray-ui-theme")
            .put("version", 1)
            .put("settings", settings)
            .put("assets", JSONArray())
        assertTrue(ThemeShareManager.importFrom(context, registerTheme("dpi-high.mikutheme", upperDoc)) is ThemeShareManager.ImportResult.Success)
        assertEquals(expectedMaxDpi, MmkvManager.decodeSettingsInt(AppConfig.PREF_CUSTOM_DPI, -1))

        // Non-positive DPI resets to system default (0)
        settings.put(AppConfig.PREF_CUSTOM_DPI, JSONObject().put("type", "int").put("value", -5))
        val zeroDoc = JSONObject()
            .put("format", "mikuray-ui-theme")
            .put("version", 1)
            .put("settings", settings)
            .put("assets", JSONArray())
        assertTrue(ThemeShareManager.importFrom(context, registerTheme("dpi-zero.mikutheme", zeroDoc)) is ThemeShareManager.ImportResult.Success)
        assertEquals(0, MmkvManager.decodeSettingsInt(AppConfig.PREF_CUSTOM_DPI, -1))
    }

    @Test
    fun baseActivityClampsExtremeDpiAndFontScaleBeforeApplyingConfiguration() {
        run {
            val systemDpi = Resources.getSystem().displayMetrics.densityDpi
            val expectedMinDpi = (systemDpi * 0.75f).roundToInt().coerceAtLeast(1)
            val expectedMaxDpi = (systemDpi * 1.25f).roundToInt().coerceAtLeast(expectedMinDpi)

            MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_DPI, 1)
            MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_SIZE, 10000f)
            val highFontActivity = TestClampedBaseActivity()
            highFontActivity.attachForTest(context)
            assertEquals(expectedMinDpi, highFontActivity.baseContext.resources.configuration.densityDpi)
            assertEquals(AppConfig.FONT_SIZE_MAX, highFontActivity.baseContext.resources.configuration.fontScale, 0.0001f)

            val overrideConfig = Configuration()
            highFontActivity.applyOverrideConfiguration(overrideConfig)
            assertEquals(expectedMinDpi, overrideConfig.densityDpi)
            assertEquals(AppConfig.FONT_SIZE_MAX, overrideConfig.fontScale, 0.0001f)

            MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_DPI, 99999)
            MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_SIZE, 0.01f)
            val lowFontActivity = TestClampedBaseActivity()
            lowFontActivity.attachForTest(context)
            assertEquals(expectedMaxDpi, lowFontActivity.baseContext.resources.configuration.densityDpi)
            assertEquals(AppConfig.FONT_SIZE_MIN, lowFontActivity.baseContext.resources.configuration.fontScale, 0.0001f)
        }

        val systemDpi = Resources.getSystem().displayMetrics.densityDpi
        val expectedMinDpi = (systemDpi * 0.75f).roundToInt().coerceAtLeast(1)
        val expectedMaxDpi = (systemDpi * 1.25f).roundToInt().coerceAtLeast(expectedMinDpi)

        fun launchWith(dpi: Int, fontScale: Float) {
            MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_DPI, dpi)
            MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_SIZE, fontScale)
            val controller = Robolectric.buildActivity(TestClampedBaseActivity::class.java).setup()
            try {
                val activity = controller.get()
                assertEquals(expectedMinDpi, activity.baseContext.resources.configuration.densityDpi)
                assertEquals(AppConfig.FONT_SIZE_MAX, activity.baseContext.resources.configuration.fontScale, 0.0001f)
            } finally {
                controller.pause().stop().destroy()
            }
        }

        // High DPI and huge fontScale clamp to bounds.
        launchWith(1, 10000f)
        // NaN fontScale must fall back to default (not propagate NaN into Resources).
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_DPI, 99999)
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_SIZE, 0.01f)
        val lowController = Robolectric.buildActivity(TestClampedBaseActivity::class.java).setup()
        try {
            val activity = lowController.get()
            assertEquals(expectedMaxDpi, activity.baseContext.resources.configuration.densityDpi)
            assertEquals(AppConfig.FONT_SIZE_MIN, activity.baseContext.resources.configuration.fontScale, 0.0001f)
        } finally {
            lowController.pause().stop().destroy()
        }

        // NaN and Infinity fontScale values are normalized by clampFontScale before wrapping.
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_DPI, 0)
            MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_SIZE, bad)
            val controller = Robolectric.buildActivity(TestClampedBaseActivity::class.java).setup()
            try {
                val scale = controller.get().baseContext.resources.configuration.fontScale
                assertTrue("fontScale must be finite for $bad, was $scale", scale.isFinite())
                assertTrue(
                    "fontScale must be clamped for $bad, was $scale",
                    scale in AppConfig.FONT_SIZE_MIN..AppConfig.FONT_SIZE_MAX,
                )
            } finally {
                controller.pause().stop().destroy()
            }
        }
    }

    private fun installWeatherSettings(port: Int, credentials: Pair<String, String>? = null) {
        MikuSettings.impl = object : MikuSettings.Impl {
            override fun coreFragment(): Fragment = Fragment()
            override fun vpnFragment(): Fragment = Fragment()
            override fun advancedFragment(): Fragment = Fragment()
            override fun proxyCredentials(): Pair<String, String>? = credentials
            override fun mixedPort(): Int = port
            override fun selectedProfileId(): String? = null
        }
    }

    private fun weatherEntry(
        timezoneId: String? = "Asia/Tokyo",
        hourlyTimes: List<String> = emptyList(),
        dailyDates: List<String> = emptyList(),
        dailySunrise: List<String> = emptyList(),
        dailySunset: List<String> = emptyList(),
        fetchedAtEpochMs: Long = System.currentTimeMillis(),
    ): WeatherHelper.WeatherCacheEntry = WeatherHelper.WeatherCacheEntry(
        latitude = 35.68,
        longitude = 139.65,
        fetchedAtEpochMs = fetchedAtEpochMs,
        temperatureCelsius = 19.0,
        apparentTemperatureCelsius = 18.0,
        relativeHumidity = 50,
        dewPointCelsius = 8.0,
        weatherCode = 0,
        windSpeedKmh = 5.0,
        windDirectionDeg = 0,
        pressureMsl = 1013.0,
        visibilityMeters = 10000.0,
        cloudCoverPercent = 0,
        windGustsKmh = 8.0,
        isDay = true,
        hourlyTimeIso = hourlyTimes,
        hourlyTemperatureCelsius = List(hourlyTimes.size) { 19.0 + it },
        hourlyWeatherCode = List(hourlyTimes.size) { 0 },
        hourlyPrecipitationProbability = List(hourlyTimes.size) { 0 },
        hourlyIsDay = List(hourlyTimes.size) { 1 },
        dailyDateIso = dailyDates,
        dailyWeatherCode = List(dailyDates.size) { 0 },
        dailyTemperatureMaxCelsius = List(dailyDates.size) { 22.0 },
        dailyTemperatureMinCelsius = List(dailyDates.size) { 12.0 },
        dailyPrecipitationProbabilityMax = List(dailyDates.size) { 0 },
        dailySunriseIso = dailySunrise,
        dailySunsetIso = dailySunset,
        timezoneId = timezoneId,
    )

    private fun storeAndReadWeatherCache(json: JSONObject): WeatherHelper.WeatherCacheEntry? {
        MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_CACHE_ENTRY, json.toString())
        return WeatherHelper.getCachedWeatherEntry()
    }

    private fun detailValue(activity: WeatherForecastActivity, labelRes: Int): String? {
        val recycler = activity.findViewById<RecyclerView>(R.id.recyclerForecastDetails)
        val adapter = recycler.adapter ?: return null
        val expectedLabel = activity.getString(labelRes)
        for (i in 0 until adapter.itemCount) {
            val holder = adapter.createViewHolder(FrameLayout(activity), adapter.getItemViewType(i))
            adapter.onBindViewHolder(holder, i)
            val label = holder.itemView.findViewById<TextView>(R.id.tvDetailLabel).text.toString()
            if (label == expectedLabel) {
                return holder.itemView.findViewById<TextView>(R.id.tvDetailValue).text.toString()
            }
        }
        return null
    }

    @Test
    fun weatherHelperGetBodyRejectsPlainHttpAndNeverConnects() {
        LocalConnectProxy(expectedToken = "unused").use { server ->
            assertNull(WeatherHelper.getBody("http://127.0.0.1:${server.port}/forecast"))
            assertNull(WeatherHelper.getBody("HTTP://127.0.0.1:${server.port}/forecast"))
            assertTrue(
                "Plain HTTP server must never be contacted for non-https URLs",
                server.plainRequestHeaders.isEmpty(),
            )
        }
    }

    @Test
    fun weatherHelperClientDisablesCleartextSslRedirectsAndUsesConfiguredProxyPort() {
        installWeatherSettings(port = 28080, credentials = "alice" to "secret")

        val dynamicClient = WeatherHelper.buildClient()
        assertFalse("followSslRedirects must be disabled", dynamicClient.followSslRedirects)
        assertTrue(
            "CLEARTEXT connection spec must be removed",
            dynamicClient.connectionSpecs.none { it == ConnectionSpec.CLEARTEXT || !it.isTls },
        )

        val selectedProxies = dynamicClient.proxySelector.select(URI("https://api.open-meteo.com/v1/forecast"))
        assertEquals(
            listOf(
                Proxy(Proxy.Type.HTTP, InetSocketAddress(AppConfig.LOOPBACK, 28080)),
                Proxy.NO_PROXY,
            ),
            selectedProxies,
        )
        assertTrue(
            "Hardcoded 10809 must never be selected",
            selectedProxies.none { (it.address() as? InetSocketAddress)?.port == 10809 },
        )
        assertTrue(
            "Hardcoded 10808 must never be selected",
            selectedProxies.none { (it.address() as? InetSocketAddress)?.port == 10808 },
        )

        // Disabled port falls back cleanly to NO_PROXY
        val directClient = WeatherHelper.buildClient(httpPort = 0, proxyUsername = null, proxyPassword = null)
        assertEquals(
            listOf(Proxy.NO_PROXY),
            directClient.proxySelector.select(URI("https://api.open-meteo.com/v1/forecast")),
        )
    }

    @Test
    fun weatherHelperGetBodyOneArgUsesConfiguredProxyPortAndReal407RetryWithoutLeakingIntoHttpsTunnel() {
        val expectedAuth = "Basic " + Base64.getEncoder().encodeToString("alice:secret".toByteArray(Charsets.UTF_8))
        val responseBody = """{"current":{"temperature_2m":23.5},"timezone":"Asia/Tokyo"}"""
        val configuredPort = allocateLoopbackPort()
        val (sslContext, _) = sharedTls
        LocalTlsOrigin(sslContext, responseBody).use { origin ->
            LocalConnectProxy(
                expectedToken = expectedAuth,
                bindPort = configuredPort,
                requireChallenge = true,
            ).use { proxy ->
                installWeatherSettings(port = configuredPort, credentials = "alice" to "secret")
                assertEquals(
                    "Dynamic http port must come from SettingsManager",
                    configuredPort,
                    SettingsManager.getHttpPort(),
                )

                // Real 1-arg entrypoint: buildClient() + SettingsManager port/credentials.
                val body = WeatherHelper.getBody("https://127.0.0.1:${origin.port}/v1/forecast")
                assertEquals(responseBody, body)

                assertTrue("Proxy must have received a CONNECT request", proxy.connectRequestHeaders.isNotEmpty())
                assertEquals(
                    "Proxy must reject the first unauthenticated CONNECT with a real 407 challenge",
                    1,
                    proxy.challengeCount.get(),
                )
                assertEquals(
                    "Proxy must accept the retried authenticated CONNECT after the 407",
                    1,
                    proxy.authenticatedConnectCount.get(),
                )
                assertEquals(
                    "Exactly one 407 challenge then one authenticated CONNECT must be seen",
                    2,
                    proxy.connectRequestHeaders.size,
                )
                val firstConnect = proxy.connectRequestHeaders[0]
                assertFalse(
                    "First CONNECT must not carry preemptive Proxy-Authorization; it must wait for the real 407: $firstConnect",
                    firstConnect.any { it.startsWith("Proxy-Authorization:", ignoreCase = true) },
                )
                val retriedConnect = proxy.connectRequestHeaders[1]
                assertTrue(
                    "CONNECT retry after the real 407 must carry Proxy-Authorization: $retriedConnect",
                    retriedConnect.any {
                        it.equals("Proxy-Authorization: $expectedAuth", ignoreCase = true)
                    },
                )
                assertEquals("Origin must serve the tunneled HTTPS request", 1, origin.requestLines.size)
                assertFalse(
                    "Proxy-Authorization must not reach the HTTPS origin inside the tunnel",
                    origin.sawProxyAuthorization.get(),
                )
            }
        }
    }

    @Test
    fun weatherHelperGetBodyOneArgWithoutProxyCredentialsReceives407AndNeverTunnels() {
        val responseBody = """{"current":{"temperature_2m":23.5}}"""
        val configuredPort = allocateLoopbackPort()
        val (sslContext, _) = sharedTls
        LocalTlsOrigin(sslContext, responseBody).use { origin ->
            LocalConnectProxy(
                expectedToken = "Basic " + Base64.getEncoder().encodeToString("alice:secret".toByteArray(Charsets.UTF_8)),
                bindPort = configuredPort,
                requireChallenge = true,
            ).use { proxy ->
                installWeatherSettings(port = configuredPort, credentials = null)

                runCatching {
                    WeatherHelper.getBody("https://127.0.0.1:${origin.port}/v1/forecast")
                }
                assertTrue(
                    "Proxy must answer unauthenticated CONNECT with a 407 challenge",
                    proxy.challengeCount.get() >= 1,
                )
                assertEquals(
                    "407-challenged unauthenticated client must not open an authenticated tunnel",
                    0,
                    proxy.authenticatedConnectCount.get(),
                )
                assertTrue(
                    "CONNECT attempts must not carry Proxy-Authorization without credentials",
                    proxy.connectRequestHeaders.isNotEmpty() && proxy.connectRequestHeaders.all { lines ->
                        lines.none { it.startsWith("Proxy-Authorization:", ignoreCase = true) }
                    },
                )
                assertFalse(
                    "407-challenged unauthenticated client must not tunnel credentials to the origin",
                    origin.sawProxyAuthorization.get(),
                )
            }
        }
    }

    @Test
    fun weatherHelperStripsCarriedProxyAuthorizationFromHttpsHopInsideTunnel() {
        val expectedAuth = "Basic " + Base64.getEncoder().encodeToString("alice:secret".toByteArray(Charsets.UTF_8))
        val responseBody = """{"current":{"temperature_2m":19.5}}"""
        val configuredPort = allocateLoopbackPort()
        val (sslContext, _) = sharedTls
        LocalTlsOrigin(sslContext, responseBody).use { origin ->
            LocalConnectProxy(
                expectedToken = expectedAuth,
                bindPort = configuredPort,
                requireChallenge = true,
            ).use { proxy ->
                installWeatherSettings(port = configuredPort, credentials = "alice" to "secret")
                // buildClient() is the production client wired into 1-arg getBody; its
                // HTTPS strip interceptor must remove a Proxy-Authorization header that a
                // caller/redirect chain already attached before it reaches the origin.
                val carriedClient = WeatherHelper.buildClient().newBuilder()
                    .addInterceptor { chain ->
                        val req = chain.request()
                        chain.proceed(
                            if (req.header("Proxy-Authorization") == null) {
                                req.newBuilder().header("Proxy-Authorization", expectedAuth).build()
                            } else {
                                req
                            },
                        )
                    }
                    .build()
                assertEquals(
                    responseBody,
                    WeatherHelper.getBody("https://127.0.0.1:${origin.port}/v1/forecast", carriedClient),
                )
                assertEquals(
                    "Proxy must receive the real 407 challenge and authenticated retry",
                    1,
                    proxy.challengeCount.get(),
                )
                assertEquals(
                    "Proxy must accept the retried authenticated CONNECT",
                    1,
                    proxy.authenticatedConnectCount.get(),
                )
                assertEquals("Origin must serve the tunneled HTTPS request", 1, origin.requestLines.size)
                assertFalse(
                    "Proxy-Authorization carried on an HTTPS hop must not reach the origin",
                    origin.sawProxyAuthorization.get(),
                )
            }
        }
    }

    @Test
    fun weatherHelperGetBodyDropsProxyAuthorizationOnHttpToHttpsRedirect() {
        val expectedAuth = "Basic " + Base64.getEncoder().encodeToString("alice:secret".toByteArray(Charsets.UTF_8))
        val responseBody = """{"current":{"temperature_2m":18.0}}"""
        val (sslContext, trustManager) = createTestTlsPair(context.cacheDir)
        LocalTlsOrigin(sslContext, responseBody).use { origin ->
            LocalConnectProxy(
                expectedToken = expectedAuth,
                plainResponder = { _, out ->
                    val redirect = (
                        "HTTP/1.1 302 Found\r\n" +
                            "Location: https://127.0.0.1:${origin.port}/redirected\r\n" +
                            "Content-Length: 0\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(Charsets.ISO_8859_1)
                    out.write(redirect)
                    out.flush()
                },
            ).use { proxy ->
                installWeatherSettings(port = proxy.port, credentials = "alice" to "secret")
                // The 1-arg entry rejects plain http:// URLs, so the redirect chain is
                // exercised through the 2-arg overload with an injected client that
                // enables cleartext + SSL redirects and carries a pre-attached header.
                val redirectClient = WeatherHelper.buildClient().newBuilder()
                    .followSslRedirects(true)
                    // buildClient is TLS-only; allow the plain HTTP first hop of this redirect scenario.
                    .connectionSpecs(listOf(ConnectionSpec.CLEARTEXT, ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS))
                    // Simulate a caller/redirect chain that already attached Proxy-Authorization:
                    // the weather client's HTTPS hop must strip it before the origin sees it.
                    .addInterceptor { chain ->
                        val req = chain.request()
                        val carried = if (req.header("Proxy-Authorization") == null) {
                            req.newBuilder().header("Proxy-Authorization", expectedAuth).build()
                        } else {
                            req
                        }
                        chain.proceed(carried)
                    }
                    .sslSocketFactory(sslContext.socketFactory, trustManager)
                    .hostnameVerifier { _, _ -> true }
                    .build()

                assertEquals(listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress(AppConfig.LOOPBACK, proxy.port)), Proxy.NO_PROXY), redirectClient.proxySelector.select(URI("http://plain.example/forecast")))
                val body = WeatherHelper.getBody("http://plain.example/forecast", redirectClient)
                assertEquals(responseBody, body)

                assertEquals("Proxy must see the plain HTTP hop", 1, proxy.plainRequestHeaders.size)
                assertTrue(
                    "Plain HTTP hop must carry preemptive Proxy-Authorization: ${proxy.plainRequestHeaders}",
                    proxy.plainRequestHeaders.first().any {
                        it.equals("Proxy-Authorization: $expectedAuth", ignoreCase = true)
                    },
                )
                assertTrue(
                    "Redirected HTTPS hop must go through the proxy tunnel",
                    proxy.authenticatedConnectCount.get() >= 1,
                )
                assertEquals("HTTPS origin must serve the redirected request", 1, origin.requestLines.size)
                assertFalse(
                    "Proxy-Authorization must not be forwarded to HTTPS origin after redirect",
                    origin.sawProxyAuthorization.get(),
                )
            }
        }
    }

    @Test
    fun weatherHelperPlainHttpHopCarriesPreemptiveProxyAuthorization() {
        val expectedAuth = "Basic " + Base64.getEncoder().encodeToString("alice:secret".toByteArray(Charsets.UTF_8))
        LocalConnectProxy(expectedToken = expectedAuth).use { proxy ->
            installWeatherSettings(port = proxy.port, credentials = "alice" to "secret")
            val plainClient = WeatherHelper.buildClient().newBuilder()
                .connectionSpecs(listOf(ConnectionSpec.CLEARTEXT))
                .build()
            assertEquals("{}", WeatherHelper.getBody("http://plain.example/forecast", plainClient))
            assertEquals("Proxy must see the plain HTTP hop", 1, proxy.plainRequestHeaders.size)
            assertTrue(
                "Plain HTTP hop must carry preemptive Proxy-Authorization: ${proxy.plainRequestHeaders}",
                proxy.plainRequestHeaders.first().any {
                    it.equals("Proxy-Authorization: $expectedAuth", ignoreCase = true)
                },
            )
        }
    }

    @Test
    fun weatherCacheRejectsEntriesMissingAnyOfThe18ListFields() {
        val listFields = listOf(
            "hourlyTimeIso",
            "hourlyTemperatureCelsius",
            "hourlyWeatherCode",
            "hourlyPrecipitationProbability",
            "hourlyIsDay",
            "dailyDateIso",
            "dailyWeatherCode",
            "dailyTemperatureMaxCelsius",
            "dailyTemperatureMinCelsius",
            "dailyPrecipitationProbabilityMax",
            "dailyApparentTemperatureMaxCelsius",
            "dailyApparentTemperatureMinCelsius",
            "dailyPrecipitationSumMm",
            "dailyUvIndexMax",
            "dailySunriseIso",
            "dailySunsetIso",
            "dailyDaylightDurationSeconds",
            "dailySunshineDurationSeconds",
        )
        val complete = WeatherHelper.WeatherCacheEntry(
            latitude = 35.68,
            longitude = 139.65,
            fetchedAtEpochMs = System.currentTimeMillis(),
            temperatureCelsius = 15.0,
            apparentTemperatureCelsius = 14.0,
            relativeHumidity = 50,
            dewPointCelsius = 5.0,
            weatherCode = 0,
            windSpeedKmh = 8.0,
            windDirectionDeg = 90,
            pressureMsl = 1015.0,
            visibilityMeters = 10000.0,
            cloudCoverPercent = 10,
            windGustsKmh = 12.0,
            isDay = true,
            timezoneId = "Asia/Tokyo",
        )
        val completeJson = JSONObject(JsonUtil.toJson(complete))

        // Sanity check: complete cache parses cleanly and preserves timezoneId
        MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_CACHE_ENTRY, completeJson.toString())
        val parsed = WeatherHelper.getCachedWeatherEntry()
        assertNotNull("Complete cache entry must parse", parsed)
        assertEquals("Asia/Tokyo", parsed!!.timezoneId)

        // Removing any single one of the 18 list fields must yield null (never NPE)
        for (field in listFields) {
            val copy = JSONObject(completeJson.toString())
            copy.remove(field)
            MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_CACHE_ENTRY, copy.toString())
            assertNull("Cache missing '$field' must return null", WeatherHelper.getCachedWeatherEntry())
        }
    }

    @Test
    fun weatherCacheEntryHasZeroArgConstructorSchemaVersionAndNonNullListDefaults() {
        val defaults = WeatherHelper.WeatherCacheEntry()
        assertTrue("Zero-arg defaults must initialize lists", defaults.hourlyTimeIso.isEmpty())
        assertEquals(
            "Zero-arg default schemaVersion must be current",
            WeatherHelper.WeatherCacheEntry.CURRENT_SCHEMA_VERSION,
            defaults.schemaVersion,
        )

        val parsed = JsonUtil.fromJsonSafe("{}", WeatherHelper.WeatherCacheEntry::class.java)
        assertNotNull("Gson must instantiate an empty JSON object through the zero-arg constructor", parsed)
        val lists = listOf<Any?>(
            parsed!!.hourlyTimeIso,
            parsed.hourlyTemperatureCelsius,
            parsed.hourlyWeatherCode,
            parsed.hourlyPrecipitationProbability,
            parsed.hourlyIsDay,
            parsed.dailyDateIso,
            parsed.dailyWeatherCode,
            parsed.dailyTemperatureMaxCelsius,
            parsed.dailyTemperatureMinCelsius,
            parsed.dailyPrecipitationProbabilityMax,
            parsed.dailyApparentTemperatureMaxCelsius,
            parsed.dailyApparentTemperatureMinCelsius,
            parsed.dailyPrecipitationSumMm,
            parsed.dailyUvIndexMax,
            parsed.dailySunriseIso,
            parsed.dailySunsetIso,
            parsed.dailyDaylightDurationSeconds,
            parsed.dailySunshineDurationSeconds,
        )
        assertTrue("Kotlin emptyList defaults must never deserialize as null", lists.none { it == null })
        assertEquals(
            "Gson must preserve the default schemaVersion",
            WeatherHelper.WeatherCacheEntry.CURRENT_SCHEMA_VERSION,
            parsed.schemaVersion,
        )
        assertTrue("Empty JSON must leave lists empty, not null", parsed.hourlyTimeIso.isEmpty())

        val serialized = JSONObject(JsonUtil.toJson(weatherEntry()))
        assertTrue("Serialized cache entries must carry schemaVersion", serialized.has("schemaVersion"))
        assertTrue(serialized.getInt("schemaVersion") > 0)
        val roundTripped = storeAndReadWeatherCache(serialized)
        assertNotNull("Complete cache entry must round-trip", roundTripped)
        assertEquals("Asia/Tokyo", roundTripped!!.timezoneId)
        assertTrue(roundTripped.hourlyTimeIso.isEmpty())
    }

    @Test
    fun weatherCacheRejectsMalformedAndPartialEntriesWithoutNullInsideLists() {
        val completeJson = JSONObject(JsonUtil.toJson(weatherEntry()))
        assertNotNull("Sanity: complete cache entry must parse", storeAndReadWeatherCache(completeJson))

        val noSchema = JSONObject(completeJson.toString()).apply { remove("schemaVersion") }
        assertNull("Cache missing schemaVersion must be rejected", storeAndReadWeatherCache(noSchema))

        val futureSchema = JSONObject(completeJson.toString()).apply { put("schemaVersion", 999) }
        assertNull("Cache with unknown schemaVersion must be rejected", storeAndReadWeatherCache(futureSchema))

        val noScalar = JSONObject(completeJson.toString()).apply { remove("temperatureCelsius") }
        assertNull("Cache missing a non-null scalar field must be rejected", storeAndReadWeatherCache(noScalar))

        val nullList = JSONObject(completeJson.toString()).apply {
            put("hourlyTemperatureCelsius", JSONObject.NULL)
        }
        assertNull("Cache with a null list must be rejected", storeAndReadWeatherCache(nullList))

        val listWithNull = JSONObject(completeJson.toString()).apply {
            put("hourlyTimeIso", JSONArray(listOf("2026-03-08T00:00", "2026-03-08T01:00")))
            put("hourlyTemperatureCelsius", JSONArray(listOf(1.0, JSONObject.NULL)))
            put("hourlyWeatherCode", JSONArray(listOf(0, 0)))
            put("hourlyPrecipitationProbability", JSONArray(listOf(0, 0)))
            put("hourlyIsDay", JSONArray(listOf(1, 1)))
        }
        assertNull(
            "Cache with null inside a non-null Kotlin List must be rejected",
            storeAndReadWeatherCache(listWithNull),
        )

        val wrongElementType = JSONObject(completeJson.toString()).apply {
            put("hourlyWeatherCode", JSONArray(listOf("not-a-number")))
        }
        assertNull("Cache with wrong list element type must be rejected", storeAndReadWeatherCache(wrongElementType))

        val numberInStringList = JSONObject(completeJson.toString()).apply {
            put("hourlyTimeIso", JSONArray(listOf(123)))
        }
        assertNull(
            "Cache with a number where a string list is expected must be rejected",
            storeAndReadWeatherCache(numberInStringList),
        )

        MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_CACHE_ENTRY, "{not-json")
        assertNull("Malformed JSON must be rejected", WeatherHelper.getCachedWeatherEntry())
        MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_CACHE_ENTRY, "[]")
        assertNull("Non-object JSON must be rejected", WeatherHelper.getCachedWeatherEntry())

        val optionalJson = JSONObject(JsonUtil.toJson(weatherEntry(timezoneId = null)))
        assertFalse(optionalJson.has("timezoneId"))
        assertNotNull("Optional nullable fields may stay absent", storeAndReadWeatherCache(optionalJson))
    }

    @Test
    fun weatherForecastBuildHourlyItemsUsesEntryTimezoneInsteadOfDeviceTimezone() {
        val originalTz = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
            assertEquals("Asia/Tokyo", WeatherForecastActivity.resolveTimeZone("Asia/Tokyo").id)
            assertEquals("America/Los_Angeles", WeatherForecastActivity.resolveTimeZone("Invalid/NoSuchZone").id)

            // 2026-12-29T00:00Z = 2026-12-28T16:00 in LA, 2026-12-29T09:00 in Tokyo
            val nowUtc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.parse("2026-12-29T00:00:00Z")!!

            val hourlyTimes = listOf(
                "2026-12-28T15:00",
                "2026-12-28T16:00",
                "2026-12-29T08:00",
                "2026-12-29T09:00",
                "2026-12-29T10:00",
            )
            val hourlyTemps = listOf(6.0, 7.0, 18.0, 19.0, 20.0)
            val entry = WeatherHelper.WeatherCacheEntry(
                latitude = 35.68,
                longitude = 139.65,
                fetchedAtEpochMs = nowUtc.time,
                temperatureCelsius = 19.0,
                apparentTemperatureCelsius = 18.0,
                relativeHumidity = 50,
                dewPointCelsius = 8.0,
                weatherCode = 0,
                windSpeedKmh = 5.0,
                windDirectionDeg = 0,
                pressureMsl = 1013.0,
                visibilityMeters = 10000.0,
                cloudCoverPercent = 0,
                windGustsKmh = 8.0,
                isDay = true,
                hourlyTimeIso = hourlyTimes,
                hourlyTemperatureCelsius = hourlyTemps,
                hourlyWeatherCode = List(hourlyTimes.size) { 0 },
                hourlyPrecipitationProbability = List(hourlyTimes.size) { 0 },
                hourlyIsDay = List(hourlyTimes.size) { 1 },
                timezoneId = "Asia/Tokyo",
            )

            val controller = Robolectric.buildActivity(WeatherForecastActivity::class.java).setup()
            try {
                val items = controller.get().buildHourlyItems(entry, Date(nowUtc.time))
                assertTrue("Expected non-empty hourly items", items.isNotEmpty())
                assertTrue(items.first().isNow)
                assertEquals(
                    "Should match 2026-12-29T09:00 (19.0°C) in Asia/Tokyo rather than LA 16:00 (7.0°C)",
                    19.0,
                    items.first().tempCelsius,
                    0.0001,
                )
                assertEquals(
                    "formatTimeOfDay must use the entry timezone, not the device DST gap",
                    "02:30",
                    controller.get().formatTimeOfDay(
                        "2026-03-08T02:30",
                        TimeZone.getTimeZone("Asia/Tokyo"),
                    ),
                )
            } finally {
                controller.pause().stop().destroy()
            }
        } finally {
            TimeZone.setDefault(originalTz)
        }
    }

    @Test
    fun weatherForecastRendersSunriseSunsetAndDailyWithEntryTimezoneUnderDeviceDstGap() {
        val originalTz = TimeZone.getDefault()
        try {
            // America/Los_Angeles skips 2026-03-08 02:00-03:00 (spring-forward DST gap)
            TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
            MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_USE_CELSIUS, "true")
            val entry = weatherEntry(
                timezoneId = "Asia/Tokyo",
                dailyDates = listOf("2026-03-08", "2026-03-09"),
                dailySunrise = listOf("2026-03-08T02:30"),
                dailySunset = listOf("2026-03-08T02:45"),
            )
            MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_CACHE_ENTRY, JsonUtil.toJson(entry))
            val controller = Robolectric.buildActivity(WeatherForecastActivity::class.java).setup()
            try {
                val activity = controller.get()
                val tokyo = TimeZone.getTimeZone("Asia/Tokyo")
                val deviceZone = TimeZone.getDefault()
                assertEquals("America/Los_Angeles", deviceZone.id)
                assertEquals("02:30", activity.formatTimeOfDay("2026-03-08T02:30", tokyo))
                assertEquals("02:45", activity.formatTimeOfDay("2026-03-08T02:45", tokyo))
                // Rendered detail rows must agree with the entry timezone; formatting the
                // gap-boundary time in the device zone rolls it past the skipped hour.
                assertEquals("02:30", detailValue(activity, R.string.weather_detail_sunrise))
                assertEquals("02:45", detailValue(activity, R.string.weather_detail_sunset))
                assertEquals(
                    "SDF formatting of the gap-boundary time in the device zone rolls past the skipped hour",
                    "2026-03-08 03:30",
                    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply {
                        timeZone = deviceZone
                    }.format(
                        SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US).apply {
                            timeZone = deviceZone
                        }.parse("2026-03-08T02:30")!!,
                    ),
                )
                assertEquals(
                    "entry-zone boundary date/time string",
                    "2026-03-08 02:30",
                    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply {
                        timeZone = tokyo
                    }.format(
                        SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US).apply {
                            timeZone = tokyo
                        }.parse("2026-03-08T02:30")!!,
                    ),
                )

                val daily = activity.buildDailyItems(entry)
                assertEquals(2, daily.size)
                val expectedMonday = SimpleDateFormat("EEE", Locale.getDefault()).apply {
                    timeZone = tokyo
                }.format(
                    SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                        timeZone = tokyo
                    }.parse("2026-03-09")!!,
                )
                assertEquals(expectedMonday, daily[1].weekdayLabel)

                val dailyAdapter = activity.findViewById<RecyclerView>(R.id.recyclerForecastDaily).adapter as WeatherDailyAdapter
                val dailyHolder = dailyAdapter.onCreateViewHolder(FrameLayout(activity), 0)
                dailyAdapter.onBindViewHolder(dailyHolder, 1)
                assertEquals(expectedMonday, dailyHolder.tvWeekday.text.toString())

                // A date-only DST-gap date (2026-03-08) keeps the same calendar weekday in
                // both zones, so lock the zone-scoped daily formatting to a boundary date
                // whose weekday genuinely differs between the device zone and entry zone:
                // Pacific/Kiritimati skipped 1994-12-31, so parsing that date in the device
                // zone yields Saturday whereas the entry timezone yields Sunday.
                val kiritimati = TimeZone.getTimeZone("Pacific/Kiritimati")
                val skippedDateEntry = weatherEntry(
                    timezoneId = "Pacific/Kiritimati",
                    dailyDates = listOf("1994-12-30", "1994-12-31"),
                )
                val expectedSundayInEntryZone = SimpleDateFormat("EEE", Locale.getDefault()).apply {
                    timeZone = kiritimati
                }.format(
                    SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                        timeZone = kiritimati
                    }.parse("1994-12-31")!!,
                )
                val expectedSaturdayInDeviceZone = SimpleDateFormat("EEE", Locale.getDefault()).apply {
                    timeZone = deviceZone
                }.format(
                    SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                        timeZone = deviceZone
                    }.parse("1994-12-31")!!,
                )
                assertNotEquals(
                    "Boundary date must have different weekdays in device and entry zones",
                    expectedSaturdayInDeviceZone,
                    expectedSundayInEntryZone,
                )
                val skippedDaily = activity.buildDailyItems(skippedDateEntry)
                assertEquals(2, skippedDaily.size)
                assertEquals(
                    "buildDailyItems must format the weekday in the entry timezone, not the device timezone",
                    expectedSundayInEntryZone,
                    skippedDaily[1].weekdayLabel,
                )
            } finally {
                controller.pause().stop().destroy()
            }
        } finally {
            TimeZone.setDefault(originalTz)
        }
    }

    @Test
    fun weatherForecastBuildDailyItemsUsesEntryTimezoneWeekdayInsteadOfSkippedDeviceDate() {
        val originalTz = TimeZone.getDefault()
        try {
            // Pacific/Apia skipped 2011-12-30 entirely; parsing that date in device timezone rolls to Dec 31 (Sat)
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Apia"))
            MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_USE_CELSIUS, "true")
            val entry = weatherEntry(
                timezoneId = "Asia/Tokyo",
                dailyDates = listOf("2011-12-29", "2011-12-30", "2011-12-31"),
                dailySunrise = listOf("2011-12-30T07:00"),
                dailySunset = listOf("2011-12-30T17:00"),
            )
            val tokyo = TimeZone.getTimeZone("Asia/Tokyo")
            val expectedFriday = SimpleDateFormat("EEE", Locale.getDefault()).apply {
                timeZone = tokyo
            }.format(
                SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                    timeZone = tokyo
                }.parse("2011-12-30")!!,
            )
            MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_CACHE_ENTRY, JsonUtil.toJson(entry))
            val controller = Robolectric.buildActivity(WeatherForecastActivity::class.java).setup()
            try {
                val activity = controller.get()
                val daily = activity.buildDailyItems(entry)
                assertEquals(3, daily.size)
                assertEquals(
                    "Weekday must be computed in the entry timezone, not the skipped device date",
                    expectedFriday,
                    daily[1].weekdayLabel,
                )

                val dailyAdapter = activity.findViewById<RecyclerView>(R.id.recyclerForecastDaily).adapter as WeatherDailyAdapter
                val dailyHolder = dailyAdapter.onCreateViewHolder(FrameLayout(activity), 0)
                dailyAdapter.onBindViewHolder(dailyHolder, 1)
                assertEquals(expectedFriday, dailyHolder.tvWeekday.text.toString())
            } finally {
                controller.pause().stop().destroy()
            }
        } finally {
            TimeZone.setDefault(originalTz)
        }
    }

    @Test
    fun homeSettingsPersistsTrimmedCustomWeatherLocationWithoutOverwriting() {
        MmkvManager.encodeSettings(AppConfig.PREF_SEARCH_BAR_CHIP, SearchBarChipMode.TOTAL_TRAFFIC)
        val controller = Robolectric.buildActivity(HomeSettingsActivity::class.java).setup()
        try {
            val fragment = controller.get().supportFragmentManager
                .findFragmentById(R.id.settings_container) as HomeSettingsActivity.HomeSettingsFragment
            val pref = fragment.findPreference<EditTextPreference>(AppConfig.PREF_WEATHER_CUSTOM_LOCATION)
            assertNotNull("Custom location preference must exist", pref)
            val listener = pref!!.onPreferenceChangeListener
            assertNotNull("Custom location change listener must exist", listener)

            val shouldPersistRaw = listener!!.onPreferenceChange(pref, "  Tokyo, Japan  ")
            assertFalse("Listener must return false so EditTextPreference does not persist untrimmed value", shouldPersistRaw)
            assertEquals("Tokyo, Japan", MmkvManager.decodeSettingsString(AppConfig.PREF_WEATHER_CUSTOM_LOCATION))
            assertEquals("Tokyo, Japan", pref.text)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun snowflakesViewDoesNotStartAnimationWhenVisibleWhileDetached() {
        val view = SnowflakesView(context)
        assertFalse("Freshly created SnowflakesView must be detached", view.isAttachedToWindow)

        // Visibility transitions while detached must never start the animation thread, even when a
        // prior visibility callback is dispatched for a detached view.
        view.visibility = View.GONE
        view.visibility = View.VISIBLE
        assertFalse(
            "Detached SnowflakesView must not start its animation thread after visibility changes",
            hasSnowflakesAnimationThread(),
        )

        // Attach the view to a real activity window so isAttachedToWindow becomes true.
        val controller = Robolectric.buildActivity(android.app.Activity::class.java).setup()
        try {
            val activity = controller.get()
            val host = android.widget.FrameLayout(activity)
            activity.setContentView(host)
            host.addView(view)
            view.visibility = View.VISIBLE
            awaitCondition(3000) { hasSnowflakesAnimationThread() }
            assertTrue("Attached SnowflakesView must start its animation thread", hasSnowflakesAnimationThread())

            host.removeView(view)
            awaitCondition(3000) { !hasSnowflakesAnimationThread() }
            assertFalse("Detaching SnowflakesView must stop its animation thread", hasSnowflakesAnimationThread())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun hasSnowflakesAnimationThread(): Boolean =
        Thread.getAllStackTraces().keys.any { it.isAlive && it.name == "SnowflakesAnimation" }

    private fun awaitCondition(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !condition()) {
            Thread.sleep(10)
        }
    }

    private fun <T : Preference> openDialogPreference(
        preferenceFactory: (Context) -> T,
    ): AlertDialog {
        val controller = Robolectric.buildActivity(SliderDialogHostActivity::class.java).setup()
        controller.get().setTheme(R.style.AppThemeBase)
        val preference = preferenceFactory(controller.get())
        ShadowDialog.reset()
        preference.performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowDialog.getLatestDialog() as? AlertDialog
        assertNotNull("Expected an AlertDialog to be shown", dialog)
        return dialog!!
    }

    private fun collectSliders(view: View): List<Slider> {
        val result = mutableListOf<Slider>()
        if (view is Slider) result += view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) result += collectSliders(view.getChildAt(i))
        }
        return result
    }

    private fun renderSliders(sliders: List<Slider>) {
        sliders.forEach { slider ->
            slider.measure(
                View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            slider.layout(0, 0, slider.measuredWidth, slider.measuredHeight)
            slider.draw(Canvas(Bitmap.createBitmap(720, 120, Bitmap.Config.ARGB_8888)))
        }
    }

    private fun clickPositive(dialog: AlertDialog) {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private data class SliderBounds(val min: Float, val max: Float, val step: Float)

    private data class SliderDialogCase(
        val label: String,
        val factory: (Context) -> Preference,
        val bounds: List<SliderBounds>,
        val persistedKeys: List<String>,
        val expectedPersisted: List<Float>,
    )

    private fun floatBounds(spec: UiPrefSpecs.FloatSliderSpec): SliderBounds =
        SliderBounds(spec.min, spec.max, spec.step)

    private fun intBounds(spec: UiPrefSpecs.IntSliderSpec): SliderBounds =
        SliderBounds(spec.min.toFloat(), spec.max.toFloat(), spec.step.toFloat())

    private fun assertSlidersMatchSpecs(
        sliders: List<Slider>,
        specs: List<SliderBounds>,
        label: String,
    ) {
        assertEquals("$label slider count", specs.size, sliders.size)
        sliders.forEachIndexed { index, slider ->
            val spec = specs[index]
            assertEquals("$label slider[$index] valueFrom", spec.min, slider.valueFrom, 0f)
            assertEquals("$label slider[$index] valueTo", spec.max, slider.valueTo, 0f)
            assertEquals("$label slider[$index] stepSize", spec.step, slider.stepSize, 0f)
            assertTrue(
                "$label slider[$index] value=${slider.value} out of [${spec.min}, ${spec.max}]",
                slider.value in spec.min..spec.max,
            )
            assertTrue(
                "$label slider[$index] value=${slider.value} must land on step ${slider.stepSize}",
                valueLandsOnTick(slider.value, slider.valueFrom, slider.valueTo, slider.stepSize),
            )
        }
        renderSliders(sliders)
    }

    private fun seedOffStepSliderValues() {
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_SIZE, 1.234f)
        MmkvManager.encodeSettings(AppConfig.PREF_BLUR_RADIUS, 500)
        MmkvManager.encodeSettings(AppConfig.PREF_BLUR_ROUNDS, -5)
        MmkvManager.encodeSettings(AppConfig.PREF_BLUR_BOTTOM_RADIUS, 99.3f)
        MmkvManager.encodeSettings(AppConfig.PREF_BLUR_BOTTOM_ALPHA, 250)
        MmkvManager.encodeSettings(AppConfig.PREF_HOME_BANNER_HEIGHT, 173)
        MmkvManager.encodeSettings(AppConfig.PREF_HEADER_TOP_ROW_PADDING, -57)
        MmkvManager.encodeSettings(AppConfig.PREF_SHEET_BANNER_DIM, -4)
        MmkvManager.encodeSettings(AppConfig.PREF_SELECTED_BANNER_DIM, 93)
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_DPI, 1)
        MmkvManager.encodeSettings(AppConfig.PREF_SNOWFLAKES_SPEED, 99f)
        MmkvManager.encodeSettings(AppConfig.PREF_SNOWFLAKES_COUNT, -5)
        MmkvManager.encodeSettings(AppConfig.PREF_SNOWFLAKES_SIZE, 3.33f)
        MmkvManager.encodeSettings(AppConfig.PREF_SNOWFLAKES_OPACITY, 0.12f)
        MmkvManager.encodeSettings(AppConfig.PREF_SNOWFLAKES_WIND, 9f)
        MmkvManager.encodeSettings(AppConfig.PREF_SNOWFLAKES_LIFE, 99f)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_FRAME_DELAY, 10.3f)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_LINE_LENGTH, -12f)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_LINE_THICKNESS, 8.2f)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_RADIUS_MAX, 99f)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_RADIUS_MIN, 99f)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_DENSITY, 12f)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_SPEED_FACTOR, 9.9f)
        MmkvManager.encodeSettings(AppConfig.PREF_BANNER_CHARACTER_WIDTH, 220.5f)
        MmkvManager.encodeSettings(AppConfig.PREF_BANNER_CHARACTER_HEIGHT, 999f)
        MmkvManager.encodeSettings(AppConfig.PREF_BANNER_CHARACTER_MARGIN_TOP, -200.4f)
        MmkvManager.encodeSettings(AppConfig.PREF_BANNER_CHARACTER_MARGIN_BOTTOM, 14.6f)
        MmkvManager.encodeSettings(AppConfig.PREF_BANNER_CHARACTER_MARGIN_END, -255.2f)
    }

    private fun sliderDialogCases(): List<SliderDialogCase> {
        val systemDpi = Resources.getSystem().displayMetrics.densityDpi
        val minDpi = (systemDpi * 0.75f).roundToInt().coerceAtLeast(1)
        return listOf(
            SliderDialogCase(
                label = "Dpi",
                factory = { ctx: Context -> DpiSliderDialog(ctx) as Preference },
                bounds = listOf(floatBounds(UiPrefSpecs.DPI_PERCENT)),
                persistedKeys = listOf(AppConfig.PREF_CUSTOM_DPI),
                // Seed PREF_CUSTOM_DPI=1 -> 75% slider -> minDpi persisted.
                expectedPersisted = listOf(minDpi.toFloat()),
            ),
            SliderDialogCase(
                label = "FontSize",
                factory = { ctx: Context -> FontSizeSliderDialog(ctx) as Preference },
                bounds = listOf(floatBounds(UiPrefSpecs.FONT_SIZE)),
                persistedKeys = listOf(AppConfig.PREF_APP_FONT_SIZE),
                // Seed 1.234 snapped to 0.50 + 15 * 0.05.
                expectedPersisted = listOf(1.25f),
            ),
            SliderDialogCase(
                label = "BlurIntensity",
                factory = { ctx: Context -> BlurIntensityDialog(ctx) as Preference },
                bounds = listOf(intBounds(UiPrefSpecs.BLUR_RADIUS), intBounds(UiPrefSpecs.BLUR_ROUNDS)),
                persistedKeys = listOf(AppConfig.PREF_BLUR_RADIUS, AppConfig.PREF_BLUR_ROUNDS),
                expectedPersisted = listOf(100f, 1f),
            ),
            SliderDialogCase(
                label = "BlurBottomIntensity",
                factory = { ctx: Context -> BlurBottomIntensityDialog(ctx) as Preference },
                bounds = listOf(
                    floatBounds(UiPrefSpecs.BLUR_BOTTOM_RADIUS),
                    intBounds(UiPrefSpecs.BLUR_BOTTOM_ALPHA),
                ),
                persistedKeys = listOf(AppConfig.PREF_BLUR_BOTTOM_RADIUS, AppConfig.PREF_BLUR_BOTTOM_ALPHA),
                // Seed radius 99.3 clamped to max 25 (and sits on the 0.5 tick); alpha 250 -> 100.
                expectedPersisted = listOf(25f, 100f),
            ),
            SliderDialogCase(
                label = "BannerCharacterLayout",
                factory = { ctx: Context -> BannerCharacterLayoutDialog(ctx) as Preference },
                bounds = listOf(
                    floatBounds(UiPrefSpecs.BANNER_CHARACTER_WIDTH),
                    floatBounds(UiPrefSpecs.BANNER_CHARACTER_HEIGHT),
                    floatBounds(UiPrefSpecs.BANNER_CHARACTER_MARGIN_TOP),
                    floatBounds(UiPrefSpecs.BANNER_CHARACTER_MARGIN_BOTTOM),
                    floatBounds(UiPrefSpecs.BANNER_CHARACTER_MARGIN_END),
                ),
                persistedKeys = listOf(
                    AppConfig.PREF_BANNER_CHARACTER_WIDTH,
                    AppConfig.PREF_BANNER_CHARACTER_HEIGHT,
                    AppConfig.PREF_BANNER_CHARACTER_MARGIN_TOP,
                    AppConfig.PREF_BANNER_CHARACTER_MARGIN_BOTTOM,
                    AppConfig.PREF_BANNER_CHARACTER_MARGIN_END,
                ),
                // 220.5 -> 221, 999 -> 400, -200.4 -> -150, 14.6 -> 15, -255.2 -> -250.
                expectedPersisted = listOf(221f, 400f, -150f, 15f, -250f),
            ),
            SliderDialogCase(
                label = "BannerHeight",
                factory = { ctx: Context -> BannerHeightSliderDialog(ctx) as Preference },
                bounds = listOf(intBounds(UiPrefSpecs.HOME_BANNER_HEIGHT)),
                persistedKeys = listOf(AppConfig.PREF_HOME_BANNER_HEIGHT),
                // 173 on 5 step from 150 -> 175.
                expectedPersisted = listOf(175f),
            ),
            SliderDialogCase(
                label = "HeaderTopRowPadding",
                factory = { ctx: Context -> HeaderTopRowPaddingDialog(ctx) as Preference },
                bounds = listOf(intBounds(UiPrefSpecs.HEADER_TOP_ROW_PADDING)),
                persistedKeys = listOf(AppConfig.PREF_HEADER_TOP_ROW_PADDING),
                expectedPersisted = listOf(0f),
            ),
            SliderDialogCase(
                label = "SelectedBannerDim",
                factory = { ctx: Context -> SelectedBannerDimSliderDialog(ctx) as Preference },
                bounds = listOf(intBounds(UiPrefSpecs.SELECTED_BANNER_DIM)),
                persistedKeys = listOf(AppConfig.PREF_SELECTED_BANNER_DIM),
                // 93 clamped/snapped to max tick 90.
                expectedPersisted = listOf(90f),
            ),
            SliderDialogCase(
                label = "SheetBannerDim",
                factory = { ctx: Context -> SheetBannerDimSliderDialog(ctx) as Preference },
                bounds = listOf(intBounds(UiPrefSpecs.SHEET_BANNER_DIM)),
                persistedKeys = listOf(AppConfig.PREF_SHEET_BANNER_DIM),
                expectedPersisted = listOf(0f),
            ),
            SliderDialogCase(
                label = "Particles",
                factory = { ctx: Context -> ParticlesSettingsDialog(ctx) as Preference },
                bounds = listOf(
                    floatBounds(UiPrefSpecs.PARTICLES_FRAME_DELAY),
                    floatBounds(UiPrefSpecs.PARTICLES_LINE_LENGTH),
                    floatBounds(UiPrefSpecs.PARTICLES_LINE_THICKNESS),
                    floatBounds(UiPrefSpecs.PARTICLES_RADIUS_MAX),
                    floatBounds(UiPrefSpecs.PARTICLES_RADIUS_MIN),
                    floatBounds(UiPrefSpecs.PARTICLES_DENSITY),
                    floatBounds(UiPrefSpecs.PARTICLES_SPEED_FACTOR),
                ),
                persistedKeys = listOf(
                    AppConfig.PREF_PARTICLES_FRAME_DELAY,
                    AppConfig.PREF_PARTICLES_LINE_LENGTH,
                    AppConfig.PREF_PARTICLES_LINE_THICKNESS,
                    AppConfig.PREF_PARTICLES_RADIUS_MAX,
                    AppConfig.PREF_PARTICLES_RADIUS_MIN,
                    AppConfig.PREF_PARTICLES_DENSITY,
                    AppConfig.PREF_PARTICLES_SPEED_FACTOR,
                ),
                // 10.3 -> 10, -12 -> 20, 8.2 -> 8, 99 -> 20, 99 -> 10, 12 -> 10, 9.9 -> 3.
                expectedPersisted = listOf(10f, 20f, 8f, 20f, 10f, 10f, 3f),
            ),
            SliderDialogCase(
                label = "Snowflakes",
                factory = { ctx: Context -> SnowflakesSettingsDialog(ctx) as Preference },
                bounds = listOf(
                    floatBounds(UiPrefSpecs.SNOWFLAKES_SPEED),
                    intBounds(UiPrefSpecs.SNOWFLAKES_COUNT),
                    floatBounds(UiPrefSpecs.SNOWFLAKES_SIZE),
                    floatBounds(UiPrefSpecs.SNOWFLAKES_OPACITY),
                    floatBounds(UiPrefSpecs.SNOWFLAKES_LIFE),
                    floatBounds(UiPrefSpecs.SNOWFLAKES_WIND),
                ),
                persistedKeys = listOf(
                    AppConfig.PREF_SNOWFLAKES_SPEED,
                    AppConfig.PREF_SNOWFLAKES_COUNT,
                    AppConfig.PREF_SNOWFLAKES_SIZE,
                    AppConfig.PREF_SNOWFLAKES_OPACITY,
                    AppConfig.PREF_SNOWFLAKES_LIFE,
                    AppConfig.PREF_SNOWFLAKES_WIND,
                ),
                // 99 -> 3, -5 -> 10, 3.33 -> 2.0, 0.12 -> 0.10, 99 -> 30, 9 -> 3.
                expectedPersisted = listOf(3f, 10f, 2f, 0.10f, 30f, 3f),
            ),
        )
    }

    private fun readPersistedValue(key: String): Float = when {
        key == AppConfig.PREF_CUSTOM_DPI || UiPrefSpecs.intSpec(key) != null ->
            MmkvManager.decodeSettingsInt(key, Int.MIN_VALUE).toFloat()
        else -> MmkvManager.decodeSettingsFloat(key, Float.NaN)
    }

    private fun openAllSliderDialogsAndAssertNoCrash(assertPersisted: Boolean) {
        val entries = sliderDialogCases()
        entries.forEach { case ->
            val dialog = openDialogPreference(case.factory)
            val sliders = collectSliders(dialog.window!!.decorView)
            assertSlidersMatchSpecs(sliders, case.bounds, case.label)
            if (assertPersisted) {
                clickPositive(dialog)
                assertEquals("${case.label} persisted slider count", case.bounds.size, case.persistedKeys.size)
                assertEquals("${case.label} expected count", case.bounds.size, case.expectedPersisted.size)
                case.persistedKeys.forEachIndexed { index, key ->
                    val actual = readPersistedValue(key)
                    assertEquals(
                        "${case.label} persisted $key must equal snapped seed tick",
                        case.expectedPersisted[index],
                        actual,
                        0f,
                    )
                }
            }
            dialog.dismiss()
        }
    }

    private fun scenarioAllSliderDialogs() {
        seedOffStepSliderValues()
        openAllSliderDialogsAndAssertNoCrash(assertPersisted = true)
        val font = MmkvManager.decodeSettingsFloat(AppConfig.PREF_APP_FONT_SIZE, Float.NaN)
        val height = MmkvManager.decodeSettingsInt(AppConfig.PREF_HOME_BANNER_HEIGHT, -1)
        assertTrue(
            "Font scale must be stored on tick",
            valueLandsOnTick(font, UiPrefSpecs.FONT_SIZE.min, UiPrefSpecs.FONT_SIZE.max, UiPrefSpecs.FONT_SIZE.step),
        )
        assertTrue(
            "Banner height must be stored on tick",
            valueLandsOnTick(
                height.toFloat(),
                UiPrefSpecs.HOME_BANNER_HEIGHT.min.toFloat(),
                UiPrefSpecs.HOME_BANNER_HEIGHT.max.toFloat(),
                UiPrefSpecs.HOME_BANNER_HEIGHT.step.toFloat(),
            ),
        )
    }

    private fun scenarioParticlesRadiusNormalization() {
        // Seed a normal, on-tick inverted pair (radiusMin=10 > radiusMax=4). Both values are
        // valid slider ticks, so the dialog must preserve them on open and normalize on save
        // through normalizeParticleRadii rather than clamping either value away.
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_RADIUS_MIN, 10f)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_RADIUS_MAX, 4f)
        val dialog = openDialogPreference { ctx: Context -> ParticlesSettingsDialog(ctx) }
        val sliders = collectSliders(dialog.window!!.decorView)
        val radiusMinSlider = dialog.window!!.decorView.findViewById<Slider>(R.id.slider_radius_min)
        val radiusMaxSlider = dialog.window!!.decorView.findViewById<Slider>(R.id.slider_radius_max)
        assertEquals("Opened radiusMin slider must preserve seeded tick 10", 10f, radiusMinSlider.value, 0f)
        assertEquals("Opened radiusMax slider must preserve seeded tick 4", 4f, radiusMaxSlider.value, 0f)
        assertTrue(
            "Seeded sliders must start inverted so save-time normalization is exercised",
            radiusMinSlider.value > radiusMaxSlider.value,
        )
        renderSliders(sliders)
        clickPositive(dialog)
        dialog.dismiss()
        val savedMin = MmkvManager.decodeSettingsFloat(AppConfig.PREF_PARTICLES_RADIUS_MIN, Float.NaN)
        val savedMax = MmkvManager.decodeSettingsFloat(AppConfig.PREF_PARTICLES_RADIUS_MAX, Float.NaN)
        assertTrue("Saved radiusMin=$savedMin must be <= radiusMax=$savedMax", savedMin <= savedMax)
        assertEquals("Inverted radiusMin must normalize down to radiusMax", 4f, savedMin, 0f)
        assertEquals("Inverted radiusMax must be kept", 4f, savedMax, 0f)
        // Now force the sliders into an inverted state (min 10 > max 4) and save.
        val secondDialog = openDialogPreference { ctx: Context -> ParticlesSettingsDialog(ctx) }
        val minSlider = secondDialog.window!!.decorView.findViewById<Slider>(R.id.slider_radius_min)
        val maxSlider = secondDialog.window!!.decorView.findViewById<Slider>(R.id.slider_radius_max)
        minSlider.value = 10f
        maxSlider.value = 4f
        clickPositive(secondDialog)
        secondDialog.dismiss()
        val invertedMin = MmkvManager.decodeSettingsFloat(AppConfig.PREF_PARTICLES_RADIUS_MIN, Float.NaN)
        val invertedMax = MmkvManager.decodeSettingsFloat(AppConfig.PREF_PARTICLES_RADIUS_MAX, Float.NaN)
        assertTrue("Saved min=$invertedMin must be <= max=$invertedMax", invertedMin <= invertedMax)
        assertEquals(4f, invertedMax, 0f)
        assertEquals(4f, invertedMin, 0f)
    }

    private fun scenarioBaseActivityAndDpiSpecs() {
        val systemDpi = Resources.getSystem().displayMetrics.densityDpi
        val expectedMin = (systemDpi * 0.75f).roundToInt().coerceAtLeast(1)
        val expectedMax = (systemDpi * 1.25f).roundToInt().coerceAtLeast(expectedMin)
        assertEquals(expectedMin, UiPrefSpecs.clampCustomDpi(1, systemDpi))
        assertEquals(expectedMax, UiPrefSpecs.clampCustomDpi(99999, systemDpi))
        assertEquals(0, UiPrefSpecs.clampCustomDpi(-5, systemDpi))
        assertEquals(UiPrefSpecs.FALLBACK_CUSTOM_DPI_MIN, UiPrefSpecs.clampCustomDpi(1, 0))
        assertEquals(UiPrefSpecs.FONT_SIZE.max, UiPrefSpecs.clampFontScale(10000f), 0.0001f)
        assertEquals(UiPrefSpecs.FONT_SIZE.min, UiPrefSpecs.clampFontScale(0.01f), 0.0001f)
        assertEquals(UiPrefSpecs.FONT_SIZE.default, UiPrefSpecs.clampFontScale(Float.NaN), 0.0001f)
        assertEquals(UiPrefSpecs.FONT_SIZE.default, UiPrefSpecs.clampFontScale(Float.POSITIVE_INFINITY), 0.0001f)
        assertEquals(UiPrefSpecs.DPI_PERCENT.min, UiPrefSpecs.customDpiToPercent(1, systemDpi), 0f)
        assertEquals(UiPrefSpecs.DPI_PERCENT.default, UiPrefSpecs.customDpiToPercent(0, 0), 0f)
        assertEquals(0, UiPrefSpecs.percentToCustomDpi(100f, 0))
        assertTrue(
            UiPrefSpecs.percentToCustomDpi(125f, 0) in
                UiPrefSpecs.FALLBACK_CUSTOM_DPI_MIN..UiPrefSpecs.FALLBACK_CUSTOM_DPI_MAX
        )
        // Real BaseActivity.attachBaseContext/applyOverrideConfiguration path with extreme
        // stored values: the applied Configuration must carry the clamped/snapped DPI and font.
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_DPI, 1)
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_SIZE, 10000f)
        val highFontActivity = TestClampedBaseActivity()
        highFontActivity.attachForTest(context)
        assertEquals(expectedMin, highFontActivity.baseContext.resources.configuration.densityDpi)
        assertEquals(
            UiPrefSpecs.FONT_SIZE.max,
            highFontActivity.baseContext.resources.configuration.fontScale,
            0.0001f,
        )
        val highOverride = Configuration()
        highFontActivity.applyOverrideConfiguration(highOverride)
        assertEquals(expectedMin, highOverride.densityDpi)
        assertEquals(UiPrefSpecs.FONT_SIZE.max, highOverride.fontScale, 0.0001f)

        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_DPI, 99999)
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_SIZE, 0.01f)
        val lowFontActivity = TestClampedBaseActivity()
        lowFontActivity.attachForTest(context)
        assertEquals(expectedMax, lowFontActivity.baseContext.resources.configuration.densityDpi)
        assertEquals(
            UiPrefSpecs.FONT_SIZE.min,
            lowFontActivity.baseContext.resources.configuration.fontScale,
            0.0001f,
        )
        val lowOverride = Configuration()
        lowFontActivity.applyOverrideConfiguration(lowOverride)
        assertEquals(expectedMax, lowOverride.densityDpi)
        assertEquals(UiPrefSpecs.FONT_SIZE.min, lowOverride.fontScale, 0.0001f)

        // Off-step font scale must land on the spec tick before being written into the Configuration.
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_DPI, 0)
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_SIZE, 1.234f)
        val offStepFontActivity = TestClampedBaseActivity()
        offStepFontActivity.attachForTest(context)
        assertEquals(1.25f, offStepFontActivity.baseContext.resources.configuration.fontScale, 0.0001f)

        val controller = Robolectric.buildActivity(TestClampedBaseActivity::class.java).setup()
        controller.pause().stop().destroy()
    }

    private fun scenarioSnowflakesLifeRange() {
        val view = SnowflakesView(context)
        view.configure(
            speed = UiPrefSpecs.SNOWFLAKES_SPEED.min,
            count = UiPrefSpecs.SNOWFLAKES_COUNT.min,
            size = UiPrefSpecs.SNOWFLAKES_SIZE.min,
            opacity = UiPrefSpecs.SNOWFLAKES_OPACITY.min,
            wind = UiPrefSpecs.SNOWFLAKES_WIND.min,
            life = UiPrefSpecs.SNOWFLAKES_LIFE.max,
        )
        assertEquals(UiPrefSpecs.SNOWFLAKES_LIFE.max, view.currentLifeMultiplier(), 0f)
        view.configure(
            speed = 999f,
            count = 999,
            size = 999f,
            opacity = 999f,
            wind = 999f,
            life = 999f,
        )
        assertEquals(UiPrefSpecs.SNOWFLAKES_LIFE.max, view.currentLifeMultiplier(), 0f)
    }

    private fun scenarioThemeImportSharedSpecs() {
        val systemDpi = Resources.getSystem().displayMetrics.densityDpi
        val expectedMaxDpi = (systemDpi * 1.25f).roundToInt().coerceAtLeast(
            (systemDpi * 0.75f).roundToInt().coerceAtLeast(1)
        )
        val settings = JSONObject().apply {
            // Every slider-backed key carries a crafted off-step and/or out-of-range value.
            put(AppConfig.PREF_CUSTOM_DPI, JSONObject().put("type", "int").put("value", 99999))
            put(AppConfig.PREF_BLUR_RADIUS, JSONObject().put("type", "int").put("value", 500))
            put(AppConfig.PREF_BLUR_ROUNDS, JSONObject().put("type", "int").put("value", -5))
            put(AppConfig.PREF_BLUR_BOTTOM_RADIUS, JSONObject().put("type", "float").put("value", 99.3))
            put(AppConfig.PREF_BLUR_BOTTOM_ALPHA, JSONObject().put("type", "int").put("value", 250))
            put(AppConfig.PREF_HOME_BANNER_HEIGHT, JSONObject().put("type", "int").put("value", 173))
            put(AppConfig.PREF_HEADER_TOP_ROW_PADDING, JSONObject().put("type", "int").put("value", -57))
            put(AppConfig.PREF_SHEET_BANNER_DIM, JSONObject().put("type", "int").put("value", 53))
            put(AppConfig.PREF_SELECTED_BANNER_DIM, JSONObject().put("type", "int").put("value", 93))
            put(AppConfig.PREF_SNOWFLAKES_SPEED, JSONObject().put("type", "float").put("value", 99.0))
            put(AppConfig.PREF_SNOWFLAKES_COUNT, JSONObject().put("type", "int").put("value", 500))
            put(AppConfig.PREF_SNOWFLAKES_SIZE, JSONObject().put("type", "float").put("value", 3.33))
            put(AppConfig.PREF_SNOWFLAKES_OPACITY, JSONObject().put("type", "float").put("value", 0.12))
            put(AppConfig.PREF_SNOWFLAKES_WIND, JSONObject().put("type", "float").put("value", 9.0))
            put(AppConfig.PREF_SNOWFLAKES_LIFE, JSONObject().put("type", "float").put("value", 99.0))
            put(AppConfig.PREF_PARTICLES_FRAME_DELAY, JSONObject().put("type", "float").put("value", 14.6))
            put(AppConfig.PREF_PARTICLES_LINE_LENGTH, JSONObject().put("type", "float").put("value", -12.0))
            put(AppConfig.PREF_PARTICLES_LINE_THICKNESS, JSONObject().put("type", "float").put("value", 8.2))
            put(AppConfig.PREF_PARTICLES_RADIUS_MAX, JSONObject().put("type", "float").put("value", 4.2))
            put(AppConfig.PREF_PARTICLES_RADIUS_MIN, JSONObject().put("type", "float").put("value", 7.3))
            put(AppConfig.PREF_PARTICLES_DENSITY, JSONObject().put("type", "float").put("value", 12.0))
            put(AppConfig.PREF_PARTICLES_SPEED_FACTOR, JSONObject().put("type", "float").put("value", 9.9))
            put(AppConfig.PREF_APP_FONT_SIZE, JSONObject().put("type", "float").put("value", 1.234))
            put(AppConfig.PREF_BANNER_CHARACTER_WIDTH, JSONObject().put("type", "float").put("value", 220.5))
            put(AppConfig.PREF_BANNER_CHARACTER_HEIGHT, JSONObject().put("type", "float").put("value", 999.0))
            put(AppConfig.PREF_BANNER_CHARACTER_MARGIN_TOP, JSONObject().put("type", "float").put("value", -200.4))
            put(AppConfig.PREF_BANNER_CHARACTER_MARGIN_BOTTOM, JSONObject().put("type", "float").put("value", 14.6))
            put(AppConfig.PREF_BANNER_CHARACTER_MARGIN_END, JSONObject().put("type", "float").put("value", -255.2))
        }
        val doc = JSONObject()
            .put("format", "mikuray-ui-theme")
            .put("version", 1)
            .put("settings", settings)
            .put("assets", JSONArray())
        assertTrue(
            ThemeShareManager.importFrom(context, registerTheme("shared-specs-offstep.mikutheme", doc)) is
                ThemeShareManager.ImportResult.Success
        )
        assertEquals(
            "Imported custom DPI must clamp to the UiPrefSpecs upper bound",
            expectedMaxDpi,
            MmkvManager.decodeSettingsInt(AppConfig.PREF_CUSTOM_DPI, Int.MIN_VALUE),
        )
        UiPrefSpecs.INT_SLIDER_SPECS.forEach { spec ->
            val actual = MmkvManager.decodeSettingsInt(spec.key, Int.MIN_VALUE)
            assertTrue(
                "Imported int slider ${spec.key}=$actual must lie in [${spec.min}, ${spec.max}]",
                actual in spec.min..spec.max,
            )
            assertTrue(
                "Imported int slider ${spec.key}=$actual must land on tick ${spec.step}",
                valueLandsOnTick(
                    actual.toFloat(),
                    spec.min.toFloat(),
                    spec.max.toFloat(),
                    spec.step.toFloat(),
                ),
            )
            assertEquals(
                "Imported int slider ${spec.key} must equal the UiPrefSpecs snapped tick",
                spec.clamp(actual),
                actual,
            )
        }
        UiPrefSpecs.FLOAT_SLIDER_SPECS.forEach { spec ->
            // PREF_CUSTOM_DPI is stored as an integer percentage-derived DPI, covered above.
            if (spec.key == AppConfig.PREF_CUSTOM_DPI) return@forEach
            val actual = MmkvManager.decodeSettingsFloat(spec.key, Float.NaN)
            assertFalse("Imported float slider ${spec.key} must be finite", actual.isNaN())
            assertTrue(
                "Imported float slider ${spec.key}=$actual must lie in [${spec.min}, ${spec.max}]",
                actual in spec.min..spec.max,
            )
            assertTrue(
                "Imported float slider ${spec.key}=$actual must land on tick ${spec.step}",
                valueLandsOnTick(actual, spec.min, spec.max, spec.step),
            )
            assertEquals(
                "Imported float slider ${spec.key} must equal the UiPrefSpecs snapped tick",
                spec.clamp(actual),
                actual,
                0f,
            )
        }
        // Exact snapped values for the strongest off-step / out-of-range seeds.
        assertEquals(0.10f, MmkvManager.decodeSettingsFloat(AppConfig.PREF_SNOWFLAKES_OPACITY, -1f), 0f)
        assertEquals(15f, MmkvManager.decodeSettingsFloat(AppConfig.PREF_PARTICLES_FRAME_DELAY, -1f), 0f)
        assertEquals(15f, MmkvManager.decodeSettingsFloat(AppConfig.PREF_BANNER_CHARACTER_MARGIN_BOTTOM, -1f), 0f)
        assertEquals(10f, MmkvManager.decodeSettingsFloat(AppConfig.PREF_PARTICLES_DENSITY, -1f), 0f)
        assertEquals(1.25f, MmkvManager.decodeSettingsFloat(AppConfig.PREF_APP_FONT_SIZE, -1f), 0f)
        // Particle radii stay ordered after normalization.
        val radiusMin = MmkvManager.decodeSettingsFloat(AppConfig.PREF_PARTICLES_RADIUS_MIN, Float.NaN)
        val radiusMax = MmkvManager.decodeSettingsFloat(AppConfig.PREF_PARTICLES_RADIUS_MAX, Float.NaN)
        assertTrue("Imported radiusMin=$radiusMin must be <= radiusMax=$radiusMax", radiusMin <= radiusMax)
        assertEquals(4f, radiusMin, 0f)
        assertEquals(4f, radiusMax, 0f)
    }

    @Test
    fun sliderDialogScenariosPassAgainstSharedSpecs() {
        val scenarios = listOf<Pair<String, () -> Unit>>(
            "all slider dialogs inflate off-step values and persist on tick" to ::scenarioAllSliderDialogs,
            "particles dialog normalizes inverted radius bounds on save" to ::scenarioParticlesRadiusNormalization,
            "base activity clamps custom dpi and font scale safely" to ::scenarioBaseActivityAndDpiSpecs,
            "snowflakes configure accepts full life range" to ::scenarioSnowflakesLifeRange,
            "theme import sanitizes slider values through shared specs" to ::scenarioThemeImportSharedSpecs,
        )
        scenarios.forEach { (name, scenario) ->
            UiFeedbackShadowMmkv.reset()
            ShadowDialog.reset()
            try {
                scenario()
            } catch (t: Throwable) {
                throw AssertionError("Scenario failed: $name", t)
            }
        }
    }

    @Test
    fun qrCodeExportPrunesOnlyFilesOlderThanOneHour() {
        val shareDir = File(context.cacheDir, "shared_qr").apply { mkdirs() }
        val now = System.currentTimeMillis()
        val stale = File(shareDir, "stale.png").apply {
            writeBytes(byteArrayOf(1, 2, 3))
            setLastModified(now - QrCodeExportDialog.SHARE_FILE_RETENTION_MS - 10_000L)
        }
        val recent = File(shareDir, "recent.png").apply {
            writeBytes(byteArrayOf(4, 5, 6))
            setLastModified(now - 60_000L)
        }
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val created = QrCodeExportDialog.writeShareFile(context, bitmap, "fresh")

        assertFalse("Files older than 1 hour must be pruned", stale.exists())
        assertTrue("Recent shared QR PNG must be retained", recent.exists())
        assertTrue("New shared QR PNG must exist", created.isFile)
    }

    @Test
    fun sensorTextControllerMasksSingleLabelHostsAndIpv6Cleanly() {
        MmkvManager.encodeSettings(AppConfig.PREF_DISABLE_SENSOR_TEXT, false)

        fun mask(server: String, port: String = "443"): String =
            SensorTextController.getAddress(
                ProfileItem(configType = EConfigType.CUSTOM, server = server, serverPort = port),
            )

        assertEquals("*** : 443", mask("localhost"))
        assertEquals("example.*** : 443", mask("example.com"))
        assertEquals("sub.example.*** : 443", mask("sub.example.com"))
        assertEquals("1.2.3.*** : 443", mask("1.2.3.4"))
        assertEquals("*** : 443", mask("::1"))
        assertEquals("[***] : 443", mask("[::1]"))
        assertEquals("2001:db8:*** : 443", mask("2001:db8::1"))
        assertEquals("[2001:db8:***] : 443", mask("[2001:db8::1]"))
        assertEquals("fe80:*** : 443", mask("fe80::1"))
        // Single-colon host:port must mask the host via maskHostOrIpv4, never leak it as IPv6.
        assertEquals("secret.internal.example.***:8443 : 443", mask("secret.internal.example.com:8443"))
        assertEquals("example.***:8080 : 443", mask("example.com:8080"))
        assertEquals("***:9000 : 443", mask("localhost:9000"))
    }
}

private fun readHttpHeaderLines(input: InputStream): List<String>? {
    val bytes = ArrayList<Int>(256)
    while (bytes.size < 16_384) {
        val b = input.read()
        if (b == -1) return null
        bytes.add(b)
        val n = bytes.size
        if (n >= 4 && bytes[n - 4] == 13 && bytes[n - 3] == 10 && bytes[n - 2] == 13 && bytes[n - 1] == 10) {
            return String(bytes.map { it.toByte() }.toByteArray(), Charsets.ISO_8859_1)
                .split("\r\n")
                .filter { it.isNotEmpty() }
        }
    }
    return null
}

private fun pipeBytes(input: InputStream, output: OutputStream) {
    try {
        val buf = ByteArray(4096)
        while (true) {
            val read = input.read(buf)
            if (read == -1) break
            output.write(buf, 0, read)
            output.flush()
        }
    } catch (_: IOException) {
        // closed
    }
}

private class LocalConnectProxy(
    private val expectedToken: String,
    private val plainResponder: ((List<String>, OutputStream) -> Unit)? = null,
    bindPort: Int? = null,
    private val requireChallenge: Boolean = false,
) : AutoCloseable {
    private val server = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), bindPort ?: 0), 32)
    }
    private val sockets = Collections.synchronizedList(mutableListOf<Socket>())
    @Volatile private var closed = false

    val port: Int get() = server.localPort
    val plainRequestHeaders = Collections.synchronizedList(mutableListOf<List<String>>())
    val connectRequestHeaders = Collections.synchronizedList(mutableListOf<List<String>>())
    val challengeCount = AtomicInteger(0)
    val authenticatedConnectCount = AtomicInteger(0)
    private val connectAttempts = AtomicInteger(0)

    private val acceptThread = Thread {
        while (!closed) {
            val client = try {
                server.accept()
            } catch (_: IOException) {
                break
            }
            sockets.add(client)
            Thread {
                try {
                    client.use { sock ->
                        val input = sock.getInputStream()
                        val out = sock.getOutputStream()
                        val lines = readHttpHeaderLines(input) ?: return@use
                        if (lines.firstOrNull()?.startsWith("CONNECT ", ignoreCase = true) == true) {
                            connectRequestHeaders.add(ArrayList(lines))
                            val auth = lines.drop(1)
                                .firstOrNull { it.startsWith("Proxy-Authorization:", ignoreCase = true) }
                                ?.substringAfter(':')
                                ?.trim()
                            val attempt = connectAttempts.incrementAndGet()
                            // A challenge-response proxy rejects the first CONNECT with a real
                            // 407 even if the client sent credentials preemptively; only a
                            // retry that answers the actual challenge may open the tunnel.
                            if ((requireChallenge && attempt == 1) || auth != expectedToken) {
                                challengeCount.incrementAndGet()
                                out.write(
                                    (
                                        "HTTP/1.1 407 Proxy Authentication Required\r\n" +
                                            "Proxy-Authenticate: Basic realm=\"weather-test\"\r\n" +
                                            "Content-Length: 0\r\n" +
                                            "Connection: close\r\n\r\n"
                                        ).toByteArray(Charsets.ISO_8859_1),
                                )
                                out.flush()
                                return@use
                            }
                            authenticatedConnectCount.incrementAndGet()
                            val target = lines.first().split(" ").getOrNull(1) ?: return@use
                            val targetPort = target.substringAfterLast(':').toIntOrNull() ?: return@use
                            val upstream = Socket(InetAddress.getByName("127.0.0.1"), targetPort)
                            sockets.add(upstream)
                            try {
                                out.write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                                out.flush()
                                val clientToUpstream = Thread {
                                    pipeBytes(input, upstream.getOutputStream())
                                    runCatching { upstream.shutdownOutput() }
                                }.apply {
                                    isDaemon = true
                                    start()
                                }
                                pipeBytes(upstream.getInputStream(), out)
                                runCatching { sock.shutdownOutput() }
                                clientToUpstream.join(5_000)
                            } finally {
                                sockets.remove(upstream)
                                runCatching { upstream.close() }
                            }
                        } else {
                            plainRequestHeaders.add(ArrayList(lines))
                            val responder = plainResponder
                            if (responder != null) {
                                responder(lines, out)
                            } else {
                                val body = "{}".toByteArray(Charsets.UTF_8)
                                out.write(
                                    (
                                        "HTTP/1.1 200 OK\r\n" +
                                            "Content-Type: application/json\r\n" +
                                            "Content-Length: ${body.size}\r\n" +
                                            "Connection: close\r\n\r\n"
                                        ).toByteArray(Charsets.ISO_8859_1),
                                )
                                out.write(body)
                                out.flush()
                            }
                        }
                    }
                } catch (_: IOException) {
                    // closed
                } finally {
                    sockets.remove(client)
                }
            }.apply {
                isDaemon = true
                start()
            }
        }
    }.apply {
        isDaemon = true
        start()
    }

    override fun close() {
        closed = true
        runCatching { server.close() }
        synchronized(sockets) {
            sockets.forEach { runCatching { it.close() } }
            sockets.clear()
        }
        acceptThread.join(2_000)
    }
}

private class LocalTlsOrigin(
    sslContext: SSLContext,
    private val responseBody: String,
) : AutoCloseable {
    private val server = sslContext.serverSocketFactory.createServerSocket(
        0,
        16,
        InetAddress.getByName("127.0.0.1"),
    ) as SSLServerSocket
    private val sockets = Collections.synchronizedList(mutableListOf<Socket>())
    @Volatile private var closed = false

    val port: Int get() = server.localPort
    val requestLines = Collections.synchronizedList(mutableListOf<List<String>>())
    val sawProxyAuthorization = AtomicBoolean(false)

    private val acceptThread = Thread {
        while (!closed) {
            val client = try {
                server.accept()
            } catch (_: IOException) {
                break
            }
            sockets.add(client)
            Thread {
                try {
                    client.use { sock ->
                        val lines = readHttpHeaderLines(sock.getInputStream()) ?: return@use
                        requestLines.add(ArrayList(lines))
                        if (lines.any { it.startsWith("Proxy-Authorization:", ignoreCase = true) }) {
                            sawProxyAuthorization.set(true)
                        }
                        val body = responseBody.toByteArray(Charsets.UTF_8)
                        val out = sock.getOutputStream()
                        out.write(
                            (
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: application/json\r\n" +
                                    "Content-Length: ${body.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(Charsets.ISO_8859_1),
                        )
                        out.write(body)
                        out.flush()
                    }
                } catch (_: Exception) {
                    // handshake or closed
                } finally {
                    sockets.remove(client)
                }
            }.apply {
                isDaemon = true
                start()
            }
        }
    }.apply {
        isDaemon = true
        start()
    }

    override fun close() {
        closed = true
        runCatching { server.close() }
        synchronized(sockets) {
            sockets.forEach { runCatching { it.close() } }
            sockets.clear()
        }
        acceptThread.join(2_000)
    }
}

private fun createTestTlsPair(cacheDir: File): Pair<SSLContext, X509TrustManager> {
    val keystoreFile = File.createTempFile("mikubox-weather-tls-", ".p12", cacheDir)
    keystoreFile.delete()
    try {
        return createTestTlsPairIn(keystoreFile, "weather-test")
    } finally {
        keystoreFile.delete()
    }
}

private fun createTestTlsPairIn(
    keystoreFile: File,
    alias: String,
    password: String = "changeit",
): Pair<SSLContext, X509TrustManager> {
    val keytool = File(System.getProperty("java.home"), "bin/keytool").absolutePath
    val pass = password.toCharArray()
    val process = ProcessBuilder(
        keytool, "-genkeypair", "-alias", alias, "-keyalg", "RSA", "-keysize", "2048",
        "-storetype", "PKCS12", "-keystore", keystoreFile.absolutePath,
        "-storepass", password, "-dname", "CN=127.0.0.1",
        "-ext", "SAN=ip:127.0.0.1", "-validity", "1",
    ).redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().readText()
    check(process.waitFor() == 0) { "keytool failed: $output" }
    val keyStore = KeyStore.getInstance("PKCS12")
    keystoreFile.inputStream().use { keyStore.load(it, pass) }
    val keyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
        init(keyStore, pass)
    }
    val trustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
        init(keyStore)
    }
    val trustManager = trustManagerFactory.trustManagers.filterIsInstance<X509TrustManager>().first()
    val sslContext = SSLContext.getInstance("TLS").apply {
        init(keyManagerFactory.keyManagers, arrayOf(trustManager), null)
    }
    return sslContext to trustManager
}
