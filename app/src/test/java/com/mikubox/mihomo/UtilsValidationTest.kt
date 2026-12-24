package com.mikubox.mihomo

import android.app.Application
import com.miku.ray.util.Utils
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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
}
