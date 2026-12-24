package dev.ex5.carkit.comfort;

import dev.ex5.carkit.vhal.Vhal;

/**
 * 0.9.0: the car's properties the Comfort page reads or writes, with the area each one is for.
 */
public final class Ids {
    private Ids() {}

    /**
     * The vehicle service's usage mode (int, read only): 1 abandoned, 2 inactive, 3 convenience, 4 active, 5 driving. It
     * changes at once; the same in the MCU log (0, 1, 2, 11, 13) can come up to some tens of seconds later.
     */
    public static final int USAGE_MODE = Vhal.USAGE_MODE;

    /** The car's Rapid Cooling (boolean, global). Available in usage modes 2, 11 and 13 only. */
    public static final int RAPID_COOLING = 0x21207677;     // 555775607
    /** The cabin's temperature, float, 0.1 steps. NOT 0x11600703, which stays at 25.0 on this car. */
    public static final int CABIN_TEMP = Vhal.CABIN_TEMP;
    /** The outside temperature, float, whole degrees. */
    public static final int OUTSIDE_TEMP = Vhal.OUTSIDE_TEMP;

    // the climate; unavailable in usage modes 0 and 1
    public static final int CLIMATE_POWER = Vhal.CLIMATE_POWER;
    public static final int AREA_CLIMATE = Vhal.CLIMATE_AREA;
    public static final int AC = 0x15200505, MAX_AC = 0x15200506, RECIRC_ON = 0x15200508;
    public static final int AREA_AC = 117;
    public static final int CLIMATE_AUTO = 0x1520050A, SET_TEMP = 0x15600503;
    public static final int FAN = 0x15400500;               // area 5: 0 off, 1 to 9
    /** Recirculation (int, area 1): 0 automatic, 1 recirculate, 3 fresh air. */
    public static final int RECIRC_MODE = 0x25407673;       // 624981619
    public static final int RECIRC_AUTO = 0, RECIRC_INSIDE = 1, RECIRC_FRESH = 3;
    public static final int SEAT_VENT = 0x15400513, SEAT_HEAT = 0x1540050B;
    /** The windows' positions: read for the log beside the rapid cooling, NEVER written. */
    public static final int WINDOW_POS = 0x13400BC0;        // 322964416

    // who is in the car
    /** Per seat, areas 1 and 4 only: 1 empty, 2 occupied. The driver's is steady, the passenger's flickers. */
    public static final int SEAT_OCCUPIED = Vhal.SEAT_OCCUPIED;
    public static final int EMPTY = Vhal.SEAT_EMPTY, OCCUPIED = Vhal.SEAT_TAKEN;
    /** Per seat: 1 buckled, 0 not. Right only in usage mode 13 (parked, an empty seat reads 1). */
    public static final int BELT = 0x254074EE;              // 624981230
    /** Parking Comfort; the car's Camping mode uses the same switch. */
    public static final int PARKING_COMFORT = Vhal.PARKING_COMFORT;
    public static final int NAP_MODE = Vhal.NAP_MODE;

    // seat massage, per seat
    /** Reads what the seat really does, about 1.1 s after a write. */
    public static final int MASSAGE_ON = 0x252070CD;        // 622883021
    /** 1 low, 2 medium, 3 high. */
    public static final int MASSAGE_STRENGTH = 0x254070CA;  // 624980170
    /** 1 to 6, see MassageRules.PROGRAMMES. */
    public static final int MASSAGE_PROGRAMME = 0x254070CE; // 624980174

    public static final int DRIVER = 1, PASSENGER = 4;

    /** Android's VehicleGear. */
    public static final int GEAR_N = 1, GEAR_R = 2, GEAR_P = 4, GEAR_D = 8;

    public static String name(int prop) {
        switch (prop) {
            case USAGE_MODE: return "usageMode";
            case RAPID_COOLING: return "rapidCooling";
            case CABIN_TEMP: return "cabinTemp";
            case OUTSIDE_TEMP: return "outsideTemp";
            case CLIMATE_POWER: return "climatePower";
            case AC: return "ac";
            case MAX_AC: return "maxAc";
            case RECIRC_ON: return "recircOn";
            case CLIMATE_AUTO: return "climateAuto";
            case SET_TEMP: return "setTemp";
            case FAN: return "fan";
            case RECIRC_MODE: return "recircMode";
            case SEAT_VENT: return "seatVent";
            case SEAT_HEAT: return "seatHeat";
            case WINDOW_POS: return "windowPos";
            case SEAT_OCCUPIED: return "seatOccupied";
            case BELT: return "belt";
            case PARKING_COMFORT: return "parkingComfort";
            case NAP_MODE: return "napMode";
            case MASSAGE_ON: return "massageOn";
            case MASSAGE_STRENGTH: return "massageStrength";
            case MASSAGE_PROGRAMME: return "massageProgramme";
            default: return "0x" + Integer.toHexString(prop);
        }
    }

    /** "rapidCooling 0x21207677", with "@5" when it has an area. */
    public static String text(int prop, int area) {
        String n = name(prop), hex = "0x" + Integer.toHexString(prop);
        return (n.equals(hex) ? hex : n + " " + hex) + (area == 0 ? "" : "@" + area);
    }
}
