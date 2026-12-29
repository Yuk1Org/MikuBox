package com.mikubox.mihomo

import android.app.Instrumentation
import android.os.Bundle
import com.miku.ray.AppConfig
import com.miku.ray.handler.MmkvManager
import com.mikubox.mihomo.core.MihomoCoreSettings
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.mikubox.mihomo.service.VpnController

/** Opt-in device regression: requires VPN app-op and tools/runtime-network-fixture.py. */
class RuntimeSmokeInstrumentation : Instrumentation() {
    private var arguments = Bundle()
    override fun onCreate(arguments: Bundle?) { this.arguments = arguments ?: Bundle(); start() }
    override fun onStart() {
        waitForIdleSync()
        val output = Bundle()
        fun disconnectQuietly() {
            runCatching {
                runOnMainSync { VpnController.disconnect(targetContext) }
                val end = System.nanoTime() + 10_000_000_000L
                while (com.mikubox.mihomo.service.ConnectionStatus.phase.value != com.mikubox.mihomo.service.ConnectionStatus.Phase.DISCONNECTED &&
                    System.nanoTime() < end
                ) {
                    Thread.sleep(100)
                }
            }
        }
        fun runMode(errorKey: String = "stream", block: () -> Bundle) {
            var result: Bundle? = null
            var failure: Throwable? = null
            try {
                result = block()
            } catch (error: Throwable) {
                failure = error
            } finally {
                disconnectQuietly()
            }
            if (failure != null) {
                output.putString(errorKey, android.util.Log.getStackTraceString(failure))
                finish(android.app.Activity.RESULT_CANCELED, output)
            } else {
                finish(android.app.Activity.RESULT_OK, result!!)
            }
        }
        if (arguments.getString("deep_audit") == "true") {
            runMode { DeepAuditSmoke.run(this) }
            return
        }
        if (arguments.getString("lifecycle") == "true") {
            runMode { LifecycleSmoke.run(this) }
            return
        }
        if (arguments.getString("profile_features") == "true") {
            runMode { ProfileFeaturesSmoke.run(this) }
            return
        }
        if (arguments.getString("quick_actions") == "true") {
            runMode(errorKey = "error") { QuickActionsSmoke.run(this) }
            return
        }
        try {
            val context = targetContext
            MmkvManager.encodeSettings("pref_mikubox_welcome_completed", true)
            MmkvManager.encodeSettings(AppConfig.PREF_VPN_BYPASS_LAN, "2")
            MmkvManager.encodeSettings(AppConfig.PREF_SHOW_SPLASH, true)
            MmkvManager.encodeSettings(AppConfig.PREF_BLUR_BOTTOM_STATUS, true)
            // A previous smoke run may have selected global mode; rules only
            // apply when the mode follows the profile, so always reset it.
            MihomoCoreSettings.setMode(context, MihomoCoreSettings.ProxyMode.FOLLOW)
            val profile = MihomoProfileStore.create(context, "Runtime regression", """
                mixed-port: 10808
                mode: rule
                log-level: debug
                dns:
                  enable: true
                  enhanced-mode: fake-ip
                  nameserver: [system]
                  direct-nameserver: [system]
                  proxy-server-nameserver: [system]
                proxies:
                  - {name: QA-RELAY, type: http, server: 10.0.2.2, port: 18083}
                rules:
                  - DST-PORT,18082,QA-RELAY
                  - MATCH,DIRECT
            """.trimIndent().let { if (arguments.getString("script") == "true" || arguments.getString("library") == "true") it.replace("MATCH,DIRECT", "MATCH,REJECT") else it })
            MihomoProfileStore.select(context, profile.id)
            MihomoCoreSettings.setTunStack(context, MihomoCoreSettings.TunStack.valueOf(arguments.getString("stack", "MIXED")))
            MihomoCoreSettings.setLogLevel(context, MihomoCoreSettings.LogLevel.DEBUG)
            val libraryTest = arguments.getString("library") == "true"
            val scripted = arguments.getString("script") == "true" || libraryTest
            com.mikubox.mihomo.core.CoreOverrides.setExtra(context, "script.enabled", scripted.toString())
            if (scripted) {
                val process = arguments.getString("process") == "true"
                if (process) com.mikubox.mihomo.core.CoreOverrides.setFindProcess(context, com.mikubox.mihomo.core.CoreOverrides.FindProcess.ALWAYS)
                val firstRule = if (process) "AND,((PROCESS-NAME,com.mikubox.mihomo.test),(DST-PORT,18081)),DIRECT" else "DST-PORT,18081,DIRECT"
                val source = "function main(c) { c.rules.unshift('$firstRule'); return c; }"
                com.mikubox.mihomo.core.CoreOverrides.setExtra(context, "script.source", source)
                val preview = com.mikubox.mihomo.core.MihomoCore.evaluateScript(profile.config, source)
                check(preview.getJSONArray("rules").getString(0) == firstRule)
                check(runCatching { com.mikubox.mihomo.core.MihomoCore.evaluateScript(profile.config, "function main(){while(true){}}") }.isFailure)
                output.putString("script", "JNI preview, timeout and actual routing transform")
                if (libraryTest) {
                    val library = com.mikubox.mihomo.core.ScriptLibrary
                    val item = library.save(context, null, "Bound route ${System.nanoTime()}", source)
                    library.bind(context, profile.id, item.id)
                    library.save(context, item.id, item.name + " renamed", source)
                    com.mikubox.mihomo.core.CoreOverrides.setExtra(context, "script.source", "function main(){throw Error('unexpected global fallback')}")
                    val backup = com.mikubox.mihomo.core.BackupManager.export(context)
                    library.delete(context, item.id)
                    com.mikubox.mihomo.core.BackupManager.import(context, backup)
                    check(library.source(context, profile.id) == source)
                    output.putString("library", "create, bind, rename, delete and backup restore; dedicated script overrides failing global script")
                }
            }
            // A previous smoke run (or failed run) may still own the tunnel;
            // probing during its teardown would leak traffic past the new TUN.
            if (VpnController.isRunning) {
                runOnMainSync { VpnController.disconnect(context) }
                val cleanDeadline = System.nanoTime() + 15_000_000_000L
                while (com.mikubox.mihomo.service.ConnectionStatus.phase.value != com.mikubox.mihomo.service.ConnectionStatus.Phase.DISCONNECTED && System.nanoTime() < cleanDeadline) Thread.sleep(100)
                check(com.mikubox.mihomo.service.ConnectionStatus.phase.value == com.mikubox.mihomo.service.ConnectionStatus.Phase.DISCONNECTED) { "Leftover VPN never stopped" }
            }
            runOnMainSync { VpnController.connect(context) }
            val deadline = System.nanoTime() + 30_000_000_000L
            while (!VpnController.isRunning && System.nanoTime() < deadline) Thread.sleep(100)
            check(VpnController.isRunning) { "VPN did not connect" }
            var previousProbeKeys = emptySet<String>()
            fun probeNetwork(round: String) {
                previousProbeKeys.forEach(output::remove)
                val probeDeadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(75)
                fun remainingNanos() = maxOf(0L, probeDeadline - System.nanoTime())
                val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
                val published = java.util.concurrent.CountDownLatch(1)
                val vpnNetwork = java.util.concurrent.atomic.AtomicReference<android.net.Network?>()
                val vpnCallback = object : android.net.ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: android.net.Network) {
                        if (vpnNetwork.compareAndSet(null, network)) published.countDown()
                    }
                }
                val request = android.net.NetworkRequest.Builder()
                    .addTransportType(android.net.NetworkCapabilities.TRANSPORT_VPN)
                    .removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
                cm.registerNetworkCallback(request, vpnCallback)
                val vpn = try {
                    check(published.await(remainingNanos(), java.util.concurrent.TimeUnit.NANOSECONDS)) { "$round: Current VPN was not published" }
                    checkNotNull(vpnNetwork.get()).toString()
                } finally { cm.unregisterNetworkCallback(vpnCallback) }
                val probeId = java.util.UUID.randomUUID().toString()
                val completed = java.util.concurrent.CountDownLatch(1)
                val current = java.util.concurrent.atomic.AtomicReference<Bundle?>()
                val receiver = object : android.content.BroadcastReceiver() {
                    override fun onReceive(ctx: android.content.Context, intent: android.content.Intent) {
                        val extras = intent.extras ?: return
                        // An earlier Activity may finish after a later round starts.
                        if (extras.getString("probe_id") != probeId) {
                            android.util.Log.i("MikuNetworkResult", "Ignoring stale result for $round: ${extras.getString("probe_id")}")
                            return
                        }
                        if (current.compareAndSet(null, Bundle(extras))) completed.countDown()
                    }
                }
                androidx.core.content.ContextCompat.registerReceiver(context, receiver,
                    android.content.IntentFilter("com.mikubox.mihomo.QA_NETWORK_RESULT"), androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
                try {
                    runOnMainSync {
                        context.startActivity(android.content.Intent().setClassName("com.mikubox.mihomo.test", "com.mikubox.mihomo.NetworkProbeActivity")
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            .putExtra("probe_id", probeId)
                            .putExtra("expected_vpn", vpn)
                            .putExtra("remote", arguments.getString("remote", "false") == "true"))
                    }
                    check(completed.await(remainingNanos(), java.util.concurrent.TimeUnit.NANOSECONDS)) { "$round: External UID probe timed out (probe_id=$probeId)" }
                    val result = checkNotNull(current.get()) { "$round: Missing current probe result" }
                    // Keep the existing top-level protocol, but never fill a gap
                    // in this round with a value from a preceding broadcast.
                    previousProbeKeys = result.keySet().toSet()
                    output.putAll(result)
                    output.putString("network_$round", result.toString())
                    android.util.Log.i("MikuNetworkResult", "$round: $result")
                    val failures = mutableListOf<String>()
                    if (result.containsKey("failure")) failures += "probe failed: ${result.getString("failure") ?: "MISSING DETAIL"}"
                    if (result.getString("probe_uid") != this@RuntimeSmokeInstrumentation.context.applicationInfo.uid.toString()) {
                        failures += "probe_uid=${result.getString("probe_uid") ?: "MISSING"}"
                    }
                    if ((result.getString("probe_pid")?.toIntOrNull() ?: 0) <= 0) failures += "probe_pid=MISSING or invalid"
                    for (size in listOf(4096, 65536, 393216)) {
                        val key = "direct_$size"
                        if (result.getString(key) != "PASS") failures += "$key=${result.getString(key) ?: "MISSING"}"
                    }
                    val relay = result.getString("port_18082")
                    if (relay != "PASS 393216 bytes each direction") failures += "port_18082=${relay ?: "MISSING"}"
                    check(failures.isEmpty()) { "$round: ${failures.joinToString(" | ")} | current result: $result" }
                } finally { context.unregisterReceiver(receiver) }
            }
            probeNetwork("initial")
            if (libraryTest) {
                fun waitPhase(phase: com.mikubox.mihomo.service.ConnectionStatus.Phase) {
                    val end = System.nanoTime() + 30_000_000_000L
                    while (com.mikubox.mihomo.service.ConnectionStatus.phase.value != phase && System.nanoTime() < end) Thread.sleep(100)
                    check(com.mikubox.mihomo.service.ConnectionStatus.phase.value == phase) { "Profile switch did not reach $phase" }
                }
                runOnMainSync { VpnController.disconnect(context) }
                waitPhase(com.mikubox.mihomo.service.ConnectionStatus.Phase.DISCONNECTED)
                val other = MihomoProfileStore.create(context, "No script", profile.config)
                com.mikubox.mihomo.core.ScriptLibrary.bind(context, other.id, com.mikubox.mihomo.core.ScriptLibrary.NONE)
                MihomoProfileStore.select(context, other.id)
                runOnMainSync { VpnController.connect(context) }
                waitPhase(com.mikubox.mihomo.service.ConnectionStatus.Phase.CONNECTED)
                val otherRules = com.mikubox.mihomo.core.MihomoCore.rules()
                check(otherRules.isNotEmpty() && otherRules.none { it.type.equals("AND", true) }) {
                    "Expected non-empty rules without AND after switching to unscripted profile, got: $otherRules"
                }
                runOnMainSync { VpnController.disconnect(context) }
                waitPhase(com.mikubox.mihomo.service.ConnectionStatus.Phase.DISCONNECTED)
                MihomoProfileStore.select(context, profile.id)
                runOnMainSync { VpnController.connect(context) }
                waitPhase(com.mikubox.mihomo.service.ConnectionStatus.Phase.CONNECTED)
                check(com.mikubox.mihomo.core.MihomoCore.rules().any { it.type.equals("AND", true) || it.payload == "18081" })
                // Repeated starts often reuse the same Android descriptor. Prove
                // that each session owns a live tunnel, not just a CONNECTED flag.
                repeat(3) {
                    runOnMainSync { VpnController.disconnect(context) }
                    waitPhase(com.mikubox.mihomo.service.ConnectionStatus.Phase.DISCONNECTED)
                    runOnMainSync { VpnController.connect(context) }
                    waitPhase(com.mikubox.mihomo.service.ConnectionStatus.Phase.CONNECTED)
                    probeNetwork("reconnect_${it + 1}")
                }
                output.putString("reconnect", "three stop/start cycles with independent UID DIRECT and relay traffic PASS")
                output.putString("profile_switch", "bound script -> disabled script -> bound script PASS")
            }
            runOnMainSync { VpnController.disconnect(context) }
            val stopDeadline = System.nanoTime() + 10_000_000_000L
            while (com.mikubox.mihomo.service.ConnectionStatus.phase.value != com.mikubox.mihomo.service.ConnectionStatus.Phase.DISCONNECTED && System.nanoTime() < stopDeadline) Thread.sleep(100)
            check(com.mikubox.mihomo.service.ConnectionStatus.phase.value == com.mikubox.mihomo.service.ConnectionStatus.Phase.DISCONNECTED) { "VPN did not stop" }
            output.putString("stream", output.keySet().joinToString("\n") { "$it=${output.getString(it)}" })
            finish(android.app.Activity.RESULT_OK, output)
        } catch (failure: Throwable) {
            disconnectQuietly()
            output.putString("stream", failure.stackTraceToString())
            finish(android.app.Activity.RESULT_CANCELED, output)
        }
    }
}
