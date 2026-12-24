package com.mikubox.mihomo

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import com.miku.ray.util.Utils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class UtilsValidationTest {

    @Test
    fun isValidSubUrlChecksActualLoopbackHostInsteadOfSubstring() {
        assertFalse(Utils.isValidSubUrl("http://evil.example/sub?ref=127.0.0.1"))
        assertFalse(Utils.isValidSubUrl("http://127.0.0.1.evil.example/sub"))
        assertFalse(Utils.isValidSubUrl("http://evil.example/127.0.0.1"))

        assertTrue(Utils.isValidSubUrl("http://127.0.0.1:8080/sub"))
        assertTrue(Utils.isValidSubUrl("http://localhost:8080/sub"))
        assertTrue(Utils.isValidSubUrl("http://[::1]:8080/sub"))
        assertTrue(Utils.isValidSubUrl("http://192.168.1.1/sub"))
        assertTrue(Utils.isValidSubUrl("https://example.com/sub"))
    }

    @Test
    fun isPureIpAddressEnforcesIpv6HextetCount() {
        assertFalse(Utils.isPureIpAddress("1:2:3:4:5:6:7:8::9"))
        assertFalse(Utils.isPureIpAddress("1::2:3:4:5:6:7:8"))
        assertFalse(Utils.isPureIpAddress("1:2::3::4"))
        assertFalse(Utils.isPureIpAddress("2001:db8:1:2:3:4:5:6:7"))
        assertFalse(Utils.isPureIpAddress("1:2:3:4:5:6:7:"))

        assertTrue(Utils.isPureIpAddress("::"))
        assertTrue(Utils.isPureIpAddress("::1"))
        assertTrue(Utils.isPureIpAddress("2001:db8::1"))
        assertTrue(Utils.isPureIpAddress("[2001:db8::1]"))
        assertTrue(Utils.isPureIpAddress("2001:0db8:0000:0000:0000:0000:0000:0001"))
    }

    @Test
    fun getClipboardReturnsEmptyStringWhenEmpty() {
        val context = RuntimeEnvironment.getApplication()
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.clearPrimaryClip()
        assertEquals("", Utils.getClipboard(context))
    }
}
