package com.mikubox.mihomo

import android.app.Application
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.fmt.FmtBase
import com.miku.ray.fmt.SocksFmt
import com.miku.ray.fmt.WireguardFmt
import com.miku.ray.util.Utils
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class FmtParsingRegressionTest {

    @Test
    fun wireguardConfParsesBracketedIpv6AndIpv4Endpoints() {
        val ipv6Conf = """
            [Interface]
            PrivateKey = privkey
            Address = 10.0.0.2/32

            [Peer]
            PublicKey = pubkey
            Endpoint = [2001:db8::1]:51820
        """.trimIndent()
        val ipv6Item = WireguardFmt.parseWireguardConfFile(ipv6Conf)
        assertEquals("2001:db8::1", ipv6Item.server)
        assertEquals("51820", ipv6Item.serverPort)

        val ipv6NoPortConf = ipv6Conf.replace("[2001:db8::1]:51820", "[2001:db8::1]")
        val ipv6NoPort = WireguardFmt.parseWireguardConfFile(ipv6NoPortConf)
        assertEquals("2001:db8::1", ipv6NoPort.server)
        assertEquals("", ipv6NoPort.serverPort)

        val ipv4Conf = ipv6Conf.replace("[2001:db8::1]:51820", "198.51.100.7:51820")
        val ipv4Item = WireguardFmt.parseWireguardConfFile(ipv4Conf)
        assertEquals("198.51.100.7", ipv4Item.server)
        assertEquals("51820", ipv4Item.serverPort)
    }

    @Test
    fun fmtBaseGetQueryParamHandlesFlagsEmptySegmentsAndEmbeddedEquals() {
        val uri = URI("wireguard://priv@198.51.100.7:51820?publickey=abc123=&extra=a=b&insecure&&")
        val params = FmtBase().getQueryParam(uri)
        assertEquals("abc123=", params["publickey"])
        assertEquals("a=b", params["extra"])
        assertEquals("", params["insecure"])
        assertEquals(3, params.size)
    }

    @Test
    fun socksFmtToUriDoesNotEncodeNullPasswordAsLiteralNull() {
        val item = ProfileItem.create(EConfigType.SOCKS).apply {
            remarks = "S"
            server = "proxy.example"
            serverPort = "1080"
            username = "alice"
            password = null
        }
        val uri = SocksFmt.toUri(item)
        val encodedUserInfo = uri.substringBefore('@')
        assertEquals("alice:", Utils.decode(Utils.decodeURIComponent(encodedUserInfo)))

        item.password = "pw"
        val withPass = SocksFmt.toUri(item).substringBefore('@')
        assertEquals("alice:pw", Utils.decode(Utils.decodeURIComponent(withPass)))
    }
}
