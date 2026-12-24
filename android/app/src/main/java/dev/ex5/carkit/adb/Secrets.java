package dev.ex5.carkit.adb;

import android.content.Context;
import android.content.SharedPreferences;

import java.security.SecureRandom;

/**
 * The secret of "ADB on request": 32 random bytes, made on first use, kept only in Carkit's private storage (pref
 * file "secrets"; the app has allowBackup="false"). It leaves the app only through SecretsProvider, to the ADB shell
 * (the laptop's tools\adb-open.ps1 fetch, or Carstick). Never logged, never in the status, never on the screen.
 */
public final class Secrets {
    private static final String FILE = "secrets", KEY = "adbSecret", FETCHED = "adbFetchedAt";

    private final Context context;
    private final SharedPreferences prefs;

    public Secrets(Context context) {
        this.context = context.getApplicationContext();
        prefs = this.context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public synchronized boolean has() { return AdbRequest.unhex(prefs.getString(KEY, "")) != null && prefs.getString(KEY, "").length() == 64; }

    /** The secret's bytes; made now if there is none yet. */
    public synchronized byte[] secret() {
        if (!has()) renew();
        return AdbRequest.unhex(prefs.getString(KEY, ""));
    }

    /** The secret as 64 lower-case hex characters (only for the provider). */
    synchronized String hex() { return AdbRequest.hex(secret()); }

    /** A new secret: the laptop's copy stops working, and it must fetch the new one (over ADB). */
    public synchronized void renew() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        prefs.edit().putString(KEY, AdbRequest.hex(b)).putLong(FETCHED, 0).commit();
    }

    public long fetchedAt() { return prefs.getLong(FETCHED, 0); }

    /**
     * The laptop fetched the secret through the provider. If the app was upgraded from "only on the home Wi-Fi" and
     * waits for this (AdbSettings.migrationPending), the mode becomes "on request" now, with a first window of the
     * default length, so that the ADB connection the laptop is using is not cut.
     */
    public void recordFetch(String who) {
        long now = System.currentTimeMillis();
        prefs.edit().putLong(FETCHED, now).commit();
        AdbSettings a = new AdbSettings(context);
        boolean switched = a.finishMigration(now);
        dev.ex5.carkit.core.AppLog.write("adb", "the secret for ADB on request was fetched over ADB (" + who + ")"
                + (switched ? "; the mode is now \"on request\" (it waited for this), with a first window of " + a.windowMin() + " min so this ADB connection stays" : ""));
        dev.ex5.carkit.core.CoreService.start(context, new android.content.Intent(AdbKeepModule.ACTION_SETTINGS));
    }
}
