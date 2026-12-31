package com.mikubox.mihomo

import android.content.Context
import android.content.res.Configuration
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import com.miku.ray.R
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = TestAngApplication::class)
class DeadLayoutsAndPrefsTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
    }

    @Test
    fun deadServerLayoutsAndProxyChainAdapterAreAbsent() {
        val root = repoRoot()
        DEAD_LAYOUTS.forEach { fileName ->
            val layout = File(root, "mikuray-ui/src/main/res/layout/$fileName")
            assertFalse("$fileName must be removed from the layout dir", layout.exists())
            val layoutName = fileName.removeSuffix(".xml")
            val layoutId = context.resources.getIdentifier(layoutName, "layout", context.packageName)
            assertEquals("$layoutName must be absent from packaged layouts", 0, layoutId)
        }

        val adapter = File(root, "app/src/main/java/com/miku/ray/ui/server/ServerProxyChainMemberAdapter.kt")
        assertFalse("ServerProxyChainMemberAdapter.kt must be removed after zero callers", adapter.exists())
        val adapterClass = runCatching {
            Class.forName("com.miku.ray.ui.server.ServerProxyChainMemberAdapter")
        }.getOrNull()
        assertNull("ServerProxyChainMemberAdapter must not remain on the classpath", adapterClass)

        val routingItem = File(root, "mikuray-ui/src/main/res/layout/item_recycler_routing_setting.xml")
        assertFalse("Ticket 04 already removed item_recycler_routing_setting.xml", routingItem.exists())
    }

    @Test
    fun categoryHeadersDoNotReserveEmptyIconFrame() {
        val root = repoRoot()
        val themed = themedContext()
        val iconFrameId = themed.resources.getIdentifier("icon_frame", "id", themed.packageName)
        assertTrue("AndroidX preference icon_frame id must resolve", iconFrameId != 0)
        val minStolenWidth = dp(themed, 56)

        CATEGORY_LAYOUTS.forEach { fileName ->
            val xml = File(root, "mikuray-ui/src/main/res/layout/$fileName").readText()
            assertFalse("$fileName must not include unused image_frame", xml.contains("image_frame"))
            assertTrue("$fileName must keep the category title", xml.contains("@android:id/title"))
            assertTrue("$fileName text column must stay weighted", xml.contains("android:layout_weight"))

            val layoutName = fileName.removeSuffix(".xml")
            val layoutId = themed.resources.getIdentifier(layoutName, "layout", themed.packageName)
            assertTrue("$layoutName must remain a packaged layout", layoutId != 0)

            val row = LayoutInflater.from(themed).inflate(layoutId, null, false) as ViewGroup
            assertNotNull("$layoutName must inflate a title", row.findViewById(android.R.id.title))
            assertNull(
                "$layoutName must not inflate an empty icon_frame",
                row.findViewById<View>(iconFrameId),
            )
            assertFalse(
                "$layoutName must not keep a trailing minWidth=56dp icon frame",
                hasMinWidth(row, minStolenWidth),
            )
        }

        SAMPLE_CATEGORY_LAYOUTS.forEach { layoutId ->
            val row = LayoutInflater.from(themed).inflate(layoutId, null, false) as LinearLayout
            row.measure(
                View.MeasureSpec.makeMeasureSpec(dp(themed, 320), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            row.layout(0, 0, row.measuredWidth, row.measuredHeight)
            val title = row.findViewById<TextView>(android.R.id.title)
            val textColumn = title.parent as View
            val trailingGap = row.width - row.paddingEnd - textColumn.right
            assertTrue(
                "Category title column must reclaim trailing width, gap=$trailingGap",
                trailingGap <= dp(themed, 1),
            )
        }

        val gradient = File(root, "mikuray-ui/src/main/res/layout/uwu_preference_category_gradient.xml").readText()
        assertFalse("gradient category never had the empty image_frame bug", gradient.contains("image_frame"))
        assertTrue("gradient category still binds uwu_category_icon", gradient.contains("uwu_category_icon"))
    }

    @Test
    fun preferenceTextColumnsUseZeroWidthWeight() {
        val themed = preferenceContext(fontScale = 1.5f, widthDp = 320)
        listOf(
            R.layout.uwu_preference_material to "uwu_preference_material",
            R.layout.uwu_preference_material_switch to "uwu_preference_material_switch",
        ).forEach { (layoutId, layoutName) ->
            val row = LayoutInflater.from(themed).inflate(layoutId, null, false) as LinearLayout
            val title = row.findViewById<TextView>(android.R.id.title)
            val summary = row.findViewById<TextView>(android.R.id.summary)
            val textColumn = title.parent as RelativeLayout
            val params = textColumn.layoutParams as LinearLayout.LayoutParams

            assertEquals(
                "$layoutName weighted text column must use width 0, not wrap_content",
                0,
                params.width,
            )
            assertEquals("$layoutName text column must keep layout_weight=1", 1f, params.weight)

            val widthPx = dp(themed, 320)
            row.measure(
                View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            row.layout(0, 0, row.measuredWidth, row.measuredHeight)

            assertTrue(
                "$layoutName text column must stay inside the 320dp row, width=${textColumn.width}",
                textColumn.width in 1 until widthPx,
            )
            assertTrue(
                "$layoutName title must stay inside the weighted column at fontScale 1.5",
                title.right <= textColumn.width,
            )
            assertNotNull("$layoutName must keep the summary view", summary)
        }
    }

    private fun themedContext(): Context =
        ContextThemeWrapper(context, R.style.AppThemeBase)

    private fun preferenceContext(fontScale: Float, widthDp: Int): Context {
        val configuration = Configuration(context.resources.configuration)
        configuration.fontScale = fontScale
        configuration.screenWidthDp = widthDp
        configuration.smallestScreenWidthDp = widthDp
        return ContextThemeWrapper(context.createConfigurationContext(configuration), R.style.AppThemeBase)
    }

    private fun hasMinWidth(view: View, minWidthPx: Int): Boolean {
        if (view.minimumWidth >= minWidthPx) return true
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                if (hasMinWidth(view.getChildAt(index), minWidthPx)) return true
            }
        }
        return false
    }

    private fun dp(context: Context, value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics,
        ).toInt()

    private fun repoRoot(): File {
        var directory = File(System.getProperty("user.dir") ?: ".").canonicalFile
        while (true) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile ?: break
        }
        error("Unable to locate repository root from ${System.getProperty("user.dir")}")
    }

    companion object {
        private val DEAD_LAYOUTS = listOf(
            "activity_server_group.xml",
            "activity_server_proxy_chain.xml",
            "item_recycler_proxy_chain_member.xml",
        )

        private val CATEGORY_LAYOUTS = listOf(
            "uwu_preference_category_basic.xml",
            "uwu_preference_category_cherry_pop.xml",
            "uwu_preference_category_cinnamiku.xml",
            "uwu_preference_category_deep_sea_girl.xml",
            "uwu_preference_category_magical_mirai_2024.xml",
            "uwu_preference_category_mesmerizer.xml",
            "uwu_preference_category_miku_1.xml",
            "uwu_preference_category_miku_2.xml",
            "uwu_preference_category_neru.xml",
            "uwu_preference_category_rabbit_hole.xml",
            "uwu_preference_category_racing_miku_2025.xml",
            "uwu_preference_category_retry_now.xml",
            "uwu_preference_category_sakura.xml",
            "uwu_preference_category_snow_miku_2025.xml",
            "uwu_preference_category_symphony_2022.xml",
            "uwu_preference_category_teto_1.xml",
            "uwu_preference_category_teto_2.xml",
        )

        private val SAMPLE_CATEGORY_LAYOUTS = listOf(
            R.layout.uwu_preference_category_basic,
            R.layout.uwu_preference_category_miku_1,
            R.layout.uwu_preference_category_sakura,
            R.layout.uwu_preference_category_teto_1,
        )
    }
}
