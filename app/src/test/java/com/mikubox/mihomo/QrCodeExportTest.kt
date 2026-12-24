package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import com.miku.ray.MikuProfiles
import com.miku.ray.MikuSubscriptions
import com.miku.ray.R
import com.miku.ray.handler.AngConfigManager
import com.miku.ray.ui.main.MainActivity
import com.miku.ray.ui.subscription.SubSettingActivity
import com.miku.ray.util.QRCodeDecoder
import com.miku.ray.util.QrCodeExportDialog
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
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
    fun mainActivityShowsQrActionsSharesPngAndReportsOversizedYamlClearly() {
        val smallYaml = "mode: rule\nrules:\n  - MATCH,DIRECT\n"
        profiles["small"] = MikuProfiles.Profile("small", "Small Profile", smallYaml)
        profiles["huge"] = MikuProfiles.Profile("huge", "Huge Profile", "mode: rule\n# " + "z".repeat(4000))

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.onShareOptionClicked(R.id.share_qrcode, "small")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val dialog = ShadowDialog.getLatestDialog() as? AlertDialog
            assertNotNull("QR preview dialog must open", dialog)
            assertNotNull("Save PNG button must exist", dialog!!.getButton(AlertDialog.BUTTON_POSITIVE))
            assertNotNull("Share image button must exist", dialog.getButton(AlertDialog.BUTTON_NEUTRAL))
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()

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

            val qrDialog = ShadowDialog.getLatestDialog() as? AlertDialog
            assertNotNull("Subscription QR export dialog must open", qrDialog)
            assertNotNull(qrDialog!!.getButton(AlertDialog.BUTTON_POSITIVE))
            assertNotNull(qrDialog.getButton(AlertDialog.BUTTON_NEUTRAL))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun readField(target: Any, name: String): Any? =
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target)

    private fun writeField(target: Any, name: String, value: Any?) {
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(target, value)
    }
}
