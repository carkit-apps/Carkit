package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

import dev.ex5.carkit.wifi.HomeCheck;
import dev.ex5.carkit.wifi.WifiRules;

/** The rules of "Wi-Fi on while charging at home", against a pretend Wi-Fi and a clock the test moves. */
public class WifiRulesTest {

    static class Radio implements WifiRules.Host {
        long now;
        boolean enabled = true, allowed = true, autoJoin = true, scanAllowed = true;
        final Set<String> around = new HashSet<>();
        String connected = "";
        String security = HomeCheck.PSK;      // of the network it is connected to
        final Set<String> openAround = new HashSet<>();   // names in the scan that are open networks
        boolean held;
        int scans, holds, releases, reconnects;
        final List<String> switches = new ArrayList<>();
        final List<String> log = new ArrayList<>();
        final TreeMap<String, Long> timers = new TreeMap<>();
        WifiRules rules;

        @Override public boolean wifiEnabled() { return enabled; }
        @Override public boolean setWifiEnabled(boolean on) {
            switches.add(on ? "on" : "off");
            if (!allowed) return false;
            enabled = on;
            if (!on) connected = "";
            return true;
        }
        @Override public boolean startScan() { scans++; return scanAllowed && enabled; }
        @Override public int scanCount() { return around.size(); }
        /** The connected network's name (and the scan results) are hidden from the app: no background location. */
        boolean hidden;
        @Override public boolean homeUnknown() { return (hidden || protectionUnknown) && enabled && !connected.isEmpty(); }
        /** The home name is readable but its protection is not known yet (no scan result): 0.7.2. */
        boolean protectionUnknown;
        @Override public String unknownWhy() {
            return protectionUnknown && !hidden ? "called \"" + connected + "\" whose protection is not known yet (no scan result for it)" : "whose name is hidden from Carkit";
        }
        @Override public boolean seen(String ssid) {
            if (!enabled || hidden || !around.contains(ssid)) return false;
            HomeCheck.Rules r = TestHome.rules();
            r.home = rules.status().home;
            return HomeCheck.check(r, new HomeCheck.Network(ssid, openAround.contains(ssid) ? HomeCheck.OPEN : HomeCheck.PSK)).home();
        }
        @Override public boolean connectedHome() {
            HomeCheck.Rules r = TestHome.rules();
            r.home = rules.status().home;
            return HomeCheck.check(r, new HomeCheck.Network(connected.isEmpty() ? null : hidden ? "" : connected, security)).home();
        }
        @Override public String connectedSsid() { return connected; }
        @Override public void reconnect() { reconnects++; }
        boolean wake;
        @Override public void hold(boolean on, boolean wake) { held = on; this.wake = on && wake; if (on) holds++; else releases++; }
        @Override public void later(String timer, long delayMs) { timers.put(timer, now + delayMs); }
        @Override public void cancel(String timer) { timers.remove(timer); }
        @Override public void log(String line) { log.add(line); }

        void pass(long ms) {
            long end = now + ms;
            for (;;) {
                String next = null;
                for (String t : timers.keySet()) if (timers.get(t) <= end && (next == null || timers.get(t) < timers.get(next))) next = t;
                if (next == null) break;
                now = timers.remove(next);
                rules.onTimer(next);
            }
            now = end;
        }

        /** Android reports what happened after a switch (the test calls these where Android would). */
        void wifiCameOn() { rules.onWifiState(true); }
        void scanDone() { rules.onScanDone(); }
        void joins(String ssid) { connected = ssid; rules.onConnection(connectedHome()); }

        boolean logged(String part) { for (String l : log) if (l.contains(part)) return true; return false; }
    }

    Radio radio;
    WifiRules.Config config;

    @Before public void setUp() {
        radio = new Radio();
        config = TestHome.wifi();
        config.on = true;
        config.home = "HomeWiFi";
    }

    void start() { radio.rules = new WifiRules(radio, config); }

    // ---- 0.4.0: a Wi-Fi whose name is hidden from the app (no background location) is neither home nor away

    @Test public void heldAtHome_theNameBecomesHidden_keptAsItIs_neverSwitchedOffAndOn() {
        radio.connected = "HomeWiFi";
        start();
        radio.rules.onPlug(true, "test");
        assertTrue(radio.held);
        radio.hidden = true;                      // the app's screen went to the background
        radio.rules.onConnection(false);          // a short drop...
        radio.rules.onConnectionUnknown();        // ...and connected again, name hidden
        radio.pass(2 * 60 * 60_000);
        assertTrue(radio.held);
        assertEquals(WifiRules.HOME, radio.rules.status().state);
        assertEquals(0, radio.releases);
        assertTrue("never switched off and on for it", radio.switches.isEmpty());
        assertTrue(radio.logged("cannot be told"));
    }

    /** 0.7.2 (car): the name is readable, the protection not known yet: the line says so, not "hidden". */
    @Test public void heldAtHome_protectionNotKnownYet_saidAsSuch_notAsAHiddenName() {
        radio.connected = "HomeWiFi";
        start();
        radio.rules.onPlug(true, "test");
        assertTrue(radio.held);
        radio.protectionUnknown = true;
        radio.rules.onConnection(false);
        radio.rules.onConnectionUnknown();
        assertTrue(radio.logged("whose protection is not known yet"));
        assertFalse(radio.logged("whose name is hidden"));
        assertEquals(WifiRules.HOME, radio.rules.status().state);
    }

    @Test public void heldWithoutThePlug_theNameHidden_theRescanDoesNotLetGo() {
        config.on = false;
        config.always = true;
        radio.connected = "HomeWiFi";
        radio.around.add("HomeWiFi");
        start();
        radio.rules.onLook("the app started", true);
        assertTrue(radio.held);
        radio.hidden = true;
        radio.rules.onConnection(false);
        radio.pass(WifiRules.CONNECT_MS);         // not connected to home "for a minute": it looks whether home is still around
        radio.scanDone();
        radio.pass(WifiRules.SCAN_WAIT_MS);
        radio.pass(60 * 60_000);
        assertTrue("connected to a network that cannot be told: kept", radio.held);
        assertEquals(0, radio.releases);
        assertTrue(radio.switches.isEmpty());
    }

    @Test public void pluggedInOnAHiddenName_nothingHeld_nothingSwitched_thenTheNameReadable_home() {
        radio.connected = "HomeWiFi";
        radio.hidden = true;
        start();
        radio.rules.onPlug(true, "test");
        assertFalse(radio.held);
        assertEquals(WifiRules.UNKNOWN, radio.rules.status().state);
        assertEquals("no scan: its results are hidden as well", 0, radio.scans);
        assertTrue(radio.switches.isEmpty());
        radio.pass(60 * 60_000);
        assertTrue(radio.switches.isEmpty());
        radio.hidden = false;                     // background location given, or the screen in front
        radio.rules.onConnection(radio.connectedHome());
        assertTrue(radio.held);
        assertEquals(WifiRules.HOME, radio.rules.status().state);
    }

    @Test public void atHome_alreadyConnected_heldUntilUnplugged() {
        radio.connected = "HomeWiFi";
        start();
        radio.rules.onPlug(true, "test");
        assertTrue(radio.held);
        assertEquals(WifiRules.HOME, radio.rules.status().state);
        assertEquals("no scan needed", 0, radio.scans);
        radio.rules.onPlug(false, "test");
        assertFalse(radio.held);
        assertEquals(1, radio.releases);
        assertTrue(radio.logged("unplugged: Wi-Fi lock and wake lock let go"));
        assertTrue("Wi-Fi is never switched by plug-in or unplug alone", radio.switches.isEmpty());
    }

    @Test public void atHome_seenInTheScan_heldAndAskedToConnect() {
        radio.around.add("HomeWiFi");
        start();
        radio.rules.onPlug(true, "test");
        assertEquals(1, radio.scans);
        assertEquals(WifiRules.SCANNING, radio.rules.status().state);
        radio.scanDone();
        assertTrue(radio.held);
        assertEquals(1, radio.reconnects);
        radio.joins("HomeWiFi");
        assertTrue(radio.logged("connected to \"HomeWiFi\""));
        radio.pass(10 * 60_000);
        assertTrue("connected: no off and on", radio.switches.isEmpty());
    }

    @Test public void awayFromHome_nothingHeld() {
        radio.around.add("otherwifi");
        start();
        radio.rules.onPlug(true, "test");
        radio.scanDone();
        assertFalse(radio.held);
        assertEquals(WifiRules.AWAY, radio.rules.status().state);
        assertTrue(radio.logged("\"HomeWiFi\" was not seen (1 network in the scan): nothing done"));
        radio.pass(60 * 60_000);
        assertEquals(0, radio.holds);
        assertTrue(radio.switches.isEmpty());
    }

    @Test public void noScanResultBroadcast_theLastResultsAreUsedAfterAWhile() {
        radio.around.add("HomeWiFi");
        start();
        radio.rules.onPlug(true, "test");
        radio.pass(WifiRules.SCAN_WAIT_MS);
        assertTrue(radio.held);
        assertTrue(radio.logged("is in the last scan results"));
    }

    @Test public void wifiOffAtPlugIn_switchedOnToLook_andOffAgainWhenNotHome() {
        radio.enabled = false;
        start();
        radio.rules.onPlug(true, "test");
        assertEquals(List.of("on"), radio.switches);
        assertEquals(WifiRules.WAITING_WIFI, radio.rules.status().state);
        radio.wifiCameOn();
        assertEquals(1, radio.scans);
        radio.scanDone();
        assertEquals(List.of("on", "off"), radio.switches);
        assertTrue(radio.logged("Wi-Fi switched off again, as it was before the plug-in"));
    }

    @Test public void wifiOffAtPlugIn_atHome_keptOn() {
        radio.enabled = false;
        radio.around.add("HomeWiFi");
        start();
        radio.rules.onPlug(true, "test");
        radio.wifiCameOn();
        radio.scanDone();
        assertTrue(radio.held);
        assertEquals(List.of("on"), radio.switches);
    }

    @Test public void wifiMayNotBeSwitchedOn_itSaysSo() {
        radio.enabled = false;
        radio.allowed = false;
        start();
        radio.rules.onPlug(true, "test");
        assertEquals(WifiRules.NO_WIFI, radio.rules.status().state);
        assertTrue(radio.logged("Carkit may NOT switch Wi-Fi on"));
        assertFalse(radio.held);
    }

    @Test public void seenButNotConnected_offAndOnOnce_onlyOnce() {
        radio.around.add("HomeWiFi");
        start();
        radio.rules.onPlug(true, "test");
        radio.scanDone();
        radio.pass(WifiRules.CONNECT_MS);
        assertEquals(List.of("off"), radio.switches);
        assertTrue(radio.logged("switching Wi-Fi off and on once"));
        radio.rules.onWifiState(false);          // Android reports Carkit's own "off": not taken as the car's doing
        radio.pass(WifiRules.TOGGLE_OFF_MS);
        assertEquals(List.of("off", "on"), radio.switches);
        radio.wifiCameOn();
        radio.pass(10 * WifiRules.CONNECT_MS);
        assertEquals("once per plug-in", List.of("off", "on"), radio.switches);
        assertTrue(radio.logged("still not connected"));
        assertTrue(radio.held);
    }

    // 0.6.4: no cap any more (0.6.0 left Wi-Fi off after 5 in a row; the car switched it off 6 times)
    @Test public void switchedOffBySomethingElseWhileHome_switchedOnAgain_everyTime_withAGrowingWait() {
        radio.connected = "HomeWiFi";
        start();
        radio.rules.onPlug(true, "test");
        long[] expected = { 1_000, 2_000, 3_000, 5_000, 10_000, 15_000, 30_000, 120_000, 300_000, 300_000, 300_000 };
        for (int i = 0; i < expected.length; i++) {
            radio.enabled = false;
            radio.connected = "";
            radio.rules.onWifiState(false);
            assertEquals("wait " + i, expected[i], radio.rules.status().nextReenableMs);
            radio.pass(expected[i] - 1);
            assertFalse("not before the wait " + i, radio.enabled);
            radio.pass(1);
            assertTrue("switched on after the wait " + i, radio.enabled);
            radio.wifiCameOn();
            radio.joins("HomeWiFi");
        }
        assertEquals(expected.length, radio.switches.size());
        for (String s : radio.switches) assertEquals("on", s);
        assertFalse(radio.logged("left off"));
    }

    // ---- 0.5.1: the count starts again after CALM_MS connected (the car switched Wi-Fi off 5 times in one evening)
    @Test public void switchedOffInBursts_theCountStartsAgainAfterACalmPeriod() {
        radio.connected = "HomeWiFi";
        start();
        radio.rules.onPlug(true, "test");
        for (int burst = 0; burst < 3; burst++) {
            for (int i = 0; i < 3; i++) {
                radio.enabled = false;
                radio.connected = "";
                radio.rules.onWifiState(false);
                radio.pass(WifiRules.reenableDelay(i));     // 1 s, 2 s, 3 s: the count started again each burst
                assertTrue("burst " + burst + " switch " + i, radio.enabled);
                radio.wifiCameOn();
                radio.joins("HomeWiFi");
            }
            radio.pass(WifiRules.CALM_MS + 1_000);
        }
        assertEquals(9, radio.switches.size());
        assertTrue(radio.logged("the count of switch-ons starts again"));
        assertFalse(radio.logged("left off"));
    }

    @Test public void switchedOffAgainBeforeTheCalmPeriodEnds_stillCounted_theWaitKeepsGrowing() {
        radio.connected = "HomeWiFi";
        start();
        radio.rules.onPlug(true, "test");
        for (int i = 0; i < 8; i++) {
            radio.enabled = false;
            radio.connected = "";
            radio.rules.onWifiState(false);
            assertEquals(WifiRules.reenableDelay(i), radio.rules.status().nextReenableMs);
            radio.pass(WifiRules.reenableDelay(i));
            assertTrue(radio.enabled);
            radio.wifiCameOn();
            radio.joins("HomeWiFi");
            radio.pass(WifiRules.CALM_MS / 2);
        }
        assertEquals("never given up", 8, radio.switches.size());
        assertEquals(8, radio.rules.status().reenables);
        assertFalse(radio.logged("the count of switch-ons starts again"));
    }

    @Test public void unpluggedWhileLooking_nothingIsHeldAfterwards() {
        radio.around.add("HomeWiFi");
        start();
        radio.rules.onPlug(true, "test");
        radio.rules.onPlug(false, "test");
        radio.scanDone();
        radio.pass(60_000);
        assertFalse(radio.held);
        assertEquals(0, radio.holds);
    }

    @Test public void switchedOff_nothingHappensAtPlugIn() {
        config.on = false;
        radio.enabled = false;
        start();
        radio.rules.onPlug(true, "test");
        assertEquals(0, radio.scans);
        assertTrue(radio.switches.isEmpty());
        assertEquals(WifiRules.OFF, radio.rules.status().state);
    }

    @Test public void switchedOffWhileHome_letsGo() {
        radio.connected = "HomeWiFi";
        start();
        radio.rules.onPlug(true, "test");
        assertTrue(radio.held);
        WifiRules.Config off = TestHome.wifi();
        off.on = false;
        radio.rules.setConfig(off);
        assertFalse(radio.held);
    }

    @Test public void switchedOnWhilePluggedIn_looksAtOnce() {
        config.on = false;
        radio.around.add("HomeWiFi");
        start();
        radio.rules.onPlug(true, "test");
        WifiRules.Config on = TestHome.wifi();
        on.on = true;
        radio.rules.setConfig(on);
        radio.scanDone();
        assertTrue(radio.held);
    }

    @Test public void theNameIsComparedWithoutAndroidsQuotes() {
        radio.connected = "\"HomeWiFi\"";
        start();
        radio.rules.onPlug(true, "test");
        assertTrue(radio.held);
    }

    // ------------------------------------------------------------------ "even when not plugged in"

    @Test public void always_atTheStart_atHome_heldWithoutAPlugIn_andKeptAtUnplug() {
        config.on = false;
        config.always = true;
        radio.connected = "HomeWiFi";
        start();
        radio.rules.onLook("the app started", true);
        assertTrue(radio.held);
        assertEquals(WifiRules.HOME, radio.rules.status().state);
        radio.rules.onPlug(true, "test");
        radio.rules.onPlug(false, "test");
        assertTrue("unplugging does not let go while it is on", radio.held);
        assertTrue(radio.logged("Wi-Fi is still kept on"));
    }

    @Test public void always_theCarLeavesHome_letGoAfterTheHomeNetworkIsNoLongerSeen() {
        config.on = false;
        config.always = true;
        radio.connected = "HomeWiFi";
        start();
        radio.rules.onLook("the app started", true);
        radio.joins("");                       // driving away: the connection is lost, the network is gone
        radio.pass(WifiRules.CONNECT_MS);
        assertEquals(WifiRules.SCANNING, radio.rules.status().state);
        assertTrue(radio.held);
        radio.scanDone();
        assertFalse(radio.held);
        assertEquals(WifiRules.AWAY, radio.rules.status().state);
        assertTrue(radio.logged("is no longer seen"));
        assertTrue("no off-and-on while driving away", radio.switches.isEmpty());
    }

    @Test public void always_backHome_wifiConnectsByItself_heldAgain() {
        config.on = false;
        config.always = true;
        start();
        radio.rules.onLook("the app started", true);
        radio.scanDone();
        assertEquals(WifiRules.AWAY, radio.rules.status().state);
        radio.joins("HomeWiFi");
        assertTrue(radio.held);
        assertEquals(WifiRules.HOME, radio.rules.status().state);
    }

    @Test public void always_theDisplayWakes_wifiOff_itIsNotSwitchedOnJustToLook() {
        config.on = false;
        config.always = true;
        radio.enabled = false;
        start();
        radio.rules.onLook("the display woke up", false);
        assertTrue(radio.switches.isEmpty());
        assertEquals(WifiRules.AWAY, radio.rules.status().state);
        radio.rules.onLook("the app started", true);
        assertEquals("at a start it is", List.of("on"), radio.switches);
    }

    @Test public void always_off_aLookDoesNothing() {
        radio.connected = "HomeWiFi";
        start();
        radio.rules.onLook("the app started", true);
        assertFalse(radio.held);
    }

    @Test public void lostConnectionAtHome_isLookedAtAgainAfterAMinute() {
        radio.connected = "HomeWiFi";
        start();
        radio.rules.onPlug(true, "test");
        radio.joins("");
        radio.pass(WifiRules.CONNECT_MS);
        assertEquals(List.of("off"), radio.switches);
    }

    // ---- home is not the name alone (HomeCheck)

    @Test public void anOpenHotspotCalledHomeWiFi_isNotHome_nothingHeld() {
        radio.connected = "HomeWiFi";
        radio.security = HomeCheck.OPEN;
        radio.around.add("HomeWiFi");
        radio.openAround.add("HomeWiFi");
        start();
        radio.rules.onPlug(true, "test");
        radio.pass(WifiRules.SCAN_WAIT_MS + 1_000);
        assertFalse(radio.held);
        assertEquals(WifiRules.AWAY, radio.rules.status().state);
    }

    @Test public void joiningAnOpenHomeWiFi_whileLooking_isNotTakenForHome() {
        config.always = true;
        config.on = false;
        start();
        radio.rules.onLook("the app started", true);
        radio.security = HomeCheck.OPEN;
        radio.joins("HomeWiFi");
        assertFalse(radio.held);
    }

    // ---- what the car does: Wi-Fi off when the driver leaves, power-off about 4 min later when not plugged

    @Test public void plugged_atHome_theWakeLockIsHeld_unpluggedInAlwaysMode_onlyTheWifiLockStays() {
        config.always = true;
        radio.connected = "HomeWiFi";
        start();
        radio.rules.onPlug(true, "test");
        assertTrue(radio.held);
        assertTrue("plugged in: the wake lock as well", radio.wake);
        radio.rules.onPlug(false, "test");
        assertTrue(radio.held);
        assertFalse("not plugged: no wake lock, the car may power the head unit off", radio.wake);
        assertTrue(radio.logged("the wake lock is let go"));
    }

    @Test public void always_notPlugged_heldWithoutTheWakeLock_andPluggingInAddsIt() {
        config.on = false;
        config.always = true;
        radio.connected = "HomeWiFi";
        start();
        radio.rules.onLook("the app started", true);
        assertTrue(radio.held);
        assertFalse(radio.wake);
        assertTrue(radio.logged("no wake lock without the plug"));
        radio.rules.onPlug(true, "test");
        assertTrue(radio.wake);
    }

    @Test public void theCarSwitchesWifiOffWhileCharging_itIsSwitchedOnAgain_andAskedToReconnect() {
        radio.connected = "HomeWiFi";
        start();
        radio.rules.onPlug(true, "test");
        int before = radio.reconnects;
        radio.enabled = false;                     // carpowercustom: setWifiEnabled(false) at usage mode 2 to 1
        radio.connected = "";
        radio.rules.onWifiState(false);
        assertTrue(radio.logged("on the car the power service does this at each change of the display's power state"));
        radio.pass(WifiRules.REENABLE_DELAY_MS);
        assertTrue(radio.enabled);
        assertEquals(List.of("on"), radio.switches);
        assertEquals(before + 1, radio.reconnects);
        radio.wifiCameOn();
        radio.joins("HomeWiFi");
        assertTrue(radio.held);
        assertEquals(WifiRules.HOME, radio.rules.status().state);
        radio.pass(WifiRules.CONNECT_MS * 2);
        assertEquals("connected: no off and on", List.of("on"), radio.switches);
    }

    @Test public void theShutdown_letsEverythingGo_andNothingIsSwitched() {
        config.always = true;
        radio.connected = "HomeWiFi";
        start();
        radio.rules.onPlug(true, "test");
        assertTrue(radio.held);
        radio.rules.onShutdown();
        assertFalse(radio.held);
        assertFalse(radio.wake);
        assertTrue(radio.logged("the head unit is shutting down"));
        assertTrue(radio.switches.isEmpty());
        assertTrue(radio.timers.isEmpty());
    }
}