package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.Base64
import com.miku.ray.AppConfig
import com.miku.ray.MikuProfiles
import com.miku.ray.dto.entities.WebDavConfig
import com.miku.ray.handler.WebDavManager
import com.miku.ray.ui.backup.BackupManager
import com.mikubox.mihomo.core.BackupManager as CoreBackupManager
import com.mikubox.mihomo.core.MikuRayBridgeContext
import com.mikubox.mihomo.core.MikuRayProfiles
import com.mikubox.mihomo.profile.MihomoProfileImporter
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.mikubox.mihomo.profile.MihomoSubscriptionUpdater
import com.tencent.mmkv.MMKV
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.shadow.api.Shadow
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

private const val MAX_BACKUP_BYTES = 256L * 1024L * 1024L
private const val MAX_SUBSCRIPTION_BYTES = 16L * 1024L * 1024L
private const val PROVIDER_AUTHORITY = "com.mikubox.mihomo.test.security"

@Implements(MMKV::class)
class ShadowMmkv {
    @Implementation
    fun decodeString(key: String): String? = settings[key]

    @Implementation
    fun decodeString(key: String, defaultValue: String?): String? = settings[key] ?: defaultValue

    @Implementation
    fun decodeBool(key: String): Boolean = booleans[key] ?: false

    @Implementation
    fun decodeBool(key: String, defaultValue: Boolean): Boolean = booleans[key] ?: defaultValue

    @Implementation
    fun encode(key: String, value: Boolean): Boolean {
        booleans[key] = value
        return true
    }

    companion object {
        val settings = mutableMapOf<String, String>()
        val booleans = mutableMapOf<String, Boolean>()
        var backupCalls = 0
        var restoreCalls = 0
        var lastRestoredFiles = emptyMap<String, ByteArray>()

        var restoreReturnCount = 0L
        var persistedSettings = mutableMapOf<String, String>()
        var persistedBooleans = mutableMapOf<String, Boolean>()

        fun reset() {
            settings.clear()
            booleans.clear()
            persistedSettings.clear()
            persistedBooleans.clear()
            backupCalls = 0
            restoreCalls = 0
            restoreReturnCount = 0L
            lastRestoredFiles = emptyMap()
        }

        @JvmStatic
        @Implementation
        fun mmkvWithID(mmapID: String, mode: Int): MMKV = Shadow.newInstanceOf(MMKV::class.java)

        @JvmStatic
        @Implementation
        fun backupAllToDirectory(dstDir: String): Long {
            backupCalls += 1
            File(dstDir, "dummy.mmkv").writeBytes("ok".toByteArray(Charsets.UTF_8))
            return 1L
        }

        @JvmStatic
        @Implementation
        fun restoreAllFromDirectory(srcDir: String): Long {
            restoreCalls += 1
            val root = File(srcDir)
            lastRestoredFiles = root.walkTopDown()
                .filter { it.isFile }
                .associate { it.relativeTo(root).invariantSeparatorsPath to it.readBytes() }
            if (restoreReturnCount > 0L) {
                settings.clear()
                settings.putAll(persistedSettings)
                booleans.clear()
                booleans.putAll(persistedBooleans)
            }
            return restoreReturnCount
        }
    }
}

private fun testUri(path: String): Uri = Uri.parse("content://$PROVIDER_AUTHORITY$path")

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28],
    application = Application::class,
    shadows = [ShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.backup_security_sandbox"],
)
class BackupAndImportSecurityTest {
    private lateinit var context: Context
    private lateinit var tempDir: File
    private var previousProfilesImpl: MikuProfiles.Impl? = null
    private var previousBridgeContext: Context? = null

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        previousProfilesImpl = readField(MikuProfiles, "impl") as MikuProfiles.Impl?
        previousBridgeContext = readField(MikuRayBridgeContext, "application") as Context?
        ShadowMmkv.reset()
        tempDir = File(context.cacheDir, "sec_test_${System.nanoTime()}").apply { mkdirs() }
        cleanupBackupTempFiles()
    }

    @After
    fun tearDown() {
        cleanupBackupTempFiles()
        tempDir.deleteRecursively()
        ShadowMmkv.reset()
        writeField(MikuProfiles, "impl", previousProfilesImpl)
        writeField(MikuRayBridgeContext, "application", previousBridgeContext)
    }

    private fun installNativeProfileBridge() {
        MikuRayBridgeContext.attach(context)
        MikuProfiles.install(MikuRayProfiles)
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

    private fun cleanupBackupTempFiles() {
        context.cacheDir.listFiles()?.forEach { file ->
            if (file.name.startsWith("banner_backup_tmp_") || file.name.startsWith("sound_backup_tmp_")) {
                file.delete()
            }
        }
    }

    private fun tempBackupTmpFiles(): List<File> =
        context.cacheDir.listFiles()
            ?.filter { it.name.startsWith("banner_backup_tmp_") || it.name.startsWith("sound_backup_tmp_") }
            .orEmpty()

    private fun backupJson(vararg entries: Pair<String, ByteArray>): String {
        val files = JSONArray()
        for ((path, bytes) in entries) {
            files.put(
                JSONObject()
                    .put("path", path)
                    .put("base64", Base64.encodeToString(bytes, Base64.NO_WRAP)),
            )
        }
        return JSONObject()
            .put("format", "mikuray-backup")
            .put("version", 1)
            .put("files", files)
            .toString()
    }

    private fun repeatingInputStream(
        chunk: ByteArray,
        totalBytes: Long,
        readCounter: AtomicLong,
        failPastBytes: Long? = null,
    ): InputStream = object : InputStream() {
        private var sent = 0L

        override fun read(): Int {
            val single = ByteArray(1)
            val n = read(single, 0, 1)
            return if (n == -1) -1 else single[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (sent >= totalBytes) return -1
            val remaining = totalBytes - sent
            val toCopy = minOf(len.toLong(), remaining, chunk.size.toLong()).toInt()
            System.arraycopy(chunk, 0, b, off, toCopy)
            sent += toCopy
            val totalRead = readCounter.addAndGet(toCopy.toLong())
            if (failPastBytes != null && totalRead > failPastBytes) {
                throw AssertionError("Stream was read past cap: $totalRead > $failPastBytes")
            }
            return toCopy
        }
    }

    private fun withHttpServer(
        handler: (OutputStream) -> Unit,
        block: (url: String, requests: AtomicInteger) -> Unit,
    ) {
        val requests = AtomicInteger()
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val worker = Thread {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: SocketException) {
                    break
                }
                socket.use {
                    it.soTimeout = 5000
                    try {
                        val reader = it.getInputStream().bufferedReader()
                        while (!reader.readLine().isNullOrEmpty()) {
                            // consume headers
                        }
                        requests.incrementAndGet()
                        handler(it.getOutputStream())
                    } catch (_: IOException) {
                        // client disconnected early as expected for oversized responses
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            block("http://127.0.0.1:${server.localPort}/sub", requests)
        } finally {
            server.close()
            worker.join(2000)
        }
    }

    @Test
    fun backupImportRejectsAbsoluteTraversalBackslashAndEmptyPaths() {
        val outsideTarget = File(tempDir, "pwned_abs.txt")
        val relativeOutside = File(context.cacheDir, "pwned_rel.txt").apply { delete() }
        val payload = "pwned".toByteArray(Charsets.UTF_8)
        val cases = listOf(
            "absolute" to outsideTarget.absolutePath,
            "backslash" to "\\etc\\pwned.txt",
            "empty" to "",
            "whitespace" to "   ",
            "dotdot" to "../pwned_rel.txt",
            "nested_dotdot" to "sub/../../pwned_rel.txt",
            "dot_root" to ".",
            "nul_byte" to "bad\u0000name",
        )
        try {
            for ((label, badPath) in cases) {
                ShadowMmkv.reset()
                val backupFile = File(tempDir, "bad_$label.mikubackup").apply {
                    writeText(backupJson(badPath to payload), Charsets.UTF_8)
                }
                val result = BackupManager.importFromFile(context, backupFile)
                assertTrue("Expected Error for case=$label path='$badPath', got $result", result is BackupManager.ImportResult.Error)
                assertFalse("Outside file must not exist for case=$label", outsideTarget.exists())
                assertFalse("Relative escape file must not exist for case=$label", relativeOutside.exists())
                assertEquals("MMKV restore must not run for case=$label", 0, ShadowMmkv.restoreCalls)
                assertEquals("MMKV snapshot must not run for case=$label", 0, ShadowMmkv.backupCalls)
            }
        } finally {
            outsideTarget.delete()
            relativeOutside.delete()
        }
    }

    @Test
    fun backupImportRejectsMixedValidAndTraversalEntries() {
        val outsideTarget = File(tempDir, "pwned_mixed.txt")
        val backupFile = File(tempDir, "mixed.mikubackup").apply {
            writeText(
                backupJson(
                    "valid_store" to "good".toByteArray(Charsets.UTF_8),
                    outsideTarget.absolutePath to "evil".toByteArray(Charsets.UTF_8),
                ),
                Charsets.UTF_8,
            )
        }
        val result = BackupManager.importFromFile(context, backupFile)
        assertTrue("Expected Error for mixed backup, got $result", result is BackupManager.ImportResult.Error)
        assertFalse(outsideTarget.exists())
        assertEquals(0, ShadowMmkv.restoreCalls)
        assertEquals(0, ShadowMmkv.backupCalls)
    }

    @Test
    fun backupImportStillRestoresValidRelativeEntry() {
        val expected = "hello-mmkv".toByteArray(Charsets.UTF_8)
        ShadowMmkv.restoreReturnCount = 1L
        val backupFile = File(tempDir, "valid.mikubackup").apply {
            writeText(backupJson("sub/valid_store" to expected), Charsets.UTF_8)
        }
        val result = BackupManager.importFromFile(context, backupFile)
        assertTrue("Expected Success for valid backup, got $result", result is BackupManager.ImportResult.Success)
        assertEquals(1, ShadowMmkv.restoreCalls)
        assertEquals(String(expected, Charsets.UTF_8), ShadowMmkv.lastRestoredFiles["sub/valid_store"]?.toString(Charsets.UTF_8))
    }

    @Test
    fun backupImportStopsReadingOversizedStreamAtCap() {
        val readCounter = AtomicLong()
        val uri = testUri("/oversized.mikubackup")
        val chunk = ByteArray(8192) { 'a'.code.toByte() }
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            repeatingInputStream(
                chunk = chunk,
                totalBytes = MAX_BACKUP_BYTES + 1024L * 1024L,
                readCounter = readCounter,
                failPastBytes = MAX_BACKUP_BYTES + 1L,
            )
        }
        val result = BackupManager.importFrom(context, uri)
        assertTrue("Expected Error for oversized backup stream, got $result", result is BackupManager.ImportResult.Error)
        assertTrue(
            "Expected size limit message, got ${(result as BackupManager.ImportResult.Error).message}",
            result.message.contains("size limit", ignoreCase = true),
        )
        assertTrue("Read too many bytes: ${readCounter.get()}", readCounter.get() <= MAX_BACKUP_BYTES + 1L)
    }

    @Test
    fun backupRestoreNeverDeletesAnArbitraryFileReferencedByOldSoundPreference() {
        val victim = File(context.filesDir, "victim-not-a-sound.txt").apply {
            writeText("must survive", Charsets.UTF_8)
        }
        ShadowMmkv.restoreReturnCount = 1L
        ShadowMmkv.persistedSettings[AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI] =
            Uri.fromFile(victim).toString()
        val backup = JSONObject()
            .put("format", "mikuray-backup")
            .put("version", 1)
            .put("files", JSONArray().put(JSONObject()
                .put("path", "dummy.mmkv")
                .put("base64", Base64.encodeToString("mmkv".toByteArray(), Base64.NO_WRAP))))
            .toString()
        val backupFile = File(tempDir, "malicious-sound.mikubackup").apply {
            writeText(backup, Charsets.UTF_8)
        }

        val result = BackupManager.importFromFile(context, backupFile)

        assertTrue("Expected successful restore for this fixture, got $result", result is BackupManager.ImportResult.Success)
        assertTrue("Restore must not delete a file outside filesDir/sounds", victim.exists())
    }

    @Test
    fun backupRestoreStillDeletesManagedSoundFileWhenBackupHasNoReplacement() {
        val soundsDir = File(context.filesDir, "sounds").apply { mkdirs() }
        soundsDir.listFiles()?.forEach { it.delete() }
        val managedSound = File(soundsDir, "connect_sound_old.bin").apply {
            writeText("old-sound", Charsets.UTF_8)
        }
        ShadowMmkv.restoreReturnCount = 1L
        ShadowMmkv.persistedSettings[AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI] =
            Uri.fromFile(managedSound).toString()
        val backup = JSONObject()
            .put("format", "mikuray-backup")
            .put("version", 1)
            .put("files", JSONArray().put(JSONObject()
                .put("path", "dummy.mmkv")
                .put("base64", Base64.encodeToString("mmkv".toByteArray(), Base64.NO_WRAP))))
            .toString()
        val backupFile = File(tempDir, "managed-sound.mikubackup").apply {
            writeText(backup, Charsets.UTF_8)
        }

        val result = BackupManager.importFromFile(context, backupFile)

        assertTrue("Expected successful restore for this fixture, got $result", result is BackupManager.ImportResult.Success)
        assertFalse("Managed sound file should be cleaned", managedSound.exists())
    }

    @Test
    fun backupRestorePreservesExistingCustomFontWhenBackupFontIsCorrupt() {
        val fontDir = File(context.filesDir, "custom_font").apply { mkdirs() }
        fontDir.listFiles()?.forEach { it.delete() }
        val oldFont = File(fontDir, "font.ttf").apply {
            writeBytes(File("src/main/res/font/robotoregular.ttf").readBytes())
        }
        ShadowMmkv.restoreReturnCount = 1L
        ShadowMmkv.persistedBooleans[AppConfig.PREF_APP_FONT_USE_CUSTOM] = true
        ShadowMmkv.persistedSettings[AppConfig.PREF_APP_FONT_CUSTOM_NAME] = "Old Font"
        val corruptFont = "not-a-valid-font".toByteArray(Charsets.UTF_8)
        val backup = JSONObject()
            .put("format", "mikuray-backup")
            .put("version", 1)
            .put("files", JSONArray()
                .put(JSONObject()
                    .put("path", "dummy.mmkv")
                    .put("base64", Base64.encodeToString("mmkv".toByteArray(), Base64.NO_WRAP)))
                .put(JSONObject()
                    .put("path", "fonts/font.ttf")
                    .put("base64", Base64.encodeToString(corruptFont, Base64.NO_WRAP))))
            .toString()
        val backupFile = File(tempDir, "corrupt-font.mikubackup").apply {
            writeText(backup, Charsets.UTF_8)
        }

        val result = BackupManager.importFromFile(context, backupFile)

        assertTrue("Corrupt backup font must fail import, got $result", result is BackupManager.ImportResult.Error)
        assertTrue("Existing valid font must survive failed restore", oldFont.exists())
        assertTrue("Existing font bytes must remain intact", oldFont.readBytes().contentEquals(File("src/main/res/font/robotoregular.ttf").readBytes()))
    }

    @Test
    fun backupRestoreRejectsOversizedFontBeforeMutatingState() {
        val fontDir = File(context.filesDir, "custom_font").apply { mkdirs() }
        fontDir.listFiles()?.forEach { it.delete() }
        val validBytes = File("src/main/res/font/robotoregular.ttf").readBytes()
        val oldFont = File(fontDir, "font.ttf").apply { writeBytes(validBytes) }
        val oversized = validBytes + ByteArray(16 * 1024 * 1024 + 1 - validBytes.size)
        ShadowMmkv.restoreReturnCount = 1L
        ShadowMmkv.persistedBooleans[AppConfig.PREF_APP_FONT_USE_CUSTOM] = true
        ShadowMmkv.persistedSettings[AppConfig.PREF_APP_FONT_CUSTOM_NAME] = "Old Font"
        val backup = JSONObject()
            .put("format", "mikuray-backup")
            .put("version", 1)
            .put("files", JSONArray()
                .put(JSONObject()
                    .put("path", "dummy.mmkv")
                    .put("base64", Base64.encodeToString("mmkv".toByteArray(), Base64.NO_WRAP)))
                .put(JSONObject()
                    .put("path", "fonts/font.ttf")
                    .put("base64", Base64.encodeToString(oversized, Base64.NO_WRAP))))
            .toString()
        val backupFile = File(tempDir, "oversized-font.mikubackup").apply {
            writeText(backup, Charsets.UTF_8)
        }

        val result = BackupManager.importFromFile(context, backupFile)

        assertTrue("Oversized backup font must fail import, got $result", result is BackupManager.ImportResult.Error)
        assertEquals("MMKV must not be mutated for an invalid font", 0, ShadowMmkv.restoreCalls)
        assertTrue("Existing valid font must survive failed restore", oldFont.exists())
        assertTrue("Existing font bytes must remain intact", oldFont.readBytes().contentEquals(validBytes))
    }

    @Test
    fun backupRestoreReplacesCustomFontWithValidBackupFont() {
        val fontDir = File(context.filesDir, "custom_font").apply { mkdirs() }
        fontDir.listFiles()?.forEach { it.delete() }
        val oldFont = File(fontDir, "font.ttf").apply {
            writeBytes("old-font".toByteArray())
        }
        ShadowMmkv.restoreReturnCount = 1L
        ShadowMmkv.persistedBooleans[AppConfig.PREF_APP_FONT_USE_CUSTOM] = true
        ShadowMmkv.persistedSettings[AppConfig.PREF_APP_FONT_CUSTOM_NAME] = "Old Font"
        val validFont = File("src/main/res/font/robotoregular.ttf").readBytes()
        val backup = JSONObject()
            .put("format", "mikuray-backup")
            .put("version", 1)
            .put("files", JSONArray()
                .put(JSONObject()
                    .put("path", "dummy.mmkv")
                    .put("base64", Base64.encodeToString("mmkv".toByteArray(), Base64.NO_WRAP)))
                .put(JSONObject()
                    .put("path", "fonts/font.ttf")
                    .put("base64", Base64.encodeToString(validFont, Base64.NO_WRAP))))
            .toString()
        val backupFile = File(tempDir, "valid-font.mikubackup").apply {
            writeText(backup, Charsets.UTF_8)
        }

        val result = BackupManager.importFromFile(context, backupFile)

        assertTrue("Expected successful restore for valid font, got $result", result is BackupManager.ImportResult.Success)
        val restoredFont = File(context.filesDir, "custom_font/font.ttf")
        assertTrue(restoredFont.isFile)
        assertTrue(restoredFont.readBytes().contentEquals(validFont))
        assertFalse("Old font bytes must not remain as a separate file", oldFont.exists() && oldFont != restoredFont)
    }

    @Test
    fun backupRestoreRejectsCorruptNativeProfilesWithoutOverwritingCurrentProfile() {
        installNativeProfileBridge()
        val prefs = context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE)
        val original = JSONObject()
            .put("id", "existing-profile")
            .put("name", "Existing")
            .put("config", "rules:\n  - MATCH,DIRECT")
        prefs.edit().putString("profiles", JSONArray().put(original).toString()).commit()
        val corruptNative = JSONObject()
            .put("version", 1)
            .put("stores", JSONObject().put(
                "mihomo_profiles",
                JSONObject().put("profiles", JSONObject().put("t", "s").put("v", "not-json")),
            ))
            .toString()
        val backup = JSONObject()
            .put("format", "mikuray-backup")
            .put("version", 1)
            .put("mihomo", corruptNative)
            .put("files", JSONArray().put(JSONObject()
                .put("path", "dummy.mmkv")
                .put("base64", Base64.encodeToString("mmkv".toByteArray(), Base64.NO_WRAP))))
            .toString()
        val backupFile = File(tempDir, "corrupt-native.mikubackup").apply {
            writeText(backup, Charsets.UTF_8)
        }

        val result = BackupManager.importFromFile(context, backupFile)

        assertTrue("Corrupt native profiles must fail import, got $result", result is BackupManager.ImportResult.Error)
        assertEquals(1, MihomoProfileStore.profiles(context).size)
        assertEquals("existing-profile", MihomoProfileStore.profiles(context).single().id)
        assertEquals(0, ShadowMmkv.restoreCalls)
    }

    @Test
    fun backupRestoreValidatesAndImportsNativeProfilesThroughInstalledBridge() {
        installNativeProfileBridge()
        ShadowMmkv.restoreReturnCount = 1L
        val native = JSONObject()
            .put("version", 1)
            .put("stores", JSONObject().put(
                "mihomo_profiles",
                JSONObject().put(
                    "profiles",
                    JSONObject()
                        .put("t", "s")
                        .put("v", JSONArray().put(JSONObject()
                            .put("id", "restored-profile")
                            .put("name", "Restored")
                            .put("config", "rules:\n  - MATCH,DIRECT")).toString()),
                ),
            ))
            .toString()
        val backup = JSONObject()
            .put("format", "mikuray-backup")
            .put("version", 1)
            .put("mihomo", native)
            .put("files", JSONArray().put(JSONObject()
                .put("path", "dummy.mmkv")
                .put("base64", Base64.encodeToString("mmkv".toByteArray(), Base64.NO_WRAP))))
            .toString()
        val backupFile = File(tempDir, "valid-native.mikubackup").apply {
            writeText(backup, Charsets.UTF_8)
        }

        val result = BackupManager.importFromFile(context, backupFile)

        assertTrue("Valid native backup should import, got $result", result is BackupManager.ImportResult.Success)
        assertEquals(listOf("restored-profile"), MihomoProfileStore.profiles(context).map { it.id })
    }

    @Test
    fun backupRestoreRejectsNonStringNativeProfilesAndGroupsBeforeMutation() {
        installNativeProfileBridge()
        val prefs = context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE)
        val original = JSONObject()
            .put("id", "existing-profile")
            .put("name", "Existing")
            .put("config", "rules:\n  - MATCH,DIRECT")
        prefs.edit()
            .putString("profiles", JSONArray().put(original).toString())
            .putString("groups", "[]")
            .commit()

        for ((key, value) in listOf("profiles" to 1, "groups" to true, "selected" to 1)) {
            ShadowMmkv.reset()
            val native = JSONObject()
                .put("version", 1)
                .put("stores", JSONObject().put(
                    "mihomo_profiles",
                    JSONObject().put(
                        key,
                        if (value is Int) JSONObject().put("t", "i").put("v", value)
                        else JSONObject().put("t", "b").put("v", value),
                    ),
                ))
                .toString()
            val backup = JSONObject()
                .put("format", "mikuray-backup")
                .put("version", 1)
                .put("mihomo", native)
                .put("files", JSONArray().put(JSONObject()
                    .put("path", "dummy.mmkv")
                    .put("base64", Base64.encodeToString("mmkv".toByteArray(), Base64.NO_WRAP))))
                .toString()
            val backupFile = File(tempDir, "non-string-native-$key.mikubackup").apply {
                writeText(backup, Charsets.UTF_8)
            }

            val result = BackupManager.importFromFile(context, backupFile)

            assertTrue("Non-string $key must fail import, got $result", result is BackupManager.ImportResult.Error)
            assertEquals("Existing profiles must survive failed $key restore", "existing-profile", MihomoProfileStore.profiles(context).single().id)
            assertEquals("Existing groups must survive failed $key restore", "[]", prefs.getString("groups", null))
            assertEquals("MMKV restore must not run for non-string $key", 0, ShadowMmkv.restoreCalls)
        }
    }

    @Test
    fun backupRestoreRejectsWrongTypesForKnownNativeKeysBeforeMutation() {
        installNativeProfileBridge()
        val prefs = context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE)
        prefs.edit().putString("profiles", "[]").putString("groups", "[]").commit()
        val cases = listOf(
            "mihomo_profiles" to "routing:profile-1",
            "mihomo_profiles" to "routing-policies:profile-1",
            "mihomo_traffic" to "profile-1.upload",
            "mihomo_traffic" to "profile-1.download",
            "mihomo_traffic" to "profile-1.proxy",
            "mihomo_core_settings" to "allow_lan",
            "mihomo_core_settings" to "mode",
            "mihomo_routing_choices" to "exit:profile-1",
            "mihomo_routing_choices" to "group:profile-1:PROXY",
            "mihomo_routing_choices" to "cache:profile-1",
            "miku_core_overrides" to "extra.dns.append-system",
            "miku_core_overrides" to "dns_hijack",
            "miku_dns_settings" to "dns_source",
            "miku_dns_settings" to "override_enabled",
            "miku_dns_overrides" to "enhanced_mode",
            "miku_android_routes" to "addresses",
        )
        for ((store, key) in cases) {
            ShadowMmkv.reset()
            val badType = if (key == "routing:profile-1" || key == "override_enabled") "s" else "i"
            val badValue: Any = if (badType == "s") "wrong-type" else 7
            val native = JSONObject()
                .put("version", 1)
                .put("stores", JSONObject().put(
                    store,
                    JSONObject().put(key, JSONObject().put("t", badType).put("v", badValue)),
                ))
                .toString()
            val backup = JSONObject()
                .put("format", "mikuray-backup")
                .put("version", 1)
                .put("mihomo", native)
                .put("files", JSONArray().put(JSONObject()
                    .put("path", "dummy.mmkv")
                    .put("base64", Base64.encodeToString("mmkv".toByteArray(), Base64.NO_WRAP))))
                .toString()
            val backupFile = File(tempDir, "wrong-native-type-${store.replace('.', '-')}-${key.hashCode()}.mikubackup").apply {
                writeText(backup, Charsets.UTF_8)
            }

            val result = BackupManager.importFromFile(context, backupFile)

            assertTrue("Wrong type for $store/$key must fail import, got $result", result is BackupManager.ImportResult.Error)
            assertEquals("MMKV restore must not run for $store/$key", 0, ShadowMmkv.restoreCalls)
            assertEquals("[]", prefs.getString("profiles", null))
            assertEquals("[]", prefs.getString("groups", null))
            val validation = runCatching { CoreBackupManager.validate(context, native) }
            assertTrue("Core validation must reject $store/$key", validation.exceptionOrNull() is IllegalStateException)
        }
    }

    @Test
    fun backupRoundTripPreservesValidKnownNativeKeyTypes() {
        installNativeProfileBridge()
        val routingPrefs = context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE)
        val trafficPrefs = context.getSharedPreferences("mihomo_traffic", Context.MODE_PRIVATE)
        val corePrefs = context.getSharedPreferences("mihomo_core_settings", Context.MODE_PRIVATE)
        val choicePrefs = context.getSharedPreferences("mihomo_routing_choices", Context.MODE_PRIVATE)
        val overridePrefs = context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE)
        val dnsPrefs = context.getSharedPreferences("miku_dns_settings", Context.MODE_PRIVATE)
        val dnsOverridePrefs = context.getSharedPreferences("miku_dns_overrides", Context.MODE_PRIVATE)
        val routePrefs = context.getSharedPreferences("miku_android_routes", Context.MODE_PRIVATE)
        routingPrefs.edit()
            .putString("profiles", "[]")
            .putString("groups", "[]")
            .putBoolean("routing:profile-1", true)
            .putStringSet("routing-policies:profile-1", setOf("DIRECT"))
            .commit()
        trafficPrefs.edit()
            .putLong("profile-1.upload", 12L)
            .putLong("profile-1.download", 34L)
            .putString("profile-1.proxy", "{}")
            .commit()
        corePrefs.edit()
            .putString("log_level", "INFO")
            .putString("mode", "RULE")
            .putString("tun_stack", "MIXED")
            .putBoolean("allow_lan", false)
            .putBoolean("ipv6", true)
            .putBoolean("unified_delay", true)
            .putBoolean("tcp_concurrent", true)
            .commit()
        choicePrefs.edit()
            .putString("exit:profile-1", "DIRECT")
            .putString("group:profile-1:PROXY", "DIRECT")
            .putString("cache:profile-1", "{}")
            .commit()
        overridePrefs.edit()
            .putString("extra.dns.append-system", "true")
            .putString("dns_hijack", "any:53")
            .commit()
        dnsPrefs.edit()
            .putString("dns_source", "AUTO")
            .putString("override_yaml", "enable: true")
            .putBoolean("override_enabled", true)
            .commit()
        dnsOverridePrefs.edit()
            .putString("enhanced_mode", "FAKE_IP")
            .putString("cache_algorithm", "ARC")
            .commit()
        routePrefs.edit().putString("addresses", "10.0.0.0/8").commit()
        val native = JSONObject(CoreBackupManager.export(context))
        ShadowMmkv.restoreReturnCount = 1L
        val backup = JSONObject()
            .put("format", "mikuray-backup")
            .put("version", 1)
            .put("mihomo", native)
            .put("files", JSONArray().put(JSONObject()
                .put("path", "dummy.mmkv")
                .put("base64", Base64.encodeToString("mmkv".toByteArray(), Base64.NO_WRAP))))
            .toString()
        val backupFile = File(tempDir, "valid-native-types.mikubackup").apply {
            writeText(backup, Charsets.UTF_8)
        }

        val result = BackupManager.importFromFile(context, backupFile)

        assertTrue("Valid typed native backup should import, got $result", result is BackupManager.ImportResult.Success)
        assertTrue(routingPrefs.getBoolean("routing:profile-1", false))
        assertEquals(setOf("DIRECT"), routingPrefs.getStringSet("routing-policies:profile-1", emptySet()))
        assertEquals(12L, trafficPrefs.getLong("profile-1.upload", 0))
        assertEquals(34L, trafficPrefs.getLong("profile-1.download", 0))
        assertTrue(corePrefs.getBoolean("ipv6", false))
        assertEquals("DIRECT", choicePrefs.getString("exit:profile-1", null))
        assertEquals("true", overridePrefs.getString("extra.dns.append-system", null))
        assertEquals("AUTO", dnsPrefs.getString("dns_source", null))
        assertEquals("FAKE_IP", dnsOverridePrefs.getString("enhanced_mode", null))
        assertEquals("10.0.0.0/8", routePrefs.getString("addresses", null))
    }

    @Test
    fun backupRestoreRejectsMalformedGroupsBeforeOverwritingSettings() {
        installNativeProfileBridge()
        val prefs = context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE)
        prefs.edit().putString("groups", "[]").commit()
        val corruptNative = JSONObject()
            .put("version", 1)
            .put("stores", JSONObject().put(
                "mihomo_profiles",
                JSONObject().put("groups", JSONObject().put("t", "s").put("v", "{not-an-array")),
            ))
            .toString()
        val backup = JSONObject()
            .put("format", "mikuray-backup")
            .put("version", 1)
            .put("mihomo", corruptNative)
            .put("files", JSONArray().put(JSONObject()
                .put("path", "dummy.mmkv")
                .put("base64", Base64.encodeToString("mmkv".toByteArray(), Base64.NO_WRAP))))
            .toString()
        val backupFile = File(tempDir, "corrupt-groups.mikubackup").apply {
            writeText(backup, Charsets.UTF_8)
        }

        val result = BackupManager.importFromFile(context, backupFile)

        assertTrue("Malformed groups must fail import, got $result", result is BackupManager.ImportResult.Error)
        assertEquals("[]", prefs.getString("groups", null))
        assertEquals(0, ShadowMmkv.restoreCalls)
    }

    @Test
    fun backupRestoreRejectsMalformedHostsAndNameserverPolicyJson() {
        installNativeProfileBridge()
        val prefs = context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("extra.hosts", """{"ok.test":"1.2.3.4"}""")
            .putString("extra.dns.nameserver-policy", """{"+.ok.test":"1.1.1.1"}""")
            .commit()

        for (badKey in listOf("extra.hosts", "extra.dns.nameserver-policy")) {
            val corruptNative = JSONObject()
                .put("version", 1)
                .put("stores", JSONObject().put(
                    "miku_core_overrides",
                    JSONObject().put(badKey, JSONObject().put("t", "s").put("v", "{not-json")),
                ))
                .toString()
            val backup = JSONObject()
                .put("format", "mikuray-backup")
                .put("version", 1)
                .put("mihomo", corruptNative)
                .put("files", JSONArray().put(JSONObject()
                    .put("path", "dummy.mmkv")
                    .put("base64", Base64.encodeToString("mmkv".toByteArray(), Base64.NO_WRAP))))
                .toString()
            val backupFile = File(tempDir, "corrupt-$badKey.mikubackup").apply {
                writeText(backup, Charsets.UTF_8)
            }

            val result = BackupManager.importFromFile(context, backupFile)
            assertTrue("Malformed $badKey must fail import, got $result", result is BackupManager.ImportResult.Error)
        }
        assertEquals("""{"ok.test":"1.2.3.4"}""", prefs.getString("extra.hosts", null))
        assertEquals("""{"+.ok.test":"1.1.1.1"}""", prefs.getString("extra.dns.nameserver-policy", null))
        assertEquals(0, ShadowMmkv.restoreCalls)
    }

    @Test
    fun backupRestoreAcceptsBlankAndValidHostsAndNameserverPolicyJson() {
        val prefs = context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE)
        val validHosts = """{"a.test":"1.2.3.4"}"""
        val validPolicy = """{"+.a.test":"https://dns.example/dns-query"}"""
        val validNative = JSONObject()
            .put("version", 1)
            .put("stores", JSONObject().put(
                "miku_core_overrides",
                JSONObject()
                    .put("extra.hosts", JSONObject().put("t", "s").put("v", validHosts))
                    .put("extra.dns.nameserver-policy", JSONObject().put("t", "s").put("v", validPolicy)),
            ))
            .toString()

        com.mikubox.mihomo.core.BackupManager.import(context, validNative)
        assertEquals(validHosts, prefs.getString("extra.hosts", null))
        assertEquals(validPolicy, prefs.getString("extra.dns.nameserver-policy", null))
        assertEquals(
            "1.2.3.4",
            com.mikubox.mihomo.core.CoreOverrides.coreJson(context).getJSONObject("hosts").getString("a.test"),
        )
        assertEquals(
            "https://dns.example/dns-query",
            com.mikubox.mihomo.core.DnsOverrides.json(context).getJSONObject("nameserver-policy").getString("+.a.test"),
        )

        val blankNative = JSONObject()
            .put("version", 1)
            .put("stores", JSONObject().put(
                "miku_core_overrides",
                JSONObject()
                    .put("extra.hosts", JSONObject().put("t", "s").put("v", "  "))
                    .put("extra.dns.nameserver-policy", JSONObject().put("t", "s").put("v", "")),
            ))
            .toString()
        com.mikubox.mihomo.core.BackupManager.import(context, blankNative)
        assertEquals("  ", prefs.getString("extra.hosts", null))
        assertEquals("", prefs.getString("extra.dns.nameserver-policy", null))
    }

    @Test
    fun backupExportDeletesTempBannerAndSoundFilesOnSuccess() {
        val bannerUri = testUri("/banner.jpg")
        val soundUri = testUri("/sound.bin")
        val outUri = testUri("/out.mikubackup")
        val exported = ByteArrayOutputStream()
        ShadowMmkv.settings[AppConfig.PREF_CUSTOM_HOME_BANNER_URI] = bannerUri.toString()
        ShadowMmkv.settings[AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI] = soundUri.toString()
        val resolver = Shadows.shadowOf(context.contentResolver)
        resolver.registerInputStreamSupplier(bannerUri) {
            ByteArrayInputStream("banner-bytes".toByteArray(Charsets.UTF_8))
        }
        resolver.registerInputStreamSupplier(soundUri) {
            ByteArrayInputStream("sound-bytes".toByteArray(Charsets.UTF_8))
        }
        resolver.registerOutputStreamSupplier(outUri) { exported }

        BackupManager.exportTo(context, outUri)

        val doc = JSONObject(exported.toString(Charsets.UTF_8.name()))
        val files = doc.getJSONArray("files")
        val paths = (0 until files.length()).map { files.getJSONObject(it).getString("path") }
        assertTrue("Expected banner entry in export, got $paths", paths.any { it.startsWith("banners/") })
        assertTrue("Expected sound entry in export, got $paths", paths.any { it.startsWith("sounds/") })
        assertTrue("Temp backup files leaked on success: ${tempBackupTmpFiles()}", tempBackupTmpFiles().isEmpty())
    }

    @Test
    fun backupExportDeletesTempBannerAndSoundFilesOnFailure() {
        val bannerUri = testUri("/banner-fail.jpg")
        val soundUri = testUri("/sound-fail.bin")
        val outUri = testUri("/out-fail.mikubackup")
        val exported = ByteArrayOutputStream()
        ShadowMmkv.settings[AppConfig.PREF_CUSTOM_HOME_BANNER_URI] = bannerUri.toString()
        ShadowMmkv.settings[AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI] = soundUri.toString()
        val openCount = AtomicInteger()
        val failingStream = {
            openCount.incrementAndGet()
            object : InputStream() {
                private var calls = 0
                override fun read(): Int {
                    if (calls++ == 0) return 'x'.code
                    throw IOException("simulated read failure")
                }
            }
        }
        val resolver = Shadows.shadowOf(context.contentResolver)
        resolver.registerInputStreamSupplier(bannerUri, failingStream)
        resolver.registerInputStreamSupplier(soundUri, failingStream)
        resolver.registerOutputStreamSupplier(outUri) { exported }

        BackupManager.exportTo(context, outUri)

        assertEquals("Expected both banner and sound streams to be opened", 2, openCount.get())
        assertTrue("Temp backup files leaked on failure: ${tempBackupTmpFiles()}", tempBackupTmpFiles().isEmpty())
    }

    @Test
    fun subscriptionFetchRejectsOversizedStreamWithoutSavingPartialData() {
        val chunk = ByteArray(64 * 1024) { '#'.code.toByte() }
        withHttpServer(
            handler = { out ->
                out.write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nConnection: close\r\n\r\n".toByteArray())
                var sent = 0L
                val targetBytes = MAX_SUBSCRIPTION_BYTES + 128L * 1024L
                while (sent < targetBytes) {
                    val toWrite = minOf(chunk.size.toLong(), targetBytes - sent).toInt()
                    out.write(chunk, 0, toWrite)
                    sent += toWrite
                }
                out.flush()
            },
        ) { url, _ ->
            val profile = MihomoProfileStore.createSubscription(context, "Huge", url, 0)
            MihomoProfileStore.updateSubscription(context, profile, "rules: [MATCH,DIRECT]")
            val before = MihomoProfileStore.profiles(context).single { it.id == profile.id }.config
            try {
                MihomoSubscriptionUpdater.update(context, profile)
                fail("Expected oversized subscription response to fail")
            } catch (e: IllegalStateException) {
                assertTrue("Unexpected error message: ${e.message}", e.message.orEmpty().contains("limit", ignoreCase = true))
            }
            val after = MihomoProfileStore.profiles(context).single { it.id == profile.id }.config
            assertEquals("Existing config must stay intact on oversized response", before, after)
        }
    }

    @Test
    fun subscriptionFetchRejectsOversizedContentLengthBeforeBody() {
        withHttpServer(
            handler = { out ->
                val claimed = MAX_SUBSCRIPTION_BYTES + 1024L
                out.write(
                    "HTTP/1.1 200 OK\r\nContent-Length: $claimed\r\nConnection: close\r\n\r\n".toByteArray(),
                )
                out.flush()
            },
        ) { url, _ ->
            val profile = MihomoProfileStore.createSubscription(context, "HugeCL", url, 0)
            MihomoProfileStore.updateSubscription(context, profile, "rules: [MATCH,DIRECT]")
            try {
                MihomoSubscriptionUpdater.update(context, profile)
                fail("Expected oversized Content-Length subscription to fail")
            } catch (e: IllegalStateException) {
                assertTrue("Unexpected error message: ${e.message}", e.message.orEmpty().contains("limit", ignoreCase = true))
            }
        }
    }

    @Test
    fun subscriptionFetchRejectsFileRedirectWithoutClassCastException() {
        withHttpServer(
            handler = { out ->
                out.write(
                    "HTTP/1.1 302 Found\r\nLocation: file:///etc/passwd\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(),
                )
                out.flush()
            },
        ) { url, _ ->
            val profile = MihomoProfileStore.createSubscription(context, "FileRedirect", url, 0)
            try {
                MihomoSubscriptionUpdater.update(context, profile)
                fail("Expected file:// redirect to be rejected")
            } catch (e: IllegalStateException) {
                assertTrue("Unexpected message: ${e.message}", e.message.orEmpty().contains("file", ignoreCase = true))
            }
        }
    }

    @Test
    fun subscriptionFetchRejectsNonHttpInitialUrlWithoutClassCastException() {
        val profile = MihomoProfileStore.createSubscription(context, "FileInit", "file:///etc/passwd", 0)
        try {
            MihomoSubscriptionUpdater.update(context, profile)
            fail("Expected file:// initial URL to be rejected")
        } catch (e: IllegalStateException) {
            assertTrue("Unexpected message: ${e.message}", e.message.orEmpty().contains("file", ignoreCase = true))
        }
    }

    @Test
    fun webDavDownloadRejectsOversizedStreamAndLeavesNoPartialFile() {
        val chunk = ByteArray(64 * 1024) { 'w'.code.toByte() }
        withHttpServer(
            handler = { out ->
                out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nConnection: close\r\n\r\n".toByteArray())
                var sent = 0L
                val targetBytes = MAX_BACKUP_BYTES + 128L * 1024L
                while (sent < targetBytes) {
                    val toWrite = minOf(chunk.size.toLong(), targetBytes - sent).toInt()
                    out.write(chunk, 0, toWrite)
                    sent += toWrite
                }
                out.flush()
            },
        ) { url, _ ->
            val base = url.substringBeforeLast('/')
            WebDavManager.init(WebDavConfig(baseUrl = base, remoteBasePath = "", timeoutSeconds = 30L))
            val dest = File(tempDir, "webdav_oversized.mikubackup")
            val ok = runBlocking { WebDavManager.downloadFile("backup.mikubackup", dest) }
            assertFalse("Oversized WebDAV download must return false", ok)
            assertFalse("Partial WebDAV download file must not exist", dest.exists())
            assertTrue(
                "No temp WebDAV part files should remain",
                tempDir.listFiles()?.none { it.name.contains(".part_") } ?: true,
            )
        }
    }

    @Test
    fun webDavDownloadRejectsOversizedContentLengthAndLeavesNoPartialFile() {
        withHttpServer(
            handler = { out ->
                val claimed = MAX_BACKUP_BYTES + 1024L
                out.write("HTTP/1.1 200 OK\r\nContent-Length: $claimed\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
            },
        ) { url, _ ->
            val base = url.substringBeforeLast('/')
            WebDavManager.init(WebDavConfig(baseUrl = base, remoteBasePath = "", timeoutSeconds = 10L))
            val dest = File(tempDir, "webdav_huge_cl.mikubackup")
            val ok = runBlocking { WebDavManager.downloadFile("backup.mikubackup", dest) }
            assertFalse("Oversized Content-Length WebDAV download must return false", ok)
            assertFalse("Dest file must not exist", dest.exists())
        }
    }

    @Test
    fun profileImporterImportUriRejectsOversizedStream() {
        val readCounter = AtomicLong()
        val uri = testUri("/huge.yaml")
        val chunk = "# padding\n".repeat(800).toByteArray(Charsets.UTF_8)
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            repeatingInputStream(
                chunk = chunk,
                totalBytes = MAX_SUBSCRIPTION_BYTES + 128L * 1024L,
                readCounter = readCounter,
                failPastBytes = MAX_SUBSCRIPTION_BYTES + 1L,
            )
        }
        val beforeCount = MihomoProfileStore.profiles(context).size
        try {
            MihomoProfileImporter.importUri(context, uri)
            fail("Expected oversized importUri stream to fail")
        } catch (e: IllegalStateException) {
            assertTrue("Unexpected error message: ${e.message}", e.message.orEmpty().contains("limit", ignoreCase = true))
        }
        assertTrue("Read too many bytes: ${readCounter.get()}", readCounter.get() <= MAX_SUBSCRIPTION_BYTES + 1L)
        assertEquals("No profile should be saved on oversized import", beforeCount, MihomoProfileStore.profiles(context).size)
    }

    @Test
    fun subscriptionRedirectValidationBlocksHttpsDowngradeAndInvalidTargets() {
        val httpsOrigin = URL("https://example.test/sub/config.yaml")
        val httpOrigin = URL("http://example.test/sub/config.yaml")

        val rejected = listOf(
            "https_to_http" to (httpsOrigin to "http://example.test/sub/config.yaml"),
            "https_to_http_uppercase" to (httpsOrigin to "HTTP://example.test/sub/config.yaml"),
            "http_to_file" to (httpOrigin to "file:///etc/passwd"),
            "https_to_ftp" to (httpsOrigin to "ftp://example.test/config.yaml"),
            "http_to_javascript" to (httpOrigin to "javascript:alert(1)"),
            "http_blank_host" to (httpOrigin to "http:///path"),
            "https_blank_host" to (httpsOrigin to "https://"),
            "blank_location" to (httpsOrigin to "   "),
        )
        for ((label, pair) in rejected) {
            try {
                MihomoSubscriptionUpdater.resolveRedirectTarget(pair.first, pair.second)
                fail("Expected redirect case=$label (${pair.first} -> ${pair.second}) to be rejected")
            } catch (_: IllegalStateException) {
                // expected
            }
        }
        for (badInitial in listOf("http:///path", "https://", "file:///etc/passwd")) {
            try {
                MihomoSubscriptionUpdater.validateSubscriptionScheme(URL(badInitial))
                fail("Expected initial URL '$badInitial' to be rejected")
            } catch (_: IllegalStateException) {
                // expected
            }
        }

        assertEquals(
            URL("https://example.test/sub/next.yaml"),
            MihomoSubscriptionUpdater.resolveRedirectTarget(httpsOrigin, "next.yaml"),
        )
        assertEquals(
            URL("https://cdn.example.test/config.yaml"),
            MihomoSubscriptionUpdater.resolveRedirectTarget(httpOrigin, "https://cdn.example.test/config.yaml"),
        )
        assertEquals(
            URL("https://cdn.example.test/config.yaml"),
            MihomoSubscriptionUpdater.resolveRedirectTarget(httpsOrigin, "https://cdn.example.test/config.yaml"),
        )
    }

    @Test
    fun webDavDownloadSavesValidSmallFileWithoutLeavingTempFiles() {
        val payload = "valid-backup-payload".toByteArray(Charsets.UTF_8)
        withHttpServer(
            handler = { out ->
                out.write(
                    "HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n".toByteArray(),
                )
                out.write(payload)
                out.flush()
            },
        ) { url, _ ->
            val base = url.substringBeforeLast('/')
            WebDavManager.init(WebDavConfig(baseUrl = base, remoteBasePath = "", timeoutSeconds = 10L))
            val dest = File(tempDir, "webdav_valid.mikubackup")
            val ok = runBlocking { WebDavManager.downloadFile("backup.mikubackup", dest) }
            assertTrue("Valid WebDAV download should succeed", ok)
            assertEquals("valid-backup-payload", dest.readText(Charsets.UTF_8))
            assertTrue(
                "No temp WebDAV part files should remain",
                tempDir.listFiles()?.none { it.name.contains(".part_") } ?: true,
            )
        }
    }

    @Test
    fun webDavDownloadPreservesExistingDestFileOnFailure() {
        withHttpServer(
            handler = { out ->
                out.write("HTTP/1.1 500 Internal Server Error\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
            },
        ) { url, _ ->
            val base = url.substringBeforeLast('/')
            WebDavManager.init(WebDavConfig(baseUrl = base, remoteBasePath = "", timeoutSeconds = 10L))
            val dest = File(tempDir, "existing.mikubackup").apply {
                writeText("original-valid-backup", Charsets.UTF_8)
            }
            val ok = runBlocking { WebDavManager.downloadFile("backup.mikubackup", dest) }
            assertFalse("Failed WebDAV download must return false", ok)
            assertEquals("original-valid-backup", dest.readText(Charsets.UTF_8))
        }

        withHttpServer(
            handler = { out ->
                val claimed = MAX_BACKUP_BYTES + 1024L
                out.write("HTTP/1.1 200 OK\r\nContent-Length: $claimed\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
            },
        ) { url, _ ->
            val base = url.substringBeforeLast('/')
            WebDavManager.init(WebDavConfig(baseUrl = base, remoteBasePath = "", timeoutSeconds = 10L))
            val dest = File(tempDir, "existing_oversized.mikubackup").apply {
                writeText("original-valid-backup", Charsets.UTF_8)
            }
            val ok = runBlocking { WebDavManager.downloadFile("backup.mikubackup", dest) }
            assertFalse("Oversized WebDAV download must return false", ok)
            assertEquals("original-valid-backup", dest.readText(Charsets.UTF_8))
            assertTrue(
                "No temp WebDAV part files should remain",
                tempDir.listFiles()?.none { it.name.contains(".part_") } ?: true,
            )
        }
    }

    @Test
    fun profileImporterImportUriAcceptsValidSmallYamlAndRejectsUnreadableUri() {
        val validUri = testUri("/small.yaml")
        val yaml = "mode: rule\nrules:\n  - MATCH,DIRECT\n"
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(validUri) {
            ByteArrayInputStream(yaml.toByteArray(Charsets.UTF_8))
        }
        val imported = MihomoProfileImporter.importUri(context, validUri)
        assertEquals(yaml.trimEnd(), imported.config)

        val brokenUri = testUri("/broken.yaml")
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(brokenUri) {
            throw IOException("unreadable")
        }
        try {
            MihomoProfileImporter.importUri(context, brokenUri)
            fail("Expected unreadable URI to throw IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertEquals(context.getString(R.string.error_import_file_empty), e.message)
        }
    }
}
