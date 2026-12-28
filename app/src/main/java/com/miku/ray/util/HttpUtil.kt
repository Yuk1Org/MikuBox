package com.miku.ray.util

import com.miku.ray.AppConfig
import com.miku.ray.AppConfig.LOOPBACK
import com.miku.ray.BuildConfig
import com.miku.ray.dto.UrlContentRequest
import com.miku.ray.dto.UrlContentResponse
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.IDN
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MalformedURLException
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.util.concurrent.TimeUnit

object HttpUtil {

    const val DEFAULT_MAX_DOWNLOAD_BYTES = 200L * 1024L * 1024L
    private const val DEFAULT_MAX_REDIRECTS = 5

    fun toIdnUrl(str: String): String {
        val url = URL(str)
        val host = url.host
        if (host.isNullOrEmpty()) return str
        val asciiHost = IDN.toASCII(host, IDN.ALLOW_UNASSIGNED)
        if (host == asciiHost) return str
        val schemeEnd = str.indexOf("://")
        if (schemeEnd < 0) return str
        val authorityStart = schemeEnd + 3
        val authorityEnd = str.indexOfAny(charArrayOf('/', '?', '#'), startIndex = authorityStart)
            .let { if (it < 0) str.length else it }
        val authority = str.substring(authorityStart, authorityEnd)
        val hostStartInAuthority = authority.lastIndexOf('@') + 1
        val replacedAuthority = authority.substring(0, hostStartInAuthority) +
            authority.substring(hostStartInAuthority).replaceFirst(host, asciiHost)
        return str.substring(0, authorityStart) + replacedAuthority + str.substring(authorityEnd)
    }

    fun toIdnDomain(domain: String): String {
        if (Utils.isPureIpAddress(domain)) {
            return domain
        }

        if (domain.all { it.code < 128 }) {
            return domain
        }

        return IDN.toASCII(domain, IDN.ALLOW_UNASSIGNED)
    }

    fun resolveHostToIP(host: String, ipv6Preferred: Boolean = false): List<String>? {
        try {
            if (Utils.isPureIpAddress(host)) {
                return null
            }

            val addresses = InetAddress.getAllByName(host)
            if (addresses.isEmpty()) {
                return null
            }

            val sortedAddresses = if (ipv6Preferred) {
                addresses.sortedWith(compareByDescending { it is Inet6Address })
            } else {
                addresses.sortedWith(compareBy { it is Inet6Address })
            }

            val ipList = sortedAddresses.mapNotNull { it.hostAddress }

            LogUtil.i(AppConfig.TAG, "Resolved IPs for $host: ${ipList.joinToString()}")

            return ipList
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to resolve host to IP", e)
            return null
        }
    }

    fun getUrlContent(request: UrlContentRequest): String? = getUrlContent(request, baseClient)

    @androidx.annotation.VisibleForTesting
    fun getUrlContent(request: UrlContentRequest, clientBase: OkHttpClient): String? {
        val url = request.url ?: return null
        val client = buildOkHttpClient(
            request.timeout,
            request.httpPort,
            request.proxyUsername,
            request.proxyPassword,
            followRedirects = false,
            followSslRedirects = false,
            clientBase = clientBase,
        )
        try {
            return executeWithSafeRedirects(client, url) { response ->
                if (!response.isSuccessful) {
                    LogUtil.w(AppConfig.TAG, "Failed to get URL content, code=${response.code}")
                    return@executeWithSafeRedirects null
                }
                readBodyUtf8Bounded(response.body)
            }
        } catch (e: Exception) {
            // A probe that cannot reach its endpoint is the expected outcome on
            // a blocked network; naming the endpoint and the reason keeps the
            // export readable, where a stack trace per attempt read like a
            // crash and buried whatever the round was actually doing.
            if (request.quiet) {
                LogUtil.w(
                    message = "Failed to get URL content: ${redactUrl(url)} (${e.javaClass.simpleName}: ${e.message})",
                )
            } else {
                LogUtil.e(AppConfig.TAG, "Failed to get URL content", e)
            }
        }
        return null
    }

    @Throws(IOException::class)
    fun getUrlContentWithUserAgent(request: UrlContentRequest): String {
        return getUrlContentResponseWithUserAgent(request).content
    }

    @Throws(IOException::class)
    fun getUrlContentResponseWithUserAgent(request: UrlContentRequest): UrlContentResponse =
        getUrlContentResponseWithUserAgent(request, baseClient)

    @Throws(IOException::class)
    @androidx.annotation.VisibleForTesting
    fun getUrlContentResponseWithUserAgent(
        request: UrlContentRequest,
        clientBase: OkHttpClient,
    ): UrlContentResponse {
        var currentUrl = request.url ?: throw IOException("Request URL is null")
        val initialOrigin = try {
            URL(currentUrl)
        } catch (e: MalformedURLException) {
            throw IOException("Invalid request URL", e)
        }
        val maxRedirects = 3

        repeat(maxRedirects + 1) {
            val currentParsed = try {
                URL(currentUrl)
            } catch (e: MalformedURLException) {
                throw IOException("Invalid request URL", e)
            }
            val isSameOrigin = sameOrigin(initialOrigin, currentParsed)
            val client = buildOkHttpClient(
                request.timeout,
                request.httpPort,
                request.proxyUsername,
                request.proxyPassword,
                followRedirects = false,
                followSslRedirects = false,
                clientBase = clientBase,
            )
            val finalUserAgent = if (request.userAgent.isNullOrBlank()) {
                "v2rayNG/${BuildConfig.VERSION_NAME}"
            } else {
                request.userAgent
            }
            val requestBuilder = Request.Builder()
            .url(currentUrl)
            .get()
            .header("User-agent", finalUserAgent)
            .header("Connection", "close")

            if (isSameOrigin && !request.hwid.isNullOrBlank()) {
                requestBuilder.header("X-HWID", request.hwid)
            }

            applyEmbeddedBasicAuthHeader(currentUrl, requestBuilder)

            if (isSameOrigin) {
                val headersMap = JsonUtil.parseHeadersToMap(request.requestHeaders)
                for ((key, value) in headersMap) {
                    LogUtil.d(AppConfig.TAG, "Adding custom header: $key")
                    try {
                        requestBuilder.header(key, value)
                    } catch (_: IllegalArgumentException) {
                    }
                }
            }

            client.newCall(requestBuilder.build()).execute().use { response ->
                when {
                    response.isRedirect -> {
                        val location = response.header("Location")
                        if (location.isNullOrEmpty()) {
                            throw IOException("Redirect location not found")
                        }
                        val nextUrl = resolveLocation(currentUrl, location)
                        if (nextUrl.isNullOrEmpty()) {
                            throw IOException("Failed to resolve redirect location")
                        }
                        validateRedirectTarget(currentUrl, nextUrl)
                        currentUrl = nextUrl
                        return@repeat
                    }

                    response.isSuccessful -> {
                        return UrlContentResponse(
                            content = readBodyUtf8Bounded(response.body),
                            headers = response.headers.names().associateWith { name ->
                                response.header(name).orEmpty()
                            },
                        )
                    }

                    else -> {
                        throw IOException("Request failed with status code ${response.code}")
                    }
                }
            }
        }
        throw IOException("Too many redirects")
    }

    private fun applyEmbeddedBasicAuthHeader(rawUrl: String, requestBuilder: Request.Builder) {
        val parsed = runCatching { URL(rawUrl) }.getOrNull() ?: return
        parsed.userInfo?.let { userInfo ->
            val colon = userInfo.indexOf(':')
            val user = runCatching {
                Utils.decodeURIComponent(if (colon >= 0) userInfo.substring(0, colon) else userInfo)
            }.getOrDefault(if (colon >= 0) userInfo.substring(0, colon) else userInfo)
            val pass = runCatching {
                Utils.decodeURIComponent(if (colon >= 0) userInfo.substring(colon + 1) else "")
            }.getOrDefault(if (colon >= 0) userInfo.substring(colon + 1) else "")
            requestBuilder.header("Authorization", Credentials.basic(user, pass))
        }
    }

    // One shared client: every call site here used to build its own
    // OkHttpClient, which means a fresh connection pool, dispatcher threads and
    // idle keep-alive machinery per request — the exit-IP probes race three
    // endpoints at a time and speed tests fire in bulk. Deriving per-request
    // clients with newBuilder() keeps the pooling and just overrides what the
    // request asks for.
    private val baseClient = OkHttpClient()

    private fun buildOkHttpClient(
        timeout: Int,
        httpPort: Int,
        proxyUsername: String?,
        proxyPassword: String?,
        followRedirects: Boolean,
        followSslRedirects: Boolean = false,
        clientBase: OkHttpClient = baseClient,
    ): OkHttpClient {
        val builder = clientBase.newBuilder()
        .connectTimeout(timeout.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(timeout.toLong(), TimeUnit.MILLISECONDS)
        .followRedirects(followRedirects)
        .followSslRedirects(followRedirects && followSslRedirects)

        var basicAuth: String? = null
        if (httpPort != 0) {
            builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(LOOPBACK, httpPort)))
            if (!proxyUsername.isNullOrBlank() && !proxyPassword.isNullOrBlank()) {
                basicAuth = Credentials.basic(proxyUsername, proxyPassword, Charsets.UTF_8)
                builder.proxyAuthenticator(ProxyAuthenticator.basic(basicAuth))
            }
        }
        builder.addNetworkInterceptor(ProxyAuthenticator.httpOnlyPreemptiveInterceptor(basicAuth))

        return builder.build()
    }

    private fun validateRedirectTarget(currentRaw: String, nextRaw: String) {
        val current = try {
            URL(currentRaw)
        } catch (e: MalformedURLException) {
            throw IOException("Invalid request URL", e)
        }
        val next = try {
            URL(nextRaw)
        } catch (e: MalformedURLException) {
            throw IOException("Invalid redirect URL", e)
        }
        val currentScheme = current.protocol.lowercase()
        val nextScheme = next.protocol.lowercase()
        if (nextScheme != "http" && nextScheme != "https") {
            throw IOException("Redirect to unsupported scheme: $nextScheme")
        }
        if (next.host.isNullOrBlank()) {
            throw IOException("Redirect URL must include a host")
        }
        if (currentScheme == "https" && nextScheme == "http") {
            throw IOException("Refusing insecure redirect from https to http")
        }
    }

    internal fun readBodyUtf8Bounded(
        body: okhttp3.ResponseBody?,
        maxBytes: Long = AppConfig.MAX_SUBSCRIPTION_BYTES,
    ): String {
        if (body == null) return ""
        val errorMessage = "Response exceeds size limit (${maxBytes / (1024 * 1024)} MiB)"
        if (body.contentLength() > maxBytes) {
            throw IOException(errorMessage)
        }
        body.byteStream().use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0L
            while (true) {
                val toRead = minOf(buffer.size.toLong(), (maxBytes - total) + 1L).toInt()
                val read = input.read(buffer, 0, toRead)
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    throw IOException(errorMessage)
                }
                output.write(buffer, 0, read)
            }
            return String(output.toByteArray(), Charsets.UTF_8)
        }
    }

    private fun resolveLocation(baseUrl: String, raw: String): String? {
        return try {
            val locUri = URI(raw)
            val baseUri = URI(baseUrl)
            val resolved = if (locUri.isAbsolute) locUri else baseUri.resolve(locUri)
            resolved.toURL().toString()
        } catch (_: Exception) {
            try {
                URL(raw).toString()
            } catch (_: MalformedURLException) {
                try {
                    URL(URL(baseUrl), raw).toString()
                } catch (_: MalformedURLException) {
                    null
                }
            }
        }
    }

    private fun sameOrigin(a: URL, b: URL): Boolean {
        val portA = if (a.port != -1) a.port else a.defaultPort
        val portB = if (b.port != -1) b.port else b.defaultPort
        return a.protocol.equals(b.protocol, ignoreCase = true) &&
            a.host.equals(b.host, ignoreCase = true) &&
            portA == portB
    }

    private fun redactUrl(rawUrl: String): String = try {
        val parsed = URL(rawUrl)
        val port = if (parsed.port != -1) ":${parsed.port}" else ""
        "${parsed.protocol}://${parsed.host}$port${parsed.path.orEmpty()}"
    } catch (_: Exception) {
        "<invalid-url>"
    }

    private fun <T> executeWithSafeRedirects(
        client: OkHttpClient,
        initialUrl: String,
        maxRedirects: Int = DEFAULT_MAX_REDIRECTS,
        onResponse: (okhttp3.Response) -> T,
    ): T {
        var currentUrl = initialUrl
        repeat(maxRedirects + 1) {
            val req = Request.Builder()
                .url(currentUrl)
                .get()
                .header("Connection", "close")
                .build()
            client.newCall(req).execute().use { response ->
                if (response.isRedirect) {
                    val location = response.header("Location")
                        ?: throw IOException("Redirect location not found")
                    val nextUrl = resolveLocation(currentUrl, location)
                        ?: throw IOException("Failed to resolve redirect location")
                    validateRedirectTarget(currentUrl, nextUrl)
                    currentUrl = nextUrl
                    return@repeat
                }
                return onResponse(response)
            }
        }
        throw IOException("Too many redirects")
    }

    fun downloadToFile(
        request: UrlContentRequest,
        targetFile: File,
    ): Boolean = downloadToFile(request, targetFile, baseClient, DEFAULT_MAX_DOWNLOAD_BYTES)

    @androidx.annotation.VisibleForTesting
    fun downloadToFile(
        request: UrlContentRequest,
        targetFile: File,
        clientBase: OkHttpClient,
        maxBytes: Long = DEFAULT_MAX_DOWNLOAD_BYTES,
    ): Boolean {
        val initialUrl = request.url ?: return false
        val client = buildOkHttpClient(
            request.timeout,
            request.httpPort,
            request.proxyUsername,
            request.proxyPassword,
            followRedirects = false,
            followSslRedirects = false,
            clientBase = clientBase,
        )
        var tempFile: File? = null
        return try {
            executeWithSafeRedirects(client, initialUrl) { response ->
                if (!response.isSuccessful) {
                    LogUtil.w(AppConfig.TAG, "Failed to download file, code=${response.code}, url=${redactUrl(initialUrl)}")
                    return@executeWithSafeRedirects false
                }
                val body = response.body ?: return@executeWithSafeRedirects false
                if (body.contentLength() > maxBytes) {
                    throw IOException("Download exceeds size limit (${maxBytes / (1024 * 1024)} MiB)")
                }
                val parentDir = targetFile.absoluteFile.parentFile
                    ?: throw IOException("Target file has no parent directory")
                if (!parentDir.exists() && !parentDir.mkdirs()) {
                    throw IOException("Failed to create parent directory")
                }
                val staged = File.createTempFile(".download_", ".tmp", parentDir)
                tempFile = staged
                body.byteStream().use { input ->
                    staged.outputStream().use { output ->
                        ManagedAssetFiles.copyBounded(input, output, maxBytes, "Download")
                    }
                }
                if (!staged.renameTo(targetFile)) {
                    throw IOException("Failed to move downloaded file into place")
                }
                tempFile = null
                true
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to download file: ${redactUrl(initialUrl)}", e)
            false
        } finally {
            tempFile?.delete()
        }
    }
}
