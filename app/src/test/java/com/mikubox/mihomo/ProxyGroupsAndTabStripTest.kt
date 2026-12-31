package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.CollapsingToolbarLayout
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.tabs.TabLayout
import com.miku.ray.MikuRouting
import com.miku.ray.R
import com.miku.ray.ui.main.ProxyGroupsActivity
import com.miku.ray.ui.main.TabPillMaskLayout
import com.miku.ray.ui.main.TabStripSupport
import com.miku.ray.util.getColorAttr
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.fakes.RoboMenuItem
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = Application::class,
    shadows = [UiFeedbackShadowMmkv::class],
)
class ProxyGroupsAndTabStripTest {

    @Before
    fun setUp() {
        UiFeedbackShadowMmkv.reset()
        MikuRouting.impl = null
    }

    @After
    fun tearDown() {
        MikuRouting.impl = null
        UiFeedbackShadowMmkv.reset()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun midSlidePillMaskKeepsCoveredAndUncoveredPixelsUnblended() {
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
        val second = TabStripSupport.inflateTabView(LayoutInflater.from(context), tabLayout)
        second.findViewById<TextView>(R.id.tab_label).text = "Streaming-Very-Lo"
        second.findViewById<TextView>(R.id.tab_badge).apply {
            text = "4"
            visibility = View.VISIBLE
        }
        tabLayout.addTab(tabLayout.newTab().setCustomView(first))
        tabLayout.addTab(tabLayout.newTab().setCustomView(second))

        layoutTabStrip(tabLayout)
        tabLayout.getTabAt(0)?.select()
        layoutTabStrip(tabLayout)

        val mask = second as TabPillMaskLayout
        assertTrue("Tab content root must be TabPillMaskLayout", mask.width > 0 && mask.height > 0)
        val pillRight = mask.width / 2f
        mask.setIndicatorMask(0f, 0f, pillRight, mask.height.toFloat(), mask.height / 2f)

        val uncovered = context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        val covered = context.getColorAttr(com.google.android.material.R.attr.colorOnPrimary)
        val primary = context.getColorAttr(androidx.appcompat.R.attr.colorPrimary)
        val card = context.getColorAttr(com.google.android.material.R.attr.colorSurface)
        val blended = ColorUtils.blendARGB(uncovered, covered, 0.5f)

        val bitmap = Bitmap.createBitmap(mask.width, mask.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(card)
        mask.draw(canvas)

        val cut = pillRight.toInt()
        val leftCovered = countNear(bitmap, 0, cut, covered)
        val rightUncovered = countNear(bitmap, cut, mask.width, uncovered)
        val leftBlended = countNear(bitmap, 0, cut, blended)
        val rightBlended = countNear(bitmap, cut, mask.width, blended)
        assertTrue(
            "Inside-pill label pixels must stay colorOnPrimary, not mid-grey; coveredHits=$leftCovered blendedHits=$leftBlended",
            leftCovered > 8 && leftBlended == 0,
        )
        assertTrue(
            "Outside-pill label pixels must stay colorOnSurfaceVariant, not mid-grey; uncoveredHits=$rightUncovered blendedHits=$rightBlended",
            rightUncovered > 8 && rightUncovered > rightBlended * 2,
        )
        assertTrue(
            "Inside-pill text must stay readable on the teal pill, contrast=${contrastRatio(covered, primary)}",
            contrastRatio(covered, primary) > 2.51f,
        )

        val badge = mask.findViewById<TextView>(R.id.tab_badge)
        val badgeFillX = (badge.left + 3).coerceAtMost(badge.right - 1)
        val badgeFillY = badge.top + badge.height / 2
        val badgeFill = bitmap.getPixel(badgeFillX, badgeFillY)
        if (badgeFillX < cut) {
            assertTrue(
                "Badge fill inside the pill must invert to colorOnPrimary, actual=${hex(badgeFill)}",
                colorDistance(badgeFill, covered) <= 36,
            )
        } else {
            assertTrue(
                "Badge fill outside the pill must stay colorPrimary, actual=${hex(badgeFill)}",
                colorDistance(badgeFill, primary) <= 36,
            )
        }

        mask.setIndicatorMask(
            badge.left.toFloat(),
            0f,
            badge.right.toFloat(),
            mask.height.toFloat(),
            mask.height / 2f,
        )
        canvas.drawColor(card)
        mask.draw(canvas)
        val invertedFill = bitmap.getPixel(badgeFillX, badgeFillY)
        assertTrue(
            "Badge covered by the pill must use colorOnPrimary fill, actual=${hex(invertedFill)} primary=${hex(primary)}",
            colorDistance(invertedFill, covered) <= 36 && colorDistance(invertedFill, primary) > 36,
        )
        val badgeTextPixel = firstNear(bitmap, badge.left, badge.top, badge.right, badge.bottom, primary)
        assertTrue(
            "Badge number inside the pill must stay colorPrimary, found=${badgeTextPixel?.let(::hex)}",
            badgeTextPixel != null,
        )

        val resting = mask.findViewById<TextView>(R.id.tab_label).currentTextColor
        assertTrue(
            "Resting label color must not stay blended grey after the mask pass, actual=${hex(resting)}",
            colorDistance(resting, blended) > 24,
        )

        tabLayout.getTabAt(1)?.select()
        tabLayout.setScrollPosition(0, 0.5f, false, true)
        layoutTabStrip(tabLayout)
        TabStripSupport.refresh(tabLayout)
        val midBitmap = Bitmap.createBitmap(mask.width, mask.height, Bitmap.Config.ARGB_8888)
        val midCanvas = Canvas(midBitmap)
        midCanvas.drawColor(card)
        mask.draw(midCanvas)
        val label = mask.findViewById<TextView>(R.id.tab_label)
        val indicator = tabLayout.tabSelectedIndicator!!.bounds
        val tabView = tabLayout.getTabAt(1)!!.view
        val midCut = (indicator.right - tabView.left - mask.left).coerceIn(label.left + 1, label.right - 1)
        val midCovered = countNearRect(midBitmap, label.left, label.top, midCut, label.bottom, covered)
        val midUncovered = countNearRect(midBitmap, midCut, label.top, label.right, label.bottom, uncovered)
        val midBlended = countNearRect(midBitmap, label.left, label.top, label.right, label.bottom, blended)
        assertTrue(
            "TabStripSupport mid-slide refresh must split the label at the pill, cut=$midCut covered=$midCovered uncovered=$midUncovered blended=$midBlended indicator=$indicator",
            midCovered > 4 && midUncovered > 4 && midBlended < midUncovered,
        )

        tabLayout.setScrollPosition(1, 0f, false, true)
        layoutTabStrip(tabLayout)
        TabStripSupport.refresh(tabLayout)
        val selectedLabel = mask.findViewById<TextView>(R.id.tab_label)
        assertEquals(
            "Fully covered selected tab must rest on colorOnPrimary, actual=${hex(selectedLabel.currentTextColor)}",
            covered,
            selectedLabel.currentTextColor,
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
                "fontScale=$fontScale tab strip must not use Android horizontal fading edges",
                !tabLayout.isHorizontalFadingEdgeEnabled,
            )
            val fadeHost = root.findViewById<ViewGroup>(R.id.group_tab_card)
            assertTrue(
                "fontScale=$fontScale shared tab strip must install straight edge fades",
                fadeHost.findViewById<View>(R.id.tab_strip_fade_start) != null &&
                    fadeHost.findViewById<View>(R.id.tab_strip_fade_end) != null,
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
        assertFalse("Member list scrollbar must stay visible instead of fading", list.isScrollbarFadingEnabled)
        assertEquals(
            "Member list scrollbar must overlay inside the list gutter",
            View.SCROLLBARS_INSIDE_OVERLAY,
            list.scrollBarStyle,
        )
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
        val list = root.findViewById<RecyclerView>(R.id.member_list)
        assertTrue("Landscape member list must show a vertical scrollbar", list.isVerticalScrollBarEnabled)
        assertFalse(
            "Landscape member list scrollbar must stay visible instead of fading",
            list.isScrollbarFadingEnabled,
        )
        assertProxyGroupsChromeMatchesColorBg(root, context)
        val activity = launchProxyGroups()
        val liveBar = activity.findViewById<AppBarLayout>(R.id.app_bar)
        assertTrue(
            "Live proxy AppBarLayout must not run a lift state-list animator, actual=${liveBar.stateListAnimator}",
            liveBar.stateListAnimator == null,
        )
        assertEquals("Live proxy AppBarLayout elevation must stay 0", 0f, liveBar.elevation, 0.01f)
    }

    @Test
    fun proxyGroupsAppBarMatchesColorBgWithoutLiftBand() {
        val context = themedContext()
        val root = LayoutInflater.from(context).inflate(R.layout.activity_proxy_groups, null)
        assertProxyGroupsChromeMatchesColorBg(root, context)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tabStripUsesCardGradientFadesInsteadOfHorizontalFadingEdges() {
        val context = themedContext()
        val root = LayoutInflater.from(context).inflate(R.layout.activity_proxy_groups, null)
        root.findViewById<View>(R.id.group_tab_card).visibility = View.VISIBLE
        val tabLayout = root.findViewById<TabLayout>(R.id.group_tab)
        assertFalse(
            "Inflated proxy tab strip must not request Android horizontal fading edges",
            tabLayout.isHorizontalFadingEdgeEnabled,
        )

        TabStripSupport.attach(tabLayout)
        assertFalse(
            "TabStripSupport must keep horizontal fading edges disabled",
            tabLayout.isHorizontalFadingEdgeEnabled,
        )

        val host = root.findViewById<ViewGroup>(R.id.group_tab_card)
        val startFade = host.findViewById<View>(R.id.tab_strip_fade_start)
        val endFade = host.findViewById<View>(R.id.tab_strip_fade_end)
        assertTrue("Left fade must draw outside the rounded tab clip", startFade?.parent === host)
        assertTrue("Right fade must draw outside the rounded tab clip", endFade?.parent === host)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, startFade.importantForAccessibility)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, endFade.importantForAccessibility)
        assertFalse("Fade overlays must not steal tab taps", startFade.isClickable || endFade.isClickable)

        val card = context.getColorAttr(R.attr.colorCard)
        assertFadeGradient(startFade, card, start = true)
        assertFadeGradient(endFade, card, start = false)

        val density = context.resources.displayMetrics.density
        val fadeWidth = (28 * density).toInt()
        assertTrue(
            "Fade overlays must span about 28dp, start=${startFade.layoutParams.width} end=${endFade.layoutParams.width}",
            startFade.layoutParams.width in (fadeWidth - 2)..(fadeWidth + 2) &&
                endFade.layoutParams.width in (fadeWidth - 2)..(fadeWidth + 2),
        )

        addTab(context, tabLayout, "A", "1")
        addTab(context, tabLayout, "B", "2")
        layoutProxyRoot(root)
        TabStripSupport.syncGeometry(tabLayout)
        assertFalse("Short tab strips must not scroll", tabLayout.canScrollHorizontally(1) || tabLayout.canScrollHorizontally(-1))
        assertFadeHidden(startFade, "Short strips must hide the left fade")
        assertFadeHidden(endFade, "Short strips must hide the right fade")

        repeat(8) { index ->
            addTab(context, tabLayout, "VeryLongProxyGroupName$index", "${index + 3}")
        }
        layoutProxyRoot(root)
        TabStripSupport.syncGeometry(tabLayout)
        assertTrue("Long tab strips must scroll toward the end", tabLayout.canScrollHorizontally(1))
        assertFadeHidden(startFade, "Start of a long strip must hide the left fade")
        assertFadeShown(endFade, "Start of a long strip must show the right fade")

        val scrollRange = tabLayout.getChildAt(0).width - tabLayout.width
        tabLayout.scrollTo(scrollRange / 2, 0)
        TabStripSupport.syncGeometry(tabLayout)
        assertFadeShown(startFade, "Middle of a long strip must show the left fade")
        assertFadeShown(endFade, "Middle of a long strip must show the right fade")

        tabLayout.scrollTo(scrollRange, 0)
        layoutProxyRoot(root)
        TabStripSupport.syncGeometry(tabLayout)
        assertTrue("Scrolled tab strip must still be able to scroll back", tabLayout.canScrollHorizontally(-1))
        assertFadeShown(startFade, "Scrolled strip must show the left fade")
        assertFalse("Tab strip must be at the end", tabLayout.canScrollHorizontally(1))
        assertFadeHidden(endFade, "End of a long strip must hide the right fade")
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

    private fun countNear(bitmap: Bitmap, left: Int, right: Int, color: Int): Int {
        return countNearRect(bitmap, left, 0, right, bitmap.height, color)
    }

    private fun countNearRect(
        bitmap: Bitmap,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        color: Int,
    ): Int {
        var hits = 0
        val start = left.coerceAtLeast(0)
        val end = right.coerceAtMost(bitmap.width)
        val topEdge = top.coerceAtLeast(0)
        val bottomEdge = bottom.coerceAtMost(bitmap.height)
        for (x in start until end) {
            for (y in topEdge until bottomEdge) {
                if (colorDistance(bitmap.getPixel(x, y), color) <= 28) hits++
            }
        }
        return hits
    }

    private fun firstNear(
        bitmap: Bitmap,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        color: Int,
    ): Int? {
        for (x in left.coerceAtLeast(0) until right.coerceAtMost(bitmap.width)) {
            for (y in top.coerceAtLeast(0) until bottom.coerceAtMost(bitmap.height)) {
                val pixel = bitmap.getPixel(x, y)
                if (colorDistance(pixel, color) <= 28) return pixel
            }
        }
        return null
    }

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

    private fun assertProxyGroupsChromeMatchesColorBg(root: View, context: Context) {
        val colorBg = context.getColorAttr(R.attr.colorBg)
        val appBar = root.findViewById<AppBarLayout>(R.id.app_bar)
        assertEquals(
            "Proxy AppBarLayout background must resolve to colorBg, not the default Material surface",
            colorBg,
            backgroundColor(appBar),
        )
        assertFalse("Proxy AppBarLayout must not lift on scroll", appBar.isLiftOnScroll)
        assertEquals("Proxy AppBarLayout elevation must stay 0", 0f, appBar.elevation, 0.01f)
        val liftColor = AppBarLayout::class.java.getDeclaredField("liftOnScrollColor").apply {
            isAccessible = true
        }.get(appBar) as android.content.res.ColorStateList?
        assertEquals(
            "Scrolled AppBarLayout color must stay colorBg",
            colorBg,
            liftColor?.defaultColor,
        )
        assertEquals(
            "Proxy screen chrome must match colorBg",
            colorBg,
            backgroundColor(root),
        )
        val note = root.findViewById<TextView>(R.id.groups_note)
        val density = context.resources.displayMetrics.density
        assertEquals("groups_note must keep 4dp top breathing room", (4 * density).toInt(), note.paddingTop)
        assertEquals("groups_note must keep 8dp bottom breathing room", (8 * density).toInt(), note.paddingBottom)
    }

    private fun backgroundColor(view: View): Int {
        val background = view.background ?: return Color.TRANSPARENT
        if (background is ColorDrawable) return background.color
        if (background is MaterialShapeDrawable) {
            return background.fillColor?.defaultColor ?: background.resolvedTintColor
        }
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        background.setBounds(0, 0, 8, 8)
        background.draw(Canvas(bitmap))
        return bitmap.getPixel(4, 4)
    }

    private fun addTab(context: Context, tabLayout: TabLayout, label: String, badge: String) {
        val tabView = TabStripSupport.inflateTabView(LayoutInflater.from(context), tabLayout)
        tabView.findViewById<TextView>(R.id.tab_label).text = label
        tabView.findViewById<TextView>(R.id.tab_badge).apply {
            text = badge
            visibility = View.VISIBLE
        }
        tabLayout.addTab(tabLayout.newTab().setCustomView(tabView))
    }

    private fun layoutProxyRoot(root: View) {
        val width = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val height = View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
        root.measure(width, height)
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }

    private fun assertFadeGradient(fade: View, card: Int, start: Boolean) {
        val drawable = fade.background as? GradientDrawable
        assertTrue("Fade overlay must use a GradientDrawable", drawable != null)
        val colors = drawable!!.colors
        assertTrue("Fade gradient must expose two colors", colors != null && colors.size >= 2)
        assertEquals("Fade gradient must start from opaque colorCard", card, colors!![0])
        assertEquals("Fade gradient must end fully transparent", 0, Color.alpha(colors[1]))
        assertEquals(
            if (start) GradientDrawable.Orientation.LEFT_RIGHT else GradientDrawable.Orientation.RIGHT_LEFT,
            drawable.orientation,
        )
    }

    private fun assertFadeHidden(fade: View, message: String) {
        assertTrue(message, fade.visibility != View.VISIBLE || fade.alpha == 0f)
    }

    private fun assertFadeShown(fade: View, message: String) {
        assertTrue(message, fade.visibility == View.VISIBLE && fade.alpha == 1f)
    }
}
