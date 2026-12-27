package dev.ex5.carkit.profiles;

import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * 0.10.0: what Custom Profiles (EucalyptusSoftware's app) is set to do, read from the lines CpScript copies out of its
 * settings file. Read only; Carkit never writes there. No Android in it.
 *
 * How it keeps them (4.00.0): three driver profiles, 0 to 2. "driver_profiles_enabled" switches them on;
 * "profile_selected" is the driver now (only changed in P), "profile_name_N" and "profile_enabled_N" go with each. A setting that
 * belongs to a profile is kept as "pN_<key>"; with driver profiles off, profile 0 counts. Before "profile_scope_version" 1
 * (older versions) the same keys have no "pN_" and hold for everybody.
 */
public final class CpState {
    public static final int PROFILES = 3;

    public static final String BELT_DRIVER = "driver_seat_massage_only_when_seat_belt_buckled", BELT_PASSENGER = "passenger_seat_massage_only_when_seat_belt_buckled";
    public static final String WAKE_DRIVER = "driver_seat_massage_wakeup", WAKE_PASSENGER = "passenger_seat_massage_wakeup";
    public static final String STRENGTH_DRIVER = "driver_seat_massage_strength", STRENGTH_PASSENGER = "passenger_seat_massage_strength";
    public static final String KEEP_ON = "seat_massage_keep_on_minutes", STOP_PARK = "stop_massage_on_park";
    public static final String AMBIENT_NIGHT = "ambient_lights_at_night", AMBIENT_HEADLAMPS = "ambient_lights_by_headlamps";
    public static final String NIGHT_AUTO = "night_mode_auto_enabled";
    /** The Bluetooth address of the driver's phone (0.11.4). */
    public static final String PHONE = "profile_bluetooth_phone";

    /** The keys Carkit reads (without "pN_"); nothing else leaves Custom Profiles' file. */
    static final String[] PER_PROFILE = { BELT_DRIVER, BELT_PASSENGER, WAKE_DRIVER, WAKE_PASSENGER, STRENGTH_DRIVER, STRENGTH_PASSENGER, KEEP_ON, STOP_PARK,
            AMBIENT_NIGHT, AMBIENT_HEADLAMPS, NIGHT_AUTO, PHONE };
    static final String[] SHARED = { "driver_profiles_enabled", "profile_selected", "profile_scope_version" };

    /** Functions both apps have. */
    public static final int MASSAGE_DRIVER = 1, MASSAGE_PASSENGER = 2, AMBIENT = 3, NIGHT = 4;

    private final Map<String, Object> values;

    private CpState(Map<String, Object> values) { this.values = values; }

    /** From the copied lines (elements of a preferences file, with or without the "map" around them); null = not readable. */
    public static CpState parse(String text) {
        if (text == null) return null;
        StringBuilder b = new StringBuilder("<map>");
        for (String line : text.split("\n")) {
            String l = line.trim();
            if (l.startsWith("<boolean ") || l.startsWith("<int ") || (l.startsWith("<string ") && l.endsWith("</string>"))) b.append(l);
        }
        b.append("</map>");
        Map<String, Object> m = new HashMap<>();
        try {
            Element root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(new ByteArrayInputStream(b.toString().getBytes(StandardCharsets.UTF_8))).getDocumentElement();
            for (Node n = root.getFirstChild(); n != null; n = n.getNextSibling()) {
                if (!(n instanceof Element)) continue;
                Element e = (Element) n;
                String key = e.getAttribute("name"), v = e.getAttribute("value");
                if ("boolean".equals(e.getTagName())) m.put(key, "true".equals(v));
                else if ("int".equals(e.getTagName())) { try { m.put(key, Integer.parseInt(v)); } catch (NumberFormatException ignored) { } }
                else m.put(key, e.getTextContent());
            }
        } catch (Exception e) {
            return null;
        }
        return new CpState(m);
    }

    private boolean flag(String key) { return Boolean.TRUE.equals(values.get(key)); }
    private int number(String key, int fallback) { Object v = values.get(key); return v instanceof Integer ? (Integer) v : fallback; }

    /** Driver profiles are switched on there. */
    public boolean profilesOn() { return flag("driver_profiles_enabled"); }

    public boolean enabled(int profile) {
        Object v = values.get("profile_enabled_" + profile);
        return v instanceof Boolean ? (Boolean) v : profile == 0;
    }

    /** The driver now, 0 to 2. */
    public int active() {
        if (!profilesOn()) return 0;
        int s = Math.max(0, Math.min(PROFILES - 1, number("profile_selected", 0)));
        if (enabled(s)) return s;
        for (int i = 0; i < PROFILES; i++) if (enabled(i)) return i;
        return 0;
    }

    /** The profiles in use: the enabled ones, or only the first when driver profiles are off. */
    public List<Integer> inUse() {
        if (!profilesOn()) return Collections.singletonList(0);
        List<Integer> l = new ArrayList<>();
        for (int i = 0; i < PROFILES; i++) if (enabled(i)) l.add(i);
        return l.isEmpty() ? Collections.singletonList(0) : l;
    }

    public String name(int profile) {
        Object v = values.get("profile_name_" + profile);
        String s = v instanceof String ? ((String) v).trim() : "";
        return s.isEmpty() ? "User " + (profile + 1) : s;
    }

    /** The phone chosen for that driver there, "" = none. */
    public String phone(int profile) {
        Object v = values.get(key(profile, PHONE));
        String s = v instanceof String ? ((String) v).trim().toUpperCase(java.util.Locale.ROOT) : "";
        return s.matches("([0-9A-F]{2}:){5}[0-9A-F]{2}") ? s : "";
    }

    private String key(int profile, String key) { return number("profile_scope_version", 0) >= 1 ? "p" + profile + "_" + key : key; }
    public boolean on(int profile, String key) { return flag(key(profile, key)); }
    public int value(int profile, String key, int fallback) { return number(key(profile, key), fallback); }

    /** 0 = the car decides. */
    public int keepOnMin(int profile) {
        int v = value(profile, KEEP_ON, 0);
        return v == 15 || v == 30 || v == 45 || v == 60 ? v : 0;
    }

    /**
     * The switches of Custom Profiles that make it do this function for that driver, by their names on its screen; empty =
     * it leaves the function alone. Two apps on one function would undo each other, so Carkit's own waits while any is on.
     */
    public List<String> doing(int function, int profile) {
        List<String> l = new ArrayList<>();
        switch (function) {
            case MASSAGE_DRIVER:
            case MASSAGE_PASSENGER: {
                boolean d = function == MASSAGE_DRIVER;
                if (on(profile, d ? WAKE_DRIVER : WAKE_PASSENGER)) l.add("Turn on massage on wake up (" + (d ? "driver" : "passenger") + ")");
                if (on(profile, d ? BELT_DRIVER : BELT_PASSENGER)) l.add("Turn on massage on seatbelt buckle (" + (d ? "driver" : "passenger") + ")");
                // it switches any massage on again that stops too early, also one Carkit stopped
                if (keepOnMin(profile) > 0) l.add("Keep massage On for: set it to Default");
                break;
            }
            case AMBIENT:
                if (on(profile, AMBIENT_NIGHT)) l.add("Turn on ambient lights at night");
                if (on(profile, AMBIENT_HEADLAMPS)) l.add("Turn on ambient lights with headlamps");
                break;
            case NIGHT:
                if (on(profile, NIGHT_AUTO)) l.add("Auto night/day mode based on sunrise/sunset");
                break;
            default:
        }
        return l;
    }

    /** Whether there is anything of this profile that Carkit can take over. */
    public boolean anything(int profile) {
        for (int f = MASSAGE_DRIVER; f <= NIGHT; f++) if (!doing(f, profile).isEmpty()) return true;
        return false;
    }

    /** For the log: never a driver's name. */
    public String describe() {
        StringBuilder b = new StringBuilder(profilesOn() ? "driver profiles on, " + inUse().size() + " in use, now number " + (active() + 1) : "driver profiles off");
        int p = active();
        for (int f = MASSAGE_DRIVER; f <= NIGHT; f++) for (String s : doing(f, p)) if (b.indexOf(s) < 0) b.append("; ").append(s);
        if (profilesOn()) b.append(phone(p).isEmpty() ? "; no phone set" : "; a phone set");
        return b.toString();
    }

    @Override public boolean equals(Object o) { return o instanceof CpState && ((CpState) o).values.equals(values); }
    @Override public int hashCode() { return values.hashCode(); }
}
