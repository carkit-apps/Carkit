package dev.ex5.carkit.speaker;

import java.util.Locale;

/**
 * The way back from the outside speaker into the microphone, as measured (EchoPath), kept for every talk (0.8.x): the
 * delay at the measurement and what it was made of, and the impulse response (48 kHz). From it: the response for the
 * 16 kHz feedback canceller (so it cancels from the first word) and the coupling per frequency for the feedback-safe
 * cuts (SpeechChain). Kept as a small text file; Carkit carries one measured on an EX5 (
 * assets/speaker/echo-model-default.txt) for a car that was never measured. No Android in here.
 */
public final class EchoModel {
    public double delay48;          // sent index to microphone index at the response's peak (48 kHz samples)
    public double offset48;         // of which: the head unit (microphone index minus sent index when written)
    public double cluster48;        // of which: the cluster (sent to played, from its sound card)
    public int irStart48;           // ir48[0] is this lag
    public float[] ir48 = new float[0];
    public String source = "mic", when = "";

    /** The part that does not move: the air, the microphone's own latency (48 kHz samples). */
    public double acoustic48() { return delay48 - offset48 - cluster48; }

    public static EchoModel from(EchoPath.Result r, double offset48, double cluster48, String source, String when) {
        EchoModel m = new EchoModel();
        m.delay48 = r.delayMs * 48.0;
        m.offset48 = offset48;
        m.cluster48 = cluster48;
        m.irStart48 = r.irStart;
        m.ir48 = r.ir.clone();
        m.source = source;
        m.when = when;
        return m;
    }

    public String toText() {
        StringBuilder b = new StringBuilder();
        b.append("# Carkit: the way back from the outside speaker into the microphone (EchoModel)\n");
        b.append(String.format(Locale.ROOT, "delay48 %.2f\noffset48 %.1f\ncluster48 %.1f\nsource %s\nwhen %s\nirStart48 %d\nir48", delay48, offset48, cluster48, source, when, irStart48));
        for (float v : ir48) b.append(' ').append(String.format(Locale.ROOT, "%.6g", v));
        b.append('\n');
        return b.toString();
    }

    /** Reads toText()'s form; null when it is not one. */
    public static EchoModel parse(String text) {
        if (text == null) return null;
        EchoModel m = new EchoModel();
        boolean ir = false;
        try {
            for (String line : text.split("\n")) {
                String l = line.trim();
                if (l.isEmpty() || l.startsWith("#")) continue;
                String[] p = l.split("\\s+");
                switch (p[0]) {
                    case "delay48": m.delay48 = Double.parseDouble(p[1]); break;
                    case "offset48": m.offset48 = Double.parseDouble(p[1]); break;
                    case "cluster48": m.cluster48 = Double.parseDouble(p[1]); break;
                    case "source": m.source = p.length > 1 ? p[1] : "mic"; break;
                    case "when": m.when = l.substring(4).trim(); break;
                    case "irStart48": m.irStart48 = Integer.parseInt(p[1]); break;
                    case "ir48":
                        m.ir48 = new float[p.length - 1];
                        for (int i = 1; i < p.length; i++) m.ir48[i - 1] = Float.parseFloat(p[i]);
                        ir = true;
                        break;
                    default: break;
                }
            }
        } catch (RuntimeException e) {
            return null;
        }
        return ir && m.ir48.length > 100 && m.delay48 > 0 ? m : null;
    }

    /**
     * The response as the 16 kHz chain sees it (through the up- and the down-sampler), from the 16 kHz sample sent at
     * index 0: g[t] is heard t samples later. Its strongest tap is at {@link #peak16}.
     */
    public float[] ir16() {
        int len16 = (irStart48 + ir48.length) / 3 + 64;
        // a 16 kHz impulse through the up-sampler
        Resampler3.Up up = new Resampler3.Up();
        float[] imp = new float[len16], u48 = new float[len16 * 3];
        imp[0] = 1f;
        up.process(imp, len16, u48);
        // through the way back (48 kHz), then the down-sampler
        int n48 = len16 * 3;
        float[] z = new float[n48];
        for (int i = 0; i < n48; i++) {
            double s = 0;
            int from = Math.max(0, i - irStart48 - ir48.length + 1), to = Math.min(i - irStart48, Resampler3.TAPS - 1);
            for (int j = from; j <= to; j++) s += u48[j] * ir48[i - irStart48 - j];
            z[i] = (float) s;
        }
        return down(z);
    }

    private static float[] down(float[] z) {
        // the down-sampler on floats (the same filter and phase as Resampler3.Down on shorts)
        float[] out = new float[z.length / 3];
        int o = 0;
        for (int i = 2; i < z.length && o < out.length; i += 3) {
            double y = 0;
            for (int t = 0; t < Resampler3.TAPS; t++) { int k = i - t; if (k >= 0) y += Resampler3.H[t] * z[k]; }
            out[o++] = (float) y;
        }
        return out;
    }

    public static int peak16(float[] g) {
        int best = 0;
        for (int i = 1; i < g.length; i++) if (Math.abs(g[i]) > Math.abs(g[best])) best = i;
        return best;
    }

    /**
     * The coupling per bin of the 16 kHz, 256-point grid (power gain), from the response: the strongest within half a
     * bin either side (a peak between two bins counts fully), and 3 dB more for safety.
     */
    public float[] profile() {
        float[] g = ir16();
        int n = 4096;
        float[] x = new float[n];
        int p = peak16(g), from = Math.max(0, p - 16);
        for (int i = 0; i < n && from + i < g.length; i++) x[i] = g[from + i];
        Fft f = new Fft(n);
        float[] re = new float[n / 2 + 1], im = new float[n / 2 + 1];
        f.forward(x, re, im);
        float[] prof = new float[SpeechCleaner.BINS];
        int ratio = n / SpeechCleaner.N;
        for (int k = 0; k < prof.length; k++) {
            float m = 0;
            for (int j = k * ratio - ratio / 2; j <= k * ratio + ratio / 2; j++) {
                if (j < 0 || j > n / 2) continue;
                m = Math.max(m, re[j] * re[j] + im[j] * im[j]);
            }
            prof[k] = m * 2f;
        }
        return prof;
    }
}
