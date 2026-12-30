package com.mikubox.mihomo

import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.CollapsingToolbarLayout
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import com.miku.ray.MikuProfiles
import com.miku.ray.R
import com.miku.ray.ui.routing.RoutingSettingActivity
import com.miku.ray.ui.subscription.SubEditActivity
import com.miku.ray.ui.subscription.SubSettingActivity
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [31],
    application = TestAngApplication::class,
    shadows = [UiFeedbackShadowMmkv::class],
    instrumentedPackages = ["com.mikubox.mihomo.test.routing_and_sub_insets_sandbox"],
)
class RoutingAndSubInsetsTest {

    private lateinit var context: Context
    private var previousProfilesImpl: MikuProfiles.Impl? = null
    private val routingEnabled = mutableMapOf<String, Boolean>()
    private val disabledPolicies = mutableMapOf<String, MutableSet<String>>()

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(context as Application)
            .grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        UiFeedbackShadowMmkv.reset()
        previousProfilesImpl = readProfilesImpl()
        routingEnabled.clear()
        disabledPolicies.clear()
        routingEnabled[PROFILE_ID] = true
        disabledPolicies[PROFILE_ID] = mutableSetOf()
        MikuProfiles.install(routingStore())
    }

    @After
    fun tearDown() {
        writeProfilesImpl(previousProfilesImpl)
        UiFeedbackShadowMmkv.reset()
    }

    @Test
    fun routingSettingUsesCollapsingToolbarCardsInsetsAndSwitchToggles() {
        val activity = Robolectric.buildActivity(RoutingSettingActivity::class.java).setup().get()

        val collapsingToolbar = activity.findViewById<CollapsingToolbarLayout>(R.id.collapsing_toolbar)
        assertNotNull("Routing settings must inflate the M3 collapsing toolbar", collapsingToolbar)

        val scrollView = activity.findViewById<View>(R.id.routing_scroll_content)
        assertNotNull("Routing settings must expose a scroll view for edge-to-edge insets", scrollView)
        assertTrue(
            "Routing scroll view must be a NestedScrollView",
            scrollView is NestedScrollView || scrollView is ScrollView,
        )
        assertTrue("Routing scroll view must be a ViewGroup", scrollView is ViewGroup)
        assertFalse("Routing scroll view must draw under the padding", (scrollView as ViewGroup).clipToPadding)

        val paddingBefore = scrollView.paddingBottom
        dispatchBottomInsets(scrollView, navigationBottom = 48)
        assertTrue(
            "Routing scroll paddingBottom must grow by at least 48px after a 48px navigation inset, was ${scrollView.paddingBottom} from $paddingBefore",
            scrollView.paddingBottom >= paddingBefore + 48,
        )

        waitUntil {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            profileCards(activity.findViewById(android.R.id.content)).isNotEmpty()
        }

        val cards = profileCards(activity.findViewById(android.R.id.content))
        assertTrue("Each routing profile must render inside a MaterialCardView", cards.isNotEmpty())
        cards.forEach { card ->
            val switches = materialSwitches(card)
            assertTrue("A routing profile card must contain the file switch", switches.isNotEmpty())
            switches.forEach { switchView ->
                assertTrue(
                    "Routing switches must keep a 48dp minimum touch height, was ${switchView.height}/${switchView.minimumHeight}",
                    switchView.minimumHeight >= dp(activity, 48) || switchView.height >= dp(activity, 48),
                )
            }
        }

        val switches = materialSwitches(activity.findViewById(android.R.id.content))
        val fileSwitch = switches.firstOrNull { it.text?.toString() == PROFILE_NAME }
        assertNotNull("Profile file switch must stay visible", fileSwitch)
        val policySwitch = switches.firstOrNull { it.text?.toString()?.startsWith("PROXY") == true }
        assertNotNull("Policy switch must stay visible", policySwitch)

        fileSwitch!!.isChecked = false
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertFalse("Turning the file switch off must disable routing for the profile", routingEnabled[PROFILE_ID] == true)
        assertFalse("Policy switches must disable while the file switch is off", policySwitch!!.isEnabled)

        fileSwitch.isChecked = true
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Turning the file switch back on must re-enable routing", routingEnabled[PROFILE_ID] == true)
        assertTrue("Policy switches must re-enable with the file switch", policySwitch.isEnabled)

        policySwitch.isChecked = false
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(
            "Turning a policy switch off must persist the disabled policy",
            disabledPolicies[PROFILE_ID]?.contains("PROXY") == true,
        )
    }

    @Test
    fun subSettingRecyclerGainsNavigationBarBottomInset() {
        val activity = Robolectric.buildActivity(SubSettingActivity::class.java).setup().get()
        val recycler = activity.findViewById<RecyclerView>(R.id.recycler_view)
        assertNotNull("Subscription list RecyclerView must exist", recycler)
        assertFalse("Subscription list must keep clipToPadding=false", recycler.clipToPadding)

        val paddingBefore = recycler.paddingBottom
        dispatchBottomInsets(recycler, navigationBottom = 48)
        assertTrue(
            "Subscription RecyclerView paddingBottom must grow by at least 48px, was ${recycler.paddingBottom} from $paddingBefore",
            recycler.paddingBottom >= paddingBefore + 48,
        )
    }

    @Test
    fun subEditScrollClearsNavigationBarAndImeInsets() {
        val activity = Robolectric.buildActivity(SubEditActivity::class.java).setup().get()
        val scrollView = activity.findViewById<View>(R.id.edit_scroll_content)
        assertNotNull("Subscription editor scroll view must exist", scrollView)
        assertTrue("Subscription editor scroll view must be a ViewGroup", scrollView is ViewGroup)
        assertFalse("Subscription editor scroll view must keep clipToPadding=false", (scrollView as ViewGroup).clipToPadding)

        dispatchBottomInsets(scrollView, navigationBottom = 48, imeBottom = 300)
        assertTrue(
            "Subscription editor paddingBottom must clear the 300px keyboard, was ${scrollView.paddingBottom}",
            scrollView.paddingBottom >= 300,
        )
    }

    private fun routingStore(): MikuProfiles.Impl = object : MikuProfiles.Impl {
        override fun list(): List<MikuProfiles.Profile> = listOf(
            MikuProfiles.Profile(
                id = PROFILE_ID,
                name = PROFILE_NAME,
                config = PROFILE_CONFIG,
            ),
        )

        override fun routingEnabled(id: String): Boolean = routingEnabled[id] != false

        override fun disabledPolicies(id: String): Set<String> =
            disabledPolicies[id]?.toSet().orEmpty()

        override fun setRoutingEnabled(id: String, enabled: Boolean) {
            routingEnabled[id] = enabled
        }

        override fun setPolicyEnabled(id: String, policy: String, enabled: Boolean) {
            val disabled = disabledPolicies.getOrPut(id) { mutableSetOf() }
            if (enabled) disabled.remove(policy) else disabled.add(policy)
        }

        override fun groups(): List<MikuProfiles.Group> = emptyList()
        override fun createGroup(name: String): MikuProfiles.Group = MikuProfiles.Group("group", name)
        override fun deleteGroup(id: String) = Unit
        override fun moveToGroup(id: String, groupId: String) = Unit
        override fun get(id: String): MikuProfiles.Profile? = list().firstOrNull { it.id == id }
        override fun save(id: String?, name: String, content: String): String = id ?: PROFILE_ID
        override fun saveShareLink(id: String?, name: String, shareLink: String, groupId: String?): String =
            id ?: PROFILE_ID

        override fun importContent(content: String, groupId: String): Pair<Int, Int> = 0 to 0
        override fun remove(id: String) = Unit
        override fun select(id: String) = Unit
        override fun sync() = Unit
        override fun exportBackup(): String = "{}"
        override fun validateBackup(content: String) = Unit
        override fun restoreBackup(content: String) = Unit
    }

    private fun dispatchBottomInsets(target: View, navigationBottom: Int, imeBottom: Int = 0) {
        val builder = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, navigationBottom))
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 0, 0, navigationBottom))
        if (imeBottom > 0) {
            builder.setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, imeBottom))
        }
        ViewCompat.dispatchApplyWindowInsets(target, builder.build())
    }

    private fun profileCards(root: View): List<MaterialCardView> {
        val cards = mutableListOf<MaterialCardView>()
        collectViews(root) { view -> if (view is MaterialCardView) cards.add(view) }
        return cards
    }

    private fun materialSwitches(root: View): List<MaterialSwitch> {
        val switches = mutableListOf<MaterialSwitch>()
        collectViews(root) { view -> if (view is MaterialSwitch) switches.add(view) }
        return switches
    }

    private fun collectViews(root: View, visitor: (View) -> Unit) {
        visitor(root)
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                collectViews(root.getChildAt(index), visitor)
            }
        }
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun waitUntil(timeoutMs: Long = 10_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20L)
        }
        throw AssertionError("Timed out after ${timeoutMs}ms waiting for routing profiles")
    }

    private fun readProfilesImpl(): MikuProfiles.Impl? {
        val field = MikuProfiles::class.java.getDeclaredField("impl")
        field.isAccessible = true
        return field.get(MikuProfiles) as MikuProfiles.Impl?
    }

    private fun writeProfilesImpl(implementation: MikuProfiles.Impl?) {
        val field = MikuProfiles::class.java.getDeclaredField("impl")
        field.isAccessible = true
        field.set(MikuProfiles, implementation)
    }

    private companion object {
        const val PROFILE_ID = "routing-profile"
        const val PROFILE_NAME = "Office Rules"
        const val PROFILE_CONFIG = """
            rules:
              - DOMAIN,example.com,PROXY
              - DOMAIN,direct.example,DIRECT
        """
    }
}
