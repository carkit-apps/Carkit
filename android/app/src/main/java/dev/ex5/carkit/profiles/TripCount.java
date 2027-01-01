package dev.ex5.carkit.profiles;

/**
 * 0.10.0: a driver's own trips. "Once every 3 trips" is meant for the person: trips somebody else drove don't count. Kept
 * per profile; the car's trip number (TripRules.tripNumber) only says when a new one begins. No Android in it.
 */
public final class TripCount {
    /** Trips driven so far, and the car's trip number of the last of them (-1: none). */
    public int driven, last = -1;

    public TripCount(int driven, int last) { this.driven = driven; this.last = last; }

    /** The number of the trip that is on now, or of the next one when nobody has driven off yet. */
    public int number(int carTrip) { return carTrip == last ? driven : driven + 1; }

    /** Driving in the car's trip carTrip: true when it is counted now (to be saved). */
    public boolean drives(int carTrip) {
        if (carTrip == last) return false;
        driven++;
        last = carTrip;
        return true;
    }
}
