package dev.ex5.carkit.setup;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import dev.ex5.carkit.aaunlock.AdbKey;
import dev.ex5.carkit.aaunlock.AdbLocal;
import dev.ex5.carkit.core.AppLog;

/**
 * 0.10.0: the permissions only ADB can give, given by Carkit itself through the head unit's own ADB while that is open, at
 * the owner's tap. So the APK alone is enough, however it was installed.
 */
public final class Permissions {
    private Permissions() {}

    static final String[] NEEDED = { Manifest.permission.WRITE_SECURE_SETTINGS, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            Manifest.permission.DUMP, Manifest.permission.PACKAGE_USAGE_STATS };
    private static final int PORT = 5566;
    private static volatile String host = "127.0.0.1";

    public static List<String> missing(Context c) {
        List<String> l = new ArrayList<>();
        for (String p : NEEDED) if (c.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) l.add(p);
        return l;
    }

    /** Asks the head unit's ADB for them; answer (on the main thread): "" = all given, else why not. */
    public static void give(Context context, int configuredPort, Consumer<String> answer) {
        final Context c = context.getApplicationContext();
        new Thread(() -> {
            String why = "closed", test = new dev.ex5.carkit.look.LookSettings(c).testAdb();     // (the emulator tests: "host:port")
            if (test.lastIndexOf(':') > 0) {
                host = test.substring(0, test.lastIndexOf(':'));
                String t = ask(c, Integer.parseInt(test.substring(test.lastIndexOf(':') + 1)));
                AppLog.write("app", "permissions through the test's ADB: " + (t.isEmpty() ? "given" : t));
                new Handler(Looper.getMainLooper()).post(() -> answer.accept(t));
                return;
            }
            for (int port : configuredPort > 0 && configuredPort != PORT ? new int[] { configuredPort, PORT } : new int[] { PORT }) {
                if (!open(port)) continue;
                why = ask(c, port);
                if (why.isEmpty()) break;
            }
            final String w = why;
            AppLog.write("app", "permissions through the head unit's own ADB: " + (w.isEmpty() ? "given" : w));
            new Handler(Looper.getMainLooper()).post(() -> answer.accept(w));
        }, "carkit-permissions").start();
    }

    private static String ask(Context c, int port) {
        AdbKey key = null;
        try { key = AdbKey.loadOrCreate(new File(c.getFilesDir(), "aa-unlock")); } catch (IOException | java.security.GeneralSecurityException | RuntimeException ignored) { }
        String said = "";
        try (AdbLocal a = AdbLocal.connect(host, port, key, 5_000)) {
            for (String p : missing(c)) said += a.shell("pm grant --user " + Process.myUid() / 100000 + " " + c.getPackageName() + " " + p + " 2>&1", 10_000).trim();
        } catch (IOException | RuntimeException e) {
            return "the head unit's ADB: " + e.getMessage();
        }
        List<String> left = missing(c);
        return left.isEmpty() ? "" : "not accepted: " + left + " " + (said.length() > 200 ? said.substring(0, 200) : said);
    }

    private static boolean open(int port) {
        try (Socket s = new Socket()) { s.connect(new InetSocketAddress("127.0.0.1", port), 500); return true; } catch (IOException e) { return false; }
    }
}
