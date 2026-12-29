package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.preference.Preference
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.bottomsheet.BaseBottomSheetFragment
import com.miku.ray.ui.bottomsheet.FontPickerBottomSheet
import com.miku.ray.ui.bottomsheet.IndicatorStyleBottomSheet
import com.miku.ray.ui.preference.activity.BannerSettingsActivity
import com.miku.ray.ui.preference.activity.UiSettingsActivity
import com.miku.ray.util.IndicatorStyle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [31],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.picker_bottom_sheet_chrome_sandbox"],
)
class PickerBottomSheetChromeTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(context as Application)
            .grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        UiFeedbackShadowMmkv.reset()
        ShadowDialog.reset()
    }

    @After
    fun tearDown() {
        UiFeedbackShadowMmkv.reset()
        ShadowDialog.reset()
    }

    @Test
    fun fontAndIndicatorSheetsInheritBaseBottomSheetFragment() {
        assertTrue(
            "FontPickerBottomSheet must inherit BaseBottomSheetFragment chrome",
            BaseBottomSheetFragment::class.java.isAssignableFrom(FontPickerBottomSheet::class.java),
        )
        assertTrue(
            "IndicatorStyleBottomSheet must inherit BaseBottomSheetFragment chrome",
            BaseBottomSheetFragment::class.java.isAssignableFrom(IndicatorStyleBottomSheet::class.java),
        )
    }

    @Test
    fun fontPickerLayoutHugsContentAndKeepsInsetRoot() {
        assertPickerLayoutHugsContent(
            layoutId = R.layout.uwu_layout_bottom_sheet_font_picker,
            recyclerId = R.id.recyclerFont,
        )
    }

    @Test
    fun indicatorStyleLayoutHugsContentAndKeepsInsetRoot() {
        assertPickerLayoutHugsContent(
            layoutId = R.layout.uwu_layout_bottom_sheet_indicator_style,
            recyclerId = R.id.recyclerStyle,
        )
    }

    @Test
    fun fontPickerSheetAppliesBaseChromeAndPreservesSelection() {
        val controller = Robolectric.buildActivity(UiSettingsActivity::class.java).setup()
        val activity = controller.get()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        try {
            val fragment = activity.supportFragmentManager.findFragmentById(R.id.settings_container)
                as UiSettingsActivity.UiSettingsFragment
            val fontPref = fragment.findPreference<Preference>(AppConfig.PREF_APP_FONT)
            assertNotNull("pref_app_font must exist", fontPref)

            performPreferenceClick(fontPref!!)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val dialog = ShadowDialog.getLatestDialog() as? BottomSheetDialog
            assertNotNull("Clicking pref_app_font must show FontPickerBottomSheet", dialog)
            assertTrue("FontPickerBottomSheet dialog must be showing", dialog!!.isShowing)

            assertBaseSheetChrome(dialog, activity)
            assertShownSheetHugsOrScrolls(dialog, R.id.recyclerFont)

            val recycler = dialog.findViewById<RecyclerView>(R.id.recyclerFont)
            assertNotNull("FontPickerBottomSheet must contain recyclerFont", recycler)
            val adapter = recycler!!.adapter
            assertNotNull("recyclerFont must have an adapter", adapter)
            assertTrue("Adapter should expose font choices", adapter!!.itemCount >= 2)

            val labels = activity.resources.getStringArray(R.array.app_font_entries)
            val values = activity.resources.getStringArray(R.array.app_font_values)
            val holder = adapter.onCreateViewHolder(FrameLayout(activity), adapter.getItemViewType(1))
            @Suppress("UNCHECKED_CAST")
            (adapter as RecyclerView.Adapter<RecyclerView.ViewHolder>).onBindViewHolder(holder, 1)
            holder.itemView.performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals(values[1], MmkvManager.decodeSettingsString(AppConfig.PREF_APP_FONT))
            assertEquals(labels[1], fontPref.summary.toString())
            assertFalse("Dialog must dismiss after selecting a font", dialog.isShowing)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun indicatorStyleSheetAppliesBaseChromeAndPreservesSelection() {
        val controller = Robolectric.buildActivity(BannerSettingsActivity::class.java).setup()
        val activity = controller.get()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        try {
            val fragment = activity.supportFragmentManager.findFragmentById(R.id.settings_container)
                as BannerSettingsActivity.BannerSettingsFragment
            val indicatorPref = fragment.findPreference<Preference>(AppConfig.PREF_INDICATOR_STYLE)
            assertNotNull("pref_indicator_style must exist", indicatorPref)

            performPreferenceClick(indicatorPref!!)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val dialog = ShadowDialog.getLatestDialog() as? BottomSheetDialog
            assertNotNull("Clicking pref_indicator_style must show IndicatorStyleBottomSheet", dialog)
            assertTrue("IndicatorStyleBottomSheet dialog must be showing", dialog!!.isShowing)

            assertBaseSheetChrome(dialog, activity)
            assertShownSheetHugsOrScrolls(dialog, R.id.recyclerStyle)

            val recycler = dialog.findViewById<RecyclerView>(R.id.recyclerStyle)
            assertNotNull("IndicatorStyleBottomSheet must contain recyclerStyle", recycler)
            val adapter = recycler!!.adapter
            assertNotNull("recyclerStyle must have an adapter", adapter)
            assertTrue("Adapter should expose indicator style choices", adapter!!.itemCount >= 2)

            val holder = adapter.onCreateViewHolder(FrameLayout(activity), adapter.getItemViewType(1))
            @Suppress("UNCHECKED_CAST")
            (adapter as RecyclerView.Adapter<RecyclerView.ViewHolder>).onBindViewHolder(holder, 1)
            holder.itemView.performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals(
                IndicatorStyle.entries[1].name,
                MmkvManager.decodeSettingsString(AppConfig.PREF_INDICATOR_STYLE),
            )
            assertFalse("Dialog must dismiss after selecting a style", dialog.isShowing)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "land")
    fun pickerSheetsCapHeightAndKeepInsetsInLandscape() {
        val controller = Robolectric.buildActivity(UiSettingsActivity::class.java).setup()
        val activity = controller.get()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        try {
            FontPickerBottomSheet(activity, "default") { _, _ -> }.show()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val dialog = ShadowDialog.getLatestDialog() as? BottomSheetDialog
            assertNotNull("FontPickerBottomSheet must show in landscape", dialog)
            assertTrue(dialog!!.isShowing)
            assertBaseSheetChrome(dialog, activity)
            assertShownSheetHugsOrScrolls(dialog, R.id.recyclerFont)

            val screenHeight = activity.resources.displayMetrics.heightPixels
            val sheetRoot = dialog.findViewById<View>(R.id.bottom_sheet)
            assertNotNull(sheetRoot)
            assertTrue(
                "Landscape picker sheet must stay within the screen",
                sheetRoot!!.height == 0 || sheetRoot.height <= screenHeight,
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun assertPickerLayoutHugsContent(layoutId: Int, recyclerId: Int) {
        val themed = RuntimeEnvironment.getApplication().apply { setTheme(R.style.AppThemeBase) }
        val parent = FrameLayout(themed)
        val root = LayoutInflater.from(themed).inflate(layoutId, parent, false)
        assertEquals("Inset helper looks up id bottom_sheet", R.id.bottom_sheet, root.id)
        assertNotNull("Inflated picker root must expose layout params", root.layoutParams)
        assertEquals(
            "Picker sheet root must wrap content instead of forcing full height",
            ViewGroup.LayoutParams.WRAP_CONTENT,
            root.layoutParams.height,
        )

        val recycler = root.findViewById<RecyclerView>(recyclerId)
        assertNotNull("Picker sheet must keep its RecyclerView", recycler)
        assertEquals(
            "RecyclerView must wrap content so short lists are not stretched",
            ViewGroup.LayoutParams.WRAP_CONTENT,
            recycler!!.layoutParams.height,
        )
        assertNotEquals(
            "RecyclerView must not use 0dp weighted stretch",
            0,
            recycler.layoutParams.height,
        )

        val constraintParams = recycler.layoutParams as? ConstraintLayout.LayoutParams
        assertNotNull(
            "RecyclerView must be constraint-bounded so tall lists can shrink and scroll",
            constraintParams,
        )
        assertTrue(
            "RecyclerView must set layout_constrainedHeight so long lists scroll inside the cap",
            constraintParams!!.constrainedHeight,
        )
    }

    private fun assertBaseSheetChrome(dialog: BottomSheetDialog, activity: Context) {
        val window = dialog.window
        assertNotNull("Bottom sheet must have a window", window)
        assertTrue(
            "BaseBottomSheetFragment must apply FLAG_LAYOUT_NO_LIMITS",
            window!!.attributes.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS != 0,
        )
        assertTrue(
            "BaseBottomSheetFragment must apply window blur/dim chrome",
            window.attributes.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0 ||
                window.attributes.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND != 0,
        )

        val designSheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
        assertNotNull("Material design_bottom_sheet must exist", designSheet)
        assertEquals(
            "Sheet must expand fully rather than stay collapsed",
            BottomSheetBehavior.STATE_EXPANDED,
            dialog.behavior.state,
        )
        assertTrue("Sheet must skip collapsed state", dialog.behavior.skipCollapsed)

        val appliedInsets = ViewCompat.getRootWindowInsets(designSheet!!)
            ?: ViewCompat.getRootWindowInsets(window.decorView)
        val statusBarInset = appliedInsets?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: 0
        val navBarInset = appliedInsets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
        val density = activity.resources.displayMetrics.density
        val baseSizePx = (8 * density).toInt()
        val screenHeight = activity.resources.displayMetrics.heightPixels
        assertEquals(
            "BaseBottomSheetFragment must cap max height below the status bar",
            screenHeight - statusBarInset - baseSizePx,
            dialog.behavior.maxHeight,
        )
        assertTrue(
            "Max-height cap must stay below the raw screen height",
            dialog.behavior.maxHeight < screenHeight || statusBarInset + baseSizePx == 0,
        )

        val sheetRoot = dialog.findViewById<View>(R.id.bottom_sheet)
        assertNotNull("Inset target bottom_sheet must exist", sheetRoot)
        assertEquals(
            "BaseBottomSheetFragment must pad the sheet above the nav bar",
            baseSizePx + navBarInset,
            sheetRoot!!.paddingBottom,
        )
        assertNotEquals(
            "Inset helper must replace the layout's static bottom padding",
            (12 * density).toInt(),
            sheetRoot.paddingBottom,
        )
    }

    private fun assertShownSheetHugsOrScrolls(dialog: BottomSheetDialog, recyclerId: Int) {
        val sheetRoot = dialog.findViewById<View>(R.id.bottom_sheet)
        assertNotNull(sheetRoot)
        assertEquals(
            "Shown picker root must wrap content",
            ViewGroup.LayoutParams.WRAP_CONTENT,
            sheetRoot!!.layoutParams.height,
        )

        val recycler = dialog.findViewById<RecyclerView>(recyclerId)
        assertNotNull(recycler)
        assertEquals(
            "Shown picker list must wrap content",
            ViewGroup.LayoutParams.WRAP_CONTENT,
            recycler!!.layoutParams.height,
        )

        val maxHeight = dialog.behavior.maxHeight
        if (maxHeight > 0 && sheetRoot.height > 0) {
            assertTrue(
                "Picker sheet must not exceed the status-bar max-height cap",
                sheetRoot.height <= maxHeight,
            )
        }
    }

    private fun performPreferenceClick(preference: Preference) {
        Preference::class.java.getDeclaredMethod("performClick").apply {
            isAccessible = true
        }.invoke(preference)
    }
}
