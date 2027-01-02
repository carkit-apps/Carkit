package dev.ex5.carkit.charge;

import android.content.Context;
import android.content.SharedPreferences;

/** The charge limit's settings and what it must remember across restarts, in the app's preferences ("charge"). */
public final class ChargeSettings {
    public static final int LIMIT_MIN = 50, LIMIT_MAX = 100, LIMIT_DEFAULT = 98;
    public static final int FULL_DAYS_DEFAULT = 30, FULL_DAYS_MAX = 365;

    private final SharedPreferences prefs;

    public ChargeSettings(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences("charge", Context.MODE_PRIVATE);
        keepOlderDefault(context.getApplicationContext());
    }

    private static volatile boolean defaultSettled;

    /** 0.10.0: the limit is off on a new install. Until then it was on unless switched off, so an updated Carkit keeps it on. */
    private void keepOlderDefault(Context c) {
        if (defaultSettled) return;
        if (!prefs.contains("enabled")) {
            boolean updated;
            try {
                android.content.pm.PackageInfo i = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
                updated = i.firstInstallTime != i.lastUpdateTime;
            } catch (android.content.pm.PackageManager.NameNotFoundException e) { updated = !prefs.getAll().isEmpty(); }
            prefs.edit().putBoolean("enabled", updated).commit();
        }
        defaultSettled = true;
    }

    public ChargeLimiter.Config config() {
        ChargeLimiter.Config c = new ChargeLimiter.Config();
        c.enabled = prefs.getBoolean("enabled", false);
        c.limitPct = clamp(prefs.getInt("limitPct", LIMIT_DEFAULT), LIMIT_MIN, LIMIT_MAX);
        c.fullEveryDays = clamp(prefs.getInt("fullEveryDays", FULL_DAYS_DEFAULT), 0, FULL_DAYS_MAX);
        c.fullNext = prefs.getBoolean("fullNext", false);
        c.sendStop = prefs.getBoolean("sendStop", true);     // 0.7.0: on by default (the stop works on the car); off = test mode
        return c;
    }

    public void setEnabled(boolean on) { prefs.edit().putBoolean("enabled", on).apply(); }
    public void setLimitPct(int pct) { prefs.edit().putInt("limitPct", clamp(pct, LIMIT_MIN, LIMIT_MAX)).apply(); }
    public void setFullEveryDays(int days) { prefs.edit().putInt("fullEveryDays", clamp(days, 0, FULL_DAYS_MAX)).apply(); }
    public void setFullNext(boolean on) { prefs.edit().putBoolean("fullNext", on).apply(); }
    public void setSendStop(boolean on) { prefs.edit().putBoolean("sendStop", on).apply(); }

    /** 0.7.4: "Charging icon in the top bar" (the charging notification, which on Flyme shows as a top-bar icon): while plugged in, it shows charging and stops or starts it (on by default). */
    public boolean noticeOn() { return prefs.getBoolean("noticeOn", true); }
    public void setNoticeOn(boolean on) { prefs.edit().putBoolean("noticeOn", on).apply(); }

    /**
     * 0.7.2: the battery capacity is the car's own figure, no longer a setting. Removes the old
     * "packKwh" preference (0.1.0 to 0.7.1, 60.22 kWh unless changed) once; returns what it held, NaN when it was not
     * there (nothing to do).
     */
    public float dropOldPack() {
        if (!prefs.contains("packKwh")) return Float.NaN;
        float was;
        try { was = prefs.getFloat("packKwh", Float.NaN); } catch (ClassCastException e) { was = Float.NaN; }
        prefs.edit().remove("packKwh").apply();
        return Float.isNaN(was) ? 0f : was;
    }

    /**
     * The battery health record's last capacity, "57.14" (kWh), "" = none yet: a copy of BatteryLog's last entry, kept
     * here so that the Home Assistant bridge, which watches this file, hands a new entry on at once.
     */
    public String healthLast() { return prefs.getString("healthLast", ""); }
    public void setHealthLast(String kwh) { prefs.edit().putString("healthLast", kwh == null ? "" : kwh).apply(); }

    public ChargeLimiter.Saved saved() {
        ChargeLimiter.Saved s = new ChargeLimiter.Saved();
        s.baselineAt = prefs.getLong("baselineAt", 0);
        s.lastFullAt = prefs.getLong("lastFullAt", 0);
        s.stopAt = prefs.getLong("stopAt", 0);
        s.stopSoc = prefs.getFloat("stopSoc", 0);
        s.exempt = prefs.getString("exempt", "");
        s.peakSoc = prefs.getFloat("peakSoc", Float.NaN);
        s.stops = prefs.getInt("stops", s.stopAt != 0 ? 1 : 0);
        s.manualStopAt = prefs.getLong("manualStopAt", 0);
        s.manualStopSoc = prefs.getFloat("manualStopSoc", Float.NaN);
        s.manualStopBy = prefs.getString("manualStopBy", "");
        return s;
    }

    public void save(ChargeLimiter.Saved s) {
        prefs.edit().putLong("baselineAt", s.baselineAt).putLong("lastFullAt", s.lastFullAt).putLong("stopAt", s.stopAt)
                .putFloat("stopSoc", s.stopSoc).putString("exempt", s.exempt).putFloat("peakSoc", s.peakSoc).putInt("stops", s.stops)
                .putLong("manualStopAt", s.manualStopAt).putFloat("manualStopSoc", s.manualStopSoc)
                .putString("manualStopBy", s.manualStopBy).apply();
    }

    /** When the alarm of this kind is due (0 = none planned), to tell afterwards that one never came. */
    public long alarmAt(String kind) { return prefs.getLong("alarm." + kind, 0); }
    public void setAlarmAt(String kind, long at) { prefs.edit().putLong("alarm." + kind, at).apply(); }

    /** For the tests: the dates the "full charge every N days" rule counts from. */
    public void setDatesForTest(long baselineAt, long lastFullAt) {
        prefs.edit().putLong("baselineAt", baselineAt).putLong("lastFullAt", lastFullAt).commit();
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
}
