package com.mikubox.mihomo.core

import android.content.Context
import com.miku.ray.AppConfig
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.server.ConfigDocument
import com.miku.ray.util.Utils
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor

/**
 * The one delimiter rule for user-entered address lists (CIDR routes, DNS
 * fallback CIDRs): whitespace (spaces, tabs, newlines) and commas separate
 * entries, in any mix and repeated.
 */
object AddressList {
    private val DELIMITERS = Regex("[\\s,]+")

    fun split(value: String): List<String> =
        value.split(DELIMITERS).map(String::trim).filter(String::isNotEmpty)
}

/** Android owns the routes, since mihomo receives an already established VPN FD. */
object VpnRoutes {
    fun custom(context: Context): String = context.getSharedPreferences("miku_android_routes", 0).getString("addresses", "").orEmpty()
    fun setCustom(context: Context, value: String) { context.getSharedPreferences("miku_android_routes", 0).edit().putString("addresses", value).apply() }

    private fun parseEntry(cidr: String, maskHostBits: Boolean): String {
        val slash = cidr.indexOf('/')
        require(slash > 0 && slash == cidr.lastIndexOf('/')) { "Invalid route: $cidr" }
        val ip = cidr.substring(0, slash)
        require('[' !in ip && ']' !in ip && Utils.isPureIpAddress(ip)) { "Invalid route: $cidr" }
        val bytes = java.net.InetAddress.getByName(ip).address
        val maxPrefix = bytes.size * 8
        require((bytes.size == 16) == (':' in ip)) { "Invalid route: $cidr" }
        val prefix = cidr.substring(slash + 1).toIntOrNull()
        require(prefix != null && prefix in 0..maxPrefix) { "Invalid route: $cidr" }
        if (maskHostBits) {
            val masked = bytes.copyOf()
            for (bit in prefix until maxPrefix) {
                masked[bit / 8] = (masked[bit / 8].toInt() and (1 shl (7 - bit % 8)).inv()).toByte()
            }
            val normalizedIp = java.net.InetAddress.getByAddress(masked).hostAddress
                ?: throw IllegalArgumentException("Invalid route: $cidr")
            return "$normalizedIp/$prefix"
        }
        for (bit in prefix until maxPrefix) {
            require((bytes[bit / 8].toInt() and (1 shl (7 - bit % 8))) == 0) { "Route must use a network address: $cidr" }
        }
        return cidr
    }

    internal fun isValidIpv4Cidr(cidr: String): Boolean {
        val slash = cidr.indexOf('/')
        if (slash <= 0 || slash != cidr.lastIndexOf('/')) return false
        val ip = cidr.substring(0, slash)
        if (':' in ip || '[' in ip || ']' in ip || !Utils.isPureIpAddress(ip)) return false
        val prefix = cidr.substring(slash + 1).toIntOrNull() ?: return false
        if (prefix !in 0..32) return false
        val bytes = runCatching { java.net.InetAddress.getByName(ip).address }.getOrNull() ?: return false
        return bytes.size == 4
    }

    fun parse(value: String): List<String> = AddressList.split(value)
        .map { parseEntry(it, maskHostBits = false) }

    fun selected(context: Context, config: String, ipv6: Boolean): List<String> {
        val mode = MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_BYPASS_LAN, AppConfig.DEFAULT_VPN_BYPASS_LAN)
        val routes = when (mode) {
            "1" -> AndroidVpnSettings.publicRoutes() + listOf("2000::/3")
            "3" -> parse(custom(context)).also { require(it.isNotEmpty()) { "Custom VPN routes are empty" } }
            "0" -> {
                val root = runCatching {
                    Yaml(SafeConstructor(ConfigDocument.loaderOptions(allowDuplicateKeys = true))).load<Any>(config) as? Map<*, *>
                }.getOrNull()
                val tun = root?.get("tun") as? Map<*, *>
                val configured = listOf("route-address", "inet4-route-address", "inet6-route-address").flatMap { key ->
                    (tun?.get(key) as? List<*>).orEmpty()
                        .mapNotNull { entry -> entry?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                }
                if (configured.isEmpty()) {
                    listOf("0.0.0.0/0", "::/0")
                } else {
                    configured.flatMap { entry ->
                        entry.split(Regex("[\\s,]+")).filter(String::isNotBlank).map { parseEntry(it, maskHostBits = true) }
                    }
                }
            }
            else -> listOf("0.0.0.0/0", "::/0")
        }
        val filtered = routes.distinct().filter { ipv6 || ':' !in it }
        if (filtered.isEmpty()) {
            if (mode == "0") return listOf("0.0.0.0/0")
            throw IllegalArgumentException("No usable VPN routes after IPv6 filter")
        }
        return filtered
    }
}
