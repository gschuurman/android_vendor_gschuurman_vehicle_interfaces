package com.schuurman.phonetether;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * adb transport messages (system/core/adb/protocol.txt): a 24-byte little-endian header
 * (command, arg0, arg1, data length, data checksum, command ^ 0xffffffff) followed by the payload.
 * Pure Java so it can be tested on the host.
 */
final class AdbProtocol {
    static final int A_CNXN = 0x4e584e43;
    static final int A_AUTH = 0x48545541;
    static final int A_OPEN = 0x4e45504f;
    static final int A_OKAY = 0x59414b4f;
    static final int A_CLSE = 0x45534c43;
    static final int A_WRTE = 0x45545257;

    static final int AUTH_TOKEN = 1;
    static final int AUTH_SIGNATURE = 2;
    static final int AUTH_RSAPUBLICKEY = 3;

    static final int VERSION = 0x01000001;
    static final int MAX_PAYLOAD = 256 * 1024;
    static final int HEADER_SIZE = 24;

    private AdbProtocol() {}

    /** One message; payload may be empty. */
    static final class Message {
        final int command;
        final int arg0;
        final int arg1;
        final byte[] payload;

        Message(int command, int arg0, int arg1, byte[] payload) {
            this.command = command;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.payload = payload == null ? new byte[0] : payload;
        }

        @Override
        public String toString() {
            byte[] c = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(command).array();
            return new String(c, StandardCharsets.US_ASCII) + "(" + arg0 + ", " + arg1 + ", "
                    + payload.length + " bytes)";
        }
    }

    static byte[] header(int command, int arg0, int arg1, byte[] payload) {
        int len = payload == null ? 0 : payload.length;
        return ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(command).putInt(arg0).putInt(arg1).putInt(len)
                .putInt(checksum(payload)).putInt(~command)
                .array();
    }

    /** Sum of the payload bytes; adbd ignores it from VERSION 0x01000001 on, older ones check it. */
    static int checksum(byte[] payload) {
        int sum = 0;
        if (payload != null) {
            for (byte b : payload) sum += b & 0xff;
        }
        return sum;
    }

    /** Parses a header; returns {command, arg0, arg1, length} or throws on a bad magic. */
    static int[] parseHeader(byte[] h) {
        if (h.length < HEADER_SIZE) throw new IllegalArgumentException("short header: " + h.length);
        ByteBuffer b = ByteBuffer.wrap(h, 0, HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN);
        int command = b.getInt();
        int arg0 = b.getInt();
        int arg1 = b.getInt();
        int length = b.getInt();
        b.getInt(); // checksum
        int magic = b.getInt();
        if (magic != ~command) throw new IllegalArgumentException("bad magic");
        if (length < 0 || length > MAX_PAYLOAD) throw new IllegalArgumentException("bad length " + length);
        return new int[] {command, arg0, arg1, length};
    }

    static byte[] cstring(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[b.length + 1];
        System.arraycopy(b, 0, out, 0, b.length);
        return out;
    }
}
