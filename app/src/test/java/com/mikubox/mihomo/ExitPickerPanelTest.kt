package com.mikubox.mihomo

import android.app.Application
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.miku.ray.MikuRouting
import com.miku.ray.R
import com.miku.ray.ui.main.ExitPickerPanel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
