package com.miku.ray.util

import com.miku.ray.AppConfig
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.handler.MmkvManager

object SensorTextController {

    fun isEnabled(): Boolean =
    MmkvManager.decodeSettingsBool(AppConfig.PREF_DISABLE_SENSOR_TEXT, false)

    fun getAddress(profile: ProfileItem): String {
        return if (isEnabled()) {
            val server = profile.server ?: ""
            val port = profile.serverPort ?: ""
            if (server.isBlank() && port.isBlank()) "" else "$server : $port"
        } else {
            generateMaskedDescription(profile)
        }
    }

    private fun generateMaskedDescription(profile: ProfileItem): String {
        val server = profile.server
        val port = profile.serverPort
        if (server.isNullOrBlank() && port.isNullOrBlank()) return ""

        val addrPart = server?.let(::maskServer) ?: ""
        return "$addrPart : ${port ?: ""}"
    }

    private fun maskServer(raw: String): String {
        val server = raw.trim()
        if (server.isEmpty()) return ""
        if (server.startsWith("[") && server.endsWith("]") && server.length > 2) {
            val inner = server.substring(1, server.length - 1)
            val masked = if (inner.count { it == ':' } >= 2) maskIpv6(inner) else maskHostOrIpv4(inner)
            return "[$masked]"
        }
        val colons = server.count { it == ':' }
        if (colons >= 2) return maskIpv6(server)
        if (colons == 1) {
            val host = server.substringBefore(':')
            val port = server.substringAfterLast(':')
            return "${maskHostOrIpv4(host)}:$port"
        }
        return maskHostOrIpv4(server)
    }

    private fun maskIpv6(addr: String): String {
        val prefix = addr.split(":").take(2).dropLastWhile { it.isEmpty() }
        return if (prefix.isEmpty() || prefix.all { it.isEmpty() }) {
            "***"
        } else {
            prefix.joinToString(":", postfix = ":***")
        }
    }

    private fun maskHostOrIpv4(host: String): String {
        val trimmed = host.trimEnd('.')
        val parts = trimmed.split('.')
        return if (trimmed.isEmpty() || parts.size <= 1) {
            "***"
        } else {
            parts.dropLast(1).joinToString(".", postfix = ".***")
        }
    }
}
