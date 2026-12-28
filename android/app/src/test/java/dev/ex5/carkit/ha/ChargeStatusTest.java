package dev.ex5.carkit.ha;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.TimeZone;

import dev.ex5.carkit.charge.ChargeLimiter;

/** 0.8.6: Home Assistant's charge_status and next_full_charge, from the charge limit's status. */
public class ChargeStatusTest {
    static final TimeZone ZONE = TimeZone.getTimeZone("UTC");
    static final long NOW = 1_797_600_000_000L;
    static final long DAY = 86_400_000L;

    /** Plugged in, not charging, 80 %, the 98 % limit in force, nothing stopped. */
    static ChargeLimiter.Status plugged() {
        ChargeLimiter.Status s = new ChargeLimiter.Status();
        s.connected = true;
        s.plug = 18;
        s.plugged = true;
        s.charging = false;
        s.soc = 80f;
        s.chargeState = 0;
        s.startCeiling = 98f;
        return s;
    }

    @Test public void not_known_without_the_car_or_the_plug() {
        ChargeLimiter.Status s = plugged();
        s.connected = false;
        assertNull(ChargeStatus.of(s));
        s = plugged();
        s.plug = ChargeLimiter.UNKNOWN;
        assertNull(ChargeStatus.of(s));
        assertNull(ChargeStatus.of(null));
    }

    @Test public void unplugged_and_charging() {
        ChargeLimiter.Status s = plugged();
        s.plugged = false;
        s.manualStopAt = NOW;                // left over: the unplug wins
        assertEquals("unplugged", ChargeStatus.of(s));
        s = plugged();
        s.charging = true;
        s.manualStopAt = NOW;
        s.manualStopBy = ChargeStatus.HA;
        assertEquals("charging again ends the paused state", "charging", ChargeStatus.of(s));
    }

    @Test public void full_at_carkits_own_stop_at_the_limit() {
        ChargeLimiter.Status s = plugged();
        s.stopAt = NOW;
        s.soc = 98.1f;
        s.chargeState = 25;
        assertEquals("full", ChargeStatus.of(s));
        s.soc = 97.4f;                       // the car's level read just under it after the stop: still Carkit's stop
        assertEquals("full", ChargeStatus.of(s));
    }

    @Test public void full_at_or_above_the_limit_in_force_even_after_a_persons_stop() {
        ChargeLimiter.Status s = plugged();
        s.soc = 98f;
        s.manualStopAt = NOW;
        s.manualStopBy = "unlocking twice";
        assertEquals("full", ChargeStatus.of(s));
        s.manualStopBy = ChargeStatus.HA;
        assertEquals("full", ChargeStatus.of(s));
    }

    @Test public void a_persons_stop_below_the_limit_is_stopped_and_home_assistants_is_paused() {
        ChargeLimiter.Status s = plugged();
        s.manualStopAt = NOW;
        s.chargeState = 25;
        for (String who : new String[] { "Carkit's Stop charging button", "unlocking twice", "the door rule", "the desktop shortcut", "the charging notification's \"Stop\"" }) {
            s.manualStopBy = who;
            assertEquals(who, "stopped", ChargeStatus.of(s));
        }
        s.manualStopBy = ChargeStatus.HA;
        assertEquals("paused", ChargeStatus.of(s));
    }

    @Test public void a_stop_of_no_known_cause_within_1_pct_of_a_limit_is_full_else_plugged() {
        ChargeLimiter.Status s = plugged();
        for (int cs : new int[] { 0, 25, 7 }) {
            s.chargeState = cs;
            s.soc = 97.0f;                   // within 1 % of the 98 % limit
            assertEquals("state " + cs, "full", ChargeStatus.of(s));
            s.soc = 96.9f;
            assertEquals("state " + cs, "plugged", ChargeStatus.of(s));
        }
        s.soc = Float.NaN;
        assertEquals("plugged", ChargeStatus.of(s));
    }

    @Test public void on_a_100_pct_day_98_is_not_full_but_99_is() {
        ChargeLimiter.Status s = plugged();
        s.startCeiling = ChargeLimiter.FULL_PCT;     // a "Charge to 100 %" day: the target in force is 100 %
        s.exempt = ChargeLimiter.EXEMPT_DUE;
        s.soc = 98f;
        assertEquals("plugged", ChargeStatus.of(s));
        s.soc = 99f;
        assertEquals("within 1 % of 100 %", "full", ChargeStatus.of(s));
        s.soc = 98f;
        s.exempt = ChargeLimiter.EXEMPT_FULL;        // that plug-in reached 100 %
        assertEquals("full", ChargeStatus.of(s));
        s.exempt = ChargeLimiter.EXEMPT_DUE;
        s.stopAt = NOW;                              // a stop of the limit before the plug-in was let through: not a 100 % stop
        assertEquals("plugged", ChargeStatus.of(s));
    }

    @Test public void plugged_in_idle_below_the_limit() {
        assertEquals("plugged", ChargeStatus.of(plugged()));
    }

    @Test public void next_full_charge_day() {
        ChargeLimiter.Status s = plugged();
        s.nextFullDueAt = NOW + 31 * DAY;
        assertEquals("2027-01-18", ChargeStatus.nextFull(s, false, NOW, ZONE));
        assertEquals("asked for next time: today", "2026-12-18", ChargeStatus.nextFull(s, true, NOW, ZONE));
        s.exempt = ChargeLimiter.EXEMPT_DUE;
        assertEquals("owed now: today", "2026-12-18", ChargeStatus.nextFull(s, false, NOW, ZONE));
        s.exempt = ChargeLimiter.EXEMPT_FULL;
        s.nextFullDueAt = NOW - 2 * DAY;
        assertEquals("never before today", "2026-12-18", ChargeStatus.nextFull(s, false, NOW, ZONE));
        s.exempt = "";
        s.nextFullDueAt = 0;                         // "full charge every N days" off
        assertNull(ChargeStatus.nextFull(s, false, NOW, ZONE));
        assertEquals("2026-12-18", ChargeStatus.nextFull(s, true, NOW, ZONE));
    }
}
