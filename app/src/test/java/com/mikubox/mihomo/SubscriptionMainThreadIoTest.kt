package com.mikubox.mihomo

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import androidx.appcompat.view.menu.MenuBuilder
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import com.miku.ray.MikuProfiles
import com.miku.ray.MikuSubscriptions
import com.miku.ray.R
import com.miku.ray.ui.subscription.SubEditActivity
import com.miku.ray.ui.subscription.SubSettingActivity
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
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.subscription_main_thread_io"],
)
class SubscriptionMainThreadIoTest {
    private lateinit var context: Application
    private val listOnMain = AtomicBoolean(false)
    private val upsertOnMain = AtomicBoolean(false)
    private val removeOnMain = AtomicBoolean(false)
    private val refreshOnMain = AtomicBoolean(false)
    private val removed = AtomicBoolean(false)
    private val movedToGroup = AtomicBoolean(false)
    @Volatile
    private var movedGroupId: String? = null
    private val moveToGroupOnMain = AtomicBoolean(false)
    private val profileGetOnMain = AtomicBoolean(false)
    @Volatile
    private var loadGate: CountDownLatch? = null
    private val loadStarted = CountDownLatch(1)
    private val listCount = AtomicInteger(0)
    private val refreshCount = AtomicInteger(0)
    private var previousProfilesImpl: MikuProfiles.Impl? = null
    private var previousSubscriptionsImpl: MikuSubscriptions.Impl? = null
    private var subscription = MikuSubscriptions.Subscription(
        id = "sub-1",
        name = "Sub One",
        url = "https://example.com/sub.yaml",
        autoUpdate = true,
        intervalMinutes = 1440,
        throughProxy = false,
        updateWhenConnectedOnly = true,
        lastUpdatedMillis = 0L,
    )

    @Before
    fun setup() {
        context = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(context).grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        UiFeedbackShadowMmkv.reset()
        listOnMain.set(false)
        upsertOnMain.set(false)
        removeOnMain.set(false)
        refreshOnMain.set(false)
        removed.set(false)
        movedToGroup.set(false)
        movedGroupId = null
        moveToGroupOnMain.set(false)
        profileGetOnMain.set(false)
        loadGate = null
        listCount.set(0)
        refreshCount.set(0)
        previousProfilesImpl = readField(MikuProfiles, "impl") as MikuProfiles.Impl?
        previousSubscriptionsImpl = readField(MikuSubscriptions, "impl") as MikuSubscriptions.Impl?
        MikuProfiles.install(object : MikuProfiles.Impl {
            override fun list(): List<MikuProfiles.Profile> = emptyList()
            override fun routingEnabled(id: String): Boolean = false
            override fun disabledPolicies(id: String): Set<String> = emptySet()
            override fun setRoutingEnabled(id: String, enabled: Boolean) = Unit
            override fun setPolicyEnabled(id: String, policy: String, enabled: Boolean) = Unit
            override fun groups(): List<MikuProfiles.Group> =
                listOf(
                    MikuProfiles.Group("group-1", "Group One"),
                    MikuProfiles.Group("group-2", "Group Two"),
                )

            override fun createGroup(name: String): MikuProfiles.Group =
                MikuProfiles.Group("group-1", name)

            override fun deleteGroup(id: String) = Unit
            override fun moveToGroup(id: String, groupId: String) {
                if (Looper.myLooper() == Looper.getMainLooper()) moveToGroupOnMain.set(true)
                movedGroupId = groupId
                movedToGroup.set(true)
            }

            override fun get(id: String): MikuProfiles.Profile? {
                if (Looper.myLooper() == Looper.getMainLooper()) profileGetOnMain.set(true)
                return MikuProfiles.Profile(subscription.id, subscription.name, "", "group-1")
            }

            override fun save(id: String?, name: String, content: String): String = subscription.id
            override fun saveShareLink(
                id: String?,
                name: String,
                shareLink: String,
                groupId: String?,
            ): String = subscription.id

            override fun importContent(content: String, groupId: String): Pair<Int, Int> = 0 to 0
            override fun remove(id: String) = Unit
            override fun select(id: String) = Unit
            override fun sync() = Unit
            override fun exportBackup(): String = "{}"
            override fun validateBackup(content: String) = Unit
            override fun restoreBackup(content: String) = Unit
        })
        MikuSubscriptions.install(object : MikuSubscriptions.Impl {
            override fun list(): List<MikuSubscriptions.Subscription> {
                if (Looper.myLooper() == Looper.getMainLooper()) listOnMain.set(true)
                if (loadGate != null) {
                    loadStarted.countDown()
                    loadGate?.await(3, TimeUnit.SECONDS)
                }
                listCount.incrementAndGet()
                return listOf(subscription)
            }

            override fun upsert(
                id: String?,
                name: String,
                url: String,
                autoUpdate: Boolean,
                intervalMinutes: Long,
                throughProxy: Boolean,
                updateWhenConnectedOnly: Boolean,
            ): String {
                if (Looper.myLooper() == Looper.getMainLooper()) upsertOnMain.set(true)
                subscription = subscription.copy(
                    autoUpdate = autoUpdate,
                    intervalMinutes = intervalMinutes,
                    throughProxy = throughProxy,
                    updateWhenConnectedOnly = updateWhenConnectedOnly,
                )
                return id ?: subscription.id
            }

            override fun remove(id: String) {
                if (Looper.myLooper() == Looper.getMainLooper()) removeOnMain.set(true)
                removed.set(true)
            }

            override fun refresh(id: String): Boolean {
                if (Looper.myLooper() == Looper.getMainLooper()) refreshOnMain.set(true)
                refreshCount.incrementAndGet()
                return true
            }
        })
    }

    @After
    fun tearDown() {
        MikuProfiles::class.java.getDeclaredField("impl").apply { isAccessible = true }.set(MikuProfiles, previousProfilesImpl)
        MikuSubscriptions::class.java.getDeclaredField("impl").apply { isAccessible = true }.set(MikuSubscriptions, previousSubscriptionsImpl)
        UiFeedbackShadowMmkv.reset()
    }

    @Test
    fun subSettingListAndToggleRunOffMainThread() {
        val activity = Robolectric.buildActivity(SubSettingActivity::class.java).setup().get()
        val recycler = activity.findViewById<RecyclerView>(R.id.recycler_view)
        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            recycler.adapter?.itemCount == 1
        }

        assertTrue("Subscription list should load", recycler.adapter?.itemCount == 1)
        assertFalse("Subscription list must not run on main thread", listOnMain.get())

        val holder = recycler.adapter!!.onCreateViewHolder(android.widget.FrameLayout(activity), 0)
        recycler.adapter!!.onBindViewHolder(holder, 0)
        holder.itemView.findViewById<View>(R.id.chk_enable).performClick()
        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !subscription.autoUpdate
        }

        assertFalse("Toggle should persist", subscription.autoUpdate)
        assertFalse("Subscription upsert must not run on main thread", upsertOnMain.get())
    }

    @Test
    fun subSettingRemoveRunsOffMainThread() {
        val activity = Robolectric.buildActivity(SubSettingActivity::class.java).setup().get()
        val recycler = activity.findViewById<RecyclerView>(R.id.recycler_view)
        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            recycler.adapter?.itemCount == 1
        }
        val holder = recycler.adapter!!.onCreateViewHolder(android.widget.FrameLayout(activity), 0)
        recycler.adapter!!.onBindViewHolder(holder, 0)
        holder.itemView.findViewById<View>(R.id.layout_remove).performClick()
        val dialog = ShadowDialog.getLatestDialog()
        dialog.findViewById<Button>(android.R.id.button1).performClick()
        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            removed.get()
        }

        assertTrue("Subscription removal should complete", removed.get())
        assertFalse("Subscription remove must not run on main thread", removeOnMain.get())
    }

    @Test
    fun subSettingRefreshAllRunsOffMainThread() {
        val activity = Robolectric.buildActivity(SubSettingActivity::class.java).setup().get()
        val recycler = activity.findViewById<RecyclerView>(R.id.recycler_view)
        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            recycler.adapter?.itemCount == 1
        }

        val menu = MenuBuilder(activity)
        val refreshItem = menu.add(0, R.id.sub_update, 0, "refresh")
        assertTrue(activity.onOptionsItemSelected(refreshItem))
        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            refreshCount.get() > 0
        }

        assertTrue("Refresh all should refresh the subscription", refreshCount.get() > 0)
        assertFalse("Subscription list must not run on main thread", listOnMain.get())
        assertFalse("Subscription refresh must not run on main thread", refreshOnMain.get())
    }

    @Test
    fun subEditLoadAndSaveRunOffMainThread() {
        val intent = Intent(context, SubEditActivity::class.java)
            .putExtra("subId", subscription.id)
        val activity = Robolectric.buildActivity(SubEditActivity::class.java, intent).setup().get()
        val urlField = activity.findViewById<EditText>(R.id.et_url)
        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            urlField.text.toString() == subscription.url
        }

        assertTrue("Editor should load the subscription", urlField.text.toString() == subscription.url)
        assertFalse("Subscription list must not run on main thread", listOnMain.get())
        assertFalse("Profile group lookup must not run on main thread", profileGetOnMain.get())

        val menu = MenuBuilder(activity)
        val saveItem = menu.add(0, 0x3001, 0, android.R.string.ok)
        assertTrue(activity.onOptionsItemSelected(saveItem))
        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            movedToGroup.get() && activity.isFinishing
        }

        assertTrue("Editor save should persist the subscription", movedToGroup.get())
        assertEquals("Editor must preserve the subscription's group", "group-1", movedGroupId)
        assertFalse("Subscription upsert must not run on main thread", upsertOnMain.get())
        assertFalse("Profile moveToGroup must not run on main thread", moveToGroupOnMain.get())
        assertFalse("Subscription refresh must not run on main thread", refreshOnMain.get())
    }

    @Test
    fun subEditRecreateBeforeLoadPreservesGroup() {
        val gate = CountDownLatch(1)
        loadGate = gate
        val intent = Intent(context, SubEditActivity::class.java)
            .putExtra("subId", subscription.id)
        val firstController = Robolectric.buildActivity(SubEditActivity::class.java, intent).create()
        val first = firstController.get()
        val state = Bundle()
        try {
            assertTrue("Editor should start loading the subscription", loadStarted.await(10, TimeUnit.SECONDS))
            SubEditActivity::class.java.getDeclaredMethod("onSaveInstanceState", Bundle::class.java)
                .apply { isAccessible = true }
                .invoke(first, state)
        } finally {
            gate.countDown()
            loadGate = null
            firstController.pause().stop().destroy()
        }

        val secondController = Robolectric.buildActivity(SubEditActivity::class.java, intent).setup(state)
        try {
            val second = secondController.get()
            val urlField = second.findViewById<EditText>(R.id.et_url)
            waitUntil(message = "Recreated editor did not finish loading subscription URL") {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                urlField.text.toString() == subscription.url
            }
            val menu = MenuBuilder(second)
            val saveItem = menu.add(0, 0x3001, 0, android.R.string.ok)
            assertTrue(second.onOptionsItemSelected(saveItem))
            waitUntil(message = "Recreated editor save did not invoke moveToGroup") {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                movedToGroup.get()
            }

            assertEquals("Recreated editor must preserve the original group", "group-1", movedGroupId)
        } finally {
            secondController.pause().stop().destroy()
        }
    }

    @Test
    fun subEditGroupChosenBeforeLoadCompletesIsNotOverwritten() {
        val gate = CountDownLatch(1)
        loadGate = gate
        val intent = Intent(context, SubEditActivity::class.java)
            .putExtra("subId", subscription.id)
        val activity = Robolectric.buildActivity(SubEditActivity::class.java, intent).setup().get()
        assertTrue("Editor should start loading the subscription", loadStarted.await(3, TimeUnit.SECONDS))

        val menu = MenuBuilder(activity)
        val groupItem = menu.add(0, 0x6d02, 0, "choose group")
        assertTrue(activity.onOptionsItemSelected(groupItem))
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val groupList = dialog.listView
        assertEquals("Both profile groups should be offered", 2, groupList.adapter.count)
        groupList.performItemClick(
            groupList.adapter.getView(1, null, groupList),
            1,
            groupList.adapter.getItemId(1),
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        gate.countDown()
        loadGate = null
        val urlField = activity.findViewById<EditText>(R.id.et_url)
        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            urlField.text.toString() == subscription.url
        }
        val saveMenu = MenuBuilder(activity)
        val saveItem = saveMenu.add(0, 0x3001, 0, android.R.string.ok)
        assertTrue(activity.onOptionsItemSelected(saveItem))
        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            movedToGroup.get()
        }

        assertEquals("User's group choice must survive the in-flight load", "group-2", movedGroupId)
    }

    private fun readField(target: Any, name: String): Any? {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            try {
                return cls.getDeclaredField(name).apply { isAccessible = true }.get(target)
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            }
        }
        throw NoSuchFieldException("Field '$name' not found on ${target.javaClass.name}")
    }

    private fun waitUntil(
        timeoutMs: Long = 10_000L,
        message: String = "Timed out after ${timeoutMs}ms waiting for condition",
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20L)
        }
        throw AssertionError(message)
    }
}
