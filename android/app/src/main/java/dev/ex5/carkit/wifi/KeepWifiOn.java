package dev.ex5.carkit.wifi;

import java.io.InputStream;
import java.util.concurrent.TimeUnit;

/**
 * 0.6.5: the car's own "keep Wi-Fi on" switch.
 *
 * The car's power service (com.ecarx.oem.carpowercustom) switches Wi-Fi off at every change of
 * the display's power state except "all on", and back on at "all on". It leaves Wi-Fi alone when the system property
 * vendor.keep.wifion is not "0". Other car tools set it for good ("Enable Wi-Fi on sleep"); Carkit sets it to "1"
 * only while it holds Wi-Fi at home (plugged in, or parked at home with "even when not plugged in"), and puts back the
 * value it found when it lets go. A value that was not "0" when Carkit came (something else set it) is never changed.
 *
 * The property is written with the shell's setprop: on this car SELinux is permissive, so the property service lets
 * an ordinary app write it (the denial is only logged). Where it is refused (another car, the emulator) nothing
 * changes and the switch-on-again rule in WifiRules does the work alone.
 */
public final class KeepWifiOn {
    public static final String PROP = "vendor.keep.wifion";

    /** The value found before Carkit set it; null while Carkit has not set it. */
    private String before;
    private String lastError = "";

    public static String read() {
        try {
            Object v = Class.forName("android.os.SystemProperties").getMethod("get", String.class).invoke(null, PROP);
            return v == null ? "" : v.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** Is the car's power service there at all (the property only means something on the car)? */
    public static boolean carHasIt() {
        return !read().isEmpty();
    }

    public synchronized boolean active() {
        return before != null;
    }

    public synchronized String lastError() {
        return lastError;
    }

    /** Sets the property to "1". Returns a line for the log, or null when nothing was done. */
    public synchronized String on() {
        String now = read();
        if (before != null) {
            if ("1".equals(now)) return null;
            // something put it back while held: set it again
            return set("1") ? "the car's \"keep Wi-Fi on\" (" + PROP + ") was " + q(now) + " again: set to 1 again"
                            : "could not set " + PROP + " to 1 again: " + lastError;
        }
        if (now.isEmpty()) return null;                       // not this car's kind: nothing to do
        if (!"0".equals(now)) return null;                    // set by something else: left as it is
        if (!set("1")) return "could not set the car's \"keep Wi-Fi on\" (" + PROP + "): " + lastError + " (Wi-Fi is switched on again after each switch-off instead)";
        before = now;
        return "the car's \"keep Wi-Fi on\" (" + PROP + ") set to 1: its power service leaves Wi-Fi on while Carkit holds it";
    }

    /** Puts back the value found before. Returns a line for the log, or null when nothing was done. */
    public synchronized String off() {
        if (before == null) return null;
        String back = before;
        before = null;
        if (back.equals(read())) return null;
        return set(back) ? "the car's \"keep Wi-Fi on\" (" + PROP + ") back to " + back
                         : "could not put " + PROP + " back to " + back + ": " + lastError;
    }

    private boolean set(String value) {
        try {
            Process p = new ProcessBuilder("setprop", PROP, value).redirectErrorStream(true).start();
            StringBuilder out = new StringBuilder();
            try (InputStream in = p.getInputStream()) {
                byte[] b = new byte[512];
                int n;
                while ((n = in.read(b)) > 0 && out.length() < 2000) out.append(new String(b, 0, n));
            }
            if (!p.waitFor(5, TimeUnit.SECONDS)) { p.destroy(); lastError = "setprop did not finish"; return false; }
            if (value.equals(read())) { lastError = ""; return true; }
            lastError = "setprop exit " + p.exitValue() + (out.length() > 0 ? ": " + out.toString().trim() : "");
            return false;
        } catch (Exception e) {
            lastError = e.toString();
            return false;
        }
    }

    private static String q(String s) {
        return s.isEmpty() ? "(not set)" : s;
    }
}
