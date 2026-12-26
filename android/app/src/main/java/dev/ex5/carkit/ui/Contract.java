package dev.ex5.carkit.ui;

/**
 * What the screen shares with the logic for the 0.5.0 functions (Android Auto / Wi-Fi rule, ADB on request):
 * preference files and keys, and the intents that tell a module to look again. Written to the
 * agreed list; every read is defensive, so the screen works also before the logic lands.
 */
public final class Contract {
    private Contract() {}

    // preferences "wifi": the Android Auto rule (aaRule is on by default)
    public static final String AA_RULE = "aaRule", PARK_DELAY = "parkDelaySec", HOME_LAT = "homeLat", HOME_LON = "homeLon",
            HOME_RADIUS = "homeRadiusM", JOIN_TIMEOUT = "joinTimeoutSec";
    public static final boolean AA_RULE_DEFAULT = true;
    public static final int PARK_DELAY_DEFAULT = 10, HOME_RADIUS_DEFAULT = 150, JOIN_TIMEOUT_DEFAULT = 30;

    // preferences "ha": one switch per Home Assistant entity; on unless listed here
    public static final String HA_SENSOR_PREFIX = "sensor.";
    public static String haSensorKey(String entity) { return HA_SENSOR_PREFIX + entity; }
    public static boolean haSensorDefault(String entity) { return !"charge_voltage".equals(entity) && !"charge_current".equals(entity) && !"charge_current_limit".equals(entity) && !"cabin_temperature".equals(entity); }

    // The intents of the modules that may not be built yet (AaModule): their constants are looked up
    // when the class is there, so the screen builds also before the logic lands; the fallbacks follow the
    // app's naming ("dev.ex5.carkit.<part>.<WHAT>").
    public static String aaSettings() { return action("AaModule", "ACTION_SETTINGS", "dev.ex5.carkit.aa.SETTINGS"); }
    public static String aaClearHome() { return action("AaModule", "ACTION_CLEAR_HOME", "dev.ex5.carkit.aa.CLEAR_HOME"); }
    public static String aaToWifi() { return action("AaModule", "ACTION_TO_WIFI", "dev.ex5.carkit.aa.TO_WIFI"); }
    public static String aaStop() { return action("AaModule", "ACTION_STOP_AA", "dev.ex5.carkit.aa.STOP_AA"); }
    public static String aaToAa() { return action("AaModule", "ACTION_TO_AA", "dev.ex5.carkit.aa.TO_AA"); }

    private static final java.util.Map<String, String> FOUND = new java.util.HashMap<>();

    static synchronized String action(String cls, String field, String fallback) {
        String key = cls + "." + field;
        String hit = FOUND.get(key);
        if (hit != null) return hit;
        String value = fallback;
        for (String pkg : new String[] { "aa", "wifi", "adb", "core" }) {
            try {
                Object v = Class.forName("dev.ex5.carkit." + pkg + "." + cls).getField(field).get(null);
                if (v instanceof String) { value = (String) v; break; }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) { }
        }
        FOUND.put(key, value);
        return value;
    }
}
