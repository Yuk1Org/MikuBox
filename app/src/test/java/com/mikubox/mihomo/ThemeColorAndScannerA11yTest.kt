package com.mikubox.mihomo

import android.Manifest
import android.app.Application
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Looper
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.ImageView
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.graphics.Insets
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.dialog.CappedNestedScrollView
import com.miku.ray.ui.dialog.ThemeColorDialog
import com.miku.ray.ui.scanner.QrCaptureActivity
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
class ThemeColorScannerShadowBlurNative {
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

class ThemeColorScannerHostActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.AppThemeBase)
        super.onCreate(savedInstanceState)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [31],
    application = TestAngApplication::class,
    shadows = [
        UiFeedbackShadowMmkv::class,
        ThemeColorScannerShadowBlurNative::class,
    ],
)
class ThemeColorAndScannerA11yTest {
    private lateinit var context: Application
    private var dialogController: ActivityController<ThemeColorScannerHostActivity>? = null
    private var scannerController: ActivityController<QrCaptureActivity>? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(
            "${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
            Manifest.permission.CAMERA,
        )
        UiFeedbackShadowMmkv.reset()
    }

    @After
    fun tearDown() {
        dialogController?.pause()?.stop()?.destroy()
        dialogController = null
        scannerController?.pause()?.stop()?.destroy()
        scannerController = null
        UiFeedbackShadowMmkv.reset()
    }

    @Test
    fun themeSwatchesExposeContentDescriptionSelectedStateAndDialogPadding() {
        MmkvManager.encodeSettings(AppConfig.PREF_APP_THEME, "8")
        MmkvManager.encodeSettings(AppConfig.PREF_USE_CUSTOM_COLOR, false)

        val shown = showThemeDialog()
        val grid = shown.dialog.findViewById<GridLayout>(R.id.grid_theme_colors)
        assertNotNull("Theme color grid must exist", grid)
        assertTrue("Theme color grid must contain swatches", grid!!.childCount >= 16)

        val preferredPadding = dialogPreferredPadding(shown.activity)
        val scroll = grid.parent as View
        assertEquals(
            "Theme color dialog must use dialogPreferredPadding instead of cramped 4dp/8dp",
            preferredPadding,
            scroll.paddingStart,
        )
        assertEquals(preferredPadding, scroll.paddingEnd)
        assertTrue(
            "Theme color padding must be wider than the old 8dp grid inset",
            scroll.paddingStart > dp(shown.activity, 8),
        )

        var selectedCount = 0
        for (index in 0 until grid.childCount) {
            val swatch = grid.getChildAt(index)
            val description = swatch.contentDescription?.toString().orEmpty()
            assertTrue(
                "Swatch $index must expose a non-empty contentDescription, was '$description'",
                description.isNotBlank(),
            )
            assertTrue(
                "Swatch $index description must include a color label or #RRGGBB, was '$description'",
                HEX_IN_TEXT.containsMatchIn(description) || description.any { it.isLetter() },
            )
            if (swatch.isSelected) {
                selectedCount++
                val state = ViewCompat.getStateDescription(swatch)?.toString().orEmpty()
                assertTrue(
                    "Selected swatch must announce selected state, desc='$description' state='$state'",
                    state.isNotBlank() || description.contains("select", ignoreCase = true),
                )
            }
        }
        assertEquals("Exactly one preset swatch must be selected for theme key 8", 1, selectedCount)
    }

    @Test
    @Config(qualifiers = "night")
    fun themeCheckIconTintKeepsContrastOnLightAndDarkSwatches() {
        MmkvManager.encodeSettings(AppConfig.PREF_APP_THEME, "12")
        MmkvManager.encodeSettings(AppConfig.PREF_USE_CUSTOM_COLOR, false)

        val shown = showThemeDialog()
        val grid = shown.dialog.findViewById<GridLayout>(R.id.grid_theme_colors)
        assertNotNull(grid)

        var checkedVisible = 0
        for (index in 0 until grid!!.childCount) {
            val swatch = grid.getChildAt(index)
            val circle = swatch.findViewById<ImageView>(R.id.iv_color_circle)
            val check = swatch.findViewById<ImageView>(R.id.iv_check)
            if (check.visibility != View.VISIBLE) continue
            checkedVisible++
            val swatchColor = drawableColor(circle)
            val tint = checkTint(check)
            val ratio = ColorUtils.calculateContrast(tint, swatchColor)
            assertTrue(
                "Check icon tint ${hex(tint)} on swatch ${hex(swatchColor)} must be >= 3:1, was $ratio",
                ratio >= 3.0,
            )
        }
        assertTrue("A selected theme swatch must show a check icon", checkedVisible >= 1)
    }

    @Test
    fun customColorSwatchUsesContrastCheckedTintForLightAndDarkSeeds() {
        listOf("#FFFFFF", "#FFEB3B", "#000000", "#1A237E").forEach { hex ->
            UiFeedbackShadowMmkv.reset()
            MmkvManager.encodeSettings(AppConfig.PREF_USE_CUSTOM_COLOR, true)
            MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_COLOR, Color.parseColor(hex))

            val shown = showThemeDialog(reuse = dialogController != null)
            val grid = shown.dialog.findViewById<GridLayout>(R.id.grid_theme_colors)
            assertNotNull(grid)
            val custom = grid!!.getChildAt(grid.childCount - 1)
            val circle = custom.findViewById<ImageView>(R.id.iv_color_circle)
            val icon = custom.findViewById<ImageView>(R.id.iv_check)
            assertEquals(View.VISIBLE, icon.visibility)
            val swatchColor = drawableColor(circle)
            val tint = checkTint(icon)
            val ratio = ColorUtils.calculateContrast(tint, swatchColor)
            assertTrue(
                "Custom seed $hex displayed ${hex(swatchColor)} with tint ${hex(tint)} must be >= 3:1, was $ratio",
                ratio >= 3.0,
            )
            val description = custom.contentDescription?.toString().orEmpty()
            assertTrue("Custom swatch must expose a contentDescription", description.isNotBlank())
        }
    }

    @Test
    fun qrCaptureAppliesSystemBarAndCutoutInsetsToFlashlight() {
        scannerController = Robolectric.buildActivity(QrCaptureActivity::class.java).setup()
        val activity = scannerController!!.get()
        shadowOf(Looper.getMainLooper()).idle()

        val flashlightId = activity.resources.getIdentifier("ivFlashlight", "id", activity.packageName)
        assertTrue("Flashlight view id must resolve", flashlightId != 0)
        val flashlight = activity.findViewById<View>(flashlightId)
        assertNotNull("QrCaptureActivity must inflate ivFlashlight", flashlight)
        assertTrue(
            "Flashlight must keep a non-empty contentDescription",
            !flashlight!!.contentDescription.isNullOrBlank(),
        )
        layoutActivity(activity)
        val topInset = 72
        val sideInset = 36
        val bottomInset = 48
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(sideInset, topInset, sideInset, bottomInset))
            .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(sideInset, topInset, sideInset, 0))
            .build()
        ViewCompat.dispatchApplyWindowInsets(activity.window.decorView, insets)
        shadowOf(Looper.getMainLooper()).idle()
        layoutActivity(activity)

        val overlay = flashlight.parent as View
        assertTrue(
            "Scanner overlay must consume status-bar/cutout top inset, paddingTop=${overlay.paddingTop}",
            overlay.paddingTop >= topInset,
        )
        assertTrue(
            "Scanner overlay must consume side insets, paddingStart=${overlay.paddingStart}",
            overlay.paddingStart >= sideInset && overlay.paddingEnd >= sideInset,
        )
        assertTrue(
            "Scanner overlay must consume navigation-bar inset, paddingBottom=${overlay.paddingBottom}",
            overlay.paddingBottom >= bottomInset,
        )

        val after = IntArray(2)
        flashlight.getLocationOnScreen(after)
        val decor = activity.window.decorView
        assertTrue(
            "Flashlight must move below the status-bar/cutout inset, top=${after[1]} inset=$topInset",
            after[1] >= topInset,
        )
        assertTrue(
            "Flashlight must stay clear of the left cutout/system inset, left=${after[0]}",
            after[0] >= sideInset,
        )
        assertTrue(
            "Flashlight must stay clear of the right cutout/system inset, right=${after[0] + flashlight.width} width=${decor.width}",
            after[0] + flashlight.width <= decor.width - sideInset,
        )
        assertTrue(
            "Flashlight must stay clear of the navigation-bar inset, bottom=${after[1] + flashlight.height} height=${decor.height}",
            after[1] + flashlight.height <= decor.height - bottomInset,
        )
        assertNotNull(
            "Flashlight must keep a contrast scrim over the camera preview",
            flashlight.background,
        )
        assertFalse(
            "Flashlight scrim must not be fully transparent",
            flashlight.background is android.graphics.drawable.ColorDrawable &&
                Color.alpha((flashlight.background as android.graphics.drawable.ColorDrawable).color) == 0,
        )
    }

    @Test
    fun iconPickerLayoutsUseBoundedScrollAlignedPaddingAndTabNoneRadius() {
        val themed = RuntimeEnvironment.getApplication().apply { setTheme(R.style.AppThemeBase) }
        val preferredPadding = dialogPreferredPadding(themed)
        val minRadiusPx = 16f * themed.resources.displayMetrics.density

        val appPicker = LayoutInflater.from(themed).inflate(R.layout.dialog_app_icon_picker, null)
        val appScroll = findCappedScroll(appPicker)
        assertNotNull("App icon picker must wrap the grid in CappedNestedScrollView", appScroll)
        assertNotNull(
            "App icon picker must keep rv_app_icons",
            appPicker.findViewById<RecyclerView>(R.id.rv_app_icons),
        )
        assertEquals(preferredPadding, contentHorizontalPadding(appPicker, appScroll!!))
        assertBoundedScroll(appScroll, themed)

        val tabPicker = LayoutInflater.from(themed).inflate(R.layout.dialog_tab_icon_picker, null)
        val tabScroll = findCappedScroll(tabPicker)
        assertNotNull("Tab icon picker must wrap the icon grid in CappedNestedScrollView", tabScroll)
        assertNotNull(tabPicker.findViewById<RecyclerView>(R.id.rv_icons))
        val noneRow = tabPicker.findViewById<MaterialCardView>(R.id.row_none)
        assertNotNull(noneRow)
        assertTrue(
            "Tab picker None row radius must be >= 16dp, was ${noneRow!!.radius}",
            noneRow.radius + 0.5f >= minRadiusPx,
        )
        assertEquals(preferredPadding, contentHorizontalPadding(tabPicker, tabScroll!!))
        assertBoundedScroll(tabScroll, themed)
    }

    private data class ShownThemeDialog(
        val activity: ThemeColorScannerHostActivity,
        val dialog: AlertDialog,
    )

    private fun showThemeDialog(reuse: Boolean = false): ShownThemeDialog {
        val activity = if (reuse && dialogController != null) {
            dialogController!!.get()
        } else {
            dialogController?.pause()?.stop()?.destroy()
            Robolectric.buildActivity(ThemeColorScannerHostActivity::class.java).setup().also {
                dialogController = it
            }.get()
        }
        ThemeColorDialog.show(activity.supportFragmentManager)
        shadowOf(Looper.getMainLooper()).idle()
        val fragment = activity.supportFragmentManager
            .findFragmentByTag(ThemeColorDialog.TAG) as? ThemeColorDialog
        assertNotNull("ThemeColorDialog must show", fragment)
        val dialog = fragment!!.dialog as? AlertDialog
        assertNotNull("ThemeColorDialog must create an AlertDialog", dialog)
        assertTrue(dialog!!.isShowing)
        return ShownThemeDialog(activity, dialog)
    }

    private fun drawableColor(view: ImageView): Int {
        return when (val background = view.background) {
            is ColorDrawable -> background.color
            is GradientDrawable -> background.color?.defaultColor
                ?: error("swatch GradientDrawable has no solid color")
            else -> error("swatch must expose a solid color background, was $background")
        }
    }

    private fun checkTint(check: ImageView): Int {
        check.imageTintList?.defaultColor?.let { return it }
        val filter = check.colorFilter
        if (filter is android.graphics.PorterDuffColorFilter) {
            val color = android.graphics.PorterDuffColorFilter::class.java
                .getDeclaredField("mColor")
                .apply { isAccessible = true }
                .getInt(filter)
            return color
        }
        val drawable = check.drawable?.mutate()
        if (drawable != null) {
            check.imageTintList?.let { drawable.setTintList(it) }
            val bounds = drawable.bounds
            val width = bounds.width().takeIf { it > 0 } ?: check.width.coerceAtLeast(24)
            val height = bounds.height().takeIf { it > 0 } ?: check.height.coerceAtLeast(24)
            drawable.setBounds(0, 0, width, height)
            if (width > 0 && height > 0) {
                val bitmap = android.graphics.Bitmap.createBitmap(
                    width,
                    height,
                    android.graphics.Bitmap.Config.ARGB_8888,
                )
                val canvas = android.graphics.Canvas(bitmap)
                drawable.draw(canvas)
                for (y in 0 until bitmap.height) {
                    for (x in 0 until bitmap.width) {
                        val pixel = bitmap.getPixel(x, y)
                        if (Color.alpha(pixel) > 200) return pixel or 0xFF000000.toInt()
                    }
                }
            }
        }
        error("Unable to resolve check icon tint for $check")
    }

    private fun layoutActivity(activity: QrCaptureActivity) {
        val decor = activity.window.decorView
        val width = activity.resources.displayMetrics.widthPixels.coerceAtLeast(320)
        val height = activity.resources.displayMetrics.heightPixels.coerceAtLeast(470)
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun dialogPreferredPadding(context: Context): Int {
        val value = TypedValue()
        assertTrue(context.theme.resolveAttribute(android.R.attr.dialogPreferredPadding, value, true))
        return TypedValue.complexToDimensionPixelSize(value.data, context.resources.displayMetrics)
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun hex(color: Int): String = String.format("#%06X", 0xFFFFFF and color)

    private fun findCappedScroll(root: View): CappedNestedScrollView? {
        if (root is CappedNestedScrollView) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                findCappedScroll(root.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private fun contentHorizontalPadding(root: View, scroll: CappedNestedScrollView): Int {
        if (scroll.paddingStart > 0) return scroll.paddingStart
        if (root.paddingStart > 0) return root.paddingStart
        val recycler = (scroll.getChildAt(0) as? View)
        return recycler?.paddingStart ?: 0
    }

    private fun assertBoundedScroll(scroll: CappedNestedScrollView, context: Context) {
        val width = context.resources.displayMetrics.widthPixels.coerceAtLeast(320)
        val height = context.resources.displayMetrics.heightPixels.coerceAtLeast(470)
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST),
        )
        val maxHeight = (height * 0.62f).toInt().coerceAtLeast(dp(context, 180))
        assertTrue(
            "CappedNestedScrollView must stay within the bounded dialog height, measured=${scroll.measuredHeight} max=$maxHeight",
            scroll.measuredHeight in 0..maxHeight,
        )
        assertFalse(
            "Icon picker scroll container must not use an unbounded match_parent height",
            scroll.layoutParams?.height == ViewGroup.LayoutParams.MATCH_PARENT,
        )
    }

    companion object {
        private val HEX_IN_TEXT = Regex("#[0-9A-Fa-f]{6}")
    }
}
