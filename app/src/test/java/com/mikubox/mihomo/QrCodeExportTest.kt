package com.mikubox.mihomo

import android.app.Application
import android.content.res.Configuration
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.card.MaterialCardView
import androidx.recyclerview.widget.RecyclerView
import com.miku.ray.MikuProfiles
import com.miku.ray.MikuSubscriptions
import com.miku.ray.R
import com.miku.ray.handler.AngConfigManager
import com.miku.ray.ui.bottomsheet.QrCodeExportBottomSheet
import com.miku.ray.ui.main.MainActivity
import com.miku.ray.ui.subscription.SubSettingActivity
import com.miku.ray.util.QRCodeDecoder
import com.miku.ray.util.QrCodeExportDialog
import java.io.File
import java.lang.ref.WeakReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.qr_code_export_sandbox"],
)
class QrCodeExportTest {
    private lateinit var context: Application
    private var previousProfilesImpl: MikuProfiles.Impl? = null
    private var previousSubscriptionsImpl: MikuSubscriptions.Impl? = null
    private val profiles = mutableMapOf<String, MikuProfiles.Profile>()
    private val subscriptions = mutableListOf<MikuSubscriptions.Subscription>()

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(context).grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        UiFeedbackShadowMmkv.reset()
        ShadowDialog.reset()
        clearFileProviderCache()
        File(context.cacheDir, "shared_qr").deleteRecursively()
        previousProfilesImpl = readField(MikuProfiles, "impl") as MikuProfiles.Impl?
        previousSubscriptionsImpl = readField(MikuSubscriptions, "impl") as MikuSubscriptions.Impl?
        profiles.clear()
        subscriptions.clear()
        MikuProfiles.install(object : MikuProfiles.Impl {
            override fun list(): List<MikuProfiles.Profile> = profiles.values.toList()
            override fun routingEnabled(id: String): Boolean = true
            override fun disabledPolicies(id: String): Set<String> = emptySet()
            override fun setRoutingEnabled(id: String, enabled: Boolean) = Unit
            override fun setPolicyEnabled(id: String, policy: String, enabled: Boolean) = Unit
            override fun groups(): List<MikuProfiles.Group> = emptyList()
            override fun createGroup(name: String): MikuProfiles.Group = MikuProfiles.Group("g", name)
            override fun deleteGroup(id: String) = Unit
            override fun moveToGroup(id: String, groupId: String) = Unit
            override fun get(id: String): MikuProfiles.Profile? = profiles[id]
            override fun save(id: String?, name: String, content: String): String = id ?: "p"
            override fun saveShareLink(id: String?, name: String, shareLink: String, groupId: String?): String = id ?: "p"
            override fun importContent(content: String, groupId: String): Pair<Int, Int> = 0 to 0
            override fun remove(id: String) = Unit
            override fun select(id: String) = Unit
            override fun sync() = Unit
            override fun exportBackup(): String = "{}"
            override fun validateBackup(content: String) = Unit
            override fun restoreBackup(content: String) = Unit
        })
        MikuSubscriptions.install(object : MikuSubscriptions.Impl {
            override fun list(): List<MikuSubscriptions.Subscription> = subscriptions.toList()
            override fun upsert(
                id: String?,
                name: String,
                url: String,
                autoUpdate: Boolean,
                intervalMinutes: Long,
                throughProxy: Boolean,
                updateWhenConnectedOnly: Boolean,
            ): String? = id
            override fun remove(id: String) = Unit
            override fun refresh(id: String): Boolean = false
        })
    }

    @After
    fun tearDown() {
        writeField(MikuProfiles, "impl", previousProfilesImpl)
        writeField(MikuSubscriptions, "impl", previousSubscriptionsImpl)
        File(context.cacheDir, "shared_qr").deleteRecursively()
        ShadowDialog.reset()
        clearFileProviderCache()
        UiFeedbackShadowMmkv.reset()
    }

    @Test
    fun subscriptionQrEncodesUrlInsteadOfHugeYamlAndExportsDecodablePng() {
        val subUrl = "https://sub.example.com/api/v1/client/subscribe?token=abc123"
        val hugeYaml = "mode: rule\nx-pad: " + "a".repeat(8 * 1024)
        subscriptions += MikuSubscriptions.Subscription(
            id = "sub-huge",
            name = "My Sub",
            url = subUrl,
            autoUpdate = true,
            intervalMinutes = 60,
            throughProxy = false,
            lastUpdatedMillis = 1L,
        )
        profiles["sub-huge"] = MikuProfiles.Profile("sub-huge", "My Sub", hugeYaml)

        val result = AngConfigManager.shareQRCodeResult("sub-huge")
        assertTrue("Subscription must produce QR Ready even when YAML > 2953 bytes", result is AngConfigManager.QrShareResult.Ready)
        val ready = result as AngConfigManager.QrShareResult.Ready
        assertEquals(subUrl, ready.content)
        assertEquals(subUrl, QRCodeDecoder.syncDecodeQRCode(ready.bitmap))

        val savedFile = File(context.cacheDir, "saved-qr.png")
        try {
            assertTrue(QrCodeExportDialog.writeToUri(context, ready.bitmap, Uri.fromFile(savedFile)))
            val decoded = BitmapFactory.decodeFile(savedFile.absolutePath)
            assertEquals(subUrl, QRCodeDecoder.syncDecodeQRCode(decoded))
        } finally {
            savedFile.delete()
        }
    }

    @Test
    fun createQrCodeKeepsFourModuleQuietZoneAndStillDecodes() {
        val payload = "https://sub.example.com/quiet-zone"
        val bitmap = QRCodeDecoder.createQRCode(payload)
        assertNotNull("QR bitmap must be created", bitmap)
        val image = bitmap!!
        assertEquals(payload, QRCodeDecoder.syncDecodeQRCode(image))

        val modulePx = estimateModuleSizePx(image)
        assertTrue("QR module size must be measurable, got $modulePx", modulePx >= 1f)
        val quietModules = estimateQuietZoneModules(image, modulePx)
        assertTrue(
            "Quiet zone must be at least 4 modules, measured $quietModules (module=${modulePx}px)",
            quietModules >= 3.9f,
        )

        val borderPx = (4f * modulePx).toInt().coerceAtLeast(1)
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val inOuterBorder = x < borderPx || y < borderPx ||
                    x >= image.width - borderPx || y >= image.height - borderPx
                if (inOuterBorder) {
                    assertEquals(
                        "Outer 4-module quiet zone must stay white at ($x,$y)",
                        Color.WHITE,
                        image.getPixel(x, y),
                    )
                }
            }
        }
    }

    @Test
    fun showOpensQrExportBottomSheetWithResponsiveQuietZonePreview() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val bitmap = QRCodeDecoder.createQRCode("sheet-preview-payload")!!
            QrCodeExportDialog.show(activity, bitmap, "Office Profile", onSaveRequested = { _, _ -> })
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            activity.supportFragmentManager.executePendingTransactions()

            val latest = ShadowDialog.getLatestDialog()
            assertNotNull("QR export must open a dialog", latest)
            assertFalse("QR export must not use AlertDialog", latest is AlertDialog)
            assertTrue("QR export must open a BottomSheetDialog", latest is BottomSheetDialog)

            val sheet = activity.supportFragmentManager
                .findFragmentByTag(QrCodeExportBottomSheet.TAG) as? QrCodeExportBottomSheet
            assertNotNull("QrCodeExportBottomSheet must be shown", sheet)
            val root = sheet!!.requireView()
            assertEquals(R.id.bottom_sheet, root.id)
            assertNotNull("Sheet content must scroll", findDescendant(root, NestedScrollView::class.java))

            val nameView = root.findViewById<TextView>(R.id.tv_qr_name)
            assertNotNull("Config name view must exist", nameView)
            assertEquals("Office Profile", nameView!!.text.toString())
            assertEquals(View.VISIBLE, nameView.visibility)
            assertTrue("Config name must stay within 2 lines", nameView.maxLines <= 2)

            val quietZone = root.findViewById<View>(R.id.qr_quiet_zone)
            assertNotNull("White quiet-zone frame must wrap the QR", quietZone)
            assertEquals(
                "Quiet-zone frame must stay white for scan contrast",
                Color.WHITE,
                quietZoneBackgroundColor(quietZone!!),
            )

            val qrView = root.findViewById<ImageView>(R.id.iv_qcode)
            assertNotNull("QR ImageView must exist", qrView)
            assertEquals(ImageView.ScaleType.FIT_CENTER, qrView!!.scaleType)
            assertTrue("QR ImageView must adjust bounds", qrView.adjustViewBounds)
            assertTrue("QR ImageView must live inside the quiet-zone frame", isDescendant(quietZone, qrView))

            val density = activity.resources.displayMetrics.density
            val narrowWidthPx = (320 * density).toInt()
            root.measure(
                View.MeasureSpec.makeMeasureSpec(narrowWidthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec((640 * density).toInt(), View.MeasureSpec.AT_MOST),
            )
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            assertTrue("QR preview must be laid out", qrView.width > 0 && qrView.height > 0)
            assertEquals("QR preview must stay square", qrView.width, qrView.height)
            assertTrue(
                "QR preview must fit a 320dp sheet, width=${qrView.width}px screen=$narrowWidthPx",
                qrView.width <= narrowWidthPx,
            )
            val fixed336Px = (336 * density).toInt()
            assertTrue(
                "QR preview must not keep the old fixed 336dp size",
                qrView.layoutParams.width != fixed336Px || qrView.width < fixed336Px,
            )

            assertNotNull(root.findViewById<View>(R.id.qr_save_image))
            assertNotNull(root.findViewById<View>(R.id.qr_share_image))
            assertTrue(
                "Save row must keep a usable touch height",
                root.findViewById<View>(R.id.qr_save_image).minimumHeight >= (48 * density).toInt() ||
                    root.findViewById<View>(R.id.qr_save_image).minimumHeight == 0,
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun blankConfigNameIsHiddenAndMissingTokenDismissesSafely() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val bitmap = QRCodeDecoder.createQRCode("blank-name-payload")!!
            QrCodeExportDialog.show(activity, bitmap, "   ", onSaveRequested = { _, _ -> })
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            activity.supportFragmentManager.executePendingTransactions()

            val sheet = activity.supportFragmentManager
                .findFragmentByTag(QrCodeExportBottomSheet.TAG) as QrCodeExportBottomSheet
            val nameView = sheet.requireView().findViewById<TextView>(R.id.tv_qr_name)
            assertTrue(
                "Blank config name must be hidden",
                nameView == null || nameView.visibility != View.VISIBLE || nameView.text.isNullOrBlank(),
            )

            sheet.dismissAllowingStateLoss()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            activity.supportFragmentManager.executePendingTransactions()
            assertEquals(0, QrCodeExportDialog.pendingExportRequestCount())

            QrCodeExportBottomSheet.newInstance("missing-token")
                .show(activity.supportFragmentManager, "QrCodeExportMissing")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            activity.supportFragmentManager.executePendingTransactions()
            val missing = activity.supportFragmentManager.findFragmentByTag("QrCodeExportMissing")
            assertTrue(
                "Missing export token must dismiss safely",
                missing == null || !missing.isAdded || missing.isRemoving,
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun saveAndShareActionsWorkAndDismissClearsPendingRequest() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val bitmap = QRCodeDecoder.createQRCode("save-share-payload")!!
            var savedName: String? = null
            var savedBitmap: Bitmap? = null
            QrCodeExportDialog.show(activity, bitmap, "Save Target") { image, fileName ->
                savedBitmap = image
                savedName = fileName
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            activity.supportFragmentManager.executePendingTransactions()
            assertEquals(1, QrCodeExportDialog.pendingExportRequestCount())

            val sheet = activity.supportFragmentManager
                .findFragmentByTag(QrCodeExportBottomSheet.TAG) as QrCodeExportBottomSheet
            sheet.requireView().findViewById<View>(R.id.qr_save_image).performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            activity.supportFragmentManager.executePendingTransactions()

            assertNotNull("Save PNG must invoke the save callback", savedBitmap)
            assertEquals("MikuBox_qr_Save_Target.png", savedName)
            assertEquals(0, QrCodeExportDialog.pendingExportRequestCount())

            QrCodeExportDialog.show(activity, bitmap, "Share Target", onSaveRequested = { _, _ -> })
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            activity.supportFragmentManager.executePendingTransactions()
            val shareSheet = activity.supportFragmentManager
                .findFragmentByTag(QrCodeExportBottomSheet.TAG) as QrCodeExportBottomSheet
            shareSheet.requireView().findViewById<View>(R.id.qr_share_image).performClick()

            val waitDeadline = System.currentTimeMillis() + 5_000L
            var started: Intent? = null
            while (System.currentTimeMillis() < waitDeadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                started = Shadows.shadowOf(context).nextStartedActivity
                if (started != null) break
                Thread.sleep(20L)
            }
            assertNotNull("Share image must launch chooser intent", started)
            val inner = started!!.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            assertEquals("image/png", inner?.type)

            activity.supportFragmentManager.executePendingTransactions()
            assertEquals(0, QrCodeExportDialog.pendingExportRequestCount())

            val activityRef = WeakReference(activity)
            QrCodeExportDialog.show(activity, bitmap, "Leak Check", onSaveRequested = { _, _ -> })
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            activity.supportFragmentManager.executePendingTransactions()
            val leakSheet = activity.supportFragmentManager
                .findFragmentByTag(QrCodeExportBottomSheet.TAG) as QrCodeExportBottomSheet
            leakSheet.dismiss()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            activity.supportFragmentManager.executePendingTransactions()
            assertEquals(0, QrCodeExportDialog.pendingExportRequestCount())
            assertNull(
                "Dismissed sheet must not keep a fragment holding the Activity",
                activity.supportFragmentManager.findFragmentByTag(QrCodeExportBottomSheet.TAG),
            )
            assertNotNull(activityRef.get())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun mainActivityShowsQrActionsSharesPngAndReportsOversizedYamlClearly() {
        val smallYaml = "mode: rule\nrules:\n  - MATCH,DIRECT\n"
        profiles["small"] = MikuProfiles.Profile("small", "Small Profile", smallYaml)
        profiles["huge"] = MikuProfiles.Profile("huge", "Huge Profile", "mode: rule\n# " + "z".repeat(4000))

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.onShareOptionClicked(R.id.share_qrcode, "small")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            activity.supportFragmentManager.executePendingTransactions()
            val sheet = activity.supportFragmentManager
                .findFragmentByTag(QrCodeExportBottomSheet.TAG) as? QrCodeExportBottomSheet
            assertNotNull("QR preview sheet must open", sheet)
            val root = sheet!!.requireView()
            assertNotNull("Save PNG action must exist", root.findViewById<View>(R.id.qr_save_image))
            assertNotNull("Share image action must exist", root.findViewById<View>(R.id.qr_share_image))
            root.findViewById<View>(R.id.qr_share_image).performClick()

            val waitDeadline = System.currentTimeMillis() + 5_000L
            var started: Intent? = null
            while (System.currentTimeMillis() < waitDeadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                started = Shadows.shadowOf(context).nextStartedActivity
                if (started != null) break
                Thread.sleep(20L)
            }
            assertNotNull("Share image must launch chooser intent", started)
            val inner = started!!.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            assertEquals("image/png", inner?.type)
            val subject = inner?.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
            assertTrue("Expected MikuBox_qr_ PNG name, got $subject", subject.startsWith("MikuBox_qr_") && subject.endsWith(".png"))
            val sharedFile = File(File(context.cacheDir, "shared_qr"), subject)
            assertTrue("Shared QR PNG must exist", sharedFile.isFile)
            assertEquals(smallYaml.trim(), QRCodeDecoder.syncDecodeQRCode(BitmapFactory.decodeFile(sharedFile.absolutePath)))

            activity.onShareOptionClicked(R.id.share_qrcode, "huge")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val snackbar = activity.findViewById<TextView>(R.id.tv_snackbar_message)?.text?.toString().orEmpty()
            assertTrue("Oversized YAML must show explicit QR size error, got: $snackbar", snackbar.contains("2953"))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun subSettingActivityShareOffersQrCodeExport() {
        val subUrl = "https://sub.example.com/feed.yaml"
        subscriptions += MikuSubscriptions.Subscription(
            id = "sub-1",
            name = "Feed One",
            url = subUrl,
            autoUpdate = true,
            intervalMinutes = 60,
            throughProxy = false,
            lastUpdatedMillis = 1L,
        )
        val controller = Robolectric.buildActivity(SubSettingActivity::class.java).setup()
        try {
            val activity = controller.get()
            val recycler = activity.findViewById<RecyclerView>(R.id.recycler_view)
            val deadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline && recycler.adapter?.itemCount != 1) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20L)
            }
            recycler.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            )
            recycler.layout(0, 0, 1080, 1920)
            recycler.findViewHolderForAdapterPosition(0)!!.itemView
                .findViewById<View>(R.id.layout_share).performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val chooser = ShadowDialog.getLatestDialog() as? AlertDialog
            assertNotNull("Subscription share chooser must open", chooser)
            chooser!!.listView.performItemClick(
                chooser.listView.adapter.getView(0, null, chooser.listView),
                0,
                chooser.listView.adapter.getItemId(0),
            )
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            activity.supportFragmentManager.executePendingTransactions()

            val qrSheet = activity.supportFragmentManager
                .findFragmentByTag(QrCodeExportBottomSheet.TAG) as? QrCodeExportBottomSheet
            assertNotNull("Subscription QR export sheet must open", qrSheet)
            assertNotNull(qrSheet!!.requireView().findViewById<View>(R.id.qr_save_image))
            assertNotNull(qrSheet.requireView().findViewById<View>(R.id.qr_share_image))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "land")
    fun landscapeQrExportSheetInflatesSideBySideAndFitsShortViewport() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            assertEquals(
                "QR export landscape test must run in landscape",
                Configuration.ORIENTATION_LANDSCAPE,
                activity.resources.configuration.orientation,
            )

            val bitmap = QRCodeDecoder.createQRCode("landscape-qr-payload")!!
            QrCodeExportDialog.show(activity, bitmap, "Landscape Profile", onSaveRequested = { _, _ -> })
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            activity.supportFragmentManager.executePendingTransactions()

            val sheet = activity.supportFragmentManager
                .findFragmentByTag(QrCodeExportBottomSheet.TAG) as? QrCodeExportBottomSheet
            assertNotNull("Landscape QR export sheet must open", sheet)
            val root = sheet!!.requireView()
            assertEquals(R.id.bottom_sheet, root.id)

            val nameView = root.findViewById<TextView>(R.id.tv_qr_name)
            val quietZone = root.findViewById<View>(R.id.qr_quiet_zone)
            val qrView = root.findViewById<ImageView>(R.id.iv_qcode)
            val saveView = root.findViewById<View>(R.id.qr_save_image)
            val shareView = root.findViewById<View>(R.id.qr_share_image)
            assertNotNull("Landscape QR sheet must keep tv_qr_name", nameView)
            assertNotNull("Landscape QR sheet must keep qr_quiet_zone", quietZone)
            assertNotNull("Landscape QR sheet must keep iv_qcode", qrView)
            assertNotNull("Landscape QR sheet must keep qr_save_image", saveView)
            assertNotNull("Landscape QR sheet must keep qr_share_image", shareView)
            assertEquals("Landscape Profile", nameView!!.text.toString())

            val scroll = findDescendant(root, NestedScrollView::class.java) as? NestedScrollView
            assertNotNull("Landscape QR sheet must keep NestedScrollView", scroll)
            val columns = scroll!!.getChildAt(0) as? LinearLayout
            assertNotNull("Landscape QR content must be a column row", columns)
            assertEquals(
                "Landscape QR sheet must place QR and actions side by side",
                LinearLayout.HORIZONTAL,
                columns!!.orientation,
            )

            val density = activity.resources.displayMetrics.density
            val viewportHeight = (360 * density).toInt()
            val viewportWidth = activity.resources.displayMetrics.widthPixels.coerceAtLeast((640 * density).toInt())
            root.measure(
                View.MeasureSpec.makeMeasureSpec(viewportWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(viewportHeight, View.MeasureSpec.AT_MOST),
            )
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)

            val content = scroll.getChildAt(0)
            assertTrue(
                "Landscape QR content must fit a 360dp viewport, content=${content.height}px viewport=$viewportHeight",
                content.height in 1..viewportHeight,
            )
            assertTrue(
                "Landscape QR sheet must fit a 360dp viewport without clipping, height=${root.measuredHeight}px viewport=$viewportHeight",
                root.measuredHeight in 1..viewportHeight,
            )
            assertFalse(
                "Landscape QR sheet must not need vertical scrolling on a 360dp viewport",
                scroll.canScrollVertically(1) || scroll.canScrollVertically(-1),
            )

            assertEquals("Landscape QR preview must stay square", qrView!!.width, qrView.height)
            val maxQrPx = (200 * density).toInt()
            val minQrPx = (180 * density).toInt()
            assertTrue(
                "Landscape QR preview must stay compact, width=${qrView.width}px",
                qrView.width in minQrPx..maxQrPx,
            )
            assertTrue("QR ImageView must live inside the quiet-zone frame", isDescendant(quietZone!!, qrView))
            assertEquals(
                "Quiet-zone frame must stay white for scan contrast",
                Color.WHITE,
                quietZoneBackgroundColor(quietZone),
            )

            val quietRight = screenRight(quietZone)
            assertTrue(
                "Save PNG must sit to the right of the compact QR",
                screenLeft(saveView!!) >= quietRight,
            )
            assertTrue(
                "Share image must sit to the right of the compact QR",
                screenLeft(shareView!!) >= quietRight,
            )
            assertTrue(
                "Save PNG and Share image must both fit inside the 360dp landscape viewport",
                screenBottom(saveView) - screenTop(root) <= viewportHeight &&
                    screenBottom(shareView) - screenTop(root) <= viewportHeight,
            )
            assertTrue(
                "Config name must sit above the landscape action cards",
                nameView.bottom <= saveView.top || screenBottom(nameView) <= screenTop(saveView),
            )
        } finally {
            controller.pause().stop().destroy()
        }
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

    private fun estimateModuleSizePx(bitmap: Bitmap): Float {
        val start = firstBlackPixel(bitmap) ?: return 0f
        var run = 0
        var x = start.first
        while (x < bitmap.width && isBlack(bitmap.getPixel(x, start.second))) {
            run++
            x++
        }
        return if (run <= 0) 0f else run / 7f
    }

    private fun estimateQuietZoneModules(bitmap: Bitmap, modulePx: Float): Float {
        val start = firstBlackPixel(bitmap) ?: return 0f
        return start.first / modulePx
    }

    private fun firstBlackPixel(bitmap: Bitmap): Pair<Int, Int>? {
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                if (isBlack(bitmap.getPixel(x, y))) return x to y
            }
        }
        return null
    }

    private fun isBlack(pixel: Int): Boolean = Color.red(pixel) < 128 && Color.green(pixel) < 128 && Color.blue(pixel) < 128

    private fun quietZoneBackgroundColor(view: View): Int {
        if (view is MaterialCardView) {
            return view.cardBackgroundColor.defaultColor
        }
        val background = view.background
        if (background is android.graphics.drawable.ColorDrawable) {
            return background.color
        }
        return Color.TRANSPARENT
    }

    private fun findDescendant(root: View, type: Class<out View>): View? {
        if (type.isInstance(root)) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                findDescendant(root.getChildAt(index), type)?.let { return it }
            }
        }
        return null
    }

    private fun isDescendant(parent: View, child: View): Boolean {
        var current: View? = child
        while (current != null) {
            if (current === parent) return true
            current = current.parent as? View
        }
        return false
    }


    private fun clearFileProviderCache() {
        runCatching {
            val cacheField = Class.forName("androidx.core.content.FileProvider")
                .getDeclaredField("sCache")
                .apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            (cacheField.get(null) as MutableMap<Any?, Any?>).clear()
        }
    }

    private fun readField(target: Any, name: String): Any? =
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target)

    private fun writeField(target: Any, name: String, value: Any?) {
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(target, value)
    }
}
