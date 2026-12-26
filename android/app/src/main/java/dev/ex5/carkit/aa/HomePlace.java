package dev.ex5.carkit.aa;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * The home location's quality (0.8.7), with no Android in it: which position is good enough to be set as home, what the screen
 * says about the stored one (how it was set, when, how accurate), and how the accuracy goes along when learning moves the point.
 */
public final class HomePlace {
    private HomePlace() {}

    /** Set by hand: only a position at least this accurate (metres), and at most this old. */
    public static final float GOOD_M = 25;
    public static final long FRESH_MS = 10_000;
    /** "Set to here" gives up after this long without a good position, and in any case after MOST_MS (it runs only while its dialog is open). */
    public static final long GIVE_UP_MS = 90_000, MOST_MS = 5 * 60_000;

    /** Why a position cannot be set as home; "" = it can. */
    public static String refuse(boolean gps, float accuracy, long ageMs) {
        if (!gps) return "no position from the satellites yet";
        if (Float.isNaN(accuracy) || accuracy <= 0) return "how accurate the position is, is not known";
        if (accuracy > GOOD_M) return "the position is accurate to " + meters(accuracy) + " only, and " + meters(GOOD_M) + " or better is needed";
        if (ageMs > FRESH_MS) return "the last position is " + (ageMs / 1000) + " s old";
        return "";
    }

    /** "Learnt on your home Wi-Fi (2 days ago). Accurate to about 8 m". */
    public static String describe(String by, long at, float accuracy, long now, TimeZone zone) {
        String how = "learnt".equals(by) ? "Learnt on your home Wi-Fi" : "Set by you";
        String when = "";
        if (at > 0) {
            SimpleDateFormat f = new SimpleDateFormat("d MMM", Locale.US);
            f.setTimeZone(zone);
            when = " on " + f.format(new Date(at)) + " (" + age(at, now, zone) + ")";
        }
        return how + when + ". " + (Float.isNaN(accuracy) || accuracy <= 0 ? "How accurate it is, is not known: look on the map, or set it again" : "Accurate to about " + meters(accuracy));
    }

    /** In calendar days: today, yesterday, 3 days ago. */
    static String age(long at, long now, TimeZone zone) {
        long d = day(now, zone) - day(at, zone);
        return d <= 0 ? "today" : d == 1 ? "yesterday" : d + " days ago";
    }

    private static long day(long at, TimeZone zone) {
        Calendar c = Calendar.getInstance(zone, Locale.US);
        c.setTimeInMillis(at);
        return Math.floorDiv(at + c.get(Calendar.ZONE_OFFSET) + c.get(Calendar.DST_OFFSET), 86_400_000L);
    }

    public static String meters(float m) { return (int) Math.ceil(m) + " m"; }

    /**
     * The accuracy of a home point that was moved to lie at most awayM from a position accurate to fixM, by this share of the way:
     * the better of what both say about it (NaN = not known).
     */
    static float moved(float oldM, float fixM, double share, double awayM) {
        if (Float.isNaN(fixM)) return Float.NaN;
        double byFix = fixM + awayM;
        return (float) (Float.isNaN(oldM) ? byFix : Math.min(byFix, (1 - share) * oldM + share * fixM));
    }

    /** One search for a good position, while the dialog "Set to here" is open. */
    public static final class Search {
        public static final int LOOKING = 0, ROUGH = 1, GOOD = 2, GAVE_UP = 3;
        private final long from;
        private long goodAt, at;
        public double lat = Double.NaN, lon = Double.NaN;
        public float accuracy = Float.NaN;
        private float best = Float.NaN;

        public Search(long now) { from = now; }

        /** A position from the satellites. */
        public void fix(double lat, double lon, float accuracy, long now) {
            this.lat = lat;
            this.lon = lon;
            this.accuracy = accuracy;
            at = now;
            if (!Float.isNaN(accuracy) && !(accuracy >= best)) best = accuracy;
            if (refuse(true, accuracy, 0).isEmpty()) goodAt = now;
        }

        public int state(long now) {
            if (now - from > MOST_MS || now - Math.max(from, goodAt) > GIVE_UP_MS) return GAVE_UP;
            if (at == 0 || now - at > FRESH_MS) return LOOKING;
            return refuse(true, accuracy, now - at).isEmpty() ? GOOD : ROUGH;
        }

        public String text(long now) {
            switch (state(now)) {
                case GOOD: return "Accurate to " + meters(accuracy) + ": good enough";
                case ROUGH: return Float.isNaN(accuracy) ? "Looking for more satellites…" : "Accurate to " + meters(accuracy) + ": not good enough yet";
                case GAVE_UP: return "No accurate position found" + (Float.isNaN(best) ? "" : ": the best was " + meters(best) + ", and " + meters(GOOD_M) + " or better is needed")
                        + ". A roof or a garage blocks the satellites. Nothing was changed";
                default: return "Looking for satellites… (at most " + (GIVE_UP_MS / 1000) + " seconds)";
            }
        }
    }
}
