package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Looper
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout
import com.google.android.material.appbar.CollapsingToolbarLayout
import com.miku.ray.MikuRouting
import com.miku.ray.R
import com.miku.ray.ui.main.ProxyGroupsActivity
import com.miku.ray.ui.main.TabStripSupport
import com.miku.ray.util.getColorAttr
import com.tencent.mmkv.MMKV
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.fakes.RoboMenuItem
import kotlin.math.abs

@Implements(MMKV::class)
class ShadowProxyGroupsMmkv {
    @Implementation
    fun decodeString(key: String): String? = values[key]

    @Implementation
    fun decodeString(key: String, defaultValue: String?): String? = values[key] ?: defaultValue

    @Implementation
    fun encode(key: String, value: String?): Boolean {
        if (value == null) values.remove(key) else values[key] = value
        return true
    }

    @Implementation
    fun decodeBool(key: String, defaultValue: Boolean): Boolean = boolValues[key] ?: defaultValue

    @Implementation
    fun encode(key: String, value: Boolean): Boolean {
        boolValues[key] = value
        return true
    }

    companion object {
        val values = mutableMapOf<String, String>()
        val boolValues = mutableMapOf<String, Boolean>()

        fun reset() {
            values.clear()
            boolValues.clear()
        }

        @JvmStatic
        @Implementation
        fun mmkvWithID(mmapID: String, mode: Int): MMKV = Shadow.newInstanceOf(MMKV::class.java)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = Application::class,
    shadows = [ShadowProxyGroupsMmkv::class],
)
class ProxyGroupsAndTabStripTest {

    @Before
    fun setUp() {
        ShadowProxyGroupsMmkv.reset()
        MikuRouting.impl = null
    }

    @After
    fun tearDown() {
        MikuRouting.impl = null
        ShadowProxyGroupsMmkv.reset()
    }

    @Test
    fun midSlideTabTintFollowsIndicatorOverlapInsteadOfInstantSelectedFlip() {
        val context = themedContext()
        val tabLayout = TabLayout(context).apply {
            tabMode = TabLayout.MODE_SCROLLABLE
            setSelectedTabIndicator(R.drawable.uwu_tabs_rounded_indicator)
            setSelectedTabIndicatorColor(context.getColorAttr(androidx.appcompat.R.attr.colorPrimary))
            isTabIndicatorFullWidth = true
        }
        TabStripSupport.attach(tabLayout)

        val first = TabStripSupport.inflateTabView(LayoutInflater.from(context), tabLayout)
        first.findViewById<TextView>(R.id.tab_label).text = "Auto"
        first.findViewById<TextView>(R.id.tab_badge).apply {
            text = "2"
            visibility = View.VISIBLE
        }
        val second = TabStripSupport.inflateTabView(LayoutInflater.from(context), tabLayout)
        second.findViewById<TextView>(R.id.tab_label).text = "VeryLongGroupName"
        second.findViewById<TextView>(R.id.tab_badge).apply {
            text = "8"
            visibility = View.VISIBLE
        }
        tabLayout.addTab(tabLayout.newTab().setCustomView(first))
        tabLayout.addTab(tabLayout.newTab().setCustomView(second))

        layoutTabStrip(tabLayout)
        tabLayout.getTabAt(0)?.select()
        layoutTabStrip(tabLayout)

        tabLayout.getTabAt(1)?.select()
        tabLayout.setScrollPosition(0, 0.5f, false, true)
        layoutTabStrip(tabLayout)
        TabStripSupport.refresh(tabLayout)

        val uncovered = context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        val covered = context.getColorAttr(com.google.android.material.R.attr.colorOnPrimary)
        val secondLabel = second.findViewById<TextView>(R.id.tab_label)
        val coverage = indicatorCoverage(tabLayout, tabLayout.getTabAt(1)!!.view)
        assertTrue("Mid-slide indicator should partially cover tab 1, coverage=$coverage", coverage in 0.05f..0.95f)

        val expected = ColorUtils.blendARGB(uncovered, covered, coverage)
        val actual = secondLabel.currentTextColor
        assertTrue(
            "Tab 1 label must blend with indicator coverage, not flip instantly; coverage=$coverage actual=${hex(actual)} expected=${hex(expected)} selected=${hex(covered)} unselected=${hex(uncovered)}",
            colorDistance(actual, expected) <= 24 && colorDistance(actual, covered) > 24,
        )
        assertTrue(
            "Mid-slide label must stay readable against both the pill and the card",
            contrastRatio(actual, context.getColorAttr(androidx.appcompat.R.attr.colorPrimary)) >= 1.6f ||
                coverage < 0.35f,
        )
    }

    @Test
    fun tabStripGeometrySurvivesLargeFontScalesWithoutClippingOrHardEdges() {
        for (fontScale in listOf(1.0f, 1.3f, 1.5f)) {
            val context = themedContext(fontScale)
            val root = LayoutInflater.from(context).inflate(R.layout.activity_proxy_groups, null)
            root.findViewById<View>(R.id.group_tab_card).visibility = View.VISIBLE
            val tabLayout = root.findViewById<TabLayout>(R.id.group_tab)
            TabStripSupport.attach(tabLayout)

            val tabView = TabStripSupport.inflateTabView(LayoutInflater.from(context), tabLayout)
            val label = tabView.findViewById<TextView>(R.id.tab_label)
            label.text = "ExtremelyLongProxyGroupNameThatShouldEllipsize"
            tabLayout.addTab(tabLayout.newTab().setCustomView(tabView))
            TabStripSupport.syncGeometry(tabLayout)

            val width = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
            val height = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            root.measure(width, height)
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            tabView.measure(
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )

            val density = context.resources.displayMetrics.density
            val minTabHeight = (40 * density).toInt()
            assertTrue(
                "fontScale=$fontScale tab strip must stay at least 40dp, height=${tabLayout.measuredHeight}",
                tabLayout.measuredHeight >= minTabHeight,
            )
            val needed = label.measuredHeight + tabView.paddingTop + tabView.paddingBottom
            assertTrue(
                "fontScale=$fontScale tab height ${tabLayout.measuredHeight} must fit label ${label.measuredHeight} plus padding; tabView=${tabView.measuredHeight} pad=${tabView.paddingTop}+${tabView.paddingBottom} tabItem=${tabLayout.getTabAt(0)?.view?.measuredHeight} density=${density}",
                tabLayout.measuredHeight >= needed,
            )
            assertTrue(
                "fontScale=$fontScale label must not clip inside the tab, labelBottom=${label.bottom} tabHeight=${tabView.measuredHeight}",
                label.measuredHeight <= tabView.measuredHeight - tabView.paddingTop - tabView.paddingBottom + 1,
            )
            assertTrue(
                "fontScale=$fontScale horizontal fading edges must soften clipped labels",
                tabLayout.isHorizontalFadingEdgeEnabled,
            )
            assertTrue(
                "fontScale=$fontScale fading edge length should be about 24dp, was ${tabLayout.horizontalFadingEdgeLength}",
                tabLayout.horizontalFadingEdgeLength >= (20 * density).toInt(),
            )
            assertTrue(
                "fontScale=$fontScale long labels must ellipsize at the end",
                label.ellipsize == TextUtils.TruncateAt.END,
            )
            val maxWidthDp = label.maxWidth / density
            assertTrue(
                "fontScale=$fontScale label maxWidth must cap long names around 200-220dp, was ${maxWidthDp}dp",
                maxWidthDp in 200f..220f,
            )
        }
    }

    @Test
    fun repeatedRenderTabsKeepsASingleSelectionListener() {
        MikuRouting.impl = object : MikuRouting.Impl {
            override fun state() = MikuRouting.State("rule", null, emptyList())
            override fun mode(value: String) = true
            override fun exit(name: String) = true
            override fun activeProfileId(): String = "p1"
            override fun groups(profileId: String?) = listOf(
                MikuRouting.Group(
                    name = "Auto",
                    type = "url-test",
                    members = listOf(MikuRouting.Exit("Fast", group = false, delay = 6, type = "VLESS")),
                    selected = "Fast",
                ),
                MikuRouting.Group(
                    name = "Pick",
                    type = "select",
                    members = listOf(MikuRouting.Exit("Tokyo", group = false, delay = 12, type = "Trojan")),
                    selected = "Tokyo",
                ),
            )
            override fun selectGroupMember(group: String, member: String, profileId: String?) = true
            override fun delay(name: String) = 10
        }

        val activity = launchProxyGroups()
        val tabs = activity.findViewById<TabLayout>(R.id.group_tab)
        assertTrue("Groups should render as tabs", pumpUntil { tabs.tabCount == 2 })

        val renderTabs = ProxyGroupsActivity::class.java.getDeclaredMethod("renderTabs").apply {
            isAccessible = true
        }
        repeat(3) {
            renderTabs.invoke(activity)
            shadowOf(Looper.getMainLooper()).idle()
        }

        assertEquals(
            "Repeated renderTabs() must not stack OnTabSelectedListener instances",
            1,
            tabSelectedListenerCount(tabs),
        )

        var selectionCallbacks = 0
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                selectionCallbacks++
            }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        tabs.getTabAt(1)?.select()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("One tab switch must notify listeners once", 1, selectionCallbacks)
        assertEquals(
            "Activity listener plus the test probe should be the only listeners",
            2,
            tabSelectedListenerCount(tabs),
        )
    }

    @Test
    fun sortByDelayPlacesPositiveLatenciesBeforeFailedUnprobedAndTestingRows() {
        MikuRouting.impl = object : MikuRouting.Impl {
            override fun state() = MikuRouting.State("rule", null, emptyList())
            override fun mode(value: String) = true
            override fun exit(name: String) = true
            override fun activeProfileId(): String = "p1"
            override fun groups(profileId: String?) = listOf(
                MikuRouting.Group(
                    name = "Pick",
                    type = "select",
                    members = listOf(
                        MikuRouting.Exit("US-Fail-Socks", group = false, delay = 0, type = "Socks"),
                        MikuRouting.Exit("Fast", group = false, delay = 6, type = "VLESS"),
                        MikuRouting.Exit("Mid", group = false, delay = 12, type = "VLESS"),
                        MikuRouting.Exit("Slow", group = false, delay = 511, type = "Trojan"),
                        MikuRouting.Exit("Unknown", group = false, delay = -1, type = "VLESS"),
                    ),
                    selected = "Fast",
                ),
            )
            override fun selectGroupMember(group: String, member: String, profileId: String?) = true
            override fun delay(name: String) = if (name == "US-Fail-Socks") -1 else 10
        }

        val activity = launchProxyGroups()
        val recycler = activity.findViewById<RecyclerView>(R.id.member_list)
        assertTrue("Member rows should render", pumpUntil { rowNames(recycler).size == 5 })

        val failRow = (0 until recycler.childCount)
            .map { recycler.getChildAt(it) }
            .first { it.findViewById<TextView>(R.id.member_name).text.toString() == "US-Fail-Socks" }
        failRow.findViewById<View>(R.id.member_test).performClick()
        assertTrue(
            "Failed probe should render as a dash",
            pumpUntil { rowDelay(recycler, "US-Fail-Socks") == "\u2014" },
        )

        activity.onOptionsItemSelected(RoboMenuItem(R.id.action_sort_delay))
        assertTrue(
            "Sort should put 6/12/511 before the failed dash; rows=${rowNames(recycler)}",
            pumpUntil {
                rowNames(recycler) == listOf("Fast", "Mid", "Slow", "US-Fail-Socks", "Unknown")
            },
        )
    }

    @Test
    fun delayColorsDistinguishFailureTestingAndPositiveLatency() {
        val probeGate = java.util.concurrent.CountDownLatch(1)
        MikuRouting.impl = object : MikuRouting.Impl {
            override fun state() = MikuRouting.State("rule", null, emptyList())
            override fun mode(value: String) = true
            override fun exit(name: String) = true
            override fun activeProfileId(): String = "p1"
            override fun groups(profileId: String?) = listOf(
                MikuRouting.Group(
                    name = "Pick",
                    type = "select",
                    members = listOf(
                        MikuRouting.Exit("Fast", group = false, delay = 6, type = "VLESS"),
                        MikuRouting.Exit("US-Fail-Socks", group = false, delay = -1, type = "Socks"),
                        MikuRouting.Exit("Pending", group = false, delay = -1, type = "VLESS"),
                    ),
                    selected = "Fast",
                ),
            )
            override fun selectGroupMember(group: String, member: String, profileId: String?) = true
            override fun delay(name: String): Int {
                if (name == "Pending") probeGate.await(2, java.util.concurrent.TimeUnit.SECONDS)
                return if (name == "US-Fail-Socks") -1 else 6
            }
        }

        val activity = launchProxyGroups()
        val recycler = activity.findViewById<RecyclerView>(R.id.member_list)
        assertTrue("Member rows should render", pumpUntil { rowNames(recycler).size == 3 })

        clickProbe(recycler, "US-Fail-Socks")
        assertTrue("Failed probe should show a dash", pumpUntil { rowDelay(recycler, "US-Fail-Socks") == "\u2014" })
        clickProbe(recycler, "Pending")
        assertTrue("Running probe should show an ellipsis", pumpUntil { rowDelay(recycler, "Pending") == "\u2026" })

        val ping = ContextCompat.getColor(activity, R.color.colorPing)
        val error = activity.getColorAttr(androidx.appcompat.R.attr.colorError)
        val muted = activity.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        val fastColor = rowDelayColor(recycler, "Fast")
        val failColor = rowDelayColor(recycler, "US-Fail-Socks")
        val pendingColor = rowDelayColor(recycler, "Pending")

        assertEquals("Positive latency must keep the ping color", ping, fastColor)
        assertTrue("Failure dash must not use success green", failColor != ping)
        assertEquals("Failure dash must use the theme error color", error, failColor)
        assertTrue("Testing ellipsis must not use success green", pendingColor != ping)
        assertEquals("Testing ellipsis must use the muted surface color", muted, pendingColor)
        probeGate.countDown()
    }

    @Test
    fun blankMemberTypeLeavesNoExtraVerticalGap() {
        MikuRouting.impl = object : MikuRouting.Impl {
            override fun state() = MikuRouting.State("rule", null, emptyList())
            override fun mode(value: String) = true
            override fun exit(name: String) = true
            override fun activeProfileId(): String = "p1"
            override fun groups(profileId: String?) = listOf(
                MikuRouting.Group(
                    name = "Pick",
                    type = "select",
                    members = listOf(
                        MikuRouting.Exit("NoType", group = false, delay = 6, type = ""),
                        MikuRouting.Exit("Typed", group = false, delay = 12, type = "VLESS"),
                    ),
                    selected = "NoType",
                ),
            )
            override fun selectGroupMember(group: String, member: String, profileId: String?) = true
            override fun delay(name: String) = 10
        }

        val activity = launchProxyGroups()
        val recycler = activity.findViewById<RecyclerView>(R.id.member_list)
        assertTrue("Member rows should render", pumpUntil { rowNames(recycler).size == 2 })

        val blankRow = recycler.getChildAt(0)
        val typedRow = recycler.getChildAt(1)
        val blankType = blankRow.findViewById<View>(R.id.member_type)
        val blankName = blankRow.findViewById<TextView>(R.id.member_name)
        val typedName = typedRow.findViewById<TextView>(R.id.member_name)
        val blankWrapper = blankType.parent as ViewGroup

        assertEquals("Blank type chip must be hidden", View.GONE, blankType.visibility)
        assertTrue(
            "Blank type wrapper must not keep a 4dp gap; wrapperHeight=${blankWrapper.height} marginTop=${(blankWrapper.layoutParams as ViewGroup.MarginLayoutParams).topMargin}",
            blankWrapper.visibility == View.GONE ||
                (blankWrapper.height == 0 && (blankWrapper.layoutParams as ViewGroup.MarginLayoutParams).topMargin == 0),
        )
        assertTrue(
            "Blank-type title should sit higher than a typed row; blankTop=${blankName.top} typedTop=${typedName.top}",
            blankName.top <= typedName.top,
        )
        val blankFlag = blankRow.findViewById<View>(R.id.member_flag)
        // Flag may be gone when no region is known; fall back to the 32dp lead frame.
        val lead = blankFlag.parent as View
        val nameLoc = IntArray(2)
        val leadLoc = IntArray(2)
        blankName.getLocationOnScreen(nameLoc)
        lead.getLocationOnScreen(leadLoc)
        val nameCenter = nameLoc[1] + blankName.height / 2
        val leadCenter = leadLoc[1] + lead.height / 2
        assertTrue(
            "Blank-type row must stay vertically centered with the lead icon; nameCenter=$nameCenter leadCenter=$leadCenter",
            kotlin.math.abs(nameCenter - leadCenter) <= 4,
        )
    }

    @Test
    fun emptyStateFillsRemainingSpaceAndCenters() {
        val context = themedContext()
        val root = LayoutInflater.from(context).inflate(R.layout.activity_proxy_groups, null)
        val empty = root.findViewById<TextView>(R.id.groups_empty)
        val params = empty.layoutParams as android.widget.LinearLayout.LayoutParams
        assertEquals("Empty state must take remaining height", 0, params.height)
        assertEquals("Empty state must use weight 1", 1f, params.weight)
        assertEquals(
            "Empty state text must be centered",
            android.view.Gravity.CENTER,
            empty.gravity,
        )
    }

    @Test
    fun memberListShowsScrollbarAndProbeTargetIsFortyEightDp() {
        val context = themedContext()
        val root = LayoutInflater.from(context).inflate(R.layout.activity_proxy_groups, null)
        val list = root.findViewById<RecyclerView>(R.id.member_list)
        assertTrue("Member list must show a vertical scrollbar", list.isVerticalScrollBarEnabled)
        assertEquals(
            "Member list overscroll must follow content",
            View.OVER_SCROLL_IF_CONTENT_SCROLLS,
            list.overScrollMode,
        )

        val row = LayoutInflater.from(context).inflate(R.layout.item_proxy_member, null)
        val probe = row.findViewById<View>(R.id.member_test)
        val density = context.resources.displayMetrics.density
        val minTouch = (48 * density).toInt()
        row.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        row.layout(0, 0, row.measuredWidth, row.measuredHeight)
        assertTrue(
            "Probe button touch target must be at least 48dp, was ${probe.measuredWidth}x${probe.measuredHeight}",
            probe.measuredWidth >= minTouch && probe.measuredHeight >= minTouch,
        )
    }

    @Test
    @Config(qualifiers = "land")
    fun landscapeProxyGroupsLayoutInflatesWithCompactToolbarAndRequiredIds() {
        val context = themedContext()
        val root = LayoutInflater.from(context).inflate(R.layout.activity_proxy_groups, null)
        assertTrue(
            "Landscape proxy groups must run in landscape",
            context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE,
        )
        listOf(
            R.id.main_content,
            R.id.app_bar,
            R.id.collapsing_toolbar,
            R.id.toolbar,
            R.id.group_tab_card,
            R.id.group_tab,
            R.id.proxy_groups_content,
            R.id.groups_note,
            R.id.member_list,
            R.id.groups_empty,
        ).forEach { id ->
            assertTrue("Landscape layout must keep view id $id", root.findViewById<View>(id) != null)
        }
        val collapsing = root.findViewById<CollapsingToolbarLayout>(R.id.collapsing_toolbar)
        val typed = context.obtainStyledAttributes(intArrayOf(androidx.appcompat.R.attr.actionBarSize))
        val actionBarSize = typed.getDimensionPixelSize(0, 0)
        typed.recycle()
        assertTrue(
            "Landscape toolbar must stay compact, collapsingHeight=${collapsing.layoutParams.height} actionBar=$actionBarSize",
            collapsing.layoutParams.height == actionBarSize ||
                collapsing.layoutParams.height == ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        val large = context.obtainStyledAttributes(
            intArrayOf(com.google.android.material.R.attr.collapsingToolbarLayoutLargeSize),
        )
        val largeSize = large.getDimensionPixelSize(0, 0)
        large.recycle()
        assertTrue(
            "Landscape toolbar must be shorter than the large collapsing title, height=${collapsing.layoutParams.height} large=$largeSize",
            collapsing.layoutParams.height in 1 until largeSize,
        )
    }

    private fun themedContext(fontScale: Float = 1.0f): Context {
        val base = RuntimeEnvironment.getApplication()
        val configuration = Configuration(base.resources.configuration)
        configuration.fontScale = fontScale
        val context = base.createConfigurationContext(configuration)
        context.setTheme(R.style.AppThemeBase)
        return context
    }

    private fun layoutTabStrip(tabLayout: TabLayout) {
        val width = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val height = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        tabLayout.measure(width, height)
        tabLayout.layout(0, 0, tabLayout.measuredWidth, tabLayout.measuredHeight)
        tabLayout.draw(android.graphics.Canvas())
    }

    private fun indicatorCoverage(tabLayout: TabLayout, tabView: View): Float {
        val indicator = tabLayout.tabSelectedIndicator?.bounds ?: return 0f
        val left = tabView.left
        val right = tabView.right
        val overlap = (minOf(right, indicator.right) - maxOf(left, indicator.left)).coerceAtLeast(0)
        val width = (right - left).coerceAtLeast(1)
        return overlap.toFloat() / width.toFloat()
    }

    private fun colorDistance(a: Int, b: Int): Int {
        return abs(Color.red(a) - Color.red(b)) +
            abs(Color.green(a) - Color.green(b)) +
            abs(Color.blue(a) - Color.blue(b))
    }

    private fun contrastRatio(foreground: Int, background: Int): Float {
        val lighter = maxOf(ColorUtils.calculateLuminance(foreground), ColorUtils.calculateLuminance(background))
        val darker = minOf(ColorUtils.calculateLuminance(foreground), ColorUtils.calculateLuminance(background))
        return ((lighter + 0.05) / (darker + 0.05)).toFloat()
    }

    private fun hex(color: Int): String = String.format("#%08X", color)

    private fun launchProxyGroups(): ProxyGroupsActivity {
        val context = RuntimeEnvironment.getApplication()
        val intent = Intent(context, ProxyGroupsActivity::class.java)
            .putExtra(ProxyGroupsActivity.EXTRA_PROFILE_ID, "p1")
        return Robolectric.buildActivity(ProxyGroupsActivity::class.java, intent).setup().get()
    }

    private fun pumpUntil(timeoutMs: Long = 3_000L, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return true
            Thread.sleep(10)
        }
        return condition()
    }

    private fun tabSelectedListenerCount(tabLayout: TabLayout): Int {
        val field = TabLayout::class.java.getDeclaredField("selectedListeners").apply {
            isAccessible = true
        }
        return (field.get(tabLayout) as List<*>).size
    }

    private fun rowNames(recycler: RecyclerView): List<String> {
        recycler.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
        )
        recycler.layout(0, 0, 1080, 1920)
        return (0 until recycler.childCount).map { index ->
            recycler.getChildAt(index).findViewById<TextView>(R.id.member_name).text.toString()
        }
    }

    private fun rowDelay(recycler: RecyclerView, name: String): String? {
        val names = rowNames(recycler)
        val index = names.indexOf(name)
        if (index < 0) return null
        return recycler.getChildAt(index).findViewById<TextView>(R.id.member_delay).text.toString()
    }

    private fun rowDelayColor(recycler: RecyclerView, name: String): Int {
        val names = rowNames(recycler)
        val index = names.indexOf(name)
        return recycler.getChildAt(index).findViewById<TextView>(R.id.member_delay).currentTextColor
    }

    private fun clickProbe(recycler: RecyclerView, name: String) {
        val names = rowNames(recycler)
        val index = names.indexOf(name)
        recycler.getChildAt(index).findViewById<View>(R.id.member_test).performClick()
    }
}
