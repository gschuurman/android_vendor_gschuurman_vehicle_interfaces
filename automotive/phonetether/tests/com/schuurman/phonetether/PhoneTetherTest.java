package com.schuurman.phonetether;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import org.junit.Test;

public class PhoneTetherTest {

    private static AdbKey newKey() throws Exception {
        File dir = Files.createTempDirectory("adbkey").toFile();
        return AdbKey.loadOrCreate(new File(dir, "adbkey"));
    }

    @Test
    public void headerRoundTripsAndCarriesTheMagic() {
        byte[] payload = AdbProtocol.cstring("host::");
        byte[] h = AdbProtocol.header(AdbProtocol.A_CNXN, AdbProtocol.VERSION, AdbProtocol.MAX_PAYLOAD, payload);
        assertEquals(24, h.length);
        int[] p = AdbProtocol.parseHeader(h);
        assertEquals(AdbProtocol.A_CNXN, p[0]);
        assertEquals(AdbProtocol.VERSION, p[1]);
        assertEquals(AdbProtocol.MAX_PAYLOAD, p[2]);
        assertEquals(payload.length, p[3]);
        // "CNXN" in ASCII, little-endian, as adb puts it on the wire
        assertArrayEquals(new byte[] {'C', 'N', 'X', 'N'}, Arrays.copyOf(h, 4));
        int magic = ByteBuffer.wrap(h, 20, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
        assertEquals(~AdbProtocol.A_CNXN, magic);
    }

    @Test(expected = IllegalArgumentException.class)
    public void badMagicIsRejected() {
        byte[] h = AdbProtocol.header(AdbProtocol.A_OKAY, 1, 2, null);
        h[20] ^= 1;
        AdbProtocol.parseHeader(h);
    }

    @Test
    public void checksumIsTheUnsignedByteSum() {
        assertEquals(0xff + 1 + 2, AdbProtocol.checksum(new byte[] {(byte) 0xff, 1, 2}));
        assertEquals(0, AdbProtocol.checksum(null));
    }

    @Test
    public void publicKeyMatchesAndroidPubkeyEncode() throws Exception {
        AdbKey key = newKey();
        byte[] enc = AdbKey.encodePublicKey(key.publicKey);
        assertEquals(4 + 4 + 256 + 256 + 4, enc.length);
        ByteBuffer b = ByteBuffer.wrap(enc).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(64, b.getInt());
        int n0inv = b.getInt();
        byte[] nLe = new byte[256];
        b.get(nLe);
        byte[] rrLe = new byte[256];
        b.get(rrLe);
        int e = b.getInt();
        BigInteger n = new BigInteger(1, reverse(nLe));
        BigInteger rr = new BigInteger(1, reverse(rrLe));
        assertEquals(key.publicKey.getModulus(), n);
        assertEquals(key.publicKey.getPublicExponent().intValue(), e);
        // n0inv * n[0] == -1 mod 2^32
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        assertEquals(r32.subtract(BigInteger.ONE),
                BigInteger.valueOf(n0inv & 0xffffffffL).multiply(n.mod(r32)).mod(r32));
        assertEquals(BigInteger.ONE.shiftLeft(4096).mod(n), rr);
    }

    @Test
    public void adbPublicKeyIsBase64SpaceNameNul() throws Exception {
        byte[] line = newKey().adbPublicKey("car@vim3");
        assertEquals(0, line[line.length - 1]);
        String s = new String(line, 0, line.length - 1, "US-ASCII");
        String[] parts = s.split(" ");
        assertEquals(2, parts.length);
        assertEquals("car@vim3", parts[1]);
        assertEquals(524, Base64.getDecoder().decode(parts[0]).length);
    }

    @Test
    public void signatureIsPkcs1Sha1DigestInfoOverTheToken() throws Exception {
        AdbKey key = newKey();
        byte[] token = new byte[20];
        new SecureRandom().nextBytes(token);
        byte[] sig = key.sign(token);
        assertEquals(256, sig.length);
        Cipher c = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        c.init(Cipher.DECRYPT_MODE, key.publicKey);
        byte[] digestInfo = c.doFinal(sig);
        assertEquals(35, digestInfo.length);
        assertArrayEquals(token, Arrays.copyOfRange(digestInfo, 15, 35));
        assertEquals(0x30, digestInfo[0]);
        assertEquals(0x14, digestInfo[14]);
    }

    @Test
    public void keyIsReloadedFromItsFile() throws Exception {
        File dir = Files.createTempDirectory("adbkey").toFile();
        File f = new File(dir, "adbkey");
        AdbKey a = AdbKey.loadOrCreate(f);
        AdbKey b = AdbKey.loadOrCreate(f);
        assertEquals(a.publicKey.getModulus(), b.publicKey.getModulus());
        assertTrue(f.canRead());
    }

    @Test
    public void tetheringInterfacesAreRecognised() {
        assertTrue(TetherPolicy.isTetheringInterface(0x02, 0x0d, 0x00)); // CDC NCM
        assertTrue(TetherPolicy.isTetheringInterface(0xe0, 0x01, 0x03)); // RNDIS (wireless class)
        assertTrue(TetherPolicy.isTetheringInterface(0x02, 0x02, 0xff)); // RNDIS (Android gadget)
        assertFalse(TetherPolicy.isTetheringInterface(0xff, 0x42, 0x01)); // adb
        assertFalse(TetherPolicy.isTetheringInterface(0x06, 0x01, 0x01)); // MTP
        assertFalse(TetherPolicy.isTetheringInterface(0x02, 0x02, 0x01)); // CDC ACM modem
    }

    @Test
    public void androidAutoAccessoryModeIsLeftAlone() {
        assertTrue(TetherPolicy.isAccessoryMode(0x18d1, 0x2d00));
        assertTrue(TetherPolicy.isAccessoryMode(0x18d1, 0x2d01)); // accessory + adb
        assertTrue(TetherPolicy.isAccessoryMode(0x18d1, 0x2d05));
        assertFalse(TetherPolicy.isAccessoryMode(0x18d1, 0x4ee7)); // Pixel, MTP + adb
        assertFalse(TetherPolicy.isAccessoryMode(0x04e8, 0x2d01));
    }

    @Test
    public void allowlist() {
        assertTrue(TetherPolicy.isAllowed(null, "ABC"));
        assertTrue(TetherPolicy.isAllowed("  ", null));
        assertTrue(TetherPolicy.isAllowed("XYZ, abc", "ABC"));
        assertFalse(TetherPolicy.isAllowed("XYZ", "ABC"));
        assertFalse(TetherPolicy.isAllowed("XYZ", null));
    }

    @Test
    public void functionFollowsThePhonesTetheringConfig() {
        assertEquals("ncm", TetherPolicy.usbFunction("  mUsbTetheringFunction: NCM\n"));
        assertEquals("rndis", TetherPolicy.usbFunction("  mUsbTetheringFunction: RNDIS\n"));
        assertEquals("rndis", TetherPolicy.usbFunction(""));
    }

    @Test
    public void triesAreLimitedPerSerialAndWindow() {
        TetherPolicy p = new TetherPolicy();
        assertTrue(p.tryAllowed("A", 0));
        assertTrue(p.tryAllowed("A", 1));
        assertTrue(p.tryAllowed("A", 2));
        assertFalse(p.tryAllowed("A", 3));
        assertTrue(p.tryAllowed("B", 3));
        assertTrue(p.tryAllowed("A", TetherPolicy.RETRY_WINDOW_MS + 10));
        p.reset("B");
        assertTrue(p.tryAllowed("B", 4));
    }

    private static byte[] reverse(byte[] a) {
        byte[] r = new byte[a.length];
        for (int i = 0; i < a.length; i++) r[i] = a[a.length - 1 - i];
        return r;
    }
}
