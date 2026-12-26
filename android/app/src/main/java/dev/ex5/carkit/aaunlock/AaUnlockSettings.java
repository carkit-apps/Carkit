package dev.ex5.carkit.aaunlock;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 0.6.6, "Android Auto: passenger can type while driving": the switch (OFF by default) and what must be remembered for
 * the current start of the head unit, in the preferences ("aaunlock").
 *
 * Keys: on (bool, false); bootId (long), loaded (bool), unloadOwed (bool), lastForcedAt (long, wall clock ms): what
 * AaUnlockRules knew in this start of the head unit (Carkit's own restart must not forget that the receiver already
 * runs the patched code, nor restart it again by force too soon);
 * and for the emulator tests only: testAdb ("host:port", the adbd to use instead of 127.0.0.1:<adbd's port>) and
 * testScriptB64 (a script to use instead of the one in the app; its target and package are read from it), and
 * testBackoffDiv (the waits after failures divided by it, so that the endless retries can be watched quickly).
 */
public final class AaUnlockSettings {
    private final SharedPreferences prefs;

    public AaUnlockSettings(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences("aaunlock", Context.MODE_PRIVATE);
    }

    public boolean on() { return prefs.getBoolean("on", false); }
    public void setOn(boolean on) { prefs.edit().putBoolean("on", on).commit(); }

    public long bootId() { return prefs.getLong("bootId", Long.MIN_VALUE); }
    public boolean loaded() { return prefs.getBoolean("loaded", false); }
    public boolean unloadOwed() { return prefs.getBoolean("unloadOwed", false); }
    /** The time of the last forced restart in this start of the head unit (0: none yet). */
    public long lastForcedAt() { return prefs.getLong("lastForcedAt", 0); }
    public void save(long bootId, boolean loaded, boolean unloadOwed, long lastForcedAt) {
        prefs.edit().putLong("bootId", bootId).putBoolean("loaded", loaded).putBoolean("unloadOwed", unloadOwed)
                .putLong("lastForcedAt", lastForcedAt).commit();
    }

    public String testAdb() { return prefs.getString("testAdb", ""); }
    public String testScriptB64() { return prefs.getString("testScriptB64", ""); }
    /** Emulator tests only: the waits after failures are divided by this (1 = as on the car). */
    public int testBackoffDiv() { return prefs.getInt("testBackoffDiv", 1); }
    public void setTestBackoffDiv(int div) {
        if (div <= 1) prefs.edit().remove("testBackoffDiv").commit(); else prefs.edit().putInt("testBackoffDiv", div).commit();
    }
    public void setTest(String key, String value) {
        if (value == null || value.isEmpty()) prefs.edit().remove(key).commit(); else prefs.edit().putString(key, value).commit();
    }
}
