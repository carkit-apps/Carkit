package dev.ex5.carkit.comfort;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import dev.ex5.carkit.awake.CarWatch;

/** 0.9.0: what the Comfort rules read of the car. */
public class ComfortCarTest {

    @Test public void every_area_is_a_value_of_its_own() {
        Bench b = new Bench().parked();
        b.set(Ids.MASSAGE_STRENGTH, 4, 3);
        assertEquals(1, b.car.get(Ids.MASSAGE_STRENGTH, 1));
        assertEquals(3, b.car.get(Ids.MASSAGE_STRENGTH, 4));
        b.set(Ids.FAN, 117, 7);
        assertEquals("only the area asked for", ComfortCar.UNKNOWN, b.car.get(Ids.FAN, 5));
    }

    @Test public void unavailable_is_unknown_and_so_is_everything_without_the_link() {
        Bench b = new Bench().parked();
        b.gone(Ids.CLIMATE_POWER, 5);
        assertEquals(ComfortCar.UNKNOWN, b.car.get(Ids.CLIMATE_POWER, 5));
        b.cabin(30f);
        b.lose();
        assertTrue(Float.isNaN(b.car.cabin()));
        assertEquals(ComfortCar.UNKNOWN, b.car.gear());
        assertEquals(ComfortCar.UNKNOWN, b.car.usage());
        assertEquals(CarWatch.LOCK_UNKNOWN, b.car.lockSts());
    }

    @Test public void the_usage_mode_of_the_service_first_then_the_mcu_log() {
        ComfortCar c = new ComfortCar();
        c.onMcuUsage(2);
        assertEquals(2, c.usage());
        int[][] service = { { 1, 0 }, { 2, 1 }, { 3, 2 }, { 4, 11 }, { 5, 13 } };
        for (int[] s : service) { c.feed(Bench.value(Ids.USAGE_MODE, 0, 0, s[0], null), 0, 0); assertEquals(s[1], c.usage()); }
        c.feed(Bench.value(Ids.USAGE_MODE, 0, 1, 0, null), 0, 0);
        assertEquals("unavailable: the MCU's again", 2, c.usage());
    }

    /** The car says 3, the switch inside, for a lock Home Assistant asked for. */
    @Test public void a_lock_asked_for_through_home_assistant_is_from_outside() {
        Bench b = new Bench().parked();
        b.lock(3, 3);
        assertFalse("the switch inside", ComfortCar.outside(b.car.lockTrig()));
        b.lock(1, 3);
        ComfortCar.lockAsked(b.now);
        b.now += 200;
        b.lock(3, 3);
        assertEquals(ComfortCar.TRIG_ASKED, b.car.lockTrig());
        assertTrue(ComfortCar.outside(b.car.lockTrig()));
        b.now += 600_000;
        b.lock(3, 3);
        assertEquals("the later lines repeat it", ComfortCar.TRIG_ASKED, b.car.lockTrig());
        b.lock(1, 11);
        assertEquals(11, b.car.lockTrig());
        b.lock(3, 3);
        assertEquals("the next one is the switch again", 3, b.car.lockTrig());
        // locked with the key already, and asked for again
        b.lock(1, 1);
        b.lock(3, 1);
        ComfortCar.lockAsked(b.now);
        b.now += 200;
        b.lock(3, 3);
        assertTrue(ComfortCar.outside(b.car.lockTrig()));
        b.lock(3, 4);
        assertEquals(4, b.car.lockTrig());
    }

    /** Every later PWR line repeats the last LockTrig (car): a lock counts once, where it changes. */
    @Test public void a_lock_counts_once() {
        Bench b = new Bench().parked();
        assertEquals("the first line only says how it is", 0, b.car.locks());
        b.lock(3, 9);
        b.now += 30_000;
        b.lock(3, 9);
        b.now += 30_000;
        b.lock(3, 9);
        assertEquals(1, b.car.locks());
        assertEquals(9, b.car.lockTrig());
        b.lock(1, 9);
        assertEquals("unlocking keeps the old LockTrig", 1, b.car.locks());
        b.now += 1_000;
        b.lock(3, 4);
        assertEquals("locked by speed is not from outside", 1, b.car.locks());
        b.now += 1_000;
        b.lock(3, 1);
        assertEquals(2, b.car.locks());
    }

    @Test public void the_flickering_seat() {
        SeatHistory h = new SeatHistory();
        assertTrue(Float.isNaN(h.share(1000, 30_000, 1)));
        h.on(Ids.EMPTY, 0);
        assertEquals(0f, h.share(30_000, 30_000, 1), 0f);
        h.on(Ids.OCCUPIED, 30_000);
        assertEquals("the 10 s of 30 it was occupied", 1 / 3f, h.share(40_000, 30_000, 1), 0.01f);
        assertEquals(1f, h.share(60_000, 30_000, 1), 0f);
        h.on(ComfortCar.UNKNOWN, 60_000);
        assertTrue("not known long enough", Float.isNaN(h.share(85_000, 30_000, 15_000)));
        for (int i = 0; i < 10_000; i++) h.on(i % 2 == 0 ? Ids.OCCUPIED : Ids.EMPTY, 100_000 + i * 100L);
        assertEquals("half the time", 0.5f, h.share(1_100_000, 30_000, 1), 0.02f);
    }

    @Test public void the_climate_in_one_line() {
        Bench b = new Bench().parked();
        b.set(Ids.WINDOW_POS, 16, 0);
        b.set(Ids.WINDOW_POS, 64, 100);
        b.cabin(31.25f);
        String t = b.car.climateText();
        assertTrue(t, t.contains("rapid cooling 0") && t.contains("windows 16:0 64:100") && t.contains("outside ?"));
        assertFalse(t, t.contains("2147483648"));
    }
}
