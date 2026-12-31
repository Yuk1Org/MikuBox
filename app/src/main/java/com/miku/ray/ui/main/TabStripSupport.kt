package com.miku.ray.ui.main

import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isInvisible
import androidx.core.view.updateLayoutParams
import com.google.android.material.card.MaterialCardView
import com.google.android.material.tabs.TabLayout
import com.miku.ray.R
import com.miku.ray.util.getColorAttr
import java.util.WeakHashMap

/**
 * Shared sliding-tab chrome for the home group strip and the proxy-group strip.
 *
 * Material [TabLayout] flips `state_selected` as soon as a tab is chosen, while
 * the pill is still travelling. Each tab therefore clips label, icon, and badge
 * painting to the indicator's real bounds instead of blending one flat color.
 */
object TabStripSupport {

    private val syncing = WeakHashMap<TabLayout, Boolean>()

    fun inflateTabView(inflater: LayoutInflater, tabLayout: TabLayout): View {
        val view = inflater.inflate(R.layout.item_tab_group, tabLayout, false)
        detachStateTints(view)
        view.findViewById<TextView>(R.id.tab_label)?.apply {
            ellipsize = TextUtils.TruncateAt.END
            isSingleLine = true
            maxWidth = (LABEL_MAX_WIDTH_DP * resources.displayMetrics.density).toInt()
        }
        return view
    }

    private fun detachStateTints(view: View) {
        val uncovered = view.context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        view.findViewById<TextView>(R.id.tab_label)?.setTextColor(uncovered)
        view.findViewById<ImageView>(R.id.tab_icon)?.imageTintList = ColorStateList.valueOf(uncovered)
        view.findViewById<TextView>(R.id.tab_badge)?.let { badge ->
            val primary = view.context.getColorAttr(androidx.appcompat.R.attr.colorPrimary)
            val onPrimary = view.context.getColorAttr(com.google.android.material.R.attr.colorOnPrimary)
            badge.setTextColor(onPrimary)
            ViewCompat.setBackgroundTintList(badge, ColorStateList.valueOf(primary))
        }
    }

    fun attach(tabLayout: TabLayout) {
        if (tabLayout.getTag(R.id.tab_strip_attachment) != null) {
            syncGeometry(tabLayout)
            return
        }
        tabLayout.isHorizontalFadingEdgeEnabled = false
        val attachment = Attachment(tabLayout)
        attachment.updateEdgeFades()
        tabLayout.setTag(R.id.tab_strip_attachment, attachment)
        tabLayout.viewTreeObserver.addOnPreDrawListener(attachment)
        tabLayout.post { syncGeometry(tabLayout) }
    }

    fun refresh(tabLayout: TabLayout) {
        val indicator = indicatorBounds(tabLayout)
        for (index in 0 until tabLayout.tabCount) {
            val tab = tabLayout.getTabAt(index) ?: continue
            applyPillMask(tab, indicator)
        }
    }

    fun syncGeometry(tabLayout: TabLayout) {
        if (syncing[tabLayout] == true) return
        syncing[tabLayout] = true
        try {
            syncTabHeight(tabLayout)
            syncIndicatorGeometry(tabLayout)
            refresh(tabLayout)
            (tabLayout.getTag(R.id.tab_strip_attachment) as? Attachment)?.updateEdgeFades()
        } finally {
            syncing[tabLayout] = false
        }
    }

    fun scrollSelectedIntoView(tabLayout: TabLayout) {
        tabLayout.post {
            val index = tabLayout.selectedTabPosition
            if (index >= 0) tabLayout.setScrollPosition(index, 0f, true)
            syncGeometry(tabLayout)
        }
    }

    private fun indicatorBounds(tabLayout: TabLayout): Rect {
        val drawn = tabLayout.tabSelectedIndicator?.bounds
        if (drawn != null && drawn.width() > 0) {
            val bounds = Rect(drawn)
            if (bounds.height() <= 0) {
                val hostHeight = tabLayout.height.takeIf { it > 0 } ?: tabLayout.measuredHeight
                bounds.top = 0
                bounds.bottom = hostHeight.coerceAtLeast(0)
            }
            return bounds
        }
        val selected = tabLayout.getTabAt(tabLayout.selectedTabPosition)?.view
        return if (selected != null && selected.width > 0) {
            Rect(selected.left, selected.top, selected.right, selected.bottom)
        } else {
            Rect()
        }
    }

    private fun syncIndicatorGeometry(tabLayout: TabLayout) {
        val height = tabLayout.height.takeIf { it > 0 } ?: tabLayout.measuredHeight
        if (height <= 0) return
        val indicator = tabLayout.tabSelectedIndicator ?: return
        if (indicator.bounds.height() != height) {
            tabLayout.setSelectedTabIndicatorHeight(height)
        }
        val shape = DrawableCompat.unwrap(indicator) as? GradientDrawable
            ?: indicator as? GradientDrawable
        if (shape != null && shape.cornerRadius != height / 2f) {
            shape.cornerRadius = height / 2f
        }
    }

    /**
     * Material [TabLayout] forces a 48dp default height for wrap_content custom
     * tabs. Grow the strip to the tallest custom tab so large font scales do
     * not clip the label or badge.
     */
    private fun syncTabHeight(tabLayout: TabLayout) {
        val density = tabLayout.resources.displayMetrics.density
        var contentHeight = (MIN_TAB_HEIGHT_DP * density).toInt()
        for (index in 0 until tabLayout.tabCount) {
            val custom = tabLayout.getTabAt(index)?.customView ?: continue
            custom.measure(
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
            contentHeight = maxOf(contentHeight, custom.measuredHeight)
        }
        for (index in 0 until tabLayout.tabCount) {
            tabLayout.getTabAt(index)?.view?.minimumHeight = contentHeight
        }
        tabLayout.minimumHeight = contentHeight
        val params = tabLayout.layoutParams ?: return
        if (params.height != contentHeight) {
            params.height = contentHeight
            tabLayout.layoutParams = params
        }
    }

    private fun applyPillMask(tab: TabLayout.Tab, indicator: Rect) {
        val mask = tab.customView as? TabPillMaskLayout ?: return
        val tabView = tab.view
        if (indicator.width() <= 0 || mask.width <= 0 || tabView.width <= 0) {
            mask.clearIndicatorMask()
            mask.applyRestingColors(tabView.isSelected || tab.isSelected)
            return
        }
        val offset = offsetWithin(mask, tabView)
        val left = (indicator.left - tabView.left - offset.first).toFloat()
        val top = (indicator.top - tabView.top - offset.second).toFloat()
        val right = (indicator.right - tabView.left - offset.first).toFloat()
        val bottom = (indicator.bottom - tabView.top - offset.second).toFloat()
        val overlaps = right > 0f && left < mask.width && bottom > 0f && top < mask.height
        if (!overlaps) {
            mask.clearIndicatorMask()
            mask.applyRestingColors(false)
            return
        }
        val radius = RectF(left, top, right, bottom).height() / 2f
        mask.setIndicatorMask(left, top, right, bottom, radius)
        val fullyCovered = left <= 0f && right >= mask.width.toFloat()
        mask.applyRestingColors(fullyCovered)
    }

    private fun offsetWithin(view: View, ancestor: View): Pair<Int, Int> {
        var x = 0
        var y = 0
        var current: View? = view
        while (current != null && current !== ancestor) {
            x += current.left - current.scrollX
            y += current.top - current.scrollY
            current = current.parent as? View
        }
        return x to y
    }

    private class Attachment(
        private val tabLayout: TabLayout,
    ) : ViewTreeObserver.OnPreDrawListener {
        // Draw over the inner card's rounded clip. Clipping the fade and the
        // tab content separately at the same outline leaves a one-pixel arc.
        private val card = tabLayout.parent?.parent as? MaterialCardView
        private val startFade = card?.addFade(R.id.tab_strip_fade_start, Gravity.START)
        private val endFade = card?.addFade(R.id.tab_strip_fade_end, Gravity.END)

        private fun MaterialCardView.addFade(fadeId: Int, gravity: Int): View {
            val width = (FADE_WIDTH_DP * resources.displayMetrics.density).toInt()
            val color = context.getColorAttr(R.attr.colorCard)
            val fade = View(context).apply {
                id = fadeId
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                visibility = View.INVISIBLE
                background = GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(color, ColorUtils.setAlphaComponent(color, 0)),
                )
            }
            // MATCH_PARENT would expand the wrap-content home card to the full pager height.
            addView(fade, FrameLayout.LayoutParams(width, tabLayout.layoutParams.height, gravity))
            return fade
        }

        fun updateEdgeFades() {
            val rtl = tabLayout.layoutDirection == View.LAYOUT_DIRECTION_RTL
            updateFade(if (rtl) endFade else startFade, -1, GradientDrawable.Orientation.LEFT_RIGHT)
            updateFade(if (rtl) startFade else endFade, 1, GradientDrawable.Orientation.RIGHT_LEFT)
        }

        private fun updateFade(fade: View?, direction: Int, orientation: GradientDrawable.Orientation) {
            if (fade == null) return
            val tabHeight = tabLayout.layoutParams.height
            if (fade.layoutParams.height != tabHeight) fade.updateLayoutParams { height = tabHeight }
            val gradient = fade.background as GradientDrawable
            if (gradient.orientation != orientation) gradient.orientation = orientation
            fade.isInvisible = !tabLayout.canScrollHorizontally(direction)
        }

        override fun onPreDraw(): Boolean {
            refresh(tabLayout)
            updateEdgeFades()
            return true
        }
    }

    private const val LABEL_MAX_WIDTH_DP = 208
    private const val FADE_WIDTH_DP = 28
    private const val MIN_TAB_HEIGHT_DP = 40
}
