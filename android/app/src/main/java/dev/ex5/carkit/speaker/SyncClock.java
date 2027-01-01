package dev.ex5.carkit.speaker;

import java.util.Arrays;

/**
 * 0.11.0: which moment of the car's sound is heard outside right now, and how much faster or slower the outside must be
 * fed to stay a fixed time behind (no Android in here: desk-tested). All positions are frames at 48 kHz.
 *
 * The cluster has a clock of its own: without this, inside and outside drift apart, and sooner or later its buffer runs
 * dry or fills up. The cluster says once a second how far it has played (hw_ptr); that, and what was sent when, give the
 * delay. The feed is then stretched by at most 0.05 %, which nobody can hear.
 */
final class SyncClock {
    static final int RATE = 48000;
    static final double MAX_STRETCH = 0.0005, PULL = 0.03;
    /** Readings before the delay is trusted. */
    static final int FIRST = 4;
    private static final int LOG = 2048, KEEP = 7;

    private final long[] outAt = new long[LOG];
    private final double[] inAt = new double[LOG];
    private long n;
    private double base, pipe = -1;
    private long lastHw = -1;
    private final double[] lat = new double[KEEP];
    private int reads, off;
    private double target = -1;
    private int moved;

    /** The sender: the block ending at sent (frames written so far) ends at input (frames of the car's sound). */
    synchronized void sent(long sentFrames, double input) {
        int i = (int) (n++ % LOG);
        outAt[i] = sentFrames;
        inAt[i] = input;
    }

    /** The input position played when the cluster had played that many of the frames sent; NaN when not known (any more). */
    synchronized double inputAt(double played) {
        long from = Math.max(0, n - LOG);
        if (n == 0) return Double.NaN;
        int lo = (int) (from % LOG);
        if (played < outAt[lo] || played > outAt[(int) ((n - 1) % LOG)]) return Double.NaN;
        long a = from, b = n - 1;
        while (b - a > 1) { long m = (a + b) / 2; if (outAt[(int) (m % LOG)] <= played) a = m; else b = m; }
        int i = (int) (a % LOG), j = (int) (b % LOG);
        if (outAt[j] == outAt[i]) return inAt[j];
        return inAt[i] + (inAt[j] - inAt[i]) * (played - outAt[i]) / (outAt[j] - outAt[i]);
    }

    /**
     * One heartbeat: sent = the frames written when the cluster read its counters, hw and appl = those counters (frames
     * played, frames handed to the device), input = the car's sound captured until then. True when it could be used.
     */
    synchronized boolean heard(double sent, long hw, long appl, double input) {
        if (hw <= 0) return false;
        if (lastHw >= 0 && hw < lastHw) {
            // the device ran dry and started again: its counters are back at 0. What was under way then still is.
            base = sent - Math.max(0, pipe) - Math.max(appl, hw);
            reads = 0;
            off = 0;
        }
        lastHw = hw;
        if (appl >= hw) { double p = sent - base - appl; pipe = pipe < 0 ? p : pipe + 0.2 * (p - pipe); }
        double at = inputAt(base + hw);
        if (Double.isNaN(at)) return false;
        double l = input - at;
        if (l < 0 || l > 5.0 * RATE) return false;
        lat[reads++ % KEEP] = l;
        if (reads < FIRST) return true;
        double now = latency();
        if (target < 0) { target = now; moved++; return true; }
        // too far to pull back unheard (the network stalled, sound was lost): take the new delay as it is
        if (Math.abs(now - target) > 0.06 * RATE) { if (++off >= 4) { target = now; moved++; off = 0; } } else off = 0;
        return true;
    }

    /** The delay outside now (frames, the middle of the last readings), or -1. */
    synchronized double latency() {
        int c = Math.min(reads, KEEP);
        if (c == 0) return -1;
        double[] s = Arrays.copyOf(lat, c);
        Arrays.sort(s);
        return c % 2 == 1 ? s[c / 2] : (s[c / 2 - 1] + s[c / 2]) / 2;
    }

    /** The delay it is held at (frames), or -1 while still measuring. */
    synchronized double target() { return target; }
    /** Counts each time the target became another one: the inside has to follow then. */
    synchronized int moved() { return moved; }

    /** Input frames per frame sent: above 1 when the outside is late. */
    synchronized double ratio() {
        if (target < 0 || reads < FIRST) return 1;
        double r = (latency() - target) / RATE * PULL;
        return 1 + Math.max(-MAX_STRETCH, Math.min(MAX_STRETCH, r));
    }

    /** One channel, stretched by a ratio next to 1 (cubic interpolation), keeping count of the input. */
    static final class Stretch {
        private final float[] h = new float[4];
        private double frac = 0;
        private long in;

        /** Appends the stretched x[0..n) to out from at on; returns the new length. out needs n + 4 more places. */
        int run(float[] x, int len, double ratio, float[] out, int at) {
            for (int i = 0; i < len; i++) {
                h[0] = h[1]; h[1] = h[2]; h[2] = h[3]; h[3] = x[i];
                in++;
                while (frac < 1) {
                    float f = (float) frac, a = h[0], b = h[1], c = h[2], d = h[3];
                    out[at++] = b + 0.5f * f * (c - a + f * (2 * a - 5 * b + 4 * c - d + f * (3 * (b - c) + d - a)));
                    frac += ratio;
                }
                frac -= 1;
            }
            return at;
        }

        /** The input position the output has reached (2 samples behind what came in: the interpolation's). */
        double input() { return in - 2 + frac; }
    }
}
