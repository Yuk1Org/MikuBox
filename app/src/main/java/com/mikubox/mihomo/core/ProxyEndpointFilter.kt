package com.mikubox.mihomo.core

import org.json.JSONObject

internal fun parseProxyEndpoint(raw: String): Pair<String, Int>? {
    val json = JSONObject(raw)
    if (json.optString("type").lowercase() in setOf("hysteria", "hysteria2", "hy2", "tuic", "wireguard")) return null
    val address = json.optString("address")
    val separator = address.lastIndexOf(':')
    if (separator <= 0) return null
    val host = address.substring(0, separator).removeSurrounding("[", "]")
    val port = address.substring(separator + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    return host to port
}
