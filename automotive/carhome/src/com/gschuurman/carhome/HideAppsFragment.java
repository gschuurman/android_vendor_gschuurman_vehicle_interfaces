package com.gschuurman.carhome;

import static android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
import static android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER;
import static android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.preference.PreferenceScreen;

import com.android.car.ui.preference.CarUiPreference;
import com.android.car.ui.preference.CarUiSwitchPreference;
import com.android.car.ui.preference.PreferenceFragment;

import java.text.Collator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * One switch per launcher app: on = shown, off = hidden. Hiding disables the app for the current
 * user (DISABLED_USER, like "Disable" in app info): it leaves the app overview and stops running,
 * its data stays. Every change is read back from the package manager and shown; errors are shown
 * on the app's row and in a toast.
 */
public final class HideAppsFragment extends PreferenceFragment {
    private static final String TAG = "CarHomeSettings";

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    private PackageManager mPm;
    private PreferenceScreen mScreen;

    /** A launcher app as listed. */
    private static final class App {
        final String pkg;
        final CharSequence label;
        final Drawable icon;
        final int state;
        /** Why it can't be hidden (string res), 0 if it can. */
        final int protectedReason;

        App(String pkg, CharSequence label, Drawable icon, int state, int protectedReason) {
            this.pkg = pkg;
            this.label = label;
            this.icon = icon;
            this.state = state;
            this.protectedReason = protectedReason;
        }
    }

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        final Context context = requireContext();
        mPm = context.getPackageManager();
        mScreen = getPreferenceManager().createPreferenceScreen(context);
        setPreferenceScreen(mScreen);
    }

    @Override
    public void onResume() {
        super.onResume();
        load();
    }

    @Override
    public void onDestroy() {
        mExecutor.shutdown();
        super.onDestroy();
    }

    private void load() {
        mExecutor.execute(() -> {
            try {
                final List<App> apps = queryApps();
                post(() -> show(apps));
            } catch (RuntimeException e) {
                Log.e(TAG, "listing apps failed", e);
                post(() -> {
                    mScreen.removeAll();
                    final CarUiPreference error = new CarUiPreference(requireContext());
                    error.setTitle(getString(R.string.failed, HomeLayoutFragment.message(e)));
                    error.setSelectable(false);
                    mScreen.addPreference(error);
                });
            }
        });
    }

    /** Every app with a launcher activity for this user, hidden (disabled) ones included. */
    private List<App> queryApps() {
        final Context context = requireContext();
        final String self = context.getPackageName();
        final String settings = resolvePackage(new Intent(Settings.ACTION_SETTINGS));
        final String home = resolvePackage(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME));
        final String maps = HomeLayoutModel.defaultMapsPackage(mPm);

        final Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        final List<ResolveInfo> activities = mPm.queryIntentActivities(launcher,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DISABLED_COMPONENTS
                        | PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS));

        final Map<String, App> byPackage = new LinkedHashMap<>();
        for (ResolveInfo ri : activities) {
            final ApplicationInfo ai = ri.activityInfo.applicationInfo;
            if (byPackage.containsKey(ai.packageName)) continue;
            final int reason;
            if (ai.packageName.equals(self)) {
                reason = R.string.app_needed_self;
            } else if (ai.packageName.equals(settings)) {
                reason = R.string.app_needed_settings;
            } else if (ai.packageName.equals(home) || ai.packageName.equals(maps)) {
                reason = R.string.app_needed_home;
            } else {
                reason = 0;
            }
            byPackage.put(ai.packageName, new App(ai.packageName, ai.loadLabel(mPm),
                    ai.loadIcon(mPm), mPm.getApplicationEnabledSetting(ai.packageName), reason));
        }
        final List<App> apps = new ArrayList<>(byPackage.values());
        final Collator collator = Collator.getInstance();
        apps.sort((a, b) -> collator.compare(a.label.toString(), b.label.toString()));
        return apps;
    }

    @Nullable
    private String resolvePackage(Intent intent) {
        final ResolveInfo ri = mPm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
        return ri != null && ri.activityInfo != null ? ri.activityInfo.packageName : null;
    }

    private void show(List<App> apps) {
        final Context context = requireContext();
        mScreen.removeAll();

        final CarUiPreference intro = new CarUiPreference(context);
        intro.setSummary(R.string.hide_apps_intro);
        intro.setSelectable(false);
        mScreen.addPreference(intro);

        for (App app : apps) {
            final CarUiSwitchPreference pref = new CarUiSwitchPreference(context);
            pref.setKey(app.pkg);
            pref.setTitle(app.label);
            pref.setIcon(app.icon);
            pref.setPersistent(false);
            if (app.protectedReason != 0) {
                pref.setChecked(true);
                pref.setEnabled(false);
                pref.setSummary(app.protectedReason);
            } else {
                showState(pref, app.state, null);
                pref.setOnPreferenceChangeListener((p, value) -> {
                    setVisible(pref, (Boolean) value);
                    // The switch follows the state read back after the change, not the click
                    return false;
                });
            }
            mScreen.addPreference(pref);
        }
    }

    private void setVisible(CarUiSwitchPreference pref, boolean visible) {
        final String pkg = pref.getKey();
        pref.setEnabled(false);
        pref.setSummary(R.string.applying);

        mExecutor.execute(() -> {
            RuntimeException error = null;
            try {
                Log.i(TAG, (visible ? "showing " : "hiding ") + pkg);
                mPm.setApplicationEnabledSetting(pkg,
                        visible ? COMPONENT_ENABLED_STATE_DEFAULT
                                : COMPONENT_ENABLED_STATE_DISABLED_USER, 0);
            } catch (RuntimeException e) {
                Log.e(TAG, (visible ? "showing " : "hiding ") + pkg + " failed", e);
                error = e;
            }
            int state;
            try {
                state = mPm.getApplicationEnabledSetting(pkg);
            } catch (RuntimeException e) {
                Log.e(TAG, "reading the state of " + pkg + " failed", e);
                if (error == null) error = e;
                state = -1;
            }
            final RuntimeException failure = error;
            final int actual = state;
            post(() -> {
                pref.setEnabled(true);
                final String errorText = failure == null ? null
                        : getString(R.string.failed, HomeLayoutFragment.message(failure));
                if (actual >= 0) {
                    showState(pref, actual, errorText);
                } else {
                    pref.setSummary(errorText);
                }
                if (errorText != null) {
                    Toast.makeText(requireContext(), pref.getTitle() + ": " + errorText,
                            Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    /** Switch on = shown. Hidden by us = DISABLED_USER; any other disabled state was set elsewhere. */
    private void showState(CarUiSwitchPreference pref, int state, @Nullable String error) {
        final boolean visible = state == COMPONENT_ENABLED_STATE_DEFAULT
                || state == COMPONENT_ENABLED_STATE_ENABLED;
        pref.setChecked(visible);
        if (error != null) {
            pref.setSummary(error);
        } else if (visible) {
            pref.setSummary(R.string.app_visible);
        } else if (state == COMPONENT_ENABLED_STATE_DISABLED_USER) {
            pref.setSummary(R.string.app_hidden);
        } else {
            pref.setSummary(R.string.app_disabled_elsewhere);
        }
    }

    /** Runs on the main thread, only while the screen is still there. */
    private void post(Runnable r) {
        mMain.post(() -> {
            if (isAdded()) r.run();
        });
    }
}
