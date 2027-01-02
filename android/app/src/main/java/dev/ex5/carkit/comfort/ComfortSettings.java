package dev.ex5.carkit.comfort;

import android.content.Context;
import android.content.SharedPreferences;

import dev.ex5.carkit.profiles.Profiles;
import dev.ex5.carkit.profiles.ScopedPrefs;
import dev.ex5.carkit.profiles.TripCount;

/**
 * 0.9.0: the Comfort page's settings and what its three rules keep across restarts and updates, in the preferences
 * ("comfort"). Everything is off by default. The rules' own state is written with commit(): a head unit that goes down
 * right after must not start a second massage or forget a stop.
 */
public final class ComfortSettings {
    private final SharedPreferences prefs;

    /** The settings of the driver now (0.10.0: per driver profile, as in Custom Profiles). */
    public ComfortSettings(Context context) {
        Profiles.init(context);
        prefs = ScopedPrefs.active(context, "comfort", Profiles.COMFORT_ALL);
    }

    /** Those of one profile (the import). */
    public ComfortSettings(Context context, int profile) { prefs = ScopedPrefs.of(context, "comfort", Profiles.COMFORT_ALL, profile); }

    // ------------------------------------------------------------------ rapid cooling

    public CoolRules.Config cool() {
        CoolRules.Config c = new CoolRules.Config();
        c.on = prefs.getBoolean("coolOn", false);
        c.startC = CoolRules.clamp(prefs.getInt("coolStart", CoolRules.START_DEFAULT), CoolRules.START_MIN, CoolRules.START_MAX);
        c.stopC = CoolRules.clamp(prefs.getInt("coolStop", CoolRules.STOP_DEFAULT), CoolRules.STOP_MIN, CoolRules.STOP_MAX);
        c.maxMin = CoolRules.clamp(prefs.getInt("coolMax", CoolRules.MAX_DEFAULT_MIN), CoolRules.MAX_MIN_MIN, CoolRules.MAX_MAX_MIN);
        c.recirculate = prefs.getBoolean("coolRecirc", true);
        return c;
    }

    public void setCoolOn(boolean on) { prefs.edit().putBoolean("coolOn", on).apply(); }
    public void setCoolStart(int c) { prefs.edit().putInt("coolStart", CoolRules.clamp(c, CoolRules.START_MIN, CoolRules.START_MAX)).apply(); }
    public void setCoolStop(int c) { prefs.edit().putInt("coolStop", CoolRules.clamp(c, CoolRules.STOP_MIN, CoolRules.STOP_MAX)).apply(); }
    public void setCoolMax(int min) { prefs.edit().putInt("coolMax", CoolRules.clamp(min, CoolRules.MAX_MIN_MIN, CoolRules.MAX_MAX_MIN)).apply(); }
    public void setCoolRecirculate(boolean on) { prefs.edit().putBoolean("coolRecirc", on).apply(); }

    public CoolRules.Saved coolSaved() {
        CoolRules.Saved s = new CoolRules.Saved();
        s.leftTrip = prefs.getInt("coolLeftTrip", -1);
        s.leftAt = prefs.getLong("coolLeftAt", 0);
        s.doneTrip = prefs.getInt("coolDoneTrip", -1);
        s.running = prefs.getBoolean("coolRunning", false);
        s.confirmed = prefs.getBoolean("coolConfirmed", false);
        s.startedAt = prefs.getLong("coolStartedAt", 0);
        s.stopOwed = prefs.getBoolean("coolStopOwed", false);
        s.recircOwed = prefs.getInt("coolRecircOwed", CoolRules.UNKNOWN);
        s.recircSet = prefs.getInt("coolRecircSet", CoolRules.UNKNOWN);
        s.last = prefs.getString("coolLast", "");
        s.lastAt = prefs.getLong("coolLastAt", 0);
        return s;
    }

    public void save(CoolRules.Saved s) {
        prefs.edit().putInt("coolLeftTrip", s.leftTrip).putLong("coolLeftAt", s.leftAt).putInt("coolDoneTrip", s.doneTrip)
                .putBoolean("coolRunning", s.running).putBoolean("coolConfirmed", s.confirmed).putLong("coolStartedAt", s.startedAt)
                .putBoolean("coolStopOwed", s.stopOwed).putInt("coolRecircOwed", s.recircOwed).putInt("coolRecircSet", s.recircSet)
                .putString("coolLast", s.last).putLong("coolLastAt", s.lastAt).commit();
    }

    // ------------------------------------------------------------------ the climate off when left

    // [LEAVE] public LeaveRules.Config leave() {
    // [LEAVE]     LeaveRules.Config c = new LeaveRules.Config();
    // [LEAVE]     c.on = prefs.getBoolean("leaveOn", false);
    // [LEAVE]     return c;
    // [LEAVE] }

    // [LEAVE] public void setLeaveOn(boolean on) { prefs.edit().putBoolean("leaveOn", on).apply(); }

    // [LEAVE] public LeaveRules.Saved leaveSaved() {
    // [LEAVE]     LeaveRules.Saved s = new LeaveRules.Saved();
    // [LEAVE]     s.last = prefs.getString("leaveLast", "");
    // [LEAVE]     s.lastAt = prefs.getLong("leaveLastAt", 0);
    // [LEAVE]     s.times = prefs.getInt("leaveTimes", 0);
    // [LEAVE]     return s;
    // [LEAVE] }

    // [LEAVE] public void save(LeaveRules.Saved s) {
    // [LEAVE]     prefs.edit().putString("leaveLast", s.last).putLong("leaveLastAt", s.lastAt).putInt("leaveTimes", s.times).commit();
    // [LEAVE] }

    // ------------------------------------------------------------------ seat massage

    private static String seat(int area) { return area == Ids.DRIVER ? "massageDriver" : "massagePassenger"; }

    public MassageRules.Config massage() {
        MassageRules.Config c = new MassageRules.Config();
        for (int area : new int[] { Ids.DRIVER, Ids.PASSENGER }) {
            MassageRules.SeatConfig s = c.seat(area);
            s.on = prefs.getBoolean(seat(area) + "On", false);
            s.belt = prefs.getBoolean(seat(area) + "Belt", true);
            s.wake = prefs.getBoolean(seat(area) + "Wake", false);
            s.strength = MassageRules.clamp(prefs.getInt(seat(area) + "Strength", 1), 1, 3);
            s.programme = MassageRules.clamp(prefs.getInt(seat(area) + "Programme", 0), 0, MassageRules.PROGRAMMES.length - 1);
        }
        c.everyTrips = MassageRules.clamp(prefs.getInt("massageEvery", MassageRules.EVERY_DEFAULT), MassageRules.EVERY_MIN, MassageRules.EVERY_MAX);
        c.perDay = MassageRules.clamp(prefs.getInt("massagePerDay", MassageRules.DAY_DEFAULT), MassageRules.DAY_MIN, MassageRules.DAY_MAX);
        c.stopInP = prefs.getBoolean("massageStopInP", true);
        c.stopAfterMin = MassageRules.stopAfter(prefs.getInt("massageStopAfter", 0));
        return c;
    }

    public void setMassageOn(int area, boolean on) { prefs.edit().putBoolean(seat(area) + "On", on).apply(); }
    public void setMassageBelt(int area, boolean on) { prefs.edit().putBoolean(seat(area) + "Belt", on).apply(); }
    public void setMassageWake(int area, boolean on) { prefs.edit().putBoolean(seat(area) + "Wake", on).apply(); }
    public void setMassageStrength(int area, int v) { prefs.edit().putInt(seat(area) + "Strength", MassageRules.clamp(v, 1, 3)).apply(); }
    public void setMassageProgramme(int area, int v) {
        prefs.edit().putInt(seat(area) + "Programme", MassageRules.clamp(v, 0, MassageRules.PROGRAMMES.length - 1)).apply();
    }
    public void setMassageEvery(int trips) { prefs.edit().putInt("massageEvery", MassageRules.clamp(trips, MassageRules.EVERY_MIN, MassageRules.EVERY_MAX)).apply(); }
    public void setMassagePerDay(int n) { prefs.edit().putInt("massagePerDay", MassageRules.clamp(n, MassageRules.DAY_MIN, MassageRules.DAY_MAX)).apply(); }
    public void setMassageStopInP(boolean on) { prefs.edit().putBoolean("massageStopInP", on).apply(); }
    public void setMassageStopAfter(int min) { prefs.edit().putInt("massageStopAfter", MassageRules.stopAfter(min)).apply(); }

    /** The driver's own trips; before 0.10.0 the car's trip number was used, which goes on from there. */
    public TripCount trips(int carTrip) {
        boolean used = prefs.getInt(seat(Ids.DRIVER) + "LastTrip", -1) >= 0 || prefs.getInt(seat(Ids.PASSENGER) + "LastTrip", -1) >= 0
                || prefs.getInt(seat(Ids.DRIVER) + "DoneTrip", -1) >= 0;
        return new TripCount(prefs.getInt("massageTrips", used ? Math.max(0, carTrip - 1) : 0), prefs.getInt("massageTripSeen", -1));
    }
    public void save(TripCount t) { prefs.edit().putInt("massageTrips", t.driven).putInt("massageTripSeen", t.last).commit(); }

    public MassageRules.Saved massageSaved(int area) {
        String p = seat(area);
        MassageRules.Saved s = new MassageRules.Saved();
        s.lastTrip = prefs.getInt(p + "LastTrip", -1);
        s.day = prefs.getInt(p + "Day", 0);
        s.today = prefs.getInt(p + "Today", 0);
        s.doneTrip = prefs.getInt(p + "DoneTrip", -1);
        s.run = prefs.getString(p + "Run", MassageRules.R_NONE);
        s.startedAt = prefs.getLong(p + "StartedAt", 0);
        s.leftP = prefs.getBoolean(p + "LeftP", false);
        s.runSince = prefs.getLong(p + "RunSince", s.startedAt);
        s.last = prefs.getString(p + "Last", "");
        s.lastAt = prefs.getLong(p + "LastAt", 0);
        return s;
    }

    public void save(int area, MassageRules.Saved s) {
        String p = seat(area);
        prefs.edit().putInt(p + "LastTrip", s.lastTrip).putInt(p + "Day", s.day).putInt(p + "Today", s.today).putInt(p + "DoneTrip", s.doneTrip)
                .putString(p + "Run", s.run).putLong(p + "StartedAt", s.startedAt).putBoolean(p + "LeftP", s.leftP).putLong(p + "RunSince", s.runSince)
                .putString(p + "Last", s.last).putLong(p + "LastAt", s.lastAt).commit();
    }
}
