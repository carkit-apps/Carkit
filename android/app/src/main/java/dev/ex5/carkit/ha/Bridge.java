package dev.ex5.carkit.ha;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import dev.ex5.carkit.door.DoorRules;
import dev.ex5.carkit.vhal.Vhal;

/**
 * The rules of the Home Assistant bridge, with no Android in them (HaService is the Android side, in its own process).
 *
 *   - It connects to the MQTT broker only while the head unit is on the home Wi-Fi (HomeCheck's: the home name, with a
 *     password). Not home, or not known (the Wi-Fi's name hidden, the protection not known): not connected.
 *   - Event-based: a state is published the moment it changes; numbers are rounded (power 0.1 kW, battery 0.1 %,
 *     voltage 1 V, current 0.1 A, temperature 0.5 degrees, range 1 km, energy 0.1 kWh), and published only when the
 *     rounded value changes. The noisy charging numbers (power, voltage, current) at most once per THROTTLE_MS; the
 *     latest value then follows when the time is up. Every state topic is retained, QoS 1.
 *   - Each entity can be switched off (0.5.0; HaSettings "sensor.<key>"; voltage and current are off by default): a
 *     switched-off entity is not published, and its discovery config and retained state are emptied (retained), so
 *     Home Assistant removes it.
 *   - No queue, ever: while not connected nothing is kept to be sent later. At each (re)connection the current state
 *     is published in full (retained), and, if the car drove since the last connection, one trip summary.
 *   - Home Assistant's MQTT discovery: one device, stable unique ids, the availability topic on every entity (a last
 *     will "offline", retained), units, device and state classes. An entity is announced once its first value has
 *     come (properties the car never sends make no entity). Switched off: empty retained configs remove them again.
 *   - Commands only for Carkit's own settings (the ambient and night-mode rules, the Wi-Fi-at-home switches, the charge
 *     limit as a number from 50 to 100), and 0.12.0 for the climate, Rapid Cooling, the lock and closing the windows (the
 *     last two are off by default and taken only in P; windows can't be opened from here), each one checked; anything else
 *     is ignored.
 *   - Reconnection: after a failure it waits 2 s, then twice as long each time up to 5 min, each wait shortened by a
 *     random part of up to a half (jitter), so that many tries do not line up. The count starts again once a
 *     connection has lasted a minute.
 *   - 0.13.0: away from home, and only when that is switched on too, the same values go to a webhook (Away).
 */
public final class Bridge {
    public static final int HOME = 0, NOT_HOME = 1, UNKNOWN = 2;
    public static final long RETRY_BASE_MS = 2_000, RETRY_MAX_MS = 5 * 60_000, STABLE_MS = 60_000, STOP_GIVE_UP_MS = 15_000;
    public static final String T_RETRY = "ha-retry", T_STOP = "ha-stop", T_THROTTLE = "ha-throttle";
    public static final long THROTTLE_MS = 30_000;
    /** The entities switched off unless switched on (HaSettings). */
    public static final Set<String> DEFAULT_OFF = new HashSet<>(java.util.Arrays.asList("charge_voltage", "charge_current", "charge_current_limit", "cabin_temperature", "door_lock", "close_windows"));
    /** The entities published at most once per THROTTLE_MS. */
    public static final Set<String> THROTTLED = new HashSet<>(java.util.Arrays.asList("charge_power", "charge_voltage", "charge_current"));
    public static final String DEVICE_ID = "carkit_ex5";
    public static final String ON = "ON", OFF = "OFF";
    public static final int LIMIT_MIN = 50, LIMIT_MAX = 100;
    /** 0.8.6: the "Charge current" number: the car's own range (CHARGE_FUNC_CHARGING_CURRENT's min 5 and max 32). */
    public static final int CURRENT_MIN = 5, CURRENT_MAX = 32;
    /** 0.12.0: the set temperature that can be asked for (the car's screen goes from 16 to 28, then LO and HI). */
    public static final int TEMP_MIN = 16, TEMP_MAX = 28;
    /** The car's "no limit set" value of the charging current: shown as the maximum. */
    public static final double CURRENT_NO_LIMIT = 127;

    public interface Host {
        long wall();
        /** A random number from 0 to 1 (the jitter). */
        double random();
        /** Connects with the present settings; onConnected or onFailed follows. */
        void connect();
        /** Ends the connection: polite = DISCONNECT (no last will), else just closed. */
        void disconnect(boolean polite);
        boolean publish(String topic, String payload, int qos, boolean retain);
        boolean subscribe(String[] topics);
        /** A checked command from Home Assistant for one of Carkit's settings: key and value. */
        void command(String key, String value);
        void later(String timer, long delayMs);
        void cancel(String timer);
        void log(String line);
        /** Keeps the trip being recorded (one record, overwritten; null = none) across a restart of the head unit. */
        void saveTrip(String record);
        /** After stop(): whether Home Assistant was cleaned up (the discovery configs emptied). */
        void stopped(boolean cleaned, String why);
        void status(Status s);
        // 0.13.0, away from home (Away.Host says what each is)
        long elapsed();
        void post(int id, String json);
        void cancelPost();
        void watchNetwork(boolean on);
    }

    public static final class Config {
        public boolean enabled;
        public String host = "";
        public int port = 1883;
        public String prefix = "carkit/ex5", discovery = "homeassistant";
        /** The device's name in Home Assistant (0.5.1; HaSettings.deviceName, by default the car's own model name). */
        public String deviceName = "Geely EX5";
        public String version = "";
        /** Everything the connection depends on (host, port, TLS, CA, user, password); a change means a new connection. */
        public String connectionKey = "";
        /** The keys of the entities switched off. */
        public Set<String> disabled = new HashSet<>(DEFAULT_OFF);
        /** 0.13.0: "Also away from home" is on. */
        public boolean away;
        /** Stands for the webhook's address (a digest: the address itself stays out of here); "" = none that can be used. */
        public String awayKey = "";

        public boolean configured() {
            return host != null && !host.trim().isEmpty() && port > 0 && port < 65536 && Mqtt.validTopicPrefix(prefix) && Mqtt.validTopicPrefix(discovery);
        }
    }

    public static final class Status {
        public String state = "off", home = "", lastError = "", lastConnectedAt = "";
        public boolean connected;
        public int published, commands, rejected, attempts;
        public long connectedSince, retryAt;
        public boolean tripPending;
        /** 0.13.0: "off", "no-address", "home", "home-unknown", or as Away.state(). */
        public String away = "off", awayError = "";
        public long awaySentAt, awayRetryAt;
        public int awayCount;
    }

    /** One entity in Home Assistant. */
    static final class E {
        final String key, component, name;
        String deviceClass, unit, stateClass, icon, category;
        double step;
        String[] options;
        int min, max;
        /** A number in steps of 0.5. */
        boolean half;

        E(String key, String component, String name) { this.key = key; this.component = component; this.name = name; }
        E cls(String c) { deviceClass = c; return this; }
        E unit(String u) { unit = u; return this; }
        E measure(double s) { stateClass = "measurement"; step = s; return this; }
        E icon(String i) { icon = i; return this; }
        E cat(String c) { category = c; return this; }
        boolean commandable() { return "switch".equals(component) || "number".equals(component) || "climate".equals(component) || "lock".equals(component) || "button".equals(component); }
    }

    static final List<E> ENTITIES = new ArrayList<>();
    static final Map<String, E> BY_KEY = new LinkedHashMap<>();
    private static void add(E e) { ENTITIES.add(e); BY_KEY.put(e.key, e); }
    static {
        add(new E("soc", "sensor", "Battery").cls("battery").unit("%").measure(0.1));
        add(new E("battery_energy", "sensor", "Battery energy").cls("energy_storage").unit("kWh").measure(0.1));
        // 0.7.2: the daily battery health record's last capacity (kWh, two decimals), sent by the main
        // process with Carkit's settings (ChargeSettings.healthLast); no state until the first entry. Home Assistant's
        // long-term statistics then show the battery's capacity over the years.
        add(new E("battery_capacity", "sensor", "Battery capacity").cls("energy_storage").unit("kWh").measure(0.01).icon("mdi:battery-heart-variant"));
        add(new E("range", "sensor", "Range").cls("distance").unit("km").measure(1));
        add(new E("charge_power", "sensor", "Charging power").cls("power").unit("kW").measure(0.1));
        add(new E("charge_voltage", "sensor", "Charging voltage").cls("voltage").unit("V").measure(1));
        add(new E("charge_current", "sensor", "Charging current").cls("current").unit("A").measure(0.1));
        add(new E("outside_temperature", "sensor", "Outside temperature").cls("temperature").unit("°C").measure(0.5));
        // 0.9.0: the cabin's temperature, off by default (it reads low while the climate blows cold air)
        add(new E("cabin_temperature", "sensor", "Cabin temperature").cls("temperature").unit("°C").measure(0.5));
        E gear = new E("gear", "sensor", "Gear").cls("enum").icon("mdi:car-shift-pattern");
        gear.options = new String[] { "P", "R", "N", "D" };
        add(gear);
        add(new E("plugged", "binary_sensor", "Charging cable").cls("plug"));
        add(new E("charging", "binary_sensor", "Charging").cls("battery_charging"));
        add(new E("doors", "binary_sensor", "Doors").cls("door"));
        add(new E("locks", "binary_sensor", "Locks").cls("lock"));
        add(new E("headlights", "binary_sensor", "Headlights").cls("light"));
        add(new E("ambient_light", "binary_sensor", "Ambient light").cls("light"));
        add(new E("night_mode", "binary_sensor", "Night mode").icon("mdi:weather-night"));
        // 0.8.0: whether Carkit holds the car awake at home now (0.8.5: asks for usage mode 2), from the main process
        add(new E("car_kept_awake", "binary_sensor", "Car kept awake").icon("mdi:sleep-off"));
        add(new E("charge_send_stop", "binary_sensor", "Charge limit test mode").icon("mdi:test-tube").cat("diagnostic"));
        // 0.8.6: charging from Home Assistant. The switch's state is the car's charge state 2 (as "charging"); OFF is
        // Carkit's manual stop (by "Home Assistant"), ON its resume (only after a stop by hand, below the limit).
        add(new E("charging_switch", "switch", "Charging").icon("mdi:ev-station"));
        // 0.8.6: why it is not charging (ChargeStatus, worked out in the main process and sent as a setting)
        E cs = new E("charge_status", "sensor", "Charge status").cls("enum").icon("mdi:ev-plug-type2");
        cs.options = ChargeStatus.VALUES;
        add(cs);
        // 0.8.6: the day of the next "Charge to 100 %" (ChargeStatus.nextFull; "None" when none is planned)
        add(new E("next_full_charge", "sensor", "Next full charge").cls("date").icon("mdi:battery-charging-100"));
        // 0.8.6: the car's charging current setting (CHARGE_FUNC_CHARGING_CURRENT), off by default; works
        // on the car (5, 6, 7 and 32 A followed within 10 s)
        E cur = new E("charge_current_limit", "number", "Charge current").unit("A").icon("mdi:current-ac").cat("config");
        cur.min = CURRENT_MIN;
        cur.max = CURRENT_MAX;
        add(cur);
        // 0.12.0: the car itself. "climate" is Home Assistant's own climate card (off, auto), with the two temperatures below.
        add(new E("climate", "climate", "Climate"));
        E set = new E("climate_temperature", "number", "Climate temperature").cls("temperature").unit("°C");
        set.min = TEMP_MIN;
        set.max = TEMP_MAX;
        set.half = true;
        add(set);
        add(new E("rapid_cooling", "switch", "Rapid Cooling").icon("mdi:snowflake"));
        add(new E("windows", "binary_sensor", "Windows").cls("window"));
        add(new E("door_lock", "lock", "Door lock"));
        add(new E("close_windows", "button", "Close the windows").icon("mdi:car-door"));
        add(new E("ambient_window", "switch", "Ambient light by the sun").icon("mdi:weather-sunset").cat("config"));
        add(new E("ambient_headlamps", "switch", "Ambient light with the headlights").icon("mdi:car-light-high").cat("config"));
        add(new E("night_rule", "switch", "Night mode by the sun").icon("mdi:theme-light-dark").cat("config"));
        add(new E("wifi_home_charging", "switch", "Keep Wi-Fi on at home").icon("mdi:wifi").cat("config"));
        add(new E("wifi_home_always", "switch", "Keep Wi-Fi on when unplugged").icon("mdi:wifi-lock").cat("config"));
        E limit = new E("charge_limit", "number", "Charge limit").unit("%").icon("mdi:battery-charging-80").cat("config");
        limit.min = LIMIT_MIN;
        limit.max = LIMIT_MAX;
        add(limit);
        add(new E("trip", "event", "Trip").icon("mdi:map-marker-path"));
    }

    /** Every entity's key, in the order Home Assistant gets them (for the card's switches). */
    public static String[] keys() {
        String[] k = new String[ENTITIES.size()];
        for (int i = 0; i < k.length; i++) k[i] = ENTITIES.get(i).key;
        return k;
    }

    /** The entity's name in Home Assistant, or null for an unknown key. */
    public static String name(String key) { E e = BY_KEY.get(key); return e == null ? null : e.name; }

    /** The keys Home Assistant may send commands for. */
    public static boolean commandable(String key) { E e = BY_KEY.get(key); return e != null && e.commandable(); }
    /** The keys of Carkit's own settings that the main process sends (the switches, the limit, "really send the stop"). */
    public static final String[] SETTINGS = { "ambient_window", "ambient_headlamps", "night_rule", "wifi_home_charging", "wifi_home_always", "charge_limit", "charge_send_stop", "car_kept_awake" };

    private static final int C_IDLE = 0, C_CONNECTING = 1, C_CONNECTED = 2, C_WAITING = 3, C_STOPPED = 4;

    private final Host host;
    private Config config = new Config();
    private int home = UNKNOWN;
    private String homeText = "not looked yet";
    private boolean looked;
    private int conn = C_IDLE;
    private int attempts;
    private long connectedAt, retryAt;
    private boolean stopping, cleanOnConnect;
    private String lastError = "";
    private int published, commands, rejected;
    private String lastConnectedText = "";

    /** The vehicle's values as the main process sends them: (prop << 32 | area) to value; values with a status other than 0 are left out. */
    private final Map<Long, Double> raw = new HashMap<>();
    private final Map<String, Boolean> derived = new HashMap<>();
    /** 0.6.2: DOOR_POS has read above 0 at least once (the EX5 never fills it): only then does it count for "doors". */
    private boolean doorPosInUse;
    private final Map<String, String> settings = new HashMap<>();
    /** What was published on this connection (cleared at each new one: the next publishes the full state). */
    private final Map<String, String> sent = new HashMap<>();
    private final Map<String, Long> sentAt = new HashMap<>();
    private boolean throttleWaiting;
    private final Set<String> announced = new HashSet<>();
    private final Set<String> ignoredTopics = new HashSet<>();

    // the trip
    private String gear;           // P, R, N, D or null
    private Trip trip;

    private final Away away;

    public Bridge(Host host) {
        this.host = host;
        this.away = new Away(new Away.Host() {
            @Override public long wall() { return host.wall(); }
            @Override public long elapsed() { return host.elapsed(); }
            @Override public double random() { return host.random(); }
            @Override public void post(int id, String json) { host.post(id, json); }
            @Override public void cancelPost() { host.cancelPost(); }
            @Override public void watchNetwork(boolean on) { host.watchNetwork(on); }
            @Override public void later(String timer, long delayMs) { host.later(timer, delayMs); }
            @Override public void cancel(String timer) { host.cancel(timer); }
            @Override public void log(String line) { host.log(line); }
            @Override public Map<String, String> values() { return Bridge.this.values(); }
            @Override public void changed() { report(); }
        });
    }

    // ------------------------------------------------------------------ inputs

    public void start(Config c, String tripRecord) {
        config = c;
        trip = Trip.parse(tripRecord);
        if (trip != null) {
            trip.sawOffline = true;     // the bridge was not running throughout: the car may have driven unseen
            host.log("a trip recorded before this start is kept: " + trip.describe());
        }
        host.log("started: broker " + (config.configured() ? config.host + ":" + config.port : "not set") + ", topics \"" + config.prefix
                + "/...\", discovery \"" + config.discovery + "/...\"; connects only on the home Wi-Fi");
        evaluate("the bridge started");
        report();
    }

    public void setConfig(Config c) {
        Config was = config;
        config = c;
        if (!was.awayKey.equals(c.awayKey)) away.addressChanged();
        lookAway();
        boolean topics = !was.prefix.equals(c.prefix) || !was.discovery.equals(c.discovery);
        boolean endpoint = !was.connectionKey.equals(c.connectionKey) || !was.host.equals(c.host) || was.port != c.port;
        if (!topics && !endpoint && was.enabled == c.enabled) {
            if (!was.disabled.equals(c.disabled)) entitiesChanged(was.disabled);
            if (!java.util.Objects.equals(was.deviceName, c.deviceName)) {
                host.log("the device name is now \"" + c.deviceName + "\"" + (conn == C_CONNECTED ? ": the discovery configs are published again" : ""));
                announced.clear();
                if (conn == C_CONNECTED) publishAll();
            }
            report();
            return;
        }
        host.log("settings: broker " + (c.configured() ? c.host + ":" + c.port : "not set") + ", topics \"" + c.prefix + "/...\", discovery \"" + c.discovery + "/...\"");
        if (conn == C_CONNECTED && topics) {
            // Home Assistant would keep the entities of the old topics: they are removed first, then announced anew.
            host.log("the topics changed: the old discovery configs and retained states are removed before reconnecting");
            cleanup(was);
            host.disconnect(true);          // no "offline" on the old topic: nothing retained is left there
            host.log("disconnected (the topics changed)");
            markOffline();
            conn = C_IDLE;
        }
        if (conn == C_CONNECTED || conn == C_CONNECTING) {
            Config now = config;
            config = was;                   // "offline" goes to the availability topic of the connection that ends
            disconnectNow(true, "the settings changed");
            config = now;
        }
        cancelRetry();
        attempts = 0;
        if (conn != C_STOPPED) conn = C_IDLE;
        evaluate("the settings changed");
        report();
    }

    /** The home check, made by the Android side whenever the network changes. */
    public void setHome(int state, String text) {
        int was = home;
        home = state;
        homeText = text == null ? "" : text;
        if (was != state || !looked) {
            looked = true;
            host.log((state == HOME ? "on the home Wi-Fi" : state == UNKNOWN ? "whether this is the home Wi-Fi cannot be told: not connecting" : "not on the home Wi-Fi")
                    + " (" + homeText + ")");
            if (state == HOME && conn == C_WAITING) {        // back home: no need to wait out an old back-off
                cancelRetry();
                conn = C_IDLE;
            }
            evaluate(state == HOME ? "on the home Wi-Fi" : "not on the home Wi-Fi");
        }
        report();
    }

    /** A value from the car (status 0 = available; anything else is taken as "not known"). */
    public void onValue(int prop, int area, double value, int status) {
        long k = ((long) prop << 32) | (area & 0xFFFFFFFFL);
        if (status != 0 && (prop == Vhal.CLIMATE_POWER || prop == Vhal.RAPID_COOLING)) raw.put(k, 0.0);     // 0.12.0: not available = the car is off, and so are they
        else if (status != 0 || Double.isNaN(value)) raw.remove(k);
        else raw.put(k, value);
        if (prop == Vhal.DOOR_POS && status == 0 && value > 0) doorPosInUse = true;
        if (prop == Vhal.CURRENT_GEAR || prop == Vhal.GEAR_SELECTION) gearChanged();
        if (prop == Vhal.SPEED && trip != null && trip.active && status == 0) trip.maxSpeed = Math.max(trip.maxSpeed, value);
        refresh();
        if (prop != Vhal.SPEED && prop != Vhal.ODOMETER) lookAway();      // (these two are in no entity, and come all the time)
    }

    /** "plugged" and "charging", as the charge limit decides them in the main process. */
    public void onDerived(String key, boolean value) {
        derived.put(key, value);
        refresh();
        lookAway();
    }

    /** One of Carkit's own settings, as it is now (sent by the main process when it changes). */
    public void onSetting(String key, String value) {
        if (value == null) settings.remove(key); else settings.put(key, value);
        refresh();
        lookAway();
    }

    /** The connection to the car's vehicle service was lost: its values are no longer known. */
    public void onForgetVehicle() {
        raw.clear();
        derived.clear();
    }

    // ------------------------------------------------------------------ away from home (0.13.0)

    /** The network the car's apps use came or went (told only while Host.watchNetwork is on). */
    public void onNetwork(boolean up) { away.onNetwork(up); }

    /** How the message with this id went: null = it arrived. */
    public void onPosted(int id, String error) { away.onResult(id, error); }

    private void lookAway() {
        away.look(config.enabled && config.away && !config.awayKey.isEmpty() && home == NOT_HOME && !stopping
                && conn != C_CONNECTED && conn != C_STOPPED, config.prefix);
    }

    /** What would be on the MQTT server now: every entity that is switched on, has a state and is known. */
    private Map<String, String> values() {
        Map<String, String> v = new LinkedHashMap<>();
        for (E e : ENTITIES) {
            if (stateless(e) || config.disabled.contains(e.key)) continue;
            String s = value(e);
            if (s != null) v.put(e.key, s);
        }
        return v;
    }

    private String awayState() {
        if (!config.enabled || !config.away) return "off";
        if (config.awayKey.isEmpty()) return "no-address";
        if (home == HOME || conn == C_CONNECTED) return "home";
        return home == UNKNOWN ? "home-unknown" : away.state();
    }

    public void onTimer(String timer) {
        if (away.onTimer(timer)) return;
        if (T_RETRY.equals(timer)) {
            if (conn != C_WAITING) return;
            conn = C_IDLE;
            evaluate("the wait before trying again is over");
        } else if (T_THROTTLE.equals(timer)) {
            throttleWaiting = false;
            refresh();
        } else if (T_STOP.equals(timer)) {
            if (!stopping || conn == C_STOPPED) return;
            host.log("could not reach the broker to remove Carkit's entities from Home Assistant within " + (STOP_GIVE_UP_MS / 1000) + " s");
            finishStop(false, "the broker could not be reached");
        }
        report();
    }

    // ------------------------------------------------------------------ the connection

    private boolean wanted() { return config.enabled && config.configured() && home == HOME && !stopping; }

    private void evaluate(String why) {
        connection(why);
        lookAway();
    }

    private void connection(String why) {
        if (conn == C_STOPPED) return;
        if (wanted()) {
            if (conn == C_IDLE) {
                conn = C_CONNECTING;
                host.log("connecting to " + config.host + ":" + config.port + " (" + why + ")" + (attempts > 0 ? ", try " + (attempts + 1) : ""));
                host.connect();
            }
            return;
        }
        if (stopping) return;
        if (conn == C_CONNECTED || conn == C_CONNECTING) disconnectNow(true, why);
        cancelRetry();
        conn = C_IDLE;
    }

    private void disconnectNow(boolean polite, String why) {
        boolean was = conn == C_CONNECTED;
        if (was && polite) host.publish(availabilityTopic(config), "offline", 1, true);
        host.disconnect(polite);
        if (was) {
            host.log("disconnected (" + why + ")");
            markOffline();
        }
        conn = C_IDLE;
    }

    public void onConnected() {
        if (conn != C_CONNECTING) return;
        conn = C_CONNECTED;
        connectedAt = host.wall();
        lastConnectedText = clock(connectedAt);
        lastError = "";
        away.mqttConnected();
        lookAway();
        if (stopping) {                // connected only to clean up
            cleanup(config);
            host.disconnect(true);
            finishStop(true, "");
            return;
        }
        host.log("connected to " + config.host + ":" + config.port + ": publishing the full state (retained)");
        host.subscribe(new String[] { config.prefix + "/cmd/+", config.discovery + "/status" });
        host.publish(availabilityTopic(config), "online", 1, true);
        sent.clear();
        announced.clear();
        publishAll();
        tryTrip();
        report();
    }

    public void onFailed(String why, boolean refused) {
        if (conn != C_CONNECTING) return;
        lastError = why;
        if (stopping) {
            host.log("could not connect to remove Carkit's entities from Home Assistant: " + why);
            finishStop(false, why);
            return;
        }
        attempts++;
        scheduleRetry("could not connect: " + why + (refused ? " (check the user name, password and the broker's access list)" : ""));
        report();
    }

    public void onLost(String why) {
        if (conn != C_CONNECTED) return;
        lastError = why;
        long lasted = host.wall() - connectedAt;
        markOffline();
        if (lasted >= STABLE_MS) attempts = 0;
        attempts++;
        if (stopping) { finishStop(false, why); return; }
        scheduleRetry("the connection was lost after " + (lasted / 1000) + " s: " + why);
        report();
    }

    private void markOffline() {
        away.mqttEnded();
        sent.clear();
        announced.clear();
        if (trip != null && !trip.sawOffline) {
            trip.sawOffline = true;
            host.saveTrip(trip.record());
        }
    }

    private void scheduleRetry(String what) {
        long d = retryDelay(attempts, host.random());
        conn = C_WAITING;
        retryAt = host.wall() + d;
        host.log(what + "; trying again in " + (d >= 10_000 ? (d / 1000) + " s" : String.format(Locale.US, "%.1f s", d / 1000.0)) + " (try " + attempts + ")");
        host.later(T_RETRY, d);
    }

    /** The wait before try n+1: 2 s doubled per try up to 5 min, minus a random part of up to a half. */
    public static long retryDelay(int attempts, double random) {
        long d = RETRY_BASE_MS;
        for (int i = 1; i < attempts && d < RETRY_MAX_MS; i++) d *= 2;
        d = Math.min(d, RETRY_MAX_MS);
        return (long) (d * (1.0 - 0.5 * Math.max(0, Math.min(1, random))));
    }

    private void cancelRetry() {
        host.cancel(T_RETRY);
        retryAt = 0;
    }

    // ------------------------------------------------------------------ switching it off

    /**
     * The bridge is switched off in Carkit: Home Assistant is cleaned up (empty retained discovery configs, the
     * retained states and the availability emptied) if the broker can be reached now, then it disconnects politely.
     */
    public void stop() {
        if (stopping || conn == C_STOPPED) return;
        stopping = true;
        lookAway();
        cancelRetry();
        if (conn == C_CONNECTED) {
            cleanup(config);
            host.disconnect(true);
            host.log("disconnected (switched off)");
            finishStop(true, "");
            return;
        }
        if (conn == C_CONNECTING) {
            host.later(T_STOP, STOP_GIVE_UP_MS);       // onConnected cleans up, or onFailed gives up
            return;
        }
        if (config.configured() && home == HOME) {
            conn = C_CONNECTING;
            host.log("connecting once to remove Carkit's entities from Home Assistant");
            host.connect();
            host.later(T_STOP, STOP_GIVE_UP_MS);
            return;
        }
        finishStop(false, home == HOME ? "no broker set" : "not on the home Wi-Fi");
    }

    private void finishStop(boolean cleaned, String why) {
        host.cancel(T_STOP);
        if (conn == C_CONNECTING || conn == C_CONNECTED) host.disconnect(cleaned);
        conn = C_STOPPED;
        trip = null;
        host.saveTrip(null);
        host.log(cleaned ? "switched off: Carkit's entities were removed from Home Assistant (empty retained configs)"
                : "switched off, but Home Assistant was NOT cleaned up (" + why + "): its Carkit entities stay there, unavailable, until the bridge is switched on and off again at home");
        host.stopped(cleaned, why);
        report();
    }

    /** Empty retained messages on every topic Carkit has retained something on: Home Assistant removes the entities. */
    private void cleanup(Config c) {
        int n = 0;
        for (E e : ENTITIES) {
            if (host.publish(configTopic(c, e), "", 1, true)) n++;
            if (!stateless(e)) host.publish(stateTopic(c, e.key), "", 1, true);
        }
        host.publish(availabilityTopic(c), "", 1, true);
        published += n;
        host.log("removed from Home Assistant: " + n + " discovery configs emptied, the retained states and the availability too");
    }

    // ------------------------------------------------------------------ states

    private void publishAll() {
        int removed = 0;
        for (E e : ENTITIES) {
            if (config.disabled.contains(e.key)) { if (remove(e)) removed++; continue; }
            if (stateless(e)) { announce(e); continue; }
            String v = value(e);
            if (v != null) publishState(e, v);
        }
        if (removed > 0) host.log(removed + " entities switched off in Carkit: their discovery configs emptied");
    }

    /** Empties a switched-off entity's discovery config and retained state (Home Assistant removes it). */
    private boolean remove(E e) {
        boolean ok = host.publish(configTopic(config, e), "", 1, true);
        if (!stateless(e)) host.publish(stateTopic(config, e.key), "", 1, true);
        announced.remove(e.key);
        sent.remove(e.key);
        sentAt.remove(e.key);
        if (ok) published++;
        return ok;
    }

    /** Entities were switched on or off in Carkit while the connection stays. */
    private void entitiesChanged(Set<String> was) {
        List<String> off = new ArrayList<>(), on = new ArrayList<>();
        for (E e : ENTITIES) {
            boolean nowOff = config.disabled.contains(e.key), wasOff = was.contains(e.key);
            if (nowOff && !wasOff) off.add(e.key);
            if (!nowOff && wasOff) on.add(e.key);
        }
        host.log("entities" + (off.isEmpty() ? "" : " switched off: " + off) + (on.isEmpty() ? "" : " switched on: " + on));
        if (conn != C_CONNECTED) return;          // the next connection publishes it all
        for (String k : off) remove(BY_KEY.get(k));
        for (String k : on) {
            E e = BY_KEY.get(k);
            if (stateless(e)) { announce(e); continue; }
            String v = value(e);
            if (v != null) publishState(e, v);
        }
        report();
    }

    private void refresh() {
        if (conn != C_CONNECTED) return;          // nothing is kept for later: the full state goes out at the next connection
        long now = host.wall(), wait = Long.MAX_VALUE;
        for (E e : ENTITIES) {
            if (stateless(e) || config.disabled.contains(e.key)) continue;
            String v = value(e);
            if (v == null || v.equals(sent.get(e.key))) continue;
            Long at = sentAt.get(e.key);
            if (THROTTLED.contains(e.key) && !notCharging() && at != null && now - at < THROTTLE_MS) { wait = Math.min(wait, THROTTLE_MS - (now - at)); continue; }
            publishState(e, v);
        }
        if (wait != Long.MAX_VALUE && !throttleWaiting) {
            throttleWaiting = true;
            host.later(T_THROTTLE, Math.max(1_000, wait));
        }
    }

    private void publishState(E e, String v) {
        announce(e);
        if (host.publish(stateTopic(config, e.key), v, 1, true)) {
            sent.put(e.key, v);
            sentAt.put(e.key, host.wall());
            published++;
        }
    }

    /** Nothing of it is a state: announced at once. */
    private static boolean stateless(E e) { return "event".equals(e.component) || "button".equals(e.component); }

    private void announce(E e) {
        if (announced.contains(e.key)) return;
        if (host.publish(configTopic(config, e), discoveryJson(config, e), 1, true)) {
            announced.add(e.key);
            published++;
        }
    }

    /** The entity's state as Home Assistant gets it, or null while not known. */
    String value(E e) {
        switch (e.key) {
            case "soc": return round(one(Vhal.SOC_PCT), 0.1);
            case "battery_energy": { double wh = one(Vhal.BATTERY_WH); return round(wh / 1000.0, 0.1); }
            case "range": return round(one(Vhal.RANGE_KM), 1);
            // 0.8.7: 0 as soon as it is not charging. The car sends no zeros at a stop: its last values simply stay (1.5 kW
            // was still shown hours after one), and with heating on its "charging power" is the car's own draw.
            case "charge_power": return round(notCharging() ? 0 : one(Vhal.CHARGE_POWER_KW), 0.1);
            case "charge_voltage": return round(notCharging() ? 0 : one(Vhal.CHARGE_VOLTAGE), 1);
            case "charge_current": return round(notCharging() ? 0 : one(Vhal.CHARGE_WORK_CURRENT), 0.1);
            case "outside_temperature": return round(one(Vhal.OUTSIDE_TEMP), 0.5);
            case "cabin_temperature": return round(one(Vhal.CABIN_TEMP), 0.5);
            case "gear": return gearNow();
            case "plugged": case "charging": { Boolean b = derived.get(e.key); return b == null ? null : b ? ON : OFF; }
            case "charging_switch": { Boolean b = derived.get("charging"); return b == null ? null : b ? ON : OFF; }
            case "charge_current_limit": return currentText(one(Vhal.CHARGE_CURRENT_SET));
            case "doors": return doorsNow();
            // 0.12.0: the lock computer's own state (up to 0.11.7 DOOR_LOCK, which this car leaves at "locked")
            case "locks": { double l = one(Vhal.CENTRAL_LOCK); return Double.isNaN(l) ? null : l == 0 ? ON : OFF; }
            case "door_lock": { double l = one(Vhal.CENTRAL_LOCK); return Double.isNaN(l) ? null : l == 0 ? "UNLOCKED" : "LOCKED"; }
            case "windows": {
                boolean seen = false, open = false;
                for (int a : Vhal.SIDE_WINDOWS) { int w = rawInt(Vhal.WINDOW_POS, a); seen |= w >= 0; open |= w > 0; }
                return seen ? open ? ON : OFF : null;
            }
            case "climate": { double p = at(Vhal.CLIMATE_POWER, Vhal.CLIMATE_AREA); return Double.isNaN(p) ? null : p == 0 ? "off" : "auto"; }
            case "climate_temperature": return round(at(Vhal.SET_TEMP, Vhal.SET_TEMP_AREA), 0.5);
            case "rapid_cooling": { double r = one(Vhal.RAPID_COOLING); return Double.isNaN(r) ? null : r == 0 ? OFF : ON; }
            case "headlights": { double h = one(Vhal.HEADLIGHTS); return Double.isNaN(h) ? null : h == 1 ? ON : OFF; }
            case "ambient_light": { double a = one(Vhal.AMBIENT_LAMP); return Double.isNaN(a) ? null : a != 0 ? ON : OFF; }
            case "night_mode": { double n = one(Vhal.NIGHT_MODE); return Double.isNaN(n) ? null : n != 0 ? ON : OFF; }
            default: return settings.get(e.key);
        }
    }

    /** The charging current setting as Home Assistant shows it: whole amperes, 127 ("no limit") and anything above 32 as 32. */
    static String currentText(double a) {
        if (Double.isNaN(a) || a <= 0) return null;
        if (a >= CURRENT_NO_LIMIT || a > CURRENT_MAX) return String.valueOf(CURRENT_MAX);
        return round(a, 1);
    }

    /** The charge limit says it is not charging (false while that is not known). */
    private boolean notCharging() { return Boolean.FALSE.equals(derived.get("charging")); }

    private double one(int prop) { return at(prop, 0); }

    private double at(int prop, int area) {
        Double v = raw.get((long) prop << 32 | area);
        return v == null ? Double.NaN : v;
    }

    /**
     * 0.6.2, doors: ON when any of the driver's, the front passenger's, the rear doors or the boot is open, by the same
     * combined state as the door rule (DoorRules.doorState): the EX5's door vector CAR_STATE (handed over one value per
     * door, its index as the area), the boot's TRUNK_STATUS, and DOOR_POS only once it has read above 0. Not known
     * (no value yet, all unknown): no state.
     */
    private String doorsNow() {
        boolean known = false, any = false;
        for (int i = 0; i < DoorRules.DOORS.length; i++) {
            int s = DoorRules.doorState(rawInt(Vhal.CAR_STATE, DoorRules.CAR_STATE_INDEX[i]),
                    doorPosInUse ? rawInt(Vhal.DOOR_POS, DoorRules.DOOR_POS_AREA[i]) : -1,
                    i == DoorRules.BOOT ? rawInt(Vhal.TRUNK_STATUS, 0) : -1);
            if (s != DoorRules.UNKNOWN) known = true;
            if (s == DoorRules.OPEN) any = true;
        }
        return known ? (any ? ON : OFF) : null;
    }

    private int rawInt(int prop, int area) {
        Double v = raw.get(((long) prop << 32) | (area & 0xFFFFFFFFL));
        return v == null ? -1 : (int) (double) v;
    }

    /** The gear: CURRENT_GEAR, else GEAR_SELECTION; Android's VehicleGear numbers. */
    private String gearNow() {
        double g = one(Vhal.CURRENT_GEAR);
        if (Double.isNaN(g)) g = one(Vhal.GEAR_SELECTION);
        return gearText(g);
    }

    static String gearText(double g) {
        if (Double.isNaN(g)) return null;
        int v = (int) g;
        if (v == 4) return "P";
        if (v == 2) return "R";
        if (v == 1) return "N";
        if (v == 8 || v >= 16) return "D";
        return null;
    }

    /** v rounded to step (0.1, 0.5, 1), as text with the decimals the step has; null when not a number. */
    public static String round(double v, double step) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return null;
        double r = Math.round(v / step) * step;
        String s = String.format(Locale.US, step >= 1 ? "%.0f" : "%.1f", r);
        if (s.startsWith("-") && Double.parseDouble(s) == 0) s = s.substring(1);
        return s;
    }

    // ------------------------------------------------------------------ commands

    public void onMessage(String topic, byte[] payload, boolean retained) {
        String text = payload == null ? "" : new String(payload, java.nio.charset.StandardCharsets.UTF_8).trim();
        if (topic.equals(config.discovery + "/status")) {
            // Home Assistant has (re)started: it announces "online" and expects the configs and states again.
            if (!retained && "online".equals(text) && conn == C_CONNECTED) {
                host.log("Home Assistant came online: announcing the entities and the full state again");
                sent.clear();
                announced.clear();
                publishAll();
            }
            return;
        }
        String cmd = config.prefix + "/cmd/";
        if (!topic.startsWith(cmd)) { ignored(topic, "not a Carkit topic"); return; }
        String key = topic.substring(cmd.length());
        if (retained) { reject(key, text, "a retained command (a stale one kept by the broker) is never taken"); return; }
        E e = BY_KEY.get(key);
        if (e == null || !e.commandable()) { ignored(topic, "no such command"); return; }
        if (payload != null && payload.length > 16) { reject(key, "(" + payload.length + " bytes)", "too long"); return; }
        String value;
        if ("switch".equals(e.component)) {
            if (ON.equalsIgnoreCase(text)) value = ON;
            else if (OFF.equalsIgnoreCase(text)) value = OFF;
            else { reject(key, text, "a switch takes ON or OFF"); return; }
        } else if ("climate".equals(e.component)) {
            if (!text.equals("off") && !text.equals("auto")) { reject(key, text, "the climate takes off or auto"); return; }
            value = text;
        } else if ("lock".equals(e.component) || "button".equals(e.component)) {
            // off unless the user has switched it on in Carkit, whatever is sent; and never in a car that may be moving
            if (config.disabled.contains(key)) { reject(key, text, "switched off in Carkit"); return; }
            if (!"P".equals(gearNow())) { reject(key, text, "the car is not in P"); return; }
            if ("button".equals(e.component) ? !text.equals("PRESS") : !text.equals("LOCK") && !text.equals("UNLOCK")) { reject(key, text, "not a command it knows"); return; }
            value = text;
        } else if (e.half) {
            double d;
            try { d = Double.parseDouble(text); } catch (NumberFormatException x) { d = Double.NaN; }
            if (!(d >= e.min && d <= e.max)) { reject(key, text, "a number from " + e.min + " to " + e.max + " is needed"); return; }
            value = round(d, 0.5);
        } else {
            int n;
            try {
                double d = Double.parseDouble(text);
                if (Double.isNaN(d) || d != Math.rint(d)) { reject(key, text, "a whole number is needed"); return; }
                n = (int) d;
            } catch (NumberFormatException x) {
                reject(key, text, "not a number");
                return;
            }
            if (n < e.min || n > e.max) { reject(key, text, "outside " + e.min + " to " + e.max); return; }
            value = String.valueOf(n);
        }
        commands++;
        host.log("command from Home Assistant: " + key + " = " + value);
        host.command(key, value);
        report();
    }

    private void reject(String key, String text, String why) {
        rejected++;
        host.log("command from Home Assistant REFUSED: " + key + " = \"" + shortText(text) + "\": " + why);
        report();
    }

    private void ignored(String topic, String why) {
        if (ignoredTopics.size() < 20 && ignoredTopics.add(topic)) host.log("message on " + topic + " ignored (" + why + ")");
    }

    private static String shortText(String t) { return t.length() > 24 ? t.substring(0, 24) + "..." : t; }

    // ------------------------------------------------------------------ the trip

    private void gearChanged() {
        String g = gearNow();
        if (g == null || g.equals(gear)) return;
        String was = gear;
        gear = g;
        boolean moving = !"P".equals(g);
        long now = host.wall();
        if (moving) {
            if (trip == null) {
                trip = new Trip();
                trip.startAt = now;
                trip.startSoc = one(Vhal.SOC_PCT);
                trip.startOdo = one(Vhal.ODOMETER);
                trip.startWh = one(Vhal.BATTERY_WH);
                trip.sawOffline = conn != C_CONNECTED;
                trip.legs = 1;
                trip.active = true;
                host.log("trip: the car left P (" + g + "): recording a trip summary for the next connection");
                host.saveTrip(trip.record());
            } else if (!trip.active) {
                trip.active = true;
                trip.legs++;
                if (conn != C_CONNECTED) trip.sawOffline = true;
                host.log("trip: the car left P again (" + g + "): the same trip goes on (leg " + trip.legs + ")");
                host.saveTrip(trip.record());
            }
            return;
        }
        // back in P
        if (trip == null || !trip.active) return;
        trip.active = false;
        trip.endAt = now;
        trip.endApprox = was == null;    // the first gear after a restart: the real end was earlier
        trip.endSoc = one(Vhal.SOC_PCT);
        trip.endOdo = one(Vhal.ODOMETER);
        trip.endWh = one(Vhal.BATTERY_WH);
        host.log("trip: the car is in P: " + trip.describe());
        host.saveTrip(trip.record());
        tryTrip();
    }

    /** Publishes the trip summary once, if connected, the car is in P, and it drove since the last connection. */
    private void tryTrip() {
        if (trip == null || trip.active || conn != C_CONNECTED) return;
        Trip t = trip;
        trip = null;
        host.saveTrip(null);
        if (!t.sawOffline) {
            host.log("trip: moved while connected all along (not a drive away): no trip summary");
            return;
        }
        if (!t.drove()) {
            host.log("trip: no distance and no speed: not a drive, no trip summary");
            return;
        }
        String json = t.json();
        if (host.publish(config.prefix + "/event/trip", json, 1, false)) {
            published++;
            host.log("trip summary published: " + json);
        }
    }

    /** One trip: from leaving P (after the last connection) to the last return to P before the next connection. */
    static final class Trip {
        boolean active, sawOffline, endApprox;
        long startAt, endAt;
        double startSoc = Double.NaN, endSoc = Double.NaN, startOdo = Double.NaN, endOdo = Double.NaN, startWh = Double.NaN, endWh = Double.NaN;
        double maxSpeed;
        int legs;

        boolean drove() {
            if (!Double.isNaN(startOdo) && !Double.isNaN(endOdo)) return endOdo - startOdo >= 0.1 || maxSpeed * 3.6 >= 5;
            if (maxSpeed > 0) return maxSpeed * 3.6 >= 5;
            return endAt - startAt >= 60_000;
        }

        String describe() {
            return (active ? "under way since " : "from ") + clock(startAt) + (active ? "" : " to " + clock(endAt))
                    + (!Double.isNaN(startOdo) && !Double.isNaN(endOdo) ? ", " + round(endOdo - startOdo, 0.1) + " km" : "")
                    + (!Double.isNaN(startSoc) && !Double.isNaN(endSoc) ? ", battery " + round(startSoc, 0.1) + " % to " + round(endSoc, 0.1) + " %" : "")
                    + ", " + legs + " leg" + (legs == 1 ? "" : "s");
        }

        String json() {
            StringBuilder b = new StringBuilder("{\"event_type\":\"trip\"");
            b.append(",\"start\":\"").append(iso(startAt)).append('"');
            b.append(",\"end\":\"").append(iso(endAt)).append('"');
            if (endApprox) b.append(",\"end_approximate\":true");
            b.append(",\"duration_min\":").append(Math.max(0, (endAt - startAt) / 60_000));
            if (!Double.isNaN(startOdo) && !Double.isNaN(endOdo)) b.append(",\"distance_km\":").append(round(endOdo - startOdo, 0.1));
            if (!Double.isNaN(startSoc)) b.append(",\"soc_start\":").append(round(startSoc, 0.1));
            if (!Double.isNaN(endSoc)) b.append(",\"soc_end\":").append(round(endSoc, 0.1));
            if (!Double.isNaN(startSoc) && !Double.isNaN(endSoc)) b.append(",\"soc_used\":").append(round(startSoc - endSoc, 0.1));
            if (!Double.isNaN(startWh) && !Double.isNaN(endWh)) b.append(",\"energy_used_kwh\":").append(round((startWh - endWh) / 1000.0, 0.1));
            b.append(",\"legs\":").append(legs);
            return b.append('}').toString();
        }

        /** The record kept across restarts: numbers separated by ";". */
        String record() {
            return (active ? 1 : 0) + ";" + (sawOffline ? 1 : 0) + ";" + startAt + ";" + endAt + ";" + startSoc + ";" + endSoc + ";" + startOdo + ";" + endOdo
                    + ";" + startWh + ";" + endWh + ";" + maxSpeed + ";" + legs;
        }

        static Trip parse(String s) {
            if (s == null || s.isEmpty()) return null;
            String[] p = s.split(";");
            if (p.length != 12) return null;
            try {
                Trip t = new Trip();
                t.active = "1".equals(p[0]);
                t.sawOffline = "1".equals(p[1]);
                t.startAt = Long.parseLong(p[2]);
                t.endAt = Long.parseLong(p[3]);
                t.startSoc = Double.parseDouble(p[4]);
                t.endSoc = Double.parseDouble(p[5]);
                t.startOdo = Double.parseDouble(p[6]);
                t.endOdo = Double.parseDouble(p[7]);
                t.startWh = Double.parseDouble(p[8]);
                t.endWh = Double.parseDouble(p[9]);
                t.maxSpeed = Double.parseDouble(p[10]);
                t.legs = Integer.parseInt(p[11]);
                return t;
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }

    // ------------------------------------------------------------------ topics and discovery

    public static String availabilityTopic(Config c) { return c.prefix + "/status"; }
    public static String stateTopic(Config c, String key) { return c.prefix + "/state/" + key; }
    static String configTopic(Config c, E e) { return c.discovery + "/" + e.component + "/" + DEVICE_ID + "/" + e.key + "/config"; }

    static String discoveryJson(Config c, E e) {
        StringBuilder b = new StringBuilder("{");
        kv(b, "name", e.name);
        kv(b, "unique_id", DEVICE_ID + "_" + e.key);
        if ("event".equals(e.component)) {
            kv(b, "state_topic", c.prefix + "/event/trip");
            b.append(",\"event_types\":[\"trip\"]");
        } else if ("climate".equals(e.component)) {
            kv(b, "mode_state_topic", stateTopic(c, e.key));
            kv(b, "mode_command_topic", c.prefix + "/cmd/" + e.key);
            b.append(",\"modes\":[\"off\",\"auto\"]");
            kv(b, "temperature_state_topic", stateTopic(c, "climate_temperature"));
            kv(b, "temperature_command_topic", c.prefix + "/cmd/climate_temperature");
            if (!c.disabled.contains("cabin_temperature")) kv(b, "current_temperature_topic", stateTopic(c, "cabin_temperature"));
            b.append(",\"min_temp\":").append(TEMP_MIN).append(",\"max_temp\":").append(TEMP_MAX).append(",\"temp_step\":0.5");
            kv(b, "temperature_unit", "C");
        } else if (!"button".equals(e.component)) {
            kv(b, "state_topic", stateTopic(c, e.key));
        }
        kv(b, "availability_topic", availabilityTopic(c));
        kv(b, "payload_available", "online");
        kv(b, "payload_not_available", "offline");
        if (e.deviceClass != null) kv(b, "device_class", e.deviceClass);
        if (e.unit != null) kv(b, "unit_of_measurement", e.unit);
        if (e.stateClass != null) kv(b, "state_class", e.stateClass);
        if (e.icon != null) kv(b, "icon", e.icon);
        if (e.category != null) kv(b, "entity_category", e.category);
        if (e.options != null) {
            b.append(",\"options\":[");
            for (int i = 0; i < e.options.length; i++) b.append(i == 0 ? "" : ",").append('"').append(e.options[i]).append('"');
            b.append(']');
        }
        if ("binary_sensor".equals(e.component)) {
            kv(b, "payload_on", ON);
            kv(b, "payload_off", OFF);
        }
        if (e.commandable()) {
            if (!"climate".equals(e.component)) kv(b, "command_topic", c.prefix + "/cmd/" + e.key);
            b.append(",\"qos\":1,\"retain\":false");
            if (!"button".equals(e.component)) b.append(",\"optimistic\":false");
            if ("switch".equals(e.component)) {
                kv(b, "payload_on", ON);
                kv(b, "payload_off", OFF);
            } else if ("number".equals(e.component)) {
                b.append(",\"min\":").append(e.min).append(",\"max\":").append(e.max).append(",\"step\":").append(e.half ? "0.5" : "1");
                kv(b, "mode", "box");
            } else if ("lock".equals(e.component)) {
                kv(b, "payload_lock", "LOCK");
                kv(b, "payload_unlock", "UNLOCK");
                kv(b, "state_locked", "LOCKED");
                kv(b, "state_unlocked", "UNLOCKED");
            } else if ("button".equals(e.component)) {
                kv(b, "payload_press", "PRESS");
            }
        } else {
            b.append(",\"qos\":1");
        }
        b.append(",\"device\":{\"identifiers\":[\"").append(DEVICE_ID).append("\"]");
        kv(b, "name", c.deviceName == null || c.deviceName.trim().isEmpty() ? "Geely EX5" : c.deviceName.trim());
        b.append(",\"manufacturer\":\"Geely\",\"model\":\"EX5\"");
        kv(b, "sw_version", "Carkit " + c.version);
        b.append('}');
        b.append(",\"origin\":{\"name\":\"Carkit\"");
        kv(b, "sw_version", c.version);
        b.append("}}");
        return b.toString();
    }

    private static void kv(StringBuilder b, String k, String v) {
        if (b.length() > 1) b.append(',');
        b.append('"').append(k).append("\":\"").append(escape(v)).append('"');
    }

    static String escape(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20) b.append(String.format(Locale.US, "\\u%04x", (int) c));
            else b.append(c);
        }
        return b.toString();
    }

    static String iso(long at) { return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(new Date(at)); }
    static String clock(long at) { return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(at)); }

    // ------------------------------------------------------------------ status

    private void report() {
        Status s = new Status();
        s.connected = conn == C_CONNECTED;
        s.state = conn == C_STOPPED ? "stopped" : !config.enabled ? "off" : !config.configured() ? "not-set"
                : conn == C_CONNECTED ? "connected" : conn == C_CONNECTING ? "connecting" : conn == C_WAITING ? "waiting"
                : home == HOME ? "idle" : home == UNKNOWN ? "home-unknown" : "not-home";
        s.home = homeText;
        s.lastError = lastError;
        s.lastConnectedAt = lastConnectedText;
        s.published = published;
        s.commands = commands;
        s.rejected = rejected;
        s.attempts = attempts;
        s.connectedSince = conn == C_CONNECTED ? connectedAt : 0;
        s.retryAt = conn == C_WAITING ? retryAt : 0;
        s.tripPending = trip != null;
        s.away = awayState();
        s.awayError = away.lastError();
        s.awaySentAt = away.lastSentAt();
        s.awayRetryAt = away.retryAt();
        s.awayCount = away.count();
        host.status(s);
    }
}
