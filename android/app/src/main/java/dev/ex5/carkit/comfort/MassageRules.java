package dev.ex5.carkit.comfort;

import java.util.TimeZone;

/**
 * 0.9.0, "Seat massage, but not every time". No Android in it. Off by default; NOT yet tried on
 * the car. Written from the car's own properties; nothing of Custom Profiles is used.
 *
 * Each front seat for itself, once per trip (TripRules.tripNumber): usage mode 13, gear D and that seat's belt buckled, all
 * three for BELT_MS (the belt signal is right only in mode 13: parked, an empty seat reads "buckled"). R, N, P and back to D
 * in the same trip is not a second time. For the passenger the belt decides, as "occupied" flickers there.
 *
 * 0.10.0 (everything Custom Profiles can, and per driver as there): "when the car wakes up" as a second moment, per seat: the
 * car comes out of "off" (usage mode 0 or 1) and somebody sits in that seat within WAKE_MS; whichever comes first counts, once per
 * trip. "How long": with a time chosen, a massage the car stops earlier while driving goes on again until then, and ends
 * then. A stop by the car and one by hand look the same; the car never stopped one within 9 minutes, so an earlier stop
 * is by hand and stays; a later one is answered once, and if it is stopped again within 10 minutes, it stays off.
 * The trips are the driver's own (TripCount), so in.trip is their number, not the car's.
 *
 * Then both limits must allow it: at least everyTrips trips since that seat's last massage, and fewer than perDay today
 * (a day begins at local midnight). If so: the programme (only when one is chosen here), the strength, then on; each only
 * when it differs from what the car reads. It counts only when the seat then really reads 1. Already on by itself (Custom
 * Profiles, or by hand): left alone and not counted.
 *
 * Stop, only for a massage Carkit started: at the shift to P ("Stop in P"), after stopAfterMin (0: the car decides), or
 * when that seat is switched off here. Switched off by the driver or the car: it stays off for that trip.
 *
 * "Start now" ignores the limits but counts for them: usage mode 2, 11 or 13 and somebody in the seat.
 */
public final class MassageRules {
    public static final int UNKNOWN = ComfortCar.UNKNOWN;
    /** 0 = as set in the car; the car's own six, in its order. */
    public static final String[] PROGRAMMES = { "As set in the car", "Full body energising", "Full body relaxation", "Shoulder and back relief",
            "Lumbar and back stretch", "Shoulder and back energising", "Lumbar stretch" };
    public static final String[] STRENGTHS = { "", "Low", "Medium", "High" };
    public static final int EVERY_DEFAULT = 3, EVERY_MIN = 1, EVERY_MAX = 10;
    public static final int DAY_DEFAULT = 1, DAY_MIN = 1, DAY_MAX = 6, NO_DAY_LIMIT = 6;
    /** "How long", 0 = the car decides. */
    public static final int[] STOP_AFTER = { 0, 5, 10, 15, 20, 30, 45, 60 };

    public static final long BELT_MS = 3_000;
    /** How long the seat may take to start (it reads 1 about 1.1 s after the write). */
    public static final long START_MS = 10_000;
    /** A seat that can't be read is waited for this long, then left for this trip. */
    public static final long READ_MS = 60_000;
    public static final long RETRY_MS = 5_000;
    /** How long after the car woke somebody may take to sit down. */
    public static final long WAKE_MS = 120_000;
    /** A run stopped before this was stopped by hand. */
    public static final long BY_HAND_MS = 10 * 60_000;
    public static final int MAX_TRIES = 3;

    public static final String R_NONE = "", R_STARTING = "starting", R_RUNNING = "running", R_AGAIN = "again", R_STOPPING = "stopping";

    public static final class SeatConfig {
        public boolean on;
        /** When: driving off with the belt on; the car waking up. */
        public boolean belt = true, wake;
        /** 1 low, 2 medium, 3 high. */
        public int strength = 1;
        /** 0 as set in the car, 1 to 6. */
        public int programme;
    }

    public static final class Config {
        public final SeatConfig driver = new SeatConfig(), passenger = new SeatConfig();
        public int everyTrips = EVERY_DEFAULT, perDay = DAY_DEFAULT, stopAfterMin;
        public boolean stopInP = true;
        public SeatConfig seat(int area) { return area == Ids.DRIVER ? driver : passenger; }
        public boolean any() { return driver.on || passenger.on; }
    }

    /** One seat's memory, kept across restarts and updates (ComfortSettings). */
    public static final class Saved {
        /** The trip of the last massage that really ran (-1: none yet), and how many ran on which day. */
        public int lastTrip = -1, day, today;
        /** The trip for which this is decided. */
        public int doneTrip = -1;
        public String run = R_NONE;
        /** startedAt: the massage; runSince: since the seat was last switched on for it. */
        public long startedAt, runSince;
        /** The gear has been out of P since it started (a massage started by hand in P does not stop at once). */
        public boolean leftP;
        public String last = "";
        public long lastAt;
    }

    public static final class Inputs {
        public boolean connected;
        public int usage = UNKNOWN, gear = UNKNOWN, trip;
        /** The head unit started with the car just now: its first known usage mode counts as waking up. */
        public boolean fresh;
        public final SeatInputs driver = new SeatInputs(), passenger = new SeatInputs();
        public SeatInputs seat(int area) { return area == Ids.DRIVER ? driver : passenger; }
    }

    public static final class SeatInputs {
        public int belt = UNKNOWN, massage = UNKNOWN, strength = UNKNOWN, programme = UNKNOWN;
        /** Somebody sits there: true, false, or null (not known). */
        public Boolean taken;
    }

    public static final class SeatStatus {
        public boolean on;
        public String run = R_NONE;
        public int massage = UNKNOWN;
        public long since, until;
        /** "in 2 trips", "at the next trip", "tomorrow". */
        public String next = "";
        /** Why "Start now" can't be used, "" = it can. */
        public String nowBlocked = "";
        public int today;
        public String last = "";
        public long lastAt;
    }

    public interface Store { void save(int area, Saved s); }

    private static final class Seat {
        final int area;
        final String name;
        Saved saved;
        long readySince, triedAt;
        int tries;
        String stopWhy = "";
        volatile SeatStatus status = new SeatStatus();
        Seat(int area, String name) { this.area = area; this.name = name; }
    }

    private final Host host;
    private final Store store;
    private final TimeZone tz;
    private final Seat driver = new Seat(Ids.DRIVER, "driver's seat"), passenger = new Seat(Ids.PASSENGER, "passenger's seat");
    private boolean ticks;
    /** The usage mode before, and when the car last came out of "off" (0: not lately). */
    private int usageBefore = UNKNOWN;
    private long wokeAt;

    public MassageRules(Host host, Store store, Saved driver, Saved passenger, TimeZone tz) {
        this.host = host;
        this.store = store;
        this.tz = tz;
        this.driver.saved = driver;
        this.passenger.saved = passenger;
    }

    private Seat seat(int area) { return area == Ids.DRIVER ? driver : passenger; }
    public Saved saved(int area) { return seat(area).saved; }

    /** Another driver: their counts (the running massage is the seat's and goes on; Saved has it from the store). */
    public void driver(Saved driver, Saved passenger) {
        this.driver.saved = driver;
        this.passenger.saved = passenger;
        this.driver.readySince = this.passenger.readySince = 0;
    }
    public SeatStatus status(int area) { return seat(area).status; }
    public boolean needsTicks() { return ticks; }

    public void evaluate(Config c, Inputs in) {
        ticks = false;
        if (in.usage != UNKNOWN) {
            boolean on = in.usage != 0 && in.usage != 1;
            boolean wasOff = usageBefore == 0 || usageBefore == 1 || (usageBefore == UNKNOWN && in.fresh);
            if (on && wasOff) wokeAt = host.now();
            if (!on) wokeAt = 0;
            usageBefore = in.usage;
        }
        one(driver, c, in);
        one(passenger, c, in);
    }

    private void one(Seat s, Config c, Inputs in) {
        long now = host.now();
        if (!s.saved.run.equals(R_NONE)) runs(s, c, in, now);
        automatic(s, c, in, now);
        if (!s.saved.run.equals(R_NONE)) ticks = true;
        publish(s, c, in, now);
    }

    // ------------------------------------------------------------------ by itself, once per trip

    private void automatic(Seat s, Config c, Inputs in, long now) {
        SeatConfig sc = c.seat(s.area);
        SeatInputs si = in.seat(s.area);
        if (s.saved.doneTrip == in.trip) { s.readySince = 0; return; }
        boolean drives = sc.belt && in.usage == 13 && in.gear == Ids.GEAR_D && si.belt == 1;
        boolean wakes = sc.on && sc.wake && wokeAt != 0 && now - wokeAt < WAKE_MS && now >= wokeAt && in.usage != UNKNOWN && Boolean.TRUE.equals(si.taken);
        if (sc.on && sc.wake && wokeAt != 0 && now - wokeAt < WAKE_MS) ticks = true;
        // (nothing wanted at the belt: the trip counts as decided once it drives, as before)
        if (!sc.belt && in.usage == 13 && in.gear == Ids.GEAR_D && (!sc.wake || wokeAt == 0 || now - wokeAt >= WAKE_MS)) { decided(s, in); return; }
        if (!in.connected || (!drives && !wakes)) { s.readySince = 0; return; }
        String moment = (drives ? "belt on, in D" : "the car woke up") + ", trip " + in.trip;
        if (s.readySince == 0 || now < s.readySince) s.readySince = now;
        if (now - s.readySince < BELT_MS) { ticks = true; return; }
        if (!sc.on || !s.saved.run.equals(R_NONE)) { decided(s, in); return; }     // switched on later in this trip: from the next one
        String not = notNow(s.saved, c, in.trip, now);
        if (not != null) {
            decided(s, in);
            host.log(s.name + ": " + moment + ": no massage this time (" + not + "); next: " + next(s.saved, c, in.trip, true, now));
            return;
        }
        if (si.massage == UNKNOWN || unreadable(sc, si)) {
            if (now - s.readySince < READ_MS) { ticks = true; return; }
            decided(s, in);
            result(s, "Not started: the seat's massage can't be read", now);
            return;
        }
        decided(s, in);
        if (si.massage != 0) {
            host.log(s.name + ": the massage is on already (by hand or by another app): left alone, not counted");
            return;
        }
        start(s, sc, si, in, moment, now);
    }

    private void decided(Seat s, Inputs in) {
        s.saved.doneTrip = in.trip;
        s.readySince = 0;
        store.save(s.area, s.saved);
    }

    private static boolean unreadable(SeatConfig sc, SeatInputs si) {
        return si.strength == UNKNOWN || (sc.programme != 0 && si.programme == UNKNOWN);
    }

    /** Why the limits don't allow it in this trip, or null. */
    private String notNow(Saved s, Config c, int trip, long now) {
        if (s.lastTrip >= 0 && trip - s.lastTrip < c.everyTrips) return "at most once every " + trips(c.everyTrips) + ", the last was " + ago(trip - s.lastTrip);
        if (c.perDay < NO_DAY_LIMIT && today(s, now) >= c.perDay) return today(s, now) + " today already, at most " + c.perDay + " a day";
        return null;
    }

    private static String ago(int trips) { return trips <= 0 ? "in this trip" : trips == 1 ? "in the trip before" : trips + " trips ago"; }
    static String trips(int n) { return n == 1 ? "trip" : n + " trips"; }

    private int today(Saved s, long now) { return s.day == ComfortDay.of(now, tz) ? s.today : 0; }

    // ------------------------------------------------------------------ by hand

    /** "Start now". Returns "" when it was sent, else why not. */
    public String startNow(int area, Config c, Inputs in) {
        Seat s = seat(area);
        long now = host.now();
        String not = nowBlocked(s, c, in);
        if (!not.isEmpty()) { host.log(s.name + ": \"Start now\" not done: " + not); return not; }
        boolean ok = start(s, c.seat(area), in.seat(area), in, "\"Start now\"", now);
        evaluate(c, in);
        return ok ? "" : "the car could not be reached";
    }

    /** The same button while Carkit's massage runs. */
    public void stopNow(int area, Config c, Inputs in) {
        Seat s = seat(area);
        if (s.saved.run.equals(R_RUNNING) || s.saved.run.equals(R_STARTING) || s.saved.run.equals(R_AGAIN)) stop(s, "\"Stop\"", host.now());
        evaluate(c, in);
    }

    private String nowBlocked(Seat s, Config c, Inputs in) {
        SeatInputs si = in.seat(s.area);
        if (!s.saved.run.equals(R_NONE)) return "it is running";
        if (!in.connected) return "no connection to the car";
        if (in.usage == UNKNOWN) return "can't tell whether the car is on";
        if (in.usage != 2 && in.usage != 11 && in.usage != 13) return "the car is off";
        if (si.taken == null) return "can't tell if somebody is in the seat";
        if (!si.taken) return "nobody is in the seat";
        if (si.massage == UNKNOWN || unreadable(c.seat(s.area), si)) return "the seat's massage can't be read";
        if (si.massage != 0) return "the massage is on already";
        return "";
    }

    // ------------------------------------------------------------------ on and off

    private boolean start(Seat s, SeatConfig sc, SeatInputs si, Inputs in, String why, long now) {
        if (sc.programme != 0 && si.programme != sc.programme
                && !host.write(Ids.MASSAGE_PROGRAMME, s.area, sc.programme, s.name + ", " + why + ": " + PROGRAMMES[sc.programme])) return false;
        if (si.strength != sc.strength
                && !host.write(Ids.MASSAGE_STRENGTH, s.area, sc.strength, s.name + ", " + why + ": " + STRENGTHS[sc.strength])) return false;
        if (!host.write(Ids.MASSAGE_ON, s.area, 1, s.name + ", " + why)) return false;
        s.saved.run = R_STARTING;
        s.saved.startedAt = s.saved.runSince = now;
        s.saved.leftP = in.gear != Ids.GEAR_P && in.gear != UNKNOWN;
        store.save(s.area, s.saved);
        return true;
    }

    private void runs(Seat s, Config c, Inputs in, long now) {
        Saved v = s.saved;
        SeatInputs si = in.seat(s.area);
        if (now < v.startedAt) v.startedAt = now;
        if (in.gear != UNKNOWN && in.gear != Ids.GEAR_P && !v.leftP) { v.leftP = true; store.save(s.area, v); }
        boolean off = in.usage == 0 || in.usage == 1;
        switch (v.run) {
            case R_STARTING:
                if (si.massage == 1) {
                    v.run = R_RUNNING;
                    int day = ComfortDay.of(now, tz);
                    v.today = v.day == day ? v.today + 1 : 1;
                    v.day = day;
                    v.lastTrip = in.trip;
                    result(s, "Started at " + CoolRules.clock(now, tz), now);
                    host.log(s.name + ": it runs (reads 1, " + (now - v.startedAt) / 100 / 10f + " s after the write): counted, " + v.today + " today, trip " + in.trip);
                } else if (off || now - v.startedAt >= START_MS) {
                    ended(s, "The seat did not start: not counted", now);
                    return;
                }
                break;
            case R_RUNNING:
                if (si.massage == 0 && !off) {
                    boolean driving = in.gear == Ids.GEAR_D || in.gear == Ids.GEAR_R;
                    boolean longer = c.seat(s.area).on && c.stopAfterMin > 0 && now - v.startedAt < c.stopAfterMin * 60_000L;
                    if (longer && driving && now - v.runSince >= BY_HAND_MS && host.write(Ids.MASSAGE_ON, s.area, 1, s.name + ", goes on: " + c.stopAfterMin + " min chosen, stopped after "
                            + CoolRules.mins(now - v.runSince))) {
                        v.run = R_AGAIN;
                        v.runSince = now;
                        store.save(s.area, v);
                        return;
                    }
                    ended(s, "Switched off by you or by the car after " + CoolRules.mins(now - v.startedAt), now);
                    return;
                }
                if (off) { ended(s, "Ended with the car after " + CoolRules.mins(now - v.startedAt), now); return; }
                break;
            case R_AGAIN:
                if (off) { ended(s, "Ended with the car after " + CoolRules.mins(now - v.startedAt), now); return; }
                if (si.massage == 1) { v.run = R_RUNNING; store.save(s.area, v); }
                else if (now - v.runSince >= START_MS) { ended(s, "Stopped by the car after " + CoolRules.mins(now - v.startedAt), now); return; }
                else return;
                break;
            default:
                if (si.massage == 0 || off) { ended(s, "Stopped after " + CoolRules.mins(now - v.startedAt) + (s.stopWhy.isEmpty() ? "" : " (" + s.stopWhy + ")"), now); return; }
                if (si.massage == 1 && now - s.triedAt >= RETRY_MS) {
                    if (s.tries >= MAX_TRIES) { ended(s, "The seat did not stop after " + MAX_TRIES + " tries: switch it off on the car's screen", now); return; }
                    send(s, now);
                }
                return;
        }
        if (!v.run.equals(R_RUNNING)) return;
        if (!c.seat(s.area).on) stop(s, "switched off in Carkit", now);
        else if (c.stopInP && v.leftP && in.gear == Ids.GEAR_P) stop(s, "in P", now);
        else if (c.stopAfterMin > 0 && now - v.startedAt >= c.stopAfterMin * 60_000L) stop(s, "after " + c.stopAfterMin + CoolRules.NB + "min", now);
    }

    private void stop(Seat s, String why, long now) {
        s.saved.run = R_STOPPING;
        s.stopWhy = why;
        s.tries = 0;
        store.save(s.area, s.saved);
        send(s, now);
    }

    private void send(Seat s, long now) {
        s.triedAt = now;
        if (host.write(Ids.MASSAGE_ON, s.area, 0, s.name + ", " + (s.stopWhy.isEmpty() ? "Carkit started it" : s.stopWhy))) s.tries++;
    }

    private void ended(Seat s, String what, long now) {
        s.saved.run = R_NONE;
        s.stopWhy = "";
        result(s, what, now);
    }

    private void result(Seat s, String what, long now) {
        s.saved.last = what;
        s.saved.lastAt = now;
        store.save(s.area, s.saved);
        host.log(s.name + ": " + what);
    }

    // ------------------------------------------------------------------ status

    /**
     * When the next one is due: "in 3 trips" is the third drive from now. thisTripDone: this trip has had its look (or is
     * not driving), so the next chance is the next drive.
     */
    String next(Saved s, Config c, int trip, boolean thisTripDone, long now) {
        int chance = thisTripDone ? trip + 1 : trip;
        int due = s.lastTrip < 0 ? chance : Math.max(chance, s.lastTrip + c.everyTrips);
        int k = due - chance + 1;
        boolean dayFull = c.perDay < NO_DAY_LIMIT && today(s, now) >= c.perDay;
        if (k <= 1) return dayFull ? "tomorrow" : "at the next trip";
        return "in " + k + " trips" + (dayFull ? ", tomorrow at the earliest" : "");
    }

    private void publish(Seat s, Config c, Inputs in, long now) {
        SeatStatus t = new SeatStatus();
        Saved v = s.saved;
        t.on = c.seat(s.area).on;
        t.run = v.run;
        t.massage = in.seat(s.area).massage;
        t.since = v.startedAt;
        t.until = c.stopAfterMin > 0 ? v.startedAt + c.stopAfterMin * 60_000L : 0;
        t.today = today(v, now);
        boolean done = v.doneTrip == in.trip;
        if (in.usage == 13 && !done && notNow(v, c, in.trip, now) == null) t.next = c.seat(s.area).belt ? "in this trip, in D with the belt on" : "the next time the car wakes up";
        else t.next = next(v, c, in.trip, done, now);
        t.nowBlocked = nowBlocked(s, c, in);
        t.last = v.last;
        t.lastAt = v.lastAt;
        s.status = t;
    }

    public static int clamp(int v, int min, int max) { return Math.max(min, Math.min(max, v)); }

    /** One of STOP_AFTER (anything else: 0, the car decides). */
    public static int stopAfter(int min) {
        for (int m : STOP_AFTER) if (m == min) return m;
        return 0;
    }
}
