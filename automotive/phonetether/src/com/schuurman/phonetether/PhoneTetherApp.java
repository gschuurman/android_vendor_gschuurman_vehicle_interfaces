package com.schuurman.phonetether;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Log;

import java.io.File;
import java.io.IOException;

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
 * <p>Runs persistent as system uid in the system user: USB access needs no permission dialog.
 */
public class PhoneTetherApp extends Application {
    private static final String TAG = "PhoneTether";
    private static final String SETTING_ENABLED = "phone_tether_enabled";
    private static final String SETTING_SERIALS = "phone_tether_serials";
    private static final String KEY_NAME = "car-head-unit@vim3";
    /** Let the phone finish enumerating (MTP, charging) before talking adb. */
    private static final long ATTACH_DELAY_MS = 1500;

    private final TetherPolicy mPolicy = new TetherPolicy();
    private Handler mWorker;
    private UsbManager mUsb;

    private final BroadcastReceiver mReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
            if (device != null && UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) {
                mWorker.postDelayed(() -> handle(device), ATTACH_DELAY_MS);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        if (UserHandle.myUserId() != UserHandle.USER_SYSTEM) return;
        HandlerThread thread = new HandlerThread(TAG);
        thread.start();
        mWorker = new Handler(thread.getLooper());
        mUsb = getSystemService(UsbManager.class);
        registerReceiver(mReceiver, new IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED),
                Context.RECEIVER_EXPORTED);
        // A phone that was plugged in before boot.
        mWorker.postDelayed(() -> {
            for (UsbDevice d : mUsb.getDeviceList().values()) handle(d);
        }, ATTACH_DELAY_MS);
    }

    private void handle(UsbDevice device) {
        if (Settings.Global.getInt(getContentResolver(), SETTING_ENABLED, 1) == 0) return;
        if (AdbUsbSession.findAdbInterface(device) == null) return; // not a phone with USB debugging
        if (TetherPolicy.isAccessoryMode(device.getVendorId(), device.getProductId())) return; // Android Auto
        String name = String.format("%04x:%04x %s", device.getVendorId(), device.getProductId(),
                device.getProductName());
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface intf = device.getInterface(i);
            if (TetherPolicy.isTetheringInterface(intf.getInterfaceClass(),
                    intf.getInterfaceSubclass(), intf.getInterfaceProtocol())) {
                Log.i(TAG, name + ": tethering");
                mPolicy.reset(device.getSerialNumber());
                return;
            }
        }
        String serial = device.getSerialNumber();
        String allowlist = Settings.Global.getString(getContentResolver(), SETTING_SERIALS);
        if (!TetherPolicy.isAllowed(allowlist, serial)) {
            Log.i(TAG, name + ": serial " + serial + " not in " + SETTING_SERIALS);
            return;
        }
        if (!mPolicy.tryAllowed(serial, SystemClock.elapsedRealtime())) {
            Log.w(TAG, name + ": gave up after " + TetherPolicy.MAX_TRIES + " tries, retrying later");
            return;
        }
        AdbKey key;
        try {
            File file = new File(createDeviceProtectedStorageContext().getFilesDir(), "adbkey");
            key = AdbKey.loadOrCreate(file);
        } catch (Exception e) {
            Log.e(TAG, "cannot load the adb key", e);
            return;
        }
        try (AdbUsbSession session = AdbUsbSession.open(mUsb, device)) {
            if (session == null) {
                Log.w(TAG, name + ": cannot open the adb interface");
                return;
            }
            Log.i(TAG, name + " (serial " + serial + "): connecting, key " + key.fingerprint());
            session.connect(key, KEY_NAME);
            String fn = TetherPolicy.usbFunction(session.shell(TetherPolicy.QUERY_FUNCTION));
            Log.i(TAG, name + ": switching the phone to USB tethering (" + fn + ")");
            try {
                session.shell("svc usb setFunctions " + fn);
            } catch (IOException expected) {
                // The phone re-enumerates with the tethering function; the link drops mid-reply.
            }
        } catch (Exception e) {
            Log.w(TAG, name + ": " + e.getMessage());
        }
    }
}
