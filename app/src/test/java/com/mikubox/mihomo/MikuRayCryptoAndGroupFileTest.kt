package com.mikubox.mihomo

import android.app.Application
import android.content.res.Configuration
import android.net.Uri
import com.miku.ray.BuildConfig
import com.miku.ray.R
import com.miku.ray.dto.entities.MikuRayExportPayload
import com.miku.ray.dto.entities.MikuRayExportedProfile
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.handler.MikuRayGroupFileManager
import com.miku.ray.ui.backup.BackupManager
import com.miku.ray.ui.weather.WeatherHelper
import com.miku.ray.util.MikuRayFileCrypto
import com.miku.ray.util.ThemeShareManager
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class MikuRayCryptoAndGroupFileTest {

    @Test
    fun groupFileRoundTripsThroughEncryptAndDecrypt() {
        val context = RuntimeEnvironment.getApplication()
        val payload = MikuRayExportPayload(
            type = MikuRayExportPayload.TYPE_GROUP,
            name = "Shared Group",
            profiles = listOf(
                MikuRayExportedProfile(
                    profile = ProfileItem(
                        remarks = "Node 1",
                        configType = EConfigType.SHADOWSOCKS,
                        server = "node.example",
                        serverPort = "443",
                        method = "aes-128-gcm",
                        password = "pw",
                    ),
                    raw = "mode: rule\n",
                ),
            ),
        )
        val file = MikuRayGroupFileManager.encryptPayloadToFile(context, payload, "pass123", "group/test")
        try {
            assertTrue(file.isFile)
            assertTrue("Expected .mikubox export extension, got ${file.name}", file.name.endsWith(".mikubox"))
            assertEquals("MikuBox", MikuRayGroupFileManager.sanitizeFileName("   "))
            val legacyFile = File(context.cacheDir, "legacy_import.mikuray")
            try {
                legacyFile.writeBytes(file.readBytes())
                val legacyRestored = MikuRayGroupFileManager.decryptPayloadFromFile(legacyFile.readBytes(), "pass123")
                assertEquals("Shared Group", legacyRestored.name)
            } finally {
                legacyFile.delete()
            }
            val restored = MikuRayGroupFileManager.decryptPayloadFromFile(file.readBytes(), "pass123")
            assertEquals("Shared Group", restored.name)
            assertEquals(listOf("Node 1"), restored.profiles.map { it.profile.remarks })
            assertEquals("mode: rule\n", restored.profiles.single().raw)
        } finally {
            file.delete()
        }
    }

    @Test
    fun brandingUsesMikuBoxForErrorsUserAgentAndStrings() {
        val context = RuntimeEnvironment.getApplication()
        var seenUserAgent: String? = null
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                seenUserAgent = chain.request().header("User-Agent")
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("{}".toResponseBody())
                    .build()
            }
            .build()
        assertEquals("{}", WeatherHelper.getBody("https://example.test/weather", client))
        assertEquals("MikuBox/${BuildConfig.VERSION_NAME} (Android)", seenUserAgent)

        val badJson = File(context.cacheDir, "bad_format_${System.nanoTime()}.json")
        badJson.writeText("""{"format":"unknown","version":1}""")
        try {
            val uri = Uri.fromFile(badJson)
            val themeErr = (ThemeShareManager.importFrom(context, uri) as ThemeShareManager.ImportResult.Error).message
            assertTrue("Theme error should reference MikuBox: $themeErr", themeErr.contains("MikuBox"))
            assertFalse("Theme error must not reference MikuRay: $themeErr", themeErr.contains("MikuRay"))

            val backupErr = (BackupManager.importFrom(context, uri) as BackupManager.ImportResult.Error).message
            assertTrue("Backup error should reference MikuBox: $backupErr", backupErr.contains("MikuBox"))
            assertFalse("Backup error must not reference MikuRay: $backupErr", backupErr.contains("MikuRay"))
        } finally {
            badJson.delete()
        }

        val locales = listOf(Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE, Locale("in"), Locale("ru"))
        for (locale in locales) {
            val cfg = Configuration(context.resources.configuration).apply { setLocale(locale) }
            val res = context.createConfigurationContext(cfg).resources
            val testBuildMsg = res.getString(R.string.test_build_info_message, "@channel")
            assertTrue("test_build_info_message[$locale] should say MikuBox: $testBuildMsg", testBuildMsg.contains("MikuBox"))
            assertFalse("test_build_info_message[$locale] must not say MikuRay: $testBuildMsg", testBuildMsg.contains("MikuRay"))
            val exportDesc = res.getString(R.string.mikuray_password_export_desc)
            assertTrue("export desc[$locale] should say .mikubox: $exportDesc", exportDesc.contains(".mikubox"))
            assertFalse("export desc[$locale] must not say .mikuray: $exportDesc", exportDesc.contains(".mikuray"))
            val importDesc = res.getString(R.string.mikuray_password_import_desc)
            assertTrue("import desc[$locale] should say .mikubox: $importDesc", importDesc.contains(".mikubox"))
            assertTrue("import desc[$locale] should mention legacy .mikuray: $importDesc", importDesc.contains(".mikuray"))
        }

        val badHeaderErr = assertThrows(MikuRayFileCrypto.MikuRayCryptoException::class.java) {
            MikuRayFileCrypto.decrypt("nope".toByteArray(), "pass123")
        }
        assertTrue("Crypto error should say .mikubox: ${badHeaderErr.message}", badHeaderErr.message.orEmpty().contains(".mikubox"))
    }

    @Test
    fun decryptExplicitlyRejectsTruncatedAndInvalidHeaderLengths() {
        val magic = byteArrayOf('M'.code.toByte(), 'K'.code.toByte(), 'R'.code.toByte(), 'Y'.code.toByte())
        val cases = listOf(
            "truncated" to (magic + byteArrayOf(1)),
            "zero salt" to (magic + byteArrayOf(1, 0, 12)),
            "oversized salt" to (magic + byteArrayOf(1, 0xFF.toByte(), 12)),
            "truncated after salt" to (magic + byteArrayOf(1, 4, 1, 2)),
            "zero iv" to (magic + byteArrayOf(1, 2, 1, 2, 0, 9)),
            "empty ciphertext" to (magic + byteArrayOf(1, 2, 1, 2, 2, 3, 4)),
        )
        for ((label, bytes) in cases) {
            val error = assertThrows("Expected explicit header error for $label", MikuRayFileCrypto.MikuRayCryptoException::class.java) {
                MikuRayGroupFileManager.decryptPayloadFromFile(bytes, "pass123")
            }
            assertTrue(
                "Expected explicit header message for $label, got: ${error.message}",
                (error.message.orEmpty().contains("header", ignoreCase = true) ||
                    error.message.orEmpty().contains("length", ignoreCase = true) ||
                    error.message.orEmpty().contains("corrupted", ignoreCase = true)) &&
                    !error.message.orEmpty().contains("wrong password", ignoreCase = true),
            )
        }
    }
}
