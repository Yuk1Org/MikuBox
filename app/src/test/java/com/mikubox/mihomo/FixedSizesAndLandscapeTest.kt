package com.mikubox.mihomo

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.miku.ray.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [31],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
)
class FixedSizesAndLandscapeTest {

    @Test
    @Config(fontScale = 1.5f)
    fun dailyWeatherItemUsesWrapContentWidthWithSeventyTwoDpMinimum() {
        val context = themedContext(1.5f)
        val root = inflate(context, R.layout.item_weather_daily)
        assertEquals(
            "Daily weather item width must be WRAP_CONTENT so long weekday labels can grow",
            ViewGroup.LayoutParams.WRAP_CONTENT,
            root.layoutParams.width,
        )
        assertTrue(
            "Daily weather item minWidth must stay at least 72dp, was ${root.minimumWidth}px",
            root.minimumWidth >= dp(context, 72),
        )
        assertTrue(
            "Daily weather item needs horizontal padding so labels are not flush with the pill edge",
            root.paddingStart + contentPaddingStart(root) >= dp(context, 6),
        )

        val weekday = root.findViewById<TextView>(R.id.tvDailyWeekday)
        weekday.text = "воскресенье"
        weekday.minWidth = dp(context, 120)
        measureWrap(root)
        assertTrue(
            "Russian weekday must fit inside the daily card, text=${weekday.measuredWidth} card=${root.measuredWidth}",
            weekday.measuredWidth <= root.measuredWidth - root.paddingStart - root.paddingEnd,
        )
        assertTrue(
            "Daily card must stay at least 72dp, width=${root.measuredWidth}",
            root.measuredWidth >= dp(context, 72),
        )
    }

    @Test
    @Config(fontScale = 1.5f)
    fun hourlyWeatherTempPillUsesWrapContentWithMinimumSize() {
        val context = themedContext(1.5f)
        val root = inflate(context, R.layout.item_weather_hourly)
        val pill = root.findViewById<View>(R.id.cardHourlyTemp)
        assertNotNull("Hourly temperature pill must exist", pill)
        assertEquals(
            "Hourly temperature pill width must be WRAP_CONTENT",
            ViewGroup.LayoutParams.WRAP_CONTENT,
            pill!!.layoutParams.width,
        )
        assertEquals(
            "Hourly temperature pill height must be WRAP_CONTENT",
            ViewGroup.LayoutParams.WRAP_CONTENT,
            pill.layoutParams.height,
        )
        assertTrue(
            "Hourly temperature pill minWidth must stay at least 40dp, was ${pill.minimumWidth}px",
            pill.minimumWidth >= dp(context, 40),
        )
        assertTrue(
            "Hourly temperature pill minHeight must stay at least 32dp, was ${pill.minimumHeight}px",
            pill.minimumHeight >= dp(context, 32),
        )

        val temp = root.findViewById<TextView>(R.id.tvHourlyTemp)
        temp.text = "-12°"
        temp.minWidth = dp(context, 80)
        temp.minHeight = dp(context, 56)
        measureWrap(root)
        assertTrue(
            "Three-digit negative temperature must fit inside the pill at fontScale 1.5, text=${temp.measuredWidth} pill=${pill.measuredWidth}",
            temp.measuredWidth <= pill.measuredWidth && temp.measuredHeight <= pill.measuredHeight,
        )
        assertTrue(
            "Hourly pill must grow past 40dp when the temperature needs 80dp, pill=${pill.measuredWidth}",
            pill.measuredWidth >= dp(context, 80),
        )
        assertTrue(
            "Hourly pill must grow past 32dp when the temperature needs 56dp, pill=${pill.measuredHeight}",
            pill.measuredHeight >= dp(context, 56),
        )
        assertTrue(
            "Hourly pill must keep balanced horizontal padding around the temperature",
            temp.paddingStart + pill.paddingStart >= dp(context, 6) &&
                temp.paddingEnd + pill.paddingEnd >= dp(context, 6),
        )
        assertTrue(
            "Hourly item must be wide enough for the grown temperature pill, item=${root.measuredWidth} pill=${pill.measuredWidth}",
            root.measuredWidth >= pill.measuredWidth,
        )
    }

    @Test
    fun weatherForecastHorizontalListsUseSubtleFadingEdges() {
        val context = themedContext()
        val root = inflate(context, R.layout.activity_weather_forecast)
        val hourly = root.findViewById<RecyclerView>(R.id.recyclerForecastHourly)
        val daily = root.findViewById<RecyclerView>(R.id.recyclerForecastDaily)
        assertNotNull(hourly)
        assertNotNull(daily)
        assertTrue("Hourly forecast list must fade clipped horizontal edges", hourly!!.isHorizontalFadingEdgeEnabled)
        assertTrue("Daily forecast list must fade clipped horizontal edges", daily!!.isHorizontalFadingEdgeEnabled)
        assertTrue(
            "Hourly fading edge should stay subtle, was ${hourly.horizontalFadingEdgeLength}px",
            hourly.horizontalFadingEdgeLength in dp(context, 12)..dp(context, 32),
        )
        assertTrue(
            "Daily fading edge should stay subtle, was ${daily.horizontalFadingEdgeLength}px",
            daily.horizontalFadingEdgeLength in dp(context, 12)..dp(context, 32),
        )
    }

    @Test
    @Config(qualifiers = "ru-port", fontScale = 1.5f)
    fun settingsBannerDoesNotClipTextAtLargeFontAndNarrowWidth() {
        val context = themedContext(1.5f)
        val card = inflate(context, R.layout.uwu_banner_settings)
        assertEquals(
            "Settings banner height must wrap content instead of staying locked at 250dp",
            ViewGroup.LayoutParams.WRAP_CONTENT,
            card.layoutParams.height,
        )
        assertTrue(
            "Settings banner must keep the portrait 250dp proportion as minHeight, was ${card.minimumHeight}px",
            card.minimumHeight >= dp(context, 250),
        )

        val width = dp(context, 320)
        card.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)

        val texts = mutableListOf<TextView>()
        collectTextViews(card, texts)
        assertTrue("Settings banner must expose title and summary text", texts.size >= 2)
        for (text in texts) {
            if (text.text.isNullOrBlank()) continue
            assertTrue(
                "Banner text '${text.text}' must be measured, width=${text.width} height=${text.height}",
                text.width > 0 && text.height > 0,
            )
            val layout = text.layout
            assertNotNull("Banner text '${text.text}' must have a layout", layout)
            assertTrue(
                "Banner text '${text.text}' is clipped vertically, layout=${layout!!.height} view=${text.height}",
                layout.height <= text.height - text.compoundPaddingTop - text.compoundPaddingBottom + 1,
            )
            val bounds = Rect()
            text.getDrawingRect(bounds)
            (card as ViewGroup).offsetDescendantRectToMyCoords(text, bounds)
            assertTrue(
                "Banner text '${text.text}' must stay inside the card, bounds=$bounds card=${card.width}x${card.height}",
                bounds.left >= 0 &&
                    bounds.top >= 0 &&
                    bounds.right <= card.width &&
                    bounds.bottom <= card.height,
            )
        }
        assertTrue(
            "Settings banner must grow with fontScale 1.5 instead of clipping, height=${card.height} min=${dp(context, 250)}",
            card.height >= dp(context, 250),
        )
    }

    @Test
    @Config(qualifiers = "w914dp-h411dp-land")
    fun landscapeWelcomeInflatesWithPortraitIdsAndFitsShortViewport() {
        val portraitContext = themedContext(qualifiersPort = true)
        val landscapeContext = themedContext()
        val portrait = inflate(portraitContext, R.layout.uwu_activity_welcome)
        val landscape = inflate(landscapeContext, R.layout.uwu_activity_welcome)

        val portraitIds = linkedSetOf<Int>()
        val landscapeIds = linkedSetOf<Int>()
        collectIds(portrait, portraitIds)
        collectIds(landscape, landscapeIds)
        assertTrue("Portrait welcome must declare view IDs", portraitIds.isNotEmpty())
        for (id in portraitIds) {
            assertTrue(
                "Landscape welcome must keep portrait view ID ${landscapeContext.resources.getResourceEntryName(id)}",
                id in landscapeIds,
            )
        }

        val width = dp(landscapeContext, 914)
        val height = dp(landscapeContext, 411)
        val pages = listOf(
            Triple(R.id.page1, listOf(R.id.page_1button, R.id.page_1_skip), R.id.page2),
            Triple(R.id.page2, listOf(R.id.page_2button, R.id.page_2_skip), R.id.page3),
            Triple(R.id.page3, listOf(R.id.page_3button), R.id.page1),
        )
        for ((pageId, ctaIds, _) in pages) {
            landscape.findViewById<View>(R.id.page1).visibility = View.GONE
            landscape.findViewById<View>(R.id.page2).visibility = View.GONE
            landscape.findViewById<View>(R.id.page3).visibility = View.GONE
            val page = landscape.findViewById<View>(pageId)
            page.visibility = View.VISIBLE
            landscape.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            landscape.layout(0, 0, width, height)

            assertTrue(
                "Landscape welcome page must sit beside artwork instead of filling the portrait width, page=${page.width} root=${landscape.width}",
                page.width in 1 until landscape.width,
            )
            for (ctaId in ctaIds) {
                val cta = landscape.findViewById<View>(ctaId)
                assertNotNull(cta)
                assertTrue(
                    "Landscape CTA ${landscapeContext.resources.getResourceEntryName(ctaId)} must be laid out",
                    cta!!.width > 0 && cta.height > 0,
                )
                val bounds = Rect()
                cta.getDrawingRect(bounds)
                (landscape as ViewGroup).offsetDescendantRectToMyCoords(cta, bounds)
                assertTrue(
                    "Landscape CTA ${landscapeContext.resources.getResourceEntryName(ctaId)} must stay fully visible on 914x411, bounds=$bounds viewport=${width}x$height",
                    bounds.left >= 0 &&
                        bounds.top >= 0 &&
                        bounds.right <= width &&
                        bounds.bottom <= height,
                )
            }
        }
    }

    @Test
    @Config(qualifiers = "ru-port", fontScale = 1.5f)
    fun portraitWelcomeKeepsCtaVisibleAtNarrowWidthAndLargeFont() {
        val context = themedContext(1.5f)
        val root = inflate(context, R.layout.uwu_activity_welcome)
        val width = dp(context, 320)
        val height = dp(context, 640)
        root.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, width, height)

        for (ctaId in listOf(R.id.page_1button, R.id.page_1_skip)) {
            val cta = root.findViewById<View>(ctaId)
            assertNotNull(cta)
            val bounds = Rect()
            cta!!.getDrawingRect(bounds)
            (root as ViewGroup).offsetDescendantRectToMyCoords(cta, bounds)
            assertTrue(
                "Portrait CTA ${context.resources.getResourceEntryName(ctaId)} must stay fully visible at 320dp / fontScale 1.5, bounds=$bounds viewport=${width}x$height",
                cta.width > 0 &&
                    cta.height > 0 &&
                    bounds.left >= 0 &&
                    bounds.top >= 0 &&
                    bounds.right <= width &&
                    bounds.bottom <= height,
            )
        }
    }

    @Test
    fun fontPickerCheckIconIsHiddenFromAccessibility() {
        val context = themedContext()
        val root = inflate(context, R.layout.item_font_picker)
        val check = root.findViewById<View>(R.id.imageFontCheck)
        assertNotNull("Font picker check icon must exist", check)
        assertEquals(
            "Decorative font picker check icon must be ignored by accessibility",
            View.IMPORTANT_FOR_ACCESSIBILITY_NO,
            check!!.importantForAccessibility,
        )
    }

    private fun themedContext(fontScale: Float = 1.0f, qualifiersPort: Boolean = false): Context {
        val base = RuntimeEnvironment.getApplication()
        val configuration = Configuration(base.resources.configuration)
        configuration.fontScale = fontScale
        if (qualifiersPort) {
            configuration.orientation = Configuration.ORIENTATION_PORTRAIT
            configuration.screenWidthDp = 411
            configuration.screenHeightDp = 914
        }
        val context = base.createConfigurationContext(configuration)
        context.setTheme(R.style.AppThemeBase)
        return context
    }

    private fun inflate(context: Context, layout: Int): View {
        val parent = FrameLayout(context)
        return LayoutInflater.from(context).inflate(layout, parent, false)
    }

    private fun measureWrap(view: View) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun contentPaddingStart(root: View): Int {
        val group = root as? ViewGroup ?: return 0
        val child = group.getChildAt(0) ?: return 0
        return child.paddingStart
    }

    private fun collectIds(view: View, out: MutableSet<Int>) {
        if (view.id != View.NO_ID) out.add(view.id)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                collectIds(view.getChildAt(index), out)
            }
        }
    }

    private fun collectTextViews(view: View, out: MutableList<TextView>) {
        if (view is TextView) out.add(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                collectTextViews(view.getChildAt(index), out)
            }
        }
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
