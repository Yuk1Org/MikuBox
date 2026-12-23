package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.Base64
import com.miku.ray.AppConfig
import com.miku.ray.dto.entities.WebDavConfig
import com.miku.ray.handler.WebDavManager
import com.miku.ray.ui.backup.BackupManager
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

    companion object {
        val settings = mutableMapOf<String, String>()
        var backupCalls = 0
        var restoreCalls = 0
        var lastRestoredFiles = emptyMap<String, ByteArray>()

        fun reset() {
            settings.clear()
            backupCalls = 0
            restoreCalls = 0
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
            // Return 0 so callers stop before UI/service re-initialization in JVM unit tests.
            return 0L
        }
    }
}

private fun testUri(path: String): Uri = Uri.parse("content://$PROVIDER_AUTHORITY$path")

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, shadows = [ShadowMmkv::class])
class BackupAndImportSecurityTest {
    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        ShadowMmkv.reset()
        tempDir = File(context.cacheDir, "sec_test_${System.nanoTime()}").apply { mkdirs() }
        cleanupBackupTempFiles()
    }

    @After
    fun tearDown() {
        cleanupBackupTempFiles()
        tempDir.deleteRecursively()
        ShadowMmkv.reset()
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
        val backupFile = File(tempDir, "valid.mikubackup").apply {
            writeText(backupJson("sub/valid_store" to expected), Charsets.UTF_8)
        }
        val result = BackupManager.importFromFile(context, backupFile)
        assertTrue(result is BackupManager.ImportResult.Error)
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
