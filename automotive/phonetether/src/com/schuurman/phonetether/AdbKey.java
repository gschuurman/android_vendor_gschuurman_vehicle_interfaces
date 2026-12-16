package com.schuurman.phonetether;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;

/**
 * The head unit's adb host key: a 2048-bit RSA key kept as PKCS#8 in the app's device-protected
 * storage. Signs adbd's AUTH tokens and encodes the public key in adbd's format
 * (android_pubkey_encode in system/core/libcrypto_utils). Pure Java so it can be tested on the host.
 */
final class AdbKey {
    private static final int KEY_BITS = 2048;
    private static final int MODULUS_WORDS = KEY_BITS / 32;

    /** DER DigestInfo prefix for SHA-1: adbd's RSA_verify(NID_sha1) treats the 20-byte token as the digest. */
    private static final byte[] SHA1_DIGEST_INFO = {
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    };

    final PrivateKey privateKey;
    final RSAPublicKey publicKey;

    private AdbKey(PrivateKey privateKey, RSAPublicKey publicKey) {
        this.privateKey = privateKey;
        this.publicKey = publicKey;
    }

    /** Loads the key from {@code file}, creating it (mode 0600) the first time. */
    static AdbKey loadOrCreate(File file) throws IOException, GeneralSecurityException {
        KeyFactory kf = KeyFactory.getInstance("RSA");
        if (file.exists()) {
            PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(file.toPath())));
            RSAPrivateCrtKey crt = (RSAPrivateCrtKey) priv;
            RSAPublicKey pub = (RSAPublicKey) kf.generatePublic(
                    new RSAPublicKeySpec(crt.getModulus(), crt.getPublicExponent()));
            return new AdbKey(priv, pub);
        }
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(KEY_BITS);
        KeyPair pair = gen.generateKeyPair();
        File tmp = new File(file.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(pair.getPrivate().getEncoded());
            out.getFD().sync();
        }
        tmp.setReadable(false, false);
        tmp.setReadable(true, true);
        tmp.setWritable(false, false);
        tmp.setWritable(true, true);
        if (!tmp.renameTo(file)) throw new IOException("cannot store " + file);
        return new AdbKey(pair.getPrivate(), (RSAPublicKey) pair.getPublic());
    }

    /** PKCS#1 v1.5 signature of the token as a SHA-1 digest, the way adb's host signs it. */
    byte[] sign(byte[] token) throws GeneralSecurityException {
        byte[] digestInfo = new byte[SHA1_DIGEST_INFO.length + token.length];
        System.arraycopy(SHA1_DIGEST_INFO, 0, digestInfo, 0, SHA1_DIGEST_INFO.length);
        System.arraycopy(token, 0, digestInfo, SHA1_DIGEST_INFO.length, token.length);
        Signature s = Signature.getInstance("NONEwithRSA");
        s.initSign(privateKey);
        s.update(digestInfo);
        return s.sign();
    }

    /** "base64(RSAPublicKey struct) name\0", what AUTH(RSAPUBLICKEY) carries and adb_keys stores. */
    byte[] adbPublicKey(String name) {
        String line = Base64.getEncoder().encodeToString(encodePublicKey(publicKey)) + " " + name;
        return AdbProtocol.cstring(line);
    }

    /**
     * android_pubkey_encode: uint32 modulus_size_words, uint32 n0inv, uint8 modulus[256] (LE),
     * uint8 rr[256] (LE, R^2 mod N with R = 2^2048), uint32 exponent; all little-endian.
     */
    static byte[] encodePublicKey(RSAPublicKey key) {
        BigInteger n = key.getModulus();
        if (n.bitLength() > KEY_BITS) throw new IllegalArgumentException("modulus too large");
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = n.mod(r32).modInverse(r32).negate().mod(r32);
        BigInteger rr = BigInteger.ONE.shiftLeft(KEY_BITS * 2).mod(n);
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + KEY_BITS / 8 * 2 + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(MODULUS_WORDS);
        b.putInt(n0inv.intValue());
        b.put(littleEndian(n, KEY_BITS / 8));
        b.put(littleEndian(rr, KEY_BITS / 8));
        b.putInt(key.getPublicExponent().intValue());
        return b.array();
    }

    static byte[] littleEndian(BigInteger v, int size) {
        byte[] be = v.toByteArray(); // big-endian, may carry a leading 0 sign byte
        byte[] le = new byte[size];
        for (int i = 0; i < size && i < be.length; i++) {
            le[i] = be[be.length - 1 - i];
        }
        return le;
    }

    /** Short fingerprint for logs (first 8 bytes of the encoded key, hex). */
    String fingerprint() {
        byte[] enc = encodePublicKey(publicKey);
        StringBuilder sb = new StringBuilder();
        for (int i = 8; i < 16; i++) sb.append(String.format("%02x", enc[i]));
        return sb.toString();
    }
}
