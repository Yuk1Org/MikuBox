package com.miku.ray.fmt

import com.miku.ray.AppConfig
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.enums.NetworkType
import com.miku.ray.extension.idnHost
import com.miku.ray.extension.isNotNullEmpty
import com.miku.ray.extension.nullIfBlank
import com.miku.ray.handler.MmkvManager
import com.miku.ray.util.Utils
import java.net.URI

object Hysteria2Fmt : FmtBase() {
    fun parse(str: String): ProfileItem {
        val config = ProfileItem.create(EConfigType.HYSTERIA2)

        val uri = URI(Utils.fixIllegalUrl(str))
        config.remarks = Utils.decodeURIComponent(uri.fragment.orEmpty()).let { it.ifEmpty { "none" } }
        config.server = uri.idnHost
        config.serverPort = (uri.port.takeIf { it > 0 } ?: 443).toString()
        config.password = uri.userInfo
        config.security = AppConfig.TLS
        config.network = NetworkType.HYSTERIA.type

        if (!uri.rawQuery.isNullOrEmpty()) {
            val queryParam = getQueryParam(uri)

            getItemFormQuery(config, queryParam)

            config.security = queryParam["security"] ?: AppConfig.TLS
            config.obfsPassword = queryParam["obfs-password"]
            config.portHopping = queryParam["mport"]?.trim()?.nullIfBlank()
            config.portHoppingInterval = queryParam["hop-interval"]?.trim()?.nullIfBlank()
            config.bandwidthUp = (queryParam["up"] ?: queryParam["upmbps"])?.trim()?.nullIfBlank()
            config.bandwidthDown = (queryParam["down"] ?: queryParam["downmbps"])?.trim()?.nullIfBlank()
            config.pinnedCA256 = queryParam["pinSHA256"]

        }

        return config
    }

    fun toUri(config: ProfileItem): String {
        val dicQuery = HashMap<String, String>()

        config.security.let { if (it != null) dicQuery["security"] = it }
        config.sni?.nullIfBlank()?.let { dicQuery["sni"] = it }
        config.alpn?.nullIfBlank()?.let { dicQuery["alpn"] = it }
        config.insecure.let { dicQuery["insecure"] = if (it == true) "1" else "0" }

        if (config.obfsPassword.isNotNullEmpty()) {
            dicQuery["obfs"] = "salamander"
            dicQuery["obfs-password"] = config.obfsPassword.orEmpty()
        }
        config.portHopping?.trim()?.nullIfBlank()?.let {
            dicQuery["mport"] = it
        }
        config.portHoppingInterval?.trim()?.nullIfBlank()?.let {
            dicQuery["hop-interval"] = it
        }
        config.bandwidthUp?.trim()?.nullIfBlank()?.let {
            dicQuery["up"] = it
        }
        config.bandwidthDown?.trim()?.nullIfBlank()?.let {
            dicQuery["down"] = it
        }
        if (config.pinnedCA256.isNotNullEmpty()) {
            dicQuery["pinSHA256"] = config.pinnedCA256.orEmpty()
        }

        return toUri(config, config.password, dicQuery)
    }
}
