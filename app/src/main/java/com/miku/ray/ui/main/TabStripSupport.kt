package com.miku.ray.ui.main

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.Rect
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.ViewCompat
import com.google.android.material.tabs.TabLayout
import com.miku.ray.R
import com.miku.ray.util.getColorAttr
import java.util.WeakHashMap

/**
 * Shared sliding-tab chrome for the home group strip and the proxy-group strip.
 *
 * Material [TabLayout] flips `state_selected` as soon as a tab is chosen, while
 * the pill is still travelling. Label, icon, and badge colors therefore follow
 * the indicator's real horizontal overlap with each tab.
 */
object TabStripSupport {

    private val attachments = WeakHashMap<TabLayout, Attachment>()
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
        val existing = attachments[tabLayout]
        if (existing != null) {
            syncGeometry(tabLayout)
            return
        }
        val attachment = Attachment(tabLayout)
        attachments[tabLayout] = attachment
        tabLayout.isHorizontalFadingEdgeEnabled = true
        tabLayout.setFadingEdgeLength(
            (FADING_EDGE_DP * tabLayout.resources.displayMetrics.density).toInt(),
        )
        tabLayout.viewTreeObserver.addOnPreDrawListener(attachment)
        tabLayout.post { syncGeometry(tabLayout) }
    }

    fun refresh(tabLayout: TabLayout) {
        val indicator = indicatorBounds(tabLayout)
        for (index in 0 until tabLayout.tabCount) {
            val tab = tabLayout.getTabAt(index) ?: continue
            applyOverlapTint(tab, coverage(tab.view, indicator))
        }
    }

    fun syncGeometry(tabLayout: TabLayout) {
        if (syncing[tabLayout] == true) return
        syncing[tabLayout] = true
        try {
            syncTabHeight(tabLayout)
            syncIndicatorGeometry(tabLayout)
            refresh(tabLayout)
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
        if (drawn != null && drawn.width() > 0) return Rect(drawn)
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

    private fun coverage(tabView: View, indicator: Rect): Float {
        if (indicator.width() <= 0 || tabView.width <= 0) {
            return if (tabView.isSelected) 1f else 0f
        }
        val overlap = (minOf(tabView.right, indicator.right) - maxOf(tabView.left, indicator.left)).coerceAtLeast(0)
        return (overlap.toFloat() / tabView.width.toFloat()).coerceIn(0f, 1f)
    }

    private fun applyOverlapTint(tab: TabLayout.Tab, coverage: Float) {
        val custom = tab.customView ?: return
        val context = custom.context
        val uncovered = context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        val covered = context.getColorAttr(com.google.android.material.R.attr.colorOnPrimary)
        val primary = context.getColorAttr(androidx.appcompat.R.attr.colorPrimary)
        val content = ColorUtils.blendARGB(uncovered, covered, coverage)

        custom.findViewById<TextView>(R.id.tab_label)?.let { label ->
            if (label.currentTextColor != content) label.setTextColor(content)
        }
        custom.findViewById<ImageView>(R.id.tab_icon)?.let { icon ->
            if (icon.imageTintList?.defaultColor != content) {
                icon.imageTintList = ColorStateList.valueOf(content)
            }
        }

        val badge = custom.findViewById<TextView>(R.id.tab_badge) ?: return
        val badgeText = ColorUtils.blendARGB(covered, primary, coverage)
        val badgeFill = ColorUtils.blendARGB(primary, covered, coverage)
        if (badge.currentTextColor != badgeText) badge.setTextColor(badgeText)
        if (badge.backgroundTintList?.defaultColor != badgeFill) {
            ViewCompat.setBackgroundTintList(badge, ColorStateList.valueOf(badgeFill))
        }
    }

    private class Attachment(
        private val tabLayout: TabLayout,
    ) : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            refresh(tabLayout)
            return true
        }
    }

    private const val LABEL_MAX_WIDTH_DP = 208
    private const val FADING_EDGE_DP = 24
    private const val MIN_TAB_HEIGHT_DP = 40
}
