package com.miku.ray.util

import android.content.Context
import android.content.res.Resources
import android.net.Uri
import android.util.Base64
import com.miku.ray.AppConfig
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.SettingsChangeManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.math.BigDecimal
import java.math.MathContext
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong

object ThemeShareManager {
    const val MIME_TYPE = "application/vnd.mikuray.theme+json"
    const val FILE_EXTENSION = ".mikutheme"


    private const val FORMAT = "mikuray-ui-theme"
    private const val FORMAT_VERSION = 1
    const val MAX_THEME_FILE_BYTES = 50L * 1024L * 1024L
    private const val MAX_ASSET_BYTES = 12L * 1024L * 1024L
    private const val FALLBACK_CUSTOM_DPI_MIN = 240
    private const val FALLBACK_CUSTOM_DPI_MAX = 640
    private val SOUND_EXTENSION_REGEX = Regex("^[a-z0-9]{1,8}$")

    fun snapToStep(value: Float, min: Float, max: Float, step: Float): Float {
        if (!value.isFinite() || !min.isFinite() || !max.isFinite() || min > max) {
            return if (min.isFinite()) min else 0f
        }
        val clamped = value.coerceIn(min, max)
        if (!step.isFinite() || step <= 0f) {
            return if (clamped == 0f) 0f else clamped
        }
        val minBd = BigDecimal(min.toString())
        val maxBd = BigDecimal(max.toString())
        val stepBd = BigDecimal(step.toString())
        val clampedBd = BigDecimal(clamped.toString())
        val maxSteps = floor(
            maxBd.subtract(minBd).divide(stepBd, MathContext.DECIMAL64).toDouble() + 1e-9
        ).toLong().coerceAtLeast(0L)
        val rawSteps = clampedBd.subtract(minBd)
            .divide(stepBd, MathContext.DECIMAL64)
            .toDouble()
            .roundToLong()
        val steps = rawSteps.coerceIn(0L, maxSteps)
        val snapped = minBd.add(stepBd.multiply(BigDecimal.valueOf(steps))).toFloat().coerceIn(min, max)
        return if (snapped == 0f) 0f else snapped
    }

    internal fun clampCustomDpi(
        dpi: Int,
        systemDpi: Int = runCatching { Resources.getSystem().displayMetrics.densityDpi }.getOrDefault(0),
    ): Int {
        if (dpi <= 0) return 0
        if (systemDpi <= 0) return dpi.coerceIn(FALLBACK_CUSTOM_DPI_MIN, FALLBACK_CUSTOM_DPI_MAX)
        val minDpi = (systemDpi * 0.75f).roundToInt().coerceAtLeast(1)
        val maxDpi = (systemDpi * 1.25f).roundToInt().coerceAtLeast(minDpi)
        return dpi.coerceIn(minDpi, maxDpi)
    }

    internal fun clampFontScale(fontScale: Float): Float {
        if (!fontScale.isFinite()) return AppConfig.FONT_SIZE_DEFAULT
        return fontScale.coerceIn(AppConfig.FONT_SIZE_MIN, AppConfig.FONT_SIZE_MAX)
    }

    private fun snapIntToStep(value: Int, min: Int, max: Int, step: Int): Int =
        snapToStep(value.toFloat(), min.toFloat(), max.toFloat(), step.toFloat()).toInt().coerceIn(min, max)

    private fun sanitizeIntSetting(key: String, value: Int): Int = when (key) {
        AppConfig.PREF_CUSTOM_DPI -> clampCustomDpi(value)
        AppConfig.PREF_BLUR_RADIUS -> value.coerceIn(2, 100)
        AppConfig.PREF_BLUR_ROUNDS -> value.coerceIn(1, 15)
        AppConfig.PREF_BLUR_BOTTOM_ALPHA -> value.coerceIn(0, 100)
        AppConfig.PREF_HOME_BANNER_HEIGHT -> snapIntToStep(
            value, AppConfig.HOME_BANNER_HEIGHT_MIN, AppConfig.HOME_BANNER_HEIGHT_MAX, 5
        )
        AppConfig.PREF_HEADER_TOP_ROW_PADDING -> value.coerceIn(
            AppConfig.HEADER_TOP_ROW_PADDING_MIN, AppConfig.HEADER_TOP_ROW_PADDING_MAX
        )
        AppConfig.PREF_SHEET_BANNER_DIM -> snapIntToStep(
            value, AppConfig.SHEET_BANNER_DIM_MIN, AppConfig.SHEET_BANNER_DIM_MAX, 5
        )
        AppConfig.PREF_SELECTED_BANNER_DIM -> snapIntToStep(
            value, AppConfig.SELECTED_BANNER_DIM_MIN, AppConfig.SELECTED_BANNER_DIM_MAX, 5
        )
        AppConfig.PREF_SNOWFLAKES_COUNT -> value.coerceIn(
            AppConfig.SNOWFLAKES_COUNT_MIN, AppConfig.SNOWFLAKES_COUNT_MAX
        )
        else -> value
    }

    private fun sanitizeFloatSetting(key: String, value: Float): Float = when (key) {
        AppConfig.PREF_APP_FONT_SIZE -> snapToStep(
            value, AppConfig.FONT_SIZE_MIN, AppConfig.FONT_SIZE_MAX, 0.05f
        )
        AppConfig.PREF_BLUR_BOTTOM_RADIUS -> snapToStep(value, 0f, 25f, 0.5f)
        AppConfig.PREF_SNOWFLAKES_SPEED -> snapToStep(
            value, AppConfig.SNOWFLAKES_SPEED_MIN, AppConfig.SNOWFLAKES_SPEED_MAX, 0.25f
        )
        AppConfig.PREF_SNOWFLAKES_SIZE -> snapToStep(
            value, AppConfig.SNOWFLAKES_SIZE_MIN, AppConfig.SNOWFLAKES_SIZE_MAX, 0.1f
        )
        AppConfig.PREF_SNOWFLAKES_OPACITY -> snapToStep(
            value, AppConfig.SNOWFLAKES_OPACITY_MIN, AppConfig.SNOWFLAKES_OPACITY_MAX, 0.05f
        )
        AppConfig.PREF_SNOWFLAKES_WIND -> snapToStep(
            value, AppConfig.SNOWFLAKES_WIND_MIN, AppConfig.SNOWFLAKES_WIND_MAX, 0.25f
        )
        AppConfig.PREF_SNOWFLAKES_LIFE -> snapToStep(
            value, AppConfig.SNOWFLAKES_LIFE_MIN, AppConfig.SNOWFLAKES_LIFE_MAX, 0.5f
        )
        AppConfig.PREF_PARTICLES_FRAME_DELAY -> snapToStep(
            value, AppConfig.PARTICLES_FRAME_DELAY_MIN, AppConfig.PARTICLES_FRAME_DELAY_MAX, 1f
        )
        AppConfig.PREF_PARTICLES_LINE_LENGTH -> snapToStep(
            value, AppConfig.PARTICLES_LINE_LENGTH_MIN, AppConfig.PARTICLES_LINE_LENGTH_MAX, 1f
        )
        AppConfig.PREF_PARTICLES_LINE_THICKNESS -> snapToStep(
            value, AppConfig.PARTICLES_LINE_THICKNESS_MIN, AppConfig.PARTICLES_LINE_THICKNESS_MAX, 0.5f
        )
        AppConfig.PREF_PARTICLES_RADIUS_MAX -> snapToStep(
            value, AppConfig.PARTICLES_RADIUS_MAX_MIN, AppConfig.PARTICLES_RADIUS_MAX_MAX, 0.5f
        )
        AppConfig.PREF_PARTICLES_RADIUS_MIN -> snapToStep(
            value, AppConfig.PARTICLES_RADIUS_MIN_MIN, AppConfig.PARTICLES_RADIUS_MIN_MAX, 0.5f
        )
        AppConfig.PREF_PARTICLES_DENSITY -> snapToStep(
            value, AppConfig.PARTICLES_DENSITY_MIN, AppConfig.PARTICLES_DENSITY_MAX, 5f
        )
        AppConfig.PREF_PARTICLES_SPEED_FACTOR -> snapToStep(
            value, AppConfig.PARTICLES_SPEED_FACTOR_MIN, AppConfig.PARTICLES_SPEED_FACTOR_MAX, 0.1f
        )
        AppConfig.PREF_BANNER_CHARACTER_WIDTH -> snapToStep(
            value, AppConfig.BANNER_CHARACTER_WIDTH_MIN, AppConfig.BANNER_CHARACTER_WIDTH_MAX, 1f
        )
        AppConfig.PREF_BANNER_CHARACTER_HEIGHT -> snapToStep(
            value, AppConfig.BANNER_CHARACTER_HEIGHT_MIN, AppConfig.BANNER_CHARACTER_HEIGHT_MAX, 1f
        )
        AppConfig.PREF_BANNER_CHARACTER_MARGIN_TOP -> snapToStep(
            value, AppConfig.BANNER_CHARACTER_MARGIN_TOP_MIN, AppConfig.BANNER_CHARACTER_MARGIN_TOP_MAX, 1f
        )
        AppConfig.PREF_BANNER_CHARACTER_MARGIN_BOTTOM -> snapToStep(
            value, AppConfig.BANNER_CHARACTER_MARGIN_BOTTOM_MIN, AppConfig.BANNER_CHARACTER_MARGIN_BOTTOM_MAX, 1f
        )
        AppConfig.PREF_BANNER_CHARACTER_MARGIN_END -> snapToStep(
            value, AppConfig.BANNER_CHARACTER_MARGIN_END_MIN, AppConfig.BANNER_CHARACTER_MARGIN_END_MAX, 1f
        )
        else -> value
    }

    private data class AssetSpec(
        val id: String,
        val preferenceKey: String,
        val filePrefix: String
    )

    private data class ValidatedAsset(
        val id: String,
        val fileName: String,
        val displayName: String,
        val bytes: ByteArray,
        val spec: AssetSpec? = null,
    )

    private data class StagedAssets(
        val directory: File,
        val files: Map<String, File>,
    )

    private data class CommittedAssets(
        val installedFiles: List<File>,
        val previousFiles: List<File>,
    )

    private val bannerAssets = listOf(
        AssetSpec("homeBanner", AppConfig.PREF_CUSTOM_HOME_BANNER_URI, "home_banner_"),
        AssetSpec("sheetBanner", AppConfig.PREF_CUSTOM_SHEET_BANNER_URI, "sheet_banner_"),
        AssetSpec("selectedBanner", AppConfig.PREF_SELECTED_BANNER_URI, "selected_banner_"),
        AssetSpec("profileBanner", AppConfig.PREF_PROFILE_BANNER_URI, "profile_banner_"),
        AssetSpec("themeBanner", AppConfig.PREF_CUSTOM_THEME_BANNER_URI, "theme_banner_"),
        AssetSpec("settingsCharacter", AppConfig.PREF_CUSTOM_BANNER_SETTINGS_CHARACTER_URI, "settings_character_")
    )

    private val soundAssets = listOf(
        AssetSpec("connectSound", AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI, "connect_sound_"),
        AssetSpec("disconnectSound", AppConfig.PREF_CUSTOM_DISCONNECT_SOUND_URI, "disconnect_sound_")
    )

    private val booleanKeys = setOf(
        AppConfig.PREF_TRAFFIC_ENABLED,
        AppConfig.PREF_SPEED_ENABLED,
        AppConfig.PREF_HIDE_DIRECT_TRAFFIC_NOTIFICATION,
        AppConfig.PREF_SHOW_GROUP_NAME_NOTIFICATION,
        AppConfig.PREF_NETWORK_SECURITY_ENABLED,
        AppConfig.PREF_DISABLE_SENSOR_TEXT,
        AppConfig.PREF_SHOW_ISP_INFO,
        AppConfig.PREF_SHOW_REALTIME_TRAFFIC_IP,
        AppConfig.PREF_CONFIRM_REMOVE,
        AppConfig.PREF_START_SCAN_IMMEDIATE,
        AppConfig.PREF_GROUP_ALL_DISPLAY,
        AppConfig.PREF_DOUBLE_COLUMN_DISPLAY,
        AppConfig.PREF_HIDE_SCROLL_BUTTONS,
        AppConfig.PREF_COMPACT_LIST_ACTIONS,
        AppConfig.PREF_FAB_EXTENDED,
        AppConfig.PREF_DYNAMIC_COLOR,
        AppConfig.PREF_DYNAMIC_COLOR_BANNER,
        AppConfig.PREF_TRUE_BLACK,
        AppConfig.PREF_USE_CUSTOM_COLOR,
        AppConfig.PREF_SHOW_SPLASH,
        AppConfig.PREF_APP_FONT_USE_CUSTOM,
        AppConfig.PREF_SEARCH_CHIP_GRADIENT,
        AppConfig.PREF_ENABLE_BLUR,
        AppConfig.PREF_USE_SYSTEM_BLUR,
        AppConfig.PREF_BLUR_BOTTOM_STATUS,
        AppConfig.PREF_BLUR_BOTTOM_BLOB_ANIM,
        AppConfig.PREF_DISABLE_HOME_BANNER,
        AppConfig.PREF_ENABLE_PARTICLES_SHEET,
        AppConfig.PREF_SHOW_QUICK_ACTIONS,
        AppConfig.PREF_ENABLE_SNOWFLAKES,
        AppConfig.PREF_SELECTED_BANNER_STYLE_ENABLED,
        AppConfig.PREF_SOUND_ON_CONNECT,
        AppConfig.PREF_TOOLBAR_CENTER_SUBTITLE_MODE
    )

    private val intKeys = setOf(
        AppConfig.PREF_CUSTOM_DPI,
        AppConfig.PREF_BLUR_RADIUS,
        AppConfig.PREF_BLUR_ROUNDS,
        AppConfig.PREF_BLUR_BOTTOM_ALPHA,
        AppConfig.PREF_HOME_BANNER_HEIGHT,
        AppConfig.PREF_HEADER_TOP_ROW_PADDING,
        AppConfig.PREF_SHEET_BANNER_DIM,
        AppConfig.PREF_SELECTED_BANNER_DIM,
        AppConfig.PREF_SNOWFLAKES_COUNT,
        AppConfig.PREF_BLUR_INTENSITY,
        AppConfig.PREF_BLUR_BOTTOM_INTENSITY,
        AppConfig.PREF_BANNER_COLOR,
        AppConfig.PREF_CUSTOM_COLOR
    )

    private val floatKeys = setOf(
        AppConfig.PREF_APP_FONT_SIZE,
        AppConfig.PREF_SNOWFLAKES_SPEED,
        AppConfig.PREF_SNOWFLAKES_SIZE,
        AppConfig.PREF_SNOWFLAKES_OPACITY,
        AppConfig.PREF_SNOWFLAKES_WIND,
        AppConfig.PREF_SNOWFLAKES_LIFE,
        AppConfig.PREF_PARTICLES_FRAME_DELAY,
        AppConfig.PREF_PARTICLES_LINE_LENGTH,
        AppConfig.PREF_PARTICLES_LINE_THICKNESS,
        AppConfig.PREF_PARTICLES_RADIUS_MAX,
        AppConfig.PREF_PARTICLES_RADIUS_MIN,
        AppConfig.PREF_PARTICLES_DENSITY,
        AppConfig.PREF_PARTICLES_SPEED_FACTOR,
        AppConfig.PREF_BANNER_CHARACTER_WIDTH,
        AppConfig.PREF_BANNER_CHARACTER_HEIGHT,
        AppConfig.PREF_BANNER_CHARACTER_MARGIN_TOP,
        AppConfig.PREF_BANNER_CHARACTER_MARGIN_BOTTOM,
        AppConfig.PREF_BANNER_CHARACTER_MARGIN_END,
        AppConfig.PREF_WEATHER_CUSTOM_LOCATION_LAT,
        AppConfig.PREF_WEATHER_CUSTOM_LOCATION_LON,
        AppConfig.PREF_BLUR_BOTTOM_RADIUS
    )

    private val stringKeys = setOf(
        AppConfig.PREF_LANGUAGE,
        AppConfig.PREF_APP_THEME,
        AppConfig.PREF_UI_MODE_NIGHT,
        AppConfig.PREF_BANNER_SETTINGS_CHARACTER,
        AppConfig.PREF_WEATHER_CUSTOM_LOCATION_NAME,
        AppConfig.PREF_ICON_SHAPE,
        AppConfig.PREF_ARROW_SHAPE,
        AppConfig.PREF_APP_ICON,
        AppConfig.PREF_CUSTOM_APP_NAME,
        AppConfig.PREF_CATEGORY_STYLE,
        AppConfig.PREF_GROUP_ALL_TAB_ICON,
        AppConfig.PREF_TAB_BADGE_LIMIT,
        AppConfig.PREF_APP_FONT,
        AppConfig.PREF_SEARCH_BAR_CHIP,
        AppConfig.PREF_WEATHER_USE_CELSIUS,
        AppConfig.PREF_WEATHER_CUSTOM_LOCATION,
        AppConfig.PREF_INDICATOR_STYLE,
        AppConfig.PREF_CUSTOM_PROFILE_NAME,
        AppConfig.PREF_PROFILE_BANNER_SHAPE,
        AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI,
        AppConfig.PREF_CUSTOM_DISCONNECT_SOUND_URI,
        AppConfig.PREF_CUSTOM_BANNER_SETTINGS_CHARACTER_URI
    )

    sealed class ImportResult {
        data class Success(val importedAssetCount: Int) : ImportResult()
        data class Error(val message: String) : ImportResult()
    }

    @Throws(IOException::class)
    fun exportTo(context: Context, destination: Uri) {
        val document = JSONObject().apply {
            put("format", FORMAT)
            put("version", FORMAT_VERSION)
            put("exportedAt", System.currentTimeMillis())
            put("settings", exportSettings())
            put("assets", exportAssets(context))
        }
        val encoded = document.toString().toByteArray(Charsets.UTF_8)
        if (encoded.size > MAX_THEME_FILE_BYTES) {
            throw IOException("The theme file exceeds the 50 MB size limit.")
        }
        context.contentResolver.openOutputStream(destination)?.use { output ->
            output.write(encoded)
        } ?: throw IOException("Unable to open the destination file.")
    }

    fun importFrom(context: Context, source: Uri): ImportResult {
        return try {
            val rawJson = context.contentResolver.openInputStream(source)?.use { input ->
                readThemeJsonBounded(input)
            } ?: return ImportResult.Error("Unable to read the theme file.")

            val document = JSONObject(rawJson)
            if (document.optString("format") != FORMAT || document.optInt("version") != FORMAT_VERSION) {
                return ImportResult.Error("This file is not a supported MikuBox theme.")
            }

            val assetsField = document.opt("assets")
            if (assetsField != null && assetsField != JSONObject.NULL && assetsField !is JSONArray) {
                return ImportResult.Error("The theme assets must be a JSON array.")
            }
            val settingsField = document.opt("settings")
            if (settingsField != null && settingsField != JSONObject.NULL && settingsField !is JSONObject) {
                return ImportResult.Error("The theme settings must be a JSON object.")
            }
            val validatedAssets = validateAssets(context, assetsField as? JSONArray ?: JSONArray())
            val staged = stageAssets(context, validatedAssets)
            val settingsSnapshot = snapshotSettings()
            val previousFont = backupCurrentFont(context, staged.directory)
            val previousFontName = CustomFontManager.getFontDisplayName()
            val previousFontEnabled =
                MmkvManager.decodeSettingsBool(AppConfig.PREF_APP_FONT_USE_CUSTOM, false)
            var committed: CommittedAssets? = null
            try {
                importSettings(settingsField as? JSONObject ?: JSONObject())
                committed = commitStagedAssets(
                    context = context,
                    staged = staged,
                    assets = validatedAssets,
                    settingsSnapshot = settingsSnapshot,
                )
                applyImportedTheme(context)
                MmkvManager.encodeSettings(AppConfig.PREF_WEATHER_CUSTOM_LOCATION_RAW_CACHED, "")
                committed.previousFiles.forEach { it.delete() }
            } catch (e: Exception) {
                restoreSettings(settingsSnapshot)
                runCatching {
                    committed?.installedFiles?.forEach { it.delete() }
                    if (previousFont != null && previousFont.exists()) {
                        CustomFontManager.restoreFontFile(context, previousFont, previousFontName)
                    } else {
                        CustomFontManager.clearFont(context)
                    }
                    MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_USE_CUSTOM, previousFontEnabled)
                    if (previousFontEnabled) {
                        CustomFontManager.applyGlobalOverride(context)
                    } else {
                        CustomFontManager.restoreGlobalOverride()
                    }
                }
                throw e
            } finally {
                staged.directory.deleteRecursively()
            }
            ImportResult.Success(validatedAssets.size)
        } catch (e: Exception) {
            ImportResult.Error(e.message ?: "The theme file is invalid or could not be imported.")
        }
    }

    private fun readThemeJsonBounded(input: InputStream): String {
        val chunks = ArrayList<ByteArray>()
        val chunkSize = 64 * 1024
        var total = 0L
        while (true) {
            // Read at most one byte past the remaining budget so an oversized
            // stream is detected without consuming or buffering the rest of it.
            val buffer = ByteArray(minOf(chunkSize.toLong(), (MAX_THEME_FILE_BYTES - total) + 1L).toInt())
            var filled = 0
            while (filled < buffer.size) {
                val read = input.read(buffer, filled, buffer.size - filled)
                if (read == -1) {
                    if (filled > 0) {
                        chunks.add(buffer.copyOf(filled))
                        total += filled
                    }
                    return decodeThemeJson(chunks, total)
                }
                filled += read
            }
            total += filled
            if (total > MAX_THEME_FILE_BYTES) {
                throw IOException("The theme file exceeds the 50 MB size limit.")
            }
            chunks.add(buffer)
        }
    }

    private fun decodeThemeJson(chunks: List<ByteArray>, totalBytes: Long): String {
        val bytes = if (chunks.size == 1 && chunks[0].size.toLong() == totalBytes) {
            chunks[0]
        } else {
            val joined = ByteArray(totalBytes.toInt())
            var offset = 0
            for (chunk in chunks) {
                System.arraycopy(chunk, 0, joined, offset, chunk.size)
                offset += chunk.size
            }
            joined
        }
        return String(bytes, Charsets.UTF_8)
    }

    private fun exportSettings(): JSONObject = JSONObject().apply {
        booleanKeys.forEach { key ->
            putTyped(key, "boolean", MmkvManager.decodeSettingsBool(key, defaultBooleanValue(key)))
        }
        intKeys.forEach { key -> putTyped(key, "int", MmkvManager.decodeSettingsInt(key, defaultIntValue(key))) }
        floatKeys.forEach { key -> putTyped(key, "float", MmkvManager.decodeSettingsFloat(key, defaultFloatValue(key))) }
        stringKeys.forEach { key ->
            MmkvManager.decodeSettingsString(key)?.let { putTyped(key, "string", it) }
        }
    }

    private fun defaultBooleanValue(key: String): Boolean = when (key) {
        AppConfig.PREF_CONFIRM_REMOVE -> true
        AppConfig.PREF_SOUND_ON_CONNECT -> true
        else -> false
    }

    private fun defaultIntValue(key: String): Int = when (key) {
        AppConfig.PREF_BLUR_RADIUS -> AppConfig.DEFAULT_BLUR_RADIUS
        AppConfig.PREF_BLUR_ROUNDS -> AppConfig.DEFAULT_BLUR_ROUNDS
        AppConfig.PREF_BLUR_BOTTOM_ALPHA -> AppConfig.DEFAULT_BLUR_BOTTOM_ALPHA
        AppConfig.PREF_HOME_BANNER_HEIGHT -> AppConfig.HOME_BANNER_HEIGHT_DEFAULT
        AppConfig.PREF_HEADER_TOP_ROW_PADDING -> AppConfig.HEADER_TOP_ROW_PADDING_DEFAULT
        AppConfig.PREF_SHEET_BANNER_DIM -> AppConfig.SHEET_BANNER_DIM_DEFAULT
        AppConfig.PREF_SELECTED_BANNER_DIM -> AppConfig.SELECTED_BANNER_DIM_DEFAULT
        AppConfig.PREF_SNOWFLAKES_COUNT -> AppConfig.SNOWFLAKES_COUNT_DEFAULT
        else -> 0
    }

    private fun defaultFloatValue(key: String): Float = when (key) {
        AppConfig.PREF_APP_FONT_SIZE -> AppConfig.FONT_SIZE_DEFAULT
        AppConfig.PREF_SNOWFLAKES_SPEED -> AppConfig.SNOWFLAKES_SPEED_DEFAULT
        AppConfig.PREF_SNOWFLAKES_SIZE -> AppConfig.SNOWFLAKES_SIZE_DEFAULT
        AppConfig.PREF_SNOWFLAKES_OPACITY -> AppConfig.SNOWFLAKES_OPACITY_DEFAULT
        AppConfig.PREF_SNOWFLAKES_WIND -> AppConfig.SNOWFLAKES_WIND_DEFAULT
        AppConfig.PREF_SNOWFLAKES_LIFE -> AppConfig.SNOWFLAKES_LIFE_DEFAULT
        AppConfig.PREF_PARTICLES_FRAME_DELAY -> AppConfig.PARTICLES_FRAME_DELAY_DEFAULT
        AppConfig.PREF_PARTICLES_LINE_LENGTH -> AppConfig.PARTICLES_LINE_LENGTH_DEFAULT
        AppConfig.PREF_PARTICLES_LINE_THICKNESS -> AppConfig.PARTICLES_LINE_THICKNESS_DEFAULT
        AppConfig.PREF_PARTICLES_RADIUS_MAX -> AppConfig.PARTICLES_RADIUS_MAX_DEFAULT
        AppConfig.PREF_PARTICLES_RADIUS_MIN -> AppConfig.PARTICLES_RADIUS_MIN_DEFAULT
        AppConfig.PREF_PARTICLES_DENSITY -> AppConfig.PARTICLES_DENSITY_DEFAULT
        AppConfig.PREF_PARTICLES_SPEED_FACTOR -> AppConfig.PARTICLES_SPEED_FACTOR_DEFAULT
        AppConfig.PREF_WEATHER_CUSTOM_LOCATION_LAT -> 0f
        AppConfig.PREF_WEATHER_CUSTOM_LOCATION_LON -> 0f
        AppConfig.PREF_BLUR_BOTTOM_RADIUS -> AppConfig.DEFAULT_BLUR_BOTTOM_RADIUS
        AppConfig.PREF_BANNER_CHARACTER_WIDTH -> AppConfig.BANNER_CHARACTER_WIDTH_DEFAULT
        AppConfig.PREF_BANNER_CHARACTER_HEIGHT -> AppConfig.BANNER_CHARACTER_HEIGHT_DEFAULT
        AppConfig.PREF_BANNER_CHARACTER_MARGIN_TOP -> AppConfig.BANNER_CHARACTER_MARGIN_TOP_DEFAULT
        AppConfig.PREF_BANNER_CHARACTER_MARGIN_BOTTOM -> AppConfig.BANNER_CHARACTER_MARGIN_BOTTOM_DEFAULT
        AppConfig.PREF_BANNER_CHARACTER_MARGIN_END -> AppConfig.BANNER_CHARACTER_MARGIN_END_DEFAULT
        else -> 0f
    }

    private fun defaultStringValue(key: String): String? = when (key) {
        AppConfig.PREF_ICON_SHAPE -> AppConfig.PREF_ICON_SHAPE_DEFAULT
        AppConfig.PREF_ARROW_SHAPE -> AppConfig.PREF_ARROW_SHAPE_DEFAULT
        AppConfig.PREF_PROFILE_BANNER_SHAPE -> AppConfig.PREF_PROFILE_BANNER_SHAPE_DEFAULT
        AppConfig.PREF_BANNER_SETTINGS_CHARACTER -> AppConfig.PREF_BANNER_SETTINGS_CHARACTER_DEFAULT
        else -> null
    }

    private fun JSONObject.putTyped(key: String, type: String, value: Any) {
        put(key, JSONObject().apply {
                put("type", type)
                put("value", value)
        })
    }

    @Throws(IOException::class)
    private fun exportAssets(context: Context): JSONArray = JSONArray().apply {
        (bannerAssets + soundAssets).forEach { spec ->
            assetFromUri(context, spec.id, spec.preferenceKey, spec.filePrefix)?.let(::put)
        }
        CustomFontManager.getFontFile(context)?.takeIf { it.exists() }?.let { file ->
            val bytes = file.inputStream().use(::readBoundedAsset)
            if (bytes != null) {
                put(JSONObject().apply {
                        put("id", "customFont")
                        put("displayName", CustomFontManager.getFontDisplayName() ?: file.name)
                        put("fileName", file.name)
                        put("base64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                })
            }
        }
    }

    @Throws(IOException::class)
    private fun assetFromUri(
        context: Context,
        id: String,
        preferenceKey: String,
        filePrefix: String
    ): JSONObject? {
        val uriString = MmkvManager.decodeSettingsString(preferenceKey).orEmpty()
        if (uriString.isBlank()) return null
        val uri = Uri.parse(uriString)
        val bytes = when (uri.scheme) {
            "file" -> File(uri.path.orEmpty()).takeIf { it.isFile }?.inputStream()?.use(::readBoundedAsset)
            else -> context.contentResolver.openInputStream(uri)?.use(::readBoundedAsset)
        } ?: return null
        return JSONObject().apply {
            put("id", id)
            put("fileName", "$filePrefix${System.currentTimeMillis()}.${if (id.endsWith("Sound")) "bin" else "jpg"}")
            put("base64", Base64.encodeToString(bytes, Base64.NO_WRAP))
        }
    }

    private fun readBoundedAsset(input: InputStream): ByteArray? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val toRead = minOf(buffer.size.toLong(), (MAX_ASSET_BYTES - total) + 1L).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read == -1) break
            total += read
            if (total > MAX_ASSET_BYTES) return null
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    @Throws(IOException::class)
    private fun validateAssets(context: Context, assets: JSONArray): List<ValidatedAsset> {
        val validated = ArrayList<ValidatedAsset>(assets.length())
        val seenIds = HashSet<String>()
        for (index in 0 until assets.length()) {
            val asset = assets.optJSONObject(index) ?: throw IOException("The theme asset at index $index is invalid.")
            val id = asset.optString("id")
            if (id !in (bannerAssets + soundAssets).map(AssetSpec::id) && id != "customFont") continue
            if (!seenIds.add(id)) {
                throw IOException("The theme contains duplicate asset '$id'.")
            }
            val bytes = decodeAsset(asset) ?: run {
                throw IOException("The theme asset '$id' is corrupt or exceeds the size limit.")
            }
            val fileName = asset.optString("fileName")
            if (id == "customFont") {
                val extension = fileName.substringAfterLast('.', "").lowercase()
                if (extension !in CustomFontManager.SUPPORTED_EXTENSIONS) {
                    throw IOException("The theme font '${fileName.ifBlank { "<unnamed>" }}' has an unsupported extension.")
                }
                validateFontBytes(context, extension, bytes)
            }
            val spec = (bannerAssets + soundAssets).firstOrNull { it.id == id }
            validated += ValidatedAsset(
                id = id,
                fileName = fileName,
                displayName = asset.optString("displayName"),
                bytes = bytes,
                spec = spec,
            )
        }
        return validated
    }

    private fun parseTypedInt(raw: Any?, fallback: Int): Int = when (raw) {
        is Int -> raw
        is Long -> if (raw in Int.MIN_VALUE..Int.MAX_VALUE) raw.toInt() else fallback
        is Number -> {
            val d = raw.toDouble()
            if (d.isFinite() && d == kotlin.math.floor(d) && d >= Int.MIN_VALUE && d <= Int.MAX_VALUE) {
                d.toInt()
            } else {
                fallback
            }
        }
        else -> fallback
    }

    private fun importSettings(settings: JSONObject) {
        // For every known setting key, apply the value from the theme file when present;
        // otherwise fall back to the default value instead of leaving the old value untouched.
        booleanKeys.forEach { key ->
            val typedValue = settings.optJSONObject(key)
            val value = if (typedValue != null && typedValue.optString("type") == "boolean") {
                (typedValue.opt("value") as? Boolean) ?: defaultBooleanValue(key)
            } else {
                defaultBooleanValue(key)
            }
            MmkvManager.encodeSettings(key, value)
        }
        intKeys.forEach { key ->
            val typedValue = settings.optJSONObject(key)
            val raw = if (typedValue != null && typedValue.optString("type") == "int") {
                parseTypedInt(typedValue.opt("value"), defaultIntValue(key))
            } else {
                defaultIntValue(key)
            }
            MmkvManager.encodeSettings(key, sanitizeIntSetting(key, raw))
        }
        floatKeys.forEach { key ->
            val typedValue = settings.optJSONObject(key)
            val raw = if (typedValue != null && typedValue.optString("type") == "float") {
                (typedValue.opt("value") as? Number)?.toFloat()?.takeIf { it.isFinite() }
                    ?: defaultFloatValue(key)
            } else {
                defaultFloatValue(key)
            }
            MmkvManager.encodeSettings(key, sanitizeFloatSetting(key, raw))
        }
        val particleRadiusMin = MmkvManager.decodeSettingsFloat(
            AppConfig.PREF_PARTICLES_RADIUS_MIN,
            AppConfig.PARTICLES_RADIUS_MIN_DEFAULT
        )
        val particleRadiusMax = MmkvManager.decodeSettingsFloat(
            AppConfig.PREF_PARTICLES_RADIUS_MAX,
            AppConfig.PARTICLES_RADIUS_MAX_DEFAULT
        )
        if (particleRadiusMin > particleRadiusMax) {
            MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_RADIUS_MIN, particleRadiusMax)
        }
        stringKeys.forEach { key ->
            val typedValue = settings.optJSONObject(key)
            val value = if (typedValue != null && typedValue.optString("type") == "string") {
                (typedValue.opt("value") as? String) ?: defaultStringValue(key)
            } else {
                defaultStringValue(key)
            }
            MmkvManager.encodeSettings(key, value)
        }
    }

    private fun validateFontBytes(context: Context, extension: String, bytes: ByteArray) {
        val directory = File(context.cacheDir, "theme_validate_${System.nanoTime()}").apply { mkdirs() }
        val file = File(directory, "font.$extension")
        try {
            file.writeBytes(bytes)
            if (!CustomFontManager.isValidFontFile(file)) {
                throw IOException("The theme font payload is corrupt or unsupported.")
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Throws(IOException::class)
    private fun stageAssets(context: Context, assets: List<ValidatedAsset>): StagedAssets {
        val stagingDirectory = File(context.cacheDir, "theme_import_${System.nanoTime()}").apply {
            if (!mkdirs()) throw IOException("Unable to create the theme staging directory.")
        }
        val stagedFiles = LinkedHashMap<String, File>()
        try {
            assets.forEachIndexed { index, asset ->
                val staged = File(stagingDirectory, "asset_$index")
                staged.writeBytes(asset.bytes)
                stagedFiles[asset.id] = staged
            }
        } catch (e: Exception) {
            stagingDirectory.deleteRecursively()
            throw IOException("Unable to stage the theme assets.", e)
        }
        return StagedAssets(stagingDirectory, stagedFiles)
    }

    @Throws(IOException::class)
    private fun commitStagedAssets(
        context: Context,
        staged: StagedAssets,
        assets: List<ValidatedAsset>,
        settingsSnapshot: Map<String, Any?>,
    ): CommittedAssets {
        val bannerDirectory = File(context.filesDir, "banners").apply { mkdirs() }
        val soundDirectory = File(context.filesDir, "sounds").apply { mkdirs() }
        val previousAssetFiles = (bannerAssets + soundAssets).mapNotNull { spec ->
            val previous = settingsSnapshot[spec.preferenceKey] as? String
            previous?.let { uriString -> localFileFor(context, uriString) }
        }.distinctBy { it.absolutePath }
        val installedFiles = mutableListOf<File>()
        var importedFont = false

        try {
            assets.forEach { asset ->
                val source = staged.files[asset.id]
                    ?: throw IOException("The staged theme asset '${asset.id}' is missing.")
                if (asset.id == "customFont") {
                    val extension = asset.fileName.substringAfterLast('.', "").lowercase()
                    val temporary = File(context.cacheDir, "theme_import_font.$extension")
                    source.copyTo(temporary, overwrite = true)
                    val restored = try {
                        CustomFontManager.restoreFontFile(
                            context,
                            temporary,
                            asset.displayName.ifBlank { null },
                        )
                    } finally {
                        temporary.delete()
                    }
                    if (restored == null) {
                        throw IOException("The theme font payload could not be restored.")
                    }
                    importedFont = true
                    installedFiles += restored
                } else {
                    val spec = asset.spec
                    if (spec == null) return@forEach
                    val isSound = spec in soundAssets
                    val extension = asset.fileName.substringAfterLast('.', if (isSound) "bin" else "jpg")
                        .lowercase()
                        .takeIf {
                            if (isSound) SOUND_EXTENSION_REGEX.matches(it)
                            else it in setOf("jpg", "jpeg", "png", "webp")
                        }
                        ?: if (isSound) "bin" else "jpg"
                    val destinationDirectory = if (isSound) soundDirectory else bannerDirectory
                    val destination = File(
                        destinationDirectory,
                        "${spec.filePrefix}${System.nanoTime()}_${installedFiles.size}.$extension",
                    )
                    source.copyTo(destination, overwrite = false)
                    installedFiles += destination
                    MmkvManager.encodeSettings(spec.preferenceKey, Uri.fromFile(destination).toString())
                }
            }
            val importedIds = assets.map { it.id }.toSet()
            (bannerAssets + soundAssets)
                .filter { it.id !in importedIds }
                .forEach { MmkvManager.encodeSettings(it.preferenceKey, "") }
            if (!importedFont) {
                CustomFontManager.clearFont(context)
                MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_USE_CUSTOM, false)
            } else {
                MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_USE_CUSTOM, true)
            }
        } catch (e: Exception) {
            installedFiles.forEach { it.delete() }
            throw IOException("Unable to apply the theme assets.", e)
        }

        return CommittedAssets(installedFiles.toList(), previousAssetFiles)
    }

    private fun snapshotSettings(): Map<String, Any?> {
        val snapshot = linkedMapOf<String, Any?>()
        stringKeys.forEach { key ->
            snapshot[key] = MmkvManager.decodeSettingsString(key)
        }
        snapshot[AppConfig.PREF_APP_FONT_CUSTOM_NAME] =
            MmkvManager.decodeSettingsString(AppConfig.PREF_APP_FONT_CUSTOM_NAME)
        (bannerAssets + soundAssets).forEach { spec ->
            snapshot[spec.preferenceKey] = MmkvManager.decodeSettingsString(spec.preferenceKey)
        }
        booleanKeys.forEach { key ->
            if (key in snapshot) return@forEach
            snapshot[key] = MmkvManager.decodeSettingsBool(key, defaultBooleanValue(key))
        }
        intKeys.forEach { key ->
            if (key in snapshot) return@forEach
            snapshot[key] = MmkvManager.decodeSettingsInt(key, defaultIntValue(key))
        }
        floatKeys.forEach { key ->
            if (key in snapshot) return@forEach
            snapshot[key] = MmkvManager.decodeSettingsFloat(key, defaultFloatValue(key))
        }
        return snapshot
    }

    private fun restoreSettings(snapshot: Map<String, Any?>) {
        snapshot.forEach { (key, value) ->
            when (value) {
                is Boolean -> MmkvManager.encodeSettings(key, value)
                is Int -> MmkvManager.encodeSettings(key, value)
                is Float -> MmkvManager.encodeSettings(key, value)
                is String -> MmkvManager.encodeSettings(key, value)
                null -> if (key in stringKeys || key == AppConfig.PREF_APP_FONT_CUSTOM_NAME ||
                    key in (bannerAssets + soundAssets).map(AssetSpec::preferenceKey)
                ) {
                    MmkvManager.encodeSettings(key, null as String?)
                }
            }
        }
    }

    @Throws(IOException::class)
    private fun backupCurrentFont(context: Context, directory: File): File? {
        val current = CustomFontManager.getFontFile(context)?.takeIf { it.isFile } ?: return null
        val backup = File(directory, "previous_font.${current.extension.ifBlank { "ttf" }}")
        try {
            current.copyTo(backup, overwrite = true)
        } catch (e: Exception) {
            throw IOException("Unable to back up the current theme font.", e)
        }
        return backup
    }

    private fun decodeAsset(asset: JSONObject): ByteArray? {
        return try {
            val encoded = asset.optString("base64")
            if (encoded.isBlank()) null else {
                Base64.decode(encoded, Base64.DEFAULT).takeIf { it.size <= MAX_ASSET_BYTES }
            }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun localFileFor(context: Context, uriString: String?): File? {
        return ManagedAssetFiles.managedFile(context, uriString, ManagedAssetFiles.BANNERS) ?:
            ManagedAssetFiles.managedFile(context, uriString, ManagedAssetFiles.SOUNDS)
    }

    private fun applyImportedTheme(context: Context) {
        CustomFontManager.getFontFile(context)?.let { _ ->
            if (MmkvManager.decodeSettingsBool(AppConfig.PREF_APP_FONT_USE_CUSTOM, false)) {
                CustomFontManager.applyGlobalOverride(context)
            }
        }
        // Writing PREF_APP_ICON / PREF_CUSTOM_APP_NAME alone doesn't change what's shown on the
        // launcher -- the actual icon/label come from an activity-alias that must be toggled via
        // LauncherAliasSwitcher, otherwise the imported icon/name silently has no visible effect.
        LauncherAliasSwitcher.applyAliases(
            context,
            LauncherAliasSwitcher.currentIconVariant(),
            LauncherAliasSwitcher.currentNameVariant()
        )
        SettingsChangeManager.notifyUiCustomizationChanged()
        SelectedProfileBannerController.notifyChanged(context)
    }
}
