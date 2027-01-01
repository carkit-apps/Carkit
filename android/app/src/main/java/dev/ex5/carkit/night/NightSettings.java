package dev.ex5.carkit.night;

import android.content.Context;
import android.content.SharedPreferences;

import dev.ex5.carkit.profiles.Profiles;
import dev.ex5.carkit.profiles.ScopedPrefs;

/** "Night mode by sunrise and sunset": its switch, offsets and what it wrote last, in the preferences ("night"). */
public final class NightSettings {
    public static final int OFFSET_MAX = 240;
    private final SharedPreferences prefs;

    /** The switch and the offsets are the driver's (0.10.0); what was written last is the car's. */
    public NightSettings(Context context) {
        Profiles.init(context);
        prefs = ScopedPrefs.active(context, "night", Profiles.NIGHT);
    }

    public NightSettings(Context context, int profile) { prefs = ScopedPrefs.of(context, "night", Profiles.NIGHT, profile); }

    public NightRules.Config config() {
        NightRules.Config c = new NightRules.Config();
        c.on = prefs.getBoolean("on", false);
        c.dayOffsetMin = prefs.getInt("dayOffsetMin", 0);
        c.nightOffsetMin = prefs.getInt("nightOffsetMin", 0);
        return c;
    }

    public void setOn(boolean on) { prefs.edit().putBoolean("on", on).commit(); }
    public void setDayOffsetMin(int min) { prefs.edit().putInt("dayOffsetMin", clamp(min)).commit(); }
    public void setNightOffsetMin(int min) { prefs.edit().putInt("nightOffsetMin", clamp(min)).commit(); }

    private static int clamp(int min) { return Math.max(-OFFSET_MAX, Math.min(OFFSET_MAX, min)); }

    public NightRules.Saved saved() {
        NightRules.Saved s = new NightRules.Saved();
        s.lastDay = prefs.getInt("lastDay", NightRules.UNKNOWN);
        s.lastNight = prefs.getInt("lastNight", NightRules.UNKNOWN);
        s.stopped = prefs.getBoolean("stopped", false);
        s.stopWhy = prefs.getString("stopWhy", "");
        return s;
    }

    public void save(NightRules.Saved s) {
        prefs.edit().putInt("lastDay", s.lastDay).putInt("lastNight", s.lastNight).putBoolean("stopped", s.stopped)
                .putString("stopWhy", s.stopWhy == null ? "" : s.stopWhy).apply();
    }

    public long alarmAt() { return prefs.getLong("alarmAt", 0); }
    public void setAlarmAt(long at) { prefs.edit().putLong("alarmAt", at).apply(); }
}
