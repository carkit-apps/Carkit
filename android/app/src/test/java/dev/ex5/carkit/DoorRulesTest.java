package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import dev.ex5.carkit.door.DoorRules;

/**
 * 0.6.1, "Stop charging when a door opens": the rules, against a pretend car. 0.6.2: the doors from the EX5's own
 * signal, CAR_STATE 0x214174A3 (index 0 driver, 1 passenger, 2 rear left, 3 rear right, 4 bonnet, 5 boot; 1 open,
 * 2 closed, 0 unknown) and the boot's TRUNK_STATUS 0x214073BC (1 closed, 5 open, 9 half closed, 2..8 moving); DOOR_POS
 * only as a fallback once it has ever read above 0.
 */
public class DoorRulesTest {
    final List<String> log = new ArrayList<>();
    final List<String> stops = new ArrayList<>();
    float savedBase = Float.NaN;
    long now = 1_000_000;
    DoorRules.Config cfg;
    DoorRules r;
    /** The car's vector as it stands: all closed, mirrors unfolded (as in the captures). */
    int[] car = { 2, 2, 2, 2, 2, 2, 1, 1, 0, 0, 0, 0, 0, 0 };

    final DoorRules.Host host = new DoorRules.Host() {
        @Override public void log(String line) { log.add(line); }
        @Override public String stopCharging(String who) { stops.add(who); return "sent"; }
        @Override public void saveBase(float soc) { savedBase = soc; }
    };

    @Before public void setUp() {
        cfg = new DoorRules.Config();
        cfg.on = true;
        r = new DoorRules(host, cfg, Float.NaN);
        send();                  // the car's first value (the answer to "send all values"): all closed
        r.onTrunk(1);            // boot fully closed
    }

    boolean logged(String p) { for (String l : log) if (l.contains(p)) return true; return false; }
    void charging(float soc) { r.onCharge(true, true, soc, now); }
    void send() { r.onCarState(car.clone()); }
    void set(int index, int value) { car[index] = value; send(); }
    void open(int index) { set(index, 1); }
    void close(int index) { set(index, 2); }

    @Test public void off_by_default_and_driver_only() {
        DoorRules.Config d = new DoorRules.Config();
        assertTrue(!d.on);
        assertEquals(DoorRules.DOOR_DRIVER, d.doors);
        assertEquals(1f, d.minGainPct, 0f);
    }

    @Test public void driver_door_after_one_percent_stops() {
        charging(60f);
        assertEquals(60f, savedBase, 0f);
        charging(60.5f);
        open(0);
        assertEquals("only 0.5 % gained", 0, stops.size());
        assertTrue(logged("only 0.5 % gained"));
        close(0);
        charging(61f);
        open(0);
        assertEquals(1, stops.size());
        assertEquals("the driver's door opening", stops.get(0));
        assertTrue(logged("driver's door closed -> open (carState)"));
    }

    @Test public void right_after_plugging_in_does_not_stop() {
        charging(60f);
        open(0);
        assertEquals(0, stops.size());
    }

    @Test public void the_indexes_are_the_ex5s() {
        cfg.doors = 31;
        r.setConfig(cfg);
        charging(60f);
        charging(65f);
        String[] who = { "the driver's door opening", "the front passenger's door opening", "the rear left door opening",
                "the rear right door opening" };
        for (int i = 0; i < 4; i++) {
            open(i);
            assertEquals(who[i], stops.get(stops.size() - 1));
            close(i);
        }
        open(5);
        assertEquals("the boot opening", stops.get(stops.size() - 1));
        assertEquals(5, stops.size());
    }

    @Test public void the_bonnet_and_the_lights_are_not_doors() {
        cfg.doors = 31;
        r.setConfig(cfg);
        charging(60f);
        charging(65f);
        open(4);                 // bonnet
        set(12, 1);              // dipped beam
        set(6, 2);               // a mirror folds
        assertEquals(0, stops.size());
    }

    @Test public void other_doors_only_when_chosen() {
        charging(60f);
        charging(65f);
        open(1);
        open(2);
        assertEquals(0, stops.size());
        assertTrue(logged("front passenger's door opened: not one of the chosen doors"));
        cfg.doors = DoorRules.DOOR_DRIVER | DoorRules.DOOR_REAR_LEFT;
        r.setConfig(cfg);
        close(2);
        open(2);
        assertEquals(1, stops.size());
        assertEquals("the rear left door opening", stops.get(0));
    }

    @Test public void the_first_value_of_a_door_is_not_an_opening() {
        DoorRules fresh = new DoorRules(host, cfg, Float.NaN);
        fresh.onCharge(true, true, 60f, now);
        fresh.onCharge(true, true, 70f, now);
        fresh.onCarState(new int[] { 1, 2, 2, 2, 2, 2, 1, 1, 0, 0, 0, 0, 0, 0 });     // already open when the app starts
        assertEquals(0, stops.size());
        assertEquals(DoorRules.OPEN, fresh.state(DoorRules.DOOR_DRIVER));
    }

    @Test public void unknown_never_counts_as_open() {
        charging(60f);
        charging(70f);
        set(0, 0);               // the car says unknown
        assertEquals(DoorRules.UNKNOWN, r.state(DoorRules.DOOR_DRIVER));
        open(0);                 // unknown -> open is not closed -> open
        assertEquals(0, stops.size());
        close(0);
        set(0, 0);
        set(0, 2);
        open(0);
        assertEquals("closed, then open: stopped", 1, stops.size());
    }

    @Test public void a_value_the_car_marks_not_available_makes_the_doors_unknown() {
        charging(60f);
        charging(70f);
        r.onCarState(null);
        assertEquals(DoorRules.UNKNOWN, r.state(DoorRules.DOOR_DRIVER));
        open(0);
        assertEquals(0, stops.size());
    }

    @Test public void a_short_vector_leaves_the_missing_doors_unknown() {
        r.onCarState(new int[] { 2, 2 });
        assertEquals(DoorRules.CLOSED, r.state(DoorRules.DOOR_PASSENGER));
        assertEquals(DoorRules.UNKNOWN, r.state(DoorRules.DOOR_REAR_LEFT));
        assertEquals("the boot still from trunkStatus", DoorRules.CLOSED, r.state(DoorRules.DOOR_BOOT));
    }

    @Test public void a_door_open_when_charging_starts_counts_only_after_closing_and_opening_again() {
        open(0);                 // open before the plug-in
        charging(60f);
        charging(70f);
        set(1, 1);               // another door changes: the vector is sent again with the driver's door still open
        assertEquals(0, stops.size());
        close(0);
        assertEquals(0, stops.size());
        open(0);
        assertEquals(1, stops.size());
    }

    @Test public void the_same_value_again_is_not_an_opening() {
        charging(60f);
        charging(70f);
        open(0);
        assertEquals(1, stops.size());
        open(0);
        send();
        assertEquals(1, stops.size());
    }

    @Test public void the_boot_from_the_tailgate_status() {
        cfg.doors = DoorRules.DOOR_BOOT;
        r.setConfig(cfg);
        charging(60f);
        charging(70f);
        r.onTrunk(2);            // moving up
        assertEquals(1, stops.size());
        assertEquals("the boot opening", stops.get(0));
        r.onTrunk(5);            // fully open
        open(5);                 // the vector follows: the same opening, not a second one
        assertEquals(1, stops.size());
        r.onTrunk(6);            // moving down: still not closed
        r.onTrunk(1);
        assertEquals("the vector still says open", DoorRules.OPEN, r.state(DoorRules.DOOR_BOOT));
        close(5);
        assertEquals(DoorRules.CLOSED, r.state(DoorRules.DOOR_BOOT));
        r.onTrunk(9);            // half closed counts as not closed
        assertEquals(2, stops.size());
    }

    @Test public void the_boot_vector_first_then_the_tailgate_is_one_opening() {
        cfg.doors = DoorRules.DOOR_BOOT;
        r.setConfig(cfg);
        charging(60f);
        charging(70f);
        open(5);
        r.onTrunk(3);
        r.onTrunk(5);
        assertEquals(1, stops.size());
    }

    @Test public void the_tailgate_unknown_is_not_open() {
        cfg.doors = DoorRules.DOOR_BOOT;
        r.setConfig(cfg);
        charging(60f);
        charging(70f);
        r.onTrunk(0);
        r.onTrunk(-1);
        assertEquals(DoorRules.CLOSED, r.state(DoorRules.DOOR_BOOT));
        assertEquals(0, stops.size());
    }

    @Test public void the_boot_from_the_tailgate_alone() {
        DoorRules fresh = new DoorRules(host, cfg, Float.NaN);
        cfg.doors = DoorRules.DOOR_BOOT;
        fresh.onCharge(true, true, 60f, now);
        fresh.onCharge(true, true, 70f, now);
        fresh.onTrunk(1);
        fresh.onTrunk(5);
        assertEquals(1, stops.size());
    }

    @Test public void door_pos_is_ignored_while_it_reads_0() {
        charging(60f);
        charging(70f);
        for (int area : new int[] { 1, 4, 16, 64, 0x20000000 }) r.onDoorPos(area, 0);
        assertFalse(r.doorPosInUse());
        open(0);
        assertEquals("DOOR_POS 0 does not hold the door closed", DoorRules.OPEN, r.state(DoorRules.DOOR_DRIVER));
        assertEquals(1, stops.size());
    }

    @Test public void door_pos_as_a_fallback_once_it_reads_above_0() {
        DoorRules fresh = new DoorRules(host, cfg, Float.NaN);
        fresh.onCharge(true, true, 60f, now);
        fresh.onCharge(true, true, 70f, now);
        for (int area : new int[] { 1, 4, 16, 64 }) fresh.onDoorPos(area, 0);
        assertFalse(fresh.doorPosInUse());
        fresh.onDoorPos(4, 1);   // the passenger's door: DOOR_POS is fed after all
        assertTrue(fresh.doorPosInUse());
        assertTrue(logged("DOOR_POS (0x16400B00) reads above 0 for the first time"));
        assertEquals(DoorRules.CLOSED, fresh.state(DoorRules.DOOR_DRIVER));
        fresh.onDoorPos(1, 1);   // no carState on this car: DOOR_POS alone
        assertEquals(1, stops.size());
        assertEquals("the driver's door opening", stops.get(0));
    }

    @Test public void not_charging_or_not_plugged_does_nothing() {
        charging(60f);
        r.onCharge(true, false, 70f, now);
        open(0);
        assertEquals(0, stops.size());
        assertTrue(logged("not charging"));
    }

    @Test public void switched_off_does_nothing() {
        cfg.on = false;
        r.setConfig(cfg);
        charging(60f);
        charging(70f);
        open(0);
        assertEquals(0, stops.size());
    }

    @Test public void zero_percent_stops_at_once() {
        cfg.minGainPct = 0f;
        r.setConfig(cfg);
        charging(60f);
        open(0);
        assertEquals(1, stops.size());
    }

    @Test public void a_resume_starts_the_count_again() {
        charging(60f);
        charging(70f);
        r.onResume();
        assertEquals(70f, savedBase, 0f);
        charging(70.5f);
        open(0);
        assertEquals(0, stops.size());
        close(0);
        charging(71f);
        open(0);
        assertEquals(1, stops.size());
    }

    @Test public void unplugged_for_10_s_starts_a_new_count() {
        charging(60f);
        charging(70f);
        r.onCharge(false, false, 70f, now);
        now += 5_000;
        r.onCharge(false, false, 70f, now);
        assertEquals("a short glitch keeps the count", 60f, savedBase, 0f);
        now += 6_000;
        r.onCharge(false, false, 70f, now);
        assertTrue(Float.isNaN(savedBase));
        charging(70f);
        assertEquals(70f, savedBase, 0f);
    }

    @Test public void the_count_survives_a_restart_and_a_drive_while_off_resets_it() {
        DoorRules again = new DoorRules(host, cfg, 60f);
        again.onCarState(new int[] { 2, 2, 2, 2, 2, 2, 1, 1, 0, 0, 0, 0, 0, 0 });
        again.onCharge(true, true, 63f, now);
        again.onCarState(new int[] { 1, 2, 2, 2, 2, 2, 1, 1, 0, 0, 0, 0, 0, 0 });
        assertEquals("63 - 60 >= 1", 1, stops.size());
        DoorRules driven = new DoorRules(host, cfg, 80f);
        driven.onCharge(true, true, 50f, now);
        assertEquals(50f, savedBase, 0f);
    }

    @Test public void the_16_dec_capture_passenger_door_closing_is_not_an_opening() {
        // vhal-unlock3, 20:00:24.524: (2,1,2,2,2,2,1,1,0,0,0,0,1,0) -> (2,2,2,2,...)
        cfg.doors = 31;
        DoorRules fresh = new DoorRules(host, cfg, Float.NaN);
        fresh.onCharge(true, true, 60f, now);
        fresh.onCharge(true, true, 70f, now);
        fresh.onCarState(new int[] { 2, 1, 2, 2, 2, 2, 1, 1, 0, 0, 0, 0, 1, 0 });
        fresh.onCarState(new int[] { 2, 2, 2, 2, 2, 2, 1, 1, 0, 0, 0, 0, 1, 0 });
        assertEquals(0, stops.size());
        assertEquals("driver's door closed, front passenger's door closed, rear left door closed, rear right door closed, boot closed", fresh.doorsText());
        assertTrue(Arrays.toString(log.toArray()), logged("front passenger's door open -> closed (carState)"));
    }
}
