package dev.ex5.carkit.comfort;

import java.util.TimeZone;

import dev.ex5.carkit.awake.CarWatch;

/**
 * 0.9.0, "Switch the climate off when you have left the car". No Android in it.
 *
 * NOT IN USE since 0.9.1: the car does this itself, so it is left out. Kept in case it is needed later; how to
 * bring it back: ComfortModule. NOT tried on the car.
 *
 * A safety net: the EX5 does this itself, 0.1 to 0.2 s after it switches itself off (usage mode 1), which it does as you
 * lock it. This is for the car that stays on (mode 2) after that. "Keep the car awake at home" also keeps it in mode 2, and
 * looks after the climate that its own request for mode 2 brings back (ClimateHold, 0.8.7): from its first request in a hold
 * this one writes nothing, so there is one writer at a time. Before that request the car is on by itself, keep-awake leaves
 * its climate alone, and this one still counts (see keepAwakeHasIt).
 *
 * The key itself can't be asked for. "Locked from outside" stands in for it: LockSts 3 with LockTrig 1 (the key's button),
 * 2 (the door handle), 7 (the phone) or 9 (walking away), with nobody in the driver's seat.
 *
 * The rule, once per lock:
 *   - It begins at a lock Carkit has seen happen, with the climate on at that moment. A climate that comes on later in a
 *     locked car (started from the phone, or on a schedule) is somebody's wish and is left alone; so is everything after
 *     the car has switched its climate off itself.
 *   - Then, for WAIT_MS in a row: gear P, driver's seat empty, still locked from outside, every door and the boot closed,
 *     climate on, Parking Comfort (Camping uses the same switch) and nap mode off, keep-awake not holding, usage mode 2 or
 *     11. Each of them must be read: one that is not known counts as "no".
 *   - The passenger's seat signal flickers: when it read occupied for more than half of that time, somebody may still be
 *     in the car, and nothing is done for this lock. The back seats can't be read.
 *   - Then 0x15200510 area 5 = 0, once.
 */
public final class LeaveRules {
    public static final int UNKNOWN = ComfortCar.UNKNOWN;
    public static final long WAIT_MS = 30_000;
    /** The climate should read 0 this long after the write. */
    public static final long CHECK_MS = 5_000;

    public static final String S_OFF = "off", S_IDLE = "idle", S_WAITING = "waiting", S_COUNTING = "counting", S_CHECKING = "checking";

    public static final class Config { public boolean on; }

    /** Kept across restarts: only what is shown. */
    public static final class Saved {
        public String last = "";
        public long lastAt;
        public int times;
    }

    public static final class Inputs {
        public boolean connected, keepAwakeHolds;
        /** How often the car was seen locking from outside (ComfortCar.locks). */
        public int locks;
        public int usage = UNKNOWN, gear = UNKNOWN, driverSeat = UNKNOWN, passengerSeat = UNKNOWN, lockSts = CarWatch.LOCK_UNKNOWN, lockTrig = UNKNOWN,
                doors = CarWatch.UNKNOWN, power = UNKNOWN, parkingComfort = UNKNOWN, nap = UNKNOWN;
        public String openWhat = "";
        /** The part of the last WAIT_MS the passenger's seat read occupied (NaN: not known). */
        public float passengerShare = Float.NaN;
    }

    public static final class Status {
        public String state = S_OFF, why = "", last = "";
        public boolean on;
        /** Counting: the climate goes off at (wall ms). */
        public long at;
        public long lastAt;
        public int times;
    }

    public interface Store { void save(Saved s); }

    private final Host host;
    private final Store store;
    private final Saved saved;
    private Status status = new Status();
    private int locksSeen = -1;
    private boolean armed;
    private long since, checkAt;
    private String why = "", loggedWhy = "";

    public LeaveRules(Host host, Store store, Saved saved) {
        this.host = host;
        this.store = store;
        this.saved = saved;
    }

    public Saved saved() { return saved; }
    public Status status() { return status; }
    public boolean needsTicks() { return armed || checkAt != 0; }

    public void evaluate(Config c, Inputs in) {
        long now = host.now();
        boolean newLock = locksSeen >= 0 && in.locks != locksSeen;
        locksSeen = in.locks;
        if (checkAt != 0 && (in.power == 0 || now >= checkAt)) check(in, now);
        if (!c.on) {
            armed = false;
        } else if (newLock) {
            armed = in.power == 1;
            since = 0;
            loggedWhy = "";
            host.log("locked from outside (LockTrig " + ComfortCar.trigText(in.lockTrig) + "), the climate " + (in.power == 1 ? "is on: it is switched off in "
                    + WAIT_MS / 1000 + " s if the car does not do it itself" : in.power == 0 ? "is off: nothing to do" : "can't be read (the car has switched itself off): nothing to do"));
        }
        if (armed) armed(in, now);
        publish(c);
    }

    private void armed(Inputs in, long now) {
        why = "";
        if (in.power == 0 || in.usage == 0 || in.usage == 1) { disarm("the car switched its climate off itself"); return; }
        if (in.lockSts != CarWatch.LOCK_UNKNOWN && in.lockSts != CarWatch.LOCKED) { disarm("the car was unlocked again"); return; }
        String b = blocker(in);
        if (b != null) {
            since = 0;
            why = b;
            if (!b.equals(loggedWhy)) { loggedWhy = b; host.log("not yet: " + b); }
            return;
        }
        if (since == 0 || now < since) since = now;
        if (now - since < WAIT_MS) return;
        if (Float.isNaN(in.passengerShare)) { since = 0; why = "can't tell if somebody is in the passenger's seat"; return; }
        if (in.passengerShare > 0.5f) {
            armed = false;
            result("Left on: somebody may be in the passenger's seat", now);
            return;
        }
        armed = false;
        if (host.write(Ids.CLIMATE_POWER, Ids.AREA_CLIMATE, 0, "locked and empty for " + WAIT_MS / 1000 + " s")) checkAt = now + CHECK_MS;
        else result("Not switched off: the car could not be reached", now);
    }

    private void disarm(String reason) {
        armed = false;
        since = 0;
        host.log("nothing to do: " + reason);
    }

    private void check(Inputs in, long now) {
        checkAt = 0;
        if (in.power == 0) {
            saved.times++;
            result("Switched off", now);
        } else {
            result(in.power == 1 ? "The car did not take it: the climate is still on" : "Switched off; the car's climate can't be read now", now);
        }
    }

    private void result(String what, long now) {
        saved.last = what;
        saved.lastAt = now;
        store.save(saved);
        host.log(what);
    }

    /** Why the climate is not to be switched off now, or null. What can't be read counts against it. */
    static String blocker(Inputs in) {
        if (!in.connected) return "can't tell: no connection to the car";
        if (in.keepAwakeHolds) return "\"Keep the car awake at home\" looks after the climate now";
        if (in.usage == UNKNOWN) return "can't tell whether the car is on";
        if (in.usage != 2 && in.usage != 11) return "the car is ready to drive";
        if (in.gear == UNKNOWN) return "can't tell which gear it is in";
        if (in.gear != Ids.GEAR_P) return "the car is not in P";
        if (in.driverSeat == UNKNOWN) return "can't tell if somebody is in the driver's seat";
        if (in.driverSeat != Ids.EMPTY) return "somebody is in the driver's seat";
        if (in.passengerSeat == UNKNOWN) return "can't tell if somebody is in the passenger's seat";
        if (in.lockSts == CarWatch.LOCK_UNKNOWN || in.lockTrig == UNKNOWN) return "can't tell if the car is locked";
        if (in.lockSts != CarWatch.LOCKED || !ComfortCar.outside(in.lockTrig)) return "the car was not locked from outside";
        if (in.doors == CarWatch.UNKNOWN) return "can't tell if the doors are closed";
        if (in.doors != CarWatch.YES) return "open: " + (in.openWhat.isEmpty() ? "a door" : in.openWhat);
        if (in.parkingComfort == UNKNOWN) return "can't tell if Parking Comfort is on";
        if (in.parkingComfort != 0) return "Parking Comfort or Camping is on";
        if (in.nap == UNKNOWN) return "can't tell if nap mode is on";
        if (in.nap != 0) return "nap mode is on";
        if (in.power == UNKNOWN) return "can't tell if the climate is on";
        return null;
    }

    private void publish(Config c) {
        Status s = new Status();
        s.on = c.on;
        s.last = saved.last;
        s.lastAt = saved.lastAt;
        s.times = saved.times;
        if (checkAt != 0) s.state = S_CHECKING;
        else if (!c.on) s.state = S_OFF;
        else if (!armed) s.state = S_IDLE;
        else if (since == 0) { s.state = S_WAITING; s.why = why; }
        else { s.state = S_COUNTING; s.at = since + WAIT_MS; }
        status = s;
    }

    /** The function in one line. */
    public static String line(Status s, long now, TimeZone tz) {
        switch (s.state) {
            case S_OFF: return "Off";
            case S_WAITING: return "Locked with the climate on · left on: " + s.why;
            case S_COUNTING: return "Locked with the climate on · off in " + Math.max(0, (s.at - now + 999) / 1000) + CoolRules.NB + "s";
            case S_CHECKING: return "Switching the climate off…";
            default: return "Ready: looks when you lock the car" + (s.lastAt == 0 ? "" : " · last time, " + when(s.lastAt, now, tz) + ": " + lower(s.last));
        }
    }

    static String when(long at, long now, TimeZone tz) {
        String t = CoolRules.clock(at, tz);
        if (ComfortDay.of(at, tz) == ComfortDay.of(now, tz)) return t;
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("d MMM", java.util.Locale.US);
        f.setTimeZone(tz);
        return f.format(new java.util.Date(at)) + " " + t;
    }

    /** Keep-awake looks after the climate: it holds the car (since holdAt) and has asked for mode 2 in this hold. */
    public static boolean keepAwakeHasIt(boolean hold, long holdAt, long lastRequest) {
        return hold && lastRequest != 0 && lastRequest >= holdAt;
    }

    static String lower(String t) { return t.isEmpty() ? t : Character.toLowerCase(t.charAt(0)) + t.substring(1); }
    static String upper(String t) { return t.isEmpty() ? t : Character.toUpperCase(t.charAt(0)) + t.substring(1); }
}
