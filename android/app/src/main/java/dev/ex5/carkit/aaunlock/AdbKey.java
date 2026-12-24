package dev.ex5.carkit.aaunlock;

import java.io.ByteArrayOutputStream;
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
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAKeyGenParameterSpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;

/**
 * Carkit's own ADB key: an RSA 2048 key made on first use and kept in Carkit's private storage (files/aa-unlock/
 * adbkey, PKCS#8), never shown or sent anywhere; only its public half leaves the app, in the form adbd keeps in
 * /data/misc/adb/adb_keys (tools\aa-unlock.ps1 authorize-carkit puts it there, once, from the laptop).
 *
 * It is only needed if the car's adbd asks for a key (ro.adb.secure=1). On the EX5 it does not (its userdebug build
 * has ro.adb.secure empty): the key is then never used.
 *
 * The adb formats (AOSP system/core/adb, libcrypto_utils android_pubkey.cpp):
 *   - a public key is base64 of a 524-byte little-endian structure: uint32 modulus size in words (64), uint32 n0inv
 *     (-1/n mod 2^32), the modulus (256 bytes, little-endian), rr = 2^4096 mod n (256 bytes, little-endian), uint32
 *     exponent; then a space and a comment;
 *   - the AUTH token (20 bytes) is signed as RSA_sign(NID_sha1, token): PKCS#1 v1.5 over the SHA-1 DigestInfo with the
 *     token taken as the digest.
 */
public final class AdbKey {
    static final byte[] SHA1_DIGEST_INFO = { 0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14 };
    private static final int WORDS = 64;
    public static final String COMMENT = "carkit@ex5";

    private final PrivateKey privateKey;
    private final RSAPublicKey publicKey;

    AdbKey(PrivateKey privateKey, RSAPublicKey publicKey) {
        this.privateKey = privateKey;
        this.publicKey = publicKey;
    }

    /** The key in dir (adbkey), made and saved there first if there is none. */
    public static AdbKey loadOrCreate(File dir) throws IOException, GeneralSecurityException {
        File f = new File(dir, "adbkey");
        if (f.isFile()) return fromPkcs8(Files.readAllBytes(f.toPath()));
        AdbKey k = generate();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot make " + dir);
        File tmp = new File(dir, "adbkey.new");
        try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(k.privateKey.getEncoded()); o.getFD().sync(); }
        if (!tmp.renameTo(f)) throw new IOException("cannot write " + f);
        return k;
    }

    /** The key in dir, or null when none was made yet (never makes one). */
    public static AdbKey loadIfThere(File dir) {
        File f = new File(dir, "adbkey");
        if (!f.isFile()) return null;
        try { return fromPkcs8(Files.readAllBytes(f.toPath())); } catch (IOException | GeneralSecurityException | RuntimeException e) { return null; }
    }

    public static AdbKey generate() throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(new RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4));
        KeyPair p = g.generateKeyPair();
        return new AdbKey(p.getPrivate(), (RSAPublicKey) p.getPublic());
    }

    static AdbKey fromPkcs8(byte[] der) throws GeneralSecurityException {
        KeyFactory kf = KeyFactory.getInstance("RSA");
        PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(der));
        // (Android's provider may hand back a key without its CRT parts: the exponent is then the one generate() uses)
        BigInteger n, e;
        if (priv instanceof RSAPrivateCrtKey) { n = ((RSAPrivateCrtKey) priv).getModulus(); e = ((RSAPrivateCrtKey) priv).getPublicExponent(); }
        else if (priv instanceof java.security.interfaces.RSAPrivateKey) { n = ((java.security.interfaces.RSAPrivateKey) priv).getModulus(); e = RSAKeyGenParameterSpec.F4; }
        else throw new GeneralSecurityException("not an RSA key");
        RSAPublicKey pub = (RSAPublicKey) kf.generatePublic(new RSAPublicKeySpec(n, e));
        return new AdbKey(priv, pub);
    }

    public RSAPublicKey publicKey() { return publicKey; }

    /** The answer to adbd's AUTH token: PKCS#1 v1.5 over SHA-1's DigestInfo with the token as the digest. */
    public byte[] sign(byte[] token) throws GeneralSecurityException {
        Signature s = Signature.getInstance("NONEwithRSA");
        s.initSign(privateKey);
        byte[] in = new byte[SHA1_DIGEST_INFO.length + token.length];
        System.arraycopy(SHA1_DIGEST_INFO, 0, in, 0, SHA1_DIGEST_INFO.length);
        System.arraycopy(token, 0, in, SHA1_DIGEST_INFO.length, token.length);
        s.update(in);
        return s.sign();
    }

    /** The 524-byte structure adbd reads from adb_keys. */
    public static byte[] androidPublicKey(RSAPublicKey key) {
        BigInteger n = key.getModulus();
        if (n.bitLength() != 2048) throw new IllegalArgumentException("adb keys are RSA 2048");
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        long n0inv = r32.subtract(n.mod(r32).modInverse(r32)).longValue();
        BigInteger rr = BigInteger.ONE.shiftLeft(4096).mod(n);
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + 256 + 256 + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(WORDS);
        b.putInt((int) n0inv);
        b.put(littleEndian(n, 256));
        b.put(littleEndian(rr, 256));
        b.putInt(key.getPublicExponent().intValue());
        return b.array();
    }

    /** The adb_keys line: base64 of the structure, a space, the comment (no owner name in it). */
    public String publicKeyLine() {
        return Base64.getEncoder().encodeToString(androidPublicKey(publicKey)) + " " + COMMENT;
    }

    /** The fingerprint adb shows for a key (MD5 of the structure, as "aa:bb:..."), for the log and the card. */
    public String fingerprint() {
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(androidPublicKey(publicKey));
            StringBuilder s = new StringBuilder();
            for (byte x : d) { if (s.length() > 0) s.append(':'); s.append(String.format("%02X", x & 0xff)); }
            return s.toString();
        } catch (GeneralSecurityException e) {
            return "?";
        }
    }

    /** Reads an adb_keys line back into a public key (for the tests, and to check what the laptop wrote). */
    public static RSAPublicKey parsePublicKeyLine(String line) throws GeneralSecurityException {
        String b64 = line.trim().split("\\s+")[0];
        ByteBuffer b = ByteBuffer.wrap(Base64.getDecoder().decode(b64)).order(ByteOrder.LITTLE_ENDIAN);
        if (b.remaining() != 524 || b.getInt() != WORDS) throw new GeneralSecurityException("not an adb RSA 2048 key");
        b.getInt();
        byte[] n = new byte[256];
        b.get(n);
        b.position(b.position() + 256);
        int e = b.getInt();
        return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(fromLittleEndian(n), BigInteger.valueOf(e & 0xffffffffL)));
    }

    static byte[] littleEndian(BigInteger v, int len) {
        byte[] be = v.toByteArray();
        byte[] out = new byte[len];
        for (int i = 0; i < len && i < be.length; i++) out[i] = be[be.length - 1 - i];
        return out;
    }

    static BigInteger fromLittleEndian(byte[] le) {
        ByteArrayOutputStream be = new ByteArrayOutputStream();
        be.write(0);
        for (int i = le.length - 1; i >= 0; i--) be.write(le[i]);
        return new BigInteger(be.toByteArray());
    }
}
