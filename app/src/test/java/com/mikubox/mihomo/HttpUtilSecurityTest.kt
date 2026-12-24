package com.mikubox.mihomo

import android.app.Application
import com.miku.ray.AppConfig
import com.miku.ray.dto.UrlContentRequest
import com.miku.ray.util.HttpUtil
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class)
class HttpUtilSecurityTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()

    @Test
    fun getUrlContentResponseWithUserAgentRejectsHttpsToHttpDowngrade() {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                if (req.url.isHttps) {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "http://plain.example/sub")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("downgraded".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
            }
            .build()

        val error = assertThrows(IOException::class.java) {
            HttpUtil.getUrlContentResponseWithUserAgent(
                UrlContentRequest(url = "https://secure.example/sub", timeout = 5_000, hwid = "device-id"),
                client,
            )
        }
        assertTrue("Expected downgrade rejection message, got: ${error.message}", error.message.orEmpty().contains("https", ignoreCase = true))
    }

    @Test
    fun getUrlContentResponseWithUserAgentRejectsUnsupportedRedirectScheme() {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(302)
                    .message("Found")
                    .header("Location", "file:///etc/passwd")
                    .body("".toResponseBody("text/plain".toMediaType()))
                    .build()
            }
            .build()

        assertThrows(IOException::class.java) {
            HttpUtil.getUrlContentResponseWithUserAgent(
                UrlContentRequest(url = "https://secure.example/sub", timeout = 5_000),
                client,
            )
        }
    }

    @Test
    fun getUrlContentAndUserAgentStopReadingPastSubscriptionLimit() {
        val limit = AppConfig.MAX_SUBSCRIPTION_BYTES
        val overRead = AtomicBoolean(false)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val body = object : okhttp3.ResponseBody() {
                    override fun contentType() = "text/plain".toMediaType()
                    override fun contentLength() = -1L
                    override fun source(): BufferedSource {
                        var emitted = 0L
                        val src = object : Source {
                            override fun read(sink: Buffer, byteCount: Long): Long {
                                val target = limit + 256L * 1024L
                                if (emitted >= target) return -1L
                                val chunk = minOf(byteCount, 64L * 1024L, target - emitted)
                                emitted += chunk
                                if (emitted > limit + 64L * 1024L) {
                                    overRead.set(true)
                                }
                                sink.write(ByteArray(chunk.toInt()) { 'a'.code.toByte() })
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

        assertThrows(IOException::class.java) {
            HttpUtil.getUrlContentResponseWithUserAgent(
                UrlContentRequest(url = "https://example.test/huge", timeout = 5_000),
                client,
            )
        }
        assertTrue("Must stop streaming immediately after exceeding limit", !overRead.get())

        overRead.set(false)
        assertNull(
            HttpUtil.getUrlContent(
                UrlContentRequest(url = "https://example.test/huge", timeout = 5_000),
                client,
            ),
        )
        assertTrue("getUrlContent must stop streaming immediately after exceeding limit", !overRead.get())
    }

    @Test
    fun getUrlContentResponseWithUserAgentAllowsNormalHttpsToHttpsRedirect() {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                if (req.url.encodedPath == "/start") {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "https://cdn.example/final")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("ok".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
            }
            .build()

        val response = HttpUtil.getUrlContentResponseWithUserAgent(
            UrlContentRequest(url = "https://origin.example/start", timeout = 5_000),
            client,
        )
        assertEquals("ok", response.content)
        assertEquals(
            "ok",
            HttpUtil.getUrlContent(
                UrlContentRequest(url = "https://origin.example/final", timeout = 5_000),
                client,
            ),
        )
    }

    @Test
    fun contentLengthOverLimitShortCircuitsWithoutReadingBody() {
        val bodyRead = AtomicBoolean(false)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val body = object : okhttp3.ResponseBody() {
                    override fun contentType() = "text/plain".toMediaType()
                    override fun contentLength() = AppConfig.MAX_SUBSCRIPTION_BYTES + 1L
                    override fun source(): BufferedSource {
                        val src = object : Source {
                            override fun read(sink: Buffer, byteCount: Long): Long {
                                bodyRead.set(true)
                                return -1L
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

        assertThrows(IOException::class.java) {
            HttpUtil.getUrlContentResponseWithUserAgent(
                UrlContentRequest(url = "https://example.test/claimed-huge", timeout = 5_000),
                client,
            )
        }
        assertNull(
            HttpUtil.getUrlContent(
                UrlContentRequest(url = "https://example.test/claimed-huge", timeout = 5_000),
                client,
            ),
        )
        assertTrue("Must short-circuit before reading body when Content-Length exceeds cap", !bodyRead.get())
    }
}
