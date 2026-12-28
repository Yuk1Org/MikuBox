package com.mikubox.mihomo.core

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Process
import com.miku.ray.MikuDiagnostics
import com.miku.ray.handler.SettingsManager
import com.miku.ray.handler.SpeedtestManager
import com.miku.ray.util.HttpUtil
import com.miku.ray.dto.UrlContentRequest
import com.miku.ray.ui.server.ConfigDocument
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.net.ServerSocket
import java.util.concurrent.locks.ReentrantLock

/** Runs only in dedicated processes: tests must never replace the user's VPN core. */
object NativeProfileProbe : MikuDiagnostics.Impl {
    override fun attach(service: android.app.Service) {
        check(isProbeProcess(service))
        AndroidNetworkBridge.start(service)
    }
    override fun detach(service: android.app.Service) { AndroidNetworkBridge.stop(service) }
    private val lock = ReentrantLock()
    private val context get() = checkNotNull(MikuRayBridgeContext.application)

    fun isProbeProcess(context: Context): Boolean = processName(context).let {
        it.endsWith(":probe_delay") || it.endsWith(":probe_country")
    }

    private fun processName(context: Context): String =
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
            .runningAppProcesses?.firstOrNull { it.pid == Process.myPid() }?.processName.orEmpty()

    internal fun prepare(config: String, port: Int, preferredExit: String? = null): Pair<String, String> {
        val loaded = Yaml(SafeConstructor(ConfigDocument.loaderOptions(allowDuplicateKeys = true))).load<Any>(config)
        val raw = (loaded as? Map<*, *>)?.entries?.associate { (k, v) -> k.toString() to v }?.toMutableMap()
            ?: error("Empty or invalid profile")
        val groups = (raw["proxy-groups"] as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()
        val nodes = (raw["proxies"] as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()
        val localNames = buildSet {
            groups.mapNotNullTo(this) { (it["name"] as? String)?.takeIf { n -> n.isNotBlank() && n != "GLOBAL" } }
            nodes.mapNotNullTo(this) { (it["name"] as? String)?.takeIf(String::isNotBlank) }
            add("DIRECT")
            add("REJECT")
            add("REJECT-DROP")
            add("PASS")
        }
        val validPreferred = preferredExit?.takeIf { it.isNotBlank() && it in localNames }
        val target = (validPreferred ?: groups.firstOrNull { it["name"] != "GLOBAL" }?.get("name")
            ?: nodes.firstOrNull()?.get("name") ?: groups.firstOrNull()?.get("name") ?: "DIRECT").toString()
        if (target != "GLOBAL") {
            raw["proxy-groups"] = groups.filter { it["name"] != "GLOBAL" } + mapOf(
                "name" to "GLOBAL", "type" to "select", "proxies" to listOf(target))
        }
        // One-shot probes force mode: global and rules: [MATCH,GLOBAL] in proxy
        // mode, where VPN's proxy-server-nameserver safeguard does not run.
        (raw["dns"] as? Map<*, *>)?.let { dnsMap ->
            val cleaned = dnsMap.entries.associate { (k, v) -> k.toString() to v }.toMutableMap()
            cleaned.remove("respect-rules")
            raw["dns"] = cleaned
        }
        raw["mixed-port"] = port
        raw["port"] = 0; raw["socks-port"] = 0; raw["redir-port"] = 0; raw["tproxy-port"] = 0
        raw["allow-lan"] = false; raw["bind-address"] = "127.0.0.1"
        raw["authentication"] = emptyList<String>()
        raw["mode"] = "global"
        raw["rules"] = listOf("MATCH,GLOBAL")
        listOf("listeners", "rule-providers", "sub-rules", "external-controller", "external-controller-tls",
            "external-controller-unix", "external-ui", "external-ui-url", "tun", "tuic-server", "ntp").forEach(raw::remove)
        raw["profile"] = mapOf("store-selected" to false, "store-fake-ip" to false)
        // Provider refreshes/health checks must not outlive this one-shot probe.
        (raw["proxy-providers"] as? Map<*, *>)?.values?.forEach { value ->
            @Suppress("UNCHECKED_CAST")
            (value as? MutableMap<String, Any?>)?.apply {
                this["interval"] = 0
                this["health-check"] = mapOf("enable" to false)
            }
        }
        return Yaml().dump(raw) to target
    }

    internal fun selectProbeNetwork(cm: ConnectivityManager): Network? {
        val candidates = cm.allNetworks.mapNotNull { network ->
            cm.getNetworkCapabilities(network)?.let { network to it }
        }
        return chooseUnderlyingNetwork(candidates, cm.activeNetwork, null)
    }

    private fun <T> probe(config: String, operation: (Int, String) -> T): T {
        if (Thread.currentThread().isInterrupted) throw InterruptedException("Probe cancelled")
        lock.lockInterruptibly()
        try {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("Probe cancelled")
            check(isProbeProcess(context)) { "Profile probes require an isolated process" }
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val network = selectProbeNetwork(cm) ?: error("No underlying network")
            check(cm.bindProcessToNetwork(network)) { "Cannot bind test network" }
            var coreStarted = false
            try {
                val port = ServerSocket(0).use { it.localPort }
                val profile = com.mikubox.mihomo.profile.MihomoProfileStore.profiles(context).firstOrNull { it.config == config }
                val selected = context.getSharedPreferences("mihomo_routing_choices", 0).getString("exit:${profile?.id}", null)
                val (prepared, target) = prepare(config, port, selected)
                MihomoCore.updateSystemDns(cm.getLinkProperties(network)?.dnsServers.orEmpty().mapNotNull { it.hostAddress })
                val suffix = if (processName(context).endsWith(":probe_country")) "country" else "delay"
                MihomoCore.start(context, prepared, -1, homeName = "mihomo-probe-$suffix").getOrThrow()
                coreStarted = true
                check(target == "GLOBAL" || MihomoCore.selectProxy("GLOBAL", target)) { "Cannot select test outbound" }
                return operation(port, target)
            } finally {
                try {
                    if (coreStarted) MihomoCore.stop()
                } finally {
                    cm.bindProcessToNetwork(null)
                }
            }
        } finally {
            lock.unlock()
        }
    }

    override fun delay(config: String, url: String): Long = probe(config) { _, target ->
        MihomoCore.delay(target, url, 5000).toLong()
    }

    override fun country(config: String): String? = probe(config) { port, _ ->
        SpeedtestManager.getCountryCodeThroughProxy(port, SettingsManager.getCountryCodeTestTimeout())
    }

    override fun tcp(config: String): Long = probe(config) { _, target ->
        val endpoint = MihomoCore.proxyEndpoint(target) ?: return@probe -1L
        SpeedtestManager.socketConnectTime(endpoint.first, endpoint.second, 2500)
    }
}
