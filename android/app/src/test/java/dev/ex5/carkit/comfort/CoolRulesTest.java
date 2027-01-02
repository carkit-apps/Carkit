package dev.ex5.carkit.comfort;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

/** 0.9.0, "Rapid cooling when driving off", against a pretend car (Bench). */
public class CoolRulesTest {
    private static final String ON = "rapidCooling=1", OFF = "rapidCooling=0";
    Bench b;

    @Before public void setUp() {
        b = new Bench().parked();
        b.coolConfig.on = true;
        b.coolConfig.recirculate = false;       // (its own tests are at the end)
    }

    private String line() { return CoolRules.line(b.cool.status(), b.now, Bench.TZ).replace('\u202F', ' '); }

    @Test public void off_by_default_and_the_defaults() {
        CoolRules.Config d = new CoolRules.Config();
        assertFalse(d.on);
        assertEquals(35, d.startC);
        assertEquals(26, d.stopC);
        assertEquals(10, d.maxMin);
        assertTrue("0.12.0", d.recirculate);
        assertTrue("the start is always above the stop", CoolRules.START_MIN > CoolRules.STOP_MAX);
        b.coolConfig.on = false;
        b.cabin(50f);
        b.driveOff(Ids.GEAR_D);
        b.pass(300_000);
        assertEquals("[]", b.writes.toString());
        assertEquals("Off", line());
    }

    @Test public void a_hot_car_is_cooled_once_you_drive_off() {
        b.cabin(38.4f);
        assertEquals("Waiting for your next drive", line());
        b.driveOff(Ids.GEAR_R);
        assertEquals("[" + ON + "]", b.writes.toString());
        assertEquals("Starting…", line());
        b.pass(2_000);
        assertTrue(line(), line().startsWith("Cooling: 38.4 °C now · until 26 °C, or "));
        b.pass(120_000);
        b.cabin(25.9f);
        b.pass(58_000);
        assertEquals("not yet a minute", 1, b.writes.size());
        b.pass(4_000);
        assertEquals("[" + ON + ", " + OFF + "]", b.writes.toString());
        b.pass(2_000);
        assertTrue(line(), line().startsWith("Stopped after 3 min (the cabin has been at 26 °C or below for 60 s)"));
        b.cabin(33f);                       // it climbs back once the cold air stops: never again in this trip
        b.pass(600_000);
        assertEquals(2, b.writes.size());
    }

    @Test public void exactly_the_start_value_counts_and_just_under_does_not() {
        b.cabin(34.9f);
        b.driveOff(Ids.GEAR_D);
        b.pass(20_000);
        assertEquals("[]", b.writes.toString());
        assertTrue(line(), line().startsWith("Driving off · the cabin is 34.9 °C"));
        b.cabin(35.0f);                     // within the first minute
        assertEquals("[" + ON + "]", b.writes.toString());
    }

    @Test public void not_hot_enough_is_settled_after_a_minute() {
        b.cabin(24f);
        b.driveOff(Ids.GEAR_D);
        b.pass(62_000);
        assertEquals("Not needed: the cabin was 24.0 °C when you drove off", line());
        b.cabin(40f);
        b.pass(300_000);
        assertEquals("[]", b.writes.toString());
    }

    /** the door opened and closed, mode 2 and never 13. */
    @Test public void fetching_something_from_the_car_starts_nothing() {
        b.usage(1);
        b.cabin(45f);
        b.usage(2);
        b.doors(1, 2, 2, 2, 2, 2);
        b.pass(10_000);
        b.doorsClosed();
        b.pass(300_000);
        assertEquals("[]", b.writes.toString());
        // sitting down and pressing the brake, still in P
        b.seat(1, Ids.OCCUPIED);
        b.usage(13);
        b.pass(300_000);
        assertEquals("ready to drive, but in P", "[]", b.writes.toString());
    }

    @Test public void all_three_signs_are_needed() {
        b.cabin(45f);
        b.usage(13);
        b.gear(Ids.GEAR_D);
        b.pass(30_000);
        assertEquals("nobody in the driver's seat", "[]", b.writes.toString());
        b.gear(Ids.GEAR_N);
        b.seat(1, Ids.OCCUPIED);
        b.pass(30_000);
        assertEquals("N is not driving off", "[]", b.writes.toString());
        b.usage(2);
        b.gear(Ids.GEAR_D);
        b.pass(5_000);
        assertEquals("not in the driving mode", "[]", b.writes.toString());
        b.usage(13);
        assertEquals("[" + ON + "]", b.writes.toString());
    }

    @Test public void the_first_temperature_may_come_late() {
        b.driveOff(Ids.GEAR_D);
        b.pass(40_000);
        assertEquals("[]", b.writes.toString());
        assertTrue(line(), line().contains("waiting for the cabin's temperature"));
        b.cabin(39f);
        assertEquals("[" + ON + "]", b.writes.toString());
    }

    @Test public void but_not_later_than_a_minute() {
        b.driveOff(Ids.GEAR_D);
        b.pass(62_000);
        b.cabin(39f);
        b.pass(60_000);
        assertEquals("[]", b.writes.toString());
        assertTrue(line(), line().startsWith("Not started: no cabin temperature"));
    }

    @Test public void a_sensor_error_is_no_temperature() {
        b.set(Ids.CABIN_TEMP, 0, 215f);
        b.driveOff(Ids.GEAR_D);
        b.pass(30_000);
        assertEquals("[]", b.writes.toString());
    }

    @Test public void nothing_when_rapid_cooling_cannot_be_read() {
        b.cabin(39f);
        b.seat(1, Ids.OCCUPIED);
        b.gone(Ids.RAPID_COOLING, 0);
        b.gear(Ids.GEAR_D);
        b.usage(13);
        b.pass(62_000);
        assertEquals("[]", b.writes.toString());
        assertEquals("[]", b.refused.toString());
        assertEquals("Not started: the car's Rapid Cooling can't be read", line());
    }

    @Test public void already_on_by_hand_is_left_alone() {
        b.cabin(39f);
        b.set(Ids.RAPID_COOLING, 0, 1);
        b.driveOff(Ids.GEAR_D);
        b.pass(20 * 60_000);
        assertEquals("neither on nor off", "[]", b.writes.toString());
        assertTrue("but its climate is logged", b.logged("(not started by Carkit)"));
    }

    @Test public void the_driver_switches_it_off_and_it_stays_off_for_that_trip() {
        b.cabin(39f);
        b.driveOff(Ids.GEAR_D);
        b.pass(60_000);
        b.set(Ids.RAPID_COOLING, 0, 0);
        b.pass(30_000);
        b.gear(Ids.GEAR_R);
        b.gear(Ids.GEAR_D);
        b.pass(600_000);
        assertEquals("[" + ON + "]", b.writes.toString());
        assertTrue(line(), line().startsWith("Switched off by you or by the car after 60 s"));
        // the next trip begins afresh
        b.newTrip();
        b.driveOff(Ids.GEAR_D);
        assertEquals("[" + ON + ", " + ON + "]", b.writes.toString());
    }

    @Test public void the_time_limit() {
        b.coolConfig.maxMin = 5;
        b.cabin(45f);
        b.driveOff(Ids.GEAR_D);
        b.pass(299_000);
        assertEquals(1, b.writes.size());
        b.pass(2_000);
        assertEquals("[" + ON + ", " + OFF + "]", b.writes.toString());
        assertTrue(line(), line().contains("the time limit of 5 min"));
    }

    /** 21.8 while cold air blew, 25.0 a few seconds after the fan stopped. */
    @Test public void a_dip_below_the_stop_value_is_not_enough() {
        b.cabin(39f);
        b.driveOff(Ids.GEAR_D);
        b.pass(60_000);
        for (int i = 0; i < 5; i++) {
            b.cabin(25.5f);
            b.pass(50_000);
            b.cabin(26.4f);
            b.pass(5_000);
        }
        assertEquals("[" + ON + "]", b.writes.toString());
        b.cabin(26f);
        b.pass(61_000);
        assertEquals("[" + ON + ", " + OFF + "]", b.writes.toString());
    }

    @Test public void an_unreadable_temperature_does_not_count_towards_the_stop() {
        b.cabin(39f);
        b.driveOff(Ids.GEAR_D);
        b.pass(10_000);
        b.cabin(25f);
        b.pass(40_000);
        b.gone(Ids.CABIN_TEMP, 0);
        b.pass(30_000);
        assertEquals("[" + ON + "]", b.writes.toString());
        b.cabin(25f);
        b.pass(55_000);
        assertEquals("counted again from the first reading", 1, b.writes.size());
        b.pass(10_000);
        assertEquals(2, b.writes.size());
    }

    @Test public void thirteen_lost_for_a_few_seconds_changes_nothing() {
        b.cabin(39f);
        b.driveOff(Ids.GEAR_D);
        b.pass(60_000);
        b.usage(11);
        b.pass(6_000);
        b.usage(13);
        b.pass(60_000);
        assertEquals("[" + ON + "]", b.writes.toString());
        assertTrue(b.cool.running());
        // and while still looking
        Bench c = new Bench().parked();
        c.coolConfig.on = true;
        c.driveOff(Ids.GEAR_D);
        c.pass(5_000);
        c.usage(11);
        c.cabin(39f);
        c.pass(4_000);
        assertEquals("not without 13", "[]", c.writes.toString());
        c.usage(13);
        assertEquals("[" + ON + "]", c.writes.toString());
    }

    @Test public void the_end_of_the_drive_stops_it() {
        b.cabin(39f);
        b.driveOff(Ids.GEAR_D);
        b.pass(60_000);
        b.gear(Ids.GEAR_P);
        b.pass(60_000);
        assertEquals("in P with the driver in the seat it is still a drive", 1, b.writes.size());
        b.usage(2);
        b.pass(9_000);
        assertEquals(1, b.writes.size());
        b.pass(3_000);
        assertEquals("[" + ON + ", " + OFF + "]", b.writes.toString());
    }

    /** The car switches off at once: the climate can't be written in mode 1; settled when it wakes. */
    @Test public void a_stop_the_car_could_not_take_is_settled_when_it_wakes() {
        b.cabin(39f);
        b.driveOff(Ids.GEAR_D);
        b.pass(60_000);
        b.usage(1);
        b.pass(120_000);
        assertEquals("[" + ON + "]", b.writes.toString());
        assertTrue(b.coolSaved.stopOwed);
        b.restart(60_000);
        assertTrue(b.coolSaved.stopOwed);
        // the car brings its last climate state back, rapid cooling included
        b.lastUsage = 2;
        b.send(Bench.value(Ids.RAPID_COOLING, 0, 0, 1, null));
        b.send(Bench.value(Ids.USAGE_MODE, 0, 0, 3, null));
        b.look();
        assertEquals("[" + ON + ", " + OFF + "]", b.writes.toString());
        b.pass(3_000);
        assertFalse(b.coolSaved.stopOwed);
        // and with it off already, nothing is written
        Bench c = new Bench().parked();
        c.coolConfig.on = true;
        c.coolConfig.recirculate = false;
        c.cabin(39f);
        c.driveOff(Ids.GEAR_D);
        c.pass(60_000);
        c.usage(1);
        c.pass(60_000);
        c.usage(2);
        c.pass(20_000);
        assertEquals("[" + ON + "]", c.writes.toString());
        assertFalse(c.coolSaved.stopOwed);
    }

    @Test public void a_restart_in_the_middle_of_a_drive() {
        b.cabin(39f);
        b.driveOff(Ids.GEAR_D);
        b.pass(60_000);
        b.restart(15_000);
        b.pass(60_000);
        assertEquals("it goes on, and is not started again", "[" + ON + "]", b.writes.toString());
        b.cabin(25f);
        b.pass(62_000);
        assertEquals("[" + ON + ", " + OFF + "]", b.writes.toString());
        b.pass(3_000);
        b.restart(15_000);
        b.cabin(40f);
        b.pass(120_000);
        assertEquals("done for this trip, also after a restart", 2, b.writes.size());
    }

    @Test public void a_stop_that_comes_after_the_trip_has_ended_leaves_the_next_trip_alone() {
        b.cabin(39f);
        b.driveOff(Ids.GEAR_D);
        b.pass(30_000);
        b.gear(Ids.GEAR_P);
        b.usage(2);
        b.pass(3_000);
        b.restart(180_000);                 // that trip has ended meanwhile
        int before = b.trip.tripNumber();
        b.trip.onMcuOff(2, 183, 1_000);     // the car's own TRIP line: out of driving for 183 s
        assertEquals("that trip has ended", before + 1, b.trip.tripNumber());
        b.pass(15_000);
        assertEquals("[" + ON + ", " + OFF + "]", b.writes.toString());
        b.usage(1);
        b.pass(5_000);
        b.usage(2);
        b.cabin(39f);
        b.driveOff(Ids.GEAR_D);
        b.pass(3_000);
        assertEquals("the next hot drive", "[" + ON + ", " + OFF + ", " + ON + "]", b.writes.toString());
    }

    @Test public void a_restart_after_a_cool_departure_starts_nothing() {
        b.cabin(24f);
        b.driveOff(Ids.GEAR_D);
        b.pass(30_000);
        b.restart(60_000);
        b.cabin(41f);                       // parked in the sun for a moment, still the same trip
        b.pass(120_000);
        assertEquals("[]", b.writes.toString());
    }

    @Test public void the_time_limit_counts_through_a_restart() {
        b.cabin(45f);
        b.driveOff(Ids.GEAR_D);
        b.pass(60_000);
        b.restart(11 * 60_000);
        assertEquals("[" + ON + ", " + OFF + "]", b.writes.toString());
    }

    @Test public void shuffling_and_a_short_stop_are_one_trip() {
        b.cabin(24f);
        b.driveOff(Ids.GEAR_R);
        b.pass(70_000);
        b.cabin(39f);
        for (int g : new int[] { Ids.GEAR_D, Ids.GEAR_R, Ids.GEAR_D, Ids.GEAR_P, Ids.GEAR_D }) { b.gear(g); b.pass(5_000); }
        assertEquals("R-D-R-D", "[]", b.writes.toString());
        b.gear(Ids.GEAR_P);
        b.usage(2);
        b.pass(40_000);                     // under a minute out of driving
        b.usage(13);
        b.gear(Ids.GEAR_D);
        b.pass(60_000);
        assertEquals("a stop of 40 s", "[]", b.writes.toString());
    }

    @Test public void switching_it_on_in_the_middle_of_a_drive_waits_for_the_next() {
        b.coolConfig.on = false;
        b.cabin(39f);
        b.driveOff(Ids.GEAR_D);
        b.pass(90_000);
        b.coolConfig.on = true;
        b.pass(90_000);
        assertEquals("[]", b.writes.toString());
    }

    @Test public void switched_on_within_the_first_minute_still_counts() {
        b.coolConfig.on = false;
        b.cabin(39f);
        b.driveOff(Ids.GEAR_D);
        b.pass(20_000);
        assertEquals("[]", b.writes.toString());
        b.coolConfig.on = true;
        b.pass(3_000);
        assertEquals("[" + ON + "]", b.writes.toString());
    }

    @Test public void switching_it_off_stops_what_carkit_started() {
        b.cabin(39f);
        b.driveOff(Ids.GEAR_D);
        b.pass(30_000);
        b.coolConfig.on = false;
        b.look();
        assertEquals("[" + ON + ", " + OFF + "]", b.writes.toString());
        b.pass(3_000);
        assertEquals("Off", line());
    }

    @Test public void a_car_that_does_not_take_it() {
        b.obeys = false;
        b.cabin(39f);
        b.driveOff(Ids.GEAR_D);
        b.pass(200_000);
        assertEquals("once, not again and again", "[" + ON + "]", b.writes.toString());
        assertTrue(line(), line().startsWith("The car did not take it"));
    }

    @Test public void a_stop_the_car_does_not_take_is_tried_three_times() {
        b.cabin(39f);
        b.driveOff(Ids.GEAR_D);
        b.pass(30_000);
        b.obeys = false;
        b.cabin(25f);
        b.pass(300_000);
        assertEquals(3, b.count(OFF));
        assertTrue(line(), line().startsWith("The car did not switch its Rapid Cooling off"));
    }

    @Test public void the_link_goes_in_the_middle() {
        b.cabin(39f);
        b.driveOff(Ids.GEAR_D);
        b.pass(60_000);
        b.lose();
        b.pass(11 * 60_000);
        assertEquals("nothing is sent into the dark", "[" + ON + "]", b.writes.toString());
        assertTrue("past its time limit: a stop is owed", b.coolSaved.stopOwed);
        b.find();
        assertEquals("[" + ON + ", " + OFF + "]", b.writes.toString());
    }

    @Test public void recirculation_is_saved_and_put_back() {
        b.coolConfig.recirculate = true;
        b.cabin(39f);
        b.set(Ids.RECIRC_MODE, 1, 3);
        b.driveOff(Ids.GEAR_D);
        b.set(Ids.RECIRC_MODE, 1, 3);       // (the pretend car's wake-up put it at 0)
        b.pass(3_000);
        // (no outside temperature: nothing says the cabin is hotter)
        assertEquals("[" + ON + ", recircMode@1=1]", b.writes.toString());
        assertEquals(3, b.coolSaved.recircOwed);
        b.cabin(25f);
        b.pass(65_000);
        assertEquals("[" + ON + ", recircMode@1=1, " + OFF + ", recircMode@1=3]", b.writes.toString());
        assertEquals(CoolRules.UNKNOWN, b.coolSaved.recircOwed);
    }

    @Test public void recirculation_changed_by_the_driver_is_left_and_one_that_cant_be_read_is_not_touched() {
        b.coolConfig.recirculate = true;
        b.cabin(39f);
        b.driveOff(Ids.GEAR_D);
        b.pass(5_000);
        b.set(Ids.RECIRC_MODE, 1, 3);
        b.cabin(25f);
        b.pass(65_000);
        assertEquals("[" + ON + ", recircMode@1=1, " + OFF + "]", b.writes.toString());
        Bench c = new Bench().parked();
        c.coolConfig.on = true;
        c.coolConfig.recirculate = true;
        c.cabin(39f);
        c.driveOff(Ids.GEAR_D);
        c.gone(Ids.RECIRC_MODE, 1);
        c.pass(5_000);
        assertEquals("can't be read: not touched", "[" + ON + "]", c.writes.toString());
    }

    @Test public void the_climate_is_logged_every_ten_seconds_for_at_most_fifteen_minutes() {
        b.coolConfig.maxMin = 30;
        b.cabin(45f);
        b.driveOff(Ids.GEAR_D);
        b.pass(20 * 60_000);
        int n = 0;
        for (String l : b.log) if (l.startsWith("climate at ")) n++;
        assertTrue("about 90 lines, got " + n, n >= 88 && n <= 92);
        b.set(Ids.RAPID_COOLING, 0, 0);
        b.pass(60_000);
        assertTrue(b.logged("climate as rapid cooling ends"));
        assertTrue(b.logged("climate 30 s after the end"));
        assertFalse(b.logged("climate 40 s after the end"));
        assertFalse("and then it is quiet", b.cool.needsTicks(b.coolConfig));
    }

    // ------------------------------------------------------------------ 0.12.0: recirculation whenever Rapid Cooling runs

    private static final String FRESH = "recircMode@1=3", INSIDE = "recircMode@1=1", BACK = "recircMode@1=0";

    /** Parked, the car's own button, "Rapid cooling when driving off" switched off. */
    private void carsOwnButton(float cabin, float outside) {
        b.coolConfig.on = false;
        b.coolConfig.recirculate = true;
        b.set(Ids.OUTSIDE_TEMP, 0, outside);
        b.cabin(cabin);
        b.set(Ids.RAPID_COOLING, 0, 1);
    }

    @Test public void the_cars_own_button_fresh_air_first_then_recirculation_then_back() {
        carsOwnButton(33.5f, 29f);
        b.pass(3_000);
        assertEquals("[" + FRESH + "]", b.writes.toString());
        b.cabin(28f);                     // the sensor reads low while cold air blows: not yet
        b.pass(20_000);
        b.cabin(26.1f);
        b.pass(20_000);
        assertEquals("[" + FRESH + "]", b.writes.toString());
        b.cabin(26f);
        b.pass(3_000);
        assertEquals("[" + FRESH + ", " + INSIDE + "]", b.writes.toString());
        b.cabin(31f);                       // never back to fresh air in the same run
        b.pass(60_000);
        assertEquals(2, b.writes.size());
        b.set(Ids.RAPID_COOLING, 0, 0);
        b.pass(3_000);
        assertEquals("[" + FRESH + ", " + INSIDE + ", " + BACK + "]", b.writes.toString());
        assertEquals(CoolRules.UNKNOWN, b.coolSaved.recircOwed);
        assertEquals(CoolRules.UNKNOWN, b.coolSaved.recircSet);
        b.pass(60_000);
        assertEquals(3, b.writes.size());
    }

    @Test public void a_cabin_cooler_than_outside_recirculates_at_once_and_the_next_run_starts_anew() {
        carsOwnButton(28.9f, 29f);
        b.pass(3_000);
        assertEquals("[" + INSIDE + "]", b.writes.toString());
        b.set(Ids.RAPID_COOLING, 0, 0);
        b.pass(3_000);
        b.cabin(40f);
        b.set(Ids.RAPID_COOLING, 0, 1);
        b.pass(3_000);
        assertEquals("[" + INSIDE + ", " + BACK + ", " + FRESH + "]", b.writes.toString());
    }

    @Test public void what_the_driver_sets_meanwhile_stays() {
        carsOwnButton(40f, 29f);
        b.pass(3_000);
        b.set(Ids.RECIRC_MODE, 1, 0);
        b.pass(10_000);
        b.cabin(20f);
        b.pass(60_000);
        b.set(Ids.RAPID_COOLING, 0, 0);
        b.pass(10_000);
        assertEquals("[" + FRESH + "]", b.writes.toString());
        assertEquals(CoolRules.UNKNOWN, b.coolSaved.recircOwed);
    }

    @Test public void recirculation_already_on_is_left_on() {
        b.set(Ids.RECIRC_MODE, 1, 1);
        carsOwnButton(40f, 29f);
        b.pass(60_000);
        b.set(Ids.RAPID_COOLING, 0, 0);
        b.pass(10_000);
        assertEquals("[]", b.writes.toString());
    }

    @Test public void recirculation_is_put_back_after_a_restart_and_when_switched_off() {
        carsOwnButton(20f, 29f);
        b.pass(3_000);
        b.restart(4_000);
        b.pass(10_000);
        assertEquals("[" + INSIDE + "]", b.writes.toString());
        b.set(Ids.RAPID_COOLING, 0, 0);
        b.pass(3_000);
        assertEquals("[" + INSIDE + ", " + BACK + "]", b.writes.toString());
        b.set(Ids.RAPID_COOLING, 0, 1);
        b.pass(3_000);
        b.coolConfig.recirculate = false;
        b.pass(3_000);
        assertEquals("[" + INSIDE + ", " + BACK + ", " + INSIDE + ", " + BACK + "]", b.writes.toString());
    }

    @Test public void the_car_goes_off_in_the_middle_recirculation_goes_back_when_it_wakes() {
        carsOwnButton(20f, 29f);
        b.pass(3_000);
        b.usage(1);
        b.pass(60_000);
        assertEquals("nothing in a car that is off", "[" + INSIDE + "]", b.writes.toString());
        b.send(Bench.value(Ids.RAPID_COOLING, 0, 0, 0, null));
        b.lastUsage = 2;
        b.send(Bench.value(Ids.USAGE_MODE, 0, 0, 3, null));
        b.set(Ids.RECIRC_MODE, 1, 1);       // as Carkit left it
        b.pass(3_000);
        assertEquals("[" + INSIDE + ", " + BACK + "]", b.writes.toString());
    }
}
