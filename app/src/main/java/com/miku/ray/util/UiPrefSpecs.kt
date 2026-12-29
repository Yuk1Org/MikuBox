package com.miku.ray.util

import android.content.res.Resources
import com.miku.ray.AppConfig
import java.math.BigDecimal
import java.math.MathContext
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Single source of truth for every slider-backed preference: bounds, steps,
 * defaults and the clamp/snap policy shared by dialogs, theme import/export,
 * Activity theme wrappers and custom views.
 */
object UiPrefSpecs {

    const val BLUR_RADIUS_MIN = 2
    const val BLUR_RADIUS_MAX = 100
    const val BLUR_RADIUS_DEFAULT = AppConfig.DEFAULT_BLUR_RADIUS

    const val BLUR_ROUNDS_MIN = 1
    const val BLUR_ROUNDS_MAX = 15
    const val BLUR_ROUNDS_DEFAULT = AppConfig.DEFAULT_BLUR_ROUNDS

    const val BLUR_BOTTOM_RADIUS_MIN = 0f
    const val BLUR_BOTTOM_RADIUS_MAX = 25f
    const val BLUR_BOTTOM_RADIUS_STEP = 0.5f
    const val BLUR_BOTTOM_RADIUS_DEFAULT = AppConfig.DEFAULT_BLUR_BOTTOM_RADIUS

    const val BLUR_BOTTOM_ALPHA_MIN = 0
    const val BLUR_BOTTOM_ALPHA_MAX = 100
    const val BLUR_BOTTOM_ALPHA_STEP = 1
    const val BLUR_BOTTOM_ALPHA_DEFAULT = AppConfig.DEFAULT_BLUR_BOTTOM_ALPHA

    const val DPI_PERCENT_MIN = 75f
    const val DPI_PERCENT_MAX = 125f
    const val DPI_PERCENT_STEP = 5f
    const val DPI_PERCENT_DEFAULT = 100f

    const val FALLBACK_CUSTOM_DPI_MIN = 240
    const val FALLBACK_CUSTOM_DPI_MAX = 640

    data class FloatSliderSpec(
        val key: String,
        val min: Float,
        val max: Float,
        val step: Float,
        val default: Float,
    ) {
        fun clamp(value: Float): Float = snapToStep(value, min, max, step)
    }

    data class IntSliderSpec(
        val key: String,
        val min: Int,
        val max: Int,
        val step: Int,
        val default: Int,
    ) {
        fun clamp(value: Int): Int = snapIntToStep(value, min, max, step)
    }

    val BLUR_RADIUS = IntSliderSpec(
        key = AppConfig.PREF_BLUR_RADIUS,
        min = BLUR_RADIUS_MIN,
        max = BLUR_RADIUS_MAX,
        step = 1,
        default = BLUR_RADIUS_DEFAULT,
    )
    val BLUR_ROUNDS = IntSliderSpec(
        key = AppConfig.PREF_BLUR_ROUNDS,
        min = BLUR_ROUNDS_MIN,
        max = BLUR_ROUNDS_MAX,
        step = 1,
        default = BLUR_ROUNDS_DEFAULT,
    )
    val BLUR_BOTTOM_RADIUS = FloatSliderSpec(
        key = AppConfig.PREF_BLUR_BOTTOM_RADIUS,
        min = BLUR_BOTTOM_RADIUS_MIN,
        max = BLUR_BOTTOM_RADIUS_MAX,
        step = BLUR_BOTTOM_RADIUS_STEP,
        default = BLUR_BOTTOM_RADIUS_DEFAULT,
    )
    val BLUR_BOTTOM_ALPHA = IntSliderSpec(
        key = AppConfig.PREF_BLUR_BOTTOM_ALPHA,
        min = BLUR_BOTTOM_ALPHA_MIN,
        max = BLUR_BOTTOM_ALPHA_MAX,
        step = BLUR_BOTTOM_ALPHA_STEP,
        default = BLUR_BOTTOM_ALPHA_DEFAULT,
    )
    val DPI_PERCENT = FloatSliderSpec(
        key = AppConfig.PREF_CUSTOM_DPI,
        min = DPI_PERCENT_MIN,
        max = DPI_PERCENT_MAX,
        step = DPI_PERCENT_STEP,
        default = DPI_PERCENT_DEFAULT,
    )
    val FONT_SIZE = FloatSliderSpec(
        key = AppConfig.PREF_APP_FONT_SIZE,
        min = AppConfig.FONT_SIZE_MIN,
        max = AppConfig.FONT_SIZE_MAX,
        step = 0.05f,
        default = AppConfig.FONT_SIZE_DEFAULT,
    )
    val HOME_BANNER_HEIGHT = IntSliderSpec(
        key = AppConfig.PREF_HOME_BANNER_HEIGHT,
        min = AppConfig.HOME_BANNER_HEIGHT_MIN,
        max = AppConfig.HOME_BANNER_HEIGHT_MAX,
        step = 5,
        default = AppConfig.HOME_BANNER_HEIGHT_DEFAULT,
    )
    val HEADER_TOP_ROW_PADDING = IntSliderSpec(
        key = AppConfig.PREF_HEADER_TOP_ROW_PADDING,
        min = AppConfig.HEADER_TOP_ROW_PADDING_MIN,
        max = AppConfig.HEADER_TOP_ROW_PADDING_MAX,
        step = 1,
        default = AppConfig.HEADER_TOP_ROW_PADDING_DEFAULT,
    )
    val SHEET_BANNER_DIM = IntSliderSpec(
        key = AppConfig.PREF_SHEET_BANNER_DIM,
        min = AppConfig.SHEET_BANNER_DIM_MIN,
        max = AppConfig.SHEET_BANNER_DIM_MAX,
        step = 5,
        default = AppConfig.SHEET_BANNER_DIM_DEFAULT,
    )
    val SELECTED_BANNER_DIM = IntSliderSpec(
        key = AppConfig.PREF_SELECTED_BANNER_DIM,
        min = AppConfig.SELECTED_BANNER_DIM_MIN,
        max = AppConfig.SELECTED_BANNER_DIM_MAX,
        step = 5,
        default = AppConfig.SELECTED_BANNER_DIM_DEFAULT,
    )
    val SNOWFLAKES_SPEED = FloatSliderSpec(
        key = AppConfig.PREF_SNOWFLAKES_SPEED,
        min = AppConfig.SNOWFLAKES_SPEED_MIN,
        max = AppConfig.SNOWFLAKES_SPEED_MAX,
        step = 0.25f,
        default = AppConfig.SNOWFLAKES_SPEED_DEFAULT,
    )
    val SNOWFLAKES_COUNT = IntSliderSpec(
        key = AppConfig.PREF_SNOWFLAKES_COUNT,
        min = AppConfig.SNOWFLAKES_COUNT_MIN,
        max = AppConfig.SNOWFLAKES_COUNT_MAX,
        step = 1,
        default = AppConfig.SNOWFLAKES_COUNT_DEFAULT,
    )
    val SNOWFLAKES_SIZE = FloatSliderSpec(
        key = AppConfig.PREF_SNOWFLAKES_SIZE,
        min = AppConfig.SNOWFLAKES_SIZE_MIN,
        max = AppConfig.SNOWFLAKES_SIZE_MAX,
        step = 0.1f,
        default = AppConfig.SNOWFLAKES_SIZE_DEFAULT,
    )
    val SNOWFLAKES_OPACITY = FloatSliderSpec(
        key = AppConfig.PREF_SNOWFLAKES_OPACITY,
        min = AppConfig.SNOWFLAKES_OPACITY_MIN,
        max = AppConfig.SNOWFLAKES_OPACITY_MAX,
        step = 0.05f,
        default = AppConfig.SNOWFLAKES_OPACITY_DEFAULT,
    )
    val SNOWFLAKES_WIND = FloatSliderSpec(
        key = AppConfig.PREF_SNOWFLAKES_WIND,
        min = AppConfig.SNOWFLAKES_WIND_MIN,
        max = AppConfig.SNOWFLAKES_WIND_MAX,
        step = 0.25f,
        default = AppConfig.SNOWFLAKES_WIND_DEFAULT,
    )
    val SNOWFLAKES_LIFE = FloatSliderSpec(
        key = AppConfig.PREF_SNOWFLAKES_LIFE,
        min = AppConfig.SNOWFLAKES_LIFE_MIN,
        max = AppConfig.SNOWFLAKES_LIFE_MAX,
        step = 0.5f,
        default = AppConfig.SNOWFLAKES_LIFE_DEFAULT,
    )
    val PARTICLES_FRAME_DELAY = FloatSliderSpec(
        key = AppConfig.PREF_PARTICLES_FRAME_DELAY,
        min = AppConfig.PARTICLES_FRAME_DELAY_MIN,
        max = AppConfig.PARTICLES_FRAME_DELAY_MAX,
        step = 1f,
        default = AppConfig.PARTICLES_FRAME_DELAY_DEFAULT,
    )
    val PARTICLES_LINE_LENGTH = FloatSliderSpec(
        key = AppConfig.PREF_PARTICLES_LINE_LENGTH,
        min = AppConfig.PARTICLES_LINE_LENGTH_MIN,
        max = AppConfig.PARTICLES_LINE_LENGTH_MAX,
        step = 1f,
        default = AppConfig.PARTICLES_LINE_LENGTH_DEFAULT,
    )
    val PARTICLES_LINE_THICKNESS = FloatSliderSpec(
        key = AppConfig.PREF_PARTICLES_LINE_THICKNESS,
        min = AppConfig.PARTICLES_LINE_THICKNESS_MIN,
        max = AppConfig.PARTICLES_LINE_THICKNESS_MAX,
        step = 0.5f,
        default = AppConfig.PARTICLES_LINE_THICKNESS_DEFAULT,
    )
    val PARTICLES_RADIUS_MAX = FloatSliderSpec(
        key = AppConfig.PREF_PARTICLES_RADIUS_MAX,
        min = AppConfig.PARTICLES_RADIUS_MAX_MIN,
        max = AppConfig.PARTICLES_RADIUS_MAX_MAX,
        step = 0.5f,
        default = AppConfig.PARTICLES_RADIUS_MAX_DEFAULT,
    )
    val PARTICLES_RADIUS_MIN = FloatSliderSpec(
        key = AppConfig.PREF_PARTICLES_RADIUS_MIN,
        min = AppConfig.PARTICLES_RADIUS_MIN_MIN,
        max = AppConfig.PARTICLES_RADIUS_MIN_MAX,
        step = 0.5f,
        default = AppConfig.PARTICLES_RADIUS_MIN_DEFAULT,
    )
    val PARTICLES_DENSITY = FloatSliderSpec(
        key = AppConfig.PREF_PARTICLES_DENSITY,
        min = AppConfig.PARTICLES_DENSITY_MIN,
        max = AppConfig.PARTICLES_DENSITY_MAX,
        step = 5f,
        default = AppConfig.PARTICLES_DENSITY_DEFAULT,
    )
    val PARTICLES_SPEED_FACTOR = FloatSliderSpec(
        key = AppConfig.PREF_PARTICLES_SPEED_FACTOR,
        min = AppConfig.PARTICLES_SPEED_FACTOR_MIN,
        max = AppConfig.PARTICLES_SPEED_FACTOR_MAX,
        step = 0.1f,
        default = AppConfig.PARTICLES_SPEED_FACTOR_DEFAULT,
    )
    val BANNER_CHARACTER_WIDTH = FloatSliderSpec(
        key = AppConfig.PREF_BANNER_CHARACTER_WIDTH,
        min = AppConfig.BANNER_CHARACTER_WIDTH_MIN,
        max = AppConfig.BANNER_CHARACTER_WIDTH_MAX,
        step = 1f,
        default = AppConfig.BANNER_CHARACTER_WIDTH_DEFAULT,
    )
    val BANNER_CHARACTER_HEIGHT = FloatSliderSpec(
        key = AppConfig.PREF_BANNER_CHARACTER_HEIGHT,
        min = AppConfig.BANNER_CHARACTER_HEIGHT_MIN,
        max = AppConfig.BANNER_CHARACTER_HEIGHT_MAX,
        step = 1f,
        default = AppConfig.BANNER_CHARACTER_HEIGHT_DEFAULT,
    )
    val BANNER_CHARACTER_MARGIN_TOP = FloatSliderSpec(
        key = AppConfig.PREF_BANNER_CHARACTER_MARGIN_TOP,
        min = AppConfig.BANNER_CHARACTER_MARGIN_TOP_MIN,
        max = AppConfig.BANNER_CHARACTER_MARGIN_TOP_MAX,
        step = 1f,
        default = AppConfig.BANNER_CHARACTER_MARGIN_TOP_DEFAULT,
    )
    val BANNER_CHARACTER_MARGIN_BOTTOM = FloatSliderSpec(
        key = AppConfig.PREF_BANNER_CHARACTER_MARGIN_BOTTOM,
        min = AppConfig.BANNER_CHARACTER_MARGIN_BOTTOM_MIN,
        max = AppConfig.BANNER_CHARACTER_MARGIN_BOTTOM_MAX,
        step = 1f,
        default = AppConfig.BANNER_CHARACTER_MARGIN_BOTTOM_DEFAULT,
    )
    val BANNER_CHARACTER_MARGIN_END = FloatSliderSpec(
        key = AppConfig.PREF_BANNER_CHARACTER_MARGIN_END,
        min = AppConfig.BANNER_CHARACTER_MARGIN_END_MIN,
        max = AppConfig.BANNER_CHARACTER_MARGIN_END_MAX,
        step = 1f,
        default = AppConfig.BANNER_CHARACTER_MARGIN_END_DEFAULT,
    )

    val INT_SLIDER_SPECS: List<IntSliderSpec> = listOf(
        BLUR_RADIUS,
        BLUR_ROUNDS,
        BLUR_BOTTOM_ALPHA,
        HOME_BANNER_HEIGHT,
        HEADER_TOP_ROW_PADDING,
        SHEET_BANNER_DIM,
        SELECTED_BANNER_DIM,
        SNOWFLAKES_COUNT,
    )

    val FLOAT_SLIDER_SPECS: List<FloatSliderSpec> = listOf(
        BLUR_BOTTOM_RADIUS,
        DPI_PERCENT,
        FONT_SIZE,
        SNOWFLAKES_SPEED,
        SNOWFLAKES_SIZE,
        SNOWFLAKES_OPACITY,
        SNOWFLAKES_WIND,
        SNOWFLAKES_LIFE,
        PARTICLES_FRAME_DELAY,
        PARTICLES_LINE_LENGTH,
        PARTICLES_LINE_THICKNESS,
        PARTICLES_RADIUS_MAX,
        PARTICLES_RADIUS_MIN,
        PARTICLES_DENSITY,
        PARTICLES_SPEED_FACTOR,
        BANNER_CHARACTER_WIDTH,
        BANNER_CHARACTER_HEIGHT,
        BANNER_CHARACTER_MARGIN_TOP,
        BANNER_CHARACTER_MARGIN_BOTTOM,
        BANNER_CHARACTER_MARGIN_END,
    )

    private val intSpecsByKey: Map<String, IntSliderSpec> = INT_SLIDER_SPECS.associateBy { it.key }
    private val floatSpecsByKey: Map<String, FloatSliderSpec> = FLOAT_SLIDER_SPECS.associateBy { it.key }

    fun intSpec(key: String): IntSliderSpec? = intSpecsByKey[key]

    fun floatSpec(key: String): FloatSliderSpec? = floatSpecsByKey[key]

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

    fun snapIntToStep(value: Int, min: Int, max: Int, step: Int): Int =
        snapToStep(value.toFloat(), min.toFloat(), max.toFloat(), step.toFloat())
            .roundToInt()
            .coerceIn(min, max)

    fun isOnTick(value: Float, min: Float, step: Float): Boolean {
        if (!value.isFinite() || !step.isFinite() || step <= 0f) return false
        val diff = BigDecimal(value.toString())
            .subtract(BigDecimal(min.toString()), MathContext.DECIMAL64)
        val quotient = diff.divide(BigDecimal(step.toString()), MathContext.DECIMAL64).toDouble()
        return abs(round(quotient) - quotient) < 0.0001
    }

    fun clampCustomDpi(
        dpi: Int,
        systemDpi: Int = runCatching { Resources.getSystem().displayMetrics.densityDpi }.getOrDefault(0),
    ): Int {
        if (dpi <= 0) return 0
        if (systemDpi <= 0) return dpi.coerceIn(FALLBACK_CUSTOM_DPI_MIN, FALLBACK_CUSTOM_DPI_MAX)
        val minDpi = (systemDpi * 0.75f).roundToInt().coerceAtLeast(1)
        val maxDpi = (systemDpi * 1.25f).roundToInt().coerceAtLeast(minDpi)
        return dpi.coerceIn(minDpi, maxDpi)
    }

    fun clampFontScale(fontScale: Float): Float {
        if (!fontScale.isFinite()) return FONT_SIZE.default
        return FONT_SIZE.clamp(fontScale)
    }

    fun customDpiToPercent(
        savedDpi: Int,
        systemDpi: Int = runCatching { Resources.getSystem().displayMetrics.densityDpi }.getOrDefault(0),
    ): Float {
        val base = if (systemDpi > 0) systemDpi else FALLBACK_CUSTOM_DPI_MIN
        val currentDpi = if (savedDpi > 0) clampCustomDpi(savedDpi, systemDpi) else base
        return DPI_PERCENT.clamp(currentDpi * 100f / base)
    }

    fun percentToCustomDpi(
        percent: Float,
        systemDpi: Int = runCatching { Resources.getSystem().displayMetrics.densityDpi }.getOrDefault(0),
    ): Int {
        val clampedPercent = DPI_PERCENT.clamp(percent)
        if (clampedPercent == 100f) return 0
        val base = if (systemDpi > 0) systemDpi else FALLBACK_CUSTOM_DPI_MIN
        val raw = (clampedPercent / 100f * base).roundToInt()
        return clampCustomDpi(raw, systemDpi)
    }

    /** Keeps particle radius bounds ordered exactly like theme import does. */
    fun normalizeParticleRadii(radiusMin: Float, radiusMax: Float): Pair<Float, Float> {
        val clampedMax = PARTICLES_RADIUS_MAX.clamp(radiusMax)
        val clampedMin = PARTICLES_RADIUS_MIN.clamp(radiusMin)
        return if (clampedMin > clampedMax) clampedMax to clampedMax else clampedMin to clampedMax
    }
}
