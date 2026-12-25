package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import dev.ex5.carkit.wifi.WifiRules;

/**
 * 0.5.0 fixes of "Wi-Fi at home" (car log): a refused switch-on no longer ends it until the
 * next plug-in, and Android Auto's hotspot is asked to give the radio back through the projection service.
 */
public class WifiRulesFixTest {

    static final class Radio2 extends WifiRulesTest.Radio {
        boolean ap;
        int asks;
        boolean projectionAnswers = true;
        @Override public boolean softAp() { return ap; }
        @Override public boolean askProjectionForWifi(String why) { asks++; return projectionAnswers; }
    }

    static WifiRules.Config config() {
        WifiRules.Config c = TestHome.wifi();
        c.on = true;
        c.home = "HomeWiFi";
        return c;
    }

    @Test public void refused_thenWiFiOnByHand_joinsHome_held() {
        Radio2 r = new Radio2();
        r.enabled = false;
        r.allowed = false;                     // the car refuses Carkit's switch-on
        r.rules = new WifiRules(r, config());
        r.rules.onPlug(true, "test");
        r.pass(2 * 60_000);
        assertEquals(WifiRules.NO_WIFI, r.rules.status().state);
        assertTrue(r.logged("keeps watching"));
        // 08:02:05: Wi-Fi switched on by hand, 08:02:12 on HomeWiFi
        r.enabled = true;
        r.wifiCameOn();
        r.joins("HomeWiFi");
        assertEquals(WifiRules.HOME, r.rules.status().state);
        assertTrue(r.held);
    }

    @Test public void refused_becauseOfTheHotspot_projectionAsked() {
        Radio2 r = new Radio2();
        r.enabled = false;
        r.allowed = false;
        r.ap = true;
        r.rules = new WifiRules(r, config());
        r.rules.onPlug(true, "test");
        assertEquals(1, r.asks);
        assertEquals(WifiRules.WAITING_WIFI, r.rules.status().state);
        assertTrue(r.rules.status().softAp);
        // the projection service gives the radio back
        r.ap = false;
        r.enabled = true;
        r.wifiCameOn();
        r.joins("HomeWiFi");
        assertEquals(WifiRules.HOME, r.rules.status().state);
    }

    @Test public void projectionAsked_atMostThreeTimes_perPlugIn() {
        Radio2 r = new Radio2();
        r.enabled = false;
        r.allowed = false;
        r.ap = true;
        r.rules = new WifiRules(r, config());
        r.rules.onPlug(true, "test");
        for (int i = 0; i < 10; i++) { r.pass(WifiRules.PROJECTION_WAIT_MS); r.rules.onLook("test", true); }
        assertTrue(String.valueOf(r.asks), r.asks <= WifiRules.MAX_PROJECTION);
    }

    @Test public void switchedOffByTheCar_atDisplayOff_switchedOnAgain() {
        Radio2 r = new Radio2();
        r.connected = "HomeWiFi";
        r.rules = new WifiRules(r, config());
        r.rules.onPlug(true, "test");
        assertTrue(r.held);
        r.enabled = false;                     // carpowercustom: the display left ALL_ON
        r.connected = "";
        r.rules.onWifiState(false);
        r.pass(60_000);
        assertTrue(r.switches.contains("on"));
    }
}
