package com.miku.ray.util

import com.miku.ray.AppConfig

object FakeDnsIpPool {

    data class Config(
        val cidr: String,
        val poolSize: Int,
    )

    fun parseOrDefault(value: String?): Config {
        val cidr = value?.trim().takeIf(::isValid) ?: AppConfig.DEFAULT_FAKE_DNS_IP_POOL
        return Config(cidr = cidr, poolSize = calculatePoolSize(cidr))
    }

    fun isValid(value: String?): Boolean {
        val parts = value?.trim()?.split("/") ?: return false
        if (parts.size != 2) return false

        val prefixText = parts[1]
        if (!isCanonicalDecimal(prefixText)) return false
        val prefixLength = prefixText.toIntOrNull() ?: return false
        if (prefixLength !in 1..30) return false

        val octets = parts[0].split(".")
        if (octets.size != 4 || octets.any { !isCanonicalDecimal(it) }) return false
        val parsedOctets = octets.map { it.toIntOrNull() ?: return false }
        if (parsedOctets.any { it !in 0..255 }) return false

        val address = parsedOctets.fold(0L) { acc, octet -> (acc shl 8) or octet.toLong() }
        val hostMask = (1L shl (32 - prefixLength)) - 1L
        return (address and hostMask) == 0L
    }

    private fun isCanonicalDecimal(part: String): Boolean {
        if (part.isEmpty() || !part.all { it in '0'..'9' }) return false
        return part.length == 1 || !part.startsWith('0')
    }

    private fun calculatePoolSize(cidr: String): Int {
        val prefixLength = cidr.substringAfter('/').toInt()
        val addressCount = 1L shl (32 - prefixLength)
        return (addressCount - 1)
        .coerceAtMost(AppConfig.FAKE_DNS_MAX_POOL_SIZE.toLong())
        .toInt()
    }
}
