package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Looper
import com.miku.ray.AppConfig
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.preference.activity.AboutUpdateActivity
import com.miku.ray.ui.preference.activity.AlertSettingsActivity
import com.miku.ray.ui.preference.activity.BannerSettingsActivity
import com.miku.ray.ui.preference.activity.SettingsActivity
import com.miku.ray.util.CustomFontManager
import com.miku.ray.util.ManagedAssetFiles
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.bounded_asset_import"],
)
class BoundedAssetImportTest {
    private lateinit var context: Application
    private val controllers = mutableListOf<ActivityController<*>>()

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        UiFeedbackShadowMmkv.reset()
        listOf(ManagedAssetFiles.BANNERS, ManagedAssetFiles.SOUNDS, ManagedAssetFiles.CUSTOM_FONT).forEach { name ->
            File(context.filesDir, name).listFiles()?.forEach { it.deleteRecursively() }
        }
    }

    @After
    fun tearDown() {
        org.robolectric.shadows.ShadowMediaPlayer.resetStaticState()
        controllers.asReversed().forEach { runCatching { it.pause().stop().destroy() } }
        controllers.clear()
        UiFeedbackShadowMmkv.reset()
    }

    private fun boundedStream(
        chunkSize: Int,
        totalBytes: Long,
        maxBytes: Long,
        counter: AtomicLong,
    ): InputStream = object : InputStream() {
        private var sent = 0L
        private val chunk = ByteArray(chunkSize) { 'x'.code.toByte() }

        override fun read(): Int {
            val single = ByteArray(1)
            return read(single, 0, 1).takeIf { it > 0 }?.let { single[0].toInt() and 0xFF } ?: -1
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (sent >= totalBytes) return -1
            val remaining = totalBytes - sent
            val copy = minOf(len.toLong(), remaining, chunk.size.toLong()).toInt()
            System.arraycopy(chunk, 0, b, off, copy)
            sent += copy
            val read = counter.addAndGet(copy.toLong())
            if (read > maxBytes + 1L) throw AssertionError("Read past cap: $read > ${maxBytes + 1L}")
            return copy
        }
    }

    private fun register(path: String, stream: () -> InputStream): Uri {
        val uri = Uri.parse("content://com.mikubox.mihomo.test.bounded_asset_import$path")
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(uri, stream)
        return uri
    }

    private suspend fun invokeSuspend(target: Any, method: java.lang.reflect.Method, vararg args: Any?): Any? {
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
        return deferred.await()
    }

    private fun <T : android.app.Activity> launch(activityClass: Class<T>): T {
        val controller = Robolectric.buildActivity(activityClass).setup()
        controllers += controller
        return controller.get()
    }

    @Test
    fun oversizedBannerIsRejectedAtCapWithoutFiles() {
        val counter = AtomicLong()
        val max = ManagedAssetFiles.MAX_IMAGE_BYTES
        val uri = register("/oversized-banner.gif") {
            boundedStream(64 * 1024, max + 1024 * 1024, max, counter)
        }
        val activity = launch(BannerSettingsActivity::class.java)
        val fragment = activity.supportFragmentManager.findFragmentById(R.id.settings_container)
            as BannerSettingsActivity.BannerSettingsFragment
        val method = fragment.javaClass.getDeclaredMethod(
            "saveBannerFile",
            Context::class.java,
            Uri::class.java,
            String::class.java,
            String::class.java,
            kotlin.coroutines.Continuation::class.java,
        ).apply { isAccessible = true }

        val outcome = runCatching {
            kotlinx.coroutines.runBlocking { invokeSuspend(fragment, method, context, uri, "banner_", "gif") as Uri }
        }

        assertTrue("Oversized banner must fail", outcome.isFailure)
        assertTrue("Read past cap: ${counter.get()}", counter.get() <= max + 1L)
        assertTrue(
            "No partial banner files may remain",
            File(context.filesDir, ManagedAssetFiles.BANNERS).listFiles().isNullOrEmpty(),
        )

        val validUri = register("/valid-banner.gif") { java.io.ByteArrayInputStream("gif-bytes".toByteArray()) }
        val savedUri = kotlinx.coroutines.runBlocking {
            invokeSuspend(fragment, method, context, validUri, "banner_", "gif") as Uri
        }
        val savedFile = File(savedUri.path.orEmpty())
        assertTrue("Valid banner must be saved inside banners/", savedFile.isFile)
        assertEquals("gif-bytes", savedFile.readText())
    }

    @Test
    fun oversizedThemeBannerIsRejectedAtCapWithoutFiles() {
        val counter = AtomicLong()
        val max = ManagedAssetFiles.MAX_IMAGE_BYTES
        val uri = register("/oversized-theme-banner.jpg") {
            boundedStream(64 * 1024, max + 1024 * 1024, max, counter)
        }
        val activity = launch(AboutUpdateActivity::class.java)
        val fragment = activity.supportFragmentManager.findFragmentById(R.id.settings_container)
            as AboutUpdateActivity.AboutUpdateFragment
        val method = fragment.javaClass.getDeclaredMethod(
            "saveBannerFile",
            Context::class.java,
            Uri::class.java,
            String::class.java,
            String::class.java,
            kotlin.coroutines.Continuation::class.java,
        ).apply { isAccessible = true }

        val outcome = runCatching {
            kotlinx.coroutines.runBlocking {
                invokeSuspend(fragment, method, context, uri, "theme_banner_", "jpg") as Uri
            }
        }

        assertTrue("Oversized theme banner must fail", outcome.isFailure)
        assertTrue("Read past cap: ${counter.get()}", counter.get() <= max + 1L)
        assertTrue(
            "No partial theme banner files may remain",
            File(context.filesDir, ManagedAssetFiles.BANNERS).listFiles().isNullOrEmpty(),
        )

        val validUri = register("/valid-theme-banner.jpg") { java.io.ByteArrayInputStream("jpg-bytes".toByteArray()) }
        val savedUri = kotlinx.coroutines.runBlocking {
            invokeSuspend(fragment, method, context, validUri, "theme_banner_", "jpg") as Uri
        }
        val savedFile = File(savedUri.path.orEmpty())
        assertTrue("Valid theme banner must be saved inside banners/", savedFile.isFile)
        assertEquals("jpg-bytes", savedFile.readText())
    }

    @Test
    fun oversizedCustomCharacterPreservesExistingFile() {
        val bannerDir = File(context.filesDir, ManagedAssetFiles.BANNERS).apply { mkdirs() }
        val existing = File(bannerDir, "settings_character_old.image").apply { writeText("old") }
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_BANNER_SETTINGS_CHARACTER_URI, Uri.fromFile(existing).toString())
        val counter = AtomicLong()
        val max = ManagedAssetFiles.MAX_IMAGE_BYTES
        val uri = register("/oversized-character.png") {
            boundedStream(64 * 1024, max + 1024 * 1024, max, counter)
        }
        val activity = launch(SettingsActivity::class.java)
        val fragment = activity.supportFragmentManager.findFragmentById(R.id.settings_container)
            as SettingsActivity.SettingsFragment
        val method = fragment.javaClass.getDeclaredMethod(
            "saveCustomBannerCharacter",
            Context::class.java,
            Uri::class.java,
        ).apply { isAccessible = true }

        val saved = try {
            method.invoke(fragment, context, uri) as? String
        } catch (error: java.lang.reflect.InvocationTargetException) {
            throw error.cause ?: error
        }

        assertTrue("Oversized custom character must be rejected", saved == null)
        assertTrue("Previous custom character must survive", existing.isFile)
        assertEquals("old", existing.readText())
        assertTrue("Read past cap: ${counter.get()}", counter.get() <= max + 1L)

        val validUri = register("/valid-character.png") { java.io.ByteArrayInputStream("new-char".toByteArray()) }
        val validSaved = try {
            method.invoke(fragment, context, validUri) as? String
        } catch (error: java.lang.reflect.InvocationTargetException) {
            throw error.cause ?: error
        }
        assertTrue("Valid custom character must return a file URI", validSaved != null)
        val newFile = File(Uri.parse(validSaved!!).path.orEmpty())
        assertTrue("New custom character file must exist", newFile.isFile)
        assertEquals("new-char", newFile.readText())
        assertTrue("Old managed character file must be replaced", !existing.exists())
    }

    @Test
    fun oversizedSoundPreservesExistingSoundAndPreference() {
        val soundDir = File(context.filesDir, ManagedAssetFiles.SOUNDS).apply { mkdirs() }
        val existing = File(soundDir, "connect_sound_old.m4a").apply { writeBytes("old-sound".toByteArray()) }
        MmkvManager.encodeSettings(
            AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI,
            Uri.fromFile(existing).toString(),
        )
        val counter = AtomicLong()
        val max = ManagedAssetFiles.MAX_SOUND_BYTES
        val uri = register("/oversized-sound.m4a") {
            boundedStream(64 * 1024, max + 1024 * 1024, max, counter)
        }
        val activity = launch(AlertSettingsActivity::class.java)
        val fragment = activity.supportFragmentManager.findFragmentById(R.id.settings_container)
            as AlertSettingsActivity.AlertSettingsFragment
        val method = fragment.javaClass.getDeclaredMethod(
            "saveCustomSound",
            Uri::class.java,
            String::class.java,
            String::class.java,
        ).apply { isAccessible = true }

        org.robolectric.shadows.ShadowToast.reset()
        method.invoke(fragment, uri, AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI, "connect_sound_")
        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            counter.get() > 0L &&
                latestToastText() == activity.getString(R.string.custom_sound_invalid)
        }

        assertEquals(
            "Only the existing sound must remain (no orphaned partial file)",
            listOf(existing.name),
            soundDir.listFiles()?.map { it.name }.orEmpty(),
        )
        assertTrue("Existing sound must survive", existing.isFile)
        assertEquals("old-sound", existing.readText())
        assertEquals(
            "Old sound preference must remain",
            Uri.fromFile(existing).toString(),
            MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI),
        )
        assertTrue("Read past cap: ${counter.get()}", counter.get() <= max + 1L)

        // Positive control: a valid sound replaces the old managed file and updates the preference.
        org.robolectric.shadows.ShadowMediaPlayer.setMediaInfoProvider {
            org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(1_000, 0)
        }
        org.robolectric.shadows.ShadowToast.reset()
        val validUri = register("/valid-sound.m4a") { java.io.ByteArrayInputStream("new-sound".toByteArray()) }
        method.invoke(fragment, validUri, AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI, "connect_sound_")
        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            latestToastText() == activity.getString(R.string.custom_sound_added)
        }
        val updatedUri = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_CONNECT_SOUND_URI)
        assertTrue("Valid sound must update preference", !updatedUri.isNullOrBlank() && updatedUri != Uri.fromFile(existing).toString())
        val newSound = File(Uri.parse(updatedUri).path.orEmpty())
        assertTrue("Valid sound file must be finalized on disk", newSound.isFile)
        assertEquals("new-sound", newSound.readText())
        assertTrue("Previous managed sound must be removed after valid import", !existing.exists())
        assertEquals(listOf(newSound.name), soundDir.listFiles()?.map { it.name }.orEmpty())
    }

    private fun latestToastText(): String? {
        val raw = org.robolectric.shadows.ShadowToast.getTextOfLatestToast()
        if (!raw.isNullOrEmpty()) return raw
        val toastView = org.robolectric.shadows.ShadowToast.getLatestToast()?.view ?: return null
        val texts = mutableListOf<String>()
        fun collect(view: android.view.View) {
            if (view is android.widget.TextView && !view.text.isNullOrBlank()) texts.add(view.text.toString())
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) collect(view.getChildAt(i))
            }
        }
        collect(toastView)
        return texts.joinToString(" ").takeIf { it.isNotBlank() }
    }

    private fun waitUntil(timeoutMs: Long = 3_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20L)
        }
        throw AssertionError("Timed out after ${timeoutMs}ms waiting for condition")
    }

    @Test
    fun oversizedCustomFontPreservesExistingFontAndPreference() {
        val fontDir = File(context.filesDir, ManagedAssetFiles.CUSTOM_FONT).apply { mkdirs() }
        val existing = File(fontDir, "font.ttf").apply { writeBytes("old-font".toByteArray()) }
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_CUSTOM_NAME, "Old Font")
        val counter = AtomicLong()
        val max = ManagedAssetFiles.MAX_FONT_BYTES
        val uri = register("/oversized-font.ttf") {
            boundedStream(64 * 1024, max + 1024 * 1024, max, counter)
        }

        val saved = CustomFontManager.saveFontFile(context, uri, "Oversized.ttf")

        assertTrue("Oversized font must be rejected", saved == null)
        assertTrue("Existing font must survive", existing.isFile)
        assertEquals("old-font", existing.readText())
        assertEquals("Old Font", MmkvManager.decodeSettingsString(AppConfig.PREF_APP_FONT_CUSTOM_NAME))
        assertTrue("Read past cap: ${counter.get()}", counter.get() <= max + 1L)
    }
}
