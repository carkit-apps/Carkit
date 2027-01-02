package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import dev.ex5.carkit.charge.ChargeLimitModule;
import dev.ex5.carkit.charge.ChargeLimiter;
import dev.ex5.carkit.charge.ChargeNotice;
import dev.ex5.carkit.vhal.Vhal;

/**
 * 0.7.4: the charging button (Carkit's Apps list entry, DzB's Charging tile, the charging notification): the
 * state it shows, and a tap that acts on the state read at that moment. Never a start when not plugged in, or at or
 * above the limit in force.
 */
public class ChargeButtonTest {
    ChargeLimiterTest.Car car;
    ChargeLimiter.Config cfg;
    ChargeLimiter.Saved saved;

    @Before public void setUp() {
        car = new ChargeLimiterTest.Car();
        cfg = new ChargeLimiter.Config();
        cfg.sendStop = true;
        saved = new ChargeLimiter.Saved();
        saved.baselineAt = car.wall;
        car.limiter = new ChargeLimiter(car, cfg, saved);
        car.limiter.onConnected();
    }

    String state() { return car.limiter.status().button; }

    void stoppedByHandAt(float soc) {
        car.soc(soc);
        car.plug(Vhal.PLUG_CONNECTED);
        car.charging(7f);
        car.pass(10_000);
        assertEquals(ChargeLimiter.M_SENT, car.limiter.button("t"));
        car.i(Vhal.CHARGE_STATE, ChargeLimiter.CS_STOPPED_BY_REQUEST);
        car.pass(5_000);
    }

    @Test public void the_states() {
        assertEquals("no plug value yet", ChargeLimiter.B_UNKNOWN, state());
        car.soc(70f);
        car.plug(Vhal.PLUG_NOT_CONNECTED);
        assertEquals(ChargeLimiter.B_UNPLUGGED, state());
        car.plug(Vhal.PLUG_CONNECTED);
        car.notCharging();
        assertEquals("plugged in, not stopped by Carkit: nothing to start", ChargeLimiter.B_IDLE, state());
        car.charging(7f);
        assertEquals(ChargeLimiter.B_CHARGING, state());
        car.limiter.onDisconnected();
        assertEquals(ChargeLimiter.B_UNKNOWN, state());
    }

    @Test public void charging_a_tap_stops_and_the_state_becomes_stopped() {
        stoppedByHandAt(76f);
        assertEquals(1, car.stops);
        assertEquals(ChargeLimiter.B_STOPPED, state());
    }

    @Test public void stopped_below_the_limit_a_tap_starts_and_shows_charging_until_the_car_confirms() {
        stoppedByHandAt(76f);
        assertEquals(ChargeLimiter.M_RESUMED, car.limiter.button("t"));
        assertEquals(1, car.starts);
        assertEquals("charging, before any new value from the car", ChargeLimiter.B_CHARGING, state());
        // a second tap at once stops it again (not "not charging")
        assertEquals(ChargeLimiter.M_SENT, car.limiter.button("t"));
        assertEquals(2, car.stops);
    }

    @Test public void at_or_above_the_limit_nothing_is_started() {
        stoppedByHandAt(97.5f);
        car.soc(98.0f);
        assertEquals(ChargeLimiter.B_CHARGED, state());
        assertEquals(ChargeLimiter.M_AT_LIMIT, car.limiter.button("t"));
        assertEquals(ChargeLimiter.M_AT_LIMIT, car.limiter.resume("Resume button"));
        assertEquals(0, car.starts);
        assertTrue(car.logged("at or above the 98 % limit"));
    }

    @Test public void limit_off_the_ceiling_is_full() {
        cfg.enabled = false;
        car.limiter.setConfig(cfg);
        stoppedByHandAt(99.6f);
        assertEquals(ChargeLimiter.FULL_PCT, car.limiter.startCeiling(), 0f);
        assertEquals(ChargeLimiter.B_CHARGED, state());
        assertEquals(ChargeLimiter.M_AT_LIMIT, car.limiter.button("t"));
        assertEquals(0, car.starts);
    }

    @Test public void not_plugged_in_or_idle_sends_nothing() {
        car.soc(70f);
        car.plug(Vhal.PLUG_NOT_CONNECTED);
        assertEquals(ChargeLimiter.M_NOT_PLUGGED, car.limiter.button("t"));
        car.plug(Vhal.PLUG_CONNECTED);
        car.notCharging();
        assertEquals(ChargeLimiter.M_NOT_CHARGING, car.limiter.button("t"));
        assertEquals(0, car.stops);
        assertEquals(0, car.starts);
    }

    @Test public void unplugged_after_a_stop_by_hand_no_start() {
        stoppedByHandAt(76f);
        car.plug(Vhal.PLUG_NOT_CONNECTED);
        car.pass(20_000);
        assertEquals(ChargeLimiter.B_UNPLUGGED, state());
        assertEquals(ChargeLimiter.M_NOT_PLUGGED, car.limiter.button("t"));
        assertEquals(0, car.starts);
    }

    // ---- the words

    @Test public void tap_texts() {
        assertEquals("Charging stopped at 76 %", ChargeLimitModule.tapText(ChargeLimiter.M_SENT, 76.4f, 98f));
        assertEquals("Charging started (it stops at 98 %)", ChargeLimitModule.tapText(ChargeLimiter.M_RESUMED, 76f, 98f));
        assertEquals("Already at the 98 % limit", ChargeLimitModule.tapText(ChargeLimiter.M_AT_LIMIT, 98f, 98f));
        assertEquals("Already full", ChargeLimitModule.tapText(ChargeLimiter.M_AT_LIMIT, 100f, ChargeLimiter.FULL_PCT));
        assertEquals("Not plugged in", ChargeLimitModule.tapText(ChargeLimiter.M_NOT_PLUGGED, 76f, 98f));
    }

    @Test public void notification_words() {
        car.soc(76.2f);
        car.plug(Vhal.PLUG_CONNECTED);
        car.charging(7.2f);
        ChargeNotice.Content c = ChargeNotice.of(car.limiter.status(), "");
        assertEquals(ChargeNotice.K_CHARGING, c.kind);
        assertTrue(c.title, c.title.startsWith("Charging · 76 % → 98 %"));
        assertTrue(c.text, c.text.startsWith("7.2 kW"));
        assertEquals("Stop charging", c.action);

        assertEquals(ChargeLimiter.M_SENT, car.limiter.button("t"));
        car.i(Vhal.CHARGE_STATE, ChargeLimiter.CS_STOPPED_BY_REQUEST);
        car.pass(5_000);
        c = ChargeNotice.of(car.limiter.status(), "");
        assertEquals(ChargeNotice.K_STOPPED, c.kind);
        assertEquals("Plugged in · charging stopped at 76 %", c.title);
        assertEquals("Start charging", c.action);

        c = ChargeNotice.of(car.limiter.status(), ChargeLimiter.B_CHARGED);
        assertEquals("Charged to 76 %", c.title);
        assertEquals("", c.action);

        car.plug(Vhal.PLUG_NOT_CONNECTED);
        car.pass(20_000);
        assertEquals(ChargeNotice.K_PLAIN, ChargeNotice.of(car.limiter.status(), "").kind);
    }

    /** 0.13.3: on 1 Jan 2027 the car said "Stopped by you" for a pause by Home Assistant. */
    @Test public void paused_by_home_assistant_is_not_stopped_by_you() {
        car.soc(61f);
        car.plug(Vhal.PLUG_CONNECTED);
        car.charging(1.5f);
        car.pass(10_000);
        car.limiter.manualStop(dev.ex5.carkit.ha.ChargeStatus.HA);
        car.i(Vhal.CHARGE_STATE, 0);
        car.pass(5_000);
        ChargeNotice.Content c = ChargeNotice.of(car.limiter.status(), "");
        assertEquals(ChargeNotice.K_STOPPED, c.kind);
        assertEquals("Plugged in · paused by Home Assistant at 61 %", c.title);
        assertEquals("Start charging", c.action);
    }

    /** on the car: plug 18, 0 V, charge state 0 (the wall socket switched off). */
    @Test public void socket_without_power() {
        car.soc(74f);
        car.plug(18);
        car.notCharging();
        car.f(Vhal.CHARGE_VOLTAGE, 0f);
        car.i(Vhal.CHARGE_STATE, 0);
        ChargeNotice.Content c = ChargeNotice.of(car.limiter.status(), "");
        assertEquals(ChargeNotice.K_NO_POWER, c.kind);
        assertEquals("Plugged in · no power from the socket", c.title);
        assertEquals("", c.action);
        assertEquals(ChargeLimiter.B_IDLE, state());
        car.f(Vhal.CHARGE_VOLTAGE, 230f);
        assertEquals(ChargeNotice.K_IDLE, ChargeNotice.of(car.limiter.status(), "").kind);
    }
}
