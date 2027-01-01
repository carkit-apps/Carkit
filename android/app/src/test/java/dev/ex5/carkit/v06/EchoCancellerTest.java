package dev.ex5.carkit.v06;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Random;

import dev.ex5.carkit.speaker.EchoCanceller;
import dev.ex5.carkit.speaker.Fft;

/**
 * 0.6.8: the Loudspeaker's echo canceller against synthetic echoes (EchoSim): a speech-like voice played through the
 * outside speaker and heard again 230 ms later through a path with reflections and the body's low-pass, with and
 * without the talker speaking at the same time, with the speaker's distortion, with the delay jumping, and the whole
 * loop at the loudest settings (volume 300 %, extra gain +30 dB). The numbers are printed ("echo: ..."); the
 * thresholds are well below what was measured on the desk, so a change that makes it clearly worse
 * fails.
 *
 * ERLE: the echo's energy over what is left of it in the output (dB), over a stretch after the start.
 */
public class EchoCancellerTest {
    static final int R = EchoSim.RATE, D = (int) (0.230 * R);

    static EchoCanceller canceller() {
        EchoCanceller e = new EchoCanceller(R);
        e.assumeDelay((int) (0.160 * R));        // what SpeakerModule assumes first: the cluster's buffer (100 ms) + 60 ms
        e.setMinDelay((int) (0.080 * R));        // and the cluster's buffer (100 ms) - 20 ms, + 400 ms
        e.setMaxDelay((int) (0.500 * R));
        return e;
    }

    static int[] constant(int secs, int delay) { int[] d = new int[secs]; Arrays.fill(d, delay); return d; }

    static double erle(float[][] r, int fromSec, int toSec) {
        return EchoSim.db(EchoSim.energy(r[1], fromSec * R, toSec * R) / Math.max(1, EchoSim.energy(r[0], fromSec * R, toSec * R)));
    }

    static void say(String s) { System.out.println("echo: " + s); }

    @Test public void the_fft_matches_a_plain_dft_and_goes_back_exactly() {
        for (int n : new int[] { 8, 64, 512 }) {
            Fft f = new Fft(n);
            Random r = new Random(n);
            float[] x = new float[n], y = new float[n], re = new float[n / 2 + 1], im = new float[n / 2 + 1];
            for (int i = 0; i < n; i++) x[i] = (float) r.nextGaussian();
            f.forward(x, re, im);
            for (int k = 0; k <= n / 2; k++) {
                double sr = 0, si = 0;
                for (int i = 0; i < n; i++) { sr += x[i] * Math.cos(2 * Math.PI * k * i / n); si -= x[i] * Math.sin(2 * Math.PI * k * i / n); }
                assertEquals("re " + k, sr, re[k], 1e-3 * Math.sqrt(n));
                assertEquals("im " + k, si, im[k], 1e-3 * Math.sqrt(n));
            }
            f.inverse(re, im, y);
            for (int i = 0; i < n; i++) assertEquals(x[i], y[i], 1e-4);
        }
    }

    @Test public void switched_off_it_passes_the_microphone_unchanged() {
        EchoCanceller e = canceller();
        e.setEnabled(false);
        short[] in = new short[480], out = new short[480];
        for (int i = 0; i < in.length; i++) in[i] = (short) (1000 * Math.sin(i * 0.1));
        e.process(in, in.length, out);
        assertArrayEquals(in, out);
    }

    @Test public void the_echo_alone_is_found_and_taken_out() {
        int secs = 15, n = secs * R;
        float[] far = EchoSim.voice(n, -20, 11, 0.7), noise = EchoSim.noise(n, -75, 3), h = EchoSim.path(-6, 5);
        EchoCanceller lin = canceller();
        lin.setSuppressor(false);
        float[][] a = EchoSim.openLoop(lin, far, null, noise, h, constant(secs, D), false);
        EchoCanceller all = canceller();
        float[][] b = EchoSim.openLoop(all, far, null, noise, h, constant(secs, D), false);
        double first = erle(b, 0, 3), linear = erle(a, 4, secs), total = erle(b, 4, secs);
        say(String.format("echo alone: delay found %.2f ms (true 230), ERLE first 3 s %.1f dB, then linear filter %.1f dB, with the suppressor %.1f dB",
                all.delayMs(), first, linear, total));
        assertEquals(230.0, all.delayMs(), 1.0);
        assertTrue("linear " + linear, linear > 22);
        assertTrue("total " + total, total > 32);
    }

    @Test public void the_talker_is_kept_while_his_echo_is_taken_out() {
        // the realistic case: the echo about 10 dB below the talker's voice at the microphone, both talking on and off.
        // Judged by 10 ms frame: echo only (the talker silent), the talker only (no echo), both at once.
        int secs = 16, n = secs * R;
        float[] far = EchoSim.voice(n, -20, 11, 0.7), near = EchoSim.voice(n, -26, 22, 0.6), noise = EchoSim.noise(n, -75, 3);
        float[] h = EchoSim.path(-26, 5);
        EchoCanceller e = canceller();
        float[][] r = EchoSim.openLoop(e, far, near, noise, h, constant(secs, D), false);
        float[] nearF = new float[n];       // the talker through the same 40 Hz high-pass as the canceller's input
        double a = Math.exp(-2 * Math.PI * 40 / R), px = 0, py = 0;
        for (int i = 0; i < n; i++) { double y = near[i] - px + a * py; px = near[i]; py = y; nearF[i] = (float) y; }
        int fr = R / 100;
        double echoOnlyIn = 0, echoOnlyOut = 0, nearOnlyIn = 0, nearOnlyOut = 0, num = 0, den = 0;
        double fs = 1073741824.0;
        for (int f = 4 * R; f + fr <= n; f += fr) {
            double en = EchoSim.energy(nearF, f, f + fr) / fr / fs, ee = EchoSim.energy(r[1], f, f + fr) / fr / fs;
            boolean talker = en > 1e-6, echo = ee > 1e-7;            // above -60 and -70 dBFS
            if (echo && !talker && en < 1e-9) { echoOnlyIn += ee; echoOnlyOut += EchoSim.energy(r[0], f, f + fr) / fr / fs; }
            if (talker && !echo && ee < 1e-9) { nearOnlyIn += en; nearOnlyOut += EchoSim.energy(r[0], f, f + fr) / fr / fs; }
            if (talker && echo) for (int i = f; i < f + fr; i++) { num += r[0][i] * (double) nearF[i]; den += nearF[i] * (double) nearF[i]; }
        }
        double echoDown = EchoSim.db(echoOnlyIn / echoOnlyOut), nearOnly = EchoSim.db(nearOnlyOut / nearOnlyIn), both = 20 * Math.log10(num / den);
        double echoToTalker = EchoSim.db(EchoSim.energy(r[1], 4 * R, n) / EchoSim.energy(nearF, 4 * R, n));
        say(String.format("double talk (echo %.1f dB against the talker): echo-only moments %.1f dB down; the talker alone %.2f dB, "
                + "the talker during the echo %.1f dB", echoToTalker, echoDown, nearOnly, both));
        assertTrue("echo down " + echoDown, echoDown > 17);
        assertTrue("talker alone " + nearOnly, nearOnly > -1);
        assertTrue("talker during echo " + both, both > -3);
    }

    @Test public void a_hard_driven_speaker_distortion_is_still_taken_out() {
        int secs = 12, n = secs * R;
        float[] far = EchoSim.voice(n, -12, 11, 0.7), noise = EchoSim.noise(n, -75, 3), h = EchoSim.path(-6, 5);
        EchoCanceller e = canceller();
        float[][] r = EchoSim.openLoop(e, far, null, noise, h, constant(secs, D), true);
        double total = erle(r, 4, secs);
        say(String.format("distorting speaker (soft clipping): ERLE %.1f dB", total));
        assertTrue("total " + total, total > 22);
    }

    @Test public void a_jump_of_the_delay_is_followed_within_seconds() {
        // the cluster's player ran dry once: from second 8 on, everything comes back 37 ms later
        int secs = 16, n = secs * R;
        float[] far = EchoSim.voice(n, -20, 11, 0.7), noise = EchoSim.noise(n, -75, 3), h = EchoSim.path(-6, 5);
        int[] delays = constant(secs, D);
        for (int s = 8; s < secs; s++) delays[s] = D + (int) (0.037 * R);
        EchoCanceller e = canceller();
        float[][] r = EchoSim.openLoop(e, far, null, noise, h, delays, false);
        double before = erle(r, 4, 8), during = erle(r, 8, 10), after = erle(r, 10, secs);
        say(String.format("delay jump 230 -> 267 ms at 8 s: ERLE before %.1f dB, the 2 s after the jump %.1f dB, then %.1f dB; delay now %.1f ms",
                before, during, after, e.delayMs()));
        assertEquals(267.0, e.delayMs(), 1.0);
        assertTrue("after " + after, after > 30);
    }

    @Test public void switched_off_during_a_talk_the_echo_passes_and_switched_on_again_it_is_out_at_once() {
        // "Cancel the echo" off and on while talking (to compare by ear): off, the microphone goes out as it came in;
        // it went on listening, so on again it takes the echo out at once
        int secs = 16, n = secs * R;
        float[] far = EchoSim.voice(n, -20, 11, 0.7), noise = EchoSim.noise(n, -75, 3), h = EchoSim.path(-6, 5);
        EchoCanceller e = canceller();
        float[][] r = EchoSim.openLoop(e, far, null, noise, h, constant(secs, D), false, at -> e.setBypass(at >= 8 * R && at < 12 * R));
        double before = erle(r, 4, 8), off = erle(r, 9, 12), after = erle(r, 12, 14);
        say(String.format("switched off from 8 to 12 s: ERLE before %.1f dB, while off %.1f dB, the 2 s after %.1f dB", before, off, after));
        assertTrue("off " + off, Math.abs(off) < 1);
        assertTrue("after " + after, after > 30);
    }

    @Test public void a_new_talk_keeps_what_was_learnt() {
        int secs = 10, n = secs * R;
        float[] far = EchoSim.voice(n, -20, 11, 0.7), noise = EchoSim.noise(n, -75, 3), h = EchoSim.path(-6, 5);
        EchoCanceller e = canceller();
        EchoSim.openLoop(e, far, null, noise, h, constant(secs, D), false);
        // the next talk: another voice, and the stream starts 30 ms later against the microphone (another start-up)
        float[] far2 = EchoSim.voice(n, -20, 33, 0.7);
        e.startSession();
        float[][] r = EchoSim.openLoop(e, far2, null, noise, h, constant(secs, D + (int) (0.030 * R)), false);
        double first = erle(r, 0, 2), later = erle(r, 2, secs);
        say(String.format("second talk (+30 ms): ERLE in its first 2 s %.1f dB, then %.1f dB", first, later));
        assertTrue("first " + first, first > 7);
        assertTrue("later " + later, later > 32);
    }

    @Test public void a_quiet_microphone_that_repeats_itself_is_not_taken_for_an_echo() {
        // Seen on the emulator: its microphone gives a quiet noise (-76 dBFS) that repeats itself, sent on loud
        // (x 300), and an echo was "found" at 401 ms. Too quiet to matter: nothing is looked for, nothing changes.
        int secs = 12, n = secs * R, period = (int) (0.4 * R);
        float[] loop = EchoSim.noise(period, -76, 9);
        EchoCanceller e = canceller();
        short[] mic = new short[480], o = new short[480], ref = new short[480];
        for (int at = 0; at + 480 <= n; at += 480) {
            for (int j = 0; j < 480; j++) {
                int i = at + j - 512;
                ref[j] = EchoSim.clip(i >= 0 ? 30 * loop[i % period] : 0);
                mic[j] = EchoSim.clip(loop[(at + j) % period]);
            }
            e.process(mic, 480, o);
            e.pushReference(ref, 0, 480);
        }
        say(String.format("a quiet repeating microphone (-76 dBFS, every 0.4 s): echo found %s, delay %.1f ms", e.found(), e.delayMs()));
        assertFalse(e.found());
        assertEquals(160.0, e.delayMs(), 0.5);
    }

    @Test public void with_no_echo_it_finds_none_and_leaves_the_voice_alone() {
        // The sent sound is the talker's voice (amplified, a few ms later); with no echo coming back, a canceller that
        // learnt anyway would learn to take the own voice out (it repeats itself: the same pitch, the same vowels),
        // and the voice's own pitch must not pass for an echo either. So it must find nothing and change nothing.
        int secs = 16, n = secs * R;
        for (long seed : new long[] { 22, 23, 24 }) {
            float[] voice = EchoSim.voice(n, -30, seed, 0.6), noise = EchoSim.noise(n, -80, 4);
            EchoCanceller e = canceller();
            int assumed = e.delaySamples();
            float[] out = new float[n];
            short[] mic = new short[480], o = new short[480], ref = new short[480];
            for (int at = 0; at + 480 <= n; at += 480) {
                for (int j = 0; j < 480; j++) {
                    int i = at + j - 512;
                    ref[j] = EchoSim.clip(i >= 0 ? 20 * voice[i] : 0);
                    mic[j] = EchoSim.clip(voice[at + j] + noise[at + j]);
                }
                e.process(mic, 480, o);
                e.pushReference(ref, 0, 480);
                for (int j = 0; j < 480; j++) { int m = at + j - e.latency(); if (m >= 0) out[m] = o[j]; }
            }
            float[] vf = new float[n];
            double a = Math.exp(-2 * Math.PI * 40 / R), px = 0, py = 0;
            for (int i = 0; i < n; i++) { double y = voice[i] - px + a * py; px = voice[i]; py = y; vf[i] = (float) y; }
            double num = 0, den = 0;
            for (int i = 0; i < n - R; i++) { num += out[i] * (double) vf[i]; den += vf[i] * (double) vf[i]; }
            double g = num / den, rest = 0;
            for (int i = 0; i < n - R; i++) { double d = out[i] - g * vf[i]; rest += d * d; }
            double kept = 20 * Math.log10(g), changed = EchoSim.db(rest / den);
            say(String.format("no echo (voice %d): delay stays at the assumed %.1f ms, the voice kept at %.2f dB, changed by %.1f dB (below the voice)",
                    seed, e.delayMs(), kept, changed));
            assertEquals(assumed, e.delaySamples());
            assertTrue("kept " + kept, kept > -0.5);
            assertTrue("changed " + changed, changed < -25);
        }
    }

    @Test public void a_ringing_tone_is_pulled_down_by_the_howl_guard() {
        EchoCanceller e = canceller();
        int n = 3 * R;
        short[] in = new short[480], out = new short[480];
        double early = 0, late = 0;
        for (int at = 0; at + 480 <= n; at += 480) {
            for (int j = 0; j < 480; j++) in[j] = (short) (8000 * Math.sin(2 * Math.PI * 1000 * (at + j) / R));
            e.process(in, 480, out);
            double s = 0;
            for (short v : out) s += v * (double) v;
            if (at >= R / 10 && at < 3 * R / 10) early += s;
            if (at >= 2 * R) late += s;
        }
        double down = EchoSim.db(early / 0.2 / (late / 1.0));
        say(String.format("howl guard: a steady 1 kHz tone is %.1f dB down after 0.5 s (%d time)", down, e.howls()));
        assertTrue("down " + down, down > 15);
        assertTrue(e.howls() >= 1);
    }

    @Test public void the_whole_loop_at_the_owners_settings_does_not_ring() {
        // volume 300 %, extra gain +30 dB, the outside speaker 40 dB down at the
        // microphone: without cancelling, every echo comes back louder than it went out (the loop rings)
        int secs = 16, n = secs * R;
        // (a car's cabin at the microphone: -70 dBFS of noise)
        float[] voice = EchoSim.voice(n, -30, 22, 0.6), noise = EchoSim.noise(n, -70, 4);
        float[] h = EchoSim.path(-40, 5), none = EchoSim.path(-200, 5);
        double[] off = loopEcho(null, null, voice, noise, h, none);
        double[] on = loopEcho(canceller(), canceller(), voice, noise, h, none);
        say(String.format("loop at 300 %% / +30 dB, speaker 40 dB down at the microphone: in the pauses the echo adds %.1f dB without cancelling, %.1f dB with it",
                off[0], on[0]));
        assertTrue("without " + off[0], off[0] > 6);
        assertTrue("with " + on[0], on[0] < 3);
    }

    /** {pause level with the echo - pause level without any echo} (dB), after the first 5 s. */
    static double[] loopEcho(EchoCanceller a, EchoCanceller b, float[] voice, float[] noise, float[] h, float[] none) {
        EchoSim.Loop with = EchoSim.closedLoop(a, voice, noise, h, D, 300, 30, false);
        EchoSim.Loop without = EchoSim.closedLoop(b, voice, noise, none, D, 300, 30, false);
        return new double[] { pauses(voice, with.sent) - pauses(voice, without.sent) };
    }

    /** The output's level (dB) where the talker has been silent for at least 300 ms, after 5 s. */
    static double pauses(float[] voice, float[] sent) {
        int fr = R / 100, quiet = 0, c = 0;
        double e = 0;
        for (int f = 0; f + fr <= voice.length; f += fr) {
            boolean talking = EchoSim.energy(voice, f, f + fr) / fr > 1073741824.0 * 1e-6;
            quiet = talking ? 0 : quiet + 1;
            if (f >= 5 * R && quiet >= 30) { e += EchoSim.energy(sent, f, f + fr) / fr; c++; }
        }
        return EchoSim.db(e / Math.max(1, c) / 1073741824.0);
    }

    /**
     * This thread's processor time, through reflection: the unit tests compile against android.jar, which has no
     * java.lang.management (0.7.1: the direct use broke the build); the desk JVM has it at run time.
     */
    static long cpuNanos() {
        try {
            Object mx = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null);
            java.lang.reflect.Method m = Class.forName("java.lang.management.ThreadMXBean").getMethod("getCurrentThreadCpuTime");
            return (Long) m.invoke(mx);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return System.nanoTime();
        }
    }

    @Test public void it_runs_well_within_real_time() {
        // with an echo there (so all of it runs: both filters, the learning, the suppressor); the time is this
        // thread's processor time, so a busy computer does not make it fail
        EchoCanceller e = canceller();
        float[] far = EchoSim.voice(10 * R, -20, 11, 0.7);
        short[] in = new short[480], out = new short[480], ref = new short[480];
        int blocks = 3000;     // 30 s
        long t0 = cpuNanos(), w0 = System.nanoTime();
        int active = 0;
        for (int k = 0; k < blocks; k++) {
            for (int i = 0; i < 480; i++) {
                int at = k * 480 + i;
                ref[i] = (short) far[at % far.length];
                in[i] = (short) (at >= D ? 0.5f * far[(at - D) % far.length] : 0);
            }
            e.pushReference(ref, 0, 480);
            e.process(in, 480, out);
            if (e.active()) active++;
        }
        double t = (cpuNanos() - t0) / 1e9, wall = (System.nanoTime() - w0) / 1e9;
        say(String.format("speed: 30 s of 48 kHz (cancelling %d %% of the time) in %.2f s of processor time (%.2f s on the clock): "
                + "real-time factor %.3f", active * 100 / blocks, t, wall, t / 30));
        assertTrue("active " + active, active > blocks * 8 / 10);
        assertTrue("real-time factor " + t / 30, t / 30 < 0.25);
    }
}
