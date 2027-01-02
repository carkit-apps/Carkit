package dev.ex5.carkit.speaker;

import java.util.Locale;

/**
 * Measures the way back from the outside speaker into the microphone (0.8.x, "Measure the echo"): a short, quiet
 * sweep is sent instead of the microphone, the microphone is recorded meanwhile, and the two are compared. No Android
 * in here: desk-tested (SpeechChainTest).
 *
 * The sweep: 0.5 s of silence (the microphone's own noise), an exponential sweep from 100 Hz to 10 kHz in 3 s (Farina;
 * every frequency gets the same time per octave, and a speaker's distortion lands before the echo's start in the
 * result, so it does not spoil it), then 1 s of silence for the echo to come back.
 *
 * The result, by deconvolution (the microphone's spectrum divided by the sent sweep's, 150 Hz to 8 kHz): the echo's
 * impulse response in the canceller's own frame (sent index to microphone index), so its peak is exactly the delay the
 * canceller needs; how strong the way back is per band (the gain from a sent sample to a microphone sample, dB), its
 * strongest frequency, how long its tail rings, and the microphone's noise.
 */
public final class EchoPath {
    public static final double LEAD_SEC = 0.5, SWEEP_SEC = 3.0, TAIL_SEC = 1.2, F1 = 100, F2 = 10000;
    /** The sweep's default amplitude: about -26 dBFS, quiet outside (well under a talk at 30 %). */
    public static final int LEVEL_DEFAULT = 1600;

    public final int rate;

    public EchoPath(int rate) { this.rate = rate; }

    public int totalSamples() { return (int) ((LEAD_SEC + SWEEP_SEC + TAIL_SEC) * rate); }

    /** The whole test signal (mono), amplitude `level` (samples). */
    public short[] signal(int level) {
        short[] s = new short[totalSamples()];
        int lead = (int) (LEAD_SEC * rate), len = (int) (SWEEP_SEC * rate);
        double k = Math.log(F2 / F1), fade = 0.02 * rate;
        for (int i = 0; i < len; i++) {
            double t = i / (double) rate;
            double ph = 2 * Math.PI * F1 * SWEEP_SEC / k * (Math.exp(t / SWEEP_SEC * k) - 1);
            double w = Math.min(1, Math.min(i / fade, (len - 1 - i) / fade));
            s[lead + i] = (short) Math.round(level * w * Math.sin(ph));
        }
        return s;
    }

    /** What was found. */
    public static final class Result {
        public boolean ok;
        public String why = "";
        public double delayMs;            // sent index to microphone index, at the strongest tap
        public int delaySamples;
        public double peakDb;             // the strongest tap's height against the impulse response's noise
        public double couplingDb;         // the broadband gain sent -> microphone (mean power gain, 200 Hz to 7 kHz), dB
        public double maxDb, maxHz;       // the strongest 1/6 octave and its frequency
        public double[] bandHz = { 250, 500, 1000, 2000, 4000, 8000 };
        public double[] bandDb = new double[6];
        public double tailMs;             // the response 20 dB under its peak energy after this long
        public double noiseDbfs, micDbfs; // the microphone in the silence before, and during the sweep (rms)
        public float[] ir;                // the impulse response from 20 ms before the peak, 200 ms long
        public int irStart;               // ir[0] is this lag (samples)

        public String line() {
            if (!ok) return "not measured: " + why;
            StringBuilder b = new StringBuilder(String.format(Locale.ROOT, "delay %.1f ms, way back %.1f dB (strongest %.1f dB at %.0f Hz), bands",
                    delayMs, couplingDb, maxDb, maxHz));
            for (int i = 0; i < bandHz.length; i++) b.append(String.format(Locale.ROOT, " %s %.1f", bandHz[i] >= 1000 ? (int) (bandHz[i] / 1000) + "k" : String.valueOf((int) bandHz[i]), bandDb[i]));
            b.append(String.format(Locale.ROOT, " dB, tail %.0f ms, peak %.1f dB over the noise, microphone noise %.1f dBFS, during the sweep %.1f dBFS",
                    tailMs, peakDb, noiseDbfs, micDbfs));
            return b.toString();
        }
    }

    /**
     * sent[i]: the samples as sent (by sent index; what was dropped is not there), mic[i]: the microphone by its index.
     * minLagMs and maxLagMs bound where the echo is searched.
     */
    public Result analyse(short[] sent, int sentLen, short[] mic, int micLen, double minLagMs, double maxLagMs) {
        Result r = new Result();
        if (sentLen < rate || micLen < rate) { r.why = "too short (sent " + sentLen + ", heard " + micLen + ")"; return r; }
        int lead = (int) (LEAD_SEC * rate);
        r.noiseDbfs = rmsDb(mic, (int) (0.05 * rate), Math.min(micLen, (int) (0.45 * rate)));
        r.micDbfs = rmsDb(mic, lead, Math.min(micLen, lead + (int) (SWEEP_SEC * rate)));
        int n = 1;
        while (n < Math.max(sentLen, micLen) + (int) (maxLagMs * rate / 1000) + 16) n <<= 1;
        Fft fft = new Fft(n);
        float[] a = new float[n], b = new float[n];
        for (int i = 0; i < sentLen; i++) a[i] = sent[i];
        for (int i = 0; i < micLen; i++) b[i] = mic[i];
        int bins = n / 2 + 1;
        float[] ar = new float[bins], ai = new float[bins], br = new float[bins], bi = new float[bins];
        fft.forward(a, ar, ai);
        fft.forward(b, br, bi);
        double maxS = 0;
        for (int k = 0; k < bins; k++) maxS = Math.max(maxS, ar[k] * (double) ar[k] + ai[k] * (double) ai[k]);
        double eps = maxS * 1e-4;
        float[] hr = new float[bins], hi = new float[bins];
        for (int k = 0; k < bins; k++) {
            double f = k * (double) rate / n;
            // the band where the sweep has energy, with soft edges
            double w = f < 150 ? 0 : f < 200 ? (f - 150) / 50 : f > 8000 ? 0 : f > 7000 ? (8000 - f) / 1000 : 1;
            double s2 = ar[k] * (double) ar[k] + ai[k] * (double) ai[k];
            // B / A = B conj(A) / |A|^2
            double xr = br[k] * (double) ar[k] + bi[k] * (double) ai[k], xi = bi[k] * (double) ar[k] - br[k] * (double) ai[k];
            hr[k] = (float) (w * xr / (s2 + eps));
            hi[k] = (float) (w * xi / (s2 + eps));
        }
        float[] h = new float[n];
        fft.inverse(hr, hi, h);
        int lo = (int) (minLagMs * rate / 1000), hiLag = Math.min(n / 2 - 1, (int) (maxLagMs * rate / 1000));
        int best = -1;
        double peak = 0, sum2 = 0;
        for (int i = lo; i <= hiLag; i++) {
            double v = Math.abs(h[i]);
            sum2 += v * v;
            if (v > peak) { peak = v; best = i; }
        }
        if (best < 0) { r.why = "no echo found"; return r; }
        // the noise of the response: the median of |h| far from the peak
        int cnt = 0;
        double[] far = new double[Math.max(1, hiLag - lo + 1)];
        for (int i = lo; i <= hiLag; i++) if (Math.abs(i - best) > 0.3 * rate) far[cnt++] = Math.abs(h[i]);
        java.util.Arrays.sort(far, 0, cnt);
        double floor = cnt > 0 ? far[cnt / 2] * 1.5 + 1e-12 : 1e-12;
        r.peakDb = 20 * Math.log10(peak / floor);
        double frac = 0;
        if (best > 0) {
            double y0 = Math.abs(h[best - 1]), y1 = Math.abs(h[best]), y2 = Math.abs(h[best + 1]);
            double den = y0 - 2 * y1 + y2;
            if (den < 0) frac = 0.5 * (y0 - y2) / den;
        }
        r.delaySamples = best;
        r.delayMs = (best + frac) * 1000.0 / rate;
        // the response around the peak: 20 ms before to 200 ms after
        int from = Math.max(0, best - (int) (0.02 * rate)), len = (int) (0.22 * rate);
        r.irStart = from;
        r.ir = new float[len];
        for (int i = 0; i < len && from + i < n; i++) r.ir[i] = h[from + i];
        // the energy and its decay
        double e = 0;
        for (float v : r.ir) e += v * (double) v;
        double acc = 0, eTotal = e;
        r.tailMs = 0;
        for (int i = r.ir.length - 1; i >= 0; i--) {
            acc += r.ir[i] * (double) r.ir[i];
            if (acc > 0.01 * eTotal) { r.tailMs = (i + from - best) * 1000.0 / rate; break; }
        }
        // the transfer function of the windowed response, in bands
        int m = 1;
        while (m < len * 2) m <<= 1;
        Fft f2 = new Fft(m);
        float[] x = new float[m];
        for (int i = 0; i < len; i++) {
            double w = i < 0.01 * rate ? 0.5 - 0.5 * Math.cos(Math.PI * i / (0.01 * rate)) : i > len - 0.03 * rate ? 0.5 + 0.5 * Math.cos(Math.PI * (i - (len - 0.03 * rate)) / (0.03 * rate)) : 1;
            x[i] = (float) (r.ir[i] * w);
        }
        float[] xr = new float[m / 2 + 1], xi = new float[m / 2 + 1];
        f2.forward(x, xr, xi);
        double[] mag2 = new double[m / 2 + 1];
        for (int k = 0; k <= m / 2; k++) mag2[k] = xr[k] * (double) xr[k] + xi[k] * (double) xi[k];
        for (int bnd = 0; bnd < r.bandHz.length; bnd++) r.bandDb[bnd] = bandDb(mag2, m, r.bandHz[bnd], Math.sqrt(2));
        // the broadband gain: the mean power gain over 200 Hz .. 7 kHz (the band the sweep covers fully)
        double sumG = 0;
        int nG = 0;
        for (int k = (int) Math.ceil(200.0 * m / rate); k <= (int) (7000.0 * m / rate); k++) { sumG += mag2[k]; nG++; }
        r.couplingDb = 10 * Math.log10(sumG / Math.max(1, nG) + 1e-20);
        r.maxDb = -200;
        for (double fc = 200; fc <= 7000; fc *= Math.pow(2, 1 / 24.0)) {
            double d = bandDb(mag2, m, fc, Math.pow(2, 1 / 12.0));
            if (d > r.maxDb) { r.maxDb = d; r.maxHz = fc; }
        }
        r.ok = true;
        return r;
    }

    private double bandDb(double[] mag2, int m, double fc, double ratio) {
        int k0 = (int) Math.floor(fc / ratio * m / rate), k1 = (int) Math.ceil(fc * ratio * m / rate);
        k0 = Math.max(1, k0); k1 = Math.min(m / 2, Math.max(k0, k1));
        double s = 0;
        for (int k = k0; k <= k1; k++) s += mag2[k];
        return 10 * Math.log10(s / (k1 - k0 + 1) + 1e-20);
    }

    static double rmsDb(short[] x, int from, int to) {
        if (to <= from) return -120;
        double s = 0;
        for (int i = from; i < to; i++) s += x[i] * (double) x[i];
        return 10 * Math.log10(s / (to - from) / (32768.0 * 32768.0) + 1e-12);
    }
}
