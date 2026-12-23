package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.net.Uri
import com.miku.ray.AppConfig
import com.miku.ray.handler.MmkvManager
import com.miku.ray.util.ThemeShareManager
import com.tencent.mmkv.MMKV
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong

private const val MAX_THEME_BYTES = 50L * 1024L * 1024L
private const val THEME_TEST_AUTHORITY = "com.mikubox.mihomo.test.bounded_theme"

@Implements(MMKV::class)
class BoundedThemeShadowMmkv {
    @RealObject
    lateinit var realObject: MMKV

    private fun store(): MutableMap<String, Any?> {
        val id = instanceIds[realObject] ?: DEFAULT_ID
        return stores.getOrPut(id) { mutableMapOf() }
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

    @Implementation
    fun removeValueForKey(key: String) {
        store().remove(key)
    }

    companion object {
        private const val DEFAULT_ID = "DEFAULT"
        private val stores = mutableMapOf<String, MutableMap<String, Any?>>()
        private val instanceIds = java.util.WeakHashMap<MMKV, String>()

        fun reset() {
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

private fun themeTestUri(path: String): Uri = Uri.parse("content://$THEME_TEST_AUTHORITY$path")

// Dedicated instrumentedPackages marker forces an isolated Robolectric Sandbox
// so MmkvManager's lazy MMKV singletons never leak a shadow between test classes.
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28],
    application = Application::class,
    shadows = [BoundedThemeShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.bounded_theme_sandbox"],
)
class BoundedThemeImportTest {
    private lateinit var context: Context

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        BoundedThemeShadowMmkv.reset()
    }

    @After
    fun tearDown() {
        BoundedThemeShadowMmkv.reset()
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
                totalBytes = MAX_THEME_BYTES + 1024L * 1024L,
                readCounter = readCounter,
                failPastBytes = MAX_THEME_BYTES + 1L,
            )
        }

        val result = ThemeShareManager.importFrom(context, uri)

        assertTrue("Expected Error for oversized theme stream, got $result", result is ThemeShareManager.ImportResult.Error)
        val message = (result as ThemeShareManager.ImportResult.Error).message
        assertTrue("Expected size limit message, got $message", message.contains("size limit", ignoreCase = true))
        assertTrue(
            "Read too many bytes: ${readCounter.get()}",
            readCounter.get() <= MAX_THEME_BYTES + 1L,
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
