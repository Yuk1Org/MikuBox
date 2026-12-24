package com.mikubox.mihomo.core

import com.miku.ray.enums.EConfigType
import com.miku.ray.ui.server.ConfigDocument
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor

/**
 * What a profile's configuration says about itself, in the terms MikuRay's rows
 * and editors use.
 *
 * MikuBox profiles are whole configurations, and MikuRay's rows describe a single
 * server: the protocol badge, the address line and the transport chips all come
 * from per-server fields. A configuration that holds exactly one proxy *is* a
 * server, so it is described as one — everything else stays what it is, a custom
 * configuration.
 */
object MikuRayProfileDescription {

    /** One proxy entry, as far as a row needs it. */
    data class Node(
        val type: String,
        val server: String,
        val port: String,
        val network: String?,
        val security: String?,
        val insecure: Boolean,
    ) {
        /** The row's badge: MikuRay names protocols after its config types. */
        val configType: EConfigType
            get() = when (type.lowercase()) {
                "vless" -> EConfigType.VLESS
                "vmess" -> EConfigType.VMESS
                "trojan" -> EConfigType.TROJAN
                "ss", "shadowsocks" -> EConfigType.SHADOWSOCKS
                "socks", "socks5" -> EConfigType.SOCKS
                "http", "https" -> EConfigType.HTTP
                "hysteria2", "hy2" -> EConfigType.HYSTERIA2
                "hysteria" -> EConfigType.HYSTERIA
                "wireguard" -> EConfigType.WIREGUARD
                "anytls" -> EConfigType.ANYTLS
                else -> EConfigType.CUSTOM
            }
    }

    /**
     * The single proxy [config] describes, or null when it carries none, several,
     * or one this app has no protocol for.
     */
    fun singleNode(config: String): Node? {
        val root = runCatching {
            Yaml(SafeConstructor(ConfigDocument.loaderOptions(allowDuplicateKeys = true))).load<Any>(config) as? Map<*, *>
        }.getOrNull() ?: return null
        val proxies = root["proxies"] as? List<*> ?: return null
        if (proxies.size != 1) return null
        val proxy = proxies.single() as? Map<*, *> ?: return null
        val type = (proxy["type"] as? String)?.trim().orEmpty()
        val server = scalarString(proxy["server"])
        if (type.isBlank() || server.isBlank()) return null
        val network = (proxy["network"] as? String)?.trim()?.takeIf { it.isNotBlank() && it != "tcp" }
        val security = if (scalarBoolean(proxy["tls"])) "tls" else null
        val insecure = scalarBoolean(proxy["skip-cert-verify"])
        val node = Node(
            type = type,
            server = server,
            port = scalarString(proxy["port"]),
            network = network,
            security = security,
            insecure = insecure,
        )
        return node.takeIf { it.configType != EConfigType.CUSTOM || it.type.equals("custom", true) }
    }

    private fun scalarString(value: Any?): String = when (value) {
        is String -> value.trim()
        is Number -> value.toString()
        else -> ""
    }

    private fun scalarBoolean(value: Any?): Boolean = when (value) {
        is Boolean -> value
        is String -> value.trim().equals("true", ignoreCase = true)
        else -> false
    }
}
