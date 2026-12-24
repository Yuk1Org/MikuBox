package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import com.miku.ray.AppConfig
import com.miku.ray.MikuSettings
import com.miku.ray.dto.UrlContentRequest
import com.miku.ray.handler.SpeedtestManager
import com.miku.ray.util.HttpUtil
import com.miku.ray.util.ProxyAuthenticator
import com.mikubox.mihomo.core.CoreOverrides
import com.mikubox.mihomo.core.MikuRayBridgeContext
import com.mikubox.mihomo.core.MikuRayCoreBridge
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.mikubox.mihomo.profile.MihomoSubscriptionUpdater
import kotlinx.coroutines.runBlocking
import okio.buffer
import com.tencent.mmkv.MMKV
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.KeyStore
import java.util.Base64
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [31],
    application = Application::class,
    shadows = [ShadowAuthMmkv::class, ShadowMikuVpnServiceCompanion::class, ShadowTestVpnService::class, ShadowTestActivityCompat::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.proxy_auth_leak_sandbox"],
)
class ProxyAuthLeakTest {
    private lateinit var context: Application
    private var previousSettings: MikuSettings.Impl? = null
    private var previousBridgeContext: Context? = null

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        previousSettings = MikuSettings.impl
        previousBridgeContext = readBridgeContext()
        ShadowAuthMmkv.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
        setVpnRunning(false)
        MikuSettings.impl = null
    }

    @After
    fun tearDown() {
        setVpnRunning(false)
        MikuSettings.impl = previousSettings
        writeBridgeContext(previousBridgeContext)
        ShadowAuthMmkv.reset()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("miku_core_overrides", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun readBridgeContext(): Context? =
        com.mikubox.mihomo.core.MikuRayBridgeContext::class.java
            .getDeclaredField("application").apply { isAccessible = true }
            .get(com.mikubox.mihomo.core.MikuRayBridgeContext) as Context?

    private fun writeBridgeContext(appContext: Context?) {
        com.mikubox.mihomo.core.MikuRayBridgeContext::class.java
            .getDeclaredField("application").apply { isAccessible = true }
            .set(com.mikubox.mihomo.core.MikuRayBridgeContext, appContext)
    }

    private fun setVpnRunning(running: Boolean) {
        val field = com.mikubox.mihomo.service.MikuVpnService::class.java.getDeclaredField("running")
        field.isAccessible = true
        field.setBoolean(null, running)
    }

    private fun installProxy(port: Int) {
        MikuSettings.impl = object : MikuSettings.Impl {
            override fun selectedProfileId(): String? = MihomoProfileStore.selected(context)?.id
            override fun vpnFragment() = error("unused")
            override fun advancedFragment() = error("unused")
            override fun coreFragment() = error("unused")
            override fun proxyCredentials(): Pair<String, String>? = CoreOverrides.proxyCredentials(context)
            override fun mixedPort(): Int = port
        }
    }

    @Test
    fun origin407OnAuthenticatedHttpsTunnelMustNotReceiveProxyCredentials() {
        val creds = "alice:s3cret"
        val expectedToken = "Basic " + Base64.getEncoder().encodeToString(creds.toByteArray(Charsets.UTF_8))
        CoreOverrides.setExtra(context, "authentication", creds)
        setVpnRunning(true)

        val (sslContext, trustManager) = createSelfSignedTlsPair()
        val origin = sslContext.serverSocketFactory.createServerSocket(
            0, 8, InetAddress.getByName("127.0.0.1"),
        ) as SSLServerSocket
        val originSawProxyAuth = AtomicBoolean(false)
        val originHandled = CountDownLatch(1)
        val originWorker = Thread {
            while (!origin.isClosed) {
                val accepted = try {
                    origin.accept()
                } catch (_: IOException) {
                    break
                }
                try {
                    accepted.use { sock ->
                        val lines = readHttpHeaderBlock(sock.getInputStream()) ?: return@use
                        if (lines.any { it.startsWith("Proxy-Authorization:", ignoreCase = true) }) {
                            originSawProxyAuth.set(true)
                        }
                        val out = sock.getOutputStream()
                        out.write(
                            (
                                "HTTP/1.1 407 Proxy Authentication Required\r\n" +
                                    "Proxy-Authenticate: Basic realm=\"origin\"\r\n" +
                                    "Content-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(Charsets.ISO_8859_1),
                        )
                        out.flush()
                        originHandled.countDown()
                    }
                } catch (_: IOException) {
                    // closed
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            startConnectProxy(expectedToken, origin.localPort).use { proxy ->
                installProxy(proxy.port)
                val tlsClient = OkHttpClient.Builder()
                    .sslSocketFactory(sslContext.socketFactory, trustManager)
                    .build()
                val result = runCatching {
                    MihomoSubscriptionUpdater.fetch(
                        context = context,
                        initialUrl = "https://127.0.0.1:${origin.localPort}/config.yaml",
                        throughProxy = true,
                        baseClient = tlsClient,
                    )
                }
                assertTrue("Origin must receive the tunneled request", originHandled.await(5, TimeUnit.SECONDS))
                assertTrue("407 response should fail the fetch", result.isFailure)
                assertFalse(
                    "Proxy-Authorization must not be replayed to the HTTPS origin server",
                    originSawProxyAuth.get(),
                )
            }
        } finally {
            origin.close()
            originWorker.join(2_000)
        }
    }

    @Test
    fun proxyAuthenticatorOnlyRetriesConnectChallenges() {
        val authenticator = ProxyAuthenticator.basic("Basic alice")
        val connect = Request.Builder()
            .url("https://example.test/")
            .method("CONNECT", null)
            .build()
        val connectChallenge = Response.Builder()
            .request(connect)
            .protocol(Protocol.HTTP_1_1)
            .code(407)
            .message("Proxy Authentication Required")
            .build()
        assertEquals(
            "Basic alice",
            authenticator.authenticate(null, connectChallenge)?.header("Proxy-Authorization"),
        )

        val originChallenge = Response.Builder()
            .request(Request.Builder().url("https://example.test/").get().build())
            .protocol(Protocol.HTTP_1_1)
            .code(407)
            .message("Proxy Authentication Required")
            .build()
        assertTrue(
            "An origin 407 inside the tunnel must not trigger proxy credentials",
            authenticator.authenticate(null, originChallenge)?.header("Proxy-Authorization") == null,
        )

        val getRequest = Request.Builder().url("http://example.test/").get().build()
        val getChallenge = Response.Builder()
            .request(getRequest)
            .protocol(Protocol.HTTP_1_1)
            .code(407)
            .message("Proxy Authentication Required")
            .build()
        assertTrue(
            "Non-CONNECT requests must not receive proxy credentials",
            authenticator.authenticate(null, getChallenge) == null,
        )
    }

    @Test
    fun httpUtilMustNotSendProxyAuthorizationToHttpsOrigin() {
        val creds = "alice:s3cret"
        val expectedToken = "Basic " + Base64.getEncoder().encodeToString(creds.toByteArray(Charsets.UTF_8))
        val (sslContext, trustManager) = createSelfSignedTlsPair()
        val origin = sslContext.serverSocketFactory.createServerSocket(
            0, 8, InetAddress.getByName("127.0.0.1"),
        ) as SSLServerSocket
        val leakedPaths = Collections.synchronizedList(mutableListOf<String>())
        val originRequests = CountDownLatch(3)
        val originWorker = Thread {
            while (!origin.isClosed) {
                val accepted = try {
                    origin.accept()
                } catch (_: IOException) {
                    break
                }
                try {
                    accepted.use { sock ->
                        val lines = readHttpHeaderBlock(sock.getInputStream()) ?: return@use
                        val path = lines.first().substringAfter(' ').substringBefore(' ')
                        if (lines.any { it.startsWith("Proxy-Authorization:", ignoreCase = true) }) {
                            leakedPaths.add(path)
                        }
                        val body = "ok".toByteArray(Charsets.UTF_8)
                        val out = sock.getOutputStream()
                        out.write(
                            (
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Length: ${body.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(Charsets.ISO_8859_1),
                        )
                        out.write(body)
                        out.flush()
                        originRequests.countDown()
                    }
                } catch (_: IOException) {
                    // closed
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            startConnectProxy(expectedToken, origin.localPort).use { proxy ->
                val tlsClient = OkHttpClient.Builder()
                    .sslSocketFactory(sslContext.socketFactory, trustManager)
                    .build()
                fun req(path: String) = UrlContentRequest(
                    url = "https://127.0.0.1:${origin.localPort}$path",
                    timeout = 5_000,
                    httpPort = proxy.port,
                    proxyUsername = "alice",
                    proxyPassword = "s3cret",
                )
                assertEquals("ok", HttpUtil.getUrlContent(req("/get"), tlsClient))
                assertEquals("ok", HttpUtil.getUrlContentResponseWithUserAgent(req("/ua"), tlsClient).content)
                val target = File.createTempFile("mikubox-http-dl-", ".txt", context.cacheDir)
                try {
                    assertTrue(HttpUtil.downloadToFile(req("/dl"), target, tlsClient))
                    assertEquals("ok", target.readText())
                } finally {
                    target.delete()
                }
                assertTrue("Origin must serve all three HTTPS requests", originRequests.await(5, TimeUnit.SECONDS))
                assertTrue(
                    "Proxy-Authorization leaked to HTTPS origin on: $leakedPaths",
                    leakedPaths.isEmpty(),
                )
            }
        } finally {
            origin.close()
            originWorker.join(2_000)
        }
    }

    @Test
    fun httpUtilDropsProxyAuthorizationOnHttpToHttpsRedirectAndKeepsItOnPlainHttp() {
        val creds = "alice:s3cret"
        val expectedToken = "Basic " + Base64.getEncoder().encodeToString(creds.toByteArray(Charsets.UTF_8))
        val (sslContext, trustManager) = createSelfSignedTlsPair()
        val origin = sslContext.serverSocketFactory.createServerSocket(
            0, 8, InetAddress.getByName("127.0.0.1"),
        ) as SSLServerSocket
        val originSawProxyAuth = AtomicBoolean(false)
        val plainProxySawAuth = AtomicBoolean(false)
        val originHandled = CountDownLatch(1)
        val originWorker = Thread {
            while (!origin.isClosed) {
                val accepted = try {
                    origin.accept()
                } catch (_: IOException) {
                    break
                }
                try {
                    accepted.use { sock ->
                        val lines = readHttpHeaderBlock(sock.getInputStream()) ?: return@use
                        if (lines.any { it.startsWith("Proxy-Authorization:", ignoreCase = true) }) {
                            originSawProxyAuth.set(true)
                        }
                        val body = "redirected".toByteArray(Charsets.UTF_8)
                        val out = sock.getOutputStream()
                        out.write(
                            (
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Length: ${body.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(Charsets.ISO_8859_1),
                        )
                        out.write(body)
                        out.flush()
                        originHandled.countDown()
                    }
                } catch (_: IOException) {
                    // closed
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            startConnectProxy(
                expectedToken = expectedToken,
                targetPort = origin.localPort,
                onPlainHttpRequest = { lines, out ->
                    val auth = lines.drop(1)
                        .firstOrNull { it.startsWith("Proxy-Authorization:", ignoreCase = true) }
                        ?.substringAfter(':')?.trim()
                    if (auth != expectedToken) {
                        out.write(
                            "HTTP/1.1 407 Proxy Authentication Required\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                .toByteArray(Charsets.ISO_8859_1),
                        )
                        out.flush()
                    } else {
                        plainProxySawAuth.set(true)
                        out.write(
                            (
                                "HTTP/1.1 302 Found\r\n" +
                                    "Location: https://127.0.0.1:${origin.localPort}/after\r\n" +
                                    "Content-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(Charsets.ISO_8859_1),
                        )
                        out.flush()
                    }
                },
            ).use { proxy ->
                val tlsClient = OkHttpClient.Builder()
                    .sslSocketFactory(sslContext.socketFactory, trustManager)
                    .build()
                val body = HttpUtil.getUrlContent(
                    UrlContentRequest(
                        url = "http://plain.example/start",
                        timeout = 5_000,
                        httpPort = proxy.port,
                        proxyUsername = "alice",
                        proxyPassword = "s3cret",
                    ),
                    tlsClient,
                )
                assertEquals("redirected", body)
                assertTrue("Plain HTTP hop must send Proxy-Authorization to the proxy", plainProxySawAuth.get())
                assertTrue("Origin must receive the redirected HTTPS request", originHandled.await(5, TimeUnit.SECONDS))
                assertFalse(
                    "Proxy-Authorization must not be forwarded to HTTPS origin after redirect",
                    originSawProxyAuth.get(),
                )
            }
        } finally {
            origin.close()
            originWorker.join(2_000)
        }
    }

    @Test
    fun speedtestAndCoreBridgeDropProxyAuthorizationOnHttpToHttpsRedirect() {
        val creds = "alice:s3cret"
        val expectedToken = "Basic " + Base64.getEncoder().encodeToString(creds.toByteArray(Charsets.UTF_8))
        CoreOverrides.setExtra(context, "authentication", creds)
        MikuRayBridgeContext.attach(context)
        setVpnRunning(true)

        val (sslContext, trustManager) = createSelfSignedTlsPair()
        val origin = sslContext.serverSocketFactory.createServerSocket(
            0, 8, InetAddress.getByName("127.0.0.1"),
        ) as SSLServerSocket
        val leakedPaths = Collections.synchronizedList(mutableListOf<String>())
        val plainAuthCount = java.util.concurrent.atomic.AtomicInteger(0)
        val originHandled = CountDownLatch(2)
        val originWorker = Thread {
            while (!origin.isClosed) {
                val accepted = try {
                    origin.accept()
                } catch (_: IOException) {
                    break
                }
                try {
                    accepted.use { sock ->
                        val lines = readHttpHeaderBlock(sock.getInputStream()) ?: return@use
                        val path = lines.first().substringAfter(' ').substringBefore(' ')
                        if (lines.any { it.startsWith("Proxy-Authorization:", ignoreCase = true) }) {
                            leakedPaths.add(path)
                        }
                        val body = "ok".toByteArray(Charsets.UTF_8)
                        val out = sock.getOutputStream()
                        out.write(
                            (
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Length: ${body.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(Charsets.ISO_8859_1),
                        )
                        out.write(body)
                        out.flush()
                        originHandled.countDown()
                    }
                } catch (_: IOException) {
                    // closed
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        val previousDelayClient = MikuRayCoreBridge.delayClient
        try {
            startConnectProxy(
                expectedToken = expectedToken,
                targetPort = origin.localPort,
                onPlainHttpRequest = { lines, out ->
                    val path = lines.first().substringAfter(' ').substringBefore(' ')
                    val auth = lines.drop(1)
                        .firstOrNull { it.startsWith("Proxy-Authorization:", ignoreCase = true) }
                        ?.substringAfter(':')?.trim()
                    if (auth != expectedToken) {
                        out.write(
                            "HTTP/1.1 407 Proxy Authentication Required\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                .toByteArray(Charsets.ISO_8859_1),
                        )
                    } else {
                        plainAuthCount.incrementAndGet()
                        val targetPath = if (path.contains("speedtest")) "/speedtest" else "/delay"
                        out.write(
                            (
                                "HTTP/1.1 302 Found\r\n" +
                                    "Location: https://127.0.0.1:${origin.localPort}$targetPath\r\n" +
                                    "Content-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(Charsets.ISO_8859_1),
                        )
                    }
                    out.flush()
                },
            ).use { proxy ->
                installProxy(proxy.port)
                val tlsClient = OkHttpClient.Builder()
                    .sslSocketFactory(sslContext.socketFactory, trustManager)
                    .build()
                val probeBody = runBlocking {
                    SpeedtestManager.fetchProbeContent(
                        url = "http://plain.example/speedtest",
                        timeoutMs = 5_000,
                        httpPort = proxy.port,
                        proxyUsername = "alice",
                        proxyPassword = "s3cret",
                        clientBase = tlsClient,
                    )
                }
                assertEquals("ok", probeBody)

                MikuRayCoreBridge.delayClient = tlsClient
                val delay = MikuRayCoreBridge.currentNodeDelay("http://plain.example/delay")
                assertTrue("Expected positive delay after redirect, got $delay", delay > 0L)

                assertEquals("Both plain HTTP hops must send Proxy-Authorization", 2, plainAuthCount.get())
                assertTrue("Origin must serve both redirected HTTPS requests", originHandled.await(5, TimeUnit.SECONDS))
                assertTrue("Proxy-Authorization leaked to HTTPS origin on: $leakedPaths", leakedPaths.isEmpty())
            }
        } finally {
            MikuRayCoreBridge.delayClient = previousDelayClient
            setVpnRunning(false)
            origin.close()
            originWorker.join(2_000)
        }
    }

    @Test
    fun speedtestFetchProbeContentStopsReadingPastTwoMib() {
        val limit = 2L * 1024L * 1024L
        val overRead = AtomicBoolean(false)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val body = object : okhttp3.ResponseBody() {
                    override fun contentType() = null
                    override fun contentLength() = -1L
                    override fun source(): okio.BufferedSource {
                        var emitted = 0L
                        val src = object : okio.Source {
                            override fun read(sink: okio.Buffer, byteCount: Long): Long {
                                val target = limit + 256L * 1024L
                                if (emitted >= target) return -1L
                                val chunk = minOf(byteCount, 64L * 1024L, target - emitted)
                                emitted += chunk
                                if (emitted > limit + 64L * 1024L) overRead.set(true)
                                sink.write(ByteArray(chunk.toInt()) { 'x'.code.toByte() })
                                return chunk
                            }
                            override fun timeout() = okio.Timeout.NONE
                            override fun close() {}
                        }
                        return src.buffer()
                    }
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body)
                    .build()
            }
            .build()

        val result = runBlocking {
            SpeedtestManager.fetchProbeContent(
                url = "https://example.test/ip",
                timeoutMs = 5_000,
                httpPort = 0,
                proxyUsername = null,
                proxyPassword = null,
                clientBase = client,
            )
        }
        assertTrue("Oversized probe response must return null, got length=${result?.length}", result == null)
        assertFalse("Must stop streaming immediately after exceeding 2 MiB", overRead.get())

        val validJson = """{"ip":"198.51.100.7"}"""
        val normalClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(okhttp3.ResponseBody.create(null, validJson))
                    .build()
            }
            .build()
        val normalResult = runBlocking {
            SpeedtestManager.fetchProbeContent(
                url = "https://example.test/ip",
                timeoutMs = 5_000,
                httpPort = 0,
                proxyUsername = null,
                proxyPassword = null,
                clientBase = normalClient,
            )
        }
        assertEquals(validJson, normalResult)
    }

    private class ConnectProxyHandle(
        private val server: ServerSocket,
        private val sockets: MutableList<Socket>,
        private val worker: Thread,
    ) : AutoCloseable {
        val port: Int get() = server.localPort

        override fun close() {
            server.close()
            synchronized(sockets) {
                sockets.forEach { runCatching { it.close() } }
                sockets.clear()
            }
            worker.join(2_000)
        }
    }

    private fun startConnectProxy(
        expectedToken: String,
        targetPort: Int,
        onPlainHttpRequest: ((List<String>, OutputStream) -> Unit)? = null,
    ): ConnectProxyHandle {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val sockets = Collections.synchronizedList(mutableListOf<Socket>())
        val worker = Thread {
            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (_: SocketException) {
                    break
                }
                sockets.add(client)
                Thread {
                    try {
                        client.use { sock ->
                            val input = sock.getInputStream()
                            val out = sock.getOutputStream()
                            val lines = readHttpHeaderBlock(input) ?: return@use
                            if (!lines.first().startsWith("CONNECT ", ignoreCase = true)) {
                                onPlainHttpRequest?.invoke(lines, out)
                                return@use
                            }
                            val auth = lines.drop(1)
                                .firstOrNull { it.startsWith("Proxy-Authorization:", ignoreCase = true) }
                                ?.substringAfter(':')?.trim()
                            if (auth != expectedToken) {
                                out.write(
                                    "HTTP/1.1 407 Proxy Authentication Required\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                        .toByteArray(Charsets.ISO_8859_1),
                                )
                                out.flush()
                                return@use
                            }
                            out.write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                            out.flush()
                            sock.soTimeout = 0
                            val upstream = Socket("127.0.0.1", targetPort)
                            sockets.add(upstream)
                            try {
                                upstream.use { target ->
                                    val c2o = Thread {
                                        pipe(input, target.getOutputStream())
                                        runCatching { target.shutdownOutput() }
                                    }.apply { isDaemon = true; start() }
                                    pipe(target.getInputStream(), out)
                                    runCatching { sock.shutdownOutput() }
                                    c2o.join(5_000)
                                }
                            } finally {
                                sockets.remove(upstream)
                            }
                        }
                    } catch (_: IOException) {
                        // closed
                    } finally {
                        sockets.remove(client)
                    }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }
        return ConnectProxyHandle(server, sockets, worker)
    }

    private fun readHttpHeaderBlock(input: InputStream): List<String>? {
        val bytes = ArrayList<Int>(256)
        while (bytes.size < 16_384) {
            val b = input.read()
            if (b == -1) return null
            bytes.add(b)
            val n = bytes.size
            if (n >= 4 && bytes[n - 4] == 13 && bytes[n - 3] == 10 && bytes[n - 2] == 13 && bytes[n - 1] == 10) {
                return String(bytes.toIntArray().map { it.toByte() }.toByteArray(), Charsets.ISO_8859_1)
                    .split("\r\n").filter { it.isNotEmpty() }
            }
        }
        return null
    }

    private fun pipe(input: InputStream, output: OutputStream) {
        try {
            val buf = ByteArray(4096)
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                output.write(buf, 0, read)
                output.flush()
            }
        } catch (_: IOException) {
            // closed
        }
    }

    private fun createSelfSignedTlsPair(): Pair<SSLContext, X509TrustManager> {
        val keystoreFile = File.createTempFile("mikubox-proxy407-", ".p12", context.cacheDir)
        keystoreFile.delete()
        val keytool = File(System.getProperty("java.home"), "bin/keytool").absolutePath
        val pass = "changeit".toCharArray()
        try {
            val process = ProcessBuilder(
                keytool, "-genkeypair", "-alias", "test", "-keyalg", "RSA", "-keysize", "2048",
                "-storetype", "PKCS12", "-keystore", keystoreFile.absolutePath,
                "-storepass", "changeit", "-dname", "CN=127.0.0.1",
                "-ext", "SAN=ip:127.0.0.1", "-validity", "1",
            ).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { "keytool failed: $output" }
            val keyStore = KeyStore.getInstance("PKCS12")
            keystoreFile.inputStream().use { keyStore.load(it, pass) }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keyStore, pass) }
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keyStore) }
            val trust = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
            val ctx = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, arrayOf(trust), null) }
            return ctx to trust
        } finally {
            keystoreFile.delete()
        }
    }
}
