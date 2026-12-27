package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;
import java.util.TreeMap;

import dev.ex5.carkit.ambient.AmbientRules;
import dev.ex5.carkit.ambient.SunCalc;

/**
 * The rules of "Ambient lights" (the sunset-to-sunrise window and the headlamps), against a pretend car whose ambient
 * light and headlamps the test switches, and a clock it moves.
 */
public class AmbientRulesTest {
    static final long H = 3_600_000L, MIN = 60_000L;
    /** UTC. Sunrise at 08:00, sunset at 16:00, every day: the window is 16:00 to 08:00. */
    static final long DAY0 = 1_797_292_800_000L;

    static final class Car implements AmbientRules.Host {
        long wall = DAY0 + 12 * H, elapsed = 100_000;
        boolean connected = true;
        int lamp = 1, headlights = 0;
        final List<Integer> sent = new ArrayList<>();
        final List<String> log = new ArrayList<>();
        final TreeMap<String, Long> timers = new TreeMap<>();
        AmbientRules rules;
        boolean echo = true;              // the car sends back the value it was asked to set

        @Override public long wall() { return wall; }
        @Override public long elapsed() { return elapsed; }
        @Override public boolean sendLamp(int value) {
            if (!connected) return false;
            sent.add(value);
            if (echo) { lamp = value; rules.onLamp(value); }
            return true;
        }
        @Override public void log(String line) { log.add(line); }
        @Override public void save(AmbientRules.Saved saved) { }
        @Override public void later(String timer, long delayMs) { timers.put(timer, elapsed + delayMs); }
        @Override public void cancel(String timer) { timers.remove(timer); }

        void pass(long ms) {
            long end = elapsed + ms;
            for (;;) {
                String next = null;
                for (String t : timers.keySet()) if (timers.get(t) <= end && (next == null || timers.get(t) < timers.get(next))) next = t;
                if (next == null) break;
                long at = timers.remove(next);
                wall += at - elapsed;
                elapsed = at;
                rules.onTimer(next);
            }
            wall += end - elapsed;
            elapsed = end;
        }

        /** Somebody switches the light on the car (by hand, another app, the car itself). */
        void sets(int v) { lamp = v; rules.onLamp(v); }
        void headlamps(int v) { headlights = v; rules.onHeadlights(v); }

        boolean logged(String part) { for (String l : log) if (l.contains(part)) return true; return false; }
    }

    static List<SunCalc.Event> eightToFour() {
        List<SunCalc.Event> e = new ArrayList<>();
        for (int d = -3; d <= 3; d++) {
            e.add(new SunCalc.Event(true, DAY0 + d * 24 * H + 8 * H));
            e.add(new SunCalc.Event(false, DAY0 + d * 24 * H + 16 * H));
        }
        return e;
    }

    /** Sunrise 08:00 and sunset 16:00 UTC on each of a few days around DAY0. */
    static final AmbientRules.Sky EIGHT_TO_FOUR = now -> AmbientRules.Phase.from(eightToFour(), now, null, "test");

    Car car;
    AmbientRules.Config config;
    AmbientRules.Saved saved;

    @Before public void setUp() {
        car = new Car();
        config = new AmbientRules.Config();
        config.window = true;
        saved = new AmbientRules.Saved();
    }

    void start(long at) {
        car.wall = at;
        car.rules = new AmbientRules(car, config, saved, EIGHT_TO_FOUR);
        car.rules.setZone(TimeZone.getTimeZone("UTC"));
        car.rules.start();
        if (car.connected) {
            car.rules.onConnected();
            car.rules.onHeadlights(car.headlights);
            car.rules.onLamp(car.lamp);       // the car's first values after the connection
        }
    }

    /** Moves the clock to a moment and lets the window alarm fire there. */
    void alarmAt(long at) {
        car.pass(at - car.wall);
        car.rules.onTransition();
    }

    // ------------------------------------------------------------------ the window

    @Test public void nothingIsOnByDefault_andNothingIsEverWritten() {
        config = new AmbientRules.Config();
        start(DAY0 + 12 * H);
        car.rules.onDisplayOn();
        car.headlamps(1);
        alarmAt(DAY0 + 16 * H + 1_000);
        assertTrue(car.sent.isEmpty());
    }

    @Test public void startedDuringTheDay_lightOn_switchedOffOnce() {
        start(DAY0 + 12 * H);
        assertEquals(List.of(0), car.sent);
        assertTrue(car.logged("ambient light switched OFF: the app started, outside the sunset-to-sunrise window (ended 08:00, begins 16:00)"));
        car.pass(10 * MIN);
        car.rules.onDisplayOn();
        assertEquals("already off: nothing more", List.of(0), car.sent);
    }

    @Test public void startedAtNight_lightOff_switchedOnOnce() {
        car.lamp = 0;
        start(DAY0 + 20 * H);
        assertEquals(List.of(1), car.sent);
        assertTrue(car.logged("inside the sunset-to-sunrise window"));
    }

    @Test public void onAtTheStartOfTheWindow_offAtItsEnd() {
        car.lamp = 0;
        start(DAY0 + 14 * H);
        assertTrue(car.sent.isEmpty());
        alarmAt(DAY0 + 16 * H + 1_000);
        assertEquals(List.of(1), car.sent);
        assertTrue(car.logged("ambient light switched ON: the window's start (sunset)"));
        alarmAt(DAY0 + 32 * H + 1_000);
        assertEquals(List.of(1, 0), car.sent);
        assertTrue(car.logged("ambient light switched OFF: the window's end (sunrise)"));
    }

    @Test public void theOffsetsMoveTheWindow() {
        List<SunCalc.Event> shifted = SunCalc.shift(eightToFour(), 30 * MIN, 15 * MIN);
        AmbientRules.Phase p = AmbientRules.Phase.from(shifted, DAY0 + 15 * H + 45 * MIN, null, "test");
        assertFalse("15:45 is inside a window that starts 30 min before the 16:00 sunset", p.day);
        p = AmbientRules.Phase.from(shifted, DAY0 + 8 * H + 10 * MIN, null, "test");
        assertFalse("08:10 is inside a window that ends 15 min after the 08:00 sunrise", p.day);
        assertEquals(DAY0 + 8 * H + 15 * MIN, p.nextAt);
        p = AmbientRules.Phase.from(shifted, DAY0 + 8 * H + 20 * MIN, null, "test");
        assertTrue(p.day);
        assertEquals(DAY0 + 15 * H + 30 * MIN, p.nextAt);
        // negative: on 20 min after sunset
        p = AmbientRules.Phase.from(SunCalc.shift(eightToFour(), -20 * MIN, 0), DAY0 + 16 * H + 10 * MIN, null, "test");
        assertTrue(p.day);
    }

    @Test public void switchedOnByHandDuringTheDay_leftAloneUntilTheNextTransition() {
        start(DAY0 + 6 * H);
        assertTrue("night, light on: nothing to do", car.sent.isEmpty());
        alarmAt(DAY0 + 8 * H + 1_000);
        assertEquals(List.of(0), car.sent);
        car.pass(5 * MIN);
        car.sets(1);
        assertTrue(car.logged("switched by hand (or by another app): left alone until the window begins at 16:00"));
        car.pass(H);
        car.rules.onDisplayOn();
        car.pass(H);
        car.rules.onDisplayOn();
        assertEquals("not switched off again the same day", List.of(0), car.sent);
        assertTrue(car.rules.status().manual);
        // the window's start: it is on already, nothing to write; its end: off again
        alarmAt(DAY0 + 16 * H + 1_000);
        assertFalse(car.rules.status().manual);
        alarmAt(DAY0 + 32 * H + 1_000);
        assertEquals(List.of(0, 0), car.sent);
    }

    @Test public void byHand_survivesARestartOfTheApp_inTheSameDay() {
        start(DAY0 + 9 * H);
        car.pass(5 * MIN);
        car.sets(1);                          // by hand, after Carkit switched it off at the start
        assertEquals(List.of(0), car.sent);
        car.pass(H);
        car.rules = new AmbientRules(car, config, saved, EIGHT_TO_FOUR);
        car.rules.setZone(TimeZone.getTimeZone("UTC"));
        car.rules.start();
        car.rules.onConnected();
        car.rules.onLamp(1);
        assertEquals("left alone", List.of(0), car.sent);
        assertTrue(car.logged("left alone: changed by hand at 09:05"));
    }

    @Test public void theCarSwitchesItOnAsTheDisplayWakes_thatIsCaughtOnce() {
        car.lamp = 0;
        start(DAY0 + 10 * H);
        car.pass(H);
        car.rules.onDisplayOn();
        car.pass(2_000);
        car.sets(1);                          // the car restores its own setting a moment after waking
        assertEquals(List.of(0), car.sent);
        assertTrue(car.logged("changed by the car right after the display woke up"));
        car.pass(40_000);
        car.sets(1);
        car.sets(0);
        car.sets(1);
        assertEquals(List.of(0), car.sent);
        assertTrue(car.rules.status().manual);
    }

    @Test public void theCarPutsItBackAgainAndAgain_carkitStops_andSaysSo() {
        start(DAY0 + 12 * H);                 // OFF written at the start
        assertEquals(List.of(0), car.sent);
        car.pass(3_000);
        car.sets(1);                          // put back: 1 of 3
        for (int i = 0; i < 2; i++) {
            car.pass(H);
            alarmAt(car.wall);                // (a transition-like moment: a new look that forgets "by hand")
            car.pass(2_000);
            car.sets(1);
        }
        AmbientRules.Status s = car.rules.status();
        assertTrue(s.stopped);
        assertEquals(3, s.reverts);
        assertTrue(car.logged("STOPPED: the car put the ambient light back to on right after Carkit's write, 3 times"));
        int writes = car.sent.size();
        alarmAt(DAY0 + 16 * H + 1_000);
        alarmAt(DAY0 + 32 * H + 1_000);
        assertEquals("no more writes once stopped", writes, car.sent.size());
        // switched off and on: it writes again
        AmbientRules.Config off = new AmbientRules.Config();
        car.rules.setConfig(off);
        AmbientRules.Config on = new AmbientRules.Config();
        on.window = true;
        car.rules.setConfig(on);
        assertFalse(car.rules.status().stopped);
        assertEquals(writes + 1, car.sent.size());
    }

    @Test public void noConnectionAtTheWindowsEnd_actsWhenTheCarAnswers() {
        car.connected = false;
        start(DAY0 + 6 * H);
        alarmAt(DAY0 + 8 * H + 1_000);
        assertTrue(car.sent.isEmpty());
        car.pass(AmbientRules.VALUE_WAIT_MS);
        assertTrue(car.logged("the car has not sent the ambient light's state"));
        car.pass(10 * MIN);
        car.connected = true;
        car.rules.onConnected();
        car.rules.onLamp(1);
        assertEquals(List.of(0), car.sent);
    }

    @Test public void noPlaceKnown_nothingIsSent_andItSaysWhy() {
        car.rules = new AmbientRules(car, config, saved, now -> AmbientRules.Phase.unknown("no location"));
        car.rules.start();
        car.rules.onConnected();
        car.rules.onLamp(1);
        assertTrue(car.sent.isEmpty());
        assertTrue(car.logged("the time of sunrise and sunset is not known (no location)"));
    }

    @Test public void theCarIgnoresTheWrite_oneWritePerLook_neverOnATimer() {
        car.echo = false;
        start(DAY0 + 12 * H);
        assertEquals(List.of(0), car.sent);
        car.pass(H);
        car.rules.onDisplayOn();
        assertEquals(List.of(0, 0), car.sent);
        car.pass(10 * H);
        assertEquals(2, car.sent.size());
    }

    @Test public void itNeverWritesOutsideAMoment() {
        start(DAY0 + 6 * H);
        for (int i = 0; i < 50; i++) { car.pass(5 * MIN); car.sets(i % 2); }
        assertTrue(car.sent.isEmpty());
    }

    @Test public void switchingTheWindowOn_duringTheDay_looksOnce() {
        config.window = false;
        start(DAY0 + 12 * H);
        assertTrue(car.sent.isEmpty());
        AmbientRules.Config on = new AmbientRules.Config();
        on.window = true;
        car.rules.setConfig(on);
        assertEquals(List.of(0), car.sent);
    }

    // ------------------------------------------------------------------ the headlamps

    @Test public void headlampsOn_lightOn_headlampsOff_lightOffAgain() {
        config.window = false;
        config.headlamps = true;
        car.lamp = 0;
        start(DAY0 + 12 * H);
        assertTrue(car.sent.isEmpty());
        car.pass(MIN);
        car.headlamps(1);
        assertEquals(List.of(1), car.sent);
        assertTrue(car.logged("ambient light switched ON: the headlamps came on, the headlamps are on"));
        assertTrue(car.rules.status().onByHeadlamps);
        car.pass(H);
        car.headlamps(0);
        assertEquals(List.of(1, 0), car.sent);
        assertTrue(car.logged("ambient light switched OFF: the headlamps went off (Carkit had switched it on for them)"));
    }

    @Test public void headlampsOffInsideTheWindow_theLightStaysOn() {
        config.headlamps = true;
        car.lamp = 0;
        start(DAY0 + 15 * H);                 // outside the window, light off: nothing
        assertTrue(car.sent.isEmpty());
        car.headlamps(1);
        assertEquals(List.of(1), car.sent);
        alarmAt(DAY0 + 16 * H + 1_000);       // the window begins: already on
        car.pass(10 * MIN);
        car.headlamps(0);
        assertEquals(List.of(1), car.sent);
        assertTrue(car.logged("inside the sunset-to-sunrise window, so the ambient light stays on"));
    }

    @Test public void headlampsOff_aLightCarkitDidNotSwitchOn_isLeftOn() {
        config.window = false;
        config.headlamps = true;
        car.lamp = 1;                          // on by hand before
        start(DAY0 + 12 * H);
        car.headlamps(1);
        assertTrue("already on: nothing written", car.sent.isEmpty());
        car.pass(H);
        car.headlamps(0);
        assertTrue(car.sent.isEmpty());
        assertTrue(car.logged("not switched on by Carkit for them, left as it is"));
    }

    @Test public void switchedOffByHandWhileTheHeadlampsAreOn_leftOff_untilTheyComeOnAgain() {
        config.window = false;
        config.headlamps = true;
        car.lamp = 0;
        start(DAY0 + 12 * H);
        car.headlamps(1);
        assertEquals(List.of(1), car.sent);
        car.pass(5 * MIN);
        car.sets(0);                           // by hand
        car.rules.onDisplayOn();
        assertEquals(List.of(1), car.sent);
        car.pass(H);
        car.headlamps(0);
        assertEquals("not Carkit's any more: nothing", List.of(1), car.sent);
        car.pass(H);
        car.headlamps(1);                      // a new transition
        assertEquals(List.of(1, 1), car.sent);
    }

    @Test public void daytimeRunningLights_doNotCount() {
        config.window = false;
        config.headlamps = true;
        car.lamp = 0;
        start(DAY0 + 12 * H);
        car.headlamps(2);
        assertTrue(car.sent.isEmpty());
        assertTrue(car.logged("car: headlights daytime running (2)"));
    }

    @Test public void phase_fromEvents() {
        AmbientRules.Phase p = EIGHT_TO_FOUR.at(DAY0 + 12 * H);
        assertTrue(p.known && p.day);
        assertEquals(DAY0 + 8 * H, p.startedAt);
        assertEquals(DAY0 + 16 * H, p.nextAt);
        AmbientRules.Phase n = EIGHT_TO_FOUR.at(DAY0 + 2 * H);
        assertTrue(n.known && !n.day);
        assertEquals(DAY0 + 8 * H, n.nextAt);
        AmbientRules.Phase polar = AmbientRules.Phase.from(new ArrayList<>(), DAY0, Boolean.FALSE, "x");
        assertTrue(polar.known && !polar.day);
        assertEquals(0, polar.nextAt);
    }

    // ------------------------------------------------------------------ 0.6.1: settings and window as one moment

    /** Test times as the emulator test gives them: a sunset 60 s ago and a sunrise in 45 s. */
    static AmbientRules.Sky testTimes(long now) {
        List<SunCalc.Event> e = new ArrayList<>();
        e.add(new SunCalc.Event(false, now - 60_000));
        e.add(new SunCalc.Event(true, now + 45_000));
        return t -> AmbientRules.Phase.from(e, t, null, "test times");
    }

    @Test public void switched_on_with_new_times_at_night_writes_once_whatever_the_old_window_said() {
        // The emulator test's case, run after the real sunset: the old window (the sun) says night too. Before 0.6.1
        // the settings were judged on the old window and then the new times again: two writes of 1 (the car's echo
        // not back yet).
        config = new AmbientRules.Config();
        car.lamp = 0;
        car.echo = false;
        start(DAY0 + 20 * H);                  // 20:00, night in the old window
        AmbientRules.Config on = new AmbientRules.Config();
        on.window = true;
        car.rules.update(on, testTimes(car.wall));
        assertEquals("one write", 1, car.sent.size());
        assertEquals(1, (int) car.sent.get(0));
    }

    @Test public void switched_on_with_new_times_by_day_writes_once_too() {
        config = new AmbientRules.Config();
        car.lamp = 0;
        car.echo = false;
        start(DAY0 + 12 * H);                  // noon: day in the old window, night in the new times
        AmbientRules.Config on = new AmbientRules.Config();
        on.window = true;
        car.rules.update(on, testTimes(car.wall));
        assertEquals(1, car.sent.size());
        assertEquals(1, (int) car.sent.get(0));
    }

    @Test public void an_offset_that_moves_the_window_is_judged_on_the_new_window_only() {
        // 15:50, window on (day until 16:00); the offset "10 min before sunset" makes it night now: one write of 1,
        // and never a 0 first from the old window.
        car.lamp = 0;
        car.echo = false;
        start(DAY0 + 15 * H + 50 * MIN);
        assertEquals(0, car.sent.size());
        AmbientRules.Config c = new AmbientRules.Config();
        c.window = true;
        c.beforeMin = 20;
        List<SunCalc.Event> shifted = SunCalc.shift(eightToFour(), 20 * MIN, 0);
        car.rules.update(c, t -> AmbientRules.Phase.from(shifted, t, null, "test"));
        assertEquals(1, car.sent.size());
        assertEquals(1, (int) car.sent.get(0));
    }
}
