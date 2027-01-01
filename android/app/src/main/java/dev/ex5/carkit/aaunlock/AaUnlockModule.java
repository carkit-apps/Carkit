package dev.ex5.carkit.aaunlock;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.ex5.carkit.aa.Projection;
import dev.ex5.carkit.adb.AdbKeepModule;
import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.Module;
import dev.ex5.carkit.core.Root;
import dev.ex5.carkit.vhal.Proto;

/**
 * 0.6.6, "Android Auto: passenger can type while driving (always unrestricted)" inside the service. The rules are in
 * AaUnlockRules; this is the Android side:
 *
 *   - looks whether the patched receiver is mounted (Carkit's own /proc/self/mountinfo: a bind mount made in init's
 *     namespace reaches every app's namespace, so no root is needed to see it) and whether an Android Auto session
 *     runs (the car's projection service, and an established TCP connection on the receiver's port 40203);
 *   - when something has to be done, opens a session with the head unit's own adbd on 127.0.0.1 (AdbLocal, with
 *     Carkit's own key when adbd asks for one), puts the script from the app's assets into /data/local/tmp and runs it
 *     with su as root (core.Root). When adbd is not running, it is switched on through "Keep ADB open" for exactly that
 *     time (AdbKeepModule.borrowAdb / giveBackAdb) and switched back as soon as the script has ended;
 *   - after the mount, asks the script which code the receiver's processes run (the device and inode of the APK
 *     they have mapped) and restarts the receiver when it runs the original; the restart's own lines say again which
 *     code the new processes run;
 *   - remembers per start of the head unit whether the receiver runs the patched code (Settings.Global BOOT_COUNT).
 *
 * Off by default. Never gives up while on (AaUnlockRules: endless retries, waits up to 5 min). Switched on or off on
 * the screen after the confirmation (EXTRA_CONFIRMED): the receiver is restarted at once, also during a session.
 * The ADB sessions run on a thread of their own; everything else on the service's thread.
 */
public final class AaUnlockModule implements Module {
    public static final String ACTION_SETTINGS = "dev.ex5.carkit.aaunlock.SETTINGS";
    public static final String EXTRA_TRY_AGAIN = "tryAgain";
    /** The person in the car confirmed on the screen that Android Auto restarts now (switch on or off): no waiting. */
    public static final String EXTRA_CONFIRMED = "confirmed";
    private static final String PART = "aaunlock";
    /** Where Carkit puts its copy of the script (the shell user may write here; aa-unlock's own folder is root's). */
    static final String REMOTE_SCRIPT = "/data/local/tmp/carkit-aa-unlock.sh";
    /**
     * While on (or mounted): how often Carkit looks at the mount by itself (only its own mount table; adbd is not used
     * for this). A mount that is gone is made again at once, before the receiver can restart without it.
     */
    static final long CHECK_MS = 15_000;
    static final long APPLY_MAX_MS = 180_000, RESTART_MAX_MS = 60_000, SMALL_MAX_MS = 20_000;
    static final long ADBD_WAIT_MS = 15_000;

    private final Context context;
    private final Handler handler;
    private final AdbKeepModule adb;
    private final Projection projection;
    private final AaUnlockSettings settings;
    private final AaUnlockRules rules = new AaUnlockRules();
    private ExecutorService worker;
    private boolean running, busy;
    private long bootId;
    private Script script;
    /** 0.8.4: the loan of adbd while a session runs (counted with Car appearance's: AdbLoans). */
    private dev.ex5.carkit.adb.AdbLoans.Loan loan;

    // for the screen and the status (read from other threads)
    private volatile boolean on, mounted;
    private volatile Boolean aaSession;
    private volatile String state = AaUnlockRules.OFF, lastOutput = "", lastAction = "", keyLine = "", fingerprint = "", scriptError = "",
            receiverCode = "";
    private volatile long lastAt;
    private volatile int sessions;

    public AaUnlockModule(Context context, Handler handler, AdbKeepModule adb, Projection projection) {
        this.context = context.getApplicationContext();
        this.handler = handler;
        this.adb = adb;
        this.projection = projection;
        this.settings = new AaUnlockSettings(context);
    }

    // ------------------------------------------------------------------ Module

    @Override public void start() {
        running = true;
        worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "carkit-aaunlock"));
        on = settings.on();
        bootId = adb.bootId();
        if (settings.bootId() == bootId) {
            rules.reset(settings.loaded(), settings.unloadOwed(), settings.lastForcedAt());
        } else {
            rules.reset(false, false, 0);
            settings.save(bootId, false, false, 0);
        }
        script = loadScript();
        rules.setTestBackoffDivisor(settings.testBackoffDiv());
        // Carkit's own ADB key: made once, so that the laptop can authorise it before the switch is ever used.
        worker.execute(() -> {
            try {
                AdbKey k = AdbKey.loadOrCreate(keyDir());
                keyLine = k.publicKeyLine();
                fingerprint = k.fingerprint();
            } catch (IOException | java.security.GeneralSecurityException | RuntimeException e) {
                AppLog.write(PART, "Carkit's ADB key could not be made: " + e);
            }
        });
        AppLog.write(PART, "started: \"Android Auto: no restrictions while driving\" " + (on ? "ON" : "off")
                + (script.error.isEmpty() ? "; script " + script.variant + " for " + script.target : "; script NOT usable: " + script.error)
                + (rules.loaded() ? "; the receiver ran the patched code in this start of the head unit (looked at again now)" : ""));
        lookLater(AaUnlockRules.FIRST_DELAY_MS);
    }

    @Override public void stop() {
        running = false;
        handler.removeCallbacks(look);
        if (worker != null) worker.shutdownNow();
        if (loan != null) { adb.giveBackAdb(loan, "the Android Auto patch (Carkit stopping)"); loan = null; }
    }

    @Override public void onVhalConnected() { }
    @Override public void onVhalDisconnected(String why) { }
    @Override public void onValues(List<Proto.PropValue> values) { }

    @Override public boolean onCommand(Intent intent) {
        if (!ACTION_SETTINGS.equals(intent.getAction())) return false;
        boolean was = on;
        on = settings.on();
        script = loadScript();
        rules.setTestBackoffDivisor(settings.testBackoffDiv());
        boolean confirmed = intent.getBooleanExtra(EXTRA_CONFIRMED, false);
        if (was != on) AppLog.write(PART, "setting: \"Android Auto: no restrictions while driving\" " + (on ? "ON" : "off")
                + (confirmed ? " (confirmed: Android Auto restarts now, also during a session)" : ""));
        if (confirmed) rules.confirmed();
        else if (was != on || intent.getBooleanExtra(EXTRA_TRY_AGAIN, false)) rules.forgive();
        handler.removeCallbacks(look);
        handler.post(look);
        return true;
    }

    // ------------------------------------------------------------------ the rules' round

    private final Runnable look = new Runnable() {
        @Override public void run() {
            if (!running) return;
            AaUnlockRules.Facts f = new AaUnlockRules.Facts();
            f.on = on;
            f.mounted = mounted = probeMount();
            f.aaSession = aaSession = session();
            f.busy = busy;
            if (Root.refused() && !f.mounted) { state = "no-root"; return; }     // 0.11.6: nothing to do in this car (looked at again when that changes)
            String stateWas = rules.state();
            AaUnlockRules.Decision d = rules.decide(f, System.currentTimeMillis());
            state = rules.state();
            if (d.action != AaUnlockRules.Action.NONE || !stateWas.equals(state)) {
                AppLog.write(PART, "state " + stateWas + " -> " + state + ": " + d + " (mounted " + f.mounted + ", Android Auto session "
                        + (f.aaSession == null ? "unknown" : f.aaSession) + ", patched code loaded " + rules.loaded() + ")");
            }
            if (d.action != AaUnlockRules.Action.NONE) { begin(d); return; }
            long again = d.lookAgainMs > 0 && d.lookAgainMs < 3_600_000L ? d.lookAgainMs : 0;
            if (again == 0 && (on || f.mounted || rules.unloadOwed())) again = CHECK_MS;
            else if (again > 0 && on) again = Math.min(again, CHECK_MS);
            if (again > 0) lookLater(again);
        }
    };

    private void lookLater(long ms) {
        handler.removeCallbacks(look);
        handler.postDelayed(look, ms);
    }

    /** One session with adbd for the decision; on the service's thread until the worker takes over. */
    private void begin(final AaUnlockRules.Decision d) {
        final Script s = script;
        if (!s.error.isEmpty()) { finish(d, Outcome.failed("the script in the app is not usable: " + s.error)); return; }
        busy = true;
        final String host;
        final int port;
        String test = settings.testAdb();
        if (!test.isEmpty() && test.lastIndexOf(':') > 0) {
            host = test.substring(0, test.lastIndexOf(':'));
            port = parseInt(test.substring(test.lastIndexOf(':') + 1), adb.adbdPort());
        } else {
            host = "127.0.0.1";
            port = adb.adbdPort();
        }
        // (also with the test adbd: the loan is the same, so the emulator test sees it)
        // 0.8.4: always a loan, also when adbd answers already: someone else's loan may end during this session,
        // and only the last loan to close gives adb_enabled back.
        loan = adb.borrowAdb("the Android Auto patch");
        if (loan == null) {
            finish(d, Outcome.failed("adbd is not running and Carkit could not switch it on (WRITE_SECURE_SETTINGS?)"));
            return;
        }
        worker.execute(() -> {
            Outcome o;
            try {
                o = runSession(d, s, host, port);
            } catch (RuntimeException e) {
                o = Outcome.failed("unexpected: " + e);
            }
            final Outcome done = o;
            handler.post(() -> finish(d, done));
        });
    }

    private void finish(AaUnlockRules.Decision d, Outcome o) {
        if (loan != null) { adb.giveBackAdb(loan, "the Android Auto patch"); loan = null; }
        busy = false;
        if (!running) return;
        sessions++;
        boolean m = mounted = probeMount();
        AaUnlockRules.Result r = new AaUnlockRules.Result();
        r.ok = o.ok;
        r.restarted = o.restarted;
        r.forced = o.restarted && d.force;
        r.refusedSession = o.refusedSession;
        r.runsOriginal = o.runsOriginal;
        r.mountedAfter = m;
        r.error = o.error;
        rules.onResult(d.action, r, System.currentTimeMillis());
        state = rules.state();
        settings.save(bootId, rules.loaded(), rules.unloadOwed(), rules.lastForcedAt());
        if (!o.code.isEmpty()) receiverCode = o.code;
        lastOutput = o.lines;
        lastAction = d.toString();
        lastAt = System.currentTimeMillis();
        AppLog.write(PART, d.action.name().toLowerCase(Locale.ROOT) + (o.restarted ? (r.forced ? "+restart(force)" : "+restart") : "") + ": "
                + (o.ok ? "ok" : o.refusedSession ? "restart refused (Android Auto session)" : "FAILED: " + o.error)
                + "; mounted " + m + ", receiver " + (o.code.isEmpty() ? "?" : o.code) + ", patched code loaded " + rules.loaded() + ", state " + state
                + (rules.failures() > 0 ? ", failures " + rules.failures() + ", again in " + Math.max(0, rules.retryAt() - lastAt) / 1000 + " s" : "")
                + (o.lines.isEmpty() ? "" : " | " + o.lines.replace('\n', ';')));
        // (a restart the script refused: the rules wait longer each time, REFUSED_MS)
        handler.post(look);
    }

    // ------------------------------------------------------------------ the session (worker thread)

    static final class Outcome {
        boolean ok, restarted, refusedSession, runsOriginal;
        /** What the script last said the receiver runs: patched, original, none, not-running, or "" (not asked). */
        String code = "";
        String error = "", lines = "";
        static Outcome failed(String why) { Outcome o = new Outcome(); o.error = why; return o; }
    }

    private Outcome runSession(AaUnlockRules.Decision d, Script s, String host, int port) {
        AdbKey key = null;
        try {
            key = AdbKey.loadOrCreate(keyDir());
            if (keyLine.isEmpty()) { keyLine = key.publicKeyLine(); fingerprint = key.fingerprint(); }
        } catch (IOException | java.security.GeneralSecurityException | RuntimeException e) {
            AppLog.write(PART, "Carkit's ADB key could not be loaded (" + e + "): trying without");
        }
        long until = SystemClock.elapsedRealtime() + ADBD_WAIT_MS;
        while (!listening(host, port) && SystemClock.elapsedRealtime() < until) {
            try { Thread.sleep(500); } catch (InterruptedException e) { return Outcome.failed("stopped"); }
        }
        StringBuilder all = new StringBuilder();
        try (AdbLocal a = AdbLocal.connect(host, port, key, 10_000)) {
            Root.need(a);
            String have = a.shell("sha256sum " + REMOTE_SCRIPT + " 2>/dev/null", SMALL_MAX_MS).trim();
            if (!have.startsWith(s.sha256)) pushScript(a, s);
            String restartVerb = "restart" + (d.force ? " force" : "");
            Outcome o = new Outcome();
            switch (d.action) {
                case APPLY: {
                    // mount (the script says "already-applied" when it is), then which code the receiver runs
                    String out = run(a, "apply", APPLY_MAX_MS);
                    all.append(lines(out));
                    if (!endedOk(out, "apply")) { o.error = "apply: " + lastError(out); break; }
                    out = run(a, "status", SMALL_MAX_MS);
                    all.append(lines(out));
                    if (!endedOk(out, "status")) { o.error = "status: " + lastError(out); break; }
                    o.code = codeOf(out);
                    if (!"original".equals(o.code)) { o.ok = true; break; }       // patched, not running, or not loaded yet
                    if (!d.restart) { o.ok = true; o.runsOriginal = true; break; }  // waits for a moment without a session
                    restart(a, restartVerb, true, o, all);
                    break;
                }
                case REMOVE: {
                    String out = run(a, "remove", SMALL_MAX_MS);
                    all.append(lines(out));
                    if (!endedOk(out, "remove")) { o.error = "remove: " + lastError(out); break; }
                    if (!d.restart) { o.ok = true; break; }
                    restart(a, restartVerb, false, o, all);
                    o.runsOriginal = false;
                    if (o.ok || o.refusedSession) o.ok = true;        // (the mount is gone; only the restart waits)
                    break;
                }
                default:
                    restart(a, restartVerb, false, o, all);
                    o.runsOriginal = false;
                    break;
            }
            o.lines = all.toString().trim();
            return o;
        } catch (AdbLocal.AuthRefused e) {
            Outcome o = Outcome.failed("adbd refused Carkit's key: allow it from a computer (tools\\aa-unlock.ps1 authorize-carkit)");
            o.lines = all.toString().trim();
            return o;
        } catch (Root.Refused e) {
            return Outcome.failed(e.getMessage());
        } catch (IOException e) {
            Outcome o = Outcome.failed("adbd " + host + ":" + port + ": " + e.getMessage());
            o.lines = all.toString().trim();
            return o;
        }
    }

    /**
     * "restart [force]": fills o (restarted, refused, the code the new processes run). wantPatched: after an apply the
     * new processes must run the patched code (else it is a failure); after a remove the original is what is wanted.
     */
    private static void restart(AdbLocal a, String verb, boolean wantPatched, Outcome o, StringBuilder all) throws IOException {
        String out = run(a, verb, RESTART_MAX_MS);
        all.append(lines(out));
        if (out.contains("aa-unlock: refused aa-session")) {
            o.refusedSession = true;
            o.runsOriginal = true;
            return;
        }
        if (!endedOk(out, "restart")) { o.error = "restart: " + lastError(out); return; }
        o.restarted = true;
        String c = codeOf(out);
        // (no process lines: not back within 20 s; it loads what is mounted when it starts)
        o.code = c.isEmpty() ? "not-running" : c;
        if (wantPatched && "original".equals(c)) {
            o.runsOriginal = true;
            o.error = "the receiver still runs the original code after its restart";
            return;
        }
        o.runsOriginal = false;
        o.ok = true;
    }

    /**
     * Which code the receiver runs, from the script's "process <pid> code patched|original|none" lines: original if
     * any process runs it; else patched if any does; else none (not mapped yet); not-running; "" when not said.
     */
    static String codeOf(String out) {
        boolean patched = false, none = false, original = false, notRunning = false;
        for (String l : out.split("\n")) {
            l = l.trim();
            if (l.equals("aa-unlock: not-running") || l.startsWith("aa-unlock: not-running ")) notRunning = true;
            if (!l.startsWith("aa-unlock: process ")) continue;
            if (l.endsWith(" code original")) original = true;
            else if (l.endsWith(" code patched")) patched = true;
            else if (l.endsWith(" code none")) none = true;
        }
        return original ? "original" : patched ? "patched" : none ? "none" : notRunning ? "not-running" : "";
    }

    private static String run(AdbLocal a, String verb, long maxMs) throws IOException {
        return a.shell(Root.as(0, "sh " + REMOTE_SCRIPT + " " + verb + " 2>&1"), maxMs);
    }

    /** Writes the script in pieces (base64 has no quotes and no shell characters) and checks it before it is used. */
    private static void pushScript(AdbLocal a, Script s) throws IOException {
        String b64 = Base64.encodeToString(s.bytes, Base64.NO_WRAP);
        String tmp = REMOTE_SCRIPT + ".b64";
        a.shell("rm -f " + tmp + " " + REMOTE_SCRIPT + ".new", SMALL_MAX_MS);
        for (int i = 0; i < b64.length(); i += 2048) {
            a.shell("printf %s '" + b64.substring(i, Math.min(b64.length(), i + 2048)) + "' >> " + tmp, SMALL_MAX_MS);
        }
        String out = a.shell("base64 -d " + tmp + " > " + REMOTE_SCRIPT + ".new && rm -f " + tmp + " && chmod 644 " + REMOTE_SCRIPT + ".new"
                + " && [ \"$(sha256sum " + REMOTE_SCRIPT + ".new | cut -d ' ' -f 1)\" = " + s.sha256 + " ] && mv " + REMOTE_SCRIPT + ".new " + REMOTE_SCRIPT
                + " && echo pushed-ok", SMALL_MAX_MS);
        if (!out.contains("pushed-ok")) throw new IOException("the script could not be put on the head unit: " + out.trim());
    }

    static boolean endedOk(String out, String verb) { return out.contains("aa-unlock: done " + verb + " ok"); }

    static String lastError(String out) {
        String err = null;
        for (String l : out.split("\n")) if (l.startsWith("aa-unlock: error ")) err = l.substring(17).trim();
        if (err != null) return err;
        String t = out.trim();
        return t.isEmpty() ? "no answer" : t.length() > 300 ? t.substring(t.length() - 300) : t;
    }

    static String lines(String out) {
        StringBuilder b = new StringBuilder();
        for (String l : out.split("\n")) { l = l.trim(); if (l.startsWith("aa-unlock: ")) b.append(l.substring(11)).append('\n'); }
        return b.toString();
    }

    private static boolean listening(String host, int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), 500);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ facts (service thread)

    /** Whether the receiver's APK has something mounted on it, in Carkit's own mount table. */
    boolean probeMount() {
        String t = script.target;
        if (t.isEmpty()) return false;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream("/proc/self/mountinfo"), StandardCharsets.UTF_8))) {
            for (String l; (l = r.readLine()) != null; ) if (mountPointIs(l, t)) return true;
        } catch (IOException e) {
            return false;
        }
        return false;
    }

    static boolean mountPointIs(String mountinfoLine, String target) {
        String[] f = mountinfoLine.split(" ");
        return f.length > 4 && f[4].equals(target);
    }

    /** TRUE when the car's projection service or the receiver's TCP port says so; FALSE when neither does; null: cannot tell. */
    Boolean session() {
        Boolean p = projection == null ? null : projection.aaSession();
        Boolean t = tcpEstablished(script.aaPort);
        if (Boolean.TRUE.equals(p) || Boolean.TRUE.equals(t)) return true;
        if (p == null && t == null) return null;
        return false;
    }

    /** An established TCP connection on the port (Carkit targets Android 9, so /proc/net/tcp may be read). */
    static Boolean tcpEstablished(int port) {
        if (port <= 0) return null;
        boolean read = false;
        for (String file : new String[] { "/proc/net/tcp", "/proc/net/tcp6" }) {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.US_ASCII))) {
                read = true;
                for (String l; (l = r.readLine()) != null; ) if (tcpLineEstablished(l, port)) return true;
            } catch (IOException ignored) { }
        }
        return read ? Boolean.FALSE : null;
    }

    static boolean tcpLineEstablished(String line, int port) {
        String[] f = line.trim().split("\\s+");
        if (f.length < 4 || !"01".equals(f[3])) return false;
        int c = f[1].lastIndexOf(':');
        return c > 0 && f[1].substring(c + 1).equalsIgnoreCase(String.format(Locale.ROOT, "%04X", port));
    }

    // ------------------------------------------------------------------ the script

    static final class Script {
        byte[] bytes = new byte[0];
        String sha256 = "", target = "", pkg = "", variant = "", error = "";
        int aaPort;
    }

    private Script loadScript() {
        Script s;
        String b64 = settings.testScriptB64();
        try {
            byte[] b;
            if (!b64.isEmpty()) {
                b = Base64.decode(b64, Base64.DEFAULT);
            } else {
                try (InputStream in = context.getAssets().open("aa-unlock/aa-unlock.sh")) { b = readAll(in); }
            }
            s = parseScript(b);
            if (!b64.isEmpty()) s.variant += " (TEST script given over ADB)";
        } catch (IOException | IllegalArgumentException e) {
            s = new Script();
            s.error = String.valueOf(e);
        }
        if (s.error.isEmpty() != scriptError.isEmpty() || !s.error.equals(scriptError)) scriptError = s.error;
        return s;
    }

    private static final Pattern VAR = Pattern.compile("^(T|P|AAPORT)=\"?([^\"\\s]*)\"?\\s*$", Pattern.MULTILINE);
    private static final Pattern VARIANT = Pattern.compile("^# aa-unlock\\.sh (.*?):", Pattern.MULTILINE);

    static Script parseScript(byte[] b) {
        Script s = new Script();
        s.bytes = b;
        s.sha256 = sha256(b);
        String text = new String(b, StandardCharsets.UTF_8);
        Matcher m = VAR.matcher(text);
        while (m.find()) {
            switch (m.group(1)) {
                case "T": s.target = m.group(2); break;
                case "P": s.pkg = m.group(2); break;
                default: s.aaPort = parseInt(m.group(2), 0); break;
            }
        }
        Matcher v = VARIANT.matcher(text);
        if (v.find()) s.variant = v.group(1);
        if (!text.startsWith("#!/system/bin/sh")) s.error = "not a shell script";
        else if (!s.target.startsWith("/") || s.pkg.isEmpty()) s.error = "no target or package in it";
        else if (s.target.contains("'") || s.target.contains(" ")) s.error = "odd target";
        return s;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
        return o.toByteArray();
    }

    static String sha256(byte[] b) {
        try {
            StringBuilder h = new StringBuilder();
            for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) h.append(String.format(Locale.ROOT, "%02x", x & 0xff));
            return h.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int parseInt(String s, int otherwise) {
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return otherwise; }
    }

    private File keyDir() { return new File(context.getFilesDir(), "aa-unlock"); }

    // ------------------------------------------------------------------ for the screen and the status

    public boolean on() { return on; }
    public String state() { return state; }

    /** One line for the card. */
    public String summary() {
        String s = state;
        String what;
        switch (s) {
            case AaUnlockRules.OFF: what = mounted ? "off; the patch is still mounted" : "off"; break;
            case AaUnlockRules.STARTING: what = on ? "starting" : "off"; break;
            case AaUnlockRules.APPLYING: what = "being applied"; break;
            case AaUnlockRules.WAITING_AA: what = "patch ready; Android Auto restarts to use it as soon as no phone is connected"; break;
            case AaUnlockRules.ACTIVE: what = "active: Android Auto gets \"unrestricted\" from the car"; break;
            case AaUnlockRules.RETRY: {
                long in = Math.max(0, rules.retryAt() - System.currentTimeMillis()) / 1000;
                String err = rules.lastError();
                what = "trying again in " + (in >= 120 ? (in + 30) / 60 + " min" : in + " s") + (err.isEmpty() ? "" : ": " + err);
                break;
            }
            case AaUnlockRules.REMOVING: what = "being removed"; break;
            case AaUnlockRules.OFF_PENDING: what = "off; Android Auto keeps the patched code until this session ends"; break;
            default: what = s; break;
        }
        return what;
    }

    public JSONObject statusJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("on", on);
        o.put("state", state);
        o.put("summary", summary());
        o.put("mounted", mounted);
        o.put("loaded", rules.loaded());
        o.put("unloadOwed", rules.unloadOwed());
        Boolean s = aaSession;
        o.put("aaSession", s == null ? JSONObject.NULL : (Object) s);
        o.put("failures", rules.failures());
        o.put("refusals", rules.refusals());
        o.put("restartNotBefore", rules.restartNotBefore());
        o.put("retryAt", rules.retryAt());
        o.put("lastError", rules.lastError());
        o.put("receiverCode", receiverCode);
        o.put("forceOwed", rules.forceOwed());
        o.put("forcedFutile", rules.forcedFutile());
        o.put("lastForcedAt", rules.lastForcedAt());
        o.put("lastAction", lastAction);
        o.put("lastOutput", lastOutput);
        o.put("lastAt", lastAt);
        o.put("sessions", sessions);
        Script sc = script;
        o.put("target", sc == null ? "" : sc.target);
        o.put("scriptVariant", sc == null ? "" : sc.variant);
        o.put("scriptSha256", sc == null ? "" : sc.sha256);
        o.put("scriptError", scriptError);
        o.put("adbKey", keyLine);
        o.put("fingerprint", fingerprint);
        return o;
    }
}
