package com.mikubox.mihomo

import android.app.Application
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.textfield.TextInputLayout
import com.miku.ray.MikuRouting
import com.miku.ray.R
import com.miku.ray.ui.main.ExitPickerPanel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ExitPickerPanelTest {

    @Test
    fun categoryChangeClearsARegionFilterThatWouldHideEveryResult() {
        val context = RuntimeEnvironment.getApplication().apply { setTheme(R.style.AppThemeBase) }
        val state = MikuRouting.State(
            mode = "global",
            exit = null,
            options = listOf(
                MikuRouting.Exit("HK Group", group = true, delay = 20, type = "Selector"),
                MikuRouting.Exit("JP Node", group = false, delay = 30, type = "VLESS"),
            ),
        )
        val panel = ExitPickerPanel(context, state, emptyMap()) {}

        val categoryRow = (panel.getChildAt(1) as LinearLayout)
        val regionScroll = (panel.getChildAt(2) as HorizontalScrollView)
        val regionRow = (regionScroll.getChildAt(0) as LinearLayout)
        val list = (panel.getChildAt(3) as RecyclerView)
        val empty = (panel.getChildAt(4) as TextView)

        val hkPill = (0 until regionRow.childCount)
            .map { regionRow.getChildAt(it) as TextView }
            .firstOrNull { Regex("\\bHK\\b").containsMatchIn(it.text.toString()) }
            ?: throw AssertionError("HK region pill should exist: ${regionPillCodes(regionRow)}")
        hkPill.performClick()
        assertTrue(
            "Rebuilt HK region pill must be selected after click",
            (0 until regionRow.childCount)
                .map { regionRow.getChildAt(it) as TextView }
                .first { Regex("\\bHK\\b").containsMatchIn(it.text.toString()) }
                .isSelected,
        )
        // 1 section header ("Groups") + 1 matching item ("HK Group") = 2 rows (all unfiltered = 4 rows).
        assertEquals("HK region filter must narrow the list to HK Group", 2, list.adapter?.itemCount)

        categoryRow.getChildAt(2).performClick()

        // 1 section header ("Nodes") + 1 item ("JP Node") = 2 rows.
        assertEquals("Switching to nodes must not keep an incompatible region filter", 2, list.adapter?.itemCount)
        assertEquals(android.view.View.VISIBLE, list.visibility)
        assertEquals(android.view.View.GONE, empty.visibility)
        val visibleLabels = (0 until regionRow.childCount).map { (regionRow.getChildAt(it) as TextView).text.toString() }
        assertFalse("Stale HK pill must be cleared: $visibleLabels", visibleLabels.any { it.contains("HK") })
        assertTrue("Region controls should collapse when only one region remains", regionScroll.visibility == android.view.View.GONE)
    }

    private fun regionPillCodes(row: LinearLayout): List<String> =
        (0 until row.childCount).mapNotNull { index ->
            Regex("\\b[A-Z]{2}\\b").find((row.getChildAt(index) as TextView).text.toString())?.value
        }

    @Test
    fun regionPillsExposeAtLeastFortyEightDpTouchTargets() {
        val context = RuntimeEnvironment.getApplication().apply { setTheme(R.style.AppThemeBase) }
        val panel = ExitPickerPanel(context, mixedRegionState(), emptyMap()) {}
        layoutPanel(panel)

        val regionScroll = panel.getChildAt(2) as HorizontalScrollView
        val regionRow = regionScroll.getChildAt(0) as LinearLayout
        assertTrue("Region pills must be visible for mixed HK/JP exits", regionRow.childCount >= 2)

        val minTouchPx = (48 * context.resources.displayMetrics.density).toInt()
        (0 until regionRow.childCount).forEach { index ->
            val pill = regionRow.getChildAt(index)
            val targetHeight = maxOf(pill.height, pill.minimumHeight, pill.layoutParams.height)
            assertTrue(
                "Region pill '${(pill as TextView).text}' touch height must be >= 48dp, was ${targetHeight}px (min ${minTouchPx}px)",
                targetHeight >= minTouchPx,
            )
        }
    }

    @Test
    fun allPillsKeepHorizontalBreathingRoomInsideFortyEightDpTouchTargets() {
        val context = RuntimeEnvironment.getApplication().apply { setTheme(R.style.AppThemeBase) }
        val panel = ExitPickerPanel(context, mixedRegionState(), emptyMap()) {}
        layoutPanel(panel)

        val density = context.resources.displayMetrics.density
        val minTouchPx = (48 * density).toInt()
        val minPadPx = (12 * density).toInt()
        val allLabel = context.getString(R.string.mihomo_exit_filter_all)

        val categoryRow = panel.getChildAt(1) as LinearLayout
        val regionScroll = panel.getChildAt(2) as HorizontalScrollView
        val regionRow = regionScroll.getChildAt(0) as LinearLayout
        val allPills = listOf(
            findPill(categoryRow, allLabel),
            findPill(regionRow, allLabel),
        )

        allPills.forEach { pill ->
            val targetHeight = maxOf(pill.height, pill.minimumHeight, pill.layoutParams.height)
            assertTrue(
                "All pill '${pill.text}' touch height must be >= 48dp, was ${targetHeight}px (min ${minTouchPx}px)",
                targetHeight >= minTouchPx,
            )
            assertTrue(
                "All pill '${pill.text}' minWidth must be >= 48dp, was ${pill.minimumWidth}px (min ${minTouchPx}px)",
                pill.minimumWidth >= minTouchPx,
            )
            assertTrue(
                "All pill '${pill.text}' paddingStart must be >= 12dp, was ${pill.paddingStart}px (min ${minPadPx}px)",
                pill.paddingStart >= minPadPx,
            )
            assertTrue(
                "All pill '${pill.text}' paddingEnd must be >= 12dp, was ${pill.paddingEnd}px (min ${minPadPx}px)",
                pill.paddingEnd >= minPadPx,
            )

            val drawablePadding = Rect()
            assertTrue(
                "All pill '${pill.text}' background must report a visual inset",
                pill.background.getPadding(drawablePadding),
            )
            val visualHeight = targetHeight - drawablePadding.top - drawablePadding.bottom
            assertTrue(
                "All pill '${pill.text}' visual height must be inset below the ${targetHeight}px touch target, was ${visualHeight}px",
                visualHeight < targetHeight && visualHeight > 0,
            )
            assertTrue(
                "All pill '${pill.text}' must stay wider than its ${visualHeight}px visual height, was ${pill.width}px",
                pill.width > visualHeight,
            )
        }
    }

    @Test
    fun searchInputUsesOutlinedMaterialStyleAndStillFiltersExits() {
        val context = RuntimeEnvironment.getApplication().apply { setTheme(R.style.AppThemeBase) }
        val panel = ExitPickerPanel(context, mixedRegionState(), emptyMap()) {}
        layoutPanel(panel)

        val searchBox = findTextInputLayout(panel)
        assertNotNull("Exit picker search must use a Material TextInputLayout", searchBox)
        assertEquals(
            "Search field must use the outlined M3 box style",
            TextInputLayout.BOX_BACKGROUND_OUTLINE,
            searchBox!!.boxBackgroundMode,
        )

        val search = findEditText(searchBox) ?: findEditText(panel)
        assertNotNull("Search input must remain an editable field", search)
        search!!.setText("JP")

        val list = panel.getChildAt(3) as RecyclerView
        val empty = panel.getChildAt(4) as TextView
        assertEquals("Searching JP must keep the Nodes header plus JP Node", 2, list.adapter?.itemCount)
        assertEquals(View.VISIBLE, list.visibility)
        assertEquals(View.GONE, empty.visibility)

        search.setText("no-such-exit")
        assertEquals("Unknown query must hide the result list", View.GONE, list.visibility)
        assertEquals(View.VISIBLE, empty.visibility)
    }

    private fun mixedRegionState() = MikuRouting.State(
        mode = "global",
        exit = null,
        options = listOf(
            MikuRouting.Exit("HK Group", group = true, delay = 20, type = "Selector"),
            MikuRouting.Exit("JP Node", group = false, delay = 30, type = "VLESS"),
        ),
    )

    private fun layoutPanel(panel: ExitPickerPanel) {
        val width = 1080
        val height = 1600
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, width, height)
    }

    private fun findTextInputLayout(root: View): TextInputLayout? {
        if (root is TextInputLayout) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                findTextInputLayout(root.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private fun findEditText(root: View): EditText? {
        if (root is EditText) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                findEditText(root.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private fun findPill(row: LinearLayout, label: String): TextView =
        (0 until row.childCount)
            .map { row.getChildAt(it) as TextView }
            .firstOrNull { it.text.toString() == label }
            ?: throw AssertionError("Missing '$label' pill in ${(0 until row.childCount).map { (row.getChildAt(it) as TextView).text }}")
}
