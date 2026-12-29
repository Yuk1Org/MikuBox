package com.miku.ray.ui.dialog

import com.miku.ray.remixicon.R as RemixR
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import androidx.annotation.ColorInt
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.fragment.app.DialogFragment
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.handler.MmkvManager
import com.miku.ray.util.ThemeManager
import com.miku.ray.util.WindowBlurUtils
import com.miku.ray.util.getColorAttr

class ThemeColorDialog : DialogFragment() {

    companion object {
        const val TAG = "ThemeColorDialog"

        val THEME_KEYS = (1..16).map { it.toString() }

        fun contrastCheckedTint(@ColorInt swatch: Int): Int {
            val lightIcon = Color.WHITE
            val darkIcon = Color.parseColor("#FF121212")
            val lightContrast = ColorUtils.calculateContrast(lightIcon, swatch or 0xFF000000.toInt())
            val darkContrast = ColorUtils.calculateContrast(darkIcon, swatch or 0xFF000000.toInt())
            return if (darkContrast >= lightContrast) darkIcon else lightIcon
        }

        fun show(
            fragmentManager: androidx.fragment.app.FragmentManager,
            onApplied: () -> Unit = {},
        ) {
            val dialog = ThemeColorDialog()
            dialog.onAppliedCallback = onApplied
            dialog.show(fragmentManager, TAG)
        }
    }

    var onAppliedCallback: () -> Unit = {}

    override fun onStart() {
        super.onStart()
        WindowBlurUtils.applyWindowBlur(dialog?.window)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val view = LayoutInflater.from(requireContext())
        .inflate(R.layout.dialog_theme_color, null)

        val grid = view.findViewById<android.widget.GridLayout>(R.id.grid_theme_colors)

        val useCustom   = MmkvManager.decodeSettingsBool(AppConfig.PREF_USE_CUSTOM_COLOR, false)
        val savedColor  = MmkvManager.decodeSettingsInt(AppConfig.PREF_CUSTOM_COLOR, 0)
        val currentKey  = MmkvManager.decodeSettingsString(AppConfig.PREF_APP_THEME) ?: "8"

        THEME_KEYS.forEach { key ->
            val itemView = LayoutInflater.from(requireContext())
            .inflate(R.layout.item_theme_color, grid, false)

            val circle = itemView.findViewById<ImageView>(R.id.iv_color_circle)
            val check  = itemView.findViewById<ImageView>(R.id.iv_check)

            val isSelected = !useCustom && key == currentKey

            val styleRes = ThemeManager.getThemeStyleRes(key)
            val wrappedContext = ContextThemeWrapper(requireContext(), styleRes)
            val m3PrimaryColor = wrappedContext.getColorAttr("colorPrimary")

            applyCircleDrawable(circle, m3PrimaryColor, isSelected)

            check.visibility = if (isSelected) View.VISIBLE else View.GONE
            check.imageTintList = android.content.res.ColorStateList.valueOf(contrastCheckedTint(m3PrimaryColor))
            itemView.isSelected = isSelected
            itemView.contentDescription = swatchDescription(m3PrimaryColor)
            ViewCompat.setStateDescription(
                itemView,
                if (isSelected) requireContext().getString(R.string.a11y_selected) else null,
            )

            itemView.setOnClickListener {
                activity?.let { act -> ThemeManager.setAndSaveTheme(act, key) }
                onAppliedCallback()
                dismiss()
            }

            grid.addView(itemView)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val customItemView = LayoutInflater.from(requireContext())
            .inflate(R.layout.item_theme_color, grid, false)

            val customCircle = customItemView.findViewById<ImageView>(R.id.iv_color_circle)
            val customIcon   = customItemView.findViewById<ImageView>(R.id.iv_check)

            val isCustomSelected = useCustom && savedColor != 0
            val rawCustomColor   = if (savedColor != 0) savedColor else ContextCompat.getColor(requireContext(), R.color.teal_primary)

            val customOptions = DynamicColorsOptions.Builder()
            .setContentBasedSource(rawCustomColor)
            .build()
            val wrappedCustomContext = DynamicColors.wrapContextIfAvailable(requireContext(), customOptions)
            val m3CustomPrimary = wrappedCustomContext.getColorAttr("colorPrimary")

            applyCircleDrawable(customCircle, m3CustomPrimary, isCustomSelected)

            customIcon.setImageResource(RemixR.drawable.rmx_pencil_line)
            customIcon.visibility = View.VISIBLE
            customIcon.imageTintList = android.content.res.ColorStateList.valueOf(contrastCheckedTint(m3CustomPrimary))
            customItemView.isSelected = isCustomSelected
            customItemView.contentDescription = swatchDescription(m3CustomPrimary)
            ViewCompat.setStateDescription(
                customItemView,
                if (isCustomSelected) requireContext().getString(R.string.a11y_selected) else null,
            )

            customItemView.setOnClickListener {
                dismiss()
                CustomColorPickerDialog.show(
                    parentFragmentManager,
                    currentColor = rawCustomColor,
                    onApplied   = onAppliedCallback,
                )
            }

            grid.addView(customItemView)
        }

        return MaterialAlertDialogBuilder(requireContext())
        .setTitle(R.string.pref_theme_color_title)
        .setIcon(RemixR.drawable.rmx_palette_line)
        .setView(view)
        .setNegativeButton(android.R.string.cancel) { _, _ -> dismiss() }
        .create()
    }

    private fun applyCircleDrawable(view: ImageView, @ColorInt color: Int, selected: Boolean) {
        val drawable = GradientDrawable().apply {
            shape        = GradientDrawable.RECTANGLE
            cornerRadius = if (selected) dpToPx(16).toFloat() else dpToPx(100).toFloat()
            setColor(color)
        }
        view.background = drawable
    }

    private fun swatchDescription(@ColorInt color: Int): String =
        String.format("#%06X", 0xFFFFFF and color)

    private fun dpToPx(dp: Int): Int =
    (dp * resources.displayMetrics.density).toInt()
}
