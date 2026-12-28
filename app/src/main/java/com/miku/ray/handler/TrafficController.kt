package com.miku.ray.handler

import android.app.Service
import android.os.SystemClock
import com.miku.ray.AppConfig
import java.util.Locale
import com.miku.ray.util.SearchBarChipMode
import com.miku.ray.core.CoreServiceManager
import com.miku.ray.core.PolicyGroupTrafficRegistry
import com.miku.ray.dto.OutboundTrafficStat
import com.miku.ray.extension.delay
import com.miku.ray.extension.toSpeedString
import com.miku.ray.util.LogUtil
import com.miku.ray.util.MessageUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

object TrafficController {

    private const val QUERY_INTERVAL_MS = 3000L
    private const val BUILTIN_GLOBAL_GROUP = "GLOBAL"

    // Public across the :mikuray-ui -> :app module boundary for MikuVpnService and its unit tests.
    data class TrafficTotals(
        val proxyUplink: Long,
        val proxyDownlink: Long,
        val directUplink: Long,
        val directDownlink: Long,
        val memberTraffic: Map<String, LongArray>,
    )

    interface Listener {
        fun onTraffic(
            proxyUplink: Long,
            proxyDownlink: Long,
            directUplink: Long,
            directDownlink: Long,
            intervalMs: Long,
        )
    }

    private data class TickSnapshot(
        val totals: TrafficTotals,
        val intervalMs: Long,
        val sessionId: Long,
        val externalProfileTrafficOwner: Boolean,
    )

    @Volatile private var listener: Listener? = null
    @Volatile private var groupTagsProvider: (() -> Set<String>)? = null
    @Volatile private var externalProfileTrafficOwner: Boolean = false
    @Volatile private var lastTickTime: Long = 0L
    private var sessionId: Long = 0L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    fun setListener(listener: Listener?) {
        this.listener = listener
    }

    fun setGroupTagsProvider(provider: (() -> Set<String>)?) {
        this.groupTagsProvider = provider
    }

    /**
     * When true, the host app's profile sync (e.g. MikuRayProfileSync) owns the
     * running profile row's MMKV traffic totals, so TrafficController skips
     * adding proxy-only deltas onto the same key every 3 seconds.
     */
    fun setExternalProfileTrafficOwner(external: Boolean) {
        synchronized(this) {
            this.externalProfileTrafficOwner = external
        }
    }

    fun start() {
        val started = synchronized(this) {
            if (job?.isActive == true) return
            sessionId += 1L
            job = null
            lastTickTime = 0L
            job = scope.launch {
                while (isActive) {
                    tick()
                    delay(QUERY_INTERVAL_MS)
                }
            }
            true
        }
        if (started) {
            LogUtil.i(AppConfig.TAG, "TrafficController: started")
        }
    }

    fun stop() {
        val wasActive = synchronized(this) {
            val active = job != null || listener != null
            sessionId += 1L
            job?.cancel()
            job = null
            listener = null
            externalProfileTrafficOwner = false
            lastTickTime = 0L
            active
        }
        if (wasActive) {
            LogUtil.i(AppConfig.TAG, "TrafficController: stopped")
        }
    }

    private fun normalizeIntervalMs(lastTick: Long, now: Long): Long =
        if (lastTick == 0L) QUERY_INTERVAL_MS else (now - lastTick).coerceAtLeast(1L)

    fun computeSpeedBps(bytes: Long, intervalMs: Long): Long {
        if (bytes <= 0L) return 0L
        val safeIntervalMs = intervalMs.coerceAtLeast(1L)
        val speed = bytes / (safeIntervalMs / 1000.0)
        return if (speed.isFinite()) speed.toLong().coerceAtLeast(0L) else 0L
    }

    private fun formatSpeedText(upBytes: Long, downBytes: Long, intervalMs: Long): String {
        val upSpeed = computeSpeedBps(upBytes, intervalMs)
        val downSpeed = computeSpeedBps(downBytes, intervalMs)
        return "↑ ${upSpeed.toSpeedString()}  ↓ ${downSpeed.toSpeedString()}"
    }

    fun aggregateOutboundStats(
        stats: List<OutboundTrafficStat>,
        groupTags: Set<String> = emptySet(),
    ): TrafficTotals {
        var proxyUplink = 0L
        var proxyDownlink = 0L
        var directUplink = 0L
        var directDownlink = 0L
        val memberTraffic = mutableMapOf<String, LongArray>()

        stats.forEach { stat ->
            if (stat.value <= 0L) return@forEach
            val normalizedTag = when (stat.tag.uppercase(Locale.ROOT)) {
                "DIRECT" -> AppConfig.TAG_DIRECT
                "REJECT", "REJECT-DROP" -> AppConfig.TAG_BLOCKED
                else -> stat.tag
            }
            when {
                normalizedTag == AppConfig.TAG_DIRECT -> {
                    when (stat.direction) {
                        AppConfig.UPLINK -> directUplink += stat.value
                        AppConfig.DOWNLINK -> directDownlink += stat.value
                    }
                }

                normalizedTag == AppConfig.TAG_BLOCKED -> Unit

                // Connection chains record the same bytes on every hop (groups + leaf).
                // Only leaf nodes contribute to proxy totals and speeds.
                normalizedTag == BUILTIN_GLOBAL_GROUP || normalizedTag in groupTags -> Unit

                else -> {
                    when (stat.direction) {
                        AppConfig.UPLINK -> proxyUplink += stat.value
                        AppConfig.DOWNLINK -> proxyDownlink += stat.value
                    }
                    PolicyGroupTrafficRegistry.guidForTag(normalizedTag)?.let { memberGuid ->
                        val entry = memberTraffic.getOrPut(memberGuid) { LongArray(2) }
                        when (stat.direction) {
                            AppConfig.UPLINK -> entry[0] += stat.value
                            AppConfig.DOWNLINK -> entry[1] += stat.value
                        }
                    }
                }
            }
        }

        return TrafficTotals(
            proxyUplink = proxyUplink,
            proxyDownlink = proxyDownlink,
            directUplink = directUplink,
            directDownlink = directDownlink,
            memberTraffic = memberTraffic,
        )
    }

    fun dispatchTick(
        now: Long = SystemClock.elapsedRealtime(),
        statsProvider: () -> List<OutboundTrafficStat> = CoreServiceManager::queryAllOutboundTrafficStats,
        groupTags: Set<String> = groupTagsProvider?.invoke().orEmpty(),
    ): Pair<TrafficTotals, Long>? =
        dispatchTickSnapshot(now = now, statsProvider = statsProvider, groupTags = groupTags)
            ?.let { it.totals to it.intervalMs }

    private fun dispatchTickSnapshot(
        now: Long = SystemClock.elapsedRealtime(),
        statsProvider: () -> List<OutboundTrafficStat> = CoreServiceManager::queryAllOutboundTrafficStats,
        groupTags: Set<String> = groupTagsProvider?.invoke().orEmpty(),
    ): TickSnapshot? {
        val capturedSessionId: Long
        val capturedExternalOwner: Boolean
        val intervalMs: Long
        val currentListener: Listener?
        synchronized(this) {
            capturedSessionId = sessionId
            capturedExternalOwner = externalProfileTrafficOwner
            intervalMs = normalizeIntervalMs(lastTickTime, now)
            lastTickTime = now
            currentListener = listener
        }

        val totals = runCatching {
            aggregateOutboundStats(statsProvider(), groupTags)
        }.onFailure { e ->
            LogUtil.e(AppConfig.TAG, "TrafficController: queryAllOutboundTrafficStats failed", e)
        }.getOrNull() ?: return null

        if (isSessionStale(capturedSessionId)) {
            return null
        }

        runCatching {
            currentListener?.onTraffic(
                totals.proxyUplink,
                totals.proxyDownlink,
                totals.directUplink,
                totals.directDownlink,
                intervalMs,
            )
        }.onFailure { e ->
            LogUtil.e(AppConfig.TAG, "TrafficController: listener failed", e)
        }

        return TickSnapshot(
            totals = totals,
            intervalMs = intervalMs,
            sessionId = capturedSessionId,
            externalProfileTrafficOwner = capturedExternalOwner,
        )
    }

    fun tickForTest(
        now: Long = SystemClock.elapsedRealtime(),
        statsProvider: () -> List<OutboundTrafficStat> = CoreServiceManager::queryAllOutboundTrafficStats,
        groupTags: Set<String> = groupTagsProvider?.invoke().orEmpty(),
    ) {
        applyTick(
            dispatchTickSnapshot(now = now, statsProvider = statsProvider, groupTags = groupTags) ?: return
        )
    }

    private fun tick() {
        val dispatched = dispatchTickSnapshot() ?: return
        applyTick(dispatched)
    }

    private fun isSessionStale(capturedSessionId: Long): Boolean =
        synchronized(this) { sessionId != capturedSessionId }

    private fun applyTick(snapshot: TickSnapshot) {
        if (isSessionStale(snapshot.sessionId)) return
        val totals = snapshot.totals
        val intervalMs = snapshot.intervalMs

        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_SHOW_REALTIME_TRAFFIC_IP, false)) {
            val speedText = formatSpeedText(
                totals.proxyUplink + totals.directUplink,
                totals.proxyDownlink + totals.directDownlink,
                intervalMs,
            )
            if (isSessionStale(snapshot.sessionId)) return
            getService()?.let { svc ->
                MessageUtil.sendMsg2UI(svc, AppConfig.MSG_TRAFFIC_SPEED_UPDATED, speedText)
            }
        }

        val totalUplink = totals.proxyUplink + totals.directUplink
        val totalDownlink = totals.proxyDownlink + totals.directDownlink
        if (totalUplink + totalDownlink <= 0L) return
        if (isSessionStale(snapshot.sessionId)) return

        if (SearchBarChipMode.current() in setOf(
                SearchBarChipMode.TOTAL_TRAFFIC,
                SearchBarChipMode.DUAL_SWIPE
        )) {
            MmkvManager.addDailyTraffic(totalUplink, totalDownlink)
            MmkvManager.addTotalTrafficAllTime(totalUplink, totalDownlink)
        }

        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_TRAFFIC_ENABLED) != true) return
        val routingImpl = com.miku.ray.MikuRouting.impl
        val guid = if (routingImpl != null) {
            routingImpl.activeProfileId()?.takeIf { it.isNotBlank() } ?: return
        } else {
            MmkvManager.getSelectServer()?.takeIf { it.isNotBlank() } ?: return
        }
        if (isSessionStale(snapshot.sessionId)) return

        val wroteProfileRow = !snapshot.externalProfileTrafficOwner
        if (wroteProfileRow) {
            MmkvManager.addProfileTraffic(guid, totals.proxyUplink, totals.proxyDownlink)
        }

        totals.memberTraffic.forEach { (memberGuid, bytes) ->
            MmkvManager.addProfileTraffic(memberGuid, bytes[0], bytes[1])
        }

        if ((wroteProfileRow || totals.memberTraffic.isNotEmpty()) && !isSessionStale(snapshot.sessionId)) {
            getService()?.let { svc ->
                MessageUtil.sendMsg2UI(svc, AppConfig.MSG_TRAFFIC_UPDATED, guid)
            }
        }
    }

    private fun getService(): Service? =
    CoreServiceManager.serviceControl?.getService()
}
