package dev.ex5.carkit.awake;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * 0.8.7: no climate in a car that Carkit holds in usage mode 2, locked and empty (ClimateHold, driven by AwakeRules as in
 * the app). The pretend car does what the EX5 did: in mode 2 it brings the last state of its climate back,
 * modes 0 and 1 stop it, and one write of 0 (area 5) switches it off.
 */
public class ClimateHoldTest {
    static final int CP = ClimateHold.POWER, RQ = AwakeRules.REQUEST, PO = AwakeRules.POWER_OFF, HL = AwakeRules.HEADLAMP;
    static final int YES = AwakeRules.YES, NO = AwakeRules.NO, UNKNOWN = AwakeRules.UNKNOWN;
    static final long MIN = 60_000L;

    final AwakeRules.Config cfg = new AwakeRules.Config();
    final AwakeRules.Inputs in = new AwakeRules.Inputs();
    final List<String> writes = new ArrayList<>(), log = new ArrayList<>();
    AwakeRules.Saved saved = new AwakeRules.Saved();
    AwakeRules r;
    long wall = 1_797_942_444_000L, el = 9_000_000;

    // the pretend car
    int left = 1;                       // the climate as the driver left it: what mode 2 brings back
    int power = UNKNOWN;                // as the car sends it (not available in modes 0 and 1)
    int seat = 1, nap = 0, comfort = 0;
    int asks;
    boolean sends = true;               // the car sends changes of the climate by itself
    boolean linkUp = true, takes = true;
    long bringAt;                       // the climate comes back at
    static final long BRINGS_AFTER = 1_500;

    final AwakeRules.Host host = new AwakeRules.Host() {
        @Override public long now() { return wall; }
        @Override public long elapsed() { return el; }
        @Override public int bootCount() { return 3; }
        @Override public boolean write(int prop, int value) {
            if (!linkUp) return false;
            if (prop == CP) assertTrue("only in modes 2, 11 and 13", in.usage == 2 || in.usage == 11 || in.usage == 13);
            writes.add((prop == CP ? "climate" : prop == RQ ? "request" : prop == PO ? "off" : prop == HL ? "lights" : Integer.toHexString(prop)) + "=" + value);
            if (prop == RQ) mode(2);
            else if (prop == HL) r.onInt(prop, value);
            else if (prop == CP && takes) { left = value; send(value); }
            return true;
        }
        @Override public void askAll() { asks++; r.onClimate(CP, power); r.onClimate(ClimateHold.SEAT, seat); r.onClimate(ClimateHold.NAP, nap); r.onClimate(ClimateHold.COMFORT, comfort); }
        @Override public int camping() { return NO; }
        @Override public String campingWhy() { return ""; }
        @Override public void log(String line) { log.add(line); }
        @Override public void save(AwakeRules.Saved s) { saved = AwakeRulesTest.copy(s); }
    };

    void send(int v) { if (power == v) return; power = v; if (sends) r.onClimate(CP, v); }

    /** The car goes to a usage mode, with what that does to its climate. */
    void mode(int um) {
        boolean was = in.usage >= 2, is = um >= 2;
        in.usage = um;
        if (is && !was) bringAt = wall + BRINGS_AFTER;
        if (!is) { bringAt = 0; send(UNKNOWN); }
    }

    void run(long ms) {
        for (long t = 0; t < ms; t += 1_000) {
            wall += 1_000;
            el += 1_000;
            if (bringAt != 0 && wall >= bringAt) { bringAt = 0; send(left); }
            r.evaluate(cfg, in);
        }
    }

    List<String> climate() { List<String> l = new ArrayList<>(); for (String w : writes) if (w.startsWith("climate")) l.add(w); return l; }
    boolean logged(String part) { for (String l : log) if (l.contains(part)) return true; return false; }

    /** Plugged in at home, locked and empty, mode 1, everything readable; the hold has just asked for mode 2. */
    void held() {
        r = new AwakeRules(host, null);
        cfg.on = true;
        in.connected = in.gearKnown = in.inPark = true;
        in.home = in.plugged = in.plugNow = YES;
        in.charging = NO;
        in.speed = 0f;
        in.lockSts = CarWatch.LOCKED;
        in.doors = YES;
        in.doorsWatchedFrom = wall - 60 * MIN;
        in.usage = 1;
        r.onBattery(80);
        r.onInt(HL, 0);
        r.onClimate(ClimateHold.SEAT, seat);
        r.onClimate(ClimateHold.NAP, nap);
        r.onClimate(ClimateHold.COMFORT, comfort);
        r.evaluate(cfg, in);
        assertEquals("[request=2]", writes.toString());
    }

    @Test public void the_climate_the_car_brings_back_is_switched_off_once() {
        held();
        run(2_000);
        assertEquals("a moment for the car first", "[]", climate().toString());
        run(3_000);
        assertEquals("[climate=0]", climate().toString());
        assertTrue(saved.climateOwed);
        assertTrue(logged("climate is on in the locked, empty car: switched off"));
        assertTrue(logged("climate is off: the car took it"));
        run(20 * MIN);
        assertEquals("[climate=0]", climate().toString());
        assertEquals(0, asks);
    }

    /** 0.12.3: within the minute in which a climate that comes on would count as the car's own. */
    @Test public void switched_on_through_home_assistant_it_stays_on() {
        left = 0;
        held();
        run(10_000);
        r.climateAsked();
        left = 1;
        send(1);
        run(5 * MIN);
        assertEquals("[]", climate().toString());
        assertFalse(saved.climateOwed);
    }

    @Test public void at_every_later_entry_too_and_the_note_stays() {
        held();
        run(10_000);
        left = 1;                            // a car that remembers something else than what was written
        mode(1);
        run(10_000);
        assertEquals("[request=2, climate=0, request=2, climate=0]", writes.toString());
        assertTrue(saved.climateOwed);
        mode(1);                             // and one that remembers the 0
        run(MIN);
        assertEquals("[request=2, climate=0, request=2, climate=0, request=2]", writes.toString());
        assertTrue("still owed", saved.climateOwed);
        assertFalse(logged("dropped"));
    }

    @Test public void a_climate_that_was_off_is_never_switched_on() {
        left = 0;
        held();
        run(MIN);
        assertTrue(logged("climate is off in the held car: nothing to do"));
        in.lockSts = 1; in.doors = NO; seat = 2; r.onClimate(ClimateHold.SEAT, 2);
        run(MIN);
        mode(13);
        run(MIN);
        assertEquals("[]", climate().toString());
    }

    @Test public void given_back_once_when_unlocked_with_a_door_open() {
        held();
        run(10 * MIN);
        in.lockSts = 1;
        run(MIN);
        assertEquals("unlocked alone is nobody yet", "[climate=0]", climate().toString());
        in.doors = NO; in.doorOpenWhat = "driver's door";
        run(5_000);
        assertEquals("[climate=0, climate=1]", climate().toString());
        assertTrue(logged("climate switched on again once: somebody is back (unlocked, a door is open (driver's door))"));
        assertTrue(logged("climate is on again: the car took it"));
        assertFalse(saved.climateOwed);
        r.onClimate(CP, 0);                  // the driver switches it off
        run(30 * MIN);
        assertEquals("never twice", "[climate=0, climate=1]", climate().toString());
    }

    @Test public void given_back_when_the_seat_is_taken_or_the_car_is_ready_to_drive() {
        held();
        run(MIN);
        seat = 2; r.onClimate(ClimateHold.SEAT, 2);
        run(5_000);
        assertEquals("still locked: not somebody who came back", "[climate=0]", climate().toString());
        in.lockSts = 1;
        run(2_000);
        assertEquals("[climate=0, climate=1]", climate().toString());
    }

    @Test public void given_back_in_mode_13() {
        held();
        run(MIN);
        mode(13);
        run(2_000);
        assertEquals("[climate=0, climate=1]", climate().toString());
        assertTrue(logged("the car is ready to drive"));
    }

    @Test public void given_back_the_next_morning_after_the_head_unit_was_off() {
        held();
        run(MIN);
        in.plugged = in.plugNow = NO;        // unplugged: no power-off by Carkit
        run(10_000);
        mode(1);
        run(5 * MIN);
        AwakeRules.Saved s = AwakeRulesTest.copy(saved);
        assertTrue(s.climateOwed);
        r = new AwakeRules(host, s);
        assertTrue(logged("climate: Carkit switched it off during a hold; it is switched on again once"));
        r.onClimate(ClimateHold.SEAT, 1);
        in.lockSts = 1; in.doors = NO;
        mode(2);                             // the driver opens the door: the car brings back the 0 that was written
        run(5_000);
        assertEquals("[climate=0, climate=1]", climate().toString());
        assertFalse(saved.climateOwed);
    }

    @Test public void right_before_the_power_off_the_climate_first() {
        held();
        run(5 * MIN);
        cfg.on = false;
        run(1_000);
        assertEquals("[request=2, climate=0, climate=1, off=1]", writes.toString());
        assertFalse(saved.climateOwed);
        assertTrue(logged("climate switched on again once: right before the power-off"));
    }

    /** on the emulator: the power-off 43 s after an entry in which the climate read 0; the 1 was taken for the car's. */
    @Test public void before_a_power_off_soon_after_an_entry_the_climate_stays_on() {
        held();
        run(10_000);
        mode(1);
        run(43_000);                         // asked back into mode 2; the car kept the 0
        assertEquals("[request=2, climate=0, request=2]", writes.toString());
        cfg.on = false;
        run(MIN);
        assertEquals("[request=2, climate=0, request=2, climate=1, off=1]", writes.toString());
        assertFalse(saved.climateOwed);
        assertEquals(1, left);
    }

    @Test public void given_back_soon_after_an_entry_and_locked_again_it_stays_on() {
        held();
        run(10_000);
        mode(1);
        run(15_000);
        in.lockSts = 1; in.doors = NO;
        run(3_000);
        in.lockSts = CarWatch.LOCKED; in.doors = YES;    // locked again; the car still in mode 2
        run(MIN);
        assertEquals("[request=2, climate=0, request=2, climate=1]", writes.toString());
    }

    @Test public void before_the_power_off_can_be_left_out_and_the_note_stays() {
        cfg.climateNotBeforePowerOff = true;
        held();
        run(5 * MIN);
        cfg.on = false;
        run(1_000);
        assertEquals("[request=2, climate=0, off=1]", writes.toString());
        assertTrue(saved.climateOwed);
    }

    @Test public void before_the_power_off_nothing_when_it_was_off() {
        left = 0;
        held();
        run(5 * MIN);
        cfg.on = false;
        run(1_000);
        assertEquals("[request=2, off=1]", writes.toString());
    }

    @Test public void a_power_off_that_did_not_take_leaves_no_climate_running() {
        held();
        run(5 * MIN);
        cfg.on = false;
        run(AwakeRules.POWER_OFF_CHECK_MS + 10_000);
        assertEquals("[request=2, climate=0, climate=1, off=1, climate=0]", writes.toString());
        assertTrue(saved.climateOwed);
    }

    @Test public void switched_on_by_somebody_meanwhile_the_note_is_dropped() {
        held();
        run(5 * MIN);
        send(1);                             // the phone app, say
        run(5 * MIN);
        assertFalse(saved.climateOwed);
        assertTrue(logged("the note \"was on\" is dropped: the climate was switched on by somebody"));
        assertEquals("and it is left on", "[climate=0]", climate().toString());
        send(0);
        in.lockSts = 1; in.doors = NO;
        run(MIN);
        assertEquals("[climate=0]", climate().toString());
    }

    @Test public void a_climate_switched_on_later_in_the_hold_is_left_alone() {
        left = 0;
        held();
        run(5 * MIN);
        send(1);
        run(5 * MIN);
        assertEquals("[]", climate().toString());
    }

    // ------------------------------------------------------------------ never while somebody is there, or not known

    void notOff(String why) {
        run(2 * MIN);
        assertEquals("[]", climate().toString());
        assertFalse(saved.climateOwed);
        assertTrue(log.toString(), logged("climate is on in the held car, not switched off: " + why));
    }

    @Test public void not_unlocked() { held(); in.lockSts = 1; notOff("the car isn't locked"); }
    @Test public void not_with_the_lock_not_known() { held(); in.lockSts = CarWatch.LOCK_UNKNOWN; notOff("can't tell whether the car is locked"); }
    @Test public void not_with_a_door_open() { held(); in.doors = NO; in.doorOpenWhat = "boot"; notOff("a door is open (boot)"); }
    @Test public void not_with_the_doors_not_known() { held(); in.doors = UNKNOWN; notOff("the doors aren't known"); }
    @Test public void not_with_the_driver_in_the_seat() { seat = 2; held(); notOff("somebody is in the driver's seat"); }
    @Test public void not_with_the_seat_not_known() { seat = UNKNOWN; held(); notOff("can't tell whether somebody is in the driver's seat"); assertEquals("asked once", 1, asks); }
    @Test public void not_with_a_seat_value_never_seen() { seat = 0; held(); notOff("can't tell whether somebody is in the driver's seat"); }
    @Test public void not_in_parking_comfort_or_camping() { comfort = 1; held(); notOff("Parking Comfort or Camping is on"); }
    @Test public void not_with_parking_comfort_not_known() { comfort = UNKNOWN; held(); notOff("can't tell whether Parking Comfort or Camping is on"); }
    @Test public void not_in_the_nap_mode() { nap = 1; held(); notOff("the nap mode is on"); }
    @Test public void not_with_the_nap_mode_not_known() { nap = UNKNOWN; held(); notOff("can't tell whether the nap mode is on"); }

    @Test public void the_driver_gets_out_within_the_minute_then_it_is_switched_off() {
        held();
        in.doors = NO;
        run(20_000);
        assertEquals("[]", climate().toString());
        in.doors = YES;
        run(2_000);
        assertEquals("[climate=0]", climate().toString());
    }

    @Test public void a_climate_the_car_does_not_send_is_asked_for_once() {
        sends = false;
        held();
        run(6_000);
        assertEquals(0, asks);
        run(10_000);
        assertEquals(1, asks);
        assertEquals("[climate=0]", climate().toString());
    }

    @Test public void a_climate_that_cannot_be_read_is_left_as_it_is() {
        held();
        bringAt = 0;                         // nothing comes
        run(5 * MIN);
        assertEquals(1, asks);
        assertEquals("[]", climate().toString());
        assertTrue(logged("climate can't be read: left as it is"));
    }

    @Test public void a_write_the_car_does_not_take_is_said_and_not_repeated() {
        takes = false;
        held();
        run(5 * MIN);
        assertEquals("[climate=0]", climate().toString());
        assertTrue(logged("the car did not take the write (climate power still reads 1 10 s later)"));
        assertFalse("nothing to give back", saved.climateOwed);
    }

    @Test public void a_write_that_cannot_be_handed_over_notes_nothing() {
        held();
        run(2_000);
        linkUp = false;
        run(5_000);
        assertEquals("[]", climate().toString());
        assertFalse(saved.climateOwed);
        assertTrue(logged("could not be switched off: no link"));
    }

    @Test public void the_reading_that_comes_before_the_usage_mode_is_the_cars_own() {
        held();
        run(MIN);
        assertTrue(saved.climateOwed);
        in.usage = 1;                        // the car dropped to mode 1 and was asked back
        r.onClimate(CP, UNKNOWN);
        wall += 1000; el += 1000;
        r.evaluate(cfg, in);
        r.onClimate(CP, 1);                  // the climate's reading is faster than the log with the usage mode
        assertTrue(saved.climateOwed);
        assertFalse(logged("dropped"));
        run(10_000);
        assertEquals("[climate=0, climate=0]", climate().toString());
        assertTrue(saved.climateOwed);
    }

    @Test public void a_car_in_mode_2_by_itself_keeps_its_climate() {
        r = null;
        cfg.on = true;
        r = new AwakeRules(host, null);
        in.connected = in.gearKnown = in.inPark = true;
        in.home = in.plugged = in.plugNow = YES;
        in.charging = NO;
        in.speed = 0f;
        in.lockSts = CarWatch.LOCKED;
        in.doors = YES;
        in.usage = 2;
        power = 1;
        r.onBattery(80);
        r.onInt(HL, 0);
        host.askAll();
        run(10 * MIN);
        assertTrue(r.holding());
        assertEquals("Carkit did not bring it there", "[]", climate().toString());
    }
}
