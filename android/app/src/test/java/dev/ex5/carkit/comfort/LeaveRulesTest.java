package dev.ex5.carkit.comfort;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Ignore;
import org.junit.Test;

import dev.ex5.carkit.vhal.Vhal;

/** 0.9.0, "Switch the climate off when you have left the car": a safety net for a car that stays on after it is locked. */
@Ignore("[LEAVE] not in use since 0.9.1: Comfort may no longer write the climate power (ComfortWrites)")
public class LeaveRulesTest {
    private static final String OFF = "[climatePower@5=0]";
    Bench b;

    @Before public void setUp() {
        b = new Bench().parked();
        b.leaveConfig.on = true;
        b.climate(1);
    }

    private String line() { return LeaveRules.line(b.leave.status(), b.now, Bench.TZ).replace('\u202F', ' '); }

    @Test public void off_by_default() {
        assertFalse(new LeaveRules.Config().on);
        b.leaveConfig.on = false;
        b.lock(3, 9);
        b.pass(300_000);
        assertEquals("[]", b.writes.toString());
    }

    @Test public void a_car_that_stays_on_after_it_is_locked() {
        assertEquals("Ready: looks when you lock the car", line());
        b.lock(3, 9);
        b.pass(20_000);
        assertEquals("Locked with the climate on · off in 10 s", line());
        assertEquals("[]", b.writes.toString());
        b.pass(11_000);
        assertEquals(OFF, b.writes.toString());
        b.pass(10_000);
        assertEquals(1, b.leaveSaved.times);
        assertTrue(line(), line().endsWith("switched off"));
        b.climate(1);                       // whatever comes on after that is somebody's wish
        b.pass(300_000);
        assertEquals("once per lock", OFF, b.writes.toString());
    }

    /** The normal case: mode 1 as it is locked, and the climate goes with it. */
    @Test public void the_car_does_it_itself() {
        b.lock(3, 1);
        b.usage(1);
        b.pass(60_000);
        b.climateLast = 1;
        b.usage(2);                         // the car wakes locked and brings the climate back (a start from the phone)
        b.pass(300_000);
        assertEquals("[]", b.writes.toString());
        assertTrue(b.logged("the car switched its climate off itself"));
    }

    @Test public void started_from_the_phone_after_locking_is_left_alone() {
        b.climate(0);
        b.lock(3, 9);
        b.pass(120_000);
        b.climate(1);
        b.pass(300_000);
        assertEquals("[]", b.writes.toString());
    }

    @Test public void locked_already_when_carkit_starts_is_not_a_lock_seen() {
        b.lock(3, 9);
        b.restart(5_000);
        b.pass(300_000);
        assertEquals("[]", b.writes.toString());
    }

    @Test public void which_locks_count() {
        for (int trig : new int[] { 1, 2, 7, 9 }) {
            Bench c = fresh();
            c.lock(3, trig);
            c.pass(35_000);
            assertEquals("LockTrig " + trig, OFF, c.writes.toString());
        }
        for (int trig : new int[] { 0, 3, 4, 5, 6, 8, 10, 11 }) {
            Bench c = fresh();
            c.lock(3, trig);
            c.pass(120_000);
            assertEquals("LockTrig " + trig, "[]", c.writes.toString());
        }
    }

    /** Locked by speed on the way (3, 4), unlocked by the door, locked by walking away. */
    @Test public void the_locks_of_a_drive() {
        b.driveOff(Ids.GEAR_D);
        b.lock(3, 4);
        b.pass(120_000);
        assertEquals("[]", b.writes.toString());
        b.gear(Ids.GEAR_P);
        b.lock(1, 11);
        b.usage(2);
        b.doors(1, 2, 2, 2, 2, 2);
        b.seat(1, Ids.EMPTY);
        b.pass(5_000);
        b.doorsClosed();
        b.lock(3, 9);
        b.pass(35_000);
        assertEquals(OFF, b.writes.toString());
    }

    private Bench fresh() {
        Bench c = new Bench().parked();
        c.leaveConfig.on = true;
        c.climate(1);
        return c;
    }

    private void never(String why, java.util.function.Consumer<Bench> change) {
        Bench c = fresh();
        change.accept(c);
        c.lock(3, 9);
        c.pass(180_000);
        assertEquals(why, "[]", c.writes.toString());
        // and when it happens halfway through the 30 s
        c = fresh();
        c.lock(3, 9);
        c.pass(20_000);
        change.accept(c);
        c.pass(180_000);
        assertEquals(why + ", halfway", "[]", c.writes.toString());
    }

    @Test public void never_while_one_of_these_holds() {
        never("Parking Comfort or Camping", c -> c.set(Ids.PARKING_COMFORT, 0, 1));
        never("nap mode", c -> c.set(Ids.NAP_MODE, 0, 1));
        never("keep-awake holds the car", c -> { c.keepAwake = true; c.look(); });
        never("somebody in the driver's seat", c -> c.seat(1, Ids.OCCUPIED));
        never("a door open", c -> c.doors(2, 2, 1, 2, 2, 2));
        never("the boot open", c -> c.set(Vhal.TRUNK_STATUS, 0, 2));
        never("not in P", c -> c.gear(Ids.GEAR_N));
        never("ready to drive", c -> c.usage(13));
    }

    @Test public void never_when_one_of_these_cannot_be_read() {
        never("the gear", c -> c.gone(Vhal.CURRENT_GEAR, 0));
        never("the driver's seat", c -> c.gone(Ids.SEAT_OCCUPIED, 1));
        never("the passenger's seat", c -> c.gone(Ids.SEAT_OCCUPIED, 4));
        never("the doors", c -> c.doors(0, 2, 2, 2, 2, 2));
        never("the climate", c -> c.gone(Ids.CLIMATE_POWER, 5));
        never("Parking Comfort", c -> c.gone(Ids.PARKING_COMFORT, 0));
        never("nap mode", c -> c.gone(Ids.NAP_MODE, 0));
        never("the usage mode", c -> { c.mcu = false; c.gone(Ids.USAGE_MODE, 0); c.car.onMcuUsage(ComfortCar.UNKNOWN); c.look(); });
        never("the link", Bench::lose);
    }

    @Test public void every_reason_is_said() {
        b.lock(3, 9);
        b.set(Ids.PARKING_COMFORT, 0, 1);
        assertEquals("Locked with the climate on · left on: Parking Comfort or Camping is on", line());
        b.gone(Ids.PARKING_COMFORT, 0);
        assertEquals("Locked with the climate on · left on: can't tell if Parking Comfort is on", line());
        b.set(Ids.PARKING_COMFORT, 0, 0);
        b.doors(2, 2, 2, 2, 2, 1);
        assertEquals("Locked with the climate on · left on: open: boot", line());
        b.doorsClosed();
        b.keepAwake = true;
        b.look();
        assertEquals("Locked with the climate on · left on: \"Keep the car awake at home\" looks after the climate now", line());
    }

    @Test public void keep_awake_has_the_climate_from_its_first_request_in_a_hold() {
        assertFalse("not holding", LeaveRules.keepAwakeHasIt(false, 0, 0));
        assertFalse("not holding, asked in an earlier hold", LeaveRules.keepAwakeHasIt(false, 5_000, 9_000));
        assertFalse("holding, the car still on by itself: not asked yet", LeaveRules.keepAwakeHasIt(true, 5_000, 0));
        assertFalse("holding, asked in the hold before", LeaveRules.keepAwakeHasIt(true, 5_000, 4_000));
        assertTrue("asked as the hold began", LeaveRules.keepAwakeHasIt(true, 5_000, 5_000));
        assertTrue("asked in this hold", LeaveRules.keepAwakeHasIt(true, 5_000, 9_000));
    }

    @Test public void thirty_seconds_in_a_row() {
        b.lock(3, 9);
        b.pass(25_000);
        b.seat(1, Ids.OCCUPIED);
        b.pass(2_000);
        b.seat(1, Ids.EMPTY);
        b.pass(25_000);
        assertEquals("[]", b.writes.toString());
        b.pass(7_000);
        assertEquals(OFF, b.writes.toString());
    }

    @Test public void unlocked_again_ends_it() {
        b.lock(3, 9);
        b.pass(10_000);
        b.lock(1, 9);
        b.pass(120_000);
        assertEquals("[]", b.writes.toString());
        b.lock(3, 9);
        b.pass(35_000);
        assertEquals("a new lock is a new look", OFF, b.writes.toString());
    }

    /** The passenger's "occupied" flickers, with somebody there and (now and then) without. */
    @Test public void the_passenger_flickers() {
        b.lock(3, 9);
        for (int i = 0; i < 20; i++) {      // occupied for 3 of every 4 seconds: somebody is there
            b.seat(4, Ids.OCCUPIED);
            b.pass(3_000);
            b.seat(4, Ids.EMPTY);
            b.pass(1_000);
        }
        b.pass(120_000);
        assertEquals("[]", b.writes.toString());
        assertEquals("Left on: somebody may be in the passenger's seat", b.leaveSaved.last);
        Bench c = fresh();
        c.lock(3, 9);
        for (int i = 0; i < 4; i++) {       // a blip now and then: nobody
            c.seat(4, Ids.OCCUPIED);
            c.pass(1_000);
            c.seat(4, Ids.EMPTY);
            c.pass(9_000);
        }
        assertEquals(OFF, c.writes.toString());
    }

    @Test public void a_car_that_does_not_take_it_is_not_asked_again() {
        b.obeys = false;
        b.lock(3, 2);
        b.pass(300_000);
        assertEquals(OFF, b.writes.toString());
        assertEquals("The car did not take it: the climate is still on", b.leaveSaved.last);
        assertFalse(b.leave.needsTicks());
    }
}
