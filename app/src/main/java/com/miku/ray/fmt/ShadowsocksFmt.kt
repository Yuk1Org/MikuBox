package com.miku.ray.fmt

import com.miku.ray.AppConfig
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.enums.NetworkType
import com.miku.ray.extension.idnHost
import com.miku.ray.util.LogUtil
import com.miku.ray.util.Utils
import java.net.URI

object ShadowsocksFmt : FmtBase() {
    fun parse(str: String): ProfileItem? {
        return parseSip002(str) ?: parseLegacy(str)
    }

    fun parseSip002(str: String): ProfileItem? {
        val config = ProfileItem.create(EConfigType.SHADOWSOCKS)

        val uri = URI(Utils.fixIllegalUrl(str))
        if (uri.idnHost.isEmpty()) return null
        if (uri.port <= 0) return null
        if (uri.userInfo.isNullOrEmpty()) return null

        config.remarks = Utils.decodeURIComponent(uri.fragment.orEmpty()).let { it.ifEmpty { "none" } }
        config.server = uri.idnHost
        config.serverPort = uri.port.toString()

        val result = if (uri.userInfo.contains(":")) {
            uri.userInfo.split(":", limit = 2)
        } else {
            Utils.decode(uri.userInfo).split(":", limit = 2)
        }
        if (result.count() == 2) {
            config.method = result.first()
            config.password = result.last()
        }

        if (!uri.rawQuery.isNullOrEmpty()) {
            val queryParam = getQueryParam(uri)
            getItemFormQuery(config, queryParam)

            queryParam["plugin"]?.let { rawPlugin ->
                val parts = splitPluginOptions(rawPlugin)
                val queryPairs = HashMap<String, String>()
                for (pair in parts.drop(1)) {
                    val (key, value) = splitPluginKeyValue(pair)
                    if (value != null) {
                        queryPairs[key.trim()] = value
                    }
                }
                if (queryPairs["obfs"] == "http") {
                    config.network = NetworkType.TCP.type
                    config.headerType = "http"
                    config.host = queryPairs["obfs-host"]
                    config.path = queryPairs["path"]
                }
            }
        }

        return config
    }

    fun parseLegacy(str: String): ProfileItem? {
        val config = ProfileItem.create(EConfigType.SHADOWSOCKS)
        var result = str.replace(EConfigType.SHADOWSOCKS.protocolScheme, "")
        val indexSplit = result.indexOf("#")
        if (indexSplit > 0) {
            try {
                config.remarks =
                Utils.decodeURIComponent(result.substring(indexSplit + 1, result.length))
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to decode remarks in SS legacy URL", e)
            }

            result = result.substring(0, indexSplit)
        }

        val indexS = result.indexOf("@")
        result = if (indexS > 0) {
            Utils.decode(result.substring(0, indexS)) + result.substring(
                indexS,
                result.length
            )
        } else {
            Utils.decode(result)
        }

        val legacyPattern = "^(.+?):(.*)@(.+?):(\\d+?)/?$".toRegex()
        val match = legacyPattern.matchEntire(result) ?: return null

        config.server = match.groupValues[3].removeSurrounding("[", "]")
        config.serverPort = match.groupValues[4]
        config.password = match.groupValues[2]
        config.method = match.groupValues[1].lowercase()

        return config
    }

    fun toUri(config: ProfileItem): String {
        val pw = "${config.method.orEmpty()}:${config.password.orEmpty()}"
        val dicQuery = if (config.headerType.equals("http", ignoreCase = true)) {
            val pluginParts = mutableListOf("obfs-local", "obfs=http")
            config.host?.trim()?.takeIf { it.isNotEmpty() }?.let {
                pluginParts += "obfs-host=${escapePluginOptionValue(it)}"
            }
            config.path?.trim()?.takeIf { it.isNotEmpty() }?.let {
                pluginParts += "path=${escapePluginOptionValue(it)}"
            }
            hashMapOf("plugin" to pluginParts.joinToString(";"))
        } else {
            null
        }

        return toUri(config, Utils.encode(pw, true), dicQuery)
    }

    private fun escapePluginOptionValue(value: String): String =
        buildString(value.length) {
            for (ch in value) {
                if (ch == '\\' || ch == ';' || ch == '=') append('\\')
                append(ch)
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
}
