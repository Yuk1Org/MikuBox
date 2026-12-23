package com.mikubox.mihomo.profile

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import com.mikubox.mihomo.R
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/** Converts the common non-UI subscription formats used by UwU into Mihomo YAML. */
object MihomoSubscriptionDecoder {

    private const val PROXY_GROUP = "PROXY"

    /**
     * Converts [source] into a Mihomo configuration.
     *
     * [validateYamlSyntax] is for the profile editor, whose input is expected to
     * be a YAML document: when the text fails even snakeyaml, the link fallback
     * below would only mask the real problem behind "No Mihomo-compatible proxy
     * links", so the parser's own message (with its line information) is raised
     * instead. Subscription import/refresh callers keep the default: a link
     * list is a legal payload there and must keep parsing as one.
     */
    fun toMihomoConfig(context: Context, source: String, validateYamlSyntax: Boolean = false): String {
        val text = source.trim().removePrefix("\uFEFF")
        if (isMihomoConfig(text)) return text

        // Some providers Base64-encode the whole Mihomo/Clash YAML, not a link list.
        val decoded = if (text.contains("://")) text else decodeBase64Subscription(text)
        if (isMihomoConfig(decoded)) return decoded

        if (validateYamlSyntax) {
            yamlParseFailure(text)?.let { message ->
                error(context.getString(com.miku.ray.R.string.mihomo_yaml_parse_failed, message))
            }
        }

        val links = decoded
            .lineSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .toList()
        check(links.isNotEmpty()) { context.getString(R.string.error_subscription_empty) }
        val proxies = links.mapNotNull(::parseLink).dedupeNames()
        check(proxies.isNotEmpty()) {
            context.getString(R.string.error_no_compatible_proxy_links)
        }
        return buildString {
            appendLine("mode: rule")
            appendLine("proxies:")
            proxies.forEach { append(it) }
            appendLine("proxy-groups:")
            appendLine("  - name: $PROXY_GROUP")
            appendLine("    type: select")
            appendLine("    proxies:")
            proxies.forEach { appendLine("      - ${it.name.yaml()}") }
            appendLine("rules:")
            appendLine("  - MATCH,$PROXY_GROUP")
        }
    }

    private fun isMihomoConfig(text: String): Boolean {
        val document = runCatching {
            org.yaml.snakeyaml.Yaml(org.yaml.snakeyaml.constructor.SafeConstructor(
                org.yaml.snakeyaml.LoaderOptions())).load<Any>(text)
        }.getOrNull() as? Map<*, *> ?: return false
        return document.keys.any { it in setOf("proxies", "proxy-providers", "proxy-groups",
            "rules", "rule-providers", "dns", "mixed-port", "mode") }
    }

    /**
     * Strict snakeyaml pass for the editor path: null when the text parses at
     * all (valid YAML that simply is not a Mihomo config keeps falling through
     * to link parsing), otherwise the parser's message. Line information comes
     * from snakeyaml itself and is authoritative for this check only.
     */
    private fun yamlParseFailure(text: String): String? = runCatching {
        org.yaml.snakeyaml.Yaml(org.yaml.snakeyaml.constructor.SafeConstructor(
            org.yaml.snakeyaml.LoaderOptions())).load<Any>(text)
        null
    }.getOrElse { e -> e.message?.takeIf(String::isNotBlank) ?: e.javaClass.simpleName }

    private fun decodeBase64Subscription(text: String): String =
        decodeBase64Bytes(text)?.toString(StandardCharsets.UTF_8) ?: text

    private fun parseLink(link: String): ProxyYaml? = when {
        link.startsWith("ss://", true) -> shadowsocks(link)
        link.startsWith("ssr://", true) -> shadowsocksR(link)
        link.startsWith("vmess://", true) -> vmess(link)
        link.startsWith("vless://", true) -> vless(link)
        link.startsWith("trojan://", true) -> trojan(link)
        link.startsWith("hy2://", true) || link.startsWith("hysteria2://", true) -> hysteria2(link)
        link.startsWith("hysteria://", true) || link.startsWith("hy://", true) -> hysteria(link)
        link.startsWith("tuic://", true) -> tuic(link)
        link.startsWith("anytls://", true) -> anytls(link)
        link.startsWith("wireguard://", true) -> wireguard(link)
        link.startsWith("socks://", true) || link.startsWith("socks5://", true) -> socks(link)
        link.startsWith("http://", true) || link.startsWith("https://", true) -> http(link)
        link.startsWith("ssh://", true) -> ssh(link)
        else -> null
    }

    private fun shadowsocks(link: String): ProxyYaml? {
        val encodedOrUri = link.substringAfter("://")
        val fragment = encodedOrUri.substringAfter('#', "")
        val beforeFragment = encodedOrUri.substringBefore('#')
        val query = beforeFragment.substringAfter('?', "")
        val main = beforeFragment.substringBefore('?')
        // Legacy form: the whole "method:password@host:port" is Base64. SIP002
        // form: only the "method:password" userinfo is Base64 (or plain but
        // percent-encoded), while the host stays readable.
        val decoded = if (main.contains('@')) {
            val plainUserInfo = runCatching { Uri.decode(main.substringBeforeLast('@')) }
                .getOrDefault(main.substringBeforeLast('@'))
            val userInfo = if (plainUserInfo.contains(':')) {
                plainUserInfo
            } else {
                base64(main.substringBeforeLast('@')) ?: plainUserInfo
            }
            "$userInfo@${main.substringAfterLast('@')}"
        } else {
            base64(main) ?: return null
        }
        val credentials = decoded.substringBeforeLast('@', "")
        val address = decoded.substringAfterLast('@', "").trimEnd('/')
        val method = credentials.substringBefore(':')
        val password = credentials.substringAfter(':', "")
        val host = address.substringBeforeLast(':', "").removeSurrounding("[", "]")
        val port = address.substringAfterLast(':', "").toIntOrNull() ?: return null
        if (method.isBlank() || password.isBlank() || host.isBlank()) return null
        val fields = mutableListOf(
            "server" to host, "port" to port.toString(), "cipher" to method, "password" to password,
        )
        applyShadowsocksPlugin(queryParam(query, "plugin"), fields)
        return ProxyYaml(name(decodeFragment(fragment), host), "ss", fields)
    }

    private fun applyShadowsocksPlugin(rawPlugin: String?, fields: MutableList<Pair<String, String>>) {
        val parts = rawPlugin?.split(';')?.map(String::trim)?.filter(String::isNotEmpty) ?: return
        val pluginName = parts.firstOrNull() ?: return
        val isObfs = pluginName == "obfs-local" || pluginName == "simple-obfs"
        fields += "plugin" to if (isObfs) "obfs" else pluginName
        parts.drop(1).forEach { part ->
            val eq = part.indexOf('=')
            val rawKey = (if (eq >= 0) part.substring(0, eq) else part).trim()
            if (rawKey.isEmpty()) return@forEach
            val value = if (eq >= 0) part.substring(eq + 1) else "true"
            val key = when {
                isObfs && rawKey == "obfs" -> "mode"
                isObfs && rawKey == "obfs-host" -> "host"
                else -> rawKey
            }
            fields += "plugin-opts.$key" to value
        }
    }

    private fun shadowsocksR(link: String): ProxyYaml? {
        val decoded = base64(link.substringAfter("://")) ?: return null
        val queryIdx = decoded.indexOf("/?").takeIf { it >= 0 } ?: decoded.indexOf('?')
        val main = if (queryIdx >= 0) decoded.substring(0, queryIdx) else decoded
        val rawQuery = if (queryIdx >= 0) {
            decoded.substring(queryIdx + if (decoded.startsWith("/?", queryIdx)) 2 else 1)
        } else {
            ""
        }
        val tokens = main.split(':')
        if (tokens.size < 6) return null
        val passwordB64 = tokens[tokens.size - 1]
        val obfs = tokens[tokens.size - 2]
        val cipher = tokens[tokens.size - 3]
        val protocol = tokens[tokens.size - 4]
        val port = tokens[tokens.size - 5]
        val host = tokens.subList(0, tokens.size - 5).joinToString(":").removeSurrounding("[", "]")
        if (host.isBlank() || port.toIntOrNull() == null) return null
        val params = Uri.parse("https://x/?$rawQuery")
        val fields = mutableListOf(
            "server" to host, "port" to port, "cipher" to cipher, "password" to (base64(passwordB64) ?: ""),
            "protocol" to protocol, "obfs" to obfs,
        )
        params.getQueryParameter("obfsparam")?.let(::base64)?.takeIf { it.isNotBlank() }
            ?.let { fields += "obfs-param" to it }
        params.getQueryParameter("protoparam")?.let(::base64)?.takeIf { it.isNotBlank() }
            ?.let { fields += "protocol-param" to it }
        return ProxyYaml(name(base64(params.getQueryParameter("remarks") ?: "") ?: "", host), "ssr", fields)
    }

    private fun vmess(link: String): ProxyYaml? {
        // One malformed line must not abort the whole import, so a payload that
        // is not JSON just skips the node.
        val objectJson = runCatching {
            JSONObject(base64(link.substringAfter("://")) ?: return null)
        }.getOrNull() ?: return null
        val host = objectJson.optString("add").trim()
        val port = objectJson.optString("port").trim()
        val uuid = objectJson.optString("id")
        if (host.isBlank() || port.isBlank() || uuid.isBlank()) return null
        val alterId = if (objectJson.isNull("aid")) {
            "0"
        } else {
            objectJson.optString("aid").trim().toIntOrNull()?.toString() ?: "0"
        }
        val fields = mutableListOf(
            "server" to host, "port" to port, "uuid" to uuid,
            "alterId" to alterId,
            "cipher" to objectJson.optString("scy", "auto").ifBlank { "auto" },
            "udp" to "true",
        )
        val lists = mutableListOf<Pair<String, List<String>>>()
        val network = objectJson.optString("net").trim()
        val headerType = objectJson.optString("type").trim().takeIf { it.isNotBlank() }
        val wsHost = objectJson.optString("host").takeIf { it.isNotBlank() }
        val path = objectJson.optString("path").takeIf { it.isNotBlank() }
        applyTransport(network, path, wsHost, path, headerType, null, fields, lists)
        if (objectJson.optString("tls").equals("tls", true)) {
            fields += "tls" to "true"
            // SNI defaults to the disguise host when present.
            objectJson.optString("sni").takeIf { it.isNotBlank() }?.let { fields += "servername" to it }
                ?: wsHost?.let { fields += "servername" to it }
            objectJson.optString("fp").takeIf { it.isNotBlank() }?.let { fields += "client-fingerprint" to it }
            splitCsv(objectJson.optString("alpn")).takeIf { it.isNotEmpty() }?.let { lists += "alpn" to it }
            parseOptionalFlag(objectJson.optString("insecure"))?.let { fields += "skip-cert-verify" to it.toString() }
        }
        return ProxyYaml(name(objectJson.optString("ps"), host), "vmess", fields, lists)
    }

    private fun vless(link: String): ProxyYaml? = standardV2ray(link, "vless")

    private fun trojan(link: String): ProxyYaml? {
        val uri = Uri.parse(link)
        val password = Uri.decode(uri.userInfo ?: return null)
        val host = uri.host?.removeSurrounding("[", "]") ?: return null
        val fields = mutableListOf(
            "server" to host, "port" to (uri.port.takeIf { it > 0 } ?: 443).toString(), "password" to password,
            "skip-cert-verify" to (allowInsecureFlag(uri) == true).toString(),
        )
        val lists = mutableListOf<Pair<String, List<String>>>()
        (uri.getQueryParameter("sni") ?: uri.getQueryParameter("peer"))?.takeIf { it.isNotBlank() }
            ?.let { fields += "sni" to it }
        uri.getQueryParameter("fp")?.takeIf { it.isNotBlank() }?.let { fields += "client-fingerprint" to it }
        splitCsv(uri.getQueryParameter("alpn")).takeIf { it.isNotEmpty() }?.let { lists += "alpn" to it }
        uri.getQueryParameter("type")?.takeIf { it.isNotBlank() }?.let { network ->
            applyTransport(
                network = network,
                path = uri.getQueryParameter("path")?.takeIf { it.isNotBlank() },
                host = uri.getQueryParameter("host")?.takeIf { it.isNotBlank() },
                serviceName = uri.getQueryParameter("serviceName")?.takeIf { it.isNotBlank() },
                headerType = uri.getQueryParameter("headerType")?.takeIf { it.isNotBlank() },
                mode = uri.getQueryParameter("mode")?.takeIf { it.isNotBlank() },
                fields = fields,
                lists = lists,
            )
        }
        return ProxyYaml(name(uri.fragment, host), "trojan", fields, lists)
    }

    private fun standardV2ray(link: String, type: String): ProxyYaml? {
        val uri = Uri.parse(link)
        val uuid = Uri.decode(uri.userInfo ?: return null)
        val host = uri.host?.removeSurrounding("[", "]") ?: return null
        val fields = mutableListOf(
            "server" to host, "port" to (uri.port.takeIf { it > 0 } ?: 443).toString(), "uuid" to uuid,
            "udp" to "true",
        )
        val lists = mutableListOf<Pair<String, List<String>>>()
        // xtls-rprx-vision flow (vless), TLS/Reality security.
        uri.getQueryParameter("flow")?.takeIf { it.isNotBlank() }?.let { fields += "flow" to it }
        val security = uri.getQueryParameter("security")?.trim()
        if (!security.isNullOrBlank() && !security.equals("none", true)) fields += "tls" to "true"
        uri.getQueryParameter("sni")?.takeIf { it.isNotBlank() }?.let { fields += "servername" to it }
        uri.getQueryParameter("fp")?.takeIf { it.isNotBlank() }?.let { fields += "client-fingerprint" to it }
        splitCsv(uri.getQueryParameter("alpn")).takeIf { it.isNotEmpty() }?.let { lists += "alpn" to it }
        allowInsecureFlag(uri)?.let { fields += "skip-cert-verify" to it.toString() }
        if (security.equals("reality", true)) {
            uri.getQueryParameter("pbk")?.takeIf { it.isNotBlank() }?.let { fields += "reality-opts.public-key" to it }
            uri.getQueryParameter("sid")?.takeIf { it.isNotBlank() }?.let { fields += "reality-opts.short-id" to it }
            uri.getQueryParameter("spx")?.takeIf { it.isNotBlank() }?.let { fields += "reality-opts.spider-x" to it }
        }
        val network = uri.getQueryParameter("type")?.takeIf { it.isNotBlank() } ?: "tcp"
        applyTransport(
            network = network,
            path = uri.getQueryParameter("path")?.takeIf { it.isNotBlank() },
            host = uri.getQueryParameter("host")?.takeIf { it.isNotBlank() },
            serviceName = uri.getQueryParameter("serviceName")?.takeIf { it.isNotBlank() },
            headerType = uri.getQueryParameter("headerType")?.takeIf { it.isNotBlank() },
            mode = uri.getQueryParameter("mode")?.takeIf { it.isNotBlank() },
            fields = fields,
            lists = lists,
            seed = uri.getQueryParameter("seed")?.takeIf { it.isNotBlank() },
        )
        return ProxyYaml(name(uri.fragment, host), type, fields, lists)
    }

    private fun applyTransport(
        network: String,
        path: String?,
        host: String?,
        serviceName: String?,
        headerType: String?,
        mode: String?,
        fields: MutableList<Pair<String, String>>,
        lists: MutableList<Pair<String, List<String>>>,
        seed: String? = path,
    ) {
        when (network.lowercase()) {
            "" -> return
            "tcp" -> {
                if (headerType.equals("http", true)) {
                    fields += "network" to "http"
                    splitCsv(path).takeIf { it.isNotEmpty() }?.let { lists += "http-opts.path" to it }
                    splitCsv(host).takeIf { it.isNotEmpty() }?.let { lists += "http-opts.headers.Host" to it }
                } else {
                    fields += "network" to network
                    headerType?.takeUnless { it.equals("none", true) }?.let { fields += "header-type" to it }
                }
            }
            "ws" -> {
                fields += "network" to network
                path?.let { fields += "ws-opts.path" to it }
                host?.let { fields += "ws-opts.headers.Host" to it }
            }
            "httpupgrade" -> {
                fields += "network" to "ws"
                fields += "ws-opts.v2ray-http-upgrade" to "true"
                path?.let { fields += "ws-opts.path" to it }
                host?.let { fields += "ws-opts.headers.Host" to it }
            }
            "xhttp" -> {
                fields += "network" to network
                path?.let { fields += "xhttp-opts.path" to it }
                host?.let { fields += "xhttp-opts.host" to it }
                mode?.let { fields += "xhttp-opts.mode" to it }
            }
            "grpc" -> {
                fields += "network" to network
                serviceName?.let { fields += "grpc-opts.grpc-service-name" to it }
            }
            "h2" -> {
                fields += "network" to network
                path?.let { fields += "h2-opts.path" to it }
                splitCsv(host).takeIf { it.isNotEmpty() }?.let { lists += "h2-opts.host" to it }
            }
            "http" -> {
                fields += "network" to network
                splitCsv(path).takeIf { it.isNotEmpty() }?.let { lists += "http-opts.path" to it }
                splitCsv(host).takeIf { it.isNotEmpty() }?.let { lists += "http-opts.headers.Host" to it }
            }
            "kcp" -> {
                fields += "network" to network
                headerType?.takeUnless { it.equals("none", true) }?.let { fields += "kcp-opts.header-type" to it }
                seed?.let { fields += "kcp-opts.seed" to it }
            }
            else -> fields += "network" to network
        }
    }

    private fun hysteria(link: String): ProxyYaml? = hysteriaCommon(link, "hysteria")

    private fun hysteria2(link: String): ProxyYaml? = hysteriaCommon(link, "hysteria2")

    private fun hysteriaCommon(link: String, type: String): ProxyYaml? {
        val uri = Uri.parse(link)
        val host = uri.host?.removeSurrounding("[", "]") ?: return null
        val auth = Uri.decode(uri.userInfo ?: uri.getQueryParameter("auth") ?: "")
        val authKey = if (type == "hysteria") "auth-str" else "password"
        val fields = mutableListOf(
            "server" to host, "port" to (uri.port.takeIf { it > 0 } ?: 443).toString(),
            authKey to auth,
            "sni" to (uri.getQueryParameter("sni") ?: ""),
            "skip-cert-verify" to (allowInsecureFlag(uri) == true).toString(),
        )
        val lists = mutableListOf<Pair<String, List<String>>>()
        if (type == "hysteria2") {
            uri.getQueryParameter("obfs")?.takeIf { it.isNotBlank() && !it.equals("none", true) }
                ?.let { fields += "obfs" to it }
            uri.getQueryParameter("obfs-password")?.takeIf { it.isNotBlank() }
                ?.let { fields += "obfs-password" to it }
            uri.getQueryParameter("mport")?.takeIf { it.isNotBlank() }
                ?.let { fields += "ports" to it }
            uri.getQueryParameter("pinSHA256")?.takeIf { it.isNotBlank() }
                ?.let { fields += "fingerprint" to it }
            splitCsv(uri.getQueryParameter("alpn")).takeIf { it.isNotEmpty() }
                ?.let { lists += "alpn" to it }
        }
        return ProxyYaml(name(uri.fragment, host), type, fields.filter { it.second.isNotBlank() }, lists)
    }

    /**
     * AnyTLS share links:
     * `anytls://[user[:pass]@]host:port?sni=&insecure=1&fp=&alpn=#name`. A link
     * without a password part uses the user part, which is what mihomo's own
     * converter does. `hpkp` is a certificate pin hash and is not mapped to
     * TLS `client-fingerprint`.
     */
    private fun anytls(link: String): ProxyYaml? {
        val uri = Uri.parse(link)
        val host = uri.host?.removeSurrounding("[", "]") ?: return null
        val port = uri.port.takeIf { it > 0 } ?: return null
        val userInfo = Uri.decode(uri.userInfo ?: return null)
        val password = userInfo.substringAfter(':', userInfo)
        if (password.isBlank()) return null
        val alpn = splitCsv(uri.getQueryParameter("alpn"))
        return ProxyYaml(
            name = name(uri.fragment, host),
            type = "anytls",
            fields = listOf(
                "server" to host,
                "port" to port.toString(),
                "password" to password,
                "sni" to (uri.getQueryParameter("sni") ?: ""),
                "client-fingerprint" to (uri.getQueryParameter("fp")
                    ?: uri.getQueryParameter("fingerprint") ?: ""),
                "skip-cert-verify" to (allowInsecureFlag(uri) == true).toString(),
                "udp" to "true",
            ).filter { it.second.isNotBlank() },
            lists = listOf("alpn" to alpn).filter { it.second.isNotEmpty() },
        )
    }

    private fun tuic(link: String): ProxyYaml? {
        val uri = Uri.parse(link)
        val host = uri.host?.removeSurrounding("[", "]") ?: return null
        val userInfo = Uri.decode(uri.userInfo ?: return null)
        val uuid = userInfo.substringBefore(':')
        val password = userInfo.substringAfter(':', "")
        val fields = mutableListOf(
            "server" to host, "port" to (uri.port.takeIf { it > 0 } ?: 443).toString(),
            "uuid" to uuid, "password" to password,
            "sni" to (uri.getQueryParameter("sni") ?: ""),
            "skip-cert-verify" to (allowInsecureFlag(uri) == true).toString(),
        )
        uri.getQueryParameter("congestion_control")?.takeIf { it.isNotBlank() }
            ?.let { fields += "congestion-controller" to it }
        uri.getQueryParameter("udp_relay_mode")?.takeIf { it.isNotBlank() }
            ?.let { fields += "udp-relay-mode" to it }
        parseOptionalFlag(uri.getQueryParameter("disable_sni"))
            ?.let { fields += "disable-sni" to it.toString() }
        val alpn = splitCsv(uri.getQueryParameter("alpn"))
        return ProxyYaml(
            name = name(uri.fragment, host),
            type = "tuic",
            fields = fields.filter { it.second.isNotBlank() },
            lists = listOf("alpn" to alpn).filter { it.second.isNotEmpty() },
        )
    }

    private fun socks(link: String): ProxyYaml? = basicProxy(link, "socks5")
    private fun http(link: String): ProxyYaml? = basicProxy(link, "http", tls = link.startsWith("https://", true))
    private fun ssh(link: String): ProxyYaml? = basicProxy(link, "ssh")

    /**
     * Single-peer WireGuard, the shape the share encoder writes: the private key
     * is the userinfo, everything else is query. mihomo wants the local address
     * split into `ip`/`ipv6` and `reserved` as a numeric list.
     */
    private fun wireguard(link: String): ProxyYaml? {
        val uri = Uri.parse(link)
        val host = uri.host ?: return null
        val port = uri.port.takeIf { it > 0 } ?: return null
        val privateKey = Uri.decode(uri.userInfo ?: return null).takeIf { it.isNotBlank() } ?: return null
        val publicKey = uri.getQueryParameter("publickey")?.takeIf { it.isNotBlank() } ?: return null
        val addresses = (uri.getQueryParameter("address") ?: "172.16.0.2/32")
            .split(',').map(String::trim).filter(String::isNotEmpty)
        val ipv4 = addresses.firstOrNull { !it.contains(':') }
        val ipv6 = addresses.firstOrNull { it.contains(':') }
        val reserved = uri.getQueryParameter("reserved")?.split(',')?.map(String::trim)
            ?.takeIf { parts -> parts.size == 3 && parts.all { it.toIntOrNull() in 0..255 } }
            ?.takeIf { parts -> parts.any { it != "0" } }
        val fields = mutableListOf("server" to host, "port" to port.toString(), "private-key" to privateKey, "public-key" to publicKey)
        ipv4?.let { fields += "ip" to it }
        ipv6?.let { fields += "ipv6" to it }
        if (ipv4 == null && ipv6 == null) return null
        uri.getQueryParameter("presharedkey")?.takeIf { it.isNotBlank() }?.let { fields += "pre-shared-key" to it }
        uri.getQueryParameter("mtu")?.toIntOrNull()?.let { fields += "mtu" to it.toString() }
        reserved?.let { fields += "reserved" to it.joinToString(",", "[", "]") }
        fields += "udp" to "true"
        return ProxyYaml(name(uri.fragment, host), "wireguard", fields)
    }

    private fun basicProxy(link: String, type: String, tls: Boolean = false): ProxyYaml? {
        val uri = Uri.parse(link)
        val host = uri.host?.removeSurrounding("[", "]") ?: return null
        var userInfo = Uri.decode(uri.userInfo ?: "")
        // The app's own share encoder writes base64("user:pass") as the userinfo
        // (SocksFmt.toUri), as v2rayN does; plain "user:pass" has its colon.
        if (userInfo.isNotBlank() && !userInfo.contains(':')) {
            base64(userInfo)?.takeIf { it.contains(':') }?.let { userInfo = it }
        }
        val defaultPort = when (type) {
            "socks5" -> 1080
            "ssh" -> 22
            "http" -> if (tls) 443 else 80
            else -> 443
        }
        val fields = mutableListOf(
            "server" to host, "port" to (uri.port.takeIf { it > 0 } ?: defaultPort).toString(),
            "username" to userInfo.substringBefore(':', ""),
            "password" to userInfo.substringAfter(':', ""),
        )
        if (tls) fields += "tls" to "true"
        return ProxyYaml(name(uri.fragment, host), type, fields.filter { it.second.isNotBlank() })
    }

    private fun decodeBase64Bytes(value: String): ByteArray? = runCatching {
        val normalized = value.replace("\\s".toRegex(), "").replace('-', '+').replace('_', '/')
        val pad = (4 - normalized.length % 4) % 4
        val padded = if (pad == 0) normalized else normalized + "=".repeat(pad)
        Base64.decode(padded, Base64.DEFAULT)
    }.getOrNull()

    private fun base64(value: String): String? =
        decodeBase64Bytes(value)?.toString(StandardCharsets.UTF_8)

    private fun queryParam(rawQuery: String, key: String): String? {
        if (rawQuery.isBlank()) return null
        for (pair in rawQuery.split('&')) {
            val eq = pair.indexOf('=')
            val rawKey = if (eq >= 0) pair.substring(0, eq) else pair
            if (Uri.decode(rawKey) == key) {
                return if (eq >= 0) Uri.decode(pair.substring(eq + 1)) else ""
            }
        }
        return null
    }

    private fun splitCsv(raw: String?): List<String> =
        raw?.split(',')?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()

    private fun parseOptionalFlag(raw: String?): Boolean? = when (raw?.trim()?.lowercase()) {
        "1", "true" -> true
        "0", "false" -> false
        else -> null
    }

    private fun allowInsecureFlag(uri: Uri): Boolean? {
        val keys = listOf("insecure", "allowInsecure", "allow_insecure")
        val values = keys.mapNotNull { uri.getQueryParameter(it) }
        return when {
            values.any { parseOptionalFlag(it) == true } -> true
            values.any { parseOptionalFlag(it) == false } -> false
            else -> null
        }
    }

    /**
     * Fragment values from [Uri.getFragment] arrive already decoded — decoding
     * them a second time corrupts (or crashes on) literal '%' names. Raw link
     * substrings go through [decodeFragment] first at the call site.
     */
    private fun name(fragment: String?, fallback: String): String =
        fragment?.trim()?.ifBlank { null } ?: fallback

    private fun decodeFragment(raw: String): String? =
        raw.trim().takeIf { it.isNotEmpty() }
            ?.let { runCatching { URLDecoder.decode(it, StandardCharsets.UTF_8.name()) }.getOrDefault(it) }

    /** Mihomo rejects duplicate proxy names, so repeated nodes get a suffix. */
    private fun List<ProxyYaml>.dedupeNames(): List<ProxyYaml> {
        val counts = HashMap<String, Int>()
        val used = HashSet<String>()
        return map { proxy ->
            var seen = counts.merge(proxy.name, 1, Int::plus) ?: 1
            var candidate = if (seen == 1) proxy.name else "${proxy.name} $seen"
            while (!used.add(candidate)) {
                seen = counts.merge(proxy.name, 1, Int::plus) ?: (seen + 1)
                candidate = "${proxy.name} $seen"
            }
            if (candidate == proxy.name) proxy else proxy.copy(name = candidate)
        }
    }

    private data class ProxyYaml(
        val name: String,
        val type: String,
        val fields: List<Pair<String, String>>,
        /** Keys (possibly dotted) whose value is a YAML list rather than a scalar, e.g. `alpn`. */
        val lists: List<Pair<String, List<String>>> = emptyList(),
    ) {
        override fun toString(): String {
            // Dotted keys (e.g. "ws-opts.path", "ws-opts.headers.Host") become nested YAML.
            val root = LinkedHashMap<String, Any>()
            insert(root, listOf("type"), type)
            fields.forEach { (key, value) -> insert(root, key.split('.'), value) }
            lists.forEach { (key, values) -> insert(root, key.split('.'), values) }
            return buildString {
                appendLine("  - name: ${name.yaml()}")
                emit(root, 2)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun insert(map: LinkedHashMap<String, Any>, path: List<String>, value: Any) {
        if (path.size == 1) {
            map[path[0]] = value
            return
        }
        val child = map.getOrPut(path[0]) { LinkedHashMap<String, Any>() } as LinkedHashMap<String, Any>
        insert(child, path.drop(1), value)
    }

    @Suppress("UNCHECKED_CAST")
    private fun StringBuilder.emit(map: Map<String, Any>, depth: Int, prefix: String = "") {
        val pad = "  ".repeat(depth)
        map.forEach { (key, value) ->
            val fullKey = if (prefix.isEmpty()) key else "$prefix.$key"
            val renderedKey = if (SAFE_YAML_KEY.matches(key)) key else key.yaml()
            when (value) {
                is String -> appendLine("$pad$renderedKey: ${scalar(fullKey, value)}")
                is List<*> -> appendLine("$pad$renderedKey: [${value.joinToString(", ") { it.toString().yaml() }}]")
                else -> {
                    appendLine("$pad$renderedKey:")
                    emit(value as Map<String, Any>, depth + 1, fullKey)
                }
            }
        }
    }

    private val INT_KEYS = setOf("port", "alterId", "mtu")
    private val BOOL_KEYS = setOf(
        "udp", "tls", "skip-cert-verify", "disable-sni",
        "ws-opts.v2ray-http-upgrade",
        "plugin-opts.tls", "plugin-opts.mux", "plugin-opts.skip-cert-verify",
    )
    private val INT_REGEX = Regex("-?\\d+")
    private val INT_LIST_REGEX = Regex("\\[\\d+(,\\d+)*]")
    private val SAFE_YAML_KEY = Regex("[A-Za-z0-9_-]+")

    /** Only genuine numeric/boolean/reserved fields stay unquoted; all other scalars are YAML strings. */
    private fun scalar(fullKey: String, value: String): String = when {
        fullKey in INT_KEYS && value.matches(INT_REGEX) -> value
        fullKey in BOOL_KEYS && (value == "true" || value == "false") -> value
        fullKey == "reserved" && value.matches(INT_LIST_REGEX) -> value
        else -> value.yaml()
    }

    private fun String.yaml(): String {
        val needsDoubleQuote = any { it.code < 0x20 || it.code == 0x7f || it == '\u0085' || it == '\u2028' || it == '\u2029' }
        if (!needsDoubleQuote) return "'${replace("'", "''")}'"
        return buildString(length + 4) {
            append('"')
            for (ch in this@yaml) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    '\u0000' -> append("\\0")
                    else -> if (ch.code < 0x20 || ch.code == 0x7f || ch == '\u0085' || ch == '\u2028' || ch == '\u2029') {
                        append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        append(ch)
                    }
                }
            }
            append('"')
        }
    }
}
