package com.miku.ray.ui.dialog

import com.miku.ray.remixicon.R as RemixR
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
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
import com.miku.ray.util.UiPrefSpecs
import com.miku.ray.util.UiPrefSpecs.FloatSliderSpec
import com.miku.ray.util.WindowBlurUtils
import java.util.Locale

class ParticlesSettingsDialog @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : Preference(context, attrs) {

    private data class SliderParam(
        val spec: FloatSliderSpec,
        val labelRes: Int,
        val decimalPlaces: Int,
        val unitSuffix: String,
        val labelViewId: Int,
        val sliderViewId: Int
    )

    private val params = listOf(
        SliderParam(
            spec = UiPrefSpecs.PARTICLES_FRAME_DELAY,
            labelRes = R.string.particles_slider_frame_delay_label,
            decimalPlaces = 0,
            unitSuffix = " ms",
            labelViewId = R.id.text_label_frame_delay,
            sliderViewId = R.id.slider_frame_delay
        ),
        SliderParam(
            spec = UiPrefSpecs.PARTICLES_LINE_LENGTH,
            labelRes = R.string.particles_slider_line_length_label,
            decimalPlaces = 0,
            unitSuffix = " dp",
            labelViewId = R.id.text_label_line_length,
            sliderViewId = R.id.slider_line_length
        ),
        SliderParam(
            spec = UiPrefSpecs.PARTICLES_LINE_THICKNESS,
            labelRes = R.string.particles_slider_line_thickness_label,
            decimalPlaces = 1,
            unitSuffix = " dp",
            labelViewId = R.id.text_label_line_thickness,
            sliderViewId = R.id.slider_line_thickness
        ),
        SliderParam(
            spec = UiPrefSpecs.PARTICLES_RADIUS_MAX,
            labelRes = R.string.particles_slider_radius_max_label,
            decimalPlaces = 1,
            unitSuffix = " dp",
            labelViewId = R.id.text_label_radius_max,
            sliderViewId = R.id.slider_radius_max
        ),
        SliderParam(
            spec = UiPrefSpecs.PARTICLES_RADIUS_MIN,
            labelRes = R.string.particles_slider_radius_min_label,
            decimalPlaces = 1,
            unitSuffix = " dp",
            labelViewId = R.id.text_label_radius_min,
            sliderViewId = R.id.slider_radius_min
        ),
        SliderParam(
            spec = UiPrefSpecs.PARTICLES_DENSITY,
            labelRes = R.string.particles_slider_density_label,
            decimalPlaces = 0,
            unitSuffix = "",
            labelViewId = R.id.text_label_density,
            sliderViewId = R.id.slider_density
        ),
        SliderParam(
            spec = UiPrefSpecs.PARTICLES_SPEED_FACTOR,
            labelRes = R.string.particles_slider_speed_factor_label,
            decimalPlaces = 1,
            unitSuffix = "x",
            labelViewId = R.id.text_label_speed_factor,
            sliderViewId = R.id.slider_speed_factor
        )
    )

    private fun Context.findActivity(): Activity? {
        var ctx = this
        while (ctx is ContextWrapper) {
            if (ctx is Activity) return ctx
            ctx = ctx.baseContext
        }
        return null
    }

    private fun format(param: SliderParam, value: Float): String {
        return if (param.decimalPlaces > 0) {
            String.format(Locale.getDefault(), "%.${param.decimalPlaces}f%s", value, param.unitSuffix)
        } else {
            "${value.toInt()}${param.unitSuffix}"
        }
    }

    private fun labelText(param: SliderParam, value: Float): String {
        return "${context.getString(param.labelRes)}: ${format(param, value)}"
    }

    private fun currentValue(param: SliderParam): Float =
        param.spec.clamp(MmkvManager.decodeSettingsFloat(param.spec.key, param.spec.default))

    private fun saveAll(sliders: List<Pair<SliderParam, Slider>>) {
        val values = sliders.associate { (param, slider) -> param.spec.key to param.spec.clamp(slider.value) }
        val radiusMax = values[UiPrefSpecs.PARTICLES_RADIUS_MAX.key] ?: UiPrefSpecs.PARTICLES_RADIUS_MAX.default
        val radiusMin = values[UiPrefSpecs.PARTICLES_RADIUS_MIN.key] ?: UiPrefSpecs.PARTICLES_RADIUS_MIN.default
        val (normalizedMin, normalizedMax) = UiPrefSpecs.normalizeParticleRadii(radiusMin, radiusMax)
        values.forEach { (key, value) ->
            val toSave = when (key) {
                UiPrefSpecs.PARTICLES_RADIUS_MAX.key -> normalizedMax
                UiPrefSpecs.PARTICLES_RADIUS_MIN.key -> normalizedMin
                else -> value
            }
            MmkvManager.encodeSettings(key, toSave)
        }
    }

    override fun onClick() {
        val activity = context.findActivity() ?: return

        val dialogView = LayoutInflater.from(context)
        .inflate(R.layout.dialog_particles_settings, null)

        val sliders = params.map { param ->
            val label = dialogView.findViewById<TextView>(param.labelViewId)
            val slider = dialogView.findViewById<Slider>(param.sliderViewId)
            val current = currentValue(param)

            slider.valueFrom = param.spec.min
            slider.valueTo = param.spec.max
            slider.stepSize = param.spec.step
            slider.value = current
            label.text = labelText(param, current)

            slider.addOnChangeListener { _, value, _ ->
                label.text = labelText(param, value)
            }
            param to slider
        }

        val dialog = MaterialAlertDialogBuilder(context)
        .setTitle(title)
        .setIcon(RemixR.drawable.rmx_sparkling_line)
        .setView(dialogView)
        .setPositiveButton(android.R.string.ok) { _, _ ->
            saveAll(sliders)
        }
        .setNeutralButton(R.string.reset, null)
        .setNegativeButton(android.R.string.cancel, null)
        .create()

        WindowBlurUtils.applyWindowBlur(dialog.window)
        dialog.show()

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            sliders.forEach { (param, slider) ->
                slider.value = param.spec.default
                dialogView.findViewById<TextView>(param.labelViewId).text =
                labelText(param, param.spec.default)
                MmkvManager.encodeSettings(param.spec.key, param.spec.default)
            }

            dialog.dismiss()
        }
    }
}
