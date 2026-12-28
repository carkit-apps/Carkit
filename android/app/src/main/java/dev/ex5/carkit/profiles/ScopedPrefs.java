package dev.ex5.carkit.profiles;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Map;
import java.util.Set;
import java.util.function.IntSupplier;

/**
 * 0.10.0: a preferences file in which some keys are kept once per driver profile. Profile 0 (and a car with only one
 * driver) uses the plain key, as every version before did; profiles 1 and 2 use "p1_key" and "p2_key". The other keys are the
 * car's. Which profile: the active one (Profiles), or a fixed one for the import.
 */
public final class ScopedPrefs implements SharedPreferences {
    private final SharedPreferences prefs;
    private final Set<String> scoped;
    private final IntSupplier profile;

    ScopedPrefs(SharedPreferences prefs, Set<String> scoped, IntSupplier profile) {
        this.prefs = prefs; this.scoped = scoped; this.profile = profile;
    }

    public static SharedPreferences active(Context c, String file, Set<String> scoped) {
        return new ScopedPrefs(c.getApplicationContext().getSharedPreferences(file, Context.MODE_PRIVATE), scoped, Profiles::active);
    }

    public static SharedPreferences of(Context c, String file, Set<String> scoped, int profile) {
        return new ScopedPrefs(c.getApplicationContext().getSharedPreferences(file, Context.MODE_PRIVATE), scoped, () -> profile);
    }

    static String key(Set<String> scoped, int profile, String key) { return profile > 0 && scoped.contains(key) ? "p" + profile + "_" + key : key; }

    private String k(String key) { return key(scoped, profile.getAsInt(), key); }

    @Override public Map<String, ?> getAll() { return prefs.getAll(); }
    @Override public String getString(String key, String d) { return prefs.getString(k(key), d); }
    @Override public Set<String> getStringSet(String key, Set<String> d) { return prefs.getStringSet(k(key), d); }
    @Override public int getInt(String key, int d) { return prefs.getInt(k(key), d); }
    @Override public long getLong(String key, long d) { return prefs.getLong(k(key), d); }
    @Override public float getFloat(String key, float d) { return prefs.getFloat(k(key), d); }
    @Override public boolean getBoolean(String key, boolean d) { return prefs.getBoolean(k(key), d); }
    @Override public boolean contains(String key) { return prefs.contains(k(key)); }
    @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) { prefs.registerOnSharedPreferenceChangeListener(l); }
    @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) { prefs.unregisterOnSharedPreferenceChangeListener(l); }

    /** The profile is read once for the whole edit. */
    @Override public Editor edit() {
        final Editor e = prefs.edit();
        final int p = profile.getAsInt();
        return new Editor() {
            private String k(String key) { return key(scoped, p, key); }
            @Override public Editor putString(String key, String v) { e.putString(k(key), v); return this; }
            @Override public Editor putStringSet(String key, Set<String> v) { e.putStringSet(k(key), v); return this; }
            @Override public Editor putInt(String key, int v) { e.putInt(k(key), v); return this; }
            @Override public Editor putLong(String key, long v) { e.putLong(k(key), v); return this; }
            @Override public Editor putFloat(String key, float v) { e.putFloat(k(key), v); return this; }
            @Override public Editor putBoolean(String key, boolean v) { e.putBoolean(k(key), v); return this; }
            @Override public Editor remove(String key) { e.remove(k(key)); return this; }
            @Override public Editor clear() { throw new UnsupportedOperationException(); }
            @Override public boolean commit() { return e.commit(); }
            @Override public void apply() { e.apply(); }
        };
    }

    /** Copies the scoped settings of one profile to another (a profile's first use, as Custom Profiles does it). */
    static void copy(SharedPreferences raw, Set<String> keys, int from, int to) {
        Map<String, ?> all = raw.getAll();
        Editor e = raw.edit();
        for (String key : keys) {
            Object v = all.get(key(keys, from, key));
            String t = key(keys, to, key);
            if (v instanceof Boolean) e.putBoolean(t, (Boolean) v);
            else if (v instanceof Integer) e.putInt(t, (Integer) v);
            else if (v instanceof Long) e.putLong(t, (Long) v);
            else if (v instanceof Float) e.putFloat(t, (Float) v);
            else if (v instanceof String) e.putString(t, (String) v);
            else e.remove(t);
        }
        e.commit();
    }
}
