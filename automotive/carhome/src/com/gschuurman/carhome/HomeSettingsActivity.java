package com.gschuurman.carhome;

import android.os.Bundle;

import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;

import com.android.car.ui.core.CarUi;
import com.android.car.ui.toolbar.NavButtonMode;
import com.android.car.ui.toolbar.ToolbarController;

/** Hosts one settings screen; the subclasses are the entries injected into Car Settings. */
public abstract class HomeSettingsActivity extends FragmentActivity {
    abstract int titleRes();

    abstract Fragment createFragment();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        final ToolbarController toolbar = CarUi.requireToolbar(this);
        toolbar.setTitle(titleRes());
        toolbar.setNavButtonMode(NavButtonMode.BACK);

        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction()
                    .replace(R.id.settings_container, createFragment())
                    .commit();
        }
    }

    public static final class HomeLayout extends HomeSettingsActivity {
        @Override
        int titleRes() {
            return R.string.home_layout_title;
        }

        @Override
        Fragment createFragment() {
            return new HomeLayoutFragment();
        }
    }

    public static final class HideApps extends HomeSettingsActivity {
        @Override
        int titleRes() {
            return R.string.hide_apps_title;
        }

        @Override
        Fragment createFragment() {
            return new HideAppsFragment();
        }
    }
}
