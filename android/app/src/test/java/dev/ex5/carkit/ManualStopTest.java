package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import dev.ex5.carkit.charge.ChargeLimiter;
import dev.ex5.carkit.ha.ChargeStatus;
import dev.ex5.carkit.vhal.Vhal;

/** 0.6.1: "Stop charging" by hand (the desktop shortcut, the unlock button), and how the charge limit lives with it. */
public class ManualStopTest {
    static final long DAY = 86_400_000L;

    ChargeLimiterTest.Car car;
    ChargeLimiter.Config cfg;
    ChargeLimiter.Saved saved;

    @Before public void setUp() {
        car = new ChargeLimiterTest.Car();
        cfg = new ChargeLimiter.Config();
        cfg.sendStop = true;
        saved = new ChargeLimiter.Saved();
        saved.baselineAt = car.wall;
        start();
    }

    void start() {
        car.limiter = new ChargeLimiter(car, cfg, saved);
        car.limiter.onConnected();
    }

    void pluggedInCharging(float soc, float kw) {
        car.soc(soc);
        car.plug(Vhal.PLUG_CONNECTED);
        car.charging(kw);
    }

    /** What the real car did after the stop: charge state 25, and no zeros. */
    void carStopsLikeOn16Dec() { car.i(Vhal.CHARGE_STATE, 0); car.i(Vhal.AC_CHARGE_SWITCH, 1); car.i(Vhal.CHARGE_STATE, ChargeLimiter.CS_STOPPED_BY_REQUEST); }

    @Test public void stops_when_plugged_in_and_charging_and_says_so() {
        pluggedInCharging(70f, 7f);
        car.pass(20_000);
        assertEquals(ChargeLimiter.M_SENT, car.limiter.manualStop("the desktop shortcut"));
        assertEquals(1, car.stops);
        assertEquals("manual-stop", car.limiter.status().state);
        assertTrue(car.logged("MANUAL STOP sent (the desktop shortcut)"));
        assertTrue(saved.manualStopAt != 0);
        carStopsLikeOn16Dec();
        car.pass(1000);
        assertTrue(car.logged("the car stopped charging after the manual stop"));
        assertFalse("charging no longer shown (old values do not count)", car.limiter.status().charging);
    }

    /** Seen on the emulator: the plug-in came with an old 80 %, then 70 %; the stop must not read that as a drive. */
    @Test public void a_higher_level_earlier_in_the_plug_in_does_not_end_the_stop() {
        car.soc(80f);
        car.plug(Vhal.PLUG_CONNECTED);
        car.soc(70f);
        car.charging(7f);
        car.pass(10_000);
        assertEquals(ChargeLimiter.M_SENT, car.limiter.manualStop("t"));
        car.pass(1000);
        assertEquals("manual-stop", car.limiter.status().state);
        assertTrue(saved.manualStopAt != 0);
        assertFalse(car.logged("the car was driven"));
    }

    @Test public void not_charging_or_not_plugged_or_no_car_sends_nothing() {
        car.soc(70f);
        car.plug(Vhal.PLUG_NOT_CONNECTED);
        assertEquals(ChargeLimiter.M_NOT_PLUGGED, car.limiter.manualStop("t"));
        car.plug(Vhal.PLUG_CONNECTED);
        car.notCharging();
        assertEquals(ChargeLimiter.M_NOT_CHARGING, car.limiter.manualStop("t"));
        car.limiter.onDisconnected();
        assertEquals(ChargeLimiter.M_NO_CAR, car.limiter.manualStop("t"));
        assertEquals(0, car.stops);
    }

    @Test public void stopped_in_the_car_with_old_values_left_counts_as_not_charging() {
        pluggedInCharging(70f, 7f);
        car.pass(5_000);
        car.i(Vhal.CHARGE_STATE, ChargeLimiter.CS_STOPPED_BY_REQUEST);   // the driver stopped it in the car: no zeros come
        car.pass(5_000);
        assertEquals(ChargeLimiter.M_NOT_CHARGING, car.limiter.manualStop("t"));
        assertEquals(0, car.stops);
        car.charging(7f);    // 0.8.4: new power values after the 25 are not charging (the car re-sends its old ones)
        assertEquals(ChargeLimiter.M_NOT_CHARGING, car.limiter.manualStop("t"));
        car.i(Vhal.CHARGE_STATE, 2);    // the car's own "charging" is
        assertEquals(ChargeLimiter.M_SENT, car.limiter.manualStop("t"));
    }

    @Test public void a_second_tap_says_already_stopped() {
        pluggedInCharging(70f, 7f);
        car.limiter.manualStop("t");
        carStopsLikeOn16Dec();
        car.pass(10_000);
        assertEquals(ChargeLimiter.M_ALREADY, car.limiter.manualStop("t"));
        assertEquals(1, car.stops);
    }

    @Test public void dc_is_left_alone() {
        pluggedInCharging(50f, 80f);
        assertEquals(ChargeLimiter.M_DC, car.limiter.manualStop("t"));
        assertEquals(0, car.stops);
    }

    @Test public void sent_even_with_the_limit_off_and_without_really_send() {
        cfg.enabled = false;
        cfg.sendStop = false;
        start();
        pluggedInCharging(70f, 7f);
        car.pass(5_000);
        assertEquals("off", car.limiter.status().state);
        assertEquals(ChargeLimiter.M_SENT, car.limiter.manualStop("t"));
        assertEquals(1, car.stops);
        assertEquals("manual-stop", car.limiter.status().state);
        assertTrue(car.logged("although \"Really send the stop\" is off"));
    }

    @Test public void the_limit_does_not_act_on_a_manual_stop_no_restop_no_wakeups() {
        pluggedInCharging(97.5f, 7f);
        car.limiter.manualStop("t");
        carStopsLikeOn16Dec();
        car.soc(98.0f);       // even at the limit
        car.pass(3_600_000);
        assertEquals("only the manual stop", 1, car.stops);
        assertEquals("manual-stop", car.limiter.status().state);
        assertFalse("no wake-ups for a stopped plug-in", car.limiter.watching());
        assertEquals(-1, car.limiter.etaMs());
    }

    @Test public void stays_stopped_until_unplugged_and_the_next_plug_in_is_normal() {
        pluggedInCharging(70f, 7f);
        car.limiter.manualStop("t");
        carStopsLikeOn16Dec();
        car.pass(600_000);
        assertEquals("manual-stop", car.limiter.status().state);
        car.plug(Vhal.PLUG_NOT_CONNECTED);
        car.pass(ChargeLimiter.UNPLUG_HOLD_MS + 2000);
        assertTrue(car.logged("it had been stopped by hand"));
        assertEquals(0, saved.manualStopAt);
        // the next plug-in: the limit stops at 98 % as always
        car.i(Vhal.CHARGE_STATE, 2);
        pluggedInCharging(97f, 7f);
        car.pass(10_000);
        assertEquals("charging-to-limit", car.limiter.status().state);
        car.soc(98f);
        car.pass(20_000);
        assertEquals(2, car.stops);
        assertEquals("stopped", car.limiter.status().state);
    }

    @Test public void survives_a_restart_of_the_app() {
        pluggedInCharging(70f, 7f);
        car.limiter.manualStop("t");
        carStopsLikeOn16Dec();
        car.pass(10_000);
        start();               // the head unit restarted: the same saved state, the car's last values again
        pluggedInCharging(70f, 7f);
        car.i(Vhal.CHARGE_STATE, ChargeLimiter.CS_STOPPED_BY_REQUEST);
        car.pass(60_000);
        assertEquals("manual-stop", car.limiter.status().state);
        assertEquals(1, car.stops);
    }

    @Test public void started_again_in_the_car_hands_the_plug_in_back_to_the_limit() {
        pluggedInCharging(90f, 7f);
        car.limiter.manualStop("t");
        carStopsLikeOn16Dec();
        car.pass(60_000);
        car.i(Vhal.CHARGE_STATE, 2);
        car.charging(7f);          // the driver starts it again in the car
        car.pass(2_000);
        assertTrue(car.logged("charging started again after the manual stop"));
        assertEquals(0, saved.manualStopAt);
        assertEquals("charging-to-limit", car.limiter.status().state);
        car.soc(98f);
        car.pass(20_000);
        assertEquals("the limit stops it there", 2, car.stops);
    }

    @Test public void not_confirmed_hands_back_to_the_limit() {
        pluggedInCharging(90f, 7f);
        car.limiter.manualStop("t");
        for (int i = 0; i < 130; i++) { car.charging(7f); car.pass(1000); }    // the car goes on charging
        assertTrue(car.logged("NOT CONFIRMED: 120 s after the manual stop"));
        assertEquals(0, saved.manualStopAt);
        assertEquals(1, car.stops);
    }

    @Test public void a_full_charge_that_was_due_stays_due() {
        saved.baselineAt = car.wall - 40 * DAY;     // the last 100 % 40 days ago: this plug-in runs to 100 %
        start();
        pluggedInCharging(85f, 7f);
        car.pass(5_000);
        assertEquals("to-full", car.limiter.status().state);
        assertEquals(ChargeLimiter.M_SENT, car.limiter.manualStop("t"));
        assertTrue(car.logged("the full charge stays owed"));
        carStopsLikeOn16Dec();
        car.pass(30_000);
        assertEquals("manual-stop", car.limiter.status().state);
        assertEquals(0, saved.lastFullAt);
        car.plug(Vhal.PLUG_NOT_CONNECTED);
        car.pass(ChargeLimiter.UNPLUG_HOLD_MS + 2000);
        car.i(Vhal.CHARGE_STATE, 2);
        pluggedInCharging(86f, 7f);
        car.pass(5_000);
        assertEquals("the next plug-in runs to 100 % again", "to-full", car.limiter.status().state);
    }

    @Test public void restarted_in_the_car_during_a_full_charge_goes_on_to_100() {
        cfg.fullNext = true;
        start();
        pluggedInCharging(95f, 7f);
        car.pass(5_000);
        car.limiter.manualStop("t");
        carStopsLikeOn16Dec();
        car.pass(30_000);
        car.i(Vhal.CHARGE_STATE, 2);
        car.charging(7f);
        car.pass(2_000);
        car.soc(98.5f);
        car.pass(60_000);
        assertEquals("to-full", car.limiter.status().state);
        assertEquals("not stopped at the limit: still a charge to 100 %", 1, car.stops);
    }

    @Test public void a_drive_without_seeing_the_unplug_ends_it() {
        cfg.enabled = false;
        start();
        pluggedInCharging(80f, 7f);
        car.limiter.manualStop("t");
        carStopsLikeOn16Dec();
        car.pass(10_000);
        car.soc(75f);           // driven while the head unit was not looking
        car.pass(1_000);
        assertEquals(0, saved.manualStopAt);
        assertTrue(car.logged("the car was driven"));
    }

    // ------------------------------------------------------------------ resume and the desktop icon's toggle

    @Test public void resume_after_a_manual_stop_sends_the_start_and_hands_back_to_the_limit() {
        pluggedInCharging(80f, 7f);
        car.limiter.manualStop("the desktop shortcut");
        carStopsLikeOn16Dec();
        car.pass(30_000);
        assertTrue(car.limiter.status().canResume);
        assertEquals("the desktop shortcut", car.limiter.status().manualStopBy);
        assertEquals(ChargeLimiter.M_RESUMED, car.limiter.resume("the Resume button"));
        assertEquals(1, car.starts);
        assertEquals(0, saved.manualStopAt);
        assertTrue(car.logged("RESUME sent (the Resume button)"));
        car.pass(20);     // the car answers at once (seen on the emulator): that counts, it is not an old value
        car.i(Vhal.CHARGE_STATE, 2);
        car.charging(7f);
        car.pass(10_000);
        assertTrue(car.logged("charging again after the resume"));
        car.soc(98f);
        car.pass(20_000);
        assertEquals("the limit stops it there as usual", 2, car.stops);
    }

    /** 31 Dec 2026: Home Assistant had paused, the plug had no power; the top bar's icon was tapped twice, 1.2 s apart. */
    @Test public void two_taps_while_home_assistant_paused_leave_it_paused() {
        pluggedInCharging(61f, 1.5f);
        car.limiter.manualStop(ChargeStatus.HA);
        car.i(Vhal.CHARGE_STATE, 0);
        car.pass(60_000);
        assertEquals("paused", ChargeStatus.of(car.limiter.status()));
        assertEquals(ChargeLimiter.M_RESUMED, car.limiter.button("the top bar"));
        car.pass(1_200);
        assertEquals(ChargeLimiter.M_SENT, car.limiter.button("the top bar"));
        assertEquals("the stop still goes out", 2, car.stops);
        car.pass(20_000);
        assertEquals("paused", ChargeStatus.of(car.limiter.status()));
        assertEquals(ChargeStatus.HA, saved.manualStopBy);
        assertTrue(car.logged("this stop only takes that start back"));
    }

    @Test public void a_stop_once_the_car_charges_again_is_the_persons() {
        pluggedInCharging(61f, 1.5f);
        car.limiter.manualStop(ChargeStatus.HA);
        car.i(Vhal.CHARGE_STATE, 0);
        car.pass(60_000);
        car.limiter.button("the top bar");
        car.pass(3_000);
        car.i(Vhal.CHARGE_STATE, 2);
        car.charging(1.5f);
        car.pass(10_000);
        assertEquals(ChargeLimiter.M_SENT, car.limiter.button("the top bar"));
        car.i(Vhal.CHARGE_STATE, 0);
        car.pass(5_000);
        assertEquals("stopped", ChargeStatus.of(car.limiter.status()));
        assertEquals("the top bar", saved.manualStopBy);
    }

    @Test public void home_assistants_own_stop_after_a_persons_start_is_a_pause() {
        pluggedInCharging(61f, 1.5f);
        car.limiter.manualStop("the top bar");
        car.i(Vhal.CHARGE_STATE, 0);
        car.pass(60_000);
        car.limiter.button("the top bar");
        car.pass(2_000);
        car.limiter.manualStop(ChargeStatus.HA);
        car.pass(5_000);
        assertEquals("paused", ChargeStatus.of(car.limiter.status()));
    }

    @Test public void resume_without_a_manual_stop_does_nothing() {
        pluggedInCharging(80f, 7f);
        assertEquals(ChargeLimiter.M_NOTHING_TO_RESUME, car.limiter.resume("t"));
        // nor after the limit's own stop: that is not "stopped by hand"
        car.soc(98f);
        car.pass(20_000);
        assertEquals(1, car.stops);
        assertEquals(ChargeLimiter.M_NOTHING_TO_RESUME, car.limiter.resume("t"));
        assertEquals(0, car.starts);
        assertFalse(car.limiter.status().canResume);
    }

    @Test public void resume_needs_the_plug() {
        pluggedInCharging(80f, 7f);
        car.limiter.manualStop("t");
        carStopsLikeOn16Dec();
        car.plug(Vhal.PLUG_NOT_CONNECTED);
        car.pass(2_000);
        assertEquals(ChargeLimiter.M_NOT_PLUGGED, car.limiter.resume("t"));
        assertEquals(0, car.starts);
    }

    @Test public void resume_not_followed_by_charging_is_logged() {
        pluggedInCharging(80f, 7f);
        car.limiter.manualStop("t");
        carStopsLikeOn16Dec();
        car.pass(10_000);
        car.limiter.resume("t");
        car.pass(ChargeLimiter.RESUME_CONFIRM_MS + 2000);
        assertTrue(car.logged("NOT CONFIRMED: no new charging value 120 s after the resume"));
    }

    @Test public void the_icon_toggles_stop_resume_stop() {
        pluggedInCharging(80f, 7f);
        car.pass(5_000);
        assertEquals(ChargeLimiter.M_SENT, car.limiter.toggle("icon"));
        carStopsLikeOn16Dec();
        car.pass(10_000);
        assertEquals(ChargeLimiter.M_RESUMED, car.limiter.toggle("icon"));
        car.i(Vhal.CHARGE_STATE, 2);
        car.charging(7f);
        car.pass(10_000);
        assertEquals(ChargeLimiter.M_SENT, car.limiter.toggle("icon"));
        assertEquals(2, car.stops);
        assertEquals(1, car.starts);
    }

    @Test public void the_icon_when_not_charging_and_not_stopped_by_hand_says_not_charging() {
        car.soc(80f);
        car.plug(Vhal.PLUG_CONNECTED);
        car.notCharging();
        assertEquals(ChargeLimiter.M_NOT_CHARGING, car.limiter.toggle("icon"));
        assertEquals(0, car.starts);
        assertEquals(0, car.stops);
    }

    @Test public void the_icon_resumes_also_after_a_restart_of_the_app() {
        pluggedInCharging(80f, 7f);
        car.limiter.manualStop("the unlock button");
        carStopsLikeOn16Dec();
        car.pass(10_000);
        start();
        pluggedInCharging(80f, 7f);      // the car's last values again, from before the stop
        car.pass(10_000);
        assertEquals(ChargeLimiter.M_RESUMED, car.limiter.toggle("icon"));
    }
}
