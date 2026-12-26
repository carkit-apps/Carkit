package dev.ex5.carkit.unlock;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * "Press unlock twice on the key" (0.6.1 "Unlock again to stop charging"; 0.8.0 as now): two
 * presses of the key's unlock button in a row, within windowMs, ask for "Stop charging", whether the car was locked or
 * unlocked before the first. With nothing of Android in it (desk-tested in UnlockDetectorTest).
 *
 * 0.8.7, each press (found by UnlockDetector) is judged at once by its own line in the car's log:
 *   - LockSts other than lockStsUnlocked (1 on the EX5): a lock, the count starts again;
 *   - LockTrig other than TRIG_KEY (1): not the key's button, not counted (below);
 *   - else it counts. The second counted press within windowMs of the one before asks for "Stop charging" (it acts only when
 *     plugged in and charging: ChargeLimiter.manualStop says why not otherwise), and the count starts again, so a third press
 *     does not ask again.
 * The car reading locked at any time also starts the count again.
 * 0.8.0 to 0.8.6 judged a press 2 s later by the LockSts the car had then. Once the car locked and 2 s
 * later unlocked: the lock was counted as a press (by then the car read unlocked) and the unlock was the "second press".
 *
 * LockTrig, what made the car lock or unlock, in all the car's logs (59 "PAS_Byte225=3" lines, which come
 * with every lock or unlock from outside, so also without a button):
 *   1  presses of the button made on purpose, unlock and lock;
 *   9  only when leaving the car (locked, usage mode 1 at the same moment) or coming back to it (unlocked, out of mode 1), dozens
 *      of times; once lock, unlock and lock within 14 s. The car's own signal file calls it walking away;
 *   5  once: the car locked itself 46 s after an unlock by 9, no door opened. The file: the re-lock timer;
 *   2, 3, 4, 11: never with a B line, except one 2 (LockSts 2, the boot).
 * So only 1 is a press of the button. A line without LockTrig is judged by its LockSts alone.
 *
 * Why not "already unlocked before the press" (0.6.1 to 0.7.5): unlocked and pressed again
 * three times in a test, every press was refused as "the car reads locked", because DOOR_LOCK (0x16200B02) on this car is a
 * default the car never sends (every door 1, timestamp 0) while the press lines' own LockSts said 1 (unlocked).
 *
 * The lock state for a press line without LockSts: DOOR_LOCK, only when the car really sent it (a timestamp other than 0;
 * unlocked = any door reads 0); else the MCU log's newest LockSts.
 */
public final class UnlockRules {
    public static final long DEFAULT_WINDOW_MS = 10_000, MIN_WINDOW_MS = 3_000, MAX_WINDOW_MS = 20_000;
    /** LockTrig of the key's button. */
    public static final int TRIG_KEY = 1;
    /** LockSts on the EX5: 1 = unlocked, 3 = locked (the car's MCU log). */
    public static final int DEFAULT_LOCKSTS_UNLOCKED = 1;

    public static final int UNKNOWN = Integer.MIN_VALUE;

    public static final class Config {
        public boolean on = true;
        /** The second press must come within this of the first. */
        public long windowMs = DEFAULT_WINDOW_MS;
        /** The LockSts value that means unlocked. */
        public int lockStsUnlocked = DEFAULT_LOCKSTS_UNLOCKED;
    }

    public interface Host {
        long elapsed();
        void log(String line);
        /** The "Stop charging" action; answers with ChargeLimiter.M_*. */
        String stopCharging(String who);
    }

    private final Host host;
    private Config cfg;
    private final Map<Integer, Integer> doors = new HashMap<>();
    private boolean zeroStampLogged;
    private int lockSts = UNKNOWN;
    /** The presses counted so far (0 or 1), and the last one counted. */
    private int count;
    private UnlockDetector.Press counted;
    private String lastAction = "";
    private long lastActionAt;
    private int acted;

    public UnlockRules(Host host, Config cfg) { this.host = host; this.cfg = cfg; }

    public void setConfig(Config c) { cfg = c; }

    /**
     * A DOOR_LOCK value of one door (area), with the car's timestamp. A timestamp of 0 is a default the car never sent
     * (on the EX5 every door reads 1 that way, also unlocked): ignored.
     */
    public void onDoorLock(int area, int value, long timestamp) {
        if (timestamp == 0) {
            if (!zeroStampLogged) {
                zeroStampLogged = true;
                host.log("unlock: DOOR_LOCK of door " + area + " = " + value + " has no time stamp (never sent by the car): DOOR_LOCK is not used, LockSts is");
            }
            return;
        }
        Boolean was = doorsUnlocked();
        doors.put(area, value);
        Boolean now = doorsUnlocked();
        if (now != null && !now.equals(was)) {
            host.log("unlock: the car reads " + (now ? "UNLOCKED" : "LOCKED") + " by DOOR_LOCK (" + doorsText() + ")");
            if (!now) restart("the car reads locked");
        }
    }

    /** The connection to the car was lost: nothing is known about the locks any more. */
    public void onDisconnected() { doors.clear(); }

    /** The newest LockSts seen in the MCU log (by the MCU's tick). */
    public void onLockSts(int value) {
        if (value == lockSts) return;
        int was = lockSts;
        lockSts = value;
        host.log("unlock: LockSts " + sts(was) + " -> " + sts(value) + " (" + (value == cfg.lockStsUnlocked ? "unlocked" : "locked") + ")");
        if (value != cfg.lockStsUnlocked && doors.isEmpty()) restart("the car was locked");
    }

    /** null = not known. By DOOR_LOCK when the car sent it, else by LockSts. */
    public Boolean unlocked() {
        Boolean d = doorsUnlocked();
        if (d != null) return d;
        if (lockSts == UNKNOWN) return null;
        return lockSts == cfg.lockStsUnlocked;
    }

    private Boolean doorsUnlocked() {
        if (doors.isEmpty()) return null;
        for (int v : doors.values()) if (v == 0) return Boolean.TRUE;
        return Boolean.FALSE;
    }

    public void onPress(UnlockDetector.Press p) {
        if (!cfg.on) { host.log("unlock: press seen, but \"Press unlock twice on the key\" is off: nothing done"); return; }
        boolean own = p.lockSts != UNKNOWN;
        Boolean u = own ? Boolean.valueOf(p.lockSts == cfg.lockStsUnlocked) : unlocked();
        String by = own ? "its own LockSts " + p.lockSts : doorsUnlocked() != null ? "DOOR_LOCK (" + doorsText() + ")" : "LockSts " + sts(lockSts);
        String trig = p.lockTrig == UNKNOWN ? "" : ", LockTrig " + p.lockTrig;
        if (u == null) {
            restart(null);
            note("press not counted: the lock state is not known (no LockSts in the car's log yet)");
            return;
        }
        if (!u) {
            restart(null);
            note("not a press of unlock: the car locked (" + by + trig + "); the count starts again");
            return;
        }
        if (p.lockTrig != UNKNOWN && p.lockTrig != TRIG_KEY) {
            note("not counted: the car unlocked without the key's button (" + by + trig + "; the button is " + TRIG_KEY + ")");
            return;
        }
        if (count > 0 && counted != null && gapMs(counted, p) <= cfg.windowMs) {
            long gap = gapMs(counted, p);
            count = 0;
            counted = null;
            String r = host.stopCharging("the key's unlock button, pressed twice");
            acted++;
            note(String.format(Locale.US, "second press, %.1f s after the first (unlocked by %s): \"Stop charging\" answered %s; the count starts again", gap / 1000.0, by, r));
            return;
        }
        if (count > 0 && counted != null) {
            host.log(String.format(Locale.US, "unlock: %.1f s since the press before: more than %d s, so this is a first press again", gapMs(counted, p) / 1000.0, cfg.windowMs / 1000));
        }
        count = 1;
        counted = p;
        note("first press counted (unlocked by " + by + "): press unlock again within " + cfg.windowMs / 1000 + " s to stop charging");
    }

    /** Between two presses: by the MCU's tick when both lines have one, else by arrival. */
    static long gapMs(UnlockDetector.Press a, UnlockDetector.Press b) {
        if (a.mcuTick >= 0 && b.mcuTick >= 0) return Math.abs(b.mcuTick - a.mcuTick);
        return Math.abs(b.at - a.at);
    }

    private void restart(String why) {
        if (count > 0 && why != null) host.log("unlock: " + why + ": the count of presses starts again");
        count = 0;
        counted = null;
    }

    private void note(String s) {
        lastAction = s;
        lastActionAt = host.elapsed();
        host.log("unlock: " + s);
    }

    private String doorsText() {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<Integer, Integer> e : new java.util.TreeMap<>(doors).entrySet()) {
            if (b.length() > 0) b.append(", ");
            b.append("door ").append(e.getKey()).append(e.getValue() == 0 ? " unlocked" : e.getValue() == 1 ? " locked" : " " + e.getValue());
        }
        return b.toString();
    }

    private static String sts(int v) { return v == UNKNOWN ? "?" : String.valueOf(v); }

    public String lastAction() { return lastAction; }
    public long lastActionAt() { return lastActionAt; }
    public int acted() { return acted; }
    public int count() { return count; }

    public static long clampWindow(long ms) { return Math.max(MIN_WINDOW_MS, Math.min(MAX_WINDOW_MS, ms)); }
}
