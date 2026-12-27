package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import dev.ex5.carkit.charge.ChargeLimiter;
import dev.ex5.carkit.charge.ChargeNotice;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;

/**
 * 0.8.4: charging is the car's charge state (CHARGE_STATE 0x2140737E: 0 not charging, 1 starting, 2 charging, 25
 * stopped by request), not the power and current it keeps after charging ends. Power and current decide only while the
 * charge state is not known.
 */
public class ChargeStateTest {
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

    ChargeLimiter.Status st() { return car.limiter.status(); }

    void state(int cs) { car.i(Vhal.CHARGE_STATE, cs); }

    /** The values the car kept (the wall socket off): 1.60 kW, 7.3 A, 229 V. */
    void stale() {
        car.f(Vhal.CHARGE_POWER_KW, 1.60f);
        car.f(Vhal.CHARGE_WORK_CURRENT, 7.3f);
        car.f(Vhal.CHARGE_VOLTAGE, 229f);
    }

    // ------------------------------------------------------------------ the state decides

    @Test public void plugged_state0_stale16kW_isNotCharging() {
        car.soc(80f);
        car.plug(Vhal.PLUG_CONNECTED);
        state(0);
        stale();
        car.pass(60_000);
        ChargeLimiter.Status s = st();
        assertFalse("the old 1.6 kW is not charging", s.charging);
        assertEquals("charge state", s.chargingFrom);
        assertEquals("plugged-idle", s.state);
        assertEquals(ChargeLimiter.B_IDLE, s.button);
        assertEquals("no time to the limit without charging", -1, s.etaMs);
        assertEquals(ChargeNotice.K_IDLE, ChargeNotice.of(s, "").kind);
        assertEquals(ChargeLimiter.M_NOT_CHARGING, car.limiter.manualStop("t"));
        assertEquals(0, car.stops);
    }

    @Test public void plugged_state0_stale_atTheLimit_sendsNoStop() {
        car.soc(98.5f);
        car.plug(Vhal.PLUG_CONNECTED);
        state(0);
        stale();
        car.pass(60_000);
        assertEquals("at-limit-not-charging", st().state);
        assertEquals(0, car.stops);
    }

    @Test public void state2_isCharging_evenWithoutPowerValues() {
        car.soc(80f);
        car.plug(Vhal.PLUG_CONNECTED);
        state(2);
        assertTrue(st().charging);
        assertEquals(ChargeLimiter.B_CHARGING, st().button);
        car.notCharging();      // a zero power value does not overrule the car's state
        assertTrue(st().charging);
    }

    @Test public void state1_starting_isNotCharging_then2_is() {
        car.soc(80f);
        car.plug(Vhal.PLUG_CONNECTED);
        state(1);
        stale();
        assertFalse(st().charging);
        assertTrue(car.logged("charge state 1 (starting)"));
        state(2);
        assertTrue(st().charging);
    }

    @Test public void state25_isNotCharging() {
        car.soc(80f);
        car.plug(Vhal.PLUG_CONNECTED);
        car.charging(7f);
        state(25);
        assertFalse(st().charging);
        assertEquals(ChargeLimiter.B_IDLE, st().button);
    }

    @Test public void anOtherValue_isNotCharging() {
        car.soc(80f);
        car.plug(Vhal.PLUG_CONNECTED);
        car.charging(7f);
        state(3);
        assertFalse(st().charging);
        assertTrue(car.logged("charge state 3 (not known, taken as not charging)"));
    }

    @Test public void unknownState_powerDecides() {
        car.soc(80f);
        car.plug(Vhal.PLUG_CONNECTED);
        car.charging(7f);
        assertTrue(st().charging);
        assertEquals("power", st().chargingFrom);
        car.notCharging();
        assertFalse(st().charging);
    }

    @Test public void stateNotAvailable_powerDecidesAgain() {
        car.soc(80f);
        car.plug(Vhal.PLUG_CONNECTED);
        state(0);
        car.charging(7f);
        assertFalse(st().charging);
        Proto.PropValue v = new Proto.PropValue();
        v.prop = Vhal.CHARGE_STATE;
        v.status = 1;        // UNAVAILABLE
        v.ints.add(0);
        car.limiter.onValue(v);
        assertTrue(car.logged("charge state not available"));
        assertEquals("power", st().chargingFrom);
        assertTrue(st().charging);
    }

    @Test public void disconnected_noChargingShown() {
        car.soc(80f);
        car.plug(Vhal.PLUG_CONNECTED);
        state(2);
        car.limiter.onDisconnected();
        assertFalse(st().charging);
        assertEquals("", st().chargingFrom);
    }

    // ------------------------------------------------------------------ the manual stop and the shutdown re-send

    /** Charging, a manual stop, the car's 0 and 25, and at the shutdown the old power and current again. */
    @Test public void shutdownResend_afterManualStop_isNotChargingAgain() {
        car.soc(91f);
        car.plug(18);
        state(2);
        car.i(Vhal.AC_CHARGE_SWITCH, 0);
        car.f(Vhal.CHARGE_VOLTAGE, 229f);
        car.f(Vhal.CHARGE_WORK_CURRENT, 7.2f);
        car.f(Vhal.CHARGE_POWER_KW, 1.50f);
        car.pass(116_000);
        assertEquals(ChargeLimiter.B_CHARGING, st().button);
        assertEquals(ChargeLimiter.M_SENT, car.limiter.manualStop("ADB"));
        car.pass(1000);
        state(0);
        car.i(Vhal.AC_CHARGE_SWITCH, 1);
        state(25);
        car.pass(1000);
        assertTrue(car.logged("the car stopped charging after the manual stop"));
        car.pass(147_000);
        car.f(Vhal.CHARGE_POWER_KW, 1.50f);     // the shutdown: the old values once more
        car.f(Vhal.CHARGE_WORK_CURRENT, 7.4f);
        car.pass(10_000);
        assertFalse(car.logged("charging started again after the manual stop"));
        assertTrue("still stopped by hand", saved.manualStopAt != 0);
        assertEquals("manual-stop", st().state);
        assertFalse(st().charging);
        assertEquals(ChargeLimiter.B_STOPPED, st().button);
        assertEquals(1, car.stops);
    }

    @Test public void shutdownResend_afterARestart_isNotChargingAgain() {
        car.soc(91f);
        car.plug(18);
        state(2);
        car.charging(1.5f);
        car.pass(10_000);
        car.limiter.manualStop("t");
        state(0);
        state(25);
        car.pass(60_000);
        start();               // the head unit restarted
        car.soc(91f);
        car.plug(18);
        state(25);
        stale();
        car.pass(60_000);
        car.charging(1.5f);    // and again
        car.pass(10_000);
        assertFalse(car.logged("charging started again after the manual stop"));
        assertFalse(st().charging);
        assertEquals("manual-stop", st().state);
    }

    @Test public void manualStop_then1then2_isChargingAgain() {
        car.soc(80f);
        car.plug(18);
        state(2);
        car.charging(7f);
        car.pass(10_000);
        car.limiter.manualStop("t");
        state(0);
        state(25);
        car.pass(60_000);
        state(1);
        car.pass(1000);
        assertEquals(ChargeLimiter.B_STOPPED, st().button);
        state(2);
        car.pass(1000);
        assertTrue(car.logged("charging started again after the manual stop (charge state 2"));
        assertEquals(0, saved.manualStopAt);
        assertTrue(st().charging);
    }

    @Test public void manualStop_stateStays2_notConfirmed() {
        car.soc(80f);
        car.plug(18);
        state(2);
        car.pass(10_000);
        car.limiter.manualStop("t");
        car.pass(ChargeLimiter.CONFIRM_MS + 2000);
        assertTrue(car.logged("NOT CONFIRMED: 120 s after the manual stop the car still reports charge state 2"));
        assertEquals(0, saved.manualStopAt);
        assertTrue(st().charging);
    }

    @Test public void manualStop_unknownState_freshPowerIsNotChargingAgain_aRisingBatteryIs() {
        car.soc(80f);
        car.plug(18);
        car.charging(7f);
        car.pass(10_000);
        car.limiter.manualStop("t");
        car.notCharging();
        car.pass(10_000);
        assertTrue(car.logged("the car stopped charging after the manual stop"));
        car.pass(60_000);
        car.charging(7f);      // power values with no charge state: never "started again"
        car.pass(10_000);
        assertTrue(saved.manualStopAt != 0);
        assertFalse(st().charging);
        car.soc(81.2f);        // the battery rises: that is real
        car.pass(1000);
        assertTrue(car.logged("charging started again after the manual stop (the battery rose"));
        assertEquals(0, saved.manualStopAt);
    }

    @Test public void resume_confirmedBy2() {
        car.soc(80f);
        car.plug(18);
        state(2);
        car.pass(10_000);
        car.limiter.manualStop("t");
        state(25);
        car.pass(10_000);
        assertEquals(ChargeLimiter.M_RESUMED, car.limiter.resume("t"));
        car.pass(1000);
        car.charging(1.5f);    // power alone does not confirm it while the state says 25
        car.pass(1000);
        assertFalse(car.logged("charging again after the resume"));
        state(1);
        state(2);
        car.pass(1000);
        assertTrue(car.logged("charging again after the resume"));
    }

    // ------------------------------------------------------------------ the limit's own stop

    @Test public void limitStop_confirmedBy25_staleResend_noReStop() {
        car.soc(98.2f);
        car.plug(18);
        state(2);
        car.charging(1.6f);
        car.pass(20_000);
        assertEquals(1, car.stops);
        state(0);
        state(25);
        car.pass(1000);
        assertTrue(car.logged("the car stopped charging"));
        car.pass(300_000);
        car.charging(1.6f);    // a re-send of the old values
        car.pass(30_000);
        assertEquals("no re-stop on old values", 1, car.stops);
        assertFalse(st().charging);
        state(1);
        state(2);              // started in the car
        car.pass(1000);
        assertTrue(car.logged("charging again after the stop (charge state 2"));
        assertEquals("re-stopped at the limit", 2, car.stops);
    }

    @Test public void limitStop_confirmedBy0() {
        car.soc(98.2f);
        car.plug(18);
        state(2);
        car.pass(20_000);
        assertEquals(1, car.stops);
        state(0);
        car.pass(1000);
        assertTrue(car.logged("the car stopped charging"));
        assertTrue(car.logged("charge state 0, the car's \"not charging\""));
    }
}
