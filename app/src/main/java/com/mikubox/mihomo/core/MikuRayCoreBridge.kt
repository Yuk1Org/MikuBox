package com.mikubox.mihomo.core

import com.miku.ray.MikuCoreBridge
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.mikubox.mihomo.profile.MihomoTrafficStore
import com.mikubox.mihomo.profile.MihomoSubscriptionUpdater
import com.mikubox.mihomo.service.VpnController
import org.json.JSONArray

/**
 * MikuBox's side of the bridge the vendored MikuRay layer talks to.
 *
 * The vendored screens call `CoreServiceManager`/`CoreNativeManager`, which now
 * route here through [MikuCoreBridge]; this is where those calls meet the mihomo
 * core and the app's own VPN service. It is installed once from `MikuApp`.
 */
object MikuRayCoreBridge : MikuCoreBridge.Impl {
    override fun connectionElapsedMillis(): Long = com.mikubox.mihomo.service.ConnectionStatus.elapsedMillis()

    override fun connectionRevision(): Long = com.mikubox.mihomo.service.ConnectionStatus.revision

    private val routingRevision = java.util.concurrent.atomic.AtomicLong()

    override fun routingRevision(): Long = routingRevision.get()

    internal fun invalidateRoutingRevision(): Long = routingRevision.incrementAndGet()

    override fun isRunning(): Boolean = VpnController.isRunning

    override fun isConnecting(): Boolean = com.mikubox.mihomo.service.MikuVpnService.starting

    /**
     * Starts the tunnel. The Xray config MikuRay would pass is not used: MikuBox
     * starts the core from the profile the user selected, and the Android VPN
     * consent/foreground-service flow belongs to MikuBox's own service — running
     * it from here would be a second tunnel.
     */
    override fun start(config: String): Boolean {
        val context = MikuRayBridgeContext.application ?: return false
        // The selection made on MikuRay's list is a MikuBox profile id (see
        // MikuRayProfileSync), so the profile the user tapped is the one that
        // gets connected. The id can also arrive from an exported automation
        // entry point, so it is checked against this app's own store instead of
        // being trusted: an unknown id used to throw after the mirror had
        // already been pointed at it.
        val requested = MikuRayProfileSync.selectedProfileId()
        if (requested != null) {
            try {
                MihomoProfileStore.select(context, requested)
            } catch (_: IllegalArgumentException) {
                com.miku.ray.util.LogUtil.w(message = "Refusing to select unknown profile id=$requested")
                MihomoProfileStore.selected(context)?.let { com.miku.ray.handler.MmkvManager.setSelectServer(it.id) }
                return false
            }
        }
        VpnController.connect(context, source = "ui")
        return true // Request accepted; the service broadcasts the eventual result.
    }

    override fun stop(): Boolean {
        val context = MikuRayBridgeContext.application ?: return false
        VpnController.disconnect(context)
        return true
    }

    override fun restart(): Boolean {
        val context = MikuRayBridgeContext.application ?: return false
        // Fully disconnected: nothing to reload, and the next start re-reads the
        // settings anyway. CONNECTING is accepted — VpnController queues the
        // reload and the service replays it once the tunnel is up, so the
        // routing screen's "apply now" behaves like the settings pages'.
        if (!VpnController.isRunning && !com.mikubox.mihomo.service.MikuVpnService.starting) return false
        // Reloading re-reads the selected profile, so the row the user picked on
        // MikuRay's list has to reach MikuBox's store first — without this the
        // tunnel restarts from the previous configuration and the switch looks
        // like it never happened.
        MikuRayProfileSync.selectedProfileId()?.let { guid ->
            try {
                MihomoProfileStore.select(context, guid)
            } catch (_: IllegalArgumentException) {
                com.miku.ray.util.LogUtil.w(message = "Refusing to select unknown profile id=$guid")
                MihomoProfileStore.selected(context)?.let { com.miku.ray.handler.MmkvManager.setSelectServer(it.id) }
                return false
            }
        }
        VpnController.restart(context)
        return true
    }

    override fun version(): String = runCatching { MihomoCore.version() }.getOrDefault("")

    /**
     * MikuRay measures a delay from a *server config*; the mihomo core measures
     * one from a proxy name, and a profile here is a whole configuration rather
     * than one server. So an arbitrary config cannot be measured without
     * connecting it, and this reports an unavailable measurement (-1). The UI disables
     * batch probes of whole configurations.
     */
    override fun measureDelay(config: String, testUrl: String): Long = -1L

    private val delayClient = okhttp3.OkHttpClient()

    /**
     * The delay of the node the tunnel is carrying traffic through — the reading
     * that means something while the core is running, and what the rows and the
     * connect bar show.
     */
    override fun currentNodeDelay(testUrl: String): Long {
        if (!VpnController.isRunning) return -1L
        val port = com.miku.ray.handler.SettingsManager.getHttpPort()
        if (port <= 0) return -1L
        val credentials = MikuRayBridgeContext.application?.let { CoreOverrides.proxyCredentials(it) }
            ?.takeIf { (user, pass) -> user.isNotEmpty() || pass.isNotEmpty() }
        return runCatching {
            // The mixed inbound applies the real routing rules. Picking the first
            // group (usually GLOBAL/DIRECT) can report success while PROXY is broken.
            val builder = delayClient.newBuilder()
                .connectTimeout(5_000, java.util.concurrent.TimeUnit.MILLISECONDS)
                .readTimeout(5_000, java.util.concurrent.TimeUnit.MILLISECONDS)
                .callTimeout(5_000, java.util.concurrent.TimeUnit.MILLISECONDS)
                .proxy(java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress("127.0.0.1", port)))
            val requestBuilder = okhttp3.Request.Builder()
                .url(testUrl)
                .get()
                .header("Connection", "close")
            if (credentials != null) {
                val basic = okhttp3.Credentials.basic(credentials.first, credentials.second, Charsets.UTF_8)
                // Only send preemptive Proxy-Authorization on plain http://; on https://
                // OkHttp forwards request headers inside the TLS tunnel to the origin.
                if (testUrl.trimStart().startsWith("http://", ignoreCase = true)) {
                    requestBuilder.header("Proxy-Authorization", basic)
                }
                builder.proxyAuthenticator { _, response ->
                    if (response.request.header("Proxy-Authorization") != null) {
                        null
                    } else {
                        response.request.newBuilder()
                            .header("Proxy-Authorization", basic)
                            .build()
                    }
                }
            }
            val call = builder.build().newCall(requestBuilder.build())
            val latch = java.util.concurrent.CountDownLatch(1)
            val result = java.util.concurrent.atomic.AtomicLong(-1L)
            val start = android.os.SystemClock.elapsedRealtime()
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                    latch.countDown()
                }

                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    try {
                        response.use { res ->
                            if (res.code in 200..399) {
                                result.set((android.os.SystemClock.elapsedRealtime() - start).coerceAtLeast(1L))
                            }
                        }
                    } finally {
                        latch.countDown()
                    }
                }
            })
            try {
                if (!latch.await(5_500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    call.cancel()
                    return -1L
                }
            } catch (_: InterruptedException) {
                call.cancel()
                Thread.currentThread().interrupt()
                return -1L
            }
            result.get()
        }.getOrDefault(-1L)
    }

    /**
     * Traffic delta payload for leaf proxies and built-in outbounds only.
     * The core's chain sampler folds each connection into every group along the
     * chain as well as the leaf node; dropping group entries keeps MikuRay's
     * traffic loop from multiplying totals and speeds by chain depth.
     */
    override fun outboundTrafficStats(): String =
        filterLeafTrafficStats(trafficDeltaProvider(), trafficGroupNames())

    override fun resetProfileTraffic(profileIds: List<String>) {
        val context = MikuRayBridgeContext.application ?: return
        profileIds.distinct().forEach { MihomoTrafficStore.reset(context, it) }
    }

    @Volatile
    private var cachedGroupNames: Set<String>? = null

    internal var trafficDeltaProvider: () -> String = { MihomoTrafficDelta.take() }
    internal var proxiesProvider: () -> Map<String, MihomoCore.Proxy> = { MihomoCore.proxies() }
    internal var groupOrderProvider: () -> List<String> = { MihomoCore.groupOrder() }

    internal fun invalidateTrafficGroupCache() {
        cachedGroupNames = null
    }

    internal fun trafficGroupNames(): Set<String> {
        cachedGroupNames?.let { return it }
        val proxies = runCatching { proxiesProvider() }.getOrDefault(emptyMap())
        val groupOrder = runCatching { groupOrderProvider() }.getOrDefault(emptyList())
        val resolved = resolveTrafficGroupNames(proxies, groupOrder)
        if (proxies.isNotEmpty()) {
            cachedGroupNames = resolved
        }
        return resolved
    }
}

private val TRAFFIC_GROUP_TYPES = setOf("selector", "urltest", "fallback", "loadbalance", "relay")

internal fun resolveTrafficGroupNames(
    proxies: Map<String, MihomoCore.Proxy>,
    groupOrder: List<String>,
): Set<String> = buildSet {
    add(MihomoCore.GLOBAL_GROUP)
    addAll(groupOrder)
    proxies.values.forEach { proxy ->
        if (proxy.isGroup || proxy.type.lowercase() in TRAFFIC_GROUP_TYPES) {
            add(proxy.name)
        }
    }
}

internal fun filterLeafTrafficStats(rawStats: String, groupNames: Set<String>): String {
    if (rawStats.isBlank() || groupNames.isEmpty()) return rawStats
    val trimmed = rawStats.trimStart()
    if (trimmed.startsWith("[")) {
        val parsed = runCatching { JSONArray(trimmed) }.getOrNull()
        if (parsed != null) {
            val filtered = JSONArray()
            for (index in 0 until parsed.length()) {
                val entry = parsed.optJSONObject(index) ?: continue
                if (entry.isNull("tag") || entry.isNull("direction")) continue
                if (entry.optString("tag") !in groupNames) filtered.put(entry)
            }
            return if (filtered.length() == 0) "" else filtered.toString()
        }
    }
    return buildString {
        rawStats.lineSequence()
            .filter { it.isNotBlank() }
            .forEach { line ->
                val lastComma = line.lastIndexOf(',')
                val secondLastComma = if (lastComma > 0) line.lastIndexOf(',', lastComma - 1) else -1
                val tag = if (secondLastComma > 0) line.substring(0, secondLastComma).trim() else line.substringBefore(',').trim()
                if (tag !in groupNames) appendLine(line)
            }
    }
}

/** The application instance the bridge needs to reach the service. */
object MikuRayBridgeContext {
    @Volatile
    var application: android.content.Context? = null
        private set

    fun attach(context: android.content.Context) {
        application = context.applicationContext
    }
}

/**
 * The subscription table the vendored subscription screens read and write,
 * backed by MikuBox's own profile store.
 *
 * This is what makes those screens honest: the row a user adds there is the
 * profile the tunnel uses, with the same URL, schedule and proxy flag — not a
 * copy in a second store that nothing connects with.
 */
object MikuRaySubscriptions : com.miku.ray.MikuSubscriptions.Impl {

    private val store: MihomoProfileStore get() = MihomoProfileStore

    override fun list(): List<com.miku.ray.MikuSubscriptions.Subscription> {
        val context = MikuRayBridgeContext.application ?: return emptyList()
        return store.profiles(context)
            .filter { it.isSubscription }
            .map { profile ->
                com.miku.ray.MikuSubscriptions.Subscription(
                    id = profile.id,
                    name = profile.name,
                    url = profile.subscriptionUrl.orEmpty(),
                    autoUpdate = profile.updateIntervalMinutes > 0,
                    intervalMinutes = profile.updateIntervalMinutes,
                    throughProxy = profile.updateThroughProxy,
                    updateWhenConnectedOnly = profile.updateWhenConnectedOnly,
                    lastUpdatedMillis = profile.updatedAtMillis,
                )
            }
    }

    override fun upsert(
        id: String?,
        name: String,
        url: String,
        autoUpdate: Boolean,
        intervalMinutes: Long,
        throughProxy: Boolean,
        updateWhenConnectedOnly: Boolean,
    ): String? {
        val context = MikuRayBridgeContext.application ?: return null
        // "Auto update off" is stored as no interval: the scheduler keys off it.
        val minutes = if (autoUpdate) intervalMinutes.coerceAtLeast(15) else 0L
        val existing = id?.let { wanted -> store.profiles(context).firstOrNull { it.id == wanted } }
        val saved = if (existing == null) {
            runCatching {
                store.createSubscription(
                    context = context,
                    name = name,
                    url = url,
                    intervalMinutes = minutes,
                    updateWhenConnectedOnly = updateWhenConnectedOnly,
                    updateThroughProxy = throughProxy,
                ).id
            }.getOrNull()
        } else {
            store.update(
                context,
                existing.copy(
                    name = name.ifBlank { existing.name },
                    subscriptionUrl = url,
                    // A changed source still needs a first fetch, including after
                    // failure/retry; retain the old config until replacement succeeds.
                    updatedAtMillis = if (existing.subscriptionUrl == url) existing.updatedAtMillis else 0L,
                    updateIntervalMinutes = minutes,
                    updateThroughProxy = throughProxy,
                    updateWhenConnectedOnly = updateWhenConnectedOnly,
                ),
            )
            MihomoSubscriptionUpdater.reconfigure(context)
            existing.id
        }
        MikuRayProfiles.sync()
        return saved
    }

    override fun remove(id: String) {
        val context = MikuRayBridgeContext.application ?: return
        store.remove(context, id)
        MihomoSubscriptionUpdater.reconfigure(context)
        MikuRayProfiles.sync()
    }

    override fun refresh(id: String): Boolean {
        val context = MikuRayBridgeContext.application ?: return false
        val profile = store.profiles(context).firstOrNull { it.id == id } ?: return false
        return runCatching { MihomoSubscriptionUpdater.update(context, profile); MikuRayProfiles.sync() }.isSuccess
    }
}
