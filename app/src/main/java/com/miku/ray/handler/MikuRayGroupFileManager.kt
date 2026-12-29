package com.miku.ray.handler

import android.content.Context
import com.miku.ray.AppConfig
import com.miku.ray.MikuProfiles
import com.miku.ray.dto.entities.MikuRayExportPayload
import com.miku.ray.dto.entities.MikuRayExportedProfile
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.dto.entities.SubscriptionItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.fmt.AnytlsFmt
import com.miku.ray.fmt.Hysteria2Fmt
import com.miku.ray.fmt.ShadowsocksFmt
import com.miku.ray.fmt.SocksFmt
import com.miku.ray.fmt.TrojanFmt
import com.miku.ray.fmt.VlessFmt
import com.miku.ray.fmt.VmessFmt
import com.miku.ray.fmt.WireguardFmt
import com.miku.ray.util.JsonUtil
import com.miku.ray.util.MikuRayFileCrypto
import com.miku.ray.util.Utils
import java.io.File

object MikuRayGroupFileManager {

    const val FILE_EXTENSION = ".mikubox"
    const val LEGACY_FILE_EXTENSION = ".mikuray"

    fun buildGroupExportPayload(subscriptionId: String, groupName: String): MikuRayExportPayload? {
        val impl = MikuProfiles.impl ?: return buildLegacyGroupExportPayload(subscriptionId, groupName)
        val exportAll = subscriptionId.isBlank()
        impl.sync()

        val profiles = impl.list()
            .let { list -> if (exportAll) list else list.filter { it.groupId == subscriptionId } }
            .map { exportedProfile(it) }
        if (profiles.isEmpty()) return null

        val groupSettings = if (exportAll) {
            null
        } else {
            MmkvManager.decodeSubscription(subscriptionId)?.copy(remarks = groupName)
        }

        return MikuRayExportPayload(
            type = MikuRayExportPayload.TYPE_GROUP,
            name = groupName,
            groupSettings = groupSettings,
            profiles = profiles
        )
    }

    fun buildProfileExportPayload(guid: String): MikuRayExportPayload? {
        val impl = MikuProfiles.impl
        val exported = if (impl == null) {
            buildLegacyExportedProfile(guid)
        } else {
            impl.sync()
            impl.get(guid)?.let { exportedProfile(it) }
        } ?: return null
        return MikuRayExportPayload(
            type = MikuRayExportPayload.TYPE_PROFILE,
            name = exported.profile.remarks,
            profiles = listOf(exported)
        )
    }

    private fun buildLegacyGroupExportPayload(subscriptionId: String, groupName: String): MikuRayExportPayload? {
        val exportAll = subscriptionId.isBlank()
        val guids = if (exportAll) {
            MmkvManager.decodeAllServerList()
        } else {
            MmkvManager.decodeServerList(subscriptionId)
        }
        if (guids.isEmpty()) return null

        val profiles = guids.mapNotNull { buildLegacyExportedProfile(it) }
        if (profiles.isEmpty()) return null

        val groupSettings = if (exportAll) {
            null
        } else {
            MmkvManager.decodeSubscription(subscriptionId)?.copy(remarks = groupName)
        }

        return MikuRayExportPayload(
            type = MikuRayExportPayload.TYPE_GROUP,
            name = groupName,
            groupSettings = groupSettings,
            profiles = profiles
        )
    }

    private fun exportedProfile(profile: MikuProfiles.Profile): MikuRayExportedProfile {
        val metadata = MmkvManager.decodeServerConfig(profile.id)
            ?: ProfileItem(configType = EConfigType.CUSTOM)
        return MikuRayExportedProfile(
            profile = metadata.copy(
                remarks = profile.name,
                subscriptionId = profile.groupId,
            ),
            raw = profile.config,
        )
    }

    private fun buildLegacyExportedProfile(guid: String): MikuRayExportedProfile? {
        val profile = MmkvManager.decodeServerConfig(guid) ?: return null
        val raw = if (profile.configType == EConfigType.CUSTOM) MmkvManager.decodeServerRaw(guid) else null
        return MikuRayExportedProfile(profile = profile, raw = raw)
    }

    fun encryptPayloadToFile(context: Context, payload: MikuRayExportPayload, password: String, fileNamePrefix: String): File {
        val json = JsonUtil.toJson(payload)
        val encrypted = MikuRayFileCrypto.encrypt(json, password)
        val safeName = sanitizeFileName(fileNamePrefix)
        val file = File(context.cacheDir, "$safeName$FILE_EXTENSION")
        file.writeBytes(encrypted)
        return file
    }

    fun decryptPayloadFromFile(bytes: ByteArray, password: String): MikuRayExportPayload {
        val json = MikuRayFileCrypto.decrypt(bytes, password)
        val payload = JsonUtil.fromJsonSafe(json, MikuRayExportPayload::class.java)
            ?: throw MikuRayFileCrypto.MikuRayCryptoException("Malformed .mikubox/.mikuray payload")
        validatePayload(payload)
        return payload
    }

    private fun validatePayload(payload: MikuRayExportPayload) {
        if (isNull(payload.type) || isNull(payload.name) || isNull(payload.profiles)) {
            throw MikuRayFileCrypto.MikuRayCryptoException("Malformed .mikubox/.mikuray payload")
        }
        for (entry in payload.profiles) {
            if (isNull(entry) || isNull(entry.profile) || isNull(entry.profile.remarks) || isNull(entry.profile.configType)) {
                throw MikuRayFileCrypto.MikuRayCryptoException("Malformed .mikubox/.mikuray payload")
            }
        }
    }

    // Separate helper prevents the Kotlin compiler from eliding null checks on Gson-deserialized non-null fields.
    private fun isNull(value: Any?): Boolean = value == null

    fun importPayload(payload: MikuRayExportPayload, targetSubscriptionId: String): Int {
        val impl = MikuProfiles.impl ?: return importLegacyPayload(payload, targetSubscriptionId)
        if (payload.profiles.isEmpty()) return 0
        require(payload.profiles.none { it.isUnsupportedComposite() }) {
            "Legacy policy groups and proxy chains without a saved configuration cannot be imported."
        }
        val createdGroup = if (payload.type == MikuRayExportPayload.TYPE_GROUP) {
            createGroupWithUniqueName(impl, payload.name)
        } else {
            null
        }
        val destinationGroupId = createdGroup?.id ?: run {
            val target = targetSubscriptionId.ifEmpty { AppConfig.DEFAULT_SUBSCRIPTION_ID }
            target.takeIf { wanted -> impl.groups().any { it.id == wanted } }
                ?: AppConfig.DEFAULT_SUBSCRIPTION_ID
        }

        var count = 0
        val importedIds = mutableListOf<String>()
        val importOne = { exported: MikuRayExportedProfile ->
            val config = exported.raw?.takeIf { it.isNotBlank() }
            val savedId = if (config != null) {
                impl.save(null, exported.profile.remarks, config)
            } else {
                val link = exported.profile.toShareLink()
                impl.saveShareLink(null, exported.profile.remarks, link, null)
            }
            importedIds += savedId
            if (destinationGroupId != AppConfig.DEFAULT_SUBSCRIPTION_ID) {
                impl.moveToGroup(savedId, destinationGroupId)
            }
            count++
            Unit
        }

        if (createdGroup != null) {
            try {
                payload.profiles.forEach(importOne)
            } catch (_: Exception) {
                importedIds.forEach { runCatching { impl.remove(it) } }
                runCatching { impl.deleteGroup(createdGroup.id) }
                impl.sync()
                return 0
            }
        } else {
            payload.profiles.forEach { exported -> runCatching { importOne(exported) } }
        }
        impl.sync()
        return count
    }

    private fun createGroupWithUniqueName(impl: MikuProfiles.Impl, requested: String): MikuProfiles.Group {
        val base = requested.trim().ifEmpty { "Imported group" }
        val names = impl.groups().map { it.name.lowercase() }.toSet()
        var candidate = base
        var suffix = 2
        while (candidate.lowercase() in names) {
            candidate = "$base ($suffix)"
            suffix++
        }
        return impl.createGroup(candidate)
    }

    private fun MikuRayExportedProfile.isUnsupportedComposite(): Boolean =
        raw.isNullOrBlank() && profile.configType in setOf(EConfigType.POLICYGROUP, EConfigType.PROXYCHAIN)

    private fun ProfileItem.toShareLink(): String {
        val uri = when (configType) {
            EConfigType.VMESS -> VmessFmt.toUri(this)
            EConfigType.VLESS -> VlessFmt.toUri(this)
            EConfigType.TROJAN -> TrojanFmt.toUri(this)
            EConfigType.SHADOWSOCKS -> ShadowsocksFmt.toUri(this)
            EConfigType.SOCKS, EConfigType.HTTP -> SocksFmt.toUri(this)
            EConfigType.WIREGUARD -> WireguardFmt.toUri(this)
            EConfigType.ANYTLS -> AnytlsFmt.toUri(this)
            EConfigType.HYSTERIA2 -> Hysteria2Fmt.toUri(this)
            EConfigType.HYSTERIA -> toHysteria1Link()
            else -> throw IllegalArgumentException("Unsupported legacy profile type: $configType")
        }
        return configType.protocolScheme + uri
    }

    private fun ProfileItem.toHysteria1Link(): String {
        val query = linkedMapOf<String, String>()
        sni?.takeIf { it.isNotBlank() }?.let { query["peer"] = it }
        alpn?.takeIf { it.isNotBlank() }?.let { query["alpn"] = it }
        insecure?.let { query["insecure"] = if (it) "1" else "0" }
        obfsPassword?.takeIf { it.isNotBlank() }?.let { key ->
            query["obfs"] = "xplus"
            query["obfsParam"] = key
        }
        bandwidthUp?.takeIf { it.isNotBlank() }?.let { query["upmbps"] = it }
        bandwidthDown?.takeIf { it.isNotBlank() }?.let { query["downmbps"] = it }
        val queryString = query.entries.joinToString("&") { (key, value) ->
            "${android.net.Uri.encode(key)}=${android.net.Uri.encode(value)}"
        }
        val user = android.net.Uri.encode(password.orEmpty())
        val host = server.orEmpty().let { if (it.contains(':') && !it.startsWith("[")) "[$it]" else it }
        val port = serverPort?.takeIf { it.isNotBlank() } ?: "443"
        return "$user@$host:$port" + (if (queryString.isEmpty()) "" else "?$queryString") +
            "#${android.net.Uri.encode(remarks)}"
    }

    private fun importLegacyPayload(payload: MikuRayExportPayload, targetSubscriptionId: String): Int {
        val subId = if (payload.type == MikuRayExportPayload.TYPE_GROUP) {
            val newSubId = Utils.getUuid()

            val restoredSettings = (payload.groupSettings ?: SubscriptionItem())
            .copy(
                remarks = payload.name,
                addedTime = System.currentTimeMillis(),
                lastUpdated = -1
            )
            MmkvManager.encodeSubscription(newSubId, restoredSettings)
            newSubId
        } else {
            targetSubscriptionId.ifEmpty { AppConfig.DEFAULT_SUBSCRIPTION_ID }
        }

        var count = 0
        payload.profiles.forEach { exported ->
            val profile = exported.profile.copy(subscriptionId = subId)
            val newGuid = MmkvManager.encodeServerConfig("", profile)
            if (profile.configType == EConfigType.CUSTOM && !exported.raw.isNullOrBlank()) {
                MmkvManager.encodeServerRaw(newGuid, exported.raw)
            }
            count++
        }
        return count
    }

    fun sanitizeFileName(name: String): String {
        val cleaned = name.trim().ifEmpty { "MikuBox" }
        return cleaned.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80)
    }
}
