package com.miku.ray.handler

import com.miku.ray.AppConfig
import com.miku.ray.dto.entities.WebDavConfig
import com.miku.ray.ui.backup.BackupManager
import com.miku.ray.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

object WebDavManager {
    private const val MIN_TIMEOUT_SECONDS = 5L
    private const val MAX_TIMEOUT_SECONDS = 120L
    private const val MAX_REDIRECTS = 3

    private data class Session(
        val cfg: WebDavConfig,
        val client: OkHttpClient,
    )

    @Volatile
    private var session: Session? = null

    fun init(config: WebDavConfig) {
        val timeoutSeconds = config.timeoutSeconds.coerceIn(MIN_TIMEOUT_SECONDS, MAX_TIMEOUT_SECONDS)
        val client = OkHttpClient.Builder()
            .connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .writeTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .callTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        session = Session(cfg = config, client = client)
    }

    /** Returns true when [config] has a valid http/https baseUrl and safe remoteBasePath. */
    fun isValidConfig(config: WebDavConfig): Boolean = buildRemoteUrl(config, "probe") != null

    suspend fun uploadFile(localFile: File, remoteFileName: String): Boolean = withContext(Dispatchers.IO) {
        val s = session ?: return@withContext false
        val remote = buildRemoteUrl(s.cfg, remoteFileName) ?: run {
            LogUtil.e(AppConfig.TAG, "WebDAV upload rejected invalid remote URL or path")
            return@withContext false
        }
        val safeRemote = redactUrlForLog(remote)
        try {
            if (remote.pathSegments.size > 1) {
                ensureRemoteDirs(s, remote)
            }

            val mediaType = when (localFile.extension.lowercase(Locale.ROOT)) {
                "zip" -> "application/zip"
                "json" -> "application/json"
                "txt" -> "text/plain"
                else -> "application/octet-stream"
            }.toMediaTypeOrNull()

            val body = localFile.asRequestBody(mediaType)
            val req = applyAuth(Request.Builder().url(remote).put(body), s.cfg).build()
            executeWithSafeRedirects(s.client, req, allowCrossOrigin = false).use { resp ->
                val success = resp.isSuccessful
                if (success) {
                    LogUtil.i(AppConfig.TAG, "WebDAV upload success: $safeRemote")
                } else {
                    LogUtil.e(AppConfig.TAG, "WebDAV upload failed: $safeRemote (HTTP ${resp.code})")
                }
                return@withContext success
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "WebDAV upload exception: $safeRemote", e)
            return@withContext false
        }
    }

    suspend fun downloadFile(remoteFileName: String, destFile: File): Boolean = withContext(Dispatchers.IO) {
        val s = session ?: return@withContext false
        val remote = buildRemoteUrl(s.cfg, remoteFileName) ?: run {
            LogUtil.e(AppConfig.TAG, "WebDAV download rejected invalid remote URL or path")
            return@withContext false
        }
        val safeRemote = redactUrlForLog(remote)
        try {
            val req = applyAuth(Request.Builder().url(remote).get(), s.cfg).build()
            executeWithSafeRedirects(s.client, req, allowCrossOrigin = true).use { resp ->
                if (!resp.isSuccessful) {
                    LogUtil.e(AppConfig.TAG, "WebDAV download failed: $safeRemote (HTTP ${resp.code})")
                    return@withContext false
                }

                val contentLength = resp.body?.contentLength() ?: -1L
                if (contentLength > BackupManager.MAX_BACKUP_FILE_BYTES) {
                    LogUtil.e(AppConfig.TAG, "WebDAV download exceeded size limit: $safeRemote ($contentLength bytes)")
                    return@withContext false
                }
                val stream = resp.body?.byteStream() ?: return@withContext false
                val parentDir = destFile.absoluteFile.parentFile?.apply { mkdirs() }
                val tmpDest = File(parentDir, "${destFile.name}.part_${System.nanoTime()}")
                try {
                    stream.use { input ->
                        FileOutputStream(tmpDest).use { fos ->
                            val buffer = ByteArray(8192)
                            var total = 0L
                            while (true) {
                                val toRead = minOf(
                                    buffer.size.toLong(),
                                    (BackupManager.MAX_BACKUP_FILE_BYTES - total) + 1L,
                                ).toInt()
                                val read = input.read(buffer, 0, toRead)
                                if (read == -1) break
                                total += read
                                if (total > BackupManager.MAX_BACKUP_FILE_BYTES) {
                                    throw IOException("WebDAV download exceeded the size limit.")
                                }
                                fos.write(buffer, 0, read)
                            }
                        }
                    }
                    if (!tmpDest.renameTo(destFile)) {
                        tmpDest.copyTo(destFile, overwrite = true)
                        tmpDest.delete()
                    }
                } finally {
                    if (tmpDest.exists()) tmpDest.delete()
                }

                LogUtil.i(AppConfig.TAG, "WebDAV download success: $safeRemote")
                return@withContext true
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "WebDAV download exception: $safeRemote", e)
            return@withContext false
        }
    }

    private fun buildRemoteUrl(cfg: WebDavConfig, remoteFileName: String): HttpUrl? {
        val baseUrl = cfg.baseUrl.trim().toHttpUrlOrNull() ?: return null
        if (baseUrl.scheme != "http" && baseUrl.scheme != "https") return null

        val basePathConfigured = cfg.remoteBasePath.trim().trim('/').takeIf { it.isNotEmpty() }
        val basePath = basePathConfigured ?: AppConfig.WEBDAV_BACKUP_DIR.trim('/')
        val baseSegments = if (basePath.isEmpty()) {
            emptyList()
        } else {
            val parts = basePath.split('/')
            if (parts.any { !isValidPathSegment(it) }) return null
            parts
        }

        val rel = remoteFileName.trimStart('/')
        if (rel.isEmpty() || rel.endsWith('/')) return null
        val fileSegments = rel.split('/')
        if (fileSegments.any { !isValidPathSegment(it) }) return null

        val builder = baseUrl.newBuilder()
        baseSegments.forEach(builder::addPathSegment)
        fileSegments.forEach(builder::addPathSegment)
        return builder.build()
    }

    private fun isValidPathSegment(segment: String): Boolean {
        if (segment.isEmpty() || segment == "." || segment == "..") return false
        if (segment.contains('\\') || segment.any { it.isISOControl() }) return false
        val lower = segment.lowercase(Locale.ROOT)
        if (lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c")) return false
        return true
    }

    @androidx.annotation.VisibleForTesting
    fun redactUrlForLog(url: HttpUrl): String {
        val hostPart = if (url.host.contains(':')) "[${url.host}]" else url.host
        val portPart = if (url.port == HttpUrl.defaultPort(url.scheme)) "" else ":${url.port}"
        return "${url.scheme}://$hostPart$portPart${url.encodedPath}"
    }

    private fun applyAuth(builder: Request.Builder, cfg: WebDavConfig): Request.Builder {
        val username = cfg.username
        val password = cfg.password
        if (!username.isNullOrEmpty()) {
            builder.header("Authorization", Credentials.basic(username, password ?: "", Charsets.UTF_8))
        }
        return builder
    }

    private fun isSameOrigin(a: HttpUrl, b: HttpUrl): Boolean =
        a.scheme == b.scheme && a.host.equals(b.host, ignoreCase = true) && a.port == b.port

    private fun executeWithSafeRedirects(
        client: OkHttpClient,
        initialRequest: Request,
        allowCrossOrigin: Boolean,
    ): okhttp3.Response {
        val initialOrigin = initialRequest.url
        var current = initialRequest
        var redirects = 0
        while (true) {
            val response = client.newCall(current).execute()
            val code = response.code
            if (code !in setOf(301, 302, 303, 307, 308)) {
                return response
            }
            val location = response.header("Location")
            val nextUrl = location?.let { current.url.resolve(it) }
            if (nextUrl == null || (nextUrl.scheme != "http" && nextUrl.scheme != "https")) {
                response.close()
                throw IOException("WebDAV redirect has invalid or unsupported target")
            }
            if (current.url.isHttps && !nextUrl.isHttps) {
                response.close()
                throw IOException("Refused HTTPS-to-HTTP WebDAV redirect")
            }
            val sameOrigin = isSameOrigin(initialOrigin, nextUrl)
            if (!sameOrigin && !allowCrossOrigin) {
                response.close()
                throw IOException("Refused cross-origin WebDAV redirect")
            }
            if (++redirects > MAX_REDIRECTS) {
                response.close()
                throw IOException("Too many WebDAV redirects")
            }
            response.close()
            val nextBuilder = current.newBuilder().url(nextUrl)
            if (!sameOrigin) {
                nextBuilder.removeHeader("Authorization")
            }
            if (code == 303 && current.method != "GET" && current.method != "HEAD") {
                nextBuilder.method("GET", null)
            }
            current = nextBuilder.build()
        }
    }

    private fun ensureRemoteDirs(s: Session, remoteUrl: HttpUrl) {
        try {
            val dirSegments = remoteUrl.pathSegments.dropLast(1)
            val builder = remoteUrl.newBuilder()
                .username("")
                .password("")
                .encodedPath("/")
                .query(null)
                .fragment(null)
            for (seg in dirSegments) {
                if (seg.isEmpty()) continue
                builder.addPathSegment(seg)
                val mkUrl = builder.build()
                val safeMkUrl = redactUrlForLog(mkUrl)
                try {
                    val req = applyAuth(Request.Builder().url(mkUrl).method("MKCOL", null), s.cfg).build()
                    executeWithSafeRedirects(s.client, req, allowCrossOrigin = false).use { resp ->
                        if (resp.code != 201 && resp.code != 405 && resp.code != 409) {
                            LogUtil.w(AppConfig.TAG, "WebDAV MKCOL $safeMkUrl returned ${resp.code}")
                        }
                    }
                } catch (e: Exception) {
                    LogUtil.w(AppConfig.TAG, "WebDAV MKCOL $safeMkUrl failed: ${e.message}", e)
                }
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "WebDAV ensureRemoteDirs error", e)
        }
    }
}
