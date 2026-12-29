package com.miku.ray.ui.preference.preferencesearch;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.miku.ray.R;
import com.mikubox.mihomo.Round4ShadowMmkv;
import com.mikubox.mihomo.TestAngApplication;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = 29,
    application = TestAngApplication.class,
    shadows = { Round4ShadowMmkv.class },
    instrumentedPackages = { "com.mikubox.mihomo.test.search_preference_vertical" }
)
public class SearchPreferenceVerticalTest {
    private Context appContext;

    public static class TestSearchHostActivity extends AppCompatActivity implements SearchPreferenceResultListener {
        public final List<SearchPreferenceResult> clicks = new ArrayList<>();
        @Override
        public void onSearchResultClicked(SearchPreferenceResult result) {
            clicks.add(result);
        }
    }

    /**
     * Real host activity for SearchPreferenceActionView, mirroring SettingsActivity's wiring:
     * it owns the action view, calls setActivity(this) in onCreate(), and configures search.
     */
    public static class ActionViewHostActivity extends TestSearchHostActivity {
        public SearchPreferenceActionView actionView;

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            setTheme(R.style.AppThemeBase);
            super.onCreate(savedInstanceState);
            actionView = new SearchPreferenceActionView(this);
            FrameLayout root = new FrameLayout(this);
            root.addView(actionView, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 200));
            setContentView(root);
            actionView.setActivity(this);
            SearchConfiguration config = actionView.getSearchConfiguration();
            config.setHistoryEnabled(true);
            config.setBreadcrumbsEnabled(false);
            config.setSearchBarEnabled(false);
            config.setFragmentContainerViewId(android.R.id.content);
            config.index(R.xml.pref_ui_settings).addBreadcrumb("UI");
        }
    }

    @Before
    public void setUp() {
        appContext = RuntimeEnvironment.getApplication();
        appContext.getSharedPreferences("preferenceSearch", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @After
    public void tearDown() {
        appContext.getSharedPreferences("preferenceSearch", Context.MODE_PRIVATE).edit().clear().commit();
    }

    private SearchConfiguration configure(AppCompatActivity activity, boolean historyEnabled) {
        SearchConfiguration config = new SearchConfiguration(activity);
        config.setHistoryEnabled(historyEnabled);
        config.setBreadcrumbsEnabled(false);
        config.setSearchBarEnabled(false);
        config.setFragmentContainerViewId(android.R.id.content);
        config.index(R.xml.pref_ui_settings).addBreadcrumb("UI");
        return config;
    }

    private void layoutRecycler(RecyclerView recycler) {
        recycler.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
        recycler.layout(0, 0, 1080, 1920);
    }

    // T-03: HistoryItem.equals is null-safe.
    @Test
    public void historyItemEqualsIsNullSafe() {
        HistoryItem normal = new HistoryItem("vpn");
        HistoryItem other = new HistoryItem("vpn");
        HistoryItem nullItem = new HistoryItem(null);
        HistoryItem nullItem2 = new HistoryItem(null);

        assertFalse(normal.equals(nullItem));
        assertFalse(nullItem.equals(normal));
        assertTrue(nullItem.equals(nullItem2));
        assertTrue(normal.equals(other));
        assertEquals(normal.hashCode(), other.hashCode());
        assertEquals(nullItem.hashCode(), nullItem2.hashCode());
        assertFalse(normal.equals("vpn"));
        assertFalse(nullItem.equals(null));
    }

    // T-03: A real laid-out RecyclerView click on a valid attached position dispatches
    // dataset.get(adapterPosition); NO_POSITION clicks are ignored.
    @Test
    public void adapterValidClickDispatchesDatasetItemWhileNoPositionIsIgnored() {
        ActivityController<FragmentActivity> controller = Robolectric.buildActivity(FragmentActivity.class).setup();
        try {
            FragmentActivity activity = controller.get();
            activity.setTheme(R.style.AppThemeBase);
            SearchPreferenceAdapter adapter = new SearchPreferenceAdapter();
            SearchConfiguration config = new SearchConfiguration();
            config.setBreadcrumbsEnabled(false);
            adapter.setSearchConfiguration(config);
            final List<Object[]> clicked = new ArrayList<>();
            adapter.setOnItemClickListener((item, position) -> clicked.add(new Object[] { item, position }));
            PreferenceItem first = new PreferenceItem();
            first.title = "Alpha Setting";
            first.summary = "First summary";
            PreferenceItem second = new PreferenceItem();
            second.title = "Beta Setting";
            second.summary = "Second summary";
            List<ListItem> content = new ArrayList<>();
            content.add(first);
            content.add(second);
            adapter.setContent(content);

            RecyclerView recycler = new RecyclerView(activity);
            recycler.setLayoutManager(new LinearLayoutManager(activity));
            recycler.setAdapter(adapter);
            FrameLayout parent = new FrameLayout(activity);
            parent.addView(recycler, new ViewGroup.LayoutParams(1080, 1920));
            activity.setContentView(parent);
            layoutRecycler(recycler);

            RecyclerView.ViewHolder holder = recycler.findViewHolderForAdapterPosition(1);
            assertNotNull("Second row must be laid out", holder);
            holder.itemView.performClick();
            assertEquals(1, clicked.size());
            assertSame(second, clicked.get(0)[0]);
            assertEquals(1, clicked.get(0)[1]);

            clicked.clear();
            adapter.notifyDataSetChanged();
            assertEquals(RecyclerView.NO_POSITION, holder.getBindingAdapterPosition());
            holder.itemView.performClick();
            assertTrue("NO_POSITION clicks must be ignored", clicked.isEmpty());
        } finally {
            controller.pause().stop().destroy();
        }
    }

    // T-03: SearchPreferenceFragment loads non-blank history, filters blank entries, and
    // dispatches valid result clicks while ignoring out-of-bounds positions.
    @Test
    public void searchPreferenceFragmentHistoryAndResultClickGuards() {
        ActivityController<TestSearchHostActivity> controller =
            Robolectric.buildActivity(TestSearchHostActivity.class).setup();
        try {
            TestSearchHostActivity activity = controller.get();
            activity.setTheme(R.style.AppThemeBase);
            appContext.getSharedPreferences("preferenceSearch", Context.MODE_PRIVATE).edit()
                .putInt("history_size", 3)
                .putString("history_0", "appearance")
                .putString("history_1", "   ")
                .putString("history_2", null)
                .commit();

            SearchPreferenceFragment fragment = configure(activity, true).showSearchFragment();
            activity.getSupportFragmentManager().executePendingTransactions();
            RecyclerView recycler = fragment.requireView().findViewById(R.id.list);
            SearchPreferenceAdapter adapter = (SearchPreferenceAdapter) recycler.getAdapter();
            assertEquals("Only non-blank history entries are loaded", 1, adapter.getItemCount());

            EditText searchView = fragment.requireView().findViewById(R.id.search);
            searchView.setText("appearance");
            layoutRecycler(recycler);
            SearchPreferenceAdapter resultsAdapter = (SearchPreferenceAdapter) recycler.getAdapter();
            assertTrue("Expected search results for 'appearance'", resultsAdapter.getItemCount() > 0);
            RecyclerView.ViewHolder holder = recycler.findViewHolderForAdapterPosition(0);
            assertNotNull("First result must be laid out", holder);
            holder.itemView.performClick();
            assertEquals(1, activity.clicks.size());
            assertNotNull("Search result key must be dispatched", activity.clicks.get(0).getKey());

            int before = activity.clicks.size();
            fragment.onItemClicked(new PreferenceItem(), RecyclerView.NO_POSITION);
            fragment.onItemClicked(new PreferenceItem(), 9999);
            assertEquals(before, activity.clicks.size());
        } finally {
            controller.pause().stop().destroy();
        }
    }

    // T-03: Clearing a query on a state-saved FragmentManager must not remove the fragment or throw.
    @Test
    public void searchPreferenceFragmentExitRespectsSavedState() {
        ActivityController<TestSearchHostActivity> controller =
            Robolectric.buildActivity(TestSearchHostActivity.class).setup();
        try {
            TestSearchHostActivity activity = controller.get();
            activity.setTheme(R.style.AppThemeBase);
            SearchPreferenceFragment fragment = configure(activity, false).showSearchFragment();
            activity.getSupportFragmentManager().executePendingTransactions();

            EditText searchView = fragment.requireView().findViewById(R.id.search);
            searchView.setText("appearance");
            activity.getSupportFragmentManager().executePendingTransactions();

            controller.pause().saveInstanceState(new Bundle()).stop();
            assertTrue(activity.getSupportFragmentManager().isStateSaved());

            // Clearing the active query calls exitSearch; with state saved it must be a no-op.
            searchView.setText("");
            assertNotNull(
                "State-saved exitSearch must leave the search fragment attached",
                activity.getSupportFragmentManager().findFragmentByTag(SearchPreferenceFragment.TAG));
        } finally {
            controller.pause().stop().destroy();
        }
    }

    // T-03: SearchPreferenceActionView.removeFragment keeps searchFragment when FragmentManager is
    // state-saved, and clears it after an actual removal.
    @Test
    public void searchPreferenceActionViewRemoveFragmentRespectsStateSaved() {
        ActivityController<TestSearchHostActivity> controller =
            Robolectric.buildActivity(TestSearchHostActivity.class).setup();
        try {
            TestSearchHostActivity activity = controller.get();
            activity.setTheme(R.style.AppThemeBase);
            SearchPreferenceActionView actionView = new SearchPreferenceActionView(activity);
            SearchConfiguration config = configure(activity, true);
            config.setActivity(activity);
            actionView.setActivity(activity);
            // Use the view's own configuration through the same public setup path.
            SearchPreferenceFragment fragment = config.showSearchFragment();
            activity.getSupportFragmentManager().executePendingTransactions();
            actionView.searchFragment = fragment;
            assertTrue(fragment.isVisible());

            controller.pause().saveInstanceState(new Bundle()).stop();
            assertTrue(activity.getSupportFragmentManager().isStateSaved());

            actionView.removeFragment();
            assertSame(
                "removeFragment must keep searchFragment when state is saved",
                fragment,
                actionView.searchFragment);

            // After resuming (state no longer saved), removeFragment removes the fragment and
            // clears the reference once it was actually removed from the manager.
            controller.start().resume();
            activity.getSupportFragmentManager().executePendingTransactions();
            actionView.removeFragment();
            activity.getSupportFragmentManager().executePendingTransactions();
            assertFalse("Removed fragment must no longer be visible", fragment.isVisible());
            assertNull("removeFragment must clear searchFragment after real removal", actionView.searchFragment);
        } finally {
            controller.pause().stop().destroy();
        }
    }

    // T-03: Recreating the host Activity restores the search fragment from FragmentManager, and
    // SearchPreferenceActionView.setActivity() rebinds to it via findExistingFragment(), so
    // search keeps working after recreation.
    @Test
    public void searchPreferenceActionViewRebindsToRestoredFragmentAfterHostRecreation() {
        ActivityController<ActionViewHostActivity> controller =
            Robolectric.buildActivity(ActionViewHostActivity.class).setup();
        try {
            ActionViewHostActivity firstActivity = controller.get();
            firstActivity.getSupportFragmentManager().executePendingTransactions();
            // Attach the search fragment through the configured public path (no focus change on
            // the SearchView), so after recreation only setActivity() can rebind searchFragment.
            SearchPreferenceFragment original =
                firstActivity.actionView.getSearchConfiguration().showSearchFragment();
            firstActivity.getSupportFragmentManager().executePendingTransactions();
            assertNotNull(original);
            assertTrue("Search fragment must be attached before recreation", original.isVisible());

            controller.recreate();
            ActionViewHostActivity recreatedActivity = controller.get();
            assertNotSame("recreate() must produce a fresh host activity", firstActivity, recreatedActivity);
            recreatedActivity.getSupportFragmentManager().executePendingTransactions();

            SearchPreferenceFragment restored = (SearchPreferenceFragment)
                recreatedActivity.getSupportFragmentManager().findFragmentByTag(SearchPreferenceFragment.TAG);
            assertNotNull("FragmentManager must restore the search fragment after recreation", restored);
            assertTrue("Restored search fragment must be visible", restored.isVisible());
            // Typing or focusing first would allow the action view to rediscover the fragment.
            restored.onItemClicked(new HistoryItem("appearance"), 0);
            assertEquals("appearance", recreatedActivity.actionView.getQuery().toString());
            recreatedActivity.getSupportFragmentManager().executePendingTransactions();
            RecyclerView recycler = restored.requireView().findViewById(R.id.list);
            layoutRecycler(recycler);
            SearchPreferenceAdapter adapter = (SearchPreferenceAdapter) recycler.getAdapter();
            assertTrue("Search must produce results after recreation", adapter.getItemCount() > 0);
        } finally {
            controller.pause().stop().destroy();
        }
    }
}
