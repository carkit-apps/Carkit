package dev.ex5.carkit.trip;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.Module;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.TripSignal;
import dev.ex5.carkit.vhal.Vhal;
import dev.ex5.carkit.vhal.VhalClient;

/**
 * "End a trip when the car turns off" inside the service (0.6.7; 0.6.8: the usage mode from the MCU log, Carkit's own
 * "This drive"; 0.11.5: the trip computer's own "new Current Trip" (TripSignal), never the Tripmeter): the MCU's usage mode, the gear and the
 * two trips into TripRules, its timers on the service's handler, its request through TripSignal on a thread of its own. The trip values are logged at their first
 * value, a change of status and when they go down; the usage mode at each change.
 */
public final class TripModule implements Module, TripRules.Host {
    public static final String ACTION_SETTINGS = "dev.ex5.carkit.trip.SETTINGS";
    public static final String ACTION_NOW = "dev.ex5.carkit.trip.NOW";
    public static final String EXTRA_WHO = "who";
    private static final String PART = "trip";

    private final Context context;
    private final Handler handler;
    private final VhalClient vhal;
    private final TripSettings settings;
    private TripRules rules;
    private final Map<String, Runnable> timers = new HashMap<>();
    private final Map<Long, String> lastRaw = new HashMap<>();
    private final Map<Long, Float> lastNum = new HashMap<>();
    private String lastNow = "";
    private long lastNowAt;
    private int autoResetOption = TripRules.UNKNOWN;
    private final McuUsage mcu = new McuUsage();
    private final UsageCheck usageCheck = new UsageCheck(l -> AppLog.write(PART, l));
    private int mcuUsageLines;

    public TripModule(Context context, Handler handler, VhalClient vhal) {
        this.context = context;
        this.handler = handler;
        this.vhal = vhal;
        this.settings = new TripSettings(context);
    }

    @Override public void start() {
        String migrated = settings.migrate();
        if (migrated != null) AppLog.write(PART, migrated);
        TripRules.Config c = settings.config();
        rules = new TripRules(this, c, settings.saved());
        AppLog.write(PART, "started: \"End a trip when the car turns off\" " + (c.on ? "ON" : "off") + ", a switch-off counts after "
                + (c.offMinMs / 1000) + " s; usage mode from the MCU log; when on, a new Current Trip at each drive start (TripRstReq 3); the Tripmeter is never written");
        rules.start();
    }

    @Override public void stop() {
        if (rules != null) rules.stop();
        for (Runnable r : timers.values()) handler.removeCallbacks(r);
        timers.clear();
    }

    @Override public void onVhalConnected() { rules.onConnected(); }

    @Override public void onVhalDisconnected(String why) {
        lastRaw.clear();
        lastNum.clear();
        mcu.forget();
        usageCheck.onDisconnected();
        rules.onDisconnected();
    }

    @Override public void onValues(List<Proto.PropValue> values) {
        for (Proto.PropValue v : values) {
            if (v.prop == Vhal.MCU_LOG) {
                long now = System.currentTimeMillis();
                java.util.TimeZone zone = java.util.TimeZone.getDefault();
                List<McuUsage.Event> events = mcu.feed(v.string);
                int lastDriving = -1;        // an MCU count older than a later "driving" line in the same window is of a stop that ended
                for (int i = 0; i < events.size(); i++) if (events.get(i).um == McuUsage.DRIVING) lastDriving = i;
                for (int i = 0; i < events.size(); i++) {
                    McuUsage.Event e = events.get(i);
                    mcuUsageLines++;
                    long at = e.at(now, zone);
                    rules.onUsage(e.um, e.source, at);
                    usageCheck.onMcu(e.um, android.os.SystemClock.elapsedRealtime());
                    if (e.offSec >= 0 && i > lastDriving) rules.onMcuOff(e.um, e.offSec, e.ntt, at);
                }
            } else if (v.prop == Vhal.CURRENT_GEAR && v.hasInt() && v.status == 0) {
                rules.onGear(v.ints.get(0));
            } else if (v.prop == Vhal.USAGE_MODE && v.hasInt()) {
                usageCheck.onService(v.ints.get(0), v.status, android.os.SystemClock.elapsedRealtime());     // logged beside the MCU log, not used
            } else if (v.prop == Vhal.TRIP_DISTANCE && (v.areaId == Vhal.TRIP_AREA_SUBTOTAL || v.areaId == Vhal.TRIP_AREA_CURRENT)) {
                float f = v.asFloat();
                raw(v, Float.isNaN(f) ? "?" : String.format(java.util.Locale.US, "%.1f km", f));
                rules.onTrip(true, v.areaId, f, v.status);
            } else if (v.prop == Vhal.TRIP_DURATION && (v.areaId == Vhal.TRIP_AREA_SUBTOTAL || v.areaId == Vhal.TRIP_AREA_CURRENT)) {
                float f = v.hasInt() ? v.ints.get(0) : v.asFloat();
                raw(v, Float.isNaN(f) ? "?" : ((int) f / 60) + " min");
                rules.onTrip(false, v.areaId, f, v.status);
            } else if (v.prop == Vhal.TRIP_FUNC_RESET || v.prop == Vhal.TRIP_AUTO_RESET_OPTION) {
                if (v.prop == Vhal.TRIP_AUTO_RESET_OPTION && v.hasInt() && v.status == 0) {
                    autoResetOption = v.ints.get(0);
                    rules.onOption(autoResetOption);
                }
                raw(v, v.ints.toString());
            }
        }
    }

    /**
     * One line per change of what is shown (status included). The trips' distance and time only at their first value,
     * a change of status, and when they go DOWN (a new trip, or a Subtotal reset): not every 100 m of a drive.
     */
    private void raw(Proto.PropValue v, String shown) {
        String text = shown + (v.status != 0 ? " status " + v.status + (v.status == 1 ? " (unavailable)" : v.status == 2 ? " (error)" : "") : "");
        long key = ((long) v.prop << 32) | (v.areaId & 0xFFFFFFFFL);
        String was = lastRaw.get(key);
        if (text.equals(was)) return;
        if (v.prop == Vhal.TRIP_DISTANCE || v.prop == Vhal.TRIP_DURATION) {
            float now = v.hasInt() ? v.ints.get(0) : v.asFloat();
            Float before = lastNum.get(key);
            boolean sameStatus = was != null && (v.status != 0) == was.contains(" status ");
            lastNum.put(key, now);
            if (sameStatus && v.status == 0 && before != null && !Float.isNaN(now) && now >= before) {
                lastRaw.put(key, text);
                return;
            }
        }
        lastRaw.put(key, text);
        String area = v.prop == Vhal.TRIP_DISTANCE || v.prop == Vhal.TRIP_DURATION
                ? (v.areaId == Vhal.TRIP_AREA_CURRENT ? " Current Trip" : " Tripmeter") : "";
        AppLog.write(PART, "car: 0x" + Integer.toHexString(v.prop) + " (" + Vhal.name(v.prop) + area + ") = " + text + (was == null ? " (first value)" : " (was " + was + ")"));
    }

    @Override public boolean onCommand(Intent intent) {
        String a = intent.getAction();
        if (ACTION_SETTINGS.equals(a)) {
            TripRules.Config c = settings.config();
            rules.setConfig(c);
            AppLog.write(PART, "setting: \"End a trip when the car turns off\" " + (c.on ? "ON" : "off") + ", a switch-off counts after "
                    + (c.offMinMs / 1000) + " s");
            return true;
        }
        if (ACTION_NOW.equals(a)) {
            String who = intent.getStringExtra(EXTRA_WHO);
            String r = rules.newTripNow(who == null ? "New trip now" : who);
            if (TripRules.IGNORED.equals(r)) return true;      // a second tap within 2 s: nothing, not logged (0.7.2)
            lastNow = r;
            lastNowAt = System.currentTimeMillis();
            // 0.7.2: TripRules logs its own line (before, this logged it a second time, nested)
            return true;
        }
        return false;
    }

    // ---- TripRules.Host

    @Override public long now() { return System.currentTimeMillis(); }

    @Override public void later(String timer, long delayMs) {
        cancel(timer);
        Runnable r = () -> {
            timers.remove(timer);
            rules.onTimer(timer);
        };
        timers.put(timer, r);
        handler.postDelayed(r, delayMs);
    }

    @Override public void cancel(String timer) {
        Runnable r = timers.remove(timer);
        if (r != null) handler.removeCallbacks(r);
    }

    @Override public void log(String line) { AppLog.write(PART, line); }

    /**
     * TRIP_FUNC_AUTO_RESET_OPTION, 0..3: only to put back what a version up to 0.11.4 left changed (never TRIP_FUNC_RESET, the Tripmeter).
     * Over the vehicle service (gRPC, 127.0.0.1:40004), which hands it to the same HAL onSetProperty as the stock app
     * (checked on the car once the id was right, see Vhal.TRIP_AUTO_RESET_OPTION). The stock app's own way,
     * CarPropertyManager through car_service, needs android.car.permission.CAR_VENDOR_EXTENSION (signature|privileged;
     * AutoEnergy runs as uid system): neither Carkit nor the ADB shell has it. The service answers OK even for a write it
     * drops, so what the car took shows only in the property's next value ("car: 0x214072a9 ... (was ...)" in the log).
     */
    @Override public boolean writeOption(int value) {
        if (value < 0 || value > 3) return false;
        return vhal.setInt(TripRules.TRIP_FUNC_AUTO_RESET_OPTION, value);
    }

    /** 0.11.5: a new Current Trip, on a thread of its own (up to 6 s); the answer back on the service's handler. */
    @Override public void resetCurrentTrip() {
        Thread t = new Thread(() -> {
            String error = TripSignal.resetCurrentTrip("127.0.0.1");
            handler.post(() -> { if (rules != null) rules.onResetAnswer(error); });
        }, "trip-signal");
        t.setDaemon(true);
        t.start();
    }

    @Override public void askAll() { vhal.askAll(); }

    @Override public void save(TripRules.Saved s) { settings.save(s); }

    // ---- status

    public TripRules rules() { return rules; }
    public String lastNow() { return lastNow; }

    public JSONObject statusJson() throws JSONException {
        TripRules.Config c = settings.config();
        JSONObject o = new JSONObject();
        o.put("on", c.on);
        o.put("offMinSec", c.offMinMs / 1000);
        if (rules == null) return o;
        TripRules.Saved s = rules.saved();
        int u = rules.usage();
        o.put("usage", u == TripRules.UNKNOWN ? JSONObject.NULL : u);
        o.put("usageText", TripRules.usageText(u));
        o.put("usageFrom", rules.usageFrom());
        o.put("mcuUsageLines", mcuUsageLines);
        o.put("serviceUsage", usageCheck.raw());
        o.put("usageWarnings", usageCheck.warnings());
        Boolean carOn = rules.carOn();
        o.put("carOn", carOn == null ? JSONObject.NULL : carOn);
        o.put("gear", rules.gear() == TripRules.UNKNOWN ? JSONObject.NULL : rules.gear());
        o.put("offSince", rules.offSince());
        o.put("owed", s.owed);
        o.put("owedAt", s.owedAt);
        o.put("owedWhy", s.owedWhy);
        o.put("tripNumber", rules.tripNumber());
        o.put("resetPlanned", rules.resetPlanned());
        o.put("checking", rules.checking());
        o.put("currentKm", num(rules.currentKm()));
        o.put("currentS", rules.currentS() == TripRules.UNKNOWN ? JSONObject.NULL : rules.currentS());
        o.put("tripmeterKm", num(rules.tripmeterKm()));
        o.put("tripmeterS", rules.tripmeterS() == TripRules.UNKNOWN ? JSONObject.NULL : rules.tripmeterS());
        o.put("autoResetOption", autoResetOption == TripRules.UNKNOWN ? JSONObject.NULL : autoResetOption);
        o.put("restoreOwed", s.restoreOwed == TripRules.UNKNOWN ? JSONObject.NULL : s.restoreOwed);
        o.put("driveSince", s.driveSince);
        o.put("driveKm", num(s.driveKm));
        o.put("driveS", s.driveS);
        o.put("lastDrivingAt", s.lastDrivingAt);
        o.put("lastNewTripAt", s.lastNewTripAt);
        o.put("lastResult", s.lastResult);
        o.put("lastResultAt", s.lastResultAt);
        o.put("lastNow", lastNow);
        o.put("lastNowAt", lastNowAt);
        o.put("flips", s.flips);
        o.put("confirmed", s.confirmed);
        o.put("notConfirmed", s.notConfirmed);
        o.put("skipped", s.skipped);
        o.put("lastAlive", s.lastAlive);
        return o;
    }

    private static Object num(float f) { return Float.isNaN(f) ? JSONObject.NULL : (Object) (Math.round(f * 10) / 10.0); }
}
