package dev.ex5.carkit.profiles;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 0.10.0: whose settings count now. With Custom Profiles installed, the driver chosen there; Carkit has no chooser of its own
 * (two in one car would drift apart). Without it there is one profile (0). Kept by ProfilesModule, read by every page and
 * module of this process.
 *
 * What a driver has for himself, as in Custom Profiles: comfort, lights and night mode. The rest belongs to the car.
 */
public final class Profiles {
    private Profiles() {}

    public static final Set<String> COMFORT = set("coolOn", "coolStart", "coolStop", "coolMax", "coolRecirc",
            "massageDriverOn", "massageDriverStrength", "massageDriverProgramme", "massagePassengerOn", "massagePassengerStrength", "massagePassengerProgramme",
            "massageDriverBelt", "massageDriverWake", "massagePassengerBelt", "massagePassengerWake", "massageEvery", "massagePerDay", "massageStopInP", "massageStopAfter");
    /** Also per driver, but not copied to a new one: their own trips and massages. */
    static final Set<String> COMFORT_COUNTS = set("massageTrips", "massageTripSeen",
            "massageDriverLastTrip", "massageDriverDay", "massageDriverToday", "massageDriverDoneTrip",
            "massagePassengerLastTrip", "massagePassengerDay", "massagePassengerToday", "massagePassengerDoneTrip");
    public static final Set<String> COMFORT_ALL = union(COMFORT, COMFORT_COUNTS);
    public static final Set<String> AMBIENT = set("window", "beforeMin", "afterMin", "headlamps");
    public static final Set<String> NIGHT = set("on", "dayOffsetMin", "nightOffsetMin");

    private static volatile boolean loaded, installed;
    private static volatile int active;
    private static volatile CpState cp;
    /** Why Carkit can't see Custom Profiles' settings, "" = it can (or it isn't installed). */
    private static volatile String problem = "";

    private static Set<String> set(String... s) { return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(s))); }
    private static Set<String> union(Set<String> a, Set<String> b) { Set<String> s = new HashSet<>(a); s.addAll(b); return Collections.unmodifiableSet(s); }

    static File folder(Context c) { return new File(c.getFilesDir(), "profiles"); }
    static SharedPreferences prefs(Context c) { return c.getApplicationContext().getSharedPreferences("profiles", Context.MODE_PRIVATE); }

    /** What was known last, at the process's first use of it. */
    public static void init(Context c) {
        if (loaded) return;
        synchronized (Profiles.class) {
            if (loaded) return;
            SharedPreferences p = prefs(c);
            active = p.getInt("active", 0);
            installed = p.getBoolean("installed", false);
            if (installed) cp = CpState.parse(read(new File(folder(c), CpScript.STATE)));
            loaded = true;
        }
    }

    static String read(File f) {
        try { return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); } catch (IOException | RuntimeException e) { return null; }
    }

    /** The profile whose settings count, 0 to 2. */
    public static int active() { return active; }
    /** Custom Profiles is installed on this head unit. */
    public static boolean installed() { return installed; }
    /** Its settings, or null when they are not known. */
    public static CpState cp() { return installed ? cp : null; }
    public static String problem() { return problem; }

    /** The driver's name to show, or "" when there is only one profile. */
    public static String name() {
        CpState s = cp();
        return s == null || !s.profilesOn() ? "" : s.name(active);
    }

    /** The switches in Custom Profiles that make it do this function for the driver now (CpState.MASSAGE_DRIVER ...); empty: Carkit may. */
    public static List<String> doneThere(int function) {
        CpState s = cp();
        return s == null ? Collections.emptyList() : s.doing(function, active);
    }

    public static boolean blocked(int function) { return !doneThere(function).isEmpty(); }

    static void setProblem(String why) { problem = why == null ? "" : why; }

    /** A new state from Custom Profiles (null: not installed, or not readable). True when the driver changed. */
    static boolean set(Context c, boolean isInstalled, CpState s) {
        init(c);
        int to = isInstalled ? (s != null ? s.active() : active) : 0;
        int from = active;
        SharedPreferences p = prefs(c);
        if (to != from) seed(c, from, to);
        if (to != from || installed != isInstalled) p.edit().putInt("active", to).putBoolean("installed", isInstalled).commit();
        cp = s;
        installed = isInstalled;
        active = to;
        return to != from;
    }

    /** A profile used for the first time starts with a copy of the settings in use until then. */
    static void seed(Context c, int from, int to) {
        if (to == 0 || from == to || prefs(c).getBoolean("seeded" + to, false)) return;
        ScopedPrefs.copy(raw(c, "comfort"), COMFORT, from, to);
        ScopedPrefs.copy(raw(c, "ambient"), AMBIENT, from, to);
        ScopedPrefs.copy(raw(c, "night"), NIGHT, from, to);
        prefs(c).edit().putBoolean("seeded" + to, true).commit();
    }

    private static SharedPreferences raw(Context c, String file) { return c.getApplicationContext().getSharedPreferences(file, Context.MODE_PRIVATE); }
}
