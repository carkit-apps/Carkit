package dev.ex5.carkit.door;

import android.content.Context;
import android.content.SharedPreferences;

/** 0.6.1, "Stop charging when a door opens": the switch (off by default), the doors, the gain; in the preferences ("door"). */
public final class DoorSettings {
    private final SharedPreferences prefs;

    public DoorSettings(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences("door", Context.MODE_PRIVATE);
        migrate(prefs);
    }

    /**
     * 0.7.0: the doors' default became the driver's and the front passenger's (was the driver's only). A car that kept
     * the old default (saved as the driver's door alone) gets the new one, once (key "doorsDefault2").
     */
    static void migrate(SharedPreferences prefs) {
        if (prefs.contains("doorsDefault2")) return;
        SharedPreferences.Editor e = prefs.edit();
        if (prefs.getInt("doors", -1) == DoorRules.DOOR_DRIVER) e.putInt("doors", DEFAULT_DOORS);
        e.putBoolean("doorsDefault2", true).apply();
    }

    public static final int DEFAULT_DOORS = DoorRules.DOOR_DRIVER | DoorRules.DOOR_PASSENGER;

    public DoorRules.Config config() {
        DoorRules.Config c = new DoorRules.Config();
        c.on = prefs.getBoolean("on", false);
        c.doors = prefs.getInt("doors", DEFAULT_DOORS) & 31;
        c.minGainPct = Math.max(0f, Math.min(DoorRules.GAIN_MAX, prefs.getFloat("minGainPct", DoorRules.GAIN_DEFAULT)));
        return c;
    }

    public void setOn(boolean on) { prefs.edit().putBoolean("on", on).apply(); }
    public void setDoors(int mask) { prefs.edit().putInt("doors", mask & 31).apply(); }
    public void setMinGainPct(float pct) { prefs.edit().putFloat("minGainPct", Math.max(0f, Math.min(DoorRules.GAIN_MAX, pct))).apply(); }

    public float base() { return prefs.getFloat("base", Float.NaN); }
    public void setBase(float v) { prefs.edit().putFloat("base", v).apply(); }
}
