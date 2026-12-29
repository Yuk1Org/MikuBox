package com.miku.ray.util

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.JsonSerializationContext
import com.google.gson.JsonSerializer
import com.google.gson.reflect.TypeToken
import com.miku.ray.AppConfig
import com.miku.ray.dto.GitHubRelease
import com.miku.ray.dto.ReleaseVersionFile
import com.miku.ray.dto.entities.MikuRayExportPayload
import com.miku.ray.dto.entities.MikuRayExportedProfile
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.dto.entities.SubscriptionItem
import com.miku.ray.enums.EConfigType
import java.lang.reflect.Type

object JsonUtil {
    private val gson: Gson = GsonBuilder()
        .registerTypeAdapter(ProfileItem::class.java, ProfileItemAdapter())
        .registerTypeAdapter(GitHubRelease::class.java, GitHubReleaseAdapter())
        .registerTypeAdapter(GitHubRelease.Asset::class.java, AssetAdapter())
        .registerTypeAdapter(ReleaseVersionFile::class.java, ReleaseVersionFileAdapter())
        .registerTypeAdapter(MikuRayExportPayload::class.java, ExportPayloadAdapter())
        .registerTypeAdapter(MikuRayExportedProfile::class.java, ExportedProfileAdapter())
        .registerTypeAdapter(SubscriptionItem::class.java, SubscriptionItemAdapter())
        .create()

    fun toJson(src: Any?): String {
        return gson.toJson(src)
    }

    fun <T> fromJson(src: String, cls: Class<T>): T? {
        return gson.fromJson(src, cls)
    }

    fun <T> fromJsonSafe(src: String, cls: Class<T>): T? {
        return try {
            gson.fromJson(src, cls)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to parse JSON", e)
            null
        }
    }

    fun toJsonPretty(src: Any?): String? {
        if (src == null) return null
        val gsonPre = GsonBuilder()
        .setPrettyPrinting()
        .disableHtmlEscaping()
        .registerTypeAdapter(
            object : TypeToken<Double>() {}.type,
            JsonSerializer { value: Double?, _: Type?, _: JsonSerializationContext? ->
                when {
                    value == null -> null
                    value.isFinite() && value % 1.0 == 0.0 &&
                        value >= Int.MIN_VALUE.toDouble() && value <= Int.MAX_VALUE.toDouble() ->
                        JsonPrimitive(value.toInt())
                    else -> JsonPrimitive(value)
                }
            }
        )
        .create()
        return gsonPre.toJson(src)
    }

    fun parseString(src: String?): JsonObject? {
        if (src == null) return null
        try {
            return JsonParser.parseString(src).getAsJsonObject()
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to parse JSON string", e)
            return null
        }
    }

    fun parseHeadersToMap(headersJson: String?): Map<String, String> {
        val headerMap = mutableMapOf<String, String>()
        val jsonObject = parseString(headersJson) ?: return headerMap
        try {
            for ((key, jsonElement) in jsonObject.entrySet()) {
                if (key.isNullOrBlank() || jsonElement == null || jsonElement.isJsonNull) {
                    continue
                }
                val value = if (jsonElement.isJsonPrimitive) jsonElement.asString else jsonElement.toString()
                if (value.isNotBlank()) {
                    headerMap[key] = value
                }
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to parse headers JSON", e)
        }
        return headerMap
    }

    // region adapters

    private class ProfileItemAdapter : JsonDeserializer<ProfileItem> {
        override fun deserialize(
            json: JsonElement,
            typeOfT: Type?,
            context: JsonDeserializationContext?,
        ): ProfileItem {
            val obj = json.takeIf { it.isJsonObject }?.asJsonObject
                ?: throw JsonParseException("ProfileItem must be a JSON object")
            if (obj.has("configType") && !obj.get("configType").isJsonNull &&
                (!obj.get("configType").isJsonPrimitive || !obj.get("configType").asJsonPrimitive.isString)
            ) {
                throw JsonParseException("ProfileItem.configType must be a string")
            }
            val configTypeName = obj.str("configType")
                ?: throw JsonParseException("ProfileItem.configType is required")
            val configType = EConfigType.entries.firstOrNull { it.name == configTypeName }
                ?: throw JsonParseException("Unknown ProfileItem.configType: $configTypeName")
            return ProfileItem(
                configVersion = obj.intVal("configVersion") ?: 4,
                configType = configType,
                subscriptionId = obj.str("subscriptionId") ?: "",
                addedTime = obj.longVal("addedTime") ?: System.currentTimeMillis(),
                remarks = obj.str("remarks") ?: "",
                description = obj.str("description"),
                server = obj.str("server"),
                serverPort = obj.str("serverPort"),
                password = obj.str("password"),
                method = obj.str("method"),
                flow = obj.str("flow"),
                username = obj.str("username"),
                network = obj.str("network"),
                headerType = obj.str("headerType"),
                host = obj.str("host"),
                path = obj.str("path"),
                seed = obj.str("seed"),
                kcpMtu = obj.intVal("kcpMtu"),
                kcpTti = obj.intVal("kcpTti"),
                quicSecurity = obj.str("quicSecurity"),
                quicKey = obj.str("quicKey"),
                mode = obj.str("mode"),
                serviceName = obj.str("serviceName"),
                authority = obj.str("authority"),
                xhttpMode = obj.str("xhttpMode"),
                xhttpExtra = obj.str("xhttpExtra"),
                finalMask = obj.str("finalMask"),
                security = obj.str("security"),
                sni = obj.str("sni"),
                alpn = obj.str("alpn"),
                fingerPrint = obj.str("fingerPrint"),
                insecure = obj.boolVal("insecure"),
                echConfigList = obj.str("echConfigList"),
                verifyPeerCertByName = obj.str("verifyPeerCertByName"),
                pinnedCA256 = obj.str("pinnedCA256"),
                publicKey = obj.str("publicKey"),
                shortId = obj.str("shortId"),
                spiderX = obj.str("spiderX"),
                mldsa65Verify = obj.str("mldsa65Verify"),
                secretKey = obj.str("secretKey"),
                preSharedKey = obj.str("preSharedKey"),
                localAddress = obj.str("localAddress"),
                reserved = obj.str("reserved"),
                mtu = obj.intVal("mtu"),
                obfsPassword = obj.str("obfsPassword"),
                portHopping = obj.str("portHopping"),
                portHoppingInterval = obj.str("portHoppingInterval"),
                pinSHA256 = obj.str("pinSHA256"),
                bandwidthDown = obj.str("bandwidthDown"),
                bandwidthUp = obj.str("bandwidthUp"),
                policyGroupType = obj.str("policyGroupType"),
                policyGroupSubscriptionId = obj.str("policyGroupSubscriptionId"),
                policyGroupFilter = obj.str("policyGroupFilter"),
                policyGroupTestOutbounds = obj.boolVal("policyGroupTestOutbounds"),
                policyGroupFallbackTag = obj.str("policyGroupFallbackTag"),
                policyGroupObservatoryLeastPingInterval = obj.str("policyGroupObservatoryLeastPingInterval"),
                policyGroupObservatoryLeastLoadInterval = obj.str("policyGroupObservatoryLeastLoadInterval"),
                policyGroupObservatoryLeastLoadMethod = obj.str("policyGroupObservatoryLeastLoadMethod"),
                policyGroupObservatoryLeastLoadSampling = obj.str("policyGroupObservatoryLeastLoadSampling"),
                policyGroupObservatoryLeastLoadTimeout = obj.str("policyGroupObservatoryLeastLoadTimeout"),
                proxyChainProfiles = obj.str("proxyChainProfiles"),
                browserDialerMode = obj.str("browserDialerMode"),
                customProtocol = obj.str("customProtocol"),
                muxEnabled = obj.boolVal("muxEnabled"),
                muxConcurrency = obj.str("muxConcurrency"),
                muxXudpConcurrency = obj.str("muxXudpConcurrency"),
                muxXudpQuic = obj.str("muxXudpQuic"),
            )
        }
    }

    private class GitHubReleaseAdapter : JsonDeserializer<GitHubRelease> {
        override fun deserialize(
            json: JsonElement,
            typeOfT: Type?,
            context: JsonDeserializationContext?,
        ): GitHubRelease {
            val obj = json.takeIf { it.isJsonObject }?.asJsonObject
                ?: throw JsonParseException("GitHubRelease must be a JSON object")
            val assetsEl = obj.get("assets")
            if (assetsEl != null && !assetsEl.isJsonNull && !assetsEl.isJsonArray) {
                throw JsonParseException("GitHubRelease.assets must be an array")
            }
            val assets: List<GitHubRelease.Asset> = (assetsEl?.takeIf { it.isJsonArray }?.asJsonArray)?.mapNotNull { element ->
                if (element == null || element.isJsonNull) return@mapNotNull null
                if (!element.isJsonObject) throw JsonParseException("GitHubRelease.assets entries must be objects")
                JsonUtil.gson.fromJson(element, GitHubRelease.Asset::class.java)
            } ?: emptyList()
            return GitHubRelease(
                tagName = obj.requiredStr("tag_name") ?: "",
                htmlUrl = obj.requiredStr("html_url") ?: "",
                body = obj.requiredStr("body") ?: "",
                assets = assets,
                prerelease = obj.requiredBool("prerelease") ?: false,
                publishedAt = obj.requiredStr("published_at") ?: "",
            )
        }
    }

    private class AssetAdapter : JsonDeserializer<GitHubRelease.Asset> {
        override fun deserialize(
            json: JsonElement,
            typeOfT: Type?,
            context: JsonDeserializationContext?,
        ): GitHubRelease.Asset {
            val obj = json.takeIf { it.isJsonObject }?.asJsonObject
                ?: throw JsonParseException("GitHubRelease.Asset must be a JSON object")
            return GitHubRelease.Asset(
                name = obj.requiredStr("name") ?: "",
                browserDownloadUrl = obj.requiredStr("browser_download_url") ?: "",
            )
        }
    }

    private class ReleaseVersionFileAdapter : JsonDeserializer<ReleaseVersionFile> {
        override fun deserialize(
            json: JsonElement,
            typeOfT: Type?,
            context: JsonDeserializationContext?,
        ): ReleaseVersionFile {
            val obj = json.takeIf { it.isJsonObject }?.asJsonObject
                ?: throw JsonParseException("ReleaseVersionFile must be a JSON object")
            return ReleaseVersionFile(
                versionCode = obj.requiredLong("versionCode"),
                versionName = obj.requiredStr("versionName") ?: "",
            )
        }
    }

    private class ExportPayloadAdapter : JsonDeserializer<MikuRayExportPayload> {
        override fun deserialize(
            json: JsonElement,
            typeOfT: Type?,
            context: JsonDeserializationContext?,
        ): MikuRayExportPayload {
            val obj = json.takeIf { it.isJsonObject }?.asJsonObject
                ?: throw JsonParseException("Export payload must be a JSON object")
            val type = obj.str("type") ?: throw JsonParseException("Export payload.type is required")
            val name = obj.str("name") ?: throw JsonParseException("Export payload.name is required")
            val profilesEl = obj.get("profiles")?.takeIf { it.isJsonArray }
                ?: throw JsonParseException("Export payload.profiles is required")
            val profiles = profilesEl.asJsonArray.mapIndexed { index, element ->
                if (element == null || element.isJsonNull || !element.isJsonObject) {
                    throw JsonParseException("Export payload.profiles[$index] must be an object")
                }
                JsonUtil.gson.fromJson(element, MikuRayExportedProfile::class.java)
                    ?: throw JsonParseException("Invalid export payload profile at $index")
            }
            val groupSettings = obj.get("groupSettings")?.takeIf { it.isJsonObject }?.let {
                JsonUtil.gson.fromJson(it, SubscriptionItem::class.java)
            }
            val formatVersionEl = obj.get("formatVersion")
            val formatVersion = when {
                formatVersionEl == null -> 1
                formatVersionEl.isJsonNull || !formatVersionEl.isJsonPrimitive || !formatVersionEl.asJsonPrimitive.isNumber ->
                    throw JsonParseException("Export payload.formatVersion must be an integer")
                else -> runCatching { formatVersionEl.asInt }.getOrNull()
                    ?: throw JsonParseException("Export payload.formatVersion must be an integer")
            }
            return MikuRayExportPayload(
                formatVersion = formatVersion,
                type = type,
                name = name,
                exportedTime = obj.longVal("exportedTime") ?: System.currentTimeMillis(),
                groupSettings = groupSettings,
                profiles = profiles,
            )
        }
    }

    private class ExportedProfileAdapter : JsonDeserializer<MikuRayExportedProfile> {
        override fun deserialize(
            json: JsonElement,
            typeOfT: Type?,
            context: JsonDeserializationContext?,
        ): MikuRayExportedProfile {
            val obj = json.takeIf { it.isJsonObject }?.asJsonObject
                ?: throw JsonParseException("Exported profile must be a JSON object")
            val profileEl = obj.get("profile")?.takeIf { it.isJsonObject }
                ?: throw JsonParseException("Exported profile.profile is required")
            val profileObj = profileEl.asJsonObject
            if (profileObj.str("remarks") == null) {
                throw JsonParseException("Exported profile.remarks is required")
            }
            val profile = JsonUtil.gson.fromJson(profileEl, ProfileItem::class.java)
                ?: throw JsonParseException("Invalid exported profile item")
            val raw = when (val rawEl = obj.get("raw")) {
                null -> null
                else -> if (rawEl.isJsonNull) null else rawEl.takeIf { it.isJsonPrimitive }?.asString
            }
            return MikuRayExportedProfile(profile = profile, raw = raw)
        }
    }

    private class SubscriptionItemAdapter : JsonDeserializer<SubscriptionItem> {
        override fun deserialize(
            json: JsonElement,
            typeOfT: Type?,
            context: JsonDeserializationContext?,
        ): SubscriptionItem {
            val obj = json.takeIf { it.isJsonObject }?.asJsonObject
                ?: throw JsonParseException("SubscriptionItem must be a JSON object")
            return SubscriptionItem(
                remarks = obj.str("remarks") ?: "",
                url = obj.str("url") ?: "",
                enabled = obj.boolVal("enabled") ?: true,
                addedTime = obj.longVal("addedTime") ?: System.currentTimeMillis(),
                lastUpdated = obj.longVal("lastUpdated") ?: -1L,
                autoUpdate = obj.boolVal("autoUpdate") ?: false,
                updateInterval = obj.longVal("updateInterval") ?: 1440L,
                prevProfile = obj.str("prevProfile"),
                nextProfile = obj.str("nextProfile"),
                filter = obj.str("filter"),
                networkFilter = obj.str("networkFilter"),
                protocolFilter = obj.str("protocolFilter"),
                allowInsecureUrl = obj.boolVal("allowInsecureUrl") ?: false,
                userAgent = obj.str("userAgent"),
                requestHeaders = obj.str("requestHeaders"),
                tabIcon = obj.str("tabIcon"),
                bytesUsed = obj.longVal("bytesUsed") ?: -1L,
                bytesRemaining = obj.longVal("bytesRemaining") ?: -1L,
                expiresAt = obj.longVal("expiresAt") ?: -1L,
            )
        }
    }

    private fun JsonObject.str(name: String): String? {
        val element = get(name) ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        val primitive = element.asJsonPrimitive
        if (!primitive.isString) return null
        return runCatching { primitive.asString }.getOrNull()
    }

    /** Strict accessors: an absent/null field yields null, a present value of
     *  the wrong JSON type is a parse error instead of a silent default. */
    private fun JsonObject.requiredStr(name: String): String? {
        val element = get(name) ?: return null
        if (element.isJsonNull) return null
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) {
            throw JsonParseException("$name must be a string")
        }
        return element.asJsonPrimitive.asString
    }

    private fun JsonObject.requiredBool(name: String): Boolean? {
        val element = get(name) ?: return null
        if (element.isJsonNull) return null
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isBoolean) {
            throw JsonParseException("$name must be a boolean")
        }
        return element.asJsonPrimitive.asBoolean
    }

    private fun JsonObject.requiredLong(name: String): Long? {
        val element = get(name) ?: return null
        if (element.isJsonNull) return null
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) {
            throw JsonParseException("$name must be a number")
        }
        return runCatching { element.asJsonPrimitive.asLong }.getOrNull() ?: throw JsonParseException("$name must be an integer")
    }

    private fun JsonObject.intVal(name: String): Int? {
        val element = get(name) ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        return runCatching { element.asInt }.getOrNull()
    }

    private fun JsonObject.longVal(name: String): Long? {
        val element = get(name) ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        val primitive = element.asJsonPrimitive
        if (!primitive.isNumber) return null
        return runCatching { primitive.asLong }.getOrNull()
    }

    private fun JsonObject.boolVal(name: String): Boolean? {
        val element = get(name) ?: return null
        if (element.isJsonNull || !element.isJsonPrimitive) return null
        val primitive = element.asJsonPrimitive
        if (!primitive.isBoolean) return null
        return primitive.asBoolean
    }


    // endregion
}
