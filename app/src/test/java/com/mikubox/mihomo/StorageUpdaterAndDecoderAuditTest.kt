package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.util.Base64
import androidx.work.Data
import androidx.work.DefaultWorkerFactory
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.ProgressUpdater
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.impl.utils.taskexecutor.SerialExecutor
import androidx.work.impl.utils.taskexecutor.TaskExecutor
import com.google.common.util.concurrent.Futures
import com.miku.ray.AppConfig
import com.miku.ray.MikuProfiles
import com.miku.ray.MikuSubscriptions
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.server.ConfigDocument
import com.mikubox.mihomo.core.MihomoCore
import com.mikubox.mihomo.core.MikuRayBridgeContext
import com.mikubox.mihomo.core.MikuRayProfileSync
import com.mikubox.mihomo.core.MikuRayProfiles
import com.mikubox.mihomo.core.MikuRaySubscriptions
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.mikubox.mihomo.profile.MihomoSubscriptionDecoder
import com.mikubox.mihomo.profile.MihomoSubscriptionUpdater
import com.mikubox.mihomo.profile.MihomoTrafficStore
import com.mikubox.mihomo.profile.ProfileGroups
import com.mikubox.mihomo.profile.ProfileRouting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.constructor.DuplicateKeyException
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.storage_updater_decoder_audit"],
)
class StorageUpdaterAndDecoderAuditTest {
    private lateinit var context: Context
    private var previousProfilesImpl: MikuProfiles.Impl? = null
    private var previousSubscriptionsImpl: MikuSubscriptions.Impl? = null
    private var previousBridgeContext: Context? = null
    private var previousTrafficProvider: (() -> MihomoCore.Traffic)? = null
    private var previousProxyTrafficProvider: (() -> Map<String, MihomoCore.ProxyTraffic>)? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(context as Application)
            .grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        previousProfilesImpl = readStaticField(MikuProfiles, "impl") as MikuProfiles.Impl?
        previousSubscriptionsImpl = readStaticField(MikuSubscriptions, "impl") as MikuSubscriptions.Impl?
        previousBridgeContext = readStaticField(MikuRayBridgeContext, "application") as Context?
        previousTrafficProvider = MihomoTrafficStore.trafficProvider
        previousProxyTrafficProvider = MihomoTrafficStore.proxyTrafficProvider

        UiFeedbackShadowMmkv.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("mihomo_traffic", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("mihomo_routing_choices", Context.MODE_PRIVATE).edit().clear().commit()
        MikuRayBridgeContext.attach(context)
        MikuProfiles.install(MikuRayProfiles)
        MikuSubscriptions.install(MikuRaySubscriptions)
    }

    @After
    fun tearDown() {
        MihomoTrafficStore.finish(context)
        previousTrafficProvider?.let { MihomoTrafficStore.trafficProvider = it }
        previousProxyTrafficProvider?.let { MihomoTrafficStore.proxyTrafficProvider = it }
        UiFeedbackShadowMmkv.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("mihomo_traffic", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("mihomo_routing_choices", Context.MODE_PRIVATE).edit().clear().commit()
        writeStaticField(MikuProfiles, "impl", previousProfilesImpl)
        writeStaticField(MikuSubscriptions, "impl", previousSubscriptionsImpl)
        writeStaticField(MikuRayBridgeContext, "application", previousBridgeContext)
    }

    // region C-04: Atomic profile mutations & synchronized selection

    @Test
    fun c04UpsertPreservesConcurrentSubscriptionDownload() {
        val sub = MihomoProfileStore.createSubscription(
            context = context,
            name = "Sub",
            url = "https://example.com/sub.yaml",
            intervalMinutes = 60L,
        )
        val freshYaml = "mode: rule\nrules:\n  - MATCH,PROXY\n"
        val workerError = CopyOnWriteArrayList<Throwable>()
        var worker: Thread? = null
        val triggered = AtomicBoolean(false)

        val intercepted = interceptProfilePrefs(context, onGetString = { key ->
            if (key == "profiles" && triggered.compareAndSet(false, true)) {
                val t = Thread {
                    runCatching {
                        MihomoProfileStore.updateSubscription(context, sub, freshYaml)
                    }.onFailure { workerError.add(it) }
                }
                worker = t
                t.start()
                awaitBlockedOnMonitor(t)
            }
        })
        writeStaticField(MikuRayBridgeContext, "application", intercepted)

        MikuRaySubscriptions.upsert(
            id = sub.id,
            name = "Sub",
            url = "https://example.com/sub.yaml",
            autoUpdate = false,
            intervalMinutes = 0L,
            throughProxy = true,
            updateWhenConnectedOnly = false,
        )
        worker?.join(5_000L)

        assertTrue("Concurrent updateSubscription should not fail: $workerError", workerError.isEmpty())
        val finalProfile = MihomoProfileStore.profiles(context).single { it.id == sub.id }
        assertEquals("Concurrent subscription download config must be preserved", freshYaml, finalProfile.config)
        assertTrue("Concurrent subscription download timestamp must be preserved", finalProfile.updatedAtMillis > 0L)
        assertEquals("Upsert metadata change must be preserved", 0L, finalProfile.updateIntervalMinutes)
        assertTrue("Upsert throughProxy change must be preserved", finalProfile.updateThroughProxy)
    }

    @Test
    fun c04MoveToGroupDoesNotOrphanProfileWhenGroupConcurrentlyDeleted() {
        val group = ProfileGroups.create(context, "TempGroup")
        val profile = MihomoProfileStore.create(context, "Node", "rules:\n  - MATCH,DIRECT\n")
        var deleter: Thread? = null
        val triggered = AtomicBoolean(false)

        val intercepted = interceptProfilePrefs(context, onGetString = { key ->
            if (key == "groups" && triggered.compareAndSet(false, true)) {
                val t = Thread {
                    runCatching { MihomoProfileStore.deleteGroup(context, group.id) }
                }
                deleter = t
                t.start()
                awaitBlockedOnMonitor(t)
            }
        })
        writeStaticField(MikuRayBridgeContext, "application", intercepted)

        runCatching { MikuRayProfiles.moveToGroup(profile.id, group.id) }
        deleter?.join(5_000L)

        val existingGroupIds = ProfileGroups.list(context).map { it.id }.toSet()
        val storedProfile = MihomoProfileStore.profiles(context).single { it.id == profile.id }
        assertTrue(
            "Profile groupId=${storedProfile.groupId} must reference an existing group ($existingGroupIds)",
            storedProfile.groupId in existingGroupIds,
        )
    }

    @Test
    fun c04SelectDoesNotPointToConcurrentlyRemovedProfile() {
        val profile = MihomoProfileStore.create(context, "Ephemeral", "rules:\n  - MATCH,DIRECT\n")
        val heldLockDuringSelectCommit = AtomicBoolean(false)
        val spySelect = spyProfilePrefsCommits(context) { keys ->
            if ("selected" in keys && Thread.holdsLock(MihomoProfileStore)) {
                heldLockDuringSelectCommit.set(true)
            }
        }
        MihomoProfileStore.select(spySelect, profile.id)
        assertTrue(
            "MihomoProfileStore.select() must commit KEY_SELECTED while holding MihomoProfileStore lock",
            heldLockDuringSelectCommit.get(),
        )

        var remover: Thread? = null
        val triggered = AtomicBoolean(false)

        val intercepted = interceptProfilePrefs(context, onGetString = { key ->
            if (key == "profiles" && triggered.compareAndSet(false, true)) {
                val t = Thread {
                    MihomoProfileStore.remove(context, profile.id)
                }
                remover = t
                t.start()
                awaitBlockedOnMonitor(t)
            }
        })

        runCatching { MihomoProfileStore.select(intercepted, profile.id) }
        remover?.join(5_000L)

        val rawSelected = context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE)
            .getString("selected", null)
        assertFalse(
            "KEY_SELECTED must not point to deleted profile id=${profile.id}",
            rawSelected == profile.id,
        )
    }

    // endregion

    // region C-05 & C-06: Traffic cleanup & atomic restoreBackup

    @Test
    fun c05RemovingActiveProfilePreventsTrafficResurrectionOnCheckpointAndFinish() {
        val profile = MihomoProfileStore.create(context, "ActiveTraffic", "rules:\n  - MATCH,DIRECT\n")
        var upload = 100L
        var download = 200L
        var proxyUp = 100L
        var proxyDown = 200L
        MihomoTrafficStore.trafficProvider = { MihomoCore.Traffic(0, 0, upload, download, upload, download) }
        MihomoTrafficStore.proxyTrafficProvider = {
            mapOf("PROXY" to MihomoCore.ProxyTraffic(proxyUp, proxyDown))
        }

        MihomoTrafficStore.begin(profile)
        upload = 1_500L
        download = 3_500L
        proxyUp = 1_500L
        proxyDown = 3_500L
        MihomoTrafficStore.checkpoint(context)

        MihomoProfileStore.remove(context, profile.id)

        // Subsequent session activity + disconnect fold must not resurrect deleted profile keys.
        upload = 4_000L
        download = 9_000L
        proxyUp = 4_000L
        proxyDown = 9_000L
        MihomoTrafficStore.checkpoint(context)
        MihomoTrafficStore.finish(context)

        val trafficPrefs = context.getSharedPreferences("mihomo_traffic", Context.MODE_PRIVATE)
        val ghostKeys = trafficPrefs.all.keys.filter { it.startsWith("${profile.id}.") }
        assertTrue("Deleted profile must have zero traffic keys, found: $ghostKeys", ghostKeys.isEmpty())
        assertEquals(MihomoTrafficStore.Totals(0L, 0L), MihomoTrafficStore.totals(context, profile.id))
    }

    @Test
    fun c06RestoreBackupCommitsProfilesGroupsAndSelectedAtomicallyUnderStoreLock() {
        val group = ProfileGroups.create(context, "Work")
        val first = MihomoProfileStore.create(context, "One", "rules:\n  - MATCH,DIRECT\n", group.id)
        val second = MihomoProfileStore.create(context, "Two", "rules:\n  - MATCH,DIRECT\n", group.id)
        MihomoProfileStore.select(context, second.id)
        val backup = MihomoProfileStore.exportBackup(context)

        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()

        data class CommitRecord(val keys: Set<String>, val heldStoreLock: Boolean)
        val commits = CopyOnWriteArrayList<CommitRecord>()
        val spyContext = spyProfilePrefsCommits(context) { keys ->
            commits.add(CommitRecord(keys, Thread.holdsLock(MihomoProfileStore)))
        }

        MihomoProfileStore.restoreBackup(spyContext, backup)

        assertEquals("restoreBackup must perform a single atomic commit", 1, commits.size)
        val commit = commits.single()
        assertTrue("restoreBackup commit must hold MihomoProfileStore lock", commit.heldStoreLock)
        assertTrue(
            "Single atomic commit must write profiles, groups, and selected (got ${commit.keys})",
            commit.keys.containsAll(setOf("profiles", "groups", "selected")),
        )
        assertEquals(listOf(first.id, second.id), MihomoProfileStore.profiles(context).map { it.id })
        assertEquals(second.id, MihomoProfileStore.selected(context)?.id)
    }

    // endregion

    // region C-07, C-08 & C-09: Subscription updater worker & reconfigure

    @Test
    fun c07UpdateWorkerSyncsMmkvMirrorAfterBackgroundUpdate() {
        val updatedYaml = """
            mode: rule
            proxies:
              - name: UpdatedBgNode
                type: socks5
                server: 198.51.100.42
                port: 1080
            proxy-groups:
              - name: PROXY
                type: select
                proxies:
                  - UpdatedBgNode
            rules:
              - MATCH,PROXY
        """.trimIndent()
        val initialYaml = "mode: rule\nrules:\n  - MATCH,DIRECT\n"

        withLocalHttpServer(updatedYaml) { baseUrl ->
            val sub = MihomoProfileStore.createSubscription(
                context = context,
                name = "BgSub",
                url = "$baseUrl/sub.yaml",
                intervalMinutes = 60L,
            )
            MihomoProfileStore.update(context, sub.copy(config = initialYaml, updatedAtMillis = 0L))
            MikuRayProfileSync.sync(context)
            assertEquals(initialYaml, MmkvManager.decodeServerRaw(sub.id))

            val worker = createUpdateWorker(context)
            val result = runBlocking { worker.doWork() }

            assertEquals(ListenableWorker.Result.success(), result)
            val mirrored = MmkvManager.decodeServerRaw(sub.id)
            assertNotNull("MMKV mirror must exist after UpdateWorker update", mirrored)
            assertTrue(
                "UpdateWorker must sync updated YAML into MmkvManager, got:\n$mirrored",
                mirrored!!.contains("UpdatedBgNode"),
            )
        }
    }

    @Test
    fun c08UpdateWorkerAppliesGraceWindowSoOnTimePeriodicRunIsNotSkipped() {
        val updatedYaml = "mode: rule\nproxies:\n  - name: OnTimeNode\n    type: socks5\n    server: 198.51.100.7\n    port: 1080\nrules:\n  - MATCH,DIRECT\n"
        val requestCount = AtomicInteger(0)

        withLocalHttpServer(updatedYaml, onRequest = { requestCount.incrementAndGet() }) { baseUrl ->
            val onTime = MihomoProfileStore.createSubscription(
                context = context,
                name = "OnTime15m",
                url = "$baseUrl/ontime.yaml",
                intervalMinutes = 15L,
            )
            val recent = MihomoProfileStore.createSubscription(
                context = context,
                name = "TooRecent15m",
                url = "$baseUrl/recent.yaml",
                intervalMinutes = 15L,
            )
            val now = System.currentTimeMillis()
            // 15m minus 5s simulates prior fetch taking 5s before stamping updatedAtMillis.
            MihomoProfileStore.update(context, onTime.copy(config = "rules:\n  - MATCH,DIRECT\n", updatedAtMillis = now - (15 * 60_000L - 5_000L)))
            // Updated only 5m ago should still be skipped.
            MihomoProfileStore.update(context, recent.copy(config = "rules:\n  - MATCH,DIRECT\n", updatedAtMillis = now - 5 * 60_000L))

            val worker = createUpdateWorker(context)
            val result = runBlocking { worker.doWork() }

            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals("Only the on-time periodic subscription should be fetched", 1, requestCount.get())
            val refreshed = MihomoProfileStore.profiles(context).single { it.id == onTime.id }
            assertTrue("On-time subscription config must be refreshed", refreshed.config.contains("OnTimeNode"))
            val skipped = MihomoProfileStore.profiles(context).single { it.id == recent.id }
            assertFalse("Recently updated subscription must remain skipped", skipped.config.contains("OnTimeNode"))
        }
    }

    @Test
    fun c09ReconfigureHoldsProfileStoreLockAcrossSnapshotAndWorkManagerUpdate() {
        // Start with no subscriptions so reconfigure() takes the cancelUniqueWork branch.
        // While reconfigure() reads profiles, spawn a concurrent createSubscription() on another
        // thread. Because reconfigure() holds MihomoProfileStore's lock across snapshot + WorkManager
        // update, createSubscription() cannot interleave before cancelUniqueWork() and have its new
        // schedule cancelled.
        var creator: Thread? = null
        val triggered = AtomicBoolean(false)
        val createdId = CopyOnWriteArrayList<String>()
        val wrapped = interceptProfilePrefs(context, onGetString = { key ->
            if (key == "profiles" && triggered.compareAndSet(false, true)) {
                val t = Thread {
                    val created = MihomoProfileStore.createSubscription(
                        context = context,
                        name = "LockSub",
                        url = "https://example.com/lock.yaml",
                        intervalMinutes = 30L,
                    )
                    createdId.add(created.id)
                }
                creator = t
                t.start()
                awaitBlockedOnMonitor(t)
            }
        })

        MihomoSubscriptionUpdater.reconfigure(wrapped)
        creator?.join(5_000L)

        assertEquals("Concurrent createSubscription should have completed", 1, createdId.size)
        val infos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork("mihomo-subscription-update")
            .get()
        assertTrue(
            "Periodic work must remain ENQUEUED for newly created subscription ${createdId.single()}, got $infos",
            infos.any { it.state == WorkInfo.State.ENQUEUED },
        )
    }

    // endregion

    // region C-10..C-16: Decoder, ProfileRouting & saveShareLink

    @Test
    fun c10UriDecodersDoNotDoubleDecodeUserInfoOrAuthAndSplitColonBeforeDecode() {
        val links = listOf(
            "trojan://p%40ss%2520word@example.com:443#t",
            "vless://id%25201@example.com:443#v",
            "hy2://abc%252F123@example.com:443#h2",
            "hysteria://example.com:443?auth=abc%252F123#h1",
            "anytls://user%3A1:pass%25202@example.com:443#a1",
            "anytls://only%3Apass%25203@example.com:443#a2",
            "tuic://user%3A1:pass%252F2@example.com:443#tu",
            "wireguard://key%252B1@1.2.3.4:51820?publickey=pubKey&address=10.0.0.2/32#wg",
            "socks5://user%3A1:pass%25202@example.com:1080#s5",
            "http://user%3A1:pass%25202@example.com:8080#hp",
            "ssh://user%3A1:pass%25202@example.com:22#sh",
        ).joinToString("\n")

        val list = decodeProxies(links)
        assertEquals(11, list.size)

        assertEquals("p@ss%20word", list[0]["password"])
        assertEquals("id%201", list[1]["uuid"])
        assertEquals("abc%2F123", list[2]["password"])
        assertEquals("abc%2F123", list[3]["auth-str"])
        assertEquals("pass%202", list[4]["password"])
        assertEquals("only:pass%203", list[5]["password"])
        assertEquals("user:1", list[6]["uuid"])
        assertEquals("pass%2F2", list[6]["password"])
        assertEquals("key%2B1", list[7]["private-key"])
        assertEquals("user:1", list[8]["username"])
        assertEquals("pass%202", list[8]["password"])
        assertEquals("user:1", list[9]["username"])
        assertEquals("pass%202", list[9]["password"])
        assertEquals("user:1", list[10]["username"])
        assertEquals("pass%202", list[10]["password"])
    }

    @Test
    fun c11ShadowsocksDecodesSip002PercentEncodedBase64UserInfo() {
        val paddedLink = "ss://YWVzLTI1Ni1nY206cGFzc3dvcmQ%3D@example.com:8388#HK"
        // "aes-256-gcm:>>>" -> standard Base64 contains '+' ('YWVzLTI1Ni1nY206Pj4+')
        val rawB64 = Base64.encodeToString("aes-256-gcm:>>>".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        assertTrue("Expected '+' in Base64: $rawB64", rawB64.contains('+'))
        val plusEncodedLink = "ss://${rawB64.replace("+", "%2B")}@example.com:8389#HK2"

        val list = decodeProxies("$paddedLink\n$plusEncodedLink")
        assertEquals(2, list.size)

        assertEquals("ss", list[0]["type"])
        assertEquals("aes-256-gcm", list[0]["cipher"])
        assertEquals("password", list[0]["password"])
        assertEquals("example.com", list[0]["server"])
        assertEquals(8388, list[0]["port"])

        assertEquals("aes-256-gcm", list[1]["cipher"])
        assertEquals(">>>", list[1]["password"])
        assertEquals(8389, list[1]["port"])
    }

    @Test
    fun c12DedupeNamesAvoidsProxyGroupAndMihomoBuiltInNames() {
        val reserved = setOf("PROXY", "DIRECT", "REJECT", "REJECT-DROP", "COMPATIBLE", "PASS", "PASS-RULE", "GLOBAL")
        val links = reserved.mapIndexed { idx, name ->
            "vless://11111111-1111-1111-1111-11111111111$idx@example.com:443#$name"
        }.joinToString("\n")

        val doc = decodeDoc(links)
        val names = proxies(doc).map { it["name"] as String }
        assertEquals(reserved.size, names.size)
        assertEquals(reserved.size, names.toSet().size)
        for (name in names) {
            assertFalse("Proxy name '$name' must not collide with reserved Mihomo names", name in reserved)
        }
        assertEquals(names, groupProxies(doc))
    }

    @Test
    fun c13RawQueryParamsAndFragmentPreserveLiteralPlus() {
        val wgLink = "wireguard://priv+Key%2F1=@1.2.3.4:51820?publickey=abc+def/ghi=&presharedkey=psk+1/2=&address=10.0.0.2/32#WG+1"
        val ssLink = "ss://YWVzLTI1Ni1nY206cGFzcw==@1.2.3.4:8388#HK+IPLC"
        // Standard Base64 of ">>>" is "Pj4+" (contains literal '+').
        val plusB64 = Base64.encodeToString(">>>".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        assertEquals("Pj4+", plusB64)
        val ssrRaw = "1.2.3.4:8388:origin:aes-256-cfb:plain:$plusB64/?obfsparam=$plusB64&protoparam=$plusB64&remarks=$plusB64"
        val ssrLink = "ssr://${Base64.encodeToString(ssrRaw.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)}"

        val list = decodeProxies(listOf(wgLink, ssLink, ssrLink).joinToString("\n"))
        assertEquals(3, list.size)

        assertEquals("WG+1", list[0]["name"])
        assertEquals("priv+Key/1=", list[0]["private-key"])
        assertEquals("abc+def/ghi=", list[0]["public-key"])
        assertEquals("psk+1/2=", list[0]["pre-shared-key"])

        assertEquals("HK+IPLC", list[1]["name"])

        assertEquals(">>>", list[2]["name"])
        assertEquals(">>>", list[2]["password"])
        assertEquals(">>>", list[2]["obfs-param"])
        assertEquals(">>>", list[2]["protocol-param"])
    }

    @Test
    fun c14ProfileRoutingFilterAcceptsDuplicateYamlKeysWhileDefaultParseRejectsThem() {
        val dupYaml = """
            mode: rule
            log-level: info
            log-level: warning
            rules:
              - DOMAIN,ads.example,REJECT
              - MATCH,PROXY
        """.trimIndent()

        assertThrows(DuplicateKeyException::class.java) {
            ConfigDocument.parse(dupYaml)
        }

        val filtered = ProfileRouting.filter(dupYaml, enabled = true, disabled = setOf("REJECT"))
        val parsedFiltered = ConfigDocument.parse(filtered)
        val rules = ConfigDocument.rules(parsedFiltered)
        assertEquals(listOf("MATCH,PROXY"), rules)

        val disabledAll = ProfileRouting.filter(dupYaml, enabled = false, disabled = emptySet())
        assertEquals(listOf("MATCH,DIRECT"), ConfigDocument.rules(ConfigDocument.parse(disabledAll)))
    }

    @Test
    fun c15ParseHostPortRejectsInvalidPortsOnNonIpv6Hosts() {
        val badLinks = listOf(
            "vless://11111111-1111-1111-1111-111111111111@example.com:99999#bad1",
            "trojan://pass@example.com:0#bad2",
            "vless://11111111-1111-1111-1111-111111111111@example.com:abc#bad3",
            "socks5://example.com:70000#bad4",
            "hy2://pass@example.com:#bad5",
        )
        for (link in badLinks) {
            assertThrows("Invalid port link must be rejected: $link", IllegalStateException::class.java) {
                MihomoSubscriptionDecoder.toMihomoConfig(context, link)
            }
        }
        // Omitted port must still fall back to protocol default.
        val defaultNode = decodeProxies("socks5://example.com#ok").single()
        assertEquals("example.com", defaultNode["server"])
        assertEquals(1080, defaultNode["port"])
    }

    @Test
    fun c16SaveShareLinkAcceptsShareLinksThatFailYamlSyntax() {
        val link = "vless://11111111-1111-1111-1111-111111111111@example.com:443#a: b: c"
        val savedId = MikuRayProfiles.saveShareLink(null, "colon-fragment", link, null)
        val saved = MikuRayProfiles.get(savedId)
        assertNotNull("Share link profile should be saved", saved)
        val doc = ConfigDocument.parse(saved!!.config)
        @Suppress("UNCHECKED_CAST")
        val proxy = (doc["proxies"] as List<Map<String, Any?>>).single()
        assertEquals("vless", proxy["type"])
        assertEquals("a: b: c", proxy["name"])
    }

    // endregion

    // region helpers

    @Suppress("UNCHECKED_CAST")
    private fun decodeDoc(source: String): Map<String, Any?> {
        val yaml = MihomoSubscriptionDecoder.toMihomoConfig(context, source)
        return Yaml(SafeConstructor(LoaderOptions())).load<Any>(yaml) as Map<String, Any?>
    }

    @Suppress("UNCHECKED_CAST")
    private fun proxies(doc: Map<String, Any?>): List<Map<String, Any?>> =
        doc["proxies"] as List<Map<String, Any?>>

    private fun decodeProxies(source: String): List<Map<String, Any?>> =
        proxies(decodeDoc(source))

    @Suppress("UNCHECKED_CAST")
    private fun groupProxies(doc: Map<String, Any?>): List<String> =
        ((doc["proxy-groups"] as List<Map<String, Any?>>).single()["proxies"] as List<String>)

    private fun awaitBlockedOnMonitor(thread: Thread) {
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline) {
            if (thread.state == Thread.State.BLOCKED || thread.state == Thread.State.TERMINATED) return
            Thread.sleep(5L)
        }
    }

    private fun interceptProfilePrefs(base: Context, onGetString: (String?) -> Unit): Context =
        object : ContextWrapper(base) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                val delegate = super.getSharedPreferences(name, mode)
                if (name != "mihomo_profiles") return delegate
                return object : SharedPreferences by delegate {
                    override fun getString(key: String?, defValue: String?): String? {
                        val result = delegate.getString(key, defValue)
                        onGetString(key)
                        return result
                    }
                }
            }
        }

    private fun spyProfilePrefsCommits(base: Context, onCommit: (Set<String>) -> Unit): Context =
        object : ContextWrapper(base) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                val delegate = super.getSharedPreferences(name, mode)
                if (name != "mihomo_profiles") return delegate
                return object : SharedPreferences by delegate {
                    override fun edit(): SharedPreferences.Editor {
                        val realEditor = delegate.edit()
                        val touched = LinkedHashSet<String>()
                        return object : SharedPreferences.Editor by realEditor {
                            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                                key?.let(touched::add)
                                realEditor.putString(key, value)
                                return this
                            }

                            override fun commit(): Boolean {
                                onCommit(touched.toSet())
                                return realEditor.commit()
                            }
                        }
                    }
                }
            }
        }

    private fun withLocalHttpServer(
        responseBody: String,
        onRequest: () -> Unit = {},
        block: (String) -> Unit,
    ) {
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val running = AtomicBoolean(true)
        val acceptThread = Thread {
            val bodyBytes = responseBody.toByteArray(Charsets.UTF_8)
            while (running.get() && !server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    socket.use { s ->
                        val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        onRequest()
                        val header = "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: text/plain; charset=utf-8\r\n" +
                            "Content-Length: ${bodyBytes.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        s.getOutputStream().apply {
                            write(header.toByteArray(Charsets.US_ASCII))
                            write(bodyBytes)
                            flush()
                        }
                    }
                }
            }
        }
        acceptThread.isDaemon = true
        acceptThread.start()
        try {
            block("http://127.0.0.1:${server.localPort}")
        } finally {
            running.set(false)
            runCatching { server.close() }
            acceptThread.join(2_000L)
        }
    }

    private fun createUpdateWorker(ctx: Context): MihomoSubscriptionUpdater.UpdateWorker {
        val executor = Executors.newSingleThreadExecutor()
        val serial = object : SerialExecutor {
            override fun execute(command: Runnable) = executor.execute(command)
            override fun hasPendingTasks(): Boolean = false
        }
        val taskExecutor = object : TaskExecutor {
            override fun getMainThreadExecutor(): Executor = Executor { it.run() }
            override fun getSerialTaskExecutor(): SerialExecutor = serial
        }
        val progressUpdater = ProgressUpdater { _, _, _ -> Futures.immediateFuture(null) }
        val foregroundUpdater = ForegroundUpdater { _, _, _ -> Futures.immediateFuture(null) }
        val params = WorkerParameters(
            UUID.randomUUID(),
            Data.EMPTY,
            emptyList(),
            WorkerParameters.RuntimeExtras(),
            0,
            0,
            executor,
            Dispatchers.Default,
            taskExecutor,
            DefaultWorkerFactory,
            progressUpdater,
            foregroundUpdater,
        )
        return MihomoSubscriptionUpdater.UpdateWorker(ctx, params)
    }

    private fun readStaticField(target: Any, name: String): Any? =
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target)

    private fun writeStaticField(target: Any, name: String, value: Any?) {
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(target, value)
    }

    // endregion
}
