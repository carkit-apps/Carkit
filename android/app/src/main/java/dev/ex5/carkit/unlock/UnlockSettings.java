package dev.ex5.carkit.unlock;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 0.6.1, "Unlock again to stop charging" (0.8.0 "Press unlock twice on the key"): its switch (on by default), the
 * window for the second press and the detector's tuning, in the preferences ("unlock"). 0.8.0 reads new keys for the
 * debounce and the LockSts value (the old 5 s debounce and "not known" are not carried over).
 */
public final class UnlockSettings {
    private final SharedPreferences prefs;

    public UnlockSettings(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences("unlock", Context.MODE_PRIVATE);
    }

    public boolean on() { return prefs.getBoolean("on", true); }
    public void setOn(boolean on) { prefs.edit().putBoolean("on", on).apply(); }

    public UnlockRules.Config rules() {
        UnlockRules.Config c = new UnlockRules.Config();
        c.on = on();
        c.windowMs = UnlockRules.clampWindow(prefs.getLong("windowMs", UnlockRules.DEFAULT_WINDOW_MS));
        c.lockStsUnlocked = prefs.getInt("lockStsUnlocked080", UnlockRules.DEFAULT_LOCKSTS_UNLOCKED);
        return c;
    }

    public UnlockDetector.Config detector() {
        UnlockDetector.Config c = new UnlockDetector.Config();
        c.markerA = prefs.getString("markerA", UnlockDetector.DEFAULT_MARKER_A);
        c.markerB = prefs.getString("markerB", UnlockDetector.DEFAULT_MARKER_B);
        c.tick = prefs.getString("tick", UnlockDetector.DEFAULT_TICK);
        c.pairMs = clamp(prefs.getLong("pairMs", UnlockDetector.DEFAULT_PAIR_MS), 100, 30_000);
        c.debounceMs = clamp(prefs.getLong("debounceMs080", UnlockDetector.DEFAULT_DEBOUNCE_MS), 0, 120_000);
        return c;
    }

    /** Tuning over ADB (DebugReceiver); "" or a negative number puts the default back. */
    public void setMarkerA(String s) { putOrClear("markerA", s); }
    public void setMarkerB(String s) { putOrClear("markerB", s); }
    public void setTick(String s) { putOrClear("tick", s); }
    public void setPairMs(long v) { putLong("pairMs", v); }
    public void setDebounceMs(long v) { putLong("debounceMs080", v); }
    public void setWindowMs(long v) { putLong("windowMs", v); }
    /** A negative value puts the default (1) back. */
    public void setLockStsUnlocked(int v) { if (v < 0) prefs.edit().remove("lockStsUnlocked080").apply(); else prefs.edit().putInt("lockStsUnlocked080", v).apply(); }

    private void putOrClear(String key, String s) {
        if (s == null || s.isEmpty()) prefs.edit().remove(key).apply(); else prefs.edit().putString(key, s).apply();
    }

    private void putLong(String key, long v) {
        if (v < 0) prefs.edit().remove(key).apply(); else prefs.edit().putLong(key, v).apply();
    }

    private static long clamp(long v, long lo, long hi) { return Math.max(lo, Math.min(hi, v)); }
}
