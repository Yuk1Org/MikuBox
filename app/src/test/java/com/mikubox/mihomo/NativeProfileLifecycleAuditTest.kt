package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import com.miku.ray.MikuCoreBridge
import com.miku.ray.MikuProfiles
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.main.MainViewModel
import com.mikubox.mihomo.core.MihomoCore
import com.mikubox.mihomo.core.MikuRayBridgeContext
import com.mikubox.mihomo.core.MikuRayCoreBridge
import com.mikubox.mihomo.core.BackupManager
import com.mikubox.mihomo.core.MikuRayProfileSync
import com.mikubox.mihomo.core.MikuRayProfiles
import com.mikubox.mihomo.core.MikuRayRoutingMode
import com.mikubox.mihomo.profile.MihomoProfileStore
import org.json.JSONArray
import org.json.JSONObject
import com.mikubox.mihomo.profile.MihomoTrafficStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.native_profile_lifecycle_audit"],
)
class NativeProfileLifecycleAuditTest {
    private lateinit var context: Context
    private lateinit var application: TestAngApplication
    private lateinit var viewModel: MainViewModel
    private var previousProfilesImpl: MikuProfiles.Impl? = null
    private var previousCoreBridgeImpl: MikuCoreBridge.Impl? = null
    private var previousBridgeContext: Context? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        application = context as TestAngApplication
        previousProfilesImpl = readStaticField(MikuProfiles, "impl") as MikuProfiles.Impl?
        previousCoreBridgeImpl = readStaticField(MikuCoreBridge, "impl") as MikuCoreBridge.Impl?
        previousBridgeContext = readStaticField(MikuRayBridgeContext, "application") as Context?
        shadowOf(context as Application)
            .grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        UiFeedbackShadowMmkv.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("mihomo_traffic", Context.MODE_PRIVATE).edit().clear().commit()
        MikuRayBridgeContext.attach(context)
        MikuProfiles.install(MikuRayProfiles)
        MikuCoreBridge.install(MikuRayCoreBridge)
        viewModel = MainViewModel(application)
    }

    @After
    fun tearDown() {
        MikuRayRoutingMode.onStopped()
        UiFeedbackShadowMmkv.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("mihomo_traffic", Context.MODE_PRIVATE).edit().clear().commit()
        writeStaticField(MikuProfiles, "impl", previousProfilesImpl)
        writeStaticField(MikuCoreBridge, "impl", previousCoreBridgeImpl)
        writeStaticField(MikuRayBridgeContext, "application", previousBridgeContext)
    }

    private fun readStaticField(target: Any, name: String): Any? =
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target)

    private fun writeStaticField(target: Any, name: String, value: Any?) {
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(target, value)
    }

    private fun createSyncedProfile(name: String, groupId: String = com.miku.ray.AppConfig.DEFAULT_SUBSCRIPTION_ID): MihomoProfileStore.Profile {
        val profile = MihomoProfileStore.create(context, name, "rules:\n  - MATCH,DIRECT", groupId)
        MikuRayProfileSync.sync(context)
        return profile
    }

    @Test
    fun unfilteredInvalidRemovalLeavesOrphanedAffiliationRecordUntouched() {
        val active = createSyncedProfile("Active")
        val archivedGuid = "archived-profile"
        MmkvManager.encodeServerTestDelayMillis(active.id, -1L)
        MmkvManager.encodeServerTestDelayMillis(archivedGuid, -1L)
        viewModel.subscriptionId = ""
        viewModel.keywordFilter = ""

        val removed = viewModel.removeInvalidServer()

        assertEquals(1, removed)
        assertNull("Active invalid profile must be removed", MmkvManager.decodeServerConfig(active.id))
        assertEquals(
            "Orphaned affiliation outside the current list must remain untouched",
            -1L,
            MmkvManager.decodeServerAffiliationInfo(archivedGuid)?.testDelayMillis,
        )
    }

    @Test
    fun unfilteredDeleteAllRemovesNativeProfilesAndKeepsPinnedProfiles() {
        val removable = createSyncedProfile("Removable")
        val pinned = createSyncedProfile("Pinned")
        assertTrue(MmkvManager.togglePinnedServer(pinned.id))

        viewModel.subscriptionId = ""
        viewModel.keywordFilter = ""
        val removed = viewModel.removeAllServer()

        assertEquals(1, removed)
        assertEquals(listOf(pinned.id), MihomoProfileStore.profiles(context).map { it.id })
        assertEquals(listOf(pinned.id), MmkvManager.decodeAllServerList())
        assertNull(MmkvManager.decodeServerConfig(removable.id))
        assertFalse(MmkvManager.isServerPinned(removable.id))

        MikuRayProfileSync.sync(context)
        assertEquals(listOf(pinned.id), MihomoProfileStore.profiles(context).map { it.id })
        assertEquals(listOf(pinned.id), MmkvManager.decodeAllServerList())
    }

    @Test
    fun resettingSelectedProfileClearsNativeTotalsAndPerProxyBreakdown() {
        val selected = createSyncedProfile("Selected")
        val other = createSyncedProfile("Other")
        MihomoProfileStore.select(context, selected.id)
        MikuRayProfileSync.sync(context)
        MmkvManager.encodeServerTraffic(selected.id, 100, 200)
        MmkvManager.addProfileTraffic(selected.id, 100, 200)
        context.getSharedPreferences("mihomo_traffic", Context.MODE_PRIVATE).edit()
            .putLong("${selected.id}.upload", 100)
            .putLong("${selected.id}.download", 200)
            .putString("${selected.id}.proxy", """{"node":{"upload":100,"download":200}}""")
            .putLong("${other.id}.upload", 300)
            .putLong("${other.id}.download", 400)
            .commit()

        viewModel.resetCurrentProfileTraffic()

        assertEquals(MihomoTrafficStore.Totals(0, 0), MihomoTrafficStore.totals(context, selected.id))
        assertEquals(emptyMap<String, MihomoTrafficStore.Totals>(), MihomoTrafficStore.proxyTotals(context, selected.id))
        assertEquals(MihomoTrafficStore.Totals(300, 400), MihomoTrafficStore.totals(context, other.id))
        assertNull(MmkvManager.decodeServerAffiliationInfo(selected.id)?.takeIf { it.uplinkTotal != 0L || it.downlinkTotal != 0L })
    }

    @Test
    fun resettingGroupClearsOnlyNativeTrafficForThatGroup() {
        val group = MikuProfiles.impl!!.createGroup("Work")
        val first = createSyncedProfile("First", group.id)
        val second = createSyncedProfile("Second", group.id)
        val other = createSyncedProfile("Other")
        MihomoProfileStore.select(context, first.id)
        MikuRayProfileSync.sync(context)
        context.getSharedPreferences("mihomo_traffic", Context.MODE_PRIVATE).edit()
            .putLong("${first.id}.upload", 10)
            .putLong("${first.id}.download", 20)
            .putLong("${second.id}.upload", 30)
            .putLong("${second.id}.download", 40)
            .putLong("${other.id}.upload", 50)
            .putLong("${other.id}.download", 60)
            .commit()

        viewModel.subscriptionId = group.id
        viewModel.resetGroupTraffic()

        assertEquals(MihomoTrafficStore.Totals(0, 0), MihomoTrafficStore.totals(context, first.id))
        assertEquals(MihomoTrafficStore.Totals(0, 0), MihomoTrafficStore.totals(context, second.id))
        assertEquals(MihomoTrafficStore.Totals(50, 60), MihomoTrafficStore.totals(context, other.id))
    }

    @Test
    fun resettingCanonicalGroupClearsLegacyMirrorTraffic() {
        val group = MikuProfiles.impl!!.createGroup("Mirror Group")
        val first = createSyncedProfile("First", group.id)
        val second = createSyncedProfile("Second", group.id)
        MihomoProfileStore.select(context, first.id)
        MikuRayProfileSync.sync(context)
        MmkvManager.addProfileTraffic(first.id, 10, 20)
        MmkvManager.addProfileTraffic(second.id, 30, 40)

        viewModel.subscriptionId = group.id
        viewModel.resetGroupTraffic()

        assertNull(
            "Legacy affiliation traffic for the first mirrored profile must be cleared",
            MmkvManager.decodeServerAffiliationInfo(first.id)?.takeIf { it.uplinkTotal != 0L || it.downlinkTotal != 0L },
        )
        assertNull(
            "Legacy affiliation traffic for the second mirrored profile must be cleared",
            MmkvManager.decodeServerAffiliationInfo(second.id)?.takeIf { it.uplinkTotal != 0L || it.downlinkTotal != 0L },
        )
    }

    @Test
    fun resettingAllClearsEveryNativeProfileTotalsAndDailyHistoryKeys() {
        val first = createSyncedProfile("First")
        val second = createSyncedProfile("Second")
        MihomoProfileStore.select(context, first.id)
        MikuRayProfileSync.sync(context)
        val trafficPrefs = context.getSharedPreferences("mihomo_traffic", Context.MODE_PRIVATE)
        trafficPrefs.edit()
            .putLong("${first.id}.upload", 10)
            .putLong("${first.id}.download", 20)
            .putLong("${second.id}.upload", 30)
            .putLong("${second.id}.download", 40)
            .putLong("unrelated.upload", 99)
            .commit()
        MmkvManager.addTotalTrafficAllTime(1_000, 2_000)
        MmkvManager.addDailyTraffic(3_000, 4_000)

        viewModel.resetAllTraffic()

        assertEquals(MihomoTrafficStore.Totals(0, 0), MihomoTrafficStore.totals(context, first.id))
        assertEquals(MihomoTrafficStore.Totals(0, 0), MihomoTrafficStore.totals(context, second.id))
        assertEquals(99L, trafficPrefs.getLong("unrelated.upload", 0))
        assertEquals(null, MmkvManager.getTotalTrafficDetail())
        assertEquals(0L to 0L, MmkvManager.getTodayTrafficDetail())
    }

    @Test
    fun removingSubscriptionUnpinsDeletedServersWithoutAffectingOtherGroups() {
        val groupA = MikuProfiles.impl!!.createGroup("Group A")
        val groupB = MikuProfiles.impl!!.createGroup("Group B")
        val deletedNode = createSyncedProfile("Deleted Node", groupA.id)
        val keptNode = createSyncedProfile("Kept Node", groupB.id)
        assertTrue(MmkvManager.togglePinnedServer(deletedNode.id))
        assertTrue(MmkvManager.togglePinnedServer(keptNode.id))

        MmkvManager.removeSubscription(groupA.id)

        assertFalse("Deleted group's server must be unpinned", MmkvManager.isServerPinned(deletedNode.id))
        assertTrue("Other group's pinned server must remain pinned", MmkvManager.isServerPinned(keptNode.id))
    }

    @Test
    fun restoringBackupWithoutOldGroupRemovesStaleMirrorGroupInOneSync() {
        val oldGroup = MikuProfiles.impl!!.createGroup("Old Group")
        val oldProfile = createSyncedProfile("Old Profile", oldGroup.id)
        assertEquals(
            listOf(oldGroup.id),
            MmkvManager.decodeSubscriptions().map { it.guid }.filter { it != com.miku.ray.AppConfig.DEFAULT_SUBSCRIPTION_ID },
        )

        val replacement = MihomoProfileStore.Profile(
            id = "replacement-profile",
            name = "Replacement",
            config = "rules:\n  - MATCH,DIRECT",
        )
        val nativeBackup = JSONObject()
            .put("version", 1)
            .put("stores", JSONObject().put(
                "mihomo_profiles",
                JSONObject()
                    .put("profiles", JSONObject().put("t", "s").put("v", JSONArray().put(JSONObject()
                        .put("id", replacement.id)
                        .put("name", replacement.name)
                        .put("config", replacement.config)).toString()))
                    .put("groups", JSONObject().put("t", "s").put("v", "[]"))
                    .put("selected", JSONObject().put("t", "s").put("v", replacement.id)),
            ))
            .toString()

        MikuRayProfiles.restoreBackup(nativeBackup)

        assertFalse(
            "Stale group mirror must be removed by the restore's single sync",
            MmkvManager.decodeSubscriptions().any { it.guid == oldGroup.id },
        )
        assertNull("Removed profile mirror must not remain", MmkvManager.decodeServerConfig(oldProfile.id))
        assertEquals(listOf(replacement.id), MmkvManager.decodeAllServerList())
    }

    @Test
    fun staleDelayResultDoesNotOverwriteTheNewlySelectedProfileRow() {
        val first = createSyncedProfile("First")
        val second = createSyncedProfile("Second")
        MihomoProfileStore.select(context, first.id)
        MikuRayProfileSync.sync(context)
        val requestStarted = java.util.concurrent.CountDownLatch(1)
        val releaseRequest = java.util.concurrent.CountDownLatch(1)
        val delayFinished = java.util.concurrent.CountDownLatch(1)
        MikuCoreBridge.install(object : MikuCoreBridge.Impl {
            override fun isRunning(): Boolean = true
            override fun start(config: String): Boolean = false
            override fun stop(): Boolean = false
            override fun version(): String = ""
            override fun measureDelay(config: String, testUrl: String): Long = -1L
            override fun currentNodeDelay(testUrl: String): Long {
                requestStarted.countDown()
                releaseRequest.await(5, java.util.concurrent.TimeUnit.SECONDS)
                delayFinished.countDown()
                return 321L
            }
            override fun outboundTrafficStats(): String = ""
        })
        try {
            MikuRayRoutingMode.onStarted(context, first.id)
            MikuRayProfileSync.refreshRowDetails(context)
            assertTrue(requestStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))
            MihomoProfileStore.select(context, second.id)
            MikuRayRoutingMode.onStarted(context, second.id)
            MikuRayProfileSync.sync(context)
            releaseRequest.countDown()
            assertTrue(delayFinished.await(5, java.util.concurrent.TimeUnit.SECONDS))
            Thread.sleep(100)
            assertNull(
                "Stale delay from the previously selected profile must not be written",
                MmkvManager.decodeServerAffiliationInfo(first.id)?.testDelayMillis?.takeIf { it > 0L },
            )
        } finally {
            MikuRayRoutingMode.onStopped()
            MikuCoreBridge.install(MikuRayCoreBridge)
        }
    }

    @Test
    fun staleDelayFromPreviousExitDoesNotOverwriteLiveProfileRow() {
        val active = createSyncedProfile("Active")
        MihomoProfileStore.select(context, active.id)
        MikuRayProfileSync.sync(context)
        val requestStarted = CountDownLatch(1)
        val releaseRequest = CountDownLatch(1)
        val retryStarted = CountDownLatch(1)
        val releaseRetry = CountDownLatch(1)
        val calls = AtomicInteger()
        val probeThread = AtomicReference<Thread>()
        var routingRevision = 1L
        MikuCoreBridge.install(object : MikuCoreBridge.Impl {
            override fun isRunning(): Boolean = true
            override fun connectionRevision(): Long = 1L
            override fun routingRevision(): Long = routingRevision
            override fun start(config: String): Boolean = false
            override fun stop(): Boolean = false
            override fun version(): String = ""
            override fun measureDelay(config: String, testUrl: String): Long = -1L
            override fun currentNodeDelay(testUrl: String): Long {
                probeThread.set(Thread.currentThread())
                if (calls.incrementAndGet() == 1) {
                    requestStarted.countDown()
                    check(releaseRequest.await(5, TimeUnit.SECONDS))
                    return 789L
                }
                retryStarted.countDown()
                check(releaseRetry.await(5, TimeUnit.SECONDS))
                return 91L
            }
            override fun outboundTrafficStats(): String = ""
        })
        try {
            MikuRayRoutingMode.onStarted(context, active.id)
            MikuRayProfileSync.refreshRowDetails(context)
            assertTrue(requestStarted.await(5, TimeUnit.SECONDS))
            // A live exit/mode switch keeps the same profile and session but
            // advances the routing revision before the old probe returns.
            routingRevision = 2L
            releaseRequest.countDown()
            assertTrue("Revision change must trigger a new probe", retryStarted.await(5, TimeUnit.SECONDS))
            assertNull(
                "Delay from the previous exit must not overwrite the live profile row",
                MmkvManager.decodeServerAffiliationInfo(active.id)?.testDelayMillis?.takeIf { it > 0L },
            )
            releaseRetry.countDown()
            probeThread.get().join(5_000)
            assertFalse("Probe loop must finish", probeThread.get().isAlive)
            assertEquals(2, calls.get())
            assertEquals(91L, MmkvManager.decodeServerAffiliationInfo(active.id)?.testDelayMillis)
        } finally {
            releaseRequest.countDown()
            releaseRetry.countDown()
            probeThread.get()?.join(5_000)
            MikuRayRoutingMode.onStopped()
            MikuCoreBridge.install(MikuRayCoreBridge)
        }
    }

    @Test
    fun staleDelayFromPreviousSessionDoesNotOverwriteRestartedSameProfile() {
        val active = createSyncedProfile("Active")
        MihomoProfileStore.select(context, active.id)
        MikuRayProfileSync.sync(context)
        val requestStarted = CountDownLatch(1)
        val releaseRequest = CountDownLatch(1)
        val retryStarted = CountDownLatch(1)
        val releaseRetry = CountDownLatch(1)
        val calls = AtomicInteger()
        val probeThread = AtomicReference<Thread>()
        var running = true
        var revision = 1L
        MikuCoreBridge.install(object : MikuCoreBridge.Impl {
            override fun isRunning(): Boolean = running
            override fun connectionRevision(): Long = revision
            override fun start(config: String): Boolean = false
            override fun stop(): Boolean = false
            override fun version(): String = ""
            override fun measureDelay(config: String, testUrl: String): Long = -1L
            override fun currentNodeDelay(testUrl: String): Long {
                probeThread.set(Thread.currentThread())
                if (calls.incrementAndGet() == 1) {
                    requestStarted.countDown()
                    check(releaseRequest.await(5, TimeUnit.SECONDS))
                    return 654L
                }
                retryStarted.countDown()
                check(releaseRetry.await(5, TimeUnit.SECONDS))
                return 92L
            }
            override fun outboundTrafficStats(): String = ""
        })
        try {
            MikuRayRoutingMode.onStarted(context, active.id)
            MikuRayProfileSync.refreshRowDetails(context)
            assertTrue(requestStarted.await(5, TimeUnit.SECONDS))
            // Simulate a stop/start of the same profile: the id remains selected,
            // and isRunning is true again before the old probe returns.
            running = false
            revision = 2L
            running = true
            releaseRequest.countDown()
            assertTrue("Revision change must trigger a new probe", retryStarted.await(5, TimeUnit.SECONDS))
            assertNull(
                "Delay from the previous session must not overwrite the restarted profile row",
                MmkvManager.decodeServerAffiliationInfo(active.id)?.testDelayMillis?.takeIf { it > 0L },
            )
            releaseRetry.countDown()
            probeThread.get().join(5_000)
            assertFalse("Probe loop must finish", probeThread.get().isAlive)
            assertEquals(2, calls.get())
            assertEquals(92L, MmkvManager.decodeServerAffiliationInfo(active.id)?.testDelayMillis)
        } finally {
            releaseRequest.countDown()
            releaseRetry.countDown()
            probeThread.get()?.join(5_000)
            MikuRayRoutingMode.onStopped()
            MikuCoreBridge.install(MikuRayCoreBridge)
        }
    }

    @Test
    fun currentRoutingRevisionStillWritesDelayResult() {
        val active = createSyncedProfile("Active")
        MihomoProfileStore.select(context, active.id)
        MikuRayProfileSync.sync(context)
        val requestStarted = java.util.concurrent.CountDownLatch(1)
        val releaseRequest = java.util.concurrent.CountDownLatch(1)
        val delayFinished = java.util.concurrent.CountDownLatch(1)
        MikuCoreBridge.install(object : MikuCoreBridge.Impl {
            override fun isRunning(): Boolean = true
            override fun connectionRevision(): Long = 1L
            override fun routingRevision(): Long = 7L
            override fun start(config: String): Boolean = false
            override fun stop(): Boolean = false
            override fun version(): String = ""
            override fun measureDelay(config: String, testUrl: String): Long = -1L
            override fun currentNodeDelay(testUrl: String): Long {
                requestStarted.countDown()
                releaseRequest.await(5, java.util.concurrent.TimeUnit.SECONDS)
                delayFinished.countDown()
                return 222L
            }
            override fun outboundTrafficStats(): String = ""
        })
        try {
            MikuRayRoutingMode.onStarted(context, active.id)
            MikuRayProfileSync.refreshRowDetails(context)
            assertTrue(requestStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))
            releaseRequest.countDown()
            assertTrue(delayFinished.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val deadline = System.currentTimeMillis() + 2_000
            while (System.currentTimeMillis() < deadline &&
                MmkvManager.decodeServerAffiliationInfo(active.id)?.testDelayMillis != 222L) {
                Thread.sleep(20)
            }
            assertEquals(222L, MmkvManager.decodeServerAffiliationInfo(active.id)?.testDelayMillis)
        } finally {
            MikuRayRoutingMode.onStopped()
            MikuCoreBridge.install(MikuRayCoreBridge)
        }
    }

    @Test
    fun liveRoutingRevisionAdvancesMonotonically() {
        val before = MikuRayCoreBridge.routingRevision()
        val next = MikuRayCoreBridge.invalidateRoutingRevision()
        assertTrue(next > before)
        assertEquals(next, MikuRayCoreBridge.routingRevision())
    }

    @Test
    fun activeProfileResetRebuildsSessionBaseline() {
        val active = createSyncedProfile("Active")
        MihomoProfileStore.select(context, active.id)
        MikuRayProfileSync.sync(context)
        val trafficPrefs = context.getSharedPreferences("mihomo_traffic", Context.MODE_PRIVATE)
        trafficPrefs.edit()
            .putLong("${active.id}.upload", 1_000)
            .putLong("${active.id}.download", 2_000)
            .commit()
        val originalTrafficProvider = MihomoTrafficStore.trafficProvider
        val originalProxyProvider = MihomoTrafficStore.proxyTrafficProvider
        var current = MihomoCore.Traffic(0, 0, 1_500, 2_600, 1_500, 2_600)
        var proxy = mapOf("node" to MihomoCore.ProxyTraffic(1_500, 2_600))
        MihomoTrafficStore.trafficProvider = { current }
        MihomoTrafficStore.proxyTrafficProvider = { proxy }
        try {
            MihomoTrafficStore.begin(MihomoProfileStore.selected(context))
            assertEquals(MihomoTrafficStore.Totals(1_000, 2_000), MihomoTrafficStore.liveTotals(context, active.id))

            viewModel.resetCurrentProfileTraffic()
            assertEquals(MihomoTrafficStore.Totals(0, 0), MihomoTrafficStore.liveTotals(context, active.id))

            current = MihomoCore.Traffic(0, 0, 1_600, 2_700, 1_600, 2_700)
            proxy = mapOf("node" to MihomoCore.ProxyTraffic(1_600, 2_700))
            assertEquals(MihomoTrafficStore.Totals(100, 100), MihomoTrafficStore.liveTotals(context, active.id))
            MihomoTrafficStore.checkpoint(context)
            assertEquals(
                mapOf("node" to MihomoTrafficStore.Totals(100, 100)),
                MihomoTrafficStore.proxyTotals(context, active.id),
            )
        } finally {
            MihomoTrafficStore.finish(context)
            MihomoTrafficStore.trafficProvider = originalTrafficProvider
            MihomoTrafficStore.proxyTrafficProvider = originalProxyProvider
        }
    }
}
