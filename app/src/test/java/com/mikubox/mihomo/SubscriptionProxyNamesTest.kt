package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.mikubox.mihomo.profile.MihomoSubscriptionUpdater
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class SubscriptionProxyNamesTest {
    private lateinit var context: Application

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun subscriptionUpdateDiffsExactNamesAcrossQuotingCommentsAndFlowEntries() {
        val initialYaml = """
            proxies:
              - name: 'US Node'
              - name: 'KR''s Best'
              - name: 'Removed Node'
        """.trimIndent()
        val updatedYaml = """
            proxy-providers:
              ext:
                proxies:
                  - name: IgnoredNested
            proxies:
              - name: "US Node"
              - name: "JP \"Fast\""
              - name: 'KR''s Best'
              - name: SG # backup
              - { name: HK, type: ss }
        """.trimIndent()

        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val worker = thread(isDaemon = true) {
            server.use { sock ->
                val client = sock.accept()
                client.use { conn ->
                    val reader = conn.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val body = updatedYaml.toByteArray(Charsets.UTF_8)
                    conn.getOutputStream().apply {
                        write(
                            (
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Length: ${body.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(Charsets.ISO_8859_1),
                        )
                        write(body)
                        flush()
                    }
                }
            }
        }
        try {
            val sub = MihomoProfileStore.createSubscription(
                context,
                "Sub",
                "http://127.0.0.1:${server.localPort}/sub.yaml",
                intervalMinutes = 0,
            ).copy(config = initialYaml)
            MihomoProfileStore.update(context, sub)

            val diff = MihomoSubscriptionUpdater.update(context, sub)

            assertEquals(listOf("JP \"Fast\"", "SG", "HK"), diff.added)
            assertEquals(listOf("Removed Node"), diff.deleted)
            assertEquals(updatedYaml, MihomoProfileStore.profiles(context).single().config)
        } finally {
            runCatching { server.close() }
            worker.join(2_000)
        }
    }
}
