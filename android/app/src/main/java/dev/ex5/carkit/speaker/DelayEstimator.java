package dev.ex5.carkit.speaker;

/**
 * Finds how long the sound Carkit sends takes to come back into the microphone (the echo's delay), for the echo
 * canceller. No Android in here: desk-tested.
 *
 * The way: both signals are low-passed and taken down to about 4 kHz, then cross-correlated over the last 1 s with a
 * partly whitened spectrum (GCC-PHAT with beta 0.8, 200 Hz to 1.8 kHz), and the highest peak between the shortest
 * possible delay and the longest (1 s at most) is the candidate. Its height against the correlation's spread is the
 * confidence. A new delay is taken when three estimates in a row agree (within 1 ms), or two very clear ones, and only
 * when the delay in use no longer matches nearly as well. Only when there was
 * something to hear: the sent sound loud enough, and the microphone not silent.
 *
 * Why the shortest possible delay matters: the sound sent IS the microphone's sound a few milliseconds later, so the
 * two signals also match at that (tiny) lag; the echo can only come after the sound has been sent and played, so
 * the search starts there.
 */
public final class DelayEstimator {
    public static final double TARGET_RATE = 4000, MAX_DELAY_SEC = 1.0, WINDOW_SEC = 1.0;
    /** The confidence (peak over the correlation's RMS) to take an estimate, and to take one at once. */
    public static final float SURE = 9f, VERY_SURE = 20f;
    /**
     * The confidence at the delay in use that says the echo is still there: measured on the desk, with no echo at most
     * 3.3 there (the median 1), with an echo 10 dB under the talker a median of 9, with the loop at 300 % a median of 19.
     */
    public static final float STILL_THERE = 5f;
    /** The microphone's least mean power (decimated, below 2 kHz) to look for an echo at all: about -70 dBFS. */
    static final double MIC_FLOOR = 100.0;

    private final int rate, q, win, maxLag, nfft;
    private final Fft fft;
    private final float[] a, b, ar, ai, br, bi, c;
    private final double fLow, fHigh;
    private final Biquad[] lpA = { new Biquad(), new Biquad() }, lpB = { new Biquad(), new Biquad() };

    // the result
    private int delay = -1;            // samples at the full rate, -1 = not found yet
    private int candidate = -1, agreeing, limit;
    private float lastConfidence, nowConfidence = -1;
    private int estimates, taken;

    public DelayEstimator(int rate) {
        this.rate = rate;
        q = Math.max(1, (int) Math.round(rate / TARGET_RATE));
        double low = rate / (double) q;
        win = (int) (WINDOW_SEC * low);
        maxLag = (int) (MAX_DELAY_SEC * low);
        int n = 1;
        while (n < win + maxLag + 8) n <<= 1;
        nfft = n;
        fft = new Fft(nfft);
        a = new float[nfft]; b = new float[nfft]; c = new float[nfft];
        ar = new float[nfft / 2 + 1]; ai = new float[nfft / 2 + 1]; br = new float[nfft / 2 + 1]; bi = new float[nfft / 2 + 1];
        fLow = 200; fHigh = Math.min(1800, 0.45 * low);
        limit = maxLag;
    }

    /** The longest delay searched (samples at the full rate; at most MAX_DELAY_SEC). */
    public void setMaxDelay(int samples) { limit = Math.max(8, Math.min(maxLag, samples / q)); }

    /** The samples of history this needs at the full rate (the microphone's and the sent sound's). */
    public int historyNeeded() { return (win + maxLag + 64) * q; }

    /** The delay found (samples at the full rate), or -1. */
    public int delay() { return delay; }
    public float confidence() { return lastConfidence; }
    /** The last estimate's confidence at the delay in use (whether the echo is still there), -1 = nothing to hear then. */
    public float confidenceNow() { return nowConfidence; }
    public int estimates() { return estimates; }
    public int taken() { return taken; }

    /** Forgets the delay found (a new session keeps it: call this only to start from nothing). */
    public void reset() { delay = -1; candidate = -1; agreeing = 0; }

    /** Sets a delay found before (or a guess), as if found. */
    public void assume(int samples) { delay = samples; candidate = -1; agreeing = 0; }

    /**
     * One estimate. mic(i) is the microphone at index micEnd - span + i and ref the sent sound, read through Source
     * so no copy is needed; micEnd is the microphone's newest index, minLag the shortest possible delay (full-rate
     * samples: the microphone's index minus the newest sent index, now). Returns true when the delay changed.
     */
    public boolean estimate(Source mic, Source ref, long micEnd, int minLag) {
        estimates++;
        int lo = Math.max(1, (minLag + q - 1) / q + 1);
        if (lo >= limit - 8) return false;
        int span = maxLag - lo;                // the lags searched: lo .. maxLag (decimated)
        // the microphone: the last win decimated samples; the sent sound: win + span samples ending lo before
        long micStart = micEnd - (long) win * q;
        long refStart = micStart - (long) maxLag * q;
        int nRef = win + span;
        java.util.Arrays.fill(a, 0f);
        java.util.Arrays.fill(b, 0f);
        double eMic = decimate(mic, micStart, win, a, lpA);
        double eRef = decimate(ref, refStart, nRef, b, lpB);
        // something to hear: the sent sound above about -60 dBFS on average, and the microphone above about -70 dBFS
        // (below 2 kHz). Quieter, an echo would not matter; and a quiet microphone that repeats itself (the emulator's
        // was taken for an echo at 401 ms) is not cancelled.
        nowConfidence = -1;
        if (eRef / nRef < 900.0 || eMic / win < MIC_FLOOR) { lastConfidence = 0; return false; }
        fft.forward(a, ar, ai);
        fft.forward(b, br, bi);
        int bins = nfft / 2 + 1;
        double low = rate / (double) q;
        for (int k = 0; k < bins; k++) {
            double f = k * low / nfft;
            if (f < fLow || f > fHigh) { ar[k] = 0; ai[k] = 0; continue; }
            // conj(A) * B, partly whitened
            float xr = ar[k] * br[k] + ai[k] * bi[k], xi = ar[k] * bi[k] - ai[k] * br[k];
            double m = Math.sqrt(xr * (double) xr + xi * (double) xi);
            float w = (float) (1.0 / (Math.pow(m, 0.8) + 1e-6));
            ar[k] = xr * w; ai[k] = xi * w;
        }
        fft.inverse(ar, ai, c);
        // c[k] = sum_i a[i] b[i + k]: b[i + k] is the sent sound at the lag L = maxLag - k; searched: lo .. limit
        int kLo = maxLag - limit;
        int best = -1;
        double peak = -1, sum2 = 0;
        int count = 0;
        for (int k = kLo; k <= span; k++) {
            double v = c[k];
            sum2 += v * v; count++;
            // (a peak at either end of the range is the window's edge, not an echo)
            if (v > peak && k > kLo + 2 && k < span - 2) { peak = v; best = k; }
        }
        double rms = Math.sqrt(sum2 / Math.max(1, count)) + 1e-12;
        float conf = (float) (peak / rms);
        lastConfidence = conf;
        nowConfidence = 0;
        if (delay >= 0) {
            int kNow = (int) Math.round(maxLag - delay / (double) q);
            double now = 0;
            for (int k = Math.max(kLo, kNow - 2); k <= Math.min(span, kNow + 2); k++) now = Math.max(now, c[k]);
            nowConfidence = (float) (now / rms);
        }
        if (best < 0 || conf < SURE) { agreeing = 0; return false; }
        // sub-sample peak (parabola through the three points)
        double frac = 0;
        if (best > 0 && best < span) {
            double y0 = c[best - 1], y1 = c[best], y2 = c[best + 1];
            double den = y0 - 2 * y1 + y2;
            if (den < 0) frac = 0.5 * (y0 - y2) / den;
        }
        double lagLow = maxLag - (best + frac);
        int found = (int) Math.round(lagLow * q);
        int tol = Math.max(q, rate / 1000);        // 1 ms
        agreeing = candidate >= 0 && Math.abs(found - candidate) <= tol ? agreeing + 1 : 0;
        candidate = found;
        if (delay >= 0 && Math.abs(found - delay) <= tol) return false;   // the same as now
        // the delay in use still matches nearly as well: keep it (a talker's own rhythm can make a second peak)
        if (delay >= 0) {
            int kNow = (int) Math.round(maxLag - delay / (double) q);
            double now = -1e30;
            for (int k = Math.max(0, kNow - 2); k <= Math.min(span, kNow + 2); k++) now = Math.max(now, c[k]);
            if (kNow >= kLo && kNow <= span && now >= 0.6 * peak) { candidate = -1; agreeing = 0; return false; }
        }
        // an echo stays where it is; the talker's own rhythm makes peaks that wander: three in a row at the same place
        // (0.5 s), or two very clear ones
        if (agreeing >= 2 || (agreeing >= 1 && conf >= VERY_SURE)) {
            delay = found;
            taken++;
            return true;
        }
        return false;
    }

    /** Low-pass (4th order at 0.4 of the low rate), then every q-th sample. Returns the energy of the result. */
    private double decimate(Source s, long start, int count, float[] out, Biquad[] lp) {
        double low = rate / (double) q;
        lp[0].lowPass(rate, 0.42 * low, 0.5412);
        lp[1].lowPass(rate, 0.42 * low, 1.3066);
        lp[0].clear(); lp[1].clear();
        // a short run-in before the first sample, so the filter has settled
        long from = start - 64L * q;
        for (long i = from; i < start; i++) lp[1].run(lp[0].run(s.at(i)));
        double e = 0;
        for (int j = 0; j < count; j++) {
            long base = start + (long) j * q;
            float y = 0;
            for (int t = 0; t < q; t++) y = (float) lp[1].run(lp[0].run(s.at(base + t)));
            out[j] = y;
            e += y * (double) y;
        }
        return e;
    }

    /** A signal read by index (samples outside what is kept read as 0). */
    public interface Source { float at(long index); }

    static final class Biquad {
        double b0 = 1, b1, b2, a1, a2, x1, x2, y1, y2;
        void clear() { x1 = x2 = y1 = y2 = 0; }
        double run(double x) {
            double y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = x; y2 = y1; y1 = y;
            return y;
        }
        void lowPass(int rate, double f, double qq) {
            double w = 2 * Math.PI * f / rate, al = Math.sin(w) / (2 * qq), c = Math.cos(w), a0 = 1 + al;
            b0 = (1 - c) / 2 / a0; b1 = (1 - c) / a0; b2 = (1 - c) / 2 / a0; a1 = -2 * c / a0; a2 = (1 - al) / a0;
        }
    }
}
