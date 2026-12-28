package dev.ex5.carkit.speaker;

import java.util.Arrays;
import java.util.Locale;

/**
 * The Loudspeaker's speech chain (0.8.x): the microphone in (48 kHz), what goes to the outside speaker out (48 kHz
 * stereo bytes), and in between the processing of a public-address system that hears itself. No Android in here:
 * desk-tested (SpeechChainTest, in a closed loop through the way back measured on the car).
 *
 * At 16 kHz, in 8 ms blocks (384 microphone samples in, 128 inside, 1536 bytes out):
 *   1. down to 16 kHz (Resampler3);
 *   2. the feedback canceller (FeedbackCanceller: PEM-AFC, the reference is exactly what was sent), its delay
 *      followed from the measurement, the head unit's queue and the cluster's sound card;
 *   3. the cleaner (SpeechCleaner): noise suppression, and per frequency: a high-pass at 170 Hz, a presence lift
 *      (+4 dB around 2.8 kHz), and the feedback-safe cuts: wherever the way back is strong (on the EX5 a resonance
 *      around 260 Hz, 25 dB above the rest), just enough cut that the loop stays 12 dB under howling at the gain in
 *      use ("ringing out", done automatically from the measured way back and from what the canceller has learnt);
 *   4. the level (Dynamics): gate, level control capped at what the loop allows, compressor, limiter;
 *   5. the frequency shifter (+5 Hz, FreqShifter);
 *   6. howl suppression (HowlControl): notches on a ringing tone;
 *   7. up to 48 kHz, both channels.
 * Delay through it: about 21 ms (8 ms block, 8 ms spectrum, 2 ms resampling, 3 ms filters).
 *
 * Switched off ("processing off", to compare): 0.6.0's sound (Gain: high-pass, the volume with the extra gain, the
 * limiter); the canceller goes on learning, so switched on again it works at once.
 *
 * Threads: process() on the microphone's thread; sent() and setClusterMs() from the others (volatile).
 */
public final class SpeechChain {
    public static final int IN = 384, BLOCK = 128, OUT_BYTES = IN * 4, RATE = 16000;
    /** The loop's gain to stay under, at any frequency, without counting on the canceller (dB). */
    public static final float LOOP_TARGET_DB = -12f;
    /** The deepest feedback-safe cut (dB), the most gain (dB). */
    public static final float CUT_FLOOR_DB = -24f, GAIN_MAX_DB = 45f;
    public static final double SHIFT_HZ = 5.0;

    private final Resampler3.Down down = new Resampler3.Down(), downOut = new Resampler3.Down();
    private final Resampler3.Up up = new Resampler3.Up();
    final FeedbackCanceller afc = new FeedbackCanceller();
    private final SpeechCleaner cleaner = new SpeechCleaner();
    private final Dynamics dyn;
    private final FreqShifter shifter = new FreqShifter(RATE, SHIFT_HZ);
    private final HowlControl howl = new HowlControl();
    private final Gain plain = new Gain(48000);

    private final float[] y16 = new float[BLOCK], e16 = new float[BLOCK], c16 = new float[BLOCK], o48 = new float[IN];
    private final short[] plainShort = new short[IN];
    private final float[] stat = new float[SpeechCleaner.BINS], prof = new float[SpeechCleaner.BINS], afcC = new float[SpeechCleaner.BINS],
            eq = new float[SpeechCleaner.BINS], cEff = new float[SpeechCleaner.BINS];
    private volatile boolean on = true;
    private volatile int volumePct = 100;
    private volatile float plainFactor = 1f;

    // the way back and its delay
    private EchoModel model;
    private int peak16 = -1;
    private volatile double clusterMs = -1;
    private double clusterBase = -1;
    private final double[] clusterReads = new double[5];
    private int clusterN;
    private final double[] offsets = new double[32];
    private int offsetN;
    private volatile double offset48 = -1;
    private long blocks, moves;
    /*
     * Whether the canceller's output is used: it is judged where it can be, in the pauses right after the speaker
     * played something (no voice at the microphone, so all that is left is the echo and the noise). There its output
     * must be quieter than the microphone; when it is louder (the way back changed faster than it follows), the
     * microphone goes on unchanged while it keeps learning, and it is used again once it takes something out.
     */
    private double pauseY, pauseE, outEnv, helpDb;
    private int pauseBlocks;
    private boolean useAfc = true;
    private long benched;
    private int lastBase = -1;

    // the log's numbers since the last take
    private double outSum, outBlocks, maxLoopDb = -200, worstCutDb, worstCutHz;
    private float lastLoopDb = -200;

    public SpeechChain(float startGainDb) {
        dyn = new Dynamics(startGainDb);
        for (int k = 0; k < SpeechCleaner.BINS; k++) {
            double f = k * RATE / (double) SpeechCleaner.N;
            double hp = Math.pow(f, 4) / (Math.pow(f, 4) + Math.pow(170, 4));
            double lift = 4 * Math.exp(-0.5 * Math.pow(Math.log(Math.max(f, 1) / 2800) / Math.log(2) / 0.7, 2));
            stat[k] = (float) (hp * Math.pow(10, lift / 10));
        }
        Arrays.fill(prof, 1e-6f);
        Arrays.fill(eq, 1f);
    }

    // ---------------------------------------------------------------- set-up

    /** The measured way back (null: none; the canceller then starts from nothing and the cuts follow what it learns). */
    public void setModel(EchoModel m, boolean useResponse) {
        model = m;
        if (m == null) { peak16 = -1; return; }
        float[] g = m.ir16();
        peak16 = EchoModel.peak16(g);
        System.arraycopy(m.profile(), 0, prof, 0, prof.length);
        if (useResponse) afc.setResponse(g, peak16);
        afc.setDelay(delayNow());
    }

    public EchoModel model() { return model; }

    /** The feedback canceller's step size (0 = it no longer learns; for tests and the log). */
    public void setCancellerStep(float mu) { afc.setStep(mu); }

    /** The processing on or off (off: 0.6.0's sound, the canceller listening on). */
    public void setOn(boolean b) { on = b; }
    public boolean on() { return on; }

    /** The volume (0..300 %); boostDb only counts with the processing off. */
    public void setVolume(int pct, float boostDb) {
        volumePct = pct;
        plainFactor = Gain.factor(pct, boostDb);
    }

    /** The speech level wanted outside for a volume (dBFS rms): 100 % -20, 300 % -9, below 100 % down by 40 log. */
    public static float targetDb(int pct) {
        if (pct <= 0) return -120f;
        if (pct <= 100) return (float) (-20 + 40 * Math.log10(pct / 100.0));
        return -20f + 11f * (Math.min(300, pct) - 100) / 200f;
    }

    /** A new talk: the streams start at index 0; what was learnt is kept. */
    public void startSession() {
        afc.startSession();
        offsetN = 0;
        offset48 = -1;
        clusterN = 0;
        clusterMs = -1;
        clusterBase = -1;
        lastBase = -1;
        pauseY = pauseE = outEnv = 0;
        pauseBlocks = 0;
        if (model != null) afc.setDelay(delayNow());
    }

    // ---------------------------------------------------------------- from the other threads

    /**
     * The sending thread, after writing one block: the 16 kHz samples of what it sent (exactly as sent; a dropped block
     * is never given), and the microphone's count (48 kHz samples read) when it was written.
     */
    public void sent(float[] s16, int len, long micRead48) {
        afc.push(s16, 0, len);
        // the samples sent including this block, as the measurement counts them (SpeakerModule.noteOffset): the
        // difference between the two is what moved (on the car, counted before the block it was 8 ms off)
        long sentIdx48 = afc.sentSamples() * 3;
        double off = micRead48 - sentIdx48;
        synchronized (offsets) {
            offsets[offsetN % offsets.length] = off;
            offsetN++;
        }
    }

    /** The cluster's latency from its sound card (ms), from the heartbeat. */
    public void setClusterMs(double ms) {
        synchronized (clusterReads) {
            clusterReads[clusterN % clusterReads.length] = ms;
            clusterN++;
        }
    }

    private static double median(double[] a, int n) {
        int c = Math.min(n, a.length);
        if (c == 0) return -1;
        double[] s = Arrays.copyOf(a, c);
        Arrays.sort(s);
        return s[c / 2];
    }

    /** The echo's delay now (16 kHz samples), from the measurement and what moved since. */
    int delayNow() {
        if (model == null || peak16 < 0) return -1;
        double off, cl;
        synchronized (offsets) { off = offsetN == 0 ? model.offset48 : median(offsets, offsetN); }
        synchronized (clusterReads) {
            // the cluster's latency is read once a second, give or take the heartbeat's round trip and how full the
            // network is (what was written to the SSH channel is counted as sent while it is still on its way): on
            // the car it read 63 to 91 ms while the sound came back at the same 179.5 ms, and in one talk its
            // median fell by 12 ms while the tracker found the echo where it was. So the measurement's value holds
            // until the median of the last 5 readings is 25 ms or more away (the player ran dry and started again:
            // a real jump); drift and the rest are the tracker's
            if (clusterBase < 0) clusterBase = model.cluster48;
            if (clusterN >= clusterReads.length) {
                double now = median(clusterReads, clusterN) * 48.0;
                if (Math.abs(now - clusterBase) >= 1200) clusterBase = now;
            }
            cl = clusterBase;
        }
        offset48 = off;
        clusterMs = cl / 48.0;
        return (int) Math.round(peak16 + (off - model.offset48 + cl - model.cluster48) / 3.0);
    }

    // ---------------------------------------------------------------- the microphone's thread

    /**
     * IN microphone samples (48 kHz) in, OUT_BYTES of 16-bit stereo out, and the BLOCK 16 kHz samples of it (what the
     * canceller must be given back through sent() once it is sent).
     */
    public void process(short[] mic, byte[] out, float[] out16) {
        blocks++;
        down.process(mic, IN, y16);
        if ((blocks & 7) == 0 && model != null) {
            int d = delayNow();
            if (d > 0 && d != lastBase) { afc.setDelay(d); lastBase = d; moves++; }
        }
        afc.process(y16, e16);
        judge();
        if (!on) {
            plain.setVolume(volumePct);
            plain.process(mic, IN, plainFactor, out);
            for (int i = 0; i < IN; i++) plainShort[i] = (short) ((out[i * 4] & 255) | (out[i * 4 + 1] << 8));
            downOut.process(plainShort, IN, out16);
            return;
        }
        if ((blocks & 3) == 0) safety();
        cleaner.process(useAfc ? e16 : y16, c16);
        dyn.setTarget(targetDb(volumePct));
        dyn.process(c16, BLOCK, cleaner.speech(), cleaner.frameDb());
        if (volumePct <= 0) Arrays.fill(c16, 0f);
        shifter.process(c16, BLOCK);
        howl.process(c16, BLOCK);
        double s = 0;
        for (int i = 0; i < BLOCK; i++) {
            float v = c16[i];
            if (v > Dynamics.CEILING) v = Dynamics.CEILING; else if (v < -Dynamics.CEILING) v = -Dynamics.CEILING;
            c16[i] = v;
            out16[i] = v;
            s += v * (double) v;
        }
        outEnv = 0.97 * outEnv + 0.03 * (s / BLOCK);       // about 270 ms
        if (dyn.gateOpenNow()) { outSum += s / BLOCK; outBlocks++; }
        up.process(c16, BLOCK, o48);
        for (int i = 0; i < IN; i++) {
            int v = Math.round(o48[i]);
            if (v > 32767) v = 32767; else if (v < -32768) v = -32768;
            int at = i * 4;
            out[at] = (byte) v; out[at + 1] = (byte) (v >> 8); out[at + 2] = (byte) v; out[at + 3] = (byte) (v >> 8);
        }
    }

    /**
     * The feedback-safe cuts and the most gain: per frequency, the way back C (the measured one, or what the canceller
     * has learnt when that is stronger) times the static gains times the level control's gain must stay under
     * LOOP_TARGET_DB; where it would not, that frequency is cut (at most CUT_FLOOR_DB), and the gain is capped where
     * even the deepest cut is not enough.
     */
    private void safety() {
        afc.coupling(afcC);
        int n = SpeechCleaner.BINS;
        for (int k = 0; k < n; k++) {
            float a = Math.max(afcC[Math.max(0, k - 1)], Math.max(afcC[k], afcC[Math.min(n - 1, k + 1)]));
            // what the canceller has learnt counts up to 6 dB over the measurement (a window opened, a wall nearby);
            // more is taken as its own error (it learns from a voice it also hears) and must not cut the voice away
            cEff[k] = Math.max(prof[k], Math.min(a, 4 * prof[k]));
        }
        float target = (float) Math.pow(10, LOOP_TARGET_DB / 10), floor = (float) Math.pow(10, CUT_FLOOR_DB / 10);
        double cap = GAIN_MAX_DB;
        for (int k = 2; k < n; k++) {
            double c = stat[k] * floor * cEff[k];
            if (c > 0) cap = Math.min(cap, 10 * Math.log10(target / c));
        }
        dyn.setCap((float) cap);
        float g = (float) Math.pow(10, dyn.gainDb() / 10);
        double worst = 0, at = 0, loop = -200;
        for (int k = 0; k < n; k++) {
            float l = g * stat[k] * cEff[k];
            float cut = l > target ? Math.max(floor, target / l) : 1f;
            eq[k] = stat[k] * cut;
            double cutDb = 10 * Math.log10(cut);
            if (cutDb < worst) { worst = cutDb; at = k * RATE / (double) SpeechCleaner.N; }
            // the loop as the cuts see it (the measured way back, and what the canceller learnt within its bound)
            loop = Math.max(loop, 10 * Math.log10(g * eq[k] * cEff[k] + 1e-20));
        }
        cleaner.setEq(eq);
        worstCutDb = Math.min(worstCutDb, worst);
        if (worst <= worstCutDb) worstCutHz = at;
        lastLoopDb = (float) loop;
        maxLoopDb = Math.max(maxLoopDb, loop);
    }

    // ---------------------------------------------------------------- what it does

    /** The last block of the microphone (16 kHz) and of it without the feedback (for the desk test). */
    public float[] lastMic16() { return y16; }
    public float[] lastCancelled16() { return useAfc ? e16 : y16; }

    /** See useAfc: in pauses (no voice) shortly after something loud was played, the canceller must take echo out. */
    private void judge() {
        if (!on || cleaner.speech() > 0.15f || outEnv < 1e5) return;     // talking, or nothing played (-50 dBFS)
        double a = 0, b = 0;
        for (int i = 0; i < BLOCK; i++) { a += y16[i] * (double) y16[i]; b += e16[i] * (double) e16[i]; }
        pauseY += a;
        pauseE += b;
        if (++pauseBlocks < 62) return;                                     // half a second of pauses
        double d = 10 * Math.log10((pauseY + 1) / (pauseE + 1));
        helpDb = 0.7 * helpDb + 0.3 * d;
        if (useAfc && helpDb < -0.25) { useAfc = false; benched++; }
        else if (!useAfc && helpDb > 1) useAfc = true;
        pauseY = pauseE = 0;
        pauseBlocks = 0;
    }

    public boolean cancellerInUse() { return useAfc; }
    public double cancellerHelpDb() { return helpDb; }

    public float gainDb() { return dyn.gainDb(); }
    public float reductionNowDb() { return dyn.reductionNowDb(); }
    /** The deepest feedback-safe cut so far (dB, 0 or less) and where. */
    public double worstCutDb() { return worstCutDb; }
    public float capDb() { return dyn.capDb(); }
    public float speechLevelDb() { return dyn.levelDb(); }
    public float noiseDb() { return cleaner.noiseDb(); }
    public float speechNow() { return cleaner.speech(); }
    public long howls() { return howl.events(); }
    public String notches() { return howl.notchesText(); }
    public float delayMs() { int d = afc.delay(); return d < 0 ? -1f : d * 1000f / RATE; }
    public double clusterMs() { return clusterMs; }
    public long delayMoves() { return moves; }
    /** The loop's gain at its worst frequency with the canceller's learnt way back (dB). */
    public float loopDb() { return lastLoopDb; }

    /** The log's line for the last stretch (then reset). */
    public String takeLine() {
        String s;
        if (!on) {
            s = String.format(Locale.ROOT, "processing off (0.6.0's sound); feedback canceller listening: delay %.0f ms, feedback %.0f dB of the microphone",
                    delayMs(), afc.feedbackDb());
        } else {
            double out = outBlocks > 0 ? 10 * Math.log10(outSum / outBlocks / (32768.0 * 32768) + 1e-12) : -120;
            s = String.format(Locale.ROOT, "speech %.0f %% of the time at %.0f dBFS (noise %.0f), gain %+.0f dB (loop allows %+.0f), out %.0f dBFS, "
                            + "compressor %.0f dB, limiter %.0f dB, gate closed %.0f %%; feedback: delay %.0f ms (moved %dx), %.0f dB of the microphone, "
                            + "taken out %.1f dB (in the pauses %.1f dB, %s), match %.2f (trimmed %+.1f ms, %dx), loop %.0f dB (worst %.0f), cut %.0f dB at %.0f Hz; howls %d, notches %s",
                    100 * dyn.speechShare(), dyn.levelDb(), cleaner.noiseDb(), dyn.gainDb(), dyn.capDb(), out, dyn.takeCompDb(), dyn.takeLimDb(),
                    100 * dyn.closedShare(), delayMs(), moves, afc.feedbackDb(), -afc.changeDb(), helpDb, useAfc ? "in use" : "standing by, " + benched + "x", afc.match(), afc.trim() / 16.0, afc.trims(), lastLoopDb, maxLoopDb, worstCutDb, worstCutHz,
                    howl.events(), howl.notchesText());
        }
        outSum = 0; outBlocks = 0; maxLoopDb = -200; worstCutDb = 0; worstCutHz = 0;
        return s + (afc.halvings() > 0 ? ", canceller halved " + afc.halvings() + "x" : "");
    }
}
