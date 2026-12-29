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
import com.miku.ray.handler.SettingsChangeManager
import com.miku.ray.util.UiPrefSpecs
import com.miku.ray.util.WindowBlurUtils
import kotlin.math.roundToInt

class FontSizeSliderDialog @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : Preference(context, attrs) {

    private val spec = UiPrefSpecs.FONT_SIZE

    private fun Context.findActivity(): Activity? {
        var ctx = this
        while (ctx is ContextWrapper) {
            if (ctx is Activity) return ctx
            ctx = ctx.baseContext
        }
        return null
    }

    private fun formatPercent(scale: Float) = "${(scale * 100f).roundToInt()}%"

    override fun onClick() {
        context.findActivity() ?: return

        val savedScale = MmkvManager.decodeSettingsFloat(spec.key, spec.default)
        val currentScale = if (savedScale > 0f) savedScale else spec.default

        val dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_font_size_slider, null)
        val slider = dialogView.findViewById<Slider>(R.id.slider_font_size)
        val preview = dialogView.findViewById<TextView>(R.id.text_font_size_preview)

        slider.valueFrom = spec.min
        slider.valueTo = spec.max
        slider.stepSize = spec.step
        slider.value = spec.clamp(currentScale)
        preview.text = context.getString(R.string.pref_font_size_preview_format, formatPercent(slider.value))
        preview.textSize = 17f * slider.value

        slider.addOnChangeListener { _, value, _ ->
            preview.text = context.getString(R.string.pref_font_size_preview_format, formatPercent(value))
            preview.textSize = 17f * value
        }

        val dialog = MaterialAlertDialogBuilder(context)
        .setTitle(R.string.pref_font_size)
        .setIcon(RemixR.drawable.rmx_font_size)
        .setView(dialogView)
        .setPositiveButton(android.R.string.ok) { _, _ ->
            val clamped = spec.clamp(slider.value)
            val valueToSave = if (clamped == spec.default) spec.default else clamped

            MmkvManager.encodeSettings(spec.key, valueToSave)
            summary = formatPercent(valueToSave)

            SettingsChangeManager.requestRecreate()
        }
        .setNeutralButton(R.string.reset, null)
        .setNegativeButton(android.R.string.cancel, null)
        .create()

        WindowBlurUtils.applyWindowBlur(dialog.window)
        dialog.show()

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val default = spec.default
            slider.value = default
            preview.text = context.getString(R.string.pref_font_size_preview_format, formatPercent(default))
            preview.textSize = 17f * default

            MmkvManager.encodeSettings(spec.key, default)
            summary = formatPercent(default)

            dialog.dismiss()
            SettingsChangeManager.requestRecreate()
        }
    }
}
