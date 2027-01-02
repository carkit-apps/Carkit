package dev.ex5.carkit.awake;

import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

import dev.ex5.carkit.trip.McuUsage;
import dev.ex5.carkit.vhal.Vhal;

/**
 * "Keep the car awake at home": the rules, with no Android in them (AwakeModule is the host), so they are tested on the
 * desk (AwakeRulesTest).
 *
 * 0.8.5: the hold is the car's usage mode 2 (convenience), asked for the way the voice assistant asks: a write of
 * TRANSMIT_USAGE_MODE (Vhal.TRANSMIT_USAGE_MODE, 0x2140764e, int, write only) = 2 makes the vehicle service send the
 * power request VoiceVMMPowerModeSet = 1; the car moves from usage mode 1 to 2 within a second or so and leaves it again
 * by itself about 29 minutes after it ENTERED it: first its "leaving convenience" warning (NOTIFY_INFO 0x214173ce, popups
 * 1394 and 478), then usage mode 1 within a minute; the head unit goes off about 5 minutes later. 0.8.7: measured on the
 * car: a request while the car is already in mode 2 does not extend that time, a request from mode 1 gives
 * mode 2 within a second. So Carkit asks only from modes 0 and 1: when the hold starts there, and at once each time the
 * car has left mode 2 while the hold is wanted, whatever made it leave: its own time, or somebody locking it
 * (the hold began in mode 2 while the driver was still at the car, the one request then did nothing, locking
 * brought mode 1, nothing was asked, and the head unit was off 6 min later). None in mode 2, also not at the warning. To let
 * go, Carkit just stops asking. At most MAX_TRIES requests in a row that do not bring mode 2 within CONFIRM_MS (or do not
 * keep it there for STAY_MS), then PAUSE_MS without one.
 *
 * 0.8.0 to 0.8.4 used the car's Parking Comfort switch (0x21207626) instead. It does nothing in usage mode 1 (a car
 * that woke up only to charge) and runs the climate all night; it is no longer written, except 0 once to clean up a
 * hold that an older Carkit left (Saved.legacyParkingComfort; never while the stock Camping mode runs).
 *
 * The headlamp switch (Vhal.HEADLAMP_SWITCH, 0x21407016): in usage mode 2 in the dark, with the switch on Auto (3),
 * the car switches its low beams on: HEADLIGHTS_STATE went 0 to 1 half a second after the request (night
 * mode 1, switch 3) and stayed 1 until the car left mode 2; the same was seen with Camping mode. So
 * at the start of a hold and before each request a switch that reads anything but 0 is saved and set to 0, and the saved value goes back when the
 * car leaves P, when it is switched on (usage mode 11 or 13), or when it drops out of mode 2 (0 or 1) and Carkit no
 * longer holds it. In mode 1 the lights stay off on Auto (before the request: switch 3, night, lights 0).
 *
 * A request only when ALL hold: switched on; the gear known to be P; at home (the home Wi-Fi was connected in this
 * stop); for "While plugged in" the cable in; the battery at or above the floor; not longer than the limit since the
 * hold began or charging last stopped; not charging (the car stays awake by itself while it charges; the hold starts
 * when charging stops); the usage mode read from the MCU log and 0, 1 or 2 (never 13, ready to drive; not 11 either: the
 * car is on, nothing to ask); the headlamp switch and the battery read.
 *
 * 0.8.6, the release: when Carkit ends its own hold it writes the car's own power-off (Vhal.POWER_OFF,
 * BCM_FUNC_DISPLAY_ONOFF 0x21207170 = 1, the control-centre tile "Turn off power?") once, but only when ALL hold: the
 * gear P and the car at a standstill; the usage mode read from the car and 2 (not 11 or 13); the car locked (LockSts 3);
 * the doors read since before the hold began, all closed, none opened since then (0.8.7: counted from the start of the
 * hold; up to 0.8.6 from the last request, which came every 20 min); Carkit's hold was active and Carkit asked for mode 2
 * in it; not charging (and charging known); the release not caused by unplugging, and the cable not pulled during the hold
 * (unplugging means someone is at the car). Proven on the car: mode 2 to 1 within about 7 s, the low
 * beams off at once, the head unit off 4 min 15 s later. If any condition fails, Carkit just stops asking, as in 0.8.5
 * (the car leaves mode 2 about 29 min after it entered it). Android shutting the head unit down writes nothing.
 *
 * 0.8.7, the climate: the car brings its last climate state back in mode 2; ClimateHold switches it off in the locked,
 * empty car and gives it back once.
 *
 * Nothing but TRANSMIT_USAGE_MODE = 2, the headlamp switch, Parking Comfort = 0 (the clean-up), the climate's power (0,
 * and 1 once to give it back) and that one power-off = 1 is ever written.
 */
public final class AwakeRules {
    public static final int REQUEST = Vhal.TRANSMIT_USAGE_MODE;
    public static final int REQUEST_VALUE = 2;
    public static final int HEADLAMP = Vhal.HEADLAMP_SWITCH;
    public static final int PARKING_COMFORT = Vhal.PARKING_COMFORT;
    public static final int NOTIFY_INFO = Vhal.NOTIFY_INFO;
    /** 0.8.6: the car's own power-off (BCM_FUNC_DISPLAY_ONOFF 0x21207170), written 1 once to end Carkit's own hold. */
    public static final int POWER_OFF = Vhal.POWER_OFF;
    public static final int POWER_OFF_VALUE = 1;
    /** At a standstill: PERF_VEHICLE_SPEED (m/s) at most this (about 1 km/h). */
    public static final float STANDSTILL_MS = 0.3f;
    /** After the power-off the car read usage mode 1 within about 7 s; still 2 this long after: it did not take. */
    public static final long POWER_OFF_CHECK_MS = 120_000;
    /** The car's "leaving convenience" popups (NOTIFY_INFO's first value; the second is 1 = shown). */
    public static final int POP_LEAVING = 1394, POP_LEAVING_2 = 478;

    public static final String PLUGGED = "plugged", ALWAYS = "always";
    public static final int FLOOR_DEFAULT = 50, FLOOR_MIN = 20, FLOOR_MAX = 90;
    /** 0.8.5: 2 h. */
    public static final int CAP_DEFAULT_H = 2, CAP_MIN_H = 1, CAP_MAX_H = 72;

    /** About how long the car stays in usage mode 2 after entering it; for the texts only. */
    public static final int MODE_2_MIN = 29;
    /** The usage mode should read 2 this long after a request (within a second). */
    public static final long CONFIRM_MS = 5_000;
    /** A request worked when the car stays in mode 2 this long after it: a car that falls back at once is not asked for ever. */
    public static final long STAY_MS = 30_000;
    /** Requests in a row when the usage mode does not come to 2 (or does not stay there); then PAUSE_MS without one. */
    public static final int MAX_TRIES = 3;
    public static final long PAUSE_MS = 5 * 60_000L;
    /** A request that could not be handed to the vehicle service: again after. */
    public static final long RETRY_MS = 30_000;
    /** After the last request the car leaves mode 2 within about 30 min, then the head unit goes off about 5 min later. */
    public static final long LETTING_GO_MS = 45 * 60_000L;
    public static final long HEADLAMP_RETRY_MS = 10_000;
    /** After a restart of the app with a saved hold: how long the home Wi-Fi has to be seen again. */
    public static final long HOME_GRACE_MS = 120_000;
    /** The clean-up of an older Parking Comfort hold: a Camping check that cannot tell is asked again after. */
    public static final long LEGACY_RETRY_MS = 30_000;
    /** After a release at the floor, holding again only from floor + this. */
    public static final float FLOOR_HYSTERESIS = 2f;

    public static final int YES = 1, NO = 0, UNKNOWN = -1;
    public static final int UM_UNKNOWN = McuUsage.UNKNOWN;

    /** States for the screen and the status JSON. */
    public static final String S_OFF = "off", S_HOLDING = "holding", S_HOLD_WAITING = "hold-waiting", S_CHARGING = "charging",
            S_LETTING_GO = "letting-go", S_NOT_HOLDING = "not-holding", S_RELEASED = "released";

    public interface Host {
        /** Wall clock, ms. */
        long now();
        /** ms since the head unit started (SystemClock.elapsedRealtime). */
        long elapsed();
        /** Which start of the head unit this is (Settings.Global.BOOT_COUNT); -1 if not known. */
        int bootCount();
        /** Writes one int property (only REQUEST = 2, HEADLAMP, PARKING_COMFORT = 0, POWER_OFF = 1, ClimateHold.POWER 0 or 1); false if it could not be handed over. */
        boolean write(int prop, int value);
        /** Asks the vehicle service to send all its values once more (they come through onInt and onClimate). */
        void askAll();
        /** Whether the car's stock Camping mode runs now (for the Parking Comfort clean-up only): YES, NO or UNKNOWN. */
        int camping();
        /** Why the last camping() was UNKNOWN ("" if it was not). */
        String campingWhy();
        void log(String line);
        void save(Saved s);
    }

    /** What survives a restart of the app (preferences "awake"). */
    public static final class Saved {
        /** Carkit holds the car awake (asks for usage mode 2). */
        public boolean hold;
        public long holdAt;                  // wall ms
        public long holdElapsed = -1;
        public int holdBoot = -1;
        /** The present stretch held with charging stopped began here: the hold's start, or the last moment the car was charging. */
        public long capFromAt;
        public long capFromElapsed = -1;
        /** 0.8.6: the time held with charging stopped before the present stretch (the limit counts only that time). */
        public long stoppedMs;
        /** 0.8.6: the car has been charging during this hold since the last save: the limit is paused (capFrom* is set when it stops). */
        public boolean capPaused;
        public long lastRequestAt;           // wall ms, 0 = none
        /** The headlamp switch value Carkit set to 0 and owes back (-1 = none). */
        public int headlampOwed = -1;
        /** An older Carkit (0.8.0 to 0.8.4) held Parking Comfort at 1 and did not let go: write 0 once. */
        public boolean legacyParkingComfort;
        /** 0.8.7: Carkit switched the climate off in the held car and owes it back (ClimateHold). */
        public boolean climateOwed;
    }

    public static final class Config {
        public boolean on;
        public String mode = PLUGGED;
        public int floorPct = FLOOR_DEFAULT;
        public int capHours = CAP_DEFAULT_H;
        /**
         * 0.8.6: an "ADB on request" window opened from the laptop is open until this (wall ms; 0 = none). While it is
         * open the car is held as "While plugged in" (cable in, charging stopped), also with the switch off, and without
         * the time limit (the window has its own end); the battery floor and every other condition stay.
         */
        public long adbWindowUntil;
        /** 0.8.7, tests on the car only: do not switch the climate back on right before the power-off. */
        public boolean climateNotBeforePowerOff;

        public boolean always() { return ALWAYS.equals(mode); }
    }

    /** What the module knows at each evaluate(). */
    public static final class Inputs {
        public boolean connected;
        public boolean gearKnown;
        public boolean inPark;
        /** The home Wi-Fi now: YES, NO (no Wi-Fi, or another one), UNKNOWN (connected, but cannot tell). */
        public int home = UNKNOWN;
        /** The cable: YES, NO (unplugged for a while), UNKNOWN (not read yet). */
        public int plugged = UNKNOWN;
        /** Charging now (the car's charge state 2): YES, NO, UNKNOWN. */
        public int charging = UNKNOWN;
        /** The car's usage mode from the MCU log (McuUsage: 0, 1, 2, 11, 13), UM_UNKNOWN if not read. */
        public int usage = UM_UNKNOWN;
        // 0.8.6: for the power-off at the release (CarWatch)
        /** The cable right now, without the 10 s an unplug needs to count: YES, NO, UNKNOWN. */
        public int plugNow = UNKNOWN;
        /** PERF_VEHICLE_SPEED, m/s; NaN = not read (or not AVAILABLE). */
        public float speed = Float.NaN;
        /** LockSts from the MCU log (CarWatch.LOCKED = 3 locked), CarWatch.LOCK_UNKNOWN if not read. */
        public int lockSts = CarWatch.LOCK_UNKNOWN;
        /** All doors closed: YES, one open: NO, not known: UNKNOWN. */
        public int doors = UNKNOWN;
        /** The last time a door was seen open (wall ms, 0 = not seen), and since when the doors are read (0 = not yet). */
        public long doorOpenedAt, doorsWatchedFrom;
        public String doorOpenWhat = "";
    }

    public static final class Status {
        public String state = S_OFF;
        /** Why not holding / why released / why no request now. */
        public String why = "";
        /** Holding since / released at (wall ms), 0 = none. */
        public long since;
        /** The hold ends at this time at the latest, unless the car charges again (wall ms), 0 = no limit now. */
        public long until;
        public long lastRequest;
        public boolean on, hold, homeThisStop;
        public String mode = PLUGGED;
        public int floorPct, capHours;
        public int plugged = UNKNOWN, home = UNKNOWN, charging = UNKNOWN, usage = UM_UNKNOWN;
        public float battery = Float.NaN;
        public int parkingComfort = -1, headlamp = -1, headlampOwed = -1;
        public boolean legacyParkingComfort;
        // 0.8.7: the climate's power, the driver's seat (1 empty, 2 occupied) and the nap mode as read (-1 not known)
        public int climatePower = -1, driverSeat = -1, nap = -1;
        public boolean climateOwed;
        public int climateOffs, climateOns;
        public String climateLast = "";
        /** 0.8.7: asked MAX_TRIES times in vain: asking again at (wall ms), 0 = not. */
        public long againAt;
        public int holds, releases, requests, warnings;
        public String lastRequestWhy = "", lastAfter = "";
        // 0.8.6
        /** The last power-off Carkit wrote (wall ms, 0 = none in this run), how many, and why the last release did not. */
        public long powerOffAt;
        public int powerOffs;
        public String powerOffWhyNot = "";
        public int lockSts = CarWatch.LOCK_UNKNOWN, doors = UNKNOWN;
        public float speed = Float.NaN;
        /** 0.8.6: held only for the laptop's ADB window, which ends then (wall ms; 0 = not). */
        public long windowUntil;
    }

    private final Host host;
    private final Saved saved;
    private final long startedElapsed;

    // what the car says
    private int pc = -1, headlamp = -1;
    private float battery = Float.NaN;
    private int usage = UM_UNKNOWN;

    // this stop (P)
    private int park = -1;              // -1 not known, 0 out of P, 1 in P
    private boolean homeThisStop;
    private String latched;             // a reason that keeps it from holding again in this stop, or null
    private boolean floorLatched;
    private String releasedWhy = "";
    private long releasedAt;
    private int lastCharging = UNKNOWN;

    // requests (the times by the monotonic clock: a jump of the wall clock changes nothing)
    private boolean fresh;              // the hold began, was taken over, or something changed: say so in mode 2, ask at once from 0 or 1
    private long confirmBy = -1;        // elapsed ms: mode 2 should be read by then; -1 = nothing to confirm
    private long waitUntil = -1;        // elapsed ms: no request before (a pause, a failed hand-over); -1 = none
    private String waitWhy = "";
    private boolean pausing;            // waitUntil is the pause after MAX_TRIES
    private int usageBefore = UM_UNKNOWN;
    private int tries;                  // requests in a row that did not (yet) bring mode 2 to stay
    private long inMode2Since = -1;     // elapsed ms, -1 = not in mode 2
    private long warningAt;
    private boolean chargeStopped, offAgain, restarted;
    private boolean takenOver;
    private final ClimateHold climate;
    private boolean climateNotBeforePowerOff;
    private boolean shutDown;
    private long nextHeadlampTry, nextLegacyTry;
    private String legacyWaitLogged = "";
    private String lastNot = "", lastNoRequest = "";
    private String lastRequestWhy = "", lastAfter = "";

    // 0.8.6: the power-off at the release
    private boolean cableInThisHold;     // the cable was seen in during this hold
    private boolean windowHold;         // 0.8.6: the hold went on for the laptop's ADB window with the switch off
    private long powerOffAt;            // wall ms of the power-off written at the last release (0 = none)
    private String powerOffWhyNot = ""; // why the last release did not switch the car off
    private boolean powerOffNotTaken;   // the car still read usage mode 2 POWER_OFF_CHECK_MS after it
    private int powerOffs;

    // counts, for the status
    private int holds, releases, requests, warnings;
    private Status status = new Status();

    public AwakeRules(Host host, Saved saved) {
        this.host = host;
        this.saved = saved == null ? new Saved() : saved;
        this.startedElapsed = host.elapsed();
        this.climate = new ClimateHold(host, this.saved);
        if (this.saved.hold) {
            takenOver = true;
            host.log("Carkit held the car awake before this start (since " + age(heldMs()) + "): checking whether it still should");
        }
        if (this.saved.headlampOwed >= 0) {
            host.log("the headlamp switch is still to be put back to " + this.saved.headlampOwed + " (Carkit set it to 0 for a hold)");
        }
        if (this.saved.legacyParkingComfort) {
            host.log("an older Carkit held the car awake with Parking Comfort and did not let go: Parking Comfort is set to 0 once, when it reads 1 and the car's Camping mode is known not to run");
        }
    }

    // ------------------------------------------------------------------ from the car

    public void onInt(int prop, int value) {
        if (prop == PARKING_COMFORT) {
            if (pc != value) host.log("car: Parking Comfort = " + value);
            pc = value;
        } else if (prop == HEADLAMP) {
            if (headlamp != value) host.log("car: headlamp switch = " + value);
            headlamp = value;
            if (value != 0 && saved.headlampOwed >= 0) {
                host.log("the headlamp switch reads " + value + " now: nothing left to put back");
                saved.headlampOwed = -1;
                host.save(saved);
            }
        }
    }

    /** 0.8.7: the climate's power (area 5), the driver's seat, the nap mode, Parking Comfort; -1 when the car says it is not available. */
    /** Somebody switches the climate on through Home Assistant. */
    void climateAsked() { climate.askedFor(); }

    public void onClimate(int prop, int value) { climate.onValue(prop, value); }

    /** NOTIFY_INFO (0x214173ce): {notifyID, notifyStatus, ...}; status 1 = the popup is shown. */
    public void onNotify(int id, int shown) {
        if ((id != POP_LEAVING && id != POP_LEAVING_2) || shown != 1) return;
        long now = host.now();
        if (warningAt != 0 && now - warningAt < 5_000) return;     // the car sends both popups at once
        warningAt = now;
        warnings++;
        host.log("car: its \"leaving convenience\" warning (NOTIFY_INFO popup " + id + ")"
                + (saved.hold ? ": it leaves usage mode 2 within about a minute; asking again as soon as it has (a request before that changes nothing)" : ""));
    }

    public void onBattery(float pct) { battery = pct; }

    /** The link to the vehicle service went: what it said is no longer known. */
    public void onDisconnected() {
        pc = -1;
        headlamp = -1;
        climate.onDisconnected();
    }

    // ------------------------------------------------------------------ the rules

    /** Called at every change and every few seconds while there is something to do (needsTicks). */
    public void evaluate(Config c, Inputs in) {
        long now = host.now();
        long el = host.elapsed();
        climateNotBeforePowerOff = c.climateNotBeforePowerOff;

        // a new stop starts when the car leaves P
        if (in.gearKnown && !in.inPark) {
            if (park != 0) {
                if (park == 1 || homeThisStop || latched != null) host.log("the car left P" + (homeThisStop ? " (it was at home)" : ""));
                homeThisStop = false;
                latched = null;
                floorLatched = false;
                if (!saved.hold) { releasedWhy = ""; releasedAt = 0; }
            }
            park = 0;
        } else if (in.gearKnown) {
            park = 1;
        }
        if (in.gearKnown && in.inPark && in.home == YES && !homeThisStop) {
            homeThisStop = true;
            if (c.on) host.log("in P on the home Wi-Fi: counted as at home until the car leaves P");
        }
        if (in.charging == YES && lastCharging != YES && latched != null && latched.startsWith("held ")) {
            host.log("charging again: the time limit starts again when it stops");
            latched = null;
        }
        if (in.charging == YES && saved.hold && !saved.capPaused) {
            // 0.8.6: the limit counts only the time held with charging stopped; a charge pauses it, it does not start it again
            long stretch = since(saved.capFromAt, saved.capFromElapsed);
            if (stretch > 0) saved.stoppedMs += stretch;
            saved.capPaused = true;
            host.save(saved);
        } else if (in.charging == NO && saved.hold && saved.capPaused) {
            saved.capPaused = false;
            saved.capFromAt = now;
            saved.capFromElapsed = el;
            host.save(saved);
        }
        if (lastCharging == YES && in.charging != YES && saved.hold) {
            // a car that woke up only to charge switches off about 2.5 min after charging stops: ask at once
            chargeStopped = true;
            startOver();            // a request from before the charge has nothing left to confirm
        }
        lastCharging = in.charging;
        if (saved.hold && (in.plugNow == YES || in.plugged == YES)) cableInThisHold = true;
        int was = usage;
        usage = in.usage;
        if (was != usage) onUsage(was, now);

        try {
            run(c, in, now, el);
            // 0.8.7: in mode 2 by Carkit's request: no climate in the empty car (ClimateHold)
            long asked = now - saved.lastRequestAt;
            if (was != usage && usage == McuUsage.CONVENIENCE && saved.hold && saved.lastRequestAt != 0 && asked >= 0 && asked <= ClimateHold.OURS_MS) {
                climate.onEntered(el);
            }
            climate.evaluate(in, usage, el);
        } finally {
            status = makeStatus(c, in, now);
        }
    }

    private void onUsage(int was, long now) {
        if (saved.hold && (was == McuUsage.ACTIVE || was == McuUsage.DRIVING)
                && (usage == McuUsage.ABANDONED || usage == McuUsage.INACTIVE || usage == McuUsage.CONVENIENCE)) {
            // the driver switched the car off again without leaving P: the headlamp switch went back at 11/13, so ask
            // (and set it to 0) at once, before the low beams of mode 2 stay on in the dark
            offAgain = true;
            startOver();
        }
        if (confirmBy >= 0 && usage == McuUsage.CONVENIENCE) {
            lastAfter = "usage mode " + usage + " " + Math.max(0, (now - saved.lastRequestAt) / 1000) + " s after the request (before it " + umShort(usageBefore) + ")";
            host.log("after the request: " + lastAfter);
        }
    }

    private void run(Config c, Inputs in, long now, long el) {
        legacy(in, now);
        headlampBack(in, now);

        if (saved.hold && window(c) && !c.on && !windowHold) {
            windowHold = true;
            host.log("holding for the laptop's ADB window until " + clock(c.adbWindowUntil) + " (the switch is off)");
        }
        if (saved.hold) {
            String why = releaseReason(c, in, el);
            if (takenOver) {
                boolean certain = why != null && (why.equals("switched off") || why.startsWith("held ") || why.startsWith("Android"));
                if (!certain) {
                    boolean values = in.connected && !Float.isNaN(battery) && in.gearKnown && (c.always() || in.plugged != UNKNOWN);
                    if (!values) return;
                    if (in.inPark && !homeThisStop && in.home != NO && el - startedElapsed < HOME_GRACE_MS) return;
                    why = releaseReason(c, in, el);
                }
                takenOver = false;
                if (why == null) {
                    host.log("the hold from before this start is still wanted: kept");
                    restarted = true;
                    startOver();
                }
            }
            if (why != null) { release(why, now, in); return; }
            hold(c, in, now, el);
            return;
        }
        powerOffTaken(now);

        // not holding: start?
        if (notWanted(c, in) != null) return;
        if (in.charging == YES) return;
        if (requestBlocker(in) != null) return;
        startHold(c, in, now, el);
    }

    /** Why the car must not be held now (no hold), or null. In the order a person would look. */
    private String notWanted(Config c, Inputs in) {
        boolean window = window(c);
        if (!c.on && !window) return "switched off";
        if (shutDown) return "Android is shutting the head unit down";
        if (!in.gearKnown) return in.connected ? "waiting for the car (gear not read yet)" : "the car's vehicle service isn't reachable";
        if (!in.inPark) return "the car is not in P";
        if (!homeThisStop) return in.home == UNKNOWN ? "can't tell whether this Wi-Fi is your home Wi-Fi" : "not at home";
        if (!always(c) && in.plugged != YES) return in.plugged == UNKNOWN ? "waiting for the car (charging cable not read yet)" : "not plugged in";
        if (Float.isNaN(battery)) return "waiting for the car (battery level not read yet)";
        if (battery < c.floorPct || (floorLatched && battery < c.floorPct + FLOOR_HYSTERESIS)) {
            return "battery " + (int) Math.floor(battery) + "\u202F% is below " + c.floorPct + "\u202F%";
        }
        if (latched != null && !window) return latched;
        return null;
    }

    /** 0.8.6: the laptop's ADB window is open now. */
    private boolean window(Config c) { return c.adbWindowUntil > host.now(); }

    /** "Always at home" counts only when switched on; the laptop's window holds only with the cable in. */
    private static boolean always(Config c) { return c.on && c.always(); }

    /** Why no request may be sent now (the conditions before each one), or null. */
    private String requestBlocker(Inputs in) {
        if (!in.connected) return "the car's vehicle service isn't reachable";
        if (!in.gearKnown || !in.inPark) return "the car is not in P";
        if (usage == UM_UNKNOWN) return "waiting for the car (usage mode not read yet)";
        if (usage == McuUsage.DRIVING) return "the car is ready to drive (usage mode 13)";
        if (usage == McuUsage.ACTIVE) return "the car is switched on (usage mode 11)";
        if (usage != McuUsage.ABANDONED && usage != McuUsage.INACTIVE && usage != McuUsage.CONVENIENCE) return "usage mode " + usage + " (not one Carkit asks in)";
        if (Float.isNaN(battery)) return "waiting for the car (battery level not read yet)";
        if (headlamp < 0) return "waiting for the car (headlamp switch not read yet)";
        return null;
    }

    /** Why a hold must end now, or null. The gear-bound reasons only once the gear is known. */
    private String releaseReason(Config c, Inputs in, long el) {
        boolean window = window(c);
        if (shutDown) return "Android is shutting the head unit down";
        if (!c.on && !window) return windowHold ? "the laptop's ADB window ended" : "switched off";
        if (!Float.isNaN(battery) && battery < c.floorPct) {
            floorLatched = true;
            return "battery below " + c.floorPct + "\u202F%";
        }
        if (!window && in.charging != YES && capReached(c.capHours)) {
            latched = "held " + c.capHours + " h, the limit";
            return latched;
        }
        if (!in.gearKnown) return null;
        if (!in.inPark) return "the car left P";
        if (!homeThisStop && !takenOver) return "not at home";
        if (!homeThisStop && (in.home == NO || el - startedElapsed >= HOME_GRACE_MS)) return "the home Wi-Fi wasn't seen again after Carkit restarted";
        if (!always(c) && in.plugged == NO) return "unplugged";
        if (latched != null && !window) return latched;
        return null;
    }

    private void startHold(Config c, Inputs in, long now, long el) {
        saved.hold = true;
        saved.holdAt = now;
        saved.holdElapsed = el;
        saved.holdBoot = host.bootCount();
        saved.capFromAt = now;
        saved.capFromElapsed = el;
        saved.stoppedMs = 0;
        saved.capPaused = false;
        host.save(saved);
        holds++;
        releasedWhy = "";
        releasedAt = 0;
        powerOffAt = 0;
        powerOffWhyNot = "";
        powerOffNotTaken = false;
        cableInThisHold = in.plugNow == YES || in.plugged == YES;
        windowHold = window(c) && !c.on;
        chargeStopped = offAgain = restarted = false;
        startOver();
        inMode2Since = -1;
        host.log(String.format(Locale.ROOT, "ON: holding the car awake (in P at home, %s, battery %.1f %%, floor %d %%, %s; usage mode %s)",
                always(c) ? "always at home" : "plugged in", battery, c.floorPct,
                windowHold ? "for the laptop's ADB window until " + clock(c.adbWindowUntil) : window(c) ? "at most " + c.capHours + " h, not while the laptop's ADB window is open" : "at most " + c.capHours + " h",
                McuUsage.text(usage)));
        hold(c, in, now, el);
    }

    /**
     * The requests of a hold. In mode 2: nothing to ask. In mode 0 or 1: at once, unless a request is still being answered
     * (CONFIRM_MS) or a pause runs.
     */
    private void hold(Config c, Inputs in, long now, long el) {
        if (in.charging == YES) return;          // the car stays awake while it charges: asked when it stops
        String blocked = requestBlocker(in);
        if (blocked != null) {
            if (!blocked.equals(lastNoRequest)) { lastNoRequest = blocked; host.log("holding, but no request now: " + blocked); }
            return;
        }
        lastNoRequest = "";
        if (usage == McuUsage.CONVENIENCE) {
            inMode2(el);
            return;
        }
        inMode2Since = -1;
        String why = null;
        if (confirmBy >= 0) {
            if (el < confirmBy) return;
            confirmBy = -1;
            lastAfter = "usage mode " + umShort(usage) + " " + CONFIRM_MS / 1000 + " s after the request (before it " + umShort(usageBefore) + ")";
            host.log("after the request: " + lastAfter);
            if (tries < MAX_TRIES) why = "again: the usage mode is not 2 " + CONFIRM_MS / 1000 + " s after the request (try " + (tries + 1) + " of " + MAX_TRIES + ")";
        }
        if (why == null && waitUntil >= 0) {
            if (el < waitUntil) return;
            why = waitWhy;
            waitUntil = -1;
            if (pausing) tries = 0;
            pausing = false;
        }
        if (why == null && tries >= MAX_TRIES) {
            waitUntil = el + PAUSE_MS;
            waitWhy = "after a pause of " + PAUSE_MS / 60_000 + " min";
            pausing = true;
            host.log("the car did not go to usage mode 2 (or did not stay there) after " + MAX_TRIES + " requests in a row: asking again in " + PAUSE_MS / 60_000 + " min");
            return;
        }
        if (why == null) {
            why = chargeStopped ? "charging stopped" : offAgain ? "the car was switched off again (usage mode " + usage + ")"
                    : restarted ? "Carkit restarted during the hold" : saved.lastRequestAt < saved.holdAt && fresh ? "the hold starts"
                    : "the car left usage mode 2" + (in.lockSts == CarWatch.LOCKED ? " (locked)" : "");
        }
        request(why, now, el);
    }

    /** In usage mode 2, by Carkit's request or by itself: a request now would change nothing. */
    private void inMode2(long el) {
        if (inMode2Since < 0) inMode2Since = el;
        confirmBy = -1;
        if (el - inMode2Since >= STAY_MS && (tries != 0 || waitUntil >= 0)) {
            tries = 0;
            waitUntil = -1;
            pausing = false;
        }
        if (!fresh) return;
        saidFresh();
        headlampOff();
        host.log("the car is in usage mode 2 by itself: nothing to ask until it leaves it (a request now would change nothing)");
    }

    private void saidFresh() { fresh = chargeStopped = offAgain = restarted = false; }

    /** Something changed (a charge ended, the car was switched off again): what was asked before no longer counts. */
    private void startOver() {
        fresh = true;
        confirmBy = -1;
        waitUntil = -1;
        pausing = false;
        tries = 0;
    }

    /** The low beams come on in mode 2 in the dark with the switch on Auto: the switch to 0 first, its value owed back. */
    private void headlampOff() {
        if (headlamp <= 0) return;
        saved.headlampOwed = headlamp;
        host.save(saved);
        host.log("headlamp switch " + headlamp + " -> 0 (in usage mode 2 the low beams come on in the dark on Auto); " + headlamp + " goes back when the car leaves mode 2, is switched on or leaves P");
        host.write(HEADLAMP, 0);
    }

    private void request(String why, long now, long el) {
        headlampOff();
        String before = McuUsage.text(usage);
        climate.onRequest();
        if (!host.write(REQUEST, REQUEST_VALUE)) {
            waitUntil = el + RETRY_MS;
            waitWhy = why;
            pausing = false;
            host.log("request (" + why + ") could not be handed to the vehicle service: again in " + RETRY_MS / 1000 + " s");
            return;
        }
        saidFresh();
        requests++;
        tries++;
        saved.lastRequestAt = now;
        host.save(saved);
        usageBefore = usage;
        confirmBy = el + CONFIRM_MS;
        lastRequestWhy = why;
        host.log(String.format(Locale.ROOT, "request: usage mode 2 asked (TRANSMIT_USAGE_MODE 0x2140764e = 2), %s; usage mode before: %s; battery %.1f %%",
                why, before, battery));
    }

    /** in == null: Android shuts the head unit down (nothing is written). */
    private void release(String why, long now, Inputs in) {
        long held = heldMs();
        // decided while the hold is still Carkit's (its start and the last request are read from saved)
        String not = in == null ? "Android is shutting the head unit down" : powerOffBlocker(why, in, now);
        String seen = in == null ? "" : seen(in, now);
        saved.hold = false;
        host.save(saved);
        releases++;
        releasedWhy = why;
        releasedAt = now;
        startOver();
        saidFresh();
        powerOffAt = 0;
        powerOffNotTaken = false;
        windowHold = false;
        host.log("OFF: released (" + why + "), held " + age(held)
                + (Float.isNaN(battery) ? "" : String.format(Locale.ROOT, ", battery %.1f %%", battery))
                + (not == null ? "; switching the car off with its own power-off"
                        : "; no more requests: the car leaves usage mode 2 about " + MODE_2_MIN + " min after it entered it and the head unit goes off about 5 min later")
                + (saved.headlampOwed > 0 ? "; the headlamp switch goes back to " + saved.headlampOwed + " when the car leaves mode 2, is switched on or leaves P" : ""));
        if (not != null) {
            powerOffWhyNot = not;
            if (in != null) host.log("not switched off: " + not + "; seen: " + seen);
            return;
        }
        climate.beforePowerOff(climateNotBeforePowerOff);
        boolean ok = host.write(POWER_OFF, POWER_OFF_VALUE);
        if (!ok) {
            powerOffWhyNot = "the power-off could not be handed to the vehicle service";
            host.log("POWER-OFF NOT SENT: the power-off (BCM_FUNC_DISPLAY_ONOFF 0x21207170 = 1) could not be handed to the vehicle service; the car switches off by itself; seen: " + seen);
            return;
        }
        powerOffAt = now;
        powerOffWhyNot = "";
        powerOffs++;
        host.log("POWER-OFF: the car's own power-off written (BCM_FUNC_DISPLAY_ONOFF 0x21207170 = 1) to end Carkit's hold (" + why
                + "); seen: " + seen + "; on the test car it went from usage mode 2 to 1 within about 7 s and the head unit off about 4 min later");
    }

    /** Why the car must not be switched off at this release, or null when every condition holds. */
    private String powerOffBlocker(String why, Inputs in, long now) {
        if (!saved.hold) return "Carkit's hold was not active";
        if ("unplugged".equals(why)) return "unplugging means someone is at the car";
        if (cableInThisHold && in.plugNow == NO) return "the cable was just unplugged: someone is at the car";
        if (saved.lastRequestAt == 0 || saved.lastRequestAt < saved.holdAt) return "Carkit did not ask for mode 2 in this hold";
        if (!in.connected) return "the car's vehicle service isn't reachable";
        if (in.charging == YES) return "the car is charging";
        if (in.charging != NO) return "can't tell whether the car is charging";
        if (!in.gearKnown || !in.inPark) return "the car is not in P";
        if (Float.isNaN(in.speed)) return "the car's speed isn't known";
        if (Math.abs(in.speed) > STANDSTILL_MS) return "the car is moving";
        if (usage == UM_UNKNOWN) return "the usage mode isn't known";
        if (usage != McuUsage.CONVENIENCE) return "the car is in usage mode " + usage + ", not 2";
        if (in.lockSts == CarWatch.LOCK_UNKNOWN) return "can't tell whether the car is locked";
        if (in.lockSts != CarWatch.LOCKED) return "the car isn't locked";
        if (in.doors == UNKNOWN || in.doorsWatchedFrom == 0) return "the doors aren't known";
        if (in.doors == NO) return "a door is open" + (in.doorOpenWhat.isEmpty() ? "" : " (" + in.doorOpenWhat + ")");
        // 0.8.7: from the start of the hold (requests are rare now, and one of them says nothing about who is in the car)
        if (in.doorOpenedAt != 0 && in.doorOpenedAt >= saved.holdAt) return "a door was opened since the hold began";
        if (in.doorsWatchedFrom > saved.holdAt) return "the doors were not watched since the hold began (Carkit or its link to the car restarted)";
        return null;
    }

    /** The conditions as seen, for the log. */
    private String seen(Inputs in, long now) {
        return "gear " + (!in.gearKnown ? "not known" : in.inPark ? "P" : "not P")
                + ", speed " + (Float.isNaN(in.speed) ? "not known" : String.format(Locale.ROOT, "%.1f m/s", in.speed))
                + ", usage mode " + McuUsage.text(usage)
                + ", LockSts " + CarWatch.lockText(in.lockSts)
                + ", doors " + (in.doors == YES ? "closed" : in.doors == NO ? "open" : "not known")
                + (in.doorOpenedAt == 0 ? ", no door seen open" : ", a door last seen open " + age(now - in.doorOpenedAt) + " ago")
                + (in.doorsWatchedFrom == 0 ? "" : ", doors read since " + age(now - in.doorsWatchedFrom) + " ago")
                + ", hold began " + age(now - saved.holdAt) + " ago"
                + ", last request " + (saved.lastRequestAt == 0 ? "none" : age(now - saved.lastRequestAt) + " ago")
                + ", charging " + (in.charging == YES ? "yes" : in.charging == NO ? "no" : "not known")
                + ", cable " + (in.plugNow == YES ? "in" : in.plugNow == NO ? "out" : "not known") + (cableInThisHold ? " (in during the hold)" : "")
                + ", hold " + (saved.hold ? "active" : "not active");
    }

    /** After a power-off: the car should leave mode 2 within seconds; still 2 after POWER_OFF_CHECK_MS: it did not take. */
    private void powerOffTaken(long now) {
        if (powerOffAt == 0 || powerOffNotTaken || saved.hold) return;
        if (usage != McuUsage.CONVENIENCE || now - powerOffAt < POWER_OFF_CHECK_MS) return;
        powerOffNotTaken = true;
        powerOffWhyNot = "the power-off did not take (usage mode still 2 " + POWER_OFF_CHECK_MS / 60_000 + " min later)";
        host.log("the power-off did not take: the car still reads usage mode 2 " + POWER_OFF_CHECK_MS / 1000
                + " s after it; not written again: the car leaves mode 2 by itself about " + MODE_2_MIN + " min after it entered it");
        climate.onEntered(host.elapsed());      // switched on again before that power-off: once more, no climate in the empty car
    }

    /**
     * Lets go now (Android shuts the head unit down): no request after this in this process, and no power-off (the head
     * unit is going off). The service stopping (an update) does not end the hold: the next start takes it over.
     */
    public void releaseNow(String why) {
        shutDown = true;
        if (!saved.hold) return;
        release(why, host.now(), null);
    }

    // ------------------------------------------------------------------ the headlamp switch, the old Parking Comfort

    /** Puts back a headlamp value Carkit owes, when the danger of lit low beams is over or the driver is there. */
    private void headlampBack(Inputs in, long now) {
        if (saved.headlampOwed <= 0 || !in.connected || headlamp != 0 || now < nextHeadlampTry) return;
        String when = null;
        if (in.gearKnown && !in.inPark) when = "the car left P";
        else if (usage == McuUsage.ACTIVE || usage == McuUsage.DRIVING) when = "the car is switched on (usage mode " + usage + ")";
        // 0.8.6: after Carkit's power-off the car is in mode 1 within seconds: back as soon as that is read
        // (the switch back on Auto 10 s after the power-off, and the low beams stayed off in mode 1)
        else if (!saved.hold && (usage == McuUsage.ABANDONED || usage == McuUsage.INACTIVE)) {
            when = powerOffAt != 0 ? "the car left usage mode 2 after Carkit's power-off" : "the car left usage mode 2 and Carkit no longer holds it";
        }
        if (when == null) return;
        nextHeadlampTry = now + HEADLAMP_RETRY_MS;
        host.log("putting the headlamp switch back to " + saved.headlampOwed + " (" + when + ")");
        host.write(HEADLAMP, saved.headlampOwed);
    }

    /** 0.8.0 to 0.8.4 left Parking Comfort at 1: 0 once, never while the stock Camping mode runs. */
    private void legacy(Inputs in, long now) {
        if (!saved.legacyParkingComfort || !in.connected || pc < 0 || now < nextLegacyTry) return;
        if (pc == 0) {
            saved.legacyParkingComfort = false;
            host.save(saved);
            host.log("Parking Comfort reads 0: nothing left from the older Carkit's hold");
            return;
        }
        int camp = host.camping();
        if (camp == YES) {
            saved.legacyParkingComfort = false;
            host.save(saved);
            host.log("Parking Comfort reads 1 and the car's Camping mode is on: left to it (Camping writes 0 itself when it ends)");
            return;
        }
        if (camp == UNKNOWN) {
            nextLegacyTry = now + LEGACY_RETRY_MS;
            String w = host.campingWhy();
            if (!w.equals(legacyWaitLogged)) {
                legacyWaitLogged = w;
                host.log("Parking Comfort reads 1 (left from the older Carkit), but can't tell whether the car's Camping mode is on (" + w + "): not written; looking again every " + LEGACY_RETRY_MS / 1000 + " s");
            }
            return;
        }
        saved.legacyParkingComfort = false;
        host.save(saved);
        host.log("Parking Comfort reads 1, left from the older Carkit's hold: set to 0 once (it ran the climate all night)");
        host.write(PARKING_COMFORT, 0);
    }

    // ------------------------------------------------------------------ time

    /** How long it has been held: the monotonic clock in the same boot (a wall-clock jump changes nothing), else the wall clock. */
    long heldMs() { return since(saved.holdAt, saved.holdElapsed); }

    private long since(long wallAt, long elapsedAt) {
        int boot = host.bootCount();
        if (elapsedAt >= 0 && boot != -1 && saved.holdBoot == boot && host.elapsed() >= elapsedAt) return host.elapsed() - elapsedAt;
        long wall = host.now() - wallAt;
        return wall >= 0 ? wall : -1;
    }

    /**
     * The limit: 0.8.6, only the time held with charging stopped (the stretches before, plus the present one since the
     * hold's start or the last moment of charging); the wall clock as a backstop (a jump forward only ends it early).
     */
    boolean capReached(int capHours) {
        long cap = capHours * 3_600_000L;
        long held = since(saved.capFromAt, saved.capFromElapsed);
        if (saved.capPaused) return saved.stoppedMs >= cap;   // charging now: nothing runs
        if (held < 0) return true;             // cannot tell how long: let go
        if (saved.stoppedMs + held >= cap) return true;
        return saved.stoppedMs + host.now() - saved.capFromAt >= cap;
    }

    // ------------------------------------------------------------------ for the screen

    /** Whether evaluate() should be called every few seconds (nothing to do when off and nothing pending). */
    public boolean needsTicks(Config c) {
        return c.on || window(c) || saved.hold || saved.headlampOwed >= 0 || saved.legacyParkingComfort || saved.climateOwed || climate.busy()
                || (powerOffAt != 0 && host.now() - powerOffAt < LETTING_GO_MS);
    }

    /** Carkit holds the car awake (the Home Assistant sensor "Car kept awake"). */
    public boolean holding() { return saved.hold; }

    public Status status() { return status; }

    private Status makeStatus(Config c, Inputs in, long now) {
        Status s = new Status();
        s.on = c.on;
        s.mode = c.always() ? ALWAYS : PLUGGED;
        s.floorPct = c.floorPct;
        s.capHours = c.capHours;
        s.hold = saved.hold;
        s.homeThisStop = homeThisStop;
        s.plugged = in.plugged;
        s.home = in.home;
        s.charging = in.charging;
        s.usage = usage;
        s.battery = battery;
        s.parkingComfort = pc;
        s.headlamp = headlamp;
        s.headlampOwed = saved.headlampOwed;
        s.legacyParkingComfort = saved.legacyParkingComfort;
        s.climatePower = climate.power();
        s.driverSeat = climate.seat();
        s.nap = climate.nap();
        s.climateOwed = saved.climateOwed;
        s.climateOffs = climate.offs;
        s.climateOns = climate.ons;
        s.climateLast = climate.last;
        s.holds = holds;
        s.releases = releases;
        s.requests = requests;
        s.warnings = warnings;
        s.lastRequest = saved.lastRequestAt;
        s.lastRequestWhy = lastRequestWhy;
        s.lastAfter = lastAfter;
        s.powerOffAt = powerOffAt;
        s.powerOffs = powerOffs;
        s.powerOffWhyNot = powerOffWhyNot;
        s.lockSts = in.lockSts;
        s.doors = in.doors;
        s.speed = in.speed;
        if (saved.hold) {
            s.since = saved.holdAt;
            // 0.8.6: held only because the laptop's ADB window is open (switched off, or past the time limit)
            if (window(c) && (!c.on || (in.charging != YES && (capReached(c.capHours) || latched != null)))) s.windowUntil = c.adbWindowUntil;
            s.until = in.charging == YES ? 0 : saved.capFromAt + c.capHours * 3_600_000L - saved.stoppedMs;
            if (s.until != 0 && window(c)) s.until = Math.max(s.until, c.adbWindowUntil);    // no limit while that window is open
            if (in.charging == YES) {
                s.state = S_HOLDING;
                s.why = "charging";
            } else {
                String b = requestBlocker(in);
                if (b != null) { s.state = S_HOLD_WAITING; s.why = b; }
                else if (pausing && waitUntil > host.elapsed() && usage != McuUsage.CONVENIENCE) {
                    s.state = S_HOLD_WAITING;
                    s.againAt = now + waitUntil - host.elapsed();
                    s.why = "the car did not stay awake after " + MAX_TRIES + " requests";
                }
                else s.state = S_HOLDING;
            }
        } else if (lettingGo(now)) {
            s.state = S_LETTING_GO;
            String r = shown(releasedWhy.isEmpty() ? "switched off" : releasedWhy);
            s.why = powerOffWhyNot.isEmpty() ? r : r + "; not switched off: " + powerOffWhyNot;
            s.since = releasedAt;
        } else if (switchedOff(now)) {
            s.state = S_RELEASED;
            s.why = "switched the car off (" + shown(releasedWhy) + ")";
            s.since = releasedAt;
        } else if (!c.on && !window(c)) {
            s.state = S_OFF;
        } else {
            String not = notWanted(c, in);
            if (not == null && in.charging == YES) {
                s.state = S_CHARGING;
            } else if (not == null) {
                String b = requestBlocker(in);
                s.state = S_NOT_HOLDING;
                s.why = b == null ? "starting" : b;
            } else if (!releasedWhy.isEmpty() && releasedAt > 0) {
                s.state = S_RELEASED;
                s.why = powerOffAt != 0 && !powerOffNotTaken ? "switched the car off (" + shown(releasedWhy) + ")" : shown(releasedWhy);
                s.since = releasedAt;
            } else {
                s.state = S_NOT_HOLDING;
                s.why = not;
            }
            if (S_NOT_HOLDING.equals(s.state) && !s.why.equals(lastNot) && !s.why.equals("starting")) {
                lastNot = s.why;
                if (c.on || window(c)) host.log("not holding: " + s.why);
            }
        }
        return s;
    }

    /** Released, not switched off by Carkit (or the power-off did not take), and the car may still be in mode 2 from Carkit's last request. */
    private boolean lettingGo(long now) {
        if (saved.hold || releasedAt == 0) return false;
        if (powerOffAt != 0 && !powerOffNotTaken) return false;
        // 0.8.7: a hold in which nothing was asked yet (the car was in mode 2 by itself): from the release on
        long from = saved.lastRequestAt != 0 && saved.lastRequestAt >= saved.holdAt ? saved.lastRequestAt : releasedAt;
        if (now - from >= LETTING_GO_MS) return false;
        if (usage == McuUsage.ABANDONED || usage == McuUsage.INACTIVE) return false;
        return usage == McuUsage.CONVENIENCE || usage == UM_UNKNOWN;
    }

    /** 0.8.6: the last release switched the car off with its power-off (shown for LETTING_GO_MS, also when switched off here). */
    private boolean switchedOff(long now) {
        return !saved.hold && powerOffAt != 0 && !powerOffNotTaken && releasedAt == powerOffAt && now - powerOffAt < LETTING_GO_MS;
    }

    /** A release reason as the status line shows it. */
    static String shown(String why) {
        return "switched off".equals(why) ? "the switch was turned off" : why;
    }

    /** The status line, as the screen shows it under the switch. */
    public static String line(Status s, long now, TimeZone tz) {
        switch (s.state) {
            case S_OFF: return "Off";
            case S_HOLDING:
                if ("charging".equals(s.why)) return "Holding: car awake since " + when(s.since, now, tz) + " · charging, so no request until it stops";
                if (s.windowUntil > 0) return "Holding for the laptop's ADB window until " + when(s.windowUntil, now, tz);
                return "Holding: car awake since " + when(s.since, now, tz) + (s.until > now ? " · until " + when(s.until, now, tz) + " at the latest" : "");
            case S_HOLD_WAITING:
                if (s.againAt > 0) return "Not holding just now: " + s.why + ", asking again at " + when(s.againAt, now, tz);
                return "Holding since " + when(s.since, now, tz) + ", no request now: " + s.why;
            case S_CHARGING: return "Not holding yet: the car stays awake while it charges; the hold starts when charging stops";
            case S_LETTING_GO: return "Letting the car switch off (up to about 35 min): " + s.why;
            case S_RELEASED: return "Released at " + when(s.since, now, tz) + ": " + s.why;
            default: return "Not holding: " + s.why;
        }
    }

    /** "21:05", "yesterday 21:05", "tomorrow 21:05", or "Mon 21:05". */
    static String when(long at, long now, TimeZone tz) {
        Calendar a = Calendar.getInstance(tz, Locale.ROOT);
        a.setTimeInMillis(at);
        Calendar n = Calendar.getInstance(tz, Locale.ROOT);
        n.setTimeInMillis(now);
        String hm = String.format(Locale.ROOT, "%02d:%02d", a.get(Calendar.HOUR_OF_DAY), a.get(Calendar.MINUTE));
        long days = dayNumber(a) - dayNumber(n);
        if (days == 0) return hm;
        if (days == -1) return "yesterday " + hm;
        if (days == 1) return "tomorrow " + hm;
        String[] names = { "Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat" };
        return names[a.get(Calendar.DAY_OF_WEEK) - 1] + " " + hm;
    }

    private static long dayNumber(Calendar c) {
        Calendar d = (Calendar) c.clone();
        d.set(Calendar.HOUR_OF_DAY, 12);
        d.set(Calendar.MINUTE, 0);
        d.set(Calendar.SECOND, 0);
        d.set(Calendar.MILLISECOND, 0);
        return Math.round((d.getTimeInMillis() + d.get(Calendar.ZONE_OFFSET) + d.get(Calendar.DST_OFFSET)) / 86_400_000.0);
    }

    private static String clock(long at) { return String.format(Locale.ROOT, "%tR", at); }

    private static String umShort(int um) { return um == UM_UNKNOWN ? "not known" : String.valueOf(um); }

    public static int clampFloor(int p) { return Math.max(FLOOR_MIN, Math.min(FLOOR_MAX, p)); }

    public static int clampCap(int h) { return Math.max(CAP_MIN_H, Math.min(CAP_MAX_H, h)); }

    static String age(long ms) {
        if (ms < 0) return "an unknown time";
        long m = ms / 60_000;
        return m < 60 ? m + " min" : (m / 60) + " h " + (m % 60) + " min";
    }
}
