package dev.ex5.carkit.speaker;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Random;

/** 0.11.0: the car's sound on the outside speaker: the delay held, the mixer, the speed it stops at. */
public class CarSoundTest {

    /**
     * The whole way without the car: sound captured at 48 kHz, stretched as SyncClock asks, sent with a network delay,
     * played by a sound card of its own rate (ppm off). Returns the worst error (ms) of the delay from minute 2 on.
     */
    private static double[] drive(double ppm, double dryAtSec, int seconds) {
        SyncClock c = new SyncClock();
        SyncClock.Stretch st = new SyncClock.Stretch();
        Random rnd = new Random(7);
        float[] x = new float[384], fifo = new float[1200];
        int have = 0;
        long sent = 0, captured = 0;
        double played = 0, dev = 0, worst = 0, base = 0, lostUntil = -1;
        boolean started = false;
        int movedAtEnd = 0;
        double nextBeat = 1;
        for (double t = 0; t < seconds; t += 384 / 48000.0) {
            captured += 384;
            have = st.run(x, 384, c.ratio(), fifo, have);
            while (have >= 384) { have -= 384; sent += 384; c.sent(sent, st.input() - have); }
            // 20 ms of network; the card starts at 250 ms and plays at its own rate
            boolean lost = dryAtSec > 0 && t > dryAtSec && t < dryAtSec + 1;
            double arrived = lost ? dev : Math.max(dev, sent - 960);
            dev = arrived;
            if (!started && dev - played > 12000) started = true;
            if (started) {
                played += 384 * (1 + ppm / 1e6);
                if (played >= dev) { played = dev; started = false; base = dev; }      // ran dry: the counters start again
            }
            if (t >= nextBeat) {
                nextBeat += 1;
                double late = rnd.nextDouble() * 0.006 * 48000;      // the answer is up to 6 ms older than thought
                c.heard(sent, Math.round(played - base - late), Math.round(dev - base), captured);
                if (t > 120) {
                    double real = captured - c.inputAt(played);
                    worst = Math.max(worst, Math.abs(real - c.target()) / 48);
                }
                movedAtEnd = c.moved();
            }
        }
        return new double[] { worst, movedAtEnd, c.target() / 48 };
    }

    @Test public void the_delay_is_held_whatever_the_cards_clock() {
        for (double ppm : new double[] { 0, 80, -80, 250, -250 }) {
            double[] r = drive(ppm, 0, 1200);
            assertTrue(ppm + " ppm: worst " + r[0] + " ms", r[0] < 16);
            assertEquals(ppm + " ppm: the target moved", 1, (int) r[1]);
            assertTrue("a believable delay: " + r[2], r[2] > 200 && r[2] < 400);
        }
    }

    @Test public void a_card_that_ran_dry_is_followed_again() {
        double[] r = drive(50, 60, 400);
        assertTrue("worst " + r[0] + " ms", r[0] < 20);
        assertTrue(r[1] <= 3);
    }

    @Test public void the_stretch_keeps_a_tone_and_counts() {
        SyncClock.Stretch st = new SyncClock.Stretch();
        float[] x = new float[384], out = new float[48000 * 2];
        int n = 0;
        for (int b = 0; b < 125; b++) {
            for (int i = 0; i < 384; i++) x[i] = (float) (10000 * Math.sin(2 * Math.PI * 1000 * (b * 384 + i) / 48000));
            n = st.run(x, 384, 1.0005, out, n);
        }
        assertEquals(48000 / 1.0005, n, 3);
        double worst = 0;
        for (int i = 100; i < n; i++) worst = Math.max(worst, Math.abs(out[i] - 10000 * Math.sin(2 * Math.PI * 1000 * (i * 1.0005 - 2) / 48000)));
        assertTrue("error " + worst, worst < 30);
    }

    @Test public void the_mix_never_goes_over_the_top_and_is_the_same_left_and_right() {
        MusicMix m = new MusicMix();
        float[] x = new float[768];
        float[] mono = new float[384], ref = new float[128];
        byte[] voice = new byte[1536], out = new byte[1536];
        for (int i = 0; i < 384; i++) { int v = i % 48 < 24 ? 32000 : -32000; voice[4 * i] = voice[4 * i + 2] = (byte) v; voice[4 * i + 1] = voice[4 * i + 3] = (byte) (v >> 8); }
        int n = 0, top = 0;
        for (int b = 0; b < 50; b++) {
            for (int i = 0; i < 384; i++, n++) x[2 * i] = x[2 * i + 1] = (float) (30000 * Math.sin(2 * Math.PI * 1000 * n / 48000));
            assertTrue(m.mono(x, 384, mono) > 29000);
            m.mix(mono, 0, 384, 1f, voice, out, ref);
            for (int i = 0; i < 384; i++) {
                int l = (short) ((out[4 * i] & 255) | (out[4 * i + 1] << 8)), r = (short) ((out[4 * i + 2] & 255) | (out[4 * i + 3] << 8));
                assertEquals(l, r);
                top = Math.max(top, Math.abs(l));
            }
        }
        assertTrue("top " + top, top > 28000 && top <= 32001);
        assertEquals(0f, MusicMix.factor(0), 0);
        assertEquals(1f, MusicMix.factor(100), 0);
    }

    // ---- 0.11.1: from behind the car's volume

    /** A tone at rms (16-bit units) for sec seconds; returns the rms of the last 0.2 s after the levelling. */
    private static double level(AutoLevel l, double rms, double sec) {
        float[] x = new float[384];
        double e = 0; int c = 0, blocks = (int) Math.round(sec * 125);
        for (int b = 0; b < blocks; b++) {
            for (int i = 0; i < 384; i++) x[i] = (float) (rms * Math.sqrt(2) * Math.sin(2 * Math.PI * (b * 384 + i) / 48));
            l.run(x, 384);
            if (b >= blocks - 25) for (float v : x) { e += v * v; c++; }
        }
        return Math.sqrt(e / c);
    }

    private static void near(double want, double got, double db) { assertTrue("wanted " + want + ", got " + got, Math.abs(20 * Math.log10(got / want)) <= db); }

    @Test public void every_volume_inside_gives_one_loudness_outside() {
        for (double db = -110; db <= -3; db += 10.7) near(AutoLevel.TARGET, level(new AutoLevel(), 32768 * Math.pow(10, db / 20), 0.4), 0.2);
    }

    @Test public void the_volume_inside_turned_up_or_down_while_it_plays() {
        AutoLevel l = new AutoLevel();
        level(l, 4, 5);
        double up = level(l, 40, 0.4);
        near(AutoLevel.TARGET, up, 6.1);
        near(AutoLevel.TARGET, level(l, 40, 2), 0.5);
        near(AutoLevel.TARGET, level(l, 4, 14), 0.5);
    }

    @Test public void the_volume_inside_known_to_be_turned_is_matched_at_once() {
        AutoLevel l = new AutoLevel();
        level(l, 400, 12);
        l.again();
        near(AutoLevel.TARGET, level(l, 4, 0.4), 0.2);
        l.again();
        near(AutoLevel.TARGET, level(l, 4000, 0.4), 0.2);
        // the change arrives 0.6 s after the setting; the same music all along stays as it is
        for (int i = 0; i < 7; i++) { l.again(); level(l, i < 3 ? 4000 : 40, 0.248); }
        near(AutoLevel.TARGET, level(l, 40, 0.4), 0.2);
        for (int i = 0; i < 7; i++) { l.again(); near(AutoLevel.TARGET, level(l, 40, 0.248), 0.1); }
    }

    @Test public void a_quiet_passage_stays_quiet_and_silence_changes_nothing() {
        AutoLevel l = new AutoLevel();
        level(l, 50, 5);
        near(AutoLevel.TARGET / 10, level(l, 5, 5), 0.5);
        AutoLevel m = new AutoLevel();
        level(m, 50, 5);
        assertEquals(0, level(m, 0, 60), 0);
        near(AutoLevel.TARGET, level(m, 50, 0.3), 0.5);
    }

    @Test public void media_left_and_right_out_of_twelve_channels() {
        byte[] in = new byte[2 * SoundTap.CHANNELS * 4], out = new byte[16];
        for (int i = 0; i < in.length; i++) in[i] = (byte) i;
        SoundTap.pick(in, 2, out);
        for (int i = 0; i < 8; i++) { assertEquals(8 + i, out[i]); assertEquals(48 + 8 + i, out[8 + i]); }
    }

    @Test public void only_a_plain_path_reaches_the_helper_command() {
        assertTrue(InsideLink.command("/x.apk", 1, "t", 2, "/data/local/tmp/sound.sh").contains(" 1 t 2 /data/local/tmp/sound.sh <"));
        for (String bad : new String[] { "", "a b", "x;reboot", "'x'" }) assertTrue(InsideLink.command("/x.apk", 1, "t", 2, bad).contains(" 1 t 2 - <"));
    }

    // ---- the rules

    private static final class H implements SpeakerRules.Host {
        String ended = "";
        int begun;
        @Override public void begin() { begun++; }
        @Override public void end(String why) { ended = why; }
        @Override public void log(String text) { }
    }

    private static SpeakerRules live(H h, float kmh, boolean music, float at) {
        SpeakerRules r = new SpeakerRules(h);
        r.setStopKmh(kmh);
        r.setMusic(music);
        r.drive("D", at, true, 0);
        if (r.talk(true, 0, "test")) r.onLive(0);
        return r;
    }

    @Test public void as_it_comes_only_standing_still() {
        H h = new H();
        SpeakerRules r = live(h, 0, false, 0);
        assertEquals(1, h.begun);
        r.drive("D", 2f, true, 1); assertTrue(r.active());
        r.drive("D", 2.5f, true, 2); assertFalse(r.active());
        assertTrue(h.ended, h.ended.startsWith("the car moves"));
        assertEquals("Only while the car stands still", r.blockReason());
    }

    @Test public void it_stops_above_the_speed_set() {
        H h = new H();
        SpeakerRules r = live(h, 20, false, 15);
        assertEquals(1, h.begun);
        r.drive("D", 20f, true, 1); assertTrue(r.active());
        r.drive("D", 20.6f, true, 2); assertFalse(r.active());
        assertTrue(h.ended, h.ended.startsWith("faster than 20 km/h"));
        assertEquals("Only up to 20 km/h", r.blockReason());
        // the speed not known, and not in P: never
        h = new H();
        r = live(h, 100, true, 15);
        r.drive("D", Float.NaN, true, 1);
        assertFalse(r.active());
        r = live(h, 100, true, 15);
        r.drive("D", 15, false, 1);
        assertFalse(r.active());
    }

    @Test public void the_cars_sound_has_no_longest_time_and_goes_on_when_the_page_is_left() {
        H h = new H();
        SpeakerRules r = live(h, 0, true, 0);
        r.tick(3_600_000L); r.screenLeft(3_600_000L);
        assertTrue(r.active());
        r.setMusic(false);      // (not while it plays)
        assertTrue(r.music());
        r = live(h, 0, false, 0);
        r.tick(120_000L);
        assertFalse(r.active());
        r = live(h, 0, false, 0);
        r.screenLeft(1000);
        assertFalse(r.active());
        ClusterScript.Options o = new ClusterScript.Options();
        assertTrue(new ClusterScript().start(o).contains("guard.sh 125 5"));
        o.music = true;
        assertTrue(new ClusterScript().start(o).contains("guard.sh 43200 5"));
    }
}
