package com.schuurman.phonetether;

import android.app.Service;
import android.content.Intent;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import java.io.File;
import java.io.IOException;

/**
 * Runs in the foreground user, started by {@link PhoneTetherApp} for an attached device (or, with
 * no device, for every connected one): opens the phone's adb interface and switches it to USB
 * tethering. Stops itself when the work is done.
 */
public class TetherService extends Service {
    private static final String TAG = "PhoneTether";
    private static final String SETTING_ENABLED = "phone_tether_enabled";
    private static final String SETTING_SERIALS = "phone_tether_serials";
    private static final String KEY_NAME = "car-head-unit@vim3";
    /** Let the phone finish enumerating (MTP, charging) before talking adb. */
    private static final long ATTACH_DELAY_MS = 1500;

    /** Per process: the service comes and goes, the retry limit should not. */
    private static final TetherPolicy sPolicy = new TetherPolicy();

    private HandlerThread mThread;
    private Handler mWorker;
    private UsbManager mUsb;

    @Override
    public void onCreate() {
        super.onCreate();
        mThread = new HandlerThread(TAG);
        mThread.start();
        mWorker = new Handler(mThread.getLooper());
        mUsb = getSystemService(UsbManager.class);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        UsbDevice device = intent == null ? null
                : intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
        mWorker.postDelayed(() -> {
            if (device != null) {
                handle(device);
            } else {
                for (UsbDevice d : mUsb.getDeviceList().values()) handle(d);
            }
            stopSelf(startId);
        }, ATTACH_DELAY_MS);
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        mThread.quitSafely();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private static boolean hasMtpOrPtp(UsbDevice device) {
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface intf = device.getInterface(i);
            if (intf.getInterfaceClass() == 6 && intf.getInterfaceSubclass() == 1) return true;
        }
        return false;
    }

    private void handle(UsbDevice device) {
        if (Settings.Global.getInt(getContentResolver(), SETTING_ENABLED, 1) == 0) return;
        String name = String.format("%04x:%04x %s", device.getVendorId(), device.getProductId(),
                device.getProductName());
        if (TetherPolicy.isAccessoryMode(device.getVendorId(), device.getProductId())) {
            Log.i(TAG, name + ": in accessory mode (Android Auto), leaving it");
            return;
        }
        if (AdbUsbSession.findAdbInterface(device) == null) {
            // Only phones and cameras carry MTP/PTP; keep hubs, the MCU and the GNSS quiet.
            if (hasMtpOrPtp(device)) {
                Log.i(TAG, name + ": no adb interface; turn on USB debugging on the phone");
            }
            return;
        }
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface intf = device.getInterface(i);
            if (TetherPolicy.isTetheringInterface(intf.getInterfaceClass(),
                    intf.getInterfaceSubclass(), intf.getInterfaceProtocol())) {
                Log.i(TAG, name + ": tethering");
                sPolicy.reset(device.getSerialNumber());
                return;
            }
        }
        String serial = device.getSerialNumber();
        String allowlist = Settings.Global.getString(getContentResolver(), SETTING_SERIALS);
        if (!TetherPolicy.isAllowed(allowlist, serial)) {
            Log.i(TAG, name + ": serial " + serial + " not in " + SETTING_SERIALS);
            return;
        }
        if (!sPolicy.tryAllowed(serial, SystemClock.elapsedRealtime())) {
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
        try {
            mUsb.grantPermission(device); // UsbService grants only uid 1000 in user 0 by itself
        } catch (RuntimeException e) {
            Log.w(TAG, name + ": cannot grant USB access: " + e.getMessage());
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
