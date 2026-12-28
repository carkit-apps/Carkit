package dev.ex5.carkit.look;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.SystemClock;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.ex5.carkit.aaunlock.AdbKey;
import dev.ex5.carkit.aaunlock.AdbLocal;
import dev.ex5.carkit.adb.AdbKeepModule;
import dev.ex5.carkit.adb.AdbLoans;
import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.Module;
import dev.ex5.carkit.core.Root;
import dev.ex5.carkit.trip.TripModule;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;

/**
 * Car appearance on the car (Carstick's CarLookCar, run by Carkit itself): the look's files are made in Carkit's own
 * folder, then, as root through the head unit's own adbd (the Android Auto patch's way: AdbLocal with Carkit's key,
 * adbd lent for the moment when it is off, su as root, core.Root), copied to /data/local/tmp/avmlook/ (checked by MD5)
 * and bind-mounted over the parking view's files in /vendor, which is never written. Then the parking view's service
 * (geely_aps) is restarted so that it reads them: that restarts the 360 view and the parking cameras for a few
 * seconds, so all of it only happens with the car in P (the gear from the car's vehicle service). The mounts end
 * when the head unit restarts: the car then has its own look again, unless "put this look back after every
 * restart" is on (off by default): then the look is put back once per start of the head unit, when the car is in P.
 * Everything goes to the log under "look".
 *
 * 0.8.4 (from the car's logs): the restart of the parking view's service follows RestartRules (P held for
 * 2 s, the car not ready by the MCU's usage mode); when they do not hold, the look is mounted and the restart is owed,
 * done at the next moment they hold for 5 s in the same start of the head unit. The put-back counts as done in a
 * start only when it worked, and is tried at most 3 times, 20 s apart. It takes the fast way when the files of the
 * last full apply are still on the head unit (the verify verb's MD5s): mount and restart only. adbd is always
 * borrowed (AdbLoans counts the loans: the Android Auto patch's give-back no longer switches it off under a copy).
 */
public final class LookModule implements Module {
    public static final String ACTION_APPLY = "dev.ex5.carkit.look.APPLY";
    public static final String ACTION_ORIGINAL = "dev.ex5.carkit.look.ORIGINAL";
    public static final String ACTION_SETTINGS = "dev.ex5.carkit.look.SETTINGS";
    /** Emulator only, from the shell (needs DUMP): --es imageDir|gear|adb|service <value>. */
    public static final String ACTION_TEST = "dev.ex5.carkit.look.TEST";
    public static final String EXTRA_LOOK = "look", EXTRA_WHO = "who";

    static final String PART = "look";
    static final String REMOTE_SCRIPT = "/data/local/tmp/carkit-look.sh";
    /** 0.8.4: the restart waits up to 5 s for the stop, 10 s for "running" and 30 s for the binder service. */
    static final long SMALL_MAX_MS = 30_000, COPY_MAX_MS = 240_000, RESTART_MAX_MS = 90_000, ADBD_WAIT_MS = 15_000;
    /** 0.8.4: how often the put-back and an owed restart are looked at while one is due (no I/O: the rules only). */
    static final long CHECK_MS = 1_000;

    private final Context context;
    private final Handler handler;
    private final AdbKeepModule adb;
    private final TripModule trip;
    private final LookSettings settings;
    /** 0.8.4: when the 360 view may be restarted, the put-back's tries, the owed restart. */
    private final RestartRules rules = new RestartRules();
    private boolean checkPlanned;
    private String lastNote = "";
    private ExecutorService worker;
    private boolean running;
    private BroadcastReceiver testReceiver;

    private String bootId = "";

    // what the screen shows (read from any thread)
    private volatile String busy = "", step = "", lastResult = "", lastWhat = "";
    private volatile boolean lastOk;
    private volatile long lastAt;
    private volatile int mountsSeen;
    /** 0.8.4: the last restart's times ("" = none in this run of Carkit), and whether the last apply took the fast way. */
    private volatile String lastRestart = "";
    private volatile boolean lastFast;

    private AdbLoans.Loan loan;

    public LookModule(Context context, Handler handler, AdbKeepModule adb, TripModule trip) {
        this.context = context;
        this.handler = handler;
        this.adb = adb;
        this.trip = trip;
        this.settings = new LookSettings(context);
    }

    // ------------------------------------------------------------------ Module

    @Override public void start() {
        running = true;
        worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "carkit-look"));
        bootId = readBootId();
        rules.boot(bootId);
        if (!bootId.isEmpty()) rules.restore(bootId.equals(settings.triesBoot()) ? settings.tries() : 0, bootId.equals(settings.owedBoot()));
        rules.setForcedGear(settings.testGear(), SystemClock.elapsedRealtime());
        mountsSeen = ownMounts();
        Look a = settings.applied();
        AppLog.write(PART, "started: last put on the car " + a.key() + (a.isOriginal() ? "" : bootId.equals(settings.appliedBoot()) ? " (in this start of the head unit)" : " (in an earlier start: the car has its own look again)")
                + "; put back after restarts " + (settings.auto() ? "ON" : "off") + "; look mounts seen by Carkit " + mountsSeen
                + (rules.owed() ? "; a restart of the 360 view is owed" : "") + (rules.tries() > 0 ? "; put-back tries failed in this start: " + rules.tries() : "")
                + (LookSettings.emulator() ? "; emulator (test settings count)" : ""));
        if (LookSettings.emulator()) registerTestReceiver();
        planCheck(CHECK_MS);
    }

    @Override public void stop() {
        running = false;
        handler.removeCallbacks(autoCheck);
        checkPlanned = false;
        if (testReceiver != null) { try { context.unregisterReceiver(testReceiver); } catch (RuntimeException ignored) { } testReceiver = null; }
        if (worker != null) worker.shutdownNow();
        if (loan != null) { adb.giveBackAdb(loan, "Car appearance (Carkit stopping)"); loan = null; }
    }

    @Override public void onVhalConnected() { }
    @Override public void onVhalDisconnected(String why) { }

    @Override public void onValues(List<Proto.PropValue> values) {
        long now = SystemClock.elapsedRealtime();
        for (Proto.PropValue v : values) {
            if (v.prop != Vhal.CURRENT_GEAR && v.prop != Vhal.GEAR_SELECTION) continue;
            rules.onGear(v.prop == Vhal.CURRENT_GEAR, v.hasInt() ? v.ints.get(0) : RestartRules.UNKNOWN, v.status, now);
        }
        // the live usage mode, as the trip module read it from the MCU log (it runs before this module)
        if (trip != null && trip.rules() != null) rules.onUsage(trip.rules().usage(), now);
        if (due()) planCheck(CHECK_MS);
    }

    @Override public boolean onCommand(Intent intent) {
        String a = intent.getAction();
        String who = intent.getStringExtra(EXTRA_WHO);
        if (who == null) who = "the screen";
        if (ACTION_APPLY.equals(a)) {
            Look l = Look.parse(intent.getStringExtra(EXTRA_LOOK));
            if (l.isOriginal()) original(who); else apply(l, who, false);
            return true;
        }
        if (ACTION_ORIGINAL.equals(a)) { original(who); return true; }
        if (ACTION_SETTINGS.equals(a)) {
            AppLog.write(PART, "put back after restarts " + (settings.auto() ? "ON" : "off") + " (" + who + ")");
            planCheck(0);
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ facts

    /** The gear: "P", "R", "N", "D", or "" when not known (on the emulator a test gear may stand in). */
    public String gear() { return rules.gear(); }

    public boolean inP() { return rules.inP(); }

    /** What the parking view has now: the look put on in this start of the head unit, else the car's own. */
    public Look onCar() {
        Look a = settings.applied();
        if (a.isOriginal()) return a;
        return bootId.equals(settings.appliedBoot()) ? a : Look.ORIGINAL;
    }

    public boolean busy() { return !busy.isEmpty(); }

    /** How many look mounts Carkit's own mount table showed at the last look (also a look put on by Carstick). */
    public int mountsSeen() { return mountsSeen; }

    private String imageDir() { return imageDir(settings); }

    /** The parking view's image folder (on the emulator a test copy may stand in). */
    public static String imageDir(LookSettings s) {
        String t = s.testImageDir();
        return t.isEmpty() ? LookScript.IMAGE_DIR : t;
    }

    private String service() {
        String t = settings.testService();
        return t.isEmpty() ? LookScript.SERVICE : t;
    }

    /** 0.8.4: the binder service waited for after the restart ("" = none). */
    private String binder() {
        String t = settings.testBinder();
        return t.isEmpty() ? LookScript.BINDER : t.equals("-") ? "" : t;
    }

    public static String readBootId() {
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/sys/kernel/random/boot_id"))) {
            String s = r.readLine();
            return s == null ? "" : s.trim();
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }

    /** How many of the look's targets Carkit's own mount table shows mounted over. */
    private int ownMounts() {
        Map<String, String> t = LookScript.targets(imageDir());
        int n = 0;
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/self/mounts"))) {
            for (String line; (line = r.readLine()) != null; ) {
                String[] f = line.split(" ");
                if (f.length > 1 && t.containsValue(f[1])) n++;
            }
        } catch (IOException | RuntimeException ignored) { }
        return n;
    }

    // ------------------------------------------------------------------ apply, original (service thread)

    private final Runnable autoCheck = this::autoCheck;

    private void planCheck(long ms) {
        if (!running || checkPlanned) return;
        checkPlanned = true;
        handler.postDelayed(autoCheck, ms);
    }

    /** A put-back is still to be done in this start of the head unit (whatever the gear). */
    private boolean putBackPending() {
        if (!settings.auto() || bootId.isEmpty()) return false;
        Look a = settings.applied();
        if (a.isOriginal()) return false;
        if (bootId.equals(settings.appliedBoot())) return false;          // (on: put on in this start)
        return !rules.capped();
    }

    private boolean due() { return running && !Root.refused() && (putBackPending() || (rules.owed() && !rules.capped())); }

    /** Logs a waiting line once, not every second. */
    private void note(String line) {
        if (line.equals(lastNote)) return;
        lastNote = line;
        AppLog.write(PART, line);
    }

    /**
     * "Put this look back after every restart" (once per start of the head unit, in P), and the owed restart of the
     * 360 view. Looked at every CHECK_MS while one is due (and at each gear value).
     */
    private void autoCheck() {
        checkPlanned = false;
        if (!running || Root.refused()) return;
        long now = SystemClock.elapsedRealtime();
        if (busy()) { if (due()) planCheck(CHECK_MS); return; }
        if (rules.owed()) {
            if (rules.capped()) { note("restart of the 360 view owed, but " + RestartRules.MAX_TRIES + " tries failed in this start of the head unit: not tried again until the next start"); return; }
            if (rules.owedDue(now)) { lastNote = ""; restartOwed(); return; }
            String why = !rules.mayTry(now) ? "the next try at the earliest " + ((rules.nextTryAt() - now + 999) / 1000) + " s from now" : rules.whyNotOwed(now);
            note("restart of the 360 view owed: waits (" + why + ")");
            planCheck(CHECK_MS);
            return;
        }
        if (!putBackPending()) return;
        Look a = settings.applied();
        if (!rules.mayTry(now)) { note("put back after the restart: try " + (rules.tries() + 1) + " of " + RestartRules.MAX_TRIES + " waits " + RestartRules.RETRY_MS / 1000 + " s"); planCheck(CHECK_MS); return; }
        if (!rules.pHeld(now, RestartRules.P_STABLE_MS)) {
            note("put back after the restart: waits for P held " + RestartRules.P_STABLE_MS / 1000 + " s (gear " + (gear().isEmpty() ? "not known" : gear()) + ")");
            planCheck(CHECK_MS);
            return;
        }
        lastNote = "";
        apply(a, "put back after the restart", true);
    }

    private boolean refuse(String what, String who) {
        if (Root.refused()) { done(what, false, new Root.Refused(Root.said()).getMessage()); return true; }
        if (busy()) { AppLog.write(PART, what + " (" + who + "): refused, busy with " + busy); return true; }
        if (!inP()) {
            String g = gear();
            done(what, false, g.isEmpty() ? "The gear is not known yet. Shift to P first" : "Shift to P first (the car is in " + g + ")");
            return true;
        }
        return false;
    }

    private void apply(final Look look, String who, boolean auto) {
        String what = (auto ? "put back " : "apply ") + look.key();
        if (refuse(what, who)) return;
        // 0.8.4: the put-back takes the fast way when the files of the last full apply of this look may still be there
        final boolean fast = auto && look.key().equals(settings.carFilesLook()) && !settings.carFilesMd5().isEmpty();
        String why = rules.whyNot(SystemClock.elapsedRealtime());
        AppLog.write(PART, what + " (" + who + "), gear " + gear() + ", usage mode " + usageText() + (auto ? ", try " + (rules.tries() + 1) + " of " + RestartRules.MAX_TRIES : "")
                + (fast ? ", the files of the last apply may still be on the head unit (checked first)" : "")
                + "; the 360 view " + (why == null ? "may be restarted now" : "may not be restarted now (" + why + "): mounted, the restart owed"));
        go("apply", what, auto, s -> runApply(s, look, fast));
    }

    private void original(String who) {
        String what = "back to original";
        if (refuse(what, who)) return;
        AppLog.write(PART, what + " (" + who + "), gear " + gear() + ", usage mode " + usageText());
        go("original", what, false, this::runOriginal);
    }

    /** 0.8.4: the owed restart of the 360 view, now that the rules hold. Counted as a try of the put-back. */
    private void restartOwed() {
        String what = "restart the 360 view (owed)";
        AppLog.write(PART, what + ", gear " + gear() + " held, usage mode " + usageText() + " (not ready), try " + (rules.tries() + 1) + " of " + RestartRules.MAX_TRIES);
        go("restart", what, true, s -> restart(s, "The look was already in place"));
    }

    private String usageText() {
        int u = rules.usage();
        return u == RestartRules.UNKNOWN ? "not known" : u + (u == RestartRules.UM_READY ? " (ready)" : "");
    }

    private interface Job { String run(Session s) throws Failure, IOException; }

    private static final class Failure extends Exception {
        Failure(String why) { super(why); }
    }

    private void go(String kind, final String what, final boolean counted, final Job job) {
        busy = kind;
        step = "Starting";
        final String host;
        final int port;
        String test = settings.testAdb();
        if (!test.isEmpty() && test.lastIndexOf(':') > 0) {
            host = test.substring(0, test.lastIndexOf(':'));
            int p;
            try { p = Integer.parseInt(test.substring(test.lastIndexOf(':') + 1)); } catch (NumberFormatException e) { p = adb.adbdPort(); }
            port = p;
        } else {
            host = "127.0.0.1";
            port = adb.adbdPort();
        }
        // 0.8.4: always a loan, also when adbd answers already (it may be the Android Auto patch's loan, which could
        // end in the middle of the copy); adb_enabled goes back only when the last loan closes.
        loan = adb.borrowAdb("Car appearance");
        if (loan == null) {
            done(what, false, "Carkit could not switch the head unit's ADB on for a moment (permission WRITE_SECURE_SETTINGS?)");
            if (counted) tried(false);
            return;
        }
        worker.execute(() -> {
            boolean ok = false;
            String said;
            try (Session s = new Session(host, port)) {
                said = job.run(s);
                ok = true;
            } catch (Failure e) {
                said = e.getMessage();
            } catch (Root.Refused e) {
                said = e.getMessage();
            } catch (AdbLocal.AuthRefused e) {
                said = "the head unit's ADB does not know Carkit's key: allow it from a computer (tools\\aa-unlock.ps1 authorize-carkit)";
            } catch (IOException e) {
                said = "the head unit's ADB (" + host + ":" + port + "): " + e.getMessage();
            } catch (RuntimeException | OutOfMemoryError e) {
                said = "unexpected: " + e;
            } finally {
                Originals.deleteTree(outDir());
            }
            final boolean fine = ok;
            final String text = said;
            handler.post(() -> {
                if (loan != null) { adb.giveBackAdb(loan, "Car appearance"); loan = null; }
                mountsSeen = ownMounts();
                done(what, fine, text);
                if (counted) tried(fine);
                else if (fine && rules.tries() > 0) { rules.succeeded(); settings.setTries(bootId, 0); }   // done by hand: the count starts again
                if (due()) planCheck(CHECK_MS);
            });
        });
    }

    /** 0.8.4: a put-back (or owed restart) worked or failed: "done in this start" only on success; else up to MAX_TRIES. */
    private void tried(boolean ok) {
        long now = SystemClock.elapsedRealtime();
        if (ok) {
            rules.succeeded();
            settings.setTries(bootId, 0);
            if (settings.auto()) settings.setAutoBoot(bootId);
            return;
        }
        rules.failed(now);
        settings.setTries(bootId, rules.tries());
        AppLog.write(PART, rules.capped()
                ? "put back: " + RestartRules.MAX_TRIES + " tries failed in this start of the head unit: not tried again until the next start"
                : "put back: try " + rules.tries() + " of " + RestartRules.MAX_TRIES + " failed: again in " + RestartRules.RETRY_MS / 1000 + " s at the earliest (when the rules hold)");
    }

    private void done(String what, boolean ok, String text) {
        busy = "";
        step = "";
        lastOk = ok;
        lastResult = text;
        lastWhat = what;
        lastAt = System.currentTimeMillis();
        AppLog.write(PART, what + ": " + (ok ? "ok: " : "FAILED: ") + text + "; look mounts seen by Carkit " + mountsSeen);
    }

    // ------------------------------------------------------------------ the work (worker thread)

    private File lookDir() { return new File(context.getFilesDir(), "look"); }
    private File outDir() { return new File(lookDir(), "out"); }

    private void step(String s) {
        step = s;
        AppLog.write(PART, "  " + s);
    }

    private String runApply(Session s, Look look, boolean fast) throws Failure, IOException {
        lastFast = false;
        if (fast) {
            step("Checking the look's files on the head unit");
            Map<String, String> want = settings.carFilesMd5();
            String v = s.run("verify", SMALL_MAX_MS);
            if (LookScript.verified(v, want)) {
                lastFast = true;
                AppLog.write(PART, "  the " + want.size() + " files of the last apply are still on the head unit (their MD5s match): nothing made, nothing copied");
                step("Putting the look in place");
                String mo = s.run("mount", SMALL_MAX_MS);
                int ok = LookScript.with(mo, "mounted").size();
                if (ok != want.size()) {
                    s.run("unmount", SMALL_MAX_MS);
                    throw new Failure("the look could not be put in place (" + ok + " of " + want.size() + " files), so it was taken off again: " + tail(mo));
                }
                settings.setApplied(look, bootId);
                return restart(s, "The look is in place (its files were still on the head unit)");
            }
            AppLog.write(PART, "  the files on the head unit are not those of the last apply (" + LookScript.sums(v).size() + " found, " + want.size() + " expected, or other MD5s): the full apply");
        }
        step("Reading the car's own files");
        Originals o = originals(s);
        ExecutorService pool = Rows.pool();
        LookFiles.Made made;
        long t0 = SystemClock.elapsedRealtime();
        try {
            made = LookFiles.make(look, o, name -> context.getAssets().open("look/sleigh/" + name), outDir(), pool, this::step);
        } finally {
            pool.shutdownNow();
        }
        long bytes = 0;
        for (String n : made.md5.keySet()) bytes += new File(outDir(), n).length();
        AppLog.write(PART, "  made " + made.md5.size() + " files, " + (bytes / 1024 / 1024) + " MB, in " + (SystemClock.elapsedRealtime() - t0) / 1000 + " s (heap: " + (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1024 / 1024 + " MB used of " + Runtime.getRuntime().maxMemory() / 1024 / 1024 + ")");
        // Carkit's folder must let root's cat in (root can anyway; the shell user as well, for checking by hand)
        //noinspection ResultOfMethodCallIgnored
        outDir().setExecutable(true, false);
        //noinspection ResultOfMethodCallIgnored
        lookDir().setExecutable(true, false);

        step("Taking the earlier look off");
        String un = s.run("unmount", SMALL_MAX_MS);
        if (!LookScript.done(un) || !LookScript.with(un, "still-mounted").isEmpty()) throw new Failure("an earlier look could not be taken off: " + tail(un));
        step("Copying the look");
        settings.setCarFiles(null, null);      // (the files there change now)
        String cp = s.run("copy " + outDir().getAbsolutePath(), COPY_MAX_MS);
        Map<String, String> sums = LookScript.sums(cp);
        for (Map.Entry<String, String> e : made.md5.entrySet()) {
            if (!e.getValue().equals(sums.get(e.getKey()))) {
                s.run("clean", SMALL_MAX_MS);
                throw new Failure(e.getKey() + " did not arrive intact (its checksum differs); nothing was changed: " + tail(cp));
            }
        }
        settings.setCarFiles(look, sums);      // 0.8.4: for the fast put-back after the next restart of the head unit
        step("Putting the look in place");
        String mo = s.run("mount", SMALL_MAX_MS);
        int ok = LookScript.with(mo, "mounted").size();
        if (ok != made.md5.size()) {
            s.run("unmount", SMALL_MAX_MS);
            throw new Failure("the look could not be put in place (" + ok + " of " + made.md5.size() + " files), so it was taken off again: " + tail(mo));
        }
        settings.setApplied(look, bootId);
        return restart(s, "The look is in place");
    }

    private String runOriginal(Session s) throws Failure, IOException {
        step("Taking the look off");
        String un = s.run("unmount", SMALL_MAX_MS);
        if (!LookScript.done(un) || !LookScript.with(un, "still-mounted").isEmpty()) throw new Failure("the look could not be taken off: " + tail(un));
        boolean hadAny = !LookScript.with(un, "unmounted").isEmpty();
        s.run("clean", SMALL_MAX_MS);
        settings.setCarFiles(null, null);
        settings.setApplied(Look.ORIGINAL, "");
        if (!hadAny) return "The car already had its own look (nothing was mounted)";
        return restart(s, "The look is off");
    }

    /**
     * The parking view's service restarted, only when RestartRules hold (looked at again here, right before the stop,
     * on the worker); otherwise the restart is owed. Checked that it is running again, and that its binder service is
     * there (read only).
     */
    private String restart(Session s, String done) throws Failure, IOException {
        String why = rules.whyNot(SystemClock.elapsedRealtime());
        if (why != null) {
            owe(true);
            AppLog.write(PART, "  the 360 view is NOT restarted now (" + why + "): the restart is owed, done when the car is in P and not ready for "
                    + RestartRules.OWED_STABLE_MS / 1000 + " s in this start of the head unit");
            return done + "; the 360 view shows it after its restart, which waits until the car is in P and not ready (now: " + why + ")";
        }
        step("Restarting the 360 view");
        String b = binder();
        long t0 = SystemClock.elapsedRealtime();
        String r = s.run("restart " + service() + (b.isEmpty() ? "" : " " + b), RESTART_MAX_MS);
        String state = LookScript.service(r);
        if (state.equals("no-service")) { owe(false); return done + " (there is no " + service() + " service here, so nothing was restarted)"; }
        String stopAt = LookScript.word(r, "stop-at"), startAt = LookScript.word(r, "start-at"), runAt = LookScript.word(r, "running-at");
        String binderWord = LookScript.word(r, "binder"), binderAt = LookScript.binderAt(r);
        lastRestart = "stop " + stopAt + " s, start " + startAt + " s, running " + runAt + " s" + (b.isEmpty() ? "" : ", " + b + " " + binderWord + " " + binderAt + " s")
                + " (head unit uptime); " + down(stopAt, b.isEmpty() || !"found".equals(binderWord) ? runAt : binderAt) + "; the command took " + (SystemClock.elapsedRealtime() - t0) + " ms";
        AppLog.write(PART, "  restart: " + lastRestart);
        if (!state.equals("running")) {
            owe(true);      // (tried again under the rules, as a put-back's try)
            throw new Failure("the 360 view's service is not running again after the restart (" + (state.isEmpty() ? "no answer" : state) + "). "
                    + "Try Back to original; a restart of the car always brings its own look back");
        }
        owe(false);
        if (!b.isEmpty() && !"found".equals(binderWord))
            AppLog.write(PART, "  WARNING: the service runs, but " + b + " did not answer within 30 s of its start");
        return done + " and the 360 view was restarted (" + down(stopAt, runAt) + ")";
    }

    private void owe(boolean on) {
        rules.setOwed(on);
        settings.setOwedBoot(on ? bootId : "");
    }

    /** "down 2.3 s" from two uptimes, or "" when one is missing. */
    static String down(String from, String to) {
        try {
            double d = Double.parseDouble(to) - Double.parseDouble(from);
            return String.format(java.util.Locale.US, "down %.1f s", d);
        } catch (NumberFormatException | NullPointerException e) {
            return "down ? s";
        }
    }

    /** The car's files a look is made from, kept in Carkit's folder (read from the car the first time). */
    private Originals originals(Session s) throws Failure, IOException {
        Originals o = new Originals(new File(lookDir(), "originals"));
        if (o.complete() && o.problem() == null) return o;
        if (ownMounts() > 0 || !onCar().isOriginal())
            throw new Failure("a look is on the car, so it hands out that look's files rather than its own. Use Back to original first");
        final String image = imageDir();
        String why = o.copyFrom(name -> new FileInputStream(LookScript.originalPath(image, name)));
        if (why == null) { AppLog.write(PART, "  the car's own files read and kept"); return o; }
        AppLog.write(PART, "  the car's own files could not be read directly (" + why + "): reading them as root");
        File from = new File(lookDir(), "fromcar");
        Originals.deleteTree(from);
        if (!from.mkdirs()) throw new Failure("Carkit's folder " + from + " could not be made");
        StringBuilder cmd = new StringBuilder();
        for (String n : Originals.NAMES) cmd.append("cat ").append(LookScript.originalPath(image, n)).append(" > ").append(from.getAbsolutePath()).append('/').append(n).append(" && ");
        cmd.append("chmod 644 ").append(from.getAbsolutePath()).append("/* && echo read-ok");
        String out = s.adb().shell(Root.as(0, "sh -c '" + cmd + "' 2>&1"), COPY_MAX_MS);
        try {
            if (!out.contains("read-ok")) throw new Failure("the car's own files could not be read, also not as root: " + tail(out));
            why = o.copyFrom(Originals.folder(from));
            if (why != null) throw new Failure("the car's own files are not the ones Car appearance was made for: " + why);
            AppLog.write(PART, "  the car's own files read as root and kept");
            return o;
        } finally {
            Originals.deleteTree(from);
        }
    }

    static String tail(String s) {
        s = s == null ? "" : s.trim().replace('\n', ';');
        return s.isEmpty() ? "no answer" : s.length() > 300 ? "..." + s.substring(s.length() - 300) : s;
    }

    /** One connection to adbd for one piece of work; the script is put on the head unit once per connection. */
    private final class Session implements AutoCloseable {
        final String host;
        final int port;
        AdbLocal a;
        boolean pushed;

        Session(String host, int port) { this.host = host; this.port = port; }

        AdbLocal adb() throws IOException {
            if (a != null) return a;
            AdbKey key = null;
            try {
                File dir = new File(context.getFilesDir(), "aa-unlock");     // the key the laptop authorises (shared with the Android Auto patch)
                key = AdbKey.loadIfThere(dir);
                if (key == null) key = AdbKey.loadOrCreate(dir);
            } catch (IOException | java.security.GeneralSecurityException | RuntimeException e) {
                AppLog.write(PART, "Carkit's ADB key could not be loaded (" + e + "): trying without");
            }
            long until = SystemClock.elapsedRealtime() + ADBD_WAIT_MS;
            while (!listening(host, port) && SystemClock.elapsedRealtime() < until) {
                try { Thread.sleep(500); } catch (InterruptedException e) { throw new IOException("stopped"); }
            }
            a = AdbLocal.connect(host, port, key, 10_000);
            Root.need(a);
            return a;
        }

        String run(String verb, long maxMs) throws IOException {
            AdbLocal x = adb();
            if (!pushed) { pushScript(x, LookScript.text(imageDir())); pushed = true; }
            String out = x.shell(Root.as(0, "sh " + REMOTE_SCRIPT + " " + verb + " 2>&1"), maxMs);
            AppLog.write(PART, "  $ " + verb + " -> " + tail(out));
            return out;
        }

        @Override public void close() { if (a != null) a.close(); }
    }

    /** Writes the script in pieces (base64 has no quotes and no shell characters) and checks it before it is used. */
    private static void pushScript(AdbLocal a, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        String sha;
        try { sha = LookFiles.hex(MessageDigest.getInstance("SHA-256").digest(bytes)); } catch (java.security.NoSuchAlgorithmException e) { throw new IOException(e); }
        String have = a.shell("sha256sum " + REMOTE_SCRIPT + " 2>/dev/null", SMALL_MAX_MS).trim();
        if (have.startsWith(sha)) return;
        String b64 = Base64.getEncoder().encodeToString(bytes);
        String tmp = REMOTE_SCRIPT + ".b64";
        a.shell("rm -f " + tmp + " " + REMOTE_SCRIPT + ".new", SMALL_MAX_MS);
        for (int i = 0; i < b64.length(); i += 2048) a.shell("printf %s '" + b64.substring(i, Math.min(b64.length(), i + 2048)) + "' >> " + tmp, SMALL_MAX_MS);
        String out = a.shell("base64 -d " + tmp + " > " + REMOTE_SCRIPT + ".new && rm -f " + tmp + " && chmod 644 " + REMOTE_SCRIPT + ".new"
                + " && [ \"$(sha256sum " + REMOTE_SCRIPT + ".new | cut -d ' ' -f 1)\" = " + sha + " ] && mv " + REMOTE_SCRIPT + ".new " + REMOTE_SCRIPT
                + " && echo pushed-ok", SMALL_MAX_MS);
        if (!out.contains("pushed-ok")) throw new IOException("the script could not be put on the head unit: " + out.trim());
    }

    private static boolean listening(String host, int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), 500);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ the emulator's test settings

    private void registerTestReceiver() {
        testReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                for (String k : new String[] { "imageDir", "gear", "adb", "service", "binder", "su" })
                    if (i.hasExtra(k)) settings.setTest(k, i.getStringExtra(k));
                if (i.hasExtra("su")) Root.init(context);
                rules.setForcedGear(settings.testGear(), SystemClock.elapsedRealtime());
                AppLog.write(PART, "test settings (emulator): imageDir " + settings.testImageDir() + ", gear " + settings.testGear()
                        + ", adb " + settings.testAdb() + ", service " + settings.testService() + ", binder " + settings.testBinder());
                String todo = i.getStringExtra("do");     // "apply:<look key>", "original", "auto:on|off", "reboot:<id>"
                if (todo != null && todo.startsWith("apply:")) onCommand(new Intent(ACTION_APPLY).putExtra(EXTRA_LOOK, todo.substring(6)).putExtra(EXTRA_WHO, "the shell (emulator test)"));
                else if ("original".equals(todo)) onCommand(new Intent(ACTION_ORIGINAL).putExtra(EXTRA_WHO, "the shell (emulator test)"));
                else if (todo != null && todo.startsWith("auto:")) { settings.setAuto(todo.endsWith(":on")); onCommand(new Intent(ACTION_SETTINGS).putExtra(EXTRA_WHO, "the shell (emulator test)")); }
                else if (todo != null && todo.startsWith("reboot:")) {
                    // 0.8.4: stands in for a new start of the head unit (its mounts gone): a new boot id for Carkit
                    bootId = todo.substring(7);
                    rules.boot(bootId);
                    lastNote = "";
                    AppLog.write(PART, "test (emulator): a new start of the head unit, boot id " + bootId);
                    planCheck(0);
                }
                else planCheck(0);
            }
        };
        context.registerReceiver(testReceiver, new IntentFilter(ACTION_TEST), android.Manifest.permission.DUMP, handler);
    }

    // ------------------------------------------------------------------ status

    public JSONObject statusJson() throws JSONException {
        JSONObject o = new JSONObject();
        Look a = settings.applied(), now = onCar();
        o.put("onCar", now.key());
        o.put("onCarText", now.describe());
        o.put("applied", a.key());
        o.put("auto", settings.auto());
        o.put("busy", busy);
        o.put("step", step);
        o.put("gear", gear());
        o.put("lastWhat", lastWhat);
        o.put("lastResult", lastResult);
        o.put("lastOk", lastOk);
        o.put("lastAt", lastAt);
        o.put("mountsSeen", mountsSeen);
        // 0.8.4
        String why = rules.whyNot(SystemClock.elapsedRealtime());
        o.put("usageMode", rules.usage() == RestartRules.UNKNOWN ? JSONObject.NULL : rules.usage());
        o.put("restartWhyNot", why == null ? "" : why);
        o.put("restartOwed", rules.owed());
        o.put("tries", rules.tries());
        o.put("lastRestart", lastRestart);
        o.put("lastFast", lastFast);
        o.put("carFilesLook", settings.carFilesLook());
        o.put("adbLoans", adb.adbLoans());
        o.put("bootId", bootId);
        o.put("originalsKept", new Originals(new File(lookDir(), "originals")).complete());
        return o;
    }
}
