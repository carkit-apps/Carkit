package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Method;

import org.junit.Test;

import dev.ex5.carkit.adb.ListenRules;

/**
 * "ADB on request" listens again once the home Wi-Fi is back with its address (0.7.2). Once the home Wi-Fi
 * came back without its address (it came 5 s later) and port 29090 stayed closed for an hour.
 */
public class AdbListenTest {

    static ListenRules.Wifi wifi(String address, boolean home) {
        ListenRules.Wifi w = new ListenRules.Wifi();
        w.address = address;
        w.home = home;
        return w;
    }

    @Test public void noAddress_notListening_andNoTimer_offWifi() {
        ListenRules.Decision d = ListenRules.decide(true, wifi("", false));
        assertEquals("", d.address);
        assertEquals("not connected to a Wi-Fi", d.why);
        assertFalse("never a timer off Wi-Fi: the address's event brings it back", d.recheck);
        assertFalse(ListenRules.recheckAfterBind(true, false, false));
        assertFalse(d.counts);
    }

    @Test public void homeWithAddress_listens_noTimer() {
        ListenRules.Decision d = ListenRules.decide(true, wifi("192.168.1.23", true));
        assertEquals("192.168.1.23", d.address);
        assertEquals("on the home Wi-Fi", d.why);
        assertFalse(d.recheck);
        assertFalse("never while listening", ListenRules.recheckAfterBind(true, true, true));
        assertTrue(d.counts);
    }

    @Test public void onWifi_notHomeOrUnknown_theSafetyNetLooksAgain() {
        ListenRules.Decision d = ListenRules.decide(true, wifi("10.0.0.7", false));
        assertEquals("", d.address);
        assertEquals("not on the home Wi-Fi", d.why);
        assertTrue(d.recheck);
        ListenRules.Wifi u = wifi("192.168.1.23", false);
        u.unknown = true;
        d = ListenRules.decide(true, u);
        assertEquals("", d.address);
        assertTrue(d.recheck);
        assertTrue(ListenRules.recheckAfterBind(true, true, false));
    }

    @Test public void aFailedBind_isRetriedBySameSafetyNet() {
        ListenRules.Decision d = ListenRules.decide(true, wifi("192.168.1.23", true));
        assertFalse(d.recheck);
        assertTrue("on request, on Wi-Fi, not listening after the failed bind", ListenRules.recheckAfterBind(true, true, false));
    }

    @Test public void theWaits_1min_5min_thenEvery15min() {
        assertEquals(60_000, ListenRules.recheckMs(0));
        assertEquals(5 * 60_000, ListenRules.recheckMs(1));
        assertEquals(15 * 60_000, ListenRules.recheckMs(2));
        assertEquals(15 * 60_000, ListenRules.recheckMs(3));
        assertEquals(15 * 60_000, ListenRules.recheckMs(50));
        for (int i = 0; i < 100; i++) assertTrue("never sooner than a minute", ListenRules.recheckMs(i) >= 60_000);
    }

    @Test public void anyWifiAllowed_listensAnywhere() {
        ListenRules.Wifi w = wifi("10.0.0.7", false);
        w.anyWifiAllowed = true;
        ListenRules.Decision d = ListenRules.decide(true, w);
        assertEquals("10.0.0.7", d.address);
        assertFalse(d.recheck);
    }

    @Test public void otherModes_neverListen_neverRecheck() {
        ListenRules.Decision d = ListenRules.decide(false, wifi("192.168.1.23", true));
        assertEquals("", d.address);
        assertFalse(d.recheck);
        assertFalse(ListenRules.recheckAfterBind(false, true, false));
    }

    /**
     * The night, replayed with AdbKeepModule's rule: a look at each network event (available at
     * 23:06:22 without an address, the address's own event at 23:06:27), and the safety net only while on Wi-Fi with
     * an address and not listening. Listening comes from the address's event, at once, with no timer at all.
     */
    @Test public void replay_18December_recoversByTheAddressEvent() {
        long[] events = { 0, 5_000 };                     // 23:06:22 available; 23:06:27 the link properties (address)
        long addressAt = 5_000;
        String listening = "";
        long listeningAt = -1;
        int timers = 0;
        for (long now : events) {
            ListenRules.Decision d = ListenRules.decide(true, wifi(now >= addressAt ? "192.168.1.23" : "", now >= addressAt));
            if (!d.address.isEmpty()) { listening = d.address; listeningAt = now; }
            if (ListenRules.recheckAfterBind(true, now >= addressAt, !listening.isEmpty())) timers++;
        }
        assertEquals("192.168.1.23", listening);
        assertEquals("at the address's event", addressAt, listeningAt);
        assertEquals("no safety-net timer was needed", 0, timers);
    }

    /** Home, but the protection not known at first (no scan yet): the safety net finds it at 1 min, with no event. */
    @Test public void onWifi_homeNotYetToldBy_noEvent_theSafetyNetAt1Minute() {
        int step = 0;
        long now = 0, homeKnownAt = 40_000;
        ListenRules.Wifi w = wifi("192.168.1.23", false);
        w.unknown = true;
        ListenRules.Decision d = ListenRules.decide(true, w);
        assertTrue(d.recheck);
        now += ListenRules.recheckMs(step++);
        d = ListenRules.decide(true, wifi("192.168.1.23", now >= homeKnownAt));
        assertEquals("192.168.1.23", d.address);
        assertEquals(60_000, now);
    }

    /** The network callback of AdbKeepModule also answers a change of link properties (the address coming). */
    @Test public void theNetworkCallback_watchesTheLinkProperties() throws Exception {
        boolean found = false;
        for (int i = 1; i < 40 && !found; i++) {
            Class<?> c;
            try { c = Class.forName("dev.ex5.carkit.adb.AdbKeepModule$" + i, false, getClass().getClassLoader()); }
            catch (ClassNotFoundException e) { continue; }
            if (!"android.net.ConnectivityManager$NetworkCallback".equals(c.getSuperclass().getName())) continue;
            for (Method m : c.getDeclaredMethods()) if (m.getName().equals("onLinkPropertiesChanged")) found = true;
            assertTrue("AdbKeepModule's NetworkCallback has no onLinkPropertiesChanged", found);
        }
        assertTrue("AdbKeepModule's NetworkCallback was not found", found);
    }
}
