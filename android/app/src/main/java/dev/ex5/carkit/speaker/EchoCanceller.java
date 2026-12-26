package dev.ex5.carkit.speaker;

import java.util.Arrays;

/**
 * Echo cancellation for the Loudspeaker (0.6.8): takes out of the microphone the sound that comes back from the outside
 * speaker. No Android in here: desk-tested (EchoCancellerTest, with synthetic echoes and a closed loop).
 *
 * Why our own and not Android's AcousticEchoCanceler: Android's canceller (and the car's own call processing on the
 * VOICE_COMMUNICATION source) subtracts what ANDROID plays, taken from the head unit's own audio output. The
 * Loudspeaker's sound never goes through Android's audio: it is sent over SSH to aplay on the instrument cluster,
 * which drives the AVAS speaker. Android has no copy of it, so its canceller cannot remove it. Carkit does have a
 * copy (every sample it sends), so it cancels with that.
 *
 * The parts, each block of {@link #block} samples (5.3 ms at 48 kHz):
 *   1. the reference: every sample sent to the cluster, by its index in the stream (pushReference, from the sending
 *      thread). A block that was dropped before sending was never played, so it is not in the reference either, and
 *      the delay between "sent" and "heard" stays the same;
 *   2. the delay: DelayEstimator finds it (0.25 to 0.5 s here: the cluster's buffer, the network, the air) and the
 *      filter is placed there (the "bulk" delay, 8 ms early). When it moves (the cluster's player ran dry once), the
 *      filter's taps are moved with it, so nothing has to be learnt again;
 *   3. the linear canceller: a multi-delay block frequency-domain adaptive filter (MDF, overlap-save, 80 ms of echo
 *      after the bulk delay) with two copies (Valin's "two-path": one learns, the other is used, and the better one
 *      wins), and the learning rate per frequency from the estimated leftover echo (Valin 2007), which keeps it from
 *      learning the talker's own voice as echo (here the talker is always talking while the echo comes back);
 *   4. the leftover echo suppressor: per frequency (sqrt-Hann, 50 % overlap), a gain that takes out what the linear
 *      filter's estimate says is still echo (the leftover share "leak", at least LEAK_FLOOR for the speaker's
 *      distortion), down to MIN_GAIN;
 *   5. the howl guard: a narrow peak that stays (a loop that rings) is pulled down by 20 dB at its frequency for 2 s.
 * Delay added: 2 blocks (10.7 ms at 48 kHz). The filter and the delay are kept from one talk to the next.
 *
 * Threads: pushReference from one thread (the sender), process from another (the microphone). Nothing else is shared.
 */
public final class EchoCanceller {
    /** The echo after the bulk delay that the filter covers, and how early the filter starts. */
    public static final double TAIL_SEC = 0.080, EARLY_SEC = 0.008;
    /**
     * The leftover-echo suppressor: the least share of the estimated echo taken as left over (the speaker's distortion,
     * which no linear filter can follow), the overestimate, the floor of the gain (-30 dB), and how long the echo's
     * tail is held beyond the estimate (s).
     */
    public static final float LEAK_FLOOR = 0.03f, OVER = 2.5f, MIN_GAIN = 0.03f, TAIL_HOLD = 0.04f;
    static final int RING = 1 << 18;                                    // 5.4 s at 48 kHz

    public final int rate, block, parts;
    private final int n, bins;
    private final Fft fft;

    // the sent sound and the microphone, by index
    private final float[] refRing = new float[RING], micRing = new float[RING];
    private volatile long refWritten;
    private long micCount;                      // microphone samples taken into blocks so far
    private final DelayEstimator est;
    private long nextEstimate;
    private int minDelay;
    // whether there is an echo to cancel: the correlation at the delay in use was clear in 2 of the last 12 estimates (3 s)
    private final boolean[] heard = new boolean[12];
    private int heardAt;
    private boolean active;
    private int bulk;                           // the microphone's index m hears the sent index m - bulk (+ taps)
    private boolean rebuild = true;

    // the filter
    private final float[][] xr, xi, fr, fi, br, bi, gr, gi;    // gr, gi: the last filter that clearly worked
    private boolean haveGood;
    private double sddS, sffS;
    private long lastGood;
    private int head;
    private final float[] power, prop, mu, eh, yh;
    private double pey = 1, pyy = 1, davg1, davg2, dvar1, dvar2, sumAdapt;
    private float leak = 1f;
    private boolean adapted, heardEver;
    private int constrainNext;
    private long blocks, swaps, resets, moved, activeChanges, howls;

    // work
    private final float[] frame, tre, tim, tre2, tim2, t1, t2, yb, yf, eb, ef, ycur, ecur, wtmp;

    // the suppressor and the howl guard
    private final float[] win, eHist, yHist, ola, gain, gainS, held, howlGain, rawPrev;
    private final int[] howlCount, howlHold;
    private float lastSuppressDb;

    // the input and output queues (blocks of `block`)
    private final float[] in;
    private int inFill;
    private final float[] outQ;
    private int outHead, outCount;
    private float dcX, dcY;
    private final float dcR;
    private boolean enabled = true, suppressOn = true;
    private volatile boolean bypass;

    public EchoCanceller(int rate) {
        this.rate = rate;
        block = rate >= 32000 ? 256 : 128;
        n = block * 2;
        bins = block + 1;
        parts = (int) Math.ceil((TAIL_SEC + EARLY_SEC) * rate / block);
        fft = new Fft(n);
        xr = new float[parts][bins]; xi = new float[parts][bins];
        fr = new float[parts][bins]; fi = new float[parts][bins];
        br = new float[parts][bins]; bi = new float[parts][bins];
        gr = new float[parts][bins]; gi = new float[parts][bins];
        power = new float[bins]; prop = new float[parts]; mu = new float[bins]; eh = new float[bins]; yh = new float[bins];
        frame = new float[n]; tre = new float[bins]; tim = new float[bins]; tre2 = new float[bins]; tim2 = new float[bins];
        t1 = new float[n]; t2 = new float[n]; wtmp = new float[n];
        yb = new float[block]; yf = new float[block]; eb = new float[block]; ef = new float[block]; ycur = new float[block]; ecur = new float[block];
        win = new float[n];
        for (int i = 0; i < n; i++) win[i] = (float) Math.sin(Math.PI * (i + 0.5) / n);
        eHist = new float[n]; yHist = new float[n]; ola = new float[block]; rawPrev = new float[block];
        gain = new float[bins]; gainS = new float[bins]; held = new float[bins]; howlGain = new float[bins];
        Arrays.fill(gainS, 1f); Arrays.fill(howlGain, 1f);
        howlCount = new int[bins]; howlHold = new int[bins];
        in = new float[block];
        outQ = new float[block * 64];
        est = new DelayEstimator(rate);
        dcR = (float) Math.exp(-2 * Math.PI * 40 / rate);
        Arrays.fill(prop, 1f / parts);
        bulk = (int) (0.2 * rate);
        minDelay = (int) (0.03 * rate);
        startSession();
    }

    // ---------------------------------------------------------------- set-up

    public void setEnabled(boolean on) { enabled = on; }
    public boolean enabled() { return enabled; }
    /**
     * Switched off during a talk: it goes on listening and learning, but the microphone goes out unchanged (in step,
     * 2 blocks late as before), so it can be switched on and off while talking to compare.
     */
    public void setBypass(boolean on) { bypass = on; }
    public boolean bypassed() { return bypass; }
    /** The leftover-echo suppressor and the howl guard on or off (on; off only to measure the linear filter alone). */
    public void setSuppressor(boolean on) { suppressOn = on; }

    /**
     * A new talk: the streams start again at index 0 (both rings cleared), what was learnt (the filter, the delay,
     * whether there was an echo) is kept. The first block out is 2 blocks late (the queues).
     */
    public void startSession() {
        Arrays.fill(refRing, 0f);
        Arrays.fill(micRing, 0f);
        refWritten = 0;
        micCount = 0;
        nextEstimate = rate / 2;
        rebuild = true;
        inFill = 0;
        outHead = 0;
        outCount = block;               // one block of silence first: the output is one block behind the input
        Arrays.fill(outQ, 0f);
        Arrays.fill(eHist, 0f); Arrays.fill(yHist, 0f); Arrays.fill(ola, 0f); Arrays.fill(rawPrev, 0f);
        Arrays.fill(howlCount, 0); Arrays.fill(howlHold, 0); Arrays.fill(howlGain, 1f);
        davg1 = davg2 = dvar1 = dvar2 = 0;
        dcX = dcY = 0;
    }

    /**
     * The shortest delay the echo can have (samples): the cluster's player starts only when its buffer is full, so
     * nothing sent comes back sooner. Without it the voice's own pitch (the sent sound is the voice a few ms later)
     * could pass for an echo at a few milliseconds. Default 30 ms.
     */
    public void setMinDelay(int samples) { minDelay = Math.max(0, samples); }

    /** The longest delay looked for (samples, at most 1 s): the cluster's buffer and some margin. */
    public void setMaxDelay(int samples) { est.setMaxDelay(samples); }

    /** Where to look for the echo before it has been found (samples), e.g. the delay of the last talk. */
    public void assumeDelay(int samples) {
        est.assume(samples);
        moveBulk(Math.max(0, samples - early()));
    }

    /** Forgets all that was learnt. */
    public void forget() {
        for (int p = 0; p < parts; p++) { Arrays.fill(fr[p], 0); Arrays.fill(fi[p], 0); Arrays.fill(br[p], 0); Arrays.fill(bi[p], 0); }
        adapted = false; sumAdapt = 0; leak = 1f; pey = pyy = 1; haveGood = false;
        Arrays.fill(heard, false); active = false; heardEver = false;
        est.reset();
    }

    private int early() { return (int) Math.round(EARLY_SEC * rate); }

    // ---------------------------------------------------------------- the sent sound (the sending thread)

    /** Samples as sent to the cluster (one channel), in the order sent. */
    public void pushReference(short[] s, int off, int len) {
        long w = refWritten;
        for (int i = 0; i < len; i++) refRing[(int) ((w + i) & (RING - 1))] = s[off + i];
        refWritten = w + len;
    }

    /** 16-bit little-endian stereo as sent to the cluster: the left channel is taken (left = right). */
    public void pushReferenceStereo(byte[] b, int len) {
        long w = refWritten;
        int frames = len / 4;
        for (int i = 0; i < frames; i++) refRing[(int) ((w + i) & (RING - 1))] = (short) ((b[i * 4] & 255) | (b[i * 4 + 1] << 8));
        refWritten = w + frames;
    }

    public long referenceSamples() { return refWritten; }

    private float ref(long i, long written) {
        if (i < 0 || i >= written || i < written - RING) return 0f;
        return refRing[(int) (i & (RING - 1))];
    }

    // ---------------------------------------------------------------- the microphone (the microphone's thread)

    /** n samples of the microphone in, n samples without the echo out (2 blocks late; unchanged when switched off). */
    public void process(short[] input, int count, short[] output) {
        if (!enabled) { if (output != input) System.arraycopy(input, 0, output, 0, count); return; }
        int i = 0, o = 0;
        while (i < count) {
            int take = Math.min(count - i, block - inFill);
            for (int j = 0; j < take; j++) {
                float x = input[i + j];
                float y = x - dcX + dcR * dcY;      // DC and rumble out (40 Hz)
                dcX = x; dcY = y;
                in[inFill + j] = y;
            }
            inFill += take; i += take;
            if (inFill == block) { runBlock(); inFill = 0; }
            // output what is ready
            while (o < i && outCount > 0) {
                float v = outQ[outHead];
                outHead = (outHead + 1) % outQ.length;
                outCount--;
                int s = Math.round(v);
                output[o++] = (short) (s > 32767 ? 32767 : s < -32768 ? -32768 : s);
            }
        }
        while (o < count) output[o++] = 0;      // (cannot happen: one block is always queued ahead)
    }

    private void emit(float[] b) {
        int tail = (outHead + outCount) % outQ.length;
        for (int j = 0; j < block; j++) { outQ[tail] = b[j]; tail = (tail + 1) % outQ.length; }
        outCount = Math.min(outQ.length, outCount + block);
    }

    private void runBlock() {
        long m0 = micCount;
        for (int j = 0; j < block; j++) micRing[(int) ((m0 + j) & (RING - 1))] = in[j];
        micCount += block;
        long written = refWritten;
        blocks++;

        // the delay, every quarter of a second
        if (micCount >= nextEstimate) {
            nextEstimate = micCount + rate / 4;
            final long w = written;
            final long mEnd = micCount;
            int minLag = Math.max((int) Math.max(0, mEnd - w) + rate / 500, minDelay);
            boolean changed = est.estimate(i -> (i < 0 || i >= mEnd || i < mEnd - RING) ? 0f : micRing[(int) (i & (RING - 1))],
                    i -> ref(i, w), mEnd, minLag);
            if (changed) moveBulk(Math.max(0, est.delay() - early()));
            float now = est.confidenceNow();
            if (now >= 0) {           // (-1: nothing was sent or heard: leave it as it was)
                heard[heardAt] = changed || now >= DelayEstimator.STILL_THERE;
                heardAt = (heardAt + 1) % heard.length;
                int c = 0;
                for (boolean h : heard) if (h) c++;
                boolean was = active;
                active = c >= 2;
                if (active) heardEver = true;
                if (active != was) { davg1 = davg2 = dvar1 = dvar2 = 0; activeChanges++; }
            }
        }

        // the sent sound for this block (and the blocks before, after a move)
        if (rebuild) {
            // (the newest last: `frame` then holds it)
            for (int p = parts - 1; p >= 0; p--) refFrame(m0 - (long) p * block, written, xr[(head + p) % parts], xi[(head + p) % parts]);
            rebuild = false;
        } else {
            head = (head - 1 + parts) % parts;
            refFrame(m0, written, xr[head], xi[head]);
        }
        double sxx = 0;
        for (int j = block; j < n; j++) sxx += frame[j] * (double) frame[j];
        float ss = 0.35f / parts;
        float[] x0r = xr[head], x0i = xi[head];
        for (int k = 0; k < bins; k++) power[k] = (1 - ss) * power[k] + ss * (x0r[k] * x0r[k] + x0i[k] * x0i[k]);

        if (!active) {
            // no echo heard (none, or too weak to matter): the microphone passes, nothing is learnt. A filter that
            // learnt with no echo there would learn the talker's own voice (the sent sound IS that voice) and take
            // it out.
            System.arraycopy(in, 0, ecur, 0, block);
            Arrays.fill(ycur, 0f);
            suppress();
            return;
        }

        // both filters' echo estimates
        filter(br, bi, yb);
        filter(fr, fi, yf);
        double see = 0, sff = 0, syy = 0, sey = 0, dbf = 0;
        for (int j = 0; j < block; j++) {
            eb[j] = in[j] - yb[j];
            ef[j] = in[j] - yf[j];
            see += eb[j] * (double) eb[j];
            sff += ef[j] * (double) ef[j];
            syy += yb[j] * (double) yb[j];
            sey += eb[j] * (double) yb[j];
            double dd = yb[j] - yf[j];
            dbf += dd * dd;
        }
        dbf += 10;

        // two paths: the learning copy replaces the one in use when it is clearly better, and the other way round
        double diff = sff - see;
        davg1 = 0.6 * davg1 + 0.4 * diff;
        davg2 = 0.85 * davg2 + 0.15 * diff;
        dvar1 = 0.36 * dvar1 + 0.16 * sff * dbf;
        dvar2 = 0.7225 * dvar2 + 0.0225 * sff * dbf;
        boolean toForeground = diff * Math.abs(diff) > sff * dbf || davg1 * Math.abs(davg1) > 0.5 * dvar1 || davg2 * Math.abs(davg2) > 0.25 * dvar2;
        if (toForeground) {
            for (int p = 0; p < parts; p++) { System.arraycopy(br[p], 0, fr[p], 0, bins); System.arraycopy(bi[p], 0, fi[p], 0, bins); }
            davg1 = davg2 = dvar1 = dvar2 = 0;
            swaps++;
            for (int j = 0; j < block; j++) {      // a smooth change within the block
                float w = (j + 0.5f) / block;
                ycur[j] = (1 - w) * yf[j] + w * yb[j];
                ecur[j] = in[j] - ycur[j];
            }
        } else {
            boolean back = -diff * Math.abs(diff) > 4 * sff * dbf || -davg1 * Math.abs(davg1) > 4 * dvar1 || -davg2 * Math.abs(davg2) > 4 * dvar2;
            if (back) {
                for (int p = 0; p < parts; p++) { System.arraycopy(fr[p], 0, br[p], 0, bins); System.arraycopy(fi[p], 0, bi[p], 0, bins); }
                System.arraycopy(yf, 0, yb, 0, block);
                System.arraycopy(ef, 0, eb, 0, block);
                see = sff;
                syy = 0; sey = 0;
                for (int j = 0; j < block; j++) { syy += yb[j] * (double) yb[j]; sey += eb[j] * (double) yb[j]; }
                davg1 = davg2 = dvar1 = dvar2 = 0;
                resets++;
            }
            System.arraycopy(yf, 0, ycur, 0, block);
            System.arraycopy(ef, 0, ecur, 0, block);
        }

        // keep a copy of the filter in use while it clearly works (the echo 15 dB down or more, the sent sound loud)
        double sdd = 0;
        for (int j = 0; j < block; j++) sdd += in[j] * (double) in[j];
        sddS = 0.97 * sddS + 0.03 * sdd;
        sffS = 0.97 * sffS + 0.03 * sff;
        if (adapted && sxx > block * 1e4 && sddS > 31.6 * sffS && blocks - lastGood >= rate / 4 / block) {
            for (int p = 0; p < parts; p++) { System.arraycopy(fr[p], 0, gr[p], 0, bins); System.arraycopy(fi[p], 0, gi[p], 0, bins); }
            haveGood = true;
            lastGood = blocks;
        }

        adapt(sxx, see, syy, sey);
        suppress();
    }

    /** The sent sound's 2-block frame that ends with the block heard at microphone index m0 (+ block), as a spectrum. */
    private void refFrame(long m0, long written, float[] re, float[] im) {
        long s0 = m0 - bulk - block;
        for (int j = 0; j < n; j++) frame[j] = ref(s0 + j, written);
        fft.forward(frame, re, im);
    }

    /** y = the last block of IFFT(sum W_p X_p). */
    private void filter(float[][] wr, float[][] wi, float[] y) {
        Arrays.fill(tre, 0f); Arrays.fill(tim, 0f);
        for (int p = 0; p < parts; p++) {
            float[] ar = wr[p], ai = wi[p], cr = xr[(head + p) % parts], ci = xi[(head + p) % parts];
            for (int k = 0; k < bins; k++) {
                tre[k] += ar[k] * cr[k] - ai[k] * ci[k];
                tim[k] += ar[k] * ci[k] + ai[k] * cr[k];
            }
        }
        fft.inverse(tre, tim, t1);
        System.arraycopy(t1, block, y, 0, block);
    }

    private void adapt(double sxx, double see, double syy, double sey) {
        see += 1;
        // the error's and the echo estimate's spectra (of the learning copy)
        Arrays.fill(t1, 0, block, 0f);
        System.arraycopy(eb, 0, t1, block, block);
        fft.forward(t1, tre, tim);                  // E
        Arrays.fill(t2, 0, block, 0f);
        System.arraycopy(yb, 0, t2, block, block);
        fft.forward(t2, tre2, tim2);                // Y
        // how much of the echo estimate is left over in the error: the correlation of their power changes
        float ss = 0.35f / parts;
        double peyB = 0, pyyB = 0;
        for (int k = 0; k < bins; k++) {
            float rf = tre[k] * tre[k] + tim[k] * tim[k];
            float yf2 = tre2[k] * tre2[k] + tim2[k] * tim2[k];
            eh[k] = (1 - ss) * eh[k] + ss * rf;
            yh[k] = (1 - ss) * yh[k] + ss * yf2;
            double de = rf - eh[k], dy = yf2 - yh[k];
            peyB += de * dy;
            pyyB += dy * dy;
        }
        double beta0 = 2.0 * block / rate, betaMax = 0.5 * block / rate;
        double alpha = Math.min(beta0 * syy / see, betaMax);
        pey = (1 - alpha) * pey + alpha * peyB;
        pyy = (1 - alpha) * pyy + alpha * pyyB;
        if (pyy < 1) pyy = 1;
        if (pey < 0.005 * pyy) pey = 0.005 * pyy;
        if (pey > pyy) pey = pyy;
        leak = (float) (pey / pyy);
        double rer = (0.0001 * sxx + 3 * leak * syy) / see;
        double floor = sey * sey / (1 + see * syy);
        if (rer < floor) rer = floor;
        if (rer > 0.5) rer = 0.5;
        // (Speex also asks for leak > 0.03 here; with the fixed first step the filter is often better than that
        // before the sum is reached, and it would then stay on the fixed step. It only learns when an echo is heard.)
        if (!adapted && sumAdapt > parts) adapted = true;

        float reg = n * 16f;
        if (adapted) {
            for (int k = 0; k < bins; k++) {
                float rf = tre[k] * tre[k] + tim[k] * tim[k];
                float yf2 = tre2[k] * tre2[k] + tim2[k] * tim2[k];
                float e = rf + 1;
                float r = leak * yf2;
                if (r > 0.5f * e) r = 0.5f * e;
                r = 0.7f * r + 0.3f * (float) rer * e;
                mu[k] = r / (e * (power[k] + reg));
            }
        } else {
            double rateA = 0;
            if (sxx > block * 1000.0) rateA = Math.min(0.25 * sxx, 0.25 * see) / see;
            sumAdapt += rateA;
            for (int k = 0; k < bins; k++) mu[k] = (float) (rateA / (power[k] + reg));
        }

        // the share of each part of the filter (proportionate: the parts that hold the echo learn faster)
        float max = 1f;
        for (int p = 0; p < parts; p++) {
            double s = 0;
            for (int k = 0; k < bins; k++) s += br[p][k] * br[p][k] + bi[p][k] * bi[p][k];
            prop[p] = (float) Math.sqrt(s) + 1;
            max = Math.max(max, prop[p]);
        }
        float sum = 0;
        for (int p = 0; p < parts; p++) { prop[p] += 0.1f * max; sum += prop[p]; }
        for (int p = 0; p < parts; p++) prop[p] = 0.99f * prop[p] / sum;

        // W_p += mu * prop_p * conj(X_p) * E
        for (int p = 0; p < parts; p++) {
            float[] wr = br[p], wi = bi[p], cr = xr[(head + p) % parts], ci = xi[(head + p) % parts];
            float pp = prop[p];
            for (int k = 0; k < bins; k++) {
                float g = mu[k] * pp;
                float gr = cr[k] * tre[k] + ci[k] * tim[k];        // conj(X) E
                float gi = cr[k] * tim[k] - ci[k] * tre[k];
                wr[k] += g * gr;
                wi[k] += g * gi;
            }
        }
        // the constraint (a filter of `block` taps per part): part 0 each block, one more in turn
        constrain(0);
        if (parts > 1) { constrainNext = constrainNext % (parts - 1) + 1; constrain(constrainNext); }
    }

    private void constrain(int p) {
        fft.inverse(br[p], bi[p], wtmp);
        for (int j = block; j < n; j++) wtmp[j] = 0f;
        fft.forward(wtmp, br[p], bi[p]);
    }

    /**
     * Moves the filter for a new delay. Two cases: the filter already holds the echo where the new delay says it is
     * (it had learnt it before the delay was found): each tap keeps its real delay. Or the filter holds it somewhere
     * else (the echo moved: the cluster's player ran dry once, or a new talk started with another offset): the taps
     * move with the echo, so that nothing has to be learnt again.
     */
    private void moveBulk(int nb) {
        int d = nb - bulk;
        if (d == 0) return;
        int target = nb + early();
        // the filter to carry over: the last one that clearly worked (the one in use may have started to learn the
        // moved echo at the old place, half-way, since the echo moved)
        if (haveGood) {
            for (int p = 0; p < parts; p++) {
                System.arraycopy(gr[p], 0, fr[p], 0, bins); System.arraycopy(gi[p], 0, fi[p], 0, bins);
                System.arraycopy(gr[p], 0, br[p], 0, bins); System.arraycopy(gi[p], 0, bi[p], 0, bins);
            }
        }
        int peak = filterPeak(), was = bulk + early();
        int move = d;
        // the filter's echo still sits at the old delay, not at the new one: the echo moved, and its taps go with it
        if (peak >= 0 && Math.abs(peak - target) > rate / 500 && Math.abs(peak - was) < Math.abs(peak - target)) move = 0;
        if (move != 0) { shift(br, bi, move); shift(fr, fi, move); if (haveGood) shift(gr, gi, move); }
        moved++;
        bulk = nb;
        rebuild = true;
        davg1 = davg2 = dvar1 = dvar2 = 0;
    }

    /** The real delay (samples) of the strongest tap of the filter in use, or -1 when it holds nothing clear. */
    private int filterPeak() {
        if (!adapted) return -1;
        int taps = parts * block, best = -1;
        double max = 0, sum = 0;
        for (int p = 0; p < parts; p++) {
            fft.inverse(fr[p], fi[p], wtmp);
            for (int j = 0; j < block; j++) {
                double v = wtmp[j] * (double) wtmp[j];
                sum += v;
                if (v > max) { max = v; best = p * block + j; }
            }
        }
        // clear: the strongest tap well above the average tap
        if (best < 0 || max < 16 * sum / taps) return -1;
        return bulk + best;
    }

    private void shift(float[][] wr, float[][] wi, int d) {
        int taps = parts * block;
        float[] all = new float[taps];
        for (int p = 0; p < parts; p++) {
            fft.inverse(wr[p], wi[p], wtmp);
            System.arraycopy(wtmp, 0, all, p * block, block);
        }
        float[] moved = new float[taps];
        for (int t = 0; t < taps; t++) { int from = t + d; if (from >= 0 && from < taps) moved[t] = all[from]; }
        for (int p = 0; p < parts; p++) {
            Arrays.fill(wtmp, 0f);
            System.arraycopy(moved, p * block, wtmp, 0, block);
            fft.forward(wtmp, wr[p], wi[p]);
        }
    }

    // ---------------------------------------------------------------- the leftover echo and the howl guard

    private void suppress() {
        System.arraycopy(eHist, block, eHist, 0, block);
        System.arraycopy(ecur, 0, eHist, block, block);
        System.arraycopy(yHist, block, yHist, 0, block);
        System.arraycopy(ycur, 0, yHist, block, block);
        for (int j = 0; j < n; j++) { t1[j] = eHist[j] * win[j]; t2[j] = yHist[j] * win[j]; }
        fft.forward(t1, tre, tim);
        fft.forward(t2, tre2, tim2);
        float lk = Math.max(leak, LEAK_FLOOR);
        float decay = (float) Math.exp(-block / (TAIL_HOLD * rate));      // the echo's tail beyond the estimate: 40 ms
        double sumIn = 0, sumOut = 0;
        for (int k = 0; k < bins; k++) {
            float pe = tre[k] * tre[k] + tim[k] * tim[k];
            float py = tre2[k] * tre2[k] + tim2[k] * tim2[k];
            float r = OVER * lk * py;
            held[k] = Math.max(r, held[k] * decay);
            float g = 1f - held[k] / (pe + 1e-3f);
            gain[k] = g < MIN_GAIN ? MIN_GAIN : g;
        }
        for (int k = 0; k < bins; k++) {
            float g = 0.5f * gain[k] + 0.25f * gain[Math.max(0, k - 1)] + 0.25f * gain[Math.min(bins - 1, k + 1)];
            g = Math.min(g, gain[k] * 2f);
            // fast down, back up within a few blocks
            gainS[k] = g < gainS[k] ? g : gainS[k] + 0.5f * (g - gainS[k]);
        }
        howl();
        for (int k = 0; k < bins; k++) {
            float g = suppressOn ? gainS[k] * howlGain[k] : 1f;
            float pe = tre[k] * tre[k] + tim[k] * tim[k];
            sumIn += pe; sumOut += pe * g * g;
            tre[k] *= g; tim[k] *= g;
        }
        lastSuppressDb = (float) (10 * Math.log10((sumIn + 1) / (sumOut + 1)));
        fft.inverse(tre, tim, t1);
        float[] outB = ycur;      // (reused: ycur is no longer needed)
        for (int j = 0; j < block; j++) outB[j] = ola[j] + t1[j] * win[j];
        for (int j = 0; j < block; j++) ola[j] = t1[block + j] * win[block + j];
        if (bypass) System.arraycopy(rawPrev, 0, outB, 0, block);      // (the block before: the output's place)
        System.arraycopy(in, 0, rawPrev, 0, block);
        emit(outB);
    }

    /**
     * The howl guard: one tone that holds nearly all of the sound (80 % or more within 3 bins, loud) at the same frequency for
     * 0.5 s is a loop that rings, not a voice (a voice spreads over many harmonics, and they move): 20 dB down there for
     * 2 s.
     */
    private void howl() {
        int need = (int) (0.5 * rate / block), hold = (int) (2.0 * rate / block);
        double total = 0, max = 0;
        int at = -1;
        for (int k = 3; k < bins - 1; k++) {
            double p = (tre[k] * tre[k] + tim[k] * tim[k]) * gainS[k] * gainS[k];
            total += p;
            if (p > max) { max = p; at = k; }
        }
        boolean tone = false;
        if (at > 0 && max > 1e9) {
            double near = 0;
            for (int k = at - 1; k <= at + 1; k++) near += (tre[k] * tre[k] + tim[k] * tim[k]) * gainS[k] * gainS[k];
            tone = near > 0.8 * total;
        }
        for (int k = 0; k < bins; k++) {
            if (tone && k == at) howlCount[k]++;
            else if (howlCount[k] > 0) howlCount[k] = Math.max(0, howlCount[k] - 2);
        }
        if (tone && howlCount[at] >= need) {
            howlHold[at - 1] = howlHold[at] = howlHold[Math.min(bins - 1, at + 1)] = hold;
            howlCount[at] = 0;
            howls++;
        }
        for (int k = 0; k < bins; k++) {
            if (howlHold[k] > 0) { howlHold[k]--; howlGain[k] = 0.1f; }
            else howlGain[k] = Math.min(1f, howlGain[k] * 1.05f + 0.001f);
        }
    }

    // ---------------------------------------------------------------- what it knows

    /** The delay found (samples), or -1. */
    public int delaySamples() { return est.delay(); }
    public float delayMs() { int d = est.delay(); return d < 0 ? -1f : d * 1000f / rate; }
    public int bulkSamples() { return bulk; }
    public boolean adapted() { return adapted; }
    /** Whether an echo is heard now (and so cancelled); false: the microphone passes unchanged (but for the howl guard). */
    public boolean active() { return active; }
    /** Whether an echo was heard at all since the start (or forget()): only then is the delay a found one. */
    public boolean found() { return heardEver; }
    /** The linear filter's echo reduction, estimated from what is left over (dB; 0 before it has learnt). */
    public float erleDb() { return adapted ? (float) (-10 * Math.log10(Math.max(1e-6, leak))) : 0f; }
    /** How much the suppressor took out of the last block (dB). */
    public float suppressDb() { return lastSuppressDb; }
    public float delayConfidence() { return est.confidence(); }
    public long blocks() { return blocks; }
    public long swaps() { return swaps; }
    public long resets() { return resets; }
    /** How often the howl guard pulled a ringing tone down. */
    public long howls() { return howls; }
    /** How often the filter was moved to a new delay. */
    public long moves() { return moved; }
    /** Latency added by the canceller (samples). */
    public int latency() { return 2 * block; }
}
