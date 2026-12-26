package dev.ex5.carkit.unlock;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.SystemClock;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;

import dev.ex5.carkit.charge.ChargeLimitModule;
import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.Module;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;

/**
 * 0.6.1, "Unlock again to stop charging" (0.8.0: "Press unlock twice on the key") inside the service: the MCU's text log
 * (VHAL 0x2110801F) into UnlockDetector, its LockSts and the door locks into UnlockRules, and two presses in a row into
 * the charge limit's "Stop charging". On by default.
 * Switched off, the MCU log is not even looked at. Not yet seen to stop a charge on the car: tried once,
 * the presses were seen but the lock was read from a property this car never sends; mended in 0.8.0. 0.8.7:
 * judged by the press's own line, after a lock was counted as a press.
 */
public final class UnlockModule implements Module, UnlockDetector.Host, UnlockRules.Host {
    public static final String ACTION_SETTINGS = "dev.ex5.carkit.unlock.SETTINGS";
    private static final String PART = "unlock";

    private final Context context;
    private final Handler handler;
    private final ChargeLimitModule charge;
    private final UnlockSettings settings;
    private UnlockDetector detector;
    private UnlockRules rules;
    private boolean on, running;
    private long mcuUpdates;
    private volatile long lastPressAt;     // wall ms

    public UnlockModule(Context context, Handler handler, ChargeLimitModule charge) {
        this.context = context.getApplicationContext();
        this.handler = handler;
        this.charge = charge;
        this.settings = new UnlockSettings(context);
    }

    @Override public void start() {
        running = true;
        detector = new UnlockDetector(this, settings.detector());
        rules = new UnlockRules(this, settings.rules());
        on = settings.on();
        AppLog.write(PART, "started: \"Unlock again to stop charging\" " + (on ? "on" : "off"));
    }

    @Override public void stop() { running = false; }
    @Override public void onVhalConnected() { }
    @Override public void onVhalDisconnected(String why) { if (rules != null) rules.onDisconnected(); }

    @Override public void onValues(List<Proto.PropValue> values) {
        for (Proto.PropValue v : values) {
            if (v.prop == Vhal.DOOR_LOCK && v.hasInt()) {
                rules.onDoorLock(v.areaId, v.ints.get(0), v.timestamp);
            } else if (v.prop == Vhal.MCU_LOG && on) {
                mcuUpdates++;
                detector.feed(v.string, SystemClock.elapsedRealtime());
                if (detector.lastLockSts() != Integer.MIN_VALUE) rules.onLockSts(detector.lastLockSts());
            }
        }
    }

    @Override public boolean onCommand(Intent intent) {
        if (!ACTION_SETTINGS.equals(intent.getAction())) return false;
        boolean was = on;
        on = settings.on();
        detector.setConfig(settings.detector());
        rules.setConfig(settings.rules());
        if (was != on) AppLog.write(PART, "setting: \"Unlock again to stop charging\" " + (on ? "on" : "off"));
        UnlockDetector.Config d = settings.detector();
        AppLog.write(PART, "settings: marker A " + d.markerA + ", marker B " + d.markerB + ", pair " + d.pairMs + " ms, debounce " + d.debounceMs
                + " ms, second press within " + settings.rules().windowMs + " ms, each press judged by its own line, LockSts unlocked = " + settings.rules().lockStsUnlocked);
        return true;
    }

    // ------------------------------------------------------------------ hosts

    @Override public void log(String line) { AppLog.write(PART, line.startsWith("unlock: ") ? line.substring(8) : line); }

    @Override public void press(UnlockDetector.Press p) {
        lastPressAt = System.currentTimeMillis();
        rules.onPress(p);
    }

    @Override public long elapsed() { return SystemClock.elapsedRealtime(); }

    @Override public String stopCharging(String who) {
        String r = charge.manualStop(who, true, SystemClock.elapsedRealtime());
        return r == null ? "waiting for the car" : r;
    }

    public JSONObject statusJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("on", on);
        o.put("mcuUpdates", mcuUpdates);
        o.put("candidates", detector == null ? 0 : detector.candidates());
        o.put("presses", detector == null ? 0 : detector.presses());
        o.put("lastPressAt", lastPressAt);
        o.put("acted", rules == null ? 0 : rules.acted());
        Boolean u = rules == null ? null : rules.unlocked();
        o.put("unlocked", u == null ? JSONObject.NULL : (Object) u);
        o.put("lastAction", rules == null ? "" : rules.lastAction());
        UnlockDetector.Config d = settings.detector();
        o.put("markerA", d.markerA);
        o.put("markerB", d.markerB);
        o.put("pairMs", d.pairMs);
        o.put("debounceMs", d.debounceMs);
        o.put("windowMs", settings.rules().windowMs);
        o.put("count", rules == null ? 0 : rules.count());
        o.put("lockStsUnlocked", settings.rules().lockStsUnlocked);
        return o;
    }
}
