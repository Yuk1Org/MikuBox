package com.mikubox.mihomo

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.miku.ray.AppConfig
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.SettingsManager
import com.miku.ray.util.CustomFontManager
import com.miku.ray.util.LauncherAliasSwitcher
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.reset_settings_sandbox"],
)
class ResetAllSettingsResourcesTest {
    private lateinit var context: Application

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        UiFeedbackShadowMmkv.reset()
        listOf("banners", "sounds", "custom_font").forEach { name ->
            val dir = File(context.filesDir, name).apply { mkdirs() }
            dir.listFiles()?.forEach { it.deleteRecursively() }
        }
        CustomFontManager.clearFont(context)
    }

    @After
    fun tearDown() {
        UiFeedbackShadowMmkv.reset()
        CustomFontManager.clearFont(context)
    }

    @Test
    fun resetAllSettingsClearsManagedResourcesFontCacheAndRestoresDefaultLauncherAlias() {
        val banner = File(File(context.filesDir, "banners").apply { mkdirs() }, "home.png")
            .apply { writeBytes("banner".toByteArray()) }
        val sound = File(File(context.filesDir, "sounds").apply { mkdirs() }, "connect.ogg")
            .apply { writeBytes("sound".toByteArray()) }
        val font = File(File(context.filesDir, "custom_font").apply { mkdirs() }, "font.ttf")
            .apply { writeBytes("font".toByteArray()) }

        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_HOME_BANNER_URI, banner.toURI().toString())
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI, sound.toURI().toString())
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_CUSTOM_NAME, "Custom Font")
        MmkvManager.encodeServerConfig(
            "kept-profile",
            ProfileItem(
                remarks = "Kept",
                configType = EConfigType.SHADOWSOCKS,
                server = "kept.example",
                serverPort = "443",
                method = "aes-128-gcm",
            ),
        )
        LauncherAliasSwitcher.applyIconVariant(context, AppConfig.APP_ICON_MIKU_TEAL)
        LauncherAliasSwitcher.applyNameVariant(context, AppConfig.APP_NAME_MIKU1)
        val pm = context.packageManager
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            pm.getComponentEnabledSetting(
                ComponentName(context.packageName, "com.miku.ray.ui.LauncherMikuTealMiku1"),
            ),
        )

        SettingsManager.resetAllSettings(context)

        assertFalse("Banner file must be removed by reset", banner.exists())
        assertFalse("Sound file must be removed by reset", sound.exists())
        assertFalse("Font file must be removed by reset", font.exists())
        assertNull("Font cache must be cleared", CustomFontManager.getFontFile(context))
        assertNull("Font display name must be cleared", CustomFontManager.getFontDisplayName())
        assertEquals(
            "Server profiles must survive resetting settings",
            "Kept",
            MmkvManager.decodeServerConfig("kept-profile")?.remarks,
        )
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            pm.getComponentEnabledSetting(
                ComponentName(context.packageName, "com.miku.ray.ui.LauncherDefaultDefault"),
            ),
        )
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            pm.getComponentEnabledSetting(
                ComponentName(context.packageName, "com.miku.ray.ui.LauncherMikuTealMiku1"),
            ),
        )
    }
}
