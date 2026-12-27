package dev.ex5.carkit.v06;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import dev.ex5.carkit.speaker.SpeakerRules;

/** When a talk may start, every way it ends, and that the host is always asked to end it (AVAS back). */
public class SpeakerRulesTest {
    static final class Host implements SpeakerRules.Host {
        int begins, ends;
        final List<String> endWhy = new ArrayList<>();
        final List<String> log = new ArrayList<>();
        @Override public void begin() { begins++; }
        @Override public void end(String why) { ends++; endWhy.add(why); }
        @Override public void log(String text) { log.add(text); }
    }

    Host h;
    SpeakerRules r;
    long t = 1_000_000;

    @Before public void setUp() {
        h = new Host();
        r = new SpeakerRules(h);
        r.drive("P", 0f, true, t);
    }

    private void live() {
        assertTrue(r.talk(true, t, "test"));
        r.onStage("starting on the cluster", t + 300);
        r.onLive(t + 800);
        assertEquals(SpeakerRules.LIVE, r.status().state);
    }

    @Test public void a_talk_starts_and_stops_on_the_button() {
        live();
        assertEquals(1, h.begins);
        assertEquals(0, h.ends);
        r.talk(false, t + 5000, "the Talk button");
        assertEquals(SpeakerRules.STOPPING, r.status().state);
        assertEquals(1, h.ends);
        assertTrue(h.endWhy.get(0).contains("switched off"));
        r.onEnded("cluster stopped, AVAS active (given back)", t + 6000);
        assertEquals(SpeakerRules.OFF, r.status().state);
        assertTrue(h.log.get(h.log.size() - 1).contains("AVAS active"));
    }

    @Test public void only_while_standing_still() {
        r.drive("D", 0f, true, t);
        assertTrue("standing in D is fine", r.blockReason().isEmpty());
        r.drive("D", 2.0f, true, t);
        assertTrue(r.blockReason().isEmpty());
        r.drive("D", 2.1f, true, t);
        assertEquals("Only while the car stands still", r.blockReason());
        assertFalse(r.talk(true, t, "test"));
        assertEquals(0, h.begins);
        assertEquals("Only while the car stands still", r.status().refused);
        r.drive("P", Float.NaN, true, t);
        assertTrue("speed unknown but in P", r.blockReason().isEmpty());
        r.drive("N", Float.NaN, true, t);
        assertEquals("Only in P (the speed is not known)", r.blockReason());
        r.drive("", Float.NaN, true, t);
        assertTrue(r.blockReason().contains("not known"));
        r.drive("P", 0f, false, t);
        assertTrue("no connection to the car", r.blockReason().contains("no connection to the car"));
    }

    @Test public void no_microphone_permission_no_talk() {
        r.setMicAllowed(false);
        assertFalse(r.talk(true, t, "test"));
        assertEquals("No permission to use the microphone", r.status().refused);
        r.setMicAllowed(true);
        assertTrue(r.talk(true, t, "test"));
    }

    @Test public void moving_off_ends_the_talk_at_once() {
        live();
        r.drive("D", 1.5f, true, t + 2000);
        assertEquals(SpeakerRules.LIVE, r.status().state);
        r.drive("D", 3.0f, true, t + 2100);
        assertEquals(SpeakerRules.STOPPING, r.status().state);
        assertTrue(h.endWhy.get(0), h.endWhy.get(0).contains("the car moves (3 km/h)"));
    }

    @Test public void leaving_p_with_the_speed_unknown_ends_it() {
        r.drive("P", Float.NaN, true, t);
        live();
        r.drive("R", Float.NaN, true, t + 1000);
        assertEquals(SpeakerRules.STOPPING, r.status().state);
        assertTrue(h.endWhy.get(0).contains("left P (R)"));
    }

    @Test public void losing_the_car_ends_it() {
        live();
        r.drive("", Float.NaN, false, t + 1000);
        assertEquals(SpeakerRules.STOPPING, r.status().state);
        assertTrue(h.endWhy.get(0).contains("connection to the car was lost"));
    }

    @Test public void the_most_time() {
        r.setMaxSec(30);
        live();
        r.tick(t + 800 + 29_000);
        assertEquals(SpeakerRules.LIVE, r.status().state);
        assertEquals(1, r.secondsLeft(t + 800 + 29_000));
        r.tick(t + 800 + 30_000);
        assertEquals(SpeakerRules.STOPPING, r.status().state);
        assertTrue(h.endWhy.get(0).contains("the most time (30 s)"));
        r.setMaxSec(5);
        assertEquals(10, r.maxSec());
        r.setMaxSec(10_000);
        assertEquals(600, r.maxSec());
    }

    @Test public void a_hanging_start_fails_and_is_still_ended() {
        assertTrue(r.talk(true, t, "test"));
        r.tick(t + SpeakerRules.START_TIMEOUT_MS - 1);
        assertEquals(SpeakerRules.CONNECTING, r.status().state);
        r.tick(t + SpeakerRules.START_TIMEOUT_MS);
        assertEquals(SpeakerRules.STOPPING, r.status().state);
        assertEquals(1, h.ends);
        assertTrue(r.status().lastError.contains("longer than 25 s"));
    }

    @Test public void a_failure_asks_the_host_to_end_and_give_avas_back() {
        live();
        r.onFailed("the player on the cluster ended: Device or resource busy", t + 3000);
        assertEquals(SpeakerRules.STOPPING, r.status().state);
        assertEquals(1, h.ends);
        assertTrue(r.status().lastStop.startsWith("failed: the player"));
        assertTrue(r.failedThisTalk());
        r.onEnded("cluster stopped, AVAS active (given back)", t + 4000);
        assertEquals(SpeakerRules.OFF, r.status().state);
        // a late failure report while stopping is kept, never a second end
        live();
        r.talk(false, t + 9000, "test");
        r.onFailed("late", t + 9100);
        assertEquals(2, h.ends);
        assertEquals("late", r.status().lastError);
    }

    @Test public void the_screen_left_ends_it() {
        live();
        r.screenLeft(t + 1000);
        assertEquals(SpeakerRules.STOPPING, r.status().state);
        assertTrue(h.endWhy.get(0).contains("the screen was left"));
        r.screenLeft(t + 1100);
        assertEquals("once only", 1, h.ends);
    }

    @Test public void no_second_start_while_one_runs_or_stops() {
        live();
        assertFalse(r.talk(true, t + 1000, "test"));
        assertEquals(1, h.begins);
        r.talk(false, t + 2000, "test");
        assertFalse(r.talk(true, t + 2100, "test"));
        assertEquals("Still stopping the last talk", r.status().refused);
        r.onEnded("", t + 3000);
        assertTrue(r.talk(true, t + 3100, "test"));
        assertEquals(2, h.begins);
        assertEquals(2, r.status().talks);
    }

    @Test public void reports_after_the_end_change_nothing() {
        live();
        r.talk(false, t + 1000, "test");
        r.onEnded("", t + 2000);
        r.onLive(t + 2100);
        r.onStage("late", t + 2100);
        assertEquals(SpeakerRules.OFF, r.status().state);
        r.onEnded("again", t + 2200);
        assertEquals(1, h.ends);
        r.talk(false, t + 2300, "test");
        r.screenLeft(t + 2300);
        assertEquals(1, h.ends);
    }

    @Test public void a_stop_during_the_start_is_honoured() {
        assertTrue(r.talk(true, t, "test"));
        r.onStage("starting on the cluster", t + 200);
        r.talk(false, t + 300, "test");
        assertEquals(SpeakerRules.STOPPING, r.status().state);
        r.onLive(t + 400);    // the start finished anyway: ignored, the end is under way
        assertEquals(SpeakerRules.STOPPING, r.status().state);
        assertEquals(1, h.ends);
    }
}
