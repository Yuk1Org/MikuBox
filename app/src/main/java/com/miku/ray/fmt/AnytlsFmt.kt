package com.miku.ray.fmt

import com.miku.ray.AppConfig
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.extension.nullIfBlank

/**
 * AnyTLS share links:
 * `anytls://password@host:port?sni=&insecure=&fp=&alpn=#name`.
 *
 * The password is encoded verbatim as the userinfo so passwords containing
 * `:` round-trip intact through percent-encoding.
 */
object AnytlsFmt : FmtBase() {
    fun toUri(config: ProfileItem): String {
        val password = config.password.orEmpty()
        val dicQuery = HashMap<String, String>()
        config.sni?.nullIfBlank()?.let { dicQuery["sni"] = it }
        config.alpn?.nullIfBlank()?.let { rawAlpn ->
            val normalized = rawAlpn.split(',', ' ', '\t', '\r', '\n')
                .map(String::trim)
                .filter(String::isNotEmpty)
                .joinToString(",")
            if (normalized.isNotEmpty()) {
                dicQuery["alpn"] = normalized
            }
        }
        config.fingerPrint?.nullIfBlank()?.let { dicQuery["fp"] = it }
        config.insecure?.let { dicQuery["insecure"] = if (it) "1" else "0" }
        return toUri(config, password, dicQuery)
    }
}
