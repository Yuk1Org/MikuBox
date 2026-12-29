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
import com.miku.ray.AppConfig
import com.miku.ray.MikuSettings
import com.miku.ray.R
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.handler.MmkvManager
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
import org.robolectric.shadows.ShadowDialog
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
        val systemDpi = Resources.getSystem().displayMetrics.densityDpi
        val expectedMinDpi = (systemDpi * 0.75f).roundToInt().coerceAtLeast(1)
        val expectedMaxDpi = (systemDpi * 1.25f).roundToInt().coerceAtLeast(expectedMinDpi)

        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_DPI, 1)
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_SIZE, 10000f)
        val highFontActivity = TestClampedBaseActivity()
        val attach = BaseActivity::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
        attach.invoke(highFontActivity, context)
        assertEquals(expectedMinDpi, highFontActivity.baseContext.resources.configuration.densityDpi)
        assertEquals(AppConfig.FONT_SIZE_MAX, highFontActivity.baseContext.resources.configuration.fontScale, 0.0001f)

        val overrideConfig = Configuration()
        highFontActivity.applyOverrideConfiguration(overrideConfig)
        assertEquals(expectedMinDpi, overrideConfig.densityDpi)
        assertEquals(AppConfig.FONT_SIZE_MAX, overrideConfig.fontScale, 0.0001f)

        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_DPI, 99999)
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_SIZE, 0.01f)
        val lowFontActivity = TestClampedBaseActivity()
        attach.invoke(lowFontActivity, context)
        assertEquals(expectedMaxDpi, lowFontActivity.baseContext.resources.configuration.densityDpi)
        assertEquals(AppConfig.FONT_SIZE_MIN, lowFontActivity.baseContext.resources.configuration.fontScale, 0.0001f)
    }

    @Test
    fun particleGeneratorHandlesNarrowRadiusAndDegenerateOffscreenAngleBounds() {
        val genClass = Class.forName("com.miku.ray.particlesdrawable.engine.ParticleGenerator")
        val generator = genClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        val radiusMethod = genClass.getDeclaredMethod(
            "newRandomIndividualParticleRadius",
            SceneConfiguration::class.java,
        ).apply { isAccessible = true }
        val offscreenMethod = genClass.getDeclaredMethod(
            "applyFreshParticleOffScreen",
            Scene::class.java,
            Int::class.javaPrimitiveType,
        ).apply { isAccessible = true }

        val scene = Scene().apply {
            setDensity(10)
            setWidth(360)
            setHeight(36)
            setLineLength(20f)
            setParticleRadiusRange(2.7527502f, 2.7554998f)
        }

        repeat(100) {
            val radius = radiusMethod.invoke(generator, scene) as Float
            assertEquals(2.7527502f, radius, 0f)
        }

        repeat(500) {
            offscreenMethod.invoke(generator, scene, 0)
            assertTrue(scene.getParticleX(0).isFinite())
            assertTrue(scene.getParticleY(0).isFinite())
            assertTrue(scene.radiuses.get(0).isFinite())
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
        assertFalse(view.isAttachedToWindow)
        view.visibility = View.VISIBLE

        val onVisChanged = SnowflakesView::class.java.getDeclaredMethod(
            "onVisibilityChanged",
            View::class.java,
            Int::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        onVisChanged.invoke(view, view, View.VISIBLE)

        val runningField = SnowflakesView::class.java.getDeclaredField("running").apply { isAccessible = true }
        val threadField = SnowflakesView::class.java.getDeclaredField("animationThread").apply { isAccessible = true }
        val generationField = SnowflakesView::class.java.getDeclaredField("animationGeneration").apply { isAccessible = true }

        assertFalse("Detached SnowflakesView must not start running", runningField.getBoolean(view))
        assertNull("Detached SnowflakesView must not allocate HandlerThread", threadField.get(view))
        assertTrue("animationGeneration must use AtomicLong", generationField.get(view) is AtomicLong)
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

    private fun assertSlidersMatchSpecs(
        sliders: List<Slider>,
        specs: List<Pair<Float, Float>>,
        label: String,
    ) {
        assertEquals("$label slider count", specs.size, sliders.size)
        sliders.forEachIndexed { index, slider ->
            val (min, max) = specs[index]
            assertEquals("$label slider[$index] valueFrom", min, slider.valueFrom, 0f)
            assertEquals("$label slider[$index] valueTo", max, slider.valueTo, 0f)
            assertTrue("$label slider[$index] value=${slider.value} out of [$min, $max]", slider.value in min..max)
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

    private fun openAllSliderDialogsAndAssertNoCrash(assertPersisted: Boolean) {
        val entries = listOf<Triple<String, (Context) -> Preference, List<Pair<Float, Float>>>>(
            Triple(
                "Dpi",
                { ctx: Context -> DpiSliderDialog(ctx) as Preference },
                listOf(UiPrefSpecs.DPI_PERCENT_MIN to UiPrefSpecs.DPI_PERCENT_MAX),
            ),
            Triple(
                "FontSize",
                { ctx: Context -> FontSizeSliderDialog(ctx) as Preference },
                listOf(UiPrefSpecs.FONT_SIZE.min to UiPrefSpecs.FONT_SIZE.max),
            ),
            Triple(
                "BlurIntensity",
                { ctx: Context -> BlurIntensityDialog(ctx) as Preference },
                listOf(
                    UiPrefSpecs.BLUR_RADIUS.min.toFloat() to UiPrefSpecs.BLUR_RADIUS.max.toFloat(),
                    UiPrefSpecs.BLUR_ROUNDS.min.toFloat() to UiPrefSpecs.BLUR_ROUNDS.max.toFloat(),
                ),
            ),
            Triple(
                "BlurBottomIntensity",
                { ctx: Context -> BlurBottomIntensityDialog(ctx) as Preference },
                listOf(
                    UiPrefSpecs.BLUR_BOTTOM_RADIUS.min to UiPrefSpecs.BLUR_BOTTOM_RADIUS.max,
                    UiPrefSpecs.BLUR_BOTTOM_ALPHA.min.toFloat() to UiPrefSpecs.BLUR_BOTTOM_ALPHA.max.toFloat(),
                ),
            ),
            Triple(
                "BannerCharacterLayout",
                { ctx: Context -> BannerCharacterLayoutDialog(ctx) as Preference },
                listOf(
                    UiPrefSpecs.BANNER_CHARACTER_WIDTH.min to UiPrefSpecs.BANNER_CHARACTER_WIDTH.max,
                    UiPrefSpecs.BANNER_CHARACTER_HEIGHT.min to UiPrefSpecs.BANNER_CHARACTER_HEIGHT.max,
                    UiPrefSpecs.BANNER_CHARACTER_MARGIN_TOP.min to UiPrefSpecs.BANNER_CHARACTER_MARGIN_TOP.max,
                    UiPrefSpecs.BANNER_CHARACTER_MARGIN_BOTTOM.min to UiPrefSpecs.BANNER_CHARACTER_MARGIN_BOTTOM.max,
                    UiPrefSpecs.BANNER_CHARACTER_MARGIN_END.min to UiPrefSpecs.BANNER_CHARACTER_MARGIN_END.max,
                ),
            ),
            Triple(
                "BannerHeight",
                { ctx: Context -> BannerHeightSliderDialog(ctx) as Preference },
                listOf(UiPrefSpecs.HOME_BANNER_HEIGHT.min.toFloat() to UiPrefSpecs.HOME_BANNER_HEIGHT.max.toFloat()),
            ),
            Triple(
                "HeaderTopRowPadding",
                { ctx: Context -> HeaderTopRowPaddingDialog(ctx) as Preference },
                listOf(
                    UiPrefSpecs.HEADER_TOP_ROW_PADDING.min.toFloat() to UiPrefSpecs.HEADER_TOP_ROW_PADDING.max.toFloat()
                ),
            ),
            Triple(
                "SelectedBannerDim",
                { ctx: Context -> SelectedBannerDimSliderDialog(ctx) as Preference },
                listOf(
                    UiPrefSpecs.SELECTED_BANNER_DIM.min.toFloat() to UiPrefSpecs.SELECTED_BANNER_DIM.max.toFloat()
                ),
            ),
            Triple(
                "SheetBannerDim",
                { ctx: Context -> SheetBannerDimSliderDialog(ctx) as Preference },
                listOf(UiPrefSpecs.SHEET_BANNER_DIM.min.toFloat() to UiPrefSpecs.SHEET_BANNER_DIM.max.toFloat()),
            ),
            Triple(
                "Particles",
                { ctx: Context -> ParticlesSettingsDialog(ctx) as Preference },
                listOf(
                    UiPrefSpecs.PARTICLES_FRAME_DELAY.min to UiPrefSpecs.PARTICLES_FRAME_DELAY.max,
                    UiPrefSpecs.PARTICLES_LINE_LENGTH.min to UiPrefSpecs.PARTICLES_LINE_LENGTH.max,
                    UiPrefSpecs.PARTICLES_LINE_THICKNESS.min to UiPrefSpecs.PARTICLES_LINE_THICKNESS.max,
                    UiPrefSpecs.PARTICLES_RADIUS_MAX.min to UiPrefSpecs.PARTICLES_RADIUS_MAX.max,
                    UiPrefSpecs.PARTICLES_RADIUS_MIN.min to UiPrefSpecs.PARTICLES_RADIUS_MIN.max,
                    UiPrefSpecs.PARTICLES_DENSITY.min to UiPrefSpecs.PARTICLES_DENSITY.max,
                    UiPrefSpecs.PARTICLES_SPEED_FACTOR.min to UiPrefSpecs.PARTICLES_SPEED_FACTOR.max,
                ),
            ),
            Triple(
                "Snowflakes",
                { ctx: Context -> SnowflakesSettingsDialog(ctx) as Preference },
                listOf(
                    UiPrefSpecs.SNOWFLAKES_SPEED.min to UiPrefSpecs.SNOWFLAKES_SPEED.max,
                    UiPrefSpecs.SNOWFLAKES_COUNT.min.toFloat() to UiPrefSpecs.SNOWFLAKES_COUNT.max.toFloat(),
                    UiPrefSpecs.SNOWFLAKES_SIZE.min to UiPrefSpecs.SNOWFLAKES_SIZE.max,
                    UiPrefSpecs.SNOWFLAKES_OPACITY.min to UiPrefSpecs.SNOWFLAKES_OPACITY.max,
                    UiPrefSpecs.SNOWFLAKES_LIFE.min to UiPrefSpecs.SNOWFLAKES_LIFE.max,
                    UiPrefSpecs.SNOWFLAKES_WIND.min to UiPrefSpecs.SNOWFLAKES_WIND.max,
                ),
            ),
        )
        entries.forEach { (label, factory, specs) ->
            val dialog = openDialogPreference(factory)
            val sliders = collectSliders(dialog.window!!.decorView)
            assertSlidersMatchSpecs(sliders, specs, label)
            if (assertPersisted) {
                val before = sliders.map { it.value }
                clickPositive(dialog)
                val persistedKeys = when (label) {
                    "Dpi" -> listOf(AppConfig.PREF_CUSTOM_DPI)
                    "FontSize" -> listOf(AppConfig.PREF_APP_FONT_SIZE)
                    "BlurIntensity" -> listOf(AppConfig.PREF_BLUR_RADIUS, AppConfig.PREF_BLUR_ROUNDS)
                    "BlurBottomIntensity" -> listOf(AppConfig.PREF_BLUR_BOTTOM_RADIUS, AppConfig.PREF_BLUR_BOTTOM_ALPHA)
                    "BannerCharacterLayout" -> listOf(
                        AppConfig.PREF_BANNER_CHARACTER_WIDTH,
                        AppConfig.PREF_BANNER_CHARACTER_HEIGHT,
                        AppConfig.PREF_BANNER_CHARACTER_MARGIN_TOP,
                        AppConfig.PREF_BANNER_CHARACTER_MARGIN_BOTTOM,
                        AppConfig.PREF_BANNER_CHARACTER_MARGIN_END,
                    )
                    "BannerHeight" -> listOf(AppConfig.PREF_HOME_BANNER_HEIGHT)
                    "HeaderTopRowPadding" -> listOf(AppConfig.PREF_HEADER_TOP_ROW_PADDING)
                    "SelectedBannerDim" -> listOf(AppConfig.PREF_SELECTED_BANNER_DIM)
                    "SheetBannerDim" -> listOf(AppConfig.PREF_SHEET_BANNER_DIM)
                    "Particles" -> listOf(
                        AppConfig.PREF_PARTICLES_FRAME_DELAY,
                        AppConfig.PREF_PARTICLES_LINE_LENGTH,
                        AppConfig.PREF_PARTICLES_LINE_THICKNESS,
                        AppConfig.PREF_PARTICLES_RADIUS_MAX,
                        AppConfig.PREF_PARTICLES_RADIUS_MIN,
                        AppConfig.PREF_PARTICLES_DENSITY,
                        AppConfig.PREF_PARTICLES_SPEED_FACTOR,
                    )
                    "Snowflakes" -> listOf(
                        AppConfig.PREF_SNOWFLAKES_SPEED,
                        AppConfig.PREF_SNOWFLAKES_COUNT,
                        AppConfig.PREF_SNOWFLAKES_SIZE,
                        AppConfig.PREF_SNOWFLAKES_OPACITY,
                        AppConfig.PREF_SNOWFLAKES_LIFE,
                        AppConfig.PREF_SNOWFLAKES_WIND,
                    )
                    else -> emptyList()
                }
                assertEquals("$label persisted slider count", specs.size, persistedKeys.size)
                var expectedMin: Float? = null
                persistedKeys.forEachIndexed { index, key ->
                    val expected = before[index]
                    val actual: Float = if (key == AppConfig.PREF_CUSTOM_DPI) {
                        MmkvManager.decodeSettingsInt(key, Int.MIN_VALUE).toFloat()
                    } else if (UiPrefSpecs.intSpec(key) != null) {
                        MmkvManager.decodeSettingsInt(key, Int.MIN_VALUE).toFloat()
                    } else {
                        MmkvManager.decodeSettingsFloat(key, Float.NaN)
                    }
                    if (label == "Dpi") {
                        val systemDpi = Resources.getSystem().displayMetrics.densityDpi
                        val minDpi = (systemDpi * 0.75f).roundToInt().coerceAtLeast(1)
                        val maxDpi = (systemDpi * 1.25f).roundToInt().coerceAtLeast(minDpi)
                        assertTrue(
                            "$label persisted custom dpi=$actual must be within [$minDpi, $maxDpi]",
                            actual in minDpi.toFloat()..maxDpi.toFloat(),
                        )
                    } else if (label == "Particles" && key == AppConfig.PREF_PARTICLES_RADIUS_MIN && expectedMin != null) {
                        assertEquals("$label persisted $key must be normalized", minOf(expected, expectedMin), actual, 0f)
                    } else if (label == "Particles" && key == AppConfig.PREF_PARTICLES_RADIUS_MAX) {
                        assertEquals("$label persisted $key", expected, actual, 0f)
                    } else {
                        assertEquals("$label persisted $key", expected, actual, 0f)
                    }
                    if (label == "Particles" && key == AppConfig.PREF_PARTICLES_RADIUS_MAX) expectedMin = actual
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
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_RADIUS_MAX, 4.2f)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_RADIUS_MIN, 7.3f)
        val dialog = openDialogPreference { ctx: Context -> ParticlesSettingsDialog(ctx) }
        val sliders = collectSliders(dialog.window!!.decorView)
        val radiusMinSlider = dialog.window!!.decorView.findViewById<Slider>(R.id.slider_radius_min)
        val radiusMaxSlider = dialog.window!!.decorView.findViewById<Slider>(R.id.slider_radius_max)
        // Both sliders inherit the same off-step seeded value (99 -> clamped 10).
        radiusMinSlider.value = UiPrefSpecs.PARTICLES_RADIUS_MIN.clamp(99f)
        radiusMaxSlider.value = UiPrefSpecs.PARTICLES_RADIUS_MAX.clamp(99f)
        assertEquals(UiPrefSpecs.PARTICLES_RADIUS_MIN.max, radiusMinSlider.value, 0f)
        assertEquals(UiPrefSpecs.PARTICLES_RADIUS_MAX.max, radiusMaxSlider.value, 0f)
        renderSliders(sliders)
        clickPositive(dialog)
        dialog.dismiss()
        val savedMin = MmkvManager.decodeSettingsFloat(AppConfig.PREF_PARTICLES_RADIUS_MIN, Float.NaN)
        val savedMax = MmkvManager.decodeSettingsFloat(AppConfig.PREF_PARTICLES_RADIUS_MAX, Float.NaN)
        assertTrue("Saved radiusMin=$savedMin must be <= radiusMax=$savedMax", savedMin <= savedMax)
        assertEquals(UiPrefSpecs.PARTICLES_RADIUS_MIN.max, savedMin, 0f)
        assertEquals(UiPrefSpecs.PARTICLES_RADIUS_MAX.max, savedMax, 0f)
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
        val doc = JSONObject()
            .put("format", "mikuray-ui-theme")
            .put("version", 1)
            .put("settings", JSONObject())
            .put("assets", JSONArray())
        assertTrue(
            ThemeShareManager.importFrom(context, registerTheme("shared-specs.mikutheme", doc)) is
                ThemeShareManager.ImportResult.Success
        )
        assertEquals(
            UiPrefSpecs.SNOWFLAKES_SIZE.default,
            MmkvManager.decodeSettingsFloat(AppConfig.PREF_SNOWFLAKES_SIZE, -1f),
            0.0001f,
        )
        assertEquals(
            UiPrefSpecs.SNOWFLAKES_LIFE.default,
            MmkvManager.decodeSettingsFloat(AppConfig.PREF_SNOWFLAKES_LIFE, -1f),
            0.0001f,
        )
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
    }
}
