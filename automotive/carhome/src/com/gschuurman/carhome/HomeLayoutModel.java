package com.gschuurman.carhome;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.om.OverlayInfo;
import android.content.om.OverlayManager;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Process;
import android.util.Log;

import androidx.annotation.Nullable;

/**
 * The home screen layout, as non-static Car Launcher overlays enabled per user: the maps card on
 * the right (stock) or on the left (CarLauncherMapsLeftOverlay), and the cards beside the map in
 * Android Auto style (notification card above the media card, Car Launcher's default here) or
 * stock (media card only, CarLauncherStockCardsOverlay).
 *
 * All methods do binder calls: call them off the main thread. Failures are thrown, never
 * swallowed: the caller shows them.
 */
final class HomeLayoutModel {
    private static final String TAG = "CarHomeSettings";

    static final String MAPS_LEFT_OVERLAY = "com.gschuurman.carlauncher.mapsleft";
    static final String STOCK_CARDS_OVERLAY = "com.gschuurman.carlauncher.stockcards";

    private final Context mContext;
    private final OverlayManager mOverlayManager;
    private final ActivityManager mActivityManager;

    HomeLayoutModel(Context context) {
        mContext = context;
        mOverlayManager = context.getSystemService(OverlayManager.class);
        mActivityManager = context.getSystemService(ActivityManager.class);
    }

    /** @throws IllegalStateException when the overlay isn't installed for this user */
    boolean isEnabled(String overlay) {
        final OverlayInfo info =
                mOverlayManager.getOverlayInfo(overlay, Process.myUserHandle());
        if (info == null) {
            throw new IllegalStateException(mContext.getString(R.string.overlay_missing));
        }
        return info.isEnabled();
    }

    /**
     * Switches an overlay on or off. Car Launcher recreates its activity on the overlay change, but its map
     * panel then keeps the old (now invisible) maps task: force-stopping the maps app makes Car
     * Launcher start a fresh one in the new panel.
     *
     * @return null when done, or the reason the maps app couldn't be restarted (the layout itself
     *     is applied then)
     * @throws SecurityException, IllegalStateException when the layout couldn't be switched
     */
    @Nullable
    String setEnabled(String overlay, boolean enabled) {
        Log.i(TAG, overlay + (enabled ? " on" : " off") + " for user " + Process.myUserHandle());
        mOverlayManager.setEnabled(overlay, enabled, Process.myUserHandle());

        final String maps = defaultMapsPackage(mContext.getPackageManager());
        if (maps == null) {
            Log.w(TAG, "no default maps app to restart");
            return null;
        }
        try {
            mActivityManager.forceStopPackage(maps);
            Log.i(TAG, "restarted " + maps);
            return null;
        } catch (RuntimeException e) {
            Log.e(TAG, "restarting " + maps + " failed", e);
            return e.getMessage() != null ? e.getMessage() : e.toString();
        }
    }

    /** The package Car Launcher shows in its maps card (the default APP_MAPS handler), or null. */
    @Nullable
    static String defaultMapsPackage(PackageManager pm) {
        final Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MAPS);
        final ResolveInfo ri = pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
        if (ri == null || ri.activityInfo == null) return null;
        final String pkg = ri.activityInfo.packageName;
        // Several maps apps and no default: the resolver ("android") answers
        return "android".equals(pkg) ? null : pkg;
    }
}
