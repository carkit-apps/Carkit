package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import dev.ex5.carkit.charge.ChargeLimiter;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;

/** The charge limit's rules, run against a pretend car and a clock the test moves. */
public class ChargeLimiterTest {
    static final long DAY = 86_400_000L;

    static final class Car implements ChargeLimiter.Host {
        long wall = 1_800_000_000_000L, elapsed = 1_000_000;
        int stops, saves, fullNextCleared;
        boolean sendWorks = true;
        final List<String> log = new ArrayList<>();
        ChargeLimiter limiter;

        @Override public long wall() { return wall; }
        @Override public long elapsed() { return elapsed; }
        @Override public boolean sendStop() { if (!sendWorks) return false; stops++; return true; }
        int starts;
        @Override public boolean sendStart() { if (!sendWorks) return false; starts++; return true; }
        @Override public void log(String line) { log.add(line); }
        @Override public void save(ChargeLimiter.Saved saved) { saves++; }
        @Override public void clearFullNext() { fullNextCleared++; }

        /** Lets time pass, with the limiter looked at every second (the app does it every 5 s). */
        void pass(long ms) {
            for (long t = 0; t < ms; t += 1000) { wall += 1000; elapsed += 1000; limiter.tick(); }
        }

        void f(int prop, float value) {
            Proto.PropValue v = new Proto.PropValue();
            v.prop = prop;
            v.floats.add(value);
            limiter.onValue(v);
        }

        void i(int prop, int value) {
            Proto.PropValue v = new Proto.PropValue();
            v.prop = prop;
            v.ints.add(value);
            limiter.onValue(v);
        }

        void soc(float pct) { f(Vhal.SOC_PCT, pct); }
        void plug(int state) { i(Vhal.PLUG_STATE, state); }
        void charging(float kw) { f(Vhal.CHARGE_POWER_KW, kw); f(Vhal.CHARGE_WORK_CURRENT, kw * 1000f / 230f); i(Vhal.AC_CHARGE_SWITCH, 1); }
        void notCharging() { f(Vhal.CHARGE_POWER_KW, 0f); f(Vhal.CHARGE_WORK_CURRENT, 0f); }
        /** What a car does with the stop. */
        void obeyStop() { i(Vhal.AC_CHARGE_SWITCH, 0); notCharging(); }
        boolean logged(String part) { for (String l : log) if (l.contains(part)) return true; return false; }
    }

    Car car;
    ChargeLimiter.Config cfg;
    ChargeLimiter.Saved saved;

    @Before public void setUp() {
        car = new Car();
        cfg = new ChargeLimiter.Config();
        cfg.sendStop = true;              // these tests are about the rules with the stop switched on (off by default: see below)
        saved = new ChargeLimiter.Saved();
        saved.baselineAt = car.wall;      // installed just now: no full charge is due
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

    @Test public void stopsOnceWhenTheLimitIsCrossed() {
        pluggedInCharging(97.0f, 6.9f);
        car.pass(60_000);
        assertEquals(0, car.stops);
        assertEquals("charging-to-limit", car.limiter.status().state);
        car.soc(98.0f);
        car.pass(ChargeLimiter.REACH_HOLD_MS - 2000);
        assertEquals("not before the limit has held", 0, car.stops);
        assertEquals("holding", car.limiter.status().state);
        car.pass(4000);
        assertEquals(1, car.stops);
        car.obeyStop();
        car.soc(98.1f);
        car.pass(3_600_000);
        assertEquals(1, car.stops);
        assertEquals("stopped", car.limiter.status().state);
        assertTrue(car.logged("the car stopped charging"));
        assertEquals(98.0f, saved.stopSoc, 0.001f);
    }

    @Test public void nothingWhenNotPluggedIn() {
        car.soc(99.0f);
        car.plug(Vhal.PLUG_NOT_CONNECTED);
        car.charging(6.9f);     // even with values that look like charging
        car.pass(120_000);
        assertEquals(0, car.stops);
        assertEquals("unplugged", car.limiter.status().state);
    }

    @Test public void nothingWhenThePlugIsNotKnown() {
        car.soc(99.0f);
        car.charging(6.9f);
        car.pass(120_000);
        assertEquals(0, car.stops);
        car.plug(0);            // Custom Profiles reads 0 as not connected too
        car.pass(120_000);
        assertEquals(0, car.stops);
    }

    @Test public void nothingWhenSwitchedOff() {
        cfg.enabled = false;
        start();
        pluggedInCharging(99.0f, 6.9f);
        car.pass(120_000);
        assertEquals(0, car.stops);
        assertEquals("off", car.limiter.status().state);
        cfg.enabled = true;
        car.limiter.setConfig(cfg);
        car.pass(30_000);
        assertEquals("switched on at the limit: it stops", 1, car.stops);
    }

    @Test public void limit100NeverStops() {
        cfg.limitPct = 100;
        start();
        pluggedInCharging(100.0f, 3.0f);
        car.pass(600_000);
        assertEquals(0, car.stops);
        assertEquals("no-limit", car.limiter.status().state);
    }

    @Test public void aValueThatJittersAroundTheLimitStillStopsOnce() {
        pluggedInCharging(97.9f, 6.9f);
        for (int n = 0; n < 12; n++) {
            car.soc(n % 2 == 0 ? 98.0f : 97.8f);    // dips of less than 0.3 below the limit
            car.pass(2000);
        }
        assertEquals(1, car.stops);
    }

    @Test public void aRealDropBelowTheLimitRestartsTheWait() {
        pluggedInCharging(98.0f, 6.9f);
        car.pass(10_000);
        car.soc(97.5f);
        car.pass(10_000);
        assertEquals(0, car.stops);
        car.soc(98.0f);
        car.pass(10_000);
        assertEquals(0, car.stops);
        car.pass(6_000);
        assertEquals(1, car.stops);
    }

    @Test public void chargingAgainAtTheLimit_isStoppedAgain_atMost5Times_thenANewPlugInStartsTheCountAgain() {
        pluggedInCharging(98.0f, 6.9f);
        car.pass(20_000);
        assertEquals(1, car.stops);
        car.obeyStop();
        for (int k = 1; k <= 7; k++) {
            car.pass(120_000);
            car.charging(6.9f);             // the car (or the driver) starts it again, at the limit
            car.pass(1000);
            car.obeyStop();
        }
        assertEquals("the first stop and 5 re-stops", 1 + ChargeLimiter.MAX_RESTOPS, car.stops);
        assertTrue(car.logged("STOP sent again (re-stop 1 of at most 5"));
        assertTrue(car.logged("STOP sent again (re-stop 5 of at most 5"));
        assertTrue(car.logged("NOT stopped again"));
        assertFalse(car.logged("started by hand"));
        car.pass(120_000);
        car.charging(6.9f);
        car.pass(1000);
        assertEquals("stop-cap", car.limiter.status().state);
        assertEquals(1 + ChargeLimiter.MAX_RESTOPS, car.stops);

        car.notCharging();
        car.plug(Vhal.PLUG_NOT_CONNECTED);  // unplugged, then plugged in again above the limit
        car.pass(ChargeLimiter.UNPLUG_HOLD_MS + 2000);
        car.plug(Vhal.PLUG_CONNECTED);
        car.charging(6.9f);
        car.pass(20_000);
        assertEquals("a new plug-in is stopped again", 2 + ChargeLimiter.MAX_RESTOPS, car.stops);
    }

    @Test public void aBlinkOfThePlugStateIsNotAnUnplug() {
        pluggedInCharging(98.0f, 6.9f);
        car.pass(20_000);
        assertEquals(1, car.stops);
        car.obeyStop();
        car.plug(Vhal.PLUG_NOT_CONNECTED);
        car.pass(3000);
        car.plug(Vhal.PLUG_CONNECTED);
        car.charging(6.9f);
        car.pass(60_000);
        assertEquals("charging again at the limit: a re-stop, not a new plug-in", 2, car.stops);
        assertFalse(car.logged("plug-in over"));
        assertTrue(car.logged("re-stop 1 of"));
    }

    @Test public void aStopSurvivesARestartOfTheHeadUnit() {
        pluggedInCharging(98.0f, 6.9f);
        car.pass(20_000);
        assertEquals(1, car.stops);
        start();                            // the app starts again with what it saved; the driver restarted charging
        pluggedInCharging(98.4f, 6.9f);
        car.pass(600_000);
        assertEquals(1, car.stops);
        assertEquals("stopped", car.limiter.status().state);
    }

    @Test public void aLowerBatteryAfterAStopMeansANewPlugIn() {
        pluggedInCharging(98.0f, 6.9f);
        car.pass(20_000);
        assertEquals(1, car.stops);
        start();                            // the head unit slept through the unplug and the drive
        car.soc(71.0f);
        car.plug(Vhal.PLUG_CONNECTED);
        car.charging(6.9f);
        car.pass(60_000);
        assertEquals(1, car.stops);
        assertEquals("charging-to-limit", car.limiter.status().state);
        car.soc(98.0f);
        car.pass(20_000);
        assertEquals(2, car.stops);
    }

    @Test public void aDueFullChargeIsNotStoppedAndIsRemembered() {
        saved.lastFullAt = car.wall - 31 * DAY;
        start();
        pluggedInCharging(97.0f, 6.9f);
        car.pass(10_000);
        assertEquals("to-full", car.limiter.status().state);
        assertEquals(ChargeLimiter.EXEMPT_DUE, saved.exempt);
        car.soc(98.5f);
        car.pass(600_000);
        car.soc(100.0f);
        car.pass(60_000);
        assertEquals(0, car.stops);
        assertEquals("the date of the full charge", car.wall, saved.lastFullAt, 60_000);
        assertEquals(ChargeLimiter.EXEMPT_FULL, saved.exempt);
        car.charging(1.5f);                 // balancing at 100 %: still the same plug-in, still not stopped
        car.pass(3_600_000);
        assertEquals(0, car.stops);

        car.notCharging();
        car.plug(Vhal.PLUG_NOT_CONNECTED);
        car.pass(20_000);
        car.soc(98.2f);
        car.plug(Vhal.PLUG_CONNECTED);      // the next plug-in is stopped again
        car.charging(6.9f);
        car.pass(20_000);
        assertEquals(1, car.stops);
    }

    @Test public void aFreshInstallCountsFromTheInstallDate() {
        pluggedInCharging(98.0f, 6.9f);     // installed today, no 100 % seen: not due
        car.pass(20_000);
        assertEquals(1, car.stops);

        setUp();
        saved.baselineAt = car.wall - 30 * DAY;   // installed 30 days ago, never a 100 %: due
        start();
        pluggedInCharging(98.0f, 6.9f);
        car.pass(120_000);
        assertEquals(0, car.stops);
        assertEquals("to-full", car.limiter.status().state);
    }

    @Test public void fullChargesCanBeSwitchedOff() {
        cfg.fullEveryDays = 0;
        saved.lastFullAt = car.wall - 400 * DAY;
        start();
        pluggedInCharging(98.0f, 6.9f);
        car.pass(20_000);
        assertEquals(1, car.stops);
    }

    @Test public void chargeTo100NextTimeWorksOnce() {
        cfg.fullNext = true;
        start();
        pluggedInCharging(97.0f, 6.9f);
        car.soc(98.5f);
        car.pass(120_000);
        assertEquals(0, car.stops);
        assertEquals(ChargeLimiter.EXEMPT_ONCE, saved.exempt);
        car.soc(99.7f);
        car.pass(ChargeLimiter.FULL_HOLD_MS + 2000);
        assertEquals(1, car.fullNextCleared);
        assertEquals(car.wall, saved.lastFullAt, 60_000);
        car.pass(600_000);
        assertEquals("the same plug-in stays unstopped", 0, car.stops);

        cfg.fullNext = false;               // what the app's settings now say
        car.limiter.setConfig(cfg);
        car.pass(60_000);
        assertEquals("also after another setting is touched", 0, car.stops);

        car.notCharging();
        car.plug(Vhal.PLUG_NOT_CONNECTED);
        car.pass(20_000);
        car.soc(98.0f);
        car.plug(Vhal.PLUG_CONNECTED);
        car.charging(6.9f);
        car.pass(20_000);
        assertEquals(1, car.stops);
    }

    @Test public void chargeTo100NextTimeTakenBackStopsAgain() {
        cfg.fullNext = true;
        start();
        pluggedInCharging(98.3f, 6.9f);
        car.pass(60_000);
        assertEquals(0, car.stops);
        cfg.fullNext = false;
        car.limiter.setConfig(cfg);
        car.pass(20_000);
        assertEquals(1, car.stops);
    }

    @Test public void anUnfinishedFullChargeStaysOwed() {
        cfg.fullNext = true;
        start();
        pluggedInCharging(90.0f, 6.9f);
        car.pass(60_000);
        car.notCharging();
        car.plug(Vhal.PLUG_NOT_CONNECTED);  // unplugged at 90 %
        car.pass(20_000);
        assertEquals("", saved.exempt);
        assertEquals(0, car.fullNextCleared);
        pluggedInCharging(98.5f, 6.9f);     // the next one still runs to 100 %
        car.pass(120_000);
        assertEquals(0, car.stops);
    }

    @Test public void dcChargingIsLeftAlone() {
        pluggedInCharging(98.0f, 80.0f);
        car.pass(120_000);
        assertEquals(0, car.stops);
        assertEquals("dc", car.limiter.status().state);
        assertTrue(car.logged("DC charger"));
    }

    @Test public void atTheLimitButNotChargingSendsNothingUntilChargingStarts() {
        car.soc(99.0f);
        car.plug(Vhal.PLUG_CONNECTED);
        car.notCharging();
        car.i(Vhal.AC_CHARGE_SWITCH, 1);
        car.pass(600_000);
        assertEquals(0, car.stops);
        assertEquals("at-limit-not-charging", car.limiter.status().state);
        car.charging(6.9f);                 // a scheduled charge begins
        car.pass(5000);
        assertEquals(1, car.stops);
    }

    /** As read on the car: plug 18, charge state 2, 1.6 kW, 90.7 %, and the switch reading 0. */
    @Test public void theSwitchReadingZeroWhileCharging_isNotTakenForStopped_theStopIsStillSent() {
        cfg.limitPct = 90;
        start();
        car.soc(90.7f);
        car.plug(18);
        car.i(Vhal.CHARGE_STATE, 2);
        car.f(Vhal.CHARGE_POWER_KW, 1.6f);
        car.f(Vhal.CHARGE_WORK_CURRENT, 7.0f);
        car.i(Vhal.AC_CHARGE_SWITCH, 0);
        car.pass(20_000);
        assertEquals(1, car.stops);
        assertTrue(car.logged("the AC charging switch reads 0 while the car is charging"));
        assertFalse("the switch is not reported as \"stopped\"", car.logged("(stopped)"));
    }

    @Test public void theSwitchGoingToZeroAfterTheStop_isNotAConfirmation_onlyThePowerIs() {
        pluggedInCharging(98.0f, 6.9f);
        car.pass(20_000);
        assertEquals(1, car.stops);
        car.i(Vhal.AC_CHARGE_SWITCH, 0);     // the switch follows the write, the power does not
        for (int k = 0; k < 3; k++) { car.pass(50_000); car.charging(6.9f); car.i(Vhal.AC_CHARGE_SWITCH, 0); }   // new charging values keep coming
        car.pass(ChargeLimiter.CONFIRM_MS);
        assertFalse(car.logged("the car stopped charging"));
        assertTrue(car.logged("NOT CONFIRMED"));
        assertEquals(1, car.stops);
    }

    /** 0.8.4: with the charge state known, it confirms the stop (any value but 1 and 2), and the log names it before and after. */
    @Test public void theConfirmationComesFromTheChargeState_andLogsTheChargeStateBeforeAndAfter() {
        pluggedInCharging(98.0f, 6.9f);
        car.i(Vhal.CHARGE_STATE, 2);
        car.pass(20_000);
        assertEquals(1, car.stops);
        car.i(Vhal.CHARGE_STATE, 3);
        car.pass(5000);
        assertTrue(car.logged("charge state 3; charge state at the stop 2): charge state 3, the car's \"not known, taken as not charging\""));
    }

    /** Without a charge state the power still confirms it, as before 0.8.4. */
    @Test public void withoutAChargeState_theConfirmationComesFromThePower() {
        pluggedInCharging(98.0f, 6.9f);
        car.pass(20_000);
        assertEquals(1, car.stops);
        car.notCharging();
        car.pass(5000);
        assertTrue(car.logged("the car stopped charging (switch 1, power 0.00 kW, current 0.0 A, charge state ?; charge state at the stop ?): the power and current say so"));
    }

    @Test public void inTestModeTheStopIsNotSent_itIsLoggedOnce() {
        cfg = new ChargeLimiter.Config();     // the defaults
        assertFalse(cfg.sendStop);
        start();
        pluggedInCharging(97.0f, 6.9f);
        car.pass(60_000);
        car.soc(98.0f);
        car.pass(3_600_000);
        assertEquals("nothing is written to the car", 0, car.stops);
        assertEquals("would-stop", car.limiter.status().state);
        assertEquals(1, car.log.stream().filter(l -> l.contains("Carkit WOULD send the stop now")).count());
        assertTrue(car.logged("Not sent: the test mode is on"));
        assertFalse("no more wake-ups for a stop that is not sent", car.limiter.watching());
        cfg.sendStop = true;                   // switched on during the same plug-in
        car.limiter.setConfig(cfg);
        car.pass(5000);
        assertEquals(1, car.stops);
        assertTrue(car.logged("setting: really send the stop ON"));
    }

    @Test public void aPlugStateItDoesNotKnowCountsAsPluggedIn() {
        car.soc(98.0f);
        car.plug(19);
        car.charging(6.9f);
        car.pass(20_000);
        assertEquals(1, car.stops);
    }

    @Test public void aStopThatCannotBeSentIsTriedAgainAndCountsOnce() {
        car.sendWorks = false;
        pluggedInCharging(98.0f, 6.9f);
        car.pass(120_000);
        assertEquals(0, car.stops);
        assertEquals(0, saved.stopAt);
        assertTrue(car.logged("could not be handed to the car"));
        car.sendWorks = true;
        car.pass(5000);
        assertEquals(1, car.stops);
        car.pass(120_000);
        assertEquals(1, car.stops);
    }

    @Test public void nothingIsDecidedOnValuesFromBeforeTheConnectionWasLost() {
        pluggedInCharging(97.9f, 6.9f);
        car.limiter.onDisconnected();
        car.pass(120_000);
        assertEquals("no-vhal", car.limiter.status().state);
        car.limiter.onConnected();
        car.soc(98.5f);                     // plug and charging not heard of again yet
        car.pass(120_000);
        assertEquals(0, car.stops);
        car.plug(Vhal.PLUG_CONNECTED);
        car.charging(6.9f);
        car.pass(20_000);
        assertEquals(1, car.stops);
    }

    @Test public void aStopThatTheCarIgnoresIsReportedAndNotRepeated() {
        pluggedInCharging(98.0f, 6.9f);
        car.pass(20_000);
        assertEquals(1, car.stops);
        for (int k = 0; k < 4; k++) { car.pass(60_000); car.charging(6.9f); }   // the car keeps charging: new values every 60 s
        assertTrue(car.logged("NOT CONFIRMED"));
        for (int k = 0; k < 60; k++) { car.pass(60_000); car.charging(6.9f); }
        assertEquals(1, car.stops);
        assertFalse("a stop that did not work is not \"started by hand\"", car.logged("started by hand"));
    }

    @Test public void estimatesTheTimeToTheLimit() {
        pluggedInCharging(88.0f, 6.022f);
        car.pass(5000);
        // the capacity is the car's own figure; without one, BatteryHealth.FALLBACK_KWH (57.0)
        // 10 % of 57.0 kWh = 5.7 kWh at 6.022 kW = 56.8 min
        assertEquals(57.0f, car.limiter.capacityKwh(), 0.001f);
        assertEquals((long) (5.7 / 6.022 * 3_600_000), car.limiter.etaMs(), 2000);
        // with the car's figure set (as ChargeLimitModule does), 10 % of 60.22 kWh at 6.022 kW = one hour
        car.limiter.setCapacityKwh(60.22f);
        assertEquals(3_600_000, car.limiter.etaMs(), 2000);
        car.limiter.setCapacityKwh(0f);           // not a capacity: ignored
        assertEquals(60.22f, car.limiter.capacityKwh(), 0.001f);
        assertTrue(car.limiter.watching());
        car.soc(98.0f);
        assertEquals(-1, car.limiter.etaMs());
        car.pass(20_000);
        assertFalse("after the stop there is nothing left to wake up for", car.limiter.watching());
    }

    @Test public void reaching100WhileUnpluggedIsRememberedToo() {
        car.plug(Vhal.PLUG_NOT_CONNECTED);
        car.soc(100.0f);
        car.pass(ChargeLimiter.FULL_HOLD_MS + 2000);
        assertEquals(car.wall, saved.lastFullAt, 60_000);
    }

    // ---- the first real stop, (0.4.0 got it wrong from stale values)

    /** As the car did: charge state 0, the switch reading 1, charge state 25, then no power or current value at all. */
    void stopAsOn16Dec() {
        car.soc(97.9f);
        car.plug(18);
        car.i(Vhal.CHARGE_STATE, 2);
        car.f(Vhal.CHARGE_POWER_KW, 1.6f);
        car.f(Vhal.CHARGE_WORK_CURRENT, 7.3f);
        car.i(Vhal.AC_CHARGE_SWITCH, 0);
        car.pass(30_000);
        car.soc(98.0f);
        car.pass(20_000);
        assertEquals(1, car.stops);
        car.i(Vhal.CHARGE_STATE, 0);
        car.i(Vhal.AC_CHARGE_SWITCH, 1);
        car.i(Vhal.CHARGE_STATE, 25);
    }

    @Test public void stop16Dec_chargeState25_noNewValues_isStopped_notNotConfirmed_notByHand() {
        stopAsOn16Dec();
        assertTrue(car.logged("the car stopped charging"));
        assertTrue(car.logged("stopped by request"));
        car.pass(20 * 60_000);
        assertFalse(car.logged("NOT CONFIRMED"));
        assertFalse(car.logged("started by hand"));
        assertTrue(car.logged("10 min after the stop: battery 98.0 % (98.0 % at the stop): not rising"));
        ChargeLimiter.Status st = car.limiter.status();
        assertFalse("the old 1.6 kW is not taken for charging", st.charging);
        assertEquals("stopped", st.state);
        assertEquals(1, car.stops);
    }

    @Test public void stopWithoutState25_noNewValues_isStoppedAfterTheWait() {
        car.soc(98.0f);
        car.plug(18);
        car.f(Vhal.CHARGE_POWER_KW, 1.6f);
        car.f(Vhal.CHARGE_WORK_CURRENT, 7.3f);
        car.pass(20_000);
        assertEquals(1, car.stops);
        car.pass(ChargeLimiter.CONFIRM_MS - 15_000);
        assertFalse(car.logged("the car stopped charging"));
        car.pass(20_000);
        assertTrue(car.logged("no new charging value"));
        assertFalse(car.logged("NOT CONFIRMED"));
    }

    /** 0.8.4: after the 25, new current values alone are not charging (the car sends its old ones again); a charge state 2 is. */
    @Test public void after25_newCurrentValues_areNotChargingAgain_chargeState2_is_stoppedAgain() {
        stopAsOn16Dec();
        car.pass(3 * 60_000);
        car.f(Vhal.CHARGE_WORK_CURRENT, 7.3f);
        car.pass(1000);
        assertFalse(car.logged("charging again after the stop"));
        assertEquals(1, car.stops);
        car.i(Vhal.CHARGE_STATE, 1);
        car.i(Vhal.CHARGE_STATE, 2);
        assertTrue(car.logged("charging again after the stop (charge state 2, the car's \"charging\""));
        assertEquals(2, car.stops);
        assertTrue(car.logged("re-stop 1 of at most 5"));
    }

    /** 0.8.4: with the charge state at 25, a battery reading that rises is not charging; without a charge state it is. */
    @Test public void after25_theBatteryRising_isNotChargingAgain() {
        stopAsOn16Dec();
        car.pass(10 * 60_000);
        car.soc(98.5f);
        car.pass(1000);
        assertEquals(1, car.stops);
        assertFalse(car.logged("charging again"));
    }

    @Test public void withoutAChargeState_theBatteryRisingAboveTheLimit_isChargingAgain_stoppedAgain() {
        car.soc(97.9f);
        car.plug(18);
        car.f(Vhal.CHARGE_POWER_KW, 1.6f);
        car.f(Vhal.CHARGE_WORK_CURRENT, 7.3f);
        car.pass(30_000);
        car.soc(98.0f);
        car.pass(20_000);
        assertEquals(1, car.stops);
        car.pass(ChargeLimiter.CONFIRM_MS + 10_000);
        assertTrue(car.logged("the car stopped charging"));
        car.soc(98.3f);
        car.pass(1000);
        assertEquals(1, car.stops);
        car.soc(98.5f);
        car.pass(1000);
        assertTrue(car.logged("the battery rose to 98.5 %"));
        assertEquals(2, car.stops);
    }

    @Test public void valuesArrivingRightAtTheStop_areNotNewOnes() {
        stopAsOn16Dec();
        car.f(Vhal.CHARGE_POWER_KW, 1.6f);   // in flight with the stop
        car.pass(20 * 60_000);
        assertEquals(1, car.stops);
        assertFalse(car.logged("charging again"));
    }

    // ---- the 2 % hysteresis: Carkit never starts charging; it stops it again near the limit

    @Test public void hysteresis_carTopsUpFrom97_stoppedAgain() {
        stopAsOn16Dec();
        car.pass(30 * 60_000);
        car.soc(97.0f);                      // the battery sank a little while plugged in
        car.pass(60_000);
        car.i(Vhal.CHARGE_STATE, 1);         // the car tops up by itself
        car.i(Vhal.CHARGE_STATE, 2);
        car.f(Vhal.CHARGE_POWER_KW, 1.6f);
        car.f(Vhal.CHARGE_WORK_CURRENT, 7.3f);
        car.pass(1000);
        assertEquals("97 % is at or above 98 - 2: stopped again", 2, car.stops);
        assertTrue(car.logged("at or above the limit - 2.0 % (96.0 %)"));
    }

    @Test public void hysteresis_below96_mayChargeToTheLimit_thenStopped() {
        stopAsOn16Dec();
        car.pass(30 * 60_000);
        car.soc(95.8f);
        car.pass(60_000);
        car.i(Vhal.CHARGE_STATE, 2);
        car.f(Vhal.CHARGE_POWER_KW, 1.6f);
        car.f(Vhal.CHARGE_WORK_CURRENT, 7.3f);
        car.pass(60_000);
        assertEquals("below 96 %: not stopped now", 1, car.stops);
        // 2 % below the plug-in's highest level also counts as a new plug-in (the car may have been driven unseen):
        // either way the car charges to the limit and is stopped there
        assertTrue(car.logged("below the limit - 2.0 % (96.0 %): it may charge to the limit") || car.logged("plug-in over"));
        assertEquals("charging-to-limit", car.limiter.status().state);
        car.soc(97.0f);
        car.pass(60_000);
        assertEquals(1, car.stops);
        car.soc(98.0f);
        car.pass(20_000);
        assertEquals("stopped at the limit again", 2, car.stops);
    }

    @Test public void hysteresis_neverStartsCharging() {
        stopAsOn16Dec();
        car.soc(95.0f);
        car.pass(60 * 60_000);
        assertEquals("nothing is ever sent to start charging, and no stop below the limit", 1, car.stops);
    }

    @Test public void hysteresis_chargeTo100NextTime_isTheOverride() {
        cfg.fullNext = true;
        start();
        pluggedInCharging(98.0f, 6.9f);
        car.pass(60_000);
        car.charging(6.9f);
        car.pass(60_000);
        assertEquals(0, car.stops);
        assertEquals("to-full", car.limiter.status().state);
    }

    @Test public void aNotConfirmedStop_isNotRepeated_byTheHysteresis() {
        pluggedInCharging(98.0f, 6.9f);
        car.pass(20_000);
        for (int k = 0; k < 30; k++) { car.pass(60_000); car.charging(6.9f); }
        assertTrue(car.logged("NOT CONFIRMED"));
        assertEquals(1, car.stops);
    }

    @Test public void restopCount_survivesARestart() {
        pluggedInCharging(98.0f, 6.9f);
        car.pass(20_000);
        car.obeyStop();
        car.pass(120_000);
        car.charging(6.9f);
        car.pass(1000);
        car.obeyStop();
        assertEquals(2, car.stops);
        assertEquals(2, saved.stops);
        start();                             // the head unit restarts
        car.soc(98.0f);
        car.plug(Vhal.PLUG_CONNECTED);
        car.pass(60_000);
        car.charging(6.9f);
        car.pass(1000);
        assertEquals(3, car.stops);
        assertTrue(car.logged("re-stop 2 of at most 5"));
    }
}
