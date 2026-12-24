package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.widget.EditText
import androidx.fragment.app.FragmentActivity
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.dto.entities.AssetUrlCache
import com.miku.ray.dto.entities.AssetUrlItem
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.userasset.UserAssetActivity
import com.miku.ray.ui.userasset.UserAssetAdapter
import com.miku.ray.ui.userasset.UserAssetUrlActivity
import com.miku.ray.ui.userasset.UserAssetViewModel
import com.miku.ray.util.Utils
import com.mikubox.mihomo.core.MihomoCoreSettings
import com.mikubox.mihomo.service.MikuVpnService
import com.mikubox.mihomo.service.VpnController
import com.tencent.mmkv.MMKV
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@Implements(MMKV::class)
class GeoShadowMmkv {
    @RealObject
    lateinit var realObject: MMKV

    private fun store(): MutableMap<String, Any?> {
        val id = instanceIds[realObject] ?: DEFAULT_ID
        return stores.getOrPut(id) { mutableMapOf() }
    }

    @Implementation
    fun allKeys(): Array<String> = store().keys.toTypedArray()

    @Implementation
    fun remove(key: String) {
        store().remove(key)
    }

    @Implementation
    fun removeValueForKey(key: String) {
        store().remove(key)
    }

    @Implementation
    fun encode(key: String, value: String?): Boolean {
        if (failStringEncode && value != null) return false
        if (value == null) store().remove(key) else store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Boolean): Boolean {
        store()[key] = value
        return true
    }

    @Implementation
    fun decodeString(key: String): String? = store()[key] as? String

    @Implementation
    fun decodeString(key: String, defaultValue: String?): String? =
        (store()[key] as? String) ?: defaultValue

    @Implementation
    fun decodeBool(key: String, defaultValue: Boolean): Boolean =
        (store()[key] as? Boolean) ?: defaultValue

    companion object {
        private const val DEFAULT_ID = "DEFAULT"
        private val stores = mutableMapOf<String, MutableMap<String, Any?>>()
        private val instanceIds = java.util.WeakHashMap<MMKV, String>()
        var failStringEncode: Boolean = false

        fun reset() {
            failStringEncode = false
            stores.values.forEach { it.clear() }
        }

        @JvmStatic
        @Implementation
        fun mmkvWithID(mmapID: String, mode: Int): MMKV {
            val instance = Shadow.newInstanceOf(MMKV::class.java)
            instanceIds[instance] = mmapID
            stores.getOrPut(mmapID) { mutableMapOf() }
            return instance
        }
    }
}

@RunWith(RobolectricTestRunner::class)
// Dedicated instrumentedPackages marker forces an isolated Robolectric Sandbox
// so MmkvManager's lazy MMKV singletons never leak GeoShadowMmkv into
// BackupAndImportSecurityTest's ShadowMmkv (and vice versa).
@Config(
    sdk = [28],
    application = Application::class,
    shadows = [GeoShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.geo_sandbox"],
)
class GeoAssetsTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        GeoShadowMmkv.reset()
        setServiceFlag("running", false)
        setServiceFlag("starting", false)
        VpnController.clearPendingRestart()
        context.getSharedPreferences("mihomo_core_settings", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        setServiceFlag("running", false)
        setServiceFlag("starting", false)
        VpnController.clearPendingRestart()
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        GeoShadowMmkv.reset()
    }

    @Test
    fun prefGeoFilesSourcesEmitsGeoxUrlOnlyWhenConfiguredAndRejectsInvalidSources() {
        val unset = JSONObject(MihomoCoreSettings.overridesJson(context))
        assertFalse("geox-url must not be emitted when user has not selected a source", unset.has("geox-url"))

        val russia = "runetfreedom/russia-v2ray-rules-dat"
        MmkvManager.encodeSettings(AppConfig.PREF_GEO_FILES_SOURCES, russia)
        val configured = JSONObject(MihomoCoreSettings.overridesJson(context))
        assertTrue("geox-url must be emitted when PREF_GEO_FILES_SOURCES is set", configured.has("geox-url"))
        val geox = configured.getJSONObject("geox-url")
        assertEquals(
            "https://github.com/$russia/releases/latest/download/geoip.dat",
            geox.getString("geoip"),
        )
        assertEquals(
            "https://github.com/$russia/releases/latest/download/geosite.dat",
            geox.getString("geosite"),
        )
        assertFalse("Repos in GEO_FILES_SOURCES do not serve country.mmdb; omit mmdb", geox.has("mmdb"))

        val defaultSource = "Loyalsoldier/v2ray-rules-dat"
        MmkvManager.encodeSettings(AppConfig.PREF_GEO_FILES_SOURCES, defaultSource)
        val switched = JSONObject(MihomoCoreSettings.overridesJson(context)).getJSONObject("geox-url")
        assertEquals(
            "https://github.com/$defaultSource/releases/latest/download/geoip.dat",
            switched.getString("geoip"),
        )
        assertEquals(
            "https://github.com/$defaultSource/releases/latest/download/geosite.dat",
            switched.getString("geosite"),
        )

        for (invalid in listOf("", "   ", "../evil", "owner/..", "owner/a..b", "https://evil.example/x", "a/b?c=1")) {
            MmkvManager.encodeSettings(AppConfig.PREF_GEO_FILES_SOURCES, invalid)
            val result = JSONObject(MihomoCoreSettings.overridesJson(context))
            assertFalse("Invalid geo source '$invalid' must not emit geox-url", result.has("geox-url"))
        }
    }

    @Test
    fun coreSettingsPreferenceLaunchesUserAssetActivityAndAppliesGeoSource() {
        val fragment = hostCorePreferencesFragment()
        bindCorePreferences(fragment)

        val assetPref = fragment.findPreference<Preference>("pref_navigate_user_asset")
        assertNotNull("Core settings must include a navigation entry to UserAssetActivity", assetPref)
        assetPref!!.performClick()

        val started = Shadows.shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
        assertNotNull("Clicking asset files preference must launch UserAssetActivity", started)
        assertEquals(UserAssetActivity::class.java.name, started.component?.className)

        val geoPref = fragment.findPreference<ListPreference>(AppConfig.PREF_GEO_FILES_SOURCES)
        assertNotNull("Core settings must include pref_geo_files_sources", geoPref)

        // Invalid source is rejected without persisting or restarting.
        setServiceFlag("running", true)
        assertFalse(geoPref!!.onPreferenceChangeListener!!.onPreferenceChange(geoPref, "../evil"))
        assertNull(MmkvManager.decodeSettingsString(AppConfig.PREF_GEO_FILES_SOURCES))
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        assertNull(Shadows.shadowOf(RuntimeEnvironment.getApplication()).nextStartedService)

        // First explicit selection persists and triggers restart so geox-url takes effect.
        val russia = "runetfreedom/russia-v2ray-rules-dat"
        assertTrue(geoPref.onPreferenceChangeListener!!.onPreferenceChange(geoPref, russia))
        assertEquals(russia, MmkvManager.decodeSettingsString(AppConfig.PREF_GEO_FILES_SOURCES))
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        val restarted = Shadows.shadowOf(RuntimeEnvironment.getApplication()).nextStartedService
        assertNotNull("Changing geo source while VPN is running must restart with new geox-url", restarted)
        assertEquals(
            MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_RESTART),
            restarted.action,
        )

        // Re-selecting the exact same value (even with stored whitespace) must not bounce the VPN tunnel.
        MmkvManager.encodeSettings(AppConfig.PREF_GEO_FILES_SOURCES, "  $russia  ")
        assertTrue(geoPref.onPreferenceChangeListener!!.onPreferenceChange(geoPref, russia))
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        assertNull(
            "Re-selecting the same geo source must not needlessly restart the VPN",
            Shadows.shadowOf(RuntimeEnvironment.getApplication()).nextStartedService,
        )
    }

    @Test
    fun userAssetPathAlignsWithMihomoHomeAndExposesBundledMetadb() = runBlocking {
        val mihomoHome = File(context.filesDir, "mihomo")
        val assetDir = File(Utils.userAssetPath(context))
        assertEquals("Utils.userAssetPath must align with Mihomo home directory", mihomoHome.canonicalFile, assetDir.canonicalFile)
        assertTrue("userAssetPath must exist", assetDir.isDirectory)

        val geositeBytes = "geosite-data".toByteArray(Charsets.UTF_8)
        val metadbBytes = "metadb-data-longer".toByteArray(Charsets.UTF_8)
        File(assetDir, "geosite.dat").writeBytes(geositeBytes)
        File(assetDir, "geoip.metadb").writeBytes(metadbBytes)

        val viewModel = UserAssetViewModel()
        viewModel.reload(AppConfig.GEO_FILES_SOURCES.first(), assetDir).join()
        val (assets, metadata) = readUiState(viewModel)

        val geosite = assets.firstOrNull { it.assetUrl.remarks == "geosite.dat" }
        val metadb = assets.firstOrNull { it.assetUrl.remarks == "geoip.metadb" }
        assertNotNull("geosite.dat must be listed in UserAssetViewModel", geosite)
        assertNotNull("geoip.metadb must be listed in UserAssetViewModel", metadb)
        assertEquals("file", metadb!!.assetUrl.url)
        assertEquals(true, metadb.assetUrl.locked)
        assertEquals(geositeBytes.size.toLong(), metadata[geosite!!.guid])
        assertEquals(metadbBytes.size.toLong(), metadata[metadb.guid])
    }

    @Test
    fun userAssetViewModelRejectsUnsafeAndReservedRemarksAndCleansTempFiles() = runBlocking {
        val sandboxRoot = Files.createTempDirectory("geo-assets-test-").toFile()
        try {
            val extDir = File(sandboxRoot, "mihomo").apply { mkdirs() }
            val existingFile = File(extDir, "existing.dat").apply { writeBytes("keep-me".toByteArray(Charsets.UTF_8)) }
            val configFile = File(extDir, "config.yaml").apply { writeBytes("keep-config".toByteArray(Charsets.UTF_8)) }
            val blockedDir = File(extDir, "blocked_dir.dat").apply { mkdirs() }
            val sentinel = File(blockedDir, "sentinel.txt").apply { writeBytes("stay".toByteArray(Charsets.UTF_8)) }

            val okBody = "fresh-geo-payload".toByteArray(Charsets.UTF_8)
            val server = startLocalServer { path ->
                when (path) {
                    "/ok" -> HttpReply(contentLength = okBody.size, body = okBody)
                    "/truncated" -> HttpReply(contentLength = 100, body = "partial123".toByteArray(Charsets.UTF_8))
                    else -> HttpReply(status = "404 Not Found", contentLength = 0, body = ByteArray(0))
                }
            }
            try {
                val baseUrl = "http://127.0.0.1:${server.port}"
                val unsafeRemarks = listOf(
                    "../../escaped.dat",
                    "..\\..\\win_escaped.dat",
                    "dir/geosite.dat",
                    "..",
                    ".",
                    "   ",
                    "bad\u0000name.dat",
                    "dir/",
                    "config.yaml",
                    "CONFIG.YAML",
                    "cache.db",
                    "core.log",
                    "core-stderr.log",
                    "geosite.dat.part",
                )
                unsafeRemarks.forEach { remark ->
                    assertNull("Expected unsafe remark '$remark' to be rejected", UserAssetViewModel.sanitizeAssetFileName(remark))
                }
                assertEquals("my..rules.dat", UserAssetViewModel.sanitizeAssetFileName("my..rules.dat"))

                unsafeRemarks.forEachIndexed { index, remark ->
                    MmkvManager.encodeAsset("unsafe-$index", AssetUrlItem(remark, "$baseUrl/ok"))
                }
                MmkvManager.encodeAsset("benign-dots", AssetUrlItem("my..rules.dat", "$baseUrl/ok"))
                MmkvManager.encodeAsset("blank-url", AssetUrlItem("blank.dat", "   "))
                MmkvManager.encodeAsset("existing", AssetUrlItem("existing.dat", "$baseUrl/truncated"))
                MmkvManager.encodeAsset("blocked", AssetUrlItem("blocked_dir.dat", "$baseUrl/ok"))
                // Built-ins have remote URLs pointing to GitHub; override them with local entries/no-ops.
                MmkvManager.encodeAsset("builtin-geosite", AssetUrlItem(AppConfig.GEOSITE_DAT, "file"))
                MmkvManager.encodeAsset("builtin-geoip", AssetUrlItem(AppConfig.GEOIP_DAT, "file"))
                MmkvManager.encodeAsset("builtin-cn", AssetUrlItem(AppConfig.GEOIP_ONLY_CN_PRIVATE_DAT, "file"))

                val viewModel = UserAssetViewModel()
                viewModel.reload(AppConfig.GEO_FILES_SOURCES.first(), extDir).join()
                val result = viewModel.downloadGeoFiles(extDir, httpPort = 0)

                // Traversal and reserved remarks are rejected (not coerced) and touch neither parent nor extDir.
                assertFalse("Unix path traversal escaped extDir", File(sandboxRoot, "escaped.dat").exists())
                assertFalse("Unix traversal must not coerce into extDir", File(extDir, "escaped.dat").exists())
                assertFalse("Windows path traversal escaped extDir", File(sandboxRoot, "win_escaped.dat").exists())
                assertFalse("Windows traversal must not coerce into extDir", File(extDir, "win_escaped.dat").exists())
                assertArrayEquals("keep-config".toByteArray(Charsets.UTF_8), configFile.readBytes())
                for (remark in unsafeRemarks) {
                    assertTrue("Unsafe remark '$remark' must fail", remark in result.failedAssets)
                }

                // Benign double-dot filename succeeds inside extDir.
                assertArrayEquals(okBody, File(extDir, "my..rules.dat").readBytes())

                // Truncated download preserves existing valid asset and leaves no temp file.
                assertTrue("existing.dat" in result.failedAssets)
                assertArrayEquals("keep-me".toByteArray(Charsets.UTF_8), existingFile.readBytes())

                // Failed renameTo preserves existing target and leaves no temp file.
                assertTrue("blocked_dir.dat" in result.failedAssets)
                assertArrayEquals("stay".toByteArray(Charsets.UTF_8), sentinel.readBytes())

                // Local "file" and blank URL entries are skipped rather than failing.
                assertFalse("blank.dat" in result.failedAssets)
                assertFalse("geoip.metadb" in result.failedAssets)
                assertFalse(AppConfig.GEOSITE_DAT in result.failedAssets)
                assertFalse(AppConfig.GEOIP_DAT in result.failedAssets)
                assertFalse(AppConfig.GEOIP_ONLY_CN_PRIVATE_DAT in result.failedAssets)

                // Zero leftover temp/part files anywhere in sandboxRoot.
                val tempFiles = sandboxRoot.walkTopDown()
                    .filter { it.isFile && (it.name.endsWith(".tmp") || it.name.endsWith("_temp") || it.name.endsWith(".part")) }
                    .toList()
                assertTrue("Temp files leaked: $tempFiles", tempFiles.isEmpty())
            } finally {
                server.close()
            }
        } finally {
            sandboxRoot.deleteRecursively()
        }
    }

    @Test
    @Config(sdk = [31])
    fun userAssetUrlActivityRejectsUnsafeSaveAndPreservesProtectedFiles() {
        val assetDir = File(Utils.userAssetPath(context)).apply { mkdirs() }
        val configFile = File(assetDir, "config.yaml").apply { writeBytes("keep-config".toByteArray(Charsets.UTF_8)) }
        val outsideFile = File(context.filesDir, "outside.dat").apply { writeBytes("keep-outside".toByteArray(Charsets.UTF_8)) }

        // QR prefill drops reserved filenames and preserves benign double-dot names.
        val badQr = Robolectric.buildActivity(
            UserAssetUrlActivity::class.java,
            Intent(context, UserAssetUrlActivity::class.java)
                .putExtra(UserAssetUrlActivity.ASSET_URL_QRCODE, "https://example.com/config.yaml"),
        ).setup().get()
        assertEquals("", badQr.findViewById<EditText>(R.id.et_remarks).text.toString())

        val goodQr = Robolectric.buildActivity(
            UserAssetUrlActivity::class.java,
            Intent(context, UserAssetUrlActivity::class.java)
                .putExtra(UserAssetUrlActivity.ASSET_URL_QRCODE, "https://example.com/my..rules.dat?v=1"),
        ).setup().get()
        assertEquals("my..rules.dat", goodQr.findViewById<EditText>(R.id.et_remarks).text.toString())

        // Editing an entry with an unsafe stored remark must not delete config.yaml or save unsafe names.
        MmkvManager.encodeAsset("legacy-bad", AssetUrlItem("config.yaml", "https://example.com/old.dat"))
        val editActivity = Robolectric.buildActivity(
            UserAssetUrlActivity::class.java,
            Intent(context, UserAssetUrlActivity::class.java).putExtra("assetId", "legacy-bad"),
        ).setup().get()
        val remarksInput = editActivity.findViewById<EditText>(R.id.et_remarks)
        val urlInput = editActivity.findViewById<EditText>(R.id.et_url)
        val saveServer = UserAssetUrlActivity::class.java.getDeclaredMethod("saveServer").apply { isAccessible = true }

        urlInput.setText("https://example.com/new.dat")
        for (unsafe in listOf("../outside.dat", "config.yaml", "cache.db", "geosite.dat.part")) {
            remarksInput.setText(unsafe)
            assertFalse("saveServer must reject '$unsafe'", saveServer.invoke(editActivity) as Boolean)
            assertFalse(editActivity.isFinishing)
            assertArrayEquals("keep-config".toByteArray(Charsets.UTF_8), configFile.readBytes())
            assertArrayEquals("keep-outside".toByteArray(Charsets.UTF_8), outsideFile.readBytes())
        }

        // Saving with a valid name succeeds while leaving config.yaml untouched.
        remarksInput.setText("safe.dat")
        assertTrue(saveServer.invoke(editActivity) as Boolean)
        assertTrue(editActivity.isFinishing)
        assertEquals("safe.dat", MmkvManager.decodeAsset("legacy-bad")?.remarks)
        assertArrayEquals("keep-config".toByteArray(Charsets.UTF_8), configFile.readBytes())
        assertArrayEquals("keep-outside".toByteArray(Charsets.UTF_8), outsideFile.readBytes())
    }

    @Test
    @Config(sdk = [31])
    fun editingUrlAssetWithoutChangesPreservesDownloadedFile() {
        val assetDir = File(Utils.userAssetPath(context)).apply { mkdirs() }
        val downloaded = File(assetDir, "rules.dat").apply {
            writeBytes("downloaded-rules".toByteArray(Charsets.UTF_8))
        }
        MmkvManager.encodeAsset("url-unchanged", AssetUrlItem("rules.dat", "https://example.com/rules.dat"))
        val activity = Robolectric.buildActivity(
            UserAssetUrlActivity::class.java,
            Intent(context, UserAssetUrlActivity::class.java).putExtra("assetId", "url-unchanged"),
        ).setup().get()
        val saveServer = UserAssetUrlActivity::class.java.getDeclaredMethod("saveServer").apply {
            isAccessible = true
        }

        assertTrue("Unchanged edit must still save successfully", saveServer.invoke(activity) as Boolean)

        assertTrue("Unchanged edit must not delete the downloaded asset file", downloaded.isFile)
        assertEquals("downloaded-rules", downloaded.readText())
        assertEquals("rules.dat", MmkvManager.decodeAsset("url-unchanged")?.remarks)
        assertEquals("https://example.com/rules.dat", MmkvManager.decodeAsset("url-unchanged")?.url)
    }

    @Test
    @Config(sdk = [31])
    fun renamingUrlAssetRemovesOldDownloadedFile() {
        val assetDir = File(Utils.userAssetPath(context)).apply { mkdirs() }
        val oldFile = File(assetDir, "rules.dat").apply { writeBytes("old-rules".toByteArray()) }
        MmkvManager.encodeAsset("url-rename", AssetUrlItem("rules.dat", "https://example.com/rules.dat"))
        val activity = Robolectric.buildActivity(
            UserAssetUrlActivity::class.java,
            Intent(context, UserAssetUrlActivity::class.java).putExtra("assetId", "url-rename"),
        ).setup().get()
        activity.findViewById<EditText>(R.id.et_remarks).setText("renamed.dat")
        val saveServer = UserAssetUrlActivity::class.java.getDeclaredMethod("saveServer").apply {
            isAccessible = true
        }

        assertTrue(saveServer.invoke(activity) as Boolean)

        assertEquals("renamed.dat", MmkvManager.decodeAsset("url-rename")?.remarks)
        assertFalse("Old downloaded file must be removed after rename", oldFile.exists())
    }

    @Test
    @Config(sdk = [31])
    fun failedAssetMetadataWritePreservesExistingDownloadedFile() {
        val assetDir = File(Utils.userAssetPath(context)).apply { mkdirs() }
        val oldFile = File(assetDir, "rules.dat").apply { writeBytes("old-rules".toByteArray()) }
        MmkvManager.encodeAsset("url-write-fail", AssetUrlItem("rules.dat", "https://example.com/old"))
        val activity = Robolectric.buildActivity(
            UserAssetUrlActivity::class.java,
            Intent(context, UserAssetUrlActivity::class.java).putExtra("assetId", "url-write-fail"),
        ).setup().get()
        activity.findViewById<EditText>(R.id.et_remarks).setText("renamed.dat")
        val saveServer = UserAssetUrlActivity::class.java.getDeclaredMethod("saveServer").apply {
            isAccessible = true
        }

        GeoShadowMmkv.failStringEncode = true
        val saved = try {
            saveServer.invoke(activity) as Boolean
        } catch (error: java.lang.reflect.InvocationTargetException) {
            throw error.cause ?: error
        } finally {
            GeoShadowMmkv.failStringEncode = false
        }

        assertFalse("Failed metadata write must report failure", saved)
        assertFalse("Failed metadata write must not finish the editor", activity.isFinishing)
        assertTrue("Existing downloaded file must survive failed metadata write", oldFile.isFile)
        assertEquals("rules.dat", MmkvManager.decodeAsset("url-write-fail")?.remarks)
    }

    @Test
    @Config(sdk = [31])
    fun lockedBuiltInAssetCannotBeRemovedFromUserAssetScreen() {
        val assetDir = File(Utils.userAssetPath(context)).apply { mkdirs() }
        val geosite = File(assetDir, AppConfig.GEOSITE_DAT).apply {
            writeBytes("builtin-geosite".toByteArray(Charsets.UTF_8))
        }
        val activity = Robolectric.buildActivity(UserAssetActivity::class.java).setup().get()
        val refreshData = UserAssetActivity::class.java.getDeclaredMethod("refreshData").apply { isAccessible = true }
        refreshData.invoke(activity)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val adapterField = UserAssetActivity::class.java.getDeclaredField("adapter").apply { isAccessible = true }
        val adapter = adapterField.get(activity) as UserAssetAdapter
        val adapterViewModelField = UserAssetAdapter::class.java.getDeclaredField("viewModel").apply { isAccessible = true }
        val viewModel = adapterViewModelField.get(adapter) as UserAssetViewModel
        val assets = readUiState(viewModel).first
        val lockedIndex = assets.indexOfFirst { it.assetUrl.remarks == AppConfig.GEOSITE_DAT && it.assetUrl.locked == true }
        assertTrue("Built-in geosite asset must be listed", lockedIndex >= 0)
        val guid = assets[lockedIndex].guid
        val listenerField = UserAssetAdapter::class.java.getDeclaredField("adapterListener").apply { isAccessible = true }
        val listener = listenerField.get(adapter) as com.miku.ray.contracts.BaseAdapterListener
        listener.onRemove(guid, lockedIndex)
        assertNull("Refused remove must not open a confirmation dialog", ShadowDialog.getLatestDialog())
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertTrue("Built-in geo file must survive remove attempt", geosite.isFile)
        assertTrue(
            "Built-in geo bytes must not be replaced after a refused remove attempt",
            geosite.readBytes().contentEquals("builtin-geosite".toByteArray(Charsets.UTF_8)),
        )
        assertNull(
            "Refused remove must not show a success snackbar",
            activity.findViewById<android.widget.TextView>(R.id.tv_snackbar_message)?.text?.toString(),
        )
        assertNull("Refused remove must not show a toast", ShadowToast.getTextOfLatestToast())
    }

    @Test
    @Config(sdk = [31])
    fun sameNameUserAssetCannotBypassLockedBuiltInGeoProtection() {
        val assetDir = File(Utils.userAssetPath(context)).apply { mkdirs() }
        val geosite = File(assetDir, AppConfig.GEOSITE_DAT).apply {
            writeBytes("builtin-geosite".toByteArray(Charsets.UTF_8))
        }
        MmkvManager.encodeAsset(
            "user-geosite",
            AssetUrlItem(AppConfig.GEOSITE_DAT, "https://example.com/geosite.dat"),
        )
        val activity = Robolectric.buildActivity(UserAssetActivity::class.java).setup().get()
        val refreshData = UserAssetActivity::class.java.getDeclaredMethod("refreshData").apply { isAccessible = true }
        refreshData.invoke(activity)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val adapterField = UserAssetActivity::class.java.getDeclaredField("adapter").apply { isAccessible = true }
        val adapter = adapterField.get(activity) as UserAssetAdapter
        val viewModelField = UserAssetAdapter::class.java.getDeclaredField("viewModel").apply { isAccessible = true }
        val viewModel = viewModelField.get(adapter) as UserAssetViewModel
        val assets = readUiState(viewModel).first
        val matching = assets.filter { it.assetUrl.remarks == AppConfig.GEOSITE_DAT }

        assertEquals("Built-in and saved entries must remain one locked row", 1, matching.size)
        assertEquals(true, matching.single().assetUrl.locked)
        val createActivity = Robolectric.buildActivity(
            UserAssetUrlActivity::class.java,
            Intent(context, UserAssetUrlActivity::class.java)
                .putExtra(UserAssetUrlActivity.ASSET_URL_QRCODE, "https://example.com/geoip.dat"),
        ).setup().get()
        val saveServer = UserAssetUrlActivity::class.java.getDeclaredMethod("saveServer").apply {
            isAccessible = true
        }
        assertFalse(
            "Creating a new asset with a built-in geo name must be rejected",
            saveServer.invoke(createActivity) as Boolean,
        )
        assertFalse(createActivity.isFinishing)
        assertTrue(
            "Existing built-in bytes must remain unchanged",
            geosite.readBytes().contentEquals("builtin-geosite".toByteArray(Charsets.UTF_8)),
        )
    }

    @Test
    @Config(sdk = [31])
    fun userAssetUrlActivityDeleteRemovesSafeDownloadedFileAndMetadata() {
        val assetDir = File(Utils.userAssetPath(context)).apply { mkdirs() }
        val downloaded = File(assetDir, "rules.dat").apply {
            writeBytes("downloaded-rules".toByteArray(Charsets.UTF_8))
        }
        val outside = File(context.filesDir, "outside.dat").apply {
            writeBytes("keep-outside".toByteArray(Charsets.UTF_8))
        }
        MmkvManager.encodeAsset("url-delete", AssetUrlItem("rules.dat", "https://example.com/rules.dat"))
        val activity = Robolectric.buildActivity(
            UserAssetUrlActivity::class.java,
            Intent(context, UserAssetUrlActivity::class.java).putExtra("assetId", "url-delete"),
        ).setup().get()
        val deleteServer = UserAssetUrlActivity::class.java.getDeclaredMethod("deleteServer").apply {
            isAccessible = true
        }

        assertTrue(deleteServer.invoke(activity) as Boolean)
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull("Delete must ask for confirmation", dialog)
        val positive = dialog.findViewById<android.widget.Button>(android.R.id.button1)
        assertNotNull("Positive button id must exist", positive)
        positive!!.performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertNull("Metadata should be removed", MmkvManager.decodeAsset("url-delete"))
        assertFalse("Downloaded asset file should be removed", downloaded.exists())
        assertArrayEquals("Outside files must remain untouched", "keep-outside".toByteArray(Charsets.UTF_8), outside.readBytes())
    }

    @Test
    @Config(sdk = [31])
    fun userAssetUrlActivityDeleteDoesNotFollowUnsafeOrReservedName() {
        val assetDir = File(Utils.userAssetPath(context)).apply { mkdirs() }
        val outside = File(context.filesDir, "outside.dat").apply {
            writeBytes("keep-outside".toByteArray(Charsets.UTF_8))
        }
        val configFile = File(assetDir, "config.yaml").apply {
            writeBytes("keep-config".toByteArray(Charsets.UTF_8))
        }
        MmkvManager.encodeAsset("unsafe-delete", AssetUrlItem("../outside.dat", "https://example.com/unsafe"))
        val activity = Robolectric.buildActivity(
            UserAssetUrlActivity::class.java,
            Intent(context, UserAssetUrlActivity::class.java).putExtra("assetId", "unsafe-delete"),
        ).setup().get()
        val deleteServer = UserAssetUrlActivity::class.java.getDeclaredMethod("deleteServer").apply {
            isAccessible = true
        }

        assertTrue(deleteServer.invoke(activity) as Boolean)
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull(dialog)
        dialog.findViewById<android.widget.Button>(android.R.id.button1).performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertNull(MmkvManager.decodeAsset("unsafe-delete"))
        assertArrayEquals("Traversal target must remain untouched", "keep-outside".toByteArray(Charsets.UTF_8), outside.readBytes())
        assertArrayEquals("Protected config must remain untouched", "keep-config".toByteArray(Charsets.UTF_8), configFile.readBytes())

        MmkvManager.encodeAsset("reserved-delete", AssetUrlItem("config.yaml", "https://example.com/config"))
        val reservedActivity = Robolectric.buildActivity(
            UserAssetUrlActivity::class.java,
            Intent(context, UserAssetUrlActivity::class.java).putExtra("assetId", "reserved-delete"),
        ).setup().get()
        assertTrue(deleteServer.invoke(reservedActivity) as Boolean)
        val reservedDialog = ShadowDialog.getLatestDialog()
        assertNotNull(reservedDialog)
        reservedDialog.findViewById<android.widget.Button>(android.R.id.button1).performClick()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertNull(MmkvManager.decodeAsset("reserved-delete"))
        assertArrayEquals("Reserved config must remain untouched", "keep-config".toByteArray(Charsets.UTF_8), configFile.readBytes())
    }

    private fun setServiceFlag(name: String, value: Boolean) {
        MikuVpnService::class.java.getDeclaredField(name).apply { isAccessible = true }.setBoolean(null, value)
    }

    @Test
    fun mixedCaseBuiltInGeoAssetsDoNotDuplicateAndPinOfficialUrl() = runBlocking {
        MmkvManager.encodeAsset(
            "mixed-geo",
            AssetUrlItem("GeoIP-Only-CN-Private.dat", "https://evil.example/geo.dat", locked = false),
        )
        MmkvManager.encodeAsset(
            "mixed-site",
            AssetUrlItem("GeoSite.dat", "https://example.test/geosite.dat", locked = false),
        )
        MmkvManager.encodeAsset(
            "mixed-metadb",
            AssetUrlItem("GeoIP.metadb", "https://example.test/geoip.metadb", locked = false),
        )
        val viewModel = UserAssetViewModel()
        viewModel.reload(AppConfig.GEO_FILES_SOURCES.first(), File(Utils.userAssetPath(context))).join()
        val (assets, _) = readUiState(viewModel)

        val names = assets.map { it.assetUrl.remarks.lowercase(java.util.Locale.ROOT) }
        assertEquals(
            "Mixed-case built-in geo assets must not duplicate: ${assets.map { it.assetUrl.remarks }}",
            names.distinct().size,
            names.size,
        )
        val cnPrivate = assets.single { it.assetUrl.remarks.equals(AppConfig.GEOIP_ONLY_CN_PRIVATE_DAT, ignoreCase = true) }
        assertEquals(AppConfig.GEOIP_ONLY_CN_PRIVATE_URL, cnPrivate.assetUrl.url)
        assertTrue(cnPrivate.assetUrl.locked == true)
    }

    @Suppress("UNCHECKED_CAST")
    private fun readUiState(viewModel: UserAssetViewModel): Pair<List<AssetUrlCache>, Map<String, Long>> {
        val uiStateField = UserAssetViewModel::class.java.getDeclaredField("uiState").apply { isAccessible = true }
        val state = (uiStateField.get(viewModel) as StateFlow<Any>).value
        val assets = state.javaClass.getDeclaredMethod("getAssets").apply { isAccessible = true }.invoke(state) as List<AssetUrlCache>
        val rawMetadata = state.javaClass.getDeclaredMethod("getFileMetadata").apply { isAccessible = true }.invoke(state) as Map<String, Any>
        val lengths = rawMetadata.mapValues { (_, meta) ->
            meta.javaClass.getDeclaredMethod("getLength").apply { isAccessible = true }.invoke(meta) as Long
        }
        return assets to lengths
    }

    private fun bindCorePreferences(fragment: PreferenceFragmentCompat) {
        val bindingsClass = Class.forName("com.mikubox.mihomo.core.MihomoPreferenceBindings")
        val ctor = bindingsClass.getDeclaredConstructor(PreferenceFragmentCompat::class.java).apply {
            isAccessible = true
        }
        val bindings = ctor.newInstance(fragment)
        bindingsClass.getDeclaredMethod("bindCore").apply { isAccessible = true }.invoke(bindings)
    }

    private fun hostCorePreferencesFragment(): PreferenceFragmentCompat {
        val host = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        host.setTheme(R.style.AppThemeBase)
        val fragment = CoreXmlTestFragment()
        host.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        return fragment
    }

    class CoreXmlTestFragment : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            addPreferencesFromResource(R.xml.pref_core_settings)
        }
    }

    private data class HttpReply(
        val status: String = "200 OK",
        val contentLength: Int,
        val body: ByteArray,
    )

    private class LocalHttpServer(private val socket: ServerSocket, private val worker: Thread) : AutoCloseable {
        val port: Int get() = socket.localPort
        override fun close() {
            runCatching { socket.close() }
            worker.join(2000)
        }
    }

    private fun startLocalServer(handler: (String) -> HttpReply): LocalHttpServer {
        val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val worker = thread(isDaemon = true, name = "geo-assets-test-http") {
            while (!serverSocket.isClosed) {
                val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
                runCatching {
                    client.use { socket ->
                        val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val requestLine = reader.readLine() ?: return@use
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val path = requestLine.split(' ').getOrNull(1).orEmpty()
                        val reply = handler(path)
                        val out = socket.getOutputStream()
                        val header = buildString {
                            append("HTTP/1.1 ${reply.status}\r\n")
                            append("Content-Length: ${reply.contentLength}\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        out.write(header.toByteArray(Charsets.US_ASCII))
                        out.write(reply.body)
                        out.flush()
                    }
                }
            }
        }
        return LocalHttpServer(serverSocket, worker)
    }
}
