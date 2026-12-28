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
    private val groupsOnMain = AtomicBoolean(false)
    private val profilesListOnMain = AtomicBoolean(false)
    private val createGroupOnMain = AtomicBoolean(false)
    private val deleteGroupOnMain = AtomicBoolean(false)
    private val createdGroup = AtomicBoolean(false)
    private val deletedGroup = AtomicBoolean(false)
    private val removed = AtomicBoolean(false)
    private val movedToGroup = AtomicBoolean(false)
    @Volatile
    private var movedGroupId: String? = null
    private val moveToGroupOnMain = AtomicBoolean(false)
    private val profileGetOnMain = AtomicBoolean(false)
    @Volatile
    private var loadGate: CountDownLatch? = null
    @Volatile
    private var loadStarted = CountDownLatch(1)
    @Volatile
    private var listProvider: (() -> List<MikuSubscriptions.Subscription>)? = null
    @Volatile
    private var refreshGate: CountDownLatch? = null
    @Volatile
    private var refreshStarted: CountDownLatch? = null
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
        groupsOnMain.set(false)
        profilesListOnMain.set(false)
        createGroupOnMain.set(false)
        deleteGroupOnMain.set(false)
        createdGroup.set(false)
        deletedGroup.set(false)
        removed.set(false)
        movedToGroup.set(false)
        movedGroupId = null
        moveToGroupOnMain.set(false)
        profileGetOnMain.set(false)
        loadGate = null
        loadStarted = CountDownLatch(1)
        listProvider = null
        refreshGate = null
        refreshStarted = null
        listCount.set(0)
        refreshCount.set(0)
        previousProfilesImpl = readField(MikuProfiles, "impl") as MikuProfiles.Impl?
        previousSubscriptionsImpl = readField(MikuSubscriptions, "impl") as MikuSubscriptions.Impl?
        MikuProfiles.install(object : MikuProfiles.Impl {
            override fun list(): List<MikuProfiles.Profile> {
                if (Looper.myLooper() == Looper.getMainLooper()) profilesListOnMain.set(true)
                return listOf(MikuProfiles.Profile(subscription.id, subscription.name, "", "group-1"))
            }
            override fun routingEnabled(id: String): Boolean = false
            override fun disabledPolicies(id: String): Set<String> = emptySet()
            override fun setRoutingEnabled(id: String, enabled: Boolean) = Unit
            override fun setPolicyEnabled(id: String, policy: String, enabled: Boolean) = Unit
            override fun groups(): List<MikuProfiles.Group> {
                if (Looper.myLooper() == Looper.getMainLooper()) groupsOnMain.set(true)
                return listOf(
                    MikuProfiles.Group("group-1", "Group One"),
                    MikuProfiles.Group("group-2", "Group Two"),
                )
            }

            override fun createGroup(name: String): MikuProfiles.Group {
                if (Looper.myLooper() == Looper.getMainLooper()) createGroupOnMain.set(true)
                createdGroup.set(true)
                return MikuProfiles.Group("group-3", name)
            }

            override fun deleteGroup(id: String) {
                if (Looper.myLooper() == Looper.getMainLooper()) deleteGroupOnMain.set(true)
                deletedGroup.set(true)
            }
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
                listProvider?.let { custom ->
                    val items = custom()
                    listCount.incrementAndGet()
                    return items
                }
                if (loadGate != null) {
                    loadStarted.countDown()
                    loadGate?.await(3, TimeUnit.SECONDS)
                }
                listCount.incrementAndGet()
                return if (removed.get()) emptyList() else listOf(subscription)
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
                refreshStarted?.countDown()
                refreshGate?.await(3, TimeUnit.SECONDS)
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
        waitUntil(message = "Group picker dialog did not appear") {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            ShadowDialog.getLatestDialog() is AlertDialog
        }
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

    @Test
    fun subEditIoCompletingBeforeRestoreInstanceStateStillPopulatesUrl() {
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

        val countBeforeSecond = listCount.get()
        val secondController = Robolectric.buildActivity(SubEditActivity::class.java, intent)
        try {
            // Force IO to complete and post its main-thread continuation BEFORE restoreInstanceState(state).
            secondController.create(state)
            waitUntil(message = "Second activity IO load did not complete during create(state)") {
                listCount.get() > countBeforeSecond
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            secondController.start().restoreInstanceState(state).postCreate(state).resume()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val second = secondController.get()
            assertEquals(
                "URL loaded before restoreInstanceState must survive view hierarchy restoration",
                subscription.url,
                second.findViewById<EditText>(R.id.et_url).text.toString(),
            )
            assertEquals(
                "Remarks loaded before restoreInstanceState must survive view hierarchy restoration",
                subscription.name,
                second.findViewById<EditText>(R.id.et_remarks).text.toString(),
            )
        } finally {
            secondController.pause().stop().destroy()
        }
    }

    @Test
    fun subEditRotationPreservesUnsavedEdits() {
        val intent = Intent(context, SubEditActivity::class.java)
            .putExtra("subId", subscription.id)
        val firstController = Robolectric.buildActivity(SubEditActivity::class.java, intent).setup()
        val state = Bundle()
        try {
            val first = firstController.get()
            val urlField = first.findViewById<EditText>(R.id.et_url)
            val remarksField = first.findViewById<EditText>(R.id.et_remarks)
            waitUntil(message = "Initial editor did not finish loading") {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                urlField.text.toString() == subscription.url
            }
            urlField.setText("https://edited.example.com/custom.yaml")
            remarksField.setText("Edited Sub Name")
            firstController.saveInstanceState(state)
        } finally {
            firstController.pause().stop().destroy()
        }

        val secondController = Robolectric.buildActivity(SubEditActivity::class.java, intent).setup(state)
        try {
            // Give any background load a chance to finish and attempt to overwrite fields.
            Thread.sleep(100L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val second = secondController.get()
            assertEquals(
                "Rotation must preserve unsaved et_url edits",
                "https://edited.example.com/custom.yaml",
                second.findViewById<EditText>(R.id.et_url).text.toString(),
            )
            assertEquals(
                "Rotation must preserve unsaved et_remarks edits",
                "Edited Sub Name",
                second.findViewById<EditText>(R.id.et_remarks).text.toString(),
            )
        } finally {
            secondController.pause().stop().destroy()
        }
    }

    @Test
    fun subEditSaveDoesNotMutateIntentOffMainThread() {
        val intentMutatedOffMain = AtomicBoolean(false)
        val trackingIntent = object : Intent(context, SubEditActivity::class.java) {
            override fun putExtra(name: String?, value: String?): Intent {
                if (name == "subId" && Looper.myLooper() != Looper.getMainLooper()) {
                    intentMutatedOffMain.set(true)
                }
                return super.putExtra(name, value)
            }
        }
        val controller = Robolectric.buildActivity(SubEditActivity::class.java, trackingIntent).setup()
        try {
            val activity = controller.get()
            activity.findViewById<EditText>(R.id.et_url).setText("https://new.example.com/sub.yaml")
            val menu = MenuBuilder(activity)
            val saveItem = menu.add(0, 0x3001, 0, android.R.string.ok)
            assertTrue(activity.onOptionsItemSelected(saveItem))
            waitUntil(message = "Save did not complete") {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                movedToGroup.get() && activity.isFinishing
            }
            assertFalse("SubEditActivity.save() must not mutate Activity.intent off main thread", intentMutatedOffMain.get())
            assertEquals(subscription.id, activity.intent.getStringExtra("subId"))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun profileGroupPickerRunsStoreOperationsOffMainThread() {
        val editController = Robolectric.buildActivity(SubEditActivity::class.java).setup()
        try {
            val editActivity = editController.get()
            val chooseItem = MenuBuilder(editActivity).add(0, 0x6d02, 0, "choose group")
            assertTrue(editActivity.onOptionsItemSelected(chooseItem))
            waitUntil(message = "Choose group dialog did not appear") {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                ShadowDialog.getLatestDialog() is AlertDialog
            }
            assertFalse("ProfileGroupPicker.choose must not call groups() on main thread", groupsOnMain.get())

            val chooseDialog = ShadowDialog.getLatestDialog() as AlertDialog
            chooseDialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
            waitUntil(message = "Create group dialog did not appear") {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                val latest = ShadowDialog.getLatestDialog()
                latest is AlertDialog && latest !== chooseDialog
            }
            val createDialog = ShadowDialog.getLatestDialog() as AlertDialog
            val input = findFirstEditText(createDialog.window!!.decorView)!!
            input.setText("Group Three")
            createDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            waitUntil(message = "createGroup did not complete") {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                createdGroup.get()
            }
            assertFalse("ProfileGroupPicker.create must not call createGroup() on main thread", createGroupOnMain.get())
        } finally {
            editController.pause().stop().destroy()
        }

        groupsOnMain.set(false)
        ShadowDialog.reset()
        val listController = Robolectric.buildActivity(SubSettingActivity::class.java).setup()
        try {
            val listActivity = listController.get()
            val manageItem = MenuBuilder(listActivity).add(0, 0x6d01, 0, "manage groups")
            assertTrue(listActivity.onOptionsItemSelected(manageItem))
            waitUntil(message = "Manage groups dialog did not appear") {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                ShadowDialog.getLatestDialog() is AlertDialog
            }
            assertFalse("ProfileGroupPicker.manage must not call groups() on main thread", groupsOnMain.get())
            assertFalse("ProfileGroupPicker.manage must not call list() on main thread", profilesListOnMain.get())

            val manageDialog = ShadowDialog.getLatestDialog() as AlertDialog
            val listView = manageDialog.listView
            listView.performItemClick(
                listView.adapter.getView(0, null, listView),
                0,
                listView.adapter.getItemId(0),
            )
            waitUntil(message = "Delete group confirmation dialog did not appear") {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                val latest = ShadowDialog.getLatestDialog()
                latest is AlertDialog && latest !== manageDialog
            }
            val deleteDialog = ShadowDialog.getLatestDialog() as AlertDialog
            deleteDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            waitUntil(message = "deleteGroup did not complete") {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                deletedGroup.get()
            }
            assertFalse("ProfileGroupPicker.confirmDelete must not call deleteGroup() on main thread", deleteGroupOnMain.get())
        } finally {
            listController.pause().stop().destroy()
        }
    }

    @Test
    fun subSettingStaleReloadDoesNotOverwriteNewerListAndRefreshAllGuardsConcurrency() {
        val controller = Robolectric.buildActivity(SubSettingActivity::class.java).setup()
        try {
            val activity = controller.get()
            val recycler = activity.findViewById<RecyclerView>(R.id.recycler_view)
            waitUntil(message = "Initial subscription list did not load") {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                recycler.adapter?.itemCount == 1
            }

            // Part A: hold reload #1 returning stale 1-item snapshot, let reload #2 return empty, then release #1.
            val staleStarted = CountDownLatch(1)
            val releaseStale = CountDownLatch(1)
            val callIndex = AtomicInteger(0)
            listProvider = {
                if (callIndex.getAndIncrement() == 0) {
                    staleStarted.countDown()
                    releaseStale.await(5, TimeUnit.SECONDS)
                    listOf(subscription)
                } else {
                    emptyList()
                }
            }

            val reloadMethod = SubSettingActivity::class.java.getDeclaredMethod("reload")
                .apply { isAccessible = true }
            reloadMethod.invoke(activity)
            assertTrue("Stale reload #1 should enter MikuSubscriptions.list()", staleStarted.await(5, TimeUnit.SECONDS))

            // Reload #2 runs while #1 is blocked and submits the empty list.
            reloadMethod.invoke(activity)
            waitUntil(message = "Newer reload #2 should update RecyclerView to empty") {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                recycler.adapter?.itemCount == 0
            }

            releaseStale.countDown()
            Thread.sleep(100L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Stale reload #1 must not overwrite newer empty list", 0, recycler.adapter?.itemCount)

            // Part B: double-tapping refreshAll while a refresh is in flight must not start concurrent refreshes.
            listProvider = null
            removed.set(false)
            val started = CountDownLatch(1)
            val gate = CountDownLatch(1)
            refreshStarted = started
            refreshGate = gate
            refreshCount.set(0)

            val menu = MenuBuilder(activity)
            val refreshItem = menu.add(0, R.id.sub_update, 0, "refresh")
            assertTrue(activity.onOptionsItemSelected(refreshItem))
            waitUntil(message = "First refreshAll should enter refresh()") {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                started.count == 0L
            }
            assertTrue(activity.onOptionsItemSelected(refreshItem))
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            gate.countDown()
            waitUntil(message = "First refreshAll should finish") {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                refreshCount.get() >= 1
            }
            Thread.sleep(100L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Concurrent refreshAll tap must be ignored while already refreshing", 1, refreshCount.get())
        } finally {
            refreshGate?.countDown()
            listProvider = null
            controller.pause().stop().destroy()
        }
    }

    private fun findFirstEditText(root: View): EditText? {
        if (root is EditText) return root
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                findFirstEditText(root.getChildAt(i))?.let { return it }
            }
        }
        return null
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
