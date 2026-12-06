package com.gschuurman.carhome;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.StringRes;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;

import com.android.car.ui.preference.CarUiRadioButtonPreference;
import com.android.car.ui.preference.PreferenceFragment;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The home screen layout choices, each a Car Launcher overlay switched on or off: "Map on the
 * right / left" and "Android Auto style / Standard" cards. A choice is applied at once, with its
 * progress and result (or error) shown on the chosen option. One change at a time.
 */
public final class HomeLayoutFragment extends PreferenceFragment {
    private static final String TAG = "CarHomeSettings";

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    private HomeLayoutModel mModel;
    private List<Choice> mChoices;
    private boolean mBusy;

    /** Two radio buttons for one overlay: 'off' without it, 'on' with it. */
    private final class Choice {
        final String overlay;
        final CarUiRadioButtonPreference off;
        final CarUiRadioButtonPreference on;
        /** The state that is active, null while unknown. */
        Boolean active;

        Choice(PreferenceScreen screen, String overlay, @StringRes int category,
                @StringRes int offTitle, @StringRes int onTitle) {
            this.overlay = overlay;
            final Context context = screen.getContext();
            final PreferenceCategory group = new PreferenceCategory(context);
            group.setTitle(category);
            screen.addPreference(group);
            off = new CarUiRadioButtonPreference(context);
            off.setKey(overlay + ":off");
            off.setTitle(offTitle);
            on = new CarUiRadioButtonPreference(context);
            on.setKey(overlay + ":on");
            on.setTitle(onTitle);
            group.addPreference(off);
            group.addPreference(on);
            off.setOnPreferenceClickListener(p -> {
                apply(this, false);
                return true;
            });
            on.setOnPreferenceClickListener(p -> {
                apply(this, true);
                return true;
            });
        }

        void show(boolean enabled, String status) {
            active = enabled;
            on.setChecked(enabled);
            off.setChecked(!enabled);
            on.setSummary(enabled ? status : null);
            off.setSummary(enabled ? null : status);
        }

        void showUnknown(String error) {
            active = null;
            on.setChecked(false);
            off.setChecked(false);
            off.setSummary(error);
            on.setSummary(null);
        }

        void setEnabled(boolean enabled) {
            off.setEnabled(enabled);
            on.setEnabled(enabled);
        }
    }

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        final Context context = requireContext();
        mModel = new HomeLayoutModel(context);

        final PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(context);
        mChoices = List.of(
                new Choice(screen, HomeLayoutModel.MAPS_LEFT_OVERLAY, R.string.category_map,
                        R.string.layout_maps_right, R.string.layout_maps_left),
                // Android Auto style is Car Launcher's default here; the overlay restores stock
                new Choice(screen, HomeLayoutModel.STOCK_CARDS_OVERLAY, R.string.category_cards,
                        R.string.cards_android_auto, R.string.cards_stock));
        setPreferenceScreen(screen);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (!mBusy) refresh();
    }

    @Override
    public void onDestroy() {
        mExecutor.shutdown();
        super.onDestroy();
    }

    /** Reads the current layout; an error disables that choice and says why. */
    private void refresh() {
        for (Choice c : mChoices) c.setEnabled(false);
        mExecutor.execute(() -> {
            for (Choice c : mChoices) {
                try {
                    final boolean enabled = mModel.isEnabled(c.overlay);
                    post(() -> {
                        c.show(enabled, null);
                        c.setEnabled(true);
                    });
                } catch (RuntimeException e) {
                    Log.e(TAG, "reading " + c.overlay + " failed", e);
                    post(() -> c.showUnknown(getString(R.string.failed, message(e))));
                }
            }
        });
    }

    private void apply(Choice c, boolean enabled) {
        if (mBusy) {
            // Another change is running: undo the radio button's own toggle
            if (c.active != null) c.show(c.active, null);
            return;
        }
        if (c.active != null && c.active == enabled) {
            // Already active: undo the radio button's own toggle, nothing to apply
            c.show(enabled, null);
            return;
        }
        mBusy = true;
        for (Choice other : mChoices) other.setEnabled(false);
        c.show(enabled, getString(R.string.applying));

        mExecutor.execute(() -> {
            try {
                final String mapsProblem = mModel.setEnabled(c.overlay, enabled);
                post(() -> {
                    mBusy = false;
                    for (Choice other : mChoices) other.setEnabled(other.active != null);
                    if (mapsProblem == null) {
                        c.show(enabled, getString(R.string.applied));
                    } else {
                        final String text = getString(R.string.maps_restart_failed, mapsProblem);
                        c.show(enabled, text);
                        Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show();
                    }
                });
            } catch (RuntimeException e) {
                Log.e(TAG, "switching " + c.overlay + " failed", e);
                // Show what is really active now, with the error on the option that failed
                Boolean actual;
                try {
                    actual = mModel.isEnabled(c.overlay);
                } catch (RuntimeException e2) {
                    Log.e(TAG, "reading " + c.overlay + " failed", e2);
                    actual = null;
                }
                final Boolean active = actual;
                post(() -> {
                    mBusy = false;
                    for (Choice other : mChoices) other.setEnabled(other.active != null);
                    final String text = getString(R.string.failed, message(e));
                    Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show();
                    if (active != null) {
                        c.show(active, null);
                        c.setEnabled(true);
                    } else {
                        c.showUnknown(null);
                    }
                    (enabled ? c.on : c.off).setSummary(text);
                });
            }
        });
    }

    /** Runs on the main thread, only while the screen is still there. */
    private void post(Runnable r) {
        mMain.post(() -> {
            if (isAdded()) r.run();
        });
    }

    static String message(Throwable e) {
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }
}
