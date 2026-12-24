package com.mikubox.mihomo

import android.app.Application
import com.miku.ray.service.DialerNativeService
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class DialerControlReadTest {

    @Test
    fun resolveControlWsUrlStopsReadingPastTwoMib() {
        val limit = 2L * 1024L * 1024L
        val overRead = AtomicBoolean(false)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val body = object : ResponseBody() {
                    override fun contentType() = null
                    override fun contentLength() = -1L
                    override fun source(): BufferedSource {
                        var emitted = 0L
                        val src = object : Source {
                            override fun read(sink: Buffer, byteCount: Long): Long {
                                val target = limit + 256L * 1024L
                                if (emitted >= target) return -1L
                                val chunk = minOf(byteCount, 64L * 1024L, target - emitted)
                                emitted += chunk
                                if (emitted > limit + 64L * 1024L) overRead.set(true)
                                sink.write(ByteArray(chunk.toInt()) { 'd'.code.toByte() })
                                return chunk
                            }
                            override fun timeout() = Timeout.NONE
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

        val wsUrl = DialerNativeService().resolveControlWsUrl("https://dialer.example:443", client)
        assertNull("Oversized dialer probe must return null", wsUrl)
        assertFalse("Must stop reading dialer probe immediately after 2 MiB", overRead.get())
    }
}
