package dev.ex5.carkit.ha;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.ex5.carkit.BuildConfig;
import dev.ex5.carkit.ambient.AmbientModule;
import dev.ex5.carkit.ambient.AmbientSettings;
import dev.ex5.carkit.awake.AwakeSettings;
import dev.ex5.carkit.charge.ChargeLimitModule;
import dev.ex5.carkit.charge.ChargeLimiter;
import dev.ex5.carkit.charge.ChargeSettings;
import dev.ex5.carkit.comfort.ComfortCar;
import dev.ex5.carkit.comfort.Ids;
import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.CoreService;
import dev.ex5.carkit.core.Module;
import dev.ex5.carkit.night.NightModule;
import dev.ex5.carkit.night.NightSettings;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;
import dev.ex5.carkit.vhal.VhalClient;
import dev.ex5.carkit.wifi.HomeCheck;
import dev.ex5.carkit.wifi.WifiModule;
import dev.ex5.carkit.wifi.WifiSettings;

/**
 * The Home Assistant bridge's side in the main process (a Module of CoreService).
 *
 * Switched off (the default) it does nothing at all: no binding, no process, no thread, no socket, no listener; its
 * onValues returns at the first line. Switched on, it binds to HaService (its own process ":ha"), and from then on
 * hands over, as they change: the vehicle values the bridge publishes (as the car sends them, unrounded; the bridge
 * rounds), "plugged" and "charging" as the charge limit decides them, and Carkit's own settings that Home Assistant
 * shows. It takes back commands from Home Assistant for those settings, checks them again and applies them through
 * the settings, exactly as the card does.
 *
 * If the bridge's process dies, this side notes it and carries on; Android starts the service again for the binding,
 * and everything is handed over anew. Nothing here waits for the bridge.
 */
public final class HaLink implements Module {
    public static final String ACTION_SETTINGS = "dev.ex5.carkit.ha.SETTINGS";
    /** 0.8.7, the test for TLS (HaTls): the server or port was saved; test again; "Use <name>"; "Trust it". */
    public static final String ACTION_TLS_SAVED = "dev.ex5.carkit.ha.TLS_SAVED", ACTION_TLS_TEST = "dev.ex5.carkit.ha.TLS_TEST",
            ACTION_TLS_NAME = "dev.ex5.carkit.ha.TLS_NAME", ACTION_TLS_TRUST = "dev.ex5.carkit.ha.TLS_TRUST";
    /** Tests only (over ADB): the bridge's process crashes on purpose. */
    public static final String ACTION_TEST_CRASH = "dev.ex5.carkit.ha.TEST_CRASH";

    private static final String PART = "ha";
    private static final long STOP_WAIT_MS = 20_000;
    /** The properties handed to the bridge (and nothing else). */
    private static final int[] PROPS = { Vhal.SOC_PCT, Vhal.BATTERY_WH, Vhal.CHARGE_POWER_KW, Vhal.CHARGE_VOLTAGE, Vhal.CHARGE_WORK_CURRENT,
            Vhal.RANGE_KM, Vhal.OUTSIDE_TEMP, Vhal.CABIN_TEMP, Vhal.CURRENT_GEAR, Vhal.GEAR_SELECTION, Vhal.DOOR_POS, Vhal.HEADLIGHTS,
            Vhal.AMBIENT_LAMP, Vhal.NIGHT_MODE, Vhal.ODOMETER, Vhal.SPEED, Vhal.CAR_STATE, Vhal.TRUNK_STATUS, Vhal.CHARGE_CURRENT_SET,
            Vhal.CLIMATE_POWER, Vhal.SET_TEMP, Vhal.RAPID_COOLING, Vhal.CENTRAL_LOCK, Vhal.WINDOW_POS };

    public static final class Status {
        public boolean on, linked, connected, stopping;
        public String state = "off", home = "", lastError = "", lastConnectedAt = "", lastStop = "";
        public int published, commands, rejected, attempts, pid, deaths;
        public long connectedSince, retryAt;
        public boolean tripPending;
        /** 0.13.0, "Also away from home": as Bridge.Status. */
        public String away = "off", awayError = "";
        public long awaySentAt, awayRetryAt;
        public int awayCount;
    }

    private final Context context;
    private final Handler handler;
    private final ChargeLimitModule charge;
    private final VhalClient vhal;
    private final HaSettings settings;
    private final HaTls tls;
    private final Messenger reply;
    private volatile Status status = new Status();
    private boolean on, bound, stopping;
    private int deaths;
    private Messenger remote;
    private ServiceConnection connection;
    /** What was handed over: (prop << 32 | area) to {value, status}. */
    private final Map<Long, double[]> forwarded = new HashMap<>();
    private Boolean plugged, charging;
    private final Map<String, String> settingsSent = new HashMap<>();
    private final List<SharedPreferences> watched = new ArrayList<>();
    private SharedPreferences.OnSharedPreferenceChangeListener prefsListener;

    public HaLink(Context context, Handler handler, ChargeLimitModule charge, VhalClient vhal) {
        this.context = context.getApplicationContext();
        this.handler = handler;
        this.charge = charge;
        this.vhal = vhal;
        this.settings = new HaSettings(context);
        this.tls = new HaTls(this.context, handler, settings, () -> { if (on && bound) sendConfig(); });
        this.reply = new Messenger(new Handler(handler.getLooper()) {
            @Override public void handleMessage(Message m) { fromBridge(m); }
        });
    }

    public Status status() { return status; }

    /** What the page says about the encryption. */
    public TlsChoice.Now tlsNow() { return settings.tlsNow(tls.testing()); }

    // ------------------------------------------------------------------ Module

    @Override public void start() {
        on = settings.enabled();
        if (on) {
            log("switched on: starting the bridge's process");
            link();
        }
        publishStatus(null);
    }

    @Override public void stop() {
        // The service ends (the app is stopped): the binding goes, and the bridge's process disconnects politely and ends.
        handler.removeCallbacks(stopWait);
        handler.removeCallbacks(climateTicker);
        climate.forget();
        unlink();
    }

    @Override public void onVhalConnected() { }

    @Override public void onVhalDisconnected(String why) {
        climate.forget();
        if (!bound) return;
        forwarded.clear();
        plugged = null;
        charging = null;
        send(Message.obtain(null, HaService.MSG_FORGET));
    }

    @Override public void onValues(List<Proto.PropValue> values) {
        if (!bound) return;                 // off: nothing at all
        int n = 0;
        // 0.6.2: the door vector goes over as one value per door, its index as the "area" (the car sends it with area 0)
        List<Proto.PropValue> in = new java.util.ArrayList<>(values.size() + 8);
        for (Proto.PropValue v : values) {
            if (v.prop != Vhal.CAR_STATE) { in.add(v); continue; }
            for (int idx : dev.ex5.carkit.door.DoorRules.CAR_STATE_INDEX) {
                Proto.PropValue d = new Proto.PropValue();
                d.prop = Vhal.CAR_STATE;
                d.areaId = idx;
                d.status = v.status;
                if (idx < v.ints.size()) d.ints.add(v.ints.get(idx));
                in.add(d);
            }
        }
        int[] props = new int[in.size()], areas = new int[in.size()], st = new int[in.size()];
        double[] vals = new double[in.size()];
        for (Proto.PropValue v : in) {
            if (!bridged(v.prop)) continue;
            double x;
            if (Vhal.floatType(v.prop)) x = v.asFloat();
            else x = v.hasInt() ? v.ints.get(0) : Double.NaN;
            long k = ((long) v.prop << 32) | (v.areaId & 0xFFFFFFFFL);
            double[] was = forwarded.get(k);
            if (was != null && was[1] == v.status && (was[0] == x || (Double.isNaN(was[0]) && Double.isNaN(x)))) continue;
            forwarded.put(k, new double[] { x, v.status });
            props[n] = v.prop; areas[n] = v.areaId; vals[n] = x; st[n] = v.status;
            n++;
        }
        if (n == 0) return;
        Message m = Message.obtain(null, HaService.MSG_VALUES);
        Bundle b = m.getData();
        b.putIntArray("props", java.util.Arrays.copyOf(props, n));
        b.putIntArray("areas", java.util.Arrays.copyOf(areas, n));
        b.putIntArray("status", java.util.Arrays.copyOf(st, n));
        b.putDoubleArray("values", java.util.Arrays.copyOf(vals, n));
        send(m);
    }

    /** "plugged" and "charging" as the charge limit decides them; handed over when they change (the charge limit calls this). */
    private void derived() {
        if (!bound) return;
        sendSettings(false);       // 0.8.6: charge_status and next_full_charge change with the charge limit's state: at once
        ChargeLimiter.Status c = charge.status();
        if (!c.connected || c.plug == ChargeLimiter.UNKNOWN) return;
        if (Boolean.valueOf(c.plugged).equals(plugged) && Boolean.valueOf(c.charging).equals(charging)) return;
        plugged = c.plugged;
        charging = c.charging;
        Message m = Message.obtain(null, HaService.MSG_VALUES);
        m.getData().putBoolean("plugged", c.plugged);
        m.getData().putBoolean("charging", c.charging);
        send(m);
    }

    /** Everything known of the car, once more: for a bridge process that has just (re)started. */
    private void resendValues() {
        if (forwarded.isEmpty()) return;
        int n = forwarded.size(), i = 0;
        int[] props = new int[n], areas = new int[n], st = new int[n];
        double[] vals = new double[n];
        for (Map.Entry<Long, double[]> e : forwarded.entrySet()) {
            props[i] = (int) (e.getKey() >>> 32);
            areas[i] = (int) (long) e.getKey();
            vals[i] = e.getValue()[0];
            st[i] = (int) e.getValue()[1];
            i++;
        }
        Message m = Message.obtain(null, HaService.MSG_VALUES);
        Bundle b = m.getData();
        b.putIntArray("props", props);
        b.putIntArray("areas", areas);
        b.putIntArray("status", st);
        b.putDoubleArray("values", vals);
        send(m);
    }

    private static boolean bridged(int prop) {
        for (int p : PROPS) if (p == prop) return true;
        return false;
    }

    @Override public boolean onCommand(Intent intent) {
        String a = intent.getAction();
        if (ACTION_SETTINGS.equals(a)) {
            boolean want = settings.enabled();
            if (want && (!on || stopping)) {
                if (stopping) { handler.removeCallbacks(stopWait); unlink(); stopping = false; }
                on = true;
                log("switched on: starting the bridge's process");
                link();
                vhal.askAll();      // the car's current values, for the bridge to start with (they come through onValues)
            } else if (!want && on) {
                on = false;
                stopRemote();
            } else if (on && bound) {
                sendConfig();
            }
            publishStatus(null);
            return true;
        }
        if (ACTION_TLS_SAVED.equals(a)) { tls.onSaved(); return true; }
        if (ACTION_TLS_TEST.equals(a)) { tls.test("asked for on the page"); return true; }
        if (ACTION_TLS_NAME.equals(a)) { tls.useName(); return true; }
        if (ACTION_TLS_TRUST.equals(a)) { tls.trust(); return true; }
        if (ACTION_TEST_CRASH.equals(a)) {
            if (bound) {
                log("test: asking the bridge's process to crash");
                send(Message.obtain(null, HaService.MSG_TEST_CRASH));
            }
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ the binding

    private void link() {
        if (bound) return;
        connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                handler.post(() -> {
                    if (connection != this) return;
                    remote = new Messenger(binder);
                    log("the bridge's process is connected: handing over the settings and the car's values");
                    plugged = null;
                    charging = null;
                    settingsSent.clear();
                    sendConfig();
                    sendSettings(true);
                    resendValues();
                    derived();
                    if (stopping) send(Message.obtain(null, HaService.MSG_STOP));
                });
            }
            @Override public void onServiceDisconnected(ComponentName name) {
                handler.post(() -> {
                    if (connection != this) return;
                    remote = null;
                    deaths++;
                    log("the bridge's process ENDED unexpectedly (crash or ended by Android); the rest of Carkit carries on, and Android starts the bridge again");
                    publishStatus(null);
                });
            }
            @Override public void onBindingDied(ComponentName name) {
                handler.post(() -> {
                    if (connection != this) return;
                    log("the binding to the bridge's process died: binding again");
                    unlink();
                    if (on && !stopping) link();
                });
            }
        };
        watchSettings(true);
        charge.setStatusListener(this::derived);
        try {
            bound = context.bindService(new Intent(context, HaService.class), connection, Context.BIND_AUTO_CREATE);
        } catch (RuntimeException e) {
            bound = false;
        }
        if (!bound) {
            log("the bridge's process could not be started");
            watchSettings(false);
            charge.setStatusListener(null);
            connection = null;
        }
    }

    private void unlink() {
        watchSettings(false);
        charge.setStatusListener(null);
        if (bound && connection != null) {
            try { context.unbindService(connection); } catch (RuntimeException ignored) { }
        }
        bound = false;
        connection = null;
        remote = null;
        forwarded.clear();
        settingsSent.clear();
        plugged = null;
        charging = null;
    }

    /** Switched off: the bridge cleans Home Assistant up if it can, then the binding (and with it the process) goes. */
    private void stopRemote() {
        if (!bound) { publishStatus(null); return; }
        stopping = true;
        log("switched off: the bridge removes Carkit's entities from Home Assistant (if it can reach the broker now), then its process ends");
        send(Message.obtain(null, HaService.MSG_STOP));
        handler.postDelayed(stopWait, STOP_WAIT_MS);
    }

    private final Runnable stopWait = this::stopWaitOver;

    private void stopWaitOver() {
        if (!stopping) return;
        log("the bridge did not answer the switch-off within " + (STOP_WAIT_MS / 1000) + " s: its process is ended");
        settings.setLastStop("no answer from the bridge");
        stopping = false;
        unlink();
        publishStatus(null);
    }

    private void fromBridge(Message m) {
        Bundle b = m.getData();
        switch (m.what) {
            // (a status the bridge sent after it was unbound, such as its own "stopped", would put a stale state over "off")
            case HaService.MSG_STATUS: if (bound) publishStatus(b); break;
            case HaService.MSG_COMMAND: apply(b.getString("key", ""), b.getString("value", "")); break;
            case HaService.MSG_STOPPED: {
                boolean cleaned = b.getBoolean("cleaned");
                settings.setLastStop(cleaned ? "cleaned" : b.getString("why", "not cleaned"));
                handler.removeCallbacks(stopWait);
                stopping = false;
                if (!on) unlink();
                publishStatus(null);
                break;
            }
            default:
        }
    }

    private void sendConfig() {
        WifiSettings w = new WifiSettings(context);
        HomeCheck.Rules home = w.homeRules();
        Message m = Message.obtain(null, HaService.MSG_CONFIG);
        Bundle b = m.getData();
        b.putBoolean("enabled", on);
        b.putString("host", settings.host());
        b.putInt("port", settings.port());
        b.putBoolean("tls", settings.tls());
        b.putString("ca", settings.ca());
        b.putString("pin", settings.pin());
        b.putString("user", settings.user());
        b.putString("password", settings.password());
        b.putBoolean("away", settings.away());
        if (settings.away()) b.putString("awayUrl", settings.awayUrl());       // (not handed over while it is not used)
        b.putString("prefix", settings.prefix());
        b.putString("discovery", settings.discovery());
        b.putString("deviceName", settings.deviceName());
        b.putStringArray("disabled", settings.disabledSensors());
        b.putString("version", BuildConfig.VERSION_NAME);
        b.putString("home", home.home);
        b.putBoolean("allowOpenForTest", home.allowOpenForTest);
        send(m);
    }

    /** Carkit's settings as Home Assistant shows them; only those that changed (all with full = true). */
    private void sendSettings(boolean full) {
        Map<String, String> now = currentSettings();
        List<String> keys = new ArrayList<>(), values = new ArrayList<>();
        for (Map.Entry<String, String> e : now.entrySet()) {
            if (!full && e.getValue().equals(settingsSent.get(e.getKey()))) continue;
            keys.add(e.getKey());
            values.add(e.getValue());
            settingsSent.put(e.getKey(), e.getValue());
        }
        if (keys.isEmpty()) return;
        Message m = Message.obtain(null, HaService.MSG_SETTINGS);
        m.getData().putStringArray("keys", keys.toArray(new String[0]));
        m.getData().putStringArray("values", values.toArray(new String[0]));
        send(m);
    }

    private Map<String, String> currentSettings() {
        Map<String, String> s = new HashMap<>();
        AmbientSettings a = new AmbientSettings(context);
        s.put("ambient_window", onOff(a.config().window));
        s.put("ambient_headlamps", onOff(a.config().headlamps));
        s.put("night_rule", onOff(new NightSettings(context).config().on));
        WifiSettings w = new WifiSettings(context);
        s.put("wifi_home_charging", onOff(w.config().on));
        s.put("wifi_home_always", onOff(w.config().always));
        s.put("car_kept_awake", onOff(new AwakeSettings(context).holdingNow()));   // 0.8.0
        ChargeLimiter.Config c = new ChargeSettings(context).config();
        s.put("charge_limit", String.valueOf(c.limitPct));
        s.put("charge_send_stop", onOff(!c.sendStop));     // 0.7.0: "Charge limit test mode" (the key kept)
        String cap = new ChargeSettings(context).healthLast();   // the daily record's last capacity
        if (!cap.isEmpty()) s.put("battery_capacity", cap);
        // 0.8.6: why it is not charging (not known: left out, Home Assistant keeps the retained value), and the next 100 % day
        ChargeLimiter.Status st = charge.status();
        String why = ChargeStatus.of(st);
        if (why != null) s.put("charge_status", why);
        String next = ChargeStatus.nextFull(st, c.fullNext, System.currentTimeMillis(), java.util.TimeZone.getDefault());
        s.put("next_full_charge", next == null ? "None" : next);
        return s;
    }

    /** 0.10.0: another driver's settings count now. */
    public void settingsChanged() { if (bound) sendSettings(false); }

    private static String onOff(boolean b) { return b ? Bridge.ON : Bridge.OFF; }

    /** Carkit's settings files: a change (on the card, over ADB, or from Home Assistant) is handed to the bridge. */
    private void watchSettings(boolean on) {
        if (on) {
            if (prefsListener != null) return;
            prefsListener = (prefs, key) -> handler.post(() -> {
                if (!bound) return;
                if ("wifi".equals(currentFile(prefs)) && ("home".equals(key) || "allowOpenForTest".equals(key))) sendConfig();
                sendSettings(false);
            });
            for (String name : new String[] { "ambient", "night", "wifi", "charge", "awake" }) {
                SharedPreferences p = context.getSharedPreferences(name, Context.MODE_PRIVATE);
                p.registerOnSharedPreferenceChangeListener(prefsListener);
                watched.add(p);
            }
        } else {
            if (prefsListener == null) return;
            for (SharedPreferences p : watched) p.unregisterOnSharedPreferenceChangeListener(prefsListener);
            watched.clear();
            prefsListener = null;
        }
    }

    private String currentFile(SharedPreferences p) {
        String[] names = { "ambient", "night", "wifi", "charge", "awake" };
        for (int i = 0; i < watched.size() && i < names.length; i++) if (watched.get(i) == p) return names[i];
        return "";
    }

    /** A command from Home Assistant, checked once more here, and applied as the card would apply it. */
    private void apply(String key, String value) {
        boolean bool = Bridge.ON.equals(value) || Bridge.OFF.equals(value);
        boolean v = Bridge.ON.equals(value);
        switch (key) {
            case "ambient_window":
                if (!bool) break;
                new AmbientSettings(context).setWindow(v);
                CoreService.start(context, new Intent(AmbientModule.ACTION_SETTINGS));
                break;
            case "ambient_headlamps":
                if (!bool) break;
                new AmbientSettings(context).setHeadlamps(v);
                CoreService.start(context, new Intent(AmbientModule.ACTION_SETTINGS));
                break;
            case "night_rule":
                if (!bool) break;
                new NightSettings(context).setOn(v);
                CoreService.start(context, new Intent(NightModule.ACTION_SETTINGS));
                break;
            case "wifi_home_charging":
                if (!bool) break;
                new WifiSettings(context).setOn(v);
                CoreService.start(context, new Intent(WifiModule.ACTION_SETTINGS));
                break;
            case "wifi_home_always":
                if (!bool) break;
                new WifiSettings(context).setAlways(v);
                CoreService.start(context, new Intent(WifiModule.ACTION_SETTINGS));
                break;
            case "charging_switch": {
                // 0.8.6: the same stop as the Stop charging button, and Carkit's resume; who = "Home Assistant" (charge_status "paused")
                if (!bool) break;
                String r = v ? charge.resume(ChargeStatus.HA, false, android.os.SystemClock.elapsedRealtime())
                        : charge.manualStop(ChargeStatus.HA, false, android.os.SystemClock.elapsedRealtime());
                log("Home Assistant set: " + key + " = " + value + ": " + (r == null ? "waiting for the car's values first" : "the charge limit answered \"" + r + "\""));
                sendSettings(false);
                return;
            }
            case "charge_current_limit": {
                // 0.8.6: CHARGE_FUNC_CHARGING_CURRENT (float), 5 to 32 A; works on the car
                int n;
                try { n = Integer.parseInt(value); } catch (NumberFormatException e) { n = -1; }
                if (n < Bridge.CURRENT_MIN || n > Bridge.CURRENT_MAX) break;
                boolean ok = vhal.setFloat(Vhal.CHARGE_CURRENT_SET, n);
                log("Home Assistant set: " + key + " = " + n + " A: CHARGE_FUNC_CHARGING_CURRENT (0x21607272) = " + n + ".0 "
                        + (ok ? "handed to the car's vehicle service" : "NOT sent (no connection to the car's vehicle service)"));
                return;
            }
            // 0.12.0: the car itself. The bridge has checked the value (and P, for the lock and the windows); what the car makes
            // of it comes back as its own state.
            case "climate":
                if (!value.equals("off") && !value.equals("auto")) break;
                climate.command(key, value);
                climateTick();
                return;
            case "climate_temperature": {
                float t;
                try { t = Float.parseFloat(value); } catch (NumberFormatException e) { t = Float.NaN; }
                if (!(t >= Bridge.TEMP_MIN && t <= Bridge.TEMP_MAX)) break;
                climate.command(key, value);
                return;
            }
            case "rapid_cooling":
                if (!bool) break;
                climate.command(key, value);
                climateTick();
                return;
            case "door_lock":
                if (!settings.sensorOn(key) || (!value.equals("LOCK") && !value.equals("UNLOCK"))) break;
                if (value.equals("LOCK")) ComfortCar.lockAsked(SystemClock.elapsedRealtime());     // before the car's answer can come
                said(key, value, vhal.setInt(Vhal.CENTRAL_LOCK, value.equals("LOCK") ? 1 : 0));
                return;
            case "close_windows":
                if (!settings.sensorOn(key) || !value.equals("PRESS")) break;
                said(key, value, vhal.closeWindows());
                return;
            case "charge_limit": {
                int n;
                try { n = Integer.parseInt(value); } catch (NumberFormatException e) { n = -1; }
                if (n < Bridge.LIMIT_MIN || n > Bridge.LIMIT_MAX) break;
                new ChargeSettings(context).setLimitPct(n);
                CoreService.start(context, new Intent(ChargeLimitModule.ACTION_SETTINGS));
                log("Home Assistant set: " + key + " = " + value);
                return;
            }
            default:
        }
        if (Bridge.commandable(key) && bool && !"charge_limit".equals(key)) log("Home Assistant set: " + key + " = " + value);
        else log("a command from the bridge was NOT applied (" + key + "): not one Home Assistant may change");
    }

    /** 0.12.3: the climate's commands; a car that is off is woken first (ClimateWake says when). */
    private final ClimateWake climate = new ClimateWake(new ClimateWake.Host() {
        @Override public long elapsed() { return SystemClock.elapsedRealtime(); }
        @Override public Boolean usable() {
            double[] p = forwarded.get(((long) Vhal.CLIMATE_POWER << 32) | Vhal.CLIMATE_AREA);
            return p == null ? null : (Boolean) (p[1] == 0);
        }
        @Override public boolean inPark() {
            double[] g = forwarded.get((long) Vhal.CURRENT_GEAR << 32);
            if (g == null || g[1] != 0) g = forwarded.get((long) Vhal.GEAR_SELECTION << 32);
            return g != null && g[1] == 0 && g[0] == Ids.GEAR_P;
        }
        @Override public boolean wake() { return vhal.setInt(Vhal.TRANSMIT_USAGE_MODE, 2); }
        @Override public void write(String key, String value) {
            boolean start = value.equals("auto") || value.equals("ON");
            if (start && climateAsked != null) climateAsked.run();          // before the write: keep-awake leaves this climate on
            said(key, value, key.equals(ClimateWake.TEMP) ? vhal.setFloat(Vhal.SET_TEMP, Float.parseFloat(value), Vhal.SET_TEMP_AREA)
                    : key.equals("climate") ? vhal.setInt(Vhal.CLIMATE_POWER, start ? 1 : 0, Vhal.CLIMATE_AREA)
                    : vhal.setInt(Vhal.RAPID_COOLING, start ? 1 : 0));
        }
        @Override public void log(String line) { HaLink.this.log(line); }
    });
    private Runnable climateAsked;
    private final Runnable climateTicker = this::climateTick;

    /** Called right before Home Assistant's climate is switched on. */
    public void setClimateAsked(Runnable r) { climateAsked = r; }

    private void climateTick() {
        handler.removeCallbacks(climateTicker);
        climate.tick();
        if (climate.waiting()) handler.postDelayed(climateTicker, 1_000);
    }

    private void said(String key, String value, boolean sent) {
        log("Home Assistant set: " + key + " = " + value + ": " + (sent ? "handed to the car's vehicle service" : "NOT sent (no connection to the car's vehicle service)"));
    }

    private void send(Message m) {
        Messenger r = remote;
        if (r == null) return;            // not connected to the bridge's process (yet, or it died): it gets everything anew
        m.replyTo = reply;
        try { r.send(m); } catch (RemoteException e) { remote = null; }
    }

    private void publishStatus(Bundle b) {
        Status s = new Status();
        Status was = status;
        s.on = on;
        s.linked = bound && remote != null;
        s.stopping = stopping;
        s.deaths = deaths;
        s.lastStop = settings.lastStop();
        if (b != null) {
            s.state = b.getString("state", "");
            s.home = b.getString("home", "");
            s.lastError = b.getString("lastError", "");
            s.lastConnectedAt = b.getString("lastConnectedAt", "");
            s.connected = b.getBoolean("connected");
            s.published = b.getInt("published");
            s.commands = b.getInt("commands");
            s.rejected = b.getInt("rejected");
            s.attempts = b.getInt("attempts");
            s.connectedSince = b.getLong("connectedSince");
            s.retryAt = b.getLong("retryAt");
            s.tripPending = b.getBoolean("tripPending");
            s.pid = b.getInt("pid");
            s.away = b.getString("away", "off");
            s.awayError = b.getString("awayError", "");
            s.awaySentAt = b.getLong("awaySentAt");
            s.awayRetryAt = b.getLong("awayRetryAt");
            s.awayCount = b.getInt("awayCount");
        } else if (bound) {
            s.state = was.state; s.home = was.home; s.lastError = was.lastError; s.lastConnectedAt = was.lastConnectedAt; s.connected = was.connected && remote != null;
            s.published = was.published; s.commands = was.commands; s.rejected = was.rejected; s.attempts = was.attempts;
            s.connectedSince = was.connectedSince; s.retryAt = was.retryAt; s.tripPending = was.tripPending; s.pid = was.pid;
            s.away = was.away; s.awayError = was.awayError; s.awaySentAt = was.awaySentAt; s.awayRetryAt = was.awayRetryAt; s.awayCount = was.awayCount;
            if (remote == null) s.state = "bridge-process-restarting";
        } else {
            s.state = "off";
        }
        status = s;
        if (b != null && on) tls.onBridge(s.state, s.lastError);
    }

    private void log(String line) { AppLog.write(PART, line); }
}
