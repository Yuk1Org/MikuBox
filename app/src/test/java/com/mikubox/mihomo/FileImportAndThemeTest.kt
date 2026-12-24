package com.mikubox.mihomo

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.miku.ray.MikuSubscriptions
import com.miku.ray.ui.main.MainActivity
import com.miku.ray.ui.backup.BackupManager
import com.miku.ray.util.ThemeShareManager
import java.io.File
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
import org.w3c.dom.Element

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.file_import_relay_sandbox"],
)
class FileImportAndThemeTest {
    private lateinit var context: Context
    private var previousSubscriptionsImpl: MikuSubscriptions.Impl? = null

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        previousSubscriptionsImpl = MikuSubscriptions::class.java
            .getDeclaredField("impl").apply { isAccessible = true }
            .get(MikuSubscriptions) as MikuSubscriptions.Impl?
        Shadows.shadowOf(context as Application)
            .grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        UiFeedbackShadowMmkv.reset()
        ShadowDialog.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
        MikuSubscriptions.install(object : MikuSubscriptions.Impl {
            override fun list(): List<MikuSubscriptions.Subscription> = emptyList()
            override fun upsert(
                id: String?,
                name: String,
                url: String,
                autoUpdate: Boolean,
                intervalMinutes: Long,
                throughProxy: Boolean,
                updateWhenConnectedOnly: Boolean,
            ): String? = null
            override fun remove(id: String) = Unit
            override fun refresh(id: String): Boolean = false
        })
    }

    @After
    fun tearDown() {
        MikuSubscriptions::class.java
            .getDeclaredField("impl").apply { isAccessible = true }
            .set(MikuSubscriptions, previousSubscriptionsImpl)
        UiFeedbackShadowMmkv.reset()
        ShadowDialog.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun manifestKeepsMainActivityNonExportedAndDeclaresExportedFileImportRelay() {
        val androidNs = "http://schemas.android.com/apk/res/android"

        val appMain = parseManifestActivity(
            File("src/main/AndroidManifest.xml"),
            "com.miku.ray.ui.main.MainActivity",
        )
        assertNotNull("app manifest must declare MainActivity", appMain)
        assertEquals("false", appMain!!.getAttributeNS(androidNs, "exported"))

        val libMain = parseManifestActivity(
            File("../mikuray-ui/src/main/AndroidManifest.xml"),
            "com.miku.ray.ui.main.MainActivity",
        )
        assertNotNull("mikuray-ui manifest must declare MainActivity", libMain)
        assertEquals("false", libMain!!.getAttributeNS(androidNs, "exported"))

        val relay = parseManifestActivity(
            File("src/main/AndroidManifest.xml"),
            "com.mikubox.mihomo.service.FileImportActivity",
        ) ?: parseManifestActivity(
            File("src/main/AndroidManifest.xml"),
            ".service.FileImportActivity",
        )
        assertNotNull("app manifest must declare FileImportActivity", relay)
        assertEquals("true", relay!!.getAttributeNS(androidNs, "exported"))
        assertTrue(
            "FileImportActivity must use a translucent non-UI theme",
            relay.getAttributeNS(androidNs, "theme").contains("Translucent"),
        )

        val actions = mutableSetOf<String>()
        val categories = mutableSetOf<String>()
        val schemes = mutableSetOf<String>()
        val mimeTypes = mutableSetOf<String>()
        val pathPatterns = mutableSetOf<String>()
        val filters = relay.getElementsByTagName("intent-filter")
        for (i in 0 until filters.length) {
            val filter = filters.item(i) as Element
            val filterActions = filter.getElementsByTagName("action")
            val filterHasView = (0 until filterActions.length).any {
                (filterActions.item(it) as Element).getAttributeNS(androidNs, "name") == Intent.ACTION_VIEW
            }
            if (!filterHasView) continue

            for (j in 0 until filterActions.length) {
                actions += (filterActions.item(j) as Element).getAttributeNS(androidNs, "name")
            }
            val filterCategories = filter.getElementsByTagName("category")
            for (j in 0 until filterCategories.length) {
                categories += (filterCategories.item(j) as Element).getAttributeNS(androidNs, "name")
            }
            val dataNodes = filter.getElementsByTagName("data")
            for (j in 0 until dataNodes.length) {
                val data = dataNodes.item(j) as Element
                data.getAttributeNS(androidNs, "scheme").takeIf { it.isNotBlank() }?.let { schemes += it }
                data.getAttributeNS(androidNs, "mimeType").takeIf { it.isNotBlank() }?.let { mimeTypes += it }
                data.getAttributeNS(androidNs, "pathPattern").takeIf { it.isNotBlank() }?.let { pathPatterns += it }
            }
        }

        assertTrue("FileImportActivity must declare ACTION_VIEW", Intent.ACTION_VIEW in actions)
        assertTrue("FileImportActivity must declare DEFAULT category", Intent.CATEGORY_DEFAULT in categories)
        assertTrue("FileImportActivity must declare BROWSABLE category", Intent.CATEGORY_BROWSABLE in categories)
        assertTrue("FileImportActivity must accept file:// URIs", "file" in schemes)
        assertTrue("FileImportActivity must accept content:// URIs", "content" in schemes)
        assertTrue(
            ".mikubackup path filter missing: $pathPatterns",
            pathPatterns.any { it.endsWith("\\.mikubackup") },
        )
        assertTrue(
            ".mikutheme path filter missing: $pathPatterns",
            pathPatterns.any { it.endsWith("\\.mikutheme") },
        )
        assertTrue(
            "Backup MIME type missing: $mimeTypes",
            "application/octet-stream" in mimeTypes || BackupManager.MIME_TYPE in mimeTypes,
        )
        assertTrue(
            "Theme MIME type missing: $mimeTypes",
            "application/octet-stream" in mimeTypes || ThemeShareManager.MIME_TYPE in mimeTypes,
        )

        val pm = context.packageManager
        val fileIntent = Intent(Intent.ACTION_VIEW, Uri.parse("file:///sdcard/Download/test.mikubackup"))
            .addCategory(Intent.CATEGORY_DEFAULT)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .setPackage(context.packageName)
        val fileResolved = pm.queryIntentActivities(fileIntent, 0)
        assertTrue(
            "file:// .mikubackup should resolve to FileImportActivity, got ${fileResolved.map { it.activityInfo.name }}",
            fileResolved.any { it.activityInfo.name == "com.mikubox.mihomo.service.FileImportActivity" },
        )

        val contentBackup = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse("content://com.example.provider/backup"), BackupManager.MIME_TYPE)
            .addCategory(Intent.CATEGORY_DEFAULT)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .setPackage(context.packageName)
        assertTrue(
            "content:// backup MIME should resolve to FileImportActivity",
            pm.queryIntentActivities(contentBackup, 0)
                .any { it.activityInfo.name == "com.mikubox.mihomo.service.FileImportActivity" },
        )

        val contentTheme = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse("content://com.example.provider/theme"), ThemeShareManager.MIME_TYPE)
            .addCategory(Intent.CATEGORY_DEFAULT)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .setPackage(context.packageName)
        assertTrue(
            "content:// theme MIME should resolve to FileImportActivity",
            pm.queryIntentActivities(contentTheme, 0)
                .any { it.activityInfo.name == "com.mikubox.mihomo.service.FileImportActivity" },
        )
    }

    @Test
    fun relayIgnoresEmptyAndNonViewIntentsWithoutLaunchingMainActivity() {
        val relayClass = fileImportRelayClass()

        val empty = Robolectric.buildActivity(relayClass).setup().get()
        assertTrue("Relay must finish for empty intent", empty.isFinishing)
        assertNull(
            "Empty intent must not launch MainActivity",
            Shadows.shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity,
        )

        val viewWithoutData = Robolectric.buildActivity(relayClass, Intent(Intent.ACTION_VIEW)).setup().get()
        assertTrue("Relay must finish for ACTION_VIEW without data", viewWithoutData.isFinishing)
        assertNull(
            "ACTION_VIEW without data must not launch MainActivity",
            Shadows.shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity,
        )

        val otherAction = Robolectric.buildActivity(
            relayClass,
            Intent(Intent.ACTION_SEND, Uri.parse("content://com.example.provider/backup.mikubackup")),
        ).setup().get()
        assertTrue("Relay must finish for non-VIEW action", otherAction.isFinishing)
        assertNull(
            "Non-ACTION_VIEW must not launch MainActivity",
            Shadows.shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity,
        )
    }

    @Test
    fun relayForwardsOnlyActionDataAndSafeFlagsWithoutCallerExtras() {
        val relayClass = fileImportRelayClass()
        val uri = Uri.parse("content://com.example.provider/backup.mikubackup")
        val incoming = Intent(Intent.ACTION_VIEW, uri)
            .putExtra("evil_extra", "must-not-forward")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
        val outgoing = launchRelay(relayClass, incoming)

        assertNotNull("Relay must forward valid URI to MainActivity", outgoing)
        assertEquals(Intent.ACTION_VIEW, outgoing!!.action)
        assertEquals(uri, outgoing.data)
        assertEquals(MainActivity::class.java.name, outgoing.component?.className)
        assertTrue(
            "Relay must grant read URI permission",
            outgoing.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0,
        )
        assertTrue(
            "Relay must launch MainActivity in a new task",
            outgoing.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0,
        )
        assertTrue(
            "Relay must reuse a single-top MainActivity",
            outgoing.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0,
        )
        assertTrue(
            "Relay must clear above MainActivity",
            outgoing.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0,
        )
        assertEquals(
            "Only read/new-task/single-top/clear-top flags may be forwarded",
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP,
            outgoing.flags,
        )
        assertFalse(
            "Caller extras must never be forwarded",
            outgoing.hasExtra("evil_extra"),
        )
        assertTrue(
            "No caller extras should be forwarded at all",
            outgoing.extras == null || outgoing.extras?.isEmpty == true,
        )

        val relay = Robolectric.buildActivity(relayClass, incoming).setup().get()
        assertTrue("Relay must finish immediately after forwarding", relay.isFinishing)
    }

    @Test
    fun relayPropagatesClipDataWhenPresentForUriPermissionGrant() {
        val relayClass = fileImportRelayClass()
        val uri = Uri.parse("content://com.example.provider/theme.mikutheme")
        val incoming = Intent(Intent.ACTION_VIEW, uri).apply {
            clipData = android.content.ClipData.newRawUri("theme", uri)
        }
        val outgoing = launchRelay(relayClass, incoming)
        assertNotNull(outgoing)
        assertEquals(uri, outgoing!!.data)
        assertNotNull("ClipData should be carried for grant propagation", outgoing.clipData)
        assertEquals(uri, outgoing.clipData!!.getItemAt(0).uri)
    }

    @Test
    fun mainActivityHandleIncomingFileIntentRoutesBackupsAndThemesToConfirmationOnly() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = controller.get()
        try {
            val handle = MainActivity::class.java
                .getDeclaredMethod("handleIncomingFileIntent", Intent::class.java)
                .apply { isAccessible = true }

            handle.invoke(activity, Intent(Intent.ACTION_VIEW, Uri.parse("file:///tmp/restore.mikubackup")))
            val backupDialog = ShadowDialog.getLatestDialog()
            assertNotNull("Backup ACTION_VIEW must show confirmation dialog", backupDialog)
            assertTrue("Backup confirmation dialog must be showing", backupDialog.isShowing)
            assertTrue(
                "Expected backup import confirmation title, got ${allDialogTexts(backupDialog)}",
                allDialogTexts(backupDialog).contains(activity.getString(com.miku.ray.R.string.backup_import_title)),
            )

            ShadowDialog.reset()
            handle.invoke(activity, Intent(Intent.ACTION_VIEW, Uri.parse("file:///tmp/theme.mikutheme")))
            val themeDialog = ShadowDialog.getLatestDialog()
            assertNotNull("Theme ACTION_VIEW must show confirmation dialog", themeDialog)
            assertTrue("Theme confirmation dialog must be showing", themeDialog.isShowing)
            assertTrue(
                "Expected theme import confirmation title, got ${allDialogTexts(themeDialog)}",
                allDialogTexts(themeDialog).contains(activity.getString(com.miku.ray.R.string.ui_theme_import_title)),
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun fileImportRelayClass(): Class<out Activity> {
        return Class.forName("com.mikubox.mihomo.service.FileImportActivity")
            .asSubclass(Activity::class.java)
    }

    private fun launchRelay(relayClass: Class<out Activity>, intent: Intent): Intent? {
        val relay = Robolectric.buildActivity(relayClass, intent).setup().get()
        assertTrue("Relay must finish immediately", relay.isFinishing)
        return Shadows.shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
    }

    private fun allDialogTexts(dialog: Dialog): List<String> {
        val root = dialog.window?.decorView ?: return emptyList()
        val texts = mutableListOf<String>()
        fun collect(view: View) {
            if (view is TextView && !view.text.isNullOrBlank()) texts.add(view.text.toString())
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) collect(view.getChildAt(i))
            }
        }
        collect(root)
        return texts
    }

}
