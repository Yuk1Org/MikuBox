package com.mikubox.mihomo

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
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

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [Round4ShadowMmkv::class, Round5ShadowBlurNative::class],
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

    // O-09: WindowBlurUtils removes blur overlay when dialog is dismissed before attach,
    // chains caller OnDismissListener, and cleans up via the returned lambda on show() failure.
    @Test
    fun windowBlurUtilsRemovesOverlayWhenDismissedBeforeAttach() {
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_BLUR, true)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_SYSTEM_BLUR, false)

        val overlayId = 2100000000
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.AppThemeBase)
            val decorView = activity.window.decorView as ViewGroup

            // 1. Dialog dismissed before show()/attach must not leave a stranded overlay.
            val unattachedDialog = MaterialAlertDialogBuilder(activity)
                .setTitle("BeforeAttach")
                .create()
            WindowBlurUtils.applyWindowBlur(unattachedDialog.window)
            assertNotNull("Expected blur overlay to be attached", decorView.findViewById<View>(overlayId))
            assertFalse(unattachedDialog.window!!.decorView.isAttachedToWindow)
            unattachedDialog.dismiss()
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(
                "Overlay must be removed when dialog is dismissed before window attach",
                decorView.findViewById<View>(overlayId),
            )

            // 2. showBlur() chains any builder-supplied OnDismissListener and removes overlay.
            val callerDismissed = AtomicBoolean(false)
            val shownDialog = MaterialAlertDialogBuilder(activity)
                .setTitle("Chained")
                .setOnDismissListener { callerDismissed.set(true) }
                .showBlur()
            assertNotNull("Expected blur overlay while dialog is showing", decorView.findViewById<View>(overlayId))
            shownDialog.dismiss()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Builder OnDismissListener must remain invoked", callerDismissed.get())
            assertNull(
                "Overlay must be removed after showBlur dialog dismisses",
                decorView.findViewById<View>(overlayId),
            )

            // 3. Explicit cleanup lambda removes overlay synchronously (simulating show() throwing).
            val failingDialog = MaterialAlertDialogBuilder(activity)
                .setTitle("ShowFailure")
                .create()
            val removeOverlay = WindowBlurUtils.applyWindowBlurWithCleanup(failingDialog.window, failingDialog)
            assertNotNull(decorView.findViewById<View>(overlayId))
            removeOverlay()
            assertNull("Cleanup lambda must remove overlay synchronously", decorView.findViewById<View>(overlayId))
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
