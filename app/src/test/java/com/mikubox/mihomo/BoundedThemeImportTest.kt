package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.net.Uri
import com.miku.ray.AppConfig
import com.miku.ray.handler.MmkvManager
import com.miku.ray.util.ThemeShareManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong

private const val THEME_TEST_AUTHORITY = "com.mikubox.mihomo.test.bounded_theme"

private fun themeTestUri(path: String): Uri = Uri.parse("content://$THEME_TEST_AUTHORITY$path")

// Dedicated instrumentedPackages marker forces an isolated Robolectric Sandbox
// so MmkvManager's lazy MMKV singletons never leak a shadow between test classes.
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28],
    application = Application::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.bounded_theme_sandbox"],
)
class BoundedThemeImportTest {
    private lateinit var context: Context

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        UiFeedbackShadowMmkv.reset()
    }

    @After
    fun tearDown() {
        UiFeedbackShadowMmkv.reset()
    }

    private fun repeatingInputStream(
        chunk: ByteArray,
        totalBytes: Long,
        readCounter: AtomicLong,
        failPastBytes: Long,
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
            if (totalRead > failPastBytes) {
                throw AssertionError("Stream was read past cap: $totalRead > $failPastBytes")
            }
            return toCopy
        }
    }

    @Test
    fun themeImportStopsReadingOversizedStreamAtCap() {
        val readCounter = AtomicLong()
        val uri = themeTestUri("/oversized.mikutheme")
        val chunk = ByteArray(8192) { 'a'.code.toByte() }
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            repeatingInputStream(
                chunk = chunk,
                totalBytes = ThemeShareManager.MAX_THEME_FILE_BYTES + 1024L * 1024L,
                readCounter = readCounter,
                failPastBytes = ThemeShareManager.MAX_THEME_FILE_BYTES + 1L,
            )
        }

        val result = ThemeShareManager.importFrom(context, uri)

        assertTrue("Expected Error for oversized theme stream, got $result", result is ThemeShareManager.ImportResult.Error)
        val message = (result as ThemeShareManager.ImportResult.Error).message
        assertTrue("Expected size limit message, got $message", message.contains("size limit", ignoreCase = true))
        assertTrue(
            "Read too many bytes: ${readCounter.get()}",
            readCounter.get() <= ThemeShareManager.MAX_THEME_FILE_BYTES + 1L,
        )
    }

    @Test
    fun themeImportPreservesMultibyteUtf8AcrossReadBufferBoundaries() {
        val header =
            "{\"format\":\"mikuray-ui-theme\",\"version\":1,\"settings\":{" +
                "\"${AppConfig.PREF_CUSTOM_APP_NAME}\":{\"type\":\"string\",\"value\":\""
        val headerBytes = header.toByteArray(Charsets.UTF_8).size
        // Place the first byte of a 4-byte UTF-8 emoji at offset 65534 so its
        // bytes straddle the 64 KiB reader chunk boundary (bytes 65536..65537).
        val boundaryOffset = 64 * 1024 - 2
        val padding = "p".repeat(boundaryOffset - headerBytes)
        val suffix = "😀米库盒子-テスト\"}}}"
        val expectedName = padding + suffix.substring(0, suffix.indexOf('"'))
        val payload = (header + expectedName + "\"}}}").toByteArray(Charsets.UTF_8)
        val emojiStart = headerBytes + padding.length
        assertEquals("Emoji must straddle the 64 KiB chunk boundary", 64 * 1024 - 2, emojiStart)

        val uri = themeTestUri("/multibyte.mikutheme")
        // Deliver the payload in small slices so multi-byte sequences also split
        // across individual read() calls, not only across reader chunks.
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            object : InputStream() {
                private val source = ByteArrayInputStream(payload)
                private val slice = ByteArray(7)

                override fun read(): Int = source.read()

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val cap = minOf(len, slice.size)
                    val read = source.read(slice, 0, cap)
                    if (read <= 0) return read
                    System.arraycopy(slice, 0, b, off, read)
                    return read
                }
            }
        }

        val result = ThemeShareManager.importFrom(context, uri)

        assertTrue("Expected valid theme import to succeed, got $result", result is ThemeShareManager.ImportResult.Success)
        assertEquals(expectedName, MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_APP_NAME))
    }
}
