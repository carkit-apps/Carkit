package dev.ex5.carkit.v08;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Random;

import dev.ex5.carkit.speaker.EchoPath;

/**
 * The echo measurement (EchoPath): a sweep through a pretend way back (delay, a few reflections, a level) and the
 * microphone's noise; the delay, the level and the tail must come out as put in.
 */
public class EchoPathTest {
    static final int R = 48000;

    static short[] heard(short[] sent, int delay, double gainDb, double noiseDbfs, long seed, int len) {
        Random rnd = new Random(seed);
        double g = Math.pow(10, gainDb / 20), nz = 32768 * Math.pow(10, noiseDbfs / 20);
        int[] lag = { 0, 37, 190, 610, 1500 };
        double[] amp = { 1.0, -0.5, 0.3, -0.15, 0.05 };
        short[] m = new short[len];
        for (int i = 0; i < len; i++) {
            double v = nz * rnd.nextGaussian();
            for (int t = 0; t < lag.length; t++) {
                int j = i - delay - lag[t];
                if (j >= 0 && j < sent.length) v += g * amp[t] * sent[j];
            }
            m[i] = (short) Math.max(-32768, Math.min(32767, Math.round(v)));
        }
        return m;
    }

    @Test public void finds_the_delay_and_the_level_of_the_way_back() {
        EchoPath p = new EchoPath(R);
        short[] s = p.signal(EchoPath.LEVEL_DEFAULT);
        int delay = (int) (0.2473 * R);
        short[] m = heard(s, delay, -12, -75, 1, s.length + R);
        EchoPath.Result r = p.analyse(s, s.length, m, m.length, 20, 1500);
        System.out.println("measure: " + r.line());
        assertTrue(r.why, r.ok);
        assertEquals(247.3, r.delayMs, 0.1);
        // energy of the taps: 1 + 0.25 + 0.09 + 0.0225 + 0.0025 = 1.365 -> +1.35 dB over -12 (in the 150 Hz..8 kHz band)
        assertEquals(-10.65, r.couplingDb, 1.5);
        assertTrue(r.peakDb > 30);
        assertTrue("tail " + r.tailMs, r.tailMs > 5 && r.tailMs < 40);
        assertEquals(-75, r.noiseDbfs, 1);
    }

    @Test public void a_weak_way_back_under_the_noise_is_still_found_by_the_sweep() {
        EchoPath p = new EchoPath(R);
        short[] s = p.signal(EchoPath.LEVEL_DEFAULT);
        short[] m = heard(s, (int) (0.31 * R), -45, -60, 2, s.length + R);
        EchoPath.Result r = p.analyse(s, s.length, m, m.length, 20, 1500);
        System.out.println("measure (weak): " + r.line());
        assertTrue(r.ok);
        assertEquals(310, r.delayMs, 0.2);
        assertEquals(-43.65, r.couplingDb, 3);
    }
}
