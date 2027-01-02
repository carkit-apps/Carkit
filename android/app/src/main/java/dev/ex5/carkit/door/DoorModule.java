package dev.ex5.carkit.door;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.SystemClock;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.ex5.carkit.charge.ChargeLimitModule;
import dev.ex5.carkit.charge.ChargeLimiter;
import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.Module;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;
import dev.ex5.carkit.vhal.VhalClient;

/**
 * 0.6.1, "Stop charging when a door opens" inside the service: the doors into DoorRules, the charge limit's state
 * alongside, a door that counts into "Stop charging".
 *
 * 0.6.2: the doors come from the EX5's own door signal, CAR_STATE (0x214174A3) and, for the boot, TRUNK_STATUS
 * (0x214073BC); DOOR_POS only as a fallback (see DoorRules). Both new properties are logged raw on every change, and
 * every change of every property with a door area (Android's area type DOOR, 0x06000000) is still logged as in 0.6.1.
 *
 * The initial value: CAR_STATE is sent only when a door (or a light, a mirror) changes, so the doors' state at the
 * start has to be asked for. The vehicle service has no call to read one property; its "send all current values" is
 * the read, and VhalClient makes it at every connection. If no CAR_STATE value has come ASK_AFTER_MS after a
 * connection, this module asks once more and logs it; if there is still none, it says that the first change will be
 * taken as the doors' state, not as an opening.
 */
public final class DoorModule implements Module, DoorRules.Host {
    public static final String ACTION_SETTINGS = "dev.ex5.carkit.door.SETTINGS";
    private static final String PART = "door";
    static final long ASK_AFTER_MS = 8_000, GIVE_UP_AFTER_MS = 30_000;

    private final Handler handler;
    private final VhalClient vhal;
    private final ChargeLimitModule charge;
    private final DoorSettings settings;
    private DoorRules rules;
    private final Map<Long, String> lastRaw = new HashMap<>();
    /** A new number at each connection, so that the delayed checks of an old one do nothing. */
    private int connection;
    private boolean carStateSinceConnect, trunkSinceConnect;
    private String carStateRaw = "", trunkRaw = "";

    public DoorModule(Context context, Handler handler, VhalClient vhal, ChargeLimitModule charge) {
        this.handler = handler;
        this.vhal = vhal;
        this.charge = charge;
        this.settings = new DoorSettings(context);
    }

    @Override public void start() {
        rules = new DoorRules(this, settings.config(), settings.base());
        charge.onResume(() -> rules.onResume());
        DoorRules.Config c = settings.config();
        AppLog.write(PART, "started: \"Stop charging when a door opens\" " + (c.on ? "on" : "off") + ", doors " + doorsText(c.doors) + ", after " + c.minGainPct
                + " %; doors from 0x214174a3 (carState) and the boot also from 0x214073bc (trunkStatus), DOOR_POS only if it ever reads above 0");
    }

    @Override public void stop() { connection++; }

    @Override public void onVhalConnected() {
        final int c = ++connection;
        carStateSinceConnect = false;
        trunkSinceConnect = false;
        handler.postDelayed(() -> {
            if (c != connection || carStateSinceConnect) return;
            AppLog.write(PART, "no value of 0x214174a3 (carState) since the connection " + (ASK_AFTER_MS / 1000)
                    + " s ago: asking the car for all current values once more (it sends this one only when a door changes)");
            if (vhal != null) vhal.askAll();
        }, ASK_AFTER_MS);
        handler.postDelayed(() -> {
            if (c != connection) return;
            if (!carStateSinceConnect) {
                AppLog.write(PART, "still no value of 0x214174a3 (carState) " + (GIVE_UP_AFTER_MS / 1000)
                        + " s after the connection: the doors are unknown until one changes, and that first change is taken as their state, not as an opening");
            }
            if (!trunkSinceConnect) AppLog.write(PART, "no value of 0x214073bc (trunkStatus) since the connection; the boot comes from carState alone until it does");
        }, GIVE_UP_AFTER_MS);
    }

    @Override public void onVhalDisconnected(String why) { connection++; lastRaw.clear(); }

    @Override public void onValues(List<Proto.PropValue> values) {
        ChargeLimiter.Status s = charge.status();
        rules.onCharge(s.plugged, s.charging, s.soc, SystemClock.elapsedRealtime());
        for (Proto.PropValue v : values) {
            boolean doorArea = (v.prop & 0x0F000000) == 0x06000000;
            boolean ours = v.prop == Vhal.CAR_STATE || v.prop == Vhal.TRUNK_STATUS;
            if (!doorArea && !ours) continue;
            String text = v.ints + (v.floats.isEmpty() ? "" : " " + v.floats) + (v.status != 0 ? " status " + v.status : "");
            long key = ((long) v.prop << 32) | (v.areaId & 0xFFFFFFFFL);
            String was = lastRaw.put(key, text);
            if (!text.equals(was)) {
                AppLog.write(PART, "car: 0x" + Integer.toHexString(v.prop) + " (" + Vhal.name(v.prop) + ")"
                        + (ours && v.areaId == 0 ? "" : " area 0x" + Integer.toHexString(v.areaId))
                        + " = " + text + (was == null ? " (first value)" : " (was " + was + ")"));
            }
            if (v.prop == Vhal.CAR_STATE) {
                carStateSinceConnect = true;
                carStateRaw = text;
                int[] a = null;
                if (v.status == 0 && v.hasInt()) {
                    a = new int[v.ints.size()];
                    for (int i = 0; i < a.length; i++) a[i] = v.ints.get(i);
                }
                rules.onCarState(a);
            } else if (v.prop == Vhal.TRUNK_STATUS) {
                trunkSinceConnect = true;
                trunkRaw = text;
                rules.onTrunk(v.status == 0 && v.hasInt() ? v.ints.get(0) : -1);
            } else if (v.prop == Vhal.DOOR_POS && v.hasInt() && v.status == 0) {
                rules.onDoorPos(v.areaId, v.ints.get(0));
            }
        }
    }

    @Override public boolean onCommand(Intent intent) {
        if (!ACTION_SETTINGS.equals(intent.getAction())) return false;
        DoorRules.Config c = settings.config();
        rules.setConfig(c);
        AppLog.write(PART, "setting: \"Stop charging when a door opens\" " + (c.on ? "on" : "off") + ", doors " + doorsText(c.doors) + ", after " + c.minGainPct + " % gained");
        return true;
    }

    @Override public void log(String line) { AppLog.write(PART, line.startsWith("door rule: ") ? line.substring(11) : line); }
    @Override public String stopCharging(String who) {
        String r = charge.manualStop(who, true, SystemClock.elapsedRealtime());
        return r == null ? "waiting for the car" : r;
    }
    @Override public void saveBase(float soc) { settings.setBase(soc); }

    public static String doorsText(int mask) {
        StringBuilder b = new StringBuilder();
        for (int d : new int[] { DoorRules.DOOR_DRIVER, DoorRules.DOOR_PASSENGER, DoorRules.DOOR_REAR_LEFT, DoorRules.DOOR_REAR_RIGHT, DoorRules.DOOR_BOOT }) {
            if ((mask & d) == 0) continue;
            if (b.length() > 0) b.append(", ");
            b.append(DoorRules.name(d, 0));
        }
        return b.length() == 0 ? "none" : b.toString();
    }

    public JSONObject statusJson() throws JSONException {
        DoorRules.Config c = settings.config();
        JSONObject o = new JSONObject();
        o.put("on", c.on);
        o.put("doors", c.doors);
        o.put("doorsText", doorsText(c.doors));
        o.put("minGainPct", c.minGainPct);
        float b = rules == null ? Float.NaN : rules.base();
        o.put("base", Float.isNaN(b) ? JSONObject.NULL : (Object) (double) b);
        o.put("seen", rules == null ? "" : rules.doorsText());
        o.put("stops", rules == null ? 0 : rules.stops());
        o.put("lastAction", rules == null ? "" : rules.lastAction());
        // 0.6.2
        o.put("carState", carStateRaw);
        o.put("trunkStatus", trunkRaw);
        o.put("carStateValues", rules == null ? 0 : rules.carStateValues());
        o.put("trunkValues", rules == null ? 0 : rules.trunkValues());
        o.put("doorPosInUse", rules != null && rules.doorPosInUse());
        return o;
    }
}
