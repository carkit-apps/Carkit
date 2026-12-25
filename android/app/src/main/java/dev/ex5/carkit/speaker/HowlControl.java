package dev.ex5.carkit.speaker;

import java.util.Locale;

/**
 * Howl suppression for the Loudspeaker (0.8.x), at 16 kHz: finds a tone that rings in the loop and puts a narrow
 * notch on it, as the automatic feedback suppressors of PA mixers and karaoke amplifiers do. No Android in here.
 *
 * Finding it (every 16 ms, a 1024-point spectrum of the last 64 ms of the output): a peak that stands 12 dB over its
 * neighbours 47 to 190 Hz away (PNPR: a voice's harmonic has other harmonics there) and 15 dB over the spectrum's
 * mean (PAPR), louder than -55 dBFS, without the harmonics a voice has
 * (power at twice and three times its frequency at least 10 dB lower: PHPR), at the same frequency (within 2 bins, 31 Hz) in
 * 16 spectra running (256 ms) and not fading. Speech is ruled out by the harmonics and by the persistence: a voice's
 * pitch moves.
 *
 * The notch: a peaking filter of Q 8 (an eighth of the frequency wide), -10 dB at once, 6 dB deeper each time the
 * same tone is found again, down to -30 dB. Held 5 s after the last find, then released 3 dB per 0.5 s. Up to 6
 * notches; the oldest goes first. A notch's depth moves at most 1 dB per 8 ms (no clicks).
 */
public final class HowlControl {
    public static final int RATE = 16000, FFT = 1024, MAX_NOTCHES = 6;
    static final float Q = 8f, FIRST_DB = -10f, STEP_DB = -6f, MAX_DB = -30f, HOLD_SEC = 5f, RELEASE_DB = 3f;

    private final Fft fft = new Fft(FFT);
    private final float[] hist = new float[FFT], win = new float[FFT], t = new float[FFT], re = new float[FFT / 2 + 1], im = new float[FFT / 2 + 1];
    private final double[] pdb = new double[FFT / 2 + 1];
    private int fill, blocksSince;
    private long blocks;
    private boolean on = true;

    // candidates (tracks)
    private final float[] trackBin = new float[16];
    private final int[] trackCount = new int[16];
    private final double[] trackDb = new double[16];

    // the notches
    static final class Notch {
        float hz, targetDb, nowDb;
        long lastHit, born;
        final Biquad f = new Biquad();
        boolean used;
    }
    private final Notch[] notches = new Notch[MAX_NOTCHES];
    private long events;
    private float lastHz;

    public HowlControl() {
        for (int i = 0; i < FFT; i++) win[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * (i + 0.5) / FFT));
        for (int i = 0; i < MAX_NOTCHES; i++) notches[i] = new Notch();
    }

    public void setOn(boolean b) { on = b; }

    /** Applies the notches to n samples in place, then looks at the result (every 2 blocks of 128). */
    public void process(float[] x, int n) {
        blocks++;
        for (Notch q : notches) {
            if (!q.used) continue;
            // move the depth towards its target, at most 1 dB per block; release after the hold
            float target = q.targetDb;
            if ((blocks - q.lastHit) * n > HOLD_SEC * RATE) {
                long over = (blocks - q.lastHit) * n - (long) (HOLD_SEC * RATE);
                target = Math.min(0f, q.targetDb + RELEASE_DB * over / (0.5f * RATE));
                if (target >= -0.5f && q.nowDb >= -0.5f) { q.used = false; continue; }
            }
            float d = Math.max(-1f, Math.min(1f, target - q.nowDb));
            if (d != 0f) { q.nowDb += d; q.f.peaking(RATE, q.hz, Q, q.nowDb); }
            for (int i = 0; i < n; i++) x[i] = (float) q.f.run(x[i]);
        }
        // the history for the spectrum
        if (n >= FFT) System.arraycopy(x, n - FFT, hist, 0, FFT);
        else { System.arraycopy(hist, n, hist, 0, FFT - n); System.arraycopy(x, 0, hist, FFT - n, n); }
        fill = Math.min(FFT, fill + n);
        if (on && fill >= FFT && ++blocksSince >= 2) { blocksSince = 0; detect(); }
    }

    private void detect() {
        for (int i = 0; i < FFT; i++) t[i] = hist[i] * win[i];
        fft.forward(t, re, im);
        int bins = FFT / 2 + 1, lo = (int) (150.0 * FFT / RATE), hi = (int) (7000.0 * FFT / RATE);
        double mean = 0;
        for (int k = 0; k < bins; k++) {
            double p = re[k] * (double) re[k] + im[k] * (double) im[k];
            pdb[k] = 10 * Math.log10(p + 1e-3);
            if (k >= lo && k <= hi) mean += p;
        }
        mean /= (hi - lo + 1);
        double meanDb = 10 * Math.log10(mean + 1e-3);
        // full-scale sine through the Hann window: amplitude 32768 -> |X| = 32768 * FFT / 4
        double fsDb = 20 * Math.log10(32768.0 * FFT / 4);
        boolean[] matched = new boolean[trackBin.length];
        for (int k = lo + 6; k <= hi - 6; k++) {
            double p = pdb[k];
            if (p < pdb[k - 1] || p < pdb[k + 1]) continue;
            if (p - fsDb < -55 || p - meanDb < 15) continue;
            double nb = -1e9;
            for (int d = 3; d <= 12; d++) nb = Math.max(nb, Math.max(pdb[k - d], pdb[k + d]));
            if (p - nb < 12) continue;
            // a voice has harmonics: power at 2f and 3f (within a bin) close to the peak's
            boolean harmonic = false;
            for (int h = 2; h <= 3 && !harmonic; h++) {
                int kh = k * h;
                if (kh + 1 >= bins) break;
                double ph = Math.max(pdb[kh], Math.max(pdb[kh - 1], pdb[kh + 1]));
                if (p - ph < 10) harmonic = true;
            }
            if (harmonic) continue;
            // the exact frequency: a parabola through the peak (in dB)
            double y0 = pdb[k - 1], y1 = p, y2 = pdb[k + 1], den = y0 - 2 * y1 + y2;
            float bin = (float) (k + (den < 0 ? 0.5 * (y0 - y2) / den : 0));
            track(bin, p, matched);
        }
        for (int i = 0; i < trackBin.length; i++) if (!matched[i] && trackCount[i] > 0) trackCount[i] = Math.max(0, trackCount[i] - 2);
    }

    private void track(float bin, double db, boolean[] matched) {
        int free = -1;
        for (int i = 0; i < trackBin.length; i++) {
            if (trackCount[i] > 0 && Math.abs(trackBin[i] - bin) <= 2f) {
                // fading by more than 1 dB per look on average: a decaying note, not a howl
                boolean fading = db < trackDb[i] - 3;
                trackCount[i] = fading ? Math.max(0, trackCount[i] - 1) : trackCount[i] + 1;
                trackBin[i] = bin;
                trackDb[i] = Math.max(db, trackDb[i] - 1);
                matched[i] = true;
                if (trackCount[i] >= 16) { found(bin * RATE / (float) FFT); trackCount[i] = 10; }
                return;
            }
            if (trackCount[i] == 0 && free < 0) free = i;
        }
        if (free >= 0) { trackBin[free] = bin; trackCount[free] = 1; trackDb[free] = db; matched[free] = true; }
    }

    private void found(float hz) {
        events++;
        lastHz = hz;
        Notch best = null;
        for (Notch q : notches) if (q.used && Math.abs(q.hz - hz) <= Math.max(15f, hz / 16f)) { best = q; break; }
        if (best != null) {
            best.targetDb = Math.max(MAX_DB, Math.min(best.targetDb, best.nowDb) + STEP_DB);
            best.lastHit = blocks;
            return;
        }
        Notch use = null;
        for (Notch q : notches) if (!q.used) { use = q; break; }
        if (use == null) { use = notches[0]; for (Notch q : notches) if (q.born < use.born) use = q; }
        use.used = true;
        use.hz = hz;
        use.targetDb = FIRST_DB;
        use.nowDb = 0f;
        use.f.reset();
        use.f.peaking(RATE, hz, Q, 0f);
        use.lastHit = blocks;
        use.born = blocks;
    }

    /** How many times a howl was found since the start. */
    public long events() { return events; }
    public float lastHz() { return lastHz; }

    /** The notches now: "1234 Hz -16 dB, ..." or "none". */
    public String notchesText() {
        StringBuilder b = new StringBuilder();
        for (Notch q : notches) {
            if (!q.used) continue;
            if (b.length() > 0) b.append(", ");
            b.append(String.format(Locale.ROOT, "%.0f Hz %.0f dB", q.hz, q.nowDb));
        }
        return b.length() == 0 ? "none" : b.toString();
    }

    public int active() { int c = 0; for (Notch q : notches) if (q.used) c++; return c; }

    /** One biquad (Direct Form I) for a notch. */
    static final class Biquad {
        double b0 = 1, b1, b2, a1, a2, x1, x2, y1, y2;

        double run(double x) {
            double y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = x; y2 = y1; y1 = y;
            return y;
        }

        void reset() { x1 = x2 = y1 = y2 = 0; }

        void peaking(int rate, double f, double q, double db) {
            double A = Math.pow(10, db / 40), w = 2 * Math.PI * f / rate, al = Math.sin(w) / (2 * q), c = Math.cos(w);
            double na0 = 1 + al / A;
            b0 = (1 + al * A) / na0; b1 = -2 * c / na0; b2 = (1 - al * A) / na0; a1 = -2 * c / na0; a2 = (1 - al / A) / na0;
        }
    }
}
