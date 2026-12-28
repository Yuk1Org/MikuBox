package com.mikubox.mihomo

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.view.menu.MenuBuilder
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.dto.GroupMapItem
import com.miku.ray.dto.RealPingProgress
import com.miku.ray.dto.TestProgressInfo
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.logcat.LogcatViewModel
import com.miku.ray.ui.main.GroupPagerAdapter
import com.miku.ray.ui.main.GroupServerFragment
import com.miku.ray.ui.main.MainActivity
import com.miku.ray.ui.main.MainViewModel
import com.miku.ray.ui.perappproxy.PerAppProxyActivity
import com.miku.ray.util.InProcessLogBuffer
import com.miku.ray.util.JsonUtil
import com.miku.ray.util.LogPriority
import com.miku.ray.util.MessageUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [Round4ShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.round4_ui_state"],
)
class Round4UiStateTest {
    private lateinit var app: Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        Round4ShadowMmkv.reset()
        InProcessLogBuffer.clear()
    }

    @After
    fun tearDown() {
        InProcessLogBuffer.clear()
        Round4ShadowMmkv.reset()
    }

    private fun seedProfile(
        guid: String,
        subId: String,
        remarks: String = guid,
        server: String = "$guid.example.com",
    ) {
        MmkvManager.encodeServerConfig(
            guid,
            ProfileItem(
                remarks = remarks,
                subscriptionId = subId,
                configType = EConfigType.SHADOWSOCKS,
                server = server,
                serverPort = "443",
                method = "aes-128-gcm",
                password = "secret",
            ),
        )
    }

    // K-04: serversCache concurrent iteration/mutation must never throw CME.
    @Test
    fun serversCacheConcurrentIterationAndMutationNeverThrows() {
        MmkvManager.encodeSubsList(mutableListOf("group-a", "group-b"))
        val guidsA = (1..25).map { "a-$it" }
        val guidsB = (1..25).map { "b-$it" }
        guidsA.forEach { seedProfile(it, "group-a") }
        guidsB.forEach { seedProfile(it, "group-b") }
        MmkvManager.encodeServerList(guidsA.toMutableList(), "group-a")
        MmkvManager.encodeServerList(guidsB.toMutableList(), "group-b")

        val viewModel = MainViewModel(app)
        viewModel.subscriptionIdChanged("group-a")

        val stop = AtomicBoolean(false)
        val failure = AtomicReference<Throwable?>(null)
        val started = CountDownLatch(2)

        val writer = Thread {
            started.countDown()
            started.await()
            try {
                repeat(60) { round ->
                    if (round % 2 == 0) {
                        viewModel.subscriptionIdChanged("group-b")
                    } else {
                        viewModel.subscriptionIdChanged("group-a")
                    }
                    viewModel.updateCache()
                }
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            } finally {
                stop.set(true)
            }
        }

        val reader = Thread {
            started.countDown()
            started.await()
            try {
                while (!stop.get()) {
                    var count = 0
                    for (entry in viewModel.serversCache) {
                        assertNotNull(entry.guid)
                        count++
                    }
                    assertEquals("Expected immutable group snapshot of 25 entries, got $count", 25, count)
                    viewModel.getPosition("a-10")
                }
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            }
        }

        writer.start()
        reader.start()
        writer.join(10_000L)
        stop.set(true)
        reader.join(5_000L)

        assertFalse("Writer thread must finish", writer.isAlive)
        assertFalse("Reader thread must finish", reader.isAlive)
        assertNull("Unexpected concurrent exception: ${failure.get()}", failure.get())
    }

    // K-05: logsetsAll concurrent iteration/mutation must never throw CME and snapshots stay immutable.
    @Test
    fun logsetsAllConcurrentIterationAndMutationNeverThrows() {
        val viewModel = LogcatViewModel()
        repeat(80) { i ->
            InProcessLogBuffer.append(LogPriority.INFO, "MikuBox", "seed-line-$i")
        }
        viewModel.loadLogcat()
        val initialSnapshot = viewModel.getAllUnfiltered()
        assertEquals(80, initialSnapshot.size)

        val stop = AtomicBoolean(false)
        val failure = AtomicReference<Throwable?>(null)
        val started = CountDownLatch(2)

        val writer = Thread {
            started.countDown()
            started.await()
            try {
                repeat(30) { i ->
                    InProcessLogBuffer.append(LogPriority.INFO, "MikuBox", "live-line-$i")
                    viewModel.loadLogcat()
                    if (i % 5 == 0) {
                        viewModel.clearLogcat()
                    }
                }
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            } finally {
                stop.set(true)
            }
        }

        val reader = Thread {
            started.countDown()
            started.await()
            try {
                while (!stop.get()) {
                    val snapshot = viewModel.getAllUnfiltered()
                    for (line in snapshot) {
                        assertNotNull(line)
                    }
                    viewModel.filter("live-line")
                    viewModel.filter("")
                }
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            }
        }

        writer.start()
        reader.start()
        writer.join(10_000L)
        stop.set(true)
        reader.join(5_000L)

        assertNull("Unexpected concurrent exception: ${failure.get()}", failure.get())
        assertEquals("Previously captured snapshot must not be mutated", 80, initialSnapshot.size)
    }

    // K-07: literal case-insensitive matching eliminates ReDoS backtracking on Main thread.
    @Test
    fun filterConfigUsesLiteralCaseInsensitiveMatchWithoutRegexBacktracking() {
        seedProfile("redos", AppConfig.DEFAULT_SUBSCRIPTION_ID, remarks = "a".repeat(35))
        seedProfile("literal", AppConfig.DEFAULT_SUBSCRIPTION_ID, remarks = "Node (a+b) [EU]")
        MmkvManager.encodeServerList(mutableListOf("redos", "literal"), AppConfig.DEFAULT_SUBSCRIPTION_ID)

        val viewModel = MainViewModel(app)
        viewModel.subscriptionIdChanged(AppConfig.DEFAULT_SUBSCRIPTION_ID)

        val startNanos = System.nanoTime()
        viewModel.filterConfig("((a+)*)+b")
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
        assertTrue("Expected literal non-regex match to finish rapidly, took ${elapsedMs}ms", elapsedMs < 500L)
        assertTrue("ReDoS pattern must not match 'a'.repeat(35)", viewModel.serversCache.isEmpty())

        viewModel.filterConfig("(A+B)")
        assertEquals(listOf("literal"), viewModel.serversCache.map { it.guid })

        viewModel.filterConfig("[unclosed")
        assertTrue("Unclosed bracket must be treated as literal without throwing", viewModel.serversCache.isEmpty())
    }

    // K-09: stale IO reload generation must not overwrite newer snapshot for the SAME targetSubId
    // and must not clear isRefreshing while a newer refresh is still running.
    @Test
    fun staleReloadGenerationDoesNotOverwriteNewerTab() {
        MmkvManager.encodeSubsList(mutableListOf("group-a", "group-b"))
        seedProfile("A-0", "group-a")
        seedProfile("A-old", "group-a")
        seedProfile("A-new", "group-a")
        seedProfile("B1", "group-b")
        MmkvManager.encodeServerList(mutableListOf("A-0"), "group-a")
        MmkvManager.encodeServerList(mutableListOf("B1"), "group-b")

        val viewModel = MainViewModel(app)
        viewModel.subscriptionIdChanged("group-a")
        assertEquals(listOf("A-0"), viewModel.serversCache.map { it.guid })

        val observed = CopyOnWriteArrayList<List<String>>()
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        collectorScope.launch {
            viewModel.serversState.collect { list ->
                observed.add(list.map { it.guid })
            }
        }
        observed.clear()

        val firstReloadParked = CountDownLatch(1)
        val releaseFirstReload = CountDownLatch(1)
        val freshReloadParked = CountDownLatch(1)
        val releaseFreshReload = CountDownLatch(1)
        val parkedOldOnce = AtomicBoolean(false)
        val parkedNewOnce = AtomicBoolean(false)
        Round4ShadowMmkv.onDecodeString = { id, key ->
            if (id == "PROFILE_FULL_CONFIG" && key == "A-old" && parkedOldOnce.compareAndSet(false, true)) {
                firstReloadParked.countDown()
                releaseFirstReload.await(5, TimeUnit.SECONDS)
            } else if (id == "PROFILE_FULL_CONFIG" && key == "A-new" && parkedNewOnce.compareAndSet(false, true)) {
                freshReloadParked.countDown()
                releaseFreshReload.await(5, TimeUnit.SECONDS)
            }
        }

        // Wait for jobs on IO while pumping Robolectric's Main looper so withContext(Dispatchers.Main) never deadlocks.
        fun awaitJob(job: kotlinx.coroutines.Job) {
            val mainLooper = shadowOf(Looper.getMainLooper())
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!job.isCompleted && System.nanoTime() < deadline) {
                mainLooper.idle()
                Thread.sleep(5)
            }
            assertTrue("Job did not finish within 5s", job.isCompleted)
        }

        // First reload reads group-a = [A-old] and parks inside decodeServerConfig("A-old").
        MmkvManager.encodeServerList(mutableListOf("A-old"), "group-a")
        val staleRefresh = viewModel.refreshServerList(updateSubscription = false)
        var freshRefresh: kotlinx.coroutines.Job? = null
        try {
            assertTrue("First reload should park on A-old", firstReloadParked.await(5, TimeUnit.SECONDS))
            assertTrue("isRefreshing must be true while first reload is active", viewModel.isRefreshing.value)

            // Mutate group-a and switch group-a -> group-b -> group-a while stale reload is parked.
            MmkvManager.encodeServerList(mutableListOf("A-new"), "group-a")
            viewModel.subscriptionIdChangedAsync("group-b")
            viewModel.subscriptionIdChangedAsync("group-a")
            freshRefresh = viewModel.refreshServerList(updateSubscription = false)

            releaseFirstReload.countDown()
            assertTrue("Newer reload should park on A-new", freshReloadParked.await(5, TimeUnit.SECONDS))
            awaitJob(staleRefresh)

            assertTrue(
                "Stale reload finally must not clear isRefreshing while newer refresh is active",
                viewModel.isRefreshing.value,
            )

            releaseFreshReload.countDown()
            awaitJob(freshRefresh)

            assertFalse("Stale A-old snapshot must never be emitted: $observed", observed.any { it == listOf("A-old") })
            assertEquals("group-a", viewModel.subscriptionId)
            assertEquals(listOf("A-new"), viewModel.serversCache.map { it.guid })
            assertEquals(listOf("A-new"), viewModel.serversState.value.map { it.guid })
            assertFalse("isRefreshing must return to false after newest refresh completes", viewModel.isRefreshing.value)
        } finally {
            releaseFirstReload.countDown()
            releaseFreshReload.countDown()
            Round4ShadowMmkv.onDecodeString = null
            val cleanupDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            val mainLooper = shadowOf(Looper.getMainLooper())
            while ((!staleRefresh.isCompleted || freshRefresh?.isCompleted == false) && System.nanoTime() < cleanupDeadline) {
                mainLooper.idle()
                Thread.sleep(5)
            }
            collectorScope.cancel()
        }
    }

    // K-10: empty-target testAllRealPing cleanup must not clobber a newer activeTestId or testProgress.
    @Test
    fun emptyTestAllRealPingDoesNotClearNewerActiveTestId() {
        val viewModel = MainViewModel(app)
        viewModel.subscriptionIdChanged("empty-group")
        assertTrue(viewModel.serversCache.isEmpty())

        val mainLooper = shadowOf(Looper.getMainLooper())
        mainLooper.idle()

        val activeTestIdField = MainViewModel::class.java
            .getDeclaredField("activeTestId")
            .apply { isAccessible = true }

        val subIdsReads = AtomicInteger(0)
        Round4ShadowMmkv.onDecodeString = { id, key ->
            if (id == "MAIN" && key == "SUB_IDS") {
                subIdsReads.incrementAndGet()
            }
        }

        viewModel.testAllRealPing()
        val testIdA = activeTestIdField.get(viewModel) as? String
        assertNotNull(testIdA)

        // Synchronously drain tasks until Dispatchers.Default runs A's Main-thread re-check (2nd SUB_IDS read),
        // stopping before A's cleanup task runs.
        waitUntilCondition(timeoutMs = 5_000L, message = "A's Main-thread empty check should execute") {
            if (subIdsReads.get() >= 2) {
                true
            } else if (!mainLooper.isIdle) {
                mainLooper.runOneTask()
                subIdsReads.get() >= 2
            } else {
                LockSupport.parkNanos(1_000_000L)
                false
            }
        }
        // Wait until A's cleanup continuation is enqueued on the paused Main looper.
        waitUntilCondition(timeoutMs = 5_000L, message = "A's cleanup runnable should be queued on Main looper") {
            if (!mainLooper.isIdle) {
                true
            } else {
                LockSupport.parkNanos(1_000_000L)
                false
            }
        }
        assertEquals("A's cleanup must not have run before test B starts", testIdA, activeTestIdField.get(viewModel))

        // Start a newer test B before A's queued cleanup executes on Main.
        seedProfile("B1", "empty-group")
        MmkvManager.encodeServerList(mutableListOf("B1"), "empty-group")
        viewModel.reloadServerList(notify = false)
        viewModel.testAllRealPing()
        val testIdB = activeTestIdField.get(viewModel) as? String
        assertNotNull(testIdB)
        assertNotEquals(testIdA, testIdB)

        // Drain A's queued Main-thread cleanup; B's activeTestId and observable testProgress must stay intact.
        mainLooper.idle()
        assertEquals(testIdB, activeTestIdField.get(viewModel))

        MessageUtil.sendMsg2UI(app, AppConfig.MSG_MEASURE_CONFIG_NOTIFY, JsonUtil.toJson(RealPingProgress(testIdB!!, 1, 2)))
        mainLooper.idle()
        assertEquals(
            TestProgressInfo(guid = "", delayMillis = -1L, current = 1, total = 2),
            viewModel.testProgress.value,
        )
    }

    // K-code #1: GroupServerFragment.onDestroyView() must clear RecyclerView.adapter.
    @Test
    fun groupServerFragmentOnDestroyViewClearsRecyclerViewAdapter() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        try {
            val activity = controller.get()
            val fragment = GroupServerFragment.newInstance("default")
            activity.supportFragmentManager.beginTransaction()
                .add(android.R.id.content, fragment, "test-group-fragment-destroy")
                .commitNow()
            shadowOf(Looper.getMainLooper()).idle()

            val recycler = fragment.requireView().findViewById<RecyclerView>(R.id.recycler_view)
            assertNotNull("Expected RecyclerView adapter while view is alive", recycler.adapter)

            activity.supportFragmentManager.beginTransaction()
                .remove(fragment)
                .commitNow()
            shadowOf(Looper.getMainLooper()).idle()

            assertNull("onDestroyView must clear binding.recyclerView.adapter", recycler.adapter)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    // K-code #10: PerAppProxyActivity.importProxyApp() honors first-line true/false mode
    // and rejects header-only empty imports.
    @Test
    fun perAppProxyImportHonorsHeaderModeAndRejectsEmptyHeaderOnly() {
        listOf("com.example.alpha" to "Alpha", "com.example.beta" to "Beta").forEach { (pkg, label) ->
            shadowOf(app.packageManager).installPackage(
                PackageInfo().apply {
                    packageName = pkg
                    applicationInfo = ApplicationInfo().apply {
                        packageName = pkg
                        nonLocalizedLabel = label
                    }
                },
            )
        }

        val controller = Robolectric.buildActivity(PerAppProxyActivity::class.java).setup()
        try {
            val activity = controller.get()
            val recycler = activity.findViewById<RecyclerView>(R.id.recycler_view)
            waitUntilCondition(timeoutMs = 10_000L, message = "PerAppProxyActivity should load installed apps") {
                shadowOf(Looper.getMainLooper()).idle()
                if (recycler.adapter != null && recycler.adapter!!.itemCount >= 2) {
                    true
                } else {
                    LockSupport.parkNanos(10_000_000L)
                    false
                }
            }

            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val chipPerApp = activity.findViewById<Chip>(R.id.chip_per_app_proxy)
            val chipBypass = activity.findViewById<Chip>(R.id.chip_bypass_apps)
            val importItem = MenuBuilder(activity).add(0, R.id.import_proxy_app, 0, "import")

            // 1. Header "true" enables bypass mode and selects everything except listed packages.
            assertFalse(chipBypass.isChecked)
            clipboard.setPrimaryClip(ClipData.newPlainText("packages", "true\ncom.example.alpha"))
            assertTrue(activity.onOptionsItemSelected(importItem))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Header 'true' must enable bypass chip", chipBypass.isChecked)
            assertTrue("Successful import must enable per-app chip", chipPerApp.isChecked)
            assertTrue(MmkvManager.decodeSettingsBool(AppConfig.PREF_BYPASS_APPS, false))
            val bypassSet = MmkvManager.decodeSettingsStringSet(AppConfig.PREF_PER_APP_PROXY_SET).orEmpty()
            assertFalse("Bypass mode must exclude listed package: $bypassSet", "com.example.alpha" in bypassSet)
            assertTrue("Bypass mode must include unlisted package: $bypassSet", "com.example.beta" in bypassSet)

            // 2. Header "false" switches bypass mode off and selects the listed package.
            clipboard.setPrimaryClip(ClipData.newPlainText("packages", "false\ncom.example.alpha"))
            assertTrue(activity.onOptionsItemSelected(importItem))
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("Header 'false' must disable bypass chip", chipBypass.isChecked)
            assertFalse(MmkvManager.decodeSettingsBool(AppConfig.PREF_BYPASS_APPS, true))
            val proxySet = MmkvManager.decodeSettingsStringSet(AppConfig.PREF_PER_APP_PROXY_SET).orEmpty()
            assertTrue("Proxy mode must select listed package: $proxySet", "com.example.alpha" in proxySet)

            // 3. Header-only empty imports must be rejected without enabling per-app proxy or loading defaults.
            chipPerApp.isChecked = false
            chipBypass.isChecked = false
            shadowOf(Looper.getMainLooper()).idle()
            for (headerOnly in listOf("true\n   \n", "false")) {
                clipboard.setPrimaryClip(ClipData.newPlainText("packages", headerOnly))
                assertTrue(activity.onOptionsItemSelected(importItem))
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(activity.getString(R.string.toast_failure), latestSnackbarMessage(activity))
                assertFalse("Header-only import '$headerOnly' must not enable per-app proxy", chipPerApp.isChecked)
                assertFalse("Header-only import '$headerOnly' must not toggle bypass chip", chipBypass.isChecked)
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }

    // K-15.3: GroupPagerAdapter must assign distinct, stable item IDs even for hashCode collisions.
    @Test
    fun groupPagerAdapterAssignsDistinctStableIdsForCollidingHashCodes() {
        assertEquals("FB".hashCode(), "Ea".hashCode())
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val adapter = GroupPagerAdapter(
                controller.get(),
                listOf(GroupMapItem("FB", "Group FB"), GroupMapItem("Ea", "Group Ea")),
            )
            val idFb = adapter.getItemId(0)
            val idEa = adapter.getItemId(1)
            assertNotEquals("Colliding group IDs must produce distinct item IDs", idFb, idEa)
            assertTrue(adapter.containsItem(idFb))
            assertTrue(adapter.containsItem(idEa))

            adapter.update(listOf(GroupMapItem("Ea", "Group Ea"), GroupMapItem("FB", "Group FB")))
            assertEquals(idEa, adapter.getItemId(0))
            assertEquals(idFb, adapter.getItemId(1))

            adapter.update(listOf(GroupMapItem("Ea", "Group Ea")))
            assertTrue(adapter.containsItem(idEa))
            assertFalse(adapter.containsItem(idFb))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    // K-15.4: mergeByTimestamp must order Jan 1 newer than Dec 31 across New Year rollover.
    @Test
    fun logcatMergeByTimestampHandlesNewYearRollover() {
        val viewModel = LogcatViewModel()
        val dec31 = "12-31 23:59:59.000 I/MikuBox(1/t): old-year"
        val jan01 = "01-01 00:00:01.000 I/MikuBox(1/t): new-year"
        val noTimestamp = "continuation stack trace line"

        val refs = listOf(
            utcMillis(2027, Calendar.JANUARY, 1, 0, 0, 5),
            utcMillis(2026, Calendar.DECEMBER, 31, 23, 59, 59),
            utcMillis(2026, Calendar.DECEMBER, 28, 8, 0, 0),
        )
        for (ref in refs) {
            val merged = viewModel.mergeByTimestamp(listOf(dec31, noTimestamp), listOf(jan01), ref)
            assertEquals("Expected Jan 1 before Dec 31 for ref=$ref", listOf(jan01, dec31, noTimestamp), merged)
        }
    }

    // K-code #8: readLinesWithin must cap both line count (10,000) and byte budget (2 MiB).
    @Test
    fun readLinesWithinCapsLineCountAndByteBudget() {
        val viewModel = LogcatViewModel()

        // 1. Line count cap: 12,000 short lines -> keeps newest 10,000 lines reversed.
        val manyLines = (0 until 12_000).joinToString("\n") { "line-$it" }
        val lineCapped = viewModel.readLinesWithin(fakeProcess(manyLines))
        assertNotNull(lineCapped)
        assertEquals(10_000, lineCapped!!.size)
        assertEquals("line-11999", lineCapped.first())
        assertEquals("line-2000", lineCapped.last())

        // 2. Byte budget cap: 300 lines of 10,000 chars (~3 MiB) -> capped at <= 2 MiB, newest kept.
        val bigPayload = (0 until 300).joinToString("\n") { idx ->
            val prefix = "$idx:"
            prefix + "x".repeat(10_000 - prefix.length)
        }
        val byteCapped = viewModel.readLinesWithin(fakeProcess(bigPayload))
        assertNotNull(byteCapped)
        val totalChars = byteCapped!!.sumOf { it.length.toLong() + 1L }
        assertTrue("Expected total bytes <= 2 MiB, got $totalChars", totalChars <= 2L * 1024L * 1024L)
        assertTrue("Newest line must be preserved", byteCapped.first().startsWith("299:"))

        // 3. Single oversized line (> 2 MiB) is truncated to 2 MiB.
        val singleHuge = "y".repeat(3 * 1024 * 1024)
        val hugeCapped = viewModel.readLinesWithin(fakeProcess(singleHuge))
        assertNotNull(hugeCapped)
        assertEquals(1, hugeCapped!!.size)
        assertEquals(2 * 1024 * 1024, hugeCapped.first().length)
    }

    private fun utcMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): Long =
        Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(year, month, day, hour, minute, second)
        }.timeInMillis

    private fun waitUntilCondition(timeoutMs: Long, message: String, condition: () -> Boolean) {
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadlineNanos) {
            if (condition()) return
        }
        throw AssertionError("Timed out after ${timeoutMs}ms: $message")
    }

    private fun latestSnackbarMessage(activity: android.app.Activity): String? {
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return null
        val messages = mutableListOf<TextView>()
        fun collect(view: View) {
            if (view.id == R.id.tv_snackbar_message && view is TextView) {
                messages.add(view)
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) collect(view.getChildAt(i))
            }
        }
        collect(root)
        return messages.lastOrNull()?.text?.toString()
    }

    private fun fakeProcess(stdout: String): java.lang.Process {
        val bytes = stdout.toByteArray(Charsets.UTF_8)
        return object : java.lang.Process() {
            override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
            override fun getInputStream(): InputStream = ByteArrayInputStream(bytes)
            override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
            override fun waitFor(): Int = 0
            override fun exitValue(): Int = 0
            override fun destroy() = Unit
        }
    }
}
