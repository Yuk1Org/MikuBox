package com.miku.ray.core

import android.app.Activity
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.ParcelFileDescriptor
import androidx.core.content.ContextCompat
import com.miku.ray.AppConfig
import com.miku.ray.MikuCoreBridge
import com.miku.ray.R
import com.miku.ray.contracts.ServiceControl
import com.miku.ray.dto.OutboundTrafficStat
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.SettingsManager
import com.miku.ray.handler.SpeedtestManager
import com.miku.ray.util.LogUtil
import com.miku.ray.util.MessageUtil
import com.miku.ray.util.Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray

/**
 * The service-side core loop, on mihomo.
 *
 * MikuRay's version drove the Xray core: it built a config from the selected
 * server, handed that and the TUN descriptor to the GoMobile controller, and
 * owned the service lifecycle around it. MikuBox's core is mihomo and its tunnel
 * is owned by MikuBox's own VPN service, so this object keeps the same surface —
 * the home screen, the notification, the tile and the widgets all call it — and
 * routes the operations to that service through [MikuCoreBridge].
 *
 * Two of the differences are behaviour rather than implementation detail, and are
 * worth stating: `startCoreLoop` starts whatever MikuBox has selected (the Xray
 * config string MikuRay would build has no meaning for this core), and
 * `getRunningServerName` reports MikuRay's own selected server, which stays empty
 * while the app is driven by MikuBox's profile list.
 */
object CoreServiceManager {

    @Volatile
    var serviceControl: ServiceControl? = null
        set(value) {
            field = value
            value?.let { LogUtil.i(AppConfig.TAG, "service control attached: ${it.javaClass.simpleName}") }
        }

    private val starting = AtomicBoolean(false)

    fun clearServiceControl(instance: ServiceControl) {
        if (serviceControl === instance) serviceControl = null
    }

    fun isRunning(): Boolean = MikuCoreBridge.isRunning()

    fun getRunningServerName(): String {
        val guid = MmkvManager.getSelectServer().orEmpty()
        return MmkvManager.decodeServerConfig(guid)?.remarks.orEmpty()
    }

    /**
     * Starts the tunnel. The descriptor is ignored: MikuBox's service creates its
     * own TUN through the platform, which is also what keeps the tunnel alive
     * across a service restart.
     */
    fun startCoreLoop(vpnInterface: ParcelFileDescriptor?): Boolean {
        if (!starting.compareAndSet(false, true)) return false
        return try {
            val started = MikuCoreBridge.start("")
            if (!started) reportStartFailure("the core did not start")
            started
        } catch (e: Exception) {
            reportStartFailure(e.message ?: e.javaClass.simpleName)
            false
        } finally {
            starting.set(false)
        }
    }

    fun stopCoreLoop(): Boolean = try {
        MikuCoreBridge.stop()
    } catch (e: Exception) {
        LogUtil.e(AppConfig.TAG, "stopCoreLoop failed", e)
        false
    }

    fun reportStartFailure(message: String) {
        LogUtil.e(AppConfig.TAG, "start failed: $message")
    }

    /**
     * MikuRay's services report the failure together with the service that hit
     * it; the source is not used for anything beyond the log line.
     */
    fun reportStartFailure(source: Any?, message: String) {
        LogUtil.e(AppConfig.TAG, "start failed in ${source?.javaClass?.simpleName}: $message")
    }

    /** Per-proxy traffic deltas from the JSON array payload (or legacy `tag,direction,bytes` lines). */
    fun queryAllOutboundTrafficStats(): List<OutboundTrafficStat> {
        val payload = runCatching { MikuCoreBridge.outboundTrafficStats() }.getOrDefault("")
        if (payload.isBlank()) return emptyList()

        val trimmed = payload.trim()
        if (trimmed.startsWith("[")) {
            val array = runCatching { JSONArray(trimmed) }.getOrNull()
            if (array != null) {
                val result = ArrayList<OutboundTrafficStat>(array.length())
                for (index in 0 until array.length()) {
                    val entry = array.optJSONObject(index) ?: continue
                    if (entry.isNull("tag") || entry.isNull("direction") || entry.isNull("value")) continue
                    val tag = entry.optString("tag")
                    val direction = entry.optString("direction")
                    if (tag.isEmpty() || direction.isEmpty()) continue
                    val value = when (val rawValue = entry.opt("value")) {
                        is Number -> rawValue.toLong()
                        is String -> rawValue.trim().toLongOrNull() ?: continue
                        else -> continue
                    }
                    result.add(OutboundTrafficStat(tag = tag, direction = direction, value = value))
                }
                return result
            }
        }

        val result = ArrayList<OutboundTrafficStat>()
        payload.lineSequence().filter { it.isNotBlank() }.forEach { line ->
            val lastComma = line.lastIndexOf(',')
            if (lastComma <= 0) return@forEach
            val value = line.substring(lastComma + 1).trim().toLongOrNull() ?: return@forEach
            val secondLastComma = line.lastIndexOf(',', lastComma - 1)
            if (secondLastComma <= 0) return@forEach
            val tag = line.substring(0, secondLastComma).trim()
            val direction = line.substring(secondLastComma + 1, lastComma).trim()
            if (tag.isEmpty() || direction.isEmpty()) return@forEach
            result.add(
                OutboundTrafficStat(
                    tag = tag,
                    direction = direction,
                    value = value,
                ),
            )
        }
        return result
    }

    private val connectionEpoch = java.util.concurrent.atomic.AtomicLong()
    private val ipSequence = java.util.concurrent.atomic.AtomicLong()
    private val ipJobLock = Any()
    private var activeIpJob: Job? = null
    /**
     * Owns the probes for the current connection only. Cancelling it on stop
     * keeps a probe that was already in flight from logging a misleading
     * "cannot reach 127.0.0.1:10808" after the core's inbound is gone; a new
     * start replaces it so an old round cannot answer for the new tunnel.
     */
    @Volatile private var probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val receiverLock = Any()
    private var registeredService: Service? = null

    /**
     * Answers the messages the vendored screens send to whoever runs the tunnel.
     *
     * MikuRay's own service registered this while its core ran; the questions are
     * the same here — the home screen asks whether a tunnel is up the moment it
     * appears, and asks for the connection's delay and address when it wants them
     * — but the answers come from MikuBox's tunnel.
     */
    private val controlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val service = serviceControl?.getService() ?: return
            val requestId = intent?.getStringExtra(MessageUtil.EXTRA_REQUEST_ID).orEmpty()
            when (intent?.getIntExtra("key", 0)) {
                AppConfig.MSG_REGISTER_CLIENT -> {
                    val running = isRunning()
                    if (isOrderedBroadcast) {
                        resultCode = if (running) Activity.RESULT_OK else Activity.RESULT_CANCELED
                    }
                    MessageUtil.sendMsg2UI(
                        service,
                        if (running) AppConfig.MSG_STATE_RUNNING else AppConfig.MSG_STATE_NOT_RUNNING,
                        "",
                    )
                    if (running) measureConnection(service, requestId)
                }

                AppConfig.MSG_STATE_STOP -> serviceControl?.stopService()

                AppConfig.MSG_STATE_RESTART -> {
                    if (isOrderedBroadcast) resultCode = Activity.RESULT_OK
                    LauncherManager.restartService(service)
                }

                AppConfig.MSG_MEASURE_DELAY -> {
                    // The screen sends this as an ordered broadcast and treats a
                    // missing acknowledgement as "cancelled", which would drop the
                    // result that is about to be measured.
                    if (isOrderedBroadcast) resultCode = Activity.RESULT_OK
                    measureConnection(service, requestId)
                }

                AppConfig.MSG_MEASURE_IP -> measureIp(service, requestId)
            }
        }
    }

    /**
     * The tunnel is up: tell the UI, then measure what it is carrying.
     *
     * MikuBox's service calls this rather than starting the core itself, so the
     * announcement carries the state the service already reached.
     */
    fun announceTunnelStarted(service: Service) {
        connectionEpoch.incrementAndGet()
        restartProbeRound()
        com.miku.ray.handler.MmkvManager.encodeSettings(AppConfig.PREF_VPN_CONNECT_START_TIME, System.currentTimeMillis())
        registerControlReceiver(service)
        MessageUtil.sendMsg2UI(service, AppConfig.MSG_STATE_START_SUCCESS, false)
        measureConnection(service, "")
    }

    /** The tunnel is down: nothing left to answer, and the UI has to hear about it. */
    fun announceTunnelStopped(service: Service) {
        connectionEpoch.incrementAndGet()
        // The inbound is about to close: drop the probes with it instead of
        // letting them fail against a port that is being torn down.
        restartProbeRound()
        com.miku.ray.handler.MmkvManager.encodeSettings(AppConfig.PREF_VPN_CONNECT_START_TIME, 0L)
        unregisterControlReceiver(service)
        MessageUtil.sendMsg2UI(service, AppConfig.MSG_STATE_STOP_SUCCESS, "")
    }

    private fun restartProbeRound() {
        synchronized(ipJobLock) {
            activeIpJob?.cancel()
            activeIpJob = null
            probeScope.cancel()
            probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        }
    }

    /**
     * The tunnel could not be started. Without this the UI keeps showing the
     * connection it asked for, because nothing else reports a failed start.
     */
    fun announceStartFailure(service: Service, message: String) {
        unregisterControlReceiver(service)
        MessageUtil.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, message)
    }

    private fun registerControlReceiver(service: Service) {
        synchronized(receiverLock) {
            val previous = registeredService
            if (previous === service) return
            if (previous != null) {
                runCatching { previous.unregisterReceiver(controlReceiver) }
                    .onFailure { LogUtil.e(AppConfig.TAG, "failed to unregister the control receiver", it) }
                registeredService = null
            }
            runCatching {
                ContextCompat.registerReceiver(
                    service,
                    controlReceiver,
                    IntentFilter(AppConfig.BROADCAST_ACTION_SERVICE),
                    // Same-app delivery only: the senders are sendMsg2Service, the
                    // notification's stop button and the widget — all in this
                    // package. receiverFlags() returns RECEIVER_EXPORTED on API
                    // 33+, which let any third-party app broadcast MSG_STATE_STOP
                    // (key=4) and silently tear the tunnel down.
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                registeredService = service
            }.onFailure { LogUtil.e(AppConfig.TAG, "failed to register the control receiver", it) }
        }
    }

    fun unregisterControlReceiver(service: Service) {
        synchronized(receiverLock) {
            if (registeredService !== service) return
            runCatching { service.unregisterReceiver(controlReceiver) }
                .onFailure { LogUtil.e(AppConfig.TAG, "failed to unregister the control receiver", it) }
            registeredService = null
        }
    }

    /**
     * Measures the connection as the home screen shows it: the delay of the node
     * the tunnel uses, and the address it exits with. Both run concurrently so
     * the address is not held back by a slow delay test.
     */
    private fun measureConnection(service: Service, requestId: String) {
        if (!isRunning()) return
        measureIp(service, requestId)
        probeScope.launch {
            MessageUtil.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_SUCCESS, connectionTestResult(service), requestId)
        }
    }

    /**
     * The card's connection test as the line it shows.
     *
     * The endpoints are raced rather than tried one after another, because the
     * profile's own routing decides which of them is reachable: a configuration
     * that sends Google through a group of its own makes the app's default
     * `generate_204` probe fail while the tunnel carries everything else, and
     * the card used to report exactly that as a bare "错误：" — a connection
     * that looks broken while traffic flows. The first endpoint to answer wins;
     * only a tunnel that carries none of them is an error, and then the line
     * names the endpoint that could not be reached instead of trailing off.
     */
    private suspend fun connectionTestResult(service: Service): String {
        val endpoints = connectionTestEndpoints(
            SettingsManager.getDelayTestUrl(),
            SettingsManager.getDelayTestUrl(second = true),
            MmkvManager.decodeSettingsString(AppConfig.PREF_IP_API_URL).orEmpty().ifBlank { AppConfig.IP_API_URL },
        )
        val answer = CompletableDeferred<Long>()
        val remaining = AtomicInteger(endpoints.size)
        // Detached from the caller's coroutineScope so a hung synchronous
        // currentNodeDelay() implementation cannot block past CONNECTION_TEST_WINDOW_MS.
        val attemptScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val attempts = endpoints.map { url ->
            attemptScope.launch {
                val delay = runCatching {
                    runInterruptible(Dispatchers.IO) { MikuCoreBridge.currentNodeDelay(url) }
                }.getOrDefault(-1L)
                if (delay >= 0L) {
                    answer.complete(delay)
                } else if (remaining.decrementAndGet() == 0) {
                    answer.complete(-1L)
                }
            }
        }
        val delay = try {
            withTimeoutOrNull(CONNECTION_TEST_WINDOW_MS) { answer.await() }
        } finally {
            attempts.forEach { it.cancel() }
            attemptScope.cancel()
        }
        return if (delay != null && delay >= 0L) {
            service.getString(R.string.connection_test_available, delay)
        } else {
            LogUtil.w(message = "connection test carried nothing through any endpoint: $endpoints")
            service.getString(R.string.connection_test_error, endpointHost(endpoints.first()))
        }
    }

    /**
     * The address the tunnel exits with. The request goes through the core's own
     * inbound, so what comes back is what a browser would see.
     */
    private fun measureIp(service: Service, requestId: String) {
        // A request that arrives after the teardown began has no inbound to
        // ask; starting it would only produce a ConnectException in the log.
        if (!isRunning()) return
        val job = synchronized(ipJobLock) {
            if (!isRunning()) return
            val epoch = connectionEpoch.get()
            val sequence = ipSequence.incrementAndGet()
            activeIpJob?.cancel()
            val launched = probeScope.launch {
                val outcome = try {
                    SpeedtestManager.getRemoteIPInfoOutcome()
                } catch (_: CancellationException) {
                    // The round was cancelled (superseded or tunnel stopped):
                    // this is not a measurement that came back empty, so it
                    // must not be logged as one.
                    return@launch
                } catch (_: Exception) {
                    com.miku.ray.handler.ExitIpSnapshot.Outcome.Failed
                }
                val stillCurrent = isRunning() && epoch == connectionEpoch.get() && sequence == ipSequence.get()
                if (!stillCurrent) return@launch
                when (outcome) {
                    is com.miku.ray.handler.ExitIpSnapshot.Outcome.Value -> {
                        if (outcome.text.isNotBlank()) {
                            MessageUtil.sendMsg2UI(service, AppConfig.MSG_MEASURE_IP_SUCCESS, outcome.text, requestId)
                        }
                    }

                    com.miku.ray.handler.ExitIpSnapshot.Outcome.SuppressedByBackoff -> Unit

                    com.miku.ray.handler.ExitIpSnapshot.Outcome.Failed -> {
                        // The probe has its own failure logs; this marks the request
                        // that died with it, so a blank readout is attributable.
                        LogUtil.w(message = "Exit-IP measurement returned nothing (requestId=$requestId)")
                    }
                }
            }
            activeIpJob = launched
            launched
        }
        job.invokeOnCompletion {
            synchronized(ipJobLock) {
                if (activeIpJob === job) activeIpJob = null
            }
        }
    }
}

/**
 * Endpoints the connection test races, in priority order: the delay URL the
 * user configured, the built-in second one, and the address the exit probe
 * already trusts. Blank entries are dropped and duplicates collapse, so a
 * profile that points several of these settings at one host is asked once.
 * Public and top level (the vendored layer is its own module) so the list is
 * unit-testable without a running service.
 */
fun connectionTestEndpoints(primary: String, secondary: String, api: String): List<String> =
    listOf(primary, secondary, api)
        .map { it.trim().replace("{ip}", "", ignoreCase = true) }
        .filter { it.isNotEmpty() }
        .distinct()
        .ifEmpty { listOf(AppConfig.DELAY_TEST_URL) }

/**
 * The host alone: the card's error line names what could not be reached, which
 * is the difference between "错误：" and knowing that the route to the test
 * endpoint is what failed.
 */
fun endpointHost(url: String): String =
    runCatching { java.net.URL(url).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: url

/** Whole-race budget: an endpoint's own five-second timeouts plus hand-off slack. */
private const val CONNECTION_TEST_WINDOW_MS = 7_000L
