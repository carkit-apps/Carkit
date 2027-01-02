package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import dev.ex5.carkit.wifi.StuckWatch;
import dev.ex5.carkit.wifi.WifiRules;

/**
 * The stuck-connection watch (car log): Wi-Fi associated with the home network after a head-unit start,
 * but Android's network 102 never reached CONNECTED and never got an address, for 20 minutes,
 * while WifiManager said "connected to HomeWiFi". Switching Wi-Fi off and on fixed it.
 *
 * Android is played with a clock: a switch-on reports Wi-Fi on 0.5 s later and associates 2 s later; an association
 * gets its address DHCP_MS later, unless the unit is "broken": then it stays associated without an address (state
 * UNKNOWN, as network 102) until what cures it (a disconnect, a switch-off, or nothing).
 */
public class WifiStuckTest {

    static class Unit extends WifiRulesTest.Radio {
        /** What the link looks like (StuckWatch.Link), kept up to date by the play below. */
        String supplicant = "COMPLETED", network = "101", state = "CONNECTED", ip = "192.168.1.23";
        boolean validated = true;
        int nextNetwork = 102;
        /** Associations get no address while broken; cured by: "disconnect", "toggle" (a switch-off), "never". */
        boolean broken;
        String cure = "disconnect";
        long dhcpMs = 1_000;
        /** Android gives up an association without an address after this long and tries again 2 s later (0: never). */
        long giveUpMs;
        boolean disconnectAllowed = true, aa;
        int disconnects;
        final List<Long> offAt = new ArrayList<>();
        final List<Long> onAt = new ArrayList<>();
        /** Android's answers that come later: [time, kind]. */
        final List<long[]> pending = new ArrayList<>();
        static final int E_WIFI_ON = 1, E_WIFI_OFF = 2, E_ASSOC = 3, E_IP = 4, E_DISC = 5, E_GIVE_UP = 6;

        @Override public long now() { return now; }
        @Override public boolean aaWantsRadio() { return aa; }

        @Override public StuckWatch.Link link() {
            StuckWatch.Link l = new StuckWatch.Link();
            l.enabled = enabled;
            l.supplicant = enabled ? supplicant : "INTERFACE_DISABLED";
            l.ssid = !enabled || connected.isEmpty() || hidden ? "" : connected;
            if (enabled && !network.isEmpty()) {
                l.network = network;
                l.state = state;
                l.connected = "CONNECTED".equals(state);
                l.ipv4 = ip;
                l.validated = validated;
            }
            return l;
        }

        @Override public boolean disconnect() {
            disconnects++;
            if (!disconnectAllowed) return false;
            drop();
            if ("disconnect".equals(cure)) broken = false;
            at(100, E_DISC);                           // NETWORK_STATE_CHANGED: DISCONNECTED, a moment later
            return true;
        }

        @Override public void reconnect() {
            super.reconnect();
            if (enabled && "DISCONNECTED".equals(supplicant)) at(1_000, E_ASSOC);
        }

        @Override public boolean setWifiEnabled(boolean on) {
            boolean was = enabled;
            boolean ok = super.setWifiEnabled(on);
            if (!ok) return false;
            (on ? onAt : offAt).add(now);
            if (!on && was) {
                drop();
                if (!"never".equals(cure)) broken = false;
                at(300, E_WIFI_OFF);
            } else if (on && !was) {
                supplicant = "DISCONNECTED";
                at(500, E_WIFI_ON);
                at(2_000, E_ASSOC);
            }
            return true;
        }

        /** The car's power service at a display change: Wi-Fi off, but only if it is on. */
        void carSwitchesOff() {
            if (!enabled) return;
            enabled = false;
            drop();
            if (!"never".equals(cure)) broken = false;
            rules.onWifiState(false);
        }

        void drop() {
            supplicant = enabled ? "DISCONNECTED" : "INTERFACE_DISABLED";
            network = "";
            state = "";
            ip = "";
            connected = "";
            pending.removeIf(e -> e[1] == E_ASSOC || e[1] == E_IP || e[1] == E_GIVE_UP);
        }

        void associate() {
            if ("COMPLETED".equals(supplicant) && !network.isEmpty()) return;     // already with it
            supplicant = "COMPLETED";
            connected = "HomeWiFi";
            network = String.valueOf(nextNetwork++);
            state = "UNKNOWN";                   // what ConnectivityService showed for network 102
            ip = "";
            if (!broken) at(dhcpMs, E_IP);
            else if (giveUpMs > 0) at(giveUpMs, E_GIVE_UP);
        }

        void at(long in, int kind) { pending.add(new long[] { now + in, kind }); }

        /** Lets time pass in steps of 250 ms: Carkit's timers, then Android's answers. */
        void run(long ms) {
            long end = now + ms;
            while (now < end) {
                pass(Math.min(250, end - now));
                for (;;) {
                    long[] due = null;
                    for (long[] e : pending) if (e[0] <= now && (due == null || e[0] < due[0])) due = e;
                    if (due == null) break;
                    pending.remove(due);
                    switch ((int) due[1]) {
                        case E_WIFI_ON: if (enabled) rules.onWifiState(true); break;
                        case E_WIFI_OFF: if (!enabled) rules.onWifiState(false); break;
                        case E_ASSOC: if (enabled) associate(); break;
                        case E_DISC: rules.onConnection(false); break;
                        case E_GIVE_UP:
                            if (enabled && "COMPLETED".equals(supplicant)) { drop(); at(100, E_DISC); at(2_000, E_ASSOC); }
                            break;
                        case E_IP:
                            if (enabled && !network.isEmpty()) {
                                state = "CONNECTED";
                                ip = "192.168.1.23";
                                rules.onConnection(connectedHome());       // NETWORK_STATE_CHANGED: CONNECTED
                            }
                            break;
                        default: break;
                    }
                }
            }
        }

        boolean works() { return enabled && "CONNECTED".equals(state) && !ip.isEmpty(); }
        int watchLines() { int n = 0; for (String l : log) if (l.startsWith("stuck-connection watch")) n++; return n; }
        String lines() { return String.join("\n", log); }
    }

    static WifiRules.Config config() {
        WifiRules.Config c = new WifiRules.Config();
        c.on = true;
        c.home = "HomeWiFi";
        return c;
    }

    /** Carkit starts (the head unit has just started) while Wi-Fi is associated with HomeWiFi without an address. */
    static Unit stuckAtStart(String cure) {
        Unit u = new Unit();
        u.cure = cure;
        u.broken = true;
        u.connected = "HomeWiFi";
        u.network = "102";
        u.nextNetwork = 103;
        u.state = "UNKNOWN";
        u.ip = "";
        u.rules = new WifiRules(u, config());
        u.rules.onPlug(true, "already plugged in when the app started (plug state 18)");
        assertTrue(u.held);
        return u;
    }

    static Unit healthyAtHome() {
        Unit u = new Unit();
        u.connected = "HomeWiFi";
        u.rules = new WifiRules(u, config());
        u.rules.onPlug(true, "test");
        assertTrue(u.held);
        return u;
    }

    // ------------------------------------------------------------------ the replay

    /**
     * Carkit starts; Wi-Fi is on HomeWiFi (supplicant COMPLETED) but Android's network 102 is UNKNOWN with no
     * address. 0.6.7 logged "connected to HomeWiFi" and did nothing until Wi-Fi was switched off and on by hand,
     * 20 minutes later. Now: step 1 after 25 s, and with the disconnect curing it (the network stack's set-up is restarted by
     * it), Wi-Fi works again within 40 s, without switching Wi-Fi off.
     */
    @Test public void theStart_replayed_repairedWithinAMinute_byADisconnect() {
        Unit u = stuckAtStart("disconnect");
        assertTrue("the start says it is only associated:\n" + u.lines(), u.logged("associated only so far"));
        assertEquals(StuckWatch.NO_IP, u.rules.status().stuck.state);
        u.run(StuckWatch.STUCK_MS - 1_000);
        assertEquals("nothing before 25 s", 0, u.disconnects);
        long t = 0;
        while (!u.works() && t < 20 * 60_000) { u.run(1_000); t += 1_000; }
        long fixedAfter = StuckWatch.STUCK_MS - 1_000 + t;
        assertTrue("Wi-Fi works " + fixedAfter / 1000 + " s after the start (before: 20 min 21 s)", u.works() && fixedAfter <= 40_000);
        assertEquals(1, u.disconnects);
        assertTrue("not switched off and on", u.switches.isEmpty());
        assertTrue(u.lines(), u.logged("Wi-Fi is stuck: Wi-Fi on, supplicant COMPLETED with \"HomeWiFi\"; Android's Wi-Fi network 102 UNKNOWN, IPv4 none"));
        assertTrue(u.logged("Step 1: disconnect, and reconnect in 2 s"));
        assertTrue(u.logged("asked Wi-Fi to reconnect to \"HomeWiFi\""));
        assertTrue(u.logged("Wi-Fi works again: Android's network 103 is CONNECTED with 192.168.1.23"));
        u.run(60 * 60_000);
        WifiRules.Status s = u.rules.status();
        assertEquals(StuckWatch.OK, s.stuck.state);
        assertEquals("the episode is over", 0, s.stuck.steps);
        assertEquals(1, s.stuck.stepsTotal);
        assertEquals(1, s.stuck.recovered);
        assertEquals(1, u.disconnects);
        assertEquals(WifiRules.HOME, s.state);
        assertTrue(u.held);
    }

    /** The same, should a disconnect not be enough: step 2 switches Wi-Fi off and on (what fixed it). */
    @Test public void theStart_disconnectNotEnough_offAndOnFixesIt() {
        Unit u = stuckAtStart("toggle");
        long t = 0;
        while (!u.works() && t < 20 * 60_000) { u.run(1_000); t += 1_000; }
        assertTrue("works after " + t / 1000 + " s", u.works() && t <= 75_000);
        assertEquals(1, u.disconnects);
        assertEquals(List.of("off", "on"), u.switches);
        assertEquals("on again 3 s after the off", StuckWatch.OFF_MS, u.onAt.get(0) - u.offAt.get(0));
        assertTrue(u.logged("Step 2: Wi-Fi switched off, on again in 3 s"));
        assertTrue(u.logged("stuck-connection watch: Wi-Fi switched on again; asked to reconnect"));
        // the watch's own switch-off is not answered by the switch-on-again rule (which would log "not by Carkit")
        assertFalse(u.lines(), u.logged("switched off (not by Carkit)"));
        assertEquals(0, u.rules.status().reenables);
        u.run(30 * 60_000);
        assertEquals("nothing more once it works", 2, u.switches.size());
        assertTrue(u.held);
    }

    /** Never cured: off and on 1, 2, 5 min apart, then every 5 min; never given up while held at home. */
    @Test public void neverCured_offAndOn_backsOff_1_2_5_thenEvery5min() {
        Unit u = stuckAtStart("never");
        u.run(2 * 60 * 60_000);
        assertEquals(1, u.disconnects);
        List<Long> offs = u.offAt;
        assertFalse("WifiRules' own last-resort off-and-on does not come on top of the watch's steps", u.logged("(the last resort)"));
        assertTrue("offs: " + offs, offs.size() >= 20);
        long[] least = { 60_000, 120_000, 300_000, 300_000, 300_000 };
        for (int i = 1; i < offs.size(); i++) {
            long gap = offs.get(i) - offs.get(i - 1);
            long want = least[Math.min(i - 1, least.length - 1)];
            assertTrue("gap " + i + ": " + gap / 1000 + " s, at least " + want / 1000 + " s", gap >= want);
            assertTrue("gap " + i + ": " + gap / 1000 + " s, not much more than " + want / 1000 + " s", gap <= want + StuckWatch.CHECK_MS + 1_000);
        }
        assertTrue("still trying in the last 6 min", offs.get(offs.size() - 1) >= u.now - 6 * 60_000);
        assertTrue(u.rules.status().stuck.steps >= 20);
        // then it heals: the next off-and-on brings it back and the episode ends
        u.cure = "toggle";
        u.run(6 * 60_000);
        assertTrue(u.works());
        assertEquals(0, u.rules.status().stuck.steps);
        assertTrue(u.logged("Wi-Fi works again"));
        assertTrue(u.held);
    }

    @Test public void theWaitsBetweenSteps() {
        assertEquals(0, StuckWatch.waitAfterStep(1));
        assertEquals(60_000, StuckWatch.waitAfterStep(2));
        assertEquals(120_000, StuckWatch.waitAfterStep(3));
        assertEquals(300_000, StuckWatch.waitAfterStep(4));
        assertEquals(300_000, StuckWatch.waitAfterStep(50));
    }

    // ------------------------------------------------------------------ never against the car

    /**
     * The head unit going down; the car switched Wi-Fi off four times and Carkit's
     * switch-on-again rule answered three times (1, 2, 3 s) before Android announced the shutdown. The watch adds
     * nothing to that, and after the shutdown nothing is switched at all.
     */
    @Test public void theShutdown_replayed_theWatchAddsNothing_andNothingAfterTheShutdown() {
        Unit u = healthyAtHome();
        u.run(60_000);
        long t0 = u.now;
        long[] carOffs = { 0, 1_327, 3_638, 6_986 };
        long shutdown = 9_758;
        for (long off : carOffs) { u.run(t0 + off - u.now); u.carSwitchesOff(); }
        u.run(t0 + shutdown - u.now);
        u.rules.onShutdown();
        assertEquals("three switch-ons, as Carkit logged", List.of("on", "on", "on"), u.switches);
        assertEquals("the watch did nothing", 0, u.watchLines());
        assertEquals(0, u.disconnects);
        assertFalse(u.held);
        u.enabled = false;                               // the car's last switch-off stands
        u.run(30 * 60_000);
        assertEquals("nothing switched after the shutdown", 3, u.switches.size());
        assertEquals("no timer of Carkit's left: " + u.timers, 0, u.timers.size());
        assertEquals(StuckWatch.OFF, u.rules.status().stuck.state);
    }

    @Test public void shutdownInTheMiddleOfTheOffAndOn_wifiIsLeftOff() {
        Unit u = stuckAtStart("never");
        while (u.offAt.isEmpty() && u.now < 5 * 60_000) u.run(250);
        assertFalse(u.enabled);
        u.run(1_000);
        u.rules.onShutdown();
        u.run(30 * 60_000);
        assertFalse("not switched on during a shutdown", u.enabled);
        assertEquals(List.of("off"), u.switches);
        assertTrue(u.logged("Wi-Fi is left off (nothing is switched on during a shutdown)"));
    }

    @Test public void unpluggedInTheMiddleOfTheOffAndOn_wifiIsSwitchedBackOn() {
        Unit u = stuckAtStart("never");
        while (u.offAt.isEmpty() && u.now < 5 * 60_000) u.run(250);
        u.run(1_000);
        u.rules.onPlug(false, "plug state 10");
        assertTrue("switched back on, as it was", u.enabled);
        assertEquals(List.of("off", "on"), u.switches);
        u.run(30 * 60_000);
        assertEquals("nothing more after the unplug", 2, u.switches.size());
        assertEquals(1, u.disconnects);
    }

    /** The car switches Wi-Fi off while the count runs: that is not a stuck connection; the count starts again. */
    @Test public void carSwitchesOffDuringTheCount_theCountStartsAgain_switchOnRuleUnchanged() {
        Unit u = stuckAtStart("never");
        u.run(20_000);
        u.carSwitchesOff();
        u.run(StuckWatch.STUCK_MS - 1_000);
        assertEquals("no step: the new association has its own 25 s", 0, u.disconnects);
        assertEquals("the switch-on-again rule answered the car (after 1 s)", List.of("on"), u.switches);
        assertTrue(u.logged("switched off (not by Carkit)"));
        u.run(30_000);
        assertEquals(1, u.disconnects);
    }

    @Test public void androidAutoHasTheRadio_nothingDone() {
        Unit u = stuckAtStart("never");
        u.aa = true;
        u.run(30 * 60_000);
        assertEquals(0, u.disconnects);
        assertTrue(u.switches.isEmpty());
        assertEquals(StuckWatch.RADIO_ELSEWHERE, u.rules.status().stuck.state);
    }

    @Test public void notHeld_unplugged_nothingWatched() {
        Unit u = new Unit();
        u.broken = true;
        u.connected = "HomeWiFi";
        u.network = "102";
        u.state = "UNKNOWN";
        u.ip = "";
        u.rules = new WifiRules(u, config());
        u.run(60 * 60_000);
        assertFalse(u.held);
        assertEquals(0, u.disconnects);
        assertTrue(u.switches.isEmpty());
        assertEquals(0, u.watchLines());
    }

    // ------------------------------------------------------------------ what is not a stuck connection

    @Test public void slowDhcp_20s_noRepair() {
        Unit u = healthyAtHome();
        u.dhcpMs = 20_000;
        u.carSwitchesOff();                              // a new association, with a slow address
        u.run(5 * 60_000);
        assertTrue(u.works());
        assertEquals(0, u.disconnects);
        assertEquals(List.of("on"), u.switches);         // only the switch-on-again rule
        assertTrue(u.logged("the address came after"));
    }

    @Test public void connectedButNoInternet_forAnHour_noRepair_loggedOnce() {
        Unit u = healthyAtHome();
        u.validated = false;
        u.run(60 * 60_000);
        assertEquals(0, u.disconnects);
        assertTrue(u.switches.isEmpty());
        int n = 0;
        for (String l : u.log) if (l.contains("internet check has not passed")) n++;
        assertEquals(1, n);
        WifiRules.Status s = u.rules.status();
        assertEquals(StuckWatch.OK, s.stuck.state);
        assertNotNull(s.stuck.link);
        assertFalse(s.stuck.link.validated);
    }

    @Test public void associatedWithAnotherNetwork_notOurs_noRepair() {
        Unit u = healthyAtHome();
        u.broken = true;
        u.carSwitchesOff();
        u.run(1_500);                                    // the switch-on-again rule switches it on
        u.pending.removeIf(e -> e[1] == Unit.E_ASSOC);
        u.supplicant = "COMPLETED";                      // ...and it joins a phone's hotspot, which gives no address
        u.connected = "Phone hotspot";
        u.network = "120";
        u.state = "UNKNOWN";
        u.run(55_000);                                   // (at 60 s WifiRules' own "not on home" rule takes over)
        assertEquals("the watch leaves a network that is not home alone", 0, u.disconnects);
        assertEquals(List.of("on"), u.switches);
        assertEquals(StuckWatch.NOT_JOINED, u.rules.status().stuck.state);
        assertFalse(u.logged("Wi-Fi is stuck"));
    }

    @Test public void theNameHiddenWhileHeld_stillRepaired() {
        Unit u = healthyAtHome();
        u.hidden = true;                                 // background location gone: WifiInfo hides the name
        u.broken = true;
        u.cure = "disconnect";
        u.rules.onConnection(false);
        u.drop();
        u.supplicant = "COMPLETED";
        u.connected = "HomeWiFi";
        u.network = "130";
        u.state = "UNKNOWN";
        u.run(60_000);
        assertEquals(1, u.disconnects);
        assertTrue(u.works());
    }

    @Test public void stuckInTheHandshake_isRepairedToo() {
        Unit u = healthyAtHome();
        u.cure = "disconnect";
        u.rules.onConnection(false);
        u.drop();
        u.supplicant = "FOUR_WAY_HANDSHAKE";             // the radio on its way, and stays there
        u.connected = "HomeWiFi";
        u.run(StuckWatch.STUCK_MS + StuckWatch.CHECK_MS + 1_000);
        assertEquals(1, u.disconnects);
        u.run(10_000);
        assertTrue(u.works());
    }

    @Test public void disconnectRefused_goesStraightToOffAndOn() {
        Unit u = stuckAtStart("toggle");
        u.disconnectAllowed = false;
        u.run(45_000);
        assertEquals(1, u.disconnects);
        assertEquals(List.of("off", "on"), u.switches);
        assertTrue(u.logged("the disconnect was REFUSED"));
        u.run(10_000);
        assertTrue(u.works());
    }

    @Test public void statusShowsTheEpisode() {
        Unit u = stuckAtStart("never");
        u.run(10_000);
        WifiRules.Status s = u.rules.status();
        assertEquals(StuckWatch.NO_IP, s.stuck.state);
        assertTrue(s.stuck.noIpForMs >= 9_000);
        assertEquals("102", s.stuck.link.network);
        assertEquals("UNKNOWN", s.stuck.link.state);
        u.run(5 * 60_000);
        s = u.rules.status();
        assertTrue(s.stuck.steps >= 3);
        assertEquals("Wi-Fi off and on", s.stuck.lastStep);
        assertTrue(s.stuck.nextStepInMs > 0 || StuckWatch.REPAIRING.equals(s.stuck.state) || StuckWatch.NO_IP.equals(s.stuck.state));
    }

    // ------------------------------------------------------------------ the setting "Repair a stuck Wi-Fi connection"

    @Test public void theSetting_isOnByDefault() {
        assertTrue(new WifiRules.Config().repairStuck);
        Unit u = stuckAtStart("disconnect");
        assertTrue(u.rules.status().repairStuck);
    }

    @Test public void settingOff_aStuckConnectionIsLeftAsIs_as067() {
        Unit u = new Unit();
        u.broken = true;
        u.cure = "disconnect";
        u.connected = "HomeWiFi";
        u.network = "102";
        u.state = "UNKNOWN";
        u.ip = "";
        WifiRules.Config c = config();
        c.repairStuck = false;
        u.rules = new WifiRules(u, c);
        u.rules.onPlug(true, "test");
        assertTrue(u.held);
        u.run(30 * 60_000);
        assertEquals(0, u.disconnects);
        assertTrue(u.switches.isEmpty());
        assertEquals(0, u.watchLines());
        WifiRules.Status s = u.rules.status();
        assertFalse(s.repairStuck);
        assertEquals(StuckWatch.SWITCHED_OFF, s.stuck.state);
        assertTrue(u.lines(), u.logged("associated only so far: "));
        assertFalse("no promise of a repair", u.logged("watch repairs it"));
    }

    @Test public void settingSwitchedOnWhileStuck_repairsFromThen() {
        Unit u = new Unit();
        u.broken = true;
        u.cure = "disconnect";
        u.connected = "HomeWiFi";
        u.network = "102";
        u.nextNetwork = 103;
        u.state = "UNKNOWN";
        u.ip = "";
        WifiRules.Config c = config();
        c.repairStuck = false;
        u.rules = new WifiRules(u, c);
        u.rules.onPlug(true, "test");
        u.run(10 * 60_000);
        assertEquals(0, u.disconnects);
        u.rules.setConfig(config());                    // switched on (the default)
        assertTrue(u.logged("settings: repair a stuck Wi-Fi connection on"));
        u.run(StuckWatch.STUCK_MS + 10_000);
        assertEquals(1, u.disconnects);
        assertTrue(u.works());
        assertEquals(StuckWatch.OK, u.rules.status().stuck.state);
    }

    @Test public void settingSwitchedOffInTheMiddleOfTheOffAndOn_wifiIsSwitchedBackOn_thenLeftAlone() {
        Unit u = stuckAtStart("never");
        while (u.offAt.isEmpty() && u.now < 5 * 60_000) u.run(250);
        u.run(1_000);
        WifiRules.Config c = config();
        c.repairStuck = false;
        u.rules.setConfig(c);
        assertTrue("switched back on, as it was", u.enabled);
        assertEquals(List.of("off", "on"), u.switches);
        assertTrue(u.logged("settings: repair a stuck Wi-Fi connection off"));
        u.run(60 * 60_000);
        assertEquals("nothing more", 2, u.switches.size());
        assertEquals(1, u.disconnects);
        assertTrue("still held at home: only the repair is off", u.held);
    }

    /**
     * Android's own loop (seen on the emulator with DHCP blocked): an association without an address is dropped
     * after 18 s and tried again 2 s later, over and over. The short gaps do not start the count again: the watch acts
     * about 25 s into it, as for a hang.
     */
    @Test public void androidsOwnRetryLoop_isStuckToo() {
        Unit u = healthyAtHome();
        u.broken = true;
        u.cure = "toggle";
        u.giveUpMs = 18_000;
        u.rules.onConnection(false);                    // the connection is lost; Android associates again, no address
        u.drop();
        u.at(1_000, Unit.E_ASSOC);
        u.run(45_000);
        assertEquals("step 1 within 45 s:\n" + u.lines(), 1, u.disconnects);
        u.run(60_000);
        assertEquals("then step 2 (Wi-Fi off and on), which cures it here", List.of("off", "on"), u.switches);
        assertTrue(u.works());
        assertFalse("WifiRules' own off-and-on not on top", u.logged("(the last resort)"));
    }

    /** A gap of more than 15 s without any association starts the count again (home out of reach, say). */
    @Test public void aLongGapWithoutAssociation_startsTheCountAgain() {
        Unit u = stuckAtStart("never");
        u.run(20_000);
        u.drop();                                       // no association for 20 s
        u.run(20_000);
        u.at(0, Unit.E_ASSOC);
        u.run(StuckWatch.STUCK_MS - 6_000);
        assertEquals("the new association has its own 25 s", 0, u.disconnects);
        u.run(15_000);
        assertEquals(1, u.disconnects);
    }
}
