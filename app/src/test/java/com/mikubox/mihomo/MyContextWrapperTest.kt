package com.mikubox.mihomo

import android.app.Application
import android.content.res.Configuration
import android.os.LocaleList
import com.miku.ray.util.MyContextWrapper
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class MyContextWrapperTest {
    private lateinit var originalLocales: LocaleList
    private lateinit var originalDefault: LocaleList

    @Before
    fun setUp() {
        val base = RuntimeEnvironment.getApplication()
        originalLocales = base.resources.configuration.locales
        originalDefault = LocaleList.getDefault()
        val english = Configuration(base.resources.configuration).apply {
            setLocales(LocaleList(Locale.ENGLISH))
        }
        @Suppress("DEPRECATION")
        base.resources.updateConfiguration(english, base.resources.displayMetrics)
    }

    @After
    fun tearDown() {
        val base = RuntimeEnvironment.getApplication()
        val restore = Configuration(base.resources.configuration).apply {
            setLocales(originalLocales)
        }
        @Suppress("DEPRECATION")
        base.resources.updateConfiguration(restore, base.resources.displayMetrics)
        LocaleList.setDefault(originalDefault)
    }

    @Test
    fun wrapAppliesRequestedLocaleWithoutMutatingCallerConfiguration() {
        val base = RuntimeEnvironment.getApplication()
        val wrapped = MyContextWrapper.wrap(base, Locale.FRENCH)

        assertEquals(Locale.FRENCH, wrapped.resources.configuration.locales[0])
        assertEquals(Locale.ENGLISH, base.resources.configuration.locales[0])
    }
}
