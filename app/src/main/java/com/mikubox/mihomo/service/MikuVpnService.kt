package com.mikubox.mihomo.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.miku.ray.AppConfig
import com.miku.ray.contracts.ServiceControl
import com.miku.ray.core.CoreServiceManager
import com.miku.ray.extension.toSpeedString
import com.miku.ray.extension.toTrafficString
import com.miku.ray.handler.ExitIpSnapshot
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.SpeedtestManager
import com.miku.ray.handler.TrafficController
import com.miku.ray.util.LogUtil
import com.miku.ray.util.MessageUtil
import com.miku.ray.util.SoundPlayer
import com.mikubox.mihomo.R
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import com.mikubox.mihomo.core.MihomoConfigStore
import com.mikubox.mihomo.core.CoreOverrides
import com.mikubox.mihomo.core.MihomoCore
import com.mikubox.mihomo.core.MihomoCoreSettings
import com.mikubox.mihomo.core.MihomoDnsSettings
import com.mikubox.mihomo.core.AndroidVpnSettings
import com.mikubox.mihomo.core.MikuRayProfileSync
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.mikubox.mihomo.profile.MihomoTrafficStore

/**
 * The MikuBox VPN service.
 *
 * Full lifecycle: consent → foreground notification → core preparation →
 * TUN establishment and attachment → stop. The TUN installs a
 * catch-all route (0.0.0.0/0 and ::/0) so all traffic is captured and routed
 * through the core, minus this app's own UID to avoid feeding Mihomo's own
 * sockets back into the tunnel.
 */
class MikuVpnService : VpnService(), ServiceControl {

    /**
     * The original tunnel identifier, retained only as a connected-state marker.
     * It is closed after startup; the native listener owns a duplicate.
     * [MihomoCore.NO_TUN] while nothing is connected.
     */
    @Volatile
    private var tunFd: Int = MihomoCore.NO_TUN
    private var lastTunError: Throwable? = null

    /** Core startup (config parse + GeoSite loads) can take seconds; keep it off the main thread. */
    private val startExecutor = CoreServiceRuntime.executor
    private val generation = java.util.concurrent.atomic.AtomicInteger()

    /**
     * Set for the whole teardown, cleared when the next start begins. Stop
     * reaches this service twice — the caller and then onDestroy through
     * stopSelf — and the second pass must not repeat it: it would double the
     * traffic controller's shutdown, advance the generation under the queued
     * core-stop task and churn the connection status again.
     */
    @Volatile
    private var stopping = false
    @Volatile private var latestStartId = 0

    /**
     * Set while a start request is outstanding; cleared when one begins or when
     * the user disconnects. A start that meets a tunnel still registered from a
     * previous run is replayed once the teardown queue drained — returning there
     * used to drop the request and leave the VPN down while the UI reported the
     * service as restarting.
     */
    private var startRequested = false
    private var startReplayQueued = false

    private val checkpointHandler = Handler(Looper.getMainLooper())

    /**
     * Live notification content: speed, session totals and the exit IP.
     *
     * [notificationStatsUpdate] samples the core's counters on the executor,
     * derives a rate against the previous sample, and re-posts the foreground
     * notification. The exit IP is probed far less often - it costs a network
     * round trip per endpoint - and is cached between beats.
     */
    @Volatile
    private var statsScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO,
    )

    @Volatile
    private var exitIpDisplay: String? = null

    @Volatile private var exitIpFetchedAt = 0L

    /** Consecutive failed probes; drives the retry backoff while IP is unknown. */
    @Volatile private var exitIpFailures = 0

    /**
     * Bumped whenever the reading is invalidated (a restart or a live switch):
     * a probe launched before the switch must not write its pre-switch answer
     * over the fresh measurement taken after it.
     */
    @Volatile
    private var exitIpEpoch = 0

    /**
     * Name of the profile the running tunnel was built from, for the
     * notification title. Set on the executor when the start reads the profile;
     * null until then (the connecting notification falls back to the app name).
     */
    @Volatile
    internal var activeProfileName: String? = null

    @Volatile
    internal var activeGroupName: String? = null

    @Volatile
    private var lastProxyUpBps = 0L

    @Volatile
    private var lastProxyDownBps = 0L

    @Volatile
    private var lastDirectUpBps = 0L

    @Volatile
    private var lastDirectDownBps = 0L

    internal var alertBoolPref: (String, Boolean) -> Boolean = MmkvManager::decodeSettingsBool

    internal var connectionSoundHandler: (Context, Boolean) -> Unit = { ctx, connected ->
        if (connected) SoundPlayer.playConnect(ctx) else SoundPlayer.playDisconnect(ctx)
    }

    internal var foregroundNotificationStarter: (() -> Boolean)? = null

    /** Seams for establishing/closing the TUN descriptor without a real platform VpnService. */
    internal var tunnelEstablisher: (String) -> Int? = { config -> establishTun(config) }
    internal var tunnelCloser: (Int) -> Unit = { fd -> runCatching { ParcelFileDescriptor.adoptFd(fd).close() } }
    private var currentEstablishSpec: TunSpec? = null
    private val routeWaiterLock = Any()
    private var activeRouteWaiter: VpnRouteReadinessHandle? = null

    /** Seam for observing the new VPN session's Android network/routes before publishing CONNECTED. */
    internal var routeReadinessFactory: (TunSpec) -> VpnRouteReadinessHandle = { spec ->
        AndroidVpnRouteReadinessHandle(
            connectivityManager = getSystemService(android.net.ConnectivityManager::class.java),
            handler = checkpointHandler,
            expectation = VpnRouteExpectation.fromTunSpec(spec),
        )
    }

    /** Exit-IP probe source; replaceable in tests without network access. */
    internal var exitIpProbe: suspend () -> ExitIpSnapshot.Outcome = { SpeedtestManager.getRemoteIPInfoOutcome(direct = false) }

    internal val trafficListener = object : TrafficController.Listener {
        override fun onTraffic(
            proxyUplink: Long,
            proxyDownlink: Long,
            directUplink: Long,
            directDownlink: Long,
            intervalMs: Long,
        ) {
            lastProxyUpBps = TrafficController.computeSpeedBps(proxyUplink, intervalMs)
            lastProxyDownBps = TrafficController.computeSpeedBps(proxyDownlink, intervalMs)
            lastDirectUpBps = TrafficController.computeSpeedBps(directUplink, intervalMs)
            lastDirectDownBps = TrafficController.computeSpeedBps(directDownlink, intervalMs)
        }
    }

    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private val wakeLockLock = Any()

    /**
     * Keeps the CPU awake while the tunnel runs, when the user asked for it: a
     * suspended device stops forwarding traffic until something wakes it again.
     * Both accessors take the same lock because start runs on the executor while
     * settings changes call in from the main thread.
     */
    private fun acquireWakeLock() {
        synchronized(wakeLockLock) {
            if (!AndroidVpnSettings.keepAwake(this) || wakeLock != null) return
            val manager = getSystemService(android.os.PowerManager::class.java) ?: return
            wakeLock = runCatching {
                manager.newWakeLock(
                    android.os.PowerManager.PARTIAL_WAKE_LOCK,
                    "$packageName:vpn",
                ).apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.getOrNull()
        }
    }

    private fun releaseWakeLock() {
        synchronized(wakeLockLock) {
            runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
            wakeLock = null
        }
    }

    /**
     * Answers the vendored layer's own service contract, so its screens, widget
     * and traffic loop can reach the service that actually runs the tunnel —
     * they ask [CoreServiceManager] for it, and MikuRay's own VPN service used
     * to be the answer.
     */
    override fun onCreate() {
        super.onCreate()
        CoreServiceManager.serviceControl = this
    }

    override fun getService(): Service = this

    override fun startService() {
        if (running || starting) return
        startRequested = true
        startVpn()
    }

    override fun stopService() {
        startRequested = false
        startReplayQueued = false
        VpnController.cancelPendingConnect()
        stopVpn()
    }

    override fun vpnProtect(socket: Int): Boolean = protect(socket)

    /** The platform call behind it reports what the network did; so does this. */
    override fun setUnderlyingNetworks(networks: Array<Network>?): Boolean =
        super<VpnService>.setUnderlyingNetworks(networks)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        // Nothing in this app restarts the service with a bare start: sticky
        // restart is off and every command carries an action. A null intent
        // therefore has no request behind it.
        if (intent == null) {
            LogUtil.i(message = "service command with no intent; not starting")
            startForegroundNotification()
            if (!running && !starting) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        latestStartId = maxOf(latestStartId, startId)
        val source = intent.getStringExtra(EXTRA_START_SOURCE) ?: when {
            // The platform starting an always-on VPN the user configured at the
            // system level; not this app waking itself.
            action == SERVICE_INTERFACE -> "system-always-on"
            else -> "legacy"
        }
        LogUtil.i(
            message = "service command action=${action ?: "<none>"} startId=$startId source=$source" +
                " running=$running starting=$starting",
        )
        when (action) {
            vpnAction(packageName, ACTION_STOP) -> {
                // Any startService/startForegroundService delivery must be matched by
                // startForeground() before the service stops; Android 12+ otherwise
                // throws ForegroundServiceDidNotStartInTimeException if a pending
                // startForegroundService (e.g. notification stop PendingIntent or a
                // racing connect) is still unacknowledged when we stopForeground.
                startForegroundNotification()
                startRequested = false
                startReplayQueued = false
                // A connect queued behind the previous teardown belongs to a
                // request made before this stop; it must not undo it.
                VpnController.cancelPendingConnect()
                stopVpn()
                return START_NOT_STICKY
            }

            vpnAction(packageName, ACTION_RESTART) -> {
                // A reload that lands on a service with nothing to reload must
                // not keep the service alive: it used to return START_STICKY
                // here, leaving an empty foreground-less service the platform
                // then recreated on its own. While a start is still in flight
                // the request waits for the tunnel to come up instead.
                if (starting) {
                    startForegroundNotification()
                    return START_NOT_STICKY
                }
                if (tunFd == MihomoCore.NO_TUN) {
                    LogUtil.i(message = "reload ignored: no tunnel is up")
                    startForegroundNotification()
                    stopSelfResult(startId)
                    return START_NOT_STICKY
                }
                startForegroundNotification()
                restartVpn()
                return START_NOT_STICKY
            }

            vpnAction(packageName, ACTION_REFRESH) -> {
                // Same reasoning as ACTION_RESTART: a refresh for a service that
                // no longer runs must not turn into a live empty service.
                if (starting) {
                    startForegroundNotification()
                    return START_NOT_STICKY
                }
                if (tunFd == MihomoCore.NO_TUN) {
                    LogUtil.i(message = "refresh ignored: no tunnel is up")
                    startForegroundNotification()
                    stopSelfResult(startId)
                    return START_NOT_STICKY
                }
                // Settings the running service can adopt without touching the core.
                startForegroundNotification()
                applyRuntimeSettings()
                return START_NOT_STICKY
            }
        }
        // Only a start this service understands may bring the tunnel up. An
        // unknown action used to fall through here and start it, so a stale or
        // mistyped command (a bare suffix instead of vpnAction(...), an old
        // sender, another component's action) could resurrect the tunnel right
        // after a deliberate disconnect. Name it and leave the state alone.
        val startAction = action == null ||
            action == vpnAction(packageName, ACTION_START) ||
            action == SERVICE_INTERFACE
        if (!startAction) {
            LogUtil.w(message = "unhandled service action: $action; not starting the tunnel")
            startForegroundNotification()
            if (!running && !starting) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (!running && !starting) {
            startRequested = true
            startVpn()
        } else {
            // startForegroundService() delivery while already running or starting:
            // startVpn() is skipped, so acknowledge the foreground contract here.
            startForegroundNotification()
        }
        // Never asked to come back on our own: a process killed with the tunnel
        // up stays down until the user connects again.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        cancelActiveRouteWaiter()
        stopVpn()
        CoreServiceManager.unregisterControlReceiver(this)
        CoreServiceManager.clearServiceControl(this)
        stopping = false
        latestStartId = 0
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // Removing the task does not stop this foreground service: the running
        // tunnel is the whole keep-alive. Only an idle service is released.
        if (!running && !starting) stopSelf()
    }

    override fun onRevoke() {
        // Revocation is an explicit stop, not a crash to resurrect.
        startRequested = false
        startReplayQueued = false
        VpnController.cancelPendingConnect()
        stopVpn()
        super.onRevoke()
    }

    private fun startVpn() {
        if (starting) return
        if (running) {
            startRequested = false
            return
        }
        if (tunFd != MihomoCore.NO_TUN) {
            // A tunnel is still registered: a teardown that was asked for a
            // moment ago is queued behind it. Replay the request after that
            // queue drains instead of dropping it.
            //
            // This return must not outrun the startForegroundService contract
            // (every explicit start arrives that way): promote — or, when the
            // tunnel is already up, merely refresh — the notification before
            // deferring, or the watchdog fires if the queued teardown outlasts
            // its window. A false return is only logged by the helper: the
            // request is still replayed below, and stopping here would drop it.
            startForegroundNotification()
            if (startRequested && !startReplayQueued) {
                LogUtil.i(message = "start deferred, tunnel still registered (running=$running)")
                startReplayQueued = true
                startExecutor.execute {
                    checkpointHandler.post {
                        startReplayQueued = false
                        if (startRequested) startVpn()
                    }
                }
            }
            return
        }
        // A stop cancels this scope, and the system may reuse this very
        // instance for the next start before the destroy lands — recreate it
        // or every notification probe would silently no-op. A restart reaches
        // here without a stop in between (stopCore does not cancel), so cancel
        // the previous scope explicitly: its probe coroutines would otherwise
        // linger until their own generation guards expire.
        statsScope.cancel()
        statsScope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO,
        )
        startRequested = false
        starting = true
        stopping = false
        // A fresh start re-reads every setting (below, on the executor), so any
        // restart queued by a previous session is obsolete by definition.
        VpnController.clearPendingRestart()
        ConnectionStatus.update(this, ConnectionStatus.Phase.CONNECTING)
        val request = generation.incrementAndGet()
        cancelActiveRouteWaiter()
        lastTunError = null
        // The foreground notification must appear promptly; the heavy work runs
        // after it. Never establish a tunnel without foreground protection.
        if (!startForegroundNotification() && !startForegroundNotification()) {
            // The second call is a retry for transient failures (channel or
            // notification build). A platform that refuses foreground promotion
            // outright — a background start without an exemption — rejects both,
            // and the FGS start-timeout may still fire; that residual window is
            // a platform limit this retry narrows but cannot close.
            reportStartFailure("Could not start foreground VPN notification")
            // A foreground start may still be pending with the platform: call
            // startForegroundNotification() once more before stopVpn() so the
            // pending start is acknowledged and stopSelfResult cannot trip
            // ForegroundServiceDidNotStartInTimeException.
            stopVpn()
            return
        }
        com.miku.ray.handler.ExitIpSnapshot.invalidate()
        checkpointHandler.postDelayed(startupTimeout, STARTUP_TIMEOUT_MS)
        startExecutor.execute {
            if (generation.get() != request) return@execute
            // Tracked so a failure between establish() and the core taking over
            // can still close the detached descriptor instead of leaking it.
            var fd: Int = MihomoCore.NO_TUN
            var descriptorClosed = false
            var routeWaiter: VpnRouteReadinessHandle? = null
            try {
                MihomoCoreSettings.prepareMixedPort(this)
                val profile = MihomoProfileStore.selected(this)
                activeProfileName = profile?.name
                activeGroupName = profile?.groupId?.let { groupId ->
                    com.mikubox.mihomo.profile.ProfileGroups.list(this).firstOrNull { it.id == groupId }?.name
                }
                val startupAt = System.nanoTime()
                val config = profile?.let { com.mikubox.mihomo.profile.ProfileRouting.apply(this, it) } ?: MihomoConfigStore.activeConfig(this)
                require(config.isNotBlank()) { "Update the subscription before connecting" }
                LogUtil.d(
                    message = "[VPN] start begin gen=$request profileId=${profile?.id ?: "active"} configBytes=${config.toByteArray(Charsets.UTF_8).size}",
                )
                // The routing rules the core is about to be given come from this
                // configuration, so the screen's list is refreshed against it —
                // including the rules the user switched off there.
                val startResult = CoreServiceRuntime.start(this, { MihomoTrafficStore.finish(this) }) {
                    runCatching {
                        com.mikubox.mihomo.core.AndroidNetworkBridge.start(this)
                        // Parse, load providers and make DNS ready before taking over device traffic.
                        CoreServiceRuntime.startCore(
                            this, config, MihomoCore.DEFERRED_TUN,
                            MihomoDnsSettings.effectiveOverride(this, config),
                            MihomoCoreSettings.overridesJson(
                                this, AndroidVpnSettings.mtu(this),
                                "${AndroidVpnSettings.interfaceAddress(this).ipv4Client}/$PRIVATE_VLAN4_PREFIX",
                                if (AndroidVpnSettings.ipv6Inbound(this)) "${AndroidVpnSettings.interfaceAddress(this).ipv6Client}/$PRIVATE_VLAN6_PREFIX" else null,
                                profileId = profile?.id,
                            ),
                            "mihomo",
                        ).getOrThrow()
                        val coreReadyMs = (System.nanoTime() - startupAt) / 1_000_000L
                        LogUtil.d(message = "[VPN] core prepared gen=$request elapsedMs=$coreReadyMs")
                        check(generation.get() == request) { "VPN startup cancelled" }
                        val spec = buildTunSpec(config)
                        require(spec.routes.isNotEmpty()) { "VPN routes are empty" }
                        // Snapshot pre-existing VPN networks and register the callback before
                        // establish() so stale tearing-down VPNs are ignored and fast publications
                        // are captured while the descriptor is being attached.
                        val waiter = routeReadinessFactory(spec)
                        check(installRouteWaiter(request, waiter)) { "VPN startup cancelled" }
                        routeWaiter = waiter
                        waiter.register()
                        waiter.beginEstablish()
                        currentEstablishSpec = spec
                        fd = try {
                            tunnelEstablisher(config) ?: throw (lastTunError ?: IllegalStateException("VPN permission was revoked"))
                        } finally {
                            currentEstablishSpec = null
                        }
                        com.mikubox.mihomo.core.AndroidNetworkBridge.applyUnderlyingNetwork(this)
                        val tunReadyMs = (System.nanoTime() - startupAt) / 1_000_000L
                        LogUtil.d(message = "[VPN] tun established gen=$request fd=$fd elapsedMs=$tunReadyMs routes=${spec.routes.size}")
                        CoreServiceRuntime.attachTun(fd).getOrThrow()
                    }.onFailure {
                        cancelRouteWaiter(routeWaiter)
                        routeWaiter = null
                        MihomoCore.stop()
                    }
                }
                if (fd != MihomoCore.NO_TUN) closeDetachedTun(fd)
                descriptorClosed = true
                if (startResult.isFailure) {
                    cancelRouteWaiter(routeWaiter)
                    routeWaiter = null
                    val failure = startResult.exceptionOrNull()
                    val elapsedMs = (System.nanoTime() - startupAt) / 1_000_000L
                    // The message alone is not enough to place a Kotlin failure;
                    // keep the trace in the log for the diagnostics export.
                    runCatching { failure?.let { LogUtil.e(message = "[VPN] core start threw gen=$request elapsedMs=$elapsedMs", throwable = it) } }
                    if (generation.get() == request) reportStartFailure(failure?.message.orEmpty())
                    checkpointHandler.post { if (generation.get() == request) stopVpn() }
                    return@execute
                }
                // Native startup cannot be interrupted. Its result may already be obsolete.
                if (generation.get() != request) {
                    cancelRouteWaiter(routeWaiter)
                    routeWaiter = null
                    LogUtil.w(message = "[VPN] start superseded gen=$request currentGen=${generation.get()}")
                    CoreServiceRuntime.stop(this)
                    return@execute
                }
                com.mikubox.mihomo.core.MikuRayRoutingMode.onStarted(this, profile?.id) {
                    generation.get() == request
                }
                MihomoTrafficStore.begin(profile)
                val attachedMs = (System.nanoTime() - startupAt) / 1_000_000L
                val installedWaiter = routeWaiter
                    ?: throw IllegalStateException("VPN route readiness watcher is unavailable")
                LogUtil.d(message = "[VPN] awaiting routes gen=$request fd=$fd elapsedMs=$attachedMs")
                installedWaiter.arm { event ->
                    clearRouteWaiter(installedWaiter)
                    val readyMs = (System.nanoTime() - startupAt) / 1_000_000L
                    LogUtil.i(
                        message = "[VPN] routes ready gen=$request net=${event.network} iface=${event.interfaceName} elapsedMs=$readyMs",
                    )
                    checkpointHandler.post {
                        publishConnected(request = request, fd = fd, startupAt = startupAt, readyEvent = event)
                    }
                }
            } catch (error: Throwable) {
                cancelRouteWaiter(routeWaiter)
                if (!descriptorClosed && fd != MihomoCore.NO_TUN) closeDetachedTun(fd)
                if (generation.get() == request) reportStartFailure(error.message.orEmpty())
                checkpointHandler.post { if (generation.get() == request) stopVpn() }
            }
        }
    }

    private fun installRouteWaiter(request: Int, waiter: VpnRouteReadinessHandle): Boolean {
        val previous = synchronized(routeWaiterLock) {
            if (generation.get() != request || !starting || stopping) return false
            val old = activeRouteWaiter
            activeRouteWaiter = waiter
            old
        }
        previous?.cancel()
        return true
    }

    private fun clearRouteWaiter(waiter: VpnRouteReadinessHandle) {
        synchronized(routeWaiterLock) {
            if (activeRouteWaiter === waiter) activeRouteWaiter = null
        }
    }

    private fun cancelRouteWaiter(waiter: VpnRouteReadinessHandle?) {
        if (waiter == null) return
        synchronized(routeWaiterLock) {
            if (activeRouteWaiter === waiter) activeRouteWaiter = null
        }
        waiter.cancel()
    }

    private fun cancelActiveRouteWaiter() {
        val waiter = synchronized(routeWaiterLock) {
            activeRouteWaiter.also { activeRouteWaiter = null }
        }
        waiter?.cancel()
    }

    private fun publishConnected(
        request: Int,
        fd: Int,
        startupAt: Long,
        readyEvent: VpnRouteReadyEvent<Network>,
    ) {
        if (generation.get() != request || !starting || stopping) return
        var published = false
        // Transition starting -> running and drain any restart that
        // raced with connect atomically under VpnController's lock.
        VpnController.markConnectedAndReplayRestart(this@MikuVpnService) {
            if (generation.get() == request && starting && !stopping) {
                starting = false
                tunFd = fd
                running = true
                published = true
            }
        }
        if (!published) return
        checkpointHandler.removeCallbacks(startupTimeout)
        ConnectionStatus.update(this@MikuVpnService, ConnectionStatus.Phase.CONNECTED)
        startedAtMillis = System.currentTimeMillis()
        val totalStartupMs = (System.nanoTime() - startupAt) / 1_000_000L
        // What the tunnel was actually built from: the settings that
        // reach it come from the ported screens, so the line is what
        // tells a switch apart from a switch that does nothing.
        val address = AndroidVpnSettings.interfaceAddress(this@MikuVpnService)
        LogUtil.i(
            message =
            "[VPN] tunnel up (gen=$request, elapsedMs=$totalStartupMs, fd=$fd" +
                ", net=${readyEvent.network}, iface=${readyEvent.interfaceName}" +
                ", mtu=${AndroidVpnSettings.mtu(this@MikuVpnService)}" +
                ", addr=${address.ipv4Client}" +
                ", ipv6=${AndroidVpnSettings.ipv6Inbound(this@MikuVpnService)}" +
                ", dns=${AndroidVpnSettings.tunDnsServers(this@MikuVpnService)}" +
                ", bypassLan=${AndroidVpnSettings.bypassLan(this@MikuVpnService)}" +
                "(${AndroidVpnSettings.bypassLanRaw(this@MikuVpnService)})" +
                ", apps=${AndroidVpnSettings.perAppMode(this@MikuVpnService)})",
        )
        // The vendored screens hear about the tunnel the same way they
        // used to hear about MikuRay's own service.
        CoreServiceManager.announceTunnelStarted(this@MikuVpnService)
        // Fresh baselines for the notification's speed line, and the
        // first beat lands immediately so the readout is not blank.
        lastProxyUpBps = 0L
        lastProxyDownBps = 0L
        lastDirectUpBps = 0L
        lastDirectDownBps = 0L
        exitIpDisplay = null
        exitIpFetchedAt = 0L
        exitIpFailures = 0
        exitIpEpoch++
        com.mikubox.mihomo.core.MikuRayCoreBridge.invalidateTrafficGroupCache()
        TrafficController.setGroupTagsProvider {
            com.mikubox.mihomo.core.MikuRayCoreBridge.trafficGroupNames()
        }
        TrafficController.setExternalProfileTrafficOwner(true)
        TrafficController.setListener(trafficListener)
        TrafficController.start()
        emitConnectionSound(connected = true)
        checkpointHandler.post(notificationStatsUpdate)
        checkpointHandler.post(rowTrafficRefresh)
        checkpointHandler.post(trafficCheckpoint)
        acquireWakeLock()
    }

    /**
     * Folds the traffic measured so far into the profile's stored totals while
     * the tunnel runs. Without it a session that ends abruptly — the process
     * being killed, or an update while connected — would lose everything it
     * moved, because only a clean stop used to write the numbers out.
     */
    private val trafficCheckpoint = object : Runnable {
        override fun run() {
            if (!running) return
            // JNI reads plus a prefs commit stay off the main thread; the
            // executor only runs start/stop around these while the tunnel is up,
            // so checkpoints and the final fold still happen in order.
            runCatching {
                val request = generation.get()
                startExecutor.execute {
                    if (generation.get() == request) {
                        MihomoTrafficStore.checkpoint(this@MikuVpnService)
                        // The rows' delay belongs to the running node, so it is
                        // refreshed on the same beat that folds traffic.
                        MikuRayProfileSync.refreshRowDetails(this@MikuVpnService)
                    }
                }
            }
            checkpointHandler.postDelayed(this, CHECKPOINT_INTERVAL_MS)
        }
    }

    /**
     * Keeps the running profile's row moving.
     *
     * The app's own accounting is the source of the numbers — the core's session
     * counters count every connection, where MikuRay's loop could only see the
     * ones still open at each sample — and the row is told to read them again
     * through the message the vendored list already listens for.
     */
    private val rowTrafficRefresh = object : Runnable {
        override fun run() {
            if (!running) return
            runCatching {
                val request = generation.get()
                startExecutor.execute {
                    if (generation.get() == request) {
                        MikuRayProfileSync.refreshRowTraffic(this@MikuVpnService)
                    }
                }
            }
            checkpointHandler.postDelayed(this, ROW_REFRESH_INTERVAL_MS)
        }
    }

    /**
     * Re-posts the foreground notification with live numbers.
     *
     * Collapsed, it shows the current up/down speed; expanded (InboxStyle) it
     * lists the speed, the session totals and the exit IP on their own lines,
     * which wrap and truncate far better than one packed sentence. The JNI
     * counter read runs on the executor, the re-post on the main thread; a
     * generation change between the two means the tunnel these numbers
     * describe is already gone, and the update is dropped.
     */
    private val notificationStatsUpdate = object : Runnable {
        override fun run() {
            if (!running) return
            val request = generation.get()
            startExecutor.execute {
                if (generation.get() != request) return@execute
                runCatching {
                    val traffic = CoreServiceRuntime.traffic()
                    maybeRefreshExitIp(request)
                    checkpointHandler.post {
                        if (generation.get() != request || !running) return@post
                        updateStatsNotification(traffic, request)
                    }
                }
            }
            checkpointHandler.postDelayed(this, NOTIFICATION_STATS_INTERVAL_MS)
        }
    }

    private fun maybeRefreshExitIp(request: Int) {
        val now = SystemClock.elapsedRealtime()
        // While no reading exists the probe retries quickly but not endlessly:
        // right after a (re)start the first attempt usually lands in the core's
        // warm-up window and fails, and a steep backoff would keep the exit
        // line stale — or blank — for minutes while traffic flows fine. Failures
        // retry at 15 s, then 30 s, capped there. The shared snapshot enforces
        // the same floor, so a screen that asks for the exit on its own beat
        // cannot turn this into a probe every three seconds.
        val cooldown = if (exitIpDisplay == null) {
            notificationExitRetryMs(exitIpFailures)
        } else {
            EXIT_IP_REFRESH_MS
        }
        if (now - exitIpFetchedAt < cooldown) return
        exitIpFetchedAt = now
        val epoch = exitIpEpoch
        statsScope.launch {
            // Through the tunnel: the probe exits where user traffic exits, and
            // it already knows how to race endpoints and tolerate one hanging.
            // A failed probe keeps the previous reading instead of blanking it.
            val outcome = try {
                exitIpProbe()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                ExitIpSnapshot.Outcome.Failed
            }
            if (generation.get() != request || epoch != exitIpEpoch) return@launch
            when (outcome) {
                is ExitIpSnapshot.Outcome.Value -> {
                    exitIpDisplay = outcome.text
                    exitIpFailures = 0
                    // The screen fills its readout from the requests it sends; a
                    // reading obtained here — after the backoff expires, or when
                    // its own retries ran out — has to reach it too, or a blank
                    // line stays blank until the user happens to trigger a probe.
                    MessageUtil.sendMsg2UI(this@MikuVpnService, AppConfig.MSG_MEASURE_IP_SUCCESS, outcome.text, "")
                }
                ExitIpSnapshot.Outcome.SuppressedByBackoff -> Unit
                ExitIpSnapshot.Outcome.Failed -> {
                    exitIpFailures++
                    if (exitIpFailures == EXIT_PROBE_UNRESPONSIVE_AFTER) {
                        // Once per transition, not per round: each round already
                        // logs its own per-endpoint detail, and this marks the
                        // moment the notification's exit line switches from "…"
                        // to the no-answer text.
                        LogUtil.w(message =
                            "the exit has answered none of the last $exitIpFailures probe rounds while the tunnel is up " +
                            "(${SpeedtestManager.lastFailureDetail.orEmpty()})")
                    }
                }
            }
        }
    }

    /**
     * What the exit line shows while there is no reading: "…" while the tunnel
     * may still be warming up, and — once several rounds have failed — a
     * statement that the exit is not answering, so a dead node does not keep
     * posing as a connection that is merely between measurements.
     */
    private fun exitUnreadableLine(): String =
        if (exitIpFailures >= EXIT_PROBE_UNRESPONSIVE_AFTER) getString(R.string.vpn_exit_unresponsive) else "…"

    internal fun emitConnectionSound(connected: Boolean) {
        runCatching {
            notifyConnectionSound(
                connected = connected,
                soundEnabled = alertBoolPref(AppConfig.PREF_SOUND_ON_CONNECT, true),
                playConnect = { connectionSoundHandler(this, true) },
                playDisconnect = { connectionSoundHandler(this, false) },
            )
        }.onFailure { error ->
            LogUtil.w(message = "Could not play connection sound (connected=$connected)", throwable = error)
        }
    }

    internal fun updateStatsNotification(traffic: MihomoCore.Traffic, request: Int) {
        if (generation.get() != request) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val speedEnabled = alertBoolPref(AppConfig.PREF_SPEED_ENABLED, true)
        val hideDirectTraffic = alertBoolPref(AppConfig.PREF_HIDE_DIRECT_TRAFFIC_NOTIFICATION, false)
        val showGroupName = alertBoolPref(AppConfig.PREF_SHOW_GROUP_NAME_NOTIFICATION, false)
        val baseTitle = activeProfileName?.takeIf { it.isNotBlank() } ?: getString(R.string.app_name)
        val groupName = if (activeProfileName.isNullOrBlank()) null else activeGroupName
        val content = buildStatsNotificationContent(
            baseTitle = baseTitle,
            groupName = groupName,
            showGroupName = showGroupName,
            speedEnabled = speedEnabled,
            hideDirectTraffic = hideDirectTraffic,
            connectedText = getString(R.string.vpn_notification_running),
            proxyUpBps = lastProxyUpBps,
            proxyDownBps = lastProxyDownBps,
            directUpBps = lastDirectUpBps,
            directDownBps = lastDirectDownBps,
            uploadSession = traffic.uploadSession,
            downloadSession = traffic.downloadSession,
            exitDisplay = com.miku.ray.handler.ExitIpSnapshot.current()?.let { compactExitIspForNotification(it) }
                ?: exitUnreadableLine(),
            formatSpeeds = { up, down ->
                getString(R.string.vpn_notification_speeds, up.toSpeedString(), down.toSpeedString())
            },
            formatSession = { up, down ->
                getString(R.string.vpn_notification_session, up.toTrafficString(), down.toTrafficString())
            },
            formatExit = { exit ->
                getString(R.string.vpn_notification_exit_ip, exit)
            },
        )
        manager.notify(
            NOTIFICATION_ID,
            buildNotification(
                title = content.title,
                contentText = content.contentText,
                statsLines = content.statsLines,
            ),
        )
    }

    private val startupTimeout = Runnable {
        if (starting) {
            startForegroundNotification()
            reportStartFailure("VPN preparation timed out")
            stopVpn()
        }
    }

    private fun reportStartFailure(detail: String) {
        val message = detail.ifBlank { getString(R.string.mihomo_start_failed) }
        LogUtil.e(message = "VPN start failed: $message")
        // Any receiver reacting to the failure broadcast may tear the service
        // down; acknowledge a pending foreground start before that can happen.
        startForegroundNotification()
        sendBroadcast(
            Intent(vpnAction(packageName, ACTION_VPN_START_FAILED))
                .setPackage(packageName)
                .putExtra(EXTRA_FAILURE_DETAIL, message),
        )
        // The vendored screens start their connection indicator from these
        // messages, so a failure has to reach them or the UI waits forever.
        runCatching { CoreServiceManager.announceStartFailure(this, message) }
    }

    /**
     * Applies changed core settings by restarting the tunnel in place.
     *
     * The core reads its configuration at start, so a switch that changes it only
     * takes effect after a reload. The interface is recreated and the foreground
     * notification stays up, so the user sees a short interruption instead of
     * having to reconnect by hand.
     */
    private fun restartVpn() {
        if (tunFd == MihomoCore.NO_TUN) return
        LogUtil.i(message = "restarting the core for changed settings")
        stopCore(playDisconnectSound = false)
        // Both calls run on the same executor, so the start can never overtake the
        // stop and the old core is always shut down first.
        startVpn()
    }

    /** Re-reads the settings the tunnel can honour while it runs. */
    private fun applyRuntimeSettings() {
        if (tunFd == MihomoCore.NO_TUN) return
        releaseWakeLock()
        acquireWakeLock()
        // A live routing/mode switch (or any setting the running tunnel adopts)
        // can move the exit without touching the core's counters, so drop the
        // cached reading: otherwise the notification keeps the previous node's
        // exit for the remainder of the five-minute TTL.
        com.miku.ray.handler.ExitIpSnapshot.invalidate()
        exitIpDisplay = null
        exitIpFetchedAt = 0L
        exitIpFailures = 0
        exitIpEpoch++
        com.mikubox.mihomo.core.MikuRayCoreBridge.invalidateRoutingRevision()
        // Replace the scheduled beat; repeated switches must not multiply loops.
        checkpointHandler.removeCallbacks(notificationStatsUpdate)
        checkpointHandler.post(notificationStatsUpdate)
    }

    /** Tears the tunnel and the core down, leaving the service itself alive. */
    private fun stopCore(
        playDisconnectSound: Boolean = true,
        onStopped: (() -> Unit)? = null,
    ) {
        // Read before the flags are cleared: a stop that had no tunnel to stop
        // must not tell the UI that a connection ended.
        val hadTunnel = tunFd != MihomoCore.NO_TUN
        com.miku.ray.handler.ExitIpSnapshot.invalidate()
        val stopGeneration = generation.incrementAndGet()
        cancelActiveRouteWaiter()
        if (ConnectionStatus.phase.value != ConnectionStatus.Phase.DISCONNECTING &&
            ConnectionStatus.phase.value != ConnectionStatus.Phase.DISCONNECTED
        ) {
            ConnectionStatus.update(this, ConnectionStatus.Phase.DISCONNECTING)
        }
        checkpointHandler.removeCallbacks(startupTimeout)
        starting = false
        running = false
        startedAtMillis = 0L
        com.mikubox.mihomo.core.MikuRayRoutingMode.onStopped()
        lastProxyUpBps = 0L
        lastProxyDownBps = 0L
        lastDirectUpBps = 0L
        lastDirectDownBps = 0L
        // Nothing left to poll once the core is going down, and a beat that
        // outlived the tunnel would keep asking a stopped core for counters.
        checkpointHandler.removeCallbacks(rowTrafficRefresh)
        checkpointHandler.removeCallbacks(notificationStatsUpdate)
        TrafficController.stop()
        TrafficController.setGroupTagsProvider(null)
        TrafficController.setExternalProfileTrafficOwner(false)
        com.mikubox.mihomo.core.MikuRayCoreBridge.invalidateTrafficGroupCache()
        if (hadTunnel && playDisconnectSound) {
            emitConnectionSound(connected = false)
        }
        checkpointHandler.removeCallbacks(trafficCheckpoint)
        releaseWakeLock()
        // The core owns the tunnel descriptor and closes it while shutting down,
        // so this only drops the reference. Folding the traffic has to happen
        // before the core stops (it reads the live counters).
        tunFd = MihomoCore.NO_TUN
        val finishTeardown: () -> Unit = {
            if (generation.get() == stopGeneration) {
                if (ConnectionStatus.phase.value == ConnectionStatus.Phase.DISCONNECTING && !starting && !running) {
                    ConnectionStatus.update(this, ConnectionStatus.Phase.DISCONNECTED)
                }
                if (hadTunnel) {
                    CoreServiceManager.announceTunnelStopped(this)
                }
                onStopped?.invoke()
            }
        }
        // The process-wide queue outlives services; ownership prevents a late
        // onDestroy from shutting down a newer service's core.
        val queued = runCatching {
            startExecutor.execute {
                runCatching { CoreServiceRuntime.stop(this) }
                if (generation.get() == stopGeneration) {
                    MihomoCoreSettings.clearSessionMixedPort()
                    com.mikubox.mihomo.core.AndroidNetworkBridge.stop(this)
                }
                checkpointHandler.post(finishTeardown)
            }
        }
        if (queued.isFailure) {
            finishTeardown()
        }
    }

    private fun stopVpn() {
        // Reached twice per teardown — the caller and then onDestroy through
        // stopSelf — and the second pass must be a no-op (see [stopping]).
        if (stopping) return
        stopping = true
        val stopStartId = latestStartId
        LogUtil.i(message = "stop requested")
        // The tunnel is going away: a restart request that was waiting for the
        // connect to finish must not resurrect it (the debounce callback's own
        // running check backs this up).
        VpnController.clearPendingRestart()
        // The probe scope belongs to this service instance alone: cancelled
        // here, the disconnected process holds nothing and stays free for the
        // system's cleaners.
        statsScope.cancel()
        stopCore(
            onStopped = {
                runCatching { stopForegroundCompat() }
                if (stopStartId > 0) {
                    runCatching { stopSelfResult(stopStartId) }
                } else {
                    runCatching { stopSelf() }
                }
            },
        )
    }

    /**
     * Establishes the tunnel and lends its detached descriptor during startup.
     * The native listener duplicates it before adoption; Java closes the original
     * after startup regardless of the result. Thus failure cleanup and stop can
     * never close a descriptor still owned by the other runtime.
     */
    internal data class TunSpec(
        val ipv4Address: String,
        val ipv6Address: String?,
        val dnsServers: List<String>,
        val routes: List<String>,
        val ipv4Prefix: Int = PRIVATE_VLAN4_PREFIX,
        val ipv6Prefix: Int = PRIVATE_VLAN6_PREFIX,
    )

    internal fun buildTunSpec(config: String): TunSpec {
        val address = AndroidVpnSettings.interfaceAddress(this)
        val ipv6Inbound = AndroidVpnSettings.ipv6Inbound(this)
        val configuredDns = AndroidVpnSettings.tunDnsServers(this)
        val hijackDisabled = CoreOverrides.dnsHijack(this).isBlank()
        val v4Dns = configuredDns.filter { ':' !in it }
            .ifEmpty { listOf(if (hijackDisabled) "1.1.1.1" else address.ipv4Router) }
        val v6Dns = if (ipv6Inbound) {
            configuredDns.filter { ':' in it }
                .ifEmpty { listOf(if (hijackDisabled) "2606:4700:4700::1111" else address.ipv6Router) }
        } else {
            emptyList()
        }
        val routes = com.mikubox.mihomo.core.VpnRoutes.selected(this, config, ipv6Inbound)
        return TunSpec(
            ipv4Address = address.ipv4Client,
            ipv6Address = if (ipv6Inbound) address.ipv6Client else null,
            dnsServers = v4Dns + v6Dns,
            routes = routes,
            ipv4Prefix = PRIVATE_VLAN4_PREFIX,
            ipv6Prefix = PRIVATE_VLAN6_PREFIX,
        )
    }

    internal fun establishTun(config: String): Int? =
        establishTun(config, currentEstablishSpec ?: buildTunSpec(config))

    private fun establishTun(config: String, spec: TunSpec): Int? {
        // Every value here comes from the screen that owns it, so the switch and
        // the tunnel agree (see AndroidVpnSettings).
        val appMode = AndroidVpnSettings.perAppMode(this)
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(AndroidVpnSettings.mtu(this))
            .addAddress(spec.ipv4Address, spec.ipv4Prefix)
        // Apps targeting Q+ are metered by default, which made every network look
        // metered while connected and stalled Wi-Fi-only downloads and jobs; false
        // lets the VPN inherit the meteredness of the network underneath.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
        if (AndroidVpnSettings.allowBypass(this)) builder.allowBypass()
        // Without a resolver of its own Android answers from the underlying
        // network (or refuses to answer at all, depending on the vendor), so the
        // tunnel advertises an address inside itself and the core hijacks port 53.
        // The setting may name resolvers instead; they are reached through the
        // tunnel either way, so the hijack still answers them.
        spec.dnsServers.forEach { builder.addDnsServer(it) }
        spec.routes.forEach { route ->
            builder.addRoute(route.substringBefore('/'), route.substringAfter('/').toInt())
        }
        spec.ipv6Address?.let { builder.addAddress(it, spec.ipv6Prefix) }
        // Mixed/system TCP uses an Android kernel listener whose replies must
        // return through the TUN. Excluding our UID also excludes those replies
        // and silently blackholes TCP. Protect only actual outbound sockets via
        // AndroidNetworkBridge; keep the internal forwarder inside the VPN.
        when (appMode) {
            AndroidVpnSettings.PerAppMode.ALL -> Unit

            AndroidVpnSettings.PerAppMode.ONLY_SELECTED -> {
                val packages = AndroidVpnSettings.perAppPackages(this)
                if (packages.isEmpty()) {
                    // A list that selects nothing would tunnel everything, so fall
                    // back to excluding only this app and letting the rest through.
                    // No allow-list means all applications use the VPN.
                } else {
                    (packages + packageName).forEach { runCatching { builder.addAllowedApplication(it) } }
                }
            }

            AndroidVpnSettings.PerAppMode.BYPASS_SELECTED -> {
                AndroidVpnSettings.perAppPackages(this).filter { it != packageName }.forEach { runCatching { builder.addDisallowedApplication(it) } }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && AndroidVpnSettings.appendHttpProxy(this)) {
            runCatching {
                builder.setHttpProxy(
                    android.net.ProxyInfo.buildDirectProxy(
                        HTTP_PROXY_HOST,
                        com.miku.ray.handler.SettingsManager.getHttpPort(),
                        AndroidVpnSettings.proxyExclusions(this),
                    ),
                )
            }
        }
        builder.setConfigureIntent(configurePendingIntent())
        return try {
            builder.establish()?.detachFd()
        } catch (t: Throwable) {
            lastTunError = t
            null
        }
    }

    /**
     * Closes the original descriptor borrowed during native startup. [ParcelFileDescriptor.adoptFd]
     * re-attaches ownership so the close is clean: a detached fd has no owner as
     * far as fdsan is concerned.
     */
    private fun closeDetachedTun(fd: Int) {
        tunnelCloser(fd)
    }

    // region notification

    /**
     * Promotes the service to the foreground. Returns false when the platform
     * refuses — a background start without an exemption (no battery-optimization
     * allowance, or Doze) throws, and letting that escape used to crash the
     * very restart that was supposed to bring the tunnel back.
     */
    private fun startForegroundNotification(): Boolean {
        foregroundNotificationStarter?.let { return it() }
        return runCatching {
            ensureChannel()
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= 34) {
                try {
                    // Android explicitly provides this type for configured VPN apps.
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
                } catch (_: SecurityException) {
                    // Some platforms do not grant the VPN exemption until establish().
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                }
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        }.getOrElse { error ->
            LogUtil.w(message = "Could not promote the service to the foreground", throwable = error)
            false
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        // The importance of an existing channel is fixed at creation, and the
        // original low-importance channel made several OEM shades render this
        // notification as one collapsed row — the stats never showed. Move to
        // a fresh default-importance channel: still silent (no sound), still
        // no heads-up, but shades expand it instead of ellipsizing it.
        manager.deleteNotificationChannel(LEGACY_CHANNEL_ID)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.vpn_channel_name), NotificationManager.IMPORTANCE_DEFAULT)
                .apply {
                    setShowBadge(false)
                    setSound(null, null)
                }
        )
    }

    private fun buildNotification(
        title: String = buildNotificationTitle(
            baseTitle = activeProfileName?.takeIf { it.isNotBlank() } ?: getString(R.string.app_name),
            groupName = if (activeProfileName.isNullOrBlank()) null else activeGroupName,
            showGroupName = alertBoolPref(AppConfig.PREF_SHOW_GROUP_NAME_NOTIFICATION, false),
        ),
        contentText: String = getString(R.string.vpn_notification_running),
        statsLines: List<String>? = null,
    ): Notification {
        val stopIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, MikuVpnService::class.java)
                .setAction(vpnAction(packageName, ACTION_STOP))
                .putExtra(EXTRA_START_SOURCE, "notification"),
            pendingFlags(),
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            // The monochrome silhouette renders cleanly in the status bar; the
            // full-colour launcher icon becomes an opaque blob there.
            .setSmallIcon(R.mipmap.ic_launcher_monochrome)
            // The title repeats what the shade's app header already says when
            // it is the app name; the profile the tunnel was built from is the
            // informative line, so prefer it and fall back for the connecting
            // notification that precedes the start's profile read.
            .setContentTitle(title)
            .setContentText(contentText)
            .setContentIntent(configurePendingIntent())
            .addAction(0, getString(R.string.vpn_action_stop), stopIntent)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            // The stats update every few seconds; the channel is audible-range
            // (DEFAULT) so pin the alert to the first post only.
            .setOnlyAlertOnce(true)
        if (statsLines != null) {
            // BigTextStyle wraps long lines; InboxStyle's rows are single-line
            // by design, so a long exit-IP line was always cut off with an
            // ellipsis no matter how the lines were split. The speed line leads
            // the body so the expanded view keeps showing it too.
            val style = NotificationCompat.BigTextStyle()
                .bigText((listOf(contentText) + statsLines).joinToString("\n"))
            builder.setStyle(style)
        }
        return builder.build()
    }

    private fun configurePendingIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        // Tapping the notification opens the ported home screen.
        Intent(this, com.miku.ray.ui.main.MainActivity::class.java),
        pendingFlags(),
    )

    private fun pendingFlags(): Int {
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags = flags or PendingIntent.FLAG_IMMUTABLE
        }
        return flags
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            stopForeground(true)
        }
    }

    // endregion

    companion object {
        // Suffixes only; the full action string is derived from the
        // applicationId at the call site so a package rename cannot desync
        // senders and receivers.
        const val ACTION_STOP = "STOP_VPN"

        /**
         * An explicit start. Its own action (rather than a bare intent) is what
         * lets the service tell this apart from a stray command, whose action
         * it does not recognize.
         */
        const val ACTION_START = "START_VPN"
        private const val STARTUP_TIMEOUT_MS = 45_000L

        /** Where a start came from; carried in the intent and written to the log. */
        const val EXTRA_START_SOURCE = "start_source"

        const val SOURCE_UNKNOWN = "unknown"

        /** Reloads the core in place so changed settings apply immediately. */
        const val ACTION_RESTART = "RESTART_VPN"

        /** Picks up settings the running tunnel can adopt as is. */
        const val ACTION_REFRESH = "REFRESH_VPN"

        const val ACTION_VPN_START_FAILED = "VPN_START_FAILED"

        fun vpnAction(packageName: String, suffix: String) = "$packageName.action.$suffix"

        const val EXTRA_FAILURE_DETAIL = "failure_detail"

        private const val LEGACY_CHANNEL_ID = "miku_vpn_status"
        internal const val CHANNEL_ID = "miku_vpn_status_v2"
        private const val NOTIFICATION_ID = 1

        /** How often the running session's traffic is written into the profile's totals. */
        private const val CHECKPOINT_INTERVAL_MS = 30_000L

        /** How often the running profile's row re-reads its totals. */
        private const val ROW_REFRESH_INTERVAL_MS = 3_000L

        /** How often the foreground notification is re-posted with live numbers. */
        private const val NOTIFICATION_STATS_INTERVAL_MS = 3_000L

        /** Where the platform points apps when the HTTP-proxy setting is on. */
        private const val HTTP_PROXY_HOST = "127.0.0.1"

        // The address pair and its resolvers come from the ported VPN screen's own
        // preset table (see AndroidVpnSettings.interfaceAddress); only the prefix
        // lengths are this app's, and they are what the table is built for.
        private const val PRIVATE_VLAN4_PREFIX = 30
        private const val PRIVATE_VLAN6_PREFIX = 126

        /** Coarse running flag for the UI/controller to reflect state. */
        @Volatile
        var running: Boolean = false
            private set

        /**
         * True while a start is being prepared — the CONNECTING phase the UI
         * shows. Lives beside [running] so [VpnController] can tell a restart
         * request made mid-connect (must be queued and replayed) from one made
         * while disconnected (dropped; the next start re-reads everything).
         */
        @Volatile
        var starting: Boolean = false
            private set

        /** Wall-clock start of the current session, 0 while stopped. */
        @Volatile
        var startedAtMillis: Long = 0L
            private set

        /**
         * Asks for the tunnel to be brought up.
         *
         * [source] is diagnostic only — it is carried in the intent and written
         * to the log, so a tunnel that came up without a visible user action can
         * be traced to the caller that asked for it.
         *
         * Returns false when the request could not be handed to the platform,
         * so an automation can retry instead of treating the network as handled.
         */
        fun start(context: Context, source: String = SOURCE_UNKNOWN): Boolean {
            if (running) return true
            ConnectionStatus.update(context, ConnectionStatus.Phase.CONNECTING)
            // Throws when the platform refuses a background foreground-service
            // start; callers include the notification path, where an escaping
            // exception would take the whole process down.
            androidx.core.content.ContextCompat.startForegroundService(
                context,
                Intent(context, MikuVpnService::class.java).apply {
                    action = vpnAction(context.packageName, ACTION_START)
                    putExtra(EXTRA_START_SOURCE, source)
                },
            )
            return true
        }

        fun stop(context: Context, source: String = "controller") {
            // A connect that was queued behind the previous teardown belongs to
            // a request made before this stop; it must not undo it.
            VpnController.cancelPendingConnect()
            val phase = ConnectionStatus.phase.value
            val transitionedToDisconnecting = phase != ConnectionStatus.Phase.DISCONNECTING &&
                phase != ConnectionStatus.Phase.DISCONNECTED
            if (transitionedToDisconnecting) {
                ConnectionStatus.update(context, ConnectionStatus.Phase.DISCONNECTING)
            }
            // Background start restrictions (API 26+) can reject a startService
            // from a non-visual entry point; a stop request that never lands
            // would leave the tunnel up, so swallow the rejection rather than
            // crash the caller — the notification stop button uses a
            // PendingIntent and is exempt from the restriction.
            val delivered = runCatching {
                context.startService(
                    Intent(context, MikuVpnService::class.java)
                        .setAction(vpnAction(context.packageName, ACTION_STOP))
                        // Says who asked for the teardown, so a disconnect the
                        // user did not make (a widget, Tasker) can be read back
                        // from the same service log.
                        .putExtra(EXTRA_START_SOURCE, source)
                )
            }.isSuccess
            if (!delivered && transitionedToDisconnecting) {
                // Nobody will process the stop (usually there is no service at
                // all), so leave the phase consistent: the quick-settings tile
                // refuses taps while it shows a transition.
                ConnectionStatus.update(context, ConnectionStatus.Phase.DISCONNECTED)
            }
        }
    }
}

internal data class NotificationSpeedSample(val upBps: Long, val downBps: Long)

/**
 * Samples the core's cumulative counters against the previous beat to derive a
 * per-second rate. Top level (not a method) so the arithmetic is unit-testable
 * without standing up a Service. The first beat after connect reports zeroes
 * because there is no baseline to diff against yet.
 */
internal fun notificationSpeed(
    prevUp: Long, prevDown: Long, prevAt: Long,
    nowUp: Long, nowDown: Long, nowAt: Long,
): NotificationSpeedSample {
    if (prevAt == 0L) return NotificationSpeedSample(0, 0)
    val dtMs = (nowAt - prevAt).coerceAtLeast(1)
    fun rate(delta: Long) = ((delta * 1000) / dtMs).coerceAtLeast(0)
    return NotificationSpeedSample(rate(nowUp - prevUp), rate(nowDown - prevDown))
}

/** The ISP segment is the notification's only dispensable part. */
internal const val MAX_NOTIFICATION_ISP_LENGTH = 24

/** Exit IP is a network probe; re-fetching it every beat would be wasteful. */
internal const val EXIT_IP_REFRESH_MS = 60_000L

/**
 * Failed probe rounds before the notification's exit line says "unresponsive"
 * instead of "…" — about a minute at the 15/30 s backoff pace, i.e. past the
 * warm-up window a normal connect spends with no answer.
 */
internal const val EXIT_PROBE_UNRESPONSIVE_AFTER = 3

/**
 * Retry delay for the notification's exit probe while the reading is missing.
 * The schedule lives with the shared snapshot ([ExitIpSnapshot.retryDelayMs]),
 * which enforces the same floor for every caller — the screen's own retries go
 * through it too, so this can stay a plain read of the shared answer.
 */
internal fun notificationExitRetryMs(failures: Int): Long =
    ExitIpSnapshot.retryDelayMs(failures)

/**
 * OEM shades tend to give a row one line and ellipsize its tail, so the
 * identifying part of the exit (flag, country, IP) has to come first and the
 * ISP name has to give way. The full ISP stays on the home screen's readout,
 * which wraps freely. Top level so the splitting is unit-testable.
 */
internal fun compactExitIspForNotification(display: String): String {
    val separator = " · "
    val ispStart = display.indexOf(separator)
    if (ispStart < 0) return display
    val head = display.substring(0, ispStart)
    val isp = display.substring(ispStart + separator.length)
    if (isp.length <= MAX_NOTIFICATION_ISP_LENGTH) return display
    return head + separator + isp.take(MAX_NOTIFICATION_ISP_LENGTH) + "…"
}

internal data class NotificationContent(
    val title: String,
    val contentText: String,
    val statsLines: List<String>,
)

internal fun buildNotificationTitle(
    baseTitle: String,
    groupName: String?,
    showGroupName: Boolean,
): String {
    if (!showGroupName || groupName.isNullOrBlank()) return baseTitle
    return "$baseTitle ($groupName)"
}

internal fun buildStatsNotificationContent(
    baseTitle: String,
    groupName: String?,
    showGroupName: Boolean,
    speedEnabled: Boolean,
    hideDirectTraffic: Boolean,
    connectedText: String,
    proxyUpBps: Long,
    proxyDownBps: Long,
    directUpBps: Long,
    directDownBps: Long,
    uploadSession: Long,
    downloadSession: Long,
    exitDisplay: String,
    formatSpeeds: (Long, Long) -> String,
    formatSession: (Long, Long) -> String,
    formatExit: (String) -> String,
): NotificationContent {
    val title = buildNotificationTitle(baseTitle, groupName, showGroupName)
    val sessionLine = formatSession(uploadSession.coerceAtLeast(0L), downloadSession.coerceAtLeast(0L))
    val exitLine = formatExit(exitDisplay)
    if (!speedEnabled) {
        return NotificationContent(
            title = title,
            contentText = connectedText,
            statsLines = listOf(sessionLine, exitLine),
        )
    }
    val contentText = if (hideDirectTraffic) {
        formatSpeeds(proxyUpBps, proxyDownBps)
    } else {
        formatSpeeds(proxyUpBps + directUpBps, proxyDownBps + directDownBps)
    }
    val statsLines = buildList {
        add("${AppConfig.TAG_PROXY}: ${formatSpeeds(proxyUpBps, proxyDownBps)}")
        if (!hideDirectTraffic) {
            add("${AppConfig.TAG_DIRECT}: ${formatSpeeds(directUpBps, directDownBps)}")
        }
        add(sessionLine)
        add(exitLine)
    }
    return NotificationContent(
        title = title,
        contentText = contentText,
        statsLines = statsLines,
    )
}

internal fun notifyConnectionSound(
    connected: Boolean,
    soundEnabled: Boolean,
    playConnect: () -> Unit,
    playDisconnect: () -> Unit,
) {
    if (!soundEnabled) return
    if (connected) playConnect() else playDisconnect()
}
