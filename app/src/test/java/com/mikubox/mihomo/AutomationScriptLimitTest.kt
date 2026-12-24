package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.widget.EditText
import com.mikubox.mihomo.core.AutomationPreferences
import com.mikubox.mihomo.core.ScriptLibrary
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class AutomationScriptLimitTest {
    private lateinit var context: Application

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun scriptEditorAccepts200KiBAsciiAndCapsAt256KiB() {
        val editor = EditText(context).apply {
            filters = AutomationPreferences.scriptEditorFilters()
        }
        val ascii200k = "a".repeat(200 * 1024)
        editor.setText(ascii200k)
        assertEquals(200 * 1024, editor.text.length)

        val ascii300k = "a".repeat(300 * 1024)
        editor.setText(ascii300k)
        assertEquals(256 * 1024, editor.text.length)
    }

    @Test
    fun scriptLibraryEnforces256KiBUtf8ByteLimit() {
        val exactAscii = "a".repeat(256 * 1024)
        val saved = ScriptLibrary.save(context, null, "Exact256K", exactAscii)
        assertEquals(256 * 1024, saved.source.length)

        assertThrows(IllegalArgumentException::class.java) {
            ScriptLibrary.save(context, null, "OverAscii", "a".repeat(256 * 1024 + 1))
        }
        // 90_000 CJK chars = 270_000 UTF-8 bytes (> 256 KiB) despite being < 128k UTF-16 chars.
        assertThrows(IllegalArgumentException::class.java) {
            ScriptLibrary.save(context, null, "OverUtf8", "汉".repeat(90_000))
        }
    }
}
