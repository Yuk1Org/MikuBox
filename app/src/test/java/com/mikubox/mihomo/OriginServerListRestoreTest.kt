package com.mikubox.mihomo

import android.app.Application
import com.miku.ray.AppConfig
import com.miku.ray.dto.entities.ProfileItem
import com.miku.ray.enums.EConfigType
import com.miku.ray.handler.MmkvManager
import com.miku.ray.ui.main.MainViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.origin_server_list_sandbox"],
)
class OriginServerListRestoreTest {
    private lateinit var app: Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        org.robolectric.Shadows.shadowOf(app).grantPermissions(
            "${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
        )
        UiFeedbackShadowMmkv.reset()
    }

    @After
    fun tearDown() {
        UiFeedbackShadowMmkv.reset()
    }

    private fun seedProfile(guid: String, subId: String) {
        MmkvManager.encodeServerConfig(
            guid,
            ProfileItem(
                remarks = guid,
                subscriptionId = subId,
                configType = EConfigType.SHADOWSOCKS,
                server = "$guid.example",
                serverPort = "443",
                method = "aes-128-gcm",
                password = "secret",
            ),
        )
    }

    @Test
    fun reloadWithDefaultOrderRestoresExistingOrderPreservesAddedAndDropsDeleted() {
        val subId = "group-origin"
        MmkvManager.encodeSubsList(mutableListOf(subId))
        seedProfile("A", subId)
        seedProfile("B", subId)
        // Save original order ["A", "B", "D"], then sort to ["D", "A"], delete "B", and add "C".
        seedProfile("D", subId)
        MmkvManager.encodeServerList(mutableListOf("A", "B", "D"), subId)
        MmkvManager.saveOriginServerList(subId)

        MmkvManager.encodeServerList(mutableListOf("D", "A"), subId)
        seedProfile("C", subId) // prepends "C" -> ["C", "D", "A"]
        MmkvManager.encodeSettings("${AppConfig.PREF_SERVER_ORDER}_$subId", 0)
        MmkvManager.encodeSettings(AppConfig.CACHE_SUBSCRIPTION_ID, subId)

        val viewModel = MainViewModel(app)
        viewModel.reloadServerList(notify = false)

        assertEquals(
            "Default order restore must keep A/D in origin order, drop deleted B, and preserve newly added C",
            listOf("A", "D", "C"),
            MmkvManager.decodeServerList(subId),
        )
        assertEquals(
            listOf("A", "D", "C"),
            viewModel.serversCache.map { it.guid },
        )
        assertFalse(MmkvManager.hasOriginServerList(subId))
    }
}
