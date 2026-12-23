package com.mikubox.mihomo.core

import com.miku.ray.enums.EConfigType
import org.yaml.snakeyaml.LoaderOptions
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
            Yaml(SafeConstructor(LoaderOptions())).load<Any>(config) as? Map<*, *>
        }.getOrNull() ?: return null
        val proxies = root["proxies"] as? List<*> ?: return null
        if (proxies.size != 1) return null
        val proxy = proxies.single() as? Map<*, *> ?: return null
        val type = proxy["type"]?.toString()?.trim().orEmpty()
        val server = proxy["server"]?.toString()?.trim().orEmpty()
        if (type.isBlank() || server.isBlank()) return null
        val node = Node(
            type = type,
            server = server,
            port = proxy["port"]?.toString()?.trim().orEmpty(),
            network = proxy["network"]?.toString()?.trim()?.takeIf { it.isNotBlank() && it != "tcp" },
            security = proxy["tls"]?.let { if (it.toString().trim().equals("true", ignoreCase = true)) "tls" else null },
            insecure = proxy["skip-cert-verify"]?.toString()?.trim().equals("true", ignoreCase = true),
        )
        return node.takeIf { it.configType != EConfigType.CUSTOM || it.type.equals("custom", true) }
    }
}
