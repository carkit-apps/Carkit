package dev.ex5.carkit.ha;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

import java.util.TreeMap;

import dev.ex5.carkit.vhal.Vhal;

/** 0.13.0, "Also away from home": when a message goes to the webhook, and what is in it. */
public class AwayTest {
    private static final long MIN = 60_000;

    private static Bridge.Config config() {
        Bridge.Config c = BridgeTest.config();
        c.away = true;
        c.awayKey = "w1";
        return c;
    }

    /** Away from home with a network, parked, the cable out; nothing sent yet. */
    private static BridgeTest.Fake away(Bridge.Config c) {
        BridgeTest.Fake f = BridgeTest.started(c, null);
        f.b.setHome(Bridge.NOT_HOME, "another Wi-Fi");
        BridgeTest.parked(f);
        f.b.onDerived("plugged", false);
        f.b.onDerived("charging", false);
        f.b.onNetwork(true);
        return f;
    }

    /** The same, with the first message sent and taken. */
    private static BridgeTest.Fake sending() {
        BridgeTest.Fake f = away(config());
        f.pass(Away.SETTLE_MS);
        assertEquals(1, f.posts.size());
        ok(f);
        return f;
    }

    private static void ok(BridgeTest.Fake f) { f.b.onPosted(f.postId, null); }
    private static void fail(BridgeTest.Fake f) { f.b.onPosted(f.postId, "the server answered 502"); }
    private static JSONObject last(BridgeTest.Fake f) {
        try { return new JSONObject(f.posts.get(f.posts.size() - 1)); } catch (JSONException e) { throw new AssertionError(e); }
    }
    private static TreeMap<String, String> states(BridgeTest.Fake f) {
        TreeMap<String, String> m = new TreeMap<>();
        try {
            JSONObject o = last(f).getJSONObject("states");
            for (java.util.Iterator<String> i = o.keys(); i.hasNext(); ) { String k = i.next(); m.put(k, o.getString(k)); }
        } catch (JSONException e) { throw new AssertionError(e); }
        return m;
    }
    private static long lastAt(BridgeTest.Fake f) { return f.postedAt.get(f.postedAt.size() - 1); }
    private static void soc(BridgeTest.Fake f, double v) { f.b.onValue(Vhal.SOC_PCT, 0, v, 0); }
    private static void gear(BridgeTest.Fake f, int g) { f.b.onValue(Vhal.CURRENT_GEAR, 0, g, 0); }

    /** Lets the time pass and takes every message at once. */
    private static void passOk(BridgeTest.Fake f, long ms) {
        for (long end = f.now + ms; f.now < end; ) {
            int n = f.posts.size();
            f.pass(Math.min(500, end - f.now));
            if (f.posts.size() > n) ok(f);
        }
    }

    // ------------------------------------------------------------------ nothing at all

    private static void nothing(BridgeTest.Fake f, String state) {
        gear(f, 8);
        soc(f, 70);
        f.pass(60 * MIN);
        assertTrue(f.posts.isEmpty());
        assertFalse("not even the network is watched", f.watching);
        assertTrue(f.timers.toString(), !f.timers.containsKey(Away.T_NEXT) && !f.timers.containsKey(Away.T_GIVE_UP));
        assertEquals(state, f.status.away);
    }

    @Test public void off_by_default_nothing() {
        assertFalse(new Bridge.Config().away);
        Bridge.Config c = BridgeTest.config();
        c.awayKey = "w1";
        nothing(away(c), "off");
    }

    @Test public void the_bridge_off_nothing() {
        Bridge.Config c = config();
        c.enabled = false;
        nothing(away(c), "off");
    }

    @Test public void no_address_nothing() {
        Bridge.Config c = config();
        c.awayKey = "";
        nothing(away(c), "no-address");
    }

    @Test public void at_home_nothing() {
        BridgeTest.Fake f = BridgeTest.started(config(), null);
        f.b.setHome(Bridge.HOME, "home");
        f.accept();
        f.b.onNetwork(true);
        nothing(f, "home");
        f.lose();          // the MQTT server is gone, but this is home
        nothing(f, "home");
    }

    @Test public void home_not_known_nothing() {
        BridgeTest.Fake f = BridgeTest.started(config(), null);
        f.b.setHome(Bridge.UNKNOWN, "hidden");
        f.b.onNetwork(true);
        nothing(f, "home-unknown");
    }

    @Test public void switched_off_while_away_ends_it_at_once() {
        BridgeTest.Fake f = sending();
        gear(f, 8);
        f.pass(Away.MIN_GAP_MS);
        assertEquals(2, f.posts.size());        // one is under way
        Bridge.Config c = config();
        c.away = false;
        f.b.setConfig(c);
        assertEquals(1, f.cancelled);
        assertFalse(f.watching);
        ok(f);                                  // too late
        gear(f, 4);
        f.pass(60 * MIN);
        assertEquals(2, f.posts.size());
        assertEquals("off", f.status.away);
        f.b.setConfig(config());
        f.b.onNetwork(true);
        f.b.stop();                             // the whole bridge
        f.pass(60 * MIN);
        assertEquals(2, f.posts.size());
        assertFalse(f.watching);
    }

    @Test public void home_again_ends_it() {
        BridgeTest.Fake f = sending();
        f.b.setHome(Bridge.HOME, "home");
        assertFalse(f.watching);
        f.accept();
        soc(f, 60);
        f.pass(60 * MIN);
        assertEquals(1, f.posts.size());
        assertEquals("60.0", f.last(BridgeTest.ST + "soc").payload);
    }

    // ------------------------------------------------------------------ what is sent

    @Test public void the_first_message_holds_what_mqtt_would_get() {
        BridgeTest.Fake f = away(config());
        assertTrue(f.watching);
        soc(f, 63.4499);
        f.pass(Away.SETTLE_MS - 1);
        assertEquals(0, f.posts.size());
        f.pass(1);
        assertEquals(1, f.posts.size());
        assertEquals(1, last(f).optInt("v"));
        assertEquals("carkit/ex5", last(f).optString("prefix"));
        assertEquals(3, last(f).length());
        BridgeTest.Fake home = BridgeTest.connected();
        BridgeTest.parked(home);
        home.b.onDerived("plugged", false);
        home.b.onDerived("charging", false);
        soc(home, 63.4499);
        TreeMap<String, String> mqtt = new TreeMap<>();
        for (BridgeTest.Pub p : home.pubs) if (p.topic.startsWith(BridgeTest.ST) && !p.payload.isEmpty()) mqtt.put(p.topic.substring(BridgeTest.ST.length()), p.payload);
        assertEquals(mqtt.toString(), states(f).toString());
        assertEquals("63.4", states(f).get("soc"));
        assertEquals("P", states(f).get("gear"));
        assertEquals("OFF", states(f).get("charging"));
    }

    @Test public void the_receiving_side_can_check_it() {
        BridgeTest.Fake f = sending();
        for (String k : states(f).keySet()) {
            assertTrue(k, k.matches("^[a-z_]{1,40}$"));
            assertTrue(k, states(f).get(k).length() <= 64);
        }
        for (String k : Bridge.keys()) assertTrue(k, k.matches("^[a-z_]{1,40}$"));
    }

    @Test public void no_position_speed_or_trip() {
        BridgeTest.Fake f = sending();
        gear(f, 8);
        f.b.onValue(Vhal.SPEED, 0, 27.7, 0);
        f.b.onValue(Vhal.ODOMETER, 0, 3199.0, 0);
        passOk(f, 5 * MIN);
        gear(f, 4);
        passOk(f, 20 * MIN);
        for (String p : f.posts) for (String word : new String[] { "speed", "odo", "trip", "27.7", "3199", "lat", "lon", "vin", "close_windows" }) assertFalse(p, p.contains(word));
    }

    @Test public void an_entity_switched_off_is_not_sent() {
        Bridge.Config c = config();
        c.disabled.add("soc");
        c.disabled.remove("cabin_temperature");
        BridgeTest.Fake f = away(c);
        f.b.onValue(Vhal.CABIN_TEMP, 0, 21.3, 0);
        f.pass(Away.SETTLE_MS);
        ok(f);
        assertFalse(states(f).containsKey("soc"));
        assertEquals("21.5", states(f).get("cabin_temperature"));
        soc(f, 50);
        f.pass(2 * MIN);
        assertEquals("a change of it is none", 1, f.posts.size());
        Bridge.Config d = config();
        d.disabled.add("gear");
        f.b.setConfig(d);               // soc on, gear off; the minute is over
        assertEquals(2, f.posts.size());
        assertEquals("[soc]", states(f).keySet().toString());
        ok(f);
        gear(f, 8);
        f.pass(MIN);
        assertEquals(2, f.posts.size());
    }

    @Test public void another_prefix_is_sent_in_full() {
        BridgeTest.Fake f = sending();
        Bridge.Config c = config();
        c.prefix = "cars/mine";
        f.b.setConfig(c);
        f.pass(Away.MIN_GAP_MS);
        assertEquals("cars/mine", last(f).optString("prefix"));
        assertTrue(states(f).containsKey("soc") && states(f).containsKey("gear"));
    }

    @Test public void another_address_is_sent_everything() {
        BridgeTest.Fake f = sending();
        Bridge.Config c = config();
        c.awayKey = "w2";
        f.b.setConfig(c);
        f.b.onNetwork(true);
        f.pass(Away.MIN_GAP_MS);
        assertEquals(2, f.posts.size());
        assertTrue(states(f).containsKey("soc") && states(f).containsKey("gear"));
    }

    // ------------------------------------------------------------------ how often

    @Test public void a_gear_change_goes_at_once_but_not_two_within_5_s() {
        BridgeTest.Fake f = sending();
        f.pass(30_000);
        assertEquals(1, f.posts.size());
        soc(f, 79);
        gear(f, 8);
        f.pass(Away.GATHER_MS);
        assertEquals(2, f.posts.size());
        assertEquals("what was collected goes with it", "79.0", states(f).get("soc"));
        assertEquals("D", states(f).get("gear"));
        assertEquals("only what changed", 2, states(f).size());
        ok(f);
        gear(f, 2);
        f.pass(Away.MIN_GAP_MS - Away.GATHER_MS - 1);
        gear(f, 4);
        assertEquals(2, f.posts.size());
        f.pass(Away.GATHER_MS + 1);
        assertEquals(3, f.posts.size());
        assertEquals("the latest value, not one for each", "P", states(f).get("gear"));
    }

    @Test public void cable_and_charging_together_are_one_message() {
        BridgeTest.Fake f = sending();
        f.pass(30_000);
        f.b.onDerived("plugged", true);
        f.pass(100);
        f.b.onDerived("charging", true);
        f.b.onSetting("charge_status", "charging");
        f.pass(Away.GATHER_MS);
        assertEquals(2, f.posts.size());
        assertEquals("ON", states(f).get("plugged"));
        assertEquals("ON", states(f).get("charging"));
        assertEquals("ON", states(f).get("charging_switch"));
        assertEquals("charging", states(f).get("charge_status"));
    }

    @Test public void the_rest_is_collected_for_a_minute() {
        BridgeTest.Fake f = sending();
        long first = lastAt(f);
        double v = 80;
        for (int i = 0; i < 100; i++) {         // 200 s of a level that falls all the time
            soc(f, v -= 0.1);
            f.pass(2_000);
            if (f.postedAt.size() > 1 && f.postId == f.posts.size()) ok(f);
        }
        assertEquals("one at 60, 120 and 180 s", 4, f.posts.size());
        assertEquals(first + 3 * MIN, lastAt(f));
        assertEquals("[soc]", states(f).keySet().toString());
        assertEquals("a value of that moment", "71.0", states(f).get("soc"));
    }

    @Test public void a_change_taken_back_is_none() {
        BridgeTest.Fake f = sending();
        soc(f, 79);
        f.pass(10_000);
        soc(f, 80);
        f.pass(5 * MIN);
        assertEquals(1, f.posts.size());
    }

    @Test public void nothing_changed_a_sign_of_life_every_10_minutes() {
        BridgeTest.Fake f = sending();
        f.pass(Away.KEEPALIVE_MS - 1);
        assertEquals(1, f.posts.size());
        f.pass(1);
        assertEquals(2, f.posts.size());
        assertEquals("{\"v\":1,\"prefix\":\"carkit/ex5\",\"states\":{}}", f.posts.get(1));
        ok(f);
        f.pass(Away.KEEPALIVE_MS);
        assertEquals(3, f.posts.size());
        assertTrue("20 minutes after the first: everything once more", states(f).containsKey("soc") && states(f).containsKey("gear"));
    }

    @Test public void everything_again_after_15_minutes() {
        BridgeTest.Fake f = sending();
        long first = lastAt(f);
        double v = 80;
        int full = 0;
        for (int i = 0; i < 20; i++) {
            soc(f, v -= 0.5);
            int n = f.posts.size();
            f.pass(MIN);
            if (f.posts.size() == n) continue;
            if (states(f).containsKey("gear")) { full++; assertEquals(first + 15 * MIN, lastAt(f)); }
            ok(f);
        }
        assertEquals(1, full);
    }

    @Test public void never_two_within_5_s_whatever_happens() {
        BridgeTest.Fake f = away(config());
        java.util.Random r = new java.util.Random(7);
        for (int i = 0; i < 20_000; i++) {
            int n = f.posts.size();
            switch (r.nextInt(8)) {
                case 0: gear(f, r.nextBoolean() ? 4 : 8); break;
                case 1: f.b.onDerived("charging", r.nextBoolean()); break;
                case 2: soc(f, r.nextInt(100)); break;
                case 3: if (r.nextInt(20) == 0) f.b.onNetwork(r.nextBoolean()); break;
                case 4: if (r.nextInt(50) == 0) { f.b.setHome(Bridge.HOME, "h"); f.b.setHome(Bridge.NOT_HOME, "o"); f.b.onNetwork(true); } break;
                default: f.pass(r.nextInt(900));
            }
            if (f.posts.size() > n || r.nextInt(6) == 0) { if (r.nextInt(3) == 0) fail(f); else ok(f); }
        }
        assertTrue(f.posts.size() > 100);
        for (int i = 1; i < f.postedAt.size(); i++) assertTrue(f.postedAt.get(i) - f.postedAt.get(i - 1) >= Away.MIN_GAP_MS);
    }

    // ------------------------------------------------------------------ failures and networks

    @Test public void after_a_failure_it_backs_off_and_sends_everything_as_it_is_then() {
        BridgeTest.Fake f = sending();
        gear(f, 8);
        f.pass(Away.MIN_GAP_MS);
        assertEquals("[gear]", states(f).keySet().toString());
        long[] waits = { 5_000, 5_000, 8_000, 16_000, 32_000, 64_000, 128_000, 256_000, 300_000, 300_000 };      // 2 s and 4 s are under the 5 s between two
        for (long w : waits) {
            long at = lastAt(f);
            fail(f);
            assertEquals("waiting", f.status.away);
            soc(f, 80 - f.posts.size());
            gear(f, f.posts.size() % 2 == 0 ? 8 : 4);       // not even a gear change shortens it
            f.pass(w - 1);
            assertEquals(at, lastAt(f));
            f.pass(1);
            assertEquals(at + w, lastAt(f));
        }
        assertEquals("as it is now", String.valueOf(80.0 - (f.posts.size() - 1)), states(f).get("soc"));
        assertTrue(states(f).containsKey("plugged"));
        ok(f);
        assertEquals("sending", f.status.away);
        assertEquals("", f.status.awayError);
        int n = f.posts.size();
        soc(f, 40);
        f.pass(MIN);
        assertEquals(n + 1, f.posts.size());
        assertEquals("[soc]", states(f).keySet().toString());
        fail(f);
        long at = lastAt(f);
        f.pass(5_000);
        assertEquals("the count starts again", at + 5_000, lastAt(f));
    }

    @Test public void the_wait_has_a_random_part() {
        BridgeTest.Fake f = away(config());
        f.rnd = 1;
        f.pass(Away.SETTLE_MS);
        for (int i = 0; i < 4; i++) { fail(f); f.pass(8_000); }
        long at = lastAt(f);
        int n = f.posts.size();
        fail(f);                                    // the 5th: 32 s, halved
        f.pass(at + 15_999 - f.now);
        assertEquals(n, f.posts.size());
        f.pass(1);
        assertEquals(n + 1, f.posts.size());
    }

    @Test public void no_answer_is_a_failure() {
        BridgeTest.Fake f = away(config());
        f.pass(Away.SETTLE_MS);
        f.pass(Away.GIVE_UP_MS);
        assertEquals(1, f.cancelled);
        assertEquals("no answer within 30 s", f.status.awayError);
        int old = f.postId;
        f.pass(2_000);
        assertEquals(2, f.posts.size());
        f.b.onPosted(old, null);                    // the old one's answer comes after all: not taken for this one's
        assertEquals("waiting", f.status.away);
        ok(f);
        assertEquals("sending", f.status.away);
    }

    @Test public void one_at_a_time() {
        BridgeTest.Fake f = away(config());
        f.pass(Away.SETTLE_MS);
        for (int i = 0; i < 25; i++) { gear(f, i % 2 == 0 ? 8 : 4); f.pass(1_000); }
        assertEquals(1, f.posts.size());
    }

    @Test public void without_a_network_no_attempt_and_no_queue() {
        BridgeTest.Fake f = sending();
        f.b.onNetwork(false);
        assertEquals("no-network", f.status.away);
        for (int i = 0; i < 100; i++) { gear(f, i % 2 == 0 ? 8 : 4); soc(f, 79 - i * 0.1); f.pass(MIN); }
        assertEquals(1, f.posts.size());
        assertFalse(f.timers.containsKey(Away.T_NEXT));
        f.b.onNetwork(true);
        f.pass(Away.GATHER_MS);
        assertEquals("one message, with the values of now", 2, f.posts.size());
        assertEquals("69.1", states(f).get("soc"));
        f.pass(10_000);
        assertEquals(2, f.posts.size());
    }

    @Test public void a_network_that_comes_ends_the_wait() {
        BridgeTest.Fake f = away(config());
        f.pass(Away.SETTLE_MS);
        for (int i = 0; i < 9; i++) { fail(f); f.pass(5 * MIN); }
        fail(f);
        f.b.onNetwork(false);
        int n = f.posts.size();
        f.pass(20_000);
        f.b.onNetwork(true);
        assertEquals(n + 1, f.posts.size());
    }

    @Test public void once_more_after_the_last_will_can_have_come() {
        BridgeTest.Fake f = BridgeTest.connected();
        f.b.setConfig(config());
        BridgeTest.parked(f);
        gear(f, 8);
        f.lose();
        f.b.setHome(Bridge.NOT_HOME, "no Wi-Fi");
        long left = f.now;
        f.b.onNetwork(true);
        f.pass(Away.SETTLE_MS);
        assertEquals(1, f.posts.size());
        ok(f);
        f.pass(left + Away.WILL_MS - f.now - 1);
        assertEquals(1, f.posts.size());
        f.pass(1);
        assertEquals(2, f.posts.size());
        assertTrue(states(f).containsKey("soc"));
        ok(f);
        f.pass(5 * MIN);
        assertEquals("only once", 2, f.posts.size());
    }

    @Test public void the_status_says_when() {
        BridgeTest.Fake f = away(config());
        assertEquals("starting", f.status.away);
        f.pass(Away.SETTLE_MS);
        ok(f);
        assertEquals("sending", f.status.away);
        assertEquals(f.now, f.status.awaySentAt);
        assertEquals(1, f.status.awayCount);
        assertEquals("not-home", f.status.state);
        assertEquals("MQTT stays at home", 0, f.connects);
    }

    // ------------------------------------------------------------------ the address

    @Test public void https_only() {
        assertNull(Away.problem("https://home.example.com/api/webhook/0123456789abcdef"));
        assertNull(Away.problem("  https://home.example.com:8443/api/webhook/x-Y_z  "));
        assertNull(Away.problem("HTTPS://192.0.2.7/api/webhook/abc"));
        for (String u : new String[] { "http://home.example.com/api/webhook/abc", "HTTP://home.example.com/x", " http://x/y" }) assertEquals(u, Away.NOT_HTTPS, Away.problem(u));
        for (String u : new String[] { null, "", "home.example.com/api/webhook/abc", "https://", "https://home.example.com", "https://home.example.com/", "ftp://home.example.com/x", "file:///etc/hosts",
                "https://user:pass@home.example.com/x", "https://home.example.com/a b", "https://home.example.com/x#y", "https:/x/y", "javascript:alert(1)", "https://home.example.com/" + "a".repeat(600) })
            assertEquals(u, Away.NOT_AN_ADDRESS, Away.problem(u));
    }
}
