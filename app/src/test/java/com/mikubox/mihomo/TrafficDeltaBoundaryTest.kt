package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import com.miku.ray.AppConfig
import com.miku.ray.handler.MmkvManager
import com.mikubox.mihomo.core.MikuRayBridgeContext
import com.mikubox.mihomo.profile.MihomoProfileStore
import com.tencent.mmkv.MMKV
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.annotation.RealObject
import android.os.Looper
import com.mikubox.mihomo.core.MihomoCore
import com.mikubox.mihomo.core.MihomoTrafficDelta
import com.mikubox.mihomo.core.MikuRayCoreBridge
import com.mikubox.mihomo.service.CoreServiceRuntime
import com.mikubox.mihomo.service.MikuVpnService
import com.mikubox.mihomo.service.VpnController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Implements(MMKV::class)
class TrafficDeltaShadowMmkv {
    @Implementation
    fun decodeString(key: String): String? = values[key]

    @Implementation
    fun decodeString(key: String, defaultValue: String?): String? = values[key] ?: defaultValue

    @Implementation
    fun encode(key: String, value: String?): Boolean {
        if (value == null) values.remove(key) else values[key] = value
        return true
    }

    companion object {
        private val values = mutableMapOf<String, String>()
        fun reset() = values.clear()
        @JvmStatic
        @Implementation
        fun mmkvWithID(mmapID: String, mode: Int): MMKV = Shadow.newInstanceOf(MMKV::class.java)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, shadows = [TrafficDeltaShadowMmkv::class], instrumentedPackages = ["com.mikubox.mihomo.test.traffic_delta_boundary_sandbox"])
class TrafficDeltaBoundaryTest {
    private var originalStop: () -> Unit = {}
    private var originalReset: () -> Unit = {}

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        TrafficDeltaShadowMmkv.reset()
        MikuRayBridgeContext.attach(context)
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        MihomoTrafficDelta.reset()
        VpnController.clearPendingRestart()
        originalStop = CoreServiceRuntime.stopCore
        originalReset = CoreServiceRuntime.resetTrafficDelta
    }

    @After
    fun tearDown() {
        CoreServiceRuntime.stopCore = originalStop
        CoreServiceRuntime.resetTrafficDelta = originalReset
        MihomoTrafficDelta.reset()
        VpnController.clearPendingRestart()
        setVpnRunning(false)
    }

    @Test
    fun coreStartBoundaryResetsDeltaBeforeNewSessionIsSampled() {
        val events = mutableListOf<String>()
        CoreServiceRuntime.resetTrafficDelta = { events += "reset" }
        CoreServiceRuntime.stopCore = { events += "stop" }

        val result = CoreServiceRuntime.start(this, action = {
            events += "start"
            Result.success(Unit)
        })

        assertTrue(result.isSuccess)
        assertEquals(listOf("reset", "start"), events)
        CoreServiceRuntime.stop(this)
        assertEquals(listOf("reset", "start", "stop", "reset"), events)
    }

    @Test
    fun coreStopBoundaryResetsDeltaAfterNativeCoreStops() {
        val events = mutableListOf<String>()
        CoreServiceRuntime.resetTrafficDelta = { events += "reset" }
        CoreServiceRuntime.stopCore = { events += "stop" }
        val owner = Any()
        CoreServiceRuntime.start(owner, action = { Result.success(Unit) })
        events.clear()

        CoreServiceRuntime.stop(owner)

        assertEquals(listOf("stop", "reset"), events)
    }

    @Test
    fun firstNewSessionTrafficIsNotSwallowedByOldBaseline() {
        assertEquals(
            """[{"tag":"node","direction":"uplink","value":1000}]""",
            MihomoTrafficDelta.take(mapOf("node" to MihomoCore.ProxyTraffic(1000, 0))),
        )
        MihomoTrafficDelta.reset()
        assertEquals(
            """[{"tag":"node","direction":"uplink","value":10}]""",
            MihomoTrafficDelta.take(mapOf("node" to MihomoCore.ProxyTraffic(10, 0))),
        )
    }

    @Test
    fun restartRequestDoesNotClearBaselineBeforeDebouncedSessionBoundary() {
        val context = RuntimeEnvironment.getApplication()
        val profile = MihomoProfileStore.create(context, "Running", "rules:\n  - MATCH,DIRECT")
        MihomoProfileStore.select(context, profile.id)
        MmkvManager.setSelectServer(profile.id)
        setVpnRunning(true)
        MihomoTrafficDelta.take(mapOf("node" to MihomoCore.ProxyTraffic(1000, 0)))

        assertTrue(MikuRayCoreBridge.restart())
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))

        assertEquals(
            "Traffic arriving before the actual core restart must not be replayed",
            "",
            MihomoTrafficDelta.take(mapOf("node" to MihomoCore.ProxyTraffic(1000, 0))),
        )

        // Positive control: once the debounce expires, the restart intent fires and
        // the subsequent core session boundary resets the baseline so new traffic counts.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1_200))
        val restartIntent = shadowOf(context).nextStartedService
        assertEquals(
            MikuVpnService.vpnAction(context.packageName, MikuVpnService.ACTION_RESTART),
            restartIntent?.action,
        )
        CoreServiceRuntime.resetTrafficDelta = { MihomoTrafficDelta.reset() }
        CoreServiceRuntime.start(this, action = { Result.success(Unit) })
        assertEquals(
            """[{"tag":"node","direction":"uplink","value":25}]""",
            MihomoTrafficDelta.take(mapOf("node" to MihomoCore.ProxyTraffic(25, 0))),
        )
    }

    private fun setVpnRunning(value: Boolean) {
        val field = MikuVpnService::class.java.getDeclaredField("running")
        field.isAccessible = true
        field.setBoolean(null, value)
    }
}
