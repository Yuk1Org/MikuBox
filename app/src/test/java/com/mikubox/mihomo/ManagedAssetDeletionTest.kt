package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.Base64
import com.miku.ray.AppConfig
import com.miku.ray.handler.MmkvManager
import com.miku.ray.util.ThemeShareManager
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.ByteArrayInputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.managed_assets_sandbox"],
)
class ManagedAssetDeletionTest {
    private lateinit var context: Application
    private val controllers = mutableListOf<ActivityController<*>>()

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        UiFeedbackShadowMmkv.reset()
        listOf("banners", "sounds", "custom_font").forEach { directory ->
            File(context.filesDir, directory).listFiles()?.forEach { it.deleteRecursively() }
        }
    }

    @After
    fun tearDown() {
        controllers.asReversed().forEach { controller ->
            runCatching { controller.pause().stop().destroy() }
        }
        controllers.clear()
        UiFeedbackShadowMmkv.reset()
    }

    private fun <T : android.app.Activity> launch(activityClass: Class<T>): T {
        val controller = Robolectric.buildActivity(activityClass).setup()
        controllers += controller
        return controller.get()
    }

    @Test
    fun themeImportDoesNotDeleteExternalBannerOrSoundFile() {
        val victimBanner = File(context.filesDir, "outside-banner.png").apply {
            writeText("keep-banner", Charsets.UTF_8)
        }
        val victimSound = File(context.filesDir, "outside-sound.ogg").apply {
            writeText("keep-sound", Charsets.UTF_8)
        }
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_HOME_BANNER_URI, Uri.fromFile(victimBanner).toString())
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI, Uri.fromFile(victimSound).toString())
        val document = JSONObject().apply {
            put("format", "mikuray-ui-theme")
            put("version", 1)
            put("settings", JSONObject())
            put("assets", JSONArray())
        }
        val uri = Uri.parse("content://com.mikubox.mihomo.test.managed_assets/theme.json")
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            ByteArrayInputStream(document.toString().toByteArray(Charsets.UTF_8))
        }

        val result = ThemeShareManager.importFrom(context, uri)

        assertTrue("Theme import should succeed, got $result", result is ThemeShareManager.ImportResult.Success)
        assertTrue("External banner file must survive theme import", victimBanner.isFile)
        assertTrue("External sound file must survive theme import", victimSound.isFile)
    }

    @Test
    fun managedBannerDeletionRemovesOnlyFilesInsideBannersDirectory() {
        val bannersDir = File(context.filesDir, "banners").apply { mkdirs() }
        val managed = File(bannersDir, "home_banner_old.gif").apply { writeText("managed") }
        val victim = File(context.filesDir, "outside-banner.png").apply { writeText("keep") }
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_HOME_BANNER_URI, Uri.fromFile(victim).toString())
        val activity = launch(com.miku.ray.ui.preference.activity.BannerSettingsActivity::class.java)
        val fragment = activity.supportFragmentManager.findFragmentById(R.id.settings_container)
            as com.miku.ray.ui.preference.activity.BannerSettingsActivity.BannerSettingsFragment
        val method = fragment.javaClass.getDeclaredMethod(
            "deleteOldFile",
            Context::class.java,
            String::class.java,
            kotlin.coroutines.Continuation::class.java,
        ).apply { isAccessible = true }

        kotlinx.coroutines.runBlocking {
            invokeSuspend(fragment, method, context, Uri.fromFile(victim).toString())
            invokeSuspend(fragment, method, context, Uri.fromFile(managed).toString())
        }

        assertTrue("External file must not be deleted", victim.isFile)
        assertFalse("Managed banner file should be deleted", managed.exists())
    }

    @Test
    fun managedSoundDeletionDeletesManagedFileAndNeverCallsProviderDelete() {
        val soundsDir = File(context.filesDir, "sounds").apply { mkdirs() }
        val managed = File(soundsDir, "connect_sound_old.m4a").apply { writeText("managed-sound") }
        val victimUri = Uri.parse("content://com.mikubox.mihomo.test.managed_assets/outside-sound")
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI, Uri.fromFile(managed).toString())
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_DISCONNECT_SOUND_URI, victimUri.toString())

        val activity = launch(com.miku.ray.ui.preference.activity.AlertSettingsActivity::class.java)
        val fragment = activity.supportFragmentManager.findFragmentById(R.id.settings_container)
            as com.miku.ray.ui.preference.activity.AlertSettingsActivity.AlertSettingsFragment
        val deletePref = fragment.findPreference<androidx.preference.Preference>("action_delete_custom_sounds")
        assertTrue("Delete custom sounds preference must exist", deletePref != null)
        deletePref!!.performClick()
        val dialog = ShadowDialog.getLatestDialog()
        assertTrue("Delete confirmation dialog must appear", dialog != null)
        dialog.findViewById<android.widget.Button>(android.R.id.button1).performClick()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline && managed.exists()) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20L)
        }
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertFalse("Managed sound file must be deleted", managed.exists())
        assertTrue(
            "Content provider delete must never be called for an old sound URI",
            Shadows.shadowOf(context.contentResolver).deletedUris.isEmpty(),
        )
    }

    @Test
    fun aboutThemeBannerDeletionPreservesExternalFileAndDeletesManagedFile() {
        val bannersDir = File(context.filesDir, "banners").apply { mkdirs() }
        val managed = File(bannersDir, "theme_banner_old.jpg").apply { writeText("managed") }
        val victim = File(context.filesDir, "outside-theme-banner.jpg").apply { writeText("keep") }
        val activity = launch(com.miku.ray.ui.preference.activity.AboutUpdateActivity::class.java)
        val fragment = activity.supportFragmentManager.findFragmentById(R.id.settings_container)
            as com.miku.ray.ui.preference.activity.AboutUpdateActivity.AboutUpdateFragment
        val method = fragment.javaClass.getDeclaredMethod(
            "deleteOldFile",
            Context::class.java,
            String::class.java,
            kotlin.coroutines.Continuation::class.java,
        ).apply { isAccessible = true }

        kotlinx.coroutines.runBlocking {
            invokeSuspend(fragment, method, context, Uri.fromFile(victim).toString())
            invokeSuspend(fragment, method, context, Uri.fromFile(managed).toString())
        }

        assertTrue("External theme banner must not be deleted", victim.isFile)
        assertFalse("Managed theme banner should be deleted", managed.exists())
    }

    @Test
    fun customCharacterDeleteDoesNotRemoveExternalFile() {
        val victim = File(context.filesDir, "outside-character.png").apply { writeText("keep") }
        val savedUri = Uri.fromFile(victim).toString()
        MmkvManager.encodeSettings(
            AppConfig.PREF_BANNER_SETTINGS_CHARACTER,
            com.miku.ray.ui.preference.BannerSettingsPreference.CUSTOM_VALUE,
        )
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_BANNER_SETTINGS_CHARACTER_URI, savedUri)
        val activity = launch(com.miku.ray.ui.preference.activity.SettingsActivity::class.java)
        val fragment = activity.supportFragmentManager.findFragmentById(R.id.settings_container)
            as com.miku.ray.ui.preference.activity.SettingsActivity.SettingsFragment
        val preference = fragment.findPreference<androidx.preference.Preference>(
            AppConfig.PREF_ACTION_DELETE_BANNER_SETTINGS_CHARACTER,
        )
        assertTrue("Delete custom character preference must exist", preference != null)
        preference!!.performClick()
        val dialog = ShadowDialog.getLatestDialog()
        assertTrue("Delete confirmation dialog must appear", dialog != null)
        dialog.findViewById<android.widget.Button>(android.R.id.button1).performClick()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue("External custom character file must not be deleted", victim.isFile)
    }

    private suspend fun invokeSuspend(target: Any, method: java.lang.reflect.Method, vararg args: Any?) {
        val deferred = kotlinx.coroutines.CompletableDeferred<Any?>()
        val continuation = object : kotlin.coroutines.Continuation<Any?> {
            override val context = kotlin.coroutines.EmptyCoroutineContext
            override fun resumeWith(result: Result<Any?>) {
                result.fold(deferred::complete, deferred::completeExceptionally)
            }
        }
        val result = method.invoke(target, *args, continuation)
        if (result !== kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED) {
            deferred.complete(result)
        }
        deferred.await()
    }
}
