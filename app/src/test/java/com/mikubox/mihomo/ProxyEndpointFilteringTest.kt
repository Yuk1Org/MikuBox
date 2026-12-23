package com.mikubox.mihomo

import com.mikubox.mihomo.core.parseProxyEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class ProxyEndpointFilteringTest {
    @Test
    fun quicAndWireGuardRuntimeTypesAreExcludedCaseInsensitively() {
        val excluded = listOf("Hysteria2", "hysteria2", "hy2", "hysteria", "tuic", "wireguard", "WIREGUARD")
        excluded.forEach { type ->
            assertNull(
                "Expected $type to be excluded from raw TCP probes",
                parseProxyEndpoint("""{"address":"example.test:443","type":"$type"}"""),
            )
        }
    }

    @Test
    fun tcpCapableProxyReturnsHostAndPort() {
        assertEquals(
            "example.test" to 8443,
            parseProxyEndpoint("""{"address":"example.test:8443","type":"VLESS"}"""),
        )
        assertEquals(
            "2001:db8::1" to 443,
            parseProxyEndpoint("""{"address":"[2001:db8::1]:443","type":"Shadowsocks"}"""),
        )
    }
}
