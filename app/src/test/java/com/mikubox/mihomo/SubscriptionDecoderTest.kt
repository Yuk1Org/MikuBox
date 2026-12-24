package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.util.Base64
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.fmt.AnytlsFmt
import com.mikubox.mihomo.profile.MihomoSubscriptionDecoder
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.net.URLEncoder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class SubscriptionDecoderTest {
    private lateinit var context: Context

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
    }

    @Suppress("UNCHECKED_CAST")
    private fun decode(source: String): Map<String, Any?> {
        val yaml = MihomoSubscriptionDecoder.toMihomoConfig(context, source)
        val parsed = Yaml(SafeConstructor(LoaderOptions())).load<Any>(yaml)
        return parsed as Map<String, Any?>
    }

    @Suppress("UNCHECKED_CAST")
    private fun proxies(doc: Map<String, Any?>): List<Map<String, Any?>> =
        doc["proxies"] as List<Map<String, Any?>>

    @Suppress("UNCHECKED_CAST")
    private fun groupProxies(doc: Map<String, Any?>): List<String> =
        ((doc["proxy-groups"] as List<Map<String, Any?>>).single()["proxies"] as List<String>)

    private fun b64(text: String): String =
        Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    private fun b64Url(text: String, padding: Boolean = false): String {
        val flags = Base64.URL_SAFE or Base64.NO_WRAP or if (padding) 0 else Base64.NO_PADDING
        return Base64.encodeToString(text.toByteArray(Charsets.UTF_8), flags)
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    @Test
    fun deduplicatesCollidingProxyNamesSequentiallyAndUpdatesGroup() {
        val links = listOf(
            "socks5://10.0.0.1:1080#US",
            "socks5://10.0.0.2:1080#US",
            "socks5://10.0.0.3:1080#US",
        ).joinToString("\n")
        val doc = decode(links)
        val expected = listOf("US", "US 2", "US 3")
        assertEquals(expected, proxies(doc).map { it["name"] })
        assertEquals(expected, groupProxies(doc))
    }

    @Test
    fun deduplicatesAgainstExistingSuffixedName() {
        val links = listOf(
            "socks5://10.0.0.1:1080#US",
            "socks5://10.0.0.2:1080#US 2",
            "socks5://10.0.0.3:1080#US",
        ).joinToString("\n")
        val doc = decode(links)
        val expected = listOf("US", "US 2", "US 3")
        assertEquals(expected, proxies(doc).map { it["name"] })
        assertEquals(expected, groupProxies(doc))
    }

    @Test
    fun quotesStringScalarsThatLookLikeLiteralsAndHandlesNewlinesWhileKeepingTypedFields() {
        val links = listOf(
            "socks5://true:123456@example.com:1080#true",
            "socks5://false:null@example.com:1080#false",
            "socks5://null:false@example.com:1080#null",
            "socks5://yes:no@example.com:1080#123456",
            "socks5://line1%0Aline2:cr%0Dval@example.com:1080#node%0Aname%0Dhere",
            "vless://uuid-1@example.com:443?security=reality&sni=example.com&pbk=pk&sid=012345#sid",
        ).joinToString("\n")

        val doc = decode(links)
        val list = proxies(doc)

        assertEquals("true", list[0]["name"])
        assertEquals("true", list[0]["username"])
        assertEquals("123456", list[0]["password"])
        assertEquals(1080, list[0]["port"])

        assertEquals("false", list[1]["name"])
        assertEquals("false", list[1]["username"])
        assertEquals("null", list[1]["password"])

        assertEquals("null", list[2]["name"])
        assertEquals("null", list[2]["username"])
        assertEquals("false", list[2]["password"])

        assertEquals("123456", list[3]["name"])
        assertEquals("yes", list[3]["username"])
        assertEquals("no", list[3]["password"])

        assertEquals("node\nname\rhere", list[4]["name"])
        assertEquals("line1\nline2", list[4]["username"])
        assertEquals("cr\rval", list[4]["password"])

        assertEquals(true, list[5]["tls"])
        assertEquals(true, list[5]["udp"])
        assertEquals(443, list[5]["port"])
        @Suppress("UNCHECKED_CAST")
        val reality = list[5]["reality-opts"] as Map<String, Any?>
        assertEquals("012345", reality["short-id"])
    }

    @Test
    fun decodesUrlSafeBase64SubscriptionsWithAndWithoutPadding() {
        // Choose a payload whose standard Base64 contains '+' and '/' and needs '=' padding.
        val links = listOf(
            "socks5://198.51.100.1:1080#ab?>",
            "socks5://198.51.100.2:1081#>?",
        ).joinToString("\n")
        val unpadded = b64Url(links, padding = false)
        val padded = b64Url(links, padding = true)
        assertTrue("Expected '-' in URL-safe base64: $unpadded", unpadded.contains('-'))
        assertTrue("Expected '_' in URL-safe base64: $unpadded", unpadded.contains('_'))
        assertTrue("Expected '=' padding in padded base64: $padded", padded.contains('='))
        assertFalse(unpadded.contains('='))

        for (payload in listOf(unpadded, padded)) {
            val doc = decode(payload)
            assertEquals(listOf("ab?>", ">?"), proxies(doc).map { it["name"] })
            assertEquals(listOf(1080, 1081), proxies(doc).map { it["port"] })
        }
    }

    @Test
    fun anytlsDoesNotMapHpkpIntoClientFingerprintAndPreservesFp() {
        val links = listOf(
            "anytls://user:secret@jp.example:8443?sni=jp.example&alpn=h2,http/1.1&hpkp=sha256/AbCdEf123456=&insecure=1#PinOnly",
            "anytls://user:secret@us.example:8443?fp=chrome&hpkp=sha256/AbCdEf123456=#FpAndPin",
        ).joinToString("\n")
        val doc = decode(links)
        val pinOnly = proxies(doc)[0]
        assertNull(pinOnly["client-fingerprint"])
        assertEquals(true, pinOnly["skip-cert-verify"])
        assertEquals(listOf("h2", "http/1.1"), pinOnly["alpn"])
        assertEquals("jp.example", pinOnly["sni"])

        val fpAndPin = proxies(doc)[1]
        assertEquals("chrome", fpAndPin["client-fingerprint"])

        val item = ProfileItem.create(EConfigType.ANYTLS).apply {
            remarks = "JP"
            server = "jp.example"
            serverPort = "8443"
            password = "secret"
            sni = "jp.example"
            fingerPrint = "chrome"
            alpn = "h2,http/1.1"
            insecure = true
        }
        val uri = AnytlsFmt.toUri(item)
        assertTrue(uri, uri.contains("fp=chrome"))
        assertFalse(uri, uri.contains("hpkp="))
    }

    @Test
    fun shadowsocksStripsIpv6BracketsAndPreservesSip002PluginOptions() {
        val obfsLink = "ss://${b64("aes-256-gcm:pw123")}@[2001:db8::1]:8388/" +
            "?plugin=${enc("obfs-local;obfs=http;obfs-host=cdn.example.com")}#SS-IPv6"
        val v2rayLink = "ss://${b64("chacha20-ietf-poly1305:pw")}@ss.example:443" +
            "?plugin=${enc("v2ray-plugin;mode=websocket;host=ws.example;path=/ws;tls")}#SS-V2ray"
        val legacyLink = "ss://${b64("aes-128-gcm:pass@[2001:db8::2]:9000")}#SS-Legacy6"

        val list = proxies(decode(listOf(obfsLink, v2rayLink, legacyLink).joinToString("\n")))

        assertEquals("ss", list[0]["type"])
        assertEquals("2001:db8::1", list[0]["server"])
        assertEquals(8388, list[0]["port"])
        assertEquals("aes-256-gcm", list[0]["cipher"])
        assertEquals("pw123", list[0]["password"])
        assertEquals("obfs", list[0]["plugin"])
        assertEquals(mapOf("mode" to "http", "host" to "cdn.example.com"), list[0]["plugin-opts"])

        assertEquals("v2ray-plugin", list[1]["plugin"])
        assertEquals(
            mapOf("mode" to "websocket", "host" to "ws.example", "path" to "/ws", "tls" to true),
            list[1]["plugin-opts"],
        )

        assertEquals("2001:db8::2", list[2]["server"])
        assertEquals(9000, list[2]["port"])
    }

    @Test
    fun shadowsocksRParsesIpv6HostsAndPreservesObfsAndProtoParams() {
        val bracketed = "[2001:db8::1]:8388:auth_aes128_md5:aes-256-cfb:tls1.2_ticket_auth:" +
            "${b64Url("secret")}/?obfsparam=${b64Url("cdn.example.com")}" +
            "&protoparam=${b64Url("123:abc")}&remarks=${b64Url("SSR-IPv6")}"
        val bare = "2001:db8::2:8389:origin:rc4-md5:plain:${b64Url("pw")}"

        val list = proxies(decode("ssr://${b64Url(bracketed)}\nssr://${b64Url(bare)}"))

        assertEquals("ssr", list[0]["type"])
        assertEquals("SSR-IPv6", list[0]["name"])
        assertEquals("2001:db8::1", list[0]["server"])
        assertEquals(8388, list[0]["port"])
        assertEquals("auth_aes128_md5", list[0]["protocol"])
        assertEquals("aes-256-cfb", list[0]["cipher"])
        assertEquals("tls1.2_ticket_auth", list[0]["obfs"])
        assertEquals("secret", list[0]["password"])
        assertEquals("cdn.example.com", list[0]["obfs-param"])
        assertEquals("123:abc", list[0]["protocol-param"])

        assertEquals("2001:db8::2", list[1]["server"])
        assertEquals(8389, list[1]["port"])
        assertEquals("pw", list[1]["password"])
    }

    @Test
    fun vmessPreservesTransportsFpAlpnInsecureAndDefaultsEmptyAid() {
        fun vmessLink(obj: JSONObject) = "vmess://${b64(obj.toString())}"

        val grpc = JSONObject()
            .put("ps", "VM-gRPC").put("add", "g.example").put("port", "443").put("id", "uuid-g")
            .put("aid", "").put("net", "grpc").put("path", "my.svc").put("host", "grpc.example")
            .put("tls", "tls").put("sni", "sni.example").put("fp", "chrome")
            .put("alpn", "h2,http/1.1").put("insecure", "1")
        val h2 = JSONObject()
            .put("ps", "VM-H2").put("add", "h2.example").put("port", "443").put("id", "uuid-h2")
            .put("net", "h2").put("path", "/h2").put("host", "a.example,b.example").put("tls", "tls")
        val http = JSONObject()
            .put("ps", "VM-HTTP").put("add", "h.example").put("port", "80").put("id", "uuid-h")
            .put("aid", "2").put("net", "http").put("path", "/p1,/p2").put("host", "h1.example,h2.example")
        val kcp = JSONObject()
            .put("ps", "VM-KCP").put("add", "k.example").put("port", "10000").put("id", "uuid-k")
            .put("aid", "").put("net", "kcp").put("type", "srtp").put("path", "my-seed")

        val list = proxies(decode(listOf(grpc, h2, http, kcp).joinToString("\n", transform = ::vmessLink)))

        assertEquals(0, list[0]["alterId"])
        assertEquals("grpc", list[0]["network"])
        assertEquals(mapOf("grpc-service-name" to "my.svc"), list[0]["grpc-opts"])
        assertEquals(true, list[0]["tls"])
        assertEquals("sni.example", list[0]["servername"])
        assertEquals("chrome", list[0]["client-fingerprint"])
        assertEquals(listOf("h2", "http/1.1"), list[0]["alpn"])
        assertEquals(true, list[0]["skip-cert-verify"])

        assertEquals(0, list[1]["alterId"])
        assertEquals("h2", list[1]["network"])
        assertEquals(mapOf("path" to "/h2", "host" to listOf("a.example", "b.example")), list[1]["h2-opts"])

        assertEquals(2, list[2]["alterId"])
        assertEquals("http", list[2]["network"])
        assertEquals(
            mapOf("path" to listOf("/p1", "/p2"), "headers" to mapOf("Host" to listOf("h1.example", "h2.example"))),
            list[2]["http-opts"],
        )

        assertEquals(0, list[3]["alterId"])
        assertEquals("mkcp", list[3]["network"])
        assertNull(list[3]["kcp-opts"])
        assertEquals(mapOf("header" to "srtp", "seed" to "my-seed"), list[3]["mkcp-opts"])
    }

    @Test
    fun trojanPreservesWsGrpcFpAlpnAndBothInsecureKeys() {
        val ws = "trojan://pw@t.example:443?sni=sni.example&type=ws&path=%2Fws&host=ws.example&fp=firefox&alpn=h2,http/1.1&insecure=1#TrojanWS"
        val grpc = "trojan://pw@t2.example:443?peer=peer.example&type=grpc&serviceName=svc&allowInsecure=1#TrojanGRPC"

        val list = proxies(decode("$ws\n$grpc"))

        assertEquals("trojan", list[0]["type"])
        assertEquals("sni.example", list[0]["sni"])
        assertEquals("ws", list[0]["network"])
        assertEquals(mapOf("path" to "/ws", "headers" to mapOf("Host" to "ws.example")), list[0]["ws-opts"])
        assertEquals("firefox", list[0]["client-fingerprint"])
        assertEquals(listOf("h2", "http/1.1"), list[0]["alpn"])
        assertEquals(true, list[0]["skip-cert-verify"])

        assertEquals("peer.example", list[1]["sni"])
        assertEquals("grpc", list[1]["network"])
        assertEquals(mapOf("grpc-service-name" to "svc"), list[1]["grpc-opts"])
        assertEquals(true, list[1]["skip-cert-verify"])
    }

    @Test
    fun vlessPreservesAlpnInsecureSpxHeaderTypeTransportsAndIgnoresEmptySecurity() {
        val plain = "vless://uuid@v.example:80?security=&type=tcp#Plain"
        val reality = "vless://uuid@v.example:443?security=reality&sni=www.example&fp=chrome&pbk=pub&sid=01ab&spx=%2Fspider&alpn=h2,http/1.1&insecure=1#Reality"
        val allowInsecure = "vless://uuid@v.example:443?security=tls&allowInsecure=1#AllowInsecure"
        val tcpHttp = "vless://uuid@v.example:80?security=none&type=tcp&headerType=http&host=h.example&path=%2Fp#TcpHttp"
        val httpUpgrade = "vless://uuid@v.example:443?security=tls&type=httpupgrade&host=hu.example&path=%2Fhu#HU"
        val xhttp = "vless://uuid@v.example:443?security=tls&type=xhttp&host=xh.example&path=%2Fxh&mode=packet-up#XHTTP"
        val kcp = "vless://uuid@v.example:443?security=none&type=kcp&headerType=srtp&seed=myseed#KCP"

        val list = proxies(decode(listOf(plain, reality, allowInsecure, tcpHttp, httpUpgrade, xhttp, kcp).joinToString("\n")))

        assertNull("Empty security= must not enable TLS", list[0]["tls"])

        assertEquals(true, list[1]["tls"])
        assertEquals("www.example", list[1]["servername"])
        assertEquals("chrome", list[1]["client-fingerprint"])
        assertEquals(
            mapOf("public-key" to "pub", "short-id" to "01ab", "spider-x" to "/spider"),
            list[1]["reality-opts"],
        )
        assertEquals(listOf("h2", "http/1.1"), list[1]["alpn"])
        assertEquals(true, list[1]["skip-cert-verify"])

        assertEquals(true, list[2]["skip-cert-verify"])

        assertEquals("http", list[3]["network"])
        assertEquals(
            mapOf("path" to listOf("/p"), "headers" to mapOf("Host" to listOf("h.example"))),
            list[3]["http-opts"],
        )

        assertEquals("ws", list[4]["network"])
        assertEquals(
            mapOf("path" to "/hu", "headers" to mapOf("Host" to "hu.example"), "v2ray-http-upgrade" to true),
            list[4]["ws-opts"],
        )

        assertEquals("xhttp", list[5]["network"])
        assertEquals(mapOf("path" to "/xh", "host" to "xh.example", "mode" to "packet-up"), list[5]["xhttp-opts"])

        assertNull(list[6]["network"])
        assertNull(list[6]["kcp-opts"])
        assertNull(list[6]["mkcp-opts"])
    }

    @Test
    fun vlessAndTrojanDropUnsupportedTransportsAndRootHeaderType() {
        val vlessTcpCustom = "vless://uuid@v.example:80?security=none&type=tcp&headerType=srtp#TcpCustom"
        val vlessMkcp = "vless://uuid@v.example:443?security=none&type=mkcp&headerType=srtp&seed=s#VlessMkcp"
        val trojanH2 = "trojan://pw@t.example:443?type=h2&path=%2Fh2&host=h.example#TrojanH2"
        val trojanKcp = "trojan://pw@t.example:443?type=kcp&headerType=srtp&seed=s#TrojanKcp"
        val trojanTcp = "trojan://pw@t.example:443?type=tcp&headerType=http&sni=&peer=peer.example#TrojanTcp"
        val anytlsFallback = "anytls://user:secret@a.example:443?fp=&fingerprint=chrome#AnytlsFallback"

        val list = proxies(
            decode(listOf(vlessTcpCustom, vlessMkcp, trojanH2, trojanKcp, trojanTcp, anytlsFallback).joinToString("\n")),
        )

        assertEquals("tcp", list[0]["network"])
        assertNull(list[0]["header-type"])

        assertNull(list[1]["network"])
        assertNull(list[1]["kcp-opts"])
        assertNull(list[1]["mkcp-opts"])

        assertNull(list[2]["network"])
        assertNull(list[2]["h2-opts"])

        assertNull(list[3]["network"])
        assertNull(list[3]["kcp-opts"])
        assertNull(list[3]["mkcp-opts"])

        assertEquals("tcp", list[4]["network"])
        assertNull(list[4]["header-type"])
        assertNull(list[4]["http-opts"])
        assertEquals("peer.example", list[4]["sni"])

        assertEquals("chrome", list[5]["client-fingerprint"])
    }

    @Test
    fun pluginOptsKeepDottedKeysFlatNormalizeBoolFlagsAndQuoteKeywordKeys() {
        val link = "ss://${b64("aes-256-gcm:pw")}@ss.example:443" +
            "?plugin=${enc("v2ray-plugin;a=1;a.b=2;tls=1;tls.x=y;mux=0;skip-cert-verify=1;on=v1;yes=v2;true=v3;null=v4;123=v5;0x10=v6;077=v7;off=v8;no=v9;false=v10;~=v11")}#PluginEdge"
        val node = proxies(decode(link)).single()

        @Suppress("UNCHECKED_CAST")
        val opts = node["plugin-opts"] as Map<String, Any?>
        assertTrue("All plugin-opts keys must remain String: ${opts.keys}", opts.keys.all { it is String })
        assertEquals("1", opts["a"])
        assertEquals("2", opts["a.b"])
        assertEquals(true, opts["tls"])
        assertEquals("y", opts["tls.x"])
        assertEquals(false, opts["mux"])
        assertEquals(true, opts["skip-cert-verify"])
        assertEquals("v1", opts["on"])
        assertEquals("v2", opts["yes"])
        assertEquals("v3", opts["true"])
        assertEquals("v4", opts["null"])
        assertEquals("v5", opts["123"])
        assertEquals("v6", opts["0x10"])
        assertEquals("v7", opts["077"])
        assertEquals("v8", opts["off"])
        assertEquals("v9", opts["no"])
        assertEquals("v10", opts["false"])
        assertEquals("v11", opts["~"])
    }

    @Test
    fun yamlEscapesC1NonCharactersAndUnpairedSurrogatesWhilePreservingEmojiPairs() {
        val special = "a\tb\"c\\d\u0085e\u2028f\u0080g\u009fh\ufffei\uffffj\uD800k\uDC00l"
        val emojiName = "🇭🇰 HK"
        // Encode lone surrogates as JSON \uXXXX escapes so UTF-8 Base64 encoding does not replace them with U+FFFD.
        val specialJson = """{"ps":"a\tb\"c\\d\u0085e\u2028f\u0080g\u009fh\ufffei\uffffj\uD800k\uDC00l","add":"s.example","port":"443","id":"uuid-s","net":"tcp"}"""
        val emojiJson = JSONObject()
            .put("ps", emojiName).put("add", "e.example").put("port", "443").put("id", "uuid-e")
            .put("net", "tcp")

        val source = "vmess://${b64(specialJson)}\nvmess://${b64(emojiJson.toString())}"
        val rawYaml = MihomoSubscriptionDecoder.toMihomoConfig(context, source)
        for (escaped in listOf("\\t", "\\\"", "\\\\", "\\u0085", "\\u2028", "\\u0080", "\\u009f", "\\ufffe", "\\uffff", "\\ud800", "\\udc00")) {
            assertTrue("Expected $escaped in YAML:\n$rawYaml", rawYaml.contains(escaped))
        }
        val list = proxies(decode(source))
        assertEquals(special, list[0]["name"])
        assertEquals(emojiName, list[1]["name"])
    }

    @Test
    fun vmessIgnoresExplicitJsonNullFieldsAndNormalizesOrRejectsPorts() {
        val nullsJson = JSONObject()
            .put("ps", JSONObject.NULL)
            .put("add", "nulls.example")
            .put("port", "0443")
            .put("id", "uuid-null")
            .put("aid", JSONObject.NULL)
            .put("scy", JSONObject.NULL)
            .put("net", JSONObject.NULL)
            .put("type", JSONObject.NULL)
            .put("host", JSONObject.NULL)
            .put("path", JSONObject.NULL)
            .put("tls", "tls")
            .put("sni", JSONObject.NULL)
            .put("fp", JSONObject.NULL)
            .put("alpn", JSONObject.NULL)
            .put("insecure", JSONObject.NULL)
        val node = proxies(decode("vmess://${b64(nullsJson.toString())}")).single()

        assertEquals("nulls.example", node["name"])
        assertEquals(443, node["port"])
        assertEquals(0, node["alterId"])
        assertEquals("auto", node["cipher"])
        assertNull(node["network"])
        assertNull(node["servername"])
        assertNull(node["client-fingerprint"])
        assertNull(node["alpn"])
        assertNull(node["skip-cert-verify"])

        for (badPort in listOf<Any>("abc", "0", "70000", JSONObject.NULL)) {
            val bad = JSONObject()
                .put("ps", "Bad").put("add", "bad.example").put("port", badPort).put("id", "uuid-bad")
            assertThrows("Expected rejection for vmess port=$badPort", IllegalStateException::class.java) {
                decode("vmess://${b64(bad.toString())}")
            }
        }
    }

    @Test
    fun wireguardParsesLeadingZeroReservedAsDecimal() {
        val key = b64("01234567890123456789012345678901")
        val pub = b64("abcdefghijklmnopqrstuvwxyz012345")
        val valid = "wireguard://${enc(key)}@198.51.100.7:51820" +
            "?publickey=${enc(pub)}&address=${enc("172.16.0.2/32")}&mtu=01280&reserved=08,09,010#WGDec"
        val invalid = "wireguard://${enc(key)}@198.51.100.8:51820" +
            "?publickey=${enc(pub)}&address=${enc("172.16.0.2/32")}&reserved=08,bad,1,2#WGBad"

        val list = proxies(decode("$valid\n$invalid"))
        assertEquals(1280, list[0]["mtu"])
        assertEquals(listOf(8, 9, 10), list[0]["reserved"])
        assertNull(list[1]["reserved"])
    }

    @Test
    fun uriDecodersParseBracketedIpv6HostsAndPorts() {
        val key = b64("01234567890123456789012345678901")
        val pub = b64("abcdefghijklmnopqrstuvwxyz012345")
        val links = listOf(
            "wireguard://${enc(key)}@[2001:db8::1]:51820?publickey=${enc(pub)}&address=${enc("172.16.0.2/32")}#WG6",
            "vless://uuid@[2001:db8::2]:8443?security=tls#VL6",
            "trojan://pw@[2001:db8::3]:9443#TR6",
            "hy2://pw@[2001:db8::4]:10443#HY26",
            "anytls://user:pw@[2001:db8::5]:11443#AT6",
            "tuic://uuid:pw@[2001:db8::6]:12443#TU6",
            "socks5://user:pw@[2001:db8::7]:1081#S6",
            "socks5://[2001:db8::8]#S6Default",
        ).joinToString("\n")

        val list = proxies(decode(links))
        assertEquals(
            listOf(
                "2001:db8::1" to 51820,
                "2001:db8::2" to 8443,
                "2001:db8::3" to 9443,
                "2001:db8::4" to 10443,
                "2001:db8::5" to 11443,
                "2001:db8::6" to 12443,
                "2001:db8::7" to 1081,
                "2001:db8::8" to 1080,
            ),
            list.map { it["server"] to it["port"] },
        )
    }

    @Test
    fun hysteria1MapsStandardPeerObfsModeAndObfsParamToMihomoFields() {
        val links = listOf(
            "hysteria://pw@hy1.example.com:8443?peer=hy1.example.com&upmbps=20%20Mbps&downmbps=80%20Mbps&obfs=xplus&obfsParam=hy1-obfs#HY1",
            "hysteria://pw@hy1b.example.com:8443?sni=sni.hy1b.example.com&obfs=legacy-key&protocol=faketcp#HY1Legacy",
        ).joinToString("\n")
        val list = proxies(decode(links))

        assertEquals("hysteria", list[0]["type"])
        assertEquals("hy1.example.com", list[0]["sni"])
        assertEquals("20 Mbps", list[0]["up"])
        assertEquals("80 Mbps", list[0]["down"])
        assertEquals("hy1-obfs", list[0]["obfs"])
        assertNull(list[0]["obfs-protocol"])

        assertEquals("sni.hy1b.example.com", list[1]["sni"])
        assertEquals("legacy-key", list[1]["obfs"])
        assertEquals("faketcp", list[1]["protocol"])
        assertNull(list[1]["obfs-protocol"])
    }

    @Test
    fun hysteria2PreservesObfsPortsPinAndAlpn() {
        val link = "hy2://pw@hy.example:443?sni=hy.example&obfs=salamander&obfs-password=obfspw" +
            "&mport=10000-20000&pinSHA256=AA:BB:CC&alpn=h3&insecure=1#HY2"
        val node = proxies(decode(link)).single()

        assertEquals("hysteria2", node["type"])
        assertEquals("pw", node["password"])
        assertEquals("hy.example", node["sni"])
        assertEquals("salamander", node["obfs"])
        assertEquals("obfspw", node["obfs-password"])
        assertEquals("10000-20000", node["ports"])
        assertEquals("AA:BB:CC", node["fingerprint"])
        assertEquals(listOf("h3"), node["alpn"])
        assertEquals(true, node["skip-cert-verify"])
    }

    @Test
    fun tuicPreservesCongestionControlUdpRelayModeAlpnAndDisableSni() {
        val links = listOf(
            "tuic://uuid123:pass123@tuic.example:443?sni=tuic.example&congestion_control=bbr&udp_relay_mode=native&alpn=h3&disable_sni=1&allow_insecure=1#TUIC",
            "tuic://uuid456:pass456@tuic2.example:443?disable_sni=0#TUIC2",
        ).joinToString("\n")
        val list = proxies(decode(links))

        assertEquals("tuic", list[0]["type"])
        assertEquals("uuid123", list[0]["uuid"])
        assertEquals("pass123", list[0]["password"])
        assertEquals("tuic.example", list[0]["sni"])
        assertEquals("bbr", list[0]["congestion-controller"])
        assertEquals("native", list[0]["udp-relay-mode"])
        assertEquals(listOf("h3"), list[0]["alpn"])
        assertEquals(true, list[0]["disable-sni"])
        assertEquals(true, list[0]["skip-cert-verify"])

        assertEquals(false, list[1]["disable-sni"])
    }

    @Test
    fun basicProtocolsUseStandardDefaultPortsAndHttpsEmitsTls() {
        val links = listOf(
            "socks://10.0.0.1#SocksDefault",
            "socks5://10.0.0.2#Socks5Default",
            "http://10.0.0.3#HttpDefault",
            "https://10.0.0.4#HttpsDefault",
            "ssh://user:pw@10.0.0.5#SshDefault",
        ).joinToString("\n")
        val list = proxies(decode(links))

        assertEquals("socks5", list[0]["type"])
        assertEquals(1080, list[0]["port"])

        assertEquals("socks5", list[1]["type"])
        assertEquals(1080, list[1]["port"])

        assertEquals("http", list[2]["type"])
        assertEquals(80, list[2]["port"])
        assertNull(list[2]["tls"])

        assertEquals("http", list[3]["type"])
        assertEquals(443, list[3]["port"])
        assertEquals(true, list[3]["tls"])

        assertEquals("ssh", list[4]["type"])
        assertEquals(22, list[4]["port"])
        assertEquals("user", list[4]["username"])
        assertEquals("pw", list[4]["password"])
    }
}
