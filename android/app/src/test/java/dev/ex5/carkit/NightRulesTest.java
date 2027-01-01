package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import dev.ex5.carkit.night.NightRules;

/** The rules of "Night mode by sunrise and sunset", against a pretend car that keeps the two times. */
public class NightRulesTest {
    static final class Car implements NightRules.Host {
        long elapsed = 100_000;
        boolean connected = true, echo = true;
        int day = 700, night = 1900;          // what the car has now
        final List<String> sent = new ArrayList<>();
        final List<String> log = new ArrayList<>();
        final TreeMap<String, Long> timers = new TreeMap<>();
        NightRules rules;

        @Override public long elapsed() { return elapsed; }
        @Override public boolean sendTimes(int d, int n) {
            if (!connected) return false;
            sent.add(d + "/" + n);
            if (echo) { day = d; night = n; rules.onCarTime(true, d); rules.onCarTime(false, n); }
            return true;
        }
        @Override public void log(String line) { log.add(line); }
        @Override public void save(NightRules.Saved saved) { }
        @Override public void later(String timer, long delayMs) { timers.put(timer, elapsed + delayMs); }
        @Override public void cancel(String timer) { timers.remove(timer); }

        void pass(long ms) {
            long end = elapsed + ms;
            for (;;) {
                String next = null;
                for (String t : timers.keySet()) if (timers.get(t) <= end && (next == null || timers.get(t) < timers.get(next))) next = t;
                if (next == null) break;
                elapsed = timers.remove(next);
                rules.onTimer(next);
            }
            elapsed = end;
        }

        /** Another app (or the car's screen) sets the times. */
        void other(int d, int n) { day = d; night = n; rules.onCarTime(true, d); rules.onCarTime(false, n); }

        boolean logged(String part) { for (String l : log) if (l.contains(part)) return true; return false; }
    }

    Car car;
    NightRules.Config config;
    NightRules.Saved saved;

    static NightRules.Wanted wanted(int d, int n) {
        NightRules.Wanted w = new NightRules.Wanted();
        w.known = true;
        w.day = d;
        w.night = n;
        w.source = "test";
        return w;
    }

    @Before public void setUp() {
        car = new Car();
        config = new NightRules.Config();
        config.on = true;
        saved = new NightRules.Saved();
    }

    void start(NightRules.Wanted w) {
        car.rules = new NightRules(car, config, saved);
        car.rules.onConnected();
        car.rules.start(w);
        car.rules.onCarTime(true, car.day);
        car.rules.onCarTime(false, car.night);
    }

    @Test public void offByDefault_nothingIsWritten() {
        config = new NightRules.Config();
        start(wanted(848, 1629));
        car.pass(60_000);
        assertTrue(car.sent.isEmpty());
    }

    @Test public void writesTheTimes_onceTheCarHasSentItsOwn() {
        start(wanted(848, 1629));
        assertEquals(List.of("848/1629"), car.sent);
        assertTrue(car.logged("night mode times written: day starts at 08:48, night starts at 16:29"));
        car.rules.onDisplayOn();
        assertEquals("the same again: nothing", 1, car.sent.size());
    }

    @Test public void theCarAlreadyHasThem_nothingIsWritten() {
        car.day = 848;
        car.night = 1629;
        start(wanted(848, 1629));
        assertTrue(car.sent.isEmpty());
        assertTrue(car.logged("already 08:48 / 16:29"));
    }

    @Test public void aNewDay_writesOnlyWhatChanged() {
        start(wanted(848, 1629));
        car.pass(3_600_000);
        car.rules.setWanted(wanted(848, 1630), "a new day");
        assertEquals(List.of("848/1629", "848/1630"), car.sent);
    }

    @Test public void anotherAppSetsTheTimes_carkitStops_andSaysSo() {
        start(wanted(848, 1629));
        car.pass(60_000);
        car.other(850, 1631);                  // Custom Profiles at its start, say
        assertTrue(car.rules.status().stopped);
        assertTrue(car.logged("STOPPED: another app sets these times"));
        car.pass(3_600_000);
        car.rules.setWanted(wanted(849, 1630), "a new day");
        car.rules.onDisplayOn();
        assertEquals("no fight", 1, car.sent.size());
        // switched off and on: the car's present times are the new starting point, and it writes again
        NightRules.Config off = new NightRules.Config();
        car.rules.setConfig(off);
        NightRules.Config on = new NightRules.Config();
        on.on = true;
        car.rules.setConfig(on);
        assertFalse(car.rules.status().stopped);
        assertEquals(List.of("848/1629", "849/1630"), car.sent);
    }

    @Test public void changedWhileTheAppWasNotRunning_isFoundBeforeTheNextWrite() {
        start(wanted(848, 1629));
        // the app ends; another app writes; the app starts again with the same saved state
        car.day = 805;
        car.night = 1700;
        car.rules = new NightRules(car, config, saved);
        car.rules.onConnected();
        car.rules.start(wanted(849, 1630));
        car.rules.onCarTime(true, car.day);
        car.rules.onCarTime(false, car.night);
        assertEquals(1, car.sent.size());
        assertTrue(car.rules.status().stopped);
        assertTrue(car.logged("the car has 08:05 / 17:00, but Carkit last wrote 08:48 / 16:29"));
    }

    @Test public void theTwoValuesComingBackOneAfterTheOther_areNotTakenForAnotherApp() {
        car.echo = false;
        start(wanted(848, 1629));
        car.rules.onCarTime(true, 848);       // the day time comes back first
        car.pass(2_000);
        car.rules.onCarTime(false, 1629);
        assertFalse(car.rules.status().stopped);
    }

    @Test public void theCarSendsNothing_writtenWithoutComparing_afterAWhile() {
        car.rules = new NightRules(car, config, saved);
        car.rules.onConnected();
        car.rules.start(wanted(848, 1629));
        assertTrue(car.sent.isEmpty());
        car.pass(NightRules.VALUE_WAIT_MS);
        assertEquals(List.of("848/1629"), car.sent);
        assertTrue(car.logged("written without comparing"));
    }

    @Test public void noPlace_nothingWritten_andItSaysWhy() {
        NightRules.Wanted w = new NightRules.Wanted();
        w.source = "no place known";
        start(w);
        assertTrue(car.sent.isEmpty());
        assertTrue(car.logged("nothing written, no place known"));
    }

    @Test public void hhmm_andWrapping() {
        assertEquals("08:05", NightRules.hhmm(805));
        assertEquals(745, NightRules.toHhmm(7 * 60 + 45));
        assertEquals(15, NightRules.toHhmm(24 * 60 + 15));          // past midnight
        assertEquals(2350, NightRules.toHhmm(-10));                  // before midnight
    }
}
