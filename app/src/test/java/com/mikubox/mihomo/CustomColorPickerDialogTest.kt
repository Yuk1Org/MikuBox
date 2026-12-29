package com.mikubox.mihomo

import android.app.Application
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.FragmentActivity
import com.google.android.material.card.MaterialCardView
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.dialog.CustomColorPickerDialog
import com.skydoves.colorpickerview.ColorPickerView
import com.skydoves.colorpickerview.sliders.BrightnessSlideBar
import java.io.File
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@Implements(com.qmdeve.blurview.BlurNative::class)
class CustomColorPickerShadowBlurNative {
    private var rounds = 2

    @Implementation
    fun prepare(bitmap: android.graphics.Bitmap?, radius: Float): Boolean = true

    @Implementation
    fun setBlurRounds(blurRounds: Int) {
        rounds = blurRounds.coerceIn(1, 15)
    }

    @Implementation
    fun getBlurRounds(): Int = rounds
}

class CustomColorPickerHostActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.AppThemeBase)
        super.onCreate(savedInstanceState)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class, CustomColorPickerShadowBlurNative::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.custom_color_picker_sandbox"],
)
class CustomColorPickerDialogTest {
    private lateinit var context: Application
    private var controller: ActivityController<CustomColorPickerHostActivity>? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        UiFeedbackShadowMmkv.reset()
    }

    @After
    fun tearDown() {
        controller?.pause()?.stop()?.destroy()
        controller = null
    }

    @Test
    fun deadColorAndFilterLayoutsAreAbsentFromRepoAndResources() {
        val root = repoRoot()
        val deadLayouts = listOf(
            "dialog_custom_color.xml",
            "dialog_config_filter.xml",
        )
        deadLayouts.forEach { fileName ->
            val matches = root.walkTopDown()
                .onEnter { directory ->
                    directory.name !in setOf(".git", "build", ".gradle", ".kotlin")
                }
                .filter { it.isFile && it.name == fileName }
                .toList()
            assertTrue("$fileName must be deleted from the repo, found $matches", matches.isEmpty())
        }

        assertEquals(
            0,
            context.resources.getIdentifier("dialog_custom_color", "layout", context.packageName),
        )
        assertEquals(
            0,
            context.resources.getIdentifier("dialog_config_filter", "layout", context.packageName),
        )
        assertTrue(
            context.resources.getIdentifier("dialog_custom_color_picker", "layout", context.packageName) != 0,
        )
    }

    @Test
    fun colorPickerSelectorsDoNotUseWheelDrawable() {
        val layout = File(
            repoRoot(),
            "mikuray-ui/src/main/res/layout/dialog_custom_color_picker.xml",
        ).readText()
        assertFalse(
            "ColorPickerView must not set app:selector to colorpickerview_wheel",
            layout.contains("app:selector=\"@drawable/colorpickerview_wheel\""),
        )
        assertFalse(
            "BrightnessSlideBar must not set selector_BrightnessSlider to colorpickerview_wheel",
            layout.contains("app:selector_BrightnessSlider=\"@drawable/colorpickerview_wheel\""),
        )
    }

    @Test
    fun shownDialogUsesScrollablePaddedPreviewBrightnessAndCappedPicker() {
        val shown = showPicker(Color.parseColor("#6750A4"))
        val dialog = shown.dialog
        val scroll = requireScrollRoot(dialog)
        val preferredPadding = dialogPreferredPadding(shown.activity)

        assertTrue("dialogPreferredPadding must resolve", preferredPadding > 0)
        assertEquals(preferredPadding, scroll.paddingTop)
        assertEquals(preferredPadding, scroll.paddingStart)
        assertEquals(preferredPadding, scroll.paddingEnd)
        assertTrue("top padding must not stay 0", scroll.paddingTop > 0)

        val preview = dialog.findViewById<View>(requireId("view_color_preview"))
        val hex = dialog.findViewById<TextView>(requireId("tv_color_hex"))
        val picker = dialog.findViewById<ColorPickerView>(R.id.color_picker_view)
        val brightness = dialog.findViewById<BrightnessSlideBar>(requireId("brightness_slide_bar"))
        assertNotNull("live preview swatch must exist", preview)
        assertNotNull("HEX readout must exist", hex)
        assertNotNull("ColorPickerView must exist", picker)
        assertNotNull("BrightnessSlideBar must exist", brightness)
        assertTrue(preview!!.isShown || preview.visibility == View.VISIBLE)
        assertTrue(hex!!.visibility == View.VISIBLE)

        val previewCard = preview.parentSequence().filterIsInstance<MaterialCardView>().firstOrNull()
        assertNotNull("preview must sit in a tonal MaterialCardView", previewCard)
        assertEquals(0f, previewCard!!.cardElevation)
        assertEquals(0, previewCard.strokeWidth)
        val radiusDp = previewCard.radius / shown.activity.resources.displayMetrics.density
        assertTrue("preview card radius must be 16-18dp, was $radiusDp", radiusDp in 16f..18f)

        val maxPickerPx = dp(shown.activity, 240)
        val pickerHeight = if (picker!!.layoutParams.height > 0) picker.layoutParams.height else picker.height
        assertTrue(
            "ColorPickerView height must be capped at 240dp, was ${pickerHeight}px",
            pickerHeight in 1..maxPickerPx,
        )

        assertEquals(brightness, picker.brightnessSlider)
        assertTrue(
            "BrightnessSlideBar must be attached below the wheel",
            brightness!!.top >= picker.bottom || brightness.y >= picker.y,
        )

        layoutDialog(dialog)
        val screenHeight = shown.activity.resources.displayMetrics.heightPixels
        assertTrue(
            "NestedScrollView must stay within the screen, height=${scroll.height} screen=$screenHeight",
            scroll.height in 1..screenHeight,
        )
        assertTrue(scroll.canScrollVertically(1) || scroll.height <= screenHeight)

        val hexText = hex.text.toString()
        assertTrue("HEX must be #RRGGBB, was $hexText", HEX_PATTERN.matches(hexText))
        assertEquals(hexText, formatHex(previewColor(preview)))
    }

    @Test
    fun hexReadoutAndPreviewUpdateLiveWhenColorChanges() {
        val shown = showPicker(Color.parseColor("#6750A4"))
        val dialog = shown.dialog
        layoutDialog(dialog)

        val preview = dialog.findViewById<View>(requireId("view_color_preview"))
        val hex = dialog.findViewById<TextView>(requireId("tv_color_hex"))
        val picker = dialog.findViewById<ColorPickerView>(R.id.color_picker_view)
        assertNotNull(preview)
        assertNotNull(hex)
        assertNotNull(picker)

        val initialHex = hex!!.text.toString()
        val nextColor = Color.parseColor("#3366FF")
        picker!!.fireColorListener(nextColor, true)
        shadowOf(Looper.getMainLooper()).idle()

        val updatedHex = hex.text.toString()
        assertTrue("updated HEX must be #RRGGBB, was $updatedHex", HEX_PATTERN.matches(updatedHex))
        assertEquals(formatHex(picker.color), updatedHex)
        assertEquals(updatedHex, formatHex(previewColor(preview!!)))
        assertFalse("HEX must change after a live color update", initialHex == updatedHex && picker.color != Color.parseColor("#6750A4"))
        assertEquals("#3366FF", formatHex(nextColor))
        assertTrue(
            "live HEX must track the picker color after change, hex=$updatedHex picker=${formatHex(picker.color)}",
            updatedHex == formatHex(picker.color),
        )
    }

    @Test
    fun applyResetAndCancelKeepCallbacksAndBlur() {
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)

        var applied = 0
        val shown = showPicker(Color.parseColor("#112233")) { applied++ }
        val hostDecor = shown.activity.window.decorView as ViewGroup
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(
            "CustomColorPickerDialog must apply WindowBlurUtils overlay",
            hostDecor.findViewById<View>(BLUR_OVERLAY_ID),
        )

        shown.dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Cancel must not invoke Apply/Reset callback", 0, applied)
        assertFalse(shown.dialog.isShowing)

        val applyShown = showPicker(Color.parseColor("#112233"), reuse = true) { applied++ }
        layoutDialog(applyShown.dialog)
        applyShown.dialog.findViewById<ColorPickerView>(R.id.color_picker_view)
            ?.fireColorListener(Color.parseColor("#3366FF"), true)
        shadowOf(Looper.getMainLooper()).idle()
        val appliedColor = applyShown.dialog.findViewById<ColorPickerView>(R.id.color_picker_view)!!.color
        applyShown.dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, applied)
        assertTrue(MmkvManager.decodeSettingsBool(AppConfig.PREF_USE_CUSTOM_COLOR, false))
        assertEquals(appliedColor, MmkvManager.decodeSettingsInt(AppConfig.PREF_CUSTOM_COLOR, 0))

        val resetShown = showPicker(Color.parseColor("#112233"), reuse = true) { applied++ }
        resetShown.dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, applied)
        assertFalse(MmkvManager.decodeSettingsBool(AppConfig.PREF_USE_CUSTOM_COLOR, false))
        assertEquals(0, MmkvManager.decodeSettingsInt(AppConfig.PREF_CUSTOM_COLOR, 0))
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-land")
    fun landscapeScrollContainerIsCappedBelowScreenHeight() {
        val shown = showPicker(Color.parseColor("#6750A4"))
        layoutDialog(shown.dialog)
        val scroll = requireScrollRoot(shown.dialog)
        val screenHeight = shown.activity.resources.displayMetrics.heightPixels
        assertTrue("landscape screen height must be available", screenHeight > 0)
        assertTrue(
            "landscape NestedScrollView must be capped below screen height, height=${scroll.height} screen=$screenHeight",
            scroll.height in 1 until screenHeight,
        )
    }

    @Test
    @Config(qualifiers = "land")
    fun landscapeColorPickerInflatesSideBySideAndFitsShortViewport() {
        val shown = showPicker(Color.parseColor("#6750A4"))
        assertEquals(
            "Color picker landscape test must run in landscape",
            Configuration.ORIENTATION_LANDSCAPE,
            shown.activity.resources.configuration.orientation,
        )

        val dialog = shown.dialog
        val scroll = requireScrollRoot(dialog)
        assertEquals(requireId("color_picker_scroll"), scroll.id)

        val previewCard = dialog.findViewById<View>(requireId("card_color_preview"))
        val preview = dialog.findViewById<View>(requireId("view_color_preview"))
        val hex = dialog.findViewById<TextView>(requireId("tv_color_hex"))
        val picker = dialog.findViewById<ColorPickerView>(R.id.color_picker_view)
        val brightness = dialog.findViewById<BrightnessSlideBar>(requireId("brightness_slide_bar"))
        assertNotNull("Landscape picker must keep card_color_preview", previewCard)
        assertNotNull("Landscape picker must keep view_color_preview", preview)
        assertNotNull("Landscape picker must keep tv_color_hex", hex)
        assertNotNull("Landscape picker must keep color_picker_view", picker)
        assertNotNull("Landscape picker must keep brightness_slide_bar", brightness)

        val columns = scroll.getChildAt(0) as? LinearLayout
        assertNotNull("Landscape picker content must be a column row", columns)
        assertEquals(
            "Landscape picker must place the wheel and controls side by side",
            LinearLayout.HORIZONTAL,
            columns!!.orientation,
        )

        val density = shown.activity.resources.displayMetrics.density
        val viewportHeight = (360 * density).toInt()
        val viewportWidth = shown.activity.resources.displayMetrics.widthPixels.coerceAtLeast((640 * density).toInt())
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(viewportWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(viewportHeight, View.MeasureSpec.AT_MOST),
        )
        scroll.layout(0, 0, scroll.measuredWidth, scroll.measuredHeight)

        val content = scroll.getChildAt(0)
        assertTrue(
            "Landscape picker content must fit a 360dp viewport, content=${content.height}px viewport=$viewportHeight",
            content.height in 1..viewportHeight,
        )
        assertTrue(
            "Landscape picker scroll root must fit a 360dp viewport, height=${scroll.measuredHeight}px viewport=$viewportHeight",
            scroll.measuredHeight in 1..viewportHeight,
        )
        assertTrue(
            "Landscape picker content must fit inside the capped scroll view, content=${content.height}px scroll=${scroll.measuredHeight}px",
            content.height in 1..scroll.measuredHeight,
        )
        assertFalse(
            "Landscape picker must not need vertical scrolling on a 360dp viewport",
            scroll.canScrollVertically(1) || scroll.canScrollVertically(-1),
        )

        val minPickerPx = (160 * density).toInt()
        val maxPickerPx = (172 * density).toInt()
        val pickerHeight = if (picker!!.height > 0) picker.height else picker.layoutParams.height
        val pickerWidth = if (picker.width > 0) picker.width else picker.layoutParams.width
        assertTrue(
            "Landscape ColorPickerView must stay compact, height=${pickerHeight}px",
            pickerHeight in minPickerPx..maxPickerPx,
        )
        assertEquals("Landscape ColorPickerView must stay square", pickerWidth, pickerHeight)
        assertEquals(
            "BrightnessSlideBar must stay 36dp tall",
            (36 * density).toInt(),
            if (brightness!!.height > 0) brightness.height else brightness.layoutParams.height,
        )

        assertTrue(
            "Preview card must sit to the right of the compact wheel",
            screenLeft(previewCard!!) >= screenRight(picker),
        )
        assertTrue(
            "Brightness slider must sit below the preview card",
            brightness.top >= previewCard.bottom || screenTop(brightness) >= screenBottom(previewCard),
        )
        assertTrue(
            "Wheel, preview, and brightness must all fit inside the landscape picker content",
            screenBottom(picker) - screenTop(content) <= content.height &&
                screenBottom(previewCard) - screenTop(content) <= content.height &&
                screenBottom(brightness) - screenTop(content) <= content.height,
        )
    }

    private fun screenLeft(view: View): Int {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return location[0]
    }

    private fun screenRight(view: View): Int = screenLeft(view) + view.width

    private fun screenTop(view: View): Int {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return location[1]
    }

    private fun screenBottom(view: View): Int = screenTop(view) + view.height

    private data class ShownPicker(
        val activity: CustomColorPickerHostActivity,
        val dialog: AlertDialog,
    )

    private fun showPicker(
        currentColor: Int,
        reuse: Boolean = false,
        onApplied: () -> Unit = {},
    ): ShownPicker {
        val activity = if (reuse && controller != null) {
            controller!!.get()
        } else {
            controller?.pause()?.stop()?.destroy()
            Robolectric.buildActivity(CustomColorPickerHostActivity::class.java).setup().also {
                controller = it
            }.get()
        }
        CustomColorPickerDialog.show(activity.supportFragmentManager, currentColor, onApplied)
        shadowOf(Looper.getMainLooper()).idle()
        val fragment = activity.supportFragmentManager
            .findFragmentByTag(CustomColorPickerDialog.TAG) as? CustomColorPickerDialog
        assertNotNull("CustomColorPickerDialog must show", fragment)
        val dialog = fragment!!.dialog as? AlertDialog
        assertNotNull("CustomColorPickerDialog must create an AlertDialog", dialog)
        assertTrue(dialog!!.isShowing)
        return ShownPicker(activity, dialog)
    }

    private fun requireScrollRoot(dialog: AlertDialog): NestedScrollView {
        val custom = dialog.findViewById<View>(android.R.id.custom)
        val scroll = when {
            custom is NestedScrollView -> custom
            custom is ViewGroup -> custom.findNestedScrollView()
            else -> dialog.findViewById<View>(R.id.color_picker_view)
                ?.let { (it as View).parentSequence().filterIsInstance<NestedScrollView>().firstOrNull() }
        }
        assertNotNull("dialog content root must be a NestedScrollView", scroll)
        assertTrue(
            "NestedScrollView must wrap the picker content",
            scroll!!.findViewById<View>(R.id.color_picker_view) != null,
        )
        return scroll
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

    private fun dialogPreferredPadding(activity: FragmentActivity): Int {
        val value = TypedValue()
        assertTrue(activity.theme.resolveAttribute(android.R.attr.dialogPreferredPadding, value, true))
        return TypedValue.complexToDimensionPixelSize(value.data, activity.resources.displayMetrics)
    }

    private fun previewColor(view: View): Int {
        return when (val background = view.background) {
            is ColorDrawable -> background.color
            is GradientDrawable -> background.color?.defaultColor
                ?: error("preview GradientDrawable has no solid color")
            else -> error("preview swatch must expose a solid color background, was $background")
        }
    }

    private fun formatHex(color: Int): String =
        String.format("#%06X", 0xFFFFFF and color)

    private fun dp(activity: FragmentActivity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()

    private fun repoRoot(): File {
        var directory = File(System.getProperty("user.dir") ?: ".").canonicalFile
        while (true) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile ?: break
        }
        error("Unable to locate repository root from ${System.getProperty("user.dir")}")
    }

    private fun requireId(name: String): Int {
        val id = context.resources.getIdentifier(name, "id", context.packageName)
        assertTrue("missing view id $name", id != 0)
        return id
    }

    private fun View.parentSequence(): Sequence<View> = generateSequence(this) { current ->
        current.parent as? View
    }

    private fun ViewGroup.findNestedScrollView(): NestedScrollView? {
        if (this is NestedScrollView) return this
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child is NestedScrollView) return child
            if (child is ViewGroup) {
                child.findNestedScrollView()?.let { return it }
            }
        }
        return null
    }

    companion object {
        private val HEX_PATTERN = Regex("^#[0-9A-F]{6}$")
        private const val BLUR_OVERLAY_ID = 2100000000
    }
}
