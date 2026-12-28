package com.miku.ray.ui.userasset

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.miku.ray.AppConfig
import com.miku.ray.dto.UrlContentRequest
import com.miku.ray.dto.entities.AssetUrlCache
import com.miku.ray.dto.entities.AssetUrlItem
import com.miku.ray.extension.concatUrl
import com.miku.ray.handler.MmkvManager
import com.miku.ray.util.HttpUtil
import com.miku.ray.util.LogUtil
import com.miku.ray.util.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

internal data class AssetFileMetadata(val length: Long, val lastModified: Long)

internal data class UserAssetUiState(
    val assets: List<AssetUrlCache> = emptyList(),
    val fileMetadata: Map<String, AssetFileMetadata> = emptyMap()
)

class UserAssetViewModel : ViewModel() {
    companion object {
        const val GEOIP_METADB = "geoip.metadb"

        private val RESERVED_MIHOMO_FILES = setOf(
            "config.yaml",
            "cache.db",
            "core.log",
            "core-stderr.log",
        )

        fun isBuiltInGeoAssetName(raw: String?): Boolean {
            val lower = raw?.trim()?.lowercase(java.util.Locale.ROOT) ?: return false
            return lower == AppConfig.GEOSITE_DAT.lowercase(java.util.Locale.ROOT) ||
                lower == AppConfig.GEOIP_DAT.lowercase(java.util.Locale.ROOT) ||
                lower == AppConfig.GEOIP_ONLY_CN_PRIVATE_DAT.lowercase(java.util.Locale.ROOT) ||
                lower == GEOIP_METADB.lowercase(java.util.Locale.ROOT)
        }

        fun sanitizeAssetFileName(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim()
            if (
                trimmed.startsWith('.') ||
                trimmed.indexOf('\u0000') >= 0 ||
                trimmed.indexOf('/') >= 0 ||
                trimmed.indexOf('\\') >= 0 ||
                trimmed == "." ||
                trimmed == ".." ||
                trimmed.any { ch ->
                    Character.isISOControl(ch) ||
                        ch in '\u202A'..'\u202E' ||
                        ch in '\u2066'..'\u2069' ||
                        ch == '\u200E' || ch == '\u200F' || ch == '\u061C'
                }
            ) {
                return null
            }
            val lower = trimmed.lowercase(java.util.Locale.ROOT)
            if (lower in RESERVED_MIHOMO_FILES || lower.endsWith(".part")) {
                return null
            }
            return trimmed
        }

        @androidx.annotation.VisibleForTesting
        fun isValidDownloadedAsset(file: File): Boolean {
            if (!file.isFile || file.length() == 0L) return false
            val prefix = ByteArray(128)
            val read = runCatching { file.inputStream().use { it.read(prefix) } }.getOrDefault(0)
            if (read <= 0) return false
            val head = String(prefix, 0, read, Charsets.ISO_8859_1).trimStart().lowercase(java.util.Locale.ROOT)
            return !head.startsWith("<")
        }
    }

    private val builtInGeoFiles = listOf(
        AppConfig.GEOSITE_DAT,
        AppConfig.GEOIP_DAT,
        AppConfig.GEOIP_ONLY_CN_PRIVATE_DAT
    )

    private val _uiState = MutableStateFlow(UserAssetUiState())
    internal val uiState: StateFlow<UserAssetUiState> = _uiState.asStateFlow()
    private var reloadJob: Job? = null

    fun reload(geoFilesSource: String, extDir: File): Job {
        reloadJob?.cancel()
        return viewModelScope.launch(Dispatchers.IO) {
            val snapshot = buildAssetList(MmkvManager.decodeAssetUrls(), geoFilesSource)
            val files = extDir.listFiles().orEmpty().associateBy { it.name }
            val metadata = snapshot.mapNotNull { asset ->
                val safeName = sanitizeAssetFileName(asset.assetUrl.remarks)
                safeName?.let { files[it] }?.let { file ->
                    asset.guid to AssetFileMetadata(file.length(), file.lastModified())
                }
            }.toMap()

            ensureActive()
            _uiState.value = UserAssetUiState(snapshot, metadata)
        }.also { reloadJob = it }
    }

    private fun buildAssetList(
        decodedAssets: List<AssetUrlCache>?,
        geoFilesSource: String
    ): List<AssetUrlCache> {
        val savedAssets = decodedAssets ?: emptyList()
        val builtInItems = builtInGeoFiles
            .filter { geoFile -> savedAssets.none { it.assetUrl.remarks.trim().equals(geoFile, ignoreCase = true) } }
            .map {
                AssetUrlCache(
                    Utils.getUuid(),
                    AssetUrlItem(
                        it,
                        String.format(AppConfig.GITHUB_DOWNLOAD_URL, geoFilesSource).concatUrl(it),
                        locked = true
                    )
                )
            }
        val bundledMetadb = if (savedAssets.none { it.assetUrl.remarks.trim().equals(GEOIP_METADB, ignoreCase = true) }) {
            listOf(AssetUrlCache(Utils.getUuid(), AssetUrlItem(GEOIP_METADB, "file", locked = true)))
        } else {
            emptyList()
        }

        return (builtInItems + bundledMetadb + savedAssets).map { cache ->
            if (isBuiltInGeoAssetName(cache.assetUrl.remarks)) {
                cache.copy(
                    assetUrl = cache.assetUrl.copy(
                        url = if (cache.assetUrl.remarks.trim().equals(AppConfig.GEOIP_ONLY_CN_PRIVATE_DAT, ignoreCase = true)) {
                            AppConfig.GEOIP_ONLY_CN_PRIVATE_URL
                        } else {
                            cache.assetUrl.url
                        },
                        locked = true,
                    )
                )
            } else {
                cache
            }
        }
    }

    fun downloadGeoFiles(
        extDir: File,
        httpPort: Int,
        proxyUsername: String? = null,
        proxyPassword: String? = null
    ): GeoDownloadResult {
        val snapshot = uiState.value.assets
        var successCount = 0
        val failures = mutableListOf<String>()

        snapshot.forEach { cache ->
            val item = cache.assetUrl
            if (item.url.isBlank() || item.url == "file") return@forEach
            val portsToTry = if (httpPort == 0) listOf(0) else listOf(httpPort, 0)
            val downloaded = portsToTry.any { port ->
                if (port == 0 && httpPort != 0) {
                    LogUtil.w(AppConfig.TAG, "Proxy download failed for ${item.remarks}; falling back to direct connection")
                }
                tryDownload(item, extDir, port, proxyUsername, proxyPassword)
            }
            if (downloaded) {
                successCount++
            } else {
                failures.add(item.remarks)
            }
        }

        return GeoDownloadResult(successCount, failures.size, failures)
    }

    private fun tryDownload(
        item: AssetUrlItem,
        extDir: File,
        httpPort: Int,
        proxyUsername: String? = null,
        proxyPassword: String? = null
    ): Boolean {
        if (item.url.isBlank() || item.url == "file") return false
        val safeName = sanitizeAssetFileName(item.remarks) ?: return false
        if (!extDir.exists() && !extDir.mkdirs()) return false
        val canonicalDir = runCatching { extDir.canonicalFile }.getOrNull() ?: return false
        val target = File(extDir, safeName)
        if (runCatching { target.canonicalFile.parentFile }.getOrNull() != canonicalDir) {
            return false
        }
        val targetTemp = try {
            File.createTempFile("miku_asset_", ".tmp", extDir)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to create temp file for geo asset: $safeName", e)
            return false
        }
        if (
            runCatching { targetTemp.canonicalFile.parentFile }.getOrNull() != canonicalDir ||
            runCatching { targetTemp.canonicalFile == target.canonicalFile }.getOrDefault(true)
        ) {
            targetTemp.delete()
            return false
        }
        var moved = false
        try {
            if (
                HttpUtil.downloadToFile(
                    UrlContentRequest(
                        url = item.url,
                        timeout = 15000,
                        httpPort = httpPort,
                        proxyUsername = proxyUsername,
                        proxyPassword = proxyPassword
                    ),
                    targetTemp
                )
            ) {
                if (!isValidDownloadedAsset(targetTemp)) {
                    LogUtil.w(AppConfig.TAG, "Rejected empty or HTML geo asset payload: $safeName")
                    return false
                }
                moved = targetTemp.renameTo(target)
                return moved
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to download geo file: $safeName", e)
        } finally {
            if (!moved) {
                targetTemp.delete()
            }
        }
        return false
    }

    data class GeoDownloadResult(
        val successCount: Int,
        val failureCount: Int,
        val failedAssets: List<String>
    )
}
