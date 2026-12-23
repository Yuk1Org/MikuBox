package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.app.Service
import com.miku.ray.AppConfig
import com.miku.ray.dto.SubscriptionUpdateMessage
import com.miku.ray.dto.entities.SubscriptionItem
import com.miku.ray.handler.MmkvManager
import com.miku.ray.service.SubscriptionUpdateService
import com.tencent.mmkv.MMKV
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowProcess

@Implements(MMKV::class)
class SubscriptionLifecycleShadowMmkv {
    @RealObject
    lateinit var realObject: MMKV

    private fun store(): MutableMap<String, Any?> {
        val id = instanceIds[realObject] ?: DEFAULT_ID
        return stores.getOrPut(id) { mutableMapOf() }
    }

    @Implementation
    fun allKeys(): Array<String> = store().keys.toTypedArray()

    @Implementation
    fun remove(key: String) = store().remove(key)

    @Implementation
    fun removeValueForKey(key: String) = store().remove(key)

    @Implementation
    fun encode(key: String, value: String?): Boolean {
        if (value == null) store().remove(key) else store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Boolean): Boolean {
        store()[key] = value
        return true
    }

    @Implementation
    fun encode(key: String, value: Long): Boolean {
        store()[key] = value
        return true
    }

    @Implementation
    fun decodeString(key: String): String? = store()[key] as? String

    @Implementation
    fun decodeString(key: String, defaultValue: String?): String? =
        (store()[key] as? String) ?: defaultValue

    @Implementation
    fun decodeBool(key: String, defaultValue: Boolean): Boolean =
        (store()[key] as? Boolean) ?: defaultValue

    companion object {
        private const val DEFAULT_ID = "DEFAULT"
        private val stores = mutableMapOf<String, MutableMap<String, Any?>>()
        private val instanceIds = java.util.WeakHashMap<MMKV, String>()

        fun reset() {
            stores.values.forEach { it.clear() }
        }

        @JvmStatic
        @Implementation
        fun mmkvWithID(mmapID: String, mode: Int): MMKV {
            val instance = Shadow.newInstanceOf(MMKV::class.java)
            instanceIds[instance] = mmapID
            stores.getOrPut(mmapID) { mutableMapOf() }
            return instance
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = Application::class,
    shadows = [SubscriptionLifecycleShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.subscription_lifecycle_sandbox"],
)
class SubscriptionUpdateLifecycleTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        SubscriptionLifecycleShadowMmkv.reset()
        ShadowProcess.clearKilledProcesses()
        ShadowProcess.setPid(4321)
    }

    @After
    fun tearDown() {
        ShadowProcess.clearKilledProcesses()
        SubscriptionLifecycleShadowMmkv.reset()
    }

    @Test
    fun completedSubscriptionUpdateStopsSelfWithoutKillingMainProcess() {
        MmkvManager.encodeSettings(AppConfig.PREF_UPDATE_SUBSCRIPTION, false)
        MmkvManager.encodeSettings(AppConfig.PREF_AUTO_TEST_AFTER_UPDATE_SUBSCRIPTION, false)
        val subId = "sub-lifecycle"
        MmkvManager.encodeSubscription(
            subId,
            SubscriptionItem(remarks = "Lifecycle", url = "https://example.invalid/sub", enabled = true),
        )
        val intent = Intent(context, SubscriptionUpdateService::class.java)
            .putExtra(
                "content",
                SubscriptionUpdateMessage(AppConfig.MSG_SUB_UPDATE_START, false, listOf(subId)),
            )

        val controller = Robolectric.buildService(SubscriptionUpdateService::class.java, intent).create().startCommand(0, 1)
        val service = controller.get()
        val deadline = System.currentTimeMillis() + 3_000L
        while (!Shadows.shadowOf(service).isStoppedBySelf && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("Completed update must stop the service", Shadows.shadowOf(service).isStoppedBySelf)

        controller.destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse(
            "Subscription service teardown must not kill the shared main process",
            ShadowProcess.wasKilled(4321),
        )
    }

    @Test
    fun cancellationAndIdleStartsKeepNotStickyCleanup() {
        val cancelIntent = Intent(context, SubscriptionUpdateService::class.java)
            .putExtra(
                "content",
                SubscriptionUpdateMessage(AppConfig.MSG_SUB_UPDATE_CANCEL, false),
            )
        val cancelController = Robolectric.buildService(SubscriptionUpdateService::class.java, cancelIntent).create()
        assertEquals(Service.START_NOT_STICKY, cancelController.get().onStartCommand(cancelIntent, 0, 2))
        assertTrue(Shadows.shadowOf(cancelController.get()).isStoppedBySelf)
        cancelController.destroy()

        val idleIntent = Intent(context, SubscriptionUpdateService::class.java)
        val idleController = Robolectric.buildService(SubscriptionUpdateService::class.java, idleIntent).create()
        assertEquals(Service.START_NOT_STICKY, idleController.get().onStartCommand(idleIntent, 0, 3))
        assertTrue(Shadows.shadowOf(idleController.get()).isStoppedBySelf)
        idleController.destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse(
            "Cancel and idle teardown must not kill the shared main process",
            ShadowProcess.wasKilled(4321),
        )
    }

    private fun readField(target: Any, name: String): Any? {
        val field = target.javaClass.getDeclaredField(name)
        field.isAccessible = true
        return field.get(target)
    }

    private fun writeField(target: Any, name: String, value: Any?) {
        val field = target.javaClass.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }
}
