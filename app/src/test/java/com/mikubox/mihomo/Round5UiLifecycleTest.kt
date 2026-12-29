package com.mikubox.mihomo

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.net.Uri
import android.os.Looper
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.viewModelScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.blurview.BlurAlgorithm
import com.miku.ray.blurview.BlurView
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.logcat.LogcatViewModel
import com.miku.ray.ui.main.MainViewModel
import com.miku.ray.util.BannerColorExtractor
import com.miku.ray.util.BlurBottomStatusController
import com.miku.ray.util.WindowBlurUtils
import com.miku.ray.util.showBlur
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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


@Implements(android.graphics.BitmapFactory::class)
class Round4ShadowBitmapFactory {
    companion object {
        val inSampleSizes = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val decodedBitmaps = java.util.concurrent.CopyOnWriteArrayList<Bitmap>()
        @Volatile
        var sawBoundsPass = false

        fun reset() {
            inSampleSizes.clear()
            decodedBitmaps.clear()
            sawBoundsPass = false
        }

        @JvmStatic
        @Implementation
        fun decodeStream(input: java.io.InputStream?, outPadding: android.graphics.Rect?, opts: android.graphics.BitmapFactory.Options?): Bitmap? {
            return try {
                if (opts?.inJustDecodeBounds == true) {
                    sawBoundsPass = true
                    val bytes = input?.readBytes()
                    if (bytes != null && bytes.size >= 32) {
                        opts.outWidth = readInt(bytes, 16)
                        opts.outHeight = readInt(bytes, 20)
                    }
                    return null
                }
                if (opts != null) inSampleSizes.add(opts.inSampleSize)
                if (input == null) return null
                val bitmap = decodeSolidPng(input, opts?.inSampleSize ?: 1) ?: return null
                decodedBitmaps.add(bitmap)
                bitmap
            } catch (t: Throwable) {
                null
            }
        }

        /**
         * Minimal PNG parser for the solid-colour PNG fixture: extracts IHDR width/height and
         * samples the first IDAT colour so the real Palette path sees a non-zero dominant RGB.
         */
        private fun decodeSolidPng(input: java.io.InputStream, sampleSize: Int): Bitmap? {
            val bytes = input.readBytes()
            if (bytes.size < 33) return null
            if (bytes[0] != 0x89.toByte() || bytes[1] != 0x50.toByte()) return null
            val width = readInt(bytes, 16)
            val height = readInt(bytes, 20)
            if (width <= 0 || height <= 0) return null
            val w = (width / sampleSize.coerceAtLeast(1)).coerceAtLeast(1)
            val h = (height / sampleSize.coerceAtLeast(1)).coerceAtLeast(1)
            // Find the first IDAT chunk and inflate a few bytes to read the first pixel colour.
            var pos = 8
            var firstPixel = 0xFF336699.toInt()
            while (pos + 8 <= bytes.size) {
                val len = readInt(bytes, pos)
                val type = String(bytes, pos + 4, 4, Charsets.US_ASCII)
                if (type == "IDAT") {
                    val data = bytes.copyOfRange(pos + 8, (pos + 8 + len).coerceAtMost(bytes.size))
                    val inflated = inflateFirstBytes(data, 8)
                    if (inflated != null && inflated.size >= 4) {
                        val colorType = bytes[25].toInt() and 0xFF
                        val bpp = when (colorType) {
                            2 -> 3
                            6 -> 4
                            else -> 1
                        }
                        if (inflated.size >= 1 + bpp) {
                            val r = inflated[1].toInt() and 0xFF
                            val g = if (bpp >= 3) inflated[2].toInt() and 0xFF else r
                            val b = if (bpp >= 3) inflated[3].toInt() and 0xFF else r
                            val a = if (bpp == 4) inflated[4].toInt() and 0xFF else 0xFF
                            firstPixel = android.graphics.Color.argb(a, r, g, b)
                        }
                    }
                    break
                }
                pos += 12 + len
            }
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(firstPixel)
            return bitmap
        }

        private fun readInt(bytes: ByteArray, offset: Int): Int =
            ((bytes[offset].toInt() and 0xFF) shl 24) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                (bytes[offset + 3].toInt() and 0xFF)

        private fun inflateFirstBytes(data: ByteArray, max: Int): ByteArray? {
            return try {
                val inflater = java.util.zip.Inflater()
                try {
                    inflater.setInput(data)
                    val out = ByteArray(max)
                    val n = inflater.inflate(out)
                    if (n <= 0) ByteArray(0) else out.copyOfRange(0, n)
                } finally {
                    inflater.end()
                }
            } catch (_: Exception) {
                null
            }
        }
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

    // W-05/N-05: cancelCountryCodeTest() during testAllCountryCodes must prevent MSG_COUNTRY_CODE_START.
    @Test
    fun testAllCountryCodesDropsStaleRequestBeforeSendingStart() {
        MmkvManager.encodeSubsList(mutableListOf("group-a"))
        seedProfile("cc-1", "group-a")
        MmkvManager.encodeServerList(mutableListOf("cc-1"), "group-a")

        val viewModel = MainViewModel(app)
        viewModel.subscriptionIdChanged("group-a")
        assertEquals(listOf("cc-1"), viewModel.serversCache.map { it.guid })

        val superseded = AtomicBoolean(false)
        Round4ShadowMmkv.onDecodeString = { id, key ->
            if (id == "SERVER_AFF" && key == "cc-1" && superseded.compareAndSet(false, true)) {
                viewModel.cancelCountryCodeTest()
            }
        }
        try {
            val parentJob = viewModel.viewModelScope.coroutineContext[Job]!!
            val beforeChildren = parentJob.children.toSet()
            shadowOf(app).clearStartedServices()

            viewModel.testAllCountryCodes()

            val launchedJobs = parentJob.children.filter { it !in beforeChildren }.toList()
            launchedJobs.forEach(::awaitJob)

            assertTrue("Hook must have cancelled the active country-code test", superseded.get())
            assertNull(
                "Stale testAllCountryCodes request must not send START service intent",
                shadowOf(app).nextStartedService,
            )
            val stopped = shadowOf(app).nextStoppedService
            assertNotNull("cancelCountryCodeTest must stop the country-code test service", stopped)
            assertEquals(
                "com.miku.ray.service.CountryCodeTestService",
                stopped.component?.className,
            )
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

    // R-02: refreshAllGroupCaches must re-check reloadGeneration under the lock so stale
    // group snapshots never overwrite a newer publication.
    @Test
    fun refreshAllGroupCachesDropsStaleSnapshotsAfterGenerationChanges() {
        MmkvManager.encodeSubsList(mutableListOf("group-a"))
        seedProfile("g-1", "group-a")
        seedProfile("g-2", "group-a")
        MmkvManager.encodeServerList(mutableListOf("g-1"), "group-a")

        val viewModel = MainViewModel(app)
        assertEquals("Test must start on the home group", "", viewModel.subscriptionId)
        assertEquals(listOf("g-1"), viewModel.serversCache.map { it.guid })

        val g1Decodes = AtomicInteger(0)
        val staleParked = CountDownLatch(1)
        val releaseStale = CountDownLatch(1)
        val staleParkedOnce = AtomicBoolean(false)
        Round4ShadowMmkv.onDecodeString = { id, key ->
            if (id == "PROFILE_FULL_CONFIG" && key == "g-1" && g1Decodes.incrementAndGet() == 2 &&
                staleParkedOnce.compareAndSet(false, true)
            ) {
                staleParked.countDown()
                releaseStale.await(5, TimeUnit.SECONDS)
            }
        }

        val staleRefresh = viewModel.refreshServerList(updateSubscription = true)
        try {
            assertTrue("Expected updateSubscription refresh to park in buildAllGroupCaches", staleParked.await(5, TimeUnit.SECONDS))

            // A newer reload lands while the stale group-cache build is parked.
            MmkvManager.encodeServerList(mutableListOf("g-2"), "group-a")
            viewModel.subscriptionIdChangedAsync("")
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            val mainLooper = shadowOf(Looper.getMainLooper())
            while ((viewModel.serversForGroup("").value.map { it.guid } != listOf("g-2") ||
                    viewModel.serversForGroup("group-a").value.map { it.guid } != listOf("g-2")) &&
                System.nanoTime() < deadline
            ) {
                mainLooper.idle()
                Thread.sleep(5)
            }
            assertEquals(listOf("g-2"), viewModel.serversForGroup("").value.map { it.guid })

            releaseStale.countDown()
            awaitJob(staleRefresh)
            assertEquals(
                "Stale refreshAllGroupCaches must not overwrite newer home-group snapshot",
                listOf("g-2"),
                viewModel.serversForGroup("").value.map { it.guid },
            )
            assertEquals(
                "Stale refreshAllGroupCaches must not overwrite newer group snapshot",
                listOf("g-2"),
                viewModel.serversForGroup("group-a").value.map { it.guid },
            )
            assertEquals(listOf("g-2"), viewModel.serversState.value.map { it.guid })
        } finally {
            releaseStale.countDown()
            Round4ShadowMmkv.onDecodeString = null
            awaitJob(staleRefresh)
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

    // R-02: an older refreshServerList that loses the publish race must cancel only its own
    // stale job, never the newer caller's job; the newer generation must complete and reload.
    @Test
    fun olderRefreshServerListPublishDoesNotCancelNewerReloadJob() {
        MmkvManager.encodeSubsList(mutableListOf("group-a"))
        seedProfile("old-1", "group-a")
        seedProfile("new-1", "group-a")
        MmkvManager.encodeServerList(mutableListOf("old-1"), "group-a")

        val viewModel = MainViewModel(app)
        viewModel.subscriptionIdChanged("group-a")
        assertEquals(listOf("old-1"), viewModel.serversCache.map { it.guid })

        val newerParked = CountDownLatch(1)
        val releaseNewer = CountDownLatch(1)
        val parkedNewerOnce = AtomicBoolean(false)
        Round4ShadowMmkv.onDecodeString = { id, key ->
            if (id == "PROFILE_FULL_CONFIG" && key == "new-1" && parkedNewerOnce.compareAndSet(false, true)) {
                newerParked.countDown()
                releaseNewer.await(5, TimeUnit.SECONDS)
            }
        }

        MmkvManager.encodeServerList(mutableListOf("new-1"), "group-a")
        // Unconfined resumes inline on the first true emission, before the outer refresh
        // launches. The nested refresh publishes its job first and blocks in MMKV.
        lateinit var newerJob: Job
        val observer = viewModel.viewModelScope.launch(Dispatchers.Unconfined) {
            viewModel.isRefreshing.first { it }
            newerJob = viewModel.refreshServerList()
        }
        val olderJob = viewModel.refreshServerList()
        try {
            assertTrue("Nested refresh must publish first", observer.isCompleted)
            assertFalse("Older publish must not cancel the newer reload job", newerJob.isCancelled)
            assertTrue("Newer refresh must park inside decode", newerParked.await(5, TimeUnit.SECONDS))
            awaitJob(olderJob)

            assertTrue("Newer reload must still be active", newerJob.isActive)

            releaseNewer.countDown()
            awaitJob(newerJob)
            assertFalse("Newer job must complete without cancellation", newerJob.isCancelled)
            assertEquals(
                "Newer reload must publish its list snapshot after the stale caller unwinds",
                listOf("new-1"),
                viewModel.serversState.value.map { it.guid },
            )
            assertEquals(
                "Newer reload must publish its cache snapshot after the stale caller unwinds",
                listOf("new-1"),
                viewModel.serversCache.map { it.guid },
            )
            assertFalse("isRefreshing must be false after all jobs finish", viewModel.isRefreshing.value)
        } finally {
            releaseNewer.countDown()
            Round4ShadowMmkv.onDecodeString = null
            observer.cancel()
            awaitJob(olderJob)
            awaitJob(newerJob)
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

    // T-02: BannerColorExtractor vertically decodes a content-URI image with bounded sampling,
    // persists PREF_BANNER_COLOR, reports false for missing/corrupt streams, and recycles bitmaps.
    @Test
    @Config(shadows = [Round4ShadowMmkv::class, Round5ShadowBlurNative::class, Round4ShadowBitmapFactory::class])
    fun bannerColorExtractorSamplesAndPersistsFromContentUriWithCleanup() {
        val appContext = app
        // 2048x1024 decoded from encoded PNG via BitmapFactory(ShadowBitmapFactory) without sampling
        // would be 2048x1024; calculateInSampleSize caps it to 512 regardless of source.
        // Use hints to force a large logical source size: outWidth=2048/outHeight=1024 via hints.
        val sourceBitmap = Bitmap.createBitmap(2048, 1024, Bitmap.Config.ARGB_8888)
        sourceBitmap.eraseColor(android.graphics.Color.rgb(30, 120, 200))
        val encoded = java.io.ByteArrayOutputStream()
        assertTrue("Test PNG must encode", sourceBitmap.compress(Bitmap.CompressFormat.PNG, 100, encoded))
        val bytes = encoded.toByteArray()

        val validUri = Uri.parse("content://com.mikubox.mihomo.test.round5/banner-large.png")
        shadowOf(appContext.contentResolver).registerInputStreamSupplier(validUri) {
            java.io.ByteArrayInputStream(bytes)
        }
        try {
            Round4ShadowBitmapFactory.reset()
            val validDone = java.util.concurrent.atomic.AtomicReference<Boolean?>()
            extractBannerColorOnMain(appContext, validUri, validDone)

            assertEquals("Valid image must report color changed", true, validDone.get())
            val savedColor = MmkvManager.decodeSettingsInt(AppConfig.PREF_BANNER_COLOR, 0)
            assertNotEquals("PREF_BANNER_COLOR must be persisted", 0, savedColor)
            assertTrue(
                "Expected a sampled decode pass with inSampleSize = 4 for 2048x1024 source, saw ${Round4ShadowBitmapFactory.inSampleSizes}",
                Round4ShadowBitmapFactory.inSampleSizes.any { it == 4 },
            )
            assertTrue(
                "Expected bound pass to be followed by sampled decode pass",
                Round4ShadowBitmapFactory.sawBoundsPass && Round4ShadowBitmapFactory.inSampleSizes.isNotEmpty(),
            )
            assertTrue(
                "Sampled decode bitmap must be bounded to <= ${BannerColorExtractor.MAX_DECODE_DIMENSION}px, saw ${Round4ShadowBitmapFactory.decodedBitmaps.map { "${it.width}x${it.height}" }}",
                Round4ShadowBitmapFactory.decodedBitmaps.all {
                    it.width <= BannerColorExtractor.MAX_DECODE_DIMENSION &&
                        it.height <= BannerColorExtractor.MAX_DECODE_DIMENSION
                },
            )
            assertTrue(
                "Expected at least one decoded bitmap",
                Round4ShadowBitmapFactory.decodedBitmaps.isNotEmpty(),
            )
            assertTrue(
                "Decoded bitmap used for palette extraction must be recycled",
                Round4ShadowBitmapFactory.decodedBitmaps.any { it.isRecycled },
            )
        } finally {
            Round4ShadowBitmapFactory.reset()
        }

        // Corrupt stream: decode yields null -> onDone(false), preference unchanged.
        val corruptUri = Uri.parse("content://com.mikubox.mihomo.test.round5/banner-corrupt.png")
        shadowOf(appContext.contentResolver).registerInputStreamSupplier(corruptUri) {
            java.io.ByteArrayInputStream(byteArrayOf(1, 2, 3, 4, 5))
        }
        val corruptDone = java.util.concurrent.atomic.AtomicReference<Boolean?>()
        extractBannerColorOnMain(appContext, corruptUri, corruptDone)
        val savedBefore = MmkvManager.decodeSettingsInt(AppConfig.PREF_BANNER_COLOR, 0)
        assertEquals("Corrupt image must report false", false, corruptDone.get())
        assertEquals(
            "Corrupt image must not overwrite preference",
            savedBefore,
            MmkvManager.decodeSettingsInt(AppConfig.PREF_BANNER_COLOR, 0),
        )

        // Missing stream: openInputStream returns null -> onDone(false).
        val missingUri = Uri.parse("content://com.mikubox.mihomo.test.round5/banner-missing.png")
        val missingDone = java.util.concurrent.atomic.AtomicReference<Boolean?>()
        extractBannerColorOnMain(appContext, missingUri, missingDone)
        assertEquals("Missing stream must report false", false, missingDone.get())
    }

    // W-02: BlurView.destroy() tears down the pre-draw listener and destroy()s the algorithm once;
    // BlurBottomStatusController.destroy removes the BlobView; MainActivity.onDestroy leaves
    // bindingDelegate uninitialized when no binding was inflated.
    @Test
    fun blurViewDestroyStopsPreDrawListenerAndReleasesAlgorithm() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.AppThemeBase)
            val destroyCount = AtomicInteger(0)
            val blurCalls = AtomicInteger(0)
            val root = FrameLayout(activity)
            val blurView = BlurView(activity)
            root.addView(blurView, FrameLayout.LayoutParams(200, 200))
            blurView.measure(
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
            )
            blurView.layout(0, 0, 200, 200)
            root.measure(
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
            )
            root.layout(0, 0, 200, 200)
            blurView.setupWith(root, recordingAlgorithm(destroyCount, blurCalls))

            // Pre-draw dispatch must reach the blur algorithm before destroy().
            val baseline = blurCalls.get()
            root.viewTreeObserver.dispatchOnPreDraw()
            val callsBeforeDestroy = blurCalls.get()
            assertTrue("PreDrawBlurController must invoke algorithm.blur on preDraw before destroy", callsBeforeDestroy > baseline)

            blurView.destroy()
            assertEquals("algorithm.destroy must run exactly once", 1, destroyCount.get())

            // After destroy() the controller's pre-draw listener must be removed and no longer call the algorithm.
            root.viewTreeObserver.dispatchOnPreDraw()
            assertEquals(
                "Destroyed BlurView must not invoke algorithm blur on later pre-draw passes",
                callsBeforeDestroy,
                blurCalls.get(),
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    // W-02: BlurBottomStatusController.destroy detaches a BlobView that was attached through
    // applyState, and leaves no BlobView child behind; MainActivity.onDestroy is safe to call with
    // blur bottom status enabled and never inflates an uninitialized binding.
    @Test
    @Config(sdk = [31], shadows = [Round4ShadowMmkv::class, Round5ShadowBlurNative::class])
    fun blurBottomStatusDestroyDetachesBlobViewAndMainActivityDestroyIsSafe() {
        MmkvManager.encodeSettings(AppConfig.PREF_BLUR_BOTTOM_STATUS, true)
        MmkvManager.encodeSettings(AppConfig.PREF_BLUR_BOTTOM_BLOB_ANIM, true)
        val host = Robolectric.buildActivity(androidx.appcompat.app.AppCompatActivity::class.java).setup()
        try {
            val activity = host.get()
            activity.setTheme(R.style.AppThemeBase)
            val binding = com.miku.ray.databinding.ActivityMainBinding.inflate(activity.layoutInflater)
            FrameLayout(activity).addView(binding.root)
            BlurBottomStatusController.applyState(activity, binding) {}

            val status = binding.blurBottomStatus
            val blobChildrenBefore = (0 until status.childCount).count { status.getChildAt(it) is com.miku.ray.widget.BlobView }
            assertTrue("Expected a BlobView child when blob animation is enabled", blobChildrenBefore > 0)

            BlurBottomStatusController.destroy(status, binding.routingMode)
            val blobChildrenAfter = (0 until status.childCount).count { status.getChildAt(it) is com.miku.ray.widget.BlobView }
            assertEquals("destroy must detach the BlobView", 0, blobChildrenAfter)
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test
    fun mainActivityOnDestroyBeforeBindingInitializationDoesNotInflateBinding() {
        val controller = Robolectric.buildActivity(com.miku.ray.ui.main.MainActivity::class.java)
        val activity = controller.get()
        activity.setTheme(R.style.AppThemeBase)
        // Interrupt binding inflation after super.onCreate has attached the fragments.
        val interrupted = AssertionError("Stop before the main layout is inflated")
        var attempts = 0
        activity.layoutInflater.setFactory { _, _, attrs ->
            if (attrs.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "id", 0) == R.id.main_content) {
                attempts++
                throw interrupted
            }
            null
        }
        val failure = runCatching { controller.create() }.exceptionOrNull()
        assertTrue("Unexpected creation result: $failure", generateSequence(failure) { it.cause }.any { it === interrupted })
        // Interrupted creation skipped ReportFragment's post-create callback.
        (activity.lifecycle as LifecycleRegistry).handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        controller.destroy()
        assertTrue(activity.isDestroyed)
        assertEquals("Destroy must not retry binding inflation", 1, attempts)
    }

    private fun recordingAlgorithm(destroyCount: AtomicInteger, blurCalls: AtomicInteger? = null): BlurAlgorithm = object : BlurAlgorithm {
        override fun blur(bitmap: Bitmap, blurRadius: Float): Bitmap {
            blurCalls?.incrementAndGet()
            return bitmap
        }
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

    /**
     * Runs the real suspend extractor on the main dispatcher while pumping Robolectric's
     * main looper so withContext(Dispatchers.Main) callbacks inside extractAndSave complete.
     */
    private fun extractBannerColorOnMain(
        context: android.content.Context,
        uri: Uri,
        done: java.util.concurrent.atomic.AtomicReference<Boolean?>,
    ) {
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
            BannerColorExtractor.extractAndSave(context, uri) { done.set(it) }
        }
        val mainLooper = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (done.get() == null && System.nanoTime() < deadline) {
            mainLooper.idle()
            Thread.sleep(5)
        }
        assertNotNull("BannerColorExtractor.extractAndSave did not invoke onDone", done.get())
    }
}
