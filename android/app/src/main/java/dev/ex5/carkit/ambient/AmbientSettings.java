package dev.ex5.carkit.ambient;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Locale;

import dev.ex5.carkit.profiles.Profiles;
import dev.ex5.carkit.profiles.ScopedPrefs;

/** "Ambient lights": its switches, the place typed in by hand, the last place Android gave, in the preferences ("ambient"). */
public final class AmbientSettings {
    private final SharedPreferences prefs;

    /** The switches and times are the driver's (0.10.0), the place and what is remembered are the car's. */
    public AmbientSettings(Context context) {
        Profiles.init(context);
        prefs = ScopedPrefs.active(context, "ambient", Profiles.AMBIENT);
    }

    public AmbientSettings(Context context, int profile) { prefs = ScopedPrefs.of(context, "ambient", Profiles.AMBIENT, profile); }

    /** Offsets are kept within this many minutes either way. */
    public static final int OFFSET_MAX = 240;

    public AmbientRules.Config config() {
        AmbientRules.Config c = new AmbientRules.Config();
        c.window = prefs.getBoolean("window", false);
        c.beforeMin = prefs.getInt("beforeMin", 0);
        c.afterMin = prefs.getInt("afterMin", 0);
        c.headlamps = prefs.getBoolean("headlamps", false);
        return c;
    }

    public void setWindow(boolean on) { prefs.edit().putBoolean("window", on).commit(); }
    public void setBeforeMin(int min) { prefs.edit().putInt("beforeMin", clamp(min)).commit(); }
    public void setAfterMin(int min) { prefs.edit().putInt("afterMin", clamp(min)).commit(); }
    public void setHeadlamps(boolean on) { prefs.edit().putBoolean("headlamps", on).commit(); }

    public static int clamp(int min) { return Math.max(-OFFSET_MAX, Math.min(OFFSET_MAX, min)); }

    /** The place typed in by hand, as {latitude, longitude}, or null. */
    public double[] manualPlace() { return parsePlace(prefs.getString("place", "")); }
    public String manualPlaceText() { return prefs.getString("place", ""); }

    /** Saves "lat, lon" (or "" to clear). False when it is not a place. */
    public boolean setManualPlace(String text) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) { prefs.edit().putString("place", "").apply(); return true; }
        double[] p = parsePlace(t);
        if (p == null) return false;
        prefs.edit().putString("place", String.format(Locale.US, "%.4f, %.4f", p[0], p[1])).apply();
        return true;
    }

    /** "52.37, 4.90" or "52.37 4.90"; latitude -90..90, longitude -180..180. */
    public static double[] parsePlace(String text) {
        if (text == null) return null;
        String[] parts = text.trim().split("[,;\\s]+");
        if (parts.length != 2) return null;
        try {
            double lat = Double.parseDouble(parts[0]), lon = Double.parseDouble(parts[1]);
            if (Double.isNaN(lat) || Double.isNaN(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180) return null;
            return new double[] { lat, lon };
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** The last place Android gave (kept for when it gives none after a restart). */
    public boolean hasAndroidPlace() { return prefs.contains("aLat"); }
    public double androidLat() { return Double.longBitsToDouble(prefs.getLong("aLat", 0)); }
    public double androidLon() { return Double.longBitsToDouble(prefs.getLong("aLon", 0)); }
    public long androidAt() { return prefs.getLong("aAt", 0); }
    public String androidProvider() { return prefs.getString("aProvider", ""); }

    /** Accuracy in metres as Android gave it, 0 when it gave none. */
    public float androidAccuracy() { return prefs.getFloat("aAcc", 0f); }

    public void setAndroidPlace(double lat, double lon, long at, String provider, float accuracy) {
        prefs.edit().putLong("aLat", Double.doubleToRawLongBits(lat)).putLong("aLon", Double.doubleToRawLongBits(lon))
                .putLong("aAt", at).putString("aProvider", provider == null ? "" : provider).putFloat("aAcc", accuracy).apply();
    }

    public AmbientRules.Saved saved() {
        AmbientRules.Saved s = new AmbientRules.Saved();
        s.periodKey = prefs.getString("periodKey", "");
        s.manual = prefs.getBoolean("manual", false);
        s.manualAt = prefs.getLong("manualAt", 0);
        s.onByHeadlamps = prefs.getBoolean("onByHeadlamps", false);
        return s;
    }

    public void save(AmbientRules.Saved s) {
        prefs.edit().putString("periodKey", s.periodKey).putBoolean("manual", s.manual).putLong("manualAt", s.manualAt)
                .putBoolean("onByHeadlamps", s.onByHeadlamps).apply();
    }

    /** For the tests: a list of sunrises and sunsets ("rise:<ms>,set:<ms>,...") used instead of the sun ("" = the sun). */
    public String testEvents() { return prefs.getString("testEvents", ""); }
    public void setTestEvents(String events) { prefs.edit().putString("testEvents", events == null ? "" : events.trim()).commit(); }

    public long alarmAt() { return prefs.getLong("alarmAt", 0); }
    public void setAlarmAt(long at) { prefs.edit().putLong("alarmAt", at).apply(); }
}
