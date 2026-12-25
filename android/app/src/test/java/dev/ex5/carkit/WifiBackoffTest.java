package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

import dev.ex5.carkit.wifi.WifiRules;

/**
 * 0.6.4: "Wi-Fi on while charging at home" never gives up while plugged in at home (car log: the car
 * switched Wi-Fi off six times in 2.5 minutes after the plug-in, 0.6.0 stopped after five and the head unit was off the
 * home Wi-Fi from 11:21 to 11:42). The car's side is played the way its code works (CarPowerCustomService,
 * WifiAutoControl): at each change of the display's power state it switches Wi-Fi off, but only if Wi-Fi is on then.
 */
public class WifiBackoffTest {

    /** The pretend Wi-Fi of WifiRulesTest, plus what the car does and how Android reports it. */
    static class Car extends WifiRulesTest.Radio {
        boolean aa;
        /** setWifiEnabled(true) answers yes, but Android never reports Wi-Fi on (it stays off). */
        boolean stuck;
        @Override public boolean aaWantsRadio() { return aa; }
        @Override public boolean setWifiEnabled(boolean on) {
            if (stuck && on) { switches.add("on"); return true; }
            return super.setWifiEnabled(on);
        }

        /** carpowercustom's WifiAutoControl at a display change: off only if Wi-Fi is on (state 3) at that moment. */
        void displayChange() {
            if (!enabled) return;
            enabled = false;
            connected = "";
            rules.onWifiState(false);
        }

        /** Moves the clock in steps of 1 s; Wi-Fi that Carkit switched on comes on and joins the home network. */
        long offMs;
        void run(long ms) {
            for (long t = 0; t < ms; t += 1_000) {
                long step = Math.min(1_000, ms - t);
                if (!enabled) offMs += step;
                pass(step);
                if (enabled && connected.isEmpty()) { wifiCameOn(); joins("HomeWiFi"); }
            }
        }
    }

    static WifiRules.Config config() {
        WifiRules.Config c = TestHome.wifi();
        c.on = true;
        c.home = "HomeWiFi";
        return c;
    }

    static Car pluggedInAtHome() {
        Car car = new Car();
        car.connected = "HomeWiFi";
        car.rules = new WifiRules(car, config());
        car.rules.onPlug(true, "test");
        assertTrue(car.held);
        return car;
    }

    @Test public void theWaits_sevenInTheFirstMinute_then2min_5min_thenEvery5min() {
        long[] w = { 1_000, 2_000, 3_000, 5_000, 10_000, 15_000, 30_000, 120_000, 300_000 };
        for (int i = 0; i < w.length; i++) assertEquals("wait " + i, w[i], WifiRules.reenableDelay(i));
        long firstSeven = 0;
        for (int i = 0; i < 7; i++) firstSeven += WifiRules.reenableDelay(i);
        assertTrue("seven tries within about a minute", firstSeven <= 70_000);
        assertEquals(300_000, WifiRules.reenableDelay(9));
        assertEquals(300_000, WifiRules.reenableDelay(1000));
        assertEquals("1 s", WifiRules.duration(1_000));
        assertEquals("30 s", WifiRules.duration(30_000));
        assertEquals("2 min", WifiRules.duration(120_000));
        assertEquals("5 min", WifiRules.duration(300_000));
    }

    /** The display changes the car's log shows (InputManager resetAndDropEverything). */
    @Test public void aMorning_replayed_wifiIsBackAndStaysOn() {
        Car car = pluggedInAtHome();
        long[] changes = { 0, 30_000, 57_600, 94_700, 102_300, 143_300, 1_040_200, 1_153_000 };
        long now = 0;
        for (long at : changes) {
            car.run(at - now);
            now = at;
            car.displayChange();
        }
        car.run(1_416_000 - now);          // until the door was opened
        assertTrue("Wi-Fi on at the end", car.enabled);
        assertEquals("connected to the home network", "HomeWiFi", car.connected);
        assertTrue(car.held);
        assertEquals(WifiRules.HOME, car.rules.status().state);
        assertFalse(car.logged("left off"));
        // 0.6.5: each display change of the burst is answered within seconds (six switch-ons), the two later ones too
        assertEquals(8, car.switches.size());
        for (String s : car.switches) assertEquals("on", s);
        // 0.6.0: off for 21 min; 0.6.4: about 2.5 min; 0.6.5: seconds
        assertTrue("off for " + car.offMs / 1000 + " s", car.offMs < 60_000);
        assertTrue(car.logged("the count of switch-ons starts again"));
    }

    @Test public void theCarKeepsSwitchingItOff_atMostOneSwitchOnEvery5Minutes_neverGivenUp() {
        Car car = pluggedInAtHome();
        for (int i = 0; i < 40; i++) {           // switched off at once each time it comes on, for over 3 hours
            car.displayChange();
            car.run(WifiRules.reenableDelay(i));
        }
        assertEquals(40, car.switches.size());
        assertTrue(car.enabled);
        // 1 + 2 + 3 + 5 + 10 + 15 + 30 s + 2 min + 32 x 5 min
        assertEquals(1 + 2 + 3 + 5 + 10 + 15 + 30 + 120 + 32 * 300, car.offMs / 1000);
    }

    @Test public void notPluggedIn_nothingIsSwitchedOn() {
        Car car = pluggedInAtHome();
        car.rules.onPlug(false, "test");
        assertFalse(car.held);
        car.displayChange();
        car.run(60 * 60_000);
        assertTrue("left off: the car's own behaviour", car.switches.isEmpty());
        assertFalse(car.enabled);
    }

    @Test public void unpluggedDuringTheWait_nothingIsSwitchedOn() {
        Car car = pluggedInAtHome();
        car.displayChange();
        car.run(500);                               // the first wait is 1 s
        car.rules.onPlug(false, "test");
        car.run(60 * 60_000);
        assertTrue(car.switches.isEmpty());
    }

    @Test public void androidAutoHasTheRadioWhenTheWaitEnds_notSwitchedOn() {
        Car car = pluggedInAtHome();
        car.displayChange();
        car.aa = true;                              // out of P with the Android Auto rule on
        car.run(10 * 60_000);
        assertTrue(car.switches.isEmpty());
        assertTrue(car.logged("Android Auto has the radio"));
    }

    @Test public void androidReportsNothing_triedAgainAfterTheNextWait() {
        Car car = pluggedInAtHome();
        car.stuck = true;
        car.displayChange();
        car.pass(WifiRules.reenableDelay(0));
        assertEquals(1, car.switches.size());
        car.pass(WifiRules.reenableDelay(1));
        assertEquals(2, car.switches.size());
        car.pass(WifiRules.reenableDelay(2));
        assertEquals(3, car.switches.size());
        car.pass(60 * 60_000);
        // the rest of the first minute (5, 10, 15, 30 s), 2 min, then one try per 5 min
        assertEquals("one try per 5 min after the first minutes", 3 + 5 + 11, car.switches.size());
    }

    @Test public void refusedAfterHomeWasSeen_triedAgainEvery5Minutes_whilePluggedIn() {
        Car car = pluggedInAtHome();
        car.around.add("HomeWiFi");
        car.allowed = false;                        // the system refuses Carkit's switch-on
        car.displayChange();
        car.pass(WifiRules.reenableDelay(0));
        assertEquals(WifiRules.NO_WIFI, car.rules.status().state);
        assertTrue(car.logged("trying again to switch Wi-Fi on in 5 min"));
        car.pass(WifiRules.RETRY_MS);
        assertEquals(2, car.switches.size());
        assertTrue(car.logged("REFUSED by the system again"));
        car.allowed = true;
        car.pass(WifiRules.RETRY_MS);
        assertTrue(car.enabled);
        assertEquals(WifiRules.WAITING_WIFI, car.rules.status().state);
        car.wifiCameOn();                           // scan, home seen
        car.scanDone();
        car.joins("HomeWiFi");
        assertEquals(WifiRules.HOME, car.rules.status().state);
        assertTrue(car.held);
        int n = car.switches.size();
        car.pass(60 * 60_000);
        assertEquals("no more tries once home", n, car.switches.size());
    }

    @Test public void refused_unplugged_noMoreTries() {
        Car car = pluggedInAtHome();
        car.allowed = false;
        car.displayChange();
        car.pass(WifiRules.reenableDelay(0));
        assertEquals(1, car.switches.size());
        car.rules.onPlug(false, "test");
        car.pass(60 * 60_000);
        assertEquals(1, car.switches.size());
    }

    @Test public void refusedBeforeHomeWasSeen_noTries() {
        Car car = new Car();
        car.enabled = false;
        car.allowed = false;
        car.rules = new WifiRules(car, config());
        car.rules.onPlug(true, "test");
        car.pass(60 * 60_000);
        assertEquals("only the one switch-on to look", 1, car.switches.size());
    }
}
