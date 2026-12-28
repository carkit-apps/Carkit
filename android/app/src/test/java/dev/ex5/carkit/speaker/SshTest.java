package dev.ex5.carkit.speaker;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

import org.junit.AfterClass;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The hand-written SSH client: its pieces against published test vectors, and the whole of it against the pretend
 * cluster (tests\fake_cluster.py, an SSH server written separately in Python with the "cryptography" package, which
 * the real OpenSSH client of Git for Windows also logs into). The live part is skipped where Python 3
 * with "cryptography" is not there.
 */
public class SshTest {
    static byte[] hex(String h) {
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    static String hexOf(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02x", x)); return s.toString(); }

    // ---------------------------------------------------------------- pieces

    @Test public void x25519_rfc7748_vectors() throws Exception {
        assertEquals("c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552",
                hexOf(Ssh.X25519.compute(hex("a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4"), hex("e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c"))));
        assertEquals("95cbde9476e8907d7aade45cb4b873f88b595a68799fa152e6f8f7647aac7957",     // (also what the cryptography package gives)
                hexOf(Ssh.X25519.compute(hex("4b66e9d4d1b4673c5ad22691957d6af5c11b6421e0ea01d42ca4169e7918ba0d"), hex("e5210f12786811d3f4b7959d0538ae2c31dbe7106fc03c3efc4cd549c715a493"))));
        byte[] alice = hex("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a");
        byte[] bob = hex("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb");
        assertEquals("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a", hexOf(Ssh.X25519.publicKey(alice)));
        assertEquals("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f", hexOf(Ssh.X25519.publicKey(bob)));
        String shared = "4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742";
        assertEquals(shared, hexOf(Ssh.X25519.compute(alice, Ssh.X25519.publicKey(bob))));
        assertEquals(shared, hexOf(Ssh.X25519.compute(bob, Ssh.X25519.publicKey(alice))));
    }

    @Test(expected = IOException.class) public void x25519_refuses_a_zero_result() throws Exception {
        Ssh.X25519.compute(hex("a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4"), new byte[32]);
    }

    @Test public void group14_is_rfc3526() {
        BigInteger p = Ssh.Group14.P;
        assertEquals(2048, p.bitLength());
        assertTrue(p.isProbablePrime(40));
        assertTrue(p.subtract(BigInteger.ONE).shiftRight(1).isProbablePrime(20));
    }

    @Test public void aes_ctr_matches_the_jdk() throws Exception {
        Random rnd = new Random(7);
        for (int keyLen : new int[] { 16, 24, 32 }) {
            byte[] key = new byte[keyLen], iv = new byte[16], data = new byte[5000];
            rnd.nextBytes(key); rnd.nextBytes(iv); rnd.nextBytes(data);
            iv[15] = (byte) 0xFE; iv[14] = (byte) 0xFF;    // the counter carries over bytes
            Cipher jdk = Cipher.getInstance("AES/CTR/NoPadding");
            jdk.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            byte[] want = jdk.doFinal(data);
            Ssh.Ctr mine = new Ssh.Ctr(key, iv);
            ByteArrayOutputStream got = new ByteArrayOutputStream();
            int at = 0;
            for (int n : new int[] { 16, 48, 7, 1000, 9, 3920 }) { got.write(mine.apply(java.util.Arrays.copyOfRange(data, at, at + n))); at += n; }
            assertArrayEquals(want, got.toByteArray());
        }
    }

    @Test public void packets_round_trip_plain_and_encrypted() throws Exception {
        PipedInputStream in = new PipedInputStream(1 << 20);
        PipedOutputStream out = new PipedOutputStream(in);
        Ssh.Transport a = new Ssh.Transport(new java.io.ByteArrayInputStream(new byte[0]), out);
        Ssh.Transport b = new Ssh.Transport(in, new ByteArrayOutputStream());
        a.write(new byte[] { 20, 1, 2, 3 });
        assertArrayEquals(new byte[] { 20, 1, 2, 3 }, b.read().all());
        byte[] key = new byte[32], iv = new byte[16], mk = new byte[32];
        new SecureRandom().nextBytes(key); new SecureRandom().nextBytes(iv); new SecureRandom().nextBytes(mk);
        for (String mac : new String[] { "hmac-sha2-256", "hmac-sha1", "hmac-sha2-512" }) {
            a.setOut(new Ssh.Ctr(key, iv), Ssh.Kex.mac(mac, java.util.Arrays.copyOf(mk, Ssh.Kex.macLen(mac))));
            b.setIn(new Ssh.Ctr(key, iv), Ssh.Kex.mac(mac, java.util.Arrays.copyOf(mk, Ssh.Kex.macLen(mac))));
            for (int n : new int[] { 1, 11, 12, 15, 16, 17, 100, 3845, 32768 }) {
                byte[] p = new byte[n];
                new Random(n).nextBytes(p);
                p[0] = 94;
                a.write(p);
                assertArrayEquals(mac + " " + n, p, b.read().all());
            }
        }
        assertEquals(a.seqOut, b.seqIn);
    }

    @Test public void a_bad_mac_is_refused() throws Exception {
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        Ssh.Transport a = new Ssh.Transport(new java.io.ByteArrayInputStream(new byte[0]), wire);
        byte[] key = new byte[16], iv = new byte[16], mk = new byte[32];
        a.setOut(new Ssh.Ctr(key, iv), Ssh.Kex.mac("hmac-sha2-256", mk));
        a.write(new byte[] { 94, 1, 2, 3, 4 });
        byte[] w = wire.toByteArray();
        w[w.length - 1] ^= 1;
        Ssh.Transport b = new Ssh.Transport(new java.io.ByteArrayInputStream(w), new ByteArrayOutputStream());
        b.setIn(new Ssh.Ctr(key, iv), Ssh.Kex.mac("hmac-sha2-256", mk));
        try { b.read(); fail(); } catch (IOException e) { assertTrue(e.getMessage().contains("bad MAC")); }
    }

    @Test public void algorithms_are_picked_in_our_order() throws Exception {
        assertEquals("ecdh-sha2-nistp256", Ssh.Kex.pick(Ssh.KEX, "diffie-hellman-group14-sha1,ecdh-sha2-nistp256,kex-strict-s-v00@openssh.com", "kex"));
        assertEquals("curve25519-sha256", Ssh.Kex.pick(Ssh.KEX, "sntrup761x25519-sha512@openssh.com,curve25519-sha256,ecdh-sha2-nistp256", "kex"));
        assertEquals("aes128-ctr", Ssh.Kex.pick(Ssh.CIPHERS, "chacha20-poly1305@openssh.com,aes256-ctr,aes128-ctr", "cipher"));
        try { Ssh.Kex.pick(Ssh.CIPHERS, "chacha20-poly1305@openssh.com,aes128-gcm@openssh.com", "cipher"); fail(); }
        catch (IOException e) { assertTrue(e.getMessage().contains("no cipher in common")); }
        assertEquals(64, Ssh.Kex.derive("SHA-256", new byte[] { 1 }, new byte[32], 'C', 64).length);
    }

    @Test public void nobody_listening_and_not_ssh_are_told_apart() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) { port = s.getLocalPort(); }
        try { Ssh.connect("127.0.0.1", port, "root", "", 2000, "test", null); fail(); }
        catch (IOException e) { assertTrue(e.toString(), e.toString().contains("Connect") || e.toString().contains("refused")); }
        try (ServerSocket s = new ServerSocket(0)) {
            Thread t = new Thread(() -> { try (Socket c = s.accept()) { c.getOutputStream().write("HTTP/1.1 400 Bad\r\n\r\n".getBytes()); c.getOutputStream().flush(); Thread.sleep(300); } catch (Exception ignored) { } });
            t.start();
            try { Ssh.connect("127.0.0.1", s.getLocalPort(), "root", "", 2000, "test", null); fail(); }
            catch (IOException e) { assertTrue(e.getMessage(), e.getMessage().contains("not an SSH server") || e.getMessage().contains("closed")); }
            t.join();
        }
    }

    // ---------------------------------------------------------------- against the pretend cluster

    static final List<Process> started = new ArrayList<>();

    @AfterClass public static void stopAll() {
        for (Process p : started) p.destroyForcibly();
    }

    static File fake() {
        File f = new File(System.getProperty("user.dir"), "../../tests/fake_cluster.py");
        return f.isFile() ? f : new File(System.getProperty("user.dir"), "../tests/fake_cluster.py");
    }

    static boolean havePython() {
        try {
            Process p = new ProcessBuilder("py", "-3", "-c", "import cryptography").redirectErrorStream(true).start();
            return p.waitFor() == 0 && fake().isFile();
        } catch (Exception e) { return false; }
    }

    /** Starts a pretend cluster; returns its SSH port (control = port + 1). */
    static int cluster(String auth, String kex) throws Exception {
        int port;
        while (true) {
            try (ServerSocket a = new ServerSocket(0)) { port = a.getLocalPort(); }
            try (ServerSocket b = new ServerSocket(port + 1)) { break; } catch (IOException ignored) { }
        }
        List<String> cmd = new ArrayList<>(java.util.Arrays.asList("py", "-3", "-I", fake().getCanonicalPath(), "--port", "" + port, "--control", "" + (port + 1), "--auth", auth));
        if (kex != null) { cmd.add("--kex"); cmd.add(kex); }
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(File.createTempFile("fake-cluster", ".log")).start();
        started.add(p);
        long end = System.currentTimeMillis() + 15000;
        while (System.currentTimeMillis() < end) {
            try { state(port); return port; } catch (IOException e) { Thread.sleep(200); }
        }
        throw new IOException("the pretend cluster did not start");
    }

    static String state(int port) throws IOException { return http("GET", port, "/state"); }

    static String http(String method, int port, String path) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + (port + 1) + path).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(1000);
        c.setReadTimeout(5000);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[4096]; int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static Ssh login(int port, String password) throws IOException {
        return Ssh.connect("127.0.0.1", port, "root", password, 5000, "CarkitTest", null);
    }

    @Test public void every_key_exchange_and_mac_works_with_the_pretend_cluster() throws Exception {
        assumeTrue(havePython());
        for (String kex : new String[] { "curve25519-sha256", "ecdh-sha2-nistp256", "diffie-hellman-group14-sha256", "diffie-hellman-group14-sha1" }) {
            int port = cluster("password", kex);
            try (Ssh s = login(port, "")) {
                assertTrue(s.agreed, s.agreed.startsWith(kex + " aes128-ctr hmac-sha2-256, host key ssh-ed25519 SHA256:"));
                assertEquals("password", s.authMethod);
                assertEquals("SSH-2.0-CarkitFakeCluster_1.0", s.serverVersion);
                Ssh.Result r = s.run("# carkit-ls:alive\n", null, 5000);
                assertEquals(Integer.valueOf(3), r.exit);
                assertEquals("inactive", ClusterScript.aliveState(r.out));      // (0.8.2: then the sound card's state)
            }
            http("POST", port, "/quit");
        }
    }

    @Test public void keyboard_interactive_and_none_logins() throws Exception {
        assumeTrue(havePython());
        int k = cluster("kbdint", null);
        try (Ssh s = login(k, "")) { assertEquals("keyboard-interactive", s.authMethod); }
        try { login(k, "wrong").close(); fail(); } catch (IOException e) { assertTrue(e.getMessage(), e.getMessage().contains("login as root refused")); }
        http("POST", k, "/quit");
        int n = cluster("none", null);
        try (Ssh s = login(n, "")) { assertEquals("none", s.authMethod); }
        http("POST", n, "/quit");
        int p = cluster("password", null);
        try { login(p, "secret").close(); fail(); } catch (IOException e) { assertTrue(e.getMessage(), e.getMessage().contains("refused")); }
        http("POST", p, "/quit");
    }

    @Test public void a_whole_talk_on_one_connection() throws Exception {
        assumeTrue(havePython());
        int port = cluster("password", null);
        ClusterScript cs = new ClusterScript();
        ClusterScript.Options o = new ClusterScript.Options();
        try (Ssh s = login(port, "")) {
            Ssh.Result probe = s.run(cs.probe(), null, 5000);
            assertTrue(probe.toString(), probe.ok() && ClusterScript.probeMissing(ClusterScript.pairs(probe.out)).isEmpty());
            Ssh.Result start = s.run(cs.start(o), null, 10000);
            assertTrue(start.toString(), start.ok() && start.out.endsWith("started\n"));
            assertTrue(state(port).contains("\"avas\": \"inactive\""));
            Ssh.Channel stream = s.exec(cs.stream(o), 5000);
            byte[] block = new byte[3840];      // 10 ms of 48 kHz stereo
            long t0 = System.currentTimeMillis();
            for (int i = 0; i < 600; i++) {      // 2.3 MB: several times the pretend cluster's 256 KB window
                stream.write(block, 0, block.length);
                if (i % 100 == 0) assertEquals("active", ClusterScript.aliveState(s.run(cs.alive(), null, 3000).out));
            }
            long took = System.currentTimeMillis() - t0;
            Thread.sleep(300);
            String st = state(port);
            assertTrue(st, st.contains("\"streamBytes\": " + 600 * 3840));
            assertTrue(st, st.contains("\"streamActive\": true"));
            assertTrue("sent faster than real time: " + took + " ms", took < 6000);
            Ssh.Result stop = s.run(cs.stop(), null, 10000);
            assertTrue(stop.toString(), stop.out.contains("owed=1") && stop.out.contains("avasAfter=active"));
            assertTrue(stream.waitClosed(3000) != null);
            assertTrue(state(port).contains("\"avas\": \"active\""));
        }
        http("POST", port, "/quit");
    }

    @Test public void a_dropped_connection_is_noticed_and_the_guard_gives_avas_back() throws Exception {
        assumeTrue(havePython());
        int port = cluster("password", null);
        ClusterScript cs = new ClusterScript();
        ClusterScript.Options o = new ClusterScript.Options();
        o.staleSec = 2;
        Ssh s = login(port, "");
        assertTrue(s.run(cs.start(o), null, 10000).ok());
        Ssh.Channel stream = s.exec(cs.stream(o), 5000);
        stream.write(new byte[3840], 0, 3840);
        http("POST", port, "/drop");
        long end = System.currentTimeMillis() + 3000;
        while (s.isOpen() && System.currentTimeMillis() < end) Thread.sleep(50);
        assertFalse("the client sees the connection go", s.isOpen());
        try { s.run(cs.alive(), null, 2000); fail(); } catch (IOException e) { assertTrue(e.getMessage().contains("connection closed")); }
        try { stream.write(new byte[10], 0, 10); fail(); } catch (IOException expected) { }
        end = System.currentTimeMillis() + 6000;
        String st = state(port);
        while (!st.contains("\"avas\": \"active\"") && System.currentTimeMillis() < end) { Thread.sleep(200); st = state(port); }
        assertTrue(st, st.contains("\"avas\": \"active\"") && st.contains("guard ended: the stream ended"));
        http("POST", port, "/quit");
    }

    @Test public void a_silent_cluster_times_out() throws Exception {
        assumeTrue(havePython());
        int port = cluster("password", null);
        try (Ssh s = login(port, "")) {
            http("POST", port, "/mode?mute=1");
            long t0 = System.currentTimeMillis();
            Ssh.Result r = s.run("# carkit-ls:alive\n", null, 1500);
            assertNull("no exit within the time", r.exit);
            assertTrue(System.currentTimeMillis() - t0 < 3000);
        }
        http("POST", port, "/quit");
    }
}
