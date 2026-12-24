package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import com.mikubox.mihomo.core.MihomoCore
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.mikubox.mihomo.profile.MihomoTrafficStore
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class TrafficSampleCacheBoundaryTest {
    private lateinit var context: Application
    private var originalTrafficProvider: () -> MihomoCore.Traffic = { MihomoCore.Traffic(0, 0, 0, 0, 0, 0) }
    private var originalProxyProvider: () -> Map<String, MihomoCore.ProxyTraffic> = { emptyMap() }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("mihomo_traffic", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        originalTrafficProvider = MihomoTrafficStore.trafficProvider
        originalProxyProvider = MihomoTrafficStore.proxyTrafficProvider
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
    }

    @After
    fun tearDown() {
        MihomoTrafficStore.trafficProvider = { MihomoCore.Traffic(0, 0, 0, 0, 0, 0) }
        MihomoTrafficStore.proxyTrafficProvider = { emptyMap() }
        MihomoTrafficStore.begin(null)
        MihomoTrafficStore.trafficProvider = originalTrafficProvider
        MihomoTrafficStore.proxyTrafficProvider = originalProxyProvider
    }

    @Test
    fun beginInvalidatesCachedProxySampleFromPreviousProfile() {
        val profileA = MihomoProfileStore.create(context, "A", "mode: rule\n")
        val profileB = MihomoProfileStore.create(context, "B", "mode: rule\n")
        var currentProxy = mapOf("NodeA" to MihomoCore.ProxyTraffic(1000, 2000))
        MihomoTrafficStore.trafficProvider = { MihomoCore.Traffic(0, 0, 0, 0, 0, 0) }
        MihomoTrafficStore.proxyTrafficProvider = { currentProxy }

        MihomoTrafficStore.begin(profileA)
        val aTotals = MihomoTrafficStore.proxyTotals(context, profileA.id)
        assertEquals(MihomoTrafficStore.Totals(1000, 2000), aTotals["NodeA"])

        // Switch profile inside the 500 ms sample cache window.
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        currentProxy = emptyMap()
        MihomoTrafficStore.begin(profileB)

        val bTotals = MihomoTrafficStore.proxyTotals(context, profileB.id)
        assertTrue("Profile B must not inherit Profile A's cached proxy sample: $bTotals", bTotals.isEmpty())
    }

    @Test
    fun resetInvalidatesCachedProxySampleImmediately() {
        val profile = MihomoProfileStore.create(context, "A", "mode: rule\n")
        var currentProxy = mapOf("NodeA" to MihomoCore.ProxyTraffic(1000, 2000))
        MihomoTrafficStore.trafficProvider = { MihomoCore.Traffic(0, 0, 0, 0, 0, 0) }
        MihomoTrafficStore.proxyTrafficProvider = { currentProxy }

        MihomoTrafficStore.begin(profile)
        assertEquals(MihomoTrafficStore.Totals(1000, 2000), MihomoTrafficStore.proxyTotals(context, profile.id)["NodeA"])

        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        // Core reports a lower/reset counter for the node right as user resets traffic.
        currentProxy = mapOf("NodeA" to MihomoCore.ProxyTraffic(0, 0))
        MihomoTrafficStore.reset(context, profile.id)
        // New post-reset traffic arrives within 500 ms of the pre-reset read.
        currentProxy = mapOf("NodeA" to MihomoCore.ProxyTraffic(50, 60))

        assertEquals(
            MihomoTrafficStore.Totals(50, 60),
            MihomoTrafficStore.proxyTotals(context, profile.id)["NodeA"],
        )
    }
}
