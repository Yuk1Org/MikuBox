package com.miku.ray.ui.main

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.ViewCompat
import com.miku.ray.R
import com.miku.ray.util.getColorAttr

/**
 * Tab content root that paints indicator-covered and uncovered pixels in two
 * clipped passes. A single blended label color never appears mid-slide.
 */
class TabPillMaskLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    private val pill = RectF()
    private val pillPath = Path()
    private var pillRadius = 0f
    private var maskActive = false

    fun setIndicatorMask(left: Float, top: Float, right: Float, bottom: Float, radius: Float) {
        val nextRadius = radius.coerceAtLeast(0f)
        val unchanged = maskActive &&
            pill.left == left &&
            pill.top == top &&
            pill.right == right &&
            pill.bottom == bottom &&
            pillRadius == nextRadius
        if (unchanged) return
        pill.set(left, top, right, bottom)
        pillRadius = nextRadius
        maskActive = pill.width() > 0f && pill.height() > 0f
        invalidate()
    }

    fun clearIndicatorMask() {
        if (!maskActive) return
        maskActive = false
        pill.setEmpty()
        invalidate()
    }

    fun applyRestingColors(fullyCovered: Boolean) {
        val uncovered = context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        val covered = context.getColorAttr(com.google.android.material.R.attr.colorOnPrimary)
        val primary = context.getColorAttr(androidx.appcompat.R.attr.colorPrimary)
        val content = if (fullyCovered) covered else uncovered
        findViewById<TextView>(R.id.tab_label)?.let { label ->
            if (label.currentTextColor != content) label.setTextColor(content)
        }
        findViewById<ImageView>(R.id.tab_icon)?.let { icon ->
            if (icon.imageTintList?.defaultColor != content) {
                icon.imageTintList = ColorStateList.valueOf(content)
            }
        }
        findViewById<TextView>(R.id.tab_badge)?.let { badge ->
            val badgeText = if (fullyCovered) primary else covered
            val badgeFill = if (fullyCovered) covered else primary
            if (badge.currentTextColor != badgeText) badge.setTextColor(badgeText)
            if (badge.backgroundTintList?.defaultColor != badgeFill) {
                ViewCompat.setBackgroundTintList(badge, ColorStateList.valueOf(badgeFill))
            }
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (!maskActive || width <= 0 || height <= 0) {
            super.dispatchDraw(canvas)
            return
        }

        pillPath.reset()
        pillPath.addRoundRect(pill, pillRadius, pillRadius, Path.Direction.CW)

        val uncoveredSave = canvas.save()
        canvas.clipRect(0, 0, width, height)
        clipOutPill(canvas)
        drawMaskedChildren(canvas, covered = false)
        canvas.restoreToCount(uncoveredSave)

        val coveredSave = canvas.save()
        canvas.clipPath(pillPath)
        drawMaskedChildren(canvas, covered = true)
        canvas.restoreToCount(coveredSave)
    }

    private fun clipOutPill(canvas: Canvas) {
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            canvas.clipOutPath(pillPath)
            return
        }
        canvas.clipRect(pill.left, pill.top, pill.right, pill.bottom, android.graphics.Region.Op.DIFFERENCE)
    }

    private fun drawMaskedChildren(canvas: Canvas, covered: Boolean) {
        val uncovered = context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        val onPrimary = context.getColorAttr(com.google.android.material.R.attr.colorOnPrimary)
        val primary = context.getColorAttr(androidx.appcompat.R.attr.colorPrimary)
        val content = if (covered) onPrimary else uncovered
        val badgeFill = if (covered) onPrimary else primary
        val badgeText = if (covered) primary else onPrimary

        findViewById<ImageView>(R.id.tab_icon)?.let { drawIcon(canvas, it, content) }
        findViewById<TextView>(R.id.tab_label)?.let { drawText(canvas, it, content, backgroundTint = null) }
        findViewById<TextView>(R.id.tab_badge)?.let { drawText(canvas, it, badgeText, badgeFill) }
    }

    private fun drawIcon(canvas: Canvas, icon: ImageView, color: Int) {
        if (icon.visibility != View.VISIBLE || icon.width <= 0 || icon.height <= 0) return
        val source = icon.drawable ?: return
        val drawable = copyDrawable(source)
        DrawableCompat.setTint(drawable, color)
        canvas.save()
        canvas.translate(icon.left.toFloat(), icon.top.toFloat())
        drawable.setBounds(
            icon.paddingLeft,
            icon.paddingTop,
            icon.width - icon.paddingRight,
            icon.height - icon.paddingBottom,
        )
        drawable.draw(canvas)
        canvas.restore()
    }

    private fun drawText(canvas: Canvas, textView: TextView, textColor: Int, backgroundTint: Int?) {
        if (textView.visibility != View.VISIBLE || textView.width <= 0 || textView.height <= 0) return
        canvas.save()
        canvas.translate(textView.left.toFloat(), textView.top.toFloat())
        if (backgroundTint != null) {
            textView.background?.let { source ->
                val background = copyDrawable(source)
                DrawableCompat.setTint(background, backgroundTint)
                background.setBounds(0, 0, textView.width, textView.height)
                background.draw(canvas)
            }
        }
        val layout = textView.layout
        if (layout != null) {
            val paint = layout.paint
            val previous = paint.color
            paint.color = textColor
            canvas.save()
            canvas.clipRect(0, 0, textView.width, textView.height)
            canvas.translate(
                (textView.compoundPaddingLeft - textView.scrollX).toFloat(),
                textVerticalOffset(textView).toFloat(),
            )
            layout.draw(canvas)
            paint.color = previous
            canvas.restore()
        }
        canvas.restore()
    }

    private fun textVerticalOffset(textView: TextView): Int {
        val layout = textView.layout ?: return textView.extendedPaddingTop
        val box = textView.height - textView.compoundPaddingTop - textView.compoundPaddingBottom
        val extra = (box - layout.height).coerceAtLeast(0)
        val gravity = textView.gravity and Gravity.VERTICAL_GRAVITY_MASK
        val aligned = when (gravity) {
            Gravity.BOTTOM -> extra
            Gravity.CENTER_VERTICAL -> extra / 2
            else -> 0
        }
        return textView.extendedPaddingTop + aligned - textView.scrollY
    }

    private fun copyDrawable(source: Drawable): Drawable {
        val copy = source.constantState?.newDrawable()?.mutate() ?: source.mutate()
        copy.state = source.state
        return copy
    }
}
