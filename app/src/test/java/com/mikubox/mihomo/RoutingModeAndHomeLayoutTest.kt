package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout
import com.miku.ray.AppConfig
import com.miku.ray.MikuRouting
import com.miku.ray.R
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.main.GroupServerFragment
import com.miku.ray.ui.main.MainActivity
import com.miku.ray.ui.main.RoutingModeView
import com.miku.ray.ui.main.TabStripSupport
import com.miku.ray.util.getColorAttr
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.routing_mode_home_layout_sandbox"],
)
class RoutingModeAndHomeLayoutTest {

    private lateinit var context: Context
    private var mainController: ActivityController<MainActivity>? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        shadowOf(context as Application)
            .grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        UiFeedbackShadowMmkv.reset()
        MikuRouting.impl = object : MikuRouting.Impl {
            override fun state() = MikuRouting.State("rule", null, emptyList())
            override fun mode(value: String) = true
            override fun exit(name: String) = true
            override fun activeProfileId(): String? = null
            override fun groups(profileId: String?) = emptyList<MikuRouting.Group>()
            override fun selectGroupMember(group: String, member: String, profileId: String?) = false
            override fun delay(name: String) = -1
        }
    }

    @After
    fun tearDown() {
        mainController?.pause()?.stop()?.destroy()
        mainController = null
        MikuRouting.impl = null
        UiFeedbackShadowMmkv.reset()
    }

    @Test
    fun routingModeMidSlideKeepsUncoveredLabelReadableAndBlendsWithPillOverlap() {
        val themed = themedContext()
        val view = RoutingModeView(themed)
        layoutModeView(view, widthPx = 360)
        view.render(MikuRouting.State("rule", null, emptyList()))
        layoutModeView(view, widthPx = 360)

        val uncovered = themed.getColorAttr(com.google.android.material.R.attr.colorOnSurface)
        val covered = themed.getColorAttr(com.google.android.material.R.attr.colorOnPrimary)
        val rule = view.findViewById<TextView>(R.id.routing_mode_tab_rule)
        val global = view.findViewById<TextView>(R.id.routing_mode_tab_global)

        shadowOf(Looper.getMainLooper()).pause()
        view.render(MikuRouting.State("global", null, emptyList()))

        val indicator = indicatorOf(view)
        val track = trackOf(view)
        val globalCoverage = coverage(global, indicator, track)
        assertTrue(
            "Frame 0 of Rule->Global must leave Global mostly uncovered, coverage=$globalCoverage",
            globalCoverage < 0.35f,
        )
        assertTrue(
            "Global must not flip to full colorOnPrimary while the pill still sits on Rule; color=${hex(global.currentTextColor)} covered=${hex(covered)}",
            colorDistance(global.currentTextColor, covered) > 24,
        )
        val expectedGlobal = ColorUtils.blendARGB(uncovered, covered, globalCoverage)
        assertTrue(
            "Global label must blend with indicator coverage; actual=${hex(global.currentTextColor)} expected=${hex(expectedGlobal)} coverage=$globalCoverage",
            colorDistance(global.currentTextColor, expectedGlobal) <= 24,
        )
        assertTrue(
            "Rule must stay readable on the still-covering pill; color=${hex(rule.currentTextColor)}",
            colorDistance(rule.currentTextColor, covered) <= 36 || coverage(rule, indicator, track) < 0.5f,
        )

        indicator.translationX = track.width / 3f * 0.5f
        view.refreshTheme()
        val midCoverage = coverage(global, indicator, track)
        assertTrue("Halfway slide should partially cover Global, coverage=$midCoverage", midCoverage in 0.2f..0.8f)
        val expectedMid = ColorUtils.blendARGB(uncovered, covered, midCoverage)
        assertTrue(
            "Mid-slide Global color must interpolate with coverage; actual=${hex(global.currentTextColor)} expected=${hex(expectedMid)} coverage=$midCoverage",
            colorDistance(global.currentTextColor, expectedMid) <= 24 &&
                colorDistance(global.currentTextColor, covered) > 18,
        )
    }

    @Test
    fun routingModeOddWidthPillCoversLastSegmentInLtrAndRtlWithTwentyTwoDpRadius() {
        for (rtl in listOf(false, true)) {
            for (widthPx in listOf(302, 1001)) {
                val themed = themedContext()
                val view = RoutingModeView(themed)
                view.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                layoutModeView(view, widthPx)
                view.render(MikuRouting.State("direct", null, emptyList()))
                layoutModeView(view, widthPx)
        shadowOf(Looper.getMainLooper()).idle()
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(400))

                val track = trackOf(view)
                val indicator = indicatorOf(view)
                val density = themed.resources.displayMetrics.density
                val radius = (indicator.background as GradientDrawable).cornerRadius
                assertEquals(
                    "rtl=$rtl width=$widthPx pill corner radius must be 22dp",
                    22f * density,
                    radius,
                    1.0f,
                )

                val visualLeft = indicator.x
                val visualRight = indicator.x + indicator.width
                if (rtl) {
                    assertTrue(
                        "rtl width=$widthPx Direct pill must start at the track's left edge, left=$visualLeft",
                        visualLeft <= 1f,
                    )
                } else {
                    assertTrue(
                        "ltr width=$widthPx Direct pill must reach the track's right edge, right=$visualRight track=${track.width}",
                        visualRight >= track.width - 1f,
                    )
                }

                view.render(MikuRouting.State("rule", null, emptyList()))
                layoutModeView(view, widthPx)
                shadowOf(Looper.getMainLooper()).idle()
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(400))
                val ruleLeft = indicator.x
                val ruleRight = indicator.x + indicator.width
                if (rtl) {
                    assertTrue(
                        "rtl width=$widthPx Rule pill must reach the track's right edge, right=$ruleRight track=${track.width}",
                        ruleRight >= track.width - 1f,
                    )
                } else {
                    assertTrue(
                        "ltr width=$widthPx Rule pill must start at the track's left edge, left=$ruleLeft",
                        ruleLeft <= 1f,
                    )
                }
                assertTrue(
                    "rtl=$rtl width=$widthPx pill must cover a full third without a 1-2px hole, width=${indicator.width} track=${track.width}",
                    indicator.width >= track.width / 3,
                )
            }
        }
    }

    @Test
    fun groupServerListModePadsAtLeastRoutingModeHeightPlusBottomMargin() {
        MmkvManager.encodeSettings(AppConfig.PREF_DOUBLE_COLUMN_DISPLAY, false)
        val activity = launchMain()
        val fragment = GroupServerFragment.newInstance(AppConfig.DEFAULT_SUBSCRIPTION_ID)
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment, "home-list")
            .commitNow()
        shadowOf(Looper.getMainLooper()).idle()

        val density = activity.resources.displayMetrics.density
        val routing = activity.findViewById<View>(R.id.routing_mode)
        val heightPx = (60 * density).toInt()
        val marginPx = (114 * density).toInt()
        routing.layoutParams = routing.layoutParams.apply { height = heightPx }
        (routing.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = marginPx
        routing.measure(
            View.MeasureSpec.makeMeasureSpec(routing.width.coerceAtLeast(1), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        routing.layout(routing.left, routing.top, routing.right, routing.top + heightPx)
        shadowOf(Looper.getMainLooper()).idle()

        val recycler = fragment.requireView().findViewById<RecyclerView>(R.id.recycler_view)
        val minimum = heightPx + marginPx
        assertTrue(
            "List-mode paddingBottom must clear routing_mode 60dp+114dp with no 32dp deficit; padding=${recycler.paddingBottom} minimum=$minimum height=${routing.height} margin=${(routing.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin}",
            recycler.paddingBottom >= minimum,
        )
    }

    @Test
    fun homeLayoutExposesAddSubscriptionDescriptionDropsPagerScrollbarAndGrowsTabsAtLargeFont() {
        val portrait = themedContext()
        val root = LayoutInflater.from(portrait).inflate(R.layout.activity_main, null)
        val addSub = root.findViewById<View>(R.id.btn_add_sub)
        assertNotNull("btn_add_sub must exist", addSub)
        assertFalse(
            "btn_add_sub must expose a localized contentDescription",
            addSub.contentDescription.isNullOrBlank(),
        )
        assertEquals(
            portrait.getString(R.string.btn_add_sub_description),
            addSub.contentDescription.toString(),
        )

        val pager = root.findViewById<View>(R.id.view_pager)
        assertFalse(
            "Horizontal home ViewPager2 must not draw a vertical scrollbar",
            pager.isVerticalScrollBarEnabled,
        )

        val tabGroup = root.findViewById<TabLayout>(R.id.tab_group)
        assertTrue(
            "tab_group must enable horizontal fading edges",
            tabGroup.isHorizontalFadingEdgeEnabled,
        )

        val scaled = themedContext(fontScale = 1.5f)
        val scaledRoot = LayoutInflater.from(scaled).inflate(R.layout.activity_main, null)
        val scaledTabs = scaledRoot.findViewById<TabLayout>(R.id.tab_group)
        TabStripSupport.attach(scaledTabs)
        val tabView = TabStripSupport.inflateTabView(LayoutInflater.from(scaled), scaledTabs)
        tabView.findViewById<TextView>(R.id.tab_label).text = "ExtremelyLongHomeGroupName"
        scaledTabs.addTab(scaledTabs.newTab().setCustomView(tabView))
        TabStripSupport.syncGeometry(scaledTabs)

        val width = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val height = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        scaledRoot.measure(width, height)
        scaledRoot.layout(0, 0, scaledRoot.measuredWidth, scaledRoot.measuredHeight)
        tabView.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val label = tabView.findViewById<TextView>(R.id.tab_label)
        val needed = label.measuredHeight + tabView.paddingTop + tabView.paddingBottom
        assertTrue(
            "fontScale=1.5 home tab strip height ${scaledTabs.measuredHeight} must fit label ${label.measuredHeight} plus padding",
            scaledTabs.measuredHeight >= needed,
        )

        val activity = launchMain()
        shadowOf(Looper.getMainLooper()).idle()
        val liveTabs = activity.findViewById<TabLayout>(R.id.tab_group)
        assertTrue(
            "MainActivity must attach TabStripSupport so home tabs keep horizontal fading edges",
            liveTabs.isHorizontalFadingEdgeEnabled,
        )
    }

    @Test
    fun landscapeHomeLayoutInflatesRequiredIdsAndKeepsModeBarOffTheTabStrip() {
        val landscape = themedContext(landscape = true)
        val root = LayoutInflater.from(landscape).inflate(R.layout.activity_main, null)
        requiredHomeIds.forEach { id ->
            assertNotNull("Landscape home layout must keep ${landscape.resources.getResourceEntryName(id)}", root.findViewById<View>(id))
        }

        val density = landscape.resources.displayMetrics.density
        val widthPx = (914 * density).toInt()
        val heightPx = (411 * density).toInt()
        root.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, widthPx, heightPx)

        val tabGroup = root.findViewById<View>(R.id.tab_group)
        val routing = root.findViewById<View>(R.id.routing_mode)
        val status = root.findViewById<View>(R.id.blur_bottom_status)
        assertTrue("Landscape tab_group must be laid out", tabGroup.height > 0 && tabGroup.width > 0)
        assertTrue("Landscape routing_mode must be laid out", routing.height > 0 && routing.width > 0)

        val tabBottom = absoluteBottom(tabGroup, root)
        val routingTop = absoluteTop(routing, root)
        val statusTop = absoluteTop(status, root)
        assertTrue(
            "Landscape routing_mode must sit below tab_group, tabBottom=$tabBottom routingTop=$routingTop",
            routingTop >= tabBottom,
        )
        assertFalse(
            "Landscape routing_mode must not overlap tab_group",
            overlaps(tabGroup, routing, root),
        )
        val overlayTop = min(routingTop, statusTop)
        val overlayHeight = heightPx - overlayTop
        assertTrue(
            "Landscape bottom overlay must stay compact (~72-120dp), overlayHeight=${overlayHeight / density}dp",
            overlayHeight <= (120 * density).toInt(),
        )
        val headerBottom = absoluteBottom(root.findViewById(R.id.app_bar), root)
        val chrome = headerBottom + tabGroup.height
        val topRow = root.findViewById<View>(R.id.header_top_row)
        val homeBtn = root.findViewById<View>(R.id.btn_home)
        val addConfig = root.findViewById<View>(R.id.btn_add_config)
        val banner = root.findViewById<View>(R.id.banner_home)
        assertTrue(
            "Landscape app_bar + tab_group must fit in about 35-45% of height, chrome=${chrome / density}dp height=${heightPx / density}dp appBar=${headerBottom / density}dp tab=${tabGroup.height / density}dp topRow=${topRow.height / density}dp homeBtn=${homeBtn.height / density}dp addConfig=${addConfig.height / density}dp banner=${banner.height / density}dp",
            chrome <= (heightPx * 0.45f).toInt(),
        )
    }

    @Test
    fun narrowPortraitHomeKeepsHeaderReadableAndListClearOfBottomOverlays() {
        val narrow = themedContext()
        val root = LayoutInflater.from(narrow).inflate(R.layout.activity_main, null)
        root.findViewById<TextView>(R.id.tv_greeting_sub).text = "Good afternoon"
        root.findViewById<TextView>(R.id.tv_username).text = "A reasonably long display name"
        val widthPx = 320
        val heightPx = 640
        root.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, widthPx, heightPx)

        val greeting = root.findViewById<View>(R.id.tv_greeting_sub)
        val username = root.findViewById<View>(R.id.tv_username)
        val avatar = root.findViewById<View>(R.id.iv_profile)
        assertTrue(
            "320dp greeting must remain on screen",
            absoluteLeft(greeting, root) >= 0 && absoluteLeft(greeting, root) + greeting.width <= widthPx && greeting.width > 0,
        )
        assertTrue(
            "320dp username must remain on screen",
            absoluteLeft(username, root) >= 0 && absoluteLeft(username, root) + username.width <= widthPx && username.width > 0,
        )
        assertFalse("320dp greeting must not collide with the avatar", overlaps(greeting, avatar, root))
        assertFalse("320dp username must not collide with the avatar", overlaps(username, avatar, root))

        val routing = root.findViewById<View>(R.id.routing_mode)
        val tabGroup = root.findViewById<View>(R.id.tab_group)
        assertTrue(
            "320dp routing_mode must stay below tab_group",
            absoluteTop(routing, root) >= absoluteBottom(tabGroup, root),
        )
    }

    private fun launchMain(): MainActivity {
        mainController?.pause()?.stop()?.destroy()
        mainController = Robolectric.buildActivity(MainActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()
        return mainController!!.get()
    }

    private fun themedContext(fontScale: Float = 1.0f, landscape: Boolean = false): Context {
        val base = RuntimeEnvironment.getApplication()
        val configuration = Configuration(base.resources.configuration)
        configuration.fontScale = fontScale
        if (landscape) {
            configuration.orientation = Configuration.ORIENTATION_LANDSCAPE
            configuration.screenWidthDp = 914
            configuration.screenHeightDp = 411
            configuration.smallestScreenWidthDp = 411
        }
        val created = base.createConfigurationContext(configuration)
        created.setTheme(R.style.AppThemeBase)
        return created
    }

    private fun layoutModeView(view: RoutingModeView, widthPx: Int) {
        val width = View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY)
        val height = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(width, height)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun trackOf(view: RoutingModeView): ViewGroup {
        val column = view.getChildAt(0) as ViewGroup
        return column.getChildAt(0) as ViewGroup
    }

    private fun indicatorOf(view: RoutingModeView): View = trackOf(view).getChildAt(0)

    private fun coverage(label: View, indicator: View, track: View): Float {
        val labelLeft = label.left + (label.parent as View).left
        val labelRight = label.right + (label.parent as View).left
        val indicatorLeft = indicator.x
        val indicatorRight = indicator.x + indicator.width
        val overlap = (min(labelRight.toFloat(), indicatorRight) - max(labelLeft.toFloat(), indicatorLeft)).coerceAtLeast(0f)
        val width = (labelRight - labelLeft).coerceAtLeast(1)
        return (overlap / width.toFloat()).coerceIn(0f, 1f)
    }

    private fun absoluteTop(view: View, root: View): Int {
        var top = 0
        var current: View? = view
        while (current != null && current !== root) {
            top += current.top
            current = current.parent as? View
        }
        return top
    }

    private fun absoluteBottom(view: View, root: View): Int = absoluteTop(view, root) + view.height

    private fun overlaps(first: View, second: View, root: View): Boolean {
        val firstLeft = absoluteLeft(first, root)
        val firstTop = absoluteTop(first, root)
        val secondLeft = absoluteLeft(second, root)
        val secondTop = absoluteTop(second, root)
        return firstLeft < secondLeft + second.width &&
            firstLeft + first.width > secondLeft &&
            firstTop < secondTop + second.height &&
            firstTop + first.height > secondTop
    }

    private fun absoluteLeft(view: View, root: View): Int {
        var left = 0
        var current: View? = view
        while (current != null && current !== root) {
            left += current.left
            current = current.parent as? View
        }
        return left
    }

    private fun colorDistance(first: Int, second: Int): Int {
        val deltaR = abs(((first shr 16) and 0xFF) - ((second shr 16) and 0xFF))
        val deltaG = abs(((first shr 8) and 0xFF) - ((second shr 8) and 0xFF))
        val deltaB = abs((first and 0xFF) - (second and 0xFF))
        return deltaR + deltaG + deltaB
    }

    private fun hex(color: Int): String = String.format("#%08X", color)

    companion object {
        private val requiredHomeIds = intArrayOf(
            R.id.main_content,
            R.id.banner_home,
            R.id.header_image,
            R.id.header_image_fade,
            R.id.app_bar,
            R.id.header_content,
            R.id.header_top_row,
            R.id.btn_home,
            R.id.btn_more_menu,
            R.id.tv_greeting_sub,
            R.id.tv_username,
            R.id.iv_profile,
            R.id.btn_add_config,
            R.id.search_view_inline,
            R.id.layout_weather_chip,
            R.id.iv_weather_icon,
            R.id.tv_weather_temp,
            R.id.iv_total_traffic_icon,
            R.id.tv_total_traffic,
            R.id.view_pager,
            R.id.layout_tab_wrapper,
            R.id.tab_group,
            R.id.btn_add_sub,
            R.id.snowflakes_view,
            R.id.routing_mode,
            R.id.blur_bottom_status,
            R.id.status_text_container,
            R.id.tv_ip_state,
            R.id.tv_test_state,
            R.id.fab,
            R.id.layout_quick_actions,
            R.id.btn_quick_sub_update,
            R.id.btn_quick_country_code,
            R.id.btn_quick_tcping,
            R.id.btn_quick_real_ping,
        )
    }
}
