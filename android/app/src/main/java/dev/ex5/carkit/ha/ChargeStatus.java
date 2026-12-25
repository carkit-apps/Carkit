package dev.ex5.carkit.ha;

import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

import dev.ex5.carkit.charge.ChargeLimiter;

/**
 * 0.8.6: Home Assistant's "Charge status" (sensor charge_status) and "Next 100 % charge" (sensor next_full_charge),
 * worked out in the main process from what the charge limit knows, and handed to the bridge as settings.
 *
 * charge_status, first match:
 *   - unplugged: the cable is out;
 *   - charging: the car's charge state 2 (ChargeLimiter.Status.charging);
 *   - full: the charge ended at a limit Carkit knows of: Carkit's own stop at its limit (this plug-in), the battery at
 *     or above the limit in force today (98 %, or 100 % on a "Charge to 100 %" day), or a 100 % charge reached;
 *   - paused: stopped by Home Assistant (the Charging switch turned off);
 *   - stopped: stopped by a person through Carkit (its button, the stop shortcut, unlocking twice, the door rule, the
 *     home-screen button, the notification);
 *   - full: stopped for no cause Carkit knows (charge state 0, 25 or another), with the battery at or within 1 % of
 *     the limit in force or of the car's own (taken as 100 %: Carkit does not read the car's own setting);
 *   - plugged: anything else.
 * The reason lives in the charge limit's saved state (manualStopAt/By, stopAt), so it is the same after the head unit
 * restarts; charging again or an unplug ends it there. Not known (no car, no plug value): null, nothing is sent and
 * Home Assistant keeps the retained value.
 */
public final class ChargeStatus {
    private ChargeStatus() {}

    public static final String CHARGING = "charging", FULL = "full", STOPPED = "stopped", PAUSED = "paused", PLUGGED = "plugged", UNPLUGGED = "unplugged";
    public static final String[] VALUES = { CHARGING, FULL, STOPPED, PAUSED, PLUGGED, UNPLUGGED };
    /** Who stops through Home Assistant (ChargeLimiter.manualStop's "who"). */
    public static final String HA = "Home Assistant";
    /** "Within 1 %" of a limit counts as at it when the cause is not known. */
    public static final float NEAR_PCT = 1.0f;
    /** The car's own charge limit, as Carkit takes it (it does not read the car's setting). */
    public static final float CAR_LIMIT_PCT = 100f;

    public static String of(ChargeLimiter.Status s) {
        if (s == null || !s.connected || s.plug == ChargeLimiter.UNKNOWN) return null;
        if (!s.plugged) return UNPLUGGED;
        if (s.charging) return CHARGING;
        float ceiling = s.startCeiling >= ChargeLimiter.FULL_PCT ? 100f : s.startCeiling;
        boolean socKnown = !Float.isNaN(s.soc);
        if (s.stopAt != 0 && s.exempt.isEmpty()) return FULL;                         // Carkit's own stop at its limit
        if (ChargeLimiter.EXEMPT_FULL.equals(s.exempt)) return FULL;                   // a 100 % charge reached
        if (socKnown && s.soc >= s.startCeiling) return FULL;                          // at the limit in force today
        if (s.manualStopAt != 0) return HA.equals(s.manualStopBy) ? PAUSED : STOPPED;
        if (socKnown && (s.soc >= ceiling - NEAR_PCT || s.soc >= CAR_LIMIT_PCT - NEAR_PCT)) return FULL;
        return PLUGGED;
    }

    /**
     * The day of the next "Charge to 100 %" (yyyy-MM-dd in the head unit's time zone), or null when none is planned:
     * today while one is asked for ("Charge to 100 % next time") or owed or under way; otherwise the day the next one
     * falls due ("full charge every N days"), never before today.
     */
    public static String nextFull(ChargeLimiter.Status s, boolean fullNext, long now, TimeZone tz) {
        boolean today = fullNext || (s != null && (ChargeLimiter.EXEMPT_ONCE.equals(s.exempt) || ChargeLimiter.EXEMPT_DUE.equals(s.exempt)));
        if (today) return day(now, tz);
        if (s == null || s.nextFullDueAt <= 0) return null;
        return day(Math.max(now, s.nextFullDueAt), tz);
    }

    static String day(long at, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz, Locale.ROOT);
        c.setTimeInMillis(at);
        return String.format(Locale.ROOT, "%04d-%02d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH));
    }
}
