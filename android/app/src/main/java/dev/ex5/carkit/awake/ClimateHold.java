package dev.ex5.carkit.awake;

import dev.ex5.carkit.trip.McuUsage;
import dev.ex5.carkit.vhal.Vhal;

/**
 * 0.8.7, part of "Keep the car awake at home": no climate in the empty car. In usage mode 2 the car brings back the last
 * state of its climate, so a car that Carkit holds there, locked and empty, was cooling (seen: held
 * for minutes, climate power 1, A/C 1, AUTO 1, fan 2). One write of 0 to HVAC_POWER_ON (Vhal.CLIMATE_POWER, area 5)
 * switched all of it off, and it stayed off. The car remembers that 0: after it left mode 2 and was asked back at
 * 30 s later, power, A/C, fan and AUTO still read 0. So one write per hold is normally enough (it is still looked at after every
 * entry), and without the 1 put back the driver would find the climate off.
 *
 * The style of the headlamp switch in AwakeRules: remembered (saved, so that it survives a restart), written, put back.
 *
 * Off: after each entry into mode 2 by Carkit's own request, from SETTLE_MS to WATCH_MS after it, when the climate reads 1,
 * and the car is locked, all its doors are closed, nobody is in the driver's seat, and Parking Comfort (Camping uses the same
 * property) and the nap mode are off. Anything of that not readable: not written. At most one write per entry. Nobody loses
 * a running climate by it: Carkit asks for mode 2 only from modes 0 and 1, in which the car had already stopped it.
 *
 * Back on, once, and only if Carkit switched it off: when somebody comes back (unlocked with a door open or the driver's
 * seat occupied, or mode 13), or right before Carkit's own power-off (AwakeRules.release), so that the car has the climate
 * as it was left when the driver opens the door. A climate that reads 1 again in between was switched on by somebody: the
 * note is dropped and nothing is written. A climate that was off is never switched on.
 */
final class ClimateHold {
    static final int POWER = Vhal.CLIMATE_POWER, SEAT = Vhal.SEAT_OCCUPIED, NAP = Vhal.NAP_MODE, COMFORT = Vhal.PARKING_COMFORT;
    static final int YES = AwakeRules.YES, NO = AwakeRules.NO, UNKNOWN = AwakeRules.UNKNOWN;

    /** The car needs a moment to bring its climate back after it entered mode 2. */
    static final long SETTLE_MS = 3_000;
    /** Something still not read this long after the entry: the vehicle service is asked for all its values once. */
    static final long ASK_MS = 8_000;
    /** How long after an entry the climate is looked at; later a climate that comes on was switched on by somebody. */
    static final long WATCH_MS = 60_000;
    /** Usage mode 2 read this long after a request at most counts as entered by it (the MCU log came 44 s late). */
    static final long OURS_MS = 90_000;
    /** The climate should read back what was written within this. */
    static final long TAKE_MS = 10_000;

    private final AwakeRules.Host host;
    private final AwakeRules.Saved saved;

    // what the car says (-1 = not known, or not available)
    private int power = UNKNOWN, seat = UNKNOWN, nap = UNKNOWN, comfort = UNKNOWN;

    private long enteredEl = -1;        // the entry being looked at (elapsed ms), -1 = none
    private boolean asked;              // all values asked for in this entry
    private String said = "";           // the last reason logged in this entry
    private int sent = UNKNOWN;         // the value written and not yet read back
    private long sentEl;
    private boolean returnAsked;
    private long askedForEl = -1;       // Home Assistant switched the climate on (elapsed ms), -1 = never
    private boolean awaiting;           // asked for mode 2, not seen in it yet: a 1 now is the car bringing its climate back

    int offs, ons;                      // writes, for the status
    String last = "";                   // the last step, for the status

    ClimateHold(AwakeRules.Host host, AwakeRules.Saved saved) {
        this.host = host;
        this.saved = saved;
        if (saved.climateOwed) host.log("climate: Carkit switched it off during a hold; it is switched on again once, when somebody comes back");
    }

    /** Something still to look at or to read back. */
    boolean busy() { return enteredEl >= 0 || sent != UNKNOWN; }

    int power() { return power; }
    int seat() { return seat; }
    int nap() { return nap; }

    // ------------------------------------------------------------------ from the car

    /** A value of the climate's power (area 5), the driver's seat (area 1), the nap mode or Parking Comfort; UNKNOWN when not available. */
    void onValue(int prop, int value) {
        if (prop == SEAT) { seat = value; return; }
        if (prop == NAP) { nap = value; return; }
        if (prop == COMFORT) { comfort = value; return; }
        if (prop != POWER) return;
        if (power != value) host.log("car: climate power = " + (value == UNKNOWN ? "not available" : String.valueOf(value)));
        power = value;
        if (value == UNKNOWN) return;
        if (value == sent) {
            step(value == 0 ? "is off: the car took it" : "is on again: the car took it");
            sent = UNKNOWN;
            if (value == 0) enteredEl = -1;     // done for this entry: a 1 from here on is somebody's
            return;
        }
        if (value == 1 && saved.climateOwed && enteredEl < 0 && !awaiting) {
            forget("the climate was switched on by somebody or by another app: nothing to put back any more");
        }
    }

    /** The link to the vehicle service went. */
    void onDisconnected() { power = seat = nap = comfort = UNKNOWN; }

    // ------------------------------------------------------------------ from the rules

    /** Carkit asked for mode 2: what the climate read before no longer counts. */
    void onRequest() {
        power = UNKNOWN;
        enteredEl = -1;
        sent = UNKNOWN;
        awaiting = true;
    }

    /** The car is in mode 2 because of Carkit's request (or is still in it although Carkit switched it off). */
    void onEntered(long el) {
        if (askedForEl >= 0 && el - askedForEl < WATCH_MS) return;
        enteredEl = el;
        awaiting = false;
        asked = false;
        said = "";
    }

    /**
     * 0.12.3: the climate is about to be switched on through Home Assistant, in a car that may be locked and empty: whoever asked
     * wants it on. This entry into mode 2, or the one just asked for, is not looked at any more.
     */
    void askedFor() {
        enteredEl = -1;
        awaiting = false;
        askedForEl = host.elapsed();
        if (saved.climateOwed) forget("the climate is switched on through Home Assistant");
    }

    /** At every evaluation. */
    void evaluate(AwakeRules.Inputs in, int usage, long el) {
        if (sent != UNKNOWN && el - sentEl >= TAKE_MS) {
            step("the car did not take the write (climate power still reads " + text(power) + " " + TAKE_MS / 1000 + " s later); not written again");
            if (sent == 0 && power == 1 && saved.climateOwed) { saved.climateOwed = false; host.save(saved); }
            sent = UNKNOWN;
            enteredEl = -1;
        }
        boolean usable = usage == McuUsage.CONVENIENCE || usage == McuUsage.ACTIVE || usage == McuUsage.DRIVING;
        if (!usable) enteredEl = -1;
        else awaiting = false;
        if (enteredEl >= 0) check(in, el);
        if (saved.climateOwed && usable) back(in, usage);
        else returnAsked = false;
    }

    private void check(AwakeRules.Inputs in, long el) {
        long t = el - enteredEl;
        if (t < SETTLE_MS || sent != UNKNOWN) return;
        if (t > WATCH_MS) {
            if (power == UNKNOWN) step("can't be read: left as it is");
            enteredEl = -1;
            return;
        }
        if (!asked && t >= ASK_MS && (power == UNKNOWN || (power == 1 && unread(in)))) {
            asked = true;
            host.askAll();
        }
        if (power == UNKNOWN) return;
        if (power != 1) { say("is off in the held car: nothing to do"); return; }
        String not = blocker(in);
        if (not != null) { say("is on in the held car, not switched off: " + not); return; }
        saved.climateOwed = true;
        host.save(saved);                       // before the write: known after a crash
        step("is on in the locked, empty car: switched off (it is switched on again when somebody comes back)");
        sent = 0;
        sentEl = el;
        if (!host.write(POWER, 0)) {
            sent = UNKNOWN;
            saved.climateOwed = false;
            host.save(saved);
            step("could not be switched off: no link to the vehicle service");
            enteredEl = -1;
            return;
        }
        offs++;
    }

    /** Whether something the check needs is not known (the lock comes with the car's log, asking does not bring it). */
    private boolean unread(AwakeRules.Inputs in) {
        return in.doors == UNKNOWN || seat == UNKNOWN || comfort == UNKNOWN || nap == UNKNOWN;
    }

    /** Why the climate must not be switched off now, or null. */
    private String blocker(AwakeRules.Inputs in) {
        if (!in.connected) return "the car's vehicle service isn't reachable";
        if (in.lockSts == CarWatch.LOCK_UNKNOWN) return "can't tell whether the car is locked";
        if (in.lockSts != CarWatch.LOCKED) return "the car isn't locked";
        if (in.doors == UNKNOWN) return "the doors aren't known";
        if (in.doors == NO) return "a door is open" + (in.doorOpenWhat.isEmpty() ? "" : " (" + in.doorOpenWhat + ")");
        if (seat != Vhal.SEAT_EMPTY && seat != Vhal.SEAT_TAKEN) return "can't tell whether somebody is in the driver's seat";
        if (seat == Vhal.SEAT_TAKEN) return "somebody is in the driver's seat";
        if (comfort == UNKNOWN) return "can't tell whether Parking Comfort or Camping is on";
        if (comfort != 0) return "Parking Comfort or Camping is on";
        if (nap == UNKNOWN) return "can't tell whether the nap mode is on";
        if (nap != 0) return "the nap mode is on";
        return null;
    }

    /** Somebody comes back: the climate as they left it, once. */
    private void back(AwakeRules.Inputs in, int usage) {
        String who = usage == McuUsage.DRIVING ? "the car is ready to drive"
                : in.lockSts != 1 ? null
                : in.doors == NO ? "unlocked, a door is open" + (in.doorOpenWhat.isEmpty() ? "" : " (" + in.doorOpenWhat + ")")
                : seat == Vhal.SEAT_TAKEN ? "unlocked, somebody is in the driver's seat" : null;
        if (who == null || !in.connected) { returnAsked = false; return; }
        if (power == UNKNOWN) {
            if (!returnAsked) { returnAsked = true; host.askAll(); }
            return;
        }
        if (power == 1) { forget("it is on already (" + who + ")"); return; }
        on("somebody is back (" + who + ")");
    }

    /**
     * Right before Carkit's own power-off: 1 once, so that the car has the climate as it was left when it wakes (whether it
     * remembers a value written this late is still to be tried on the car). leftOut: the note stays until somebody is back.
     */
    void beforePowerOff(boolean leftOut) {
        enteredEl = -1;                         // a 1 from here on is Carkit's own (or was left on): not switched off again
        if (!saved.climateOwed) return;
        if (leftOut) { step("not switched on before the power-off (left out): it is when somebody comes back"); return; }
        if (power == 1) { forget("it is on already (before the power-off)"); return; }
        on("right before the power-off, which stops it again within a second: so the car remembers it as it was left");
    }

    private void on(String why) {
        saved.climateOwed = false;
        host.save(saved);                       // before the write: never twice
        step("switched on again once: " + why);
        enteredEl = -1;                         // also within the first minute after an entry: this 1 is not the car's
        sent = 1;
        sentEl = host.elapsed();
        if (!host.write(POWER, 1)) {
            sent = UNKNOWN;
            saved.climateOwed = true;
            host.save(saved);
            step("could not be switched on: no link to the vehicle service; it stays noted");
            return;
        }
        ons++;
    }

    private void forget(String why) {
        saved.climateOwed = false;
        host.save(saved);
        step("the note \"was on\" is dropped: " + why);
    }

    /** Logged once per entry and text. */
    private void say(String line) {
        if (line.equals(said)) return;
        said = line;
        step(line);
    }

    private void step(String line) {
        last = line;
        host.log("climate " + line);
    }

    private static String text(int v) { return v == UNKNOWN ? "not known" : String.valueOf(v); }
}
