package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.graphics.RectF
import android.os.Looper
import android.view.View
import com.google.android.material.card.MaterialCardView
import com.google.android.material.shape.CornerSize
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.expandable.layout.ExpandableView
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.bottomsheet.MoreMenuBottomSheet
import com.miku.ray.ui.main.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.more_menu_corners"],
)
class MoreMenuBottomSheetCornersTest {
    private lateinit var context: Context
    private var controller: ActivityController<MainActivity>? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        shadowOf(context as Application)
            .grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        UiFeedbackShadowMmkv.reset()
        ShadowDialog.reset()
    }

    @After
    fun tearDown() {
        controller?.pause()?.stop()?.destroy()
        controller = null
        UiFeedbackShadowMmkv.reset()
        ShadowDialog.reset()
    }

    @Test
    fun collapsedQuickActionsAndManagementHeadersUseSingle28dpCorners() {
        val sheet = showMoreMenu()

        assertEquals(View.GONE, sheet.findViewById<View>(R.id.quick_actions_content).visibility)
        assertEquals(View.GONE, sheet.findViewById<View>(R.id.management_content).visibility)
        assertSingleCorners(sheet, R.id.quick_actions_header)
        assertSingleCorners(sheet, R.id.management_header)
    }

    @Test
    fun expandedQuickActionsRetargetTopMiddleBottomWhenLeadingAndTrailingRowsAreGone() {
        MmkvManager.encodeSettings(AppConfig.PREF_SHOW_QUICK_ACTIONS, true)
        val sheet = showMoreMenu()

        expandGroup(sheet, R.id.quick_actions_header, R.id.quick_actions_content)

        assertEquals(View.GONE, sheet.findViewById<View>(R.id.action_scroll_to_selected).visibility)
        assertEquals(View.GONE, sheet.findViewById<View>(R.id.action_pin_selected).visibility)
        assertEquals(View.GONE, sheet.findViewById<View>(R.id.sub_update).visibility)
        assertEquals(View.GONE, sheet.findViewById<View>(R.id.country_code_all).visibility)
        assertEquals(View.GONE, sheet.findViewById<View>(R.id.tcping_all).visibility)
        assertEquals(View.GONE, sheet.findViewById<View>(R.id.real_ping_all).visibility)
        assertEquals(View.VISIBLE, sheet.findViewById<View>(R.id.service_restart).visibility)

        assertTopCorners(sheet, R.id.quick_actions_header)
        assertBottomCorners(sheet, R.id.service_restart)
        assertNoSquareOuterCorners(
            sheet,
            listOf(R.id.quick_actions_header, R.id.service_restart),
        )
    }

    @Test
    fun expandedQuickActionsKeepTopMiddleBottomWhenAllDefaultRowsStayVisible() {
        val sheet = showMoreMenu()

        expandGroup(sheet, R.id.quick_actions_header, R.id.quick_actions_content)

        val visibleRows = visibleCards(
            sheet,
            listOf(
                R.id.quick_actions_header,
                R.id.action_scroll_to_selected,
                R.id.action_pin_selected,
                R.id.service_restart,
                R.id.sub_update,
                R.id.country_code_all,
                R.id.tcping_all,
                R.id.real_ping_all,
            ),
        )
        assertTrue("Expanded quick actions must keep more than two visible rows", visibleRows.size >= 3)
        assertGroupedCorners(visibleRows)
        assertNoSquareOuterCorners(visibleRows)
    }

    @Test
    fun expandedManagementRetargetsWhenTrafficTestAndCountryRowsAreHidden() {
        val sheet = showMoreMenu()

        expandGroup(sheet, R.id.management_header, R.id.management_content)

        assertEquals(View.GONE, sheet.findViewById<View>(R.id.reset_traffic).visibility)
        assertEquals(View.GONE, sheet.findViewById<View>(R.id.clear_test_results).visibility)
        assertEquals(View.GONE, sheet.findViewById<View>(R.id.clear_country_codes).visibility)

        val visibleRows = visibleCards(
            sheet,
            listOf(
                R.id.management_header,
                R.id.export_all,
                R.id.export_group_file,
                R.id.reset_traffic,
                R.id.clear_test_results,
                R.id.clear_country_codes,
                R.id.del_duplicate_config,
                R.id.del_invalid_config,
                R.id.del_all_config,
            ),
        )
        assertEquals(
            listOf(
                R.id.management_header,
                R.id.export_all,
                R.id.export_group_file,
                R.id.del_duplicate_config,
                R.id.del_invalid_config,
                R.id.del_all_config,
            ),
            visibleRows.map { it.id },
        )
        assertGroupedCorners(visibleRows)
        assertNoSquareOuterCorners(visibleRows)
        assertSingleCorners(sheet, R.id.quick_actions_header)
    }

    @Test
    fun collapsingRestoresSingleHeaderCornersAndKeepsClicksAndVisibility() {
        val sheet = showMoreMenu()
        val restart = sheet.findViewById<View>(R.id.service_restart)
        val exportAll = sheet.findViewById<View>(R.id.export_all)
        assertTrue(restart.hasOnClickListeners())
        assertTrue(exportAll.hasOnClickListeners())
        assertTrue(sheet.findViewById<View>(R.id.quick_actions_header).hasOnClickListeners())
        assertTrue(sheet.findViewById<View>(R.id.management_header).hasOnClickListeners())

        expandGroup(sheet, R.id.quick_actions_header, R.id.quick_actions_content)
        expandGroup(sheet, R.id.management_header, R.id.management_content)
        assertTopCorners(sheet, R.id.quick_actions_header)
        assertTopCorners(sheet, R.id.management_header)

        collapseGroup(sheet, R.id.quick_actions_header, R.id.quick_actions_content)
        collapseGroup(sheet, R.id.management_header, R.id.management_content)

        assertEquals(View.GONE, sheet.findViewById<View>(R.id.quick_actions_content).visibility)
        assertEquals(View.GONE, sheet.findViewById<View>(R.id.management_content).visibility)
        assertSingleCorners(sheet, R.id.quick_actions_header)
        assertSingleCorners(sheet, R.id.management_header)
        assertTrue(restart.hasOnClickListeners())
        assertTrue(exportAll.hasOnClickListeners())
        assertEquals(View.GONE, sheet.findViewById<View>(R.id.action_scroll_to_selected).visibility)
        assertEquals(View.GONE, sheet.findViewById<View>(R.id.reset_traffic).visibility)
        assertEquals(View.VISIBLE, sheet.findViewById<View>(R.id.service_restart).visibility)
        assertEquals(View.VISIBLE, sheet.findViewById<View>(R.id.export_all).visibility)
        assertTopCorners(sheet, R.id.card_order_origin)
        assertMiddleCorners(sheet, R.id.card_order_by_name)
        assertBottomCorners(sheet, R.id.card_order_by_delay)
    }

    private fun showMoreMenu(): View {
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller!!.get()
        activity.findViewById<View>(R.id.btn_more_menu).performClick()
        activity.supportFragmentManager.executePendingTransactions()
        shadowOf(Looper.getMainLooper()).idle()
        val fragment = activity.supportFragmentManager
            .findFragmentByTag(MoreMenuBottomSheet.TAG) as? MoreMenuBottomSheet
        assertNotNull("More menu bottom sheet must open", fragment)
        val view = fragment!!.requireView()
        assertNotNull(view)
        return view
    }

    private fun expandGroup(sheet: View, headerId: Int, contentId: Int) {
        sheet.findViewById<View>(headerId).performClick()
        settleExpansion(sheet.findViewById(contentId))
        assertEquals(View.VISIBLE, sheet.findViewById<View>(contentId).visibility)
    }

    private fun collapseGroup(sheet: View, headerId: Int, contentId: Int) {
        sheet.findViewById<View>(headerId).performClick()
        settleExpansion(sheet.findViewById(contentId))
        assertEquals(View.GONE, sheet.findViewById<View>(contentId).visibility)
    }

    private fun settleExpansion(content: ExpandableView) {
        val looper = shadowOf(Looper.getMainLooper())
        looper.idle()
        looper.idleFor(java.time.Duration.ofMillis(content.duration.toLong() + 50L))
        looper.idle()
    }

    private fun visibleCards(sheet: View, ids: List<Int>): List<MaterialCardView> =
        ids.map { sheet.findViewById<MaterialCardView>(it) }
            .filter { it.visibility == View.VISIBLE }

    private fun assertGroupedCorners(rows: List<MaterialCardView>) {
        assertTrue(rows.isNotEmpty())
        if (rows.size == 1) {
            assertCorners(rows.single(), 28f, 28f, 28f, 28f)
            return
        }
        rows.forEachIndexed { index, card ->
            when (index) {
                0 -> assertCorners(card, 28f, 28f, 4f, 4f)
                rows.lastIndex -> assertCorners(card, 4f, 4f, 28f, 28f)
                else -> assertCorners(card, 4f, 4f, 4f, 4f)
            }
        }
    }

    private fun assertNoSquareOuterCorners(sheet: View, ids: List<Int>) {
        assertNoSquareOuterCorners(ids.map { sheet.findViewById(it) })
    }

    private fun assertNoSquareOuterCorners(rows: List<MaterialCardView>) {
        rows.forEach { card ->
            val corners = cornerDp(card)
            corners.forEach { corner ->
                assertTrue(
                    "Card ${card.resources.getResourceEntryName(card.id)} has square corner ${corner}dp",
                    corner == 4f || corner == 28f,
                )
            }
        }
        if (rows.size == 1) {
            assertCorners(rows.single(), 28f, 28f, 28f, 28f)
        } else if (rows.isNotEmpty()) {
            val first = cornerDp(rows.first())
            val last = cornerDp(rows.last())
            assertEquals(28f, first[0])
            assertEquals(28f, first[1])
            assertEquals(28f, last[2])
            assertEquals(28f, last[3])
        }
    }

    private fun assertSingleCorners(sheet: View, id: Int) {
        assertCorners(sheet.findViewById(id), 28f, 28f, 28f, 28f)
    }

    private fun assertTopCorners(sheet: View, id: Int) {
        assertCorners(sheet.findViewById(id), 28f, 28f, 4f, 4f)
    }

    private fun assertMiddleCorners(sheet: View, id: Int) {
        assertCorners(sheet.findViewById(id), 4f, 4f, 4f, 4f)
    }

    private fun assertBottomCorners(sheet: View, id: Int) {
        assertCorners(sheet.findViewById(id), 4f, 4f, 28f, 28f)
    }

    private fun assertCorners(
        card: MaterialCardView,
        topLeft: Float,
        topRight: Float,
        bottomLeft: Float,
        bottomRight: Float,
    ) {
        val actual = cornerDp(card)
        val name = card.resources.getResourceEntryName(card.id)
        assertEquals("$name topLeft", topLeft, actual[0], 0.01f)
        assertEquals("$name topRight", topRight, actual[1], 0.01f)
        assertEquals("$name bottomLeft", bottomLeft, actual[2], 0.01f)
        assertEquals("$name bottomRight", bottomRight, actual[3], 0.01f)
    }

    private fun cornerDp(card: MaterialCardView): FloatArray {
        val bounds = RectF(0f, 0f, card.width.coerceAtLeast(1).toFloat(), card.height.coerceAtLeast(1).toFloat())
        val density = card.resources.displayMetrics.density
        fun dp(size: CornerSize): Float = size.getCornerSize(bounds) / density
        val model = card.shapeAppearanceModel
        return floatArrayOf(
            dp(model.topLeftCornerSize),
            dp(model.topRightCornerSize),
            dp(model.bottomLeftCornerSize),
            dp(model.bottomRightCornerSize),
        )
    }
}
