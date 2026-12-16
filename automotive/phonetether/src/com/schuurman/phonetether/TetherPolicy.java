package com.schuurman.phonetether;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Decisions, free of Android calls so they can be tested on the host. */
final class TetherPolicy {
    /** USB interface classes of a phone that is already tethering. */
    static final int CLASS_CDC = 0x02;
    static final int SUBCLASS_NCM = 0x0d;
    static final int SUBCLASS_ACM = 0x02;
    static final int PROTOCOL_RNDIS_VENDOR = 0xff;
    static final int CLASS_WIRELESS = 0xe0;
    static final int SUBCLASS_RF = 0x01;
    static final int PROTOCOL_RNDIS = 0x03;

    /** Tries per phone serial within {@link #RETRY_WINDOW_MS}; stops a loop if the switch never sticks. */
    static final int MAX_TRIES = 3;
    static final long RETRY_WINDOW_MS = 10 * 60 * 1000L;

    /** Asks the phone which function its USB tethering uses (NCM or RNDIS). */
    static final String QUERY_FUNCTION = "dumpsys tethering | grep mUsbTetheringFunction";

    private final Map<String, long[]> mTries = new HashMap<>();

    /** A phone in Android Open Accessory mode (Android Auto over USB) has these ids; leave it alone. */
    static final int AOA_VENDOR = 0x18d1;
    static final int AOA_PRODUCT_FIRST = 0x2d00;
    static final int AOA_PRODUCT_LAST = 0x2d05;

    static boolean isAccessoryMode(int vendorId, int productId) {
        return vendorId == AOA_VENDOR && productId >= AOA_PRODUCT_FIRST && productId <= AOA_PRODUCT_LAST;
    }

    static boolean isTetheringInterface(int cls, int subclass, int protocol) {
        if (cls == CLASS_CDC && subclass == SUBCLASS_NCM) return true;
        if (cls == CLASS_WIRELESS && subclass == SUBCLASS_RF && protocol == PROTOCOL_RNDIS) return true;
        return cls == CLASS_CDC && subclass == SUBCLASS_ACM && protocol == PROTOCOL_RNDIS_VENDOR;
    }

    /**
     * Serial allowlist from Settings.Global (comma or space separated). Empty means every phone
     * whose adb accepts the head unit's key, which the user confirms once on the phone.
     */
    static boolean isAllowed(String allowlist, String serial) {
        if (allowlist == null || allowlist.trim().isEmpty()) return true;
        if (serial == null) return false;
        for (String s : allowlist.split("[,\\s]+")) {
            if (s.equalsIgnoreCase(serial.trim())) return true;
        }
        return false;
    }

    /**
     * The {@code svc usb setFunctions} argument for the phone's tethering function, from the
     * {@link #QUERY_FUNCTION} output. Switching to the other one would give a local-only link.
     */
    static String usbFunction(String dumpsysLine) {
        if (dumpsysLine != null && dumpsysLine.toUpperCase(Locale.ROOT).contains("NCM")) return "ncm";
        return "rndis";
    }

    /** Records a try; false if this serial already had {@link #MAX_TRIES} in the window. */
    synchronized boolean tryAllowed(String serial, long nowMs) {
        String key = serial == null ? "" : serial;
        long[] t = mTries.get(key);
        if (t == null || nowMs - t[1] > RETRY_WINDOW_MS) {
            mTries.put(key, new long[] {1, nowMs});
            return true;
        }
        if (t[0] >= MAX_TRIES) return false;
        t[0]++;
        return true;
    }

    /** A phone that tethers successfully starts a fresh window next time. */
    synchronized void reset(String serial) {
        mTries.remove(serial == null ? "" : serial);
    }
}
