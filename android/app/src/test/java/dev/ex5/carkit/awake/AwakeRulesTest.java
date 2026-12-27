package dev.ex5.carkit.awake;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;

/**
 * "Keep the car awake at home", 0.8.5: the usage-mode request (TRANSMIT_USAGE_MODE 0x2140764e = 2) against a pretend
 * car that answers the way the EX5 did (the usage mode moves to 2; the headlamp switch reads back what
 * was written), a pretend Camping check (for the clean-up of an older Parking Comfort hold), and a clock. 0.8.7: and that
 * leaves usage mode 2 by itself 29 min after it entered it, whatever is asked in between.
 */
public class AwakeRulesTest {
    static final int RQ = AwakeRules.REQUEST, HL = AwakeRules.HEADLAMP, PC = AwakeRules.PARKING_COMFORT, PO = AwakeRules.POWER_OFF;
    static final int CP = ClimateHold.POWER, SEAT = ClimateHold.SEAT, NAP = ClimateHold.NAP;
    static final int YES = AwakeRules.YES, NO = AwakeRules.NO, UNKNOWN = AwakeRules.UNKNOWN;
    static final long MIN = 60_000L;

    static final class Write {
        final int prop, value;
        Write(int p, int v) { prop = p; value = v; }
        @Override public String toString() { return (prop == RQ ? "RQ" : prop == HL ? "HL" : prop == PC ? "PC" : prop == PO ? "PO" : prop == CP ? "CP" : Integer.toHexString(prop)) + "=" + value; }
    }

    final AwakeRules.Config cfg = new AwakeRules.Config();
    final AwakeRules.Inputs in = new AwakeRules.Inputs();

    final class Car implements AwakeRules.Host {
        long wall = 1_797_636_000_000L;      // UTC
        long el = 50_000_000;
        int boot = 7;
        int camping = NO;
        int campingLooks;
        boolean linkUp = true;
        /** The car moves to usage mode 2 at a request. */
        boolean obeyRequest = true;
        /** The car leaves mode 2 for 1 about 7 s after the power-off. */
        boolean obeyPowerOff = true;
        long dropAt;
        /** The car leaves mode 2 for 1 this long after it entered it; a request in mode 2 changes nothing. */
        long leavesAfter = 29 * MIN;
        long enteredAt;
        long inMode1;                        // ms spent in usage mode 1
        /** The climate's power as the car has it (-1 = not available, as in modes 0 and 1), the driver's seat, nap, comfort. */
        int climate = -1, seat = 1, nap = 0, comfort = 0, asks;
        boolean obeyClimate = true;
        final List<Write> writes = new ArrayList<>();
        final List<String> log = new ArrayList<>();
        AwakeRules.Saved saved = new AwakeRules.Saved();
        AwakeRules r;
        @Override public long now() { return wall; }
        @Override public long elapsed() { return el; }
        @Override public int bootCount() { return boot; }
        @Override public boolean write(int prop, int value) {
            if (!linkUp) return false;
            writes.add(new Write(prop, value));
            if (prop == RQ) { if (obeyRequest) in.usage = 2; }
            else if (prop == PO) { if (obeyPowerOff && in.usage == 2) dropAt = wall + 7_000; }
            else if (prop == CP) { if (obeyClimate) climate = value; }
            else r.onInt(prop, value);     // the car takes it and sends it back
            return true;
        }
        @Override public void askAll() { asks++; r.onClimate(CP, climate); r.onClimate(SEAT, seat); r.onClimate(NAP, nap); r.onClimate(PC, comfort); }
        @Override public int camping() { campingLooks++; return camping; }
        @Override public String campingWhy() { return camping == UNKNOWN ? "no permission" : ""; }
        @Override public void log(String line) { log.add(line); }
        @Override public void save(AwakeRules.Saved s) { saved = copy(s); }
        boolean logged(String part) { for (String l : log) if (l.contains(part)) return true; return false; }
        int count(int prop) { int n = 0; for (Write w : writes) if (w.prop == prop) n++; return n; }
        int count(int prop, int value) { int n = 0; for (Write w : writes) if (w.prop == prop && w.value == value) n++; return n; }
        void pass(long ms) {
            if (in.usage != 2) enteredAt = 0; else if (enteredAt == 0) enteredAt = wall;
            if (in.usage == 1) inMode1 += ms;
            wall += ms;
            el += ms;
            if (dropAt != 0 && wall >= dropAt) { dropAt = 0; in.usage = 1; }
            if (enteredAt != 0 && wall - enteredAt >= leavesAfter) { enteredAt = 0; in.usage = 1; }
        }
    }

    static AwakeRules.Saved copy(AwakeRules.Saved s) {
        AwakeRules.Saved c = new AwakeRules.Saved();
        c.hold = s.hold; c.holdAt = s.holdAt; c.holdElapsed = s.holdElapsed; c.holdBoot = s.holdBoot;
        c.capFromAt = s.capFromAt; c.capFromElapsed = s.capFromElapsed; c.lastRequestAt = s.lastRequestAt;
        c.headlampOwed = s.headlampOwed; c.legacyParkingComfort = s.legacyParkingComfort;
        c.stoppedMs = s.stoppedMs; c.capPaused = s.capPaused; c.climateOwed = s.climateOwed;
        return c;
    }

    final Car car = new Car();

    AwakeRules start(AwakeRules.Saved saved) {
        car.r = new AwakeRules(car, saved);
        return car.r;
    }

    /** Parked at home, plugged in, charging over, 76 %, usage mode 1 (woke up only to charge), headlamp switch on Auto. */
    AwakeRules home() {
        AwakeRules r = start(null);
        cfg.on = true;
        in.connected = true;
        in.gearKnown = true;
        in.inPark = true;
        in.home = YES;
        in.plugged = YES;
        in.charging = NO;
        in.usage = 1;
        r.onBattery(76.4f);
        r.onInt(PC, 0);
        r.onInt(HL, 3);
        return r;
    }

    /** evaluate() every 5 s for ms. */
    void run(long ms) {
        for (long t = 0; t <= ms; t += 5_000) {
            car.r.evaluate(cfg, in);
            if (t + 5_000 <= ms) car.pass(5_000);
        }
    }

    String line() { return AwakeRules.line(car.r.status(), car.wall, TimeZone.getTimeZone("UTC")); }

    // ------------------------------------------------------------------ defaults

    @Test public void defaults_while_plugged_in_2_h_floor_50() {
        AwakeRules.Config c = new AwakeRules.Config();
        assertFalse(c.on);
        assertEquals(AwakeRules.PLUGGED, c.mode);
        assertEquals(2, c.capHours);
        assertEquals(50, c.floorPct);
        assertEquals(0x2140764e, RQ);
    }

    // ------------------------------------------------------------------ holding

    @Test public void plugged_in_at_home_in_P_headlamp_off_then_one_request() {
        AwakeRules r = home();
        run(10_000);
        assertEquals("[HL=0, RQ=2]", car.writes.toString());
        assertTrue(r.holding());
        assertTrue(car.saved.hold);
        assertEquals(3, car.saved.headlampOwed);
        assertEquals(AwakeRules.S_HOLDING, r.status().state);
        assertTrue(line(), line().matches("Holding: car awake since \\d\\d:\\d\\d · until (tomorrow )?\\d\\d:\\d\\d at the latest"));
        assertTrue(car.logged("ON: holding the car awake"));
        assertTrue(car.logged("request: usage mode 2 asked (TRANSMIT_USAGE_MODE 0x2140764e = 2), the hold starts; usage mode before: 1 (inactive"));
        assertTrue(car.logged("after the request: usage mode 2"));
        assertEquals("the Camping check is not needed for a hold", 0, car.campingLooks);
        assertEquals("Parking Comfort is never written", 0, car.count(PC));
    }

    @Test public void the_line_says_when_the_hold_ends_at_the_latest() {
        home();
        cfg.capHours = 3;
        run(0);
        long end = car.wall + 180 * MIN;
        assertEquals(end, car.r.status().until);
        assertTrue(line(), line().endsWith(" · until " + AwakeRules.when(end, car.wall, TimeZone.getTimeZone("UTC")) + " at the latest"));
        run(40 * MIN);
        assertEquals("a later request does not move it", end, car.r.status().until);
        cfg.adbWindowUntil = end + 30 * MIN;
        run(0);
        assertEquals("no limit while the laptop's window is open: its end, when that is later", end + 30 * MIN, car.r.status().until);
    }

    @Test public void no_repeats_in_mode_2_and_a_request_at_once_when_the_car_leaves_it() {
        home();
        run(28 * MIN + 55_000);
        assertEquals("nothing between: a request in mode 2 does not extend it", 1, car.count(RQ));
        run(10_000);                         // the car went to mode 1 at 29:00
        assertEquals(2, car.count(RQ));
        assertEquals("at once: the same evaluation that read mode 1", 2, in.usage);
        assertTrue(car.logged("the car left usage mode 2; usage mode before: 1 (inactive"));
        run(28 * MIN);
        assertEquals(2, car.count(RQ));
        run(2 * MIN);
        assertEquals(3, car.count(RQ));
        assertEquals("the headlamp switch is set to 0 only once (it reads 0 since)", 1, car.count(HL, 0));
    }

    @Test public void a_night_of_10_h_keeps_the_car_in_mode_2_with_a_request_every_29_min() {
        AwakeRules r = home();
        cfg.mode = AwakeRules.ALWAYS;
        cfg.capHours = 12;
        run(0);
        car.inMode1 = 0;
        run(600 * MIN);
        assertTrue(r.holding());
        assertEquals("the first and one per 29 min (600 / 29 = 20.7)", 21, car.count(RQ));
        assertEquals("no time in mode 1 beyond the reading that sees it", 0, car.inMode1);
        assertFalse("never a second try", car.logged("again: "));
    }

    @Test public void a_hold_that_starts_when_the_car_is_in_mode_2_already_asks_only_when_that_ends() {
        AwakeRules r = home();
        in.usage = 2;
        in.charging = YES;
        run(27 * MIN);                       // in mode 2 for 27 min when charging stops
        in.charging = NO;
        run(0);
        assertTrue(r.holding());
        assertEquals("a request now would change nothing: none, and none counted", "[HL=0]", car.writes.toString());
        assertEquals(0, r.status().requests);
        assertEquals(0, car.saved.lastRequestAt);
        assertTrue(car.logged("in usage mode 2 by itself: nothing to ask until it leaves it"));
        run(MIN + 55_000);
        assertEquals(0, car.count(RQ));
        run(5_000);                          // the car leaves mode 2
        assertEquals("at once", 1, car.count(RQ));
        assertEquals(2, in.usage);
        assertFalse(car.logged("again: "));
    }

    /** The car's own log: plugged in with a door open, locked, lost. */
    @Test public void the_arrival_is_held_through_every_locking_and_unlocking() {
        AwakeRules r = home();
        in.speed = 0f;
        in.plugNow = YES;
        in.usage = 2;                        // plugged in, a door open, unlocked: the car is awake by itself
        in.lockSts = 1;
        in.doorsWatchedFrom = car.wall - 60 * MIN;
        in.doors = NO;
        in.doorOpenedAt = car.wall;
        in.home = UNKNOWN;
        run(5_000);
        assertFalse(r.holding());
        in.doors = YES;                      // the door closed, at home on the Wi-Fi
        in.home = YES;
        run(0);
        assertTrue(r.holding());
        assertEquals("asked for nothing: the car is in mode 2 by itself", 0, car.count(RQ));
        car.pass(3_000);
        in.lockSts = 3;                      // locked: mode 1
        in.usage = 1;
        run(0);
        assertEquals("the lock ended mode 2: asked at once, not 20 min later", 1, car.count(RQ));
        assertTrue(car.logged("the car left usage mode 2 (locked); usage mode before: 1 (inactive"));
        assertEquals(2, in.usage);
        car.pass(14_000);
        in.lockSts = 1;                      // unlocked again (coming back, trigger 9)
        run(45_000);
        in.lockSts = 3;                      // locked again by itself (trigger 5)
        run(15_000);
        in.lockSts = 1;                      // unlocked
        in.doors = NO;                       // the passenger's door open
        in.doorOpenedAt = car.wall;
        run(25_000);
        in.doors = YES;                      // closed
        run(30_000);
        assertEquals("the car stayed in mode 2 all the time", 1, car.count(RQ));
        in.lockSts = 3;                      // locked: mode 1
        in.usage = 1;
        run(0);
        assertEquals(2, car.count(RQ));
        in.lockSts = 1;                      // unlocked
        run(10_000);
        in.lockSts = 3;                      // locked: mode 1 again
        in.usage = 1;
        run(0);
        assertEquals("14 s after the last one, still at once", 3, car.count(RQ));
        run(20 * MIN);                       // brought mode 0 and 20:05:49 the shutdown
        assertEquals(2, in.usage);
        assertEquals("nothing more to ask", 3, car.count(RQ));
        assertTrue(r.holding());
        assertTrue(line(), line().startsWith("Holding: car awake since "));
        r.releaseNow("Android is shutting the head unit down");
        in.usage = 1;
        run(MIN);
        assertEquals("no request once Android shuts down", 3, car.count(RQ));
    }

    /** a request from mode 1 brings mode 2 within a second; the log line can come a little later. */
    @Test public void mode_2_read_a_few_seconds_late_is_no_failed_request() {
        home();
        car.obeyRequest = false;
        run(0);
        assertEquals(1, car.count(RQ));
        car.pass(4_000);
        in.usage = 2;
        run(MIN);
        assertEquals(1, car.count(RQ));
        assertTrue(car.logged("after the request: usage mode 2 4 s after the request (before it 1)"));
    }

    // 0.8.7: once Carkit has let go, no change of the usage mode brings a request

    /** The hold ended the way end says; then the car goes through every mode, and somebody wakes it twice. */
    void noRequestAfter(Runnable end) {
        parkedLocked();
        run(5 * MIN);
        end.run();
        run(10_000);
        assertFalse(car.r.holding());
        int n = car.count(RQ);
        assertTrue(n >= 1);
        for (int um : new int[] { 1, 0, 2, 1, 2, 1, 0 }) { in.usage = um; run(3 * MIN); }
        assertEquals(n, car.count(RQ));
        assertFalse(car.r.holding());
    }

    @Test public void no_request_after_the_limit_and_the_power_off() {
        cfg.capHours = 1;
        noRequestAfter(() -> { run(56 * MIN); assertEquals(1, car.count(PO)); });
    }

    @Test public void no_request_after_unplugging() { noRequestAfter(() -> in.plugged = in.plugNow = NO); }

    @Test public void no_request_below_the_battery_floor() { noRequestAfter(() -> car.r.onBattery(49.5f)); }

    @Test public void no_request_after_the_laptops_adb_window_ended() {
        cfg.adbWindowUntil = car.wall + 6 * MIN;
        noRequestAfter(() -> { cfg.on = false; run(2 * MIN); });
    }

    @Test public void no_request_after_the_window_when_the_limit_was_reached_in_it() {
        cfg.adbWindowUntil = car.wall + 70 * MIN;
        cfg.capHours = 1;
        noRequestAfter(() -> run(66 * MIN));
    }

    @Test public void no_request_after_the_switch_was_turned_off() { noRequestAfter(() -> cfg.on = false); }

    @Test public void no_request_after_androids_shutdown_broadcast() { noRequestAfter(() -> car.r.releaseNow("Android is shutting the head unit down")); }

    @Test public void an_open_adb_window_holds_and_asks_when_the_car_leaves_mode_2() {
        parkedLocked();
        cfg.on = false;
        cfg.adbWindowUntil = car.wall + 60 * MIN;
        run(5 * MIN);
        assertEquals(1, car.count(RQ));
        in.usage = 1;
        run(0);
        assertEquals("the window is a hold like the others", 2, car.count(RQ));
    }

    @Test public void a_car_that_keeps_falling_back_to_mode_1_is_asked_3_times_in_a_row_then_after_5_min() {
        home();
        car.leavesAfter = 10_000;            // in mode 2 for 10 s only, each time
        run(50_000);
        assertEquals("at most 3 in a row", 3, car.count(RQ));
        assertTrue(car.logged("(or did not stay there) after 3 requests in a row: asking again in 5 min"));
        assertTrue(line(), line().matches("Not holding just now: the car did not stay awake after 3 requests, asking again at (tomorrow )?\\d\\d:\\d\\d"));
        run(4 * MIN);
        assertEquals(3, car.count(RQ));
        run(55_000);
        assertTrue("then again, and at most 3 in a row", car.count(RQ) >= 4 && car.count(RQ) <= 6);
        assertTrue(car.logged("after a pause of 5 min; usage mode before"));
    }

    @Test public void a_car_woken_by_someone_during_the_pause_is_asked_when_it_leaves_mode_2_again() {
        home();
        car.obeyRequest = false;
        run(MIN);
        assertEquals(3, car.count(RQ));
        car.obeyRequest = true;
        in.usage = 2;                        // unlocked: the car came to mode 2 by itself
        run(20 * MIN);
        assertEquals("nothing to ask while it is in mode 2, also when the pause is over", 3, car.count(RQ));
        assertTrue(line(), line().startsWith("Holding: car awake since "));
        run(10 * MIN);
        assertEquals(4, car.count(RQ));
        assertTrue(car.logged("the car left usage mode 2"));
    }

    @Test public void mode_2_for_a_moment_does_not_end_the_pause() {
        home();
        car.obeyRequest = false;
        run(MIN);
        assertEquals(3, car.count(RQ));
        in.usage = 2;
        run(10_000);
        in.usage = 1;
        run(3 * MIN);
        assertEquals("still in the pause", 3, car.count(RQ));
        run(110_000);
        assertEquals("three more, then the next pause", 6, car.count(RQ));
    }

    @Test public void the_usage_mode_going_to_0_is_asked_from_too() {
        home();
        run(5 * MIN);
        in.usage = 0;
        run(0);
        assertEquals(2, car.count(RQ));
        assertTrue(car.logged("usage mode before: 0 ("));
    }

    @Test public void mode_1_read_after_a_gap_in_the_readings_asks_too() {
        home();
        run(28 * MIN);
        in.usage = AwakeRules.UM_UNKNOWN;    // the link to the vehicle service went
        run(5 * MIN);
        assertEquals(1, car.count(RQ));
        in.usage = 1;
        run(0);
        assertEquals(2, car.count(RQ));
    }

    @Test public void nothing_is_asked_when_the_car_leaves_mode_2_after_the_hold_ended() {
        home();
        run(10 * MIN);
        in.plugged = NO;
        run(5_000);
        run(60 * MIN);
        assertEquals(1, in.usage);
        assertEquals(1, car.count(RQ));
    }

    @Test public void while_charging_no_request_then_at_once_when_charging_stops() {
        AwakeRules r = home();
        in.charging = YES;
        run(10 * MIN);
        assertEquals("[]", car.writes.toString());
        assertFalse(r.holding());
        assertEquals(AwakeRules.S_CHARGING, r.status().state);
        assertEquals("Not holding yet: the car stays awake while it charges; the hold starts when charging stops", line());
        in.charging = NO;
        run(0);
        assertEquals("[HL=0, RQ=2]", car.writes.toString());
        assertTrue(r.holding());
    }

    @Test public void a_charge_during_a_hold_pauses_requests_and_asks_at_once_when_it_stops() {
        AwakeRules r = home();
        cfg.mode = AwakeRules.ALWAYS;
        cfg.capHours = 2;
        run(0);
        assertEquals(1, car.count(RQ));
        in.charging = YES;
        run(3 * 60 * MIN);                       // 3 h of charging: no requests, and the 2 h limit does not run
        assertEquals(1, car.count(RQ));
        assertTrue(r.holding());
        assertTrue(line(), line().endsWith("charging, so no request until it stops"));
        in.charging = NO;
        run(0);
        assertEquals(2, car.count(RQ));
        assertTrue(car.logged("charging stopped; usage mode before"));
        run(119 * MIN);
        assertTrue("the limit counts from when charging stopped", r.holding());
        run(2 * MIN);
        assertFalse(r.holding());
        assertTrue(car.logged("OFF: released (held 2 h, the limit)"));
    }

    @Test public void usage_mode_not_2_after_5_s_asks_again_up_to_3_in_a_row_then_waits_5_min() {
        home();
        car.obeyRequest = false;
        run(0);
        car.pass(4_000);
        run(0);
        assertEquals(1, car.count(RQ));
        car.pass(1_000);
        run(0);
        assertEquals(2, car.count(RQ));
        assertTrue(car.logged("again: the usage mode is not 2 5 s after the request (try 2 of 3)"));
        run(5_000);
        assertEquals(3, car.count(RQ));
        run(5 * MIN);
        assertEquals("not more than 3 in a row", 3, car.count(RQ));
        assertTrue(car.logged("did not go to usage mode 2 (or did not stay there) after 3 requests"));
        run(5_000);
        assertEquals("then again, 5 min after the third was given up", 4, car.count(RQ));
        run(15_000);
        assertEquals("and three in a row again", 6, car.count(RQ));
        run(4 * MIN);
        assertEquals(6, car.count(RQ));
    }

    @Test public void the_leaving_convenience_warning_asks_nothing_the_drop_after_it_does() {
        AwakeRules r = home();
        run(28 * MIN + 30_000);
        r.onNotify(947, 1);                  // another popup
        r.onNotify(1394, 1);
        r.onNotify(478, 1);
        run(20_000);
        assertEquals("the car is still in mode 2: a request would change nothing", 1, car.count(RQ));
        assertEquals("both popups are one warning, another popup is none", 1, r.status().warnings);
        assertTrue(car.logged("\"leaving convenience\" warning (NOTIFY_INFO popup 1394): it leaves usage mode 2 within about a minute"));
        r.onNotify(1394, 0);
        run(MIN);
        assertEquals("a minute later it is in mode 1: asked", 2, car.count(RQ));
        assertEquals(2, in.usage);
    }

    @Test public void the_warning_without_a_hold_is_only_logged() {
        AwakeRules r = home();
        cfg.on = false;
        run(0);
        r.onNotify(1394, 1);
        run(MIN);
        assertEquals("[]", car.writes.toString());
        assertTrue(car.logged("\"leaving convenience\" warning (NOTIFY_INFO popup 1394)"));
    }

    // ------------------------------------------------------------------ the conditions before each request

    @Test public void never_while_ready_to_drive_or_switched_on() {
        AwakeRules r = home();
        in.usage = 13;
        run(MIN);
        assertEquals("[]", car.writes.toString());
        assertEquals("Not holding: the car is ready to drive (usage mode 13)", line());
        in.usage = 11;
        run(MIN);
        assertEquals("[]", car.writes.toString());
        assertEquals("Not holding: the car is switched on (usage mode 11)", line());
        in.usage = 2;
        run(0);
        assertTrue(r.holding());
        assertEquals("in mode 2 there is nothing to ask", 0, car.count(RQ));
        in.usage = 1;
        run(0);
        assertEquals(1, car.count(RQ));
    }

    @Test public void during_a_hold_usage_13_stops_requests_and_puts_the_headlamp_back() {
        AwakeRules r = home();
        run(0);
        car.writes.clear();
        in.usage = 13;
        run(25 * MIN);
        assertEquals("no request while ready; the headlamp switch back at once", "[HL=3]", car.writes.toString());
        assertEquals(AwakeRules.S_HOLD_WAITING, r.status().state);
        assertTrue(line(), line().matches("Holding since \\d\\d:\\d\\d, no request now: the car is ready to drive \\(usage mode 13\\)"));
        in.usage = 2;          // the driver got out again
        run(0);
        assertEquals("in mode 2: the headlamp switch, nothing to ask", "[HL=3, HL=0]", car.writes.toString());
        in.usage = 1;          // and locked
        run(0);
        assertEquals("[HL=3, HL=0, RQ=2]", car.writes.toString());
    }

    @Test public void switched_off_again_in_P_sets_the_headlamp_switch_to_0_at_once_and_asks_when_mode_2_ends() {
        AwakeRules r = home();
        run(0);
        car.writes.clear();
        in.usage = 13;
        run(MIN);
        assertEquals("[HL=3]", car.writes.toString());
        in.usage = 2;                     // a minute later the driver switches off again, still in P
        run(0);
        assertEquals("at once, or the low beams would stay on", "[HL=3, HL=0]", car.writes.toString());
        assertEquals(3, car.saved.headlampOwed);
        assertTrue(r.holding());
        in.usage = 13;
        run(MIN);
        in.usage = 1;                     // switched off and gone at once
        run(0);
        assertEquals("[HL=3, HL=0, HL=3, HL=0, RQ=2]", car.writes.toString());
        assertTrue(car.logged("the car was switched off again (usage mode 1)"));
    }

    @Test public void no_request_while_the_usage_mode_is_not_known() {
        home();
        in.usage = AwakeRules.UM_UNKNOWN;
        run(MIN);
        assertEquals("[]", car.writes.toString());
        assertEquals("Not holding: waiting for the car (usage mode not read yet)", line());
    }

    @Test public void not_in_P_never() {
        home();
        in.inPark = false;
        run(MIN);
        assertEquals("[]", car.writes.toString());
        assertEquals("Not holding: the car is not in P", line());
    }

    @Test public void the_gear_not_known_never() {
        home();
        in.gearKnown = false;
        run(MIN);
        assertEquals("[]", car.writes.toString());
    }

    @Test public void not_at_home_never() {
        home();
        in.home = NO;
        run(MIN);
        assertEquals("[]", car.writes.toString());
        assertEquals("Not holding: not at home", line());
    }

    @Test public void not_plugged_in_while_plugged_in_mode_never() {
        home();
        in.plugged = NO;
        run(MIN);
        assertEquals("[]", car.writes.toString());
        assertEquals("Not holding: not plugged in", line());
    }

    @Test public void below_the_floor_releases_and_holds_again_only_2_percent_above() {
        AwakeRules r = home();
        run(0);
        r.onBattery(49.9f);
        run(5_000);
        assertFalse(r.holding());
        assertTrue(car.logged("OFF: released (battery below 50\u202F%)"));
        r.onBattery(50.5f);
        in.usage = 1;
        run(30 * MIN);
        assertEquals("not again at 50.5 %", 1, car.count(RQ));
        r.onBattery(52.1f);
        run(0);
        assertEquals(2, car.count(RQ));
    }

    @Test public void not_below_the_floor_at_the_start() {
        AwakeRules r = home();
        r.onBattery(40f);
        run(MIN);
        assertEquals("[]", car.writes.toString());
        assertEquals("Not holding: battery 40\u202F% is below 50\u202F%", line());
    }

    @Test public void the_link_down_retries_in_30_s() {
        AwakeRules r = home();
        car.linkUp = false;
        run(0);
        assertTrue(r.holding());
        assertTrue(car.logged("could not be handed to the vehicle service: again in 30 s"));
        car.linkUp = true;
        run(25_000);
        assertEquals("[]", car.writes.toString());
        run(5_000);
        assertEquals("[HL=0, RQ=2]", car.writes.toString());
    }

    // ------------------------------------------------------------------ letting go

    @Test public void unplugged_stops_asking_writes_nothing_and_says_so() {
        AwakeRules r = home();
        run(0);
        car.writes.clear();
        in.plugged = NO;
        run(5_000);
        assertFalse(r.holding());
        assertEquals("nothing written to let go", "[]", car.writes.toString());
        assertEquals(AwakeRules.S_LETTING_GO, r.status().state);
        assertEquals("Letting the car switch off (up to about 35 min): unplugged; not switched off: unplugging means someone is at the car", line());
        assertTrue(car.logged("OFF: released (unplugged)"));
        run(28 * MIN);
        assertEquals("no request after the release", 0, car.count(RQ));
        // the car leaves mode 2 (about 29 min after entering it): the headlamp switch goes back
        run(MIN);
        assertEquals("[HL=3]", car.writes.toString());
        assertEquals(AwakeRules.S_RELEASED, r.status().state);
        assertTrue(line(), line().matches("Released at \\d\\d:\\d\\d: unplugged"));
    }

    @Test public void switched_off_lets_go_and_the_headlamp_waits_for_the_end_of_mode_2() {
        AwakeRules r = home();
        car.leavesAfter = 600 * MIN;         // (a car that stays in mode 2, whatever the reason)
        run(5 * MIN);
        car.writes.clear();
        cfg.on = false;
        run(10 * MIN);
        assertFalse(r.holding());
        assertEquals("[]", car.writes.toString());
        assertEquals("Letting the car switch off (up to about 35 min): the switch was turned off; not switched off: the car's speed isn't known", line());
        run(40 * MIN);
        assertEquals("45 min after the last request it is no longer 'letting go'", "Off", line());
        assertEquals("the switch stays 0 while the car is still in mode 2 (the low beams would come on)", "[]", car.writes.toString());
    }

    @Test public void leaving_P_puts_the_headlamp_back_at_once() {
        AwakeRules r = home();
        run(0);
        car.writes.clear();
        in.inPark = false;
        in.usage = 13;
        run(0);
        assertFalse(r.holding());
        assertEquals("[HL=3]", car.writes.toString());
        assertTrue(car.logged("OFF: released (the car left P)"));
        assertEquals(-1, car.saved.headlampOwed);
    }

    @Test public void a_headlamp_switch_already_off_is_left_and_nothing_is_owed() {
        AwakeRules r = home();
        r.onInt(HL, 0);
        run(0);
        assertEquals("[RQ=2]", car.writes.toString());
        assertEquals(-1, car.saved.headlampOwed);
    }

    @Test public void the_driver_changing_the_headlamp_switch_during_a_hold_is_what_goes_back() {
        AwakeRules r = home();
        run(0);
        r.onInt(HL, 1);                  // the driver sets parking lights
        assertEquals(-1, car.saved.headlampOwed);
        run(30 * MIN);
        assertEquals("[HL=0, RQ=2, HL=0, RQ=2]", car.writes.toString());
        assertEquals(1, car.saved.headlampOwed);
    }

    @Test public void the_limit_ends_the_hold_and_not_again_until_it_charges_again() {
        AwakeRules r = home();
        cfg.capHours = 2;
        run(0);
        run(2 * 60 * MIN);
        assertFalse(r.holding());
        assertTrue(car.logged("OFF: released (held 2 h, the limit)"));
        int n = car.count(RQ);
        in.usage = 1;
        run(30 * MIN);
        assertEquals(n, car.count(RQ));
        assertTrue(line(), line().matches("Released at \\d\\d:\\d\\d: held 2 h, the limit"));
        in.charging = YES;
        run(10 * MIN);
        in.charging = NO;
        run(0);
        assertEquals(n + 1, car.count(RQ));
        assertTrue(r.holding());
    }

    @Test public void android_shutting_down_ends_it_without_a_write() {
        AwakeRules r = home();
        run(0);
        car.writes.clear();
        r.releaseNow("Android is shutting the head unit down");
        run(25 * MIN);
        assertFalse(r.holding());
        assertEquals("[]", car.writes.toString());
    }

    // ------------------------------------------------------------------ a restart of Carkit

    @Test public void a_hold_saved_before_a_restart_is_kept_and_asks_when_the_car_is_in_mode_1() {
        home();
        run(10 * MIN);
        AwakeRules.Saved s = copy(car.saved);
        car.writes.clear();
        car.log.clear();
        car.pass(30_000);
        AwakeRules r = start(s);
        r.onBattery(76f);
        r.onInt(HL, 0);
        run(0);
        assertTrue(r.holding());
        assertEquals("still in mode 2: nothing to ask", "[]", car.writes.toString());
        assertTrue(car.logged("the hold from before this start is still wanted: kept"));
        assertEquals("what was owed is still owed", 3, car.saved.headlampOwed);
        run(19 * MIN);
        assertEquals("the car left mode 2 (29 min after it entered it)", "[RQ=2]", car.writes.toString());

        s = copy(car.saved);                 // and a restart that finds the car in mode 1
        car.writes.clear();
        in.usage = 1;
        r = start(s);
        r.onBattery(76f);
        r.onInt(HL, 0);
        run(0);
        assertEquals("[RQ=2]", car.writes.toString());
        assertTrue(car.logged("Carkit restarted during the hold; usage mode before: 1"));
    }

    @Test public void a_saved_hold_switched_off_meanwhile_is_released() {
        home();
        run(0);
        AwakeRules.Saved s = copy(car.saved);
        car.writes.clear();
        cfg.on = false;
        AwakeRules r = start(s);
        r.onBattery(76f);
        run(0);
        assertFalse(r.holding());
        assertEquals("[]", car.writes.toString());
    }

    // ------------------------------------------------------------------ the clean-up of 0.8.0 to 0.8.4

    AwakeRules legacy(int campingAnswer) {
        AwakeRules.Saved s = new AwakeRules.Saved();
        s.legacyParkingComfort = true;
        s.headlampOwed = 3;
        car.camping = campingAnswer;
        AwakeRules r = start(s);
        cfg.on = false;
        in.connected = true;
        in.gearKnown = true;
        in.inPark = true;
        in.usage = 2;
        r.onBattery(80f);
        r.onInt(PC, 1);
        r.onInt(HL, 0);
        return r;
    }

    @Test public void parking_comfort_left_by_an_older_carkit_is_set_to_0_once() {
        legacy(NO);
        run(MIN);
        assertEquals("[PC=0]", car.writes.toString());
        assertFalse(car.saved.legacyParkingComfort);
        assertTrue(car.logged("set to 0 once"));
        car.r.onInt(PC, 1);
        run(MIN);
        assertEquals("once only", 1, car.count(PC));
        in.usage = 1;
        run(0);
        assertEquals("then the headlamp value owed by the old hold goes back", "[PC=0, HL=3]", car.writes.toString());
    }

    @Test public void parking_comfort_under_camping_mode_is_left_alone() {
        legacy(YES);
        run(MIN);
        assertEquals(0, car.count(PC));
        assertFalse(car.saved.legacyParkingComfort);
        assertTrue(car.logged("Camping mode is on: left to it"));
    }

    @Test public void parking_comfort_when_camping_cannot_be_told_waits() {
        legacy(UNKNOWN);
        run(2 * MIN);
        assertEquals(0, car.count(PC));
        assertTrue(car.r.status().legacyParkingComfort);
        assertTrue(car.logged("can't tell whether the car's Camping mode is on"));
        car.camping = NO;
        run(30_000);
        assertEquals(1, car.count(PC, 0));
    }

    @Test public void parking_comfort_already_0_writes_nothing() {
        AwakeRules r = legacy(NO);
        r.onInt(PC, 0);
        run(MIN);
        assertEquals(0, car.count(PC));
        assertFalse(car.saved.legacyParkingComfort);
    }

    // ------------------------------------------------------------------ 0.8.6: the power-off at the release

    /** home(), and all the power-off needs: at a standstill, locked, the doors closed and read since before the hold. */
    AwakeRules parkedLocked() {
        AwakeRules r = home();
        in.speed = 0f;
        in.lockSts = CarWatch.LOCKED;
        in.doors = YES;
        in.doorsWatchedFrom = car.wall - MIN;
        in.plugNow = YES;
        return r;
    }

    String logStarting(String start) { for (String l : car.log) if (l.startsWith(start)) return l; return ""; }

    /** Held 5 min with everything in place, then setup, then the switch turned off: why the car was not switched off. */
    String whyNotAfterSwitchOff(Runnable setup) {
        parkedLocked();
        run(5 * MIN);
        setup.run();
        cfg.on = false;
        run(0);
        assertFalse(car.r.holding());
        assertEquals("no power-off: " + car.writes, 0, car.count(PO));
        String not = logStarting("not switched off: ");
        assertTrue("the release logs why, with what it saw: " + not, not.contains("; seen: gear "));
        return car.r.status().powerOffWhyNot;
    }

    @Test public void the_limit_switches_the_car_off_once_and_the_headlamp_goes_back_when_the_mode_drops() {
        AwakeRules r = parkedLocked();
        cfg.capHours = 2;
        run(0);
        run(2 * 60 * MIN);
        assertFalse(r.holding());
        assertEquals(1, car.count(PO));
        assertEquals(1, car.count(PO, 1));
        String l = logStarting("POWER-OFF: ");
        assertTrue(l, l.contains("(BCM_FUNC_DISPLAY_ONOFF 0x21207170 = 1) to end Carkit's hold (held 2 h, the limit)"));
        assertTrue(l, l.contains("seen: gear P, speed 0.0 m/s, usage mode 2 (convenience: awake, not ready), LockSts 3 (locked), doors closed, no door seen open"));
        assertTrue(l, l.contains("charging no, cable in (in during the hold), hold active"));
        assertTrue(car.logged("OFF: released (held 2 h, the limit), held 2 h 0 min, battery 76.4 %; switching the car off with its own power-off"));
        assertTrue(line(), line().matches("Released at \\d\\d:\\d\\d: switched the car off \\(held 2 h, the limit\\)"));
        assertEquals(1, r.status().powerOffs);
        assertEquals("", r.status().powerOffWhyNot);
        car.writes.clear();
        run(5_000);
        assertEquals("still mode 2 (5 s after): the headlamp switch stays 0", "[]", car.writes.toString());
        run(5_000);
        assertEquals("mode 1 (7 s after): the headlamp switch back at once", "[HL=3]", car.writes.toString());
        assertTrue(car.logged("putting the headlamp switch back to 3 (the car left usage mode 2 after Carkit's power-off)"));
        run(60 * MIN);
        assertEquals("nothing more: no second power-off, no request", "[HL=3]", car.writes.toString());
        assertTrue(line(), line().matches("Released at \\d\\d:\\d\\d: switched the car off \\(held 2 h, the limit\\)"));
    }

    @Test public void the_switch_turned_off_switches_the_car_off_and_says_so_while_off() {
        parkedLocked();
        run(5 * MIN);
        car.writes.clear();
        cfg.on = false;
        run(0);
        assertEquals("[PO=1]", car.writes.toString());
        assertTrue(line(), line().matches("Released at \\d\\d:\\d\\d: switched the car off \\(the switch was turned off\\)"));
        run(MIN);
        assertEquals("[PO=1, HL=3]", car.writes.toString());
        run(44 * MIN);
        assertEquals("45 min after the power-off the card says Off", "Off", line());
    }

    @Test public void below_the_floor_switches_the_car_off() {
        AwakeRules r = parkedLocked();
        run(0);
        r.onBattery(49.9f);
        run(5_000);
        assertEquals(1, car.count(PO));
        assertTrue(line(), line().matches("Released at \\d\\d:\\d\\d: switched the car off \\(battery below 50\u202F%\\)"));
    }

    @Test public void always_at_home_without_a_cable_at_the_limit_switches_the_car_off() {
        AwakeRules r = parkedLocked();
        cfg.mode = AwakeRules.ALWAYS;
        cfg.capHours = 1;
        in.plugged = NO;
        in.plugNow = NO;
        run(0);
        assertTrue(r.holding());
        run(60 * MIN);
        assertFalse(r.holding());
        assertEquals("no cable during the hold: nobody unplugged it", 1, car.count(PO));
        assertTrue(logStarting("POWER-OFF: "), logStarting("POWER-OFF: ").contains("cable out, hold active"));
    }

    @Test public void unplugged_never_switches_the_car_off() {
        AwakeRules r = parkedLocked();
        run(0);
        in.plugNow = NO;
        in.plugged = NO;
        run(5_000);
        assertFalse(r.holding());
        assertEquals(0, car.count(PO));
        assertTrue(logStarting("not switched off: "), logStarting("not switched off: ").startsWith("not switched off: unplugging means someone is at the car; seen: gear P"));
        assertEquals("Letting the car switch off (up to about 35 min): unplugged; not switched off: unplugging means someone is at the car", line());
    }

    @Test public void the_cable_pulled_just_as_the_limit_ends_the_hold_no_power_off() {
        AwakeRules r = parkedLocked();
        cfg.capHours = 1;
        run(0);
        run(60 * MIN - 5_000);
        in.plugNow = NO;          // pulled; it counts as unplugged only after 10 s, but the limit comes first
        run(5_000);
        assertFalse(r.holding());
        assertTrue(car.logged("OFF: released (held 1 h, the limit)"));
        assertEquals(0, car.count(PO));
        assertEquals("the cable was just unplugged: someone is at the car", r.status().powerOffWhyNot);
    }

    @Test public void never_while_charging_or_when_charging_is_not_known() {
        assertEquals("the car is charging", whyNotAfterSwitchOff(() -> { in.charging = YES; run(5_000); }));
    }

    @Test public void not_when_charging_is_not_known() {
        assertEquals("can't tell whether the car is charging", whyNotAfterSwitchOff(() -> in.charging = UNKNOWN));
    }

    @Test public void not_out_of_P() {
        parkedLocked();
        run(5 * MIN);
        in.inPark = false;
        run(0);
        assertEquals(0, car.count(PO));
        assertEquals("the car is not in P", car.r.status().powerOffWhyNot);
    }

    @Test public void not_when_moving_or_the_speed_is_not_known() {
        assertEquals("the car is moving", whyNotAfterSwitchOff(() -> in.speed = 0.5f));
    }

    @Test public void not_when_the_speed_is_not_known() {
        assertEquals("the car's speed isn't known", whyNotAfterSwitchOff(() -> in.speed = Float.NaN));
    }

    @Test public void not_in_usage_mode_13_or_11_or_not_known() {
        assertEquals("the car is in usage mode 13, not 2", whyNotAfterSwitchOff(() -> { in.usage = 13; run(5_000); }));
    }

    @Test public void not_in_usage_mode_11() {
        assertEquals("the car is in usage mode 11, not 2", whyNotAfterSwitchOff(() -> { in.usage = 11; run(5_000); }));
    }

    @Test public void not_when_the_usage_mode_is_not_known() {
        assertEquals("the usage mode isn't known", whyNotAfterSwitchOff(() -> { in.usage = AwakeRules.UM_UNKNOWN; run(5_000); }));
    }

    @Test public void not_unlocked() {
        assertEquals("the car isn't locked", whyNotAfterSwitchOff(() -> in.lockSts = 1));
    }

    @Test public void not_with_only_the_boot_unlocked() {
        assertEquals("the car isn't locked", whyNotAfterSwitchOff(() -> in.lockSts = 2));
    }

    @Test public void not_when_the_lock_is_not_known() {
        assertEquals("can't tell whether the car is locked", whyNotAfterSwitchOff(() -> in.lockSts = CarWatch.LOCK_UNKNOWN));
    }

    @Test public void not_with_a_door_open() {
        assertEquals("a door is open (driver's door)", whyNotAfterSwitchOff(() -> { in.doors = NO; in.doorOpenWhat = "driver's door"; in.doorOpenedAt = car.wall; }));
    }

    @Test public void not_when_a_door_was_opened_since_the_hold_began() {
        assertEquals("a door was opened since the hold began", whyNotAfterSwitchOff(() -> in.doorOpenedAt = car.wall - MIN));
    }

    @Test public void a_door_opened_before_a_later_request_of_the_same_hold_still_counts() {
        // 0.8.6 counted from the last request: someone who got in 25 min into the hold would have been forgotten at the
        // next one, a few minutes later
        assertEquals("a door was opened since the hold began", whyNotAfterSwitchOff(() -> {
            run(20 * MIN);
            in.doorOpenedAt = car.wall;
            int n = car.count(RQ);
            run(10 * MIN);
            assertEquals("a request came after the door", n + 1, car.count(RQ));
            assertTrue(car.saved.lastRequestAt > in.doorOpenedAt);
        }));
    }

    @Test public void hours_and_many_requests_later_with_no_door_opened_the_car_is_switched_off() {
        AwakeRules r = parkedLocked();
        in.doorOpenedAt = car.wall - 30_000;     // the driver got out just before the hold
        cfg.capHours = 8;
        run(0);
        run(8 * 60 * MIN);
        assertFalse(r.holding());
        assertTrue(car.count(RQ) >= 16);
        assertEquals("not blocked by a door from before the hold", 1, car.count(PO));
    }

    @Test public void a_door_opened_in_an_earlier_hold_does_not_count_in_the_next() {
        parkedLocked();
        run(5 * MIN);
        in.doorOpenedAt = car.wall;
        run(5_000);
        cfg.on = false;
        run(MIN);
        assertEquals(0, car.count(PO));
        cfg.on = true;
        run(5 * MIN);
        cfg.on = false;
        run(0);
        assertEquals("the car was still in mode 2 from before: not asked in this hold", 0, car.count(PO));
        cfg.on = true;
        run(30 * MIN);                       // the car left mode 2 and was asked back
        cfg.on = false;
        run(0);
        assertEquals(1, car.count(PO));
    }

    @Test public void not_when_the_doors_are_not_known() {
        assertEquals("the doors aren't known", whyNotAfterSwitchOff(() -> in.doors = UNKNOWN));
    }

    @Test public void not_when_the_doors_were_not_watched_since_the_hold_began() {
        assertEquals("the doors were not watched since the hold began (Carkit or its link to the car restarted)",
                whyNotAfterSwitchOff(() -> { in.doorsWatchedFrom = car.wall - MIN; run(30 * MIN); }));
    }

    @Test public void not_when_the_vehicle_service_is_not_reachable() {
        assertEquals("the car's vehicle service isn't reachable", whyNotAfterSwitchOff(() -> in.connected = false));
    }

    @Test public void a_door_opened_before_the_hold_does_not_count() {
        parkedLocked();
        in.doorOpenedAt = car.wall - 30_000;     // the driver got out, closed the door, locked; then the hold began
        run(5 * MIN);
        cfg.on = false;
        run(0);
        assertEquals(1, car.count(PO));
        assertTrue(logStarting("POWER-OFF: "), logStarting("POWER-OFF: ").contains("a door last seen open 5 min ago"));
    }

    @Test public void not_when_carkit_did_not_ask_in_this_hold() {
        AwakeRules r = parkedLocked();
        car.linkUp = false;          // the request could not be handed over
        run(0);
        assertTrue(r.holding());
        car.linkUp = true;
        cfg.on = false;
        run(0);
        assertEquals(0, car.count(PO));
        assertEquals("Carkit did not ask for mode 2 in this hold", r.status().powerOffWhyNot);
    }

    @Test public void android_shutting_down_never_writes_the_power_off() {
        AwakeRules r = parkedLocked();
        run(0);
        car.writes.clear();
        r.releaseNow("Android is shutting the head unit down");
        run(MIN);
        assertEquals("[]", car.writes.toString());
    }

    @Test public void a_power_off_that_does_not_take_is_not_written_again() {
        AwakeRules r = parkedLocked();
        car.obeyPowerOff = false;
        run(5 * MIN);
        cfg.on = false;
        run(0);
        assertEquals(1, car.count(PO));
        run(MIN);
        assertTrue(line(), line().matches("Released at \\d\\d:\\d\\d: switched the car off \\(the switch was turned off\\)"));
        run(MIN + 5_000);
        assertTrue(car.logged("the power-off did not take: the car still reads usage mode 2 120 s after it"));
        assertEquals("Letting the car switch off (up to about 35 min): the switch was turned off; not switched off: the power-off did not take (usage mode still 2 2 min later)", line());
        run(20 * MIN);
        assertEquals(1, car.count(PO));
        assertEquals("the switch stays 0 while the car is still in mode 2", 0, car.count(HL, 3));
        run(5 * MIN);
        assertEquals("the car left mode 2 by itself: the switch back, no request, no second power-off", "[HL=0, RQ=2, PO=1, HL=3]", car.writes.toString());
    }

    @Test public void a_power_off_that_cannot_be_handed_over_is_logged() {
        AwakeRules r = parkedLocked();
        run(5 * MIN);
        car.linkUp = false;
        cfg.on = false;
        run(0);
        assertEquals(0, car.count(PO));
        assertTrue(car.logged("POWER-OFF NOT SENT"));
        assertEquals("the power-off could not be handed to the vehicle service", r.status().powerOffWhyNot);
        assertTrue(line(), line().startsWith("Letting the car switch off (up to about 35 min): the switch was turned off; not switched off: the power-off could not"));
    }

    @Test public void a_new_hold_after_a_power_off_starts_clean() {
        AwakeRules r = parkedLocked();
        run(5 * MIN);
        cfg.on = false;
        run(MIN);
        assertEquals(1, car.count(PO));
        cfg.on = true;                 // switched on again; the car is in mode 1 now
        run(0);
        assertTrue(r.holding());
        assertEquals(AwakeRules.S_HOLDING, r.status().state);
        assertEquals(0, r.status().powerOffAt);
    }

    @Test public void a_full_evening_with_the_power_off_writes_only_the_request_the_headlamp_and_one_power_off() {
        AwakeRules r = parkedLocked();
        cfg.capHours = 2;
        in.charging = YES;
        run(30 * MIN);
        in.charging = NO;
        run(90 * MIN);
        r.onNotify(1394, 1);
        run(60 * MIN);
        for (Write w : car.writes) assertTrue(w.toString(), (w.prop == RQ && w.value == 2) || w.prop == HL || (w.prop == PO && w.value == 1));
        assertEquals(1, car.count(PO));
        assertEquals(0, car.count(PC));
        assertFalse(r.holding());
        assertEquals("the headlamp switch back after the power-off", -1, car.saved.headlampOwed);
        assertEquals("HL=3", car.writes.get(car.writes.size() - 1).toString());
    }

    // ------------------------------------------------------------------ 0.8.6: the limit counts only the time held with charging stopped

    @Test public void the_limit_counts_only_the_time_held_with_charging_stopped() {
        AwakeRules r = home();
        cfg.capHours = 2;
        run(0);
        run(60 * MIN);                            // 1 h held, charging stopped
        in.charging = YES;
        run(60 * MIN);                            // 1 h of charging: not counted
        assertTrue(r.holding());
        assertTrue("the hour before the charge is saved: " + car.saved.stoppedMs, car.saved.stoppedMs >= 60 * MIN && car.saved.stoppedMs < 61 * MIN);
        in.charging = NO;
        run(0);
        assertEquals("the end shown is 1 h after charging stopped", car.wall + 60 * MIN, r.status().until, 6_000);
        run(55 * MIN);
        assertTrue("1 h 55 min held with charging stopped: still holding", r.holding());
        run(6 * MIN);
        assertFalse(r.holding());
        assertTrue(car.logged("OFF: released (held 2 h, the limit)"));
    }

    @Test public void the_stopped_time_survives_a_restart_of_carkit() {
        home();
        cfg.capHours = 2;
        run(0);
        run(90 * MIN);
        in.charging = YES;
        run(10 * MIN);
        AwakeRules.Saved s = copy(car.saved);
        assertTrue(s.stoppedMs >= 90 * MIN);
        car.el += 1_000;                           // Carkit restarts (same boot)
        AwakeRules r = start(s);
        r.onBattery(76.4f);
        r.onInt(HL, 0);
        in.charging = NO;
        run(25 * MIN);
        assertTrue(car.log.subList(Math.max(0, car.log.size() - 8), car.log.size()).toString(), r.holding());
        run(10 * MIN);
        assertFalse("90 min before + 30 min after = the 2 h limit", r.holding());
    }

    // ------------------------------------------------------------------ 0.8.6: the laptop's ADB window

    @Test public void the_laptops_window_holds_the_car_with_the_switch_off_and_releases_it_with_the_power_off_when_it_ends() {
        AwakeRules r = parkedLocked();
        cfg.on = false;
        cfg.adbWindowUntil = car.wall + 30 * MIN;
        run(0);
        assertTrue("plugged in, charging stopped: held for the window", r.holding());
        assertEquals("[HL=0, RQ=2]", car.writes.toString());
        assertEquals(cfg.adbWindowUntil, r.status().windowUntil);
        assertEquals("Holding for the laptop's ADB window until " + AwakeRules.when(cfg.adbWindowUntil, car.wall, TimeZone.getTimeZone("UTC")), line());
        String on = logStarting("ON: holding the car awake");
        assertTrue(on, on.contains("for the laptop's ADB window until "));
        run(25 * MIN);
        assertEquals(1, car.count(RQ));
        run(5 * MIN);                              // the window ends
        run(0);
        assertFalse(r.holding());
        assertEquals(1, car.count(PO, 1));
        assertTrue(car.logged("OFF: released (the laptop's ADB window ended)"));
        assertTrue(line(), line().matches("Released at \\d\\d:\\d\\d: switched the car off \\(the laptop's ADB window ended\\)"));
        run(10_000);
        assertEquals("the headlamp switch back after the mode drops", "HL=3", car.writes.get(car.writes.size() - 1).toString());
        run(60 * MIN);
        assertEquals("one more when the car left mode 2 at 29 min; nothing once the window is over and the switch is off", 2, car.count(RQ));
    }

    @Test public void the_laptops_window_does_not_hold_while_charging_but_holds_when_charging_stops() {
        AwakeRules r = parkedLocked();
        cfg.on = false;
        cfg.adbWindowUntil = car.wall + 60 * MIN;
        in.charging = YES;
        run(10 * MIN);
        assertEquals("[]", car.writes.toString());
        assertFalse(r.holding());
        assertEquals(AwakeRules.S_CHARGING, r.status().state);
        in.charging = NO;
        run(0);
        assertTrue(r.holding());
        assertEquals(1, car.count(RQ));
    }

    @Test public void the_laptops_window_needs_the_cable_in_also_on_always_at_home() {
        AwakeRules r = parkedLocked();
        cfg.on = false;
        cfg.mode = AwakeRules.ALWAYS;
        in.plugged = NO;
        in.plugNow = NO;
        cfg.adbWindowUntil = car.wall + 30 * MIN;
        run(MIN);
        assertFalse(r.holding());
        assertEquals("[]", car.writes.toString());
        assertTrue(line(), line().equals("Not holding: not plugged in"));
        assertTrue(car.logged("not holding: not plugged in"));
    }

    @Test public void the_laptops_window_keeps_the_battery_floor() {
        AwakeRules r = parkedLocked();
        cfg.on = false;
        cfg.adbWindowUntil = car.wall + 60 * MIN;
        run(0);
        assertTrue(r.holding());
        r.onBattery(49.5f);
        run(0);
        assertFalse(r.holding());
        assertTrue(car.logged("OFF: released (battery below 50"));
        assertEquals("switched off with the power-off", 1, car.count(PO, 1));
    }

    @Test public void the_laptops_window_holds_on_past_the_time_limit_then_the_limit_releases() {
        AwakeRules r = parkedLocked();
        cfg.capHours = 1;
        run(0);
        run(50 * MIN);
        cfg.adbWindowUntil = car.wall + 30 * MIN;  // the laptop opens a window 10 min before the limit
        run(20 * MIN);
        assertTrue("past the 1 h limit, the window still holds", r.holding());
        assertTrue(line(), line().startsWith("Holding for the laptop's ADB window until "));
        car.pass(10 * MIN);
        run(0);
        assertFalse("window over: the limit releases", r.holding());
        assertTrue(car.logged("OFF: released (held 1 h, the limit)"));
        assertEquals(1, car.count(PO, 1));
    }

    @Test public void a_hold_switched_off_during_the_window_goes_on_for_the_window() {
        AwakeRules r = parkedLocked();
        run(0);
        cfg.adbWindowUntil = car.wall + 30 * MIN;
        run(MIN);
        cfg.on = false;                            // switched off while the laptop's window is open
        run(0);
        assertTrue(r.holding());
        assertTrue(car.logged("holding for the laptop's ADB window until "));
        assertEquals(0, car.count(PO));
        car.pass(30 * MIN);
        run(0);
        assertFalse(r.holding());
        assertTrue(car.logged("OFF: released (the laptop's ADB window ended)"));
    }

    @Test public void unplugging_during_the_window_releases_without_the_power_off() {
        AwakeRules r = parkedLocked();
        cfg.on = false;
        cfg.adbWindowUntil = car.wall + 30 * MIN;
        run(0);
        assertTrue(r.holding());
        in.plugged = NO;
        in.plugNow = NO;
        run(0);
        assertFalse(r.holding());
        assertEquals(0, car.count(PO));
    }

    @Test public void no_window_and_switched_off_holds_nothing() {
        AwakeRules r = parkedLocked();
        cfg.on = false;
        cfg.adbWindowUntil = car.wall - 1;         // a window that has ended
        run(10 * MIN);
        assertFalse(r.holding());
        assertEquals("[]", car.writes.toString());
        assertEquals("Off", line());
    }
    // ------------------------------------------------------------------ in all of it

    @Test public void a_full_evening_writes_only_the_request_and_the_headlamp_switch() {
        AwakeRules r = home();
        in.charging = YES;
        run(30 * MIN);
        in.charging = NO;
        run(90 * MIN);
        r.onNotify(1394, 1);
        run(29 * MIN);
        for (Write w : car.writes) assertTrue(w.toString(), (w.prop == RQ && w.value == 2) || w.prop == HL);
        assertEquals("at the start and each time the car left mode 2 (119 min / 29)", 5, car.count(RQ));
        assertEquals(0, car.count(PC));
    }

    @Test public void when_formats() {
        TimeZone utc = TimeZone.getTimeZone("UTC");
        long now = 1_797_636_000_000L;           // 23:20
        assertEquals("23:20", AwakeRules.when(now, now, utc));
        assertEquals("tomorrow 00:00", AwakeRules.when(now + 40 * MIN, now, utc));
    }
}
