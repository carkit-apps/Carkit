package dev.ex5.carkit.speaker;

import java.util.Arrays;

/**
 * The Loudspeaker's adaptive feedback canceller (0.8.x), at 16 kHz: takes out of the microphone what the outside
 * speaker played into it, with exactly what was sent as the reference. No Android in here: desk-tested
 * (SpeechChainTest, with the way back measured on the car).
 *
 * Why not a plain echo canceller (0.6.8's): in a public-address loop the sent sound IS the talker's voice a moment
 * later, so the reference and the talker are correlated and a plain NLMS filter learns to take out a part of the
 * voice instead of the feedback (the "bias" of closed-loop identification). The standard cure, used here, is the
 * prediction-error method (PEM-AFC, Spriet, Moonen and Wouters 2005; van Waterschoot and Moonen, "Fifty years of
 * acoustic feedback control", 2011): a short linear predictor of the talker (LPC, order 16, from the canceller's own
 * output over the last 32 ms, every 8 ms) whitens both the reference and the error before they are compared, so the
 * filter learns only what the speaker adds. A voice is also periodic (its pitch), which a short predictor leaves in,
 * so a long-term (pitch) predictor follows it (2.5 to 20 ms, as in PEM-AFROW: Rombouts, van Waterschoot and Moonen
 * 2006). The frequency shifter further on in the chain decorrelates them more.
 *
 * The filter: partitioned-block frequency-domain NLMS (overlap-save, 128-sample blocks, 256-point FFTs), 12 parts =
 * 96 ms of the way back, starting 8 ms before its main delay. The delay is set from the measurement and moved when the
 * path's latency moves (SpeechChain), and the filter's taps stay with the echo. The filter can start from the measured
 * response (setResponse), so it cancels from the first word. Because a filter half a millisecond off adds the echo
 * at the 260 Hz resonance instead of taking it out, a tracker keeps it in place: every 0.5 s the filter's estimate is
 * correlated (whitened) with the microphone at -3 to +3 ms, and the filter is moved to where they match best (only
 * when the match is clear).
 *
 * Safety: when the output is clearly louder than the microphone (the filter adds instead of takes out: a wrong start
 * or a sudden change), the filter is halved, again until it no longer harms.
 *
 * Threads: push() from the sending thread, the rest from the microphone's.
 */
public final class FeedbackCanceller {
    public static final int RATE = 16000, B = 128, N = 256, BINS = N / 2 + 1, ORDER = 16, LPC_WIN = 512, HIST = 1024;
    /** The pitch predictor's range (samples): 2.5 to 20 ms. */
    public static final int PMIN = 40, PMAX = 320;
    public static final int PARTS = 12;
    /** How far before the main delay the filter starts (samples). */
    public static final int PRE = 128;
    static final int RING = 1 << 16;                    // 4 s of what was sent

    public final int parts;
    private final Fft fft = new Fft(N);

    // what was sent (the sending thread writes, by its index among the samples sent)
    private final float[] ring = new float[RING];
    private volatile long written;

    private final float[][] wr, wi, ur, ui, vr, vi;     // the filter; the sent sound's spectra (plain, whitened)
    private int head;
    private final float[] pw = new float[BINS];
    private long micCount;
    private int delay = -1, bulk;
    private boolean rebuild = true, adapt = true;
    private float mu = 0.002f;

    // the talker's predictor
    private final float[] a = new float[ORDER + 1];
    private final float[] ehist = new float[HIST], hann = new float[LPC_WIN], res = new float[HIST];
    private int pitch;
    private float beta;
    private final float[] eRing = new float[1 << 13];
    private final double[] r = new double[ORDER + 1], lag = new double[ORDER + 1];
    private final float[] eprev = new float[ORDER];
    private final double[] lc = new double[ORDER + 1], ltmp = new double[ORDER + 1];

    // work
    private final float[] frame = new float[N], src = new float[N + ORDER + PMAX], tr = new float[BINS], ti = new float[BINS],
            t1 = new float[N], er = new float[BINS], ei = new float[BINS], ew = new float[B], yh = new float[B], wtmp = new float[N];
    private int constrainNext;

    // what it does (smoothed over about 1 s)
    private double sy = 1, se = 1, sh = 0;
    private long blocks, halvings, harmBlocks;

    // the fine delay tracker
    static final int TRACK = 48, TRING = 1 << 13;
    private final float[] yRaw = new float[TRING], hRaw = new float[TRING], yW = new float[TRING], hW = new float[TRING];
    private final double[] acc = new double[2 * TRACK + 1];
    private double accY, accH;
    private int accBlocks, trim, base = -1;
    private long trims;
    private float lastRho;
    private int lastBest = -1;

    public FeedbackCanceller() { this(PARTS); }

    public FeedbackCanceller(int parts) {
        this.parts = parts;
        wr = new float[parts][BINS]; wi = new float[parts][BINS];
        ur = new float[parts][BINS]; ui = new float[parts][BINS];
        vr = new float[parts][BINS]; vi = new float[parts][BINS];
        for (int i = 0; i < LPC_WIN; i++) hann[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * (i + 0.5) / LPC_WIN));
        for (int k = 0; k <= ORDER; k++) { double x = 2 * Math.PI * 60.0 * k / RATE; lag[k] = Math.exp(-0.5 * x * x); }
        a[0] = 1;
    }

    // ---------------------------------------------------------------- set-up

    /** The step size (0.002 by default; 0 = it no longer learns). */
    public void setStep(float m) { mu = Math.max(0f, m); }
    public void setAdapt(boolean on) { adapt = on; }

    /** A new talk: both streams start again at index 0; the filter and the delay are kept. */
    public void startSession() {
        Arrays.fill(ring, 0f);
        written = 0;
        micCount = 0;
        rebuild = true;
        Arrays.fill(ehist, 0f);
        Arrays.fill(eprev, 0f);
        Arrays.fill(eRing, 0f);
        Arrays.fill(a, 0f);
        a[0] = 1;
        beta = 0;
        sy = 1; se = 1; sh = 0;
        harmBlocks = 0;
    }

    /**
     * The main delay (samples): the microphone's index m hears the sent index m - delay. A change moves the filter
     * with the echo (its taps keep their place relative to the delay).
     */
    public void setDelay(int d) {
        if (d == base) return;
        base = d;
        place();
    }

    private void place() {
        int now = Math.max(PRE, base + trim);
        if (now == delay) return;
        delay = now;
        bulk = delay - PRE;
        rebuild = true;
    }

    /** The tracker's correction (samples) and how often it moved the filter. */
    public int trim() { return trim; }
    public long trims() { return trims; }
    /** How well the filter's estimate matched the microphone at the last look (normalised correlation, whitened). */
    public float match() { return lastRho; }

    public int delay() { return delay; }

    /** Forgets the filter. */
    public void clear() {
        for (int p = 0; p < parts; p++) { Arrays.fill(wr[p], 0f); Arrays.fill(wi[p], 0f); }
    }

    /**
     * Starts the filter from a measured response h (16 kHz), whose main peak is at h[peak]: that peak goes to the
     * filter's delay (tap PRE).
     */
    public void setResponse(float[] h, int peak) {
        int taps = parts * B;
        float[] all = new float[taps];
        for (int t = 0; t < taps; t++) {
            int i = peak - PRE + t;
            if (i >= 0 && i < h.length) all[t] = h[i];
        }
        setTaps(all);
    }

    private void setTaps(float[] all) {
        for (int p = 0; p < parts; p++) {
            Arrays.fill(wtmp, 0f);
            System.arraycopy(all, p * B, wtmp, 0, B);
            fft.forward(wtmp, wr[p], wi[p]);
        }
    }

    /** The filter as taps (parts * B), tap PRE at the main delay. */
    public float[] taps() {
        float[] all = new float[parts * B];
        for (int p = 0; p < parts; p++) {
            fft.inverse(wr[p], wi[p], wtmp);
            System.arraycopy(wtmp, 0, all, p * B, B);
        }
        return all;
    }

    // ---------------------------------------------------------------- the sent sound (the sending thread)

    /** Samples as sent (16 kHz), in order. Dropped blocks are never pushed. */
    public void push(float[] s, int off, int len) {
        long w = written;
        for (int i = 0; i < len; i++) ring[(int) ((w + i) & (RING - 1))] = s[off + i];
        written = w + len;
    }

    public long sentSamples() { return written; }
    public long micSamples() { return micCount; }

    private float ref(long i, long w) {
        if (i < 0 || i >= w || i < w - RING) return 0f;
        return ring[(int) (i & (RING - 1))];
    }

    // ---------------------------------------------------------------- the microphone (its thread)

    /** One block of B microphone samples in y, the microphone without the feedback in e (no added delay). */
    public void process(float[] y, float[] e) {
        long m = micCount;
        micCount += B;
        blocks++;
        long w = written;
        if (delay < 0) {
            System.arraycopy(y, 0, e, 0, B);
            predictor(e);
            return;
        }
        // the sent sound's frames: plain and whitened by the talker's predictor
        if (rebuild) {
            for (int p = parts - 1; p >= 0; p--) frames(m - bulk - (long) p * B - B, w, (head + p) % parts);
            rebuild = false;
        } else {
            head = (head - 1 + parts) % parts;
            frames(m - bulk - B, w, head);
        }
        // the feedback estimate: the last B samples of IFFT(sum W_p U_p)
        Arrays.fill(tr, 0f); Arrays.fill(ti, 0f);
        for (int p = 0; p < parts; p++) {
            float[] ar = wr[p], ai = wi[p], cr = ur[(head + p) % parts], ci = ui[(head + p) % parts];
            for (int k = 0; k < BINS; k++) {
                tr[k] += ar[k] * cr[k] - ai[k] * ci[k];
                ti[k] += ar[k] * ci[k] + ai[k] * cr[k];
            }
        }
        fft.inverse(tr, ti, t1);
        double ey = 0, ee = 0, eh = 0;
        for (int j = 0; j < B; j++) {
            yh[j] = t1[B + j];
            e[j] = y[j] - yh[j];
            ey += y[j] * (double) y[j]; ee += e[j] * (double) e[j]; eh += yh[j] * (double) yh[j];
        }
        sy = 0.985 * sy + 0.015 * ey; se = 0.985 * se + 0.015 * ee; sh = 0.985 * sh + 0.015 * eh;
        // the error, whitened by the same predictor (A(z) (1 - beta z^-P) e), before the predictor moves on
        int em = eRing.length - 1;
        for (int j = 0; j < B; j++) eRing[(int) ((m + j) & em)] = e[j];
        for (int j = 0; j < B; j++) ew[j] = (float) whiten(eRing, em, m + j);
        if (adapt && mu > 0) update();
        track(m, y);
        harm();
        predictor(e);
    }

    /** x at index idx (a ring with mask), whitened: A(z) (1 - beta z^-P). */
    private double whiten(float[] x, int mask, long idx) {
        double s = 0;
        if (beta > 0f) for (int i = 0; i <= ORDER; i++) s += a[i] * (x[(int) ((idx - i) & mask)] - beta * x[(int) ((idx - i - pitch) & mask)]);
        else for (int i = 0; i <= ORDER; i++) s += a[i] * x[(int) ((idx - i) & mask)];
        return s;
    }

    /** The frame of 2B sent samples from index s0, into slot q: plain and whitened. */
    private void frames(long s0, long w, int q) {
        int pre = ORDER + PMAX;
        for (int j = 0; j < N + pre; j++) src[j] = ref(s0 - pre + j, w);
        System.arraycopy(src, pre, frame, 0, N);
        fft.forward(frame, ur[q], ui[q]);
        for (int j = 0; j < N; j++) {
            double s = 0;
            int at = pre + j;
            if (beta > 0f) for (int i = 0; i <= ORDER; i++) s += a[i] * (src[at - i] - beta * src[at - i - pitch]);
            else for (int i = 0; i <= ORDER; i++) s += a[i] * src[at - i];
            frame[j] = (float) s;
        }
        fft.forward(frame, vr[q], vi[q]);
        float[] xr = vr[q], xi = vi[q];
        if (q == head) for (int k = 0; k < BINS; k++) pw[k] = 0.9f * pw[k] + 0.1f * (xr[k] * xr[k] + xi[k] * xi[k]);
    }

    private void update() {
        Arrays.fill(frame, 0, B, 0f);
        System.arraycopy(ew, 0, frame, B, B);
        fft.forward(frame, er, ei);
        double mean = 0;
        for (int k = 0; k < BINS; k++) mean += pw[k];
        mean /= BINS;
        // (regularised by the mean power: where little was sent, the talker would only add noise to the filter)
        float reg = (float) (parts * mean + N * 4.0);
        for (int p = 0; p < parts; p++) {
            float[] ar = wr[p], ai = wi[p], cr = vr[(head + p) % parts], ci = vi[(head + p) % parts];
            for (int k = 0; k < BINS; k++) {
                float g = mu / (parts * pw[k] + reg);
                // W += mu conj(V) E
                ar[k] += g * (cr[k] * er[k] + ci[k] * ei[k]);
                ai[k] += g * (cr[k] * ei[k] - ci[k] * er[k]);
            }
        }
        // the constraint (B taps per part): part 0 every block, one more in turn
        constrain(0);
        if (parts > 1) { constrainNext = constrainNext % (parts - 1) + 1; constrain(constrainNext); }
    }

    private void constrain(int p) {
        fft.inverse(wr[p], wi[p], wtmp);
        for (int j = B; j < N; j++) wtmp[j] = 0f;
        fft.forward(wtmp, wr[p], wi[p]);
    }

    /** The fine delay tracker: see the class's note. */
    private void track(long m, float[] y) {
        int M = TRING - 1;
        for (int j = 0; j < B; j++) { int i = (int) ((m + j) & M); yRaw[i] = y[j]; hRaw[i] = yh[j]; }
        if (m < TRACK + ORDER + PMAX + B) return;
        for (int j = 0; j < B; j++) {
            long idx = m + j;
            yW[(int) (idx & M)] = (float) whiten(yRaw, M, idx);
            hW[(int) (idx & M)] = (float) whiten(hRaw, M, idx);
        }
        for (int j = 0; j < B; j++) {
            long t = m + j - TRACK;
            float yv = yW[(int) (t & M)], hv = hW[(int) (t & M)];
            accY += yv * (double) yv;
            accH += hv * (double) hv;
            for (int k = -TRACK; k <= TRACK; k++) acc[k + TRACK] += yv * hW[(int) ((t - k) & M)];
        }
        if (++accBlocks < 62) return;
        double norm = Math.sqrt(accY * accH) + 1e-9;
        int best = TRACK;
        for (int k = 0; k < acc.length; k++) if (acc[k] > acc[best]) best = k;
        double rho = acc[best] / norm, rho0 = acc[TRACK] / norm;
        lastRho = (float) rho;
        // a move only when two looks in a row agree (a voice's own rhythm makes peaks that wander)
        boolean clear = accH > 1e-6 * accY && rho > 0.02 && rho > 1.3 * rho0 + 0.005;
        boolean agree = clear && lastBest >= 0 && Math.abs(best - lastBest) <= 1;
        lastBest = clear ? best : -1;
        if (agree && best != TRACK) {
            lastBest = -1;
            trim += best - TRACK;
            trim = Math.max(-480, Math.min(480, trim));
            trims++;
            place();
        }
        java.util.Arrays.fill(acc, 0);
        accY = accH = 0;
        accBlocks = 0;
    }

    /** The filter adds more than it takes out for about 2 s: halve it. */
    private void harm() {
        if (sh > 1e-3 * sy && se > 1.12 * sy && sy > 64.0 * B) harmBlocks++;
        else harmBlocks = Math.max(0, harmBlocks - 1);
        if (harmBlocks >= 250) {
            for (int p = 0; p < parts; p++) for (int k = 0; k < BINS; k++) { wr[p][k] *= 0.5f; wi[p][k] *= 0.5f; }
            halvings++;
            harmBlocks = 0;
        }
    }

    /** The talker's predictor from the last LPC_WIN samples of e (Levinson-Durbin, lag window, -40 dB floor). */
    private void predictor(float[] e) {
        System.arraycopy(e, B - ORDER, eprev, 0, ORDER);
        System.arraycopy(ehist, B, ehist, 0, HIST - B);
        System.arraycopy(e, 0, ehist, HIST - B, B);
        int o = HIST - LPC_WIN;
        for (int k = 0; k <= ORDER; k++) {
            double s = 0;
            for (int i = k; i < LPC_WIN; i++) s += ehist[o + i] * hann[i] * (double) (ehist[o + i - k] * hann[i - k]);
            r[k] = s * lag[k];
        }
        if (r[0] < 1e2 * LPC_WIN) { Arrays.fill(a, 0f); a[0] = 1; beta = 0; return; }      // silence: no whitening
        r[0] *= 1.0001;
        double[] c = lc, tmp = ltmp;
        Arrays.fill(c, 0);
        c[0] = 1;
        double err = r[0];
        for (int i = 1; i <= ORDER; i++) {
            double acc = r[i];
            for (int j = 1; j < i; j++) acc += c[j] * r[i - j];
            double k = -acc / err;
            System.arraycopy(c, 0, tmp, 0, i);
            for (int j = 1; j < i; j++) c[j] = tmp[j] + k * tmp[i - j];
            c[i] = k;
            err *= (1 - k * k);
            if (err <= 0) break;
        }
        for (int i = 0; i <= ORDER; i++) a[i] = (float) c[i];
        pitchPredictor();
    }

    /**
     * The long-term predictor: the lag (PMIN..PMAX) where the short-term residual of the last 256 samples best
     * matches itself (every second lag, then the neighbours), and how much (beta, 0 when the match is under 0.3).
     */
    private void pitchPredictor() {
        int from = ORDER;
        for (int i = from; i < HIST; i++) {
            double s = 0;
            for (int k = 0; k <= ORDER; k++) s += a[k] * ehist[i - k];
            res[i] = (float) s;
        }
        int w0 = HIST - 256;
        int best = -1;
        double bestC = 0;
        for (int p = PMIN; p <= PMAX; p += 2) {
            double c = corr(w0, p);
            if (c > bestC) { bestC = c; best = p; }
        }
        if (best > 0) {
            for (int p = Math.max(PMIN, best - 1); p <= Math.min(PMAX, best + 1); p++) {
                double c = corr(w0, p);
                if (c >= bestC) { bestC = c; best = p; }
            }
        }
        if (best < 0 || bestC < 0.3) { beta = 0; return; }
        pitch = best;
        beta = (float) Math.min(0.95, bestC);
    }

    private double corr(int w0, int p) {
        double xy = 0, xx = 0, yy = 0;
        for (int i = w0; i < HIST; i++) {
            float x = res[i], y = res[i - p];
            xy += x * y; xx += x * x; yy += y * y;
        }
        return xy / Math.sqrt(xx * yy + 1e-9);
    }

    // ---------------------------------------------------------------- what it knows

    /** The filter's power gain per bin of a 256-point grid at 16 kHz (the way back as learnt), into g (BINS). */
    public void coupling(float[] g) {
        for (int k = 0; k < BINS; k++) {
            double re = 0, im = 0;
            for (int p = 0; p < parts; p++) {
                // part p is p * B later: at bin k of a 2B-point grid that is (-1)^(k p)
                float s = ((k * p) & 1) == 0 ? 1f : -1f;
                re += s * wr[p][k]; im += s * wi[p][k];
            }
            g[k] = (float) (re * re + im * im);
        }
    }

    /** The feedback's share of the microphone, as the filter estimates it (dB; about -90 when it holds nothing). */
    public float feedbackDb() { return (float) (10 * Math.log10((sh + 1e-3) / (sy + 1e-3))); }
    /** The output against the microphone (dB; below 0 = it takes something out). */
    public float changeDb() { return (float) (10 * Math.log10((se + 1e-3) / (sy + 1e-3))); }
    public long blocks() { return blocks; }
    public long halvings() { return halvings; }
}
