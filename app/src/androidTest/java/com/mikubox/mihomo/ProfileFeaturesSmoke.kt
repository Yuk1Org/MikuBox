package com.mikubox.mihomo

import android.app.Instrumentation
import android.os.Bundle
import com.miku.ray.AppConfig
import com.miku.ray.handler.MmkvManager
import com.mikubox.mihomo.core.MikuRayProfileSync
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.mikubox.mihomo.profile.ProfileGroups
import com.mikubox.mihomo.profile.ProfileRouting
import com.mikubox.mihomo.service.ConnectionStatus
import com.mikubox.mihomo.service.VpnController

/** Device checks exercise the MMKV mirror and the running native rule table. */
object ProfileFeaturesSmoke {
    fun run(test: Instrumentation): Bundle {
        val context = test.targetContext
        MmkvManager.encodeSettings("pref_mikubox_welcome_completed", true)
        MmkvManager.encodeSettings(AppConfig.PREF_SHOW_SPLASH, false)
        MmkvManager.encodeSettings(AppConfig.PREF_VPN_BYPASS_LAN, "2")
        val group = ProfileGroups.create(context, "QA ${System.currentTimeMillis()}")
        val profile = MihomoProfileStore.create(context, "可视化编辑测试", """
            mixed-port: 10808
            mode: rule
            dns: {enable: true, nameserver: [system]}
            proxies: [{name: QA-RELAY, type: http, server: 10.0.2.2, port: 18083}]
            proxy-groups: [{name: Proxy, type: select, proxies: [QA-RELAY, DIRECT]}]
            rules: ['DOMAIN,example.com,REJECT', 'DST-PORT,18082,Proxy', 'MATCH,DIRECT']
            x-test: {preserved: true}
        """.trimIndent())
        MikuRayProfileSync.sync(context)
        check(profile.id in MmkvManager.decodeServerList(AppConfig.DEFAULT_SUBSCRIPTION_ID))
        MihomoProfileStore.update(context, profile.copy(groupId = group.id))
        repeat(2) { MikuRayProfileSync.sync(context) }
        check(profile.id in MmkvManager.decodeServerList(group.id))
        check(profile.id !in MmkvManager.decodeServerList(AppConfig.DEFAULT_SUBSCRIPTION_ID))
        check(MmkvManager.decodeSubscription(group.id)?.remarks == group.name)
        MihomoProfileStore.select(context, profile.id)
        ProfileRouting.setPolicy(context, profile.id, "REJECT", false)
        fun waitPhase(phase: ConnectionStatus.Phase) {
            val end = System.nanoTime() + 30_000_000_000L
            while (ConnectionStatus.phase.value != phase && System.nanoTime() < end) Thread.sleep(100)
            check(ConnectionStatus.phase.value == phase) { "Expected $phase, got ${ConnectionStatus.phase.value}" }
        }
        try {
            test.runOnMainSync { VpnController.connect(context) }
            waitPhase(ConnectionStatus.Phase.CONNECTED)
            val rules = com.mikubox.mihomo.core.MihomoCore.rules()
            check(rules.none { it.target == "REJECT" })
            check(rules.any { it.target == "Proxy" })
            // A deliberate disconnect must leave it disconnected.
            test.runOnMainSync { VpnController.disconnect(context) }
            waitPhase(ConnectionStatus.Phase.DISCONNECTED)
            ProfileRouting.setEnabled(context, profile.id, false)
            test.runOnMainSync { VpnController.connect(context) }
            waitPhase(ConnectionStatus.Phase.CONNECTED)
            val disabledRules = com.mikubox.mihomo.core.MihomoCore.rules()
            check(disabledRules.isNotEmpty() && disabledRules.all { it.target == "DIRECT" }) {
                "Expected non-empty DIRECT-only rules when profile routing is disabled, got: $disabledRules"
            }
            test.runOnMainSync { VpnController.disconnect(context) }
            waitPhase(ConnectionStatus.Phase.DISCONNECTED)
            ProfileRouting.setEnabled(context, profile.id, true)
            ProfileRouting.setPolicy(context, profile.id, "REJECT", true)
            check(MihomoProfileStore.selected(context)?.config == profile.config)
            com.mikubox.mihomo.core.MikuRayProfiles.deleteGroup(group.id)
            repeat(2) { MikuRayProfileSync.sync(context) }
            check(MmkvManager.decodeSubscription(group.id) == null)
            check(profile.id in MmkvManager.decodeServerList(AppConfig.DEFAULT_SUBSCRIPTION_ID))
            check(MihomoProfileStore.selected(context)?.id == profile.id)
            check(MihomoProfileStore.selected(context)?.config == profile.config)
            val subUrl = "http://10.0.2.2:18081/sub/qa"
            val probe = java.net.URL(subUrl).openConnection(java.net.Proxy.NO_PROXY) as java.net.HttpURLConnection
            val needsSeed = try {
                probe.requestMethod = "GET"
                probe.connectTimeout = 5000
                probe.readTimeout = 5000
                if (probe.responseCode == 200) probe.inputStream.use { it.readBytes().isEmpty() } else true
            } finally {
                probe.disconnect()
            }
            if (needsSeed) {
                val subConfig = """
                    mixed-port: 10808
                    dns: {enable: true, nameserver: [system]}
                    proxies: [{name: SUB-LOCAL, type: direct}]
                    rules: ['MATCH,SUB-LOCAL']
                """.trimIndent()
                val payload = subConfig.toByteArray(Charsets.UTF_8)
                val conn = java.net.URL(subUrl).openConnection(java.net.Proxy.NO_PROXY) as java.net.HttpURLConnection
                try {
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(payload.size)
                    conn.connectTimeout = 5000
                    conn.readTimeout = 5000
                    conn.outputStream.use { it.write(payload) }
                    check(conn.responseCode == 200) { "Fixture /sub/qa seed failed: ${conn.responseCode}" }
                } finally {
                    conn.disconnect()
                }
            }
            val subscription = MihomoProfileStore.createSubscription(context, "Bootstrap QA", subUrl, 0, updateThroughProxy = true)
            com.mikubox.mihomo.profile.MihomoSubscriptionUpdater.update(context, subscription)
            check(MihomoProfileStore.profiles(context).first { it.id == subscription.id }.let { it.config.isNotBlank() && it.updateThroughProxy })
            MikuRayProfileSync.sync(context)
        } finally {
            runCatching {
                test.runOnMainSync { VpnController.disconnect(context) }
                waitPhase(ConnectionStatus.Phase.DISCONNECTED)
            }
        }
        return Bundle().apply {
            putString("profileId", profile.id)
            putString("groupId", group.id)
            putString("stream", "PASS: MMKV group migration/idempotency, live policy and file rule switches, original YAML preservation, manual disconnect clears recovery, group deletion preserves profiles, initial proxy subscription bootstrap")
        }
    }
}
