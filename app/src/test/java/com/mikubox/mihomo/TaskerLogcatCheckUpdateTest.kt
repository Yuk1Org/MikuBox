package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ListView
import android.widget.TextView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import com.miku.ray.R
import com.miku.ray.extension.snackbarError
import com.miku.ray.extension.snackbarSuccess
import com.miku.ray.ui.checkupdate.CheckUpdateActivity
import com.miku.ray.ui.logcat.LogcatRecyclerAdapter
import com.miku.ray.ui.logcat.LogcatViewModel
import com.miku.ray.ui.shortcut.TaskerActivity
import com.miku.ray.util.getColorAttr
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
)
class TaskerLogcatCheckUpdateTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(context as Application)
            .grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        UiFeedbackShadowMmkv.reset()
    }

    @Test
    fun taskerWindowInsetsKeepToolbarBelowStatusBarAndPadListBottom() {
        val controller = Robolectric.buildActivity(TaskerActivity::class.java).setup()
        val activity = controller.get()
        try {
            layoutActivity(activity.window.decorView)
            val topInset = 96
            val bottomInset = 48
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, topInset, 0, bottomInset))
                .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(0, topInset, 0, 0))
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, topInset, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, bottomInset))
                .build()
            ViewCompat.dispatchApplyWindowInsets(activity.window.decorView, insets)
            activity.findViewById<View>(android.R.id.content)?.let {
                ViewCompat.dispatchApplyWindowInsets(it, insets)
            }
            activity.findViewById<View>(R.id.main_content)?.let {
                ViewCompat.dispatchApplyWindowInsets(it, insets)
            }
            activity.findViewById<View>(R.id.listview)?.let {
                ViewCompat.dispatchApplyWindowInsets(it, insets)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            layoutActivity(activity.window.decorView)

            val shell = activity.findViewById<View>(R.id.main_content)
            val insetList = activity.findViewById<ListView>(R.id.listview)
            shell?.let { ViewCompat.dispatchApplyWindowInsets(it, insets) }
            insetList?.let { ViewCompat.dispatchApplyWindowInsets(it, insets) }
            val width = activity.window.decorView.measuredWidth.coerceAtLeast(1080)
            val height = activity.window.decorView.measuredHeight.coerceAtLeast(1920)
            shell?.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            shell?.layout(0, 0, shell.measuredWidth, shell.measuredHeight)

            val toolbar = activity.findViewById<View>(R.id.toolbar)
            assertNotNull("TaskerActivity must inflate the shared toolbar", toolbar)
            val toolbarLocation = IntArray(2)
            toolbar.getLocationInWindow(toolbarLocation)
            val toolbarTop = maxOf(toolbar.paddingTop, toolbarLocation[1], toolbar.top)
            assertTrue(
                "Tasker toolbar must clear the status bar, topOffset=$toolbarTop paddingTop=${toolbar.paddingTop} locationY=${toolbarLocation[1]}",
                toolbarTop >= topInset,
            )
            assertTrue(
                "Tasker toolbar top must not stay at 0px under the status bar, was ${toolbarLocation[1]}",
                toolbarLocation[1] >= topInset,
            )

            val listView = activity.findViewById<ListView>(R.id.listview)
            assertNotNull("TaskerActivity must inflate listview", listView)
            assertTrue(
                "Tasker listview bottom padding must consume the navigation inset, was ${listView!!.paddingBottom}",
                listView.paddingBottom >= bottomInset,
            )
            assertFalse("Tasker listview must draw edge-to-edge content", listView.clipToPadding)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun taskerLayoutUsesMaterialSwitchCardAndVisibleTitle() {
        val layoutXml = readTaskerLayout()
        assertTrue("activity_tasker.xml must use MaterialSwitch", layoutXml.contains("MaterialSwitch"))
        assertFalse("activity_tasker.xml must not keep SwitchCompat", layoutXml.contains("SwitchCompat"))
        assertFalse("activity_tasker.xml must not keep @style/BrandedSwitch", layoutXml.contains("BrandedSwitch"))
        assertTrue("activity_tasker.xml must wrap the switch in MaterialCardView", layoutXml.contains("MaterialCardView"))
        assertTrue(
            "activity_tasker.xml must use title medium text appearance",
            layoutXml.contains("textAppearanceTitleMedium"),
        )

        val controller = Robolectric.buildActivity(TaskerActivity::class.java).setup()
        val activity = controller.get()
        try {
            val switchView = activity.findViewById<View>(R.id.switch_start_service)
            assertTrue(
                "Tasker switch must be MaterialSwitch, was ${switchView?.javaClass?.name}",
                switchView is MaterialSwitch,
            )
            val card = findAncestorCard(switchView!!)
            assertNotNull("Tasker MaterialSwitch must sit inside a MaterialCardView", card)
            assertTrue(
                "Tasker card corner radius must be 16dp-20dp, was ${card!!.radius}",
                card.radius >= dp(activity, 16) && card.radius <= dp(activity, 20),
            )

            val title = activity.supportActionBar?.title?.toString().orEmpty()
                .ifBlank { activity.title?.toString().orEmpty() }
            assertTrue("TaskerActivity must show a visible toolbar title, was '$title'", title.isNotBlank())
            assertEquals(activity.getString(R.string.app_name), title)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun logcatLevelColorsMeetWcagContrastOnLightDarkAndAmoled() {
        val levels = listOf('E', 'F', 'W', 'I', 'D', 'V')
        val lightContext = themedContext(night = false)
        val darkContext = themedContext(night = true)
        val lightThemeBg = lightContext.getColorAttr("colorBg")
        val darkThemeBg = darkContext.getColorAttr("colorBg")

        for (level in levels) {
            val lightColor = boundLevelColor(lightContext, level)
            assertContrast(level, "light", lightColor, Color.parseColor("#E1E2EC"))
            assertContrast(level, "light-colorBg", lightColor, lightThemeBg)

            val darkColor = boundLevelColor(darkContext, level)
            assertContrast(level, "dark", darkColor, Color.parseColor("#121316"))
            assertContrast(level, "dark-colorBg", darkColor, darkThemeBg)
            assertContrast(level, "amoled", darkColor, Color.BLACK)
        }
    }

    @Test
    fun checkUpdateErrorAndSuccessBannersDoNotOverlapToolbarOrBackButton() {
        val controller = Robolectric.buildActivity(CheckUpdateActivity::class.java).setup()
        val activity = controller.get()
        try {
            layoutActivity(activity.window.decorView)
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 96, 0, 48))
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 96, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 48))
                .build()
            ViewCompat.dispatchApplyWindowInsets(activity.window.decorView, insets)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            activity.snackbarError("Unable to reach the update server", title = "Error")
            assertBannerClearsChrome(activity, "error")

            activity.snackbarSuccess("Already on the latest version", title = "Success")
            assertBannerClearsChrome(activity, "success")
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun assertBannerClearsChrome(activity: CheckUpdateActivity, kind: String) {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        layoutActivity(activity.window.decorView)

        val message = findSnackbarMessage(activity.window.decorView)
        assertNotNull("CheckUpdateActivity must show a $kind snackbar message", message)
        val banner = snackbarRoot(message!!)
        banner.translationX = 0f
        banner.translationY = 0f
        layoutActivity(activity.window.decorView)

        assertTrue("$kind banner must be laid out, height=${banner.height}", banner.height > 0)
        val bannerBounds = boundsOnScreen(banner)
        assertTrue("$kind banner must stay inside the window, bounds=$bannerBounds", bannerBounds.top >= 0)

        val toolbar = activity.findViewById<View>(R.id.toolbar)
        assertNotNull("CheckUpdateActivity must inflate toolbar", toolbar)
        val toolbarBounds = boundsOnScreen(toolbar!!)
        assertFalse(
            "$kind banner must not overlap the toolbar vertically, banner=$bannerBounds toolbar=$toolbarBounds",
            verticallyOverlaps(bannerBounds, toolbarBounds),
        )

        val appBar = activity.findViewById<View>(R.id.app_bar)
        if (appBar != null && appBar.height > 0) {
            val appBarBounds = boundsOnScreen(appBar)
            assertFalse(
                "$kind banner must not overlap the app bar vertically, banner=$bannerBounds appBar=$appBarBounds",
                verticallyOverlaps(bannerBounds, appBarBounds),
            )
        }

        val backButton = findBackButton(toolbar)
        assertNotNull("CheckUpdateActivity must expose a toolbar back button", backButton)
        val backBounds = boundsOnScreen(backButton!!)
        assertFalse(
            "$kind banner must not overlap the back button vertically, banner=$bannerBounds back=$backBounds",
            verticallyOverlaps(bannerBounds, backBounds),
        )
    }

    private fun boundLevelColor(themed: Context, level: Char): Int {
        val viewModel = LogcatViewModel()
        val logsField = LogcatViewModel::class.java.getDeclaredField("_logs")
        logsField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val logs = logsField.get(viewModel) as MutableStateFlow<List<String>>
        logs.value = listOf("12-30 05:26:00.000 $level/MikuRay(1): sample")

        val parent = FrameLayout(themed)
        val adapter = LogcatRecyclerAdapter(viewModel)
        val holder = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(holder, 0)
        return holder.itemSubSettingBinding.logTag.currentTextColor
    }

    private fun themedContext(night: Boolean): Context {
        val application = RuntimeEnvironment.getApplication()
        val configuration = Configuration(application.resources.configuration)
        val nightBits = if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        configuration.uiMode = (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightBits
        val configured = application.createConfigurationContext(configuration)
        configured.setTheme(R.style.AppThemeBase)
        return configured
    }

    private fun assertContrast(level: Char, mode: String, foreground: Int, background: Int) {
        val ratio = contrastRatio(foreground, background)
        assertTrue(
            "Logcat level $level $mode contrast must be >= 4.5:1, was ${"%.2f".format(ratio)} " +
                "fg=#${Integer.toHexString(foreground)} bg=#${Integer.toHexString(background)}",
            ratio >= 4.5,
        )
    }

    private fun contrastRatio(foreground: Int, background: Int): Double {
        val lighter = maxOf(relativeLuminance(foreground), relativeLuminance(background))
        val darker = minOf(relativeLuminance(foreground), relativeLuminance(background))
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun relativeLuminance(color: Int): Double {
        fun channel(value: Int): Double {
            val scaled = value / 255.0
            return if (scaled <= 0.04045) scaled / 12.92 else Math.pow((scaled + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(Color.red(color)) +
            0.7152 * channel(Color.green(color)) +
            0.0722 * channel(Color.blue(color))
    }

    private fun readTaskerLayout(): String {
        val candidates = listOf(
            File("mikuray-ui/src/main/res/layout/activity_tasker.xml"),
            File("../mikuray-ui/src/main/res/layout/activity_tasker.xml"),
        )
        val file = candidates.firstOrNull { it.isFile }
        assertNotNull("activity_tasker.xml must be readable from the unit-test working directory", file)
        return file!!.readText()
    }

    private fun findAncestorCard(view: View): MaterialCardView? {
        var current: View? = view
        while (current != null) {
            if (current is MaterialCardView) return current
            current = current.parent as? View
        }
        return null
    }

    private fun findSnackbarMessage(root: View): TextView? {
        if (root is TextView && root.id == R.id.tv_snackbar_message && root.visibility == View.VISIBLE) {
            return root
        }
        if (root is ViewGroup) {
            for (index in root.childCount - 1 downTo 0) {
                findSnackbarMessage(root.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private fun snackbarRoot(message: View): View {
        var current: View = message
        while (current.parent is View && current.id != com.google.android.material.R.id.snackbar_text) {
            val parent = current.parent as View
            if (parent.id == android.R.id.content) break
            current = parent
            if (current.layoutParams is ViewGroup.MarginLayoutParams && current is ViewGroup && current.childCount > 0) {
                val params = current.layoutParams
                if (params is androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams ||
                    params is FrameLayout.LayoutParams
                ) {
                    return current
                }
            }
        }
        return current
    }

    private fun findBackButton(toolbar: View): View? {
        if (toolbar !is ViewGroup) return null
        val expected = toolbar.context.getString(R.string.a11y_navigate_back)
        for (index in 0 until toolbar.childCount) {
            val child = toolbar.getChildAt(index)
            if (child.contentDescription?.toString() == expected) return child
            if (child is ImageButton) return child
        }
        return null
    }

    private fun boundsOnScreen(view: View): Rect {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)
    }

    private fun verticallyOverlaps(first: Rect, second: Rect): Boolean {
        return first.top < second.bottom && second.top < first.bottom
    }

    private fun layoutActivity(decor: View) {
        val width = decor.resources.displayMetrics.widthPixels.coerceAtLeast(1080)
        val height = decor.resources.displayMetrics.heightPixels.coerceAtLeast(1920)
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun dp(context: Context, value: Int): Float {
        return value * context.resources.displayMetrics.density
    }
}
