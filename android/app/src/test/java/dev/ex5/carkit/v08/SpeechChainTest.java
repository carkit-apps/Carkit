package dev.ex5.carkit.v08;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Locale;

import dev.ex5.carkit.speaker.FreqShifter;
import dev.ex5.carkit.speaker.Fft;
import dev.ex5.carkit.speaker.Resampler3;
import dev.ex5.carkit.speaker.SpeechChain;

/**
 * The 0.8.x speech chain against 0.6.8's, in the whole loop through the way back measured on the car (LoopSim). The
 * numbers are printed ("loop: ...").
 *
 * - howl margin: how much louder the way back may get (a window open) before the loop rings on by itself after the
 *   talker stops (the loudest 100 ms in the second after the last word within 15 dB of the speech);
 * - echo: what the way back adds to what goes out while talking (the run with it against the same run without it),
 *   and what still comes out 0.3 to 1.5 s after the last word.
 */
public class SpeechChainTest {
    static final int R = 48000;
    static void say(String s) { System.out.println("loop: " + s); }

    static float STEP = System.getenv("AFC_STEP") == null ? 0.002f : Float.parseFloat(System.getenv("AFC_STEP"));

    static SpeechChain newChain(LoopSim sim, int volume) {
        SpeechChain c = new SpeechChain(20f);
        c.setCancellerStep(STEP);
        c.setModel(sim.model, true);
        c.setVolume(volume, 12);
        c.startSession();
        return c;
    }

    static final class Result { double talkDb, tailDb, ringDb, feedbackDb, repeatDb, repeatBaseDb, erleDb = Double.NaN, echoDb; boolean howl; }

    static Result measure(LoopSim sim, java.util.function.Supplier<LoopSim.Chain> make, double extraDb) {
        sim.extraDb = extraDb;
        LoopSim.Chain made = make.get();
        LoopSim.Run with = sim.run(made, 8, 4, -40, -78);
        sim.watch = null;
        sim.extraDb = -200;
        LoopSim.Run without = sim.run(make.get(), 8, 4, -40, -78);
        Result r = new Result();
        int end = with.voiceEnd;
        r.talkDb = LoopSim.powerDb(with.sent, R, end);
        r.tailDb = LoopSim.powerDb(with.sent, end + (int) (0.3 * R), end + (int) (1.5 * R)) - r.talkDb;
        r.ringDb = LoopSim.maxWindowDb(with.sent, end + R, with.sent.length) - r.talkDb;
        r.howl = r.ringDb > -15;
        float[] d = new float[end];
        for (int i = 0; i < end; i++) d[i] = with.sent[i] - without.sent[i];
        r.feedbackDb = LoopSim.powerDb(d, R, end) - LoopSim.powerDb(without.sent, R, end);
        r.repeatDb = repeat(with.sent, R, end);
        r.repeatBaseDb = repeat(without.sent, R, end);
        if (with.echo16 > 0 && with.residual16 > 0) r.erleDb = 10 * Math.log10(with.echo16 / with.residual16);
        r.echoDb = LoopSim.powerDb(with.echo, R, end);
        return r;
    }

    /**
     * How strongly what goes out repeats itself one loop later (dB): the highest normalised correlation of the output
     * (pre-emphasised) with itself at 150 to 300 ms. A clean voice: about -20 dB or lower (its own rhythm); an echo at
     * -10 dB: about -10 dB.
     */
    static double repeat(float[] x, int from, int to) {
        int len = to - from, n = 1;
        while (n < 2 * len) n <<= 1;
        float[] a = new float[n];
        for (int i = 1; i < len; i++) a[i] = x[from + i] - 0.95f * x[from + i - 1];
        Fft f = new Fft(n);
        float[] re = new float[n / 2 + 1], im = new float[n / 2 + 1], c = new float[n];
        f.forward(a, re, im);
        for (int k = 0; k <= n / 2; k++) { re[k] = re[k] * re[k] + im[k] * im[k]; im[k] = 0; }
        f.inverse(re, im, c);
        double best = 0;
        for (int l = (int) (0.150 * R); l <= (int) (0.300 * R); l++) best = Math.max(best, Math.abs(c[l]) / (c[0] + 1e-9));
        return 20 * Math.log10(best + 1e-9);
    }

    static String line(String name, Result r) {
        return String.format(Locale.ROOT, "%-30s out %6.1f dBFS, echo at the microphone %6.1f dBFS%s, repeats %6.1f dB (without the way back %6.1f), after the last word %6.1f dB, ringing %6.1f dB%s",
                name, r.talkDb, r.echoDb, Double.isNaN(r.erleDb) ? "" : String.format(Locale.ROOT, ", canceller takes out %.1f dB", r.erleDb),
                r.repeatDb, r.repeatBaseDb, r.tailDb, r.ringDb, r.howl ? "  HOWLS" : "");
    }

    /** The highest extra coupling (3 dB steps from 0) at which it does not howl; -3 if it howls already at 0. */
    static double margin(LoopSim sim, java.util.function.Supplier<LoopSim.Chain> make) {
        double ok = -3;
        for (double x = 0; x <= 36; x += 3) {
            sim.extraDb = x;
            LoopSim.Run run = sim.run(make.get(), 6, 3, -40, -78);
            double talk = LoopSim.powerDb(run.sent, R, run.voiceEnd);
            double ring = LoopSim.maxWindowDb(run.sent, run.voiceEnd + R, run.sent.length) - talk;
            if (ring > -15) break;
            ok = x;
        }
        return ok;
    }

    @Test public void the_resampler_passes_speech_and_stops_images() {
        Resampler3.Down d = new Resampler3.Down();
        Resampler3.Up u = new Resampler3.Up();
        int n = 48000;
        for (double f : new double[] { 300, 1000, 3000, 6000 }) {
            short[] x = new short[n];
            for (int i = 0; i < n; i++) x[i] = (short) Math.round(10000 * Math.sin(2 * Math.PI * f * i / R));
            float[] y = new float[n / 3], z = new float[n];
            d.process(x, n, y);
            u.process(y, n / 3, z);
            double ex = 0, ez = 0;
            for (int i = n / 2; i < n; i++) { ex += x[i] * (double) x[i]; ez += z[i] * (double) z[i]; }
            double db = 10 * Math.log10(ez / ex);
            say(String.format(Locale.ROOT, "resampler %.0f Hz: %.2f dB", f, db));
            assertEquals(0, db, f <= 3000 ? 0.1 : 0.5);
        }
    }

    @Test public void the_shifter_moves_a_tone_up_by_5_hz() {
        FreqShifter s = new FreqShifter(16000, 5);
        int n = 16384 * 4;
        float[] x = new float[n];
        for (int i = 0; i < n; i++) x[i] = (float) Math.sin(2 * Math.PI * 1000 * i / 16000.0);
        s.process(x, n);
        Fft f = new Fft(16384 * 2);
        float[] t = new float[16384 * 2], re = new float[16385], im = new float[16385];
        for (int i = 0; i < t.length; i++) t[i] = (float) (x[n - t.length + i] * (0.5 - 0.5 * Math.cos(2 * Math.PI * (i + 0.5) / t.length)));
        f.forward(t, re, im);
        int best = 0;
        double total = 0;
        for (int k = 0; k <= 16384; k++) { double p = re[k] * re[k] + im[k] * im[k]; total += p; if (p > re[best] * re[best] + im[best] * im[best]) best = k; }
        double hz = best * 16000.0 / t.length;
        double at = 0;
        for (int k = best - 3; k <= best + 3; k++) at += re[k] * re[k] + im[k] * im[k];
        say(String.format(Locale.ROOT, "shifter: 1000 Hz -> %.2f Hz, %.1f dB of the power there", hz, 10 * Math.log10(at / total)));
        assertEquals(1005, hz, 0.6);
        assertTrue(at / total > 0.99);
    }

    @Test public void the_loop_through_the_measured_way_back() throws Exception {
        LoopSim sim = new LoopSim();
        say(line("0.6.8, 100 % +30 dB", measure(sim, () -> LoopSim.old(100, 30, true, 100), 0)));
        say(line("0.6.8, default 300 % +12 dB", measure(sim, () -> LoopSim.old(300, 12, true, 100), 0)));
        SpeechChain[] last = new SpeechChain[1];
        Result n100 = measure(sim, () -> { last[0] = newChain(sim, 100); sim.watch = last[0]; return LoopSim.chain(last[0]); }, 0);
        say("  (the last run's log line: " + last[0].takeLine() + ")");
        say(line("0.8.x, 100 %", n100));
        Result n300 = measure(sim, () -> { SpeechChain c = newChain(sim, 300); sim.watch = c; return LoopSim.chain(c); }, 0);
        say(line("0.8.x, 300 %", n300));
        Result nNo = measure(sim, () -> { SpeechChain c = new SpeechChain(20f); c.setModel(sim.model, false); c.setCancellerStep(0); c.setVolume(300, 12); c.startSession(); sim.watch = c; return LoopSim.chain(c); }, 0);
        say(line("0.8.x, 300 %, no canceller", nNo));
        assertTrue(!n100.howl && !n300.howl);
    }

    @Test public void how_much_louder_the_way_back_may_get() throws Exception {
        LoopSim sim = new LoopSim();
        double o1 = margin(sim, () -> LoopSim.old(100, 30, true, 100));
        double o2 = margin(sim, () -> LoopSim.old(300, 12, true, 100));
        double n1 = margin(sim, () -> LoopSim.chain(newChain(sim, 100)));
        double n3 = margin(sim, () -> LoopSim.chain(newChain(sim, 300)));
        say(String.format(Locale.ROOT, "howl margin: 0.6.8 +30 dB %+.0f dB, 0.6.8 default %+.0f dB, 0.8.x 100 %% %+.0f dB, 0.8.x 300 %% %+.0f dB", o1, o2, n1, n3));
        assertTrue(n1 >= 6 && n3 >= 6);
    }
}
