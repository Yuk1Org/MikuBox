package com.mikubox.mihomo

import android.app.Application
import com.miku.ray.dto.entities.MikuRayExportPayload
import com.miku.ray.dto.entities.MikuRayExportedProfile
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.handler.MikuRayGroupFileManager
import com.miku.ray.util.MikuRayFileCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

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
            val restored = MikuRayGroupFileManager.decryptPayloadFromFile(file.readBytes(), "pass123")
            assertEquals("Shared Group", restored.name)
            assertEquals(listOf("Node 1"), restored.profiles.map { it.profile.remarks })
            assertEquals("mode: rule\n", restored.profiles.single().raw)
        } finally {
            file.delete()
        }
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
                error.message.orEmpty().contains("header", ignoreCase = true) ||
                    error.message.orEmpty().contains("length", ignoreCase = true) ||
                    error.message.orEmpty().contains("corrupted", ignoreCase = true) && !error.message.orEmpty().contains("wrong password"),
            )
        }
    }
}
