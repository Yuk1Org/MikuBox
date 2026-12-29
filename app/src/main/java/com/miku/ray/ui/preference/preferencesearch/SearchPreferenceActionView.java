package com.miku.ray.ui.preference.preferencesearch;

import android.content.Context;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SearchView;
import android.util.AttributeSet;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;

public class SearchPreferenceActionView extends SearchView {
    protected SearchPreferenceFragment searchFragment;
    protected SearchConfiguration searchConfiguration = new SearchConfiguration();
    protected AppCompatActivity activity;

    public SearchPreferenceActionView(Context context) {
        super(context);
        initView();
    }

    public SearchPreferenceActionView(Context context, AttributeSet attrs) {
        super(context, attrs);
        initView();
    }

    public SearchPreferenceActionView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        initView();
    }

    private void initView() {
        searchConfiguration.setSearchBarEnabled(false);
        setOnQueryTextListener(new OnQueryTextListener() {
                @Override
                public boolean onQueryTextSubmit(String query) {
                    return false;
                }

                @Override
                public boolean onQueryTextChange(String newText) {
                    SearchPreferenceFragment target = searchFragment != null ? searchFragment : findExistingFragment();
                    if (target != null) {
                        target.setSearchTerm(newText);
                    }
                    return true;
                }
        });
        setOnQueryTextFocusChangeListener((v, hasFocus) -> {
                if (!hasFocus || activity == null) {
                    return;
                }
                SearchPreferenceFragment existing = findExistingFragment();
                if (existing != null) {
                    existing.setHistoryClickListener(entry -> setQuery(entry, false));
                    return;
                }
                if (searchFragment != null && !searchFragment.isRemoving() && searchFragment.isVisible()) {
                    return;
                }
                if (activity.getSupportFragmentManager().isStateSaved()) {
                    return;
                }
                searchFragment = searchConfiguration.showSearchFragment();
                searchFragment.setHistoryClickListener(entry -> setQuery(entry, false));
        });
    }

    private SearchPreferenceFragment findExistingFragment() {
        if (activity != null) {
            Fragment found = activity.getSupportFragmentManager()
                .findFragmentByTag(SearchPreferenceFragment.TAG);
            if (found instanceof SearchPreferenceFragment && !found.isRemoving()) {
                searchFragment = (SearchPreferenceFragment) found;
                return searchFragment;
            }
        }
        return null;
    }

    public SearchConfiguration getSearchConfiguration() {
        return searchConfiguration;
    }

    public boolean cancelSearch() {
        setQuery("", false);

        boolean didSomething = false;
        if (!isIconified()) {
            setIconified(true);
            didSomething = true;
        }
        SearchPreferenceFragment target = findExistingFragment();
        if (target == null) {
            target = searchFragment;
        }
        if (target != null && target.isVisible()) {
            searchFragment = target;
            removeFragment();

            didSomething = true;
        }
        return didSomething;
    }

    protected void removeFragment() {
        SearchPreferenceFragment target = searchFragment != null ? searchFragment : findExistingFragment();
        if (target != null && target.isVisible() && activity != null) {
            FragmentManager fm = activity.getSupportFragmentManager();
            if (!fm.isStateSaved()) {
                fm.beginTransaction().remove(target).commit();
                fm.popBackStack(SearchPreferenceFragment.TAG, FragmentManager.POP_BACK_STACK_INCLUSIVE);
                searchFragment = null;
            }
        }
    }

    public void setActivity(AppCompatActivity activity) {
        searchConfiguration.setActivity(activity);
        this.activity = activity;
        SearchPreferenceFragment existing = findExistingFragment();
        if (existing != null) {
            existing.setHistoryClickListener(entry -> setQuery(entry, false));
        }
    }
}
