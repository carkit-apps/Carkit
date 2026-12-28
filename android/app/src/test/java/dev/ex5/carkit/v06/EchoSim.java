package dev.ex5.carkit.v06;

import java.util.Random;

import dev.ex5.carkit.speaker.EchoCanceller;
import dev.ex5.carkit.speaker.Gain;

/**
 * The desk's stand-ins for the car, for EchoCancellerTest: a speech-like voice (pitch, formants, syllables, pauses,
 * some hiss sounds), an echo path (the outside speaker back into the cabin: a delay, a few reflections, the body's
 * low-pass, a level, optionally the speaker's distortion), and the Loudspeaker's whole loop (microphone, canceller,
 * Gain, the sent sound, the echo of it back into the microphone).
 */
public final class EchoSim {
    static final int RATE = 48000;

    private EchoSim() {}

    /** A speech-like voice, n samples, about rmsDb dBFS while talking; talk = the share of time talking (0..1). */
    public static float[] voice(int n, double rmsDb, long seed, double talk) {
        Random r = new Random(seed);
        float[] out = new float[n];
        boolean[] on = new boolean[n];
        double[][] vowels = { { 730, 1090, 2440 }, { 270, 2290, 3010 }, { 300, 870, 2240 }, { 530, 1840, 2480 },
                { 570, 840, 2410 }, { 440, 1020, 2240 }, { 660, 1720, 2410 }, { 490, 1350, 1690 } };
        double base = 105 + r.nextDouble() * 70;
        double phase = 0, glPrev = 0;
        double[] fs1 = new double[3], fs2 = new double[3];
        int i = 0;
        while (i < n) {
            // a word: 1 to 4 syllables, then a pause
            int syl = 1 + r.nextInt(4);
            for (int s = 0; s < syl && i < n; s++) {
                int len = (int) ((0.12 + r.nextDouble() * 0.18) * RATE);
                boolean hiss = r.nextDouble() < 0.18;
                double[] f = vowels[r.nextInt(vowels.length)];
                double f0a = base * (0.85 + 0.3 * r.nextDouble()), f0b = base * (0.85 + 0.3 * r.nextDouble());
                double amp = 0.6 + 0.4 * r.nextDouble();
                // formant resonators (two-pole), set per syllable
                double[] c1 = new double[3], c2 = new double[3], g = new double[3];
                for (int k = 0; k < 3; k++) {
                    double bw = 70 + 30 * k, rr = Math.exp(-Math.PI * bw / RATE);
                    c1[k] = 2 * rr * Math.cos(2 * Math.PI * f[k] * (0.95 + 0.1 * r.nextDouble()) / RATE);
                    c2[k] = -rr * rr;
                    g[k] = (1 - rr) * (k == 0 ? 1.0 : k == 1 ? 0.7 : 0.4);
                }
                double hp = 0, hpx = 0;
                for (int j = 0; j < len && i < n; j++, i++) {
                    double t = j / (double) len;
                    double env = amp * Math.min(1, Math.min(t / 0.12, (1 - t) / 0.25));
                    double v;
                    if (hiss) {
                        double w = r.nextGaussian();
                        hp = 0.6 * (hp + w - hpx);      // a rough high-pass: "s", "f", "sh"
                        hpx = w;
                        v = 0.35 * hp;
                    } else {
                        double f0 = f0a + (f0b - f0a) * t;
                        phase += f0 / RATE;
                        if (phase >= 1) phase -= 1;
                        double gl = phase < 0.6 ? Math.pow(Math.sin(Math.PI * phase / 0.6), 2) : 0;   // the glottal pulse
                        double src = (gl - glPrev) * 40 + 0.02 * r.nextGaussian();
                        glPrev = gl;
                        v = 0;
                        for (int k = 0; k < 3; k++) {
                            double y = g[k] * src + c1[k] * fs1[k] + c2[k] * fs2[k];
                            fs2[k] = fs1[k]; fs1[k] = y;
                            v += y;
                        }
                    }
                    out[i] = (float) (v * env);
                    on[i] = true;
                }
            }
            // the pause after the word: longer when talking less
            double pause = (0.08 + r.nextDouble() * 0.5) * (talk >= 0.95 ? 0.3 : (1 - talk) / 0.4);
            int len = (int) (pause * RATE);
            for (int j = 0; j < len && i < n; j++, i++) { out[i] = 0; on[i] = false; }
        }
        double e = 0;
        int c = 0;
        for (int j = 0; j < n; j++) if (on[j]) { e += out[j] * (double) out[j]; c++; }
        double rms = Math.sqrt(e / Math.max(1, c));
        double want = 32768 * Math.pow(10, rmsDb / 20);
        for (int j = 0; j < n; j++) out[j] = (float) (out[j] * want / rms);
        return out;
    }

    /** White noise at rmsDb dBFS, low-passed a little (a car's cabin rumble is mostly low; the high-pass is the canceller's). */
    public static float[] noise(int n, double rmsDb, long seed) {
        Random r = new Random(seed);
        float[] out = new float[n];
        double a = 32768 * Math.pow(10, rmsDb / 20), y = 0;
        for (int i = 0; i < n; i++) { y = 0.7 * y + 0.3 * r.nextGaussian(); out[i] = (float) y; }
        double e = 0;
        for (float v : out) e += v * (double) v;
        double k = a / Math.sqrt(e / n);
        for (int i = 0; i < n; i++) out[i] = (float) (out[i] * k);
        return out;
    }

    /** The echo path: a direct sound, reflections over about 25 ms, the body's low-pass at about 3 kHz; total gain levelDb. */
    static float[] path(double levelDb, long seed) {
        Random r = new Random(seed);
        int len = (int) (0.025 * RATE);
        float[] h = new float[len];
        h[0] = 1f;
        for (int i = 1; i < len; i++) if (r.nextDouble() < 0.02) h[i] = (float) (0.5 * r.nextGaussian() * Math.exp(-i / (0.008 * RATE)));
        // low-pass (one pole, about 3 kHz), twice
        for (int pass = 0; pass < 2; pass++) {
            double a = Math.exp(-2 * Math.PI * 3000.0 / RATE), y = 0;
            for (int i = 0; i < len; i++) { y = (1 - a) * h[i] + a * y; h[i] = (float) y; }
        }
        double e = 0;
        for (float v : h) e += v * (double) v;
        double k = Math.pow(10, levelDb / 20) / Math.sqrt(e);
        for (int i = 0; i < len; i++) h[i] = (float) (h[i] * k);
        return h;
    }

    /** The echo at the microphone of what was played: out[m] = sum h[t] * played[m - delay - t] (distort: the speaker's). */
    static float echoAt(float[] played, long m, int delay, float[] h, boolean distort) {
        double s = 0;
        long base = m - delay;
        for (int t = 0; t < h.length; t++) {
            long i = base - t;
            if (i < 0 || i >= played.length) continue;
            float x = played[(int) i];
            if (x == 0f || h[t] == 0f) continue;
            if (distort) x = speaker(x);
            s += h[t] * x;
        }
        return (float) s;
    }

    /** A small speaker driven hard: soft clipping above about a third of full scale. */
    public static float speaker(float x) {
        double u = x / 32768.0;
        return (float) (32768 * Math.tanh(1.3 * u) / 1.3);
    }

    static double energy(float[] x, int from, int to) {
        double e = 0;
        for (int i = Math.max(0, from); i < Math.min(x.length, to); i++) e += x[i] * (double) x[i];
        return e;
    }

    static double db(double ratio) { return 10 * Math.log10(Math.max(1e-30, ratio)); }

    static short clip(float v) { int s = Math.round(v); return (short) (s > 32767 ? 32767 : s < -32768 ? -32768 : s); }

    /**
     * Open loop: the sent sound is `far` (not made from the microphone), the microphone hears its echo plus `near`
     * plus noise. Returns the canceller's output (aligned: out[i] belongs to mic[i]) in [0]; the echo alone in [1].
     * delayAt: the delay at each second (a jump when the player ran dry).
     */
    static float[][] openLoop(EchoCanceller aec, float[] far, float[] near, float[] noise, float[] h, int[] delayBySecond, boolean distort) {
        return openLoop(aec, far, near, noise, h, delayBySecond, distort, null);
    }

    /** The same, with `each` told the sample index before each 10 ms (to switch something during the run). */
    static float[][] openLoop(EchoCanceller aec, float[] far, float[] near, float[] noise, float[] h, int[] delayBySecond, boolean distort,
                              java.util.function.IntConsumer each) {
        int n = far.length, chunk = RATE / 100;
        float[] echo = new float[n], out = new float[n];
        short[] mic = new short[chunk], o = new short[chunk], ref = new short[chunk];
        int lat = aec.latency();
        for (int at = 0; at < n; at += chunk) {
            int len = Math.min(chunk, n - at);
            if (each != null) each.accept(at);
            // what is sent now (the canceller sees it at once; the speaker plays it `delay` later)
            for (int j = 0; j < len; j++) ref[j] = clip(far[at + j]);
            aec.pushReference(ref, 0, len);
            int delay = delayBySecond[Math.min(delayBySecond.length - 1, at / RATE)];
            for (int j = 0; j < len; j++) {
                int m = at + j;
                echo[m] = echoAt(far, m, delay, h, distort);
                mic[j] = clip(echo[m] + (near == null ? 0 : near[m]) + (noise == null ? 0 : noise[m]));
            }
            aec.process(mic, len, o);
            for (int j = 0; j < len; j++) { int m = at + j - lat; if (m >= 0) out[m] = o[j]; }
        }
        return new float[][] { out, echo };
    }

    /** What a closed-loop run gives. */
    static final class Loop {
        float[] sent, mic;
        double pauseDb, talkDb;
        int maxPausePeak;
    }

    /**
     * The real thing: the talker's voice (plus noise) into the microphone, the canceller (or none), Gain at
     * volume/boost, the result sent (and given to the canceller), played `delay` later and heard through h.
     */
    static Loop closedLoop(EchoCanceller aec, float[] voice, float[] noise, float[] h, int delay, int volume, int boostDb, boolean distort) {
        int n = voice.length, chunk = RATE / 100;
        Gain gain = new Gain(RATE);
        gain.setVolume(volume);
        float factor = Gain.factor(volume, boostDb);
        float[] sent = new float[n], micAll = new float[n];
        short[] mic = new short[chunk], o = new short[chunk];
        byte[] bytes = new byte[chunk * 4];
        int sentCount = 0;
        for (int at = 0; at < n; at += chunk) {
            int len = Math.min(chunk, n - at);
            for (int j = 0; j < len; j++) {
                int m = at + j;
                float e = echoAt(sent, m, delay, h, distort);
                micAll[m] = e + voice[m] + (noise == null ? 0 : noise[m]);
                mic[j] = clip(micAll[m]);
            }
            if (aec != null) aec.process(mic, len, o); else System.arraycopy(mic, 0, o, 0, len);
            gain.process(o, len, factor, bytes);
            if (aec != null) aec.pushReferenceStereo(bytes, len * 4);
            for (int j = 0; j < len && sentCount < n; j++) sent[sentCount++] = (short) ((bytes[j * 4] & 255) | (bytes[j * 4 + 1] << 8));
        }
        Loop l = new Loop();
        l.sent = sent;
        l.mic = micAll;
        return l;
    }
}
