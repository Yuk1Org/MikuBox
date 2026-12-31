package com.miku.ray.ui.main

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.miku.ray.util.getColorAttr
import com.miku.ray.util.getActivity
import com.miku.ray.util.showBlur
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.miku.ray.MikuRouting
import com.miku.ray.R

/** Slide first, resize second. Cancelling a transition always starts from its visible frame. */
class RoutingModeView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : com.miku.ray.blurview.BlurView(context, attrs) {
    private val modes = listOf("rule", "global", "direct")
    private val track = FrameLayout(context)
    private val indicator = View(context)
    private val labels = mutableListOf<TextView>()
    private val coveredLabels = mutableListOf<TextView>()
    private val coveredRow = LinearLayout(context)
    private val clipHost = PillClipLayout(context)
    private val exit = TextView(context)
    private var state = MikuRouting.State("rule", null, emptyList())
    var onSelectionChanged: (() -> Unit)? = null

    /** Opens the profile's strategy-group screen (a second tap on Rule). */
    var onOpenGroups: (() -> Unit)? = null
    var selectionVersion = 0L
        private set
    private var shownMode: String? = null
    private var animation: ValueAnimator? = null
    private var generation = 0
    private var picker: androidx.appcompat.app.AlertDialog? = null
    private var primary = color(androidx.appcompat.R.attr.colorPrimary)
    private var textColor = color(com.google.android.material.R.attr.colorOnSurface)
    private var selectedTextColor = color(com.google.android.material.R.attr.colorOnPrimary)
    private fun color(attr: Int) = context.getColorAttr(attr)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun shape(fill: Int, radius: Int) = GradientDrawable().apply { setColor(fill); cornerRadius = dp(radius).toFloat() }

    init {
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        addView(column, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        setPadding(dp(6), dp(6), dp(6), dp(6))
        background = shape(context.getColorAttr("colorCard"), 28)
        elevation = dp(3).toFloat()
        clipToOutline = true
        column.addView(track, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(60) - dp(6) * 2))
        indicator.background = shape(primary, 22)
        track.addView(indicator, indicatorLayoutParams())
        val row = LinearLayout(context)
        track.addView(row, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        listOf(R.string.mihomo_mode_rule, R.string.mihomo_mode_global, R.string.mihomo_mode_direct).forEachIndexed { index, title ->
            val label = TextView(context).apply {
                setText(title); gravity = Gravity.CENTER; textSize = 14f
                setTextColor(textColor); isClickable = true; isFocusable = true
                // N15: these tabs are created in code, so without an id they
                // only ever appear in screen-reader trees and uiautomator
                // dumps as anonymous text — give them stable ones.
                id = when (index) {
                    0 -> R.id.routing_mode_tab_rule
                    1 -> R.id.routing_mode_tab_global
                    else -> R.id.routing_mode_tab_direct
                }
                setOnClickListener { chooseMode(modes[index]) }
            }
            labels += label
            row.addView(label, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            val coveredLabel = TextView(context).apply {
                setText(title); gravity = Gravity.CENTER; textSize = 14f
                setTextColor(selectedTextColor)
                isClickable = false; isFocusable = false
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            coveredLabels += coveredLabel
            coveredRow.addView(coveredLabel, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        }
        coveredRow.isClickable = false
        coveredRow.isFocusable = false
        clipHost.isClickable = false
        clipHost.isFocusable = false
        clipHost.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        clipHost.addView(coveredRow, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        track.addView(clipHost, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        exit.apply {
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(dp(18), 0, dp(18), 0)
            textSize = 14f; setTextColor(textColor)
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            isClickable = true; isFocusable = true
            setOnClickListener { showExits() }
            visibility = GONE
        }
        column.addView(exit, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0))
        track.addOnLayoutChangeListener { _, l, _, r, _, oldL, _, oldR, _ ->
            if (r - l != oldR - oldL && r > l) {
                cancelAnimation()
                placeIndicator(state.mode)
                setExpanded(opensPicker(state.mode), false)
                refreshLabelAppearance(settled = true)
            }
        }
    }

    /** Use the same palette as the home cards and selected subscription tab. */
    fun refreshTheme() {
        primary = color(androidx.appcompat.R.attr.colorPrimary)
        textColor = color(com.google.android.material.R.attr.colorOnSurface)
        selectedTextColor = color(com.google.android.material.R.attr.colorOnPrimary)
        background = shape(context.getColorAttr("colorCard"), 28)
        indicator.background = shape(primary, 22)
        exit.setTextColor(textColor)
        refreshLabelAppearance(settled = animation == null)
    }

    fun render(value: MikuRouting.State) {
        state = value
        exit.text = value.exit ?: context.getString(R.string.mihomo_select_exit)
        exit.contentDescription = context.getString(R.string.mihomo_global_exit, exit.text)
        val first = shownMode == null
        if (shownMode != value.mode) transition(value.mode, !first)
    }

    /** Only global mode unfolds the second row: it carries the GLOBAL exit. */
    private fun opensPicker(mode: String) = mode == "global"

    private fun chooseMode(mode: String) {
        if (state.mode == mode) {
            when {
                opensPicker(mode) -> showExits()
                // The groups belong to the profile, not to the mode bar, so
                // they open their own screen (see [onOpenGroups]).
                mode == "rule" -> onOpenGroups?.invoke()
            }
            return
        }
        if (MikuRouting.impl?.mode(mode) != true) { failure(); return }
        selectionVersion++
        onSelectionChanged?.invoke()
        render(state.copy(mode = mode))
    }

    private fun modeIndex(mode: String) = modes.indexOf(mode).coerceAtLeast(0)

    private fun visualIndex(position: Int) =
        if (layoutDirection == LAYOUT_DIRECTION_RTL) modes.lastIndex - position else position

    private fun segmentLeft(position: Int): Int {
        val width = track.width
        if (width <= 0) return 0
        return visualIndex(position) * width / modes.size
    }

    private fun segmentRight(position: Int): Int {
        val width = track.width
        if (width <= 0) return 0
        val visual = visualIndex(position)
        return if (visual == modes.lastIndex) width else (visual + 1) * width / modes.size
    }

    private fun placeIndicator(mode: String) {
        val position = modeIndex(mode)
        val left = segmentLeft(position)
        val right = segmentRight(position)
        indicator.layoutParams = indicatorLayoutParams((right - left).coerceAtLeast(0))
        indicator.translationX = left.toFloat()
    }

    @SuppressLint("RtlHardcoded")
    private fun indicatorLayoutParams(width: Int = 0) =
        FrameLayout.LayoutParams(width, LayoutParams.MATCH_PARENT).apply { gravity = Gravity.LEFT }

    private fun indicatorBounds(): Pair<Float, Float> {
        val left = indicator.left + indicator.translationX
        return left to (left + indicator.width)
    }

    private fun labelBounds(label: View): Pair<Float, Float> {
        var left = 0
        var current: View? = label
        while (current != null && current !== track) {
            left += current.left
            current = current.parent as? View
        }
        return left.toFloat() to (left + label.width).toFloat()
    }

    private fun coverage(label: View): Float {
        if (indicator.width <= 0 || label.width <= 0) return if (label.isSelected) 1f else 0f
        val (indicatorLeft, indicatorRight) = indicatorBounds()
        val (labelLeft, labelRight) = labelBounds(label)
        val overlap = (minOf(labelRight, indicatorRight) - maxOf(labelLeft, indicatorLeft)).coerceAtLeast(0f)
        return (overlap / label.width.toFloat()).coerceIn(0f, 1f)
    }

    private fun refreshLabelAppearance(settled: Boolean) {
        labels.forEachIndexed { index, label ->
            val covered = coverage(label)
            if (label.currentTextColor != textColor) label.setTextColor(textColor)
            val active = if (settled) modes[index] == shownMode else covered > 0.5f
            label.isSelected = active
            val style = if (active) Typeface.BOLD else Typeface.NORMAL
            label.setTypeface(null, style)
            androidx.core.view.ViewCompat.setStateDescription(
                label,
                if (active) context.getString(R.string.mihomo_mode_selected) else null,
            )
            coveredLabels.getOrNull(index)?.let { coveredLabel ->
                coveredLabel.text = label.text
                coveredLabel.gravity = label.gravity
                coveredLabel.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, label.textSize)
                if (coveredLabel.currentTextColor != selectedTextColor) {
                    coveredLabel.setTextColor(selectedTextColor)
                }
                coveredLabel.setTypeface(label.typeface)
            }
        }
        syncCoveredClip()
    }

    private fun syncCoveredClip() {
        val left = indicator.left + indicator.translationX
        val right = left + indicator.width
        clipHost.pillLeft = left
        clipHost.pillRight = right
        clipHost.pillRadius = dp(22).toFloat()
        val clipBottom = if (clipHost.height > 0) clipHost.height else track.height
        clipHost.clipBounds = Rect(
            left.toInt(),
            0,
            right.toInt().coerceAtLeast(left.toInt()),
            clipBottom.coerceAtLeast(0),
        )
        clipHost.invalidate()
    }

    private fun cancelAnimation() { generation++; animation?.cancel(); animation = null }

    private fun transition(mode: String, animate: Boolean) {
        cancelAnimation()
        shownMode = mode
        if (!animate || track.width == 0) {
            placeIndicator(mode)
            setExpanded(opensPicker(mode), false)
            refreshLabelAppearance(settled = true)
            return
        }
        refreshLabelAppearance(settled = false)
        val token = generation
        val startLeft = indicator.left + indicator.translationX
        val startWidth = indicator.width.toFloat().coerceAtLeast(1f)
        val endLeft = segmentLeft(modeIndex(mode)).toFloat()
        val endWidth = (segmentRight(modeIndex(mode)) - segmentLeft(modeIndex(mode))).toFloat().coerceAtLeast(1f)
        animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 230
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                val fraction = it.animatedValue as Float
                val left = startLeft + (endLeft - startLeft) * fraction
                val width = startWidth + (endWidth - startWidth) * fraction
                indicator.layoutParams = indicator.layoutParams.apply { this.width = width.toInt().coerceAtLeast(1) }
                indicator.translationX = left - indicator.left
                refreshLabelAppearance(settled = false)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (token == generation) {
                        placeIndicator(mode)
                        refreshLabelAppearance(settled = true)
                        setExpanded(opensPicker(mode), true)
                    }
                }
            })
            start()
        }
    }

    private fun setExpanded(expanded: Boolean, animate: Boolean) {
        // N13: the expanded exit row is the panel's tap target; 28dp fell
        // short of the 48dp minimum touch-target size.
        val expandedHeight = dp(48)
        val end = if (expanded) expandedHeight else 0
        val start = exit.layoutParams.height
        exit.isEnabled = expanded
        if (expanded || start > 0) exit.visibility = VISIBLE
        fun frame(height: Int) {
            exit.layoutParams = exit.layoutParams.apply { this.height = height }
            exit.alpha = (height.toFloat() / expandedHeight).coerceIn(0f, 1f)
        }
        if (!animate || start == end) {
            frame(end); exit.visibility = if (expanded) VISIBLE else GONE
            return
        }
        val token = generation
        animation = ValueAnimator.ofInt(start, end).apply {
            duration = 200
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { frame(it.animatedValue as Int) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (token == generation && !expanded) exit.visibility = GONE
                }
            })
            start()
        }
    }

    private fun showExits() {
        val current = MikuRouting.impl?.state() ?: return
        render(current)
        if (current.options.isEmpty()) { failure(); return }
        present(R.string.mihomo_choose_exit, ExitPickerPanel(
            context.getActivity() ?: context,
            current,
            ExitRegion.measuredRegions(),
        ) { option ->
            if (MikuRouting.impl?.exit(option.name) == true) {
                selectionVersion++
                onSelectionChanged?.invoke()
                MikuRouting.impl?.state()?.let(::render)
                picker?.dismiss()
            } else failure()
        })
    }

    /** Shared dialog chrome: host theme, rounded card, and a bounded list height. */
    private fun present(title: Int, panel: View) {
        picker?.dismiss()
        // Resolve from the host page: the dialog overlay can supply different
        // default list/checkmark colours, especially for custom/dynamic themes.
        val host = context.getActivity() ?: context
        val foreground = host.getColorAttr(com.google.android.material.R.attr.colorOnSurface)
        val dialogBackground = com.google.android.material.shape.MaterialShapeDrawable(
            com.google.android.material.shape.ShapeAppearanceModel.builder()
                .setAllCornerSizes(dp(28).toFloat()).build(),
        ).apply { fillColor = ColorStateList.valueOf(host.getColorAttr("colorCard")) }
        picker = MaterialAlertDialogBuilder(host)
            .setBackground(dialogBackground)
            .setBackgroundInsetTop(0)
            .setBackgroundInsetBottom(0)
            .setTitle(title)
            .setView(panel)
            .setNegativeButton(android.R.string.cancel, null).showBlur().also { dialog ->
                // Measure the complete dialog with a height ceiling. A fixed
                // window height leaves empty space below short lists because
                // AlertDialog's panels wrap their content independently.
                val bars = androidx.core.view.ViewCompat.getRootWindowInsets(this)
                    ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                val usableHeight = resources.displayMetrics.heightPixels -
                    (bars?.top ?: 0) - (bars?.bottom ?: 0)
                dialog.findViewById<View>(androidx.appcompat.R.id.parentPanel)?.let { panel ->
                    val parent = panel.parent as ViewGroup
                    val index = parent.indexOfChild(panel)
                    val params = panel.layoutParams
                    val maxHeight = (usableHeight * 0.8f).toInt()
                    val boundedContent = object : FrameLayout(host) {
                        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                            val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                                maxHeight
                            } else minOf(maxHeight, MeasureSpec.getSize(heightMeasureSpec))
                            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
                        }
                    }
                    parent.removeView(panel)
                    boundedContent.addView(panel, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                    parent.addView(boundedContent, index, params)
                }
                dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.setTextColor(foreground)
                dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)?.apply {
                    setTextColor(host.getColorAttr(com.google.android.material.R.attr.colorOnSecondaryContainer))
                    backgroundTintList = ColorStateList.valueOf(host.getColorAttr(com.google.android.material.R.attr.colorSecondaryContainer))
                }
            }
    }

    private fun failure() = Toast.makeText(context, R.string.mihomo_mode_failed, Toast.LENGTH_SHORT).show()
    override fun onDetachedFromWindow() {
        cancelAnimation(); picker?.dismiss(); picker = null
        super.onDetachedFromWindow()
    }

    private inner class PillClipLayout(context: Context) : FrameLayout(context) {
        var pillLeft = 0f
        var pillRight = 0f
        var pillRadius = 0f
        private val clipPath = Path()
        private val clipRect = RectF()

        override fun dispatchDraw(canvas: Canvas) {
            if (pillRight <= pillLeft || height <= 0) return
            clipRect.set(pillLeft, 0f, pillRight, height.toFloat())
            clipPath.reset()
            clipPath.addRoundRect(clipRect, pillRadius, pillRadius, Path.Direction.CW)
            val save = canvas.save()
            canvas.clipPath(clipPath)
            super.dispatchDraw(canvas)
            canvas.restoreToCount(save)
        }
    }
}
