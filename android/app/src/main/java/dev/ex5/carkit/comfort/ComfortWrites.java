package dev.ex5.carkit.comfort;

/**
 * 0.9.0: everything the Comfort page may ever write to the car: a list of property, area and value. Whatever is not in it
 * is refused before it is sent (ComfortWritesTest): no window, sunroof, blind, door, boot, seat position, drive mode or
 * safety system, not even another part of the climate. ComfortModule.write is the only way out and asks refusal() first.
 */
public final class ComfortWrites {
    private ComfortWrites() {}

    public static final int UNKNOWN = ComfortCar.UNKNOWN;

    public static boolean allowed(int prop, int area, int value) {
        switch (prop) {
            case Ids.RAPID_COOLING: return area == 0 && (value == 0 || value == 1);
            case Ids.RECIRC_MODE: return area == 1 && (value == Ids.RECIRC_AUTO || value == Ids.RECIRC_INSIDE || value == Ids.RECIRC_FRESH);
            // [LEAVE] case Ids.CLIMATE_POWER: return area == Ids.AREA_CLIMATE && value == 0;          // off only
            case Ids.MASSAGE_ON: return seat(area) && (value == 0 || value == 1);
            case Ids.MASSAGE_STRENGTH: return seat(area) && value >= 1 && value <= 3;
            case Ids.MASSAGE_PROGRAMME: return seat(area) && value >= 1 && value <= 6;
            default: return false;
        }
    }

    private static boolean seat(int area) { return area == Ids.DRIVER || area == Ids.PASSENGER; }

    /** Why this write is not sent, or null when it may be. before: what the car reads now (UNKNOWN: it can't be read). */
    public static String refusal(int prop, int area, int value, int before) {
        if (!allowed(prop, area, value)) return "not in Comfort's list of writes";
        if (before == UNKNOWN) return "its value now can't be read";
        return null;
    }
}
