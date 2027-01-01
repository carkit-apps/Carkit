package dev.ex5.carkit.aaunlock;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

/**
 * 0.6.6: Carkit's ADB key (the adb_keys format adbd reads) and its ADB client, against a pretend adbd in this JVM that
 * speaks the protocol as AOSP's adbd does (with no key wanted, with Carkit's key in its adb_keys, with another key).
 */
public class AdbLocalTest {

    // ------------------------------------------------------------------ the key

    @Test public void publicKeyLine_hasAdbdsLayout() throws Exception {
        AdbKey k = AdbKey.generate();
        String line = k.publicKeyLine();
        assertTrue(line.endsWith(" carkit@ex5"));
        byte[] raw = Base64.getDecoder().decode(line.split(" ")[0]);
        assertEquals(524, raw.length);
        ByteBuffer b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(64, b.getInt());
        long n0inv = b.getInt() & 0xffffffffL;
        byte[] nLe = new byte[256], rrLe = new byte[256];
        b.get(nLe);
        b.get(rrLe);
        int e = b.getInt();
        BigInteger n = fromLe(nLe), rr = fromLe(rrLe);
        assertEquals(k.publicKey().getModulus(), n);
        assertEquals(65537, e);
        // n0inv = -1 / n[0] mod 2^32
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        assertEquals(r32.subtract(BigInteger.ONE), BigInteger.valueOf(n0inv).multiply(n.mod(r32)).mod(r32));
        assertEquals(BigInteger.ONE.shiftLeft(4096).mod(n), rr);
        assertEquals(k.publicKey().getModulus(), AdbKey.parsePublicKeyLine(line).getModulus());
        assertEquals(47, k.fingerprint().length());
    }

    @Test public void signature_isWhatAdbdChecks() throws Exception {
        AdbKey k = AdbKey.generate();
        byte[] token = new byte[20];
        for (int i = 0; i < 20; i++) token[i] = (byte) (i * 13 + 7);
        byte[] sig = k.sign(token);
        assertEquals(256, sig.length);
        // adbd: RSA_verify(NID_sha1, token, 20, sig) = PKCS#1 v1.5 with SHA-1's DigestInfo around the 20 bytes
        assertTrue(verifies(AdbKey.parsePublicKeyLine(k.publicKeyLine()), token, sig));
        token[0] ^= 1;
        assertFalse(verifies(k.publicKey(), token, sig));
        // the raw block: 00 01 ff.. 00 DigestInfo token
        BigInteger m = new BigInteger(1, sig).modPow(k.publicKey().getPublicExponent(), k.publicKey().getModulus());
        byte[] block = toFixed(m, 256);
        assertEquals(0, block[0]);
        assertEquals(1, block[1]);
        assertEquals(0, block[256 - 35 - 1]);
    }

    @Test public void keyIsKeptInItsFolder() throws Exception {
        java.io.File dir = java.nio.file.Files.createTempDirectory("carkit-key").toFile();
        AdbKey a = AdbKey.loadOrCreate(dir);
        AdbKey b = AdbKey.loadOrCreate(dir);
        assertEquals(a.publicKeyLine(), b.publicKeyLine());
        assertEquals(a.publicKeyLine(), AdbKey.loadIfThere(dir).publicKeyLine());
        assertEquals(null, AdbKey.loadIfThere(new java.io.File(dir, "none")));
    }

    static boolean verifies(RSAPublicKey key, byte[] token, byte[] sig) throws Exception {
        Signature v = Signature.getInstance("NONEwithRSA");
        v.initVerify(key);
        byte[] in = new byte[AdbKey.SHA1_DIGEST_INFO.length + 20];
        System.arraycopy(AdbKey.SHA1_DIGEST_INFO, 0, in, 0, AdbKey.SHA1_DIGEST_INFO.length);
        System.arraycopy(token, 0, in, AdbKey.SHA1_DIGEST_INFO.length, 20);
        v.update(in);
        return v.verify(sig);
    }

    static BigInteger fromLe(byte[] le) {
        byte[] be = new byte[le.length];
        for (int i = 0; i < le.length; i++) be[i] = le[le.length - 1 - i];
        return new BigInteger(1, be);
    }

    static byte[] toFixed(BigInteger v, int len) {
        byte[] b = v.toByteArray(), out = new byte[len];
        int copy = Math.min(len, b.length);
        System.arraycopy(b, b.length - copy, out, len - copy, copy);
        return out;
    }

    // ------------------------------------------------------------------ a pretend adbd

    static final class FakeAdbd implements AutoCloseable {
        final ServerSocket server = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress());
        final List<String> seen = Collections.synchronizedList(new ArrayList<>());
        final Thread thread;
        volatile Throwable failure;
        volatile boolean sawPublicKey;

        /** keys: the adb_keys lines it accepts; null = wants no key. output: what each "shell:" command writes. */
        FakeAdbd(List<String> keys, String output) throws IOException {
            thread = new Thread(() -> {
                try (Socket s = server.accept()) { serve(s, keys, output); } catch (Throwable t) { failure = t; }
            });
            thread.start();
        }

        int port() { return server.getLocalPort(); }

        void serve(Socket s, List<String> keys, String output) throws Exception {
            DataInputStream in = new DataInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            int[] m = read(in, null);
            assertEquals(AdbLocal.CNXN, m[0]);
            if (keys != null) {
                byte[] token = new byte[20];
                new java.security.SecureRandom().nextBytes(token);
                boolean ok = false;
                for (int round = 0; round < 3 && !ok; round++) {
                    write(out, AdbLocal.AUTH, AdbLocal.AUTH_TOKEN, 0, token);
                    byte[][] data = new byte[1][];
                    m = read(in, data);
                    if (m[0] != AdbLocal.AUTH) return;
                    if (m[1] == 3) { sawPublicKey = true; return; }
                    for (String k : keys) if (verifies(AdbKey.parsePublicKeyLine(k), token, data[0])) ok = true;
                }
                if (!ok) return;
            }
            write(out, AdbLocal.CNXN, AdbLocal.VERSION, AdbLocal.MAX_DATA, "device::ro.product.name=fake;\0".getBytes(StandardCharsets.UTF_8));
            int remoteId = 100;
            while (true) {
                byte[][] data = new byte[1][];
                try { m = read(in, data); } catch (java.io.EOFException e) { return; }
                if (m[0] == AdbLocal.OPEN) {
                    String cmd = new String(data[0], StandardCharsets.UTF_8).replace("\0", "");
                    seen.add(cmd);
                    int local = m[1], mine = remoteId++;
                    write(out, AdbLocal.OKAY, mine, local, new byte[0]);
                    String o = output.replace("{cmd}", cmd);
                    byte[] ob = o.getBytes(StandardCharsets.UTF_8);
                    int half = ob.length / 2;
                    write(out, AdbLocal.WRTE, mine, local, java.util.Arrays.copyOfRange(ob, 0, half));
                    int[] ack = read(in, null);
                    assertEquals(AdbLocal.OKAY, ack[0]);
                    write(out, AdbLocal.WRTE, mine, local, java.util.Arrays.copyOfRange(ob, half, ob.length));
                    ack = read(in, null);
                    assertEquals(AdbLocal.OKAY, ack[0]);
                    write(out, AdbLocal.CLSE, mine, local, new byte[0]);
                    int[] c = read(in, null);
                    assertEquals(AdbLocal.CLSE, c[0]);
                }
            }
        }

        static int[] read(InputStream in, byte[][] dataOut) throws IOException {
            byte[] h = new byte[24];
            new DataInputStream(in).readFully(h);
            ByteBuffer b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
            int cmd = b.getInt(), a0 = b.getInt(), a1 = b.getInt(), len = b.getInt(), sum = b.getInt(), magic = b.getInt();
            assertEquals(cmd ^ 0xffffffff, magic);
            byte[] d = new byte[len];
            new DataInputStream(in).readFully(d);
            assertEquals(AdbLocal.checksum(d), sum);
            if (dataOut != null) dataOut[0] = d;
            return new int[] { cmd, a0, a1 };
        }

        static void write(OutputStream out, int cmd, int a0, int a1, byte[] d) throws IOException {
            ByteBuffer b = ByteBuffer.allocate(24 + d.length).order(ByteOrder.LITTLE_ENDIAN);
            b.putInt(cmd).putInt(a0).putInt(a1).putInt(d.length).putInt(AdbLocal.checksum(d)).putInt(cmd ^ 0xffffffff).put(d);
            out.write(b.array());
            out.flush();
        }

        @Override public void close() throws Exception {
            server.close();
            thread.join(5000);
        }
    }

    @Test public void noKeyWanted_shellRuns() throws Exception {
        try (FakeAdbd d = new FakeAdbd(null, "aa-unlock: ran {cmd}\naa-unlock: done x ok\n")) {
            try (AdbLocal a = AdbLocal.connect("127.0.0.1", d.port(), null, 5000)) {
                assertTrue(a.banner().startsWith("device::"));
                assertFalse(a.authUsed());
                assertEquals("aa-unlock: ran shell:id\naa-unlock: done x ok\n", a.shell("id", 5000));
                assertEquals("aa-unlock: ran shell:echo two\naa-unlock: done x ok\n", a.shell("echo two", 5000));
            }
            d.thread.join(5000);
            if (d.failure != null) throw new AssertionError(d.failure);
            assertEquals(2, d.seen.size());
        }
    }

    @Test public void authorisedKey_isAccepted() throws Exception {
        AdbKey k = AdbKey.generate();
        AdbKey other = AdbKey.generate();
        try (FakeAdbd d = new FakeAdbd(List.of(other.publicKeyLine(), k.publicKeyLine()), "ok {cmd}")) {
            try (AdbLocal a = AdbLocal.connect("127.0.0.1", d.port(), k, 5000)) {
                assertTrue(a.authUsed());
                assertEquals("ok shell:/system/xbin/su 0 sh /x apply", a.shell("/system/xbin/su 0 sh /x apply", 5000));
            }
            d.thread.join(5000);
            if (d.failure != null) throw new AssertionError(d.failure);
            assertFalse(d.sawPublicKey);
        }
    }

    @Test public void unknownKey_isRefused_andNeverOffered() throws Exception {
        AdbKey k = AdbKey.generate();
        AdbKey other = AdbKey.generate();
        try (FakeAdbd d = new FakeAdbd(List.of(other.publicKeyLine()), "x")) {
            try (AdbLocal a = AdbLocal.connect("127.0.0.1", d.port(), k, 5000)) {
                fail("connected with a key adbd does not know");
            } catch (AdbLocal.AuthRefused expected) {
                assertTrue(expected.getMessage().contains("adb_keys"));
            }
            d.thread.join(5000);
            assertFalse("never sends its public key (which would ask on the car's screen)", d.sawPublicKey);
        }
    }

    @Test public void keyWanted_noKey_isRefused() throws Exception {
        try (FakeAdbd d = new FakeAdbd(List.of(AdbKey.generate().publicKeyLine()), "x")) {
            try (AdbLocal a = AdbLocal.connect("127.0.0.1", d.port(), null, 5000)) {
                fail("connected without a key");
            } catch (AdbLocal.AuthRefused expected) { /* ok */ }
        }
    }

    @Test public void nothingListening_isAnError() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) { port = s.getLocalPort(); }
        try {
            AdbLocal.connect("127.0.0.1", port, null, 1000).close();
            fail("connected to nothing");
        } catch (IOException expected) { /* ok */ }
    }

    @Test public void checksumAndNames() {
        assertEquals(0, AdbLocal.checksum(new byte[0]));
        assertEquals(255 + 1, AdbLocal.checksum(new byte[] { (byte) 0xff, 1 }));
        assertEquals("CNXN", AdbLocal.name(AdbLocal.CNXN));
        assertEquals("AUTH", AdbLocal.name(AdbLocal.AUTH));
        assertEquals("OPEN", AdbLocal.name(AdbLocal.OPEN));
        assertEquals("OKAY", AdbLocal.name(AdbLocal.OKAY));
        assertEquals("CLSE", AdbLocal.name(AdbLocal.CLSE));
        assertEquals("WRTE", AdbLocal.name(AdbLocal.WRTE));
        assertArrayEquals(new byte[] { 0x30, 0x21 }, java.util.Arrays.copyOf(AdbKey.SHA1_DIGEST_INFO, 2));
    }
}
