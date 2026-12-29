package com.miku.ray.ui.dialog

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.handler.MmkvManager
import com.miku.ray.remixicon.R as RemixR
import com.miku.ray.util.UiPrefSpecs
import com.miku.ray.util.UiPrefSpecs.FloatSliderSpec
import com.miku.ray.util.WindowBlurUtils
import java.util.Locale

class SnowflakesSettingsDialog @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : Preference(context, attrs) {

    private val speedSpec = UiPrefSpecs.SNOWFLAKES_SPEED
    private val countSpec = UiPrefSpecs.SNOWFLAKES_COUNT
    private val sizeSpec = UiPrefSpecs.SNOWFLAKES_SIZE
    private val opacitySpec = UiPrefSpecs.SNOWFLAKES_OPACITY
    private val windSpec = UiPrefSpecs.SNOWFLAKES_WIND
    private val lifeSpec = UiPrefSpecs.SNOWFLAKES_LIFE

    private fun format(value: Float): String = String.format(Locale.US, "%.2f", value)
    private fun formatPercent(value: Float): String = "${(value * 100f).toInt()}%"

    private fun currentFloat(spec: FloatSliderSpec): Float =
        spec.clamp(MmkvManager.decodeSettingsFloat(spec.key, spec.default))

    private fun currentCount(): Float =
        countSpec.clamp(MmkvManager.decodeSettingsInt(countSpec.key, countSpec.default)).toFloat()

    private fun values(): FloatArray = floatArrayOf(
        currentFloat(speedSpec),
        currentCount(),
        currentFloat(sizeSpec),
        currentFloat(opacitySpec),
        currentFloat(windSpec),
        currentFloat(lifeSpec)
    )

    private fun bindSlider(slider: Slider, spec: FloatSliderSpec, value: Float) {
        slider.valueFrom = spec.min
        slider.valueTo = spec.max
        slider.stepSize = spec.step
        slider.value = value
    }

    private fun bindCountSlider(slider: Slider, value: Float) {
        slider.valueFrom = countSpec.min.toFloat()
        slider.valueTo = countSpec.max.toFloat()
        slider.stepSize = countSpec.step.toFloat()
        slider.value = value
    }

    private fun updateSummary() {
        val v = values()
        summary = context.getString(
            R.string.snowflakes_settings_summary_value,
            format(v[0]), v[1].toInt(), format(v[2]), formatPercent(v[3]), format(v[4]), format(v[5])
        )
    }

    override fun onClick() {
        val current = values()
        val dialogView = LayoutInflater.from(context)
        .inflate(R.layout.dialog_snowflakes_settings, null)
        val speedSlider = dialogView.findViewById<Slider>(R.id.slider_snowflakes_speed)
        val countSlider = dialogView.findViewById<Slider>(R.id.slider_snowflakes_count)
        val sizeSlider = dialogView.findViewById<Slider>(R.id.slider_snowflakes_size)
        val opacitySlider = dialogView.findViewById<Slider>(R.id.slider_snowflakes_opacity)
        val windSlider = dialogView.findViewById<Slider>(R.id.slider_snowflakes_wind)
        val lifeSlider = dialogView.findViewById<Slider>(R.id.slider_snowflakes_life)
        val speedValue = dialogView.findViewById<TextView>(R.id.text_snowflakes_speed_value)
        val countValue = dialogView.findViewById<TextView>(R.id.text_snowflakes_count_value)
        val sizeValue = dialogView.findViewById<TextView>(R.id.text_snowflakes_size_value)
        val opacityValue = dialogView.findViewById<TextView>(R.id.text_snowflakes_opacity_value)
        val windValue = dialogView.findViewById<TextView>(R.id.text_snowflakes_wind_value)
        val lifeValue = dialogView.findViewById<TextView>(R.id.text_snowflakes_life_value)

        bindSlider(speedSlider, speedSpec, current[0])
        bindCountSlider(countSlider, current[1])
        bindSlider(sizeSlider, sizeSpec, current[2])
        bindSlider(opacitySlider, opacitySpec, current[3])
        bindSlider(windSlider, windSpec, current[4])
        bindSlider(lifeSlider, lifeSpec, current[5])

        fun refreshValues() {
            speedValue.text = context.getString(R.string.snowflakes_speed_value, format(speedSlider.value))
            countValue.text = context.getString(R.string.snowflakes_count_value, countSlider.value.toInt())
            sizeValue.text = context.getString(R.string.snowflakes_size_value, format(sizeSlider.value))
            opacityValue.text = context.getString(R.string.snowflakes_opacity_value, formatPercent(opacitySlider.value))
            windValue.text = context.getString(R.string.snowflakes_wind_value, format(windSlider.value))
            lifeValue.text = context.getString(R.string.snowflakes_life_value, format(lifeSlider.value))
        }
        refreshValues()
        listOf(speedSlider, countSlider, sizeSlider, opacitySlider, windSlider, lifeSlider).forEach { slider ->
            slider.addOnChangeListener { _, _, _ -> refreshValues() }
        }

        val dialog = MaterialAlertDialogBuilder(context)
        .setTitle(R.string.snowflakes_settings_title)
        .setIcon(RemixR.drawable.rmx_sparkling_line)
        .setView(dialogView)
        .setPositiveButton(android.R.string.ok) { _, _ ->
            MmkvManager.encodeSettings(speedSpec.key, speedSpec.clamp(speedSlider.value))
            MmkvManager.encodeSettings(countSpec.key, countSpec.clamp(countSlider.value.toInt()))
            MmkvManager.encodeSettings(sizeSpec.key, sizeSpec.clamp(sizeSlider.value))
            MmkvManager.encodeSettings(opacitySpec.key, opacitySpec.clamp(opacitySlider.value))
            MmkvManager.encodeSettings(windSpec.key, windSpec.clamp(windSlider.value))
            MmkvManager.encodeSettings(lifeSpec.key, lifeSpec.clamp(lifeSlider.value))
            updateSummary()
        }
        .setNeutralButton(R.string.reset, null)
        .setNegativeButton(android.R.string.cancel, null)
        .create()
        WindowBlurUtils.applyWindowBlur(dialog.window)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            MmkvManager.encodeSettings(speedSpec.key, speedSpec.default)
            MmkvManager.encodeSettings(countSpec.key, countSpec.default)
            MmkvManager.encodeSettings(sizeSpec.key, sizeSpec.default)
            MmkvManager.encodeSettings(opacitySpec.key, opacitySpec.default)
            MmkvManager.encodeSettings(windSpec.key, windSpec.default)
            MmkvManager.encodeSettings(lifeSpec.key, lifeSpec.default)
            updateSummary()
            dialog.dismiss()
        }
    }

    override fun onAttached() {
        super.onAttached()
        updateSummary()
    }
}
