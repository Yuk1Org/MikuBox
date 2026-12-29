package com.mikubox.mihomo

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewModelScope
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.blurview.BlurAlgorithm
import com.miku.ray.blurview.BlurView
import com.miku.ray.blurview.NoOpController
import com.miku.ray.blurview.PreDrawBlurController
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.logcat.LogcatViewModel
import com.miku.ray.ui.main.MainViewModel
import com.miku.ray.util.BannerColorExtractor
import com.miku.ray.util.BlurBottomStatusController
import com.miku.ray.util.WindowBlurUtils
import com.miku.ray.util.showBlur
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowWindowManagerImpl
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@Implements(com.qmdeve.blurview.BlurNative::class)
class Round5ShadowBlurNative {
    private var rounds = 2

    @Implementation
    fun prepare(bitmap: Bitmap?, radius: Float): Boolean = true

    @Implementation
    fun setBlurRounds(blurRounds: Int) {
        rounds = blurRounds.coerceIn(1, 15)
    }

    @Implementation
    fun getBlurRounds(): Int = rounds

    @Implementation
    fun blur(input: Bitmap?, output: Bitmap?) = Unit

    @Implementation
    fun release() = Unit

    companion object {
        @JvmStatic
        @Implementation
        fun __staticInitializer__() = Unit

        @JvmStatic
        @Implementation
        fun blur(bitmap: Any?, radius: Int, width: Int, height: Int, stride: Int, mode: Int) = Unit
    }
}

@Implements(className = "android.view.WindowManagerImpl")
class Round5ShadowWindowManagerImpl : ShadowWindowManagerImpl() {
    @Implementation(minSdk = 31)
    fun isCrossWindowBlurEnabled(): Boolean = crossWindowBlurEnabled

    companion object {
        @JvmStatic
        var crossWindowBlurEnabled = false
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [Round4ShadowMmkv::class, Round5ShadowBlurNative::class, Round5ShadowWindowManagerImpl::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.round5_ui_lifecycle"],
)
class Round5UiLifecycleTest {
    private lateinit var app: Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        Round4ShadowMmkv.reset()
        shadowOf(app).clearStartedServices()
    }

    @After
    fun tearDown() {
        Round4ShadowMmkv.reset()
        shadowOf(app).clearStartedServices()
    }

    private fun seedProfile(guid: String, subId: String) {
        MmkvManager.encodeServerConfig(
            guid,
            ProfileItem(
                remarks = guid,
                subscriptionId = subId,
                configType = EConfigType.SHADOWSOCKS,
                server = "$guid.example.com",
                serverPort = "443",
                method = "aes-128-gcm",
                password = "secret",
            ),
        )
    }

    private fun awaitJob(job: Job) {
        val mainLooper = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!job.isCompleted && System.nanoTime() < deadline) {
            mainLooper.idle()
            Thread.sleep(5)
        }
        assertTrue("Job did not finish within 5s", job.isCompleted)
    }

    private fun utcMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): Long =
        Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(year, month, day, hour, minute, second)
        }.timeInMillis

    // N-05: stale testAllCountryCodes request must be dropped before sending MSG_COUNTRY_CODE_START.
    @Test
    fun testAllCountryCodesDropsStaleRequestBeforeSendingStart() {
        MmkvManager.encodeSubsList(mutableListOf("group-a"))
        seedProfile("cc-1", "group-a")
        MmkvManager.encodeServerList(mutableListOf("cc-1"), "group-a")

        val viewModel = MainViewModel(app)
        viewModel.subscriptionIdChanged("group-a")
        assertEquals(listOf("cc-1"), viewModel.serversCache.map { it.guid })

        val activeField = MainViewModel::class.java
            .getDeclaredField("activeCountryCodeTestId")
            .apply { isAccessible = true }

        val superseded = AtomicBoolean(false)
        Round4ShadowMmkv.onDecodeString = { id, key ->
            if (id == "SERVER_AFF" && key == "cc-1" && superseded.compareAndSet(false, true)) {
                activeField.set(viewModel, "newer-request-id")
            }
        }
        try {
            val parentJob = viewModel.viewModelScope.coroutineContext[Job]!!
            val beforeChildren = parentJob.children.toSet()
            shadowOf(app).clearStartedServices()

            viewModel.testAllCountryCodes()

            val launchedJobs = parentJob.children.filter { it !in beforeChildren }.toList()
            launchedJobs.forEach(::awaitJob)

            assertTrue("Hook must have superseded activeCountryCodeTestId", superseded.get())
            assertNull(
                "Stale testAllCountryCodes request must not send START service intent",
                shadowOf(app).nextStartedService,
            )
            assertEquals("newer-request-id", activeField.get(viewModel))
        } finally {
            Round4ShadowMmkv.onDecodeString = null
        }
    }

    // N-06: reloadServerListForGeneration must not hold MainViewModel monitor during MMKV decode.
    @Test
    fun reloadServerListForGenerationDoesNotHoldMonitorDuringMmkvDecode() {
        MmkvManager.encodeSubsList(mutableListOf("group-a"))
        seedProfile("lock-1", "group-a")
        MmkvManager.encodeServerList(mutableListOf("lock-1"), "group-a")

        val viewModel = MainViewModel(app)
        viewModel.subscriptionIdChanged("group-a")

        val decodeEntered = CountDownLatch(1)
        val releaseDecode = CountDownLatch(1)
        val parkedOnce = AtomicBoolean(false)
        val heldLockDuringDecode = AtomicBoolean(true)
        Round4ShadowMmkv.onDecodeString = { id, key ->
            if (id == "PROFILE_FULL_CONFIG" && key == "lock-1" && parkedOnce.compareAndSet(false, true)) {
                heldLockDuringDecode.set(Thread.holdsLock(viewModel))
                decodeEntered.countDown()
                releaseDecode.await(5, TimeUnit.SECONDS)
            }
        }

        val job = viewModel.refreshServerList(updateSubscription = false)
        try {
            assertTrue("Expected reload to park inside MMKV decode", decodeEntered.await(5, TimeUnit.SECONDS))
            assertFalse("MMKV decode must not run while holding MainViewModel monitor", heldLockDuringDecode.get())

            val monitorAcquired = AtomicBoolean(false)
            val contender = Thread {
                synchronized(viewModel) {
                    monitorAcquired.set(true)
                }
            }
            contender.start()
            contender.join(2_000L)
            assertFalse("Monitor contender must not block on MMKV decode", contender.isAlive)
            assertTrue("Concurrent thread must acquire MainViewModel monitor during MMKV decode", monitorAcquired.get())
        } finally {
            releaseDecode.countDown()
            Round4ShadowMmkv.onDecodeString = null
            awaitJob(job)
        }
    }

    // N-07: isRefreshing returns to false when superseded by subscriptionIdChangedAsync,
    // and stays true while a newer refreshServerList is still active.
    @Test
    fun isRefreshingTracksActiveRefreshCountAcrossCancellationAndSupersede() {
        MmkvManager.encodeSubsList(mutableListOf("group-a", "group-b"))
        seedProfile("r-1", "group-a")
        seedProfile("r-2", "group-a")
        seedProfile("b-1", "group-b")
        MmkvManager.encodeServerList(mutableListOf("r-1"), "group-a")
        MmkvManager.encodeServerList(mutableListOf("b-1"), "group-b")

        val viewModel = MainViewModel(app)
        viewModel.subscriptionIdChanged("group-a")

        // Part 1: superseded by subscriptionIdChangedAsync (no replacement refreshServerList).
        val firstParked = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val parkedR1 = AtomicBoolean(false)
        Round4ShadowMmkv.onDecodeString = { id, key ->
            if (id == "PROFILE_FULL_CONFIG" && key == "r-1" && parkedR1.compareAndSet(false, true)) {
                firstParked.countDown()
                releaseFirst.await(5, TimeUnit.SECONDS)
            }
        }
        val firstRefresh = viewModel.refreshServerList(updateSubscription = false)
        try {
            assertTrue(firstParked.await(5, TimeUnit.SECONDS))
            assertTrue("isRefreshing must be true while refresh is running", viewModel.isRefreshing.value)
            viewModel.subscriptionIdChangedAsync("group-b")
            releaseFirst.countDown()
            awaitJob(firstRefresh)
            assertFalse(
                "isRefreshing must return to false after refresh is superseded by subscriptionIdChangedAsync",
                viewModel.isRefreshing.value,
            )
        } finally {
            releaseFirst.countDown()
            Round4ShadowMmkv.onDecodeString = null
            awaitJob(firstRefresh)
        }

        // Part 2: superseded by a newer refreshServerList -> stays true until newer finishes.
        viewModel.subscriptionIdChanged("group-a")
        val oldParked = CountDownLatch(1)
        val releaseOld = CountDownLatch(1)
        val newParked = CountDownLatch(1)
        val releaseNew = CountDownLatch(1)
        val parkedOldOnce = AtomicBoolean(false)
        val parkedNewOnce = AtomicBoolean(false)
        Round4ShadowMmkv.onDecodeString = { id, key ->
            if (id == "PROFILE_FULL_CONFIG" && key == "r-1" && parkedOldOnce.compareAndSet(false, true)) {
                oldParked.countDown()
                releaseOld.await(5, TimeUnit.SECONDS)
            } else if (id == "PROFILE_FULL_CONFIG" && key == "r-2" && parkedNewOnce.compareAndSet(false, true)) {
                newParked.countDown()
                releaseNew.await(5, TimeUnit.SECONDS)
            }
        }

        val olderRefresh = viewModel.refreshServerList(updateSubscription = false)
        var newerRefresh: Job? = null
        try {
            assertTrue(oldParked.await(5, TimeUnit.SECONDS))
            MmkvManager.encodeServerList(mutableListOf("r-2"), "group-a")
            newerRefresh = viewModel.refreshServerList(updateSubscription = false)
            assertTrue(newParked.await(5, TimeUnit.SECONDS))

            releaseOld.countDown()
            awaitJob(olderRefresh)
            assertTrue(
                "isRefreshing must remain true while a newer refreshServerList is active",
                viewModel.isRefreshing.value,
            )

            releaseNew.countDown()
            awaitJob(newerRefresh)
            assertFalse("isRefreshing must become false once all refreshes finish", viewModel.isRefreshing.value)
        } finally {
            releaseOld.countDown()
            releaseNew.countDown()
            Round4ShadowMmkv.onDecodeString = null
            awaitJob(olderRefresh)
            newerRefresh?.let(::awaitJob)
        }
    }

    // N-13: leap-day 02-29 in non-leap year 2025 must resolve to 2024 and sort behind 03-01 and 02-28.
    @Test
    fun logcatMergeByTimestampPlacesLeapDayBehindCurrentYearDates() {
        val viewModel = LogcatViewModel()
        val ref = utcMillis(2025, Calendar.MARCH, 1, 1, 0, 0)
        val feb29 = "02-29 12:00:00.000 I/MikuBox(1/main): feb29"
        val mar01 = "03-01 00:00:00.000 I/MikuBox(1/main): mar01"
        val feb28 = "02-28 23:59:59.000 I/MikuBox(1/main): feb28"
        val feb30 = "02-30 12:00:00.000 I/MikuBox(1/main): invalid"

        val merged = viewModel.mergeByTimestamp(listOf(feb29, feb30, feb28), listOf(mar01), ref)
        assertEquals(listOf(mar01, feb28, feb29, feb30), merged)
    }

    // O-05: BannerColorExtractor calculates power-of-two inSampleSize capping longest side to 512px.
    @Test
    fun bannerColorExtractorCalculatesSafeInSampleSizeForLargeImages() {
        assertEquals(2, BannerColorExtractor.calculateInSampleSize(400, 300))
        assertEquals(2, BannerColorExtractor.calculateInSampleSize(1024, 768))
        assertEquals(4, BannerColorExtractor.calculateInSampleSize(2048, 1024))
        assertEquals(16, BannerColorExtractor.calculateInSampleSize(8000, 8000))
        assertEquals(32, BannerColorExtractor.calculateInSampleSize(16000, 16000))
        assertEquals(0, BannerColorExtractor.calculateInSampleSize(0, 100))
        assertEquals(0, BannerColorExtractor.calculateInSampleSize(-1, 500))
        assertEquals(0, BannerColorExtractor.calculateInSampleSize(100, 0))
    }

    // O-06: HistoryItem.equals is null-safe and SearchPreferenceAdapter ignores NO_POSITION clicks.
    @Test
    fun preferenceSearchHistoryEqualsNullSafeAndAdapterGuardsNoPosition() {
        val historyClass = Class.forName("com.miku.ray.ui.preference.preferencesearch.HistoryItem")
        val historyCtor = historyClass.getDeclaredConstructor(String::class.java).apply { isAccessible = true }
        val normal = historyCtor.newInstance("vpn")
        val other = historyCtor.newInstance("vpn")
        val nullItem = historyCtor.newInstance(null)
        val nullItem2 = historyCtor.newInstance(null)

        assertFalse(normal.equals(nullItem))
        assertFalse(nullItem.equals(normal))
        assertTrue(nullItem.equals(nullItem2))
        assertTrue(normal.equals(other))
        assertEquals(normal.hashCode(), other.hashCode())
        assertEquals(nullItem.hashCode(), nullItem2.hashCode())
        assertNotEquals(normal, "vpn")

        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.AppThemeBase)

            val adapterClass = Class.forName("com.miku.ray.ui.preference.preferencesearch.SearchPreferenceAdapter")
            val listenerClass = Class.forName(
                "com.miku.ray.ui.preference.preferencesearch.SearchPreferenceAdapter\$SearchClickListener",
            )
            val viewHolderClass = Class.forName(
                "com.miku.ray.ui.preference.preferencesearch.SearchPreferenceAdapter\$ViewHolder",
            )

            val adapter = adapterClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            val clicks = AtomicInteger(0)
            val listener = Proxy.newProxyInstance(
                listenerClass.classLoader,
                arrayOf(listenerClass),
            ) { _, _, _ ->
                clicks.incrementAndGet()
                null
            }
            adapterClass.getDeclaredMethod("setOnItemClickListener", listenerClass)
                .apply { isAccessible = true }
                .invoke(adapter, listener)
            adapterClass.getDeclaredMethod("setContent", List::class.java)
                .apply { isAccessible = true }
                .invoke(adapter, listOf(normal))

            val holder = adapterClass.getDeclaredMethod(
                "onCreateViewHolder",
                ViewGroup::class.java,
                Int::class.javaPrimitiveType,
            ).apply { isAccessible = true }
                .invoke(adapter, FrameLayout(activity), 1) as RecyclerView.ViewHolder

            assertEquals(RecyclerView.NO_POSITION, holder.bindingAdapterPosition)

            adapterClass.getDeclaredMethod(
                "onBindViewHolder",
                viewHolderClass,
                Int::class.javaPrimitiveType,
            ).apply { isAccessible = true }
                .invoke(adapter, holder, 0)

            holder.itemView.performClick()
            assertEquals("Click with NO_POSITION must be ignored", 0, clicks.get())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    // O-07: BlurView.destroy() destroys PreDrawBlurController and swaps to NoOpController.
    @Test
    fun blurViewDestroyReleasesControllerAndSwapsToNoOp() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val controllerField = BlurView::class.java
                .getDeclaredField("blurController")
                .apply { isAccessible = true }

            val destroyCount1 = AtomicInteger(0)
            val root1 = FrameLayout(activity)
            val blurView1 = BlurView(activity)
            blurView1.setupWith(root1, recordingAlgorithm(destroyCount1))
            assertTrue(controllerField.get(blurView1) is PreDrawBlurController)

            blurView1.destroy()
            assertEquals(1, destroyCount1.get())
            assertTrue(controllerField.get(blurView1) is NoOpController)

            val destroyCount2 = AtomicInteger(0)
            val root2 = FrameLayout(activity)
            val blurView2 = BlurView(activity)
            blurView2.setupWith(root2, recordingAlgorithm(destroyCount2))
            assertTrue(controllerField.get(blurView2) is PreDrawBlurController)

            BlurBottomStatusController.destroy(blurView2)
            assertEquals(1, destroyCount2.get())
            assertTrue(controllerField.get(blurView2) is NoOpController)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun recordingAlgorithm(destroyCount: AtomicInteger): BlurAlgorithm = object : BlurAlgorithm {
        override fun blur(bitmap: Bitmap, blurRadius: Float): Bitmap = bitmap
        override fun destroy() {
            destroyCount.incrementAndGet()
        }
        override fun canModifyBitmap(): Boolean = true
        override fun getSupportedBitmapConfig(): Bitmap.Config = Bitmap.Config.ARGB_8888
        override fun scaleFactor(): Float = 1f
        override fun render(canvas: Canvas, bitmap: Bitmap) = Unit
    }

    // F-01/R-01/W-01: blur overlay lifecycle is driven by the dialog window's attach state.
    @Test
    fun windowBlurUtilsAttachesOverlayOnlyWhileDialogWindowIsAttached() {
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)

        val overlayId = 2100000000
        val mainLooper = shadowOf(Looper.getMainLooper())
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.AppThemeBase)
            val hostDecor = activity.window.decorView as ViewGroup

            val dialog = MaterialAlertDialogBuilder(activity)
                .setTitle("AttachDriven")
                .create()
            WindowBlurUtils.applyWindowBlur(dialog.window)
            mainLooper.idle()
            assertFalse(dialog.window!!.decorView.isAttachedToWindow)
            assertNull(
                "Overlay must not be attached before the dialog window is attached",
                hostDecor.findViewById<View>(overlayId),
            )

            dialog.show()
            mainLooper.idle()
            assertTrue(
                "Dialog window decor must be attached after show()",
                dialog.window!!.decorView.isAttachedToWindow,
            )
            assertNotNull(
                "Overlay must be attached once the dialog window attaches",
                hostDecor.findViewById<View>(overlayId),
            )

            dialog.dismiss()
            mainLooper.idle()
            assertNull(
                "Overlay must be removed when the dialog window detaches",
                hostDecor.findViewById<View>(overlayId),
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun windowBlurUtilsPreservesCallerOnDismissListener() {
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)

        val overlayId = 2100000000
        val mainLooper = shadowOf(Looper.getMainLooper())
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.AppThemeBase)
            val hostDecor = activity.window.decorView as ViewGroup

            val callerDismissed = AtomicBoolean(false)
            val dialog = MaterialAlertDialogBuilder(activity)
                .setTitle("CallerListener")
                .create()
            WindowBlurUtils.applyWindowBlur(dialog.window)
            // Mirror TestProgressDialogController: the caller installs its dismiss listener
            // after applyWindowBlur, not before.
            dialog.setOnDismissListener { callerDismissed.set(true) }
            mainLooper.idle()
            assertNull(
                "applyWindowBlur must not attach the overlay before the dialog window attaches",
                hostDecor.findViewById<View>(overlayId),
            )

            dialog.show()
            mainLooper.idle()
            assertNotNull(hostDecor.findViewById<View>(overlayId))

            dialog.dismiss()
            mainLooper.idle()
            assertTrue("Caller OnDismissListener must survive applyWindowBlur", callerDismissed.get())
            assertNull(
                "Overlay must be removed on dismissal without relying on caller OnDismissListener",
                hostDecor.findViewById<View>(overlayId),
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun windowBlurUtilsPreservesCallerSetDismissMessage() {
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)

        val overlayId = 2100000000
        val mainLooper = shadowOf(Looper.getMainLooper())
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.AppThemeBase)
            val hostDecor = activity.window.decorView as ViewGroup

            val dismissMessages = AtomicInteger(0)
            val dialog = MaterialAlertDialogBuilder(activity)
                .setTitle("CallerDismissMessage")
                .create()
            val handler = Handler(Looper.getMainLooper()) { msg ->
                if (msg.what == 4242) dismissMessages.incrementAndGet()
                true
            }
            dialog.setDismissMessage(Message.obtain(handler, 4242))

            WindowBlurUtils.applyWindowBlur(dialog.window)
            mainLooper.idle()
            assertNull(
                "applyWindowBlur must not attach the overlay before the dialog window attaches",
                hostDecor.findViewById<View>(overlayId),
            )
            dialog.show()
            mainLooper.idle()
            assertNotNull(hostDecor.findViewById<View>(overlayId))

            dialog.dismiss()
            mainLooper.idle()
            assertEquals(
                "Caller setDismissMessage target must survive applyWindowBlur",
                1,
                dismissMessages.get(),
            )
            assertNull(
                "Overlay must be removed even when caller installed a dismiss Message",
                hostDecor.findViewById<View>(overlayId),
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun windowBlurUtilsDismissBeforeShowNeverAddsOverlay() {
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)

        val overlayId = 2100000000
        val mainLooper = shadowOf(Looper.getMainLooper())
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.AppThemeBase)
            val hostDecor = activity.window.decorView as ViewGroup

            val dialog = MaterialAlertDialogBuilder(activity)
                .setTitle("DismissBeforeShow")
                .create()
            WindowBlurUtils.applyWindowBlur(dialog.window)
            assertNull(
                "applyWindowBlur must not attach an overlay synchronously before show()",
                hostDecor.findViewById<View>(overlayId),
            )
            dialog.dismiss()
            mainLooper.idle()
            assertNull(
                "Dismissing before show() must never leave an overlay attached",
                hostDecor.findViewById<View>(overlayId),
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun windowBlurUtilsDelayedShowAfterLooperTurnsStillAttachesOverlay() {
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)

        val overlayId = 2100000000
        val mainLooper = shadowOf(Looper.getMainLooper())
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.AppThemeBase)
            val hostDecor = activity.window.decorView as ViewGroup

            val dialog = MaterialAlertDialogBuilder(activity)
                .setTitle("DelayedShow")
                .create()
            WindowBlurUtils.applyWindowBlur(dialog.window)
            repeat(3) { mainLooper.idle() }
            assertNull(
                "Overlay must stay absent while the delayed dialog is not shown",
                hostDecor.findViewById<View>(overlayId),
            )

            dialog.show()
            mainLooper.idle()
            assertNotNull(
                "Delayed show() must still attach the blur overlay",
                hostDecor.findViewById<View>(overlayId),
            )

            dialog.dismiss()
            mainLooper.idle()
            assertNull(hostDecor.findViewById<View>(overlayId))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun windowBlurUtilsStackedDialogsKeepOverlayUntilLastDialogDetaches() {
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)

        val overlayId = 2100000000
        val mainLooper = shadowOf(Looper.getMainLooper())
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.AppThemeBase)
            val hostDecor = activity.window.decorView as ViewGroup

            val lower = MaterialAlertDialogBuilder(activity).setTitle("Lower").create()
            WindowBlurUtils.applyWindowBlur(lower.window)
            lower.show()
            mainLooper.idle()
            assertNotNull("Lower dialog must attach the overlay", hostDecor.findViewById<View>(overlayId))

            val upper = MaterialAlertDialogBuilder(activity).setTitle("Upper").create()
            WindowBlurUtils.applyWindowBlur(upper.window)
            upper.show()
            mainLooper.idle()
            assertNotNull("Stacked dialog must share the overlay", hostDecor.findViewById<View>(overlayId))

            upper.dismiss()
            mainLooper.idle()
            assertNotNull(
                "Dismissing the top dialog must not remove the overlay while the lower dialog is attached",
                hostDecor.findViewById<View>(overlayId),
            )

            lower.dismiss()
            mainLooper.idle()
            assertNull(
                "Overlay must be removed once the last dialog detaches",
                hostDecor.findViewById<View>(overlayId),
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun windowBlurUtilsRepeatedApplyDoesNotStackOrClobberOverlay() {
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)

        val overlayId = 2100000000
        val mainLooper = shadowOf(Looper.getMainLooper())
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.AppThemeBase)
            val hostDecor = activity.window.decorView as ViewGroup

            val dialog = MaterialAlertDialogBuilder(activity).setTitle("RepeatApply").create()
            WindowBlurUtils.applyWindowBlur(dialog.window)
            WindowBlurUtils.applyWindowBlur(dialog.window)
            assertNull(
                "Repeated pre-show applyWindowBlur calls must not attach the overlay early",
                hostDecor.findViewById<View>(overlayId),
            )
            dialog.show()
            mainLooper.idle()
            WindowBlurUtils.applyWindowBlur(dialog.window)
            mainLooper.idle()

            val overlays = hostDecor.findViewsWithId(overlayId)
            assertEquals("Repeated applyWindowBlur calls must keep a single overlay", 1, overlays.size)

            dialog.dismiss()
            mainLooper.idle()
            assertNull(
                "Overlay must be removed after dismissal even when applyWindowBlur was repeated",
                hostDecor.findViewById<View>(overlayId),
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun windowBlurUtilsShowBlurKeepsCallerListenerAndAttachLifecycle() {
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)

        val overlayId = 2100000000
        val mainLooper = shadowOf(Looper.getMainLooper())
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.AppThemeBase)
            val hostDecor = activity.window.decorView as ViewGroup

            val callerDismissed = AtomicBoolean(false)
            val dialog = MaterialAlertDialogBuilder(activity)
                .setTitle("ShowBlur")
                .setOnDismissListener { callerDismissed.set(true) }
                .showBlur()
            mainLooper.idle()
            assertNotNull("showBlur() must attach overlay while dialog is showing", hostDecor.findViewById<View>(overlayId))
            val dimFlag = WindowManager.LayoutParams.FLAG_DIM_BEHIND
            assertTrue(
                "showBlur() fallback overlay must clear FLAG_DIM_BEHIND while showing",
                dialog.window!!.attributes.flags and dimFlag == 0,
            )

            dialog.dismiss()
            mainLooper.idle()
            assertTrue("showBlur() must preserve builder OnDismissListener", callerDismissed.get())
            assertNull(
                "showBlur() must remove overlay once dialog detaches",
                hostDecor.findViewById<View>(overlayId),
            )
            assertTrue(
                "showBlur() must restore FLAG_DIM_BEHIND after fallback overlay removal",
                dialog.window!!.attributes.flags and dimFlag != 0,
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun windowBlurUtilsFallbackOverlayClearsAndRestoresDimBehindFlag() {
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)

        val overlayId = 2100000000
        val mainLooper = shadowOf(Looper.getMainLooper())
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.AppThemeBase)
            val hostDecor = activity.window.decorView as ViewGroup

            val dialog = MaterialAlertDialogBuilder(activity).setTitle("DimFlag").create()
            val dimFlag = WindowManager.LayoutParams.FLAG_DIM_BEHIND
            dialog.window!!.addFlags(dimFlag)
            WindowBlurUtils.applyWindowBlur(dialog.window)
            assertTrue(
                "FLAG_DIM_BEHIND must not be cleared before the fallback overlay is shown",
                dialog.window!!.attributes.flags and dimFlag != 0,
            )
            dialog.show()
            mainLooper.idle()
            assertNotNull(hostDecor.findViewById<View>(overlayId))

            val shownFlags = dialog.window!!.attributes.flags
            assertTrue(
                "Fallback overlay window must clear FLAG_DIM_BEHIND to avoid double scrim (flags=$shownFlags)",
                shownFlags and dimFlag == 0,
            )

            dialog.dismiss()
            mainLooper.idle()
            assertNull(hostDecor.findViewById<View>(overlayId))
            assertTrue(
                "Removing the fallback overlay must restore FLAG_DIM_BEHIND",
                dialog.window!!.attributes.flags and dimFlag != 0,
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun windowBlurUtilsAlreadyAttachedDialogAppliesOverlay() {
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)

        val overlayId = 2100000000
        val mainLooper = shadowOf(Looper.getMainLooper())
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.AppThemeBase)
            val hostDecor = activity.window.decorView as ViewGroup

            val callerDismissed = AtomicBoolean(false)
            val dimFlag = WindowManager.LayoutParams.FLAG_DIM_BEHIND
            val dialog = MaterialAlertDialogBuilder(activity).setTitle("AlreadyAttached").create()
            dialog.window!!.addFlags(dimFlag)
            dialog.show()
            mainLooper.idle()
            assertTrue(dialog.window!!.decorView.isAttachedToWindow)
            assertNull(hostDecor.findViewById<View>(overlayId))

            // Mirrors BaseActivity.onStart, BaseBottomSheetFragment.onStart and
            // ThemeColorDialog.onStart applying blur after the dialog is already showing,
            // with the caller installing its dismiss listener after applyWindowBlur.
            WindowBlurUtils.applyWindowBlur(dialog.window)
            dialog.setOnDismissListener { callerDismissed.set(true) }
            mainLooper.idle()
            val firstOverlay = hostDecor.findViewById<View>(overlayId)
            assertNotNull(
                "applyWindowBlur on an already-attached dialog must attach the overlay immediately",
                firstOverlay,
            )
            WindowBlurUtils.applyWindowBlur(dialog.window)
            mainLooper.idle()
            assertSame(
                "Re-applying on an already-attached dialog must reuse the live overlay instead of recreating it",
                firstOverlay,
                hostDecor.findViewById(overlayId),
            )
            assertTrue(
                "Already-attached fallback overlay must clear FLAG_DIM_BEHIND",
                dialog.window!!.attributes.flags and dimFlag == 0,
            )

            dialog.dismiss()
            mainLooper.idle()
            assertTrue("Caller OnDismissListener must survive on an already-attached dialog", callerDismissed.get())
            assertNull(
                "Overlay must still be removed when the already-attached dialog dismisses",
                hostDecor.findViewById<View>(overlayId),
            )
            assertTrue(
                "Dismissing an already-attached dialog must restore FLAG_DIM_BEHIND",
                dialog.window!!.attributes.flags and dimFlag != 0,
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun windowBlurUtilsUnshownDialogDoesNotRetainDecor() {
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)

        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.AppThemeBase)

            var dialog: android.app.Dialog? =
                MaterialAlertDialogBuilder(activity).setTitle("LeakCheck").create()
            val dialogDecorRef = WeakReference(dialog!!.window!!.decorView)
            WindowBlurUtils.applyWindowBlur(dialog!!.window)
            dialog = null

            var collected = false
            for (attempt in 0 until 60) {
                if (dialogDecorRef.get() == null) {
                    collected = true
                    break
                }
                System.gc()
                System.runFinalization()
                Thread.sleep(25)
            }
            assertTrue(
                "Unshown blurred dialog decor must be collectible when caller drops all strong refs",
                collected,
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(sdk = [31])
    fun windowBlurUtilsSystemBlurFallbackRemovalMigratesAttachedSession() {
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)
        Round5ShadowWindowManagerImpl.crossWindowBlurEnabled = false

        val overlayId = 2100000000
        val mainLooper = shadowOf(Looper.getMainLooper())
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.AppThemeBase)
            val hostDecor = activity.window.decorView as ViewGroup

            val dialogA = MaterialAlertDialogBuilder(activity).setTitle("FallbackA").create()
            WindowBlurUtils.applyWindowBlur(dialogA.window)
            dialogA.show()
            mainLooper.idle()
            assertNotNull(
                "Dialog A must show the fallback overlay initially",
                hostDecor.findViewById<View>(overlayId),
            )

            // System blur becomes available and dialog B applies native blur, which tears
            // down the shared fallback overlay.
            MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, true)
            Round5ShadowWindowManagerImpl.crossWindowBlurEnabled = true
            val blurBehindFlag = WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            val dialogB = MaterialAlertDialogBuilder(activity).setTitle("NativeB").create()
            WindowBlurUtils.applyWindowBlur(dialogB.window)
            dialogB.show()
            mainLooper.idle()
            assertNull(
                "Fallback overlay must be removed once system blur takes over",
                hostDecor.findViewById<View>(overlayId),
            )
            assertTrue(
                "Dialog B must use native window blur",
                dialogB.window!!.attributes.flags and blurBehindFlag != 0,
            )
            assertTrue(
                "Still-attached dialog A must be migrated to native blur when fallback disappears",
                dialogA.window!!.attributes.flags and blurBehindFlag != 0,
            )
            assertEquals(
                "Dialog A migrated to system blur must receive the system dim amount",
                WindowBlurUtils.SYSTEM_BLUR_DIM_AMOUNT,
                dialogA.window!!.attributes.dimAmount,
                0.001f,
            )

            // If system blur later becomes unavailable, re-applying on attached A must
            // recover fallback blur instead of staying stuck inactive.
            MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)
            Round5ShadowWindowManagerImpl.crossWindowBlurEnabled = false
            WindowBlurUtils.applyWindowBlur(dialogA.window)
            mainLooper.idle()
            assertNotNull(
                "Re-applying on an attached dialog must restore the fallback overlay",
                hostDecor.findViewById<View>(overlayId),
            )
            assertTrue(
                "Restoring fallback blur must clear FLAG_BLUR_BEHIND left by system blur",
                dialogA.window!!.attributes.flags and blurBehindFlag == 0,
            )

            dialogB.dismiss()
            dialogA.dismiss()
            mainLooper.idle()
            assertNull(hostDecor.findViewById<View>(overlayId))
        } finally {
            Round5ShadowWindowManagerImpl.crossWindowBlurEnabled = false
            controller.pause().stop().destroy()
        }
    }

    // A pre-show fallback session must survive native-blur takeover of another window and
    // still receive blur when its own dialog finally shows.
    @Test
    @Config(sdk = [31])
    fun windowBlurUtilsPreShowPendingSessionSurvivesNativeBlurTakeover() {
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)
        Round5ShadowWindowManagerImpl.crossWindowBlurEnabled = false

        val overlayId = 2100000000
        val mainLooper = shadowOf(Looper.getMainLooper())
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.AppThemeBase)
            val hostDecor = activity.window.decorView as ViewGroup
            val blurBehindFlag = WindowManager.LayoutParams.FLAG_BLUR_BEHIND

            // A registers its fallback session before show(), while still awaiting its
            // first attach. No overlay may be attached yet.
            val dialogA = MaterialAlertDialogBuilder(activity).setTitle("PendingA").create()
            WindowBlurUtils.applyWindowBlur(dialogA.window)
            mainLooper.idle()
            assertFalse(dialogA.window!!.decorView.isAttachedToWindow)
            assertNull(hostDecor.findViewById<View>(overlayId))

            // Another window on the same activity switches to native blur, tearing down
            // the shared fallback overlay and migrating attached sessions.
            MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, true)
            Round5ShadowWindowManagerImpl.crossWindowBlurEnabled = true
            val dialogB = MaterialAlertDialogBuilder(activity).setTitle("NativeB").create()
            WindowBlurUtils.applyWindowBlur(dialogB.window)
            dialogB.show()
            mainLooper.idle()
            assertTrue(
                "Dialog B must use native window blur",
                dialogB.window!!.attributes.flags and blurBehindFlag != 0,
            )

            dialogA.show()
            mainLooper.idle()
            val hasFallbackOverlay = hostDecor.findViewById<View>(overlayId) != null
            val hasNativeBlur = dialogA.window!!.attributes.flags and blurBehindFlag != 0
            assertTrue(
                "Pending dialog A must receive blur after native-blur takeover " +
                    "(fallbackOverlay=$hasFallbackOverlay, nativeBlur=$hasNativeBlur)",
                hasFallbackOverlay || hasNativeBlur,
            )

            dialogB.dismiss()
            dialogA.dismiss()
            mainLooper.idle()
            assertNull(hostDecor.findViewById<View>(overlayId))
        } finally {
            Round5ShadowWindowManagerImpl.crossWindowBlurEnabled = false
            controller.pause().stop().destroy()
        }
    }

    // A pending pre-show fallback session for THIS window must be dropped when a later
    // applyWindowBlur(window) chooses blur-disabled, so show() cannot activate the stale fallback.
    @Test
    @Config(sdk = [31])
    fun windowBlurUtilsCancellationDuringAttachSkipsQueuedFallback() {
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.AppThemeBase)
            val hostDecor = activity.window.decorView
            val dialog = MaterialAlertDialogBuilder(activity).setTitle("CancelDuringAttach").create()
            val window = requireNotNull(dialog.window)
            val mainLooper = shadowOf(Looper.getMainLooper())
            var attachCount = 0
            window.decorView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    attachCount++
                    MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, false)
                    WindowBlurUtils.applyWindowBlur(window)
                }

                override fun onViewDetachedFromWindow(v: View) = Unit
            })

            data class State(val overlay: Boolean, val dim: Boolean, val blur: Boolean)
            fun snapshot(): State {
                val flags = window.attributes.flags
                return State(
                    overlay = hostDecor.findViewById<View>(2100000000) != null,
                    dim = flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0,
                    blur = flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND != 0,
                )
            }

            WindowBlurUtils.applyWindowBlur(window)
            dialog.show()
            mainLooper.idle()
            val shown = snapshot()
            dialog.dismiss()
            mainLooper.idle()
            val dismissed = snapshot()

            assertEquals(1, attachCount)
            val disabled = State(overlay = false, dim = true, blur = false)
            assertEquals("show then dismiss", listOf(disabled, disabled), listOf(shown, dismissed))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(sdk = [31])
    fun windowBlurUtilsPreShowSessionDroppedWhenLaterCallDisablesBlur() {
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)
        Round5ShadowWindowManagerImpl.crossWindowBlurEnabled = false

        val overlayId = 2100000000
        val mainLooper = shadowOf(Looper.getMainLooper())
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.AppThemeBase)
            val hostDecor = activity.window.decorView as ViewGroup

            val dialog = MaterialAlertDialogBuilder(activity).setTitle("DisableAfterApply").create()
            WindowBlurUtils.applyWindowBlur(dialog.window)
            mainLooper.idle()
            assertFalse(dialog.window!!.decorView.isAttachedToWindow)

            MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, false)
            WindowBlurUtils.applyWindowBlur(dialog.window)
            mainLooper.idle()

            dialog.show()
            mainLooper.idle()
            assertNull(
                "show() must honor the later blur-disabled mode instead of activating the stale pending session",
                hostDecor.findViewById<View>(overlayId),
            )

            dialog.dismiss()
            mainLooper.idle()
            assertNull(hostDecor.findViewById<View>(overlayId))
        } finally {
            Round5ShadowWindowManagerImpl.crossWindowBlurEnabled = false
            controller.pause().stop().destroy()
        }
    }

    // A pending pre-show fallback session for THIS window must be dropped when a later
    // applyWindowBlur(window) applies native window blur, so show() cannot activate the
    // stale fallback overlay and clear FLAG_BLUR_BEHIND.
    @Test
    @Config(sdk = [31])
    fun windowBlurUtilsPreShowSessionDroppedWhenLaterCallUsesNativeBlur() {
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)
        Round5ShadowWindowManagerImpl.crossWindowBlurEnabled = false

        val overlayId = 2100000000
        val mainLooper = shadowOf(Looper.getMainLooper())
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.AppThemeBase)
            val hostDecor = activity.window.decorView as ViewGroup
            val blurBehindFlag = WindowManager.LayoutParams.FLAG_BLUR_BEHIND

            val dialog = MaterialAlertDialogBuilder(activity).setTitle("NativeAfterApply").create()
            WindowBlurUtils.applyWindowBlur(dialog.window)
            mainLooper.idle()
            assertFalse(dialog.window!!.decorView.isAttachedToWindow)

            MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, true)
            Round5ShadowWindowManagerImpl.crossWindowBlurEnabled = true
            WindowBlurUtils.applyWindowBlur(dialog.window)
            mainLooper.idle()
            assertTrue(
                "Pre-show native apply must set FLAG_BLUR_BEHIND",
                dialog.window!!.attributes.flags and blurBehindFlag != 0,
            )

            dialog.show()
            mainLooper.idle()
            assertNull(
                "show() must honor the later native-blur mode instead of activating the stale pending session",
                hostDecor.findViewById<View>(overlayId),
            )
            assertTrue(
                "show() must keep FLAG_BLUR_BEHIND set by the later native-blur apply",
                dialog.window!!.attributes.flags and blurBehindFlag != 0,
            )

            dialog.dismiss()
            mainLooper.idle()
            assertNull(hostDecor.findViewById<View>(overlayId))
        } finally {
            Round5ShadowWindowManagerImpl.crossWindowBlurEnabled = false
            controller.pause().stop().destroy()
        }
    }

    private fun ViewGroup.findViewsWithId(id: Int): List<View> {
        val result = mutableListOf<View>()
        fun visit(group: ViewGroup) {
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                if (child.id == id) result.add(child)
                if (child is ViewGroup) visit(child)
            }
        }
        visit(this)
        return result
    }
}
