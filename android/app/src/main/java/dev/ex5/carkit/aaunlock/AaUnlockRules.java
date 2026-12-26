package dev.ex5.carkit.aaunlock;

/**
 * The rules of "Android Auto: passenger can type while driving" (0.6.6), with no Android in them (AaUnlockModule is
 * the Android side).
 *
 * What it does: while the switch is on, the car's Android Auto receiver (com.ecarx.android.auto) runs a patched copy
 * of its own APK that reports the driving status UNRESTRICTED to the phone. The copy is made on the head unit from its
 * own APK and bind-mounted over the original, as root, by a script that Carkit runs through the head unit's own adbd
 * (AdbLocal). Nothing in /system_ext is written; the mount is gone after every restart of the head unit, so Carkit
 * applies it again at every start, as early as it can. The car's gear, speed and everything else are reported to the
 * phone and to the car truthfully as before.
 *
 * The receiver only loads the patched code when its process starts, and on the car it is already running when
 * Carkit starts (the car's services start it as soon as Android user 10 is unlocked). So every APPLY is: mount (when
 * not mounted), ask the script which code the receiver's processes run, and restart the receiver when it runs the
 * original. Nobody has to ask for that again: while the switch is on, the module looks at the mount every few
 * seconds, applies again when it is gone, and after a failure tries again for ever (waits of 15 s, 30 s, 1, 2, then
 * 5 min each time).
 *
 * The restart and Android Auto sessions (a restart drops the phone's session; it reconnects by itself within a few
 * seconds):
 *   - when the person in the car confirmed it on the screen (switch on or off): at once, also during a session;
 *   - otherwise also during a session ("forced"), but at most one forced restart every FORCE_GAP_MS: at a head-unit
 *     start the first one is at once (it is the start of a drive, and the drive must not stay unpatched), and when the
 *     receiver is ever found running the original code again, the same. A forced restart after which the receiver
 *     still runs the original code is not repeated during sessions (it would only drop the phone again and again):
 *     the next restarts wait for a moment without a session, until one gives the patched code;
 *   - switched off without confirmation (only over ADB): the restart waits until no session runs.
 *
 * Facts it is given: the switch; whether the mount is there (Carkit sees it in its own mount table, no root needed);
 * whether an Android Auto session runs (TRUE, FALSE, or null = cannot be told); whether a session with adbd is running.
 * What it answers: the next thing to do, and when to look again.
 */
public final class AaUnlockRules {
    public static final String OFF = "off", STARTING = "starting", APPLYING = "applying", WAITING_AA = "waiting-aa", ACTIVE = "active",
            RETRY = "retry", REMOVING = "removing", OFF_PENDING = "off-waiting-aa";

    /** What to do now. APPLY: mount if needed, look which code the receiver runs, restart it when it runs the original. */
    public enum Action { NONE, APPLY, RESTART, REMOVE }

    /** After a failure: tries again after these waits; after the last one, again and again at the last wait. Never stops. */
    public static final long[] BACKOFF_MS = { 15_000, 30_000, 60_000, 120_000, 300_000 };
    /** While waiting for a session to end: looks this often (only Carkit's own checks; no adbd). */
    public static final long POLL_MS = 20_000;
    /**
     * After the script refused a restart because it saw a session that Carkit itself did not see (Carkit cannot always
     * tell): the next restart is not tried before these waits, so that adbd is not used every 20 s during a drive.
     */
    public static final long[] REFUSED_MS = { 20_000, 60_000, 120_000, 300_000, 600_000 };
    /** The first try after Carkit's start. */
    public static final long FIRST_DELAY_MS = 5_000;
    /** At most one forced restart (one that may drop an Android Auto session) in this time, unless confirmed on the screen. */
    public static final long FORCE_GAP_MS = 10 * 60_000;

    public static final class Facts {
        public boolean on;
        public boolean mounted;
        /** TRUE / FALSE / null: not known. */
        public Boolean aaSession;
        public boolean busy;
    }

    public static final class Decision {
        public final Action action;
        /** With APPLY or REMOVE: the receiver may be restarted now (APPLY: only if it runs the original code). */
        public final boolean restart;
        /** The restart may happen during an Android Auto session ("restart force"). */
        public final boolean force;
        /** When to look again (ms from now), 0 = not by itself (only when something changes, or the module's own look). */
        public final long lookAgainMs;
        Decision(Action action, boolean restart, boolean force, long lookAgainMs) {
            this.action = action; this.restart = restart; this.force = restart && force; this.lookAgainMs = lookAgainMs;
        }
        @Override public String toString() {
            return action + (restart ? (force ? "+restart(force)" : "+restart") : "") + (lookAgainMs > 0 ? " (again in " + lookAgainMs / 1000 + " s)" : "");
        }
    }

    /** What one session with adbd ended with (AaUnlockModule fills it from the script's lines). */
    public static final class Result {
        /** The script's steps ended ok (a restart refused because of a session is not a failure: refusedSession). */
        public boolean ok;
        /** The receiver was restarted (or was not running) after the change. */
        public boolean restarted;
        /** That restart was a forced one (also during a session). */
        public boolean forced;
        /** The script refused the restart: it saw a session. */
        public boolean refusedSession;
        /** After everything, a process of the receiver still runs the original code. */
        public boolean runsOriginal;
        /** The mount is there now. */
        public boolean mountedAfter;
        public String error = "";
    }

    // what is remembered for this start of the head unit
    private String state = STARTING;
    /** The receiver runs the patched code (seen by the script, or it was restarted / not running while mounted). */
    private boolean loaded;
    /** The switch went off while the receiver still runs the patched code: a restart is owed. */
    private boolean unloadOwed;
    /** Carkit started again in the same start of the head unit, or "Try again": ask the script once what runs. */
    private boolean verifyOwed;
    /** Confirmed on the screen: the next restart happens at once, also during a session. */
    private boolean forceOwed;
    /** A forced restart left the receiver on the original code: no more forced restarts until one works. */
    private boolean forcedFutile;
    private long lastForcedAt;
    private int failures;
    private long retryAt;
    private int refusals;
    private long restartNotBefore;
    private String lastError = "";
    private long now;
    /** Emulator tests only: the back-off waits divided by this (1 on the car). */
    private long testBackoffDivisor = 1;

    public void setTestBackoffDivisor(int d) { testBackoffDivisor = Math.max(1, d); }

    public String state() { return state; }
    public boolean loaded() { return loaded; }
    public boolean unloadOwed() { return unloadOwed; }
    public int failures() { return failures; }
    public long retryAt() { return retryAt; }
    public String lastError() { return lastError; }
    public int refusals() { return refusals; }
    public long restartNotBefore() { return restartNotBefore; }
    public boolean forceOwed() { return forceOwed; }
    public boolean forcedFutile() { return forcedFutile; }
    public long lastForcedAt() { return lastForcedAt; }

    /**
     * Carkit's start. A new start of the head unit: nothing remembered (the mount is gone, so is "loaded"). The same
     * start of the head unit: what was remembered, and one look at what the receiver runs (Carkit could not watch).
     */
    public void reset(boolean loaded, boolean unloadOwed, long lastForcedAt) {
        this.loaded = loaded;
        this.unloadOwed = unloadOwed;
        this.lastForcedAt = lastForcedAt;
        verifyOwed = loaded;
        forceOwed = false;
        forcedFutile = false;
        failures = 0;
        retryAt = 0;
        lastError = "";
        refusals = 0;
        restartNotBefore = 0;
        state = STARTING;
    }

    /** The switch was changed, or "Try again" was pressed: failures are forgiven, and the next APPLY looks again. */
    public void forgive() {
        failures = 0;
        retryAt = 0;
        lastError = "";
        refusals = 0;
        restartNotBefore = 0;
        forcedFutile = false;
        verifyOwed = true;
    }

    /** The person in the car confirmed on the screen that Android Auto restarts now (switch on or off). */
    public void confirmed() {
        forgive();
        forceOwed = true;
    }

    public Decision decide(Facts f, long now) {
        this.now = now;
        if (f.busy) return new Decision(Action.NONE, false, false, 0);
        boolean session = Boolean.TRUE.equals(f.aaSession);
        boolean holdRestart = restartNotBefore > now;     // the script saw a session lately
        boolean calm = !session && !holdRestart;          // a restart now drops no session that Carkit knows of
        if (!f.on) {
            verifyOwed = false;
            if (f.mounted) {
                if (waiting()) return retryLater();
                state = REMOVING;
                return new Decision(Action.REMOVE, forceOwed || calm, forceOwed, 0);
            }
            if (unloadOwed) {
                if (!forceOwed && session) { state = OFF_PENDING; return new Decision(Action.NONE, false, false, POLL_MS); }
                if (!forceOwed && holdRestart) { state = OFF_PENDING; return new Decision(Action.NONE, false, false, restartNotBefore - now); }
                if (waiting()) return retryLater();
                state = OFF_PENDING;
                return new Decision(Action.RESTART, true, forceOwed, 0);
            }
            forceOwed = false;
            state = OFF;
            return new Decision(Action.NONE, false, false, 0);
        }
        if (f.mounted && loaded && !verifyOwed) { state = ACTIVE; return new Decision(Action.NONE, false, false, 0); }
        if (waiting()) return retryLater();
        boolean force = forceAllowed();
        boolean restart = force || calm;
        if (f.mounted && !verifyOwed && !restart) {
            // mounted, but the receiver still runs the original code, and it may not be restarted now
            state = WAITING_AA;
            long again = session ? POLL_MS : restartNotBefore - now;
            if (!forcedFutile) again = Math.min(again, Math.max(1_000, lastForcedAt + FORCE_GAP_MS - now));
            return new Decision(Action.NONE, false, false, again);
        }
        state = APPLYING;
        if (!f.mounted) loaded = false;
        return new Decision(Action.APPLY, restart, force, 0);
    }

    private boolean forceAllowed() {
        return forceOwed || (!forcedFutile && (lastForcedAt == 0 || now - lastForcedAt >= FORCE_GAP_MS || now < lastForcedAt));
    }

    private boolean waiting() { return retryAt > now; }

    private Decision retryLater() {
        state = RETRY;
        return new Decision(Action.NONE, false, false, Math.max(1_000, retryAt - now));
    }

    /** The wait after the n-th failure in a row (1-based): the back-off, then its last step for ever. */
    public static long backoff(int n) {
        return BACKOFF_MS[Math.max(0, Math.min(n, BACKOFF_MS.length) - 1)];
    }

    /** What a session with adbd for `action` ended with. */
    public void onResult(Action action, Result r, long now) {
        this.now = now;
        if (r.forced && r.restarted) lastForcedAt = now;
        if (!r.ok && !r.refusedSession) {
            failures++;
            lastError = r.error == null ? "" : r.error;
            retryAt = now + Math.max(500, backoff(failures) / testBackoffDivisor);
            state = RETRY;
            if (r.forced && r.restarted && r.runsOriginal) { forcedFutile = true; forceOwed = false; }
            if (action == Action.APPLY) loaded = false;
            if (action == Action.REMOVE && !r.mountedAfter) {      // removed, only its restart failed: still owed
                if (loaded) unloadOwed = true;
                loaded = false;
            }
            return;
        }
        failures = 0;
        retryAt = 0;
        lastError = "";
        if (r.refusedSession) {
            refusals++;
            restartNotBefore = now + REFUSED_MS[Math.min(refusals, REFUSED_MS.length) - 1];
        } else if (r.restarted) {
            refusals = 0;
            restartNotBefore = 0;
        }
        switch (action) {
            case APPLY:
                verifyOwed = false;
                if (r.mountedAfter && !r.runsOriginal) {
                    loaded = true;
                    unloadOwed = false;
                    forceOwed = false;
                    forcedFutile = false;
                } else {
                    loaded = false;      // waits for a moment when it may restart the receiver
                }
                break;
            case RESTART:
                if (r.restarted) { unloadOwed = false; forceOwed = false; }
                break;
            case REMOVE:
                if (r.restarted) { unloadOwed = false; forceOwed = false; }
                else if (loaded) unloadOwed = true;
                loaded = false;
                break;
            default:
                break;
        }
    }
}
