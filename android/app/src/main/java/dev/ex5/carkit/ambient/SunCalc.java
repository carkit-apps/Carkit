package dev.ex5.carkit.ambient;

import java.util.ArrayList;
import java.util.List;

/**
 * Sunrise and sunset, computed on the head unit (no network), with the equations of NOAA's solar calculator
 * (https://gml.noaa.gov/grad/solcalc/, after Jean Meeus, "Astronomical Algorithms"). Accurate to about a minute
 * between the polar circles; sunrise and sunset are when the top of the sun's disc meets the horizon (90.833° from
 * the zenith, refraction included).
 *
 * Nothing of Android in here: SunCalcTest checks it against published times.
 */
public final class SunCalc {
    private SunCalc() {}

    public static final long DAY_MS = 86_400_000L;
    private static final double ZENITH = 90.833;

    public static final int NORMAL = 0, POLAR_NIGHT = 1, MIDNIGHT_SUN = 2;

    /** One solar day at a place: its sunrise and sunset (clock time, ms), or that the sun does not rise or set. */
    public static final class Day {
        public final int kind;
        public final long rise, set;
        Day(int kind, long rise, long set) { this.kind = kind; this.rise = rise; this.set = set; }
    }

    /** A sunrise or a sunset. */
    public static final class Event {
        public final boolean rise;
        public final long at;
        public Event(boolean rise, long at) { this.rise = rise; this.at = at; }
        @Override public String toString() { return (rise ? "rise" : "set") + "@" + at; }
    }

    /** The day number (days since 1 January 1970, UTC) of the solar day at this longitude that contains this moment. */
    public static long dayIndex(long utcMs, double lonDeg) {
        return Math.floorDiv(utcMs + (long) (lonDeg / 360.0 * DAY_MS), DAY_MS);
    }

    /** Sunrise and sunset of a solar day (see dayIndex). Latitude north positive, longitude east positive. */
    public static Day day(long dayIndex, double latDeg, double lonDeg) {
        double jd0 = dayIndex + 2440587.5;          // Julian day at 0h UTC of that date
        long day0 = dayIndex * DAY_MS;
        Double rise = riseSet(true, jd0, latDeg, lonDeg);
        Double set = riseSet(false, jd0, latDeg, lonDeg);
        if (rise == null || set == null) {
            // The sun stays above or below the horizon all day: which one, from its height at solar noon.
            double t = century(jd0 + 0.5 - lonDeg / 360.0);
            double noonAltitude = 90.0 - Math.abs(latDeg - declination(t));
            return new Day(noonAltitude > 90.0 - ZENITH ? MIDNIGHT_SUN : POLAR_NIGHT, 0, 0);
        }
        return new Day(NORMAL, day0 + Math.round(rise * 60_000.0), day0 + Math.round(set * 60_000.0));
    }

    /** Every sunrise and sunset from `fromDays` solar days before this moment to `toDays` after, in time order. */
    public static List<Event> events(long utcMs, double latDeg, double lonDeg, int fromDays, int toDays) {
        long today = dayIndex(utcMs, lonDeg);
        List<Event> out = new ArrayList<>();
        for (long d = today - fromDays; d <= today + toDays; d++) {
            Day day = day(d, latDeg, lonDeg);
            if (day.kind != NORMAL) continue;
            out.add(new Event(true, day.rise));
            out.add(new Event(false, day.set));
        }
        out.sort((a, b) -> Long.compare(a.at, b.at));
        return out;
    }

    // ------------------------------------------------------------------ NOAA's equations

    /** Minutes after 0h UTC of the date, or null when the sun does not rise (or set) that day. */
    private static Double riseSet(boolean rise, double jd0, double lat, double lon) {
        Double first = riseSetOnce(rise, jd0, lat, lon);
        if (first == null) return null;
        // Once more, with the sun's position at the time just found (as NOAA's calculator does).
        Double second = riseSetOnce(rise, jd0 + first / 1440.0, lat, lon);
        return second != null ? second : first;
    }

    private static Double riseSetOnce(boolean rise, double jd, double lat, double lon) {
        double t = century(jd);
        double eqTime = equationOfTime(t);
        double decl = declination(t);
        double latR = Math.toRadians(lat), declR = Math.toRadians(decl);
        double arg = Math.cos(Math.toRadians(ZENITH)) / (Math.cos(latR) * Math.cos(declR)) - Math.tan(latR) * Math.tan(declR);
        if (arg > 1.0 || arg < -1.0 || Double.isNaN(arg)) return null;
        double hourAngle = Math.toDegrees(Math.acos(arg));
        if (!rise) hourAngle = -hourAngle;
        // Minutes after 0h UTC of the date (jd only moves the sun's position, not the origin).
        return 720.0 - 4.0 * (lon + hourAngle) - eqTime;
    }

    private static double century(double jd) { return (jd - 2451545.0) / 36525.0; }

    private static double meanLongitude(double t) {
        double l0 = 280.46646 + t * (36000.76983 + t * 0.0003032);
        l0 %= 360.0;
        return l0 < 0 ? l0 + 360.0 : l0;
    }

    private static double meanAnomaly(double t) { return 357.52911 + t * (35999.05029 - 0.0001537 * t); }

    private static double eccentricity(double t) { return 0.016708634 - t * (0.000042037 + 0.0000001267 * t); }

    private static double equationOfCenter(double t) {
        double m = Math.toRadians(meanAnomaly(t));
        return Math.sin(m) * (1.914602 - t * (0.004817 + 0.000014 * t)) + Math.sin(2 * m) * (0.019993 - 0.000101 * t) + Math.sin(3 * m) * 0.000289;
    }

    private static double apparentLongitude(double t) {
        double omega = 125.04 - 1934.136 * t;
        return meanLongitude(t) + equationOfCenter(t) - 0.00569 - 0.00478 * Math.sin(Math.toRadians(omega));
    }

    private static double obliquity(double t) {
        double seconds = 21.448 - t * (46.8150 + t * (0.00059 - t * 0.001813));
        double e0 = 23.0 + (26.0 + seconds / 60.0) / 60.0;
        return e0 + 0.00256 * Math.cos(Math.toRadians(125.04 - 1934.136 * t));
    }

    private static double declination(double t) {
        return Math.toDegrees(Math.asin(Math.sin(Math.toRadians(obliquity(t))) * Math.sin(Math.toRadians(apparentLongitude(t)))));
    }

    /** In minutes. */
    private static double equationOfTime(double t) {
        double epsilon = Math.toRadians(obliquity(t));
        double l0 = Math.toRadians(meanLongitude(t));
        double e = eccentricity(t);
        double m = Math.toRadians(meanAnomaly(t));
        double y = Math.tan(epsilon / 2.0);
        y *= y;
        double v = y * Math.sin(2 * l0) - 2.0 * e * Math.sin(m) + 4.0 * e * y * Math.sin(m) * Math.cos(2 * l0)
                - 0.5 * y * y * Math.sin(4 * l0) - 1.25 * e * e * Math.sin(2 * m);
        return Math.toDegrees(v) * 4.0;
    }

    /** Sunset moved earlier by `before`, sunrise later by `after`; in time order again. */
    public static List<SunCalc.Event> shift(List<SunCalc.Event> events, long before, long after) {
        List<SunCalc.Event> out = new ArrayList<>();
        for (SunCalc.Event e : events) out.add(new SunCalc.Event(e.rise, e.rise ? e.at + after : e.at - before));
        out.sort((a, b) -> Long.compare(a.at, b.at));
        return out;
    }

}
