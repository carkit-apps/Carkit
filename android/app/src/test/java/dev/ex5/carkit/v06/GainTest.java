package dev.ex5.carkit.v06;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import dev.ex5.carkit.speaker.Gain;

/** The volume curve, the high-pass and the limiter: never a clipped sample, stereo out. */
public class GainTest {
    static short[] sine(int n, double freq, double amp, int rate) {
        short[] s = new short[n];
        for (int i = 0; i < n; i++) s[i] = (short) Math.round(amp * Math.sin(2 * Math.PI * freq * i / rate));
        return s;
    }

    static int sample(byte[] out, int i, int ch) { return (short) ((out[i * 4 + ch * 2] & 255) | (out[i * 4 + ch * 2 + 1] << 8)); }

    @Test public void the_volume_curve() {
        assertEquals(0f, Gain.factor(0, 12), 0f);
        assertEquals(0f, Gain.factor(-5, 12), 0f);
        assertEquals(Math.pow(10, 12 / 20.0), Gain.factor(100, 12), 1e-4);      // 100 % = the boost
        assertEquals(1.0, Gain.factor(100, 0), 1e-6);
        assertEquals(Math.pow(10, -12.04 / 20.0), Gain.factor(50, 0), 1e-3);     // half the slider: about -12 dB
        // 0.6.1: above 100 % the drive, 18 dB at 300 %, and no further
        assertEquals(Math.pow(10, (12 + 9) / 20.0), Gain.factor(200, 12), 1e-3);
        assertEquals(Math.pow(10, (12 + 18) / 20.0), Gain.factor(300, 12), 1e-3);
        assertEquals(Gain.factor(300, 12), Gain.factor(400, 12), 0f);
        float last = 0;
        for (int v = 1; v <= 300; v++) { float f = Gain.factor(v, 12); assertTrue(f > last); last = f; }
    }

    @Test public void stereo_out_left_equals_right_and_quiet_sound_passes_unchanged_in_level() {
        Gain g = new Gain(48000);
        short[] in = sine(4800, 1000, 1000, 48000);
        byte[] out = new byte[in.length * 4];
        assertEquals(in.length * 4, g.process(in, in.length, 1f, out));
        for (int i = 0; i < in.length; i++) assertEquals(sample(out, i, 0), sample(out, i, 1));
        int peak = 0;
        for (int i = 2400; i < in.length; i++) peak = Math.max(peak, Math.abs(sample(out, i, 0)));
        assertTrue("1 kHz passes the 150 Hz high-pass: " + peak, peak > 950 && peak < 1050);
        assertEquals(0f, g.limitingDb(), 0.01f);
    }

    @Test public void never_clips_whatever_the_gain() {
        Gain g = new Gain(48000);
        short[] in = sine(48000, 440, 30000, 48000);
        byte[] out = new byte[in.length * 4];
        for (float f : new float[] { 1f, 4f, 31.6f, 1000f }) {
            g.process(in, in.length, f, out);
            int peak = 0;
            for (int i = 0; i < in.length; i++) peak = Math.max(peak, Math.abs(sample(out, i, 0)));
            assertTrue("gain " + f + ": peak " + peak, peak <= Gain.CEILING);
        }
        assertTrue(g.limitingDb() > 20);
        assertTrue(g.limitedSamples() > 0);
        // full-scale square waves, the worst case
        short[] sq = new short[9600];
        for (int i = 0; i < sq.length; i++) sq[i] = (short) ((i / 24) % 2 == 0 ? 32767 : -32768);
        out = new byte[sq.length * 4];
        g.process(sq, sq.length, 8f, out);
        for (int i = 0; i < sq.length; i++) assertTrue(Math.abs(sample(out, i, 0)) <= Gain.CEILING);
    }

    @Test public void the_limiter_lets_go_after_a_loud_burst() {
        Gain g = new Gain(48000);
        byte[] out = new byte[4800 * 4];
        g.process(sine(4800, 500, 30000, 48000), 4800, 4f, out);
        assertTrue(g.limitingDb() > 10);
        // quiet speech-level sound afterwards: the gain comes back (time constant 80 ms), fully within 0.4 s
        short[] quiet = sine(24000, 500, 1000, 48000);
        out = new byte[quiet.length * 4];
        g.process(quiet, quiet.length, 4f, out);
        int early = 0, late = 0;
        for (int i = 480; i < 2400; i++) early = Math.max(early, Math.abs(sample(out, i, 0)));     // (after the high-pass has settled from the splice)
        for (int i = 19200; i < quiet.length; i++) late = Math.max(late, Math.abs(sample(out, i, 0)));
        assertTrue("still held 10 to 50 ms after: " + early, early < 3000);
        // the same sound through a Gain that never limited (the high-pass takes about 4 % off 500 Hz)
        byte[] ref = new byte[quiet.length * 4];
        new Gain(48000).process(quiet, quiet.length, 4f, ref);
        int want = 0;
        for (int i = 19200; i < quiet.length; i++) want = Math.max(want, Math.abs(sample(ref, i, 0)));
        assertTrue("released after 0.4 s: " + late + " of " + want, late >= want * 0.99 && late <= want);
    }

    @Test public void rumble_and_dc_are_taken_out() {
        Gain g = new Gain(48000);
        short[] dc = new short[48000];
        java.util.Arrays.fill(dc, (short) 8000);
        byte[] out = new byte[dc.length * 4];
        g.process(dc, dc.length, 1f, out);
        assertTrue(Math.abs(sample(out, dc.length - 1, 0)) < 10);
        Gain h = new Gain(48000);
        short[] low = sine(48000, 30, 10000, 48000);
        h.process(low, low.length, 1f, out);
        int peak = 0;
        for (int i = 24000; i < low.length; i++) peak = Math.max(peak, Math.abs(sample(out, i, 0)));
        assertTrue("30 Hz is well down: " + peak, peak < 2500);
    }

    @Test public void silence_and_zero_volume() {
        Gain g = new Gain(16000);
        short[] in = sine(1600, 1000, 20000, 16000);
        byte[] out = new byte[in.length * 4];
        g.process(in, in.length, 0f, out);
        for (byte b : out) assertEquals(0, b);
        assertEquals(-90f, new Gain(48000).inputDb(), 0f);
    }

    // ------------------------------------------------------------------ 0.6.1: louder than 100 %

    /** The level in the speech band: the RMS after two one-pole high-passes at 300 Hz (what a small speaker plays). */
    static double bandRms(byte[] out, int from, int to) {
        double r = Math.exp(-2 * Math.PI * 300 / 48000.0), x1 = 0, y1 = 0, x2 = 0, y2 = 0, sum = 0;
        for (int i = 0; i < to; i++) {
            double x = sample(out, i, 0);
            double a = x - x1 + r * y1; x1 = x; y1 = a;
            double b = a - x2 + r * y2; x2 = a; y2 = b;
            if (i >= from) sum += b * b;
        }
        return Math.sqrt(sum / (to - from));
    }

    static double rms(byte[] out, int from, int to) {
        double sum = 0;
        for (int i = from; i < to; i++) { double x = sample(out, i, 0); sum += x * x; }
        return Math.sqrt(sum / (to - from));
    }

    /** Speech-like: a 200 Hz voice with harmonics and a syllable envelope (loud and quiet parts), 2 s at 48 kHz. */
    static short[] speech(double amp) {
        int n = 96000;
        short[] s = new short[n];
        for (int i = 0; i < n; i++) {
            double t = i / 48000.0;
            double syll = 0.15 + 0.85 * Math.pow(Math.abs(Math.sin(Math.PI * t * 4)), 2);   // 4 syllables a second
            double v = 0;
            for (int h = 1; h <= 15; h++) v += Math.sin(2 * Math.PI * 200 * h * t) / h;
            s[i] = (short) Math.max(-32768, Math.min(32767, Math.round(amp * syll * v / 2.2)));
        }
        return s;
    }

    @Test public void up_to_100_percent_nothing_changes() {
        short[] in = speech(6000);
        byte[] a = new byte[in.length * 4], b = new byte[in.length * 4];
        new Gain(48000).process(in, in.length, Gain.factor(80, 12), a);
        Gain g = new Gain(48000);
        g.setVolume(80);
        g.process(in, in.length, Gain.factor(80, 12), b);
        org.junit.Assert.assertArrayEquals("80 % is the 0.6.0 chain, sample for sample", a, b);
        Gain h = new Gain(48000);
        h.setVolume(100);
        h.process(in, in.length, Gain.factor(100, 12), b);
        assertEquals(0f, h.compressionDb(), 0f);
    }

    @Test public void louder_settings_are_louder_on_average_and_never_clip() {
        short[] in = speech(1500);       // a voice at arm's length from the head unit's microphone: peaks about -27 dBFS
        double last = 0;
        StringBuilder levels = new StringBuilder();
        for (int v : new int[] { 100, 150, 200, 250, 300 }) {
            Gain g = new Gain(48000);
            g.setVolume(v);
            byte[] out = new byte[in.length * 4];
            g.process(in, in.length, Gain.factor(v, 12), out);
            int peak = 0;
            for (int i = 0; i < in.length; i++) peak = Math.max(peak, Math.abs(sample(out, i, 0)));
            double r = bandRms(out, 4800, in.length);
            assertTrue(v + " %: peak " + peak, peak <= (v > 100 ? Gain.CEILING_LOUD : Gain.CEILING));
            levels.append(v).append("%=").append(Math.round(20 * Math.log10(r))).append("dB ");
            assertTrue(v + " %: speech-band level " + r + " not above " + last + " (" + levels + ")", r > last * 1.08);   // near the top the ceiling leaves less: about 1 dB from 250 to 300 %
            last = r;
        }
        // 300 % is at least 6 dB louder on average than 100 %, with the peaks still at the ceiling at most
        Gain a = new Gain(48000), b = new Gain(48000);
        a.setVolume(100); b.setVolume(300);
        byte[] oa = new byte[in.length * 4], ob = new byte[in.length * 4];
        a.process(in, in.length, Gain.factor(100, 12), oa);
        b.process(in, in.length, Gain.factor(300, 12), ob);
        double gainDb = 20 * Math.log10(bandRms(ob, 4800, in.length) / bandRms(oa, 4800, in.length));
        assertTrue("300 % vs 100 %: " + gainDb + " dB", gainDb > 6);
        assertTrue("the compressor works at 300 %: " + b.compressionDb(), b.compressionDb() > 3);
    }

    @Test public void the_quiet_syllables_come_up_more_than_the_loud_ones() {
        // the compressor's job: the gap between the quiet and the loud parts shrinks at 300 %
        short[] in = speech(1500);
        Gain a = new Gain(48000), b = new Gain(48000);
        a.setVolume(100); b.setVolume(300);
        byte[] oa = new byte[in.length * 4], ob = new byte[in.length * 4];
        a.process(in, in.length, Gain.factor(100, 12), oa);
        b.process(in, in.length, Gain.factor(300, 12), ob);
        // a syllable's top is at t = 0.125 s + k/4, its quietest at t = k/4
        double loudA = rms(oa, 48000 + 5400, 48000 + 6600), quietA = rms(oa, 48000 - 600, 48000 + 600);
        double loudB = rms(ob, 48000 + 5400, 48000 + 6600), quietB = rms(ob, 48000 - 600, 48000 + 600);
        assertTrue("range shrinks: " + (loudA / quietA) + " -> " + (loudB / quietB), loudB / quietB < loudA / quietA * 0.8);
    }

    @Test public void the_speech_band_is_emphasised_above_200_percent() {
        // relative to 100 %: 2.5 kHz gains more than 150 Hz (each measured on a quiet tone, below the compressor)
        double[] ratio = new double[2];
        int k = 0;
        for (double f : new double[] { 150, 2500 }) {
            short[] in = sine(24000, f, 100, 48000);
            Gain a = new Gain(48000), b = new Gain(48000);
            a.setVolume(100); b.setVolume(200);
            byte[] oa = new byte[in.length * 4], ob = new byte[in.length * 4];
            a.process(in, in.length, 1f, oa);
            b.process(in, in.length, 1f, ob);
            ratio[k++] = rms(ob, 12000, in.length) / rms(oa, 12000, in.length);
        }
        double low = 20 * Math.log10(ratio[0]), presence = 20 * Math.log10(ratio[1]);
        // (both also get the compressor's make-up gain, the same for both: the difference is the emphasis)
        assertTrue("2.5 kHz up about 6 dB more than 150 Hz, which is cut: " + presence + " vs " + low, presence - low > 8 && presence - low < 16);
    }

    @Test public void a_full_scale_square_at_300_percent_stays_under_the_ceiling() {
        Gain g = new Gain(48000);
        g.setVolume(300);
        short[] sq = new short[48000];
        for (int i = 0; i < sq.length; i++) sq[i] = (short) ((i / 24) % 2 == 0 ? 32767 : -32768);
        byte[] out = new byte[sq.length * 4];
        g.process(sq, sq.length, Gain.factor(300, 30), out);
        for (int i = 0; i < sq.length; i++) assertTrue(Math.abs(sample(out, i, 0)) <= Gain.CEILING_LOUD);
    }
}
