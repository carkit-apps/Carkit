package dev.ex5.carkit.adb;

import android.content.Context;
import android.content.SharedPreferences;

import dev.ex5.carkit.wifi.WifiSettings;

/**
 * "Keep ADB open" and "ADB on request": the mode, the request settings, the window and what must be remembered when
 * the app is started again, in the preferences ("adb"). The home Wi-Fi's name is the one of "Wi-Fi at home" (one
 * field on the screen for all of them).
 *
 * Keys: mode ("request" | "home" | "always" | "off"), requestAnyWifi (bool, false), windowMin (int, 30),
 * windowUntil (long, epoch ms, 0 = closed; written by the logic), migrationPending (bool; written by the logic),
 * schema (int; the migration's mark), and the keeper's own counters (bootId, total, lastElapsed, gaveUp, lastAt).
 *
 * Migration to 0.5.0 (migrate(), run before anything reads the mode):
 *   - a fresh install starts in "off": ADB is left as the car leaves it (0.10.2; before that it started in "request").
 *     Choosing "request" later opens a first window of windowMin while no computer has fetched the secret yet, so that
 *     one can fetch it (tools\adb-open.ps1 fetch, or Carstick) before ADB closes;
 *   - an upgrade from "home" (said or by default) stays "home" with migrationPending, until the laptop has fetched
 *     the secret once (Secrets.recordFetch -> finishMigration): then "request", with a first window. So nobody is ever
 *     locked out by the update itself. "always" and "off" are kept as they are.
 */
public final class AdbSettings {
    public static final int SCHEMA = 5;
    public static final int WINDOW_DEFAULT = 30;

    private final Context context;
    private final SharedPreferences prefs;
    private final WifiSettings wifi;

    public AdbSettings(Context context) {
        this.context = context.getApplicationContext();
        prefs = this.context.getSharedPreferences("adb", Context.MODE_PRIVATE);
        wifi = new WifiSettings(context);
    }

    public AdbKeeper.Config config() {
        migrate(System.currentTimeMillis());
        AdbKeeper.Config c = new AdbKeeper.Config();
        c.mode = mode(prefs.getString("mode", AdbKeeper.MODE_OFF));
        c.home = wifi.homeRules();
        c.windowUntil = prefs.getLong("windowUntil", 0);
        // For the tests only: a smaller number of times before it stops (0 = the real one).
        int max = prefs.getInt("maxForTest", 0);
        if (max > 0) c.maxPerStart = max;
        return c;
    }

    /** "request", "always", "home" or "off"; anything else is taken as "home" (the safe one of the old modes). */
    public static String mode(String m) {
        return AdbKeeper.ALWAYS.equals(m) || AdbKeeper.MODE_OFF.equals(m) || AdbKeeper.REQUEST.equals(m) ? m : AdbKeeper.HOME_ONLY;
    }

    public String mode() { migrate(System.currentTimeMillis()); return mode(prefs.getString("mode", AdbKeeper.MODE_OFF)); }

    /** A mode chosen on the card or over ADB: it ends a pending migration (the choice is the user's now). */
    public void setMode(String mode) {
        migrate(System.currentTimeMillis());
        boolean first = AdbKeeper.REQUEST.equals(mode) && !AdbKeeper.REQUEST.equals(mode()) && new Secrets(context).fetchedAt() == 0;
        SharedPreferences.Editor e = prefs.edit().putString("mode", mode(mode)).putBoolean("migrationPending", false);
        if (first) e.putLong("windowUntil", System.currentTimeMillis() + windowMin() * 60_000L).putBoolean("windowByLaptop", false);
        e.commit();
    }
    public void setMaxForTest(int max) { prefs.edit().putInt("maxForTest", Math.max(0, max)).commit(); }

    public boolean requestAnyWifi() { return prefs.getBoolean("requestAnyWifi", false); }
    public void setRequestAnyWifi(boolean on) { prefs.edit().putBoolean("requestAnyWifi", on).commit(); }
    public int windowMin() { return AdbRequest.clampMinutes(prefs.getInt("windowMin", WINDOW_DEFAULT), WINDOW_DEFAULT); }
    public void setWindowMin(int min) { prefs.edit().putInt("windowMin", AdbRequest.clampMinutes(min, WINDOW_DEFAULT)).commit(); }
    public long windowUntil() { return prefs.getLong("windowUntil", 0); }
    public void setWindowUntil(long until) { prefs.edit().putLong("windowUntil", Math.max(0, until)).commit(); }
    /** 0.8.6: the open window was opened (or last extended) from the laptop, not on the car's screen. */
    public boolean windowByLaptop() { return prefs.getBoolean("windowByLaptop", false); }
    public void setWindowByLaptop(boolean on) { prefs.edit().putBoolean("windowByLaptop", on).commit(); }
    public boolean migrationPending() { migrate(System.currentTimeMillis()); return prefs.getBoolean("migrationPending", false); }
    /** Tests only: listen on 127.0.0.1 as well (an emulator test reaches the port through adb forward). */
    public boolean testLoopback() { return prefs.getBoolean("requestTestLoopback", false); }
    public void setTestLoopback(boolean on) { prefs.edit().putBoolean("requestTestLoopback", on).commit(); }

    /** Runs once per install (schema 5): see the class comment. True when it changed something. */
    public synchronized boolean migrate(long now) {
        if (prefs.getInt("schema", 0) >= SCHEMA) return false;
        // An earlier version ran when the keeper's counters (written at every start) or a mode are there.
        boolean upgrade = prefs.contains("bootId") || prefs.contains("mode") || prefs.contains("total");
        SharedPreferences.Editor e = prefs.edit().putInt("schema", SCHEMA);
        if (!upgrade) {
            e.putString("mode", AdbKeeper.MODE_OFF).putBoolean("migrationPending", false);
        } else if (AdbKeeper.HOME_ONLY.equals(mode(prefs.getString("mode", AdbKeeper.HOME_ONLY)))) {
            e.putString("mode", AdbKeeper.HOME_ONLY).putBoolean("migrationPending", true);
        }
        e.commit();
        return true;
    }

    /** The secret was fetched: a pending migration switches to "request" with a first window. True when it did. */
    public synchronized boolean finishMigration(long now) {
        migrate(now);
        if (!prefs.getBoolean("migrationPending", false)) return false;
        prefs.edit().putString("mode", AdbKeeper.REQUEST).putBoolean("migrationPending", false)
                .putLong("windowUntil", now + windowMin() * 60_000L).commit();
        return true;
    }

    /** Tests only: the settings as a fresh install has them (every "adb" pref gone), then the migration. */
    public void pretendFreshForTest() {
        prefs.edit().clear().commit();
        migrate(System.currentTimeMillis());
    }

    /** Tests only: the settings as an upgrade from 0.4.0 leaves them (mode "home" by default, counters present). */
    public void pretendUpgradeForTest() {
        prefs.edit().remove("schema").remove("mode").remove("migrationPending").putLong("bootId", prefs.getLong("bootId", 1)).commit();
        migrate(System.currentTimeMillis());
    }

    public AdbKeeper.Saved saved() {
        AdbKeeper.Saved s = new AdbKeeper.Saved();
        s.bootId = prefs.getLong("bootId", -1);
        s.total = prefs.getInt("total", 0);
        s.lastElapsed = prefs.getLong("lastElapsed", 0);
        s.gaveUp = prefs.getBoolean("gaveUp", false);
        s.lastAt = prefs.getLong("lastAt", 0);
        return s;
    }

    public void save(AdbKeeper.Saved s) {
        // commit, not apply: the app may be ended a moment after ADB comes back, and the count must survive that.
        prefs.edit().putLong("bootId", s.bootId).putInt("total", s.total).putLong("lastElapsed", s.lastElapsed)
                .putBoolean("gaveUp", s.gaveUp).putLong("lastAt", s.lastAt).commit();
    }
}
