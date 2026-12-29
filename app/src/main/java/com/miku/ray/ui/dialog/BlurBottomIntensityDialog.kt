package com.miku.ray.ui.dialog

import com.miku.ray.remixicon.R as RemixR
import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.SettingsChangeManager
import com.miku.ray.util.UiPrefSpecs
import com.miku.ray.util.WindowBlurUtils

class BlurBottomIntensityDialog @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : Preference(context, attrs) {

    private val radiusSpec = UiPrefSpecs.BLUR_BOTTOM_RADIUS
    private val alphaSpec = UiPrefSpecs.BLUR_BOTTOM_ALPHA

    private fun save(radius: Float, alpha: Int) {
        MmkvManager.encodeSettings(radiusSpec.key, radiusSpec.clamp(radius))
        MmkvManager.encodeSettings(alphaSpec.key, alphaSpec.clamp(alpha))
        SettingsChangeManager.notifyUiCustomizationChanged()
    }

    override fun onClick() {
        val originalRadius = MmkvManager.decodeSettingsFloat(radiusSpec.key, radiusSpec.default)
        val originalAlpha = MmkvManager.decodeSettingsInt(alphaSpec.key, alphaSpec.default)

        val dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_blur_bottom_intensity, null)
        val sliderRadius = dialogView.findViewById<Slider>(R.id.slider_blur_bottom_radius)
        val sliderAlpha = dialogView.findViewById<Slider>(R.id.slider_blur_bottom_alpha)

        sliderRadius.valueFrom = radiusSpec.min
        sliderRadius.valueTo = radiusSpec.max
        sliderRadius.stepSize = radiusSpec.step
        sliderRadius.value = radiusSpec.clamp(originalRadius)

        sliderAlpha.valueFrom = alphaSpec.min.toFloat()
        sliderAlpha.valueTo = alphaSpec.max.toFloat()
        sliderAlpha.stepSize = alphaSpec.step.toFloat()
        sliderAlpha.value = alphaSpec.clamp(originalAlpha).toFloat()

        val dialog = MaterialAlertDialogBuilder(context)
        .setTitle(R.string.pref_blur_bottom_intensity)
        .setIcon(RemixR.drawable.rmx_blur_line)
        .setView(dialogView)
        .setPositiveButton(android.R.string.ok, null)
        .setNeutralButton(R.string.reset, null)
        .setNegativeButton(android.R.string.cancel, null)
        .create()

        WindowBlurUtils.applyWindowBlur(dialog.window)
        dialog.show()

        sliderRadius.addOnChangeListener { _, value, fromUser ->
            if (fromUser) save(value, sliderAlpha.value.toInt())
        }
        sliderAlpha.addOnChangeListener { _, value, fromUser ->
            if (fromUser) save(sliderRadius.value, value.toInt())
        }

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val radius = radiusSpec.clamp(sliderRadius.value)
            val alpha = alphaSpec.clamp(sliderAlpha.value.toInt())
            save(radius, alpha)
            updateSummary(radius, alpha)
            dialog.dismiss()
        }

        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            val restoredRadius = radiusSpec.clamp(originalRadius)
            val restoredAlpha = alphaSpec.clamp(originalAlpha)
            save(restoredRadius, restoredAlpha)
            updateSummary(restoredRadius, restoredAlpha)
            dialog.dismiss()
        }

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val defaultRadius = radiusSpec.default
            val defaultAlpha = alphaSpec.default

            sliderRadius.value = defaultRadius
            sliderAlpha.value = defaultAlpha.toFloat()
            save(defaultRadius, defaultAlpha)
            updateSummary(defaultRadius, defaultAlpha)

            dialog.dismiss()
        }
    }

    fun updateSummary(radius: Float, alpha: Int) {
        summary = context.getString(R.string.summary_blur_bottom_intensity_value, radius, alpha)
    }
}
