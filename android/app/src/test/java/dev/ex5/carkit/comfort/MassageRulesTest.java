package dev.ex5.carkit.comfort;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

/** 0.9.0, seat massage now and then: once per trip at most, every N trips, at most so many a day. */
public class MassageRulesTest {
    private static final String ON = "massageOn@1=1", OFF = "massageOn@1=0", ON4 = "massageOn@4=1", OFF4 = "massageOn@4=0";
    Bench b;

    @Before public void setUp() {
        b = new Bench().parked();
        b.massageConfig.driver.on = true;
        b.massageConfig.everyTrips = 1;
        b.massageConfig.perDay = 5;
    }

    private MassageRules.SeatStatus driver() { return b.massage.status(Ids.DRIVER); }

    /** One trip of some minutes; the car is off for more than a minute before it. */
    private void trip() {
        b.driveOff(Ids.GEAR_D);
        b.pass(120_000);
        b.newTrip();
    }

    @Test public void off_by_default_and_the_defaults() {
        MassageRules.Config d = new MassageRules.Config();
        assertFalse(d.any());
        assertEquals(3, d.everyTrips);
        assertEquals(1, d.perDay);
        assertTrue(d.stopInP);
        assertEquals("the car decides", 0, d.stopAfterMin);
        assertEquals("as set in the car", 0, d.driver.programme);
        assertEquals("low", 1, d.driver.strength);
        assertEquals(7, MassageRules.PROGRAMMES.length);
        b.massageConfig.driver.on = false;
        trip();
        assertEquals("[]", b.writes.toString());
    }

    @Test public void it_starts_in_D_with_the_belt_on_and_stops_in_P() {
        b.seat(1, Ids.OCCUPIED);
        b.belt(1, 0);
        b.usage(13);
        b.gear(Ids.GEAR_R);
        b.belt(1, 1);
        b.pass(20_000);
        assertEquals("not in R", "[]", b.writes.toString());
        b.gear(Ids.GEAR_D);
        b.pass(4_000);
        assertEquals("[" + ON + "]", b.writes.toString());
        b.pass(2_000);
        assertEquals("running", driver().run);
        assertEquals(1, driver().today);
        b.pass(600_000);
        b.gear(Ids.GEAR_P);
        assertEquals("[" + ON + ", " + OFF + "]", b.writes.toString());
        b.pass(3_000);
        assertEquals("", driver().run);
        assertTrue(b.driverSaved.last, b.driverSaved.last.endsWith("(in P)"));
    }

    @Test public void not_without_the_belt_and_the_belt_counts_only_in_mode_13() {
        b.gear(Ids.GEAR_D);                 // parked, the belt reads "buckled" with nobody there
        b.pass(60_000);
        assertEquals("[]", b.writes.toString());
        b.usage(13);
        b.pass(1_000);
        b.belt(1, 0);                       // it corrects itself within a second or two of mode 13
        b.pass(60_000);
        assertEquals("[]", b.writes.toString());
        b.belt(1, 1);
        b.pass(5_000);
        assertEquals("[" + ON + "]", b.writes.toString());
    }

    /** Custom Profiles switched it on seven times in one drive, at each shift from R back to D. */
    @Test public void shuffling_counts_as_one_trip() {
        b.driveOff(Ids.GEAR_D);
        b.pass(10_000);
        b.set(Ids.MASSAGE_ON, 1, 0);        // the driver switches it off
        for (int i = 0; i < 6; i++) {
            b.gear(Ids.GEAR_R);
            b.pass(6_000);
            b.gear(Ids.GEAR_D);
            b.pass(6_000);
        }
        b.gear(Ids.GEAR_P);
        b.pass(30_000);
        b.gear(Ids.GEAR_D);
        b.pass(30_000);
        assertEquals("once, and left off for that trip", "[" + ON + "]", b.writes.toString());
        assertTrue(b.driverSaved.last, b.driverSaved.last.startsWith("Switched off by you or by the car"));
    }

    @Test public void the_order_is_programme_strength_on_and_only_what_differs() {
        b.massageConfig.driver.programme = 4;
        b.massageConfig.driver.strength = 3;
        b.driveOff(Ids.GEAR_D);
        b.pass(5_000);
        assertEquals("[massageProgramme@1=4, massageStrength@1=3, " + ON + "]", b.writes.toString());
        b.newTrip();
        b.writes.clear();
        b.driveOff(Ids.GEAR_D);
        b.pass(5_000);
        assertEquals("they read so already", "[" + ON + "]", b.writes.toString());
    }

    @Test public void once_every_three_trips() {
        b.massageConfig.everyTrips = 3;
        StringBuilder pattern = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            int before = b.count(ON);
            trip();
            pattern.append(b.count(ON) > before ? "M" : ".");
        }
        assertEquals("M..M..M.", pattern.toString());
    }

    @Test public void what_the_page_says_comes_next() {
        b.massageConfig.everyTrips = 3;
        assertEquals("at the next trip", driver().next);
        b.driveOff(Ids.GEAR_D);
        assertEquals("in this trip, in D with the belt on", driver().next);
        b.pass(120_000);
        assertEquals("in 3 trips", driver().next);
        b.newTrip();
        assertEquals("still the third from now", "in 3 trips", driver().next);
        trip();
        assertEquals("in 2 trips", driver().next);
        trip();
        assertEquals("at the next trip", driver().next);
        trip();
        assertEquals(2, b.count(ON));
    }

    @Test public void at_most_so_many_a_day_and_the_day_begins_at_midnight() {
        b.massageConfig.perDay = 2;
        b.now = midnight() - 60 * 60_000;   // 23:00
        trip();
        trip();
        assertEquals(2, b.count(ON));
        assertEquals("tomorrow", driver().next);
        trip();
        assertEquals("the third trip of that evening", 2, b.count(ON));
        b.pass(midnight0 - b.now + 60_000); // 00:01
        assertEquals("at the next trip", driver().next);
        trip();
        assertEquals(3, b.count(ON));
        assertEquals(1, b.driverSaved.today);
    }

    private long midnight0;
    private long midnight() {
        java.util.Calendar c = java.util.Calendar.getInstance(Bench.TZ);
        c.setTimeInMillis(b.now + 24 * 3_600_000L);
        c.set(java.util.Calendar.HOUR_OF_DAY, 0); c.set(java.util.Calendar.MINUTE, 0); c.set(java.util.Calendar.SECOND, 0); c.set(java.util.Calendar.MILLISECOND, 0);
        return midnight0 = c.getTimeInMillis();
    }

    @Test public void both_limits_must_allow_it() {
        b.massageConfig.everyTrips = 3;
        b.massageConfig.perDay = 1;
        b.now = midnight() - 2 * 3_600_000L;
        trip();
        assertEquals("in 3 trips, tomorrow at the earliest", driver().next);
        trip();
        trip();
        assertEquals("the trips are over, the day is not", "tomorrow", driver().next);
        trip();
        assertEquals(1, b.count(ON));
        b.pass(midnight0 - b.now + 1_000);
        trip();
        assertEquals(2, b.count(ON));
        trip();
        assertEquals("a new day alone is not enough either", 2, b.count(ON));
    }

    @Test public void the_counters_survive_restarts() {
        b.massageConfig.everyTrips = 2;
        b.massageConfig.perDay = 1;
        trip();
        b.restart(20_000);
        assertEquals(1, driver().today);
        trip();
        b.restart(20_000);
        trip();
        assertEquals("one today is enough, also after two restarts", 1, b.count(ON));
    }

    @Test public void a_restart_in_the_middle_of_a_drive() {
        b.driveOff(Ids.GEAR_D);
        b.pass(60_000);
        assertEquals("running", driver().run);
        b.restart(20_000);
        b.pass(60_000);
        assertEquals("not started twice", "[" + ON + "]", b.writes.toString());
        assertEquals(1, driver().today);
        b.gear(Ids.GEAR_P);
        assertEquals("and Carkit still knows it is its own", "[" + ON + ", " + OFF + "]", b.writes.toString());
    }

    @Test public void it_counts_only_when_the_seat_really_runs() {
        b.massageConfig.everyTrips = 3;
        b.massageConfig.perDay = 1;
        b.obeys = false;
        b.driveOff(Ids.GEAR_D);
        b.pass(30_000);
        assertEquals("[" + ON + "]", b.writes.toString());
        assertEquals("The seat did not start: not counted", b.driverSaved.last);
        assertEquals(0, driver().today);
        b.obeys = true;
        b.newTrip();
        assertEquals("at the next trip", driver().next);
        b.driveOff(Ids.GEAR_D);
        b.pass(30_000);
        assertEquals(1, driver().today);
    }

    @Test public void already_on_by_another_app_is_left_alone_and_not_counted() {
        b.driveOff(Ids.GEAR_D);
        b.pass(1_000);
        b.set(Ids.MASSAGE_ON, 1, 1);        // Custom Profiles was quicker
        b.pass(30_000);
        b.gear(Ids.GEAR_P);
        b.pass(30_000);
        assertEquals("neither started nor stopped", "[]", b.writes.toString());
        assertEquals(0, driver().today);
    }

    @Test public void nothing_when_the_seat_cannot_be_read() {
        b.seat(1, Ids.OCCUPIED);
        b.gear(Ids.GEAR_D);
        b.usage(13);
        b.gone(Ids.MASSAGE_ON, 1);
        b.pass(70_000);
        assertEquals("[]", b.writes.toString());
        assertEquals("[]", b.refused.toString());
        assertEquals("Not started: the seat's massage can't be read", b.driverSaved.last);
    }

    @Test public void thirteen_lost_for_a_few_seconds_is_the_same_trip() {
        b.driveOff(Ids.GEAR_D);
        b.pass(60_000);
        b.usage(11);
        b.pass(5_000);
        b.usage(13);
        b.pass(60_000);
        assertEquals("[" + ON + "]", b.writes.toString());
        assertEquals("running", driver().run);
    }

    @Test public void stop_after_some_minutes_and_not_in_P_when_that_is_off() {
        b.massageConfig.stopInP = false;
        b.massageConfig.stopAfterMin = 10;
        b.driveOff(Ids.GEAR_D);
        b.pass(60_000);
        b.gear(Ids.GEAR_P);
        b.pass(60_000);
        assertEquals("[" + ON + "]", b.writes.toString());
        b.pass(9 * 60_000);
        assertEquals("[" + ON + ", " + OFF + "]", b.writes.toString());
        assertEquals("only the choices of the page", 0, MassageRules.stopAfter(7));
    }

    @Test public void the_car_switching_off_ends_it_without_a_write() {
        b.massageConfig.stopInP = false;
        b.driveOff(Ids.GEAR_D);
        b.pass(60_000);
        b.leaveCar();
        b.pass(60_000);
        assertEquals("[" + ON + "]", b.writes.toString());
        assertEquals("", driver().run);
    }

    // ------------------------------------------------------------------ the passenger

    /** The passenger's "occupied" flickers all the time; the belt decides. */
    @Test public void the_passenger_goes_by_the_belt() {
        b.massageConfig.passenger.on = true;
        b.passengerIn = true;
        b.driveOff(Ids.GEAR_D);
        for (int i = 0; i < 20; i++) { b.seat(4, i % 2 == 0 ? Ids.OCCUPIED : Ids.EMPTY); b.pass(700); }
        assertEquals("one for each seat, whatever the flicker", 1, b.count(ON4));
        assertEquals(1, b.count(ON));
        b.gear(Ids.GEAR_P);
        b.pass(3_000);
        assertEquals(1, b.count(OFF4));
        // an empty seat that flickers to "occupied"
        b.newTrip();
        b.passengerIn = false;
        b.driveOff(Ids.GEAR_D);
        for (int i = 0; i < 20; i++) { b.seat(4, i % 2 == 0 ? Ids.OCCUPIED : Ids.EMPTY); b.pass(700); }
        assertEquals("no belt, no massage", 1, b.count(ON4));
        assertEquals(2, b.count(ON));
    }

    @Test public void each_seat_counts_for_itself() {
        b.massageConfig.passenger.on = true;
        b.massageConfig.everyTrips = 2;
        trip();                             // alone
        b.passengerIn = true;
        trip();                             // with a passenger: theirs, not the driver's
        assertEquals("[" + ON + ", " + OFF + ", " + ON4 + ", " + OFF4 + "]", b.writes.toString());
    }

    // ------------------------------------------------------------------ "Start now"

    private String start(int seat) { return b.massage.startNow(seat, b.massageConfig, b.car.massage(b.link, b.trip.tripNumber(), b.now)); }

    @Test public void start_now_needs_the_car_on_and_somebody_in_the_seat() {
        assertEquals("nobody is in the seat", start(1));
        b.usage(1);
        assertEquals("the car is off", start(1));
        b.usage(2);
        b.seat(1, Ids.OCCUPIED);
        assertEquals("", driver().nowBlocked);
        assertEquals("", start(1));
        assertEquals("[" + ON + "]", b.writes.toString());
        b.pass(3_000);
        assertEquals("it is running", driver().nowBlocked);
        b.pass(60_000);
        assertEquals("started in P, it does not stop at once", "[" + ON + "]", b.writes.toString());
        b.usage(13);
        b.gear(Ids.GEAR_D);
        b.pass(60_000);
        assertEquals("nor start again", 1, b.count(ON));
        b.gear(Ids.GEAR_P);
        assertEquals("but at the next P it does", 1, b.count(OFF));
    }

    @Test public void start_now_counts_for_the_limits_and_ignores_them() {
        b.massageConfig.everyTrips = 3;
        b.massageConfig.perDay = 1;
        trip();
        b.seat(1, Ids.OCCUPIED);
        assertEquals("", start(1));
        b.pass(3_000);
        assertEquals(2, driver().today);
        assertEquals("[" + ON + ", " + OFF + ", " + ON + "]", b.writes.toString());
        b.massage.stopNow(1, b.massageConfig, b.car.massage(b.link, b.trip.tripNumber(), b.now));
        assertEquals(2, b.count(OFF));
    }

    @Test public void start_now_for_the_passenger_wants_the_seat_taken_most_of_the_time() {
        b.pass(20_000);
        assertEquals("nobody is in the seat", start(4));
        b.seat(4, Ids.OCCUPIED);
        b.pass(2_000);
        assertEquals("a flicker is nobody", "nobody is in the seat", start(4));
        b.pass(8_000);
        assertEquals("", start(4));
        b.lose();
        assertEquals("no connection to the car", b.massage.status(4).nowBlocked.isEmpty() ? "" : start(1));
    }

    @Test public void switching_the_seat_off_stops_what_carkit_started() {
        b.driveOff(Ids.GEAR_D);
        b.pass(10_000);
        b.massageConfig.driver.on = false;
        b.look();
        assertEquals("[" + ON + ", " + OFF + "]", b.writes.toString());
    }

    @Test public void switching_it_on_in_the_middle_of_a_drive_waits_for_the_next() {
        b.massageConfig.driver.on = false;
        b.driveOff(Ids.GEAR_D);
        b.pass(30_000);
        b.massageConfig.driver.on = true;
        b.pass(60_000);
        assertEquals("[]", b.writes.toString());
        b.newTrip();
        b.driveOff(Ids.GEAR_D);
        b.pass(5_000);
        assertEquals("[" + ON + "]", b.writes.toString());
    }

    // ---- 0.10.0: everything Custom Profiles can

    @Test public void when_the_car_wakes_up_with_somebody_in_the_seat() {
        b.massageConfig.driver.wake = true;
        b.massageConfig.driver.belt = false;
        b.seat(1, Ids.EMPTY);
        b.usage(1);
        b.pass(5_000);
        b.usage(2);
        b.pass(20_000);
        assertEquals("nobody there yet", "[]", b.writes.toString());
        b.seat(1, Ids.OCCUPIED);
        b.pass(6_000);
        assertEquals("[" + ON + "]", b.writes.toString());
        b.usage(13);
        b.belt(1, 1);
        b.gear(Ids.GEAR_D);
        b.pass(30_000);
        assertEquals("once per trip", "[" + ON + "]", b.writes.toString());
    }

    @Test public void nobody_sits_down_after_the_wake_up() {
        b.massageConfig.driver.wake = true;
        b.massageConfig.driver.belt = false;
        b.seat(1, Ids.EMPTY);
        b.usage(1);
        b.pass(5_000);
        b.usage(2);
        b.pass(MassageRules.WAKE_MS + 5_000);
        b.seat(1, Ids.OCCUPIED);
        b.pass(10_000);
        assertEquals("[]", b.writes.toString());
    }

    @Test public void neither_moment_chosen_only_by_hand() {
        b.massageConfig.driver.belt = false;
        trip();
        trip();
        assertEquals("[]", b.writes.toString());
    }

    @Test public void a_chosen_time_goes_on_after_the_cars_own_stop_but_not_after_a_stop_by_hand() {
        b.massageConfig.stopAfterMin = 30;
        b.driveOff(Ids.GEAR_D);
        b.pass(15 * 60_000);
        b.set(Ids.MASSAGE_ON, 1, 0);                     // the car stops it after its own time
        b.pass(5_000);
        assertEquals("[" + ON + ", " + ON + "]", b.writes.toString());
        assertEquals("running", driver().run);
        assertEquals("one massage, not two", 1, driver().today);
        b.pass(60_000);
        b.set(Ids.MASSAGE_ON, 1, 0);                     // stopped again soon: by hand
        b.pass(60_000);
        assertEquals("[" + ON + ", " + ON + "]", b.writes.toString());
        assertEquals("", driver().run);
    }

    @Test public void a_chosen_time_ends_the_massage() {
        b.massageConfig.stopAfterMin = 45;
        b.driveOff(Ids.GEAR_D);
        b.pass(46 * 60_000);
        assertEquals("[" + ON + ", " + OFF + "]", b.writes.toString());
    }

    @Test public void no_limit_a_day() {
        b.massageConfig.perDay = MassageRules.NO_DAY_LIMIT;
        for (int i = 0; i < 8; i++) trip();
        int n = 0;
        for (String w : b.writes) if (w.equals(ON)) n++;
        assertEquals(8, n);
    }

    @Test public void another_driver_has_his_own_counts() {
        b.massageConfig.everyTrips = 3;
        trip();
        assertEquals("in 2 trips", b.massage.next(b.massage.saved(Ids.DRIVER), b.massageConfig, b.trip.tripNumber(), true, b.now));
        b.massage.driver(new MassageRules.Saved(), new MassageRules.Saved());
        assertEquals("at the next trip", b.massage.next(b.massage.saved(Ids.DRIVER), b.massageConfig, b.trip.tripNumber(), true, b.now));
    }
}
