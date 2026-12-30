package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.os.Looper
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.NestedScrollView
import androidx.preference.Preference
import com.google.android.material.slider.Slider
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.dialog.BannerCharacterLayoutDialog
import com.miku.ray.ui.dialog.BannerHeightSliderDialog
import com.miku.ray.ui.dialog.BlurBottomIntensityDialog
import com.miku.ray.ui.dialog.BlurIntensityDialog
import com.miku.ray.ui.dialog.CappedNestedScrollView
import com.miku.ray.ui.dialog.DpiSliderDialog
import com.miku.ray.ui.dialog.FontSizeSliderDialog
import com.miku.ray.ui.dialog.HeaderTopRowPaddingDialog
import com.miku.ray.ui.dialog.ParticlesSettingsDialog
import com.miku.ray.ui.dialog.SelectedBannerDimSliderDialog
import com.miku.ray.ui.dialog.SheetBannerDimSliderDialog
import com.miku.ray.ui.dialog.SnowflakesSettingsDialog
import com.miku.ray.util.UiPrefSpecs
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
import org.robolectric.shadows.ShadowDialog

class SliderDialogLayoutHostActivity : android.app.Activity()

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class, CustomColorPickerShadowBlurNative::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.slider_dialog_layout_sandbox"],
)
class SliderDialogLayoutTest {
    private lateinit var context: Application
    private var controller: ActivityController<SliderDialogLayoutHostActivity>? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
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
    fun everySliderDialogUsesDialogPreferredPaddingInsteadOfEightDp() {
        val activity = hostActivity()
        val preferredPadding = dialogPreferredPadding(activity)
        val eightDp = dp(activity, 8)
        assertTrue("dialogPreferredPadding must resolve", preferredPadding > 0)
        assertTrue(
            "dialogPreferredPadding must differ from the cramped 8dp inset, preferred=$preferredPadding eight=$eightDp",
            preferredPadding != eightDp,
        )

        sliderLayouts().forEach { layout ->
            val root = LayoutInflater.from(activity).inflate(layout.id, null)
            assertEquals(
                "${layout.name} paddingStart must match dialogPreferredPadding",
                preferredPadding,
                root.paddingStart,
            )
            assertEquals(
                "${layout.name} paddingEnd must match dialogPreferredPadding",
                preferredPadding,
                root.paddingEnd,
            )
            assertTrue(
                "${layout.name} must keep top breathing room, paddingTop=${root.paddingTop}",
                root.paddingTop > 0,
            )
            assertTrue(
                "${layout.name} must keep bottom breathing room, paddingBottom=${root.paddingBottom}",
                root.paddingBottom > 0,
            )
            assertFalse(
                "${layout.name} must not keep the cramped 8dp horizontal inset",
                root.paddingStart == eightDp && preferredPadding != eightDp,
            )
        }
    }

    @Test
    fun multiSliderLayoutsUseCappedNestedScrollView() {
        val activity = hostActivity()
        multiSliderLayouts().forEach { layout ->
            val root = LayoutInflater.from(activity).inflate(layout.id, null)
            assertTrue(
                "${layout.name} must wrap multi-slider content in CappedNestedScrollView, was ${root.javaClass.name}",
                root is CappedNestedScrollView,
            )
            assertTrue(
                "${layout.name} capped container must remain a NestedScrollView",
                root is NestedScrollView,
            )
            val sliders = collectSliders(root)
            assertTrue(
                "${layout.name} must still expose its sliders after wrapping, count=${sliders.size}",
                sliders.size >= 2,
            )
        }
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-land")
    fun multiSliderContainersCapMeasuredHeightOnLandscape() {
        val activity = hostActivity()
        val screenHeight = activity.resources.displayMetrics.heightPixels
        val density = activity.resources.displayMetrics.density
        val minCap = (180 * density).toInt()
        val maxHeight = (screenHeight * 0.62f).toInt().coerceAtLeast(minCap)
        assertTrue("landscape screen height must be available", screenHeight > 0)

        multiSliderLayouts().forEach { layout ->
            val root = LayoutInflater.from(activity).inflate(layout.id, null)
            assertTrue("${layout.name} must inflate as CappedNestedScrollView", root is CappedNestedScrollView)
            root.measure(
                View.MeasureSpec.makeMeasureSpec(activity.resources.displayMetrics.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(screenHeight, View.MeasureSpec.AT_MOST),
            )
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            assertTrue(
                "${layout.name} measured height ${root.measuredHeight} must cap at $maxHeight on landscape screen $screenHeight",
                root.measuredHeight in 1..maxHeight,
            )
            if (layout.tall) {
                assertEquals(
                    "${layout.name} tall content must hit the landscape cap",
                    maxHeight,
                    root.measuredHeight,
                )
                assertTrue(
                    "${layout.name} must remain scrollable after the height cap",
                    root.canScrollVertically(1) || root.measuredHeight == maxHeight,
                )
            }
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun threeButtonBarFitsOnNarrow320dpDialog() {
        enableBlur()
        val dialog = openDialog { ctx -> FontSizeSliderDialog(ctx) }
        layoutDialog(dialog, widthPx = dp(dialog.context, 320))

        val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val negative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
        val neutral = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
        assertNotNull(positive)
        assertNotNull(negative)
        assertNotNull(neutral)

        val buttons = listOf(positive!!, negative!!, neutral!!)
        buttons.forEach { button ->
            assertTrue("${button.text} must stay visible on 320dp", button.visibility == View.VISIBLE)
            assertTrue("${button.text} must keep a measurable width, was ${button.width}", button.width > 0)
        }

        val buttonBar = positive.parent as ViewGroup
        val dialogWidth = dialog.window!!.decorView.width.coerceAtLeast(dialog.window!!.decorView.measuredWidth)
        assertTrue(
            "320dp button bar must fit inside the dialog, bar=${buttonBar.width} dialog=$dialogWidth " +
                "positive=${positive.width} negative=${negative.width} neutral=${neutral.width}",
            buttonBar.width in 1..dialogWidth,
        )
        assertEquals("320dp buttons must stay on one horizontal row", positive.top, negative.top)
        assertEquals("320dp Reset must stay on the same row as OK", positive.top, neutral.top)
        buttons.forEach { button ->
            assertTrue(
                "${button.text} must stay inside the 320dp button bar, left=${button.left} right=${button.right} bar=${buttonBar.width}",
                button.left >= 0 && button.right <= buttonBar.width,
            )
        }
        assertTrue(
            "320dp button bar must not stack into a tall column, barHeight=${buttonBar.height} buttonHeight=${positive.height}",
            buttonBar.height <= positive.height + dp(dialog.context, 32),
        )
        assertEquals("OK", positive.text.toString())
        assertEquals("Cancel", negative.text.toString())
        assertEquals("Reset", neutral.text.toString())
    }

    @Test
    fun sliderDialogsShowBlurClampValuesAndHonorResetCancelOk() {
        enableBlur()
        seedOffStepSliderValues()

        dialogCases().forEach { case ->
            val opened = openDialog(case.factory)
            val hostDecor = controller!!.get().window.decorView as ViewGroup
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull(
                "${case.label} must apply WindowBlurUtils overlay",
                hostDecor.findViewById<View>(BLUR_OVERLAY_ID),
            )

            val sliders = collectSliders(opened.window!!.decorView)
            assertEquals("${case.label} slider count", case.sliderIds.size, sliders.size)
            case.sliderIds.forEachIndexed { index, sliderId ->
                val slider = opened.findViewById<Slider>(sliderId)
                assertNotNull("${case.label} missing slider $sliderId", slider)
                assertTrue(
                    "${case.label} slider[$index] value=${slider!!.value} must stay inside [${slider.valueFrom}, ${slider.valueTo}]",
                    slider.value in slider.valueFrom..slider.valueTo,
                )
            }

            opened.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("${case.label} Cancel must dismiss", opened.isShowing)
            case.assertAfterCancel()
        }

        dialogCases().forEach { case ->
            seedOffStepSliderValues()
            val opened = openDialog(case.factory)
            val firstSlider = opened.findViewById<Slider>(case.sliderIds.first())!!
            val nudged = nudge(firstSlider)
            firstSlider.value = nudged
            opened.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            case.assertAfterOk(nudged)
        }

        dialogCases().forEach { case ->
            seedNonDefaultSliderValues()
            val opened = openDialog(case.factory)
            opened.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("${case.label} Reset must dismiss", opened.isShowing)
            case.assertAfterReset()
        }
    }

    @Test
    fun fontSizeDialogKeepsLivePreviewUpdates() {
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_SIZE, UiPrefSpecs.FONT_SIZE.default)
        val dialog = openDialog { ctx -> FontSizeSliderDialog(ctx) }
        val preview = dialog.findViewById<TextView>(R.id.text_font_size_preview)
        val slider = dialog.findViewById<Slider>(R.id.slider_font_size)
        assertNotNull(preview)
        assertNotNull(slider)
        val next = UiPrefSpecs.FONT_SIZE.max
        slider!!.value = next
        shadowOf(Looper.getMainLooper()).idle()
        val expectedPx = 17f * next * dialog.context.resources.displayMetrics.density
        assertEquals(expectedPx, preview!!.textSize, 1.5f)
        dialog.dismiss()
    }

    private data class LayoutCase(
        val name: String,
        val id: Int,
        val tall: Boolean = false,
    )

    private data class DialogCase(
        val label: String,
        val factory: (Context) -> Preference,
        val sliderIds: List<Int>,
        val assertAfterCancel: () -> Unit,
        val assertAfterOk: (Float) -> Unit,
        val assertAfterReset: () -> Unit,
    )

    private fun sliderLayouts(): List<LayoutCase> = listOf(
        LayoutCase("dialog_dpi_slider", R.layout.dialog_dpi_slider),
        LayoutCase("dialog_font_size_slider", R.layout.dialog_font_size_slider),
        LayoutCase("dialog_banner_height_slider", R.layout.dialog_banner_height_slider),
        LayoutCase("dialog_header_top_row_padding_slider", R.layout.dialog_header_top_row_padding_slider),
        LayoutCase("dialog_selected_banner_dim_slider", R.layout.dialog_selected_banner_dim_slider),
        LayoutCase("dialog_sheet_banner_dim_slider", R.layout.dialog_sheet_banner_dim_slider),
        LayoutCase("dialog_banner_character_layout_slider", R.layout.dialog_banner_character_layout_slider, tall = true),
        LayoutCase("dialog_particles_settings", R.layout.dialog_particles_settings, tall = true),
        LayoutCase("dialog_snowflakes_settings", R.layout.dialog_snowflakes_settings, tall = true),
        LayoutCase("dialog_blur_intensity", R.layout.dialog_blur_intensity),
        LayoutCase("dialog_blur_bottom_intensity", R.layout.dialog_blur_bottom_intensity),
    )

    private fun multiSliderLayouts(): List<LayoutCase> = sliderLayouts().filter { layout ->
        layout.name in setOf(
            "dialog_banner_character_layout_slider",
            "dialog_particles_settings",
            "dialog_snowflakes_settings",
            "dialog_blur_intensity",
            "dialog_blur_bottom_intensity",
        )
    }

    private fun dialogCases(): List<DialogCase> = listOf(
        DialogCase(
            label = "Dpi",
            factory = { ctx -> DpiSliderDialog(ctx) },
            sliderIds = listOf(R.id.slider_dpi),
            assertAfterCancel = {
                assertEquals(1, MmkvManager.decodeSettingsInt(AppConfig.PREF_CUSTOM_DPI, Int.MIN_VALUE))
            },
            assertAfterOk = { nudged ->
                val saved = MmkvManager.decodeSettingsInt(AppConfig.PREF_CUSTOM_DPI, Int.MIN_VALUE)
                val expected = UiPrefSpecs.percentToCustomDpi(UiPrefSpecs.DPI_PERCENT.clamp(nudged))
                assertEquals(expected, saved)
            },
            assertAfterReset = {
                assertEquals(0, MmkvManager.decodeSettingsInt(AppConfig.PREF_CUSTOM_DPI, Int.MIN_VALUE))
            },
        ),
        DialogCase(
            label = "FontSize",
            factory = { ctx -> FontSizeSliderDialog(ctx) },
            sliderIds = listOf(R.id.slider_font_size),
            assertAfterCancel = {
                assertEquals(1.234f, MmkvManager.decodeSettingsFloat(AppConfig.PREF_APP_FONT_SIZE, Float.NaN), 0f)
            },
            assertAfterOk = { nudged ->
                assertEquals(
                    UiPrefSpecs.FONT_SIZE.clamp(nudged),
                    MmkvManager.decodeSettingsFloat(AppConfig.PREF_APP_FONT_SIZE, Float.NaN),
                    0f,
                )
            },
            assertAfterReset = {
                assertEquals(
                    UiPrefSpecs.FONT_SIZE.default,
                    MmkvManager.decodeSettingsFloat(AppConfig.PREF_APP_FONT_SIZE, Float.NaN),
                    0f,
                )
            },
        ),
        DialogCase(
            label = "BannerHeight",
            factory = { ctx -> BannerHeightSliderDialog(ctx) },
            sliderIds = listOf(R.id.slider_banner_height),
            assertAfterCancel = {
                assertEquals(173, MmkvManager.decodeSettingsInt(AppConfig.PREF_HOME_BANNER_HEIGHT, Int.MIN_VALUE))
            },
            assertAfterOk = { nudged ->
                assertEquals(
                    UiPrefSpecs.HOME_BANNER_HEIGHT.clamp(nudged.toInt()),
                    MmkvManager.decodeSettingsInt(AppConfig.PREF_HOME_BANNER_HEIGHT, Int.MIN_VALUE),
                )
            },
            assertAfterReset = {
                assertEquals(
                    UiPrefSpecs.HOME_BANNER_HEIGHT.default,
                    MmkvManager.decodeSettingsInt(AppConfig.PREF_HOME_BANNER_HEIGHT, Int.MIN_VALUE),
                )
            },
        ),
        DialogCase(
            label = "HeaderTopRowPadding",
            factory = { ctx -> HeaderTopRowPaddingDialog(ctx) },
            sliderIds = listOf(R.id.slider_header_top_row_padding),
            assertAfterCancel = {
                assertEquals(-57, MmkvManager.decodeSettingsInt(AppConfig.PREF_HEADER_TOP_ROW_PADDING, Int.MIN_VALUE))
            },
            assertAfterOk = { nudged ->
                assertEquals(
                    UiPrefSpecs.HEADER_TOP_ROW_PADDING.clamp(nudged.toInt()),
                    MmkvManager.decodeSettingsInt(AppConfig.PREF_HEADER_TOP_ROW_PADDING, Int.MIN_VALUE),
                )
            },
            assertAfterReset = {
                assertEquals(
                    UiPrefSpecs.HEADER_TOP_ROW_PADDING.default,
                    MmkvManager.decodeSettingsInt(AppConfig.PREF_HEADER_TOP_ROW_PADDING, Int.MIN_VALUE),
                )
            },
        ),
        DialogCase(
            label = "SelectedBannerDim",
            factory = { ctx -> SelectedBannerDimSliderDialog(ctx) },
            sliderIds = listOf(R.id.slider_selected_banner_dim),
            assertAfterCancel = {
                assertEquals(93, MmkvManager.decodeSettingsInt(AppConfig.PREF_SELECTED_BANNER_DIM, Int.MIN_VALUE))
            },
            assertAfterOk = { nudged ->
                assertEquals(
                    UiPrefSpecs.SELECTED_BANNER_DIM.clamp(nudged.toInt()),
                    MmkvManager.decodeSettingsInt(AppConfig.PREF_SELECTED_BANNER_DIM, Int.MIN_VALUE),
                )
            },
            assertAfterReset = {
                assertEquals(
                    UiPrefSpecs.SELECTED_BANNER_DIM.default,
                    MmkvManager.decodeSettingsInt(AppConfig.PREF_SELECTED_BANNER_DIM, Int.MIN_VALUE),
                )
            },
        ),
        DialogCase(
            label = "SheetBannerDim",
            factory = { ctx -> SheetBannerDimSliderDialog(ctx) },
            sliderIds = listOf(R.id.slider_sheet_banner_dim),
            assertAfterCancel = {
                assertEquals(-4, MmkvManager.decodeSettingsInt(AppConfig.PREF_SHEET_BANNER_DIM, Int.MIN_VALUE))
            },
            assertAfterOk = { nudged ->
                assertEquals(
                    UiPrefSpecs.SHEET_BANNER_DIM.clamp(nudged.toInt()),
                    MmkvManager.decodeSettingsInt(AppConfig.PREF_SHEET_BANNER_DIM, Int.MIN_VALUE),
                )
            },
            assertAfterReset = {
                assertEquals(
                    UiPrefSpecs.SHEET_BANNER_DIM.default,
                    MmkvManager.decodeSettingsInt(AppConfig.PREF_SHEET_BANNER_DIM, Int.MIN_VALUE),
                )
            },
        ),
        DialogCase(
            label = "BannerCharacterLayout",
            factory = { ctx -> BannerCharacterLayoutDialog(ctx) },
            sliderIds = listOf(
                R.id.slider_banner_width,
                R.id.slider_banner_height,
                R.id.slider_banner_margin_top,
                R.id.slider_banner_margin_bottom,
                R.id.slider_banner_margin_end,
            ),
            assertAfterCancel = {
                assertEquals(220.5f, MmkvManager.decodeSettingsFloat(AppConfig.PREF_BANNER_CHARACTER_WIDTH, Float.NaN), 0f)
            },
            assertAfterOk = { nudged ->
                assertEquals(
                    UiPrefSpecs.BANNER_CHARACTER_WIDTH.clamp(nudged),
                    MmkvManager.decodeSettingsFloat(AppConfig.PREF_BANNER_CHARACTER_WIDTH, Float.NaN),
                    0f,
                )
            },
            assertAfterReset = {
                assertEquals(
                    UiPrefSpecs.BANNER_CHARACTER_WIDTH.default,
                    MmkvManager.decodeSettingsFloat(AppConfig.PREF_BANNER_CHARACTER_WIDTH, Float.NaN),
                    0f,
                )
            },
        ),
        DialogCase(
            label = "Particles",
            factory = { ctx -> ParticlesSettingsDialog(ctx) },
            sliderIds = listOf(
                R.id.slider_frame_delay,
                R.id.slider_line_length,
                R.id.slider_line_thickness,
                R.id.slider_radius_max,
                R.id.slider_radius_min,
                R.id.slider_density,
                R.id.slider_speed_factor,
            ),
            assertAfterCancel = {
                assertEquals(10.3f, MmkvManager.decodeSettingsFloat(AppConfig.PREF_PARTICLES_FRAME_DELAY, Float.NaN), 0f)
            },
            assertAfterOk = { nudged ->
                assertEquals(
                    UiPrefSpecs.PARTICLES_FRAME_DELAY.clamp(nudged),
                    MmkvManager.decodeSettingsFloat(AppConfig.PREF_PARTICLES_FRAME_DELAY, Float.NaN),
                    0f,
                )
            },
            assertAfterReset = {
                assertEquals(
                    UiPrefSpecs.PARTICLES_FRAME_DELAY.default,
                    MmkvManager.decodeSettingsFloat(AppConfig.PREF_PARTICLES_FRAME_DELAY, Float.NaN),
                    0f,
                )
            },
        ),
        DialogCase(
            label = "Snowflakes",
            factory = { ctx -> SnowflakesSettingsDialog(ctx) },
            sliderIds = listOf(
                R.id.slider_snowflakes_speed,
                R.id.slider_snowflakes_count,
                R.id.slider_snowflakes_size,
                R.id.slider_snowflakes_opacity,
                R.id.slider_snowflakes_life,
                R.id.slider_snowflakes_wind,
            ),
            assertAfterCancel = {
                assertEquals(99f, MmkvManager.decodeSettingsFloat(AppConfig.PREF_SNOWFLAKES_SPEED, Float.NaN), 0f)
            },
            assertAfterOk = { nudged ->
                assertEquals(
                    UiPrefSpecs.SNOWFLAKES_SPEED.clamp(nudged),
                    MmkvManager.decodeSettingsFloat(AppConfig.PREF_SNOWFLAKES_SPEED, Float.NaN),
                    0f,
                )
            },
            assertAfterReset = {
                assertEquals(
                    UiPrefSpecs.SNOWFLAKES_SPEED.default,
                    MmkvManager.decodeSettingsFloat(AppConfig.PREF_SNOWFLAKES_SPEED, Float.NaN),
                    0f,
                )
            },
        ),
        DialogCase(
            label = "BlurIntensity",
            factory = { ctx -> BlurIntensityDialog(ctx) },
            sliderIds = listOf(R.id.slider_blur_radius, R.id.slider_blur_rounds),
            assertAfterCancel = {
                assertEquals(
                    UiPrefSpecs.BLUR_RADIUS.clamp(500),
                    MmkvManager.decodeSettingsInt(AppConfig.PREF_BLUR_RADIUS, Int.MIN_VALUE),
                )
                assertEquals(
                    UiPrefSpecs.BLUR_ROUNDS.clamp(-5),
                    MmkvManager.decodeSettingsInt(AppConfig.PREF_BLUR_ROUNDS, Int.MIN_VALUE),
                )
            },
            assertAfterOk = { nudged ->
                assertEquals(
                    UiPrefSpecs.BLUR_RADIUS.clamp(nudged.toInt()),
                    MmkvManager.decodeSettingsInt(AppConfig.PREF_BLUR_RADIUS, Int.MIN_VALUE),
                )
            },
            assertAfterReset = {
                assertEquals(
                    UiPrefSpecs.BLUR_RADIUS.default,
                    MmkvManager.decodeSettingsInt(AppConfig.PREF_BLUR_RADIUS, Int.MIN_VALUE),
                )
                assertEquals(
                    UiPrefSpecs.BLUR_ROUNDS.default,
                    MmkvManager.decodeSettingsInt(AppConfig.PREF_BLUR_ROUNDS, Int.MIN_VALUE),
                )
            },
        ),
        DialogCase(
            label = "BlurBottomIntensity",
            factory = { ctx -> BlurBottomIntensityDialog(ctx) },
            sliderIds = listOf(R.id.slider_blur_bottom_radius, R.id.slider_blur_bottom_alpha),
            assertAfterCancel = {
                assertEquals(
                    UiPrefSpecs.BLUR_BOTTOM_RADIUS.clamp(99.3f),
                    MmkvManager.decodeSettingsFloat(AppConfig.PREF_BLUR_BOTTOM_RADIUS, Float.NaN),
                    0f,
                )
                assertEquals(
                    UiPrefSpecs.BLUR_BOTTOM_ALPHA.clamp(250),
                    MmkvManager.decodeSettingsInt(AppConfig.PREF_BLUR_BOTTOM_ALPHA, Int.MIN_VALUE),
                )
            },
            assertAfterOk = { nudged ->
                assertEquals(
                    UiPrefSpecs.BLUR_BOTTOM_RADIUS.clamp(nudged),
                    MmkvManager.decodeSettingsFloat(AppConfig.PREF_BLUR_BOTTOM_RADIUS, Float.NaN),
                    0f,
                )
            },
            assertAfterReset = {
                assertEquals(
                    UiPrefSpecs.BLUR_BOTTOM_RADIUS.default,
                    MmkvManager.decodeSettingsFloat(AppConfig.PREF_BLUR_BOTTOM_RADIUS, Float.NaN),
                    0f,
                )
                assertEquals(
                    UiPrefSpecs.BLUR_BOTTOM_ALPHA.default,
                    MmkvManager.decodeSettingsInt(AppConfig.PREF_BLUR_BOTTOM_ALPHA, Int.MIN_VALUE),
                )
            },
        ),
    )

    private fun hostActivity(): SliderDialogLayoutHostActivity {
        controller?.pause()?.stop()?.destroy()
        val built = Robolectric.buildActivity(SliderDialogLayoutHostActivity::class.java).setup()
        controller = built
        built.get().setTheme(R.style.AppThemeBase)
        return built.get()
    }

    private fun openDialog(factory: (Context) -> Preference): AlertDialog {
        val activity = hostActivity()
        val preference = factory(activity)
        ShadowDialog.reset()
        preference.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowDialog.getLatestDialog() as? AlertDialog
        assertNotNull("Expected an AlertDialog to be shown", dialog)
        assertTrue(dialog!!.isShowing)
        return dialog
    }

    private fun enableBlur() {
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)
    }

    private fun seedOffStepSliderValues() {
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_SIZE, 1.234f)
        MmkvManager.encodeSettings(AppConfig.PREF_BLUR_RADIUS, 500)
        MmkvManager.encodeSettings(AppConfig.PREF_BLUR_ROUNDS, -5)
        MmkvManager.encodeSettings(AppConfig.PREF_BLUR_BOTTOM_RADIUS, 99.3f)
        MmkvManager.encodeSettings(AppConfig.PREF_BLUR_BOTTOM_ALPHA, 250)
        MmkvManager.encodeSettings(AppConfig.PREF_HOME_BANNER_HEIGHT, 173)
        MmkvManager.encodeSettings(AppConfig.PREF_HEADER_TOP_ROW_PADDING, -57)
        MmkvManager.encodeSettings(AppConfig.PREF_SHEET_BANNER_DIM, -4)
        MmkvManager.encodeSettings(AppConfig.PREF_SELECTED_BANNER_DIM, 93)
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_DPI, 1)
        MmkvManager.encodeSettings(AppConfig.PREF_SNOWFLAKES_SPEED, 99f)
        MmkvManager.encodeSettings(AppConfig.PREF_SNOWFLAKES_COUNT, -5)
        MmkvManager.encodeSettings(AppConfig.PREF_SNOWFLAKES_SIZE, 3.33f)
        MmkvManager.encodeSettings(AppConfig.PREF_SNOWFLAKES_OPACITY, 0.12f)
        MmkvManager.encodeSettings(AppConfig.PREF_SNOWFLAKES_WIND, 9f)
        MmkvManager.encodeSettings(AppConfig.PREF_SNOWFLAKES_LIFE, 99f)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_FRAME_DELAY, 10.3f)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_LINE_LENGTH, -12f)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_LINE_THICKNESS, 8.2f)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_RADIUS_MAX, 99f)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_RADIUS_MIN, 99f)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_DENSITY, 12f)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_SPEED_FACTOR, 9.9f)
        MmkvManager.encodeSettings(AppConfig.PREF_BANNER_CHARACTER_WIDTH, 220.5f)
        MmkvManager.encodeSettings(AppConfig.PREF_BANNER_CHARACTER_HEIGHT, 999f)
        MmkvManager.encodeSettings(AppConfig.PREF_BANNER_CHARACTER_MARGIN_TOP, -200.4f)
        MmkvManager.encodeSettings(AppConfig.PREF_BANNER_CHARACTER_MARGIN_BOTTOM, 14.6f)
        MmkvManager.encodeSettings(AppConfig.PREF_BANNER_CHARACTER_MARGIN_END, -255.2f)
    }

    private fun seedNonDefaultSliderValues() {
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_SIZE, UiPrefSpecs.FONT_SIZE.max)
        MmkvManager.encodeSettings(AppConfig.PREF_BLUR_RADIUS, UiPrefSpecs.BLUR_RADIUS.max)
        MmkvManager.encodeSettings(AppConfig.PREF_BLUR_ROUNDS, UiPrefSpecs.BLUR_ROUNDS.max)
        MmkvManager.encodeSettings(AppConfig.PREF_BLUR_BOTTOM_RADIUS, UiPrefSpecs.BLUR_BOTTOM_RADIUS.max)
        MmkvManager.encodeSettings(AppConfig.PREF_BLUR_BOTTOM_ALPHA, UiPrefSpecs.BLUR_BOTTOM_ALPHA.max)
        MmkvManager.encodeSettings(AppConfig.PREF_HOME_BANNER_HEIGHT, UiPrefSpecs.HOME_BANNER_HEIGHT.max)
        MmkvManager.encodeSettings(AppConfig.PREF_HEADER_TOP_ROW_PADDING, UiPrefSpecs.HEADER_TOP_ROW_PADDING.max)
        MmkvManager.encodeSettings(AppConfig.PREF_SHEET_BANNER_DIM, UiPrefSpecs.SHEET_BANNER_DIM.max)
        MmkvManager.encodeSettings(AppConfig.PREF_SELECTED_BANNER_DIM, UiPrefSpecs.SELECTED_BANNER_DIM.max)
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_DPI, 1)
        MmkvManager.encodeSettings(AppConfig.PREF_SNOWFLAKES_SPEED, UiPrefSpecs.SNOWFLAKES_SPEED.max)
        MmkvManager.encodeSettings(AppConfig.PREF_SNOWFLAKES_COUNT, UiPrefSpecs.SNOWFLAKES_COUNT.max)
        MmkvManager.encodeSettings(AppConfig.PREF_SNOWFLAKES_SIZE, UiPrefSpecs.SNOWFLAKES_SIZE.max)
        MmkvManager.encodeSettings(AppConfig.PREF_SNOWFLAKES_OPACITY, UiPrefSpecs.SNOWFLAKES_OPACITY.max)
        MmkvManager.encodeSettings(AppConfig.PREF_SNOWFLAKES_WIND, UiPrefSpecs.SNOWFLAKES_WIND.max)
        MmkvManager.encodeSettings(AppConfig.PREF_SNOWFLAKES_LIFE, UiPrefSpecs.SNOWFLAKES_LIFE.max)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_FRAME_DELAY, UiPrefSpecs.PARTICLES_FRAME_DELAY.max)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_LINE_LENGTH, UiPrefSpecs.PARTICLES_LINE_LENGTH.max)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_LINE_THICKNESS, UiPrefSpecs.PARTICLES_LINE_THICKNESS.max)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_RADIUS_MAX, UiPrefSpecs.PARTICLES_RADIUS_MAX.max)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_RADIUS_MIN, UiPrefSpecs.PARTICLES_RADIUS_MIN.max)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_DENSITY, UiPrefSpecs.PARTICLES_DENSITY.max)
        MmkvManager.encodeSettings(AppConfig.PREF_PARTICLES_SPEED_FACTOR, UiPrefSpecs.PARTICLES_SPEED_FACTOR.max)
        MmkvManager.encodeSettings(AppConfig.PREF_BANNER_CHARACTER_WIDTH, UiPrefSpecs.BANNER_CHARACTER_WIDTH.max)
        MmkvManager.encodeSettings(AppConfig.PREF_BANNER_CHARACTER_HEIGHT, UiPrefSpecs.BANNER_CHARACTER_HEIGHT.max)
        MmkvManager.encodeSettings(AppConfig.PREF_BANNER_CHARACTER_MARGIN_TOP, UiPrefSpecs.BANNER_CHARACTER_MARGIN_TOP.max)
        MmkvManager.encodeSettings(AppConfig.PREF_BANNER_CHARACTER_MARGIN_BOTTOM, UiPrefSpecs.BANNER_CHARACTER_MARGIN_BOTTOM.max)
        MmkvManager.encodeSettings(AppConfig.PREF_BANNER_CHARACTER_MARGIN_END, UiPrefSpecs.BANNER_CHARACTER_MARGIN_END.max)
    }

    private fun nudge(slider: Slider): Float {
        val next = (slider.value + slider.stepSize).coerceAtMost(slider.valueTo)
        return if (next == slider.value) {
            (slider.value - slider.stepSize).coerceAtLeast(slider.valueFrom)
        } else {
            next
        }
    }

    private fun collectSliders(view: View): List<Slider> {
        val result = mutableListOf<Slider>()
        if (view is Slider) result += view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) result += collectSliders(view.getChildAt(index))
        }
        return result
    }

    private fun layoutDialog(dialog: AlertDialog, widthPx: Int) {
        val decor = dialog.window!!.decorView
        val height = dialog.context.resources.displayMetrics.heightPixels.coerceAtLeast(320)
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST),
        )
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun dialogPreferredPadding(activity: SliderDialogLayoutHostActivity): Int {
        val value = TypedValue()
        assertTrue(activity.theme.resolveAttribute(android.R.attr.dialogPreferredPadding, value, true))
        return TypedValue.complexToDimensionPixelSize(value.data, activity.resources.displayMetrics)
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    companion object {
        private const val BLUR_OVERLAY_ID = 2100000000
    }
}
