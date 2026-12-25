package dev.ex5.carkit.awake;

import android.content.Context;
import android.content.pm.PackageManager;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * 0.8.0: whether the car's stock Camping mode runs, from Android's list of activities ("dumpsys activity activities").
 * Camping mode holds Parking Comfort exactly while its screen exists (com.flyme.auto.scenedirector's
 * .activities.camping.RealCampingActivity, started by .activities.camping.CampingActivity): its presenter writes 1 when
 * the screen is made and 0 when it is destroyed (the car's log, "CampingPresenter: CarEnergyManager
 * STATE_START" / "STATE_DEATH"; and once Android trimmed the screen away and Parking Comfort went to 0
 * with it). Its screen being in the background (stopped) still counts as running.
 *
 * Needs android.permission.DUMP and android.permission.PACKAGE_USAGE_STATS (both development permissions, given once
 * over ADB: pm grant ... DUMP, pm grant ... PACKAGE_USAGE_STATS): Android's activity manager answers a dump only to a
 * caller holding both (DumpUtils.checkDumpAndUsageStatsPermission; found on the emulator: DUMP alone is
 * refused). Without them the answer is UNKNOWN, and then Carkit never holds the car, nor switches a hold off. Read
 * only: nothing is started.
 */
public final class CampingCheck {
    /** The real one: an ActivityRecord of the Camping screens, short or long form of the component. */
    static final String CAMPING = "com\\.flyme\\.auto\\.scenedirector/\\S*\\.camping\\.\\w*CampingActivity";

    private CampingCheck() {}

    public static final class Result {
        public final int answer;
        public final String why;
        public final String line;
        Result(int answer, String why, String line) { this.answer = answer; this.why = why; this.line = line; }
    }

    public static boolean permitted(Context c) { return missing(c).isEmpty(); }

    /** The permissions still to give, "" when none: "DUMP", "PACKAGE_USAGE_STATS" or both (space between). */
    public static String missing(Context c) {
        String m = "";
        if (c.checkSelfPermission(android.Manifest.permission.DUMP) != PackageManager.PERMISSION_GRANTED) m = "DUMP";
        if (c.checkSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) != PackageManager.PERMISSION_GRANTED) m = (m + " PACKAGE_USAGE_STATS").trim();
        return m;
    }

    /** Looks now (blocking, at most 5 s). match: the pattern of the activity that counts ("" = Camping's). */
    static Result look(Context c, String match) {
        String miss = missing(c);
        if (!miss.isEmpty()) return new Result(AwakeRules.UNKNOWN, "Carkit has no " + miss.replace(" ", " or ") + " permission", "");
        Process p = null;
        try {
            p = new ProcessBuilder("dumpsys", "activity", "activities").redirectErrorStream(true).start();
            final InputStream in = p.getInputStream();
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            Thread reader = new Thread(() -> {
                byte[] buf = new byte[8192];
                int n;
                try { while ((n = in.read(buf)) > 0) { synchronized (out) { if (out.size() < 4_000_000) out.write(buf, 0, n); } } } catch (java.io.IOException ignored) { }
            }, "camping-check");
            reader.start();
            if (!p.waitFor(5, TimeUnit.SECONDS)) return new Result(AwakeRules.UNKNOWN, "Android's list of activities didn't come within 5 s", "");
            reader.join(2000);
            String text;
            synchronized (out) { text = out.toString("UTF-8"); }
            return parse(text, match);
        } catch (Exception e) {
            return new Result(AwakeRules.UNKNOWN, "Android's list of activities could not be read: " + e.getClass().getSimpleName(), "");
        } finally {
            if (p != null) p.destroy();
        }
    }

    /** The answer from the list's text: YES when an activity record ("Hist #") matches, NO when the list is complete without one. */
    public static Result parse(String dump, String match) {
        if (dump == null || !dump.contains("ACTIVITY MANAGER ACTIVITIES")) {
            String first = dump == null ? "" : dump.trim();
            int nl = first.indexOf('\n');
            if (nl > 0) first = first.substring(0, nl);
            if (first.length() > 160) first = first.substring(0, 160);
            return new Result(AwakeRules.UNKNOWN, first.contains("Permission Denial") ? "Android refused the list of activities (\"" + first + "\")"
                    : "Android's list of activities was not complete" + (first.isEmpty() ? "" : " (\"" + first + "\")"), "");
        }
        Pattern p = Pattern.compile(match == null || match.isEmpty() ? CAMPING : match);
        for (String line : dump.split("\n")) {
            if (!line.contains("Hist #")) continue;
            if (p.matcher(line).find()) return new Result(AwakeRules.YES, "", line.trim());
        }
        return new Result(AwakeRules.NO, "", "");
    }
}
