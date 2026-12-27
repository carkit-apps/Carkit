package dev.ex5.carkit.awake;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * "Keep the car awake at home" (0.8.0): its settings and the hold that must survive a restart, in the preferences
 * "awake". Off by default. 0.8.5: the hold is the usage-mode request; a hold of Parking Comfort saved by 0.8.0 to 0.8.4
 * ("owned") becomes the one-time clean-up (Saved.legacyParkingComfort), with the headlamp value it owed.
 */
public final class AwakeSettings {
    public static final String FILE = "awake";
    public static final String ON = "on", MODE = "mode", FLOOR = "floorPct", CAP = "capHours";
    /** Tests only: a pattern for the activity that counts as Camping mode ("" = the car's own). */
    public static final String TEST_CAMPING = "testCampingMatch";
    /** Tests only (an emulator that cannot join its Wi-Fi): "yes" or "no" stands in for the home check; "" = the real one. */
    public static final String TEST_HOME = "testHome";
    /** 0.8.7, tests on the car only (over ADB): the climate is not switched back on right before the power-off. */
    public static final String TEST_CLIMATE_NOT_BEFORE_OFF = "testClimateNotBeforeOff";
    /** Whether Carkit holds the car awake now (written by the module; read by the Home Assistant bridge). */
    public static final String HOLDING_NOW = "holdingNow";

    private final SharedPreferences prefs;

    public AwakeSettings(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public AwakeRules.Config config() {
        AwakeRules.Config c = new AwakeRules.Config();
        c.on = prefs.getBoolean(ON, false);
        c.mode = AwakeRules.ALWAYS.equals(prefs.getString(MODE, AwakeRules.PLUGGED)) ? AwakeRules.ALWAYS : AwakeRules.PLUGGED;
        c.floorPct = AwakeRules.clampFloor(prefs.getInt(FLOOR, AwakeRules.FLOOR_DEFAULT));
        c.capHours = AwakeRules.clampCap(prefs.getInt(CAP, AwakeRules.CAP_DEFAULT_H));
        c.climateNotBeforePowerOff = prefs.getBoolean(TEST_CLIMATE_NOT_BEFORE_OFF, false);
        return c;
    }

    public void setOn(boolean on) { prefs.edit().putBoolean(ON, on).commit(); }
    public void setMode(String mode) { prefs.edit().putString(MODE, AwakeRules.ALWAYS.equals(mode) ? AwakeRules.ALWAYS : AwakeRules.PLUGGED).commit(); }
    public void setFloor(int pct) { prefs.edit().putInt(FLOOR, AwakeRules.clampFloor(pct)).commit(); }
    public void setCap(int hours) { prefs.edit().putInt(CAP, AwakeRules.clampCap(hours)).commit(); }

    public String testCamping() { return prefs.getString(TEST_CAMPING, ""); }
    public String testHome() { return prefs.getString(TEST_HOME, ""); }
    public void setTestHome(String v) { prefs.edit().putString(TEST_HOME, "yes".equals(v) || "no".equals(v) ? v : "").commit(); }
    public void setTestClimateNotBeforeOff(boolean leftOut) { prefs.edit().putBoolean(TEST_CLIMATE_NOT_BEFORE_OFF, leftOut).commit(); }
    public void setTestCamping(String pattern) { prefs.edit().putString(TEST_CAMPING, pattern == null ? "" : pattern).commit(); }

    public boolean holdingNow() { return prefs.getBoolean(HOLDING_NOW, false); }
    void setHoldingNow(boolean on) { if (holdingNow() != on) prefs.edit().putBoolean(HOLDING_NOW, on).apply(); }

    /** Tests only (over ADB): pretend an older Carkit left its Parking Comfort hold (headlamp value owed, or -1). */
    public void setLegacyForTest(int headlampOwed) {
        prefs.edit().putBoolean("owned", true).putInt("headlampBefore", headlampOwed).putInt("headlampRestore", -1).commit();
    }

    public AwakeRules.Saved saved() {
        AwakeRules.Saved s = new AwakeRules.Saved();
        s.hold = prefs.getBoolean("hold", false);
        s.holdAt = prefs.getLong("holdAt", 0);
        s.holdElapsed = prefs.getLong("holdElapsed", -1);
        s.holdBoot = prefs.getInt("holdBoot", -1);
        s.capFromAt = prefs.getLong("capFromAt", 0);
        s.capFromElapsed = prefs.getLong("capFromElapsed", -1);
        s.lastRequestAt = prefs.getLong("lastRequestAt", 0);
        s.stoppedMs = prefs.getLong("stoppedMs", 0);
        s.capPaused = prefs.getBoolean("capPaused", false);
        s.headlampOwed = prefs.getInt("headlampOwed", -1);
        s.legacyParkingComfort = prefs.getBoolean("legacyParkingComfort", false);
        s.climateOwed = prefs.getBoolean("climateOwed", false);
        // 0.8.0 to 0.8.4: "owned" = Carkit held Parking Comfort at 1; "headlampRestore" = a headlamp value still owed
        if (prefs.contains("owned")) {
            boolean owned = prefs.getBoolean("owned", false);
            int before = prefs.getInt("headlampBefore", -1), restore = prefs.getInt("headlampRestore", -1);
            if (owned) s.legacyParkingComfort = true;
            int owed = restore > 0 ? restore : owned && before > 0 ? before : -1;
            if (owed > 0 && s.headlampOwed < 0) s.headlampOwed = owed;
            prefs.edit().remove("owned").remove("armedAt").remove("armedElapsed").remove("armedBoot").remove("headlampBefore").remove("headlampRestore").commit();
            save(s);
        }
        return s;
    }

    /** Written at once (commit): the hold must be known after a crash or an update. */
    void save(AwakeRules.Saved s) {
        prefs.edit().putBoolean("hold", s.hold).putLong("holdAt", s.holdAt).putLong("holdElapsed", s.holdElapsed)
                .putInt("holdBoot", s.holdBoot).putLong("capFromAt", s.capFromAt).putLong("capFromElapsed", s.capFromElapsed)
                .putLong("lastRequestAt", s.lastRequestAt).putLong("stoppedMs", s.stoppedMs).putBoolean("capPaused", s.capPaused).putInt("headlampOwed", s.headlampOwed)
                .putBoolean("legacyParkingComfort", s.legacyParkingComfort).putBoolean("climateOwed", s.climateOwed).commit();
    }
}
