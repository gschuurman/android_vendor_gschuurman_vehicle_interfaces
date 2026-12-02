package com.gschuurman.carhome;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import androidx.preference.PreferenceScreen;

import com.android.car.ui.preference.CarUiRadioButtonPreference;
import com.android.car.ui.preference.PreferenceFragment;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * "Map on the right" / "Map on the left". The choice is applied at once, with its progress and
 * result (or error) shown on the chosen option.
 */
public final class HomeLayoutFragment extends PreferenceFragment {
    private static final String TAG = "CarHomeSettings";

    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
    private final Handler mMain = new Handler(Looper.getMainLooper());

    private HomeLayoutModel mModel;
    private CarUiRadioButtonPreference mRight;
    private CarUiRadioButtonPreference mLeft;
    private boolean mBusy;
    /** The layout that is active, null while unknown. */
    private Boolean mActiveLeft;

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        final Context context = requireContext();
        mModel = new HomeLayoutModel(context);

        final PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(context);
        mRight = new CarUiRadioButtonPreference(context);
        mRight.setKey("maps_right");
        mRight.setTitle(R.string.layout_maps_right);
        mLeft = new CarUiRadioButtonPreference(context);
        mLeft.setKey("maps_left");
        mLeft.setTitle(R.string.layout_maps_left);
        screen.addPreference(mRight);
        screen.addPreference(mLeft);
        setPreferenceScreen(screen);

        mRight.setOnPreferenceClickListener(p -> {
            apply(false);
            return true;
        });
        mLeft.setOnPreferenceClickListener(p -> {
            apply(true);
            return true;
        });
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

    /** Reads the current layout; an error disables both options and says why. */
    private void refresh() {
        setEnabled(false);
        mExecutor.execute(() -> {
            try {
                final boolean left = mModel.isMapsLeft();
                post(() -> {
                    show(left, null);
                    setEnabled(true);
                });
            } catch (RuntimeException e) {
                Log.e(TAG, "reading the layout failed", e);
                post(() -> {
                    mActiveLeft = null;
                    mRight.setChecked(false);
                    mLeft.setChecked(false);
                    mRight.setSummary(getString(R.string.failed, message(e)));
                    mLeft.setSummary(null);
                });
            }
        });
    }

    private void apply(boolean left) {
        if (mBusy) return;
        if (mActiveLeft != null && mActiveLeft == left) {
            // Already active: undo the radio button's own toggle, nothing to apply
            show(left, null);
            return;
        }
        mBusy = true;
        setEnabled(false);
        show(left, getString(R.string.applying));

        mExecutor.execute(() -> {
            try {
                final String mapsProblem = mModel.setMapsLeft(left);
                post(() -> {
                    mBusy = false;
                    setEnabled(true);
                    if (mapsProblem == null) {
                        show(left, getString(R.string.applied));
                    } else {
                        final String text = getString(R.string.maps_restart_failed, mapsProblem);
                        show(left, text);
                        Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show();
                    }
                });
            } catch (RuntimeException e) {
                Log.e(TAG, "switching the layout failed", e);
                // Show what is really active now, with the error on the option that failed
                Boolean actualLeft;
                try {
                    actualLeft = mModel.isMapsLeft();
                } catch (RuntimeException e2) {
                    Log.e(TAG, "reading the layout failed", e2);
                    actualLeft = null;
                }
                final Boolean active = actualLeft;
                post(() -> {
                    mBusy = false;
                    final String text = getString(R.string.failed, message(e));
                    Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show();
                    if (active != null) {
                        show(active, null);
                        setEnabled(true);
                    } else {
                        mActiveLeft = null;
                        mLeft.setChecked(false);
                        mRight.setChecked(false);
                    }
                    (left ? mLeft : mRight).setSummary(text);
                });
            }
        });
    }

    private void show(boolean left, String status) {
        mActiveLeft = left;
        mLeft.setChecked(left);
        mRight.setChecked(!left);
        mLeft.setSummary(left ? status : null);
        mRight.setSummary(left ? null : status);
    }

    private void setEnabled(boolean enabled) {
        mRight.setEnabled(enabled);
        mLeft.setEnabled(enabled);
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
