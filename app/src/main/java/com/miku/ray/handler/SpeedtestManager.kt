package com.miku.ray.handler

import com.miku.ray.AppConfig
import com.miku.ray.core.endpointHost
import com.miku.ray.dto.IPAPIInfo
import com.miku.ray.dto.UrlContentRequest
import com.miku.ray.util.HttpUtil
import com.miku.ray.util.JsonUtil
import com.miku.ray.util.LogUtil
import com.miku.ray.util.ProxyAuthenticator
import com.miku.ray.util.Utils
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

object SpeedtestManager {

    /**
     * The interpreted line of the last failed probe round, null after any
     * success. Callers that surface probe health (the notification, the
     * connection card) quote it instead of re-deriving why the exit is
     * unreadable.
     */
    @Volatile
    var lastFailureDetail: String? = null
        private set

    fun socketConnectTime(url: String, port: Int, timeoutMs: Int = 1500): Long {
        var socket: Socket? = null
        val start = System.currentTimeMillis()

        try {
            socket = Socket()
            socket.connect(InetSocketAddress(url, port), timeoutMs)

            return System.currentTimeMillis() - start
        } catch (e: UnknownHostException) {
            LogUtil.e(AppConfig.TAG, "Unknown host: $url", e)
        } catch (e: IOException) {
            LogUtil.e(AppConfig.TAG, "socketConnectTime IOException: ${e.message}")
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to establish socket connection to $url:$port", e)
        } finally {
            socket?.let { s ->
                try {
                    if (!s.isClosed) {
                        s.close()
                    }
                } catch (closeEx: IOException) {
                }
            }
        }
        return -1
    }

    fun getCountryCodeThroughProxy(httpPort: Int, timeoutMs: Int = 3500): String? {
        if (httpPort <= 0) return null

        val configuredUrl = MmkvManager.decodeSettingsString(AppConfig.PREF_IP_API_URL)
        .takeIf { !it.isNullOrBlank() } ?: AppConfig.IP_API_URL
        val url = configuredUrl.replace("{ip}", "", ignoreCase = true)
        val content = HttpUtil.getUrlContent(
            UrlContentRequest(
                url = url,
                timeout = timeoutMs,
                httpPort = httpPort
            )
        ) ?: return null
        val ipInfo = JsonUtil.fromJsonSafe(content, IPAPIInfo::class.java) ?: return null

        return countryCode(ipInfo)
    }

    fun countryCode(info: IPAPIInfo): String? = listOf(
        info.country_code, info.countryCode, info.location?.country_code, info.country,
    ).asSequence().filterNotNull().map { it.trim().uppercase(java.util.Locale.ROOT) }
        .firstOrNull { it.matches(Regex("[A-Z]{2}")) }

    /**
     * The address this device exits with. Through the core's own inbound by
     * default, so what comes back is what a browser behind the tunnel would
     * see; with [direct] the probe goes out on the device's own connection,
     * which is how the home screen keeps the readout alive while the tunnel
     * is down. A temporary API outage must not erase a valid IP: independent
     * endpoints race in parallel so one slow endpoint cannot hold back the
     * answer.
     */
    suspend fun getRemoteIPInfo(direct: Boolean = false): String? =
        (getRemoteIPInfoOutcome(direct) as? ExitIpSnapshot.Outcome.Value)?.text

    suspend fun getRemoteIPInfoOutcome(direct: Boolean = false): ExitIpSnapshot.Outcome =
        if (direct) {
            fetchRemoteIPInfo(direct = true, startedWhileRunning = false)
                ?.let { ExitIpSnapshot.Outcome.Value(it) }
                ?: ExitIpSnapshot.Outcome.Failed
        } else {
            val startedWhileRunning = com.miku.ray.MikuCoreBridge.isRunning()
            ExitIpSnapshot.getOutcome {
                if (startedWhileRunning && !com.miku.ray.MikuCoreBridge.isRunning()) {
                    null
                } else {
                    fetchRemoteIPInfo(direct = false, startedWhileRunning = startedWhileRunning)
                }
            }
        }

    private suspend fun fetchRemoteIPInfo(direct: Boolean, startedWhileRunning: Boolean): String? {
        if (!direct && startedWhileRunning && !com.miku.ray.MikuCoreBridge.isRunning()) {
            return null
        }
        val url = MmkvManager.decodeSettingsString(AppConfig.PREF_IP_API_URL)
        .takeIf { !it.isNullOrBlank() } ?: AppConfig.IP_API_URL

        val proxyUsername: String?
        val proxyPassword: String?
        val httpPort: Int
        if (direct) {
            proxyUsername = null
            proxyPassword = null
            httpPort = 0
        } else {
            proxyUsername = SettingsManager.getSocksUsername()
            proxyPassword = SettingsManager.getSocksPassword()
            httpPort = SettingsManager.getHttpPort()
            if (httpPort == 0) return null
        }
        val urls = listOf(url.replace("{ip}", "", ignoreCase = true),
            "https://api.ipify.org?format=json", "https://api.ip.sb/geoip").distinct()

        val showIsp = MmkvManager.decodeSettingsBool(AppConfig.PREF_SHOW_ISP_INFO, true)
        val round = raceExitIpProbeResults(
            urls = urls,
            windowMs = PROBE_WINDOW_MS,
            geoGraceMs = GEO_GRACE_WINDOW_MS,
            hasGeoInfo = { info -> countryCode(info) != null || (showIsp && extractIsp(info) != null) },
            fetch = { endpoint ->
                if (!direct && startedWhileRunning && !com.miku.ray.MikuCoreBridge.isRunning()) {
                    ProbeFetchResult(body = null, failureReason = "tunnel stopped")
                } else {
                    fetchProbeResult(
                        url = endpoint,
                        timeoutMs = PROBE_TIMEOUT_MS,
                        httpPort = httpPort,
                        proxyUsername = proxyUsername,
                        proxyPassword = proxyPassword,
                    )
                }
            },
        )
        val found = round.winner
        if (found == null) {
            if (!direct && startedWhileRunning && !com.miku.ray.MikuCoreBridge.isRunning()) {
                return null
            }
            val line = probeRoundFailureLine(
                direct, httpPort,
                com.miku.ray.MikuCoreBridge.isRunning(), com.miku.ray.MikuCoreBridge.isConnecting(),
                round.outcomes,
            )
            LogUtil.w(message = line)
            if (!direct) {
                lastFailureDetail = line
            }
            return null
        }
        if (!direct) {
            lastFailureDetail = null
        }
        val (ipInfo, ip) = found

        val country = countryCode(ipInfo)
        val isp = if (showIsp) extractIsp(ipInfo) else null

        val flag = Utils.countryCodeToFlag(country)
        val flagPrefix = if (flag.isNotEmpty()) "$flag " else ""
        val ispSuffix = if (!isp.isNullOrBlank()) " · $isp" else ""
        return if (country.isNullOrBlank()) "$ip$ispSuffix" else "${flagPrefix}($country) $ip$ispSuffix"
    }

    private fun extractIsp(ipInfo: IPAPIInfo): String? = listOf(
        ipInfo.isp,
        ipInfo.organization,
        ipInfo.org,
        ipInfo.asn_organization,
        ipInfo.asOrg,
        ipInfo.asname,
    ).firstOrNull { !it.isNullOrBlank() }

    @Volatile
    @androidx.annotation.VisibleForTesting
    var probeClient: OkHttpClient = OkHttpClient()

    @androidx.annotation.VisibleForTesting
    suspend fun fetchProbeContent(
        url: String,
        timeoutMs: Int,
        httpPort: Int,
        proxyUsername: String?,
        proxyPassword: String?,
    ): String? = fetchProbeResult(url, timeoutMs, httpPort, proxyUsername, proxyPassword, probeClient).body

    @androidx.annotation.VisibleForTesting
    suspend fun fetchProbeContent(
        url: String,
        timeoutMs: Int,
        httpPort: Int,
        proxyUsername: String?,
        proxyPassword: String?,
        clientBase: OkHttpClient,
    ): String? = fetchProbeResult(url, timeoutMs, httpPort, proxyUsername, proxyPassword, clientBase).body

    @androidx.annotation.VisibleForTesting
    suspend fun fetchProbeResult(
        url: String,
        timeoutMs: Int,
        httpPort: Int,
        proxyUsername: String?,
        proxyPassword: String?,
        clientBase: OkHttpClient = probeClient,
    ): ProbeFetchResult {
        val builder = clientBase.newBuilder()
            .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
        val requestBuilder = Request.Builder()
            .url(url)
            .get()
            .header("Connection", "close")
        val hasCreds = httpPort != 0 &&
            proxyUsername != null &&
            proxyPassword != null &&
            (proxyUsername.isNotEmpty() || proxyPassword.isNotEmpty())
        var basicAuth: String? = null
        if (httpPort != 0) {
            builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(AppConfig.LOOPBACK, httpPort)))
            if (hasCreds) {
                basicAuth = Credentials.basic(proxyUsername!!, proxyPassword!!, Charsets.UTF_8)
                builder.proxyAuthenticator(ProxyAuthenticator.basic(basicAuth))
            }
        } else {
            // Isolate direct probes from any stale system ProxySelector (e.g.
            // VPN appendHttpProxy still pointing at 127.0.0.1:<port> right
            // after teardown).
            builder.proxy(Proxy.NO_PROXY)
        }
        builder.addNetworkInterceptor(ProxyAuthenticator.httpOnlyPreemptiveInterceptor(basicAuth))
        val call = builder.build().newCall(requestBuilder.build())
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        LogUtil.w(message = "Failed to get URL content: $url (${e.javaClass.simpleName}: ${e.message})")
                        cont.resume(ProbeFetchResult(body = null, failureReason = describeProbeFailure(e)))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use { res ->
                            if (!res.isSuccessful) {
                                LogUtil.w(AppConfig.TAG, "Failed to get URL content, code=${res.code}")
                                ProbeFetchResult(body = null, failureReason = "HTTP ${res.code}")
                            } else {
                                val body = HttpUtil.readBodyUtf8Bounded(res.body, PROBE_MAX_BYTES)
                                if (body == null) {
                                    ProbeFetchResult(body = null, failureReason = "no content")
                                } else {
                                    ProbeFetchResult(body = body)
                                }
                            }
                        }
                    } catch (e: IOException) {
                        if (cont.isActive) {
                            LogUtil.w(message = "Failed to get URL content: $url (${e.javaClass.simpleName}: ${e.message})")
                        }
                        ProbeFetchResult(body = null, failureReason = describeProbeFailure(e))
                    }
                    if (cont.isActive) cont.resume(result)
                }
            })
        }
    }

    /** Per-endpoint budget; a proxy-chained TLS round trip needs more than a direct one. */
    private const val PROBE_TIMEOUT_MS = 4_500

    /** Whole-race budget: the window [PROBE_TIMEOUT_MS] plus hand-off slack. */
    private const val PROBE_WINDOW_MS = 5_000L

    /** IP-info responses are a few KiB; bound reads so oversized replies cannot OOM. */
    private const val PROBE_MAX_BYTES = 2L * 1024L * 1024L

    /** Short grace wait so a bare-IP reply (e.g. ipify) does not drop geoip metadata arriving right after it. */
    private const val GEO_GRACE_WINDOW_MS = 600L
}

data class ProbeFetchResult(
    val body: String?,
    val failureReason: String? = null,
)

internal fun describeProbeFailure(e: Throwable): String = when {
    e is SocketTimeoutException -> "timeout"
    e is InterruptedIOException && e.message?.contains("timeout", ignoreCase = true) == true -> "timeout"
    e is ConnectException -> "ConnectException"
    else -> e.javaClass.simpleName
}

data class ExitIpProbeRoundResult(
    val winner: Pair<IPAPIInfo, String>?,
    val outcomes: List<Pair<String, String?>>,
)

/**
 * Races exit-IP endpoints on a detached IO scope so hung non-cancellable work
 * cannot hold the caller past [windowMs]. A response satisfying [hasGeoInfo]
 * wins immediately; a bare IP waits up to [geoGraceMs] (capped by the
 * remaining [windowMs]) for a geoip answer before falling back. Public and
 * top level (the vendored layer is its own module) so the race semantics are
 * unit-testable without live HTTPS endpoints.
 */
suspend fun raceExitIpProbes(
    urls: List<String>,
    windowMs: Long,
    geoGraceMs: Long,
    hasGeoInfo: (IPAPIInfo) -> Boolean,
    fetch: suspend (String) -> String?,
): ExitIpProbeRoundResult = raceExitIpProbeResults(
    urls = urls,
    windowMs = windowMs,
    geoGraceMs = geoGraceMs,
    hasGeoInfo = hasGeoInfo,
    fetch = { endpoint ->
        val body = fetch(endpoint)
        ProbeFetchResult(body = body, failureReason = if (body == null) "no content" else null)
    },
)

/**
 * Richer counterpart to [raceExitIpProbes] that carries per-endpoint failure
 * causes from [ProbeFetchResult] so [probeRoundFailureLine] logs the real
 * transport/HTTP error instead of collapsing failures to `"no content"`.
 */
suspend fun raceExitIpProbeResults(
    urls: List<String>,
    windowMs: Long,
    geoGraceMs: Long,
    hasGeoInfo: (IPAPIInfo) -> Boolean,
    fetch: suspend (String) -> ProbeFetchResult,
): ExitIpProbeRoundResult {
    if (urls.isEmpty()) return ExitIpProbeRoundResult(null, emptyList())
    val startedNanos = System.nanoTime()
    val geoWinner = CompletableDeferred<Pair<IPAPIInfo, String>>()
    val bareWinner = CompletableDeferred<Pair<IPAPIInfo, String>>()
    val allDone = CompletableDeferred<Unit>()
    val firstGeo = AtomicReference<Pair<IPAPIInfo, String>?>(null)
    val firstBare = AtomicReference<Pair<IPAPIInfo, String>?>(null)
    val remaining = AtomicInteger(urls.size)
    val outcomes = Collections.synchronizedList(mutableListOf<Pair<String, String?>>())
    val recorded = Array(urls.size) { AtomicReference<Pair<String, String?>?>(null) }
    val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val jobs = urls.mapIndexed { index, endpoint ->
        probeScope.launch {
            val host = endpointHost(endpoint)
            val reason: String? = try {
                val result = fetch(endpoint)
                val content = result.body
                if (content == null) {
                    result.failureReason?.takeIf { it.isNotBlank() } ?: "no content"
                } else {
                    val info = JsonUtil.fromJsonSafe(content, IPAPIInfo::class.java)
                    val candidateIp = info?.let {
                        listOf(it.ip, it.clientIp, it.ip_addr, it.query)
                            .firstOrNull { ip -> !ip.isNullOrBlank() && Utils.isPureIpAddress(ip) }
                    }
                    when {
                        info == null -> "unparseable answer"
                        candidateIp == null -> "no address in the answer"
                        hasGeoInfo(info) -> {
                            firstGeo.compareAndSet(null, info to candidateIp)
                            geoWinner.complete(info to candidateIp)
                            null
                        }

                        else -> {
                            firstBare.compareAndSet(null, info to candidateIp)
                            bareWinner.complete(info to candidateIp)
                            null
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                describeProbeFailure(e)
            }
            val entry = host to reason
            recorded[index].set(entry)
            outcomes.add(entry)
            if (remaining.decrementAndGet() == 0) {
                allDone.complete(Unit)
            }
        }
    }
    val chosen = try {
        val firstEvent = withTimeoutOrNull(windowMs) {
            select<Pair<IPAPIInfo, String>?> {
                geoWinner.onAwait { it }
                bareWinner.onAwait { null }
                allDone.onAwait { null }
            }
        }
        when {
            firstEvent != null -> firstEvent
            firstGeo.get() != null -> firstGeo.get()
            firstBare.get() != null && !allDone.isCompleted -> {
                val elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L
                val graceMs = minOf(geoGraceMs, (windowMs - elapsedMs).coerceAtLeast(0L))
                val geoResult = if (graceMs > 0L) {
                    withTimeoutOrNull(graceMs) {
                        select<Pair<IPAPIInfo, String>?> {
                            geoWinner.onAwait { it }
                            allDone.onAwait { null }
                        }
                    }
                } else {
                    null
                }
                geoResult ?: firstGeo.get() ?: firstBare.get()
            }

            else -> firstGeo.get() ?: firstBare.get()
        }
    } finally {
        jobs.forEach { it.cancel() }
        probeScope.cancel()
    }
    val finalOutcomes = outcomes.toMutableList()
    if (chosen == null) {
        urls.forEachIndexed { index, endpoint ->
            if (recorded[index].get() == null) {
                finalOutcomes.add(endpointHost(endpoint) to "timeout")
            }
        }
    }
    return ExitIpProbeRoundResult(chosen, finalOutcomes)
}

/**
 * The one line a failed probe round logs: which path the requests took, what
 * the tunnel was doing at that moment, and how each endpoint failed. Those
 * three together are what a bare "probe failed" warning conflates — a dead
 * exit (tunnel=running, timeouts through the inbound), a core that no longer
 * accepts probes (tunnel=running, connect refused on its own inbound), and a
 * device with no usable network (path=device network, tunnel=down). Public and
 * top level (the vendored layer is its own module) so the wording is
 * unit-testable without a running core.
 */
fun probeRoundFailureLine(
    direct: Boolean,
    httpPort: Int,
    tunnelRunning: Boolean,
    tunnelConnecting: Boolean,
    outcomes: List<Pair<String, String?>>,
): String {
    val path = if (direct) "device network" else "core inbound 127.0.0.1:$httpPort"
    val tunnel = when {
        tunnelRunning -> "running"
        tunnelConnecting -> "connecting"
        else -> "down"
    }
    val detail = outcomes.joinToString("; ") { (host, reason) -> "$host=${reason ?: "ok"}" }
    return "exit-IP probe failed (path=$path, tunnel=$tunnel): $detail"
}
