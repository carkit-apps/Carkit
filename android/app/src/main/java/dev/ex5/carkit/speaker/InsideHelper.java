package dev.ex5.carkit.speaker;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 0.11.0: a small helper for "Car sound" on the outside speaker, run as root through the head unit's own ADB
 * (app_process, from Carkit's own APK) only while it plays. It turns the other apps' media players down inside by a
 * factor, which only the system may do. The factor comes on top of an app's own volume and never replaces it (measured
 * on Android 11). 0.11.1: it also reads the car's sound (SoundTap) and hands it to Carkit, which makes up for the factor.
 *
 * Arguments: port, token, Carkit's uid (left alone), "-" (or a test's script instead of the car's sound). It connects to
 * Carkit on 127.0.0.1 twice: for the sound ("token sound"), and for lines ("token"): it reads
 * "v 0.35" (the factor) and "p" (still there). It answers "a N M": N other players playing now, M of them out of reach;
 * "e why": there is no sound.
 * Everything goes back to 1 when Carkit says nothing for 5 seconds, closes the connection or is gone.
 */
public final class InsideHelper {
    private static final int SILENCE_MS = 5000, LOOK_MS = 200;
    private static final Map<Integer, Float> set = new HashMap<>();
    private static volatile float factor = 1f;
    private static volatile boolean done;
    private static AudioManager am;
    private static int leaveAlone;

    private InsideHelper() { }

    public static void main(String[] a) {
        int code = 0;
        try (Socket s = new Socket(InetAddress.getByName("127.0.0.1"), Integer.parseInt(a[0]))) {
            leaveAlone = Integer.parseInt(a[2]);
            Looper.prepareMainLooper();
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("systemMain").invoke(null);
            Context c = (Context) at.getMethod("getSystemContext").invoke(thread);
            am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            s.setSoTimeout(SILENCE_MS);
            s.setTcpNoDelay(true);
            final OutputStream out = s.getOutputStream();
            out.write((a[1] + "\n").getBytes(StandardCharsets.UTF_8));
            Runtime.getRuntime().addShutdownHook(new Thread(InsideHelper::restore));
            Thread tap = new Thread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
                String why;
                try (Socket t = new Socket(InetAddress.getByName("127.0.0.1"), Integer.parseInt(a[0]))) {
                    t.setTcpNoDelay(true);
                    t.getOutputStream().write((a[1] + " sound\n").getBytes(StandardCharsets.UTF_8));
                    why = SoundTap.run(a[3], t.getOutputStream());
                } catch (IOException e) { why = "no connection for the sound: " + e.getMessage(); }
                if (!done && !why.isEmpty()) say(out, "e " + why);
            }, "carkit-tap");
            tap.setDaemon(true);
            tap.start();
            Thread look = new Thread(() -> {
                String said = "";
                try {
                    while (!done) {
                        String now = apply();
                        if (!now.equals(said)) { if (!say(out, now)) throw new IOException("gone"); said = now; }
                        Thread.sleep(LOOK_MS);
                    }
                } catch (Exception e) { done = true; try { s.close(); } catch (Exception ignored) { } }
            }, "carkit-inside");
            look.setDaemon(true);
            look.start();
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            for (String l; !done && (l = in.readLine()) != null; ) {
                if (!l.startsWith("v ")) continue;
                factor = Math.max(0f, Math.min(1f, Float.parseFloat(l.substring(2).trim())));
                apply();
            }
        } catch (Throwable e) {
            // (a silent or closed connection ends here too: the players are given back below)
            System.err.println("carkit-inside: " + e);
            code = 1;
        }
        done = true;
        restore();
        System.exit(code);
    }

    private static synchronized boolean say(OutputStream out, String line) {
        try { out.write((line + "\n").getBytes(StandardCharsets.UTF_8)); return true; } catch (IOException e) { return false; }
    }

    private static boolean media(AudioPlaybackConfiguration p) {
        int u = p.getAudioAttributes().getUsage();
        return u == AudioAttributes.USAGE_MEDIA || u == AudioAttributes.USAGE_GAME || u == AudioAttributes.USAGE_UNKNOWN;
    }

    private static int number(AudioPlaybackConfiguration p, String getter) throws ReflectiveOperationException {
        return (Integer) AudioPlaybackConfiguration.class.getMethod(getter).invoke(p);
    }

    private static boolean volume(AudioPlaybackConfiguration p, float v) {
        try {
            Object proxy = AudioPlaybackConfiguration.class.getMethod("getPlayerProxy").invoke(p);
            if (proxy == null) return false;
            proxy.getClass().getMethod("setVolume", float.class).invoke(proxy, v);
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) { return false; }
    }

    /** The factor to every media player that does not have it yet; new players get it within LOOK_MS. */
    private static synchronized String apply() throws ReflectiveOperationException {
        int playing = 0, out = 0;
        Set<Integer> there = new HashSet<>();
        for (AudioPlaybackConfiguration p : am.getActivePlaybackConfigurations()) {
            if (!media(p) || number(p, "getClientUid") == leaveAlone) continue;
            int id = number(p, "getPlayerInterfaceId");
            there.add(id);
            boolean on = number(p, "getPlayerState") == 2;      // PLAYER_STATE_STARTED
            Float had = set.get(id);
            boolean ok = had != null && had == factor || had == null && factor == 1f;
            if (!ok && !done) { ok = volume(p, factor); if (ok) set.put(id, factor); }
            if (on) { playing++; if (!ok) out++; }
        }
        set.keySet().retainAll(there);
        return "a " + playing + " " + out;
    }

    private static synchronized void restore() {
        done = true;
        if (am == null || set.isEmpty()) return;
        try {
            for (AudioPlaybackConfiguration p : am.getActivePlaybackConfigurations())
                if (set.containsKey(number(p, "getPlayerInterfaceId"))) volume(p, 1f);
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
        set.clear();
    }
}
