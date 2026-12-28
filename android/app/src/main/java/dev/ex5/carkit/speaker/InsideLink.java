package dev.ex5.carkit.speaker;

import android.content.Context;
import android.os.Process;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

import dev.ex5.carkit.aaunlock.AdbKey;
import dev.ex5.carkit.aaunlock.AdbLocal;
import dev.ex5.carkit.core.Root;

/** 0.11.0: Carkit's side of {@link InsideHelper}: starts it through the head unit's own ADB, tells it the factor, once a second that Carkit is there, and gets the car's sound from it. */
public final class InsideLink implements AutoCloseable {
    private static final int ADBD_WAIT_MS = 20_000, HELPER_WAIT_MS = 20_000;
    private final ServerSocket server;
    private volatile Socket socket;
    private volatile boolean closed;
    private volatile float factor = 1f;
    private volatile int playing = -1, outOfReach;
    private volatile Socket sound;
    private volatile String noSound = "";

    private InsideLink(ServerSocket s) { server = s; }

    /** Starts the helper; blocking. host and port: the head unit's adbd (which the caller has open). */
    static InsideLink start(Context c, String host, int port, String test) throws IOException {
        byte[] r = new byte[16];
        new SecureRandom().nextBytes(r);
        StringBuilder token = new StringBuilder();
        for (byte b : r) token.append(String.format(java.util.Locale.ROOT, "%02x", b));
        InsideLink l = new InsideLink(new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")));
        try {
            String said = shell(c, host, port, command(c.getPackageCodePath(), l.server.getLocalPort(), token.toString(), Process.myUid(), test));
            l.accept(token.toString(), said);
            return l;
        } catch (IOException | RuntimeException e) { l.close(); throw e; }
    }

    /**
     * Out of adbd's process group before anything else: init ends that whole group when adbd is switched off again.
     * The second's wait lets setsid run before this shell's end would take the helper with it.
     */
    static String command(String apk, int port, String token, int uid, String test) {
        String script = test.matches("[A-Za-z0-9_./]+") ? test : "-";
        return Root.as(0, "sh -c 'for c in /acct/cgroup.procs /acct/tasks /sys/fs/cgroup/cgroup.procs; do [ -e $c ] && echo $$ > $c 2>/dev/null; done; "
                + "export CLASSPATH=" + apk + "; setsid app_process /system/bin --nice-name=carkit-inside " + InsideHelper.class.getName() + " " + port + " " + token + " " + uid + " " + script
                + " </dev/null >/dev/null 2>&1 & sleep 1; echo started' 2>&1");
    }

    public static String shell(Context c, String host, int port, String command) throws IOException { return shell(c, host, port, command, 10_000); }

    /** One root command (Root.as) through the head unit's own ADB with Carkit's key, once adbd answers; blocking. */
    public static String shell(Context c, String host, int port, String command, int waitMs) throws IOException {
        AdbKey key = null;
        try { key = AdbKey.loadOrCreate(new File(c.getFilesDir(), "aa-unlock")); }
        catch (IOException | java.security.GeneralSecurityException | RuntimeException ignored) { }
        long until = SystemClock.elapsedRealtime() + ADBD_WAIT_MS;
        while (true) {
            try (Socket s = new Socket()) { s.connect(new InetSocketAddress(host, port), 500); break; }
            catch (IOException e) {
                if (SystemClock.elapsedRealtime() > until) throw new IOException("the head unit's ADB does not answer");
                SystemClock.sleep(200);
            }
        }
        try (AdbLocal a = AdbLocal.connect(host, port, key, 6_000)) { Root.need(a); return a.shell(command, waitMs).trim(); }
    }

    private void accept(String token, String said) throws IOException {
        long until = SystemClock.elapsedRealtime() + HELPER_WAIT_MS;
        while (true) {
            int left = (int) (until - SystemClock.elapsedRealtime());
            if (left <= 0) throw new IOException("the helper did not start" + (said.isEmpty() || said.equals("started") ? "" : ": " + said));
            server.setSoTimeout(left);
            Socket s;
            try { s = server.accept(); } catch (java.net.SocketTimeoutException e) { continue; }
            s.setSoTimeout(2000);
            // (byte by byte: behind the first line of one of the two comes the sound)
            StringBuilder first = new StringBuilder();
            try { for (int b; (b = s.getInputStream().read()) > 0 && b != '\n' && first.length() < 100; ) first.append((char) b); } catch (IOException ignored) { }
            String t = first.toString();
            boolean tap = (token + " sound").equals(t);
            if (!tap && !token.equals(t)) { s.close(); continue; }
            s.setSoTimeout(0);
            s.setTcpNoDelay(true);
            if (tap) { sound = s; if (socket != null) { server.close(); return; } continue; }
            socket = s;
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            Thread r = new Thread(() -> {
                try {
                    for (String l; (l = in.readLine()) != null; ) {
                        String[] p = l.split(" ");
                        if (l.startsWith("e ")) noSound = l.substring(2);
                        else if (p.length == 3 && p[0].equals("a")) { outOfReach = Integer.parseInt(p[2]); playing = Integer.parseInt(p[1]); }
                    }
                } catch (IOException | RuntimeException ignored) { }
                close();
            }, "carkit-inside-read");
            r.setDaemon(true);
            r.start();
            Thread w = new Thread(() -> { while (!closed) { send("p"); SystemClock.sleep(1000); } }, "carkit-inside-ping");
            w.setDaemon(true);
            w.start();
            if (sound != null) { server.close(); return; }
        }
    }

    private synchronized void send(String line) {
        Socket s = socket;
        if (s == null || closed) return;
        try { s.getOutputStream().write((line + "\n").getBytes(StandardCharsets.UTF_8)); } catch (IOException e) { close(); }
    }

    /** The car's sound: 48 kHz, left and right, 32 bit, little endian. */
    java.io.InputStream sound() throws IOException { return sound.getInputStream(); }
    /** Why there is no sound, "" = there is. */
    String noSound() { return noSound; }

    boolean alive() { return socket != null && !closed; }
    /** Other media players playing now (-1: not told yet), and how many of them could not be turned down. */
    int playing() { return playing; }
    int outOfReach() { return outOfReach; }
    float factor() { return factor; }

    /** Not on the main thread (it writes to a socket). */
    void factor(float f) {
        if (f == factor) return;
        factor = f;
        send("v " + f);
    }

    /** The helper sees the connection end and gives every player its full volume back. */
    @Override public void close() {
        closed = true;
        try { server.close(); } catch (IOException ignored) { }
        Socket s = socket;
        if (s != null) try { s.close(); } catch (IOException ignored) { }
        s = sound;
        if (s != null) try { s.close(); } catch (IOException ignored) { }
    }
}
