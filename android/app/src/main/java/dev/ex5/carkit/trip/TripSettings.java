package dev.ex5.carkit.trip;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 0.6.7 - 0.6.9, "End a trip when the car turns off": the switch (off by default), the shortest switch-off that counts,
 * what the flip puts back, and the rule's saved state (with Carkit's own "This drive"); in the preferences ("trip").
 */
public final class TripSettings {
    private final SharedPreferences prefs;

    /** 0.6.8 and 0.6.9 changed what the switch does (0.6.9: the flip of the auto-reset option; never the Tripmeter). */
    public static final int RULES_VERSION = 3;

    public TripSettings(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences("trip", Context.MODE_PRIVATE);
    }

    /**
     * Once, from 0.6.7 or 0.6.8: the switch goes back to off (its meaning changed: 0.6.9 flips the car's auto-reset
     * option, which nobody has agreed to yet) and what was owed is dropped. The Tripmeter write of 0.6.8 is gone with
     * its settings. Returns what was done, for the log, or null when nothing was to do.
     */
    public String migrate() {
        int v = prefs.getInt("rulesVersion", 0);
        if (v >= RULES_VERSION) return null;
        boolean wasOn = prefs.getBoolean("on", false);
        boolean wasOwed = prefs.getBoolean("owed", false);
        prefs.edit().putInt("rulesVersion", RULES_VERSION).putBoolean("on", false).putBoolean("owed", false)
                .remove("resetProp").remove("resetValue").remove("writes").remove("suspended").remove("suspendWhy").remove("wrong").commit();
        if (v == 0 && !prefs.contains("lastAlive")) return null;      // a fresh install
        return "0.6.9 upgrade: the switch was " + (wasOn ? "ON" : "off") + " and is now off (it now flips the car's auto-reset option"
                + " at a drive start; it did not work in its test; the Tripmeter is never written)" + (wasOwed ? "; a new drive that was owed is dropped" : "");
    }

    public TripRules.Config config() {
        TripRules.Config c = new TripRules.Config();
        c.on = prefs.getBoolean("on", false);
        c.offMinMs = Math.max(0, Math.min(TripRules.OFF_MIN_MAX_MS, prefs.getLong("offMinMs", TripRules.OFF_MIN_DEFAULT_MS)));
        c.restoreOption = prefs.getInt("restoreOption", TripRules.RESTORE_DEFAULT);
        return c;
    }

    public boolean on() { return prefs.getBoolean("on", false); }
    public void setOn(boolean on) { prefs.edit().putBoolean("on", on).apply(); }
    /** Seconds; below 0 = the default. */
    public void setOffMinSec(int sec) {
        if (sec < 0) prefs.edit().remove("offMinMs").apply();
        else prefs.edit().putLong("offMinMs", Math.min(TripRules.OFF_MIN_MAX_MS, sec * 1000L)).apply();
    }
    /** What the flip puts back when the car has not said (0..3); -1 = the default (3, "Reset After Parking"). */
    public void setRestoreOption(int value) {
        if (value < 0 || value > 3) prefs.edit().remove("restoreOption").apply(); else prefs.edit().putInt("restoreOption", value).apply();
    }

    public TripRules.Saved saved() {
        TripRules.Saved s = new TripRules.Saved();
        s.owed = prefs.getBoolean("owed", false);
        s.owedAt = prefs.getLong("owedAt", 0);
        s.owedWhy = prefs.getString("owedWhy", "");
        s.lastAlive = prefs.getLong("lastAlive", 0);
        s.lastDrivingAt = prefs.getLong("lastDrivingAt", 0);
        s.lastNewTripAt = prefs.getLong("lastNewTripAt", 0);
        s.lastResult = prefs.getString("lastResult", "");
        s.lastResultAt = prefs.getLong("lastResultAt", 0);
        s.flips = prefs.getInt("flips", 0);
        s.restoreOwed = prefs.getInt("restoreOwed", TripRules.UNKNOWN);
        s.confirmed = prefs.getInt("confirmed", 0);
        s.notConfirmed = prefs.getInt("notConfirmed", 0);
        s.skipped = prefs.getInt("skipped", 0);
        s.driveSince = prefs.getLong("driveSince", 0);
        s.driveKm = prefs.getFloat("driveKm", 0f);
        s.driveS = prefs.getInt("driveS", 0);
        s.driveLastKm = prefs.getFloat("driveLastKm", Float.NaN);
        s.driveLastS = prefs.getInt("driveLastS", TripRules.UNKNOWN);
        s.drives = prefs.getInt("drives", 0);
        return s;
    }

    public void save(TripRules.Saved s) {
        prefs.edit().putBoolean("owed", s.owed).putLong("owedAt", s.owedAt).putString("owedWhy", s.owedWhy)
                .putLong("lastAlive", s.lastAlive).putLong("lastDrivingAt", s.lastDrivingAt)
                .putLong("lastNewTripAt", s.lastNewTripAt).putString("lastResult", s.lastResult).putLong("lastResultAt", s.lastResultAt)
                .putInt("flips", s.flips).putInt("restoreOwed", s.restoreOwed).putInt("confirmed", s.confirmed).putInt("notConfirmed", s.notConfirmed)
                .putInt("skipped", s.skipped).putLong("driveSince", s.driveSince).putFloat("driveKm", s.driveKm).putInt("driveS", s.driveS)
                .putFloat("driveLastKm", s.driveLastKm).putInt("driveLastS", s.driveLastS).putInt("drives", s.drives)
                .remove("suspended").remove("suspendWhy").remove("wrong").remove("writes")       // gone since 0.6.8 / 0.6.9
                .apply();
    }

    /** Tests only: as if the head unit had been off for this long before this start. */
    public void setLastAliveAgoForTest(long ms) {
        prefs.edit().putLong("lastAlive", System.currentTimeMillis() - ms).commit();
    }
}
