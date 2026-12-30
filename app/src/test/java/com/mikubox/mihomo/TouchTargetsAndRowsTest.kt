package com.mikubox.mihomo

import android.content.Context
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import com.google.android.material.card.MaterialCardView
import com.miku.ray.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = android.app.Application::class)
class TouchTargetsAndRowsTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication().apply { setTheme(R.style.AppThemeBase) }
    }

    @Test
    fun mainRowActionButtonsMeetFortyEightDpAndKeepIds() {
        val root = inflate(R.layout.item_recycler_main)
        assertIds(
            root,
            R.id.item_bg,
            R.id.layout_card,
            R.id.layout_indicator,
            R.id.info_container,
            R.id.tv_name,
            R.id.iv_pin_indicator,
            R.id.v_status_dot,
            R.id.tv_type,
            R.id.layout_subscription,
            R.id.tv_subscription,
            R.id.layout_share,
            R.id.layout_edit,
            R.id.layout_remove,
            R.id.layout_more,
            R.id.tv_statistics,
            R.id.tv_test_result,
            R.id.tv_country_code,
            R.id.layout_network_security,
            R.id.tv_network,
            R.id.tv_security,
            R.id.tv_traffic,
        )
        listOf(R.id.layout_share, R.id.layout_edit, R.id.layout_remove, R.id.layout_more).forEach { id ->
            assertTouchTarget(root.findViewById(id), "main row action $id")
        }

        layoutAtWidth(root, 320)
        val card = root.findViewById<View>(R.id.layout_card)
        listOf(R.id.layout_share, R.id.layout_edit, R.id.layout_remove).forEach { id ->
            val button = root.findViewById<View>(id)
            assertTrue(
                "main row action $id must stay inside the 320dp card, left=${button.left} right=${button.right} card=${card.width}",
                button.left >= 0 && button.right <= card.width,
            )
        }
    }

    @Test
    fun mainGridMoreButtonMeetsFortyEightDpAndKeepsIds() {
        val root = inflate(R.layout.item_recycler_main_grid)
        assertIds(
            root,
            R.id.item_bg,
            R.id.layout_card,
            R.id.info_container,
            R.id.tv_name,
            R.id.iv_pin_indicator,
            R.id.tv_statistics,
            R.id.tv_type,
            R.id.layout_subscription,
            R.id.tv_subscription,
            R.id.layout_more,
            R.id.tv_test_result,
            R.id.tv_country_code,
            R.id.tv_traffic,
            R.id.layout_network_security,
            R.id.tv_network,
            R.id.tv_security,
            R.id.v_status_dot,
        )
        assertTouchTarget(root.findViewById(R.id.layout_more), "grid more button")
    }

    @Test
    fun subscriptionRowActionsMeetFortyEightDpAndUsageChipStaysInsideCard() {
        val root = inflate(R.layout.item_recycler_sub_setting)
        assertIds(
            root,
            R.id.layout_card,
            R.id.info_container,
            R.id.tv_name,
            R.id.chk_enable,
            R.id.tv_url,
            R.id.tv_server_count,
            R.id.tv_subscription_usage,
            R.id.tv_subscription_expire,
            R.id.tv_last_updated,
            R.id.layout_share,
            R.id.layout_edit,
            R.id.layout_remove,
        )
        listOf(R.id.layout_share, R.id.layout_edit, R.id.layout_remove).forEach { id ->
            assertTouchTarget(root.findViewById(id), "subscription action $id")
        }

        val usage = root.findViewById<TextView>(R.id.tv_subscription_usage)
        val usageParams = usage.layoutParams as ConstraintLayout.LayoutParams
        assertEquals(
            "tv_subscription_usage must be constrained to the card end",
            ConstraintLayout.LayoutParams.PARENT_ID,
            usageParams.endToEnd,
        )
        assertEquals("tv_subscription_usage must stay single-line", 1, usage.maxLines)
        assertEquals("tv_subscription_usage must ellipsize", TextUtils.TruncateAt.END, usage.ellipsize)

        root.findViewById<TextView>(R.id.tv_server_count).text = "128 servers"
        usage.visibility = View.VISIBLE
        usage.text = "Used 987.65 GB of 1024.00 GB · expires 2099-12-31 with a very long quota label"
        layoutAtWidth(root, 320)

        val card = root.findViewById<View>(R.id.layout_card)
        val usageRight = rightInside(usage, card)
        assertTrue(
            "tv_subscription_usage must stay inside the 320dp card, right=$usageRight card=${card.width}",
            usage.width > 0 && usageRight <= card.width,
        )
    }

    @Test
    fun userAssetRowUsesSixteenDpCardAndFortyEightDpActions() {
        val root = inflate(R.layout.item_recycler_user_asset)
        assertIds(
            root,
            R.id.layout_card,
            R.id.info_container,
            R.id.asset_name,
            R.id.asset_properties,
            R.id.layout_edit,
            R.id.layout_remove,
        )
        val card = root.findViewById<MaterialCardView>(R.id.layout_card)
        val radiusDp = card.radius / context.resources.displayMetrics.density
        assertEquals("user asset card corner radius must be 16dp", 16f, radiusDp, 0.1f)
        assertTouchTarget(root.findViewById(R.id.layout_edit), "user asset edit")
        assertTouchTarget(root.findViewById(R.id.layout_remove), "user asset remove")
    }

    @Test
    fun bypassPackageNameStaysSingleLineWithEllipsis() {
        val root = inflate(R.layout.item_recycler_bypass_list)
        assertIds(
            root,
            R.id.layout_card,
            R.id.icon,
            R.id.name,
            R.id.package_name,
            R.id.switch_button,
        )
        val packageName = root.findViewById<TextView>(R.id.package_name)
        assertEquals("package name must stay on one line", 1, packageName.maxLines)
        assertTrue(
            "package name must ellipsize instead of wrapping mid-word, was ${packageName.ellipsize}",
            packageName.ellipsize == TextUtils.TruncateAt.MIDDLE ||
                packageName.ellipsize == TextUtils.TruncateAt.END,
        )

        root.findViewById<TextView>(R.id.name).text = "Android Auto"
        packageName.text = "com.google.android.projection.gearhead"
        layoutAtWidth(root, 320)
        assertEquals("package name must not wrap at 320dp", 1, packageName.lineCount)
    }

    @Test
    fun settingsWeatherChipMeetsFortyEightDpAndKeepsSearchIds() {
        val root = inflate(R.layout.activity_settings_search)
        assertIds(
            root,
            R.id.main_content,
            R.id.app_bar,
            R.id.collapsing_toolbar,
            R.id.custom_expanded_subtitle,
            R.id.toolbar,
            R.id.search_card_row,
            R.id.search_card,
            R.id.search_action_view,
            R.id.layout_weather_chip,
            R.id.iv_weather_icon,
            R.id.tv_weather_temp,
            R.id.iv_total_traffic_icon,
            R.id.tv_total_traffic,
            R.id.btn_clear_history,
            R.id.settings_container,
        )
        val chip = root.findViewById<View>(R.id.layout_weather_chip)
        assertTrue("layout_weather_chip must stay a LinearLayout", chip is LinearLayout)
        assertTrue("layout_weather_chip must stay clickable", chip.isClickable)
        assertTouchTarget(chip, "settings weather chip")
    }

    @Test
    fun searchPreferenceBarKeepsEditTextIdsAndFortyEightDpActions() {
        val root = inflate(R.layout.searchpreference_searchbar)
        assertIds(root, R.id.search_card, R.id.search, R.id.clear, R.id.more)
        val search = root.findViewById<View>(R.id.search)
        assertTrue("search field must stay an EditText", search is EditText)
        assertTrue("clear must stay an ImageView", root.findViewById<View>(R.id.clear) is ImageView)
        assertTrue("more must stay an ImageView", root.findViewById<View>(R.id.more) is ImageView)

        val card = root.findViewById<MaterialCardView>(R.id.search_card)
        val radiusDp = card.radius / context.resources.displayMetrics.density
        assertEquals("search bar must keep the Material pill radius", 28f, radiusDp, 0.1f)
        val searchHeight = maxOf(
            if (search.layoutParams.height > 0) search.layoutParams.height else 0,
            search.minimumHeight,
        )
        assertTrue(
            "search field height must be >= 48dp, was ${searchHeight}px (min ${dp(48)}px)",
            searchHeight >= dp(48),
        )
        assertTouchTarget(root.findViewById(R.id.clear), "search clear")
        assertTouchTarget(root.findViewById(R.id.more), "search more")
    }

    private fun inflate(layoutId: Int): View {
        return LayoutInflater.from(context).inflate(layoutId, null, false)
    }

    private fun layoutAtWidth(root: View, widthDp: Int) {
        val widthPx = dp(widthDp)
        root.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }

    private fun assertIds(root: View, vararg ids: Int) {
        ids.forEach { id ->
            assertNotNull("missing view id $id", root.findViewById<View>(id))
        }
    }

    private fun assertTouchTarget(view: View, label: String) {
        val minPx = dp(48)
        val params = view.layoutParams
        val width = maxOf(if (params.width > 0) params.width else 0, view.minimumWidth)
        val height = maxOf(if (params.height > 0) params.height else 0, view.minimumHeight)
        assertTrue("$label width must be >= 48dp, was ${width}px (min ${minPx}px)", width >= minPx)
        assertTrue("$label height must be >= 48dp, was ${height}px (min ${minPx}px)", height >= minPx)
    }

    private fun rightInside(view: View, ancestor: View): Int {
        var right = view.right
        var current = view.parent as? View
        while (current != null && current !== ancestor) {
            right += current.left
            current = current.parent as? View
        }
        return right
    }

    private fun dp(value: Int): Int {
        return (value * context.resources.displayMetrics.density).toInt()
    }
}
