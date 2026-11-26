package com.gschuurman.carstatus.display;

import android.app.ActivityManager;
import android.car.Car;
import android.car.hardware.CarPropertyConfig;
import android.car.hardware.property.CarPropertyManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Log;

import com.gschuurman.carstatus.Vhal;

/**
 * Android's "Adaptive brightness" switch (Settings.System.SCREEN_BRIGHTNESS_MODE of the current
 * user) turns the VHAL's auto brightness from the MCU light sensor on or off
 * (VENDOR_AUTO_BRIGHTNESS). The setting is the master: it is pushed on start, on every change and
 * on a user switch. The switch only shows in Settings with config_automatic_brightness_available
 * (rro/PowerFrameworkOverlay). Runs in the persistent system-user process.
 */
public final class BrightnessModeBridge {
    private static final String TAG = "CarStatusBrightness";
    private static final Uri MODE_URI =
            Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS_MODE);

    private final Context mContext;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private CarPropertyManager mProps;
    private int mSent = -1;

    private final ContentObserver mObserver = new ContentObserver(mHandler) {
        @Override
        public void onChange(boolean selfChange) {
            push();
        }
    };

    private final BroadcastReceiver mUserSwitch = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            push();
        }
    };

    public BrightnessModeBridge(Context context) {
        mContext = context;
    }

    public void start() {
        mContext.getContentResolver().registerContentObserver(MODE_URI, false, mObserver,
                UserHandle.USER_ALL);
        mContext.registerReceiver(mUserSwitch, new IntentFilter(Intent.ACTION_USER_SWITCHED),
                Context.RECEIVER_EXPORTED);
        Car.createCar(mContext, mHandler, Car.CAR_WAIT_TIMEOUT_WAIT_FOREVER, (car, ready) -> {
            mProps = ready ? (CarPropertyManager) car.getCarManager(Car.PROPERTY_SERVICE) : null;
            mSent = -1;
            push();
        });
    }

    private void push() {
        if (mProps == null) return;
        int user = ActivityManager.getCurrentUser();
        int mode = Settings.System.getIntForUser(mContext.getContentResolver(),
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL, user);
        int on = mode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC ? 1 : 0;
        if (on == mSent) return;
        CarPropertyConfig<?> config = mProps.getCarPropertyConfig(Vhal.VENDOR_AUTO_BRIGHTNESS);
        if (config == null) {
            Log.w(TAG, "VENDOR_AUTO_BRIGHTNESS not available");
            return;
        }
        try {
            mProps.setIntProperty(Vhal.VENDOR_AUTO_BRIGHTNESS, 0, on);
            mSent = on;
            Log.i(TAG, "Adaptive brightness " + (on == 1 ? "on" : "off") + " (user " + user + ")");
        } catch (RuntimeException e) {
            Log.e(TAG, "Cannot set VENDOR_AUTO_BRIGHTNESS", e);
        }
    }
}
