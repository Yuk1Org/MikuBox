package com.miku.ray.handler

import android.content.Context
import android.os.Build
import com.miku.ray.AppConfig
import com.miku.ray.BuildConfig
import com.miku.ray.dto.CheckUpdateResult
import com.miku.ray.dto.GitHubRelease
import com.miku.ray.dto.ReleaseVersionFile
import com.miku.ray.dto.UrlContentRequest
import com.miku.ray.extension.concatUrl
import com.miku.ray.util.HttpUtil
import com.miku.ray.util.JsonUtil
import com.miku.ray.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.BigInteger

object UpdateCheckerManager {

    /** The release's version.json asset, written by the release workflow. */
    private const val VERSION_ASSET = "version.json"

    suspend fun checkForUpdate(context: Context, includePreRelease: Boolean = false): CheckUpdateResult = withContext(Dispatchers.IO) {
        val url = if (includePreRelease) {
            AppConfig.APP_API_URL
        } else {
            AppConfig.APP_API_URL.concatUrl("latest")
        }

        val proxyUsername = SettingsManager.getSocksUsername()
        val proxyPassword = SettingsManager.getSocksPassword()

        var response = HttpUtil.getUrlContent(
            UrlContentRequest(
                url = url,
                timeout = 5000
            )
        )
        if (response.isNullOrEmpty()) {
            val httpPort = SettingsManager.getHttpPort()
            response = HttpUtil.getUrlContent(
                UrlContentRequest(
                    url = url,
                    timeout = 5000,
                    httpPort = httpPort,
                    proxyUsername = proxyUsername,
                    proxyPassword = proxyPassword
                )
            )
            ?: throw IllegalStateException("Failed to get response")
        }

        val latestRelease = if (includePreRelease) {
            JsonUtil.fromJsonSafe(response, Array<GitHubRelease>::class.java)
            ?.firstOrNull()
            ?: throw IllegalStateException("No pre-release found")
        } else {
            JsonUtil.fromJsonSafe(response, GitHubRelease::class.java)
        }
        val (installedVersion, installedCode) = installedPackageVersion(context)
        return@withContext evaluateRelease(
            latestRelease = latestRelease,
            installedVersion = installedVersion,
            installedCode = installedCode,
            abi = Build.SUPPORTED_ABIS.firstOrNull(),
            fetchVersionJson = { assetUrl -> fetchAsset(assetUrl, proxyUsername, proxyPassword) },
        )
    }

    @androidx.annotation.VisibleForTesting
    fun evaluateRelease(
        latestRelease: GitHubRelease?,
        installedVersion: String,
        installedCode: Long,
        abi: String?,
        fetchVersionJson: (String) -> String?,
    ): CheckUpdateResult {
        if (latestRelease == null) {
            return CheckUpdateResult(hasUpdate = false)
        }

        val latestVersion = latestRelease.tagName.orEmpty().removePrefix("v")
        LogUtil.i(
            AppConfig.TAG,
            "Found release: $latestVersion (current: $installedVersion/$installedCode)"
        )

        // Updates are decided by the release's version code (version.json),
        // not by parsing version names; the name compare is only the fallback
        // for a release published without the asset.
        val assets = latestRelease.assets.orEmpty().filterNotNull()
        val versionAssetUrl = assets.firstOrNull { it.name == VERSION_ASSET }
            ?.browserDownloadUrl
            ?.takeIf { it.isNotBlank() }
        val latestCode = versionAssetUrl
            ?.let(fetchVersionJson)
            ?.let { JsonUtil.fromJsonSafe(it, ReleaseVersionFile::class.java)?.versionCode }
        val hasUpdate = when (latestCode) {
            null -> latestVersion.isNotBlank() && compareVersions(latestVersion, installedVersion) > 0
            else -> latestCode > installedCode
        }
        if (!hasUpdate) {
            return CheckUpdateResult(hasUpdate = false)
        }

        return CheckUpdateResult(
            hasUpdate = true,
            latestVersion = latestVersion,
            releaseNotes = latestRelease.body.orEmpty(),
            releaseUrl = latestRelease.htmlUrl.orEmpty().ifBlank {
                AppConfig.APP_API_URL.concatUrl("latest")
            },
            downloadUrl = abi?.let { runCatching { getDownloadUrl(latestRelease, it) }.getOrNull() },
            isPreRelease = latestRelease.prerelease == true
        )
    }

    /** The installed app's own version, straight from PackageManager: it is the
     *  authority regardless of what any compiled-in constant says. */
    private fun installedPackageVersion(context: Context): Pair<String, Long> {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
        else info.versionCode.toLong()
        return (info.versionName ?: "") to code
    }

    private fun fetchAsset(url: String, proxyUsername: String?, proxyPassword: String?): String? {
        HttpUtil.getUrlContent(UrlContentRequest(url = url, timeout = 5000))?.let { return it }
        return HttpUtil.getUrlContent(
            UrlContentRequest(
                url = url,
                timeout = 5000,
                httpPort = SettingsManager.getHttpPort(),
                proxyUsername = proxyUsername,
                proxyPassword = proxyPassword
            )
        )
    }

    /** Fallback for releases without version.json: compare versions per SemVer 2.0.0
     *  (core numeric segments via BigInteger, ignoring +build metadata, with
     *  pre-releases ranked below stable and compared dot-by-dot). */
    @androidx.annotation.VisibleForTesting
    fun compareVersions(version1: String, version2: String): Int {
        val v1 = parseSemVer(version1)
        val v2 = parseSemVer(version2)
        for (i in 0 until maxOf(v1.core.size, v2.core.size)) {
            val a = v1.core.getOrElse(i) { BigInteger.ZERO }
            val b = v2.core.getOrElse(i) { BigInteger.ZERO }
            val cmp = a.compareTo(b)
            if (cmp != 0) return cmp
        }
        if (v1.preRelease.isEmpty() && v2.preRelease.isEmpty()) return 0
        if (v1.preRelease.isEmpty()) return 1
        if (v2.preRelease.isEmpty()) return -1
        for (i in 0 until minOf(v1.preRelease.size, v2.preRelease.size)) {
            val id1 = v1.preRelease[i]
            val id2 = v2.preRelease[i]
            if (id1 == id2) continue
            val num1 = id1.asciiDigitsToBigIntegerOrNull()
            val num2 = id2.asciiDigitsToBigIntegerOrNull()
            return when {
                num1 != null && num2 != null -> num1.compareTo(num2)
                num1 != null -> -1
                num2 != null -> 1
                else -> id1.compareTo(id2)
            }
        }
        return v1.preRelease.size.compareTo(v2.preRelease.size)
    }

    private data class ParsedVersion(
        val core: List<BigInteger>,
        val preRelease: List<String>,
    )

    private fun parseSemVer(raw: String): ParsedVersion {
        val normalized = raw.trim().removePrefix("v").removePrefix("V").substringBefore('+')
        val dashIdx = normalized.indexOf('-')
        val coreRaw = if (dashIdx >= 0) normalized.substring(0, dashIdx) else normalized
        val preRaw = if (dashIdx >= 0) normalized.substring(dashIdx + 1) else ""
        val core = coreRaw.split('.').map { segment ->
            segment.asciiDigitsToBigIntegerOrNull()
                ?: ASCII_DIGITS.find(segment)?.value?.toBigIntegerOrNull()
                ?: BigInteger.ZERO
        }
        val preRelease = if (preRaw.isEmpty()) emptyList() else preRaw.split('.').filter { it.isNotEmpty() }
        return ParsedVersion(core = core, preRelease = preRelease)
    }

    private fun String.asciiDigitsToBigIntegerOrNull(): BigInteger? =
        if (isNotEmpty() && all { it in '0'..'9' }) toBigIntegerOrNull() else null

    private val ASCII_DIGITS = Regex("[0-9]+")

    private fun getDownloadUrl(release: GitHubRelease, abi: String): String {
        val fDroid = "fdroid"

        val assetsByAbi = release.assets.orEmpty()
            .filterNotNull()
            .filter { asset -> asset.name?.contains(abi, true) == true }

        val asset = if (BuildConfig.APPLICATION_ID.contains(fDroid, ignoreCase = true)) {
            assetsByAbi.firstOrNull { it.name?.contains(fDroid) == true }
        } else {
            assetsByAbi.firstOrNull { it.name?.contains(fDroid) != true }
        }

        return asset?.browserDownloadUrl?.takeIf { it.isNotBlank() }
        ?: throw IllegalStateException("No compatible APK found")
    }
}
