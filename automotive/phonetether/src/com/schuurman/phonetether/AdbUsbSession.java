package com.schuurman.phonetether;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;

/**
 * A minimal adb host over the phone's adb USB interface: connect, authenticate with the head
 * unit's key (the phone asks the user once, "Always allow"), run one shell command.
 */
final class AdbUsbSession implements AutoCloseable {
    private static final String TAG = "PhoneTether";

    /** adb's USB interface: vendor class 0xff, subclass 0x42, protocol 1. */
    static final int ADB_CLASS = 0xff;
    static final int ADB_SUBCLASS = 0x42;
    static final int ADB_PROTOCOL = 1;

    private static final int IO_TIMEOUT_MS = 2000;
    /** The phone shows "Allow USB debugging?" on the first connection; give the user time to tap it. */
    private static final int USER_AUTH_TIMEOUT_MS = 90_000;
    private int mNextLocalId = 1;
    private final byte[] mPending = new byte[16 * 1024];
    private int mPendingOff;
    private int mPendingLen;

    private final UsbDeviceConnection mConnection;
    private final UsbInterface mInterface;
    private final UsbEndpoint mIn;
    private final UsbEndpoint mOut;

    private AdbUsbSession(UsbDeviceConnection connection, UsbInterface intf, UsbEndpoint in,
            UsbEndpoint out) {
        mConnection = connection;
        mInterface = intf;
        mIn = in;
        mOut = out;
    }

    static UsbInterface findAdbInterface(UsbDevice device) {
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface intf = device.getInterface(i);
            if (intf.getInterfaceClass() == ADB_CLASS && intf.getInterfaceSubclass() == ADB_SUBCLASS
                    && intf.getInterfaceProtocol() == ADB_PROTOCOL) {
                return intf;
            }
        }
        return null;
    }

    /** Opens the adb interface, or returns null if the device has none or cannot be opened. */
    static AdbUsbSession open(UsbManager usb, UsbDevice device) {
        UsbInterface intf = findAdbInterface(device);
        if (intf == null) return null;
        UsbEndpoint in = null;
        UsbEndpoint out = null;
        for (int i = 0; i < intf.getEndpointCount(); i++) {
            UsbEndpoint ep = intf.getEndpoint(i);
            if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
            if (ep.getDirection() == UsbConstants.USB_DIR_IN) in = ep; else out = ep;
        }
        if (in == null || out == null) return null;
        UsbDeviceConnection connection = usb.openDevice(device);
        if (connection == null) return null;
        if (!connection.claimInterface(intf, true)) {
            connection.close();
            return null;
        }
        return new AdbUsbSession(connection, intf, in, out);
    }

    /** Connects and authenticates; the phone asks the user once for a new key. */
    void connect(AdbKey key, String keyName) throws IOException, GeneralSecurityException {
        send(AdbProtocol.A_CNXN, AdbProtocol.VERSION, AdbProtocol.MAX_PAYLOAD,
                AdbProtocol.cstring("host::"));
        boolean sentSignature = false;
        boolean sentPublicKey = false;
        long deadline = SystemClock.elapsedRealtime() + IO_TIMEOUT_MS * 5L;
        // Handshake
        while (true) {
            AdbProtocol.Message m = receive(deadline);
            if (m.command == AdbProtocol.A_CNXN) {
                Log.i(TAG, "connected: " + new String(m.payload, StandardCharsets.UTF_8).trim());
                break;
            }
            if (m.command != AdbProtocol.A_AUTH || m.arg0 != AdbProtocol.AUTH_TOKEN) {
                throw new IOException("unexpected " + m + " during handshake");
            }
            if (!sentSignature) {
                send(AdbProtocol.A_AUTH, AdbProtocol.AUTH_SIGNATURE, 0, key.sign(m.payload));
                sentSignature = true;
            } else if (!sentPublicKey) {
                Log.i(TAG, "key not known to the phone yet, asking the user to allow it");
                send(AdbProtocol.A_AUTH, AdbProtocol.AUTH_RSAPUBLICKEY, 0, key.adbPublicKey(keyName));
                sentPublicKey = true;
                deadline = SystemClock.elapsedRealtime() + USER_AUTH_TIMEOUT_MS;
            } else {
                throw new IOException("the phone refused the head unit's key");
            }
        }
    }

    /**
     * Runs {@code command} through adbd's shell service and returns its output. A USB function
     * switch on the phone drops the link before the reply; that surfaces as an IOException.
     */
    String shell(String command) throws IOException {
        final int localId = mNextLocalId++;
        send(AdbProtocol.A_OPEN, localId, 0, AdbProtocol.cstring("shell:" + command));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        long deadline = SystemClock.elapsedRealtime() + IO_TIMEOUT_MS * 5L;
        while (true) {
            AdbProtocol.Message m = receive(deadline);
            switch (m.command) {
                case AdbProtocol.A_OKAY:
                    break;
                case AdbProtocol.A_WRTE:
                    output.write(m.payload, 0, m.payload.length);
                    send(AdbProtocol.A_OKAY, localId, m.arg0, null);
                    break;
                case AdbProtocol.A_CLSE:
                    send(AdbProtocol.A_CLSE, localId, m.arg0, null);
                    return output.toString(StandardCharsets.UTF_8.name());
                default:
                    throw new IOException("unexpected " + m + " while running the command");
            }
        }
    }

    private void send(int command, int arg0, int arg1, byte[] payload) throws IOException {
        write(AdbProtocol.header(command, arg0, arg1, payload));
        if (payload != null && payload.length > 0) write(payload);
    }

    private void write(byte[] data) throws IOException {
        int off = 0;
        while (off < data.length) {
            int n = mConnection.bulkTransfer(mOut, data, off, data.length - off, IO_TIMEOUT_MS);
            if (n <= 0) throw new IOException("USB write failed (" + n + ")");
            off += n;
        }
    }

    private AdbProtocol.Message receive(long deadline) throws IOException {
        byte[] header = readFully(AdbProtocol.HEADER_SIZE, deadline);
        int[] h;
        try {
            h = AdbProtocol.parseHeader(header);
        } catch (IllegalArgumentException e) {
            throw new IOException("bad adb header: " + e.getMessage());
        }
        byte[] payload = h[3] > 0 ? readFully(h[3], deadline) : new byte[0];
        return new AdbProtocol.Message(h[0], h[1], h[2], payload);
    }

    private byte[] readFully(int length, long deadline) throws IOException {
        byte[] out = new byte[length];
        int off = 0;
        while (off < length) {
            if (mPendingLen == 0) {
                if (SystemClock.elapsedRealtime() > deadline) throw new IOException("timeout");
                // A bulk IN transfer needs room for whole packets; ask for the full buffer and
                // keep what this message does not use for the next one.
                int n = mConnection.bulkTransfer(mIn, mPending, mPending.length, IO_TIMEOUT_MS);
                if (n < 0) continue; // this transfer timed out; retry until the deadline
                mPendingOff = 0;
                mPendingLen = n;
                continue;
            }
            int copy = Math.min(mPendingLen, length - off);
            System.arraycopy(mPending, mPendingOff, out, off, copy);
            mPendingOff += copy;
            mPendingLen -= copy;
            off += copy;
        }
        return out;
    }

    @Override
    public void close() {
        mConnection.releaseInterface(mInterface);
        mConnection.close();
    }
}
