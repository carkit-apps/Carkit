package dev.ex5.carkit.comfort;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 0.9.0, "Rapid cooling when driving off". No Android in it (ComfortModule is the Android side). Off by
 * default; NOT yet tried on the car.
 *
 * Start, once per trip (TripRules.tripNumber): the car leaves P = usage mode 13, gear R or D and the driver's seat occupied,
 * all three at once. Fetching something gives mode 2 and never 13, so it does not count. From that moment, for LOOK_MS (the
 * first cabin temperature can be late): as soon as the cabin reads the start value or more, and the car's Rapid Cooling
 * reads 0, 0x21207677 = 1 is written. Already on by hand: left alone for this trip.
 *
 * Stop (0 is written, only when Carkit started it and it still reads 1):
 *   - the cabin at or below the stop value for HOLD_MS in a row. The sensor reads low while cold air blows
 *     (21.8, and 25.0 a few seconds after the fan stopped), so a single low reading is not enough;
 *   - the time limit;
 *   - the driving mode ended (out of 13 for LEFT_MS; a few seconds without it is nothing), or this was switched off.
 * When the driver or the car switches it off, it stays off for that trip. A stop that cannot be sent (the car is off, or
 * the link is gone) is saved and settled at the first reading after: still on, then off; off, then nothing.
 *
 * "Recirculate during Rapid Cooling" (0.12.0: on by default, a function of its own): whenever the car's Rapid Cooling runs,
 * whoever started it. The car does not do it itself: it sets the lowest temperature, fan 9 and seat
 * ventilation 3 and leaves recirculation on automatic (0), with the cabin hotter than outside and colder. A 1 or a 3 written
 * meanwhile holds, and stays after the end, so it is put back here (the car takes that with the climate off too).
 *   - Fresh air (3) while the cabin is hotter than outside, then recirculation (1) to the end. A temperature that can't be
 *     read: recirculation at once. The sensor reads low while cold air blows, so from the first write on the cabin counts as
 *     hotter until it reads BLOWS_LOW_C under the outside.
 *   - What was set before is saved and goes back at the end, unless somebody changed it meanwhile: then it is left alone.
 */
public final class CoolRules {
    public static final int UNKNOWN = ComfortCar.UNKNOWN;
    public static final int START_DEFAULT = 35, START_MIN = 28, START_MAX = 45;
    public static final int STOP_DEFAULT = 26, STOP_MIN = 20, STOP_MAX = 27;
    public static final int MAX_DEFAULT_MIN = 10, MAX_MIN_MIN = 3, MAX_MAX_MIN = 30;

    /** After driving off: how long the cabin's temperature is looked at. */
    public static final long LOOK_MS = 60_000;
    /** At or below the stop value for this long in a row. */
    public static final long HOLD_MS = 60_000;
    /** Out of the driving mode for this long: the drive is over (usage mode 0 or 1: at once). */
    public static final long LEFT_MS = 10_000;
    /** The car should read 1 this long after the write, or it did not take it. */
    public static final long CONFIRM_MS = 60_000;
    public static final long RETRY_MS = 10_000;
    public static final int MAX_TRIES = 3;
    /** The climate in the log: every LOG_MS while it runs, at most LOG_FOR_MS, and AFTER_LOGS times after the end. */
    public static final long LOG_MS = 10_000, LOG_FOR_MS = 15 * 60_000;
    public static final int AFTER_LOGS = 3;
    /** 0.12.0: see above. A mode written and not read back after RECIRC_MS: somebody else's, or not taken. */
    public static final float BLOWS_LOW_C = 3;
    public static final long RECIRC_MS = 5_000;

    public static final String S_OFF = "off", S_WAITING = "waiting", S_LOOKING = "looking", S_STARTING = "starting", S_RUNNING = "running",
            S_STOPPING = "stopping", S_DONE = "done";

    public static final class Config {
        public boolean on;
        public int startC = START_DEFAULT, stopC = STOP_DEFAULT, maxMin = MAX_DEFAULT_MIN;
        public boolean recirculate = true;
    }

    /** Kept across restarts (ComfortSettings). */
    public static final class Saved {
        /** The trip in which the car last drove off, and when (wall ms). */
        public int leftTrip = -1;
        public long leftAt;
        /** The trip for which everything is decided: nothing starts in it any more. */
        public int doneTrip = -1;
        /** Carkit's own rapid cooling: running since; confirmed = the car read 1 after the write. */
        public boolean running, confirmed;
        public long startedAt;
        /** A stop still to be sent. */
        public boolean stopOwed;
        /** The recirculation mode to put back (UNKNOWN: none). */
        public int recircOwed = UNKNOWN;
        /** 0.12.0: what Carkit has set meanwhile (UNKNOWN: nothing). */
        public int recircSet = UNKNOWN;
        public String last = "";
        public long lastAt;
    }

    public static final class Inputs {
        public boolean connected;
        public int usage = UNKNOWN, gear = UNKNOWN, driverSeat = UNKNOWN, rapid = UNKNOWN, recirc = UNKNOWN;
        public float cabin = Float.NaN, outside = Float.NaN;
        public int trip;
        /** The climate in one line, for the log. */
        public String climate = "";
    }

    public static final class Status {
        public String state = S_OFF;
        public String why = "";
        public boolean on, recircOwed;
        public float cabin = Float.NaN;
        public int startC = START_DEFAULT, stopC = STOP_DEFAULT;
        /** Running: since, and the time limit (wall ms). */
        public long since, until;
        public String last = "";
        public long lastAt;
    }

    public interface Store { void save(Saved s); }

    private final Host host;
    private final Store store;
    private final Saved saved;
    private Status status = new Status();
    private String why = "";
    private long lowSince, notDrivingSince, stopTriedAt, startRefusedAt;
    private int stopTries;
    private long lastLogAt, logFrom;
    private int afterLogs;
    private boolean wasOn1;
    private boolean recircRuns, recircLeft;
    private long recircAt;

    public CoolRules(Host host, Store store, Saved saved) {
        this.host = host;
        this.store = store;
        this.saved = saved;
    }

    public Saved saved() { return saved; }
    public Status status() { return status; }
    public boolean running() { return saved.running; }

    /** Whether evaluate should be called every second (else a change of the car's values is enough). */
    public boolean needsTicks(Config c) {
        return saved.running || saved.stopOwed || saved.recircOwed != UNKNOWN || S_LOOKING.equals(status.state) || recircRuns || ((c.on || c.recirculate) && (wasOn1 || afterLogs > 0));
    }

    /** At every change of the car's values, of the settings, and every second while needsTicks. */
    public void evaluate(Config c, Inputs in) {
        long now = host.now();
        boolean driving = in.usage == 13;
        boolean usable = in.connected && (driving || in.usage == 2 || in.usage == 11);     // the climate takes nothing in 0 and 1
        why = "";
        departure(c, in, now);
        if (saved.running) runs(c, in, now);
        settle(in, now, usable);
        recirculation(c, in, now, usable);
        if (!saved.running && !saved.stopOwed) look(c, in, now);
        logClimate(c, in, now);
        publish(c, in, now);
    }

    // ------------------------------------------------------------------ driving off

    /** Seen also while this is switched off: switched on within LOOK_MS of driving off it still counts, later from the next trip. */
    private void departure(Config c, Inputs in, long now) {
        if (saved.leftTrip == in.trip || !leftP(in)) return;
        saved.leftTrip = in.trip;
        saved.leftAt = now;
        store.save(saved);
        if (c.on) host.log("driving off (usage mode 13, gear " + ComfortCar.gearText(in.gear) + ", driver's seat occupied), trip " + in.trip + ": cabin "
                + deg(in.cabin) + ", rapid cooling starts at " + c.startC + " °C or more; looking for " + LOOK_MS / 1000 + " s");
    }

    private static boolean leftP(Inputs in) {
        return in.connected && in.usage == 13 && (in.gear == Ids.GEAR_D || in.gear == Ids.GEAR_R) && in.driverSeat == Ids.OCCUPIED;
    }

    private void look(Config c, Inputs in, long now) {
        if (!c.on || saved.leftTrip != in.trip || saved.doneTrip == in.trip) return;
        if (now < saved.leftAt) saved.leftAt = now;        // the clock was set back
        if (now - saved.leftAt > LOOK_MS) {
            done(in, Float.isNaN(in.cabin) ? "not started: no cabin temperature within " + LOOK_MS / 1000 + " s of driving off"
                    : in.cabin < c.startC ? "not needed: the cabin was " + deg(in.cabin) + " when you drove off"
                    : in.rapid == UNKNOWN ? "not started: the car's Rapid Cooling can't be read" : "not started: the car took no write", now);
            return;
        }
        if (!leftP(in)) { why = "out of gear"; return; }     // back in P, or 13 gone for a moment: it may come back in time
        if (Float.isNaN(in.cabin)) { why = "waiting for the cabin's temperature"; return; }
        if (in.cabin < c.startC) { why = "the cabin is " + deg(in.cabin); return; }
        if (in.rapid == UNKNOWN) { why = "the car's Rapid Cooling can't be read"; return; }
        if (in.rapid != 0) { done(in, "already on: left to you", now); return; }
        if (startRefusedAt != 0 && now - startRefusedAt < RETRY_MS && now >= startRefusedAt) return;
        if (!host.write(Ids.RAPID_COOLING, 0, 1, "the cabin is " + deg(in.cabin) + " (at or above " + c.startC + " °C) on driving off")) {
            startRefusedAt = now;
            return;
        }
        startRefusedAt = 0;
        saved.running = true;
        saved.confirmed = false;
        saved.startedAt = now;
        saved.doneTrip = in.trip;
        lowSince = notDrivingSince = 0;
        store.save(saved);
    }

    private void done(Inputs in, String what, long now) {
        saved.doneTrip = in.trip;
        result(what, now);
    }

    private void result(String what, long now) {
        saved.last = what;
        saved.lastAt = now;
        store.save(saved);
        host.log(what);
    }

    // ------------------------------------------------------------------ while it runs

    private void runs(Config c, Inputs in, long now) {
        if (now < saved.startedAt) saved.startedAt = now;
        if (in.rapid == 1 && !saved.confirmed) {
            saved.confirmed = true;
            store.save(saved);
            host.log("the car's Rapid Cooling is on (it reads 1), " + (now - saved.startedAt) / 1000 + " s after the write; it stops at " + c.stopC + " °C for "
                    + HOLD_MS / 1000 + " s in a row, or after " + c.maxMin + " min");
        }
        if (in.rapid == 0 && saved.confirmed) {
            saved.running = false;
            result("switched off by you or by the car after " + mins(now - saved.startedAt) + ", cabin " + deg(in.cabin) + ": left off for this trip", now);
            return;
        }
        if (!saved.confirmed && now - saved.startedAt >= CONFIRM_MS) {
            saved.running = false;
            saved.stopOwed = in.rapid == UNKNOWN;          // not seen either way: settled at the next reading
            result("the car did not take it: its Rapid Cooling " + (in.rapid == UNKNOWN ? "can't be read" : "still reads 0") + " " + CONFIRM_MS / 1000 + " s after the write", now);
            return;
        }
        if (in.usage == 0 || in.usage == 1) { stop(in, "the car was switched off", now); return; }
        if (in.usage != UNKNOWN && in.usage != 13) {
            if (notDrivingSince == 0) notDrivingSince = now;
            if (now - notDrivingSince >= LEFT_MS) { stop(in, "you stopped driving", now); return; }
        } else if (in.usage == 13) {
            notDrivingSince = 0;
        }
        if (!c.on) { stop(in, "switched off in Carkit", now); return; }
        if (now - saved.startedAt >= c.maxMin * 60_000L) { stop(in, "the time limit of " + c.maxMin + " min", now); return; }
        if (!Float.isNaN(in.cabin) && in.cabin <= c.stopC) {
            if (lowSince == 0) lowSince = now;
            if (now - lowSince >= HOLD_MS) { stop(in, "the cabin has been at " + c.stopC + " °C or below for " + HOLD_MS / 1000 + " s", now); return; }
        } else {
            lowSince = 0;
        }
    }

    /** 0.12.0: the air intake while the car's Rapid Cooling runs, whoever started it. */
    private void recirculation(Config c, Inputs in, long now, boolean usable) {
        recircRuns = c.recirculate && in.rapid == 1;
        if (recircRuns) {
            if (!usable || recircLeft || in.recirc == UNKNOWN) return;
            boolean first = saved.recircOwed == UNKNOWN;
            if (!first && in.recirc != saved.recircSet) {
                if (now - recircAt < RECIRC_MS && now >= recircAt) return;
                host.log("recirculation: it reads " + in.recirc + ", not the " + saved.recircSet + " Carkit set, so it is left alone");
                recircLeft = true;
                forgetRecirc();
                return;
            }
            if (saved.recircSet == Ids.RECIRC_INSIDE) return;
            boolean hotter = in.cabin > in.outside - (first ? 0 : BLOWS_LOW_C);       // (not known: false)
            int want = hotter ? Ids.RECIRC_FRESH : Ids.RECIRC_INSIDE;
            if (want == saved.recircSet) return;
            if (first && in.recirc == Ids.RECIRC_INSIDE) {
                host.log("recirculation: already on");
                recircLeft = true;
                return;
            }
            if (!host.write(Ids.RECIRC_MODE, 1, want, "rapid cooling runs, the cabin " + deg(in.cabin) + ", outside " + deg(in.outside)
                    + (hotter ? ": fresh air first" : ": recirculate"))) return;
            if (first) saved.recircOwed = in.recirc;
            saved.recircSet = want;
            recircAt = now;
            store.save(saved);
            return;
        }
        if (in.rapid == 0) recircLeft = false;
        if (saved.recircOwed == UNKNOWN || !usable || in.recirc == UNKNOWN || (in.rapid == UNKNOWN && c.recirculate)) return;
        // (saved by an earlier Carkit: recircOwed alone, and 1 was what it had set)
        if (in.recirc != (saved.recircSet == UNKNOWN ? Ids.RECIRC_INSIDE : saved.recircSet)) {
            if (now - recircAt < RECIRC_MS && now >= recircAt) return;
            host.log("recirculation: changed meanwhile (it reads " + in.recirc + "), so it is left as it is");
        } else if (!host.write(Ids.RECIRC_MODE, 1, saved.recircOwed, "back to what it was before rapid cooling")) {
            return;
        }
        forgetRecirc();
    }

    private void forgetRecirc() {
        saved.recircOwed = saved.recircSet = UNKNOWN;
        store.save(saved);
    }

    /** The trip was marked as done at the start; not here: a late stop (after a restart) can come after that trip has ended. */
    private void stop(Inputs in, String reason, long now) {
        saved.running = false;
        saved.stopOwed = true;
        stopTriedAt = 0;
        stopTries = 0;
        result("stopped after " + mins(now - saved.startedAt) + " (" + reason + "), cabin " + deg(in.cabin), now);
    }

    /** The stop still owed, as soon as the car can be read and takes a write. */
    private void settle(Inputs in, long now, boolean usable) {
        if (saved.stopOwed && in.rapid != UNKNOWN) {
            if (in.rapid == 0) {
                saved.stopOwed = false;
                store.save(saved);
                host.log("the car's Rapid Cooling is off (it reads 0)");
            } else if (usable && (stopTriedAt == 0 || now - stopTriedAt >= RETRY_MS || now < stopTriedAt)) {
                if (stopTries >= MAX_TRIES) {
                    saved.stopOwed = false;
                    result("the car did not switch its Rapid Cooling off after " + MAX_TRIES + " tries: switch it off on the car's climate screen", now);
                } else {
                    stopTriedAt = now;
                    if (host.write(Ids.RAPID_COOLING, 0, 0, "Carkit started it")) stopTries++;
                }
            }
        }
    }

    // ------------------------------------------------------------------ the log of the first drives

    /** Every 10 s while the car's Rapid Cooling runs, whoever started it (read only), and three times after its end. */
    private void logClimate(Config c, Inputs in, long now) {
        if (!c.on && !c.recirculate) { wasOn1 = false; afterLogs = 0; return; }
        if (in.rapid == 1) {
            if (!wasOn1) { wasOn1 = true; logFrom = now; lastLogAt = 0; }
            if (now - logFrom <= LOG_FOR_MS && (lastLogAt == 0 || now - lastLogAt >= LOG_MS || now < lastLogAt)) {
                lastLogAt = now;
                host.log("climate at " + (now - logFrom) / 1000 + " s" + (saved.running || saved.stopOwed ? "" : " (not started by Carkit)") + ": " + in.climate);
            }
        } else if (wasOn1 && in.rapid == 0) {
            wasOn1 = false;
            afterLogs = AFTER_LOGS;
            lastLogAt = now;
            host.log("climate as rapid cooling ends: " + in.climate);
        } else if (wasOn1 && in.usage != 13 && in.usage != 2 && in.usage != 11) {
            wasOn1 = false;
        } else if (afterLogs > 0 && (now - lastLogAt >= LOG_MS || now < lastLogAt)) {
            lastLogAt = now;
            host.log("climate " + (AFTER_LOGS - afterLogs + 1) * LOG_MS / 1000 + " s after the end: " + in.climate);
            afterLogs--;
        }
    }

    // ------------------------------------------------------------------ status

    private void publish(Config c, Inputs in, long now) {
        Status s = new Status();
        s.on = c.on;
        s.cabin = in.cabin;
        s.startC = c.startC;
        s.stopC = c.stopC;
        s.recircOwed = saved.recircOwed != UNKNOWN;
        s.last = saved.last;
        s.lastAt = saved.lastAt;
        s.why = why;
        if (saved.running) {
            s.state = saved.confirmed ? S_RUNNING : S_STARTING;
            s.since = saved.startedAt;
            s.until = saved.startedAt + c.maxMin * 60_000L;
        } else if (saved.stopOwed) {
            s.state = S_STOPPING;
        } else if (!c.on) {
            s.state = S_OFF;
        } else if (saved.leftTrip == in.trip && saved.doneTrip != in.trip) {
            s.state = S_LOOKING;
        } else if (saved.doneTrip == in.trip) {
            s.state = S_DONE;
        } else {
            s.state = S_WAITING;
        }
        status = s;
    }

    /** The function in one line. */
    public static String line(Status s, long now, TimeZone tz) {
        switch (s.state) {
            case S_OFF: return "Off";
            case S_STARTING: return "Starting…";
            case S_RUNNING: return "Cooling" + (Float.isNaN(s.cabin) ? "" : ": " + deg(s.cabin) + " now") + " · until " + s.stopC + NB + "°C, or " + clock(s.until, tz) + " at the latest";
            case S_STOPPING: return "Stopping…";
            case S_LOOKING: return "Driving off · " + (s.why.isEmpty() ? "looking at the cabin" : s.why);
            case S_DONE: return LeaveRules.upper(s.last);
            default: return "Waiting for your next drive";
        }
    }

    static final String NB = "\u202F";
    static String deg(float v) { return Float.isNaN(v) ? "not known" : String.format(Locale.US, "%.1f", v) + NB + "°C"; }
    static String mins(long ms) { return ms < 120_000 ? ms / 1000 + NB + "s" : ms / 60_000 + NB + "min"; }
    static String clock(long at, TimeZone tz) {
        SimpleDateFormat f = new SimpleDateFormat("HH:mm", Locale.US);
        f.setTimeZone(tz);
        return f.format(new Date(at));
    }

    public static int clamp(int v, int min, int max) { return Math.max(min, Math.min(max, v)); }
}
