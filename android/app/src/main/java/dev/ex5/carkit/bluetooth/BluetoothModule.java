package dev.ex5.carkit.bluetooth;

import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.SystemClock;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;

import dev.ex5.carkit.comfort.ComfortCar;
import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.Module;
import dev.ex5.carkit.vhal.Proto;

/** 0.12.0: "Bluetooth off when you have left the car" inside the service (BluetoothRules says when). */
public final class BluetoothModule implements Module, BluetoothRules.Host {
    public static final String ACTION_SETTINGS = "dev.ex5.carkit.bluetooth.SETTINGS";
    private static final String PART = "bluetooth";
    private static final long TICK_MS = 2_000;

    private final Context context;
    private final Handler handler;
    private final SharedPreferences prefs;
    private final ComfortCar car = new ComfortCar();
    private BluetoothRules rules;
    private BroadcastReceiver receiver;
    private boolean running, connected, ticking;

    public BluetoothModule(Context context, Handler handler) {
        this.context = context.getApplicationContext();
        this.handler = handler;
        this.prefs = prefs(context);
    }

    private static SharedPreferences prefs(Context c) { return c.getApplicationContext().getSharedPreferences("bluetooth", Context.MODE_PRIVATE); }
    public static boolean on(Context c) { return prefs(c).getBoolean("offWhenLeft", true); }
    public static void setOn(Context c, boolean on) { prefs(c).edit().putBoolean("offWhenLeft", on).commit(); }

    @Override public void start() {
        running = true;
        rules = new BluetoothRules(this, prefs.getBoolean("owed", false));
        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) { if (running) evaluate(); }
        };
        try { context.registerReceiver(receiver, new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), null, handler); } catch (RuntimeException e) { receiver = null; }
        log("started: \"Bluetooth off when you have left the car\" " + (on(context) ? "ON" : "off") + (rules.owed() ? "; Carkit switched it off and switches it on again" : ""));
        evaluate();
    }

    @Override public void stop() {
        running = false;
        ticking = false;
        handler.removeCallbacks(tick);
        if (receiver != null) { try { context.unregisterReceiver(receiver); } catch (RuntimeException ignored) { } }
    }

    @Override public void onVhalConnected() { connected = true; evaluate(); }

    @Override public void onVhalDisconnected(String why) {
        connected = false;
        car.onDisconnected();
        evaluate();
    }

    @Override public void onValues(List<Proto.PropValue> values) {
        boolean any = false;
        long now = System.currentTimeMillis(), el = SystemClock.elapsedRealtime();
        for (Proto.PropValue v : values) any |= car.feed(v, now, el);
        if (any) evaluate();
    }

    @Override public boolean onCommand(Intent intent) {
        if (!ACTION_SETTINGS.equals(intent.getAction())) return false;
        log("setting: \"Bluetooth off when you have left the car\" " + (on(context) ? "ON" : "off"));
        evaluate();
        return true;
    }

    private void evaluate() {
        if (!running) return;
        rules.evaluate(on(context), adapterOn(), car.leave(connected, false, SystemClock.elapsedRealtime()));
        boolean want = rules.needsTicks();
        if (want && !ticking) {
            ticking = true;
            handler.postDelayed(tick, TICK_MS);
        } else if (!want && ticking) {
            ticking = false;
            handler.removeCallbacks(tick);
        }
    }

    private final Runnable tick = () -> { ticking = false; evaluate(); };

    private static boolean adapterOn() {
        try {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            return a != null && a.isEnabled();
        } catch (RuntimeException e) { return false; }
    }

    @Override public long elapsed() { return SystemClock.elapsedRealtime(); }

    @Override public boolean bluetooth(boolean on) {
        try {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            return a != null && (on ? a.enable() : a.disable());
        } catch (RuntimeException e) {
            log("Bluetooth can't be switched: " + e);
            return false;
        }
    }

    @Override public void owed(boolean owed) { prefs.edit().putBoolean("owed", owed).commit(); }
    @Override public void log(String line) { AppLog.write(PART, line); }

    public JSONObject statusJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("on", on(context));
            o.put("bluetooth", adapterOn());
            o.put("offByCarkit", rules != null && rules.owed());
            o.put("why", rules == null ? "" : rules.why());
        } catch (JSONException ignored) { }
        return o;
    }
}
