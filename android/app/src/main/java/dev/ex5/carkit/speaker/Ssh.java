package dev.ex5.carkit.speaker;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * A small SSH-2 client (RFC 4253, 4252, 4254), written by hand like Carkit's MQTT and protobuf code: only what the
 * Loudspeaker needs to reach the instrument cluster (root@198.18.44.2:22): one connection, "exec" channels, data in and out, exit status.
 *
 * Key exchange curve25519-sha256 (X25519 in plain Java: Android 11 has no X25519 in its crypto provider),
 * ecdh-sha2-nistp256, diffie-hellman-group14-sha256 and -sha1; aes128/192/256-ctr; hmac-sha2-256/512, hmac-sha1;
 * no compression. Authentication "none", then "password", then "keyboard-interactive", each with the password given.
 *
 * The server's host key is NOT checked, as Custom Profiles does not check it (StrictHostKeyChecking=no): its SHA-256
 * fingerprint is only reported, so that a change can be seen in the log. No re-keying: a server that asks for one is
 * disconnected (OpenSSH and Dropbear ask only after about 1 GB; a talk of 2 minutes is about 25 MB).
 */
public final class Ssh implements Closeable {
    public interface Log { void note(String text); }

    static final int DISCONNECT = 1, IGNORE = 2, UNIMPLEMENTED = 3, DEBUG = 4, SERVICE_REQUEST = 5, SERVICE_ACCEPT = 6, EXT_INFO = 7,
            KEXINIT = 20, NEWKEYS = 21, KEX_INIT = 30, KEX_REPLY = 31,
            USERAUTH_REQUEST = 50, USERAUTH_FAILURE = 51, USERAUTH_SUCCESS = 52, USERAUTH_BANNER = 53, USERAUTH_INFO_REQUEST = 60, USERAUTH_INFO_RESPONSE = 61,
            GLOBAL_REQUEST = 80, REQUEST_FAILURE = 82,
            CHANNEL_OPEN = 90, CHANNEL_OPEN_CONFIRMATION = 91, CHANNEL_OPEN_FAILURE = 92, CHANNEL_WINDOW_ADJUST = 93, CHANNEL_DATA = 94,
            CHANNEL_EXTENDED_DATA = 95, CHANNEL_EOF = 96, CHANNEL_CLOSE = 97, CHANNEL_REQUEST = 98, CHANNEL_SUCCESS = 99, CHANNEL_FAILURE = 100;

    public static final String KEX = "curve25519-sha256,curve25519-sha256@libssh.org,ecdh-sha2-nistp256,diffie-hellman-group14-sha256,diffie-hellman-group14-sha1";
    public static final String HOST_KEYS = "ssh-ed25519,ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,ecdsa-sha2-nistp521,rsa-sha2-512,rsa-sha2-256,ssh-rsa,ssh-dss";
    public static final String CIPHERS = "aes128-ctr,aes192-ctr,aes256-ctr";
    public static final String MACS = "hmac-sha2-256,hmac-sha2-512,hmac-sha1";

    private static final int LOCAL_WINDOW = 1 << 20, MAX_PACKET = 32 * 1024, KEEP_OUTPUT = 64 * 1024;

    private final Socket socket;
    private final Transport t;
    private final Log log;
    private final Map<Integer, Channel> channels = new HashMap<>();
    private final Object lock = new Object();
    private int nextChannel;
    private volatile boolean closed;
    private volatile String closedWhy = "";
    private Thread reader;
    /** What was agreed, for the log: "curve25519-sha256 aes128-ctr hmac-sha2-256, host key ssh-ed25519 SHA256:...". */
    public final String agreed;
    public final String serverVersion;
    public final String hostKeyFingerprint;
    public final String authMethod;

    private Ssh(Socket socket, Transport t, Log log, String serverVersion, String agreed, String fingerprint, String authMethod) {
        this.socket = socket; this.t = t; this.log = log; this.serverVersion = serverVersion; this.agreed = agreed;
        this.hostKeyFingerprint = fingerprint; this.authMethod = authMethod;
    }

    /** Connects, exchanges keys and logs in. Throws with a readable reason (refused, timed out, no common algorithm, login refused). */
    public static Ssh connect(String host, int port, String user, String password, int timeoutMs, String clientName, Log log) throws IOException {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            s.setTcpNoDelay(true);
            s.setKeepAlive(true);
            s.setSoTimeout(timeoutMs);
            Transport t = new Transport(s.getInputStream(), s.getOutputStream());
            String mine = "SSH-2.0-" + clientName;
            t.out.write((mine + "\r\n").getBytes(StandardCharsets.US_ASCII));
            t.out.flush();
            String theirs = t.readVersion();
            Kex kex = Kex.run(t, mine, theirs);
            String method = authenticate(t, user, password == null ? "" : password, log);
            Ssh ssh = new Ssh(s, t, log, theirs, kex.agreed, kex.fingerprint, method);
            s.setSoTimeout(0);
            ssh.startReader();
            return ssh;
        } catch (IOException | RuntimeException e) {
            try { s.close(); } catch (IOException ignored) { }
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException(e.toString(), e);
        }
    }

    // ---------------------------------------------------------------- authentication

    private static String authenticate(Transport t, String user, String password, Log log) throws IOException {
        t.write(new Buf().b(SERVICE_REQUEST).s("ssh-userauth").bytes());
        In a = t.readSkipping();
        if (a.type != SERVICE_ACCEPT) throw new IOException("the server refused the login service (message " + a.type + ")");
        t.write(new Buf().b(USERAUTH_REQUEST).s(user).s("ssh-connection").s("none").bytes());
        String methods;
        In r = authAnswer(t, log);
        if (r.type == USERAUTH_SUCCESS) return "none";
        methods = r.utf8();
        if (contains(methods, "password")) {
            t.write(new Buf().b(USERAUTH_REQUEST).s(user).s("ssh-connection").s("password").bool(false).s(password).bytes());
            r = authAnswer(t, log);
            if (r.type == USERAUTH_SUCCESS) return "password";
            if (r.type == USERAUTH_FAILURE) methods = r.utf8();
            else throw new IOException("the server wants a new password (message " + r.type + ")");
        }
        if (contains(methods, "keyboard-interactive")) {
            t.write(new Buf().b(USERAUTH_REQUEST).s(user).s("ssh-connection").s("keyboard-interactive").s("").s("").bytes());
            for (int round = 0; round < 8; round++) {
                r = authAnswer(t, log);
                if (r.type == USERAUTH_SUCCESS) return "keyboard-interactive";
                if (r.type == USERAUTH_FAILURE) { methods = r.utf8(); break; }
                if (r.type != USERAUTH_INFO_REQUEST) throw new IOException("unexpected message " + r.type + " in keyboard-interactive");
                r.utf8(); r.utf8(); r.utf8();          // name, instruction, language
                int prompts = r.u32();
                Buf answer = new Buf().b(USERAUTH_INFO_RESPONSE).u32(prompts);
                for (int i = 0; i < prompts; i++) { r.utf8(); r.bool(); answer.s(password); }
                t.write(answer.bytes());
            }
        }
        throw new IOException("login as " + user + " refused (the server offers: " + methods + ")");
    }

    private static In authAnswer(Transport t, Log log) throws IOException {
        while (true) {
            In r = t.readSkipping();
            if (r.type == USERAUTH_BANNER) { if (log != null) log.note("server banner: " + r.utf8().trim()); continue; }
            if (r.type == USERAUTH_SUCCESS || r.type == USERAUTH_FAILURE || r.type == USERAUTH_INFO_REQUEST) return r;
            throw new IOException("unexpected message " + r.type + " during login");
        }
    }

    static boolean contains(String list, String name) {
        for (String n : list.split(",")) if (n.trim().equals(name)) return true;
        return false;
    }

    // ---------------------------------------------------------------- channels

    /** One "exec" channel: the command's input (write, eof), its output and error kept (up to 64 KB each), its exit. */
    public final class Channel {
        final int local;
        int remote;
        long remoteWindow;
        int remoteMaxPacket;
        Boolean opened, requestOk;
        String openError = "";
        boolean eofIn, eofSent, closeIn, closeSent;
        Integer exitStatus;
        String exitSignal;
        long consumed;
        final ByteArrayOutputStream out = new ByteArrayOutputStream(), err = new ByteArrayOutputStream();
        long outBytes, errBytes;

        Channel(int local) { this.local = local; }

        /** Writes to the command's input; waits while the server's window is full (until the channel or connection closes). */
        public void write(byte[] b, int off, int len) throws IOException {
            while (len > 0) {
                int n;
                synchronized (lock) {
                    while (!closed && !closeIn && !closeSent && remoteWindow <= 0) {
                        try { lock.wait(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("interrupted"); }
                    }
                    if (closed) throw new IOException("connection closed: " + closedWhy);
                    if (closeIn || eofSent || closeSent) throw new IOException("the command's input is closed");
                    n = (int) Math.min(len, Math.min(remoteWindow, remoteMaxPacket));
                    remoteWindow -= n;
                }
                byte[] chunk = Arrays.copyOfRange(b, off, off + n);
                t.write(new Buf().b(CHANNEL_DATA).u32(remote).s(chunk).bytes());
                off += n; len -= n;
            }
        }

        /** Room the server has given for input now (bytes). */
        public long window() { synchronized (lock) { return remoteWindow; } }

        public void eof() throws IOException {
            synchronized (lock) { if (eofSent || closeSent || closed) return; eofSent = true; }
            t.write(new Buf().b(CHANNEL_EOF).u32(remote).bytes());
        }

        public void close() {
            boolean send;
            synchronized (lock) { send = !closeSent && !closed && opened == Boolean.TRUE; closeSent = true; lock.notifyAll(); }
            if (send) { try { t.write(new Buf().b(CHANNEL_CLOSE).u32(remote).bytes()); } catch (IOException ignored) { } }
        }

        /** Waits until the server closed the channel (the command ended) or the time is up. The exit status, or null. */
        public Integer waitClosed(long ms) {
            long end = System.currentTimeMillis() + ms;
            synchronized (lock) {
                while (!closeIn && !closed) {
                    long left = end - System.currentTimeMillis();
                    if (left <= 0) break;
                    try { lock.wait(left); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                }
                return exitStatus;
            }
        }

        public boolean isClosed() { synchronized (lock) { return closeIn || closed; } }
        public Integer exitStatus() { synchronized (lock) { return exitStatus; } }
        public String exitSignal() { synchronized (lock) { return exitSignal; } }
        public String stdout() { synchronized (lock) { return new String(out.toByteArray(), StandardCharsets.UTF_8); } }
        public String stderr() { synchronized (lock) { return new String(err.toByteArray(), StandardCharsets.UTF_8); } }
    }

    /** Opens a session channel and starts the command in it. */
    public Channel exec(String command, long timeoutMs) throws IOException {
        Channel c;
        synchronized (lock) {
            if (closed) throw new IOException("connection closed: " + closedWhy);
            c = new Channel(nextChannel++);
            channels.put(c.local, c);
        }
        t.write(new Buf().b(CHANNEL_OPEN).s("session").u32(c.local).u32(LOCAL_WINDOW).u32(MAX_PACKET).bytes());
        long end = System.currentTimeMillis() + timeoutMs;
        synchronized (lock) {
            while (c.opened == null && !closed) waitUntil(end, "opening a channel");
            if (closed) throw new IOException("connection closed: " + closedWhy);
            if (!c.opened) throw new IOException("the server refused a channel: " + c.openError);
        }
        t.write(new Buf().b(CHANNEL_REQUEST).u32(c.remote).s("exec").bool(true).s(command).bytes());
        synchronized (lock) {
            while (c.requestOk == null && !closed && !c.closeIn) waitUntil(end, "starting the command");
            if (closed) throw new IOException("connection closed: " + closedWhy);
            if (c.requestOk == null || !c.requestOk) { c.close(); throw new IOException("the server refused to run the command"); }
        }
        return c;
    }

    private void waitUntil(long end, String what) throws IOException {
        long left = end - System.currentTimeMillis();
        if (left <= 0) throw new SocketTimeoutException("no answer from the server while " + what);
        try { lock.wait(left); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("interrupted"); }
    }

    /** The result of {@link #run}. */
    public static final class Result {
        public final Integer exit;
        public final String out, err;
        Result(Integer exit, String out, String err) { this.exit = exit; this.out = out; this.err = err; }
        public boolean ok() { return exit != null && exit == 0; }
        @Override public String toString() { return "exit " + exit + (out.isEmpty() ? "" : ", out: " + out.trim()) + (err.isEmpty() ? "" : ", err: " + err.trim()); }
    }

    /** Runs a command to its end (input given, may be null); exit null when it did not end within the time. */
    public Result run(String command, byte[] input, long timeoutMs) throws IOException {
        long end = System.currentTimeMillis() + timeoutMs;
        Channel c = exec(command, timeoutMs);
        try {
            if (input != null && input.length > 0) c.write(input, 0, input.length);
            c.eof();
            Integer exit = c.waitClosed(Math.max(1, end - System.currentTimeMillis()));
            if (!c.isClosed() && closed) throw new IOException("connection closed: " + closedWhy);
            return new Result(c.isClosed() ? exit : null, c.stdout(), c.stderr());
        } finally {
            c.close();
        }
    }

    public boolean isOpen() { return !closed; }
    public String closedWhy() { return closedWhy; }

    @Override public void close() { shut("closed by Carkit", true); }

    private void shut(String why, boolean polite) {
        synchronized (lock) {
            if (closed) return;
            closed = true;
            closedWhy = why;
            lock.notifyAll();
        }
        if (polite) {
            try { t.write(new Buf().b(DISCONNECT).u32(11).s("bye").s("").bytes()); } catch (IOException ignored) { }
        }
        try { socket.close(); } catch (IOException ignored) { }
    }

    private void startReader() {
        reader = new Thread(() -> {
            try {
                while (!closed) handle(t.read());
            } catch (IOException | RuntimeException e) {
                shut(closed ? closedWhy : (e instanceof EOFException ? "the server closed the connection" : e.toString()), false);
            }
        }, "carkit-ssh");
        reader.setDaemon(true);
        reader.start();
    }

    private void handle(In p) throws IOException {
        switch (p.type) {
            case IGNORE: case DEBUG: case UNIMPLEMENTED: case EXT_INFO: return;
            case DISCONNECT: { p.u32(); throw new IOException("the server disconnected: " + p.utf8()); }
            case KEXINIT: throw new IOException("the server asked for new keys (re-keying is not supported)");
            case GLOBAL_REQUEST: { p.utf8(); if (p.bool()) t.write(new Buf().b(REQUEST_FAILURE).bytes()); return; }
            case CHANNEL_OPEN: {          // the server opening a channel to us (forwarding): never wanted
                p.utf8(); int sender = p.u32();
                t.write(new Buf().b(CHANNEL_OPEN_FAILURE).u32(sender).u32(1).s("not wanted").s("").bytes());
                return;
            }
            default: break;
        }
        if (p.type < CHANNEL_OPEN_CONFIRMATION || p.type > CHANNEL_FAILURE) {
            t.write(new Buf().b(UNIMPLEMENTED).u32(t.seqIn - 1).bytes());
            return;
        }
        int local = p.u32();
        Channel c;
        synchronized (lock) { c = channels.get(local); }
        if (c == null) return;
        byte[] adjust = null;
        boolean sendClose = false, failReply = false;
        synchronized (lock) {
            switch (p.type) {
                case CHANNEL_OPEN_CONFIRMATION:
                    c.remote = p.u32(); c.remoteWindow = p.u32() & 0xFFFFFFFFL; c.remoteMaxPacket = Math.max(1024, Math.min(p.u32(), 32 * 1024)); c.opened = true;
                    break;
                case CHANNEL_OPEN_FAILURE:
                    p.u32(); c.openError = p.utf8(); c.opened = false; channels.remove(local);
                    break;
                case CHANNEL_WINDOW_ADJUST:
                    c.remoteWindow += p.u32() & 0xFFFFFFFFL;
                    break;
                case CHANNEL_DATA: case CHANNEL_EXTENDED_DATA: {
                    boolean error = p.type == CHANNEL_EXTENDED_DATA;
                    if (error) p.u32();
                    byte[] d = p.str();
                    ByteArrayOutputStream to = error ? c.err : c.out;
                    if (to.size() + d.length <= KEEP_OUTPUT) to.write(d, 0, d.length);
                    if (error) c.errBytes += d.length; else c.outBytes += d.length;
                    c.consumed += d.length;
                    if (c.consumed >= LOCAL_WINDOW / 2 && !c.closeSent) { adjust = new Buf().b(CHANNEL_WINDOW_ADJUST).u32(c.remote).u32((int) c.consumed).bytes(); c.consumed = 0; }
                    break;
                }
                case CHANNEL_EOF: c.eofIn = true; break;
                case CHANNEL_CLOSE:
                    c.closeIn = true; sendClose = !c.closeSent; c.closeSent = true; channels.remove(local);
                    break;
                case CHANNEL_REQUEST: {
                    String what = p.utf8();
                    boolean reply = p.bool();
                    if ("exit-status".equals(what)) c.exitStatus = p.u32();
                    else if ("exit-signal".equals(what)) { c.exitSignal = p.utf8(); if (c.exitStatus == null) c.exitStatus = 128; }
                    failReply = reply;
                    break;
                }
                case CHANNEL_SUCCESS: c.requestOk = true; break;
                case CHANNEL_FAILURE: c.requestOk = false; break;
                default: break;
            }
            lock.notifyAll();
        }
        if (adjust != null) t.write(adjust);
        if (failReply) t.write(new Buf().b(CHANNEL_FAILURE).u32(c.remote).bytes());
        if (sendClose) t.write(new Buf().b(CHANNEL_CLOSE).u32(c.remote).bytes());
    }

    // ---------------------------------------------------------------- the key exchange

    static final class Kex {
        String agreed, fingerprint;

        static Kex run(Transport t, String mine, String theirs) throws IOException {
            byte[] cookie = new byte[16];
            t.random.nextBytes(cookie);
            byte[] ic = new Buf().b(KEXINIT).raw(cookie).s(KEX).s(HOST_KEYS).s(CIPHERS).s(CIPHERS).s(MACS).s(MACS).s("none").s("none").s("").s("").bool(false).u32(0).bytes();
            t.write(ic);
            In si = t.readSkipping();
            if (si.type != KEXINIT) throw new IOException("expected the server's KEXINIT, got message " + si.type);
            byte[] is = si.all();
            si.raw(16);
            String sKex = si.utf8(), sHost = si.utf8(), sEncC = si.utf8(), sEncS = si.utf8(), sMacC = si.utf8(), sMacS = si.utf8(), sCompC = si.utf8(), sCompS = si.utf8();
            si.utf8(); si.utf8();
            boolean guessFollows = si.bool();
            String kex = pick(KEX, sKex, "key exchange"), host = pick(HOST_KEYS, sHost, "host key");
            String encC = pick(CIPHERS, sEncC, "cipher"), encS = pick(CIPHERS, sEncS, "cipher");
            String macC = pick(MACS, sMacC, "MAC"), macS = pick(MACS, sMacS, "MAC");
            pick("none", sCompC, "compression"); pick("none", sCompS, "compression");
            if (guessFollows && !(sKex.split(",")[0].equals(kex) && sHost.split(",")[0].equals(host))) t.readSkipping();   // a wrong guess is thrown away

            String hash = kex.endsWith("sha1") ? "SHA-1" : "SHA-256";
            Buf h = new Buf().s(mine).s(theirs).s(ic).s(is);
            byte[] hostKey;
            BigInteger k;
            try {
                if (kex.startsWith("curve25519")) {
                    byte[] priv = new byte[32];
                    t.random.nextBytes(priv);
                    byte[] pub = X25519.publicKey(priv);
                    t.write(new Buf().b(KEX_INIT).s(pub).bytes());
                    In r = expect(t, KEX_REPLY);
                    hostKey = r.str();
                    byte[] server = r.str();
                    if (server.length != 32) throw new IOException("bad X25519 key from the server");
                    byte[] shared = X25519.compute(priv, server);
                    k = new BigInteger(1, shared);
                    h.s(hostKey).s(pub).s(server);
                } else if (kex.equals("ecdh-sha2-nistp256")) {
                    KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
                    g.initialize(new ECGenParameterSpec("secp256r1"), t.random);
                    KeyPair kp = g.generateKeyPair();
                    ECPublicKey mineKey = (ECPublicKey) kp.getPublic();
                    byte[] q = encodePoint(mineKey.getW());
                    t.write(new Buf().b(KEX_INIT).s(q).bytes());
                    In r = expect(t, KEX_REPLY);
                    hostKey = r.str();
                    byte[] qs = r.str();
                    if (qs.length != 65 || qs[0] != 4) throw new IOException("bad ECDH point from the server");
                    ECPoint w = new ECPoint(new BigInteger(1, Arrays.copyOfRange(qs, 1, 33)), new BigInteger(1, Arrays.copyOfRange(qs, 33, 65)));
                    PublicKey theirsKey = KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(w, mineKey.getParams()));
                    KeyAgreement ka = KeyAgreement.getInstance("ECDH");
                    ka.init(kp.getPrivate());
                    ka.doPhase(theirsKey, true);
                    k = new BigInteger(1, ka.generateSecret());
                    h.s(hostKey).s(q).s(qs);
                } else {
                    BigInteger x = new BigInteger(512, t.random).setBit(511);
                    BigInteger e = Group14.G.modPow(x, Group14.P);
                    t.write(new Buf().b(KEX_INIT).mpint(e).bytes());
                    In r = expect(t, KEX_REPLY);
                    hostKey = r.str();
                    BigInteger f = r.mpint();
                    if (f.signum() <= 0 || f.compareTo(Group14.P.subtract(BigInteger.ONE)) >= 0) throw new IOException("bad DH value from the server");
                    k = f.modPow(x, Group14.P);
                    h.s(hostKey).mpint(e).mpint(f);
                }
            } catch (GeneralSecurityException e) {
                throw new IOException("key exchange " + kex + ": " + e, e);
            }
            h.mpint(k);
            byte[] H = digest(hash, h.bytes());
            // (the signature over H is read and not checked: see the class comment)
            In nk = t.readSkipping();
            if (nk.type != NEWKEYS) throw new IOException("expected NEWKEYS, got message " + nk.type);
            t.write(new Buf().b(NEWKEYS).bytes());
            byte[] kEnc = new Buf().mpint(k).bytes();
            int keyC = keyLen(encC), keyS = keyLen(encS);
            byte[] ivC = derive(hash, kEnc, H, 'A', 16), ivS = derive(hash, kEnc, H, 'B', 16);
            byte[] encKeyC = derive(hash, kEnc, H, 'C', keyC), encKeyS = derive(hash, kEnc, H, 'D', keyS);
            byte[] macKeyC = derive(hash, kEnc, H, 'E', macLen(macC)), macKeyS = derive(hash, kEnc, H, 'F', macLen(macS));
            try {
                t.setOut(new Ctr(encKeyC, ivC), mac(macC, macKeyC));
                t.setIn(new Ctr(encKeyS, ivS), mac(macS, macKeyS));
            } catch (GeneralSecurityException e) {
                throw new IOException("keys: " + e, e);
            }
            // NEWKEYS was read before the keys were made: the server's next packet is the first one under them.
            Kex out = new Kex();
            out.fingerprint = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest("SHA-256", hostKey));
            out.agreed = kex + " " + encC + " " + macC + ", host key " + host + " " + out.fingerprint;
            return out;
        }

        private static In expect(Transport t, int type) throws IOException {
            In r = t.readSkipping();
            if (r.type != type) throw new IOException("expected message " + type + " in the key exchange, got " + r.type);
            return r;
        }

        static String pick(String mine, String theirs, String what) throws IOException {
            for (String m : mine.split(",")) if (contains(theirs, m)) return m;
            throw new IOException("no " + what + " in common with the server (it offers: " + theirs + ")");
        }

        static int keyLen(String cipher) { return cipher.startsWith("aes256") ? 32 : cipher.startsWith("aes192") ? 24 : 16; }
        static int macLen(String mac) { return mac.equals("hmac-sha2-512") ? 64 : mac.equals("hmac-sha1") ? 20 : 32; }

        static Mac mac(String name, byte[] key) throws GeneralSecurityException {
            String alg = name.equals("hmac-sha2-512") ? "HmacSHA512" : name.equals("hmac-sha1") ? "HmacSHA1" : "HmacSHA256";
            Mac m = Mac.getInstance(alg);
            m.init(new SecretKeySpec(key, alg));
            return m;
        }

        /** RFC 4253 7.2: HASH(K || H || X || session_id), extended by HASH(K || H || K1 ...). The session id is H here (one exchange). */
        static byte[] derive(String hash, byte[] k, byte[] h, char x, int len) {
            byte[] out = digest(hash, concat(k, h, new byte[] { (byte) x }, h));
            while (out.length < len) out = concat(out, digest(hash, concat(k, h, out)));
            return Arrays.copyOf(out, len);
        }

        static byte[] encodePoint(ECPoint w) {
            byte[] out = new byte[65];
            out[0] = 4;
            fixed(w.getAffineX(), out, 1);
            fixed(w.getAffineY(), out, 33);
            return out;
        }

        private static void fixed(BigInteger v, byte[] out, int at) {
            byte[] b = v.toByteArray();
            int from = Math.max(0, b.length - 32);
            int n = b.length - from;
            System.arraycopy(b, from, out, at + 32 - n, n);
        }
    }

    static byte[] digest(String alg, byte[] data) {
        try { return MessageDigest.getInstance(alg).digest(data); } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int at = 0;
        for (byte[] p : parts) { System.arraycopy(p, 0, out, at, p.length); at += p.length; }
        return out;
    }

    /** RFC 3526's 2048-bit MODP group (group 14), generator 2. */
    static final class Group14 {
        static final BigInteger G = BigInteger.valueOf(2);
        static final BigInteger P = new BigInteger(
                "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74020BBEA63B139B22514A08798E3404DD"
                + "EF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED"
                + "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3DC2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F"
                + "83655D23DCA3AD961C62F356208552BB9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B"
                + "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF6955817183995497CEA956AE515D2261898FA0510"
                + "15728E5A8AACAA68FFFFFFFFFFFFFFFF", 16);
    }

    // ---------------------------------------------------------------- the packets

    /** AES in counter mode, built on AES/ECB (the same on every provider; one call per packet). */
    static final class Ctr {
        private final Cipher ecb;
        private final byte[] counter;
        private byte[] stream = new byte[0];
        private int used;

        Ctr(byte[] key, byte[] iv) throws GeneralSecurityException {
            ecb = Cipher.getInstance("AES/ECB/NoPadding");
            ecb.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
            counter = iv.clone();
        }

        byte[] apply(byte[] in) {
            byte[] out = new byte[in.length];
            for (int i = 0; i < in.length; i++) {
                if (used == stream.length) refill(in.length - i);
                out[i] = (byte) (in[i] ^ stream[used++]);
            }
            return out;
        }

        private void refill(int want) {
            int blocks = Math.max(1, (want + 15) / 16);
            byte[] counters = new byte[blocks * 16];
            for (int b = 0; b < blocks; b++) {
                System.arraycopy(counter, 0, counters, b * 16, 16);
                for (int i = 15; i >= 0; i--) if (++counter[i] != 0) break;
            }
            try { stream = ecb.doFinal(counters); } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
            used = 0;
        }
    }

    static final class Transport {
        final InputStream in;
        final OutputStream out;
        final SecureRandom random = new SecureRandom();
        int seqIn, seqOut;
        private Ctr encOut, encIn;
        private Mac macOut, macIn;
        private final Object writeLock = new Object();

        Transport(InputStream in, OutputStream out) { this.in = in; this.out = out; }

        void setOut(Ctr c, Mac m) { synchronized (writeLock) { encOut = c; macOut = m; } }
        void setIn(Ctr c, Mac m) { encIn = c; macIn = m; }

        String readVersion() throws IOException {
            for (int lines = 0; lines < 50; lines++) {
                StringBuilder b = new StringBuilder();
                while (true) {
                    int ch = in.read();
                    if (ch < 0) throw new EOFException("the server closed the connection before its greeting");
                    if (ch == '\n') break;
                    if (ch != '\r') b.append((char) ch);
                    if (b.length() > 255) throw new IOException("not an SSH server (a line without end)");
                }
                String line = b.toString();
                if (line.startsWith("SSH-")) {
                    if (!line.startsWith("SSH-2.0-") && !line.startsWith("SSH-1.99-")) throw new IOException("the server speaks " + line);
                    return line;
                }
            }
            throw new IOException("not an SSH server (no greeting)");
        }

        void write(byte[] payload) throws IOException {
            synchronized (writeLock) {
                int block = encOut != null ? 16 : 8;
                int pad = block - ((5 + payload.length) % block);
                if (pad < 4) pad += block;
                int len = 1 + payload.length + pad;
                byte[] pkt = new byte[4 + len];
                putInt(pkt, 0, len);
                pkt[4] = (byte) pad;
                System.arraycopy(payload, 0, pkt, 5, payload.length);
                byte[] padding = new byte[pad];
                random.nextBytes(padding);
                System.arraycopy(padding, 0, pkt, 5 + payload.length, pad);
                byte[] mac = null;
                if (macOut != null) {
                    byte[] seq = new byte[4];
                    putInt(seq, 0, seqOut);
                    macOut.update(seq);
                    macOut.update(pkt);
                    mac = macOut.doFinal();
                }
                if (encOut != null) pkt = encOut.apply(pkt);
                if (mac != null) pkt = concat(pkt, mac);
                out.write(pkt);
                out.flush();
                seqOut++;
            }
        }

        In read() throws IOException {
            int block = encIn != null ? 16 : 8;
            byte[] first = readFully(block);
            if (encIn != null) first = encIn.apply(first);
            int len = getInt(first, 0);
            if (len < 5 || len > 256 * 1024 || (encIn != null && (4 + len) % block != 0)) throw new IOException("bad packet from the server (length " + len + ")");
            int more = 4 + len - block;
            if (more < 0) throw new IOException("bad packet from the server (length " + len + ")");
            byte[] rest = readFully(more);
            if (encIn != null) rest = encIn.apply(rest);
            byte[] pkt = concat(first, rest);
            if (macIn != null) {
                byte[] got = readFully(macIn.getMacLength());
                byte[] seq = new byte[4];
                putInt(seq, 0, seqIn);
                macIn.update(seq);
                macIn.update(pkt);
                if (!MessageDigest.isEqual(got, macIn.doFinal())) throw new IOException("bad MAC from the server");
            }
            seqIn++;
            int pad = pkt[4] & 255;
            int n = len - 1 - pad;
            if (n < 1) throw new IOException("bad packet from the server (padding)");
            return new In(Arrays.copyOfRange(pkt, 5, 5 + n));
        }

        /** The next packet that is not IGNORE, DEBUG or EXT_INFO; DISCONNECT ends with its reason. */
        In readSkipping() throws IOException {
            while (true) {
                In p = read();
                if (p.type == IGNORE || p.type == DEBUG || p.type == EXT_INFO || p.type == UNIMPLEMENTED) continue;
                if (p.type == DISCONNECT) { p.u32(); throw new IOException("the server disconnected: " + p.utf8()); }
                return p;
            }
        }

        private byte[] readFully(int n) throws IOException {
            byte[] b = new byte[n];
            int at = 0;
            while (at < n) {
                int r = in.read(b, at, n - at);
                if (r < 0) throw new EOFException("the server closed the connection");
                at += r;
            }
            return b;
        }
    }

    static void putInt(byte[] b, int at, int v) { b[at] = (byte) (v >>> 24); b[at + 1] = (byte) (v >>> 16); b[at + 2] = (byte) (v >>> 8); b[at + 3] = (byte) v; }
    static int getInt(byte[] b, int at) { return ((b[at] & 255) << 24) | ((b[at + 1] & 255) << 16) | ((b[at + 2] & 255) << 8) | (b[at + 3] & 255); }

    /** A message being written. */
    static final class Buf {
        private final ByteArrayOutputStream o = new ByteArrayOutputStream();
        Buf b(int v) { o.write(v); return this; }
        Buf bool(boolean v) { o.write(v ? 1 : 0); return this; }
        Buf u32(int v) { byte[] x = new byte[4]; putInt(x, 0, v); o.write(x, 0, 4); return this; }
        Buf raw(byte[] v) { o.write(v, 0, v.length); return this; }
        Buf s(byte[] v) { u32(v.length); return raw(v); }
        Buf s(String v) { return s(v.getBytes(StandardCharsets.UTF_8)); }
        Buf mpint(BigInteger v) { return v.signum() == 0 ? u32(0) : s(v.toByteArray()); }
        byte[] bytes() { return o.toByteArray(); }
    }

    /** A message being read. */
    static final class In {
        final byte[] d;
        final int type;
        int at;
        In(byte[] d) { this.d = d; this.type = d[0] & 255; this.at = 1; }
        byte[] all() { return d; }
        private void need(int n) throws IOException { if (n < 0 || at + n > d.length) throw new IOException("short message " + type + " from the server"); }
        int u8() throws IOException { need(1); return d[at++] & 255; }
        boolean bool() throws IOException { return u8() != 0; }
        int u32() throws IOException { need(4); int v = getInt(d, at); at += 4; return v; }
        byte[] raw(int n) throws IOException { need(n); byte[] v = Arrays.copyOfRange(d, at, at + n); at += n; return v; }
        byte[] str() throws IOException { int n = u32(); return raw(n); }
        String utf8() throws IOException { return new String(str(), StandardCharsets.UTF_8); }
        BigInteger mpint() throws IOException { byte[] v = str(); return v.length == 0 ? BigInteger.ZERO : new BigInteger(v); }
    }

    /** X25519 (RFC 7748) with BigInteger: one exchange per connection, so speed does not matter. */
    static final class X25519 {
        private static final BigInteger P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
        private static final BigInteger A24 = BigInteger.valueOf(121665);
        private static final byte[] BASE = new byte[32];
        static { BASE[0] = 9; }

        static byte[] publicKey(byte[] priv) throws IOException { return compute(priv, BASE); }

        static byte[] compute(byte[] scalar, byte[] u) throws IOException {
            byte[] k = scalar.clone();
            k[0] &= (byte) 248; k[31] &= 127; k[31] |= 64;
            BigInteger n = le(k);
            byte[] uu = u.clone();
            uu[31] &= 127;
            BigInteger x1 = le(uu).mod(P);
            BigInteger x2 = BigInteger.ONE, z2 = BigInteger.ZERO, x3 = x1, z3 = BigInteger.ONE;
            boolean swap = false;
            for (int i = 254; i >= 0; i--) {
                boolean bit = n.testBit(i);
                if (swap ^ bit) { BigInteger a = x2; x2 = x3; x3 = a; a = z2; z2 = z3; z3 = a; }
                swap = bit;
                BigInteger A = x2.add(z2).mod(P), AA = A.multiply(A).mod(P);
                BigInteger B = x2.subtract(z2).mod(P), BB = B.multiply(B).mod(P);
                BigInteger E = AA.subtract(BB).mod(P);
                BigInteger C = x3.add(z3).mod(P), D = x3.subtract(z3).mod(P);
                BigInteger DA = D.multiply(A).mod(P), CB = C.multiply(B).mod(P);
                BigInteger s = DA.add(CB).mod(P), d = DA.subtract(CB).mod(P);
                x3 = s.multiply(s).mod(P);
                z3 = x1.multiply(d.multiply(d)).mod(P);
                x2 = AA.multiply(BB).mod(P);
                z2 = E.multiply(AA.add(A24.multiply(E))).mod(P);
            }
            if (swap) { x2 = x3; z2 = z3; }
            BigInteger r = x2.multiply(z2.modPow(P.subtract(BigInteger.valueOf(2)), P)).mod(P);
            byte[] out = toLe(r);
            boolean zero = true;
            for (byte b : out) zero &= b == 0;
            if (zero) throw new IOException("X25519 gave zero (a bad key from the server)");
            return out;
        }

        private static BigInteger le(byte[] b) {
            byte[] be = new byte[b.length];
            for (int i = 0; i < b.length; i++) be[i] = b[b.length - 1 - i];
            return new BigInteger(1, be);
        }

        private static byte[] toLe(BigInteger v) {
            byte[] be = v.toByteArray();
            byte[] out = new byte[32];
            for (int i = 0; i < 32 && i < be.length; i++) out[i] = be[be.length - 1 - i];
            return out;
        }
    }
}
