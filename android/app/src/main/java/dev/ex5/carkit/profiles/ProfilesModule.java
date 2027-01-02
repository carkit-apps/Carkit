package dev.ex5.carkit.profiles;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Process;
import android.os.SystemClock;
import android.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import dev.ex5.carkit.aaunlock.AdbKey;
import dev.ex5.carkit.aaunlock.AdbLocal;
import dev.ex5.carkit.adb.AdbKeepModule;
import dev.ex5.carkit.adb.AdbLoans;
import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.Module;
import dev.ex5.carkit.core.Root;
import dev.ex5.carkit.vhal.Proto;

/**
 * 0.10.0: follows Custom Profiles (which driver, and what it does itself), through CpScript. Nothing of it runs when Custom
 * Profiles is not installed. The script is asked first ("ping"); only when it does not answer is adbd borrowed to start it,
 * normally once per start of the head unit.
 */
public final class ProfilesModule implements Module {
    /** The app's window was opened: look whether everything still answers. */
    public static final String ACTION_LOOK = "dev.ex5.carkit.profiles.LOOK";
    /** Custom Profiles' package names seen so far. */
    public static final String[] PACKAGES = { "com.yahooeu2k.ex5.profilesu", "com.yahooeu2k.ex5.profiles" };

    private static final String PART = "profiles";
    private static final String REMOTE = "/data/local/tmp/carkit-cp.sh";
    private static final long ANSWER_MS = 2_500, ADBD_WAIT_MS = 15_000;
    private static final long[] AGAIN_MS = { 20_000, 60_000, 300_000 };

    private final Context context;
    private final Handler handler;
    private final AdbKeepModule adb;
    private final Consumer<Boolean> changed;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private FileObserver observer;
    private BroadcastReceiver packages;
    private AdbLoans.Loan loan;
    private String pkg = "", nonce = "", said = "", startNonce = "";
    private boolean running, busy;
    private int failures;
    private long answeredAt;

    /** changed: called on the service's thread after every change (true: another driver). */
    public ProfilesModule(Context context, Handler handler, AdbKeepModule adb, Consumer<Boolean> changed) {
        this.context = context.getApplicationContext();
        this.handler = handler;
        this.adb = adb;
        this.changed = changed;
        Profiles.init(this.context);
    }

    /** Custom Profiles' package on this head unit, or "". */
    public static String find(Context c) {
        for (String p : PACKAGES) {
            try { if (c.getPackageManager().getApplicationInfo(p, 0).enabled) return p; } catch (PackageManager.NameNotFoundException ignored) { }
        }
        return "";
    }

    // ------------------------------------------------------------------ Module

    @Override public void start() {
        running = true;
        packages = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                String p = i.getData() == null ? "" : i.getData().getSchemeSpecificPart();
                for (String known : PACKAGES) if (known.equals(p)) { failures = 0; look(); return; }
            }
        };
        IntentFilter f = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_CHANGED);
        f.addDataScheme("package");
        context.registerReceiver(packages, f, null, handler);
        look();
    }

    @Override public void stop() {
        running = false;
        handler.removeCallbacks(noAnswer);
        handler.removeCallbacks(again);
        if (observer != null) observer.stopWatching();
        try { context.unregisterReceiver(packages); } catch (RuntimeException ignored) { }
    }

    @Override public void onVhalConnected() { }
    @Override public void onVhalDisconnected(String why) { }
    @Override public void onValues(List<Proto.PropValue> values) { }

    @Override public boolean onCommand(Intent intent) {
        if (!ACTION_LOOK.equals(intent.getAction())) return false;
        failures = 0;
        look();
        return true;
    }

    // ------------------------------------------------------------------ asking

    private void look() {
        if (!running) return;
        handler.removeCallbacks(again);
        pkg = find(context);
        if (pkg.isEmpty()) {
            Profiles.setProblem("");
            if (observer != null) { observer.stopWatching(); observer = null; }
            boolean was = Profiles.installed();
            boolean other = Profiles.set(context, false, null);
            if (was) { ping(Profiles.folder(context)); log("Custom Profiles is not installed any more: one profile");      // (the script looks around, and ends)
                changed.accept(other); }
            return;
        }
        if (busy) return;
        File dir = Profiles.folder(context);
        if (!dir.isDirectory() && !dir.mkdirs()) { fail("the folder " + dir + " could not be made"); return; }
        if (observer == null) {
            observer = new FileObserver(dir.getPath(), FileObserver.MOVED_TO) {
                @Override public void onEvent(int event, String path) { if (CpScript.STATE.equals(path)) handler.post(ProfilesModule.this::read); }
            };
            observer.startWatching();
        }
        ping(dir);
        handler.removeCallbacks(noAnswer);
        handler.postDelayed(noAnswer, ANSWER_MS);
    }

    private void ping(File dir) {
        nonce = Long.toString(SystemClock.elapsedRealtimeNanos(), 36);
        if (!dir.isDirectory()) return;
        try (FileOutputStream o = new FileOutputStream(new File(dir, CpScript.PING))) {
            o.write(nonce.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            log("ping: " + e);
        }
    }

    /** The script has written a new copy. */
    private void read() {
        if (!running || pkg.isEmpty()) return;
        String t = Profiles.read(new File(Profiles.folder(context), CpScript.STATE));
        if (t == null || !t.trim().endsWith("end")) return;
        String head = t.substring(0, t.indexOf('\n')).trim();
        if (!head.startsWith("carkit " + CpScript.VERSION + " ")) return;     // (a copy of an older version: it gets no answer counted)
        // (the first copy of a new start is no answer yet: the script must notice a later question)
        if (!nonce.isEmpty() && !nonce.equals(startNonce) && head.endsWith(" " + nonce)) { startNonce = ""; handler.removeCallbacks(noAnswer); answeredAt = System.currentTimeMillis(); failures = 0; }
        CpState s = CpState.parse(t);
        if (s == null) { log("the copy of Custom Profiles' settings could not be read"); return; }
        boolean first = Profiles.cp() == null || !Profiles.problem().isEmpty();
        boolean same = s.equals(Profiles.cp());
        Profiles.setProblem("");
        boolean other = Profiles.set(context, true, s);
        if (same && !first && !other) return;
        String d = s.describe();
        if (!d.equals(said)) { said = d; log("Custom Profiles: " + d); }
        changed.accept(other);
    }

    private final Runnable noAnswer = this::noAnswer;

    private void noAnswer() {
        if (startNonce.isEmpty()) { begin(); return; }
        startNonce = "";
        fail("the script started but does not answer");       // again later, not at once: each start needs adbd
    }

    private final Runnable again = this::look;

    // ------------------------------------------------------------------ starting the script, as root

    private void begin() {
        if (!running || busy || pkg.isEmpty()) return;
        if (Root.refused()) { fail(new Root.Refused(Root.said()).getMessage()); return; }
        busy = true;
        startNonce = nonce;
        loan = adb.borrowAdb("following Custom Profiles");
        if (loan == null) { ended("Carkit has no permission to open the head unit's ADB for a moment"); return; }
        // (the emulator tests name another adbd: "host:port")
        String test = new dev.ex5.carkit.look.LookSettings(context).testAdb();
        final int colon = test.lastIndexOf(':');
        final String host = colon > 0 ? test.substring(0, colon) : "127.0.0.1";
        final int port = colon > 0 ? Integer.parseInt(test.substring(colon + 1)) : adb.adbdPort(), uid = Process.myUid();
        final String data;
        try { data = context.getPackageManager().getApplicationInfo(pkg, 0).dataDir; } catch (PackageManager.NameNotFoundException e) { ended("Custom Profiles is gone"); return; }
        final String text = CpScript.text(data, Profiles.folder(context).getPath(), uid);
        worker.execute(() -> {
            String why;
            try { why = session(host, port, text); } catch (Root.Refused e) { why = e.getMessage(); } catch (AdbLocal.AuthRefused e) { why = "the head unit's ADB does not know Carkit's key"; }
            catch (IOException | RuntimeException e) { why = "the head unit's ADB: " + e.getMessage(); }
            final String w = why;
            handler.post(() -> ended(w));
        });
    }

    private String session(String host, int port, String text) throws IOException {
        AdbKey key = null;
        try { key = AdbKey.loadOrCreate(new File(context.getFilesDir(), "aa-unlock")); }
        catch (IOException | java.security.GeneralSecurityException | RuntimeException e) { AppLog.write(PART, "Carkit's ADB key could not be loaded (" + e + "): trying without"); }
        long until = SystemClock.elapsedRealtime() + ADBD_WAIT_MS;
        while (!listening(host, port) && SystemClock.elapsedRealtime() < until) {
            try { Thread.sleep(200); } catch (InterruptedException e) { return "stopped"; }
        }
        try (AdbLocal a = AdbLocal.connect(host, port, key, 10_000)) {
            Root.need(a);
            String b64 = Base64.encodeToString(text.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
            a.shell("rm -f " + REMOTE + ".b64", 8_000);
            for (int i = 0; i < b64.length(); i += 2048) a.shell("printf %s '" + b64.substring(i, Math.min(b64.length(), i + 2048)) + "' >> " + REMOTE + ".b64", 8_000);
            String out = a.shell("base64 -d " + REMOTE + ".b64 > " + REMOTE + " && rm -f " + REMOTE + ".b64; " + Root.as(0, "sh " + REMOTE + " 2>&1"), 15_000).trim();
            return out.contains("carkit-cp: started ") && !out.endsWith("started") ? "" : "the script did not start: " + (out.length() > 200 ? out.substring(0, 200) : out);
        }
    }

    private void ended(String why) {
        if (loan != null) { adb.giveBackAdb(loan, "following Custom Profiles"); loan = null; }
        busy = false;
        if (!running) return;
        if (!why.isEmpty()) { fail(why); return; }
        log("following Custom Profiles: started");
        read();
        // does it live on now that adbd is given back?
        handler.postDelayed(this::look, 3_000);
    }

    private void fail(String why) {
        startNonce = "";
        Profiles.setProblem(why);
        failures++;
        long in = !Root.refused() && failures <= AGAIN_MS.length ? AGAIN_MS[failures - 1] : 0;
        log("Custom Profiles is installed, but its settings can't be read: " + why + (in > 0 ? "; again in " + in / 1000 + " s" : Root.refused() ? "" : "; again when Carkit is opened"));
        if (in > 0) handler.postDelayed(again, in);
        if (!Profiles.installed()) { Profiles.set(context, true, null); }
        changed.accept(false);
    }

    private static boolean listening(String host, int port) {
        try (Socket s = new Socket()) { s.connect(new InetSocketAddress(host, port), 500); return true; } catch (IOException e) { return false; }
    }

    private static void log(String line) { AppLog.write(PART, line); }

    /** No names in it. */
    public JSONObject statusJson() {
        JSONObject o = new JSONObject();
        try {
            CpState s = Profiles.cp();
            o.put("installed", Profiles.installed());
            o.put("package", pkg);
            o.put("active", Profiles.active());
            o.put("profilesOn", s != null && s.profilesOn());
            o.put("readable", s != null);
            o.put("problem", Profiles.problem());
            o.put("answeredAt", answeredAt);
            o.put("massageDriver", String.join("; ", Profiles.doneThere(CpState.MASSAGE_DRIVER)));
            o.put("massagePassenger", String.join("; ", Profiles.doneThere(CpState.MASSAGE_PASSENGER)));
            o.put("ambient", String.join("; ", Profiles.doneThere(CpState.AMBIENT)));
            o.put("night", String.join("; ", Profiles.doneThere(CpState.NIGHT)));
        } catch (JSONException ignored) { }
        return o;
    }
}
