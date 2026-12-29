package com.mikubox.mihomo

import android.app.Application
import androidx.work.WorkManager
import com.miku.ray.handler.MmkvManager
import com.miku.ray.util.CrashHandler
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowApplication

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [31],
    application = Application::class,
    shadows = [Round4ShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.crash_handler_work_manager"],
)
class CrashHandlerWorkManagerTest {
    @Test
    fun mikuAppBootFinishesWorkManagerStartupAndRestoresUncaughtHandler() {
        val context = RuntimeEnvironment.getApplication()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Round4ShadowMmkv.reset()
        ShadowApplication.setProcessName(context.packageName)
        preloadRobolectricSqlite()
        try {
            val app = android.app.Instrumentation.newApplication(MikuApp::class.java, context) as MikuApp
            app.onCreate()
            assertTrue(
                "MikuApp.onCreate must install CrashHandler",
                Thread.getDefaultUncaughtExceptionHandler() === CrashHandler,
            )
            assertTrue(WorkManager.isInitialized())
            awaitWorkManagerStartup(context)
            val infos = WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork("crash-handler-work-manager")
                .get(10, TimeUnit.SECONDS)
            assertTrue(infos.isEmpty())
            assertTrue(MmkvManager.decodeSettingsBool("category_style_seeded", false))
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        }
        assertSame(previousHandler, Thread.getDefaultUncaughtExceptionHandler())
        assertFalse(Thread.getDefaultUncaughtExceptionHandler() === CrashHandler)
    }
}
