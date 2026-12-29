package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.util.Base64
import com.miku.ray.AppConfig
import com.miku.ray.MikuProfiles
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.backup.BackupManager
import com.miku.ray.util.CustomFontManager
import com.miku.ray.util.ThemeShareManager
import com.mikubox.mihomo.core.BackupManager as CoreBackupManager
import com.mikubox.mihomo.core.MikuRayBridgeContext
import com.mikubox.mihomo.core.MikuRayProfiles
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.tencent.mmkv.MMKV
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.WeakHashMap

private const val SAFETY_TEST_AUTHORITY = "com.mikubox.mihomo.test.backup_theme_safety"

private fun safetyUri(path: String): Uri = Uri.parse("content://$SAFETY_TEST_AUTHORITY$path")

@Implements(MMKV::class)
class SafetyShadowMmkv {
    @RealObject
    lateinit var realObject: MMKV

    private fun store(): MutableMap<String, Any?> {
        val id = instanceIds[realObject] ?: DEFAULT_ID
        return stores.getOrPut(id) { mutableMapOf() }
    }

    @Implementation
    fun allKeys(): Array<String> = store().keys.toTypedArray()

    @Implementation
    fun containsKey(key: String): Boolean = store().containsKey(key)

    @Implementation
    fun removeValueForKey(key: String) {
        store().remove(key)
    }

    @Implementation
    fun removeValuesForKeys(keys: Array<String>) {
        keys.forEach { store().remove(it) }
    }

    @Implementation
    fun clearAll() {
        store().clear()
    }

    @Implementation
    fun encode(key: String, value: String?): Boolean {
        if (value == null) store().remove(key) else store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Boolean): Boolean {
        store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Int): Boolean {
        store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Long): Boolean {
        store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Float): Boolean {
        store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Set<String>?): Boolean {
        if (value == null) store().remove(key) else store()[key] = value.toMutableSet()
        return true
    }

    @Implementation
    fun decodeString(key: String): String? = store()[key] as? String

    @Implementation
    fun decodeString(key: String, defaultValue: String?): String? =
        (store()[key] as? String) ?: defaultValue

    @Implementation
    fun decodeBool(key: String): Boolean = (store()[key] as? Boolean) ?: false

    @Implementation
    fun decodeBool(key: String, defaultValue: Boolean): Boolean =
        (store()[key] as? Boolean) ?: defaultValue

    @Implementation
    fun decodeInt(key: String): Int = (store()[key] as? Int) ?: 0

    @Implementation
    fun decodeInt(key: String, defaultValue: Int): Int = (store()[key] as? Int) ?: defaultValue

    @Implementation
    fun decodeLong(key: String): Long = (store()[key] as? Long) ?: 0L

    @Implementation
    fun decodeLong(key: String, defaultValue: Long): Long = (store()[key] as? Long) ?: defaultValue

    @Implementation
    fun decodeFloat(key: String): Float = (store()[key] as? Float) ?: 0f

    @Implementation
    fun decodeFloat(key: String, defaultValue: Float): Float = (store()[key] as? Float) ?: defaultValue

    @Implementation
    @Suppress("UNCHECKED_CAST")
    fun decodeStringSet(key: String): Set<String>? = (store()[key] as? Set<String>)?.toMutableSet()

    @Implementation
    @Suppress("UNCHECKED_CAST")
    fun decodeStringSet(key: String, defaultValue: Set<String>?): Set<String>? =
        (store()[key] as? Set<String>)?.toMutableSet() ?: defaultValue

    companion object {
        private const val DEFAULT_ID = "DEFAULT"
        private val stores = mutableMapOf<String, MutableMap<String, Any?>>()
        private val instanceIds = WeakHashMap<MMKV, String>()
        private val snapshots = mutableMapOf<String, Map<String, Map<String, Any?>>>()

        var restoreReturnCount = 1L
        val nextRestoreSettings = mutableMapOf<String, Any?>()

        fun reset() {
            stores.values.forEach { it.clear() }
            snapshots.clear()
            nextRestoreSettings.clear()
            restoreReturnCount = 1L
        }

        private fun deepCopyStores(): Map<String, Map<String, Any?>> =
            stores.mapValues { (_, map) ->
                map.mapValues { (_, v) ->
                    if (v is Set<*>) v.toMutableSet() else v
                }.toMap()
            }

        @JvmStatic
        @Implementation
        fun mmkvWithID(mmapID: String, mode: Int): MMKV {
            val instance = Shadow.newInstanceOf(MMKV::class.java)
            instanceIds[instance] = mmapID
            stores.getOrPut(mmapID) { mutableMapOf() }
            return instance
        }

        @JvmStatic
        @Implementation
        fun backupAllToDirectory(dstDir: String): Long {
            val dir = File(dstDir).apply { mkdirs() }
            snapshots[dir.canonicalPath] = deepCopyStores()
            File(dir, "snapshot.mmkv").writeBytes("snap".toByteArray(Charsets.UTF_8))
            return stores.size.coerceAtLeast(1).toLong()
        }

        @JvmStatic
        @Implementation
        fun restoreAllFromDirectory(srcDir: String): Long {
            val dir = File(srcDir)
            val snap = snapshots[dir.canonicalPath]
            if (snap != null) {
                stores.values.forEach { it.clear() }
                snap.forEach { (id, entries) ->
                    val target = stores.getOrPut(id) { mutableMapOf() }
                    entries.forEach { (k, v) ->
                        target[k] = if (v is Set<*>) v.toMutableSet() else v
                    }
                }
                return snap.size.coerceAtLeast(1).toLong()
            }
            if (restoreReturnCount > 0L) {
                val settingStore = stores.getOrPut("SETTING") { mutableMapOf() }
                settingStore.clear()
                settingStore.putAll(nextRestoreSettings)
            }
            return restoreReturnCount
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28],
    application = Application::class,
    shadows = [SafetyShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.backup_theme_safety_sandbox"],
)
class BackupAndThemeSafetyTest {
    private lateinit var context: Context
    private lateinit var tempDir: File
    private var previousProfilesImpl: MikuProfiles.Impl? = null
    private var previousBridgeContext: Context? = null

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        previousProfilesImpl = readField(MikuProfiles, "impl") as MikuProfiles.Impl?
        previousBridgeContext = readField(MikuRayBridgeContext, "application") as Context?
        SafetyShadowMmkv.reset()
        tempDir = File(context.cacheDir, "safety_test_${System.nanoTime()}").apply { mkdirs() }
        listOf("banners", "sounds", "custom_font").forEach { dir ->
            File(context.filesDir, dir).deleteRecursively()
        }
        resetCustomFontManagerState()
    }

    @After
    fun tearDown() {
        resetCustomFontManagerState()
        listOf("banners", "sounds", "custom_font").forEach { dir ->
            File(context.filesDir, dir).deleteRecursively()
        }
        tempDir.deleteRecursively()
        SafetyShadowMmkv.reset()
        writeField(MikuProfiles, "impl", previousProfilesImpl)
        writeField(MikuRayBridgeContext, "application", previousBridgeContext)
    }

    private fun installNativeProfileBridge() {
        MikuRayBridgeContext.attach(context)
        MikuProfiles.install(MikuRayProfiles)
    }

    private fun resetCustomFontManagerState() {
        CustomFontManager.restoreGlobalOverride()
        writeField(CustomFontManager, "cachedTypeface", null)
        writeField(CustomFontManager, "cachedPath", null)
    }

    private fun readField(target: Any, name: String): Any? {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            try {
                return cls.getDeclaredField(name).apply { isAccessible = true }.get(target)
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            }
        }
        throw NoSuchFieldException("Field '$name' not found")
    }

    private fun writeField(target: Any, name: String, value: Any?) {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            try {
                cls.getDeclaredField(name).apply { isAccessible = true }.set(target, value)
                return
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            }
        }
        throw NoSuchFieldException("Field '$name' not found")
    }

    @Suppress("UNCHECKED_CAST")
    private fun systemFontMap(): Map<String, Typeface>? {
        return runCatching {
            val field = Typeface::class.java.getDeclaredField("sSystemFontMap")
            field.isAccessible = true
            field.get(null) as? Map<String, Typeface>
        }.getOrNull()
    }

    private fun registerTheme(path: String, doc: JSONObject): Uri {
        val uri = safetyUri(path)
        val payload = doc.toString().toByteArray(Charsets.UTF_8)
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            ByteArrayInputStream(payload)
        }
        return uri
    }

    private fun registerBackup(path: String, doc: JSONObject): Uri {
        val uri = safetyUri(path)
        val payload = doc.toString().toByteArray(Charsets.UTF_8)
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            ByteArrayInputStream(payload)
        }
        return uri
    }

    @Test
    fun coreBackupImportClearsOmittedStores() {
        val overrides = context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE)
        val traffic = context.getSharedPreferences("mihomo_traffic", Context.MODE_PRIVATE)
        val routingChoices = context.getSharedPreferences("mihomo_routing_choices", Context.MODE_PRIVATE)
        val profiles = context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE)

        overrides.edit().putString("dns_hijack", "any:53").putString("extra.hosts", """{"old.test":"1.2.3.4"}""").commit()
        traffic.edit().putLong("old-profile.upload", 999L).putLong("old-profile.download", 888L).commit()
        routingChoices.edit().putString("exit:old-profile", "DIRECT").commit()
        profiles.edit().putString(
            "profiles",
            JSONArray().put(
                JSONObject()
                    .put("id", "old-profile")
                    .put("name", "Old")
                    .put("config", "rules:\n  - MATCH,DIRECT"),
            ).toString(),
        ).commit()

        val partialBackup = JSONObject()
            .put("version", 1)
            .put(
                "stores",
                JSONObject().put(
                    "mihomo_profiles",
                    JSONObject().put(
                        "profiles",
                        JSONObject()
                            .put("t", "s")
                            .put(
                                "v",
                                JSONArray().put(
                                    JSONObject()
                                        .put("id", "restored-profile")
                                        .put("name", "Restored")
                                        .put("config", "rules:\n  - MATCH,DIRECT"),
                                ).toString(),
                            ),
                    ),
                ),
            )
            .toString()

        CoreBackupManager.import(context, partialBackup)

        assertEquals(listOf("restored-profile"), MihomoProfileStore.profiles(context).map { it.id })
        assertTrue("Omitted miku_core_overrides must be cleared, found ${overrides.all}", overrides.all.isEmpty())
        assertTrue("Omitted mihomo_traffic must be cleared, found ${traffic.all}", traffic.all.isEmpty())
        assertTrue(
            "Omitted mihomo_routing_choices must be cleared, found ${routingChoices.all}",
            routingChoices.all.isEmpty(),
        )
    }

    @Test
    fun coreBackupImportRollsBackEarlierStoresWhenLaterCommitFails() {
        val profiles = context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE)
        val appSettings = context.getSharedPreferences("miku_app_settings", Context.MODE_PRIVATE)
        val traffic = context.getSharedPreferences("mihomo_traffic", Context.MODE_PRIVATE)

        profiles.edit().putString(
            "profiles",
            JSONArray().put(
                JSONObject()
                    .put("id", "original-profile")
                    .put("name", "Original")
                    .put("config", "rules:\n  - MATCH,DIRECT"),
            ).toString(),
        ).commit()
        appSettings.edit().putString("marker", "before-import").commit()
        traffic.edit().putLong("original-profile.upload", 42L).commit()

        val incoming = JSONObject()
            .put("version", 1)
            .put(
                "stores",
                JSONObject()
                    .put(
                        "mihomo_profiles",
                        JSONObject().put(
                            "profiles",
                            JSONObject()
                                .put("t", "s")
                                .put(
                                    "v",
                                    JSONArray().put(
                                        JSONObject()
                                            .put("id", "new-profile")
                                            .put("name", "New")
                                            .put("config", "rules:\n  - MATCH,DIRECT"),
                                    ).toString(),
                                ),
                        ),
                    )
                    .put(
                        "miku_app_settings",
                        JSONObject().put("marker", JSONObject().put("t", "s").put("v", "after-import")),
                    )
                    .put(
                        "mihomo_traffic",
                        JSONObject().put("new-profile.upload", JSONObject().put("t", "l").put("v", 100L)),
                    ),
            )
            .toString()

        var trafficCommitAttempts = 0
        val failingContext = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val delegate = super.getSharedPreferences(name, mode)
                if (name != "mihomo_traffic") return delegate
                return object : SharedPreferences by delegate {
                    override fun edit(): SharedPreferences.Editor {
                        val editorDelegate = delegate.edit()
                        return object : SharedPreferences.Editor {
                            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                                editorDelegate.putString(key, value)
                            }
                            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                                editorDelegate.putStringSet(key, values)
                            }
                            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                                editorDelegate.putInt(key, value)
                            }
                            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                                editorDelegate.putLong(key, value)
                            }
                            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                                editorDelegate.putFloat(key, value)
                            }
                            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                                editorDelegate.putBoolean(key, value)
                            }
                            override fun remove(key: String?): SharedPreferences.Editor = apply {
                                editorDelegate.remove(key)
                            }
                            override fun clear(): SharedPreferences.Editor = apply {
                                editorDelegate.clear()
                            }
                            override fun apply() = editorDelegate.apply()
                            override fun commit(): Boolean {
                                trafficCommitAttempts += 1
                                return if (trafficCommitAttempts == 1) false else editorDelegate.commit()
                            }
                        }
                    }
                }
            }
        }

        try {
            CoreBackupManager.import(failingContext, incoming)
            fail("Expected import to fail when mihomo_traffic commit returns false")
        } catch (_: IllegalStateException) {
            // expected
        }

        assertEquals(listOf("original-profile"), MihomoProfileStore.profiles(context).map { it.id })
        assertEquals("before-import", appSettings.getString("marker", null))
        assertEquals(42L, traffic.getLong("original-profile.upload", -1L))
    }

    @Test
    fun uiBackupImportRollsBackMmkvProfilesBannersAndFontWhenRestoreCustomFontFails() {
        installNativeProfileBridge()
        val validFontBytes = File("src/main/res/font/robotoregular.ttf").readBytes()

        // Seed existing native stores
        val profilePrefs = context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE)
        val overridePrefs = context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE)
        profilePrefs.edit().putString(
            "profiles",
            JSONArray().put(
                JSONObject()
                    .put("id", "existing-profile")
                    .put("name", "Existing")
                    .put("config", "rules:\n  - MATCH,DIRECT"),
            ).toString(),
        ).commit()
        overridePrefs.edit().putString("dns_hijack", "any:53").commit()

        // Seed existing banner, MMKV settings, and existing custom font
        val bannersDir = File(context.filesDir, "banners").apply { mkdirs() }
        val existingBanner = File(bannersDir, "home_banner_existing.jpg").apply {
            writeBytes("old-banner".toByteArray(Charsets.UTF_8))
        }
        val existingBannerUri = Uri.fromFile(existingBanner).toString()

        val fontDir = File(context.filesDir, "custom_font").apply { mkdirs() }
        val existingFont = File(fontDir, "font.otf").apply { writeBytes(validFontBytes) }
        // Create a non-empty directory at custom_font/font.ttf so CustomFontManager.restoreFontFile
        // fails at renameTo(font.ttf) after MMKV, MikuProfiles, and banners have committed.
        File(fontDir, "font.ttf/blocker").apply {
            parentFile!!.mkdirs()
            writeText("block-rename")
        }

        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_APP_NAME, "Before Restore")
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_HOME_BANNER_URI, existingBannerUri)
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_USE_CUSTOM, true)
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_CUSTOM_NAME, "Original Font")

        // Prepare incoming backup payload
        SafetyShadowMmkv.nextRestoreSettings[AppConfig.PREF_CUSTOM_APP_NAME] = "After Restore"
        SafetyShadowMmkv.nextRestoreSettings[AppConfig.PREF_APP_FONT_USE_CUSTOM] = true
        SafetyShadowMmkv.nextRestoreSettings[AppConfig.PREF_APP_FONT_CUSTOM_NAME] = "Restored Font"

        val incomingNative = JSONObject()
            .put("version", 1)
            .put(
                "stores",
                JSONObject()
                    .put(
                        "mihomo_profiles",
                        JSONObject().put(
                            "profiles",
                            JSONObject()
                                .put("t", "s")
                                .put(
                                    "v",
                                    JSONArray().put(
                                        JSONObject()
                                            .put("id", "restored-profile")
                                            .put("name", "Restored")
                                            .put("config", "rules:\n  - MATCH,DIRECT"),
                                    ).toString(),
                                ),
                        ),
                    )
                    .put(
                        "miku_core_overrides",
                        JSONObject().put("dns_hijack", JSONObject().put("t", "s").put("v", "127.0.0.1:5353")),
                    ),
            )
            .toString()

        val backupDoc = JSONObject()
            .put("format", "mikuray-backup")
            .put("version", 1)
            .put("mihomo", incomingNative)
            .put(
                "files",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("path", "dummy.mmkv")
                            .put("base64", Base64.encodeToString("mmkv".toByteArray(), Base64.NO_WRAP)),
                    )
                    .put(
                        JSONObject()
                            .put("path", "banners/${AppConfig.PREF_CUSTOM_HOME_BANNER_URI}.jpg")
                            .put("base64", Base64.encodeToString("new-banner".toByteArray(), Base64.NO_WRAP)),
                    )
                    .put(
                        JSONObject()
                            .put("path", "fonts/font.ttf")
                            .put("base64", Base64.encodeToString(validFontBytes, Base64.NO_WRAP)),
                    ),
            )

        val uri = registerBackup("/font-fail-rollback.mikubackup", backupDoc)
        val result = BackupManager.importFrom(context, uri)

        assertTrue("Expected Error when restoreCustomFont fails, got $result", result is BackupManager.ImportResult.Error)
        assertEquals(
            "MMKV setting must be rolled back",
            "Before Restore",
            MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_APP_NAME),
        )
        assertEquals(
            "Banner URI preference must be rolled back",
            existingBannerUri,
            MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_HOME_BANNER_URI),
        )
        assertEquals(
            "Native profiles must be rolled back",
            listOf("existing-profile"),
            MihomoProfileStore.profiles(context).map { it.id },
        )
        assertEquals(
            "Native overrides SP must be rolled back",
            "any:53",
            overridePrefs.getString("dns_hijack", null),
        )
        assertTrue("Existing banner must remain intact", existingBanner.exists())
        assertEquals(
            "Newly installed banner file must be deleted on rollback",
            listOf(existingBanner.name),
            bannersDir.listFiles()?.map { it.name }.orEmpty(),
        )
        assertTrue("Existing font file must remain intact", existingFont.isFile)
        assertTrue(existingFont.readBytes().contentEquals(validFontBytes))
        assertTrue(MmkvManager.decodeSettingsBool(AppConfig.PREF_APP_FONT_USE_CUSTOM, false))
        assertEquals("Original Font", MmkvManager.decodeSettingsString(AppConfig.PREF_APP_FONT_CUSTOM_NAME))
    }

    @Test
    fun themeImportRejectsMissingNonNumericAndNonFiniteFloatsAndEnforcesTypes() {
        val settings = JSONObject().apply {
            // Invalid float entries: non-numeric, missing value, null, overflowing to Infinity
            put(AppConfig.PREF_APP_FONT_SIZE, JSONObject().put("type", "float").put("value", "bad"))
            put(AppConfig.PREF_BLUR_BOTTOM_RADIUS, JSONObject().put("type", "float"))
            put(AppConfig.PREF_BANNER_CHARACTER_WIDTH, JSONObject().put("type", "float").put("value", JSONObject.NULL))
            put(AppConfig.PREF_SNOWFLAKES_SPEED, JSONObject().put("type", "float").put("value", 1e308))
            // Valid float entries (JSON int and double)
            put(AppConfig.PREF_PARTICLES_SPEED_FACTOR, JSONObject().put("type", "float").put("value", 2))
            put(AppConfig.PREF_SNOWFLAKES_SIZE, JSONObject().put("type", "float").put("value", 1.75))

            // Invalid boolean entries (wrong runtime JSON types / missing)
            put(AppConfig.PREF_CONFIRM_REMOVE, JSONObject().put("type", "boolean").put("value", "false"))
            put(AppConfig.PREF_SOUND_ON_CONNECT, JSONObject().put("type", "boolean").put("value", 0))
            put(AppConfig.PREF_TRUE_BLACK, JSONObject().put("type", "boolean").put("value", "true"))
            put(AppConfig.PREF_ENABLE_BLUR, JSONObject().put("type", "boolean"))
            // Valid boolean entry
            put(AppConfig.PREF_DYNAMIC_COLOR, JSONObject().put("type", "boolean").put("value", true))

            // Invalid int entries (wrong runtime JSON types / missing / null)
            put(AppConfig.PREF_BLUR_RADIUS, JSONObject().put("type", "int").put("value", "99"))
            put(AppConfig.PREF_SNOWFLAKES_COUNT, JSONObject().put("type", "int").put("value", true))
            put(AppConfig.PREF_HOME_BANNER_HEIGHT, JSONObject().put("type", "int").put("value", JSONObject.NULL))
            put(AppConfig.PREF_SHEET_BANNER_DIM, JSONObject().put("type", "int"))
            // Valid int entry
            put(AppConfig.PREF_BLUR_ROUNDS, JSONObject().put("type", "int").put("value", 5))

            // Invalid string entries (wrong runtime JSON types / missing / null)
            put(AppConfig.PREF_ICON_SHAPE, JSONObject().put("type", "string").put("value", 123))
            put(AppConfig.PREF_ARROW_SHAPE, JSONObject().put("type", "string").put("value", false))
            put(AppConfig.PREF_PROFILE_BANNER_SHAPE, JSONObject().put("type", "string").put("value", JSONObject.NULL))
            put(AppConfig.PREF_CUSTOM_APP_NAME, JSONObject().put("type", "string"))
            // Valid string entry
            put(AppConfig.PREF_CUSTOM_PROFILE_NAME, JSONObject().put("type", "string").put("value", "Miku Theme"))
        }

        val doc = JSONObject()
            .put("format", "mikuray-ui-theme")
            .put("version", 1)
            .put("settings", settings)
            .put("assets", JSONArray())

        val uri = registerTheme("/typed-settings.mikutheme", doc)
        val result = ThemeShareManager.importFrom(context, uri)

        assertTrue("Theme import should succeed, got $result", result is ThemeShareManager.ImportResult.Success)

        val fontSize = MmkvManager.decodeSettingsFloat(AppConfig.PREF_APP_FONT_SIZE, -1f)
        val blurBottomRadius = MmkvManager.decodeSettingsFloat(AppConfig.PREF_BLUR_BOTTOM_RADIUS, -1f)
        val charWidth = MmkvManager.decodeSettingsFloat(AppConfig.PREF_BANNER_CHARACTER_WIDTH, -1f)
        val snowSpeed = MmkvManager.decodeSettingsFloat(AppConfig.PREF_SNOWFLAKES_SPEED, -1f)

        assertTrue("PREF_APP_FONT_SIZE must be finite, got $fontSize", fontSize.isFinite())
        assertTrue("PREF_BLUR_BOTTOM_RADIUS must be finite, got $blurBottomRadius", blurBottomRadius.isFinite())
        assertTrue("PREF_BANNER_CHARACTER_WIDTH must be finite, got $charWidth", charWidth.isFinite())
        assertTrue("PREF_SNOWFLAKES_SPEED must be finite, got $snowSpeed", snowSpeed.isFinite())

        assertEquals(AppConfig.FONT_SIZE_DEFAULT, fontSize, 0.0001f)
        assertEquals(AppConfig.DEFAULT_BLUR_BOTTOM_RADIUS, blurBottomRadius, 0.0001f)
        assertEquals(AppConfig.BANNER_CHARACTER_WIDTH_DEFAULT, charWidth, 0.0001f)
        assertEquals(AppConfig.SNOWFLAKES_SPEED_DEFAULT, snowSpeed, 0.0001f)
        assertEquals(2f, MmkvManager.decodeSettingsFloat(AppConfig.PREF_PARTICLES_SPEED_FACTOR, -1f), 0.0001f)
        // dialog_snowflakes_settings.xml defines stepSize=0.1 (0.5..2.0), so 1.75 snaps to 1.8f.
        assertEquals(1.8f, MmkvManager.decodeSettingsFloat(AppConfig.PREF_SNOWFLAKES_SIZE, -1f), 0.0001f)

        assertTrue("PREF_CONFIRM_REMOVE must fall back to default true", MmkvManager.decodeSettingsBool(AppConfig.PREF_CONFIRM_REMOVE, false))
        assertTrue("PREF_SOUND_ON_CONNECT must fall back to default true", MmkvManager.decodeSettingsBool(AppConfig.PREF_SOUND_ON_CONNECT, false))
        assertFalse("PREF_TRUE_BLACK must fall back to default false", MmkvManager.decodeSettingsBool(AppConfig.PREF_TRUE_BLACK, true))
        assertFalse("PREF_ENABLE_BLUR must fall back to default false", MmkvManager.decodeSettingsBool(AppConfig.PREF_ENABLE_BLUR, true))
        assertTrue("PREF_DYNAMIC_COLOR should accept valid boolean", MmkvManager.decodeSettingsBool(AppConfig.PREF_DYNAMIC_COLOR, false))

        assertEquals(AppConfig.DEFAULT_BLUR_RADIUS, MmkvManager.decodeSettingsInt(AppConfig.PREF_BLUR_RADIUS, -1))
        assertEquals(AppConfig.SNOWFLAKES_COUNT_DEFAULT, MmkvManager.decodeSettingsInt(AppConfig.PREF_SNOWFLAKES_COUNT, -1))
        assertEquals(AppConfig.HOME_BANNER_HEIGHT_DEFAULT, MmkvManager.decodeSettingsInt(AppConfig.PREF_HOME_BANNER_HEIGHT, -1))
        assertEquals(AppConfig.SHEET_BANNER_DIM_DEFAULT, MmkvManager.decodeSettingsInt(AppConfig.PREF_SHEET_BANNER_DIM, -1))
        assertEquals(5, MmkvManager.decodeSettingsInt(AppConfig.PREF_BLUR_ROUNDS, -1))

        assertEquals(AppConfig.PREF_ICON_SHAPE_DEFAULT, MmkvManager.decodeSettingsString(AppConfig.PREF_ICON_SHAPE))
        assertEquals(AppConfig.PREF_ARROW_SHAPE_DEFAULT, MmkvManager.decodeSettingsString(AppConfig.PREF_ARROW_SHAPE))
        assertEquals(AppConfig.PREF_PROFILE_BANNER_SHAPE_DEFAULT, MmkvManager.decodeSettingsString(AppConfig.PREF_PROFILE_BANNER_SHAPE))
        assertNull("PREF_CUSTOM_APP_NAME should fall back to null default", MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_APP_NAME))
        assertEquals("Miku Theme", MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_PROFILE_NAME))
    }

    @Test
    fun themeImportSanitizesInvalidSoundExtensionToBin() {
        val connectBytes = "connect-audio".toByteArray(Charsets.UTF_8)
        val disconnectBytes = "disconnect-audio".toByteArray(Charsets.UTF_8)
        val doc = JSONObject()
            .put("format", "mikuray-ui-theme")
            .put("version", 1)
            .put("settings", JSONObject())
            .put(
                "assets",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("id", "connectSound")
                            .put("fileName", "alert.a/b")
                            .put("base64", Base64.encodeToString(connectBytes, Base64.NO_WRAP)),
                    )
                    .put(
                        JSONObject()
                            .put("id", "disconnectSound")
                            .put("fileName", "bye.mp3\u0000")
                            .put("base64", Base64.encodeToString(disconnectBytes, Base64.NO_WRAP)),
                    ),
            )

        val uri = registerTheme("/bad-sound-ext.mikutheme", doc)
        val result = ThemeShareManager.importFrom(context, uri)

        assertTrue("Theme with invalid sound extensions should succeed via .bin fallback, got $result", result is ThemeShareManager.ImportResult.Success)
        assertEquals(2, (result as ThemeShareManager.ImportResult.Success).importedAssetCount)

        val connectFile = File(Uri.parse(MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI)).path!!)
        val disconnectFile = File(Uri.parse(MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_DISCONNECT_SOUND_URI)).path!!)

        assertEquals("bin", connectFile.extension)
        assertEquals("bin", disconnectFile.extension)
        assertEquals("connect-audio", connectFile.readText(Charsets.UTF_8))
        assertEquals("disconnect-audio", disconnectFile.readText(Charsets.UTF_8))
    }

    @Test
    fun themeImportRollbackRestoresGlobalFontOverrideWhenPreviouslyEnabled() {
        val validFontBytes = File("src/main/res/font/robotoregular.ttf").readBytes()
        val fontDir = File(context.filesDir, "custom_font").apply { mkdirs() }
        File(fontDir, "font.ttf").writeBytes(validFontBytes)
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_USE_CUSTOM, true)
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_CUSTOM_NAME, "Roboto Custom")

        // Ensure sSystemFontMap has a baseline entry we can verify before/after override
        val beforeOverrideMap = systemFontMap()
        assertNotNull("Expected Typeface.sSystemFontMap to be accessible in test runtime", beforeOverrideMap)
        val originalSans = beforeOverrideMap!!["sans-serif"]

        CustomFontManager.applyGlobalOverride(context)
        val customTypeface = CustomFontManager.getTypeface(context)
        assertNotNull(customTypeface)
        assertSame(
            "Pre-condition: custom font override should be active in sSystemFontMap",
            customTypeface,
            systemFontMap()!!["sans-serif"],
        )
        assertNotEquals(originalSans, customTypeface)

        // Import a theme without a custom font (so commitStagedAssets calls clearFont -> restoreGlobalOverride),
        // then fail inside applyImportedTheme -> LauncherAliasSwitcher.applyAliases via getPackageManager().
        val doc = JSONObject()
            .put("format", "mikuray-ui-theme")
            .put("version", 1)
            .put("settings", JSONObject())
            .put("assets", JSONArray())
        val uri = registerTheme("/rollback-font-enabled.mikutheme", doc)

        val failingContext = object : ContextWrapper(context) {
            override fun getPackageManager(): PackageManager {
                throw RuntimeException("simulated alias switch failure")
            }
        }

        val result = ThemeShareManager.importFrom(failingContext, uri)

        assertTrue("Expected Error when applyImportedTheme fails, got $result", result is ThemeShareManager.ImportResult.Error)
        assertTrue(MmkvManager.decodeSettingsBool(AppConfig.PREF_APP_FONT_USE_CUSTOM, false))
        val restoredTypeface = CustomFontManager.getTypeface(context)
        assertNotNull(restoredTypeface)
        assertSame(
            "Rollback must re-apply global font override when previousFontEnabled was true",
            restoredTypeface,
            systemFontMap()!!["sans-serif"],
        )
    }

    @Test
    fun themeImportRollbackRestoresSystemFontWhenPreviouslyDisabled() {
        val validFontBytes = File("src/main/res/font/robotoregular.ttf").readBytes()
        val fontDir = File(context.filesDir, "custom_font").apply { mkdirs() }
        // User has a previously saved font file on disk, but custom font is currently DISABLED.
        File(fontDir, "font.ttf").writeBytes(validFontBytes)
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_USE_CUSTOM, false)
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_CUSTOM_NAME, "Saved Disabled Font")

        val beforeMap = systemFontMap()
        assertNotNull("Expected Typeface.sSystemFontMap to be accessible in test runtime", beforeMap)
        val originalSans = beforeMap!!["sans-serif"]

        // Import a theme WITH a custom font so commitStagedAssets installs it and applyImportedTheme
        // calls CustomFontManager.applyGlobalOverride(context), then LauncherAliasSwitcher throws.
        val doc = JSONObject()
            .put("format", "mikuray-ui-theme")
            .put("version", 1)
            .put("settings", JSONObject())
            .put(
                "assets",
                JSONArray().put(
                    JSONObject()
                        .put("id", "customFont")
                        .put("fileName", "imported.ttf")
                        .put("displayName", "Imported Font")
                        .put("base64", Base64.encodeToString(validFontBytes, Base64.NO_WRAP)),
                ),
            )
        val uri = registerTheme("/rollback-font-disabled.mikutheme", doc)

        val failingContext = object : ContextWrapper(context) {
            override fun getPackageManager(): PackageManager {
                throw RuntimeException("simulated alias switch failure")
            }
        }

        val result = ThemeShareManager.importFrom(failingContext, uri)

        assertTrue("Expected Error when applyImportedTheme fails, got $result", result is ThemeShareManager.ImportResult.Error)
        assertFalse(MmkvManager.decodeSettingsBool(AppConfig.PREF_APP_FONT_USE_CUSTOM, true))
        assertSame(
            "Rollback must restore original system font when previousFontEnabled was false",
            originalSans,
            systemFontMap()!!["sans-serif"],
        )
    }

    @Test
    fun themeExportIncludesCustomFontAsset() {
        val validFontBytes = File("src/main/res/font/robotoregular.ttf").readBytes()
        val fontDir = File(context.filesDir, "custom_font").apply { mkdirs() }
        File(fontDir, "font.ttf").writeBytes(validFontBytes)
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_CUSTOM_NAME, "Roboto Export")

        val destination = safetyUri("/export-with-font.mikutheme")
        val output = ByteArrayOutputStream()
        Shadows.shadowOf(context.contentResolver).registerOutputStream(destination, output)

        ThemeShareManager.exportTo(context, destination)

        val exported = JSONObject(output.toString(Charsets.UTF_8.name()))
        val assets = exported.getJSONArray("assets")
        assertEquals(1, assets.length())
        assertEquals("customFont", assets.getJSONObject(0).getString("id"))
        assertEquals("Roboto Export", assets.getJSONObject(0).getString("displayName"))
    }

    @Test
    fun coreBackupRejectsOutOfRangeInt() {
        val invalid = JSONObject()
            .put("version", 1)
            .put("stores", JSONObject().put("miku_app_settings", JSONObject().put("p", JSONObject().put("t", "i").put("v", 2147483648L))))
            .toString()
        try {
            CoreBackupManager.import(context, invalid)
            fail("Out-of-range Int must be rejected")
        } catch (_: Exception) {
            assertFalse(
                "Failed import must not write wrapped Int",
                context.getSharedPreferences("miku_app_settings", Context.MODE_PRIVATE).contains("p"),
            )
        }
    }

    @Test
    fun themeImportRejectsNonObjectSettingsAndNonArrayAssets() {
        val nonObjectSettings = JSONObject()
            .put("format", "mikuray-ui-theme")
            .put("version", 1)
            .put("settings", 42)
            .put("assets", JSONArray())
        assertTrue(
            ThemeShareManager.importFrom(context, registerTheme("/bad-settings.mikutheme", nonObjectSettings))
                is ThemeShareManager.ImportResult.Error,
        )

        val nonArrayAssets = JSONObject()
            .put("format", "mikuray-ui-theme")
            .put("version", 1)
            .put("settings", JSONObject())
            .put("assets", "not-an-array")
        assertTrue(
            ThemeShareManager.importFrom(context, registerTheme("/bad-assets.mikutheme", nonArrayAssets))
                is ThemeShareManager.ImportResult.Error,
        )
    }

    @Test
    fun subscriptionProxyNamesRejectsStringListProxies() {
        val config = "mode: rule\nproxies:\n  - node-a\n  - node-b\nrules:\n  - MATCH,PROXY\n"
        try {
            com.mikubox.mihomo.profile.MihomoSubscriptionUpdater.proxyNames(config)
            fail("String-list proxies must be rejected")
        } catch (_: IllegalArgumentException) {
        }
    }
}
