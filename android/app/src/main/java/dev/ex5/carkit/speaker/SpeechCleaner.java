package dev.ex5.carkit.speaker;

import java.util.Arrays;

/**
 * Noise suppression and the per-frequency gains (high-pass, presence, the feedback-safe cuts) of the Loudspeaker's
 * speech chain (0.8.x), at 16 kHz in one short-time spectrum (256-point frames every 128 samples, square-root Hann
 * windows, so 8 ms of delay). No Android in here.
 *
 * The noise: its spectrum is followed by the speech-presence-probability method of Gerkmann and Hendriks (2012:
 * "Unbiased MMSE-based noise power estimation with low complexity and low tracking delay"), which needs no minimum
 * search and follows a change of the noise within about a second. The gain per frequency is a Wiener gain on the
 * decision-directed a-priori SNR (Ephraim and Malah), never below -15 dB (no "musical" noise, the voice stays natural).
 *
 * It also says how sure it is that someone is speaking now, which keys the gate and the level control: the level from
 * 300 Hz to 3.5 kHz against its own floor (the floor follows the quietest moments: down at once, up 3 dB/s), 0 at
 * 6 dB above the floor, 1 from 12 dB above. (The per-frequency probability above is the right thing for the noise,
 * but too unsteady on a voice's harmonics to key a gate.)
 *
 * The other gains (setEq, per frequency, power) are set by SpeechChain and applied in the same spectrum, so they
 * add no delay: the high-pass, the presence lift, and the cuts that keep the loop through the outside speaker stable.
 */
public final class SpeechCleaner {
    public static final int N = 256, HOP = 128, BINS = N / 2 + 1, RATE = 16000;
    /** The least noise gain (-15 dB). */
    public static final float FLOOR = 0.178f;
    private static final double XI_H1 = 31.62, ALPHA_DD = 0.98, ALPHA_POW = 0.894, ALPHA_P = 0.95;

    private final Fft fft = new Fft(N);
    private final float[] win = new float[N], inBuf = new float[N], ola = new float[HOP], re = new float[BINS], im = new float[BINS], t = new float[N];
    private final float[] noise = new float[BINS], pbar = new float[BINS], gPrev = new float[BINS], gammaPrev = new float[BINS];
    private final float[] eq = new float[BINS], gain = new float[BINS];
    private int frames;
    private boolean suppress = true;
    private float speech, frameDb = -100, noiseDb = -100, bandDb = -100, floorDb = Float.NaN;
    private final int k300 = 300 * N / RATE, k3500 = 3500 * N / RATE;

    public SpeechCleaner() {
        for (int i = 0; i < N; i++) win[i] = (float) Math.sin(Math.PI * (i + 0.5) / N);
        Arrays.fill(eq, 1f);
        Arrays.fill(gPrev, 1f);
    }

    /** Noise suppression on or off (the other gains stay). */
    public void setSuppress(boolean on) { suppress = on; }

    /** Per-frequency power gains (BINS), applied with the noise gain. */
    public void setEq(float[] powerGain) {
        for (int k = 0; k < BINS; k++) eq[k] = (float) Math.sqrt(Math.max(0f, powerGain[k]));
    }

    /** HOP samples in, HOP samples out (HOP late). */
    public void process(float[] x, float[] y) {
        System.arraycopy(inBuf, HOP, inBuf, 0, N - HOP);
        System.arraycopy(x, 0, inBuf, N - HOP, HOP);
        for (int i = 0; i < N; i++) t[i] = inBuf[i] * win[i];
        fft.forward(t, re, im);
        frames++;
        double sumB = 0, sumP = 0, sumN = 0;
        for (int k = 0; k < BINS; k++) {
            float p = re[k] * re[k] + im[k] * im[k];
            sumP += p;
            if (k >= k300 && k <= k3500) sumB += p;
            if (frames <= 8) {
                // the first 64 ms: the noise is what is there (a talk starts with the button, before the first word)
                noise[k] = frames == 1 ? p : noise[k] + (p - noise[k]) / frames;
                gain[k] = 1f;
                continue;
            }
            float nk = Math.max(noise[k], 1e-3f);
            double gamma = p / nk;
            double ph1 = 1.0 / (1.0 + (1.0 + XI_H1) * Math.exp(-gamma * XI_H1 / (1.0 + XI_H1)));
            pbar[k] = (float) (ALPHA_P * pbar[k] + (1 - ALPHA_P) * ph1);
            if (pbar[k] > 0.99f) ph1 = Math.min(ph1, 0.99);
            double est = (1 - ph1) * p + ph1 * nk;
            noise[k] = (float) (ALPHA_POW * nk + (1 - ALPHA_POW) * est);
            // the Wiener gain on the decision-directed a-priori SNR
            double xi = ALPHA_DD * gPrev[k] * gPrev[k] * gammaPrev[k] + (1 - ALPHA_DD) * Math.max(gamma - 1, 0);
            xi = Math.max(xi, 1e-3);
            float g = (float) (xi / (1 + xi));
            gPrev[k] = g;
            gammaPrev[k] = (float) Math.min(gamma, 1e4);
            gain[k] = suppress ? Math.max(FLOOR, g) : 1f;
        }
        for (int k = 0; k < BINS; k++) sumN += noise[k];
        bandDb = (float) (10 * Math.log10(4 * sumB / ((double) N * N) / (32768.0 * 32768) + 1e-12));
        if (Float.isNaN(floorDb) || bandDb < floorDb) floorDb = Float.isNaN(floorDb) ? bandDb : floorDb + 0.5f * (bandDb - floorDb);
        else floorDb += 3f * HOP / RATE;
        speech = frames <= 8 ? 0f : Math.max(0f, Math.min(1f, (bandDb - floorDb - 6f) / 6f));
        // (half the bins hold half the power: sum = N / 2 * sum(x^2 w^2) = N^2 sigma^2 / 4 with the sine window)
        frameDb = (float) (10 * Math.log10(4 * sumP / ((double) N * N) / (32768.0 * 32768) + 1e-12));
        noiseDb = (float) (10 * Math.log10(4 * sumN / ((double) N * N) / (32768.0 * 32768) + 1e-12));
        for (int k = 0; k < BINS; k++) { float g = gain[k] * eq[k]; re[k] *= g; im[k] *= g; }
        fft.inverse(re, im, t);
        for (int j = 0; j < HOP; j++) y[j] = ola[j] + t[j] * win[j];
        for (int j = 0; j < HOP; j++) ola[j] = t[HOP + j] * win[HOP + j];
    }

    /** How sure it is that someone speaks in the last frame (0..1). */
    public float speech() { return speech; }
    /** The last frame's level and the noise's (dBFS, rms). */
    public float frameDb() { return frameDb; }
    public float noiseDb() { return noiseDb; }
}
