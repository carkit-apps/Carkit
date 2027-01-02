package dev.ex5.carkit.speaker;

/**
 * 48 kHz to 16 kHz and back (by 3), for the Loudspeaker's speech chain, which works at 16 kHz (speech up to 7 kHz:
 * what an outdoor speaker plays, a third of the work). One linear-phase FIR (96 taps, Kaiser beta 8, flat to about
 * 6.3 kHz, about -75 dB from 8.9 kHz), used as a polyphase filter both ways. Each way delays by 47.5 samples at 48 kHz
 * (about 1 ms). No Android in here.
 */
public final class Resampler3 {
    public static final int TAPS = 96, PHASE = TAPS / 3;
    /** The delay of one way, in 48 kHz samples. */
    public static final double DELAY48 = (TAPS - 1) / 2.0;
    static final float[] H = design();

    static float[] design() {
        float[] h = new float[TAPS];
        double fc = 7600.0 / 48000, beta = 8.0, i0b = i0(beta), sum = 0;
        for (int t = 0; t < TAPS; t++) {
            double x = t - (TAPS - 1) / 2.0;
            double sinc = x == 0 ? 2 * fc : Math.sin(2 * Math.PI * fc * x) / (Math.PI * x);
            double r = 2.0 * t / (TAPS - 1) - 1;
            double w = i0(beta * Math.sqrt(Math.max(0, 1 - r * r))) / i0b;
            h[t] = (float) (sinc * w);
            sum += h[t];
        }
        for (int t = 0; t < TAPS; t++) h[t] /= sum;
        return h;
    }

    static double i0(double x) {
        double s = 1, term = 1;
        for (int k = 1; k < 40; k++) { term *= (x / (2 * k)) * (x / (2 * k)); s += term; }
        return s;
    }

    /** 48 kHz in, every third sample out (low-passed first). Any number of samples per call. */
    public static final class Down {
        private final float[] hist = new float[TAPS * 2];
        private int pos, phase;

        /** Returns the number of 16 kHz samples written to out. */
        public int process(short[] in, int n, float[] out) {
            int o = 0;
            for (int i = 0; i < n; i++) {
                hist[pos] = in[i];
                hist[pos + TAPS] = in[i];
                pos = (pos + 1) % TAPS;
                if (++phase == 3) {
                    phase = 0;
                    // newest sample at hist[pos - 1 (+TAPS)]: y = sum h[t] x[newest - t]
                    double y = 0;
                    int base = pos + TAPS - 1;
                    for (int t = 0; t < TAPS; t++) y += H[t] * hist[base - t];
                    out[o++] = (float) y;
                }
            }
            return o;
        }
    }

    /** 16 kHz in, three samples out for each (the images above 8 kHz filtered out). */
    public static final class Up {
        private final float[] hist = new float[PHASE * 2];
        private int pos;

        /** n samples in, 3 * n out. */
        public void process(float[] in, int n, float[] out) {
            for (int j = 0; j < n; j++) {
                hist[pos] = in[j];
                hist[pos + PHASE] = in[j];
                pos = (pos + 1) % PHASE;
                int base = pos + PHASE - 1;
                for (int r = 0; r < 3; r++) {
                    double y = 0;
                    for (int q = 0; q < PHASE; q++) y += H[3 * q + r] * hist[base - q];
                    out[3 * j + r] = (float) (3 * y);
                }
            }
        }
    }
}
