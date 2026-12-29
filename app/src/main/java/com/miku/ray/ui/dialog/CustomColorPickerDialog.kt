package com.miku.ray.ui.dialog

import com.miku.ray.remixicon.R as RemixR
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.TextView
import androidx.fragment.app.DialogFragment
import androidx.core.widget.NestedScrollView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.skydoves.colorpickerview.ColorPickerView
import com.skydoves.colorpickerview.listeners.ColorEnvelopeListener
import com.skydoves.colorpickerview.sliders.BrightnessSlideBar
import com.miku.ray.R
import com.miku.ray.util.ThemeManager
import com.miku.ray.util.WindowBlurUtils
import java.util.Locale

class CappedNestedScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : NestedScrollView(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density
        val minCap = (180 * density).toInt()
        val maxHeight = (resources.displayMetrics.heightPixels * 0.62f).toInt().coerceAtLeast(minCap)
        val mode = MeasureSpec.getMode(heightMeasureSpec)
        val size = MeasureSpec.getSize(heightMeasureSpec)
        val cappedSize = if (mode == MeasureSpec.UNSPECIFIED) maxHeight else minOf(size, maxHeight)
        val cappedMode = if (mode == MeasureSpec.EXACTLY) MeasureSpec.EXACTLY else MeasureSpec.AT_MOST
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(cappedSize, cappedMode))
    }
}

class CustomColorPickerDialog : DialogFragment() {

    companion object {
        const val TAG = "CustomColorPickerDialog"

        fun show(
            fragmentManager: androidx.fragment.app.FragmentManager,
            currentColor: Int = Color.parseColor("#6750A4"),
            onApplied: () -> Unit = {},
        ) {
            CustomColorPickerDialog().apply {
                arguments = Bundle().apply { putInt("current_color", currentColor) }
                onAppliedCallback = onApplied
            }.show(fragmentManager, TAG)
        }
    }

    var onAppliedCallback: () -> Unit = {}
    private var selectedColor: Int = Color.parseColor("#6750A4")

    override fun onStart() {
        super.onStart()
        WindowBlurUtils.applyWindowBlur(dialog?.window)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val initialColor = arguments?.getInt("current_color") ?: selectedColor
        selectedColor = initialColor

        val view = layoutInflater.inflate(R.layout.dialog_custom_color_picker, null)

        val colorPickerView = view.findViewById<ColorPickerView>(R.id.color_picker_view)
        val brightnessSlideBar = view.findViewById<BrightnessSlideBar>(R.id.brightness_slide_bar)
        val preview = view.findViewById<View>(R.id.view_color_preview)
        val hexView = view.findViewById<TextView>(R.id.tv_color_hex)

        preview.clipToOutline = true
        preview.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(target: View, outline: Outline) {
                val radius = 12f * target.resources.displayMetrics.density
                outline.setRoundRect(0, 0, target.width, target.height, radius)
            }
        }
        bindPreview(preview, hexView, initialColor)

        colorPickerView.post {
            runCatching { colorPickerView.selectByHsvColor(initialColor) }
            bindPreview(preview, hexView, selectedColor)
        }

        colorPickerView.setColorListener(ColorEnvelopeListener { envelope, _ ->
            bindPreview(preview, hexView, envelope.color)
        })
        colorPickerView.attachBrightnessSlider(brightnessSlideBar)

        return MaterialAlertDialogBuilder(requireContext())
        .setTitle(R.string.pref_custom_color_title)
        .setIcon(RemixR.drawable.rmx_palette_line)
        .setView(view)
        .setPositiveButton(android.R.string.ok) { _, _ ->
            activity?.let { ThemeManager.saveCustomColor(it, selectedColor) }
            onAppliedCallback()
        }
        .setNegativeButton(android.R.string.cancel, null)
        .setNeutralButton(R.string.pref_custom_color_reset) { _, _ ->
            activity?.let { ThemeManager.clearCustomColor(it) }
            onAppliedCallback()
        }
        .create()
    }

    private fun bindPreview(preview: View, hexView: TextView, color: Int) {
        selectedColor = color
        val swatch = (preview.background as? GradientDrawable) ?: GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12f * preview.resources.displayMetrics.density
        }
        swatch.setColor(color)
        preview.background = swatch
        hexView.text = String.format(Locale.US, "#%06X", 0xFFFFFF and color)
    }
}
