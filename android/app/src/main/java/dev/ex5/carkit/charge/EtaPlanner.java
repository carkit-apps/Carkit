package dev.ex5.carkit.charge;

import java.util.ArrayDeque;

/**
 * When to wake the head unit before the battery reaches the limit, with no Android in it (0.5.0). Before, the
 * "eta" alarm followed the power of the moment and was set again every few seconds (flipping between two
 * times). Now:
 *   - the power is the average of the last WINDOW_MS (a sample at most every SAMPLE_MS): what charges the battery is
 *     the energy, and an average stays put where a median of a flipping value jumps between the two;
 *   - far from the limit there is no "eta" alarm: the 15-minute "recheck" alarm wakes the head unit anyway;
 *   - near the limit (at most NEAR_MS left, or at most NEAR_PCT % to go) one "eta" alarm, MARGIN_MS before;
 *   - an alarm that is set is moved only when the new time differs by more than max(MOVE_MIN_MS, a quarter of the
 *     time left to it), and is not cancelled while the power only dips for a moment.
 * The stop itself does not depend on this: the limiter stops at the limit whenever the head unit is awake.
 */
public final class EtaPlanner {
    public static final long WINDOW_MS = 5 * 60_000, SAMPLE_MS = 5_000;
    public static final long NEAR_MS = 20 * 60_000, MARGIN_MS = 2 * 60_000, MIN_AHEAD_MS = 60_000, MOVE_MIN_MS = 3 * 60_000;
    public static final float NEAR_PCT = 1.0f;
    /** An alarm is cancelled only after the time to the limit could not be said for this long. */
    public static final long GONE_MS = 2 * 60_000;
    /** decide(): leave the alarm as it is. */
    public static final long KEEP = -1;

    private final ArrayDeque<long[]> samples = new ArrayDeque<>();    // {at, power in W}
    private long lastSampleAt, noEtaSince;

    /** A power reading (kW; NaN is ignored). */
    public void sample(long now, float powerKw) {
        if (Float.isNaN(powerKw)) return;
        if (!samples.isEmpty() && now - lastSampleAt < SAMPLE_MS) return;
        lastSampleAt = now;
        samples.addLast(new long[] { now, Math.round(powerKw * 1000) });
        while (!samples.isEmpty() && samples.peekFirst()[0] < now - WINDOW_MS) samples.removeFirst();
    }

    public void reset() { samples.clear(); lastSampleAt = 0; }

    /** The average power of the window (kW), or NaN with no samples. */
    public float smoothKw() {
        if (samples.isEmpty()) return Float.NaN;
        double sum = 0;
        for (long[] s : samples) sum += s[1];
        return (float) (sum / samples.size() / 1000.0);
    }

    /** The limiter's time to the limit (at the power of the moment) scaled to the average power; -1 stays -1. */
    public long smoothEta(long rawEtaMs, float powerNowKw) {
        if (rawEtaMs < 0) return -1;
        float s = smoothKw();
        if (Float.isNaN(s) || s <= 0 || Float.isNaN(powerNowKw) || powerNowKw <= 0) return rawEtaMs;
        return (long) (rawEtaMs * (double) powerNowKw / s);
    }

    /**
     * The "eta" alarm to have: a time to set it to, 0 to cancel it, or KEEP. etaMs: the smoothed time to the limit
     * (-1 = cannot be said: not charging, at the limit, ...); pctToGo: percent still to charge; current: the alarm set
     * now (0 = none).
     */
    public long decide(long now, long etaMs, float pctToGo, long current) {
        if (etaMs < 0) {
            if (noEtaSince == 0) noEtaSince = now;
            return current != 0 && now - noEtaSince >= GONE_MS ? 0 : KEEP;
        }
        noEtaSince = 0;
        boolean near = etaMs <= NEAR_MS || (!Float.isNaN(pctToGo) && pctToGo <= NEAR_PCT);
        if (!near) return KEEP;                      // the recheck alarm comes first; an alarm already set stays
        long at = Math.max(now + MIN_AHEAD_MS, now + etaMs - MARGIN_MS);
        if (current == 0) return at;
        if (current <= now) return KEEP;             // due now: it fires
        long slack = Math.max(MOVE_MIN_MS, (current - now) / 4);
        return Math.abs(at - current) > slack ? at : KEEP;
    }
}
