package com.mikubox.mihomo

import android.app.Application
import com.mikubox.mihomo.profile.MihomoSubscriptionUpdater
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class SubscriptionProxyNamesTest {

    @Test
    fun extractsExactNamesAcrossQuotingCommentsAndFlowEntries() {
        val yaml = """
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

        assertEquals(
            listOf("US Node", "JP \"Fast\"", "KR's Best", "SG", "HK"),
            MihomoSubscriptionUpdater.proxyNames(yaml),
        )
    }
}
