package dev.ex5.carkit.ha;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** 0.12.3: the climate from Home Assistant in a car that is switched off. */
public class ClimateWakeTest implements ClimateWake.Host {
    private long now = 1_000;
    private Boolean usable = false;
    private boolean park = true, link = true, obeys = true;
    private long usableFrom = -1;
    private final List<String> did = new ArrayList<>();
    private final ClimateWake w = new ClimateWake(this);

    @Override public long elapsed() { return now; }
    @Override public Boolean usable() { return usable; }
    @Override public boolean inPark() { return park; }
    @Override public boolean wake() { if (!link) return false; did.add("wake"); if (obeys) usableFrom = now + 1_000; return true; }
    @Override public void write(String key, String value) { did.add(key + "=" + value); }
    @Override public void log(String line) { }

    private void pass(int s) {
        for (int i = 0; i < s; i++) {
            now += 1_000;
            if (usableFrom >= 0 && now >= usableFrom) { usable = true; usableFrom = -1; }
            w.tick();
        }
    }

    @Test public void awake_or_not_known_it_is_written_at_once() {
        for (Boolean b : new Boolean[] { true, null }) {
            did.clear();
            usable = b;
            w.command("climate", "auto");
            w.command("climate_temperature", "21.0");
            w.command("rapid_cooling", "OFF");
            w.command("climate", "off");
            assertEquals("[climate=auto, climate_temperature=21.0, rapid_cooling=OFF, climate=off]", did.toString());
            assertFalse(w.waiting());
        }
    }

    @Test public void a_car_that_is_off_is_woken_first_and_given_a_moment() {
        w.command("climate", "auto");
        assertEquals("[wake]", did.toString());
        assertTrue(w.waiting());
        pass(3);
        assertEquals("the car's own last state first", "[wake]", did.toString());
        pass(2);
        assertEquals("[wake, climate=auto]", did.toString());
        pass(60);
        assertEquals("[wake, climate=auto]", did.toString());
    }

    @Test public void a_temperature_alone_wakes_nothing_and_goes_with_the_next_start() {
        w.command("climate_temperature", "20.0");
        pass(60);
        assertEquals("[]", did.toString());
        w.command("rapid_cooling", "ON");
        w.command("climate_temperature", "19.0");
        pass(10);
        assertEquals("[wake, climate_temperature=19.0, rapid_cooling=ON]", did.toString());
    }

    @Test public void an_old_temperature_is_dropped() {
        w.command("climate_temperature", "20.0");
        pass(601);
        w.command("climate", "auto");
        pass(10);
        assertEquals("[wake, climate=auto]", did.toString());
    }

    @Test public void off_wakes_nothing_and_takes_back_a_start_still_waiting() {
        w.command("climate", "off");
        w.command("rapid_cooling", "OFF");
        assertEquals("[]", did.toString());
        w.command("climate", "auto");
        w.command("climate", "off");
        pass(10);
        assertEquals("[wake, climate=off]", did.toString());
    }

    @Test public void a_car_that_does_not_wake_gets_nothing_later() {
        obeys = false;
        w.command("climate", "auto");
        pass(25);
        assertFalse(w.waiting());
        usable = true;
        pass(60);
        assertEquals("[wake]", did.toString());
    }

    @Test public void not_out_of_P_not_without_the_link_and_not_after_it_went() {
        park = false;
        w.command("climate", "auto");
        park = true;
        link = false;
        w.command("climate", "auto");
        assertEquals("[]", did.toString());
        link = true;
        w.command("climate", "auto");
        w.forget();
        pass(10);
        assertEquals("[wake]", did.toString());
    }
}
