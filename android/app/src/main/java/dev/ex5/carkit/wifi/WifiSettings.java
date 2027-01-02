package dev.ex5.carkit.wifi;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * "Wi-Fi at home": its two switches and the home network's name, in the preferences ("wifi"). The name is also what
 * "Keep ADB open" calls home.
 */
public final class WifiSettings {
    /** 0.7.0: no home network until one is written in. */
    public static final String HOME_DEFAULT = "";

    private final SharedPreferences prefs;

    public WifiSettings(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences("wifi", Context.MODE_PRIVATE);
        migrate(prefs);
    }

    /**
     * 0.7.0: "Keep Wi-Fi on at home" is one switch with a choice ("While plugged in" / "Whenever the car is on"), so
     * "always" without "on" becomes both on: the same behaviour, as wanted() is (on and plugged in) or always.
     */
    static void migrate(SharedPreferences prefs) {
        if (prefs.getBoolean("always", false) && !prefs.getBoolean("on", false)) prefs.edit().putBoolean("on", true).apply();
    }

    public WifiRules.Config config() {
        WifiRules.Config c = new WifiRules.Config();
        c.on = prefs.getBoolean("on", false);
        c.home = prefs.getString("home", HOME_DEFAULT);
        c.always = prefs.getBoolean("always", false);
        c.repairStuck = prefs.getBoolean(REPAIR_STUCK, true);
        return c;
    }

    /** The home check's rules: the name, and the test-only allowance for open networks. */
    public HomeCheck.Rules homeRules() {
        HomeCheck.Rules r = new HomeCheck.Rules();
        r.home = prefs.getString("home", HOME_DEFAULT);
        r.allowOpenForTest = prefs.getBoolean("allowOpenForTest", false);
        return r;
    }

    // ---- the Android Auto vs home Wi-Fi rule (0.5.0; aa.AaModule): keys aaRule, parkDelaySec, homeLat, homeLon,
    // homeSetBy, homeRadiusM, joinTimeoutSec
    public static final int PARK_DEFAULT = 10, RADIUS_DEFAULT = 150, JOIN_DEFAULT = 30;

    public dev.ex5.carkit.aa.AaRules.Config aaConfig() {
        dev.ex5.carkit.aa.AaRules.Config c = new dev.ex5.carkit.aa.AaRules.Config();
        c.on = prefs.getBoolean("aaRule", true);
        c.use = useAa();
        c.callPhone = callPhone() && !dev.ex5.carkit.core.Root.refused();     // 0.11.6: calling it needs root
        c.parkDelayMs = clamp(prefs.getInt("parkDelaySec", PARK_DEFAULT), 0, 600) * 1000L;
        c.radiusM = clamp(prefs.getInt("homeRadiusM", RADIUS_DEFAULT), 30, 2000);
        c.joinTimeoutMs = clamp(prefs.getInt("joinTimeoutSec", JOIN_DEFAULT), 10, 300) * 1000L;
        if (prefs.contains("homeLat") && prefs.contains("homeLon")) {
            c.homeLat = prefs.getFloat("homeLat", 0);
            c.homeLon = prefs.getFloat("homeLon", 0);
        }
        c.homeBy = prefs.getString("homeSetBy", "");
        c.homeAccuracyM = homeAccuracyM();
        return c;
    }

    /** "Use Android Auto" (0.11.4): off = Carkit never starts it and never calls a phone. */
    public boolean useAa() { return prefs.getBoolean("useAa", true); }
    public void setUseAa(boolean on) { prefs.edit().putBoolean("useAa", on).commit(); }
    /** "Connect my phone" (0.11.3; on the Android Auto page). */
    public boolean callPhone() { return prefs.getBoolean("callPhone", true); }
    public void setCallPhone(boolean on) { prefs.edit().putBoolean("callPhone", on).commit(); }
    public void setAaRule(boolean on) { prefs.edit().putBoolean("aaRule", on).commit(); }
    public void setParkDelaySec(int s) { prefs.edit().putInt("parkDelaySec", clamp(s, 0, 600)).commit(); }
    public void setHomeRadiusM(int m) { prefs.edit().putInt("homeRadiusM", clamp(m, 30, 2000)).commit(); }
    public void setJoinTimeoutSec(int s) { prefs.edit().putInt("joinTimeoutSec", clamp(s, 10, 300)).commit(); }
    /** How accurate the home location is, in metres; NaN = not known (0.8.7). */
    public float homeAccuracyM() { return prefs.getFloat("homeAccuracyM", Float.NaN); }

    /** by: "card" (typed or "home is here"; never overwritten by learning) or "learnt". accuracy: metres, NaN = not known. */
    public void setHomePosition(double lat, double lon, String by, float accuracy) {
        if (Double.isNaN(lat) || Double.isNaN(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180) return;
        prefs.edit().putFloat("homeLat", (float) lat).putFloat("homeLon", (float) lon).putString("homeSetBy", by == null ? "" : by)
                .putLong("homeSetAt", System.currentTimeMillis()).putFloat("homeAccuracyM", accuracy).commit();
    }
    public void clearHomePosition() { prefs.edit().remove("homeLat").remove("homeLon").remove("homeSetBy").remove("homeSetAt").remove("homeAccuracyM").commit(); }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    public void setOn(boolean on) { prefs.edit().putBoolean("on", on).apply(); }
    public void setAlways(boolean on) { prefs.edit().putBoolean("always", on).apply(); }
    public void setHome(String name) { prefs.edit().putString("home", name == null ? "" : name.trim()).commit(); }
    public void setAllowOpenForTest(boolean allow) { prefs.edit().putBoolean("allowOpenForTest", allow).commit(); }

    /** "Repair a stuck Wi-Fi connection" (StuckWatch): on by default, as it works around a car bug. */
    public static final String REPAIR_STUCK = "repairStuck";
    public boolean repairStuck() { return prefs.getBoolean(REPAIR_STUCK, true); }
    public void setRepairStuck(boolean on) { prefs.edit().putBoolean(REPAIR_STUCK, on).commit(); }
}
