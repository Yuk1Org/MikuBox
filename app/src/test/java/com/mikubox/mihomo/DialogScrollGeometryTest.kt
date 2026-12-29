package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.os.Looper
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import com.google.android.material.R as MaterialR
import com.miku.ray.R
import com.miku.ray.dto.TestProgressInfo
import com.miku.ray.util.TestProgressDialogController
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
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

class DialogScrollGeometryHostActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.AppTheme_Teal)
        super.onCreate(savedInstanceState)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.dialog_scroll_geometry_sandbox"],
)
class DialogScrollGeometryTest {
    private lateinit var context: Application
    private var controller: ActivityController<DialogScrollGeometryHostActivity>? = null
    private var progressDialog: TestProgressDialogController? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        UiFeedbackShadowMmkv.reset()
    }

    @After
    fun tearDown() {
        progressDialog?.dismiss()
        progressDialog = null
        controller?.pause()?.stop()?.destroy()
        controller = null
    }

    @Test
    fun progressDialogWithZeroRowsStaysCompact() {
        val shown = showProgressDialog(total = 4)
        layoutDialog(shown.dialog)
        val list = shown.dialog.findViewById<RecyclerView>(R.id.list_view)
        assertNotNull("progress dialog must keep the result list", list)
        assertEquals(0, list!!.adapter?.itemCount ?: 0)

        val listHeight = measuredHeight(list)
        val compactLimit = dp(shown.activity, 160)
        assertTrue(
            "0-row result list must stay compact and well below 320dp, height=${listHeight}px limit=${compactLimit}px",
            listHeight in 0 until compactLimit,
        )

        val layout = readLayout("dialog_url_test_progress.xml")
        assertFalse(
            "dialog_url_test_progress.xml must not pin the result list to 320dp",
            layout.contains("android:layout_height=\"320dp\""),
        )
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-land")
    fun progressDialogWithManyRowsCapsListOnLandscape() {
        val shown = showProgressDialog(total = 16)
        repeat(16) { index ->
            shown.controller.update(
                TestProgressInfo(
                    guid = "row-$index",
                    delayMillis = if (index % 2 == 0) 80L + index else 0L,
                    current = index + 1,
                    total = 16,
                ),
            )
        }
        shadowOf(Looper.getMainLooper()).idle()
        layoutDialog(shown.dialog)

        val list = shown.dialog.findViewById<RecyclerView>(R.id.list_view)
        assertNotNull(list)
        assertEquals(16, list!!.adapter?.itemCount ?: 0)

        val screenHeight = shown.activity.resources.displayMetrics.heightPixels
        val listHeight = measuredHeight(list)
        assertTrue("landscape screen height must be available", screenHeight > 0)
        assertTrue(
            "many-row list must stay below the landscape screen, list=${listHeight}px screen=${screenHeight}px",
            listHeight in 1 until screenHeight,
        )
        assertTrue(
            "many-row list must be capped below the old fixed 320dp on a short landscape viewport, list=${listHeight}px",
            listHeight < dp(shown.activity, 320),
        )

        val decorHeight = shown.dialog.window!!.decorView.height
        assertTrue(
            "progress dialog chrome plus capped list must fit the landscape viewport, decor=${decorHeight}px screen=${screenHeight}px",
            decorHeight in 1..screenHeight,
        )
    }

    @Test
    fun urlTestResultChipIsReadOnlyAndVerticallyAligned() {
        val activity = hostActivity()
        val item = LayoutInflater.from(activity).inflate(R.layout.item_url_test_result, null, false)
        val chip = item.findViewById<Chip>(R.id.tv_protocol)
        val ping = item.findViewById<TextView>(R.id.tv_ping_result)
        assertNotNull(chip)
        assertNotNull(ping)
        assertFalse("protocol chip is read-only", chip!!.isClickable)
        assertFalse(chip.isCheckable)

        item.measure(
            View.MeasureSpec.makeMeasureSpec(dp(activity, 320), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        item.layout(0, 0, item.measuredWidth, item.measuredHeight)
        val chipCenter = chip.top + chip.height / 2
        val pingCenter = ping!!.top + ping.height / 2
        assertTrue(
            "read-only protocol chip must stay vertically aligned with the ping label, chipCenter=$chipCenter pingCenter=$pingCenter",
            abs(chipCenter - pingCenter) <= dp(activity, 4),
        )
        if (chip.isClickable) {
            assertTrue(
                "clickable chips need a 48dp touch target",
                chip.minimumHeight >= dp(activity, 48) || chip.height >= dp(activity, 48),
            )
        }
    }

    @Test
    fun urlTestResultStatusColorsMeetContrastOnLightDarkAndAmoled() {
        val failures = mutableListOf<String>()
        contrastCases().forEach { case ->
            val colors = boundStatusColors(case)
            case.surfaces.forEach { surface ->
                val successRatio = contrastRatio(colors.success, surface.color)
                val failureRatio = contrastRatio(colors.failure, surface.color)
                if (successRatio < 4.5) {
                    failures += "${case.name} success ${hex(colors.success)} on ${surface.name} ${hex(surface.color)} = ${"%.2f".format(successRatio)}"
                }
                if (failureRatio < 4.5) {
                    failures += "${case.name} failure ${hex(colors.failure)} on ${surface.name} ${hex(surface.color)} = ${"%.2f".format(failureRatio)}"
                }
            }
        }
        assertTrue(
            "success/failure ping colors must reach 4.5:1 on light, dark, and AMOLED dialog surfaces:\n${failures.joinToString("\n")}",
            failures.isEmpty(),
        )

        val itemLayout = readLayout("item_url_test_result.xml")
        assertFalse(itemLayout.contains("@color/colorPing"))
        assertFalse(itemLayout.contains("@color/colorPingRed"))
        val controllerSource = File(repoRoot(), "app/src/main/java/com/miku/ray/util/TestProgressDialogController.kt").readText()
        assertFalse(controllerSource.contains("R.color.colorPing"))
        assertFalse(controllerSource.contains("R.color.colorPingRed"))
    }

    @Test
    fun passwordWebDavAndImportDialogsUseWrapContentScrollAndPreferredPadding() {
        assertFormDialogLayout(
            fileName = "dialog_mikuray_password.xml",
            forbidden = listOf(
                "android:layout_height=\"match_parent\"",
                "android:padding=\"16dp\"",
            ),
        )
        assertFormDialogLayout(
            fileName = "dialog_webdav.xml",
            forbidden = listOf(
                "android:layout_height=\"match_parent\"",
                "android:padding=\"16dp\"",
            ),
        )
        assertFormDialogLayout(
            fileName = "dialog_subscription_import.xml",
            forbidden = listOf(
                "android:layout_height=\"match_parent\"",
                "android:layout_marginTop=\"48dp\"",
                "android:layout_marginBottom=\"48dp\"",
            ),
        )

        val activity = hostActivity()
        val preferredPadding = dialogPreferredPadding(activity)
        assertTrue("dialogPreferredPadding must resolve", preferredPadding > 0)

        listOf(
            R.layout.dialog_mikuray_password,
            R.layout.dialog_webdav,
            R.layout.dialog_subscription_import,
        ).forEach { layoutId ->
            val root = LayoutInflater.from(activity).inflate(layoutId, null, false)
            assertTrue(
                "${activity.resources.getResourceEntryName(layoutId)} scroll root must wrap content",
                root.layoutParams?.height == ViewGroup.LayoutParams.WRAP_CONTENT ||
                    root.layoutParams == null,
            )
            root.layoutParams?.height?.let { height ->
                assertEquals(
                    "${activity.resources.getResourceEntryName(layoutId)} must not keep match_parent height",
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    height,
                )
            }
            assertTrue(root is NestedScrollView || root is ScrollView)
            assertEquals(0, root.marginTop())
            assertEquals(0, root.marginBottom())
            val padded = paddedContent(root)
            assertEquals(
                "${activity.resources.getResourceEntryName(layoutId)} must use dialogPreferredPadding",
                preferredPadding,
                padded.paddingStart,
            )
            assertEquals(preferredPadding, padded.paddingEnd)
            assertTrue(
                "${activity.resources.getResourceEntryName(layoutId)} top padding must follow dialogPreferredPadding",
                padded.paddingTop == preferredPadding || root.paddingTop == preferredPadding,
            )
        }
    }

    private data class ShownProgress(
        val activity: DialogScrollGeometryHostActivity,
        val controller: TestProgressDialogController,
        val dialog: AlertDialog,
    )

    private data class SurfaceSample(val name: String, val color: Int)

    private data class ContrastCase(
        val name: String,
        val night: Boolean,
        val amoled: Boolean,
        val surfaces: List<SurfaceSample>,
    )

    private data class StatusColors(val success: Int, val failure: Int)

    private fun contrastCases(): List<ContrastCase> {
        val lightContext = themedContext(night = false, amoled = false)
        val darkContext = themedContext(night = true, amoled = false)
        val amoledContext = themedContext(night = true, amoled = true)
        return listOf(
            ContrastCase(
                name = "light",
                night = false,
                amoled = false,
                surfaces = listOf(
                    SurfaceSample("colorSurfaceContainer", themeColor(lightContext, MaterialR.attr.colorSurfaceContainer)),
                    SurfaceSample("colorCard", themeColor(lightContext, R.attr.colorCard)),
                ),
            ),
            ContrastCase(
                name = "dark",
                night = true,
                amoled = false,
                surfaces = listOf(
                    SurfaceSample("colorSurfaceContainer", themeColor(darkContext, MaterialR.attr.colorSurfaceContainer)),
                    SurfaceSample("colorCard", themeColor(darkContext, R.attr.colorCard)),
                ),
            ),
            ContrastCase(
                name = "amoled",
                night = true,
                amoled = true,
                surfaces = listOf(
                    SurfaceSample("amoledDialog", Color.parseColor("#ff131313")),
                    SurfaceSample("colorCard", themeColor(amoledContext, R.attr.colorCard)),
                ),
            ),
        )
    }

    private fun boundStatusColors(case: ContrastCase): StatusColors {
        val activity = hostActivity(night = case.night, amoled = case.amoled)
        val controller = TestProgressDialogController(activity, TestProgressDialogController.Mode.URL_TEST) {}
        progressDialog?.dismiss()
        progressDialog = controller
        controller.show(2)
        shadowOf(Looper.getMainLooper()).idle()
        controller.update(TestProgressInfo(guid = "ok", delayMillis = 96L, current = 1, total = 2))
        controller.update(TestProgressInfo(guid = "fail", delayMillis = 0L, current = 2, total = 2))
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = latestDialog()
        layoutDialog(dialog)
        val list = dialog.findViewById<RecyclerView>(R.id.list_view)
        assertNotNull(list)
        list!!.measure(
            View.MeasureSpec.makeMeasureSpec(dp(activity, 320), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(activity, 480), View.MeasureSpec.AT_MOST),
        )
        list.layout(0, 0, list.measuredWidth, list.measuredHeight)
        shadowOf(Looper.getMainLooper()).idle()

        val pingViews = mutableListOf<TextView>()
        collectPingViews(list, pingViews)
        if (pingViews.size < 2) {
            val adapter = list.adapter
            assertNotNull("result adapter must be attached", adapter)
            pingViews.clear()
            for (index in 0 until adapter!!.itemCount) {
                val holder = adapter.createViewHolder(list, adapter.getItemViewType(index))
                adapter.bindViewHolder(holder, index)
                collectPingViews(holder.itemView, pingViews)
            }
        }
        assertTrue("expected success and failure ping labels, found ${pingViews.size}", pingViews.size >= 2)
        return StatusColors(
            success = pingViews[0].currentTextColor,
            failure = pingViews[1].currentTextColor,
        )
    }

    private fun collectPingViews(root: View, out: MutableList<TextView>) {
        if (root is TextView && root.id == R.id.tv_ping_result) {
            out += root
        }
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                collectPingViews(root.getChildAt(index), out)
            }
        }
    }

    private fun showProgressDialog(total: Int): ShownProgress {
        val activity = hostActivity()
        val controller = TestProgressDialogController(activity, TestProgressDialogController.Mode.URL_TEST) {}
        progressDialog = controller
        controller.show(total)
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = latestDialog()
        assertTrue(controller.isShowing)
        return ShownProgress(activity, controller, dialog)
    }

    private fun hostActivity(
        night: Boolean = false,
        amoled: Boolean = false,
    ): DialogScrollGeometryHostActivity {
        controller?.pause()?.stop()?.destroy()
        val built = Robolectric.buildActivity(DialogScrollGeometryHostActivity::class.java).setup()
        controller = built
        val activity = built.get()
        if (night || amoled) {
            val config = Configuration(activity.resources.configuration)
            config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
            @Suppress("DEPRECATION")
            activity.resources.updateConfiguration(config, activity.resources.displayMetrics)
            activity.setTheme(R.style.AppTheme_Teal)
        }
        if (amoled) {
            activity.theme.applyStyle(R.style.ThemeOverlay_App_TrueBlack, true)
        }
        return activity
    }

    private fun themedContext(night: Boolean, amoled: Boolean): Context {
        val base = RuntimeEnvironment.getApplication()
        val config = Configuration(base.resources.configuration)
        config.uiMode = if (night) {
            (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
        } else {
            (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_NO
        }
        val configured = base.createConfigurationContext(config)
        val themed = ContextThemeWrapper(configured, R.style.AppTheme_Teal)
        if (amoled) {
            themed.theme.applyStyle(R.style.ThemeOverlay_App_TrueBlack, true)
        }
        return themed
    }

    private fun latestDialog(): AlertDialog {
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog() as? AlertDialog
        assertNotNull("progress dialog must show an AlertDialog", dialog)
        assertTrue(dialog!!.isShowing)
        return dialog
    }

    private fun layoutDialog(dialog: AlertDialog) {
        val decor = dialog.window!!.decorView
        val width = dialog.context.resources.displayMetrics.widthPixels.coerceAtLeast(320)
        val height = dialog.context.resources.displayMetrics.heightPixels.coerceAtLeast(320)
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST),
        )
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun measuredHeight(view: View): Int {
        return when {
            view.height > 0 -> view.height
            view.measuredHeight > 0 -> view.measuredHeight
            view.layoutParams?.height ?: 0 > 0 -> view.layoutParams.height
            else -> 0
        }
    }

    private fun assertFormDialogLayout(fileName: String, forbidden: List<String>) {
        val layout = readLayout(fileName)
        assertTrue("$fileName must use wrap_content scroll height", layout.contains("android:layout_height=\"wrap_content\""))
        assertTrue("$fileName must use ?attr/dialogPreferredPadding", layout.contains("?attr/dialogPreferredPadding"))
        forbidden.forEach { token ->
            assertFalse("$fileName must not keep $token", layout.contains(token))
        }
    }

    private fun paddedContent(root: View): View {
        if (root.paddingStart > 0 || root.paddingTop > 0) return root
        if (root is ViewGroup && root.childCount > 0) return root.getChildAt(0)
        return root
    }

    private fun View.marginTop(): Int {
        val params = layoutParams as? ViewGroup.MarginLayoutParams ?: return 0
        return params.topMargin
    }

    private fun View.marginBottom(): Int {
        val params = layoutParams as? ViewGroup.MarginLayoutParams ?: return 0
        return params.bottomMargin
    }

    private fun dialogPreferredPadding(activity: FragmentActivity): Int {
        val value = TypedValue()
        assertTrue(activity.theme.resolveAttribute(android.R.attr.dialogPreferredPadding, value, true))
        return TypedValue.complexToDimensionPixelSize(value.data, activity.resources.displayMetrics)
    }

    private fun themeColor(context: Context, attr: Int): Int {
        return MaterialColors.getColor(context, attr, Color.MAGENTA)
    }

    private fun contrastRatio(foreground: Int, background: Int): Double {
        val lighter = max(relativeLuminance(foreground), relativeLuminance(background))
        val darker = min(relativeLuminance(foreground), relativeLuminance(background))
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun relativeLuminance(color: Int): Double {
        fun channel(value: Int): Double {
            val scaled = value / 255.0
            return if (scaled <= 0.04045) scaled / 12.92 else ((scaled + 0.055) / 1.055).pow(2.4)
        }
        val red = channel(Color.red(color))
        val green = channel(Color.green(color))
        val blue = channel(Color.blue(color))
        return 0.2126 * red + 0.7152 * green + 0.0722 * blue
    }

    private fun hex(color: Int): String = String.format("#%08X", color)

    private fun dp(context: Context, value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics,
        ).toInt()
    }

    private fun readLayout(fileName: String): String {
        return File(repoRoot(), "mikuray-ui/src/main/res/layout/$fileName").readText()
    }

    private fun repoRoot(): File {
        var current = File(System.getProperty("user.dir") ?: ".").canonicalFile
        repeat(6) {
            if (File(current, "mikuray-ui/src/main/res/layout/dialog_url_test_progress.xml").isFile) {
                return current
            }
            current = current.parentFile ?: return@repeat
        }
        error("Unable to locate repo root from ${System.getProperty("user.dir")}")
    }
}
