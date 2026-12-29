package com.mikubox.mihomo

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.miku.ray.ui.main.MainActivity
import com.miku.ray.ui.preference.activity.UiSettingsActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.android.controller.ActivityController
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.main_thread_provider_io"],
)
class MainThreadProviderIoTest {
    private lateinit var context: Application
    private val controllers = mutableListOf<ActivityController<*>>()

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(context).grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        UiFeedbackShadowMmkv.reset()
        RecordingProvider.openThreads.clear()
        RecordingProvider.queryThreads.clear()
        RecordingProvider.openCount = 0
        Robolectric.setupContentProvider(RecordingProvider::class.java, RecordingProvider.AUTHORITY)
    }

    @After
    fun tearDown() {
        controllers.asReversed().forEach { runCatching { it.pause().stop().destroy() } }
        controllers.clear()
        UiFeedbackShadowMmkv.reset()
    }

    private fun <T : android.app.Activity> launch(activityClass: Class<T>): T {
        val controller = Robolectric.buildActivity(activityClass).setup()
        controllers += controller
        return controller.get()
    }

    @Test
    fun mainActivityReadsProviderStreamOffMainThread() {
        val uri = Uri.parse("content://${RecordingProvider.AUTHORITY}/config.yaml")
        val activity = launch(MainActivity::class.java)
        val method = MainActivity::class.java.getDeclaredMethod("readContentFromUri", Uri::class.java)
            .apply { isAccessible = true }

        method.invoke(activity, uri)
        waitUntil { RecordingProvider.openCount > 0 }

        assertTrue("Provider openInputStream must run off main thread", RecordingProvider.openThreads.isNotEmpty())
        assertFalse("Provider openInputStream ran on main thread", RecordingProvider.openThreads.any { it == mainThreadName() })
        assertTrue("Import should reach provider", RecordingProvider.openCount > 0)
    }

    @Test
    fun uiSettingsQueriesDisplayNameOffMainThread() {
        val uri = Uri.parse("content://${RecordingProvider.AUTHORITY}/font.ttf")
        val activity = launch(UiSettingsActivity::class.java)
        val fragment = activity.supportFragmentManager.findFragmentById(R.id.settings_container)
            as UiSettingsActivity.UiSettingsFragment
        val method = fragment.javaClass.getDeclaredMethod(
            "queryDisplayName",
            android.content.Context::class.java,
            Uri::class.java,
            kotlin.coroutines.Continuation::class.java,
        ).apply { isAccessible = true }

        val name = runBlocking { invokeSuspend(fragment, method, context, uri) } as String?

        assertEquals("font.ttf", name)
        assertTrue("Provider query must run off main thread", RecordingProvider.queryThreads.isNotEmpty())
        assertFalse("Provider query ran on main thread", RecordingProvider.queryThreads.any { it == mainThreadName() })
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

    private fun mainThreadName(): String = Looper.getMainLooper().thread.name

    private fun waitUntil(timeoutMs: Long = 3000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20L)
        }
        throw AssertionError("Timed out after ${timeoutMs}ms waiting for condition")
    }

    class RecordingProvider : ContentProvider() {
        companion object {
            const val AUTHORITY = "com.mikubox.mihomo.test.main_thread_provider_io"
            val openThreads = java.util.Collections.synchronizedList(mutableListOf<String>())
            val queryThreads = java.util.Collections.synchronizedList(mutableListOf<String>())
            @Volatile var openCount = 0
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            queryThreads += Thread.currentThread().name
            return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply {
                addRow(arrayOf(uri.lastPathSegment ?: "font.ttf"))
            }
        }

        override fun getType(uri: Uri): String? = "application/octet-stream"

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            openThreads += Thread.currentThread().name
            openCount += 1
            val file = File(context?.cacheDir, "provider-${System.nanoTime()}.yaml")
            file.writeText("proxies: []\n")
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }
}
