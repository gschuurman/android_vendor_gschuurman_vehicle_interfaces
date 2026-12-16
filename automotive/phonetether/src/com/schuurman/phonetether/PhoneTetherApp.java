package com.schuurman.phonetether;

import android.app.ActivityManager;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Handler;
import android.os.UserHandle;
import android.os.UserManager;
import android.util.Log;

/**
 * Switches a phone plugged into the head unit to USB tethering, so the car gets the phone's
 * internet without touching the phone.
 *
 * <p>Only the phone's shell may start USB tethering (MANAGE_USB / TETHER_PRIVILEGED), so the head
 * unit uses the phone's adb over the same cable: it asks which function the phone's tethering
 * uses ({@code dumpsys tethering}) and switches the phone to it with {@code svc usb setFunctions}.
 * The phone's tethering service then serves on that function by itself. Needs USB debugging on the
 * phone and, once, "Always allow" for the head unit's key. Phones without adb, and phones in
 * accessory mode (Android Auto over USB), are left alone;
 * nothing on the phone changes its own default, so it never tethers to other computers.
 *
 * <p>Settings.Global {@code phone_tether_enabled} (default 1) switches it off;
 * {@code phone_tether_serials} limits it to the listed phone serials.
 *
 * <p>The persistent process in the system user only watches: on this headless-system-user build
 * UsbService opens devices for the foreground user alone, so {@link TetherService} does the work in
 * that user, granting itself the device (MANAGE_USB, no dialog).
 */
public class PhoneTetherApp extends Application {
    private static final String TAG = "PhoneTether";
    /** Let the phone finish enumerating (MTP, charging) before talking adb. */
    private static final long SCAN_DELAY_MS = 1500;

    private Handler mMain;

    private final BroadcastReceiver mReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) {
                UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
                if (device != null) dispatch(device);
            } else if (Intent.ACTION_USER_SWITCHED.equals(intent.getAction())) {
                dispatch(null); // a phone plugged in before the driver's user came up
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        if (UserHandle.myUserId() != UserHandle.USER_SYSTEM) return; // TetherService's process
        mMain = new Handler(getMainLooper());
        IntentFilter filter = new IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(Intent.ACTION_USER_SWITCHED);
        // UsbHostManager sends USB_DEVICE_ATTACHED to the foreground user only, which on this
        // headless-system-user build is never user 0: take every user's copy.
        registerReceiverForAllUsers(mReceiver, filter, null, null, Context.RECEIVER_EXPORTED);
        mMain.postDelayed(() -> dispatch(null), SCAN_DELAY_MS); // restarted with a phone plugged in
    }

    /** Hands a device, or null for every connected device, to TetherService in the driver's user. */
    private void dispatch(UsbDevice device) {
        int user = ActivityManager.getCurrentUser();
        if (user == UserHandle.USER_SYSTEM && UserManager.isHeadlessSystemUserMode()) return; // booting
        Intent intent = new Intent(this, TetherService.class);
        if (device != null) intent.putExtra(UsbManager.EXTRA_DEVICE, device);
        try {
            startServiceAsUser(intent, UserHandle.of(user));
        } catch (RuntimeException e) {
            Log.w(TAG, "cannot start TetherService in user " + user, e);
        }
    }
}
