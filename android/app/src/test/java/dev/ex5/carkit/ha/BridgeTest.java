package dev.ex5.carkit.ha;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import dev.ex5.carkit.vhal.Vhal;

/** The Home Assistant bridge's rules: when it connects, what it publishes, the commands it takes, the trip summary. */
public class BridgeTest {

    static final class Pub {
        final String topic, payload;
        final int qos;
        final boolean retain;
        Pub(String t, String p, int q, boolean r) { topic = t; payload = p; qos = q; retain = r; }
        @Override public String toString() { return topic + "=" + payload + (retain ? " (retained)" : ""); }
    }

    static final class Fake implements Bridge.Host {
        long now = 1_800_000_000_000L;
        double rnd = 0;
        boolean up;
        int connects, polite, abrupt;
        final List<Pub> pubs = new ArrayList<>();
        final List<String> subs = new ArrayList<>();
        final List<String> commands = new ArrayList<>();
        final List<String> log = new ArrayList<>();
        final TreeMap<String, Long> timers = new TreeMap<>();
        String trip;
        Boolean cleaned;
        Bridge.Status status;
        Bridge b;

        @Override public long wall() { return now; }
        @Override public double random() { return rnd; }
        @Override public void connect() { connects++; }
        @Override public void disconnect(boolean p) { up = false; if (p) polite++; else abrupt++; }
        @Override public boolean publish(String topic, String payload, int qos, boolean retain) {
            if (!up) return false;
            pubs.add(new Pub(topic, payload, qos, retain));
            return true;
        }
        @Override public boolean subscribe(String[] topics) { for (String t : topics) subs.add(t); return up; }
        @Override public void command(String key, String value) { commands.add(key + "=" + value); }
        @Override public void later(String timer, long delayMs) { timers.put(timer, now + delayMs); }
        @Override public void cancel(String timer) { timers.remove(timer); }
        @Override public void log(String line) { log.add(line); }
        @Override public void saveTrip(String record) { trip = record; }
        @Override public void stopped(boolean c, String why) { cleaned = c; }
        @Override public void status(Bridge.Status s) { status = s; }
        // 0.13.0, away from home (AwayTest)
        final List<String> posts = new ArrayList<>();
        final List<Long> postedAt = new ArrayList<>();
        int postId, cancelled;
        boolean watching;
        @Override public long elapsed() { return now - 1_700_000_000_000L; }
        @Override public void post(int id, String json) { postId = id; posts.add(json); postedAt.add(now); }
        @Override public void cancelPost() { cancelled++; }
        @Override public void watchNetwork(boolean on) { watching = on; }

        /** The broker accepts the connection asked for. */
        void accept() { up = true; b.onConnected(); }
        void lose() { up = false; b.onLost("the connection broke"); }
        void pass(long ms) {
            long end = now + ms;
            for (;;) {
                String next = null;
                long at = Long.MAX_VALUE;
                for (java.util.Map.Entry<String, Long> e : timers.entrySet()) if (e.getValue() <= end && e.getValue() < at) { at = e.getValue(); next = e.getKey(); }
                if (next == null) break;
                now = at;
                timers.remove(next);
                b.onTimer(next);
            }
            now = end;
        }
        List<Pub> on(String topic) {
            List<Pub> l = new ArrayList<>();
            for (Pub p : pubs) if (p.topic.equals(topic)) l.add(p);
            return l;
        }
        Pub last(String topic) { List<Pub> l = on(topic); return l.isEmpty() ? null : l.get(l.size() - 1); }
        int count(String text) { int n = 0; for (String l : log) if (l.contains(text)) n++; return n; }
    }

    static Bridge.Config config() {
        Bridge.Config c = new Bridge.Config();
        c.enabled = true;
        c.host = "192.168.1.10";
        c.port = 1883;
        c.version = "0.4.0";
        c.connectionKey = "k1";
        return c;
    }

    static Fake started(Bridge.Config c, String trip) {
        Fake f = new Fake();
        f.b = new Bridge(f);
        f.b.start(c, trip);
        return f;
    }

    /** Switched on, at home, connected. */
    static Fake connected() {
        Fake f = started(config(), null);
        f.b.setHome(Bridge.HOME, "home");
        f.accept();
        return f;
    }

    static final String ST = "carkit/ex5/state/";

    static void parked(Fake f) {
        f.b.onValue(Vhal.CURRENT_GEAR, 0, 4, 0);
        f.b.onValue(Vhal.SOC_PCT, 0, 80.0, 0);
        f.b.onValue(Vhal.ODOMETER, 0, 3132.0, 0);
        f.b.onValue(Vhal.BATTERY_WH, 0, 48000, 0);
        f.b.onValue(Vhal.SPEED, 0, 0, 0);
    }

    // ------------------------------------------------------------------ when it connects

    @Test public void switchedOff_neverConnects() {
        Bridge.Config c = config();
        c.enabled = false;
        Fake f = started(c, null);
        f.b.setHome(Bridge.HOME, "home");
        f.b.onValue(Vhal.SOC_PCT, 0, 80, 0);
        assertEquals(0, f.connects);
        assertTrue(f.pubs.isEmpty());
        assertEquals("off", f.status.state);
    }

    @Test public void noBrokerSet_neverConnects() {
        Bridge.Config c = config();
        c.host = "";
        Fake f = started(c, null);
        f.b.setHome(Bridge.HOME, "home");
        assertEquals(0, f.connects);
        assertEquals("not-set", f.status.state);
    }

    @Test public void connectsOnlyOnTheHomeWifi_notWhenItCannotBeTold() {
        Fake f = started(config(), null);
        assertEquals(0, f.connects);                         // nothing known yet
        f.b.setHome(Bridge.UNKNOWN, "name hidden");
        assertEquals(0, f.connects);
        assertEquals("home-unknown", f.status.state);
        assertEquals("the first look is logged, whatever it finds", 1, f.count("cannot be told: not connecting"));
        f.b.setHome(Bridge.NOT_HOME, "other");
        assertEquals(0, f.connects);
        f.b.setHome(Bridge.HOME, "home");
        assertEquals(1, f.connects);
        f.b.setHome(Bridge.HOME, "home again");
        assertEquals(1, f.connects);                         // already connecting: not twice
    }

    @Test public void leavingHomeOrNameHidden_disconnectsPolitely() {
        Fake f = connected();
        f.b.setHome(Bridge.UNKNOWN, "hidden");
        assertFalse(f.up);
        assertEquals(1, f.polite);
        Pub off = f.last("carkit/ex5/status");
        assertEquals("offline", off.payload);
        assertTrue(off.retain);
        assertEquals("home-unknown", f.status.state);
    }

    @Test public void onConnect_availabilityOnline_subscriptions_andTheTripEventAnnounced() {
        Fake f = connected();
        Pub online = f.last("carkit/ex5/status");
        assertEquals("online", online.payload);
        assertTrue(online.retain);
        assertEquals(1, online.qos);
        assertTrue(f.subs.contains("carkit/ex5/cmd/+"));
        assertTrue(f.subs.contains("homeassistant/status"));
        assertNotNull(f.last("homeassistant/event/carkit_ex5/trip/config"));
        assertEquals("connected", f.status.state);
    }

    // ------------------------------------------------------------------ states and rounding

    @Test public void rounding_steps() {
        assertEquals("6.9", Bridge.round(6.93, 0.1));
        assertEquals("7.0", Bridge.round(6.96, 0.1));
        assertEquals("230", Bridge.round(230.4, 1));
        assertEquals("231", Bridge.round(230.6, 1));
        assertEquals("20.5", Bridge.round(20.3, 0.5));
        assertEquals("20.0", Bridge.round(20.2, 0.5));
        assertEquals("-3.5", Bridge.round(-3.4, 0.5));
        assertEquals("0.0", Bridge.round(-0.04, 0.1));     // never "-0.0"
        assertEquals("0", Bridge.round(-0.3, 1));
        assertNull(Bridge.round(Double.NaN, 0.1));
    }

    /** Switched on, at home, connected, every entity on. */
    static Fake connectedAll() {
        Bridge.Config c = config();
        c.disabled = new java.util.HashSet<>();
        Fake f = started(c, null);
        f.b.setHome(Bridge.HOME, "home");
        f.accept();
        return f;
    }

    @Test public void states_publishedRoundedRetained_onlyWhenTheRoundedValueChanges() {
        Fake f = connectedAll();
        f.b.onValue(Vhal.CHARGE_POWER_KW, 0, 6.93, 0);
        Pub p = f.last(ST + "charge_power");
        assertEquals("6.9", p.payload);
        assertTrue(p.retain);
        assertEquals(1, p.qos);
        f.b.onValue(Vhal.CHARGE_POWER_KW, 0, 6.94, 0);     // still 6.9
        f.b.onValue(Vhal.CHARGE_POWER_KW, 0, 6.91, 0);
        assertEquals(1, f.on(ST + "charge_power").size());
        f.b.onValue(Vhal.CHARGE_POWER_KW, 0, 6.96, 0);
        assertEquals(1, f.on(ST + "charge_power").size());     // throttled: at most once per 30 s
        f.pass(Bridge.THROTTLE_MS);
        assertEquals("7.0", f.last(ST + "charge_power").payload);
        assertEquals(2, f.on(ST + "charge_power").size());

        f.b.onValue(Vhal.CHARGE_VOLTAGE, 0, 230.4, 0);
        f.b.onValue(Vhal.CHARGE_VOLTAGE, 0, 229.6, 0);
        assertEquals(1, f.on(ST + "charge_voltage").size());
        assertEquals("230", f.last(ST + "charge_voltage").payload);

        f.b.onValue(Vhal.CHARGE_WORK_CURRENT, 0, 15.96, 0);
        assertEquals("16.0", f.last(ST + "charge_current").payload);

        f.b.onValue(Vhal.OUTSIDE_TEMP, 0, 20.3, 0);
        f.b.onValue(Vhal.OUTSIDE_TEMP, 0, 20.6, 0);
        assertEquals(1, f.on(ST + "outside_temperature").size());
        assertEquals("20.5", f.last(ST + "outside_temperature").payload);

        f.b.onValue(Vhal.RANGE_KM, 0, 430.4, 0);
        f.b.onValue(Vhal.RANGE_KM, 0, 429.6, 0);
        assertEquals(1, f.on(ST + "range").size());
        assertEquals("430", f.last(ST + "range").payload);

        f.b.onValue(Vhal.SOC_PCT, 0, 90.74, 0);
        f.b.onValue(Vhal.SOC_PCT, 0, 90.66, 0);
        assertEquals(1, f.on(ST + "soc").size());
        assertEquals("90.7", f.last(ST + "soc").payload);

        f.b.onValue(Vhal.BATTERY_WH, 0, 55500, 0);
        assertEquals("55.5", f.last(ST + "battery_energy").payload);
    }

    @Test public void anEntityIsAnnouncedOnlyOnceItsFirstValueHasCome() {
        Fake f = connected();
        assertNull(f.last("homeassistant/binary_sensor/carkit_ex5/doors/config"));
        assertNull(f.last("homeassistant/sensor/carkit_ex5/soc/config"));
        f.b.onValue(Vhal.SOC_PCT, 0, 80, 0);
        assertNotNull(f.last("homeassistant/sensor/carkit_ex5/soc/config"));
        int configs = f.on("homeassistant/sensor/carkit_ex5/soc/config").size();
        f.b.onValue(Vhal.SOC_PCT, 0, 81, 0);
        assertEquals(configs, f.on("homeassistant/sensor/carkit_ex5/soc/config").size());     // once per connection
        // the announcement comes before the first state
        int ci = f.pubs.indexOf(f.last("homeassistant/sensor/carkit_ex5/soc/config"));
        int si = f.pubs.indexOf(f.on(ST + "soc").get(0));
        assertTrue(ci < si);
    }

    @Test public void aValueWithAnErrorStatus_isNotPublished() {
        Fake f = connected();
        f.b.onValue(Vhal.RANGE_KM, 0, 430, 1);
        assertNull(f.last(ST + "range"));
    }

    @Test public void doors_fromTheEx5DoorVectorAndTheTailgate_likeTheDoorRule() {
        Fake f = connected();
        assertNull(f.last(ST + "doors"));
        for (int idx : new int[] { 0, 1, 2, 3, 5 }) f.b.onValue(Vhal.CAR_STATE, idx, 2, 0);
        assertEquals("OFF", f.last(ST + "doors").payload);
        f.b.onValue(Vhal.CAR_STATE, 1, 1, 0);                       // front passenger open
        assertEquals("ON", f.last(ST + "doors").payload);
        f.b.onValue(Vhal.CAR_STATE, 1, 2, 0);
        assertEquals("OFF", f.last(ST + "doors").payload);
        f.b.onValue(Vhal.CAR_STATE, 4, 1, 0);                       // index 4 is the bonnet: not a door (and not handed over by HaLink anyway)
        assertEquals("OFF", f.last(ST + "doors").payload);
        f.b.onValue(Vhal.TRUNK_STATUS, 0, 1, 0);
        assertEquals("OFF", f.last(ST + "doors").payload);
        f.b.onValue(Vhal.TRUNK_STATUS, 0, 9, 0);                    // half closed = not closed
        assertEquals("ON", f.last(ST + "doors").payload);
        f.b.onValue(Vhal.TRUNK_STATUS, 0, 0, 0);                    // unknown: the vector's closed boot decides
        assertEquals("OFF", f.last(ST + "doors").payload);
        f.b.onValue(Vhal.CAR_STATE, 0, 0, 0);                       // the driver's door unknown is not open
        assertEquals("OFF", f.last(ST + "doors").payload);
    }

    @Test public void doorsLocksLightsGearAndDerived() {
        Fake f = connected();
        int fl = 1, fr = 4, rl = 16, rr = 64;
        for (int a : new int[] { fl, fr, rl, rr }) { f.b.onValue(Vhal.DOOR_POS, a, 0, 0); }
        f.b.onValue(Vhal.CENTRAL_LOCK, 0, 1, 0);
        assertNull("DOOR_POS at 0 alone says nothing (the EX5 never fills it)", f.last(ST + "doors"));
        assertEquals("OFF", f.last(ST + "locks").payload);          // all locked
        for (int idx : new int[] { 0, 1, 2, 3, 5 }) f.b.onValue(Vhal.CAR_STATE, idx, 2, 0);   // the door vector, one value per index
        assertEquals("OFF", f.last(ST + "doors").payload);
        f.b.onValue(Vhal.DOOR_POS, rl, 1, 0);                       // DOOR_POS above 0: the fallback counts from now on
        assertEquals("ON", f.last(ST + "doors").payload);
        f.b.onValue(Vhal.DOOR_POS, rl, 0, 0);
        assertEquals("OFF", f.last(ST + "doors").payload);
        f.b.onValue(Vhal.CENTRAL_LOCK, 0, 0, 0);
        assertEquals("ON", f.last(ST + "locks").payload);           // ON = unlocked, as Home Assistant's lock class has it
        f.b.onValue(Vhal.HEADLIGHTS, 0, 1, 0);
        assertEquals("ON", f.last(ST + "headlights").payload);
        f.b.onValue(Vhal.HEADLIGHTS, 0, 0, 0);
        assertEquals("OFF", f.last(ST + "headlights").payload);
        f.b.onValue(Vhal.CURRENT_GEAR, 0, 4, 0);
        assertEquals("P", f.last(ST + "gear").payload);
        f.b.onValue(Vhal.CURRENT_GEAR, 0, 8, 0);
        assertEquals("D", f.last(ST + "gear").payload);
        f.b.onValue(Vhal.CURRENT_GEAR, 0, 2, 0);
        assertEquals("R", f.last(ST + "gear").payload);
        f.b.onDerived("plugged", true);
        f.b.onDerived("charging", false);
        assertEquals("ON", f.last(ST + "plugged").payload);
        assertEquals("OFF", f.last(ST + "charging").payload);
        f.b.onSetting("charge_limit", "98");
        assertEquals("98", f.last(ST + "charge_limit").payload);
    }

    /** 0.8.7: the car sends no zeros at a stop, its last values stay: power, voltage and current are 0 while not charging. */
    @Test public void chargingFigures_are0AsSoonAsItIsNotCharging_notThrottled_andTheCarsAgainWhenItCharges() {
        Fake f = connected();
        f.b.onDerived("charging", true);
        f.b.onValue(Vhal.CHARGE_POWER_KW, 0, 1.52, 0);
        f.b.onValue(Vhal.CHARGE_WORK_CURRENT, 0, 6.8, 0);
        f.b.onValue(Vhal.CHARGE_VOLTAGE, 0, 229.4, 0);
        assertEquals("1.5", f.last(ST + "charge_power").payload);
        f.pass(2_000);
        f.b.onDerived("charging", false);                           // stopped 2 s later: at once, not after the 30 s
        assertEquals("0.0", f.last(ST + "charge_power").payload);
        f.b.onValue(Vhal.CHARGE_POWER_KW, 0, 1.0, 0);               // the car's own draw (heating) is not charging power
        f.pass(Bridge.THROTTLE_MS);
        assertEquals("0.0", f.last(ST + "charge_power").payload);
        assertEquals("0.0", f.b.value(entity("charge_current")));
        assertEquals("0", f.b.value(entity("charge_voltage")));
        f.b.onDerived("charging", true);
        f.pass(Bridge.THROTTLE_MS);
        assertEquals("1.0", f.last(ST + "charge_power").payload);
        assertEquals("6.8", f.b.value(entity("charge_current")));
    }

    @Test public void chargingFigures_0AlsoWhenTheCarNeverSentAny_soAnOldRetainedValueIsReplaced() {
        Fake f = connected();
        assertNull("not known yet whether it charges", f.last(ST + "charge_power"));
        f.b.onDerived("charging", false);
        assertEquals("0.0", f.last(ST + "charge_power").payload);
        assertTrue(f.last(ST + "charge_power").retain);
    }

    static Bridge.E entity(String key) { for (Bridge.E e : Bridge.ENTITIES) if (e.key.equals(key)) return e; throw new AssertionError(key); }

    /** 0.7.2: the daily record's last capacity, a sensor with long-term statistics, read-only. */
    @Test public void batteryCapacity_fromTheSettings_noStateBeforeTheFirstEntry_readOnly() {
        Fake f = connected();
        assertNull(f.last(ST + "battery_capacity"));
        assertNull(f.last("homeassistant/sensor/carkit_ex5/battery_capacity/config"));
        f.b.onSetting("battery_capacity", "57.18");
        assertEquals("57.18", f.last(ST + "battery_capacity").payload);
        assertTrue(f.last(ST + "battery_capacity").retain);
        String j = f.last("homeassistant/sensor/carkit_ex5/battery_capacity/config").payload;
        assertTrue(j, j.contains("\"device_class\":\"energy_storage\"") && j.contains("\"unit_of_measurement\":\"kWh\"")
                && j.contains("\"state_class\":\"measurement\"") && !j.contains("command_topic"));
        f.b.onSetting("battery_capacity", "57.18");
        assertEquals(1, f.on(ST + "battery_capacity").size());     // unchanged: not again
        f.b.onSetting("battery_capacity", "57.05");
        assertEquals("57.05", f.last(ST + "battery_capacity").payload);
        f.b.onMessage("carkit/ex5/cmd/battery_capacity", "60".getBytes(), false);
        assertTrue(f.commands.isEmpty());
    }

    @Test public void gearNumbers() {
        assertEquals("P", Bridge.gearText(4));
        assertEquals("R", Bridge.gearText(2));
        assertEquals("N", Bridge.gearText(1));
        assertEquals("D", Bridge.gearText(8));
        assertEquals("D", Bridge.gearText(16));
        assertNull(Bridge.gearText(0));
        assertNull(Bridge.gearText(Double.NaN));
    }

    // ------------------------------------------------------------------ no queue, full state at each connection

    @Test public void noQueue_whileOffline_nothingIsKept_andTheReconnectSendsOnlyTheLatestState() {
        Fake f = connected();
        f.b.onValue(Vhal.SOC_PCT, 0, 80.0, 0);
        f.b.onValue(Vhal.OUTSIDE_TEMP, 0, 10.0, 0);
        f.lose();
        f.pubs.clear();
        f.b.onValue(Vhal.SOC_PCT, 0, 79.0, 0);
        f.b.onValue(Vhal.SOC_PCT, 0, 78.0, 0);
        f.b.onValue(Vhal.SOC_PCT, 0, 77.0, 0);
        f.b.onValue(Vhal.OUTSIDE_TEMP, 0, 12.0, 0);
        assertTrue(f.pubs.isEmpty());
        f.pass(Bridge.RETRY_BASE_MS);                // the back-off is over: it connects again
        assertEquals(2, f.connects);
        f.accept();
        List<Pub> soc = f.on(ST + "soc");
        assertEquals(1, soc.size());                 // not 79, 78, 77: only how it is now
        assertEquals("77.0", soc.get(0).payload);
        assertTrue(soc.get(0).retain);
        assertEquals("12.0", f.last(ST + "outside_temperature").payload);
    }

    @Test public void reconnect_publishesTheFullStateRetained_evenUnchangedValues() {
        Fake f = connected();
        parked(f);
        f.b.onSetting("night_rule", "ON");
        f.b.onDerived("plugged", false);
        f.b.setHome(Bridge.NOT_HOME, "away");
        f.pubs.clear();
        f.b.setHome(Bridge.HOME, "home");
        f.accept();
        for (String k : new String[] { "gear", "soc", "battery_energy", "night_rule", "plugged" }) {
            Pub p = f.last(ST + k);
            assertNotNull(k, p);
            assertTrue(k, p.retain);
            assertEquals(k, 1, p.qos);
        }
        assertNotNull(f.last("homeassistant/sensor/carkit_ex5/soc/config"));
    }

    @Test public void homeAssistantRestart_birthMessage_announcesEverythingAgain_butARetainedOneDoesNot() {
        Fake f = connected();
        f.b.onValue(Vhal.SOC_PCT, 0, 80, 0);
        f.pubs.clear();
        f.b.onMessage("homeassistant/status", "online".getBytes(), true);
        assertTrue(f.pubs.isEmpty());
        f.b.onMessage("homeassistant/status", "offline".getBytes(), false);
        assertTrue(f.pubs.isEmpty());
        f.b.onMessage("homeassistant/status", "online".getBytes(), false);
        assertNotNull(f.last("homeassistant/sensor/carkit_ex5/soc/config"));
        assertEquals("80.0", f.last(ST + "soc").payload);
    }

    // ------------------------------------------------------------------ discovery

    @Test public void discovery_oneDevice_stableIds_availability_unitsAndClasses() {
        Bridge.Config c = config();
        String soc = Bridge.discoveryJson(c, Bridge.BY_KEY.get("soc"));
        assertTrue(soc, soc.contains("\"unique_id\":\"carkit_ex5_soc\""));
        assertTrue(soc.contains("\"state_topic\":\"carkit/ex5/state/soc\""));
        assertTrue(soc.contains("\"availability_topic\":\"carkit/ex5/status\""));
        assertTrue(soc.contains("\"device_class\":\"battery\""));
        assertTrue(soc.contains("\"unit_of_measurement\":\"%\""));
        assertTrue(soc.contains("\"state_class\":\"measurement\""));
        assertTrue(soc.contains("\"identifiers\":[\"carkit_ex5\"]"));
        assertTrue(soc.contains("\"sw_version\":\"Carkit 0.4.0\""));
        assertFalse(soc.contains("command_topic"));
        for (Bridge.E e : Bridge.ENTITIES) {
            String j = Bridge.discoveryJson(c, e);
            assertTrue(e.key, j.contains("\"availability_topic\":\"carkit/ex5/status\""));
            assertTrue(e.key, j.contains("\"unique_id\":\"carkit_ex5_" + e.key + "\""));
            assertTrue(e.key, j.startsWith("{") && j.endsWith("}"));
            assertEquals(e.key, count(j, '{'), count(j, '}'));
            assertEquals(e.key, "homeassistant/" + e.component + "/carkit_ex5/" + e.key + "/config", Bridge.configTopic(c, e));
        }
        String limit = Bridge.discoveryJson(c, Bridge.BY_KEY.get("charge_limit"));
        assertTrue(limit, limit.contains("\"command_topic\":\"carkit/ex5/cmd/charge_limit\""));
        assertTrue(limit.contains("\"min\":50") && limit.contains("\"max\":100") && limit.contains("\"step\":1"));
        String sw = Bridge.discoveryJson(c, Bridge.BY_KEY.get("ambient_window"));
        assertTrue(sw.contains("\"command_topic\":\"carkit/ex5/cmd/ambient_window\""));
        assertTrue(sw.contains("\"entity_category\":\"config\""));
        String stop = Bridge.discoveryJson(c, Bridge.BY_KEY.get("charge_send_stop"));
        assertFalse("really send the stop is read-only", stop.contains("command_topic"));
        String temp = Bridge.discoveryJson(c, Bridge.BY_KEY.get("outside_temperature"));
        assertTrue(temp.contains("\"unit_of_measurement\":\"°C\""));
        String trip = Bridge.discoveryJson(c, Bridge.BY_KEY.get("trip"));
        assertTrue(trip.contains("\"state_topic\":\"carkit/ex5/event/trip\"") && trip.contains("\"event_types\":[\"trip\"]"));
        String gear = Bridge.discoveryJson(c, Bridge.BY_KEY.get("gear"));
        assertTrue(gear.contains("\"device_class\":\"enum\"") && gear.contains("\"options\":[\"P\",\"R\",\"N\",\"D\"]"));
        assertFalse(gear.contains("state_class"));
    }

    @Test public void onlySafeSettingsAreCommandable() {
        for (String k : new String[] { "ambient_window", "ambient_headlamps", "night_rule", "wifi_home_charging", "wifi_home_always", "charge_limit" }) {
            assertTrue(k, Bridge.commandable(k));
        }
        for (String k : new String[] { "charge_send_stop", "soc", "doors", "locks", "gear", "trip", "nonsense" }) {
            assertFalse(k, Bridge.commandable(k));
        }
    }

    private static int count(String s, char c) { int n = 0; for (char x : s.toCharArray()) if (x == c) n++; return n; }

    // ------------------------------------------------------------------ commands

    @Test public void commands_checked_andOnlyForCarkitsSettings() {
        Fake f = connected();
        f.b.onMessage("carkit/ex5/cmd/ambient_window", "ON".getBytes(), false);
        f.b.onMessage("carkit/ex5/cmd/night_rule", "off".getBytes(), false);
        f.b.onMessage("carkit/ex5/cmd/charge_limit", "80".getBytes(), false);
        f.b.onMessage("carkit/ex5/cmd/charge_limit", "90.0".getBytes(), false);
        assertEquals("[ambient_window=ON, night_rule=OFF, charge_limit=80, charge_limit=90]", f.commands.toString());

        f.commands.clear();
        f.b.onMessage("carkit/ex5/cmd/ambient_window", "maybe".getBytes(), false);
        f.b.onMessage("carkit/ex5/cmd/charge_limit", "49".getBytes(), false);
        f.b.onMessage("carkit/ex5/cmd/charge_limit", "101".getBytes(), false);
        f.b.onMessage("carkit/ex5/cmd/charge_limit", "80.5".getBytes(), false);
        f.b.onMessage("carkit/ex5/cmd/charge_limit", "eighty".getBytes(), false);
        f.b.onMessage("carkit/ex5/cmd/charge_limit", "NaN".getBytes(), false);
        f.b.onMessage("carkit/ex5/cmd/ambient_window", "ON                       ".getBytes(), false);    // 25 bytes
        f.b.onMessage("carkit/ex5/cmd/ambient_window", "ON".getBytes(), true);        // retained: stale
        assertTrue(f.commands.toString(), f.commands.isEmpty());
        assertEquals(8, f.status.rejected);

        f.b.onMessage("carkit/ex5/cmd/charge_send_stop", "ON".getBytes(), false);    // read-only
        f.b.onMessage("carkit/ex5/cmd/soc", "50".getBytes(), false);
        f.b.onMessage("carkit/ex5/cmd/whatever", "ON".getBytes(), false);
        f.b.onMessage("someone/else/topic", "ON".getBytes(), false);
        f.b.onMessage("carkit/ex5/cmd/ambient_window/x", "ON".getBytes(), false);
        assertTrue(f.commands.isEmpty());
        assertEquals(4, f.status.commands);
    }

    // ------------------------------------------------------------------ the trip summary

    @Test public void trip_driveAwayAndBack_oneSummaryAtTheNextConnection() {
        Fake f = connected();
        parked(f);
        long start = f.now;
        f.b.onValue(Vhal.CURRENT_GEAR, 0, 8, 0);          // D, at home and connected
        assertNotNull(f.trip);
        f.b.setHome(Bridge.NOT_HOME, "driving away");
        f.b.onValue(Vhal.SPEED, 0, 20, 0);
        f.now += 30 * 60_000;
        f.b.onValue(Vhal.ODOMETER, 0, 3157.4, 0);
        f.b.onValue(Vhal.SOC_PCT, 0, 75.5, 0);
        f.b.onValue(Vhal.BATTERY_WH, 0, 45300, 0);
        f.b.onValue(Vhal.SPEED, 0, 0, 0);
        f.b.onValue(Vhal.CURRENT_GEAR, 0, 4, 0);          // P, at home again
        assertTrue(f.on("carkit/ex5/event/trip").isEmpty());
        f.b.setHome(Bridge.HOME, "home");
        f.accept();
        List<Pub> ev = f.on("carkit/ex5/event/trip");
        assertEquals(1, ev.size());
        Pub e = ev.get(0);
        assertFalse("an event is not retained", e.retain);
        assertEquals(1, e.qos);
        assertTrue(e.payload, e.payload.startsWith("{\"event_type\":\"trip\""));
        assertTrue(e.payload, e.payload.contains("\"start\":\"" + Bridge.iso(start) + "\""));
        assertTrue(e.payload, e.payload.contains("\"duration_min\":30"));
        assertTrue(e.payload, e.payload.contains("\"distance_km\":25.4"));
        assertTrue(e.payload, e.payload.contains("\"soc_start\":80.0"));
        assertTrue(e.payload, e.payload.contains("\"soc_end\":75.5"));
        assertTrue(e.payload, e.payload.contains("\"soc_used\":4.5"));
        assertTrue(e.payload, e.payload.contains("\"energy_used_kwh\":2.7"));
        assertTrue(e.payload, e.payload.contains("\"legs\":1"));
        assertFalse(e.payload.contains("end_approximate"));
        assertNull(f.trip);
        // the next connection: no second summary
        f.b.setHome(Bridge.NOT_HOME, "x");
        f.b.setHome(Bridge.HOME, "home");
        f.accept();
        assertEquals(1, f.on("carkit/ex5/event/trip").size());
    }

    @Test public void trip_parkedAgainWhileAway_isOneTripWithTwoLegs() {
        Fake f = connected();
        parked(f);
        f.b.setHome(Bridge.NOT_HOME, "away");                 // e.g. Wi-Fi out of reach before the car moves
        f.b.onValue(Vhal.CURRENT_GEAR, 0, 8, 0);
        f.b.onValue(Vhal.ODOMETER, 0, 3140, 0);
        f.b.onValue(Vhal.CURRENT_GEAR, 0, 4, 0);              // the shop
        f.now += 20 * 60_000;
        f.b.onValue(Vhal.CURRENT_GEAR, 0, 8, 0);
        f.b.onValue(Vhal.ODOMETER, 0, 3150, 0);
        f.b.onValue(Vhal.CURRENT_GEAR, 0, 4, 0);
        f.b.setHome(Bridge.HOME, "home");
        f.accept();
        List<Pub> ev = f.on("carkit/ex5/event/trip");
        assertEquals(1, ev.size());
        assertTrue(ev.get(0).payload, ev.get(0).payload.contains("\"legs\":2"));
        assertTrue(ev.get(0).payload, ev.get(0).payload.contains("\"distance_km\":18.0"));
    }

    @Test public void trip_reconnectWhileStillDriving_summaryComesAtP() {
        Fake f = connected();
        parked(f);
        f.b.onValue(Vhal.CURRENT_GEAR, 0, 8, 0);
        f.b.setHome(Bridge.NOT_HOME, "away");
        f.b.onValue(Vhal.ODOMETER, 0, 3150, 0);
        f.b.setHome(Bridge.HOME, "home");                     // back in the street, still in D
        f.accept();
        assertTrue(f.on("carkit/ex5/event/trip").isEmpty());
        f.b.onValue(Vhal.CURRENT_GEAR, 0, 4, 0);
        assertEquals(1, f.on("carkit/ex5/event/trip").size());
    }

    @Test public void trip_movedInTheDrivewayWhileConnected_noSummary() {
        Fake f = connected();
        parked(f);
        f.b.onValue(Vhal.CURRENT_GEAR, 0, 2, 0);              // R
        f.b.onValue(Vhal.ODOMETER, 0, 3132.1, 0);
        f.b.onValue(Vhal.CURRENT_GEAR, 0, 4, 0);
        assertTrue(f.on("carkit/ex5/event/trip").isEmpty());
        assertNull(f.trip);
    }

    @Test public void trip_noDistanceAndNoSpeed_noSummary() {
        Fake f = connected();
        parked(f);
        f.b.setHome(Bridge.NOT_HOME, "away");
        f.b.onValue(Vhal.CURRENT_GEAR, 0, 8, 0);
        f.now += 5 * 60_000;
        f.b.onValue(Vhal.CURRENT_GEAR, 0, 4, 0);
        f.b.setHome(Bridge.HOME, "home");
        f.accept();
        assertTrue(f.on("carkit/ex5/event/trip").isEmpty());
        assertEquals(1, f.count("not a drive"));
    }

    @Test public void trip_keptAcrossARestart_publishedAtTheFirstConnection() {
        Fake f = connected();
        parked(f);
        f.b.setHome(Bridge.NOT_HOME, "away");
        f.b.onValue(Vhal.CURRENT_GEAR, 0, 8, 0);
        f.b.onValue(Vhal.ODOMETER, 0, 3160, 0);
        f.b.onValue(Vhal.CURRENT_GEAR, 0, 4, 0);
        String record = f.trip;
        assertNotNull(record);
        // the head unit restarts: a new bridge with the record kept
        Fake g = started(config(), record);
        g.b.setHome(Bridge.HOME, "home");
        g.accept();
        List<Pub> ev = g.on("carkit/ex5/event/trip");
        assertEquals(1, ev.size());
        assertTrue(ev.get(0).payload, ev.get(0).payload.contains("\"distance_km\":28.0"));
        assertNull(g.trip);
    }

    @Test public void trip_aRestartWhileDriving_theEndIsMarkedApproximate() {
        Fake f = connected();
        parked(f);
        f.b.onValue(Vhal.CURRENT_GEAR, 0, 8, 0);
        f.b.setHome(Bridge.NOT_HOME, "away");
        String record = f.trip;
        Fake g = started(config(), record);                    // restarted while driving; first gear seen is P
        g.b.onValue(Vhal.ODOMETER, 0, 3170, 0);
        g.b.onValue(Vhal.CURRENT_GEAR, 0, 4, 0);
        g.b.setHome(Bridge.HOME, "home");
        g.accept();
        List<Pub> ev = g.on("carkit/ex5/event/trip");
        assertEquals(1, ev.size());
        assertTrue(ev.get(0).payload, ev.get(0).payload.contains("\"end_approximate\":true"));
    }

    @Test public void tripRecord_roundTrip() {
        Bridge.Trip t = new Bridge.Trip();
        t.active = true; t.sawOffline = true; t.startAt = 5; t.endAt = 9; t.startSoc = 80; t.endSoc = Double.NaN; t.startOdo = 1; t.legs = 3; t.maxSpeed = 12.5;
        Bridge.Trip u = Bridge.Trip.parse(t.record());
        assertNotNull(u);
        assertEquals(t.record(), u.record());
        assertNull(Bridge.Trip.parse("garbage"));
        assertNull(Bridge.Trip.parse(""));
        assertNull(Bridge.Trip.parse(null));
    }

    // ------------------------------------------------------------------ reconnecting

    @Test public void retryDelay_doublesUpToFiveMinutes_withJitterOfUpToAHalf() {
        assertEquals(2_000, Bridge.retryDelay(1, 0));
        assertEquals(4_000, Bridge.retryDelay(2, 0));
        assertEquals(8_000, Bridge.retryDelay(3, 0));
        assertEquals(1_000, Bridge.retryDelay(1, 1));
        assertEquals(300_000, Bridge.retryDelay(9, 0));
        assertEquals(300_000, Bridge.retryDelay(50, 0));
        assertEquals(150_000, Bridge.retryDelay(50, 1));
        long d = Bridge.retryDelay(4, 0.5);
        assertTrue(d >= 8_000 && d <= 16_000);
    }

    @Test public void failures_backOff_andComingHomeCancelsTheWait() {
        Fake f = started(config(), null);
        f.b.setHome(Bridge.HOME, "home");
        assertEquals(1, f.connects);
        f.b.onFailed("refused: not authorised", true);
        assertEquals("waiting", f.status.state);
        assertEquals(Long.valueOf(f.now + 2_000), f.timers.get(Bridge.T_RETRY));
        f.pass(2_000);
        assertEquals(2, f.connects);
        f.b.onFailed("no answer", false);
        assertEquals(Long.valueOf(f.now + 4_000), f.timers.get(Bridge.T_RETRY));
        f.b.setHome(Bridge.NOT_HOME, "away");
        assertNull(f.timers.get(Bridge.T_RETRY));
        f.b.setHome(Bridge.HOME, "home");
        assertEquals(3, f.connects);
        assertTrue(f.count("check the user name, password") >= 1);
    }

    @Test public void aConnectionThatLasted_resetsTheBackOff() {
        Fake f = connected();
        f.now += Bridge.STABLE_MS;
        f.lose();
        assertEquals(Long.valueOf(f.now + 2_000), f.timers.get(Bridge.T_RETRY));
        f.pass(2_000);
        f.accept();
        f.now += 5_000;                                      // a short one
        f.lose();
        assertEquals(Long.valueOf(f.now + 4_000), f.timers.get(Bridge.T_RETRY));
    }

    @Test public void newBrokerSettings_reconnect() {
        Fake f = connected();
        Bridge.Config c = config();
        c.connectionKey = "k2";
        f.b.setConfig(c);
        assertEquals(1, f.polite);
        assertEquals(2, f.connects);
        Bridge.Config same = config();
        same.connectionKey = "k2";
        f.b.setConfig(same);
        assertEquals(2, f.connects);
    }

    @Test public void newTopics_whileConnected_theOldOnesAreEmptiedFirst() {
        Fake f = connected();
        f.b.onValue(Vhal.SOC_PCT, 0, 80, 0);
        Bridge.Config c = config();
        c.prefix = "car/ex5";
        f.b.setConfig(c);
        Pub old = f.last("homeassistant/sensor/carkit_ex5/soc/config");
        assertEquals("", old.payload);
        assertTrue(old.retain);
        assertEquals("", f.last("carkit/ex5/state/soc").payload);
        assertEquals("", f.last("carkit/ex5/status").payload);     // nothing retained is left on the old topics
        f.accept();
        assertEquals("online", f.last("car/ex5/status").payload);
        assertTrue(f.last("homeassistant/sensor/carkit_ex5/soc/config").payload.contains("car/ex5/state/soc"));
    }

    // ------------------------------------------------------------------ switching off

    @Test public void switchOff_whileConnected_emptiesEveryRetainedConfigAndState() {
        Fake f = connected();
        parked(f);
        f.pubs.clear();
        f.b.stop();
        for (Bridge.E e : Bridge.ENTITIES) {
            Pub p = f.last(Bridge.configTopic(config(), e));
            assertNotNull(e.key, p);
            assertEquals(e.key, "", p.payload);
            assertTrue(e.key, p.retain);
        }
        assertEquals("", f.last(ST + "soc").payload);
        assertEquals("", f.last("carkit/ex5/status").payload);
        assertEquals(Boolean.TRUE, f.cleaned);
        assertFalse(f.up);
        assertNull(f.trip);
        assertEquals("stopped", f.status.state);
        // nothing more after that
        f.pubs.clear();
        f.b.setHome(Bridge.HOME, "home");
        f.b.onValue(Vhal.SOC_PCT, 0, 50, 0);
        assertTrue(f.pubs.isEmpty());
    }

    @Test public void switchOff_atHomeNotConnected_connectsOnceToCleanUp() {
        Fake f = started(config(), null);
        f.b.setHome(Bridge.HOME, "home");
        f.b.onFailed("no answer", false);                    // waiting to try again
        f.b.stop();
        assertEquals(2, f.connects);
        f.accept();
        assertEquals("", f.last("homeassistant/sensor/carkit_ex5/soc/config").payload);
        assertEquals(Boolean.TRUE, f.cleaned);
        assertTrue(f.subs.isEmpty());                        // connected only to clean up: no subscriptions
    }

    @Test public void switchOff_brokerUnreachable_givesUpAfter15s() {
        Fake f = started(config(), null);
        f.b.setHome(Bridge.HOME, "home");
        f.b.stop();
        f.pass(Bridge.STOP_GIVE_UP_MS);
        assertEquals(Boolean.FALSE, f.cleaned);
    }

    @Test public void switchOff_awayFromHome_doesNotConnect() {
        Fake f = started(config(), null);
        f.b.setHome(Bridge.NOT_HOME, "away");
        f.b.stop();
        assertEquals(0, f.connects);
        assertEquals(Boolean.FALSE, f.cleaned);
    }

    // ------------------------------------------------------------------ 0.5.0: entities on/off, throttling

    @Test public void entities_voltageAndCurrentOffByDefault_configsEmptied_notPublished() {
        Fake f = connected();
        assertEquals("", f.last("homeassistant/sensor/carkit_ex5/charge_voltage/config").payload);
        assertEquals("", f.last("homeassistant/sensor/carkit_ex5/charge_current/config").payload);
        assertTrue(f.last("homeassistant/sensor/carkit_ex5/charge_voltage/config").retain);
        f.b.onValue(Vhal.CHARGE_VOLTAGE, 0, 230.4, 0);
        f.b.onValue(Vhal.CHARGE_WORK_CURRENT, 0, 16, 0);
        Pub v = f.last(ST + "charge_voltage");
        assertTrue(v == null || v.payload.isEmpty());
        f.b.onValue(Vhal.SOC_PCT, 0, 80, 0);
        assertEquals("80.0", f.last(ST + "soc").payload);
        String[] keys = Bridge.keys();
        assertEquals(36, keys.length);          // + battery_capacity; 0.8.0: + car_kept_awake; 0.8.6: + charging_switch, charge_status, next_full_charge, charge_current_limit; 0.9.0: + cabin_temperature; 0.12.0: + windows, climate, climate_temperature, rapid_cooling, door_lock, close_windows
        assertEquals("Charging voltage", Bridge.name("charge_voltage"));
        assertNull(Bridge.name("nope"));
    }

    @Test public void entities_switchedOffWhileConnected_removed_andOnAgain_published() {
        Fake f = connectedAll();
        f.b.onValue(Vhal.SOC_PCT, 0, 80, 0);
        assertEquals("80.0", f.last(ST + "soc").payload);
        Bridge.Config c = config();
        c.disabled = new java.util.HashSet<>(java.util.Arrays.asList("soc"));
        f.b.setConfig(c);
        assertEquals("", f.last("homeassistant/sensor/carkit_ex5/soc/config").payload);
        assertEquals("", f.last(ST + "soc").payload);
        assertTrue(f.up);                                   // no reconnection for this
        f.b.onValue(Vhal.SOC_PCT, 0, 81, 0);
        assertEquals("", f.last(ST + "soc").payload);       // not published while off
        Bridge.Config d = config();
        d.disabled = new java.util.HashSet<>();
        f.b.setConfig(d);
        assertEquals("81.0", f.last(ST + "soc").payload);
        assertTrue(f.last("homeassistant/sensor/carkit_ex5/soc/config").payload.contains("\"unique_id\""));
    }

    @Test public void throttle_noisyPower_atMostOncePer30s_latestFollows() {
        Fake f = connected();
        f.b.onValue(Vhal.CHARGE_POWER_KW, 0, 7.0, 0);
        for (int i = 0; i < 20; i++) {                      // 20 changes in 20 s
            f.pass(1_000);
            f.b.onValue(Vhal.CHARGE_POWER_KW, 0, i % 2 == 0 ? 7.4 : 6.6, 0);
        }
        assertEquals(1, f.on(ST + "charge_power").size());
        f.pass(Bridge.THROTTLE_MS);
        assertEquals(2, f.on(ST + "charge_power").size());
        assertEquals("6.6", f.last(ST + "charge_power").payload);
        // the battery is not throttled
        f.b.onValue(Vhal.SOC_PCT, 0, 80, 0);
        f.b.onValue(Vhal.SOC_PCT, 0, 81, 0);
        assertEquals(2, f.on(ST + "soc").size());
    }

    // ------------------------------------------------------------------ 0.8.6: charging from Home Assistant

    @Test public void charging_switch_follows_the_cars_charging_and_shares_the_availability() {
        Fake f = connected();
        assertNull(f.last(ST + "charging_switch"));
        f.b.onDerived("plugged", true);
        f.b.onDerived("charging", true);
        assertEquals("ON", f.last(ST + "charging_switch").payload);
        assertTrue(f.last(ST + "charging_switch").retain);
        f.b.onDerived("charging", false);
        assertEquals("OFF", f.last(ST + "charging_switch").payload);
        String j = f.last("homeassistant/switch/carkit_ex5/charging_switch/config").payload;
        assertTrue(j, j.contains("\"name\":\"Charging\""));
        assertTrue(j, j.contains("\"icon\":\"mdi:ev-station\""));
        assertTrue(j, j.contains("\"availability_topic\":\"carkit/ex5/status\""));
        assertTrue(j, j.contains("\"command_topic\":\"carkit/ex5/cmd/charging_switch\""));
        assertTrue(j, j.contains("\"optimistic\":false"));
        assertFalse("a control, not a setting", j.contains("entity_category"));
        f.b.onMessage("carkit/ex5/cmd/charging_switch", "OFF".getBytes(), false);
        f.b.onMessage("carkit/ex5/cmd/charging_switch", "on".getBytes(), false);
        f.b.onMessage("carkit/ex5/cmd/charging_switch", "stop".getBytes(), false);
        assertEquals("[charging_switch=OFF, charging_switch=ON]", f.commands.toString());
        assertEquals(1, f.count("command from Home Assistant: charging_switch = OFF"));
        assertEquals(1, f.count("command from Home Assistant REFUSED: charging_switch"));
    }

    @Test public void charging_switch_goes_unavailable_with_the_rest_at_a_shutdown() {
        Fake f = connected();
        f.b.onDerived("charging", true);
        f.b.onSetting("charge_status", "charging");
        f.b.setHome(Bridge.NOT_HOME, "away");   // the connection ends politely (a shutdown: the last will says the same)
        Pub off = f.last("carkit/ex5/status");
        assertNotNull(off);
        assertEquals("offline", off.payload);
        for (Pub p : f.pubs) if (p.topic.equals(ST + "charge_status")) assertFalse("the retained status is not emptied: " + p, p.payload.isEmpty());
    }

    @Test public void charge_status_is_an_enum_sent_at_once_and_retained() {
        Fake f = connected();
        f.b.onSetting("charge_status", "charging");
        assertEquals("charging", f.last(ST + "charge_status").payload);
        assertTrue(f.last(ST + "charge_status").retain);
        f.now += 1_000;
        f.b.onSetting("charge_status", "paused");
        assertEquals("not throttled: sent at once", "paused", f.last(ST + "charge_status").payload);
        String j = f.last("homeassistant/sensor/carkit_ex5/charge_status/config").payload;
        assertTrue(j, j.contains("\"device_class\":\"enum\""));
        assertTrue(j, j.contains("\"options\":[\"charging\",\"full\",\"stopped\",\"paused\",\"plugged\",\"unplugged\"]"));
        assertTrue(j, j.contains("\"availability_topic\":\"carkit/ex5/status\""));
        assertFalse(Bridge.commandable("charge_status"));
    }

    @Test public void next_full_charge_is_a_date_sensor() {
        Fake f = connected();
        f.b.onSetting("next_full_charge", "2027-01-18");
        assertEquals("2027-01-18", f.last(ST + "next_full_charge").payload);
        assertTrue(f.last(ST + "next_full_charge").retain);
        String j = f.last("homeassistant/sensor/carkit_ex5/next_full_charge/config").payload;
        assertTrue(j, j.contains("\"device_class\":\"date\""));
        assertTrue(j, j.contains("\"name\":\"Next full charge\""));
        assertFalse(Bridge.commandable("next_full_charge"));
    }

    @Test public void charge_current_number_is_off_by_default_shows_127_as_32_and_takes_5_to_32() {
        assertTrue(Bridge.DEFAULT_OFF.contains("charge_current_limit"));
        assertTrue(new Bridge.Config().disabled.contains("charge_current_limit"));
        Bridge.Config c = config();
        c.disabled.remove("charge_current_limit");
        Fake f = started(c, null);
        f.b.setHome(Bridge.HOME, "home");
        f.accept();
        f.b.onValue(Vhal.CHARGE_CURRENT_SET, 0, 127.0, 0);
        assertEquals("127 is the car's \"no limit\": shown as the most", "32", f.last(ST + "charge_current_limit").payload);
        f.b.onValue(Vhal.CHARGE_CURRENT_SET, 0, 10.0, 0);
        assertEquals("10", f.last(ST + "charge_current_limit").payload);
        String j = f.last("homeassistant/number/carkit_ex5/charge_current_limit/config").payload;
        assertTrue(j, j.contains("\"name\":\"Charge current\""));
        assertTrue(j, j.contains("\"unit_of_measurement\":\"A\""));
        assertTrue(j, j.contains("\"min\":5") && j.contains("\"max\":32") && j.contains("\"step\":1"));
        assertTrue(j, j.contains("\"availability_topic\":\"carkit/ex5/status\""));
        f.b.onMessage("carkit/ex5/cmd/charge_current_limit", "16".getBytes(), false);
        f.b.onMessage("carkit/ex5/cmd/charge_current_limit", "4".getBytes(), false);
        f.b.onMessage("carkit/ex5/cmd/charge_current_limit", "33".getBytes(), false);
        f.b.onMessage("carkit/ex5/cmd/charge_current_limit", "6.5".getBytes(), false);
        assertEquals("[charge_current_limit=16]", f.commands.toString());
        assertEquals("32", Bridge.currentText(40));
        assertNull(Bridge.currentText(Double.NaN));
    }

    @Test public void charge_current_number_is_not_published_while_off() {
        Fake f = connected();
        f.b.onValue(Vhal.CHARGE_CURRENT_SET, 0, 16.0, 0);
        for (Pub p : f.on(ST + "charge_current_limit")) assertEquals("only emptied (off by default)", "", p.payload);
        assertEquals("", f.last("homeassistant/number/carkit_ex5/charge_current_limit/config").payload);
    }

    // ------------------------------------------------------------------ 0.12.0: the climate, Rapid Cooling, the lock, the windows

    private static void cmd(Fake f, String key, String payload) { f.b.onMessage("carkit/ex5/cmd/" + key, payload.getBytes(), false); }

    @Test public void climate_lock_and_windows_states() {
        Fake f = connected();
        f.b.onValue(Vhal.CLIMATE_POWER, 5, 1, 0);
        f.b.onValue(Vhal.SET_TEMP, 1, 19.5, 0);
        f.b.onValue(Vhal.RAPID_COOLING, 0, 0, 0);
        f.b.onValue(Vhal.CENTRAL_LOCK, 0, 1, 0);
        for (int a : Vhal.SIDE_WINDOWS) f.b.onValue(Vhal.WINDOW_POS, a, 0, 0);
        f.b.onValue(Vhal.WINDOW_POS, 0x10000, 40, 0);       // the sunroof is no side window
        assertEquals("auto", f.last(ST + "climate").payload);
        assertEquals("19.5", f.last(ST + "climate_temperature").payload);
        assertEquals("OFF", f.last(ST + "rapid_cooling").payload);
        assertEquals("OFF", f.last(ST + "locks").payload);
        assertEquals("OFF", f.last(ST + "windows").payload);
        assertEquals("off by default: emptied, never a state", "", f.last(ST + "door_lock").payload);
        f.b.onValue(Vhal.CLIMATE_POWER, 5, 1, 1);           // the car went off
        f.b.onValue(Vhal.CENTRAL_LOCK, 0, 0, 0);
        f.b.onValue(Vhal.WINDOW_POS, 0x400, 12, 0);
        assertEquals("off", f.last(ST + "climate").payload);
        assertEquals("ON", f.last(ST + "locks").payload);
        assertEquals("ON", f.last(ST + "windows").payload);
    }

    @Test public void climate_commands_are_checked() {
        Fake f = connected();
        cmd(f, "climate", "auto");
        cmd(f, "climate", "off");
        cmd(f, "climate_temperature", "21.5");
        cmd(f, "climate_temperature", "22.0");
        cmd(f, "rapid_cooling", "ON");
        assertEquals("[climate=auto, climate=off, climate_temperature=21.5, climate_temperature=22.0, rapid_cooling=ON]", f.commands.toString());
        for (String bad : new String[] { "heat", "", "AUTO" }) cmd(f, "climate", bad);
        for (String bad : new String[] { "15.5", "28.5", "NaN", "warm", "" }) cmd(f, "climate_temperature", bad);
        assertEquals(5, f.commands.size());
        assertEquals(8, f.status.rejected);
    }

    @Test public void lock_and_windows_only_when_switched_on_and_only_in_P() {
        Fake f = connected();
        f.b.onValue(Vhal.GEAR_SELECTION, 0, 4, 0);
        cmd(f, "door_lock", "UNLOCK");
        cmd(f, "close_windows", "PRESS");
        assertEquals("off by default", "[]", f.commands.toString());
        Bridge.Config c = config();
        c.disabled = new java.util.HashSet<>();
        f.b.setConfig(c);
        cmd(f, "door_lock", "LOCK");
        cmd(f, "door_lock", "UNLOCK");
        cmd(f, "close_windows", "PRESS");
        assertEquals("[door_lock=LOCK, door_lock=UNLOCK, close_windows=PRESS]", f.commands.toString());
        for (String bad : new String[] { "OPEN", "lock", "", "0", "100" }) { cmd(f, "door_lock", bad); cmd(f, "close_windows", bad); }
        f.b.onMessage("carkit/ex5/cmd/door_lock", "UNLOCK".getBytes(), true);        // retained
        f.b.onValue(Vhal.GEAR_SELECTION, 0, 8, 0);
        cmd(f, "door_lock", "UNLOCK");
        cmd(f, "close_windows", "PRESS");
        f.b.onValue(Vhal.GEAR_SELECTION, 0, 8, 1);          // not known
        cmd(f, "door_lock", "UNLOCK");
        assertEquals(3, f.commands.size());
    }

    @Test public void the_new_discovery_configs() {
        Bridge.Config c = config();
        String cl = Bridge.discoveryJson(c, Bridge.BY_KEY.get("climate"));
        assertTrue(cl, cl.contains("\"mode_command_topic\":\"carkit/ex5/cmd/climate\"") && cl.contains("\"modes\":[\"off\",\"auto\"]")
                && cl.contains("\"temperature_command_topic\":\"carkit/ex5/cmd/climate_temperature\"") && cl.contains("\"temp_step\":0.5"));
        assertFalse("a climate has no such keys", cl.contains("\"state_topic\"") || cl.contains("\"command_topic\""));
        String t = Bridge.discoveryJson(c, Bridge.BY_KEY.get("climate_temperature"));
        assertTrue(t, t.contains("\"min\":16,\"max\":28,\"step\":0.5"));
        String l = Bridge.discoveryJson(c, Bridge.BY_KEY.get("door_lock"));
        assertTrue(l, l.contains("\"payload_unlock\":\"UNLOCK\"") && l.contains("\"state_locked\":\"LOCKED\""));
        String b = Bridge.discoveryJson(c, Bridge.BY_KEY.get("close_windows"));
        assertTrue(b, b.contains("\"payload_press\":\"PRESS\""));
        assertFalse(b, b.contains("state_topic") || b.contains("optimistic"));
    }
}
