package com.mikubox.mihomo.profile

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import com.mikubox.mihomo.R
import java.nio.charset.StandardCharsets

/** Converts the common non-UI subscription formats used by UwU into Mihomo YAML. */
object MihomoSubscriptionDecoder {

    private const val PROXY_GROUP = "PROXY"
    private val RESERVED_PROXY_NAMES = setOf(
        PROXY_GROUP,
        "DIRECT",
        "REJECT",
        "REJECT-DROP",
        "COMPATIBLE",
        "PASS",
        "PASS-RULE",
        "GLOBAL",
    )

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
                com.miku.ray.ui.server.ConfigDocument.loaderOptions(allowDuplicateKeys = true))).load<Any>(text)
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
            com.miku.ray.ui.server.ConfigDocument.loaderOptions(allowDuplicateKeys = true))).load<Any>(text)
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
                base64(plainUserInfo) ?: plainUserInfo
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
        val port = address.substringAfterLast(':', "").toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        if (method.isBlank() || password.isBlank() || host.isBlank()) return null
        val entries = ProxyEntries().apply {
            set("server", value = host)
            set("port", value = port.toString())
            set("cipher", value = method)
            set("password", value = password)
            applyShadowsocksPlugin(queryParam(query, "plugin"), this)
        }
        return ProxyYaml(name(decodeFragment(fragment), host), "ss", entries.build())
    }

    private fun applyShadowsocksPlugin(rawPlugin: String?, entries: ProxyEntries) {
        val parts = rawPlugin?.let(::splitPluginOptions)
            ?.map(String::trim)
            ?.filter(String::isNotEmpty)
            ?: return
        val pluginName = parts.firstOrNull() ?: return
        val isObfs = pluginName == "obfs-local" || pluginName == "simple-obfs"
        entries.set("plugin", value = if (isObfs) "obfs" else pluginName)
        parts.drop(1).forEach { part ->
            val (rawKeyPart, rawValuePart) = splitPluginKeyValue(part)
            val rawKey = rawKeyPart.trim()
            if (rawKey.isEmpty()) return@forEach
            val rawValue = rawValuePart ?: "true"
            val key = when {
                isObfs && rawKey == "obfs" -> "mode"
                isObfs && rawKey == "obfs-host" -> "host"
                else -> rawKey
            }
            val value = if (key in PLUGIN_BOOL_KEYS) {
                parseOptionalFlag(rawValue)?.toString() ?: rawValue
            } else {
                rawValue
            }
            entries.set("plugin-opts", key, value = value)
        }
    }

    private fun splitPluginOptions(rawPlugin: String): List<String> {
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var escaped = false
        for (ch in rawPlugin) {
            if (escaped) {
                current.append('\\').append(ch)
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == ';') {
                parts.add(current.toString())
                current.clear()
            } else {
                current.append(ch)
            }
        }
        if (escaped) current.append('\\')
        parts.add(current.toString())
        return parts
    }

    private fun splitPluginKeyValue(part: String): Pair<String, String?> {
        val key = StringBuilder()
        val value = StringBuilder()
        var inValue = false
        var escaped = false
        for (ch in part) {
            if (escaped) {
                (if (inValue) value else key).append(ch)
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (!inValue && ch == '=') {
                inValue = true
            } else {
                (if (inValue) value else key).append(ch)
            }
        }
        if (escaped) (if (inValue) value else key).append('\\')
        return key.toString() to if (inValue) value.toString() else null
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
        val port = tokens[tokens.size - 5].trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val host = tokens.subList(0, tokens.size - 5).joinToString(":").removeSurrounding("[", "]")
        if (host.isBlank()) return null
        val entries = ProxyEntries().apply {
            set("server", value = host)
            set("port", value = port.toString())
            set("cipher", value = cipher)
            set("password", value = base64(passwordB64) ?: "")
            set("protocol", value = protocol)
            set("obfs", value = obfs)
            setIfNotBlank("obfs-param", value = queryParam(rawQuery, "obfsparam")?.let(::base64))
            setIfNotBlank("protocol-param", value = queryParam(rawQuery, "protoparam")?.let(::base64))
        }
        return ProxyYaml(name(base64(queryParam(rawQuery, "remarks") ?: "") ?: "", host), "ssr", entries.build())
    }

    private fun vmess(link: String): ProxyYaml? {
        // One malformed line must not abort the whole import, so a payload that
        // is not JSON just skips the node.
        val objectJson = runCatching {
            JSONObject(base64(link.substringAfter("://")) ?: return null)
        }.getOrNull() ?: return null
        val host = objectJson.optNonNullString("add").trim()
        val port = objectJson.optNonNullString("port").trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val uuid = objectJson.optNonNullString("id")
        if (host.isBlank() || uuid.isBlank()) return null
        val alterId = objectJson.optNonNullString("aid").trim().toIntOrNull()?.toString() ?: "0"
        val network = objectJson.optNonNullString("net").trim()
        val headerType = objectJson.optNonNullString("type").trim().takeIf { it.isNotBlank() }
        val wsHost = objectJson.optNonNullString("host").takeIf { it.isNotBlank() }
        val path = objectJson.optNonNullString("path").takeIf { it.isNotBlank() }
        val entries = ProxyEntries().apply {
            set("server", value = host)
            set("port", value = port.toString())
            set("uuid", value = uuid)
            set("alterId", value = alterId)
            set("cipher", value = objectJson.optNonNullString("scy", "auto").ifBlank { "auto" })
            set("udp", value = "true")
            applyTransport(
                network = network,
                path = path,
                host = wsHost,
                serviceName = path,
                headerType = headerType,
                mode = null,
                entries = this,
                seed = path,
                allowMkcp = true,
            )
            if (objectJson.optNonNullString("tls").equals("tls", true)) {
                set("tls", value = "true")
                // SNI defaults to the disguise host when present.
                val sni = objectJson.optNonNullString("sni").takeIf { it.isNotBlank() } ?: wsHost
                setIfNotBlank("servername", value = sni)
                setIfNotBlank("client-fingerprint", value = objectJson.optNonNullString("fp"))
                splitCsv(objectJson.optNonNullString("alpn")).takeIf { it.isNotEmpty() }
                    ?.let { set("alpn", value = it) }
                parseOptionalFlag(objectJson.optNonNullString("insecure"))
                    ?.let { set("skip-cert-verify", value = it.toString()) }
            }
        }
        return ProxyYaml(name(objectJson.optNonNullString("ps"), host), "vmess", entries.build())
    }

    private fun vless(link: String): ProxyYaml? = standardV2ray(link, "vless")

    private fun trojan(link: String): ProxyYaml? {
        val uri = Uri.parse(link)
        val password = decodedUserInfo(uri)?.takeIf { it.isNotBlank() } ?: return null
        val (host, parsedPort) = parseHostPort(uri) ?: return null
        val entries = ProxyEntries().apply {
            set("server", value = host)
            set("port", value = (parsedPort ?: 443).toString())
            set("password", value = password)
            set("skip-cert-verify", value = (allowInsecureFlag(uri) == true).toString())
            val sni = rawQueryParam(uri, "sni")?.takeIf { it.isNotBlank() }
                ?: rawQueryParam(uri, "peer")?.takeIf { it.isNotBlank() }
            setIfNotBlank("sni", value = sni)
            setIfNotBlank("client-fingerprint", value = rawQueryParam(uri, "fp"))
            splitCsv(rawQueryParam(uri, "alpn")).takeIf { it.isNotEmpty() }
                ?.let { set("alpn", value = it) }
            val network = rawQueryParam(uri, "type")?.trim()?.takeIf { it.isNotBlank() }
            if (network != null && network.lowercase() in TROJAN_TRANSPORTS) {
                applyTransport(
                    network = network,
                    path = rawQueryParam(uri, "path")?.takeIf { it.isNotBlank() },
                    host = rawQueryParam(uri, "host")?.takeIf { it.isNotBlank() },
                    serviceName = rawQueryParam(uri, "serviceName")?.takeIf { it.isNotBlank() },
                    headerType = null,
                    mode = null,
                    entries = this,
                    allowMkcp = false,
                )
            }
        }
        return ProxyYaml(name(uri.fragment, host), "trojan", entries.build())
    }

    private fun standardV2ray(link: String, type: String): ProxyYaml? {
        val uri = Uri.parse(link)
        val uuid = decodedUserInfo(uri)?.takeIf { it.isNotBlank() } ?: return null
        val (host, parsedPort) = parseHostPort(uri) ?: return null
        val security = rawQueryParam(uri, "security")?.trim()
        val entries = ProxyEntries().apply {
            set("server", value = host)
            set("port", value = (parsedPort ?: 443).toString())
            set("uuid", value = uuid)
            set("udp", value = "true")
            // xtls-rprx-vision flow (vless), TLS/Reality security.
            setIfNotBlank("flow", value = rawQueryParam(uri, "flow"))
            if (!security.isNullOrBlank() && !security.equals("none", true)) set("tls", value = "true")
            setIfNotBlank("servername", value = rawQueryParam(uri, "sni"))
            setIfNotBlank("client-fingerprint", value = rawQueryParam(uri, "fp"))
            splitCsv(rawQueryParam(uri, "alpn")).takeIf { it.isNotEmpty() }
                ?.let { set("alpn", value = it) }
            allowInsecureFlag(uri)?.let { set("skip-cert-verify", value = it.toString()) }
            if (security.equals("reality", true)) {
                setIfNotBlank("reality-opts", "public-key", value = rawQueryParam(uri, "pbk"))
                setIfNotBlank("reality-opts", "short-id", value = rawQueryParam(uri, "sid"))
                setIfNotBlank("reality-opts", "spider-x", value = rawQueryParam(uri, "spx"))
            }
            val network = rawQueryParam(uri, "type")?.takeIf { it.isNotBlank() } ?: "tcp"
            applyTransport(
                network = network,
                path = rawQueryParam(uri, "path")?.takeIf { it.isNotBlank() },
                host = rawQueryParam(uri, "host")?.takeIf { it.isNotBlank() },
                serviceName = rawQueryParam(uri, "serviceName")?.takeIf { it.isNotBlank() },
                headerType = rawQueryParam(uri, "headerType")?.takeIf { it.isNotBlank() },
                mode = rawQueryParam(uri, "mode")?.takeIf { it.isNotBlank() },
                entries = this,
                seed = rawQueryParam(uri, "seed")?.takeIf { it.isNotBlank() },
                allowMkcp = false,
            )
        }
        return ProxyYaml(name(uri.fragment, host), type, entries.build())
    }

    private fun applyTransport(
        network: String,
        path: String?,
        host: String?,
        serviceName: String?,
        headerType: String?,
        mode: String?,
        entries: ProxyEntries,
        seed: String? = path,
        allowMkcp: Boolean,
    ) {
        when (network.lowercase()) {
            "" -> return
            "tcp" -> {
                if (headerType.equals("http", true)) {
                    entries.set("network", value = "http")
                    splitCsv(path).takeIf { it.isNotEmpty() }?.let { entries.set("http-opts", "path", value = it) }
                    splitCsv(host).takeIf { it.isNotEmpty() }
                        ?.let { entries.set("http-opts", "headers", "Host", value = it) }
                } else {
                    entries.set("network", value = "tcp")
                }
            }
            "ws" -> {
                entries.set("network", value = "ws")
                entries.setIfNotBlank("ws-opts", "path", value = path)
                entries.setIfNotBlank("ws-opts", "headers", "Host", value = host)
            }
            "httpupgrade" -> {
                entries.set("network", value = "ws")
                entries.set("ws-opts", "v2ray-http-upgrade", value = "true")
                entries.setIfNotBlank("ws-opts", "path", value = path)
                entries.setIfNotBlank("ws-opts", "headers", "Host", value = host)
            }
            "xhttp" -> {
                entries.set("network", value = "xhttp")
                entries.setIfNotBlank("xhttp-opts", "path", value = path)
                entries.setIfNotBlank("xhttp-opts", "host", value = host)
                entries.setIfNotBlank("xhttp-opts", "mode", value = mode)
            }
            "grpc" -> {
                entries.set("network", value = "grpc")
                entries.setIfNotBlank("grpc-opts", "grpc-service-name", value = serviceName)
            }
            "h2" -> {
                entries.set("network", value = "h2")
                entries.setIfNotBlank("h2-opts", "path", value = path)
                splitCsv(host).takeIf { it.isNotEmpty() }?.let { entries.set("h2-opts", "host", value = it) }
            }
            "http" -> {
                entries.set("network", value = "http")
                splitCsv(path).takeIf { it.isNotEmpty() }?.let { entries.set("http-opts", "path", value = it) }
                splitCsv(host).takeIf { it.isNotEmpty() }
                    ?.let { entries.set("http-opts", "headers", "Host", value = it) }
            }
            "kcp", "mkcp" -> if (allowMkcp) {
                entries.set("network", value = "mkcp")
                entries.setIfNotBlank("mkcp-opts", "header", value = headerType?.takeUnless { it.equals("none", true) })
                entries.setIfNotBlank("mkcp-opts", "seed", value = seed)
            }
            else -> entries.set("network", value = network)
        }
    }

    private fun hysteria(link: String): ProxyYaml? = hysteriaCommon(link, "hysteria")

    private fun hysteria2(link: String): ProxyYaml? = hysteriaCommon(link, "hysteria2")

    private fun hysteriaCommon(link: String, type: String): ProxyYaml? {
        val uri = Uri.parse(link)
        val (host, parsedPort) = parseHostPort(uri) ?: return null
        val rawAuth = decodedUserInfo(uri)
        if (rawAuth != null && rawAuth.isBlank()) return null
        val auth = (rawAuth ?: rawQueryParam(uri, "auth"))?.takeIf { it.isNotBlank() } ?: return null
        val authKey = if (type == "hysteria") "auth-str" else "password"
        val entries = ProxyEntries().apply {
            set("server", value = host)
            set("port", value = (parsedPort ?: 443).toString())
            setIfNotBlank(authKey, value = auth)
            val sni = if (type == "hysteria") {
                rawQueryParam(uri, "sni")?.takeIf { it.isNotBlank() }
                    ?: rawQueryParam(uri, "peer")?.takeIf { it.isNotBlank() }
            } else {
                rawQueryParam(uri, "sni")
            }
            setIfNotBlank("sni", value = sni)
            set("skip-cert-verify", value = (allowInsecureFlag(uri) == true).toString())
            if (type == "hysteria2") {
                setIfNotBlank("obfs", value = rawQueryParam(uri, "obfs")?.takeUnless { it.equals("none", true) })
                setIfNotBlank("obfs-password", value = rawQueryParam(uri, "obfs-password"))
                setIfNotBlank("ports", value = rawQueryParam(uri, "mport"))
                setIfNotBlank("hop-interval", value = rawQueryParam(uri, "hop-interval")?.trim())
                setIfNotBlank("up", value = (rawQueryParam(uri, "up") ?: rawQueryParam(uri, "upmbps"))?.trim())
                setIfNotBlank("down", value = (rawQueryParam(uri, "down") ?: rawQueryParam(uri, "downmbps"))?.trim())
                setIfNotBlank("fingerprint", value = rawQueryParam(uri, "pinSHA256"))
                splitCsv(rawQueryParam(uri, "alpn")).takeIf { it.isNotEmpty() }
                    ?.let { set("alpn", value = it) }
            } else {
                setIfNotBlank("up", value = rawQueryParam(uri, "upmbps") ?: rawQueryParam(uri, "up"))
                setIfNotBlank("down", value = rawQueryParam(uri, "downmbps") ?: rawQueryParam(uri, "down"))
                setIfNotBlank("protocol", value = rawQueryParam(uri, "protocol"))
                val obfsParam = rawQueryParam(uri, "obfsParam")?.takeIf { it.isNotBlank() }
                val obfsMode = rawQueryParam(uri, "obfs")?.takeIf { it.isNotBlank() }
                val obfs = obfsParam ?: obfsMode?.takeIf { !it.equals("xplus", true) }
                setIfNotBlank("obfs", value = obfs)
                splitCsv(rawQueryParam(uri, "alpn")).takeIf { it.isNotEmpty() }
                    ?.let { set("alpn", value = it) }
            }
        }
        return ProxyYaml(name(uri.fragment, host), type, entries.build())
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
        val (host, parsedPort) = parseHostPort(uri) ?: return null
        val port = parsedPort ?: return null
        val rawUserInfo = uri.encodedUserInfo ?: return null
        val colon = rawUserInfo.indexOf(':')
        val password = if (colon >= 0) {
            Uri.decode(rawUserInfo.substring(colon + 1))
        } else {
            Uri.decode(rawUserInfo)
        }
        if (password.isBlank()) return null
        val clientFp = rawQueryParam(uri, "fp")?.takeIf { it.isNotBlank() }
            ?: rawQueryParam(uri, "fingerprint")?.takeIf { it.isNotBlank() }
        val entries = ProxyEntries().apply {
            set("server", value = host)
            set("port", value = port.toString())
            set("password", value = password)
            setIfNotBlank("sni", value = rawQueryParam(uri, "sni"))
            setIfNotBlank("client-fingerprint", value = clientFp)
            set("skip-cert-verify", value = (allowInsecureFlag(uri) == true).toString())
            set("udp", value = "true")
            splitCsv(rawQueryParam(uri, "alpn")).takeIf { it.isNotEmpty() }
                ?.let { set("alpn", value = it) }
        }
        return ProxyYaml(name(uri.fragment, host), "anytls", entries.build())
    }

    private fun tuic(link: String): ProxyYaml? {
        val uri = Uri.parse(link)
        val (host, parsedPort) = parseHostPort(uri) ?: return null
        val rawUserInfo = uri.encodedUserInfo ?: return null
        val colon = rawUserInfo.indexOf(':')
        val uuid = Uri.decode(if (colon >= 0) rawUserInfo.substring(0, colon) else rawUserInfo)
            .takeIf { it.isNotBlank() } ?: return null
        val password = if (colon >= 0) Uri.decode(rawUserInfo.substring(colon + 1)) else ""
        val entries = ProxyEntries().apply {
            set("server", value = host)
            set("port", value = (parsedPort ?: 443).toString())
            setIfNotBlank("uuid", value = uuid)
            setIfNotBlank("password", value = password)
            setIfNotBlank("sni", value = rawQueryParam(uri, "sni"))
            set("skip-cert-verify", value = (allowInsecureFlag(uri) == true).toString())
            setIfNotBlank("congestion-controller", value = rawQueryParam(uri, "congestion_control"))
            setIfNotBlank("udp-relay-mode", value = rawQueryParam(uri, "udp_relay_mode"))
            parseOptionalFlag(rawQueryParam(uri, "disable_sni"))
                ?.let { set("disable-sni", value = it.toString()) }
            splitCsv(rawQueryParam(uri, "alpn")).takeIf { it.isNotEmpty() }
                ?.let { set("alpn", value = it) }
        }
        return ProxyYaml(name(uri.fragment, host), "tuic", entries.build())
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
        val (host, parsedPort) = parseHostPort(uri) ?: return null
        val port = parsedPort ?: return null
        val privateKey = decodedUserInfo(uri)?.takeIf { it.isNotBlank() } ?: return null
        val publicKey = rawQueryParam(uri, "publickey")?.takeIf { it.isNotBlank() } ?: return null
        val addresses = (rawQueryParam(uri, "address") ?: "172.16.0.2/32")
            .split(',').map(String::trim).filter(String::isNotEmpty)
        val ipv4 = addresses.firstOrNull { !it.contains(':') }
        val ipv6 = addresses.firstOrNull { it.contains(':') }
        if (ipv4 == null && ipv6 == null) return null
        val reserved = rawQueryParam(uri, "reserved")?.split(',')?.map { it.trim().toIntOrNull() }
            ?.takeIf { parts -> parts.size == 3 && parts.all { it != null && it in 0..255 } }
            ?.filterNotNull()
            ?.takeIf { parts -> parts.any { it != 0 } }
        val entries = ProxyEntries().apply {
            set("server", value = host)
            set("port", value = port.toString())
            set("private-key", value = privateKey)
            set("public-key", value = publicKey)
            ipv4?.let { set("ip", value = it) }
            ipv6?.let { set("ipv6", value = it) }
            setIfNotBlank("pre-shared-key", value = rawQueryParam(uri, "presharedkey"))
            rawQueryParam(uri, "mtu")?.trim()?.toIntOrNull()?.let { set("mtu", value = it.toString()) }
            reserved?.let { set("reserved", value = it.joinToString(",", "[", "]")) }
            set("udp", value = "true")
        }
        return ProxyYaml(name(uri.fragment, host), "wireguard", entries.build())
    }

    private fun basicProxy(link: String, type: String, tls: Boolean = false): ProxyYaml? {
        val uri = Uri.parse(link)
        val (host, parsedPort) = parseHostPort(uri) ?: return null
        val rawUserInfo = uri.encodedUserInfo.orEmpty()
        // Split on ':' before percent-decoding so '%3A' inside a username stays part of
        // the username instead of becoming a delimiter; base64("user:pass") written by
        // SocksFmt.toUri has no literal ':'.
        val (username, password) = when {
            rawUserInfo.isBlank() -> "" to ""
            rawUserInfo.contains(':') -> {
                val colon = rawUserInfo.indexOf(':')
                Uri.decode(rawUserInfo.substring(0, colon)) to Uri.decode(rawUserInfo.substring(colon + 1))
            }
            else -> {
                val decoded = Uri.decode(rawUserInfo)
                val creds = if (!decoded.contains(':')) {
                    base64(decoded)?.takeIf { it.contains(':') } ?: decoded
                } else {
                    decoded
                }
                creds.substringBefore(':', "") to creds.substringAfter(':', "")
            }
        }
        val defaultPort = when (type) {
            "socks5" -> 1080
            "ssh" -> 22
            "http" -> if (tls) 443 else 80
            else -> 443
        }
        val entries = ProxyEntries().apply {
            set("server", value = host)
            set("port", value = (parsedPort ?: defaultPort).toString())
            setIfNotBlank("username", value = username)
            setIfNotBlank("password", value = password)
            if (tls) set("tls", value = "true")
        }
        return ProxyYaml(name(uri.fragment, host), type, entries.build())
    }

    /**
     * Parses `[ipv6]:port` from [Uri.getEncodedAuthority] directly because
     * Android API < 29 splits on the first colon inside bracketed IPv6 hosts.
     */
    private fun parseHostPort(uri: Uri): Pair<String, Int?>? {
        val rawAuthority = uri.encodedAuthority ?: return null
        val hostPort = rawAuthority.substringAfterLast('@')
        if (hostPort.isBlank()) return null
        return if (hostPort.startsWith('[')) {
            val closeBracket = hostPort.indexOf(']')
            if (closeBracket <= 1) return null
            val host = hostPort.substring(1, closeBracket)
            val rest = hostPort.substring(closeBracket + 1)
            val port = when {
                rest.isEmpty() -> null
                rest.startsWith(':') -> rest.substring(1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
                else -> return null
            }
            host to port
        } else {
            val colon = hostPort.indexOf(':')
            val (rawHost, port) = if (colon >= 0) {
                val portText = hostPort.substring(colon + 1)
                val parsedPort = portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
                hostPort.substring(0, colon) to parsedPort
            } else {
                hostPort to null
            }
            val host = Uri.decode(rawHost).removeSurrounding("[", "]").takeIf { it.isNotBlank() } ?: return null
            host to port
        }
    }

    private fun JSONObject.optNonNullString(key: String, default: String = ""): String =
        if (isNull(key)) default else optString(key, default)

    private fun decodeBase64Bytes(value: String): ByteArray? = runCatching {
        val normalized = value.replace("\\s".toRegex(), "").replace('-', '+').replace('_', '/')
        val pad = (4 - normalized.length % 4) % 4
        val padded = if (pad == 0) normalized else normalized + "=".repeat(pad)
        Base64.decode(padded, Base64.DEFAULT)
    }.getOrNull()

    private fun base64(value: String): String? =
        decodeBase64Bytes(value)?.toString(StandardCharsets.UTF_8)

    private fun decodedUserInfo(uri: Uri): String? =
        uri.encodedUserInfo?.let { Uri.decode(it) }

    private fun rawQueryParam(uri: Uri, key: String): String? =
        queryParam(uri.encodedQuery.orEmpty(), key)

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
        val values = keys.mapNotNull { rawQueryParam(uri, it) }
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
            ?.let { runCatching { Uri.decode(it) }.getOrDefault(it) }

    /** Mihomo rejects duplicate and built-in proxy names, so collisions get a suffix. */
    private fun List<ProxyYaml>.dedupeNames(): List<ProxyYaml> {
        val counts = HashMap<String, Int>()
        val used = HashSet<String>(RESERVED_PROXY_NAMES)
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

    private class ProxyEntries {
        private val items = mutableListOf<Pair<List<String>, Any>>()

        fun set(vararg path: String, value: Any) {
            items += path.toList() to value
        }

        fun setIfNotBlank(vararg path: String, value: String?) {
            value?.takeIf { it.isNotBlank() }?.let { items += path.toList() to it }
        }

        fun build(): List<Pair<List<String>, Any>> = items
    }

    private data class ProxyYaml(
        val name: String,
        val type: String,
        val entries: List<Pair<List<String>, Any>>,
    ) {
        override fun toString(): String {
            val root = LinkedHashMap<String, Any>()
            insert(root, listOf("type"), type)
            entries.forEach { (path, value) -> insert(root, path, value) }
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
    private fun StringBuilder.emit(map: Map<String, Any>, depth: Int, prefix: List<String> = emptyList()) {
        val pad = "  ".repeat(depth)
        map.forEach { (key, value) ->
            val path = prefix + key
            val renderedKey = if (isSafeYamlKey(key)) key else key.yaml()
            when (value) {
                is String -> appendLine("$pad$renderedKey: ${scalar(path, value)}")
                is List<*> -> appendLine("$pad$renderedKey: [${value.joinToString(", ") { it.toString().yaml() }}]")
                else -> {
                    appendLine("$pad$renderedKey:")
                    emit(value as Map<String, Any>, depth + 1, path)
                }
            }
        }
    }

    private val TROJAN_TRANSPORTS = setOf("tcp", "ws", "grpc")
    private val PLUGIN_BOOL_KEYS = setOf("tls", "mux", "skip-cert-verify")
    private val INT_PATHS = setOf(listOf("port"), listOf("alterId"), listOf("mtu"), listOf("hop-interval"))
    private val BOOL_PATHS = setOf(
        listOf("udp"),
        listOf("tls"),
        listOf("skip-cert-verify"),
        listOf("disable-sni"),
        listOf("ws-opts", "v2ray-http-upgrade"),
        listOf("plugin-opts", "tls"),
        listOf("plugin-opts", "mux"),
        listOf("plugin-opts", "skip-cert-verify"),
    )
    private val INT_REGEX = Regex("-?\\d+")
    private val INT_LIST_REGEX = Regex("\\[\\d+(,\\d+)*]")
    private val SAFE_YAML_KEY = Regex("[A-Za-z0-9_-]+")
    private val YAML_RESERVED_KEYS = setOf("y", "n", "yes", "no", "true", "false", "on", "off", "null", "nan", "inf")
    private val YAML_NUMERIC_KEY_REGEX = Regex(
        "-?(?:[0-9][0-9_]*|0[xX][0-9a-fA-F_]+|0[oO][0-7_]+|[0-9]+[eE]-?[0-9]+|inf|nan)",
        RegexOption.IGNORE_CASE,
    )

    private fun isSafeYamlKey(key: String): Boolean =
        SAFE_YAML_KEY.matches(key) &&
            !key.startsWith('-') &&
            key.lowercase() !in YAML_RESERVED_KEYS &&
            !YAML_NUMERIC_KEY_REGEX.matches(key)

    /** Only genuine numeric/boolean/reserved fields stay unquoted; all other scalars are YAML strings. */
    private fun scalar(path: List<String>, value: String): String = when {
        path in INT_PATHS && value.matches(INT_REGEX) ->
            value.toIntOrNull()?.toString() ?: value.toLongOrNull()?.toString() ?: value.yaml()
        path in BOOL_PATHS && (value == "true" || value == "false") -> value
        path == listOf("reserved") && value.matches(INT_LIST_REGEX) -> value
        else -> value.yaml()
    }

    private fun Char.needsYamlEscape(): Boolean =
        code < 0x20 || code in 0x7f..0x9f || this == '\u2028' || this == '\u2029' ||
            this == '\ufffe' || this == '\uffff' || isSurrogate()

    private fun String.needsDoubleQuote(): Boolean {
        var i = 0
        while (i < length) {
            val ch = this[i]
            if (ch.isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()) {
                i += 2
                continue
            }
            if (ch.needsYamlEscape()) return true
            i++
        }
        return false
    }

    private fun String.yaml(): String {
        if (!needsDoubleQuote()) return "'${replace("'", "''")}'"
        return buildString(length + 4) {
            append('"')
            var i = 0
            while (i < this@yaml.length) {
                val ch = this@yaml[i]
                if (ch.isHighSurrogate() && i + 1 < this@yaml.length && this@yaml[i + 1].isLowSurrogate()) {
                    append(ch)
                    append(this@yaml[i + 1])
                    i += 2
                    continue
                }
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    '\u0000' -> append("\\0")
                    else -> if (ch.needsYamlEscape()) {
                        append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        append(ch)
                    }
                }
                i++
            }
            append('"')
        }
    }
}
