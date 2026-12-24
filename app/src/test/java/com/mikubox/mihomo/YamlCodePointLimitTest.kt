package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import com.miku.ray.AppConfig
import com.miku.ray.fmt.ClashMetaFmt
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.server.ConfigDocument
import com.mikubox.mihomo.core.CoreOverrides
import com.mikubox.mihomo.core.MikuRayProfileDescription
import com.mikubox.mihomo.core.MikuRayRoutingMode
import com.mikubox.mihomo.core.NativeProfileProbe
import com.mikubox.mihomo.core.VpnRoutes
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.mikubox.mihomo.profile.MihomoSubscriptionDecoder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.yaml_limit_sandbox"],
)
class YamlCodePointLimitTest {
    private lateinit var context: Application

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        UiFeedbackShadowMmkv.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        UiFeedbackShadowMmkv.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun buildPaddedYaml(minBytes: Int): String {
        val header = """
            mode: rule
            authentication:
              - alice:pw
            tun:
              route-address:
                - 10.0.0.0/8
            proxies:
              - name: SingleNode
                type: ss
                server: example.com
                port: 443
                cipher: aes-128-gcm
                password: secret
            proxy-groups:
              - name: PROXY
                type: select
                proxies:
                  - SingleNode
            rules:
              - MATCH,PROXY
            x-padding: "
        """.trimIndent()
        val padLen = (minBytes - header.length).coerceAtLeast(1)
        return buildString(header.length + padLen + 4) {
            append(header)
            repeat(padLen) { append('a') }
            append("\"\n")
        }
    }

    @Test
    fun parsersAcceptValidYamlAboveDefaultThreeMibLimit() {
        val yaml = buildPaddedYaml(3 * 1024 * 1024 + 64 * 1024)
        assertTrue(yaml.length > 3 * 1024 * 1024)

        assertEquals(yaml.trim(), MihomoSubscriptionDecoder.toMihomoConfig(context, yaml))
        assertEquals(yaml.trim(), MihomoSubscriptionDecoder.toMihomoConfig(context, yaml, validateYamlSyntax = true))

        val options = MikuRayRoutingMode.configuredOptions(yaml).map { it.name }
        assertTrue("Expected PROXY in options: $options", "PROXY" in options)
        assertTrue("Expected SingleNode in options: $options", "SingleNode" in options)

        MmkvManager.encodeSettings(AppConfig.PREF_VPN_BYPASS_LAN, "0")
        assertEquals(listOf("10.0.0.0/8"), VpnRoutes.selected(context, yaml, ipv6 = false))

        val (_, target) = NativeProfileProbe.prepare(yaml, 17890)
        assertEquals("PROXY", target)

        val single = MikuRayProfileDescription.singleNode(yaml)
        assertNotNull("Expected single node description above 3 MiB", single)
        assertEquals("example.com", single?.server)

        MihomoProfileStore.create(context, "Large", yaml)
        assertEquals("alice" to "pw", CoreOverrides.proxyCredentials(context))

        val legacyParsed = ClashMetaFmt.parse(yaml, "sub")
        assertEquals(listOf("SingleNode"), legacyParsed.map { it.remarks })
    }

    @Test
    fun configDocumentAcceptsAboveEightMibAndEnforcesSixteenMibAndDuplicateLimits() {
        val yaml8 = buildPaddedYaml(8 * 1024 * 1024 + 64 * 1024)
        val parsed = ConfigDocument.parse(yaml8)
        assertEquals("rule", parsed["mode"])

        assertThrows(Exception::class.java) {
            ConfigDocument.parse("mode: rule\nmode: global\n")
        }

        val yamlOver16 = buildPaddedYaml(AppConfig.MAX_SUBSCRIPTION_BYTES.toInt() + 64 * 1024)
        assertThrows(Exception::class.java) {
            ConfigDocument.parse(yamlOver16)
        }
    }
}
