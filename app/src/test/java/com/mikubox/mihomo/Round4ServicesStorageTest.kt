package com.mikubox.mihomo

import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.net.VpnService
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import com.miku.ray.AppConfig
import com.miku.ray.MikuDiagnostics
import com.miku.ray.MikuRouting
import com.miku.ray.R
import com.miku.ray.dto.CountryCodeTestMessage
import com.miku.ray.dto.OutboundTrafficStat
import com.miku.ray.dto.entities.MikuRayExportPayload
import com.miku.ray.dto.entities.MikuRayExportedProfile
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.dto.entities.WebDavConfig
import com.miku.ray.enums.EConfigType
import com.miku.ray.enums.NotificationChannelType
import com.miku.ray.handler.MikuRayGroupFileManager
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.SettingsChangeManager
import com.miku.ray.handler.TrafficController
import com.miku.ray.handler.UpdateCheckerManager
import com.miku.ray.handler.WebDavManager
import com.miku.ray.helper.NotificationHelper
import com.miku.ray.service.CoreTestService
import com.miku.ray.service.CountryCodeTestService
import com.miku.ray.ui.backup.BackupActivity
import com.miku.ray.ui.weather.WeatherHelper
import com.miku.ray.util.InProcessLogBuffer
import com.miku.ray.util.LauncherAliasSwitcher
import com.miku.ray.util.MessageUtil
import com.miku.ray.util.MikuRayFileCrypto
import com.miku.ray.util.SearchBarChipMode
import com.mikubox.mihomo.service.ConnectionStatus
import com.mikubox.mihomo.service.MikuVpnService
import com.mikubox.mihomo.service.VpnRequestActivity
import com.tencent.mmkv.MMKV
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowApplicationPackageManager
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.net.InetSocketAddress
import java.time.Duration
import java.util.Base64
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock

@Implements(MMKV::class)
class Round4ShadowMmkv {
    @RealObject
    lateinit var realObject: MMKV

    private fun instanceId(): String = instanceIds[realObject] ?: DEFAULT_ID

    private fun store(): ConcurrentHashMap<String, Any> =
        stores.getOrPut(instanceId()) { ConcurrentHashMap() }

    @Implementation
    fun lock() {
        val id = instanceId()
        locks.getOrPut(id) { ReentrantLock() }.lock()
        lockCounts.getOrPut(id) { AtomicInteger(0) }.incrementAndGet()
        lockDepth.getOrPut(id) { AtomicInteger(0) }.incrementAndGet()
    }

    @Implementation
    fun unlock() {
        val id = instanceId()
        lockDepth.getOrPut(id) { AtomicInteger(0) }.decrementAndGet()
        locks[id]?.unlock()
    }

    @Implementation
    fun allKeys(): Array<String> = store().keys.toTypedArray()

    @Implementation
    fun containsKey(key: String): Boolean = store().containsKey(key)

    @Implementation
    fun removeValueForKey(key: String) {
        store().remove(key)
    }

    @Implementation
    fun removeValuesForKeys(keys: Array<String>) {
        val target = store()
        keys.forEach { target.remove(it) }
    }

    @Implementation
    fun clearAll() {
        store().clear()
    }

    @Implementation
    fun encode(key: String, value: String?): Boolean {
        if (value == null) store().remove(key) else store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Boolean): Boolean {
        store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Int): Boolean {
        store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Long): Boolean {
        store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Float): Boolean {
        store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Set<String>?): Boolean {
        if (value == null) store().remove(key) else store()[key] = value.toMutableSet()
        return true
    }

    @Implementation
    fun decodeString(key: String): String? {
        onDecodeString?.invoke(instanceId(), key)
        return store()[key] as? String
    }

    @Implementation
    fun decodeString(key: String, defaultValue: String?): String? {
        onDecodeString?.invoke(instanceId(), key)
        return (store()[key] as? String) ?: defaultValue
    }

    @Implementation
    fun decodeBool(key: String): Boolean = (store()[key] as? Boolean) ?: false

    @Implementation
    fun decodeBool(key: String, defaultValue: Boolean): Boolean =
        (store()[key] as? Boolean) ?: defaultValue

    @Implementation
    fun decodeInt(key: String): Int = (store()[key] as? Int) ?: 0

    @Implementation
    fun decodeInt(key: String, defaultValue: Int): Int = (store()[key] as? Int) ?: defaultValue

    @Implementation
    fun decodeLong(key: String): Long = (store()[key] as? Long) ?: 0L

    @Implementation
    fun decodeLong(key: String, defaultValue: Long): Long = (store()[key] as? Long) ?: defaultValue

    @Implementation
    fun decodeFloat(key: String): Float = (store()[key] as? Float) ?: 0f

    @Implementation
    fun decodeFloat(key: String, defaultValue: Float): Float = (store()[key] as? Float) ?: defaultValue

    @Implementation
    @Suppress("UNCHECKED_CAST")
    fun decodeStringSet(key: String): Set<String>? = (store()[key] as? Set<String>)?.toMutableSet()

    @Implementation
    @Suppress("UNCHECKED_CAST")
    fun decodeStringSet(key: String, defaultValue: Set<String>?): Set<String>? =
        (store()[key] as? Set<String>)?.toMutableSet() ?: defaultValue

    companion object {
        private const val DEFAULT_ID = "DEFAULT"
        private val stores = ConcurrentHashMap<String, ConcurrentHashMap<String, Any>>()
        private val instanceIds: MutableMap<MMKV, String> = Collections.synchronizedMap(WeakHashMap())
        private val locks = ConcurrentHashMap<String, ReentrantLock>()
        val lockCounts = ConcurrentHashMap<String, AtomicInteger>()
        val lockDepth = ConcurrentHashMap<String, AtomicInteger>()

        @Volatile
        var onDecodeString: ((id: String, key: String) -> Unit)? = null

        fun reset() {
            onDecodeString = null
            stores.values.forEach { it.clear() }
            lockCounts.values.forEach { it.set(0) }
            lockDepth.values.forEach { it.set(0) }
        }

        fun rawPut(id: String, key: String, value: Any) {
            stores.getOrPut(id) { ConcurrentHashMap() }[key] = value
        }

        @JvmStatic
        @Implementation
        fun mmkvWithID(mmapID: String, mode: Int): MMKV {
            val instance = Shadow.newInstanceOf(MMKV::class.java)
            instanceIds[instance] = mmapID
            stores.getOrPut(mmapID) { ConcurrentHashMap() }
            return instance
        }
    }
}

@Implements(className = "android.app.ApplicationPackageManager")
class Round4RecordingShadowPackageManager : ShadowApplicationPackageManager() {
    @Implementation
    override fun setComponentEnabledSetting(componentName: ComponentName, newState: Int, flags: Int) {
        recordedCalls.add(componentName.className to newState)
        super.setComponentEnabledSetting(componentName, newState, flags)
    }

    companion object {
        val recordedCalls = mutableListOf<Pair<String, Int>>()

        fun reset() {
            recordedCalls.clear()
        }
    }
}

@Implements(VpnService::class)
class Round4ShadowVpnService {
    companion object {
        @Volatile
        var prepareResult: Intent? = null

        @JvmStatic
        @Implementation
        fun prepare(context: Context): Intent? = prepareResult
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [
        Round4ShadowMmkv::class,
        Round4RecordingShadowPackageManager::class,
        Round4ShadowVpnService::class,
    ],
    instrumentedPackages = ["com.mikubox.mihomo.test.round4_services_storage_sandbox"],
)
class Round4ServicesStorageTest {

    private lateinit var context: Application

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        Round4ShadowMmkv.reset()
        Round4RecordingShadowPackageManager.reset()
        Round4ShadowVpnService.prepareResult = null
        ShadowDialog.reset()
        InProcessLogBuffer.clear()
        TrafficController.stop()
        TrafficController.setGroupTagsProvider(null)
        MikuRouting.impl = null
        MikuDiagnostics.impl = null
        setVpnServiceFlag("running", false)
        setVpnServiceFlag("starting", false)
        ConnectionStatus.update(context, ConnectionStatus.Phase.DISCONNECTED)
    }

    @After
    fun tearDown() {
        TrafficController.stop()
        TrafficController.setGroupTagsProvider(null)
        MikuRouting.impl = null
        MikuDiagnostics.impl = null
        Round4ShadowMmkv.reset()
        Round4RecordingShadowPackageManager.reset()
        Round4ShadowVpnService.prepareResult = null
        ShadowDialog.reset()
        InProcessLogBuffer.clear()
        setVpnServiceFlag("running", false)
        setVpnServiceFlag("starting", false)
        ConnectionStatus.update(context, ConnectionStatus.Phase.DISCONNECTED)
        NotificationHelper.cancel(NotificationChannelType.CORE_TEST, context)
    }

    private fun setVpnServiceFlag(name: String, value: Boolean) {
        val field = MikuVpnService::class.java.getDeclaredField(name).apply { isAccessible = true }
        field.setBoolean(null, value)
    }

    @Test
    fun j03ServerAffAndDailyTrafficRmwPreserveAllConcurrentUpdates() {
        val guid = "race-node"
        val iterations = 200
        Round4ShadowMmkv.onDecodeString = { id, key ->
            if ((id == "SERVER_AFF" && key == guid) || id == "DAILY_TRAFFIC") {
                Thread.yield()
            }
        }
        val pool = Executors.newFixedThreadPool(4)
        val errors = CopyOnWriteArrayList<Throwable>()
        try {
            val start = CountDownLatch(1)
            val done = CountDownLatch(4)
            pool.submit {
                try {
                    start.await()
                    for (i in 1..iterations) MmkvManager.encodeServerTestDelayMillis(guid, i.toLong())
                } catch (t: Throwable) {
                    errors.add(t)
                } finally {
                    done.countDown()
                }
            }
            pool.submit {
                try {
                    start.await()
                    for (i in 1..iterations) MmkvManager.encodeServerCountryCode(guid, if (i % 2 == 0) "JP" else "US")
                } catch (t: Throwable) {
                    errors.add(t)
                } finally {
                    done.countDown()
                }
            }
            pool.submit {
                try {
                    start.await()
                    for (i in 1..iterations) MmkvManager.addProfileTraffic(guid, 1L, 2L)
                } catch (t: Throwable) {
                    errors.add(t)
                } finally {
                    done.countDown()
                }
            }
            pool.submit {
                try {
                    start.await()
                    for (i in 1..iterations) {
                        MmkvManager.addDailyTraffic(3L, 5L)
                        MmkvManager.addTotalTrafficAllTime(3L, 5L)
                    }
                } catch (t: Throwable) {
                    errors.add(t)
                } finally {
                    done.countDown()
                }
            }
            start.countDown()
            assertTrue(done.await(15, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        assertTrue("Unexpected concurrency errors: $errors", errors.isEmpty())
        val aff = MmkvManager.decodeServerAffiliationInfo(guid)
        assertNotNull(aff)
        assertEquals(iterations.toLong(), aff!!.uplinkTotal)
        assertEquals(iterations * 2L, aff.downlinkTotal)
        assertEquals("US".takeIf { iterations % 2 != 0 } ?: "JP", aff.countryCode)
        assertEquals(iterations.toLong(), aff.testDelayMillis)

        assertEquals(iterations * 3L to iterations * 5L, MmkvManager.getTodayTrafficDetail())
        assertEquals(iterations * 3L to iterations * 5L, MmkvManager.getTotalTrafficDetail())
        assertTrue((Round4ShadowMmkv.lockCounts["SERVER_AFF"]?.get() ?: 0) >= iterations * 3)
        assertEquals(0, Round4ShadowMmkv.lockDepth["SERVER_AFF"]?.get() ?: 0)
        assertTrue((Round4ShadowMmkv.lockCounts["DAILY_TRAFFIC"]?.get() ?: 0) >= iterations * 2)
        assertEquals(0, Round4ShadowMmkv.lockDepth["DAILY_TRAFFIC"]?.get() ?: 0)
    }

    @Test
    fun j07AndJ14OrphanCleanupExcludesOriginSnapshotsAndResetAllClearsGroupResiduals() {
        val subId = "sub1"
        MmkvManager.encodeSubsList(mutableListOf(subId))
        val kept = ProfileItem(remarks = "kept", subscriptionId = subId, configType = EConfigType.SHADOWSOCKS)
        MmkvManager.encodeServerConfig("kept-guid", kept)
        MmkvManager.encodeProfileDirect("orphan-guid", """{"remarks":"orphan","subscriptionId":"$subId","configType":"SHADOWSOCKS"}""")
        // Case A: empty/corrupt ORIGIN snapshot must not abort cleanup.
        Round4ShadowMmkv.rawPut("MAIN", "SUB_SERVERS_ORIGIN_$subId", "")
        assertEquals(1, MmkvManager.removeOrphanedServerProfiles())
        assertNotNull(MmkvManager.decodeServerConfig("kept-guid"))
        assertNull(MmkvManager.decodeServerConfig("orphan-guid"))

        // Case B: stale ORIGIN snapshot containing orphan must not shield it.
        MmkvManager.encodeProfileDirect("orphan-2", """{"remarks":"orphan2","subscriptionId":"$subId","configType":"SHADOWSOCKS"}""")
        Round4ShadowMmkv.rawPut("MAIN", "SUB_SERVERS_ORIGIN_$subId", """["kept-guid","orphan-2"]""")
        assertEquals(1, MmkvManager.removeOrphanedServerProfiles())
        assertNull(MmkvManager.decodeServerConfig("orphan-2"))

        // J-07 index lock check: MAIN lock was acquired and cleanly released.
        assertTrue((Round4ShadowMmkv.lockCounts["MAIN"]?.get() ?: 0) >= 3)
        assertEquals(0, Round4ShadowMmkv.lockDepth["MAIN"]?.get() ?: 0)

        // J-14: folding traffic from a removed server leaves residual group traffic; resetAllTraffic clears it.
        MmkvManager.addProfileTraffic("kept-guid", 128L, 256L)
        MmkvManager.removeServer("kept-guid")
        assertNotNull("Expected residual group traffic after removeServer", MmkvManager.getGroupTrafficString(subId))
        MmkvManager.resetAllTraffic()
        assertNull("resetAllTraffic must clear residual group traffic keys", MmkvManager.getGroupTrafficString(subId))
    }

    private data class DavResponse(
        val code: Int,
        val headers: Map<String, String> = emptyMap(),
        val body: ByteArray = ByteArray(0),
    )

    private class LocalDavServer(
        private val responseHandler: (method: String, rawUri: String, headers: Map<String, String>) -> DavResponse,
    ) : AutoCloseable {

        private val socket = java.net.ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"))
        private val executor = Executors.newCachedThreadPool()
        @Volatile private var closed = false
        val port: Int get() = socket.localPort

        init {
            executor.execute {
                while (!closed) {
                    val client = try {
                        socket.accept()
                    } catch (_: java.net.SocketException) {
                        break
                    }
                    executor.execute { handleClient(client) }
                }
            }
        }

        private fun handleClient(client: java.net.Socket) {
            client.use { s ->
                val input = java.io.BufferedInputStream(s.getInputStream())
                val headerBuf = java.io.ByteArrayOutputStream()
                var matched = 0
                while (matched < 4) {
                    val b = input.read()
                    if (b == -1) return
                    headerBuf.write(b)
                    matched = when {
                        matched == 0 && b == '\r'.code -> 1
                        matched == 1 && b == '\n'.code -> 2
                        matched == 2 && b == '\r'.code -> 3
                        matched == 3 && b == '\n'.code -> 4
                        b == '\r'.code -> 1
                        else -> 0
                    }
                }
                val lines = headerBuf.toString(Charsets.ISO_8859_1.name()).split("\r\n")
                val parts = lines.firstOrNull()?.split(" ") ?: return
                if (parts.size < 2) return
                val method = parts[0]
                val rawUri = parts[1]
                val headers = LinkedHashMap<String, String>()
                for (i in 1 until lines.size) {
                    val line = lines[i]
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                    }
                }
                val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                var remaining = contentLength
                val sink = ByteArray(1024)
                while (remaining > 0) {
                    val r = input.read(sink, 0, minOf(remaining, sink.size))
                    if (r <= 0) break
                    remaining -= r
                }
                val resp = responseHandler(method, rawUri, headers)
                val reason = when (resp.code) {
                    201 -> "Created"
                    301 -> "Moved Permanently"
                    302 -> "Found"
                    303 -> "See Other"
                    307 -> "Temporary Redirect"
                    308 -> "Permanent Redirect"
                    else -> "OK"
                }
                val headerText = buildString {
                    append("HTTP/1.1 ${resp.code} $reason\r\n")
                    resp.headers.forEach { (k, v) -> append("$k: $v\r\n") }
                    append("Content-Length: ${resp.body.size}\r\nConnection: close\r\n\r\n")
                }
                val out = s.getOutputStream()
                out.write(headerText.toByteArray(Charsets.ISO_8859_1))
                if (resp.body.isNotEmpty()) {
                    out.write(resp.body)
                }
                out.flush()
            }
        }

        override fun close() {
            closed = true
            runCatching { socket.close() }
            executor.shutdownNow()
        }
    }

    private fun installWebDavTestClient(config: WebDavConfig, client: OkHttpClient) {
        val sessionClass = WebDavManager::class.java.declaredClasses
            .first { it.simpleName == "Session" }
        val ctor = sessionClass.getDeclaredConstructor(WebDavConfig::class.java, OkHttpClient::class.java)
            .apply { isAccessible = true }
        val field = WebDavManager::class.java.getDeclaredField("session")
            .apply { isAccessible = true }
        field.set(WebDavManager, ctor.newInstance(config, client))
    }

    @Test
    fun j04WebDavCapturesImmutableSessionAndJ13UsesUtf8BasicAuth() {
        val enteredServerA = CountDownLatch(1)
        val switchedToServerB = CountDownLatch(1)
        val serverAAuthHeaders = CopyOnWriteArrayList<String>()

        val server = LocalDavServer { method, rawUri, headers ->
            val path = rawUri.substringBefore('?')
            val auth = headers["authorization"].orEmpty()
            val decodedAuth = if (auth.startsWith("Basic ")) {
                String(Base64.getDecoder().decode(auth.removePrefix("Basic ")), Charsets.UTF_8)
            } else {
                ""
            }
            if (path.startsWith("/serverA")) {
                serverAAuthHeaders.add(decodedAuth)
                if (method == "MKCOL" && path == "/serverA/backups") {
                    enteredServerA.countDown()
                    switchedToServerB.await(3, TimeUnit.SECONDS)
                }
            }
            DavResponse(if (method == "MKCOL") 201 else 200)
        }
        val tempFile = File.createTempFile("r4-dav-", ".txt").apply {
            writeText("payload")
            deleteOnExit()
        }
        try {
            val baseA = "http://127.0.0.1:${server.port}/serverA"
            val baseB = "http://127.0.0.1:${server.port}/serverB"
            WebDavManager.init(
                WebDavConfig(
                    baseUrl = baseA,
                    username = "alice",
                    password = "pässwörd",
                    remoteBasePath = "backups",
                    timeoutSeconds = 10L,
                ),
            )
            val uploadResult = AtomicBoolean(false)
            val uploadThread = Thread {
                uploadResult.set(runBlocking { WebDavManager.uploadFile(tempFile, "backup.mikubackup") })
            }
            uploadThread.start()
            assertTrue("Upload should reach MKCOL /serverA/backups", enteredServerA.await(5, TimeUnit.SECONDS))
            WebDavManager.init(
                WebDavConfig(
                    baseUrl = baseB,
                    username = "userB",
                    password = "SECRET_PASS_B",
                    remoteBasePath = "backups",
                    timeoutSeconds = 10L,
                ),
            )
            switchedToServerB.countDown()
            uploadThread.join(5_000)

            assertFalse("Upload thread must have terminated", uploadThread.isAlive)
            assertTrue(uploadResult.get())
            assertTrue("Expected at least MKCOL and PUT requests for /serverA", serverAAuthHeaders.size >= 2)
            assertTrue(
                "Every /serverA request must carry alice UTF-8 Basic Auth, got $serverAAuthHeaders",
                serverAAuthHeaders.all { it == "alice:pässwörd" },
            )
        } finally {
            tempFile.delete()
            server.close()
        }
    }

    @Test
    fun j05WebDavRejectsTraversalPreservesQueryAndRedactsLogs() {
        val seenUris = CopyOnWriteArrayList<String>()
        val server = LocalDavServer { method, rawUri, _ ->
            seenUris.add("$method $rawUri")
            when (method) {
                "MKCOL" -> DavResponse(201)
                "GET" -> DavResponse(200, body = "downloaded-body".toByteArray(Charsets.UTF_8))
                else -> DavResponse(200)
            }
        }
        val tempFile = File.createTempFile("r4-dav-sec-", ".txt").apply {
            writeText("hello")
            deleteOnExit()
        }
        val destFile = File.createTempFile("r4-dav-dl-", ".txt").apply {
            delete()
            deleteOnExit()
        }
        try {
            val port = server.port
            val badCases = listOf(
                WebDavConfig("http://127.0.0.1:$port/dav", remoteBasePath = "../../escaped") to "b.txt",
                WebDavConfig("http://127.0.0.1:$port/dav", remoteBasePath = "a/../b") to "b.txt",
                WebDavConfig("http://127.0.0.1:$port/dav", remoteBasePath = "a/%2e%2e/b") to "b.txt",
                WebDavConfig("http://127.0.0.1:$port/dav", remoteBasePath = "a\\b") to "b.txt",
                WebDavConfig("http://127.0.0.1:$port/dav", remoteBasePath = "ok//dup") to "b.txt",
                WebDavConfig("http://127.0.0.1:$port/dav", remoteBasePath = "backups") to "../evil.txt",
                WebDavConfig("http://127.0.0.1:$port/dav", remoteBasePath = "backups") to "foo%2fbar.txt",
                WebDavConfig("ftp://127.0.0.1:$port/dav", remoteBasePath = "backups") to "b.txt",
            )
            for ((cfg, fileName) in badCases) {
                WebDavManager.init(cfg)
                assertFalse("Expected upload rejection for $cfg / $fileName", runBlocking { WebDavManager.uploadFile(tempFile, fileName) })
                assertFalse("Expected download rejection for $cfg / $fileName", runBlocking { WebDavManager.downloadFile(fileName, destFile) })
            }
            assertTrue("Rejected traversal/scheme cases must not issue HTTP requests: $seenUris", seenUris.isEmpty())

            InProcessLogBuffer.clear()
            WebDavManager.init(
                WebDavConfig(
                    baseUrl = "http://alice:s3cr3t@127.0.0.1:$port/dav?token=TOPSECRET",
                    username = "alice",
                    password = "pw",
                    remoteBasePath = "backups",
                ),
            )
            assertTrue(runBlocking { WebDavManager.uploadFile(tempFile, "backup_ng.mikubackup") })
            assertTrue(
                "Query string must remain intact after appended path segments on PUT: $seenUris",
                seenUris.any { it == "PUT /dav/backups/backup_ng.mikubackup?token=TOPSECRET" },
            )
            val uploadLogs = InProcessLogBuffer.getAll()
            assertTrue("Upload logs must not leak URL password: $uploadLogs", uploadLogs.none { it.contains("s3cr3t") })
            assertTrue("Upload logs must not leak query token: $uploadLogs", uploadLogs.none { it.contains("TOPSECRET") })

            InProcessLogBuffer.clear()
            assertTrue(runBlocking { WebDavManager.downloadFile("backup_ng.mikubackup", destFile) })
            assertEquals("downloaded-body", destFile.readText())
            assertTrue(
                "Query string must remain intact after appended path segments on GET: $seenUris",
                seenUris.any { it == "GET /dav/backups/backup_ng.mikubackup?token=TOPSECRET" },
            )
            val downloadLogs = InProcessLogBuffer.getAll()
            assertTrue("Download logs must not leak URL password: $downloadLogs", downloadLogs.none { it.contains("s3cr3t") })
            assertTrue("Download logs must not leak query token: $downloadLogs", downloadLogs.none { it.contains("TOPSECRET") })

            assertEquals(
                "https://example.com/dav/file",
                WebDavManager.redactUrlForLog("https://u:p@example.com:443/dav/file?tok=1#frag".toHttpUrl()),
            )
            assertEquals(
                "http://[::1]:8080/dav",
                WebDavManager.redactUrlForLog("http://u:p@[::1]:8080/dav?tok=1".toHttpUrl()),
            )
        } finally {
            tempFile.delete()
            destFile.delete()
            server.close()
        }
    }

    @Test
    fun webDavExecuteWithSafeRedirectsEnforcesOriginSchemeAndHopLimits() {
        val otherRequests = CopyOnWriteArrayList<String>()
        val otherAuthHeaders = CopyOnWriteArrayList<String?>()
        val otherServer = LocalDavServer { method, rawUri, headers ->
            otherRequests.add("$method $rawUri")
            otherAuthHeaders.add(headers["authorization"])
            DavResponse(200, body = "cross-origin-body".toByteArray(Charsets.UTF_8))
        }
        val originAuthHeaders = CopyOnWriteArrayList<String?>()
        val originPaths = CopyOnWriteArrayList<String>()
        val originServer = LocalDavServer { method, rawUri, headers ->
            val path = rawUri.substringBefore('?')
            originPaths.add("$method $path")
            when {
                method == "MKCOL" && path == "/mkcol-redir/backups" ->
                    DavResponse(302, headers = mapOf("Location" to "http://127.0.0.1:${otherServer.port}/mkcol-target"))
                method == "MKCOL" -> DavResponse(201)
                method == "PUT" && path.startsWith("/put-redir/") ->
                    DavResponse(302, headers = mapOf("Location" to "http://127.0.0.1:${otherServer.port}/put-target"))
                method == "GET" && path.startsWith("/get-cross/") ->
                    DavResponse(302, headers = mapOf("Location" to "http://127.0.0.1:${otherServer.port}/dl-target"))
                method == "GET" && path == "/three/backups/f.bin" ->
                    DavResponse(302, headers = mapOf("Location" to "/three/hop1"))
                method == "GET" && path == "/three/hop1" ->
                    DavResponse(302, headers = mapOf("Location" to "/three/hop2"))
                method == "GET" && path == "/three/hop2" ->
                    DavResponse(302, headers = mapOf("Location" to "/three/hop3"))
                method == "GET" && path == "/three/hop3" -> {
                    originAuthHeaders.add(headers["authorization"])
                    DavResponse(200, body = "three-hops-ok".toByteArray(Charsets.UTF_8))
                }
                method == "GET" && path == "/four/backups/f.bin" ->
                    DavResponse(302, headers = mapOf("Location" to "/four/hop1"))
                method == "GET" && path == "/four/hop1" ->
                    DavResponse(302, headers = mapOf("Location" to "/four/hop2"))
                method == "GET" && path == "/four/hop2" ->
                    DavResponse(302, headers = mapOf("Location" to "/four/hop3"))
                method == "GET" && path == "/four/hop3" ->
                    DavResponse(302, headers = mapOf("Location" to "/four/hop4"))
                method == "GET" && path == "/four/hop4" ->
                    DavResponse(200, body = "unreachable".toByteArray(Charsets.UTF_8))
                else -> DavResponse(200)
            }
        }
        val uploadFile = File.createTempFile("r4-dav-redir-", ".txt").apply {
            writeText("payload")
            deleteOnExit()
        }
        val dlFile = File.createTempFile("r4-dav-redir-dl-", ".txt").apply {
            delete()
            deleteOnExit()
        }
        try {
            val originPort = originServer.port

            // 1. PUT refuses cross-origin redirect.
            WebDavManager.init(WebDavConfig("http://127.0.0.1:$originPort/put-redir", "alice", "pw", "backups"))
            assertFalse(runBlocking { WebDavManager.uploadFile(uploadFile, "f.bin") })
            assertTrue("PUT must not follow cross-origin redirect: $otherRequests", otherRequests.isEmpty())

            // 2. MKCOL refuses cross-origin redirect.
            InProcessLogBuffer.clear()
            WebDavManager.init(WebDavConfig("http://127.0.0.1:$originPort/mkcol-redir", "alice", "pw", "backups"))
            runBlocking { WebDavManager.uploadFile(uploadFile, "f.bin") }
            assertTrue("MKCOL must not follow cross-origin redirect: $otherRequests", otherRequests.isEmpty())
            assertTrue(
                "MKCOL should log cross-origin redirect refusal: ${InProcessLogBuffer.getAll()}",
                InProcessLogBuffer.getAll().any { it.contains("Refused cross-origin WebDAV redirect") },
            )

            // 3. GET strips Authorization on cross-origin redirect.
            WebDavManager.init(WebDavConfig("http://127.0.0.1:$originPort/get-cross", "alice", "pw", "backups"))
            assertTrue(runBlocking { WebDavManager.downloadFile("f.bin", dlFile) })
            assertEquals("cross-origin-body", dlFile.readText())
            assertEquals(listOf("GET /dl-target"), otherRequests)
            assertEquals(listOf<String?>(null), otherAuthHeaders)

            // 4. GET follows same-origin redirects up to 3 hops and preserves Authorization.
            dlFile.delete()
            WebDavManager.init(WebDavConfig("http://127.0.0.1:$originPort/three", "alice", "pw", "backups"))
            assertTrue(runBlocking { WebDavManager.downloadFile("f.bin", dlFile) })
            assertEquals("three-hops-ok", dlFile.readText())
            assertNotNull("Same-origin redirect must preserve Authorization", originAuthHeaders.singleOrNull())

            // 5. GET refuses 4th redirect.
            dlFile.delete()
            InProcessLogBuffer.clear()
            WebDavManager.init(WebDavConfig("http://127.0.0.1:$originPort/four", "alice", "pw", "backups"))
            assertFalse(runBlocking { WebDavManager.downloadFile("f.bin", dlFile) })
            assertFalse("4th redirect destination must not be written", dlFile.exists())
            assertFalse("4th redirect hop must not be requested", originPaths.any { it.endsWith("/four/hop4") })
            assertTrue(
                "Logs should mention too many WebDAV redirects: ${InProcessLogBuffer.getAll()}",
                InProcessLogBuffer.getAll().any { it.contains("Too many WebDAV redirects") },
            )

            // 6. PUT / MKCOL / GET refuse HTTPS -> HTTP downgrade redirect.
            val plainHit = AtomicBoolean(false)
            fun downgradeClient(mkcolDowngrade: Boolean): OkHttpClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    if (!req.url.isHttps) {
                        plainHit.set(true)
                        return@addInterceptor Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("leaked".toResponseBody("text/plain".toMediaType()))
                            .build()
                    }
                    when (req.method) {
                        "MKCOL" -> if (mkcolDowngrade) {
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(302)
                                .message("Found")
                                .header("Location", "http://plain.example/dav/backups")
                                .body("".toResponseBody("text/plain".toMediaType()))
                                .build()
                        } else {
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(201)
                                .message("Created")
                                .body("".toResponseBody("text/plain".toMediaType()))
                                .build()
                        }
                        "PUT", "GET" -> Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(302)
                            .message("Found")
                            .header("Location", "http://plain.example/dav/backups/f.bin")
                            .body("".toResponseBody("text/plain".toMediaType()))
                            .build()
                        else -> Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("".toResponseBody("text/plain".toMediaType()))
                            .build()
                    }
                }
                .build()

            val httpsCfg = WebDavConfig("https://secure.example/dav", "alice", "pw", "backups")
            InProcessLogBuffer.clear()
            installWebDavTestClient(httpsCfg, downgradeClient(mkcolDowngrade = false))
            assertFalse(runBlocking { WebDavManager.uploadFile(uploadFile, "f.bin") })
            assertFalse("PUT must not follow HTTPS-to-HTTP downgrade", plainHit.get())
            assertTrue(InProcessLogBuffer.getAll().any { it.contains("Refused HTTPS-to-HTTP WebDAV redirect") })

            InProcessLogBuffer.clear()
            installWebDavTestClient(httpsCfg, downgradeClient(mkcolDowngrade = true))
            runBlocking { WebDavManager.uploadFile(uploadFile, "f.bin") }
            assertFalse("MKCOL must not follow HTTPS-to-HTTP downgrade", plainHit.get())
            assertTrue(InProcessLogBuffer.getAll().any { it.contains("Refused HTTPS-to-HTTP WebDAV redirect") })

            InProcessLogBuffer.clear()
            installWebDavTestClient(httpsCfg, downgradeClient(mkcolDowngrade = false))
            assertFalse(runBlocking { WebDavManager.downloadFile("f.bin", dlFile) })
            assertFalse("GET must not follow HTTPS-to-HTTP downgrade", plainHit.get())
            assertTrue(InProcessLogBuffer.getAll().any { it.contains("Refused HTTPS-to-HTTP WebDAV redirect") })
        } finally {
            uploadFile.delete()
            dlFile.delete()
            originServer.close()
            otherServer.close()
        }
    }

    @Test
    fun webDavIsValidConfigAndBackupActivityWarnsOnCleartextHttp() {
        assertFalse(WebDavManager.isValidConfig(WebDavConfig(baseUrl = "ftp://example.com/dav", remoteBasePath = "backups")))
        assertFalse(WebDavManager.isValidConfig(WebDavConfig(baseUrl = "https://example.com/dav", remoteBasePath = "../escape")))
        assertFalse(WebDavManager.isValidConfig(WebDavConfig(baseUrl = "https://example.com/dav", remoteBasePath = "a/%2e%2e/b")))
        assertFalse(WebDavManager.isValidConfig(WebDavConfig(baseUrl = "   ", remoteBasePath = "backups")))
        assertTrue(
            "Whitespace-only remoteBasePath falls back to default backup dir",
            WebDavManager.isValidConfig(WebDavConfig(baseUrl = "https://example.com/dav", remoteBasePath = "   ")),
        )
        assertTrue(WebDavManager.isValidConfig(WebDavConfig(baseUrl = "http://example.com/dav", remoteBasePath = "backups")))
        assertTrue(WebDavManager.isValidConfig(WebDavConfig(baseUrl = "https://example.com/dav", remoteBasePath = "backups")))

        val controller = Robolectric.buildActivity(BackupActivity::class.java).setup()
        try {
            val activity = controller.get()
            val settingRow = activity.findViewById<View>(R.id.layout_webdav_config_setting)

            // 1. Invalid URL shows error and does NOT save.
            settingRow.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val invalidDialog = ShadowDialog.getLatestDialog()
            invalidDialog.findViewById<EditText>(R.id.et_webdav_url).setText("ftp://bad")
            invalidDialog.findViewById<Button>(android.R.id.button1).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertNull("Invalid URL must not be saved", MmkvManager.decodeWebDavConfig())
            assertEquals(activity.getString(R.string.webdav_invalid_url), latestSnackbarMessage(activity))

            // 2. Cleartext http:// shows insecure HTTP warning and only saves after clicking Save.
            ShadowDialog.reset()
            settingRow.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val httpDialog = ShadowDialog.getLatestDialog()
            httpDialog.findViewById<EditText>(R.id.et_webdav_url).setText("http://example.com/dav")
            httpDialog.findViewById<EditText>(R.id.et_webdav_user).setText("alice")
            httpDialog.findViewById<EditText>(R.id.et_webdav_pass).setText("pw")
            httpDialog.findViewById<EditText>(R.id.et_webdav_remote_path).setText("my-backups")
            httpDialog.findViewById<Button>(android.R.id.button1).performClick()
            shadowOf(Looper.getMainLooper()).idle()

            assertNull("Cleartext HTTP config must not save before warning confirmation", MmkvManager.decodeWebDavConfig())
            val warningDialog = ShadowDialog.getLatestDialog()
            assertNotNull("Expected insecure HTTP confirmation dialog", warningDialog)
            assertTrue(warningDialog.isShowing)
            val warningTexts = collectTexts(warningDialog.window?.decorView)
            assertTrue(
                "Warning dialog must show insecure HTTP title: $warningTexts",
                warningTexts.any { it.contains(activity.getString(R.string.webdav_insecure_http_title)) },
            )
            warningDialog.findViewById<Button>(android.R.id.button1).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(
                WebDavConfig("http://example.com/dav", "alice", "pw", "my-backups"),
                MmkvManager.decodeWebDavConfig(),
            )

            // 3. https:// saves directly without showing a warning dialog.
            ShadowDialog.reset()
            settingRow.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val httpsDialog = ShadowDialog.getLatestDialog()
            httpsDialog.findViewById<EditText>(R.id.et_webdav_url).setText("https://example.com/dav")
            httpsDialog.findViewById<EditText>(R.id.et_webdav_user).setText("bob")
            httpsDialog.findViewById<EditText>(R.id.et_webdav_pass).setText("pw2")
            httpsDialog.findViewById<EditText>(R.id.et_webdav_remote_path).setText("secure-backups")
            httpsDialog.findViewById<Button>(android.R.id.button1).performClick()
            shadowOf(Looper.getMainLooper()).idle()

            val afterHttps = ShadowDialog.getLatestDialog()
            assertTrue("HTTPS config must not show warning dialog", afterHttps == null || !afterHttps.isShowing)
            assertEquals(
                WebDavConfig("https://example.com/dav", "bob", "pw2", "secure-backups"),
                MmkvManager.decodeWebDavConfig(),
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun j06UpdateCheckerComparesSemVerAndLongDigitRuns() {
        assertTrue(UpdateCheckerManager.compareVersions("1.2.3-beta.1", "1.2.3") < 0)
        assertTrue(UpdateCheckerManager.compareVersions("1.2.3-alpha.1", "1.2.3") < 0)
        assertTrue(UpdateCheckerManager.compareVersions("1.2.3-rc.1", "1.2.3") < 0)
        assertTrue(UpdateCheckerManager.compareVersions("1.2.3", "1.2.3-rc.1") > 0)
        assertTrue(UpdateCheckerManager.compareVersions("1.2.3-beta.1", "1.2.3-alpha.9") > 0)
        assertTrue(UpdateCheckerManager.compareVersions("1.2.3-alpha.2", "1.2.3-alpha.10") < 0)
        assertTrue(UpdateCheckerManager.compareVersions("1.2.3-1", "1.2.3-alpha") < 0)
        assertTrue(UpdateCheckerManager.compareVersions("1.2.3-alpha", "1.2.3-alpha.1") < 0)
        assertEquals(0, UpdateCheckerManager.compareVersions("1.2.3+build.1", "1.2.3+build.2"))
        assertEquals(0, UpdateCheckerManager.compareVersions("v1.2", "1.2.0"))
        assertTrue(UpdateCheckerManager.compareVersions("1.2.3-2026122812345678901234", "1.2.3") < 0)
        assertTrue(
            UpdateCheckerManager.compareVersions(
                "1.2.3-2026122812345678901234",
                "1.2.3-2026122812345678901235",
            ) < 0,
        )
        assertTrue(UpdateCheckerManager.compareVersions("100000000000000000000.0.0", "2.0.0") > 0)
    }

    @Test
    fun j10AndI09CryptoAndGroupFileRejectEmptyPasswordTruncatedTagAndNullPayloadFields() {
        assertThrows(MikuRayFileCrypto.MikuRayCryptoException::class.java) {
            MikuRayFileCrypto.encrypt("hello", "")
        }
        val valid = MikuRayFileCrypto.encrypt("hello", "pw")
        assertThrows(MikuRayFileCrypto.MikuRayCryptoException::class.java) {
            MikuRayFileCrypto.decrypt(valid, "")
        }

        val magic = byteArrayOf('M'.code.toByte(), 'K'.code.toByte(), 'R'.code.toByte(), 'Y'.code.toByte())
        val truncatedTag = magic + byteArrayOf(1, 2, 1, 2, 4, 1, 2, 3, 4, 9) // 1 byte ciphertext < 16B GCM tag
        val err = assertThrows(MikuRayFileCrypto.MikuRayCryptoException::class.java) {
            MikuRayFileCrypto.decrypt(truncatedTag, "pw")
        }
        assertFalse("Truncated tag must not misreport wrong password: ${err.message}", err.message.orEmpty().contains("wrong password"))
        assertTrue("Expected header/length error, got: ${err.message}", err.message.orEmpty().contains("length", ignoreCase = true))

        val malformedJsons = listOf(
            "{}",
            """{"type":"group"}""",
            """{"type":"profile","name":"x","profiles":[{}]}""",
            """{"type":"profile","name":"x","profiles":[null]}""",
            """{"type":"group","name":null,"profiles":[{"profile":{"remarks":"a"},"raw":"proxies: []"}]}""",
            """{"type":"group","name":"g","profiles":[{"profile":{},"raw":"proxies: []"}]}""",
        )
        for (json in malformedJsons) {
            val encrypted = MikuRayFileCrypto.encrypt(json, "pw")
            assertThrows(
                "Expected MikuRayCryptoException for malformed payload $json",
                MikuRayFileCrypto.MikuRayCryptoException::class.java,
            ) {
                MikuRayGroupFileManager.decryptPayloadFromFile(encrypted, "pw")
            }
        }

        val okPayload = MikuRayExportPayload(
            type = MikuRayExportPayload.TYPE_GROUP,
            name = "Valid",
            profiles = listOf(
                MikuRayExportedProfile(
                    profile = ProfileItem(remarks = "Node", configType = EConfigType.CUSTOM),
                    raw = "proxies: []",
                ),
            ),
        )
        val okBytes = MikuRayFileCrypto.encrypt(com.miku.ray.util.JsonUtil.toJson(okPayload), "pw")
        assertEquals("Valid", MikuRayGroupFileManager.decryptPayloadFromFile(okBytes, "pw").name)
    }

    @Test
    fun trafficControllerDropsStaleTickAfterStopAndHonorsCapturedExternalOwner() {
        MmkvManager.encodeSettings(AppConfig.PREF_TRAFFIC_ENABLED, true)
        SearchBarChipMode.save(SearchBarChipMode.TOTAL_TRAFFIC)
        MikuRouting.impl = object : MikuRouting.Impl {
            override fun state() = MikuRouting.State("rule", null, emptyList())
            override fun mode(value: String) = true
            override fun exit(name: String) = true
            override fun activeProfileId(): String = "p1"
            override fun groups(profileId: String?) = emptyList<MikuRouting.Group>()
            override fun selectGroupMember(group: String, member: String, profileId: String?) = false
            override fun delay(name: String) = -1
        }
        val listenerCalls = AtomicInteger(0)
        TrafficController.setListener(object : TrafficController.Listener {
            override fun onTraffic(
                proxyUplink: Long,
                proxyDownlink: Long,
                directUplink: Long,
                directDownlink: Long,
                intervalMs: Long,
            ) {
                listenerCalls.incrementAndGet()
            }
        })
        val inStats = CountDownLatch(1)
        val releaseStats = CountDownLatch(1)
        val tickThread = Thread {
            TrafficController.tickForTest(
                now = 5_000L,
                statsProvider = {
                    inStats.countDown()
                    releaseStats.await(5, TimeUnit.SECONDS)
                    listOf(OutboundTrafficStat("HK-01", AppConfig.UPLINK, 999L))
                },
            )
        }
        tickThread.start()
        assertTrue(inStats.await(5, TimeUnit.SECONDS))
        TrafficController.stop()
        releaseStats.countDown()
        tickThread.join(5_000)

        assertEquals("Stopped session must not invoke listener", 0, listenerCalls.get())
        assertNull("Stopped session must not write profile traffic", MmkvManager.decodeServerAffiliationInfo("p1"))
        assertEquals(0L to 0L, MmkvManager.getTodayTrafficDetail())

        // Captured externalProfileTrafficOwner=true snapshot wins even if flipped to false mid-tick.
        TrafficController.setExternalProfileTrafficOwner(true)
        val inExternalStats = CountDownLatch(1)
        val releaseExternalStats = CountDownLatch(1)
        val externalTickThread = Thread {
            TrafficController.tickForTest(
                now = 9_000L,
                statsProvider = {
                    inExternalStats.countDown()
                    releaseExternalStats.await(5, TimeUnit.SECONDS)
                    listOf(OutboundTrafficStat("HK-01", AppConfig.UPLINK, 500L))
                },
            )
        }
        externalTickThread.start()
        assertTrue(inExternalStats.await(5, TimeUnit.SECONDS))
        TrafficController.setExternalProfileTrafficOwner(false)
        releaseExternalStats.countDown()
        externalTickThread.join(5_000)

        assertFalse("External-owner tick thread must have terminated", externalTickThread.isAlive)
        assertNull(
            "Captured externalProfileTrafficOwner=true must skip profile write even after flipping to false",
            MmkvManager.decodeServerAffiliationInfo("p1"),
        )
        assertEquals(500L to 0L, MmkvManager.getTodayTrafficDetail())
    }

    @Test
    fun weatherHelperParseLatLonRejectsNonFiniteAndOutOfRange() {
        val method = WeatherHelper::class.java.getDeclaredMethod("parseLatLon", String::class.java)
            .apply { isAccessible = true }
        for (bad in listOf("NaN,0", "0,NaN", "Infinity,0", "-Infinity,0", "91,0", "-91,0", "0,181", "0,-181")) {
            assertNull("Expected null for $bad", method.invoke(WeatherHelper, bad))
        }
        val ok = method.invoke(WeatherHelper, "35.6762,139.6503") as? Location
        assertNotNull(ok)
        assertEquals(35.6762, ok!!.latitude, 1e-6)
        assertEquals(139.6503, ok.longitude, 1e-6)
    }

    @Test
    fun settingsChangeManagerConsumesAtomicallyAndIncrementsRecreateVersion() {
        val pool = Executors.newFixedThreadPool(16)
        try {
            fun assertSingleConsume(trigger: () -> Unit, consume: () -> Boolean) {
                trigger()
                val start = CountDownLatch(1)
                val wins = AtomicInteger(0)
                val done = CountDownLatch(16)
                repeat(16) {
                    pool.submit {
                        start.await()
                        if (consume()) wins.incrementAndGet()
                        done.countDown()
                    }
                }
                start.countDown()
                assertTrue(done.await(5, TimeUnit.SECONDS))
                assertEquals(1, wins.get())
            }
            assertSingleConsume(SettingsChangeManager::makeRestartService, SettingsChangeManager::consumeRestartService)
            assertSingleConsume(SettingsChangeManager::makeSetupGroupTab, SettingsChangeManager::consumeSetupGroupTab)
            assertSingleConsume(SettingsChangeManager::makeRefreshDisplayPrefs, SettingsChangeManager::consumeRefreshDisplayPrefs)

            val before = SettingsChangeManager.recreateVersion.value
            val start = CountDownLatch(1)
            val done = CountDownLatch(16)
            repeat(16) {
                pool.submit {
                    start.await()
                    repeat(100) { SettingsChangeManager.requestRecreate() }
                    done.countDown()
                }
            }
            start.countDown()
            assertTrue(done.await(10, TimeUnit.SECONDS))
            assertEquals(before + 1600L, SettingsChangeManager.recreateVersion.value)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun launcherAliasSwitcherEnablesTargetBeforeDisablingOthers() {
        Round4RecordingShadowPackageManager.reset()
        LauncherAliasSwitcher.applyAliases(
            context,
            AppConfig.APP_ICON_MIKU_TEAL,
            AppConfig.APP_NAME_MIKU2,
        )
        val calls = Round4RecordingShadowPackageManager.recordedCalls
        assertTrue("Expected alias updates", calls.size > 1)
        assertEquals(
            "Target alias must be enabled FIRST before disabling any other alias",
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            calls.first().second,
        )
        assertTrue(
            "Target alias name should reflect requested icon and name variants",
            calls.first().first.endsWith("MikuTealMiku2"),
        )
        assertTrue(
            "All subsequent calls should disable non-target aliases",
            calls.drop(1).all { it.second == PackageManager.COMPONENT_ENABLED_STATE_DISABLED },
        )
    }

    @Test
    fun notificationHelperUpdatesTitleOnCacheHitAndHandlesConcurrency() {
        NotificationHelper.updateNotification(NotificationChannelType.CORE_TEST, context, "First", "1 / 2")
        NotificationHelper.updateNotification(NotificationChannelType.CORE_TEST, context, "Second", "2 / 2")
        val nm = context.getSystemService(NotificationManager::class.java)
        val posted = shadowOf(nm).allNotifications.single()
        assertEquals("Second", posted.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals("2 / 2", posted.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())

        val pool = Executors.newFixedThreadPool(8)
        val errors = CopyOnWriteArrayList<Throwable>()
        try {
            val done = CountDownLatch(8)
            repeat(8) { threadIdx ->
                pool.submit {
                    try {
                        repeat(50) { i ->
                            NotificationHelper.updateNotification(
                                NotificationChannelType.CORE_TEST,
                                context,
                                "Title-$threadIdx",
                                "$i / 50",
                            )
                        }
                    } catch (t: Throwable) {
                        errors.add(t)
                    } finally {
                        done.countDown()
                    }
                }
            }
            assertTrue(done.await(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertTrue("Concurrent NotificationHelper updates must not throw: $errors", errors.isEmpty())
    }

    @Test
    fun j01CoreAndCountryServicesCancelPendingKillOnNewInstance() {
        val mainLooper = shadowOf(Looper.getMainLooper())
        mainLooper.idle()

        // CoreTestService: destroying schedules a delayed kill runnable; creating a new instance cancels it.
        val firstCore = Robolectric.buildService(CoreTestService::class.java).create()
        firstCore.destroy()
        assertFalse(
            "Destroyed CoreTestService must schedule delayed process kill runnable",
            mainLooper.nextScheduledTaskTime.isZero,
        )
        val secondCore = Robolectric.buildService(CoreTestService::class.java).create()
        assertTrue(
            "New CoreTestService instance must cancel pending kill runnable",
            mainLooper.nextScheduledTaskTime.isZero,
        )
        mainLooper.idleFor(Duration.ofMillis(600))
        assertNotNull(secondCore.get())

        // CountryCodeTestService: only schedules kill when MikuDiagnostics.impl != null.
        MikuDiagnostics.impl = object : MikuDiagnostics.Impl {
            override fun delay(config: String, url: String): Long = -1L
            override fun tcp(config: String): Long = -1L
            override fun country(config: String): String? = null
        }
        val firstCountry = Robolectric.buildService(CountryCodeTestService::class.java).create()
        firstCountry.destroy()
        assertFalse(
            "Destroyed CountryCodeTestService must schedule delayed process kill runnable",
            mainLooper.nextScheduledTaskTime.isZero,
        )
        val secondCountry = Robolectric.buildService(CountryCodeTestService::class.java).create()
        assertTrue(
            "New CountryCodeTestService instance must cancel pending kill runnable",
            mainLooper.nextScheduledTaskTime.isZero,
        )
        mainLooper.idleFor(Duration.ofMillis(600))
        // Clear MikuDiagnostics.impl before destroying secondCountry so activeInstances returns to 0 with no kill timer.
        MikuDiagnostics.impl = null
        secondCountry.destroy()
        assertTrue(mainLooper.nextScheduledTaskTime.isZero)
    }

    @Test
    fun j02CountryCodeTestServiceStopsForegroundAndSelfOnNullMessage() {
        // 1. Null message path.
        val nullController = Robolectric.buildService(CountryCodeTestService::class.java).create()
        try {
            val nullService = nullController.get()
            nullService.onStartCommand(null, 0, 1)
            // stopForeground(STOP_FOREGROUND_REMOVE) clears lastForegroundNotification in ShadowService
            // but leaves lastForegroundNotificationId set, proving startForeground ran first.
            assertEquals(
                "startForeground must run before stopForeground",
                NotificationChannelType.COUNTRY_CODE_TEST.notificationId,
                shadowOf(nullService).lastForegroundNotificationId,
            )
            assertTrue(shadowOf(nullService).isForegroundStopped)
            assertTrue(shadowOf(nullService).isStoppedBySelf)
        } finally {
            nullController.destroy()
        }

        // 2. MSG_COUNTRY_CODE_CANCEL path emits finish broadcast and stops cleanly.
        shadowOf(context).clearBroadcastIntents()
        val cancelController = Robolectric.buildService(CountryCodeTestService::class.java).create()
        try {
            val cancelService = cancelController.get()
            cancelService.onStartCommand(
                Intent(context, CountryCodeTestService::class.java).putExtra(
                    "content",
                    CountryCodeTestMessage(AppConfig.MSG_COUNTRY_CODE_CANCEL, requestId = "cc-cancel-1"),
                ),
                0,
                2,
            )
            assertEquals(
                NotificationChannelType.COUNTRY_CODE_TEST.notificationId,
                shadowOf(cancelService).lastForegroundNotificationId,
            )
            assertTrue(shadowOf(cancelService).isForegroundStopped)
            assertTrue(shadowOf(cancelService).isStoppedBySelf)
            assertTrue(
                "Cancel must emit MSG_COUNTRY_CODE_FINISH for requestId",
                shadowOf(context).broadcastIntents.any {
                    it.getIntExtra("key", -1) == AppConfig.MSG_COUNTRY_CODE_FINISH &&
                        it.getStringExtra(MessageUtil.EXTRA_REQUEST_ID) == "cc-cancel-1"
                },
            )
        } finally {
            cancelController.destroy()
        }

        // 3. Unknown key path stops foreground & self without emitting finish.
        shadowOf(context).clearBroadcastIntents()
        val unknownController = Robolectric.buildService(CountryCodeTestService::class.java).create()
        try {
            val unknownService = unknownController.get()
            unknownService.onStartCommand(
                Intent(context, CountryCodeTestService::class.java).putExtra(
                    "content",
                    CountryCodeTestMessage(9999, requestId = "cc-unknown-1"),
                ),
                0,
                3,
            )
            assertEquals(
                NotificationChannelType.COUNTRY_CODE_TEST.notificationId,
                shadowOf(unknownService).lastForegroundNotificationId,
            )
            assertTrue(shadowOf(unknownService).isForegroundStopped)
            assertTrue(shadowOf(unknownService).isStoppedBySelf)
            assertFalse(
                "Unknown key must not emit MSG_COUNTRY_CODE_FINISH",
                shadowOf(context).broadcastIntents.any {
                    it.getIntExtra("key", -1) == AppConfig.MSG_COUNTRY_CODE_FINISH &&
                        it.getStringExtra(MessageUtil.EXTRA_REQUEST_ID) == "cc-unknown-1"
                },
            )
        } finally {
            unknownController.destroy()
        }
    }

    @Test
    fun j08VpnRequestActivityResetsConnectingStatusOnDestroyWithoutConsent() {
        Round4ShadowVpnService.prepareResult = Intent("android.net.VpnService.CONFIRM")

        // Positive case: destroyed without consent resets CONNECTING -> DISCONNECTED.
        ConnectionStatus.update(context, ConnectionStatus.Phase.CONNECTING)
        Robolectric.buildActivity(VpnRequestActivity::class.java).create().destroy()
        assertEquals(ConnectionStatus.Phase.DISCONNECTED, ConnectionStatus.phase.value)

        // Negative case 1: isChangingConfigurations == true does NOT reset CONNECTING.
        ConnectionStatus.update(context, ConnectionStatus.Phase.CONNECTING)
        val changingController = Robolectric.buildActivity(VpnRequestActivity::class.java).create()
        Activity::class.java.getDeclaredField("mChangingConfigurations")
            .apply { isAccessible = true }
            .setBoolean(changingController.get(), true)
        changingController.destroy()
        assertEquals(ConnectionStatus.Phase.CONNECTING, ConnectionStatus.phase.value)

        // Negative case 2: consentHandled == true does NOT reset CONNECTING.
        ConnectionStatus.update(context, ConnectionStatus.Phase.CONNECTING)
        val handledController = Robolectric.buildActivity(VpnRequestActivity::class.java).create()
        VpnRequestActivity::class.java.getDeclaredField("consentHandled")
            .apply { isAccessible = true }
            .setBoolean(handledController.get(), true)
        handledController.destroy()
        assertEquals(ConnectionStatus.Phase.CONNECTING, ConnectionStatus.phase.value)

        // Negative case 3: MikuVpnService.running == true does NOT reset CONNECTING.
        ConnectionStatus.update(context, ConnectionStatus.Phase.CONNECTING)
        setVpnServiceFlag("running", true)
        try {
            Robolectric.buildActivity(VpnRequestActivity::class.java).create().destroy()
            assertEquals(ConnectionStatus.Phase.CONNECTING, ConnectionStatus.phase.value)
        } finally {
            setVpnServiceFlag("running", false)
        }
    }

    private fun collectTexts(root: View?): List<String> {
        root ?: return emptyList()
        val out = mutableListOf<String>()
        fun walk(v: View) {
            if (v is TextView && !v.text.isNullOrBlank()) out += v.text.toString()
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(root)
        return out
    }

    private fun latestSnackbarMessage(activity: Activity): String? {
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
}
