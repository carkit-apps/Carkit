package dev.ex5.carkit.core;

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

/**
 * 0.6.3: the "Internet from the phone" client left Carkit for an app of its own. Once,
 * at the first start after the update: if Android's global HTTP proxy still holds the value Carkit itself set (kept
 * in the old "proxy" preferences as lastSet; e.g. when the update ended a running 0.6.2 before it could clear it),
 * it is cleared with ":0". Any other value (someone else's, or the new app's) is left alone. Then the old "proxy"
 * preferences, the pairing code with them, are deleted.
 */
public final class ProxyCleanup {
    private ProxyCleanup() { }

    static final String DONE = "proxyRemoved063";

    /** Clear it? Only when the value now is exactly the one Carkit set. */
    public static boolean shouldClear(String now, String lastSet) {
        return lastSet != null && !lastSet.isEmpty() && !":0".equals(lastSet) && lastSet.equals(now);
    }

    public static void once(Context context) {
        SharedPreferences flags = context.getSharedPreferences("migrations", Context.MODE_PRIVATE);
        if (flags.getBoolean(DONE, false)) return;
        SharedPreferences old = context.getSharedPreferences("proxy", Context.MODE_PRIVATE);
        String lastSet = old.getString("lastSet", "");
        try {
            String now = Settings.Global.getString(context.getContentResolver(), "http_proxy");
            if (shouldClear(now, lastSet)) {
                Settings.Global.putString(context.getContentResolver(), "http_proxy", ":0");
                AppLog.write("app", "0.6.3: Android's HTTP proxy " + now + ", set by Carkit's old phone-internet function, cleared once");
            } else if (lastSet != null && !lastSet.isEmpty()) {
                AppLog.write("app", "0.6.3: Android's HTTP proxy is not the one Carkit set (" + now + "): left as it is");
            }
        } catch (SecurityException e) {
            AppLog.write("app", "0.6.3: the old phone-internet proxy could not be checked (WRITE_SECURE_SETTINGS not granted); will try again at the next start");
            return;
        }
        old.edit().clear().commit();
        flags.edit().putBoolean(DONE, true).commit();
    }
}
