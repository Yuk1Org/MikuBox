package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import androidx.fragment.app.Fragment
import androidx.preference.EditTextPreference
import com.miku.ray.AppConfig
import com.miku.ray.MikuSettings
import com.miku.ray.R
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.handler.MmkvManager
import com.miku.ray.particlesdrawable.contract.SceneConfiguration
import com.miku.ray.particlesdrawable.model.Scene
import com.miku.ray.ui.base.BaseActivity
import com.miku.ray.ui.preference.activity.HomeSettingsActivity
import com.miku.ray.ui.weather.WeatherForecastActivity
import com.miku.ray.ui.weather.WeatherHelper
import com.miku.ray.util.JsonUtil
import com.miku.ray.util.QrCodeExportDialog
import com.miku.ray.util.SearchBarChipMode
import com.miku.ray.util.SensorTextController
import com.miku.ray.util.ThemeShareManager
import com.miku.ray.widget.SnowflakesView
import okhttp3.ConnectionSpec
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.Route
import org.json.JSONArray
import org.json.JSONObject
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.math.BigDecimal
import java.math.MathContext
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt

class TestClampedBaseActivity : BaseActivity()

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
        assertEquals(0.55f, ThemeShareManager.snapToStep(0.53f, 0.50f, 1.50f, 0.05f), 0f)
        assertEquals(1.3f, ThemeShareManager.snapToStep(1.3f, 0.1f, 3.0f, 0.1f), 0f)
        assertEquals(1.1f, ThemeShareManager.snapToStep(1.05f, 0.5f, 2.0f, 0.1f), 0f)
        assertEquals(2.5f, ThemeShareManager.snapToStep(2.3f, 0f, 25f, 0.5f), 0f)
        assertEquals(175f, ThemeShareManager.snapToStep(173f, 150f, 300f, 5f), 0f)
        assertEquals(0.50f, ThemeShareManager.snapToStep(-5f, 0.50f, 1.50f, 0.05f), 0f)
        assertEquals(1.50f, ThemeShareManager.snapToStep(99f, 0.50f, 1.50f, 0.05f), 0f)
        assertEquals(0.50f, ThemeShareManager.snapToStep(Float.NaN, 0.50f, 1.50f, 0.05f), 0f)
        assertEquals(0.50f, ThemeShareManager.snapToStep(Float.POSITIVE_INFINITY, 0.50f, 1.50f, 0.05f), 0f)
        assertEquals(0.50f, ThemeShareManager.snapToStep(Float.NEGATIVE_INFINITY, 0.50f, 1.50f, 0.05f), 0f)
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

    @Test
    fun weatherHelperClientUsesDynamicPortIsHttpsOnlyAndDisablesSslRedirects() {
        MikuSettings.impl = object : MikuSettings.Impl {
            override fun coreFragment(): Fragment = Fragment()
            override fun vpnFragment(): Fragment = Fragment()
            override fun advancedFragment(): Fragment = Fragment()
            override fun proxyCredentials(): Pair<String, String> = "alice" to "secret"
            override fun mixedPort(): Int = 28080
            override fun selectedProfileId(): String? = null
        }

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

        // Verify ProxyAuthenticator issues Basic auth on CONNECT 407 challenge
        val connectReq = Request.Builder().url("https://api.open-meteo.com/v1/forecast").method("CONNECT", null).build()
        val challenge = Response.Builder()
            .request(connectReq)
            .protocol(Protocol.HTTP_1_1)
            .code(407)
            .message("Proxy Auth Required")
            .body("".toResponseBody())
            .build()
        val route = Route(
            connectReq.url.let {
                okhttp3.Address(
                    uriHost = it.host,
                    uriPort = it.port,
                    dns = okhttp3.Dns.SYSTEM,
                    socketFactory = javax.net.SocketFactory.getDefault(),
                    sslSocketFactory = null,
                    hostnameVerifier = null,
                    certificatePinner = null,
                    proxyAuthenticator = okhttp3.Authenticator.NONE,
                    proxy = selectedProxies.first(),
                    protocols = listOf(Protocol.HTTP_1_1),
                    connectionSpecs = listOf(ConnectionSpec.MODERN_TLS),
                    proxySelector = dynamicClient.proxySelector,
                )
            },
            selectedProxies.first(),
            InetSocketAddress(AppConfig.LOOPBACK, 28080),
        )
        val authed = dynamicClient.proxyAuthenticator.authenticate(route, challenge)
        assertNotNull("Expected Proxy-Authorization header on CONNECT 407", authed)
        assertTrue(authed!!.header("Proxy-Authorization").orEmpty().startsWith("Basic "))

        // Disabled port falls back cleanly to NO_PROXY
        val directClient = WeatherHelper.buildClient(httpPort = 0, proxyUsername = null, proxyPassword = null)
        assertEquals(
            listOf(Proxy.NO_PROXY),
            directClient.proxySelector.select(URI("https://api.open-meteo.com/v1/forecast")),
        )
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
