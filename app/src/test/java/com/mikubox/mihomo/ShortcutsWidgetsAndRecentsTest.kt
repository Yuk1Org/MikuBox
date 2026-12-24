package com.mikubox.mihomo

import android.app.Activity
import android.app.ActivityManager
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.miku.ray.AppConfig
import com.miku.ray.MikuCoreBridge
import com.miku.ray.dto.entities.SubscriptionItem
import com.miku.ray.handler.MmkvManager
import com.miku.ray.receiver.BootReceiver
import com.miku.ray.receiver.TrafficDetailWidgetProvider
import com.miku.ray.receiver.WidgetProvider
import com.mikubox.mihomo.profile.MihomoProfileStore
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowActivityManager
import org.w3c.dom.Element

@Implements(ActivityManager::class)
class RecentsShadowActivityManager : ShadowActivityManager() {
    @Implementation
    override fun getAppTasks(): List<ActivityManager.AppTask> = listOf(fakeTask)

    companion object {
        lateinit var fakeTask: ActivityManager.AppTask
    }
}

@Implements(ActivityManager.AppTask::class)
class RecentsShadowAppTask {
    @Implementation
    fun setExcludeFromRecents(exclude: Boolean) {
        recordedExcludeFromRecents.add(exclude)
    }

    companion object {
        val recordedExcludeFromRecents = mutableListOf<Boolean>()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = TestAngApplication::class,
    shadows = [
        UiFeedbackShadowMmkv::class,
        RecentsShadowActivityManager::class,
        RecentsShadowAppTask::class,
    ],
    instrumentedPackages = ["com.mikubox.mihomo.test.shortcuts_widgets_recents_sandbox"],
)
class ShortcutsWidgetsAndRecentsTest {
    private lateinit var context: Context
    private var previousCoreBridgeImpl: MikuCoreBridge.Impl? = null

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        UiFeedbackShadowMmkv.reset()
        RecentsShadowAppTask.recordedExcludeFromRecents.clear()
        RecentsShadowActivityManager.fakeTask = Shadow.newInstanceOf(ActivityManager.AppTask::class.java)
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        previousCoreBridgeImpl = MikuCoreBridge::class.java
            .getDeclaredField("impl").apply { isAccessible = true }
            .get(MikuCoreBridge) as MikuCoreBridge.Impl?
        val wm = WorkManager.getInstance(context)
        wm.cancelAllWork().result.get()
        wm.pruneWork().result.get()
    }

    @After
    fun tearDown() {
        BootReceiver.onPackageReplaced = null
        previousCoreBridgeImpl?.let { MikuCoreBridge.install(it) }
        UiFeedbackShadowMmkv.reset()
        RecentsShadowAppTask.recordedExcludeFromRecents.clear()
        context.getSharedPreferences("mihomo_profiles", Context.MODE_PRIVATE).edit().clear().commit()
        val wm = WorkManager.getInstance(context)
        wm.cancelAllWork().result.get()
        wm.pruneWork().result.get()
    }

    @Test
    fun mikuAppOnActivityResumedForwardsHideFromRecentAppsToExcludeFromRecents() {
        val app = MikuApp()
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()

        MmkvManager.encodeSettings(AppConfig.PREF_HIDE_FROM_RECENT_APPS, true)
        app.onActivityResumed(activity)
        assertEquals(
            "Enabling hide_from_recent_apps must exclude the task from Recents",
            listOf(true),
            RecentsShadowAppTask.recordedExcludeFromRecents,
        )

        MmkvManager.encodeSettings(AppConfig.PREF_HIDE_FROM_RECENT_APPS, false)
        app.onActivityResumed(activity)
        assertEquals(
            "Disabling hide_from_recent_apps must restore the task in Recents",
            listOf(true, false),
            RecentsShadowAppTask.recordedExcludeFromRecents,
        )
    }

    @Test
    fun mergedManifestAttachesShortcutsToAllLauncherAliasesAndNotMainActivity() {
        val pm = context.packageManager
        val flags = PackageManager.GET_META_DATA or PackageManager.MATCH_DISABLED_COMPONENTS

        val defaultAlias = pm.getActivityInfo(
            ComponentName(context, "com.miku.ray.ui.LauncherDefaultDefault"),
            flags,
        )
        assertTrue("LauncherDefaultDefault must be enabled by default", defaultAlias.enabled)
        assertEquals(
            "LauncherDefaultDefault must publish @xml/shortcuts",
            com.miku.ray.R.xml.shortcuts,
            defaultAlias.metaData?.getInt("android.app.shortcuts", 0) ?: 0,
        )

        val switchedAliases = listOf(
            "com.miku.ray.ui.LauncherCherryPopMiku3",
            "com.miku.ray.ui.LauncherMikuTealMiku12",
        )
        for (aliasName in switchedAliases) {
            val aliasInfo = pm.getActivityInfo(ComponentName(context, aliasName), flags)
            assertEquals(
                "Switched launcher alias $aliasName must publish @xml/shortcuts",
                com.miku.ray.R.xml.shortcuts,
                aliasInfo.metaData?.getInt("android.app.shortcuts", 0) ?: 0,
            )
        }

        val mainInfo = pm.getActivityInfo(
            ComponentName(context, "com.miku.ray.ui.main.MainActivity"),
            flags,
        )
        assertEquals(
            "Non-launcher MainActivity must not carry dead android.app.shortcuts metadata",
            0,
            mainInfo.metaData?.getInt("android.app.shortcuts", 0) ?: 0,
        )

        // Verify every launcher alias in mikuray-ui manifest declares shortcuts and MainActivity does not.
        val androidNs = "http://schemas.android.com/apk/res/android"
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(File("../mikuray-ui/src/main/AndroidManifest.xml"))
        val aliases = doc.getElementsByTagName("activity-alias")
        assertTrue("Expected launcher activity-alias entries", aliases.length >= 182)
        for (i in 0 until aliases.length) {
            val alias = aliases.item(i) as Element
            val aliasName = alias.getAttributeNS(androidNs, "name")
            val hasShortcutsMeta = (0 until alias.getElementsByTagName("meta-data").length).any { j ->
                val meta = alias.getElementsByTagName("meta-data").item(j) as Element
                meta.getAttributeNS(androidNs, "name") == "android.app.shortcuts" &&
                    meta.getAttributeNS(androidNs, "resource") == "@xml/shortcuts"
            }
            assertTrue("Launcher alias $aliasName missing @xml/shortcuts metadata", hasShortcutsMeta)
        }

        // All 4 static shortcut target activities must exist in the merged manifest.
        listOf(
            "com.miku.ray.ui.shortcut.ScSwitchActivity",
            "com.miku.ray.ui.shortcut.ScScannerActivity",
            "com.miku.ray.ui.shortcut.ScStartActivity",
            "com.miku.ray.ui.shortcut.ScStopActivity",
        ).forEach { target ->
            assertNotNull("Shortcut target $target must be registered", pm.getActivityInfo(ComponentName(context, target), 0))
        }
    }

    @Test
    fun mergedManifestRegistersBothHomeWidgetsAndKeepsInternalActionsNonExported() {
        val pm = context.packageManager
        val appWidgetReceivers = pm.queryBroadcastReceivers(
            Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setPackage(context.packageName),
            PackageManager.GET_META_DATA,
        )

        val switchWidget = appWidgetReceivers.firstOrNull {
            it.activityInfo.name == WidgetProvider::class.java.name
        }
        assertNotNull("WidgetProvider must be registered for APPWIDGET_UPDATE", switchWidget)
        assertTrue("WidgetProvider must be exported for AppWidgetHost", switchWidget!!.activityInfo.exported)
        assertEquals(
            "WidgetProvider must declare @xml/app_widget_provider metadata",
            com.miku.ray.R.xml.app_widget_provider,
            switchWidget.activityInfo.metaData?.getInt(AppWidgetManager.META_DATA_APPWIDGET_PROVIDER, 0) ?: 0,
        )

        val trafficWidget = appWidgetReceivers.firstOrNull {
            it.activityInfo.name == TrafficDetailWidgetProvider::class.java.name
        }
        assertNotNull("TrafficDetailWidgetProvider must be registered for APPWIDGET_UPDATE", trafficWidget)
        assertTrue(
            "TrafficDetailWidgetProvider must be exported for AppWidgetHost",
            trafficWidget!!.activityInfo.exported,
        )
        assertEquals(
            "TrafficDetailWidgetProvider must declare @xml/app_widget_traffic_detail_provider metadata",
            com.miku.ray.R.xml.app_widget_traffic_detail_provider,
            trafficWidget.activityInfo.metaData?.getInt(AppWidgetManager.META_DATA_APPWIDGET_PROVIDER, 0) ?: 0,
        )

        val widgetClickReceivers = pm.queryBroadcastReceivers(
            Intent(AppConfig.BROADCAST_ACTION_WIDGET_CLICK).setPackage(context.packageName),
            0,
        )
        assertEquals("Exactly one receiver should handle widget click", 1, widgetClickReceivers.size)
        assertFalse(
            "Widget click receiver must be non-exported so external apps cannot toggle VPN",
            widgetClickReceivers.single().activityInfo.exported,
        )

        val trafficRefreshReceivers = pm.queryBroadcastReceivers(
            Intent(AppConfig.BROADCAST_ACTION_TRAFFIC_WIDGET_REFRESH).setPackage(context.packageName),
            0,
        )
        assertEquals("Exactly one receiver should handle traffic widget refresh", 1, trafficRefreshReceivers.size)
        assertFalse(
            "Traffic widget refresh receiver must be non-exported",
            trafficRefreshReceivers.single().activityInfo.exported,
        )

        val activityBroadcastReceivers = pm.queryBroadcastReceivers(
            Intent(AppConfig.BROADCAST_ACTION_ACTIVITY).setPackage(context.packageName),
            0,
        )
        assertTrue(
            "Both widgets' non-exported internal receivers must subscribe to BROADCAST_ACTION_ACTIVITY",
            activityBroadcastReceivers.size >= 2,
        )
        activityBroadcastReceivers.forEach { resolved ->
            assertFalse(
                "BROADCAST_ACTION_ACTIVITY receiver ${resolved.activityInfo.name} must be non-exported",
                resolved.activityInfo.exported,
            )
        }
    }

    @Test
    fun widgetToggleClickIsBlockedOnExportedProviderAndWorksOnInternalReceiver() {
        var running = false
        var startCalls = 0
        var stopCalls = 0
        MikuCoreBridge.install(object : MikuCoreBridge.Impl {
            override fun isRunning(): Boolean = running
            override fun start(config: String): Boolean {
                startCalls++
                running = true
                return true
            }
            override fun stop(): Boolean {
                stopCalls++
                running = false
                return true
            }
            override fun version(): String = "test"
            override fun measureDelay(config: String, testUrl: String): Long = -1L
            override fun currentNodeDelay(testUrl: String): Long = -1L
            override fun outboundTrafficStats(): String = ""
        })

        // External apps can send explicit intents to the exported AppWidgetProvider; it must ignore toggle clicks.
        WidgetProvider().onReceive(context, Intent(AppConfig.BROADCAST_ACTION_WIDGET_CLICK))
        assertEquals("Exported WidgetProvider must not start tunnel on widget click", 0, startCalls)
        assertEquals("Exported WidgetProvider must not stop tunnel on widget click", 0, stopCalls)

        val internalClass = Class.forName("${WidgetProvider::class.java.name}\$InternalReceiver")
        val internalReceiver = internalClass.getDeclaredConstructor().newInstance() as BroadcastReceiver

        internalReceiver.onReceive(context, Intent(AppConfig.BROADCAST_ACTION_WIDGET_CLICK))
        assertEquals("InternalReceiver must start tunnel when stopped", 1, startCalls)
        assertEquals(0, stopCalls)

        internalReceiver.onReceive(context, Intent(AppConfig.BROADCAST_ACTION_WIDGET_CLICK))
        assertEquals(1, startCalls)
        assertEquals("InternalReceiver must stop tunnel when running", 1, stopCalls)

        val trafficInternalClass = Class.forName("${TrafficDetailWidgetProvider::class.java.name}\$InternalReceiver")
        val trafficInternal = trafficInternalClass.getDeclaredConstructor().newInstance() as BroadcastReceiver
        trafficInternal.onReceive(context, Intent(AppConfig.BROADCAST_ACTION_TRAFFIC_WIDGET_REFRESH))
        trafficInternal.onReceive(
            context,
            Intent(AppConfig.BROADCAST_ACTION_ACTIVITY).putExtra("key", AppConfig.MSG_TRAFFIC_UPDATED),
        )
    }

    @Test
    fun legacyUnreachableServerActivitiesAreAbsentFromMergedManifest() {
        val pm = context.packageManager
        val flags = PackageManager.MATCH_DISABLED_COMPONENTS
        assertThrows(PackageManager.NameNotFoundException::class.java) {
            pm.getActivityInfo(ComponentName(context, "com.miku.ray.ui.server.ServerGroupActivity"), flags)
        }
        assertThrows(PackageManager.NameNotFoundException::class.java) {
            pm.getActivityInfo(ComponentName(context, "com.miku.ray.ui.server.ServerProxyChainActivity"), flags)
        }
    }

    @Test
    fun bootReceiverReconfiguresMihomoSubscriptionUpdaterInsteadOfLegacySubscriptionUpdater() {
        MihomoProfileStore.createSubscription(
            context = context,
            name = "Test Sub",
            url = "https://example.com/sub.yaml",
            intervalMinutes = 60,
        )
        // Also populate a legacy MikuRay MMKV subscription to verify legacy SubscriptionUpdater is NOT triggered.
        MmkvManager.encodeSubscription(
            "legacy-sub-1",
            SubscriptionItem(
                remarks = "Legacy Sub",
                url = "https://legacy.example.com/sub",
                autoUpdate = true,
                updateInterval = 60,
            ),
        )

        val wm = WorkManager.getInstance(context)
        wm.cancelAllWork().result.get()
        wm.pruneWork().result.get()
        assertTrue(
            "Precondition: mihomo periodic work must be empty before BootReceiver runs",
            wm.getWorkInfosForUniqueWork("mihomo-subscription-update").get().isEmpty(),
        )

        val receiver = BootReceiver()

        // Non-MY_PACKAGE_REPLACED intents must be ignored.
        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(
            "BootReceiver must ignore ACTION_BOOT_COMPLETED",
            wm.getWorkInfosForUniqueWork("mihomo-subscription-update").get().isEmpty(),
        )

        // MY_PACKAGE_REPLACED must schedule MihomoSubscriptionUpdater work and NOT legacy SubscriptionUpdater work.
        receiver.onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        val mihomoInfos = wm.getWorkInfosForUniqueWork("mihomo-subscription-update").get()
        assertTrue(
            "BootReceiver must schedule mihomo-subscription-update via MihomoSubscriptionUpdater.reconfigure",
            mihomoInfos.any { it.state == WorkInfo.State.ENQUEUED },
        )
        val legacyInfos = wm.getWorkInfosByTag(AppConfig.SUBSCRIPTION_UPDATE_TASK_NAME).get()
        assertTrue(
            "BootReceiver must not schedule legacy SubscriptionUpdater work, got $legacyInfos",
            legacyInfos.isEmpty(),
        )

        // When MikuApp wires onPackageReplaced, BootReceiver must invoke that hook directly.
        var hookInvokedWith: Context? = null
        BootReceiver.onPackageReplaced = { ctx -> hookInvokedWith = ctx }
        receiver.onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertEquals("Wired onPackageReplaced hook must be called with context", context, hookInvokedWith)
    }
}
