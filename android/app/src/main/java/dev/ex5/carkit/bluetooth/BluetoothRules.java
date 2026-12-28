package dev.ex5.carkit.bluetooth;

import dev.ex5.carkit.awake.CarWatch;
import dev.ex5.carkit.comfort.ComfortCar;
import dev.ex5.carkit.comfort.Ids;
import dev.ex5.carkit.comfort.LeaveRules;

/**
 * 0.12.0, "Bluetooth off when you have left the car". No Android in it (BluetoothModule is the Android side). On by default.
 *
 * A car that is awake on its charger calls the paired phones again and again, also through the walls of a house: the phone's
 * sound then goes to the empty car. (Each time keep-awake renews usage mode 2 the car restarts its Bluetooth and calls.)
 *
 * Off, when all of this has held for WAIT_MS in a row: gear P and not ready to drive; locked from outside (LockSts 3 with the
 * key, the door handle, the phone, walking away, Home Assistant, or the car locking itself again after an unlock nobody used); every door and
 * the boot closed; the driver's seat empty, and the passenger's (whose signal flickers) not occupied most of the last 30 s;
 * Parking Comfort, Camping and nap mode not on. A lock, door, gear or seat that can't be read counts as "somebody may be in it". THE BACK SEATS
 * CAN'T BE USED: the car knows who sits there (for its belt warning), but gives apps only whether a rear belt is buckled
 * (0x254074EE areas 0x10, 0x20, 0x40), and that value stands still once the car is off. So somebody left there alone in a car
 * locked from outside is not seen (they lose the car's Bluetooth, no more).
 * Once it has been decided for this lock, a Bluetooth the car switches on again is switched off at once, before a phone answers.
 *
 * On again, only if Carkit switched it off, at the first sign of anybody: unlocked, a door open, a front seat taken, out of P,
 * ready to drive, or this function switched off. That debt is saved, so an update or a restart in between does not lose it.
 */
public final class BluetoothRules {
    private static final int UNKNOWN = ComfortCar.UNKNOWN;
    public static final long WAIT_MS = 10_000;
    /** A switch the adapter has not followed is asked for again after this long. */
    public static final long RETRY_MS = 10_000;

    public interface Host {
        long elapsed();
        /** Whether the adapter took the request. */
        boolean bluetooth(boolean on);
        void owed(boolean owed);
        void log(String line);
    }

    private final Host host;
    private boolean owed, left, seenOff = true, stillOn, askedOn;
    private long since, askedAt = -RETRY_MS;
    private String why = "", loggedWhy = "";

    public BluetoothRules(Host host, boolean owed) { this.host = host; this.owed = owed; this.left = owed; }

    /** Carkit switched it off, and has to switch it on again. */
    public boolean owed() { return owed; }
    /** Why it is not switched off now ("" = it is, or is about to be). */
    public String why() { return why; }
    /** Something is counted or still to be followed. */
    public boolean needsTicks() { return left ? stillOn : since != 0 || owed; }

    public void evaluate(boolean on, boolean adapterOn, LeaveRules.Inputs in) {
        long now = host.elapsed();
        stillOn = adapterOn;
        String back = !on ? "switched off in Carkit" : somebody(in);
        if (back != null) {
            why = back;
            left = false;
            since = 0;
            if (!owed) return;
            if (adapterOn) { settle("Bluetooth is on again (" + back + ")"); return; }
            if (askedOn && now - askedAt < RETRY_MS) return;      // (just asked off: on at once all the same)
            askedOn = true;
            askedAt = now;
            host.log("Bluetooth on again: " + back + (host.bluetooth(true) ? "" : ": NOT taken, trying again"));
            return;
        }
        if (!on) return;
        String b = left ? null : blocker(in);
        if (b != null) {
            why = b;
            since = 0;
            if (!b.equals(loggedWhy)) { loggedWhy = b; host.log("left on: " + b); }
            return;
        }
        why = "";
        if (!left) {
            if (since == 0) since = Math.max(1, now);
            if (now - since < WAIT_MS) return;
            if (Float.isNaN(in.passengerShare) || in.passengerShare > 0.5f) {
                why = "somebody may be in the passenger's seat";       // (off as soon as the last 30 s say no; the wait is not begun again)
                return;
            }
            left = true;
            loggedWhy = "";
            seenOff = true;
        }
        if (!adapterOn) { seenOff = true; return; }
        if (!seenOff && now - askedAt < RETRY_MS) return;     // asked for, and not there yet
        seenOff = false;
        askedOn = false;
        askedAt = now;
        boolean first = !owed;
        if (first) { owed = true; host.owed(true); }        // saved first: whatever happens next, it is switched on again
        host.log("Bluetooth off: " + (first ? "locked and empty for " + WAIT_MS / 1000 + " s" : "the car switched it on again, and is still locked and empty")
                + (host.bluetooth(false) ? "" : ": NOT taken, trying again"));
    }

    private void settle(String line) {
        owed = false;
        host.owed(false);
        host.log(line);
        askedOn = false;
        askedAt = host.elapsed() - RETRY_MS;
    }

    /** A sign of somebody, or null. Only what the car really says: a lost link or an unread value is none. */
    static String somebody(LeaveRules.Inputs in) {
        if (!in.connected) return null;
        if (in.usage == 13) return "ready to drive";
        if (in.gear != UNKNOWN && in.gear != Ids.GEAR_P) return "out of P";
        if (in.lockSts != CarWatch.LOCK_UNKNOWN && in.lockSts != CarWatch.LOCKED) return "unlocked";
        if (in.doors == CarWatch.NO) return "open: " + (in.openWhat.isEmpty() ? "a door" : in.openWhat);
        if (in.driverSeat == Ids.OCCUPIED) return "somebody is in the driver's seat";
        return null;
    }

    /** Why the car can't be called empty, or null. */
    static String blocker(LeaveRules.Inputs in) {
        if (!in.connected) return "no connection to the car";
        if (in.gear != Ids.GEAR_P) return "can't tell which gear it is in";
        if (in.lockSts != CarWatch.LOCKED || in.lockTrig == UNKNOWN) return "can't tell if the car is locked";
        if (!ComfortCar.outside(in.lockTrig) && in.lockTrig != 5 && in.lockTrig != 10) return "not locked from outside";
        if (in.doors != CarWatch.YES) return "can't tell if the doors are closed";
        if (in.driverSeat != Ids.EMPTY) return "can't tell if somebody is in the driver's seat";
        if (in.parkingComfort != 0 && in.parkingComfort != UNKNOWN) return "Parking Comfort or Camping is on";
        if (in.nap != 0 && in.nap != UNKNOWN) return "nap mode is on";
        return null;
    }
}
