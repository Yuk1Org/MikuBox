package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.Base64
import com.miku.ray.AppConfig
import com.miku.ray.handler.MmkvManager
import com.miku.ray.util.CustomFontManager
import com.miku.ray.util.ThemeShareManager
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong

private const val THEME_TEST_AUTHORITY = "com.mikubox.mihomo.test.bounded_theme"

private fun themeTestUri(path: String): Uri = Uri.parse("content://$THEME_TEST_AUTHORITY$path")

// Dedicated instrumentedPackages marker forces an isolated Robolectric Sandbox
// so MmkvManager's lazy MMKV singletons never leak a shadow between test classes.
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28],
    application = Application::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.bounded_theme_sandbox"],
)
class BoundedThemeImportTest {
    private lateinit var context: Context

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        UiFeedbackShadowMmkv.reset()
        listOf("banners", "sounds", "custom_font").forEach { directory ->
            File(context.filesDir, directory).listFiles()?.forEach { it.delete() }
        }
    }

    @After
    fun tearDown() {
        UiFeedbackShadowMmkv.reset()
    }

    private fun repeatingInputStream(
        chunk: ByteArray,
        totalBytes: Long,
        readCounter: AtomicLong,
        failPastBytes: Long,
    ): InputStream = object : InputStream() {
        private var sent = 0L

        override fun read(): Int {
            val single = ByteArray(1)
            val n = read(single, 0, 1)
            return if (n == -1) -1 else single[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (sent >= totalBytes) return -1
            val remaining = totalBytes - sent
            val toCopy = minOf(len.toLong(), remaining, chunk.size.toLong()).toInt()
            System.arraycopy(chunk, 0, b, off, toCopy)
            sent += toCopy
            val totalRead = readCounter.addAndGet(toCopy.toLong())
            if (totalRead > failPastBytes) {
                throw AssertionError("Stream was read past cap: $totalRead > $failPastBytes")
            }
            return toCopy
        }
    }

    @Test
    fun themeImportStopsReadingOversizedStreamAtCap() {
        val readCounter = AtomicLong()
        val uri = themeTestUri("/oversized.mikutheme")
        val chunk = ByteArray(8192) { 'a'.code.toByte() }
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            repeatingInputStream(
                chunk = chunk,
                totalBytes = ThemeShareManager.MAX_THEME_FILE_BYTES + 1024L * 1024L,
                readCounter = readCounter,
                failPastBytes = ThemeShareManager.MAX_THEME_FILE_BYTES + 1L,
            )
        }

        val result = ThemeShareManager.importFrom(context, uri)

        assertTrue("Expected Error for oversized theme stream, got $result", result is ThemeShareManager.ImportResult.Error)
        val message = (result as ThemeShareManager.ImportResult.Error).message
        assertTrue("Expected size limit message, got $message", message.contains("size limit", ignoreCase = true))
        assertTrue(
            "Read too many bytes: ${readCounter.get()}",
            readCounter.get() <= ThemeShareManager.MAX_THEME_FILE_BYTES + 1L,
        )
    }

    @Test
    fun themeExportStopsReadingOversizedAssetAtCap() {
        val readCounter = AtomicLong()
        val assetUri = themeTestUri("/oversized-banner.jpg")
        val chunk = ByteArray(8192) { 'b'.code.toByte() }
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(assetUri) {
            repeatingInputStream(
                chunk = chunk,
                totalBytes = 13L * 1024L * 1024L,
                readCounter = readCounter,
                failPastBytes = 12L * 1024L * 1024L + 1L,
            )
        }
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_HOME_BANNER_URI, assetUri.toString())
        val destination = themeTestUri("/export-oversized-asset.mikutheme")
        val output = java.io.ByteArrayOutputStream()
        Shadows.shadowOf(context.contentResolver).registerOutputStream(destination, output)

        ThemeShareManager.exportTo(context, destination)

        val exported = JSONObject(output.toString(Charsets.UTF_8.name()))
        assertEquals(0, exported.getJSONArray("assets").length())
        assertTrue("Read too many bytes: ${readCounter.get()}", readCounter.get() <= 12L * 1024L * 1024L + 1L)
    }

    @Test
    fun themeExportRejectsDocumentThatExceedsImportLimit() {
        val chunk = ByteArray(12 * 1024 * 1024) { 'x'.code.toByte() }
        val assetKeys = listOf(
            AppConfig.PREF_CUSTOM_HOME_BANNER_URI,
            AppConfig.PREF_CUSTOM_SHEET_BANNER_URI,
            AppConfig.PREF_SELECTED_BANNER_URI,
            AppConfig.PREF_PROFILE_BANNER_URI,
        )
        assetKeys.forEachIndexed { index, key ->
            val uri = themeTestUri("/limit-asset-$index.jpg")
            Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
                ByteArrayInputStream(chunk)
            }
            MmkvManager.encodeSettings(key, uri.toString())
        }
        val destination = themeTestUri("/export-over-limit.mikutheme")
        val output = java.io.ByteArrayOutputStream()
        Shadows.shadowOf(context.contentResolver).registerOutputStream(destination, output)

        val error = runCatching { ThemeShareManager.exportTo(context, destination) }.exceptionOrNull()

        assertTrue("Expected size limit error, got $error", error is IOException)
        assertTrue(error?.message.orEmpty().contains("size limit", ignoreCase = true))
        assertEquals("Oversized export must not write a partial document", 0, output.size())
    }

    @Test
    fun themeImportPreservesMultibyteUtf8AcrossReadBufferBoundaries() {
        val header =
            "{\"format\":\"mikuray-ui-theme\",\"version\":1,\"settings\":{" +
                "\"${AppConfig.PREF_CUSTOM_APP_NAME}\":{\"type\":\"string\",\"value\":\""
        val headerBytes = header.toByteArray(Charsets.UTF_8).size
        // Place the first byte of a 4-byte UTF-8 emoji at offset 65534 so its
        // bytes straddle the 64 KiB reader chunk boundary (bytes 65536..65537).
        val boundaryOffset = 64 * 1024 - 2
        val padding = "p".repeat(boundaryOffset - headerBytes)
        val suffix = "😀米库盒子-テスト\"}}}"
        val expectedName = padding + suffix.substring(0, suffix.indexOf('"'))
        val payload = (header + expectedName + "\"}}}").toByteArray(Charsets.UTF_8)
        val emojiStart = headerBytes + padding.length
        assertEquals("Emoji must straddle the 64 KiB chunk boundary", 64 * 1024 - 2, emojiStart)

        val uri = themeTestUri("/multibyte.mikutheme")
        // Deliver the payload in small slices so multi-byte sequences also split
        // across individual read() calls, not only across reader chunks.
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            object : InputStream() {
                private val source = ByteArrayInputStream(payload)
                private val slice = ByteArray(7)

                override fun read(): Int = source.read()

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val cap = minOf(len, slice.size)
                    val read = source.read(slice, 0, cap)
                    if (read <= 0) return read
                    System.arraycopy(slice, 0, b, off, read)
                    return read
                }
            }
        }

        val result = ThemeShareManager.importFrom(context, uri)

        assertTrue("Expected valid theme import to succeed, got $result", result is ThemeShareManager.ImportResult.Success)
        assertEquals(expectedName, MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_APP_NAME))
    }

    private fun themeJson(
        assetId: String,
        fileName: String,
        bytes: ByteArray,
        settings: JSONObject = JSONObject(),
    ): ByteArray = JSONObject().apply {
        put("format", "mikuray-ui-theme")
        put("version", 1)
        put("settings", settings)
        put("assets", JSONArray().put(JSONObject().apply {
            put("id", assetId)
            put("fileName", fileName)
            put("displayName", "Broken Font")
            put("base64", Base64.encodeToString(bytes, Base64.NO_WRAP))
        }))
    }.toString().toByteArray(Charsets.UTF_8)

    private fun registerTheme(path: String, bytes: ByteArray): Uri {
        val uri = themeTestUri(path)
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            ByteArrayInputStream(bytes)
        }
        return uri
    }

    private fun seedExistingAssets(): Triple<File, File, File> {
        val bannerDir = File(context.filesDir, "banners").apply { mkdirs() }
        val soundDir = File(context.filesDir, "sounds").apply { mkdirs() }
        val fontDir = File(context.filesDir, "custom_font").apply { mkdirs() }
        bannerDir.listFiles()?.forEach { it.delete() }
        soundDir.listFiles()?.forEach { it.delete() }
        fontDir.listFiles()?.forEach { it.delete() }
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_HOME_BANNER_URI, "")
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI, "")
        val banner = File(bannerDir, "theme_home_banner_old.jpg").apply { writeBytes("old-banner".toByteArray()) }
        val sound = File(soundDir, "theme_connect_sound_old.bin").apply { writeBytes("old-sound".toByteArray()) }
        val font = File(fontDir, "font.ttf").apply { writeBytes("old-font".toByteArray()) }
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_HOME_BANNER_URI, Uri.fromFile(banner).toString())
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI, Uri.fromFile(sound).toString())
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_USE_CUSTOM, true)
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_CUSTOM_NAME, "Old Font")
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_APP_NAME, AppConfig.APP_NAME_DEFAULT)
        return Triple(banner, sound, font)
    }

    @Test
    fun unsupportedFontExtensionReturnsErrorAndPreservesExistingAssetsAndSettings() {
        val (banner, sound, font) = seedExistingAssets()
        val originalBannerUri = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_HOME_BANNER_URI)
        val originalSoundUri = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI)
        val uri = registerTheme(
            "/bad-extension.mikutheme",
            themeJson(
                assetId = "customFont",
                fileName = "bad.exe",
                bytes = "not-a-font".toByteArray(),
                settings = JSONObject().put(
                    AppConfig.PREF_CUSTOM_APP_NAME,
                    JSONObject().put("type", "string").put("value", "Changed"),
                ),
            ),
        )

        val result = ThemeShareManager.importFrom(context, uri)

        assertTrue("Unsupported font extension must fail import, got $result", result is ThemeShareManager.ImportResult.Error)
        assertTrue(banner.exists())
        assertTrue(sound.exists())
        assertTrue(font.exists())
        assertEquals(originalBannerUri, MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_HOME_BANNER_URI))
        assertEquals(originalSoundUri, MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI))
        assertEquals(AppConfig.APP_NAME_DEFAULT, MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_APP_NAME))
        assertTrue(MmkvManager.decodeSettingsBool(AppConfig.PREF_APP_FONT_USE_CUSTOM, false))
        assertEquals("Old Font", MmkvManager.decodeSettingsString(AppConfig.PREF_APP_FONT_CUSTOM_NAME))
        assertFalse("Failed import must not create a replacement banner", File(context.filesDir, "banners").listFiles().orEmpty().any { it != banner })
        assertFalse("Failed import must not create a replacement sound", File(context.filesDir, "sounds").listFiles().orEmpty().any { it != sound })
        assertFalse("Failed import must not create a replacement font", File(context.filesDir, "custom_font").listFiles().orEmpty().any { it != font })
    }

    @Test
    fun corruptFontPayloadReturnsErrorAndPreservesExistingAssetsAndSettings() {
        val (banner, sound, font) = seedExistingAssets()
        val originalBannerUri = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_HOME_BANNER_URI)
        val originalSoundUri = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI)
        val uri = registerTheme(
            "/corrupt-font.mikutheme",
            themeJson(
                assetId = "customFont",
                fileName = "font.ttf",
                bytes = "definitely-not-a-valid-font".toByteArray(),
                settings = JSONObject().put(
                    AppConfig.PREF_CUSTOM_APP_NAME,
                    JSONObject().put("type", "string").put("value", "Changed"),
                ),
            ),
        )

        val result = ThemeShareManager.importFrom(context, uri)

        assertTrue("Corrupt font payload must fail import, got $result", result is ThemeShareManager.ImportResult.Error)
        assertTrue(banner.exists())
        assertTrue(sound.exists())
        assertTrue(font.exists())
        assertEquals(originalBannerUri, MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_HOME_BANNER_URI))
        assertEquals(originalSoundUri, MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI))
        assertEquals(AppConfig.APP_NAME_DEFAULT, MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_APP_NAME))
        assertTrue(MmkvManager.decodeSettingsBool(AppConfig.PREF_APP_FONT_USE_CUSTOM, false))
        assertEquals("Old Font", MmkvManager.decodeSettingsString(AppConfig.PREF_APP_FONT_CUSTOM_NAME))
        assertFalse("Failed import must not create a replacement banner", File(context.filesDir, "banners").listFiles().orEmpty().any { it != banner })
        assertFalse("Failed import must not create a replacement sound", File(context.filesDir, "sounds").listFiles().orEmpty().any { it != sound })
        assertFalse("Failed import must not create a replacement font", File(context.filesDir, "custom_font").listFiles().orEmpty().any { it != font })
    }

    @Test
    fun themeOmittingBannerClearsItsPreference() {
        val (banner, sound, font) = seedExistingAssets()
        val realFont = File("src/main/res/font/robotoregular.ttf").readBytes()
        val uri = registerTheme(
            "/font-only.mikutheme",
            themeJson(
                assetId = "customFont",
                fileName = "new-font.ttf",
                bytes = realFont,
                settings = JSONObject().put(
                    AppConfig.PREF_CUSTOM_APP_NAME,
                    JSONObject().put("type", "string").put("value", "Theme Name"),
                ),
            ),
        )

        val result = ThemeShareManager.importFrom(context, uri)

        assertTrue("Valid font-only theme should import, got $result", result is ThemeShareManager.ImportResult.Success)
        assertFalse("Omitted banner file should be removed", banner.exists())
        assertEquals(
            "Omitted banner preference must not keep a dangling URI",
            "",
            MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_HOME_BANNER_URI).orEmpty(),
        )
        assertFalse("Omitted sound file should be removed", sound.exists())
        assertEquals(
            "Omitted sound preference must not keep a dangling URI",
            "",
            MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI).orEmpty(),
        )
        assertTrue(font.exists())
    }

    @Test
    fun themeOmittedFloatSettingsUseRealDefaultsAndInvalidateWeatherCache() {
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_SPEED_FACTOR, 2.5f)
        MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_CUSTOM_LOCATION_LAT, 31.25f)
        MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_CUSTOM_LOCATION_LON, 121.5f)
        MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_CUSTOM_LOCATION_RAW_CACHED, "Shenzhen")
        val document = JSONObject().apply {
            put("format", "mikuray-ui-theme")
            put("version", 1)
            put("settings", JSONObject())
            put("assets", JSONArray())
        }
        val uri = registerTheme("/defaults.mikutheme", document.toString().toByteArray(Charsets.UTF_8))

        val result = ThemeShareManager.importFrom(context, uri)

        assertTrue("Theme with empty settings should import, got $result", result is ThemeShareManager.ImportResult.Success)
        assertEquals(
            "Particle speed must reset to its real default",
            AppConfig.PARTICLES_SPEED_FACTOR_DEFAULT,
            MmkvManager.decodeSettingsFloat(AppConfig.PREF_PARTICLES_SPEED_FACTOR, -1f),
            0.0001f,
        )
        assertEquals(
            "Latitude must reset to zero when omitted",
            0f,
            MmkvManager.decodeSettingsFloat(AppConfig.PREF_WEATHER_CUSTOM_LOCATION_LAT, -1f),
            0.0001f,
        )
        assertEquals(
            "Longitude must reset to zero when omitted",
            0f,
            MmkvManager.decodeSettingsFloat(AppConfig.PREF_WEATHER_CUSTOM_LOCATION_LON, -1f),
            0.0001f,
        )
        assertEquals(
            "Weather coordinate cache must be invalidated by theme import",
            "",
            MmkvManager.decodeSettingsString(AppConfig.PREF_WEATHER_CUSTOM_LOCATION_RAW_CACHED).orEmpty(),
        )
    }

    @Test
    fun pickingInvalidCustomFontPreservesExistingFontAndPreferences() {
        val fontDir = File(context.filesDir, "custom_font").apply { mkdirs() }
        fontDir.listFiles()?.forEach { it.delete() }
        val existing = File(fontDir, "font.ttf").apply { writeBytes("existing-font".toByteArray()) }
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_CUSTOM_NAME, "Existing Font")
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_USE_CUSTOM, true)
        val invalidUri = themeTestUri("/unreadable-font.ttf")
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(invalidUri) {
            throw IOException("font provider denied access")
        }

        val saved = CustomFontManager.saveFontFile(context, invalidUri, "Broken Font.ttf")

        assertTrue("Invalid font picker selection must be rejected", saved == null)
        assertTrue("Existing font file must survive a failed selection", existing.isFile)
        assertEquals("existing-font", existing.readText())
        assertEquals("Existing Font", MmkvManager.decodeSettingsString(AppConfig.PREF_APP_FONT_CUSTOM_NAME))
        assertTrue(MmkvManager.decodeSettingsBool(AppConfig.PREF_APP_FONT_USE_CUSTOM, false))
    }

    @Test
    fun pickingValidCustomFontReplacesExistingFontAndUpdatesPreference() {
        val fontDir = File(context.filesDir, "custom_font").apply { mkdirs() }
        fontDir.listFiles()?.forEach { it.delete() }
        val existing = File(fontDir, "font.ttf").apply { writeBytes("old-font".toByteArray()) }
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_CUSTOM_NAME, "Old Font")
        val realFont = File("src/main/res/font/robotoregular.ttf").readBytes()
        val validUri = themeTestUri("/valid-font.ttf")
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(validUri) {
            realFont.inputStream()
        }

        val saved = CustomFontManager.saveFontFile(context, validUri, "New Font.ttf")

        assertTrue("Valid font picker selection must be installed", saved?.isFile == true)
        assertEquals("font.ttf", saved!!.name)
        assertTrue("Installed font must contain selected bytes", saved.readBytes().contentEquals(realFont))
        assertTrue("Old font content must be replaced", existing.readBytes().contentEquals(realFont))
        assertEquals("New Font.ttf", MmkvManager.decodeSettingsString(AppConfig.PREF_APP_FONT_CUSTOM_NAME))
    }

    @Test
    fun validBannerSoundAndFontImportReplacesPreviousAssets() {
        val (banner, sound, font) = seedExistingAssets()
        val realFont = File("src/main/res/font/robotoregular.ttf").readBytes()
        val document = JSONObject().apply {
            put("format", "mikuray-ui-theme")
            put("version", 1)
            put(
                "settings",
                JSONObject().put(
                    AppConfig.PREF_CUSTOM_APP_NAME,
                    JSONObject().put("type", "string").put("value", "Theme Name"),
                ),
            )
            put(
                "assets",
                JSONArray().apply {
                    put(JSONObject().apply {
                        put("id", "homeBanner")
                        put("fileName", "banner.png")
                        put("base64", Base64.encodeToString("new-banner".toByteArray(), Base64.NO_WRAP))
                    })
                    put(JSONObject().apply {
                        put("id", "connectSound")
                        put("fileName", "sound.ogg")
                        put("base64", Base64.encodeToString("new-sound".toByteArray(), Base64.NO_WRAP))
                    })
                    put(JSONObject().apply {
                        put("id", "customFont")
                        put("fileName", "new-font.ttf")
                        put("displayName", "New Font")
                        put("base64", Base64.encodeToString(realFont, Base64.NO_WRAP))
                    })
                },
            )
        }
        val uri = registerTheme("/valid.mikutheme", document.toString().toByteArray(Charsets.UTF_8))

        val result = ThemeShareManager.importFrom(context, uri)

        assertTrue("Valid theme should import, got $result", result is ThemeShareManager.ImportResult.Success)
        assertEquals(3, (result as ThemeShareManager.ImportResult.Success).importedAssetCount)
        assertFalse("Old banner should be replaced", banner.exists())
        assertFalse("Old sound should be replaced", sound.exists())
        assertFalse(
            "Old font should be replaced",
            font.exists() && font.readBytes().contentEquals("old-font".toByteArray()),
        )
        val newBanner = File(Uri.parse(MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_HOME_BANNER_URI)).path!!)
        val newSound = File(Uri.parse(MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI)).path!!)
        assertEquals("new-banner", newBanner.readText())
        assertEquals("new-sound", newSound.readText())
        assertEquals("Theme Name", MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_APP_NAME))
        assertTrue(MmkvManager.decodeSettingsBool(AppConfig.PREF_APP_FONT_USE_CUSTOM, false))
        assertEquals("New Font", MmkvManager.decodeSettingsString(AppConfig.PREF_APP_FONT_CUSTOM_NAME))
        val newFont = File(context.filesDir, "custom_font/font.ttf")
        assertTrue(newFont.isFile)
        assertTrue(newFont.readBytes().contentEquals(realFont))
    }

    @Test
    fun duplicateAssetIdsAreRejectedWithoutMutatingExistingAssets() {
        val (banner, sound, font) = seedExistingAssets()
        val document = JSONObject().apply {
            put("format", "mikuray-ui-theme")
            put("version", 1)
            put("settings", JSONObject())
            put(
                "assets",
                JSONArray().apply {
                    put(JSONObject().apply {
                        put("id", "homeBanner")
                        put("fileName", "first.png")
                        put("base64", Base64.encodeToString("first".toByteArray(), Base64.NO_WRAP))
                    })
                    put(JSONObject().apply {
                        put("id", "homeBanner")
                        put("fileName", "second.png")
                        put("base64", Base64.encodeToString("second".toByteArray(), Base64.NO_WRAP))
                    })
                },
            )
        }
        val uri = registerTheme("/duplicate-id.mikutheme", document.toString().toByteArray(Charsets.UTF_8))

        val result = ThemeShareManager.importFrom(context, uri)

        assertTrue("Duplicate asset ID must fail import, got $result", result is ThemeShareManager.ImportResult.Error)
        assertTrue("Existing banner must remain intact", banner.exists())
        assertTrue("Existing sound must remain intact", sound.exists())
        assertTrue("Existing font must remain intact", font.exists())
    }
}
