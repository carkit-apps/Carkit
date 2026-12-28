package dev.ex5.carkit.awake;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.SystemClock;
import android.provider.Settings;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;

import dev.ex5.carkit.charge.ChargeLimitModule;
import dev.ex5.carkit.charge.ChargeLimiter;
import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.Module;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;
import dev.ex5.carkit.vhal.VhalClient;
import dev.ex5.carkit.wifi.WifiModule;

/**
 * "Keep the car awake at home" inside the service (0.8.0; 0.8.5: by the usage-mode request): the gear, the headlamp
 * switch, Parking Comfort (for the clean-up of an older hold) and the car's popups from the car; the plug, charging and
 * the battery from the charge limit; the usage mode from the trip module (the MCU log); at home from Wi-Fi at home's
 * check; the Camping check (CampingCheck, only for the clean-up); 0.8.6: the speed, the doors (CAR_STATE, TRUNK_STATUS)
 * and the lock (LockSts in the MCU log) through CarWatch, for the power-off at the release; 0.8.7: the climate's power, the
 * driver's seat and the nap mode, for ClimateHold; the writes. The rules are AwakeRules. Off by default;
 * when off and nothing is pending, it only reads the values that pass by (no timer, no check).
 */
public final class AwakeModule implements Module, AwakeRules.Host {
    public static final String ACTION_SETTINGS = "dev.ex5.carkit.awake.SETTINGS";
    /** Over ADB (debug.SET --ez awakeLookNow true): the Camping check once, logged. Read only. */
    public static final String ACTION_LOOK = "dev.ex5.carkit.awake.LOOK";

    private static final String PART = "awake";
    private static final long TICK_MS = 5_000;
    private static final long UNPLUG_MS = ChargeLimiter.UNPLUG_HOLD_MS;

    private final Context context;
    private final Handler handler;
    private final VhalClient vhal;
    private final ChargeLimitModule charge;
    private final WifiModule wifi;
    private final AwakeSettings settings;
    private AwakeRules rules;
    private AwakeRules.Config config = new AwakeRules.Config();
    private volatile AwakeRules.Status status = new AwakeRules.Status();
    private boolean running, connected, ticking;
    private int gearCurrent = Integer.MIN_VALUE, gearSelected = Integer.MIN_VALUE;
    private long unpluggedSince;      // elapsed ms, 0 = plugged or not known
    private int home = AwakeRules.UNKNOWN;
    private BroadcastReceiver shutdown;
    private CampingCheck.Result lastCamping;
    private dev.ex5.carkit.trip.TripModule trip;
    private long lastCampingAt;
    /** 0.8.6: the lock (MCU log) and the doors, for the power-off at the release. */
    private final CarWatch watch = new CarWatch();
    private float speed = Float.NaN;
    private int lastLockLogged = CarWatch.LOCK_UNKNOWN;

    public AwakeModule(Context context, Handler handler, VhalClient vhal, ChargeLimitModule charge, WifiModule wifi) {
        this.context = context.getApplicationContext();
        this.handler = handler;
        this.vhal = vhal;
        this.charge = charge;
        this.wifi = wifi;
        this.settings = new AwakeSettings(context);
    }

    public AwakeRules.Status status() { return status; }
    /** 0.8.5: the usage mode comes from the trip module (made after this one). */
    public void setTrip(dev.ex5.carkit.trip.TripModule trip) { this.trip = trip; }
    /** 0.8.6: "ADB on request": a window opened from the laptop holds the car (plugged in, charging stopped), also with the switch off. */
    public void setAdb(dev.ex5.carkit.adb.AdbKeepModule adb) {
        this.adb = adb;
        adb.setWindowListener(() -> { if (running) evaluate(); });
    }
    private dev.ex5.carkit.adb.AdbKeepModule adb;
    public boolean dumpPermission() { return CampingCheck.permitted(context); }
    /** The permissions the Camping check still needs ("" = none). */
    public String dumpMissing() { return CampingCheck.missing(context); }

    // ------------------------------------------------------------------ Module

    @Override public void start() {
        running = true;
        config = settings.config();
        rules = new AwakeRules(this, settings.saved());
        shutdown = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (!running || rules == null) return;
                rules.releaseNow("Android is shutting the head unit down");
                publish();
            }
        };
        try {
            context.registerReceiver(shutdown, new IntentFilter(Intent.ACTION_SHUTDOWN), null, handler);
        } catch (RuntimeException e) {
            log("the shutdown cannot be watched: " + e);
        }
        log("started: " + describe(config) + "; holds by asking for usage mode 2 (TRANSMIT_USAGE_MODE 0x2140764e = 2) each time the car is in mode 0 or 1 (it leaves mode 2 when it is locked, and about "
                + AwakeRules.MODE_2_MIN + " min after entering it); Parking Comfort is not used; a climate the car brings back in the locked, empty car is switched off"
                + " (HVAC_POWER_ON 0x15200510 area 5) and given back once; at the end of its own hold it switches the car off"
                + " (BCM_FUNC_DISPLAY_ONOFF 0x21207170 = 1) only in P at a standstill, in usage mode 2, locked, no door opened since the hold began, not charging, not unplugged;"
                + " an ADB window opened from the laptop holds the car while plugged in with charging stopped, also with the switch off");
        evaluate();
    }

    @Override public void stop() {
        running = false;
        handler.removeCallbacks(tick);
        ticking = false;
        if (shutdown != null) { try { context.unregisterReceiver(shutdown); } catch (RuntimeException ignored) { } }
    }

    /**
     * The service is being stopped (an update, for instance): nothing is written; the next start takes the hold over.
     * Without a next start the car leaves usage mode 2 within about 30 min by itself.
     */
    public void releaseForStop() {
        if (rules == null || !rules.holding()) return;
        log("Carkit's service is stopping during a hold: no more requests until it runs again (the car leaves usage mode 2 within about 30 min by itself)");
    }

    /** 0.12.3: Home Assistant is about to switch the climate on: it is not the car's own, and stays on. */
    public void climateAsked() { if (rules != null) rules.climateAsked(); }

    private static String describe(AwakeRules.Config c) {
        return c.on ? "on, " + (c.always() ? "always at home" : "while plugged in") + ", floor " + c.floorPct + " %, at most " + c.capHours + " h" : "off";
    }

    @Override public void onVhalConnected() { connected = true; evaluate(); }

    @Override public void onVhalDisconnected(String why) {
        connected = false;
        gearCurrent = gearSelected = Integer.MIN_VALUE;
        speed = Float.NaN;
        watch.onDisconnected();
        if (rules != null) rules.onDisconnected();
        evaluate();
    }

    @Override public void onValues(List<Proto.PropValue> values) {
        if (rules == null) return;
        boolean any = false, mcu = false;
        long now = System.currentTimeMillis();
        for (Proto.PropValue v : values) {
            if (v.prop == Vhal.SOC_PCT || v.prop == Vhal.PLUG_STATE || v.prop == Vhal.CHARGE_STATE) { any = true; continue; }    // read through the charge limit
            if (v.prop == Vhal.MCU_LOG) {
                mcu = true;     // the trip module (after this one) reads the usage mode from it
                if (watch.feedMcu(v.string) && watch.lockSts() != lastLockLogged) {
                    lastLockLogged = watch.lockSts();
                    log("car: LockSts " + CarWatch.lockText(watch.lockSts()) + " (MCU log: " + shorten(watch.lockLine()) + ")");
                }
                continue;
            }
            if (v.prop == Vhal.CAR_STATE) {
                if (v.status == 0 && v.ints.size() >= 6) {
                    int was = watch.doors();
                    watch.onCarState(v.ints, now);
                    if (watch.doors() != was) log("car: doors " + doorsText());
                    any = true;
                }
                continue;
            }
            if (v.prop == Vhal.SPEED) {
                speed = v.status == 0 && !v.floats.isEmpty() ? v.floats.get(0) : Float.NaN;
                continue;
            }
            if (v.prop == Vhal.NOTIFY_INFO && v.status == 0 && v.ints.size() >= 2) {
                rules.onNotify(v.ints.get(0), v.ints.get(1));
                any = true;
                continue;
            }
            // 0.8.7: for ClimateHold; these say "not available" by their status, which counts as not known
            if ((v.prop == Vhal.CLIMATE_POWER && v.areaId == Vhal.CLIMATE_AREA) || (v.prop == Vhal.SEAT_OCCUPIED && v.areaId == Vhal.SEAT_DRIVER)
                    || v.prop == Vhal.NAP_MODE || v.prop == Vhal.PARKING_COMFORT) {
                rules.onClimate(v.prop, v.hasInt() && v.status == 0 ? v.ints.get(0) : AwakeRules.UNKNOWN);
                any = true;
            }
            if (!v.hasInt() || v.status != 0) continue;
            int x = v.ints.get(0);
            switch (v.prop) {
                case Vhal.PARKING_COMFORT: case Vhal.HEADLAMP_SWITCH:
                    rules.onInt(v.prop, x);
                    any = true;
                    break;
                case Vhal.CURRENT_GEAR:
                    any |= x != gearCurrent;
                    gearCurrent = x;
                    break;
                case Vhal.GEAR_SELECTION:
                    any |= x != gearSelected;
                    gearSelected = x;
                    break;
                case Vhal.TRUNK_STATUS: {
                    int was = watch.doors();
                    watch.onTrunk(x, now);
                    if (watch.doors() != was) log("car: doors " + doorsText());
                    any = true;
                    break;
                }
                default:
                    break;
            }
        }
        if (any) evaluate();
        if (mcu) handler.post(this::evaluate);     // once the trip module has read the new lines
    }

    @Override public boolean onCommand(Intent intent) {
        if (ACTION_LOOK.equals(intent.getAction())) {
            // over ADB: the Camping check once, read only, its answer in the log (nothing is written to the car)
            CampingCheck.Result r = CampingCheck.look(context, settings.testCamping());
            log("Camping check asked over ADB: " + (r.answer == AwakeRules.YES ? "ON (" + r.line + ")" : r.answer == AwakeRules.NO ? "not on (the list of activities read, no Camping screen in it)" : "can't tell: " + r.why));
            return true;
        }
        if (ACTION_SETTINGS.equals(intent.getAction())) {
            AwakeRules.Config was = config;
            config = settings.config();
            if (was.on != config.on || !was.mode.equals(config.mode) || was.floorPct != config.floorPct || was.capHours != config.capHours) {
                log("settings: " + describe(config));
            }
            evaluate();
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ the rules' inputs

    private void evaluate() {
        if (!running || rules == null) return;
        config.adbWindowUntil = adb == null ? 0 : adb.laptopWindowUntil();
        ChargeLimiter.Status cs = charge.status();
        rules.onBattery(cs.soc);
        AwakeRules.Inputs in = new AwakeRules.Inputs();
        in.connected = connected && vhal.isConnected();
        int g = gearCurrent != Integer.MIN_VALUE ? gearCurrent : gearSelected;
        in.gearKnown = g != Integer.MIN_VALUE;
        in.inPark = g == 4;
        // the cable, as the charge limit reads it; an unplug counts after UNPLUG_MS (a short gap in the plug state is not one)
        long el = SystemClock.elapsedRealtime();
        if (cs.plug == ChargeLimiter.UNKNOWN) {
            in.plugged = AwakeRules.UNKNOWN;
            in.plugNow = AwakeRules.UNKNOWN;
            unpluggedSince = 0;
        } else if (cs.plugged) {
            in.plugged = AwakeRules.YES;
            in.plugNow = AwakeRules.YES;
            unpluggedSince = 0;
        } else {
            if (unpluggedSince == 0) unpluggedSince = el;
            in.plugged = el - unpluggedSince >= UNPLUG_MS ? AwakeRules.NO : AwakeRules.YES;
            in.plugNow = AwakeRules.NO;
        }
        // 0.8.6: for the power-off at the release
        in.speed = speed;
        in.lockSts = watch.lockSts();
        in.doors = watch.doors();
        in.doorOpenedAt = watch.doorOpenedAt();
        in.doorsWatchedFrom = watch.watchedFrom();
        in.doorOpenWhat = watch.openWhat();
        in.charging = !cs.connected ? AwakeRules.UNKNOWN : cs.charging ? AwakeRules.YES : AwakeRules.NO;
        // the live usage mode, as the trip module reads it from the MCU log
        in.usage = trip != null && trip.rules() != null ? trip.rules().usage() : AwakeRules.UM_UNKNOWN;
        // at home: only looked at when it matters (on, in P)
        if ((config.on || config.adbWindowUntil != 0 || rules.holding()) && in.gearKnown && in.inPark && wifi != null) {
            String test = settings.testHome();      // tests only (set over ADB); "" on the car
            home = "yes".equals(test) ? AwakeRules.YES : "no".equals(test) ? AwakeRules.NO
                    : wifi.connectedHome() ? AwakeRules.YES : wifi.homeUnknown() ? AwakeRules.UNKNOWN : AwakeRules.NO;
        }
        in.home = home;
        rules.evaluate(config, in);
        publish();
        boolean want = rules.needsTicks(config);
        if (want && !ticking) {
            ticking = true;
            handler.postDelayed(tick, TICK_MS);
        } else if (!want && ticking) {
            ticking = false;
            handler.removeCallbacks(tick);
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            ticking = false;
            if (!running) return;
            evaluate();
        }
    };

    private void publish() {
        status = rules.status();
        settings.setHoldingNow(rules.holding());
    }

    // ------------------------------------------------------------------ AwakeRules.Host

    @Override public long now() { return System.currentTimeMillis(); }
    @Override public long elapsed() { return SystemClock.elapsedRealtime(); }

    @Override public int bootCount() {
        try { return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1); } catch (RuntimeException e) { return -1; }
    }

    /**
     * Only TRANSMIT_USAGE_MODE = 2, the headlamp switch, Parking Comfort = 0, the climate's power (area 5) and the
     * power-off = 1: anything else is refused here.
     */
    @Override public boolean write(int prop, int value) {
        boolean allowed = (prop == Vhal.TRANSMIT_USAGE_MODE && value == AwakeRules.REQUEST_VALUE) || prop == Vhal.HEADLAMP_SWITCH
                || (prop == Vhal.PARKING_COMFORT && value == 0)
                // 0.8.7: HVAC_POWER_ON, area 5: 0 in a locked, empty car that Carkit holds, 1 once to give it back (ClimateHold)
                || (prop == Vhal.CLIMATE_POWER && (value == 0 || value == 1))
                // 0.8.6: BCM_FUNC_DISPLAY_ONOFF 0x21207170 = 1, the car's own power-off (the control-centre tile "Turn off
                // power?"), proven on the car: mode 2 to 1 within about 7 s. Written once at the end of
                // Carkit's own hold, only when AwakeRules.powerOffBlocker finds every condition met (P, standstill, mode 2,
                // locked, no door opened since the hold began, not charging, not unplugged); never 0, never anything else.
                || (prop == Vhal.POWER_OFF && value == AwakeRules.POWER_OFF_VALUE);
        if (!allowed) {
            log("REFUSED: a write of " + Vhal.name(prop) + " = " + value + " (this function writes only TRANSMIT_USAGE_MODE = 2, the headlamp switch, Parking Comfort = 0, the climate's power and the power-off = 1)");
            return false;
        }
        int area = prop == Vhal.CLIMATE_POWER ? Vhal.CLIMATE_AREA : 0;
        boolean ok = vhal.setInt(prop, value, area);
        log("write " + Vhal.name(prop) + (area == 0 ? "" : " (area " + area + ")") + " = " + value + (ok ? "" : ": NOT handed over (no link to the vehicle service)"));
        return ok;
    }

    @Override public void askAll() {
        log("asking the vehicle service for all its values once (something about the climate is not known)");
        vhal.askAll();
    }

    @Override public int camping() {
        long now = SystemClock.elapsedRealtime();
        if (lastCamping != null && now - lastCampingAt < 1_000) return lastCamping.answer;
        CampingCheck.Result r = CampingCheck.look(context, settings.testCamping());
        if (lastCamping == null || lastCamping.answer != r.answer || !lastCamping.why.equals(r.why)) {
            log("the car's Camping mode: " + (r.answer == AwakeRules.YES ? "ON (" + r.line + ")" : r.answer == AwakeRules.NO ? "not on" : "can't tell: " + r.why));
        }
        lastCamping = r;
        lastCampingAt = now;
        return r.answer;
    }

    @Override public String campingWhy() { return lastCamping == null ? "" : lastCamping.why; }

    @Override public void log(String line) { AppLog.write(PART, line); }

    @Override public void save(AwakeRules.Saved s) { settings.save(s); }

    // ------------------------------------------------------------------ status

    public JSONObject statusJson() {
        JSONObject o = new JSONObject();
        try {
            AwakeRules.Status s = status;
            o.put("on", s.on);
            o.put("mode", s.mode);
            o.put("floorPct", s.floorPct);
            o.put("capHours", s.capHours);
            o.put("state", s.state);
            o.put("why", s.why);
            o.put("since", s.since);
            o.put("until", s.until);
            o.put("lastRequest", s.lastRequest);
            o.put("lastRequestWhy", s.lastRequestWhy);
            o.put("lastAfter", s.lastAfter);
            o.put("line", AwakeRules.line(s, System.currentTimeMillis(), java.util.TimeZone.getDefault()));
            o.put("hold", s.hold);
            o.put("holding", rules != null && rules.holding());
            o.put("homeThisStop", s.homeThisStop);
            o.put("home", s.home);
            o.put("plugged", s.plugged);
            o.put("charging", s.charging);
            o.put("usageMode", s.usage == AwakeRules.UM_UNKNOWN ? JSONObject.NULL : (Object) s.usage);
            o.put("battery", Float.isNaN(s.battery) ? JSONObject.NULL : (Object) (double) s.battery);
            o.put("parkingComfort", s.parkingComfort);
            o.put("legacyParkingComfort", s.legacyParkingComfort);
            o.put("headlamp", s.headlamp);
            o.put("headlampOwed", s.headlampOwed);
            // 0.8.7: the climate in a held car (ClimateHold)
            o.put("climatePower", s.climatePower);
            o.put("driverSeat", s.driverSeat);
            o.put("nap", s.nap);
            o.put("climateOwed", s.climateOwed);
            o.put("climateOffs", s.climateOffs);
            o.put("climateOns", s.climateOns);
            o.put("climateLast", s.climateLast);
            o.put("againAt", s.againAt);
            o.put("dumpPermission", dumpPermission());
            o.put("permissionsMissing", dumpMissing());
            o.put("holds", s.holds);
            o.put("releases", s.releases);
            o.put("requests", s.requests);
            o.put("warnings", s.warnings);
            o.put("ticking", ticking);
            // 0.8.6
            o.put("powerOffAt", s.powerOffAt);
            o.put("powerOffs", s.powerOffs);
            o.put("powerOffWhyNot", s.powerOffWhyNot);
            o.put("lockSts", s.lockSts == CarWatch.LOCK_UNKNOWN ? JSONObject.NULL : (Object) s.lockSts);
            o.put("doors", s.doors == AwakeRules.YES ? "closed" : s.doors == AwakeRules.NO ? "open" : "unknown");
            o.put("speed", Float.isNaN(s.speed) ? JSONObject.NULL : (Object) (double) s.speed);
            o.put("adbWindowUntil", adb == null ? 0 : adb.laptopWindowUntil());
            o.put("windowUntil", s.windowUntil);
        } catch (JSONException ignored) { }
        return o;
    }

    private String doorsText() {
        int d = watch.doors();
        return d == AwakeRules.YES ? "all closed" : d == AwakeRules.NO ? "open (" + watch.openWhat() + ")" : "not known";
    }

    private static String shorten(String line) {
        return line.length() <= 160 ? line : line.substring(0, 160) + "…";
    }
}
