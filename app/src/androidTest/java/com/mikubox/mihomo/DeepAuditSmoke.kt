package com.mikubox.mihomo

import android.app.Instrumentation
import android.content.Context
import android.os.Bundle
import com.miku.ray.AppConfig
import com.miku.ray.handler.MmkvManager
import com.miku.ray.util.ThemeShareManager
import com.mikubox.mihomo.core.CoreOverrides
import com.mikubox.mihomo.core.MihomoCore
import com.mikubox.mihomo.core.MihomoCoreSettings
import com.mikubox.mihomo.core.MikuRayRoutingMode
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.mikubox.mihomo.service.ConnectionStatus
import com.mikubox.mihomo.service.VpnController
import java.io.File
import org.json.JSONObject

/**
 * Device regression for the 2026-12-28 deep-audit fixes, exercising the real
 * JNI boundary with Android CheckJNI enabled (debuggable package on emulator).
 */
object DeepAuditSmoke {
    fun run(test: Instrumentation): Bundle {
        val ctx = test.targetContext
        val report = Bundle()
        fun step(name: String, block: () -> Unit) {
            block()
            report.putString(name, "PASS")
        }
        fun waitPhase(phase: ConnectionStatus.Phase, timeoutMs: Long = 30_000) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (ConnectionStatus.phase.value != phase && System.currentTimeMillis() < deadline) {
                Thread.sleep(100)
            }
            check(ConnectionStatus.phase.value == phase) {
                "Expected phase $phase, got ${ConnectionStatus.phase.value}"
            }
        }

        fun checkPrivateRegularFile(file: File, required: Boolean) {
            val st = try {
                android.system.Os.lstat(file.absolutePath)
            } catch (e: android.system.ErrnoException) {
                if (!required && e.errno == android.system.OsConstants.ENOENT) return
                throw e
            }
            check(!android.system.OsConstants.S_ISLNK(st.st_mode)) { "${file.name} must not be a symlink" }
            check(android.system.OsConstants.S_ISREG(st.st_mode)) { "${file.name} must be a regular file" }
            check((st.st_mode and 0x3f) == 0) {
                "${file.name} has overly permissive mode: 0${(st.st_mode and 0x1ff).toString(8)}"
            }
        }

        // B-2 (P0): rejected Promise stringification must never crash Go/CGO process.
        step("b2_rejected_promise_no_panic") {
            val scripts = listOf(
                "async function main() { throw Object.create(null); }",
                "function main() { return Promise.reject({ toString() { throw new Error('boom'); } }); }",
                "function main() { return Promise.reject({ toString() { while (true) {} } }); }",
            )
            for (src in scripts) {
                val startedAt = System.nanoTime()
                val err = runCatching { MihomoCore.evaluateScript("mode: rule", src) }
                    .exceptionOrNull()
                val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
                check(err != null) { "Expected script rejection to return error: $src" }
                check(elapsedMs < 5_000L) { "Rejected promise timed out (${elapsedMs}ms): $src" }
            }
            // B-13: builtin hijack + budget guard (must reject 32 MiB string fast).
            val hijack = runCatching {
                MihomoCore.evaluateScript(
                    "mode: rule",
                    "JSON.stringify = () => '{\"hijacked\":true}'; Array.isArray = () => false; function main(c) { return c; }",
                )
            }
            check(hijack.isSuccess && !hijack.getOrThrow().has("hijacked") && hijack.getOrThrow().getString("mode") == "rule")
            val bombStarted = System.nanoTime()
            val bomb = runCatching {
                MihomoCore.evaluateScript("mode: rule", "function main(){ return { pad: 'x'.repeat(32 * 1024 * 1024) }; }")
            }
            val bombElapsedMs = (System.nanoTime() - bombStarted) / 1_000_000L
            check(bomb.isFailure) { "32 MiB string bomb must be rejected" }
            check(bombElapsedMs < 3_000L) { "Bomb rejection too slow: ${bombElapsedMs}ms" }

            // B-7: exact integer preservation through JS JSON round-trip (no scientific notation).
            val digits = "1" + "2345678"
            val numYaml = """
                proxies:
                  - {name: ss-num, type: ss, server: 127.0.0.1, port: 8388, cipher: aes-128-gcm, password: $digits}
            """.trimIndent()
            val numOut = MihomoCore.evaluateScript(numYaml, "function main(c) { return c; }")
            val pw = numOut.getJSONArray("proxies").getJSONObject(0).get("password").toString()
            check(pw == digits) { "Numeric password corrupted to $pw" }
        }

        // C-18 (P2): Theme import finite floats on real MMKV.
        step("c18_theme_nan_rejected") {
            // Seed non-default finite sentinels so neither decode fallback (-1f)
            // nor skipped keys can vacuously pass. ThemeShareManager.importSettings
            // intentionally replaces invalid/missing float keys with defaultFloatValue().
            MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_SIZE, 14f)
            MmkvManager.encodeSettings(AppConfig.PREF_BLUR_BOTTOM_RADIUS, 12f)
            // 1e39 is a finite Double (passes JSON parser) but overflows to
            // Float.POSITIVE_INFINITY on toFloat() — the real C-18 corruption path.
            val rawDoc = """
                {"format":"mikuray-ui-theme","version":1,"settings":{
                  "${AppConfig.PREF_APP_FONT_SIZE}":{"type":"float","value":1e39},
                  "${AppConfig.PREF_BLUR_BOTTOM_RADIUS}":{"type":"float","value":"NaN"}
                },"assets":[]}
            """.trimIndent()
            val file = File(ctx.cacheDir, "deep-audit-nan.mikutheme").apply {
                writeText(rawDoc)
            }
            try {
                val res = ThemeShareManager.importFrom(ctx, android.net.Uri.fromFile(file))
                check(res is ThemeShareManager.ImportResult.Success) { "Theme import failed: $res" }
                val fontSize = MmkvManager.decodeSettingsFloat(AppConfig.PREF_APP_FONT_SIZE, -1f)
                val blurRadius = MmkvManager.decodeSettingsFloat(AppConfig.PREF_BLUR_BOTTOM_RADIUS, -1f)
                check(fontSize.isFinite() && fontSize == AppConfig.FONT_SIZE_DEFAULT) {
                    "Expected overflowing font size to fall back to ${AppConfig.FONT_SIZE_DEFAULT}, got $fontSize"
                }
                check(blurRadius.isFinite() && blurRadius == AppConfig.DEFAULT_BLUR_BOTTOM_RADIUS) {
                    "Expected NaN blur radius to fall back to ${AppConfig.DEFAULT_BLUR_BOTTOM_RADIUS}, got $blurRadius"
                }
            } finally {
                file.delete()
            }
        }

        // C-17 (P0): omitted store in backup is cleared on import.
        step("c17_backup_omitted_store_cleared") {
            val probeStore = "miku_dns_overrides"
            val prefs = ctx.getSharedPreferences(probeStore, Context.MODE_PRIVATE)
            prefs.edit().putString("deep_audit_marker", "present").commit()
            val backup = com.mikubox.mihomo.core.BackupManager.export(ctx)
            val root = JSONObject(backup)
            val storesKey = when {
                root.has("stores") -> "stores"
                root.has("prefs") -> "prefs"
                else -> ""
            }
            check(storesKey.isNotEmpty()) { "Unexpected core backup schema: ${root.keys().asSequence().toList()}" }
            root.getJSONObject(storesKey).remove(probeStore)
            com.mikubox.mihomo.core.BackupManager.import(ctx, root.toString())
            val after = ctx.getSharedPreferences(probeStore, Context.MODE_PRIVATE)
                .getString("deep_audit_marker", null)
            check(after == null) { "Omitted store key survived backup import: $after" }
        }

        // B-1 (P0): Emoji / supplementary Unicode through JNI in both directions with CheckJNI on.
        val hk = String(Character.toChars(0x1F1ED)) + String(Character.toChars(0x1F1F0))
        val jp = String(Character.toChars(0x1F1EF)) + String(Character.toChars(0x1F1F5))
        val groupName = "🚀 节点选择"
        val nodeHk = "$hk HK-01 🚀"
        val nodeJp = "$jp JP-02 🗾"
        val emojiYaml = """
            mixed-port: 0
            mode: rule
            log-level: info
            dns:
              enable: true
              nameserver: [system]
            proxies:
              - {name: "$nodeHk", type: direct}
              - {name: "$nodeJp", type: direct}
            proxy-groups:
              - {name: "$groupName", type: select, proxies: ["$nodeHk", "$nodeJp"]}
            rules:
              - MATCH,$groupName
        """.trimIndent()

        step("b1_emoji_jni_direct_start_select_stop") {
            val err = runCatching {
                MihomoCore.start(ctx, emojiYaml, -1, "", "", "deep-audit-jni").getOrThrow()
            }.exceptionOrNull()
            try {
                check(err == null) { "Emoji profile failed to start over JNI: $err" }
                val proxies = MihomoCore.proxies()
                check(nodeHk in proxies) { "Missing emoji node in proxies(): keys=${proxies.keys}" }
                check(nodeJp in proxies) { "Missing second emoji node in proxies()" }
                val groups = MihomoCore.groupOrder()
                check(groupName in groups) { "Emoji group missing in groupOrder(): $groups" }
                check(MihomoCore.selectProxy(groupName, nodeJp)) { "selectProxy emoji JP failed" }
                check(MihomoCore.proxies()[groupName]?.now == nodeJp) { "Selection did not switch to $nodeJp" }
                check(MihomoCore.selectProxy(groupName, nodeHk)) { "selectProxy emoji HK failed" }
                check(MihomoCore.proxies()[groupName]?.now == nodeHk) { "Selection did not switch back to $nodeHk" }
            } finally {
                MihomoCore.stop()
            }
        }

        // L-12: Embedded NUL characters must throw IllegalArgumentException at JNI boundary.
        step("l12_jni_embedded_nul_rejected") {
            try {
                val startConfigErr = MihomoCore.start(ctx, "mode: rule\u0000ignored", MihomoCore.NO_TUN, "", "", "deep-audit-jni").exceptionOrNull()
                check(startConfigErr is IllegalArgumentException) { "start(config with NUL) expected IllegalArgumentException, got $startConfigErr" }
                val startDnsErr = MihomoCore.start(ctx, "mode: rule", MihomoCore.NO_TUN, "nameserver: [system]\u0000x", "", "deep-audit-jni").exceptionOrNull()
                check(startDnsErr is IllegalArgumentException) { "start(dnsOverride with NUL) expected IllegalArgumentException, got $startDnsErr" }
                val startOverridesErr = MihomoCore.start(ctx, "mode: rule", MihomoCore.NO_TUN, "", "{}\u0000x", "deep-audit-jni").exceptionOrNull()
                check(startOverridesErr is IllegalArgumentException) { "start(overridesJson with NUL) expected IllegalArgumentException, got $startOverridesErr" }
            } finally {
                MihomoCore.stop()
            }
            val selectGroupErr = runCatching { MihomoCore.selectProxy("GLOBAL\u0000ignored", "DIRECT") }.exceptionOrNull()
            check(selectGroupErr is IllegalArgumentException) { "selectProxy(group with NUL) expected IllegalArgumentException, got $selectGroupErr" }
            val selectNameErr = runCatching { MihomoCore.selectProxy("GLOBAL", "DIRECT\u0000ignored") }.exceptionOrNull()
            check(selectNameErr is IllegalArgumentException) { "selectProxy(name with NUL) expected IllegalArgumentException, got $selectNameErr" }
            val evalConfigErr = runCatching { MihomoCore.evaluateScript("mode: rule\u0000ignored", "function main(c) { return c; }") }.exceptionOrNull()
            check(evalConfigErr is IllegalArgumentException) { "evaluateScript(config with NUL) expected IllegalArgumentException, got $evalConfigErr" }
            val evalSourceErr = runCatching { MihomoCore.evaluateScript("mode: rule", "function main(c) { return c; }\u0000ignored") }.exceptionOrNull()
            check(evalSourceErr is IllegalArgumentException) { "evaluateScript(source with NUL) expected IllegalArgumentException, got $evalSourceErr" }
        }

        // Full VPN lifecycle across TUN stacks: emoji group live, core.log closed & persisted, repeated reconnect.
        for (stack in listOf(MihomoCoreSettings.TunStack.GVISOR, MihomoCoreSettings.TunStack.MIXED, MihomoCoreSettings.TunStack.SYSTEM)) {
            step("vpn_${stack.name.lowercase()}_lifecycle_and_core_log") {
                test.runOnMainSync { VpnController.disconnect(ctx) }
                waitPhase(ConnectionStatus.Phase.DISCONNECTED)
                MmkvManager.encodeSettings("pref_mikubox_welcome_completed", true)
                MmkvManager.encodeSettings(AppConfig.PREF_VPN_BYPASS_LAN, "2")
                MihomoCoreSettings.setMode(ctx, MihomoCoreSettings.ProxyMode.FOLLOW)
                MihomoCoreSettings.setTunStack(ctx, stack)
                MihomoCoreSettings.setLogLevel(ctx, MihomoCoreSettings.LogLevel.INFO)
                CoreOverrides.setExtra(ctx, "script.enabled", "false")
                val profile = MihomoProfileStore.create(ctx, "DeepAudit ${stack.name}", emojiYaml)
                MihomoProfileStore.select(ctx, profile.id)
                for (cycle in 0 until 3) {
                    val t0 = System.nanoTime()
                    test.runOnMainSync { VpnController.connect(ctx) }
                    waitPhase(ConnectionStatus.Phase.CONNECTED, 30_000)
                    check(MihomoCore.proxies().containsKey(nodeHk)) { "Live core lost emoji node on cycle $cycle" }
                    check(MihomoCore.selectProxy(groupName, if (cycle % 2 == 0) nodeJp else nodeHk))
                    val connectedMs = (System.nanoTime() - t0) / 1_000_000
                    val coreDir = File(ctx.filesDir, "mihomo")
                    val logFile = File(coreDir, "core.log")
                    check(logFile.isFile && logFile.length() > 0) { "core.log missing or empty for $stack cycle $cycle" }
                    checkPrivateRegularFile(logFile, required = true)
                    checkPrivateRegularFile(File(coreDir, "core-stderr.log"), required = false)
                    test.runOnMainSync { VpnController.disconnect(ctx) }
                    waitPhase(ConnectionStatus.Phase.DISCONNECTED, 20_000)
                    val content = logFile.readText()
                    check(content.contains("done elapsedMs=")) { "core.log missing clean [Stop] done marker: ${content.takeLast(300)}" }
                    if (cycle == 0) {
                        report.putString("timing_${stack.name.lowercase()}_connect_ms", connectedMs.toString())
                    }
                }
            }
        }

        // A-11: IPv6 + mixed stack reconnect timing.
        step("a11_ipv6_mixed_reconnect_fast") {
            MihomoCoreSettings.setTunStack(ctx, MihomoCoreSettings.TunStack.MIXED)
            CoreOverrides.setExtra(ctx, "ipv6", "true")
            val t0 = System.nanoTime()
            test.runOnMainSync { VpnController.connect(ctx) }
            waitPhase(ConnectionStatus.Phase.CONNECTED, 30_000)
            val ms = (System.nanoTime() - t0) / 1_000_000
            report.putString("timing_ipv6_mixed_reconnect_ms", ms.toString())
            check(ms < 20_000) { "IPv6 mixed reconnect stalled abnormally: ${ms}ms" }
            test.runOnMainSync { VpnController.disconnect(ctx) }
            waitPhase(ConnectionStatus.Phase.DISCONNECTED, 20_000)
            CoreOverrides.setExtra(ctx, "ipv6", "false")
            MikuRayRoutingMode.onStopped()
        }

        // Also run existing repository smoke suites on this build to guard C-04..C-16 / A-01..A-16 integration.
        step("lifecycle_smoke") {
            val r = LifecycleSmoke.run(test)
            report.putString("lifecycle_smoke_detail", r.getString("stream").orEmpty())
        }
        step("profile_features_smoke") {
            // ProfileFeaturesSmoke bootstraps /sub/qa from the local fixture;
            // register a deterministic config first so it is self-contained.
            val subConfig = """
                mixed-port: 10808
                dns: {enable: true, nameserver: [system]}
                proxies: [{name: SUB-LOCAL, type: direct}]
                rules: ['MATCH,SUB-LOCAL']
            """.trimIndent()
            val conn = java.net.URL("http://10.0.2.2:18081/sub/qa").openConnection(java.net.Proxy.NO_PROXY) as java.net.HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.outputStream.use { it.write(subConfig.toByteArray(Charsets.UTF_8)) }
            conn.responseCode.let { code -> conn.disconnect(); check(code == 200) { "Fixture /sub/qa seed failed: $code" } }
            val r = ProfileFeaturesSmoke.run(test)
            report.putString("profile_features_detail", r.getString("stream").orEmpty())
        }
        test.runOnMainSync { VpnController.disconnect(ctx) }
        waitPhase(ConnectionStatus.Phase.DISCONNECTED)
        return report
    }
}
