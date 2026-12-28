package com.mikubox.mihomo.core

import org.json.JSONObject
import java.util.Locale

private val NON_TCP_PROXY_TYPES = setOf("hysteria", "hysteria2", "hy2", "tuic", "wireguard")

internal fun parseProxyEndpoint(raw: String): Pair<String, Int>? {
    val json = JSONObject(raw)
    if (json.optString("type").trim().lowercase(Locale.ROOT) in NON_TCP_PROXY_TYPES) return null
    val address = json.optString("address").trim()
    val separator = address.lastIndexOf(':')
    if (separator <= 0 || separator == address.lastIndex) return null
    val rawHost = address.substring(0, separator)
    val portText = address.substring(separator + 1)
    if (portText.isEmpty() || !portText.all { it in '0'..'9' }) return null
    val port = portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    val host = if (rawHost.startsWith("[") || rawHost.endsWith("]")) {
        if (!rawHost.startsWith("[") || !rawHost.endsWith("]") || rawHost.length <= 2) return null
        val inner = rawHost.substring(1, rawHost.length - 1).trim()
        if (inner.isEmpty() || '[' in inner || ']' in inner) return null
        inner
    } else {
        val trimmed = rawHost.trim()
        if (trimmed.isEmpty() || ':' in trimmed || '[' in trimmed || ']' in trimmed) return null
        trimmed
    }
    return host to port
}
