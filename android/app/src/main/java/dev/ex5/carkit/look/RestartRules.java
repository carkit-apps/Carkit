package dev.ex5.carkit.look;

import java.util.Locale;

/**
 * 0.8.4: when the parking view's service (geely_aps) may be restarted, and the put-back's tries. Plain Java (desk
 * test: RestartRulesTest). The service loads the 3D car only when it starts, so a look needs that restart; it stops
 * the 360 view and the parking cameras for a few seconds. All of these must hold, looked at on the service's thread
 * and again on the worker right before the stop:
 *
 *   - gear P, held for at least P_STABLE_MS: from CURRENT_GEAR, or GEAR_SELECTION, whichever is AVAILABLE (status 0;
 *     with the car off CURRENT_GEAR is UNAVAILABLE and only GEAR_SELECTION is available). Unknown is not P;
 *   - the car not ready: the live usage mode from the MCU log (the trip module reads it; 13 = ready to drive). The
 *     vehicle service's own usage mode (0x2140751C) is not used (trip.UsageCheck).
 *     Unknown is not "not ready".
 *
 * When they do not hold while a look is to be put back, the look is mounted anyway and the restart is owed: it is
 * done at the next moment they hold for OWED_STABLE_MS (P and not ready) in the same start of the head unit. Never
 * while ready or in R, D or N.
 *
 * The put-back is tried at most MAX_TRIES times per start of the head unit, RETRY_MS apart; only a success counts as
 * "done in this start".
 */
public final class RestartRules {
    public static final long P_STABLE_MS = 2_000;
    public static final long OWED_STABLE_MS = 5_000;
    public static final long RETRY_MS = 20_000;
    public static final int MAX_TRIES = 3;
    /** The MCU's usage mode "driving": the car is ready to drive. */
    public static final int UM_READY = 13;
    public static final int UNKNOWN = Integer.MIN_VALUE;
    /** VehiclePropertyStatus AVAILABLE. */
    public static final int AVAILABLE = 0;
    /** Android's VehicleGear for P. */
    public static final int GEAR_P = 4;

    private int current = UNKNOWN, selected = UNKNOWN;   // the gear properties' values while AVAILABLE
    private String forced = "";                            // the emulator's test gear ("" = the car's)
    private String gear = "";
    private long gearSince;
    private int usage = UNKNOWN;
    private long notReadySince = -1;                      // since when the car is known not ready (-1: it is not)
    private Boolean avmShowing;                            // optional; null = not known (then not in the way)

    private String boot = "";
    private int tries;
    private long nextTryAt;
    private boolean owed;

    // ------------------------------------------------------------------ facts

    /**
     * A gear value from the car.
     *
     * @param current true for CURRENT_GEAR, false for GEAR_SELECTION
     * @param value   Android's VehicleGear (4 = P), or UNKNOWN when the value had no number
     * @param status  the value's status (0 = AVAILABLE; otherwise the value is not used)
     */
    public synchronized void onGear(boolean current, int value, int status, long now) {
        int v = status == AVAILABLE ? value : UNKNOWN;
        if (current) this.current = v; else this.selected = v;
        settle(now);
    }

    /** The emulator's test gear: "P", "D", ... ("" = the car's again). */
    public synchronized void setForcedGear(String g, long now) {
        forced = g == null ? "" : g;
        settle(now);
    }

    /** The usage mode from the MCU log (raw: 0, 1, 2, 11, 13), or UNKNOWN. */
    public synchronized void onUsage(int um, long now) {
        if (um == usage) return;
        boolean wasNotReady = usage != UNKNOWN && usage != UM_READY;
        usage = um;
        boolean notReady = um != UNKNOWN && um != UM_READY;
        if (notReady && !wasNotReady) notReadySince = now;
        if (!notReady) notReadySince = -1;
    }

    /** Optional: whether the 360 view is showing (null = not known). */
    public synchronized void onAvm(Boolean showing) { avmShowing = showing; }

    private void settle(long now) {
        String g = !forced.isEmpty() ? forced : text(current != UNKNOWN ? current : selected);
        if (!g.equals(gear)) { gear = g; gearSince = now; }
    }

    /** The gear: "P", "R", "N", "D", or "" when not known. */
    public synchronized String gear() { return gear; }

    public synchronized boolean inP() { return "P".equals(gear); }

    /** P held for at least ms. */
    public synchronized boolean pHeld(long now, long ms) { return inP() && now - gearSince >= ms; }

    public synchronized int usage() { return usage; }

    // ------------------------------------------------------------------ the rule

    /** Null when the 360 view may be restarted now (P for P_STABLE_MS, the car known not ready); otherwise why not. */
    public synchronized String whyNot(long now) { return whyNot(now, P_STABLE_MS); }

    /** For an owed restart: P and not ready, both held for OWED_STABLE_MS. Null when it may be done now. */
    public synchronized String whyNotOwed(long now) { return whyNot(now, OWED_STABLE_MS); }

    private String whyNot(long now, long hold) {
        if (gear.isEmpty()) return "the gear is not known";
        if (!"P".equals(gear)) return "the car is in " + gear;
        if (now - gearSince < hold) return "in P for less than " + seconds(hold);
        if (usage == UNKNOWN) return "it is not known yet whether the car is ready (no usage mode from the MCU log)";
        if (usage == UM_READY) return "the car is ready to drive";
        if (hold > P_STABLE_MS && (notReadySince < 0 || now - notReadySince < hold)) return "not ready for less than " + seconds(hold);
        if (Boolean.TRUE.equals(avmShowing)) return "the 360 view is showing";
        return null;
    }

    // ------------------------------------------------------------------ the put-back's tries and the owed restart

    /** A start of the head unit: tries and the owed restart are counted per start. */
    public synchronized void boot(String bootId) {
        if (bootId == null) bootId = "";
        if (bootId.equals(boot)) return;
        boot = bootId;
        tries = 0;
        nextTryAt = 0;
        owed = false;
    }

    /** What was saved for this start (after a restart of Carkit within it). */
    public synchronized void restore(int savedTries, boolean savedOwed) {
        tries = Math.max(0, Math.min(MAX_TRIES, savedTries));
        owed = savedOwed;
    }

    public synchronized int tries() { return tries; }

    public synchronized boolean capped() { return tries >= MAX_TRIES; }

    /** A try may start now (fewer than MAX_TRIES failed in this start, RETRY_MS after the last failure). */
    public synchronized boolean mayTry(long now) { return tries < MAX_TRIES && now >= nextTryAt; }

    /** When the next try may start (0 = now). */
    public synchronized long nextTryAt() { return nextTryAt; }

    /** A try failed: counted; the next one RETRY_MS later. */
    public synchronized void failed(long now) {
        tries++;
        nextTryAt = now + RETRY_MS;
    }

    /** A try worked: the count starts again. */
    public synchronized void succeeded() {
        tries = 0;
        nextTryAt = 0;
    }

    public synchronized void setOwed(boolean on) { owed = on; }

    public synchronized boolean owed() { return owed; }

    /** An owed restart is to be done now: owed, tries left, and P and not ready for OWED_STABLE_MS. */
    public synchronized boolean owedDue(long now) { return owed && mayTry(now) && whyNotOwed(now) == null; }

    // ------------------------------------------------------------------ text

    /** Android's VehicleGear as a letter (as AaModule.gearText): 4 = P, 2 = R, 1 = N, 8 and 16 up = D; "" for unknown. */
    public static String text(int g) {
        if (g == UNKNOWN) return "";
        if (g == GEAR_P) return "P";
        if (g == 2) return "R";
        if (g == 1) return "N";
        if (g == 8 || g >= 16) return "D";
        return "";
    }

    private static String seconds(long ms) { return String.format(Locale.US, "%d s", ms / 1000); }
}
