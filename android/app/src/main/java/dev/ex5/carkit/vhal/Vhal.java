package dev.ex5.carkit.vhal;

/**
 * The car's vehicle service as this app uses it: where it listens and the properties read or written.
 *
 * Source of every number here: the published source of Eucalyptus's "DLB Charging" app (VehiclePropertyObserver.java)
 * and the car's own property list and logs.
 */
public final class Vhal {
    private Vhal() {}

    public static final String HOST = "localhost";
    public static final int PORT = 40004;

    /** Battery level in percent (float). */
    public static final int SOC_PCT = 0x2160730E;
    /** Energy in the battery in Wh (float). */
    public static final int BATTERY_WH = 0x11600309;
    /** Charge plug (int): 10 = not connected, 18 = connected. 0 also counts as not connected. */
    public static final int PLUG_STATE = 0x21407289;
    /** Charge state (int). Logged only. */
    public static final int CHARGE_STATE = 0x2140737E;
    /** AC charging switch (int): 0 = stop, 1 = start. Written 0 by the charge limit and Stop charging; 1 only by "Resume charging" (0.6.1; works on the car). */
    public static final int AC_CHARGE_SWITCH = 0x2140766B;   // 557872747
    /**
     * CHARGE_FUNC_CHARGING_CURRENT: the charging current the driver chose, in A (float; read/write; 127.0 = no limit
     * set, as read). 0.8.6: also written, only by Home Assistant's "Charge current" number (off by
     * default), 5 to 32: the car followed 5, 6, 7 and 32 A within 10 s.
     */
    public static final int CHARGE_CURRENT_SET = 0x21607272;
    /** Its maximum (32.0), minimum (5.0) and step (1.0), read only. */
    public static final int CHARGE_CURRENT_MAX = 0x21607273, CHARGE_CURRENT_MIN = 0x21607274, CHARGE_CURRENT_STEP = 0x21607275;
    /** Charging power in kW (float). */
    public static final int CHARGE_POWER_KW = 0x21607363;
    /** Charging current now, in A (float). */
    public static final int CHARGE_WORK_CURRENT = 0x2160728C;
    /** Charging voltage in V (float). */
    public static final int CHARGE_VOLTAGE = 0x2160728B;     // 559968907

    /**
     * The USB socket's mode (int): 0 = ADB, 1 = USB sticks (the car's SETTING_FUNC_USB_SWITCH, 557872680). Read for the log by "Keep ADB open", which never writes it.
     * Written only by the "Dealer visit" switch (rescue.DealerRules: 0 while it is on, 1 when it is switched off),
     * area 0, like the other settings here. Both ways taken by the car (read back 0, then 1).
     */
    public static final int USB_SOCKET_MODE = 0x21407628;

    /**
     * Ambient (interior mood) light on/off (vendor boolean, global: int 0 = off, 1 = on). Written by "Ambient lights".
     */
    public static final int AMBIENT_LAMP = 0x21207164;    // 555774308
    /** The car's day/night mode (vendor boolean, global; not 0 = night). Read only. */
    public static final int NIGHT_MODE = 0x2120764A;      // 555775562
    /**
     * HEADLIGHTS_STATE, standard Android property (0 = off, 1 = on, 2 = daytime running). Read only; Carkit takes 1 as on.
     */
    public static final int HEADLIGHTS = 0x11400E00;      // 289410560
    /**
     * The car's own "day starts at" and "night starts at" times for its custom day/night mode: int, local time as
     * hour * 100 + minute (07:45 = 745), area 0. Custom Profiles sets both too. Written by "Night mode by
     * sunrise and sunset".
     */
    public static final int CUSTOM_DAY_TIME = 0x21407201;    // 557871617
    public static final int CUSTOM_NIGHT_TIME = 0x21407202;  // 557871618
    // Not used, for the record: ambient colour 0x2540702E and brightness 0x254071C3 (1 to 20),
    // both int32 with area 5; the older colour array 0x2141767A (int32 vector, area 0).

    // ---- Read only by the Home Assistant bridge (0.4.0), only while it is switched on. All but RANGE_KM are Android's
    // standard property ids; the values in brackets were read from the car's vehicle HAL, parked.
    /** CURRENT_GEAR, int, Android's VehicleGear: 1 = N, 2 = R, 4 = P, 8 = D (and 16 and up: gears of D). [4] */
    public static final int CURRENT_GEAR = 0x11400401;    // 289408001
    /** GEAR_SELECTION, int, the same values; used when CURRENT_GEAR is not sent. [4] */
    public static final int GEAR_SELECTION = 0x11400400;  // 289408000
    /**
     * DOOR_POS, int per door (areas 1, 4, 16, 64 and 0x20000000 the tailgate): 0 = closed. [all 0] 0.6.2: the EX5
     * never fills it (0 in every dump, also with a door open); the door rule uses CAR_STATE and TRUNK_STATUS, and this
     * only as a fallback once it has ever read non-zero.
     */
    public static final int DOOR_POS = 0x16400B00;        // 373295872
    /** DOOR_LOCK, boolean per door (areas 1, 4, 16, 64): 1 = locked. [all 1] */
    public static final int DOOR_LOCK = 0x16200B02;       // 371198722
    /**
     * 0.12.0: SETTING_FUNC_CENTRAL_LOCK, boolean, global: reads 1 = locked (the lock computer's own state, unlike DOOR_LOCK,
     * which stays at 1), and takes 1 to lock and 0 to unlock. Written only for Home Assistant, only in P.
     */
    public static final int CENTRAL_LOCK = 0x21207040;    // 555774016
    /** WINDOW_POS, int per window, percent open: 0 = closed. Only ever written 0, by VhalClient.closeWindows(). */
    public static final int WINDOW_POS = 0x13400BC0;      // 322964416
    /** The four side windows (the other two areas are the sunroof and its blind). */
    public static final int[] SIDE_WINDOWS = { 0x10, 0x40, 0x100, 0x400 };
    /** 0.12.0, for Home Assistant: the car's Rapid Cooling (global) and the set temperature (float, area 1, 0.5 steps). */
    public static final int RAPID_COOLING = 0x21207677;   // 555775607
    public static final int SET_TEMP = 0x15600503, SET_TEMP_AREA = 1;     // 358614275
    /**
     * SENSOR_TYPE_TEMPERATURE_AMBIENT: the outside temperature, float, degrees Celsius, whole degrees.  Up to 0.8.6 this was Android's ENV_OUTSIDE_TEMPERATURE (0x11600703), which on this car stays at
     * 25.0 whatever the weather.
     */
    public static final int OUTSIDE_TEMP = 0x216072CC;    // 559968972
    /** SENSOR_TYPE_TEMPERATURE_INDOOR: the cabin's temperature, float, degrees Celsius, 0.1 steps (area 0). */
    public static final int CABIN_TEMP = 0x216072CD;      // 559968973
    /**
     * The range in km (vendor float). [430 at 90.7 %, 459 at 97.1 %] It reads the same as Android's RANGE_REMAINING
     * (0x11600308), which on this car has the status ERROR and the km in it (not metres): so this one is used.
     * *(Inferred from the two dumps; the property's name is not known.)*
     */
    public static final int RANGE_KM = 0x216072DA;        // 559968986
    /** PERF_ODOMETER, float, km. Used for the trip summary's distance only (no entity of its own). [3132] */
    public static final int ODOMETER = 0x11600204;        // 291504644
    /** PERF_VEHICLE_SPEED, float, m/s. Used only to tell a drive from moving the car a metre. [0] */
    public static final int SPEED = 0x11600207;           // 291504647

    /**
     * 0.6.1: the vehicle MCU's text log (vendor string; each value carries a window of the MCU's recent lines, so lines
     * repeat). Read only by "Unlock again to stop charging" (unlock.UnlockDetector), only while that is on. Seen on the
     * car (the unlock press lines "[InputMsgChange_0]" and "PAS_Byte225=3").
     */
    public static final int MCU_LOG = 0x2110801F;         // 554729503

    /**
     * 0.6.2: the EX5's door signal. Vendor, global (area 0), int32 vector of 14, ON_CHANGE (sent only when one of its
     * signals changes). In the car's vehicle HAL: PAS_FUNC_HPA_CAR_CONFIG_HMI_CAR_STATE (the parking assist's "car
     * state" for its 3D car picture), made from the CAN signals DoorDrvrSts, DoorPassSts, DoorLeReSts, DoorRiReSts,
     * HoodSts, TrSts, then mirrors and lights. Index 0 driver's door, 1 front passenger, 2 rear left, 3 rear right,
     * 4 bonnet, 5 boot; 1 = open, 2 = closed, 0 = unknown. Read by "Stop charging when a door opens".
     */
    public static final int CAR_STATE = 0x214174A3;       // 557937827
    public static final int CAR_STATE_DRIVER = 0, CAR_STATE_PASSENGER = 1, CAR_STATE_REAR_LEFT = 2, CAR_STATE_REAR_RIGHT = 3,
            CAR_STATE_BONNET = 4, CAR_STATE_BOOT = 5;
    public static final int CAR_STATE_OPEN = 1, CAR_STATE_CLOSED = 2;
    /**
     * 0.6.2: the boot (tailgate), finer: BCM_FUNC_TRUNK_DOOR_STATUS, vendor global int. 0 unknown, 1 fully closed,
     * 2 moving up, 3 move-up stopped, 4 stopped while opening, 5 fully open, 6 moving down, 7 move-down stopped,
     * 8 stopped while closing, 9 half closed. Anything but 1 (and 0) = not closed. Same source as CAR_STATE.
     */
    public static final int TRUNK_STATUS = 0x214073BC;    // 557872060
    public static final int TRUNK_CLOSED = 1;

    /**
     * 0.6.7: the car's usage mode (SENSOR_TYPE_USG_MODE, vendor global int, read only). Values as the vehicle service
     * sends them (ecarx ISensorEvent USG_MODE_* minus 2102016): 1 abandoned, 2 inactive (switched off), 3 convenience
     * (awake, not ready), 4 active, 5 driving (ready); the MCU log writes the same as 0, 1, 2, 11 and 13 (trip.UsageCheck).
     * Seen on the car: 3 when the car wakes, 5 from just before a drive until the
     * switch-off, then 2 (and 1 later); once 3 while the MCU log said 2.
     * Fixed: up to 0.8.6 the hex read 0x2140741C, which is the car's touch-sound setting and always reads 1; it
     * is why the usage mode was taken for "stuck". Read for the log beside the MCU log, which stays the source for now.
     */
    public static final int USAGE_MODE = 0x2140751C;      // 557872412
    public static final int UM_ABANDONED = 1, UM_INACTIVE = 2, UM_CONVENIENCE = 3, UM_ACTIVE = 4, UM_DRIVING = 5;
    /**
     * 0.6.7: TRIP_DI_TOTAL_DISTANCE (vendor float, km), area 1 = the Subtotal ("小计里程", the trip the driver resets),
     * area 2 = the Current Trip ("本次里程"). TRIP_DI_TOTAL_DURATION (vendor int, seconds), the same areas. Both read
     * AVAILABLE while the car is on (usage mode 3 to 5) and UNAVAILABLE while it is off.
     */
    public static final int TRIP_DISTANCE = 0x24607385;   // 610300805
    public static final int TRIP_DURATION = 0x24407386;   // 608203654
    public static final int TRIP_AREA_SUBTOTAL = 1, TRIP_AREA_CURRENT = 2;
    /**
     * TRIP_FUNC_RESET (vendor boolean, global, READ_WRITE): the trip computer's reset command. On the EX5 the HAL sends
     * any write as TripRstReq 1 "ResetTrip1_All" = the Tripmeter's reset (the stock app's Tripmeter "Reset"). Logged
     * only: Carkit NEVER writes it (0.6.9).
     */
    public static final int TRIP_FUNC_RESET = 0x212072A8;  // 555774632
    /**
     * TRIP_FUNC_AUTO_RESET_OPTION (vendor int, global, READ_WRITE): the Current Trip's automatic reset option, 0 "4 hours",
     * 1 "Reset After Recharge", 2 parking/refuel, 3 "Reset After Parking" (the HAL sends 1/2 as TripAutoRstMode 1
     * "AutoFuelCharge", 0/3 as 2 "AutoTrip" = after about 4 hours parked). 3 on the test car. Written only by the trip
     * feature's flip (0.6.9, did not work, off by default).
     * Fixed: the hex of both trip ids had 75 for 72 up to 0.6.9 (0x214075A9 / 0x212075A8, ids the car does not have:
     * the vehicle service answered "isSupportClient 0" and dropped every write). Checked on the car:
     * a write of 0x214072A9 over this service is taken (isSupportClient 1, the HAL's onSetProperty, TripAutoRstMode to
     * the MCU), exactly like the stock app's tap; ecarx.adaptapi TripData maps TRIP_FUNC_AUTO_RESET_OPTION to it too.
     */
    public static final int TRIP_AUTO_RESET_OPTION = 0x214072A9;  // 557871785

    /**
     * 0.8.0: the car's Parking Comfort switch (SCENE_FUNC_PARKING_COMFORT_SWITCH, vendor global int, area 0): 1 = hold the
     * car awake after the driver leaves, 0 = let go. What the stock Camping mode writes (CarSceneModeManager.setCampingMode); proven on the car (armed, locked, still up). After a release the car
     * stays up about 30 min more. 0.8.0 to 0.8.4: written by "Keep the car awake at home"; from 0.8.5 only 0, once, to
     * clean up a hold an older Carkit left (it does nothing in usage mode 1 and runs the climate all night).
     */
    public static final int PARKING_COMFORT = 0x21207626;   // 555775526
    /**
     * 0.8.0: the exterior light switch (SETTING_FUNC_LAMP_EXTERIOR_LIGHT_CONTROL, vendor global int): 0 = off, 3 = auto.
     * Camping mode sets it to 0 while it holds the car awake and back to 3 when it ends (log); on Auto the
     * low beams of a car held awake come on in the dark (set back to 3 at dusk, the headlamps came on).
     * Written only by "Keep the car awake at home": 0 before each usage-mode request (in usage mode 2 the low
     * beams came on with the switch on Auto, at night), the saved value back when the car leaves mode 2, is switched on or
     * leaves P.
     */
    public static final int HEADLAMP_SWITCH = 0x21407016;   // 557871126

    /**
     * 0.8.5: TRANSMIT_USAGE_MODE (vendor global int, area 0, write only, always AVAILABLE). A write of 2 makes the vehicle
     * service send the voice assistant's power request (VoiceVMMPowerModeSet = 1 for 1 s): the car
     * moved from usage mode 1 to 2 within seconds and stayed there about 35 min.
     * Written only by "Keep the car awake at home" (awake.AwakeRules), only the value 2.
     */
    public static final int TRANSMIT_USAGE_MODE = 0x2140764E;   // 557872718
    /**
     * 0.8.5: NOTIFY_INFO (vendor global int vector): {notifyID, notifyStatus (1 shown, 0 gone), ...}, as the stock
     * ECarXCarPopService reads it (values[0], values[1]): popups 1394 and 478, the car's "leaving
     * convenience" warning (StrtMsgToDrvr = 12), about 35 min after one usage-mode request. Read only.
     */
    public static final int NOTIFY_INFO = 0x214173CE;   // 557937614
    /**
     * 0.8.6: BCM_FUNC_DISPLAY_ONOFF (vendor global boolean, written as int 1, area 0): the car's own power-off, the
     * control-centre tile "Turn off power? Pressing the brake pedal turns the power back on" (the vehicle service sends
     * BevPwrCtrl). Available in usage modes 2, 11 and 13, in P, at standstill. Proven on the car:
     * from usage mode 2 to 1 within about 7 s, the low beams off at
     * once, the head unit off 4 min 15 s later. Written only by "Keep the car awake at home" (awake.AwakeRules), only 1,
     * only to end its own hold, and only when every condition there holds (P, standstill, mode 2, locked, no door opened).
     */
    public static final int POWER_OFF = 0x21207170;     // 555774320

    /**
     * 0.8.7: HVAC_POWER_ON (Android's standard id, boolean per area, written as int 0 or 1): the climate as a whole, area
     * CLIMATE_AREA on this car. Available in usage modes 2, 11 and 13 only. Checked on the car: a car held
     * in mode 2 by Carkit, locked and empty, had brought its last climate state back (power 1, A/C 1, AUTO 1, fan 2); one
     * write of 0 switched all of it off, and it stayed off. Written only by "Keep the car awake at home" (awake.ClimateHold):
     * 0 in an empty locked car, and 1 once to give back what it switched off.
     */
    public static final int CLIMATE_POWER = 0x15200510;   // 354419984
    public static final int CLIMATE_AREA = 5;
    /** 0.8.7: whether a seat is occupied (vendor int per seat, read only): 1 empty, 2 occupied; the driver's is area 1. */
    public static final int SEAT_OCCUPIED = 0x25407500;   // 624981248
    public static final int SEAT_DRIVER = 1, SEAT_EMPTY = 1, SEAT_TAKEN = 2;
    /** 0.8.7: the car's nap mode (vendor boolean, global): 1 = on. Read only. */
    public static final int NAP_MODE = 0x212072B9;        // 555774649

    /** 0.8.7: a property of the windows (Android's area type WINDOW): refused by every ordinary write (VhalClient); 0.12.0: closeWindows() alone may close them. */
    public static boolean isWindow(int prop) { return (prop & 0x0F000000) == 0x03000000; }

    /** Is this a float property (Android's type bits)? */
    public static boolean floatType(int prop) { return (prop & 0x00FF0000) == 0x00600000; }

    public static final int PLUG_NOT_CONNECTED = 10;
    public static final int PLUG_CONNECTED = 18;
    public static final int AC_STOP = 0;
    /** 0.6.1: written only by "Resume charging", on the driver's request. Works on the car. */
    public static final int AC_START = 1;

    public static String name(int prop) {
        switch (prop) {
            case SOC_PCT: return "soc";
            case BATTERY_WH: return "batteryWh";
            case PLUG_STATE: return "plug";
            case CHARGE_STATE: return "chargeState";
            case AC_CHARGE_SWITCH: return "acSwitch";
            case CHARGE_CURRENT_SET: return "currentSet";
            case CHARGE_POWER_KW: return "powerKw";
            case CHARGE_WORK_CURRENT: return "currentA";
            case CHARGE_VOLTAGE: return "voltage";
            case USB_SOCKET_MODE: return "usbMode";
            case AMBIENT_LAMP: return "ambient";
            case NIGHT_MODE: return "nightMode";
            case HEADLIGHTS: return "headlights";
            case CUSTOM_DAY_TIME: return "customDayTime";
            case CUSTOM_NIGHT_TIME: return "customNightTime";
            case CURRENT_GEAR: return "gear";
            case GEAR_SELECTION: return "gearSelection";
            case DOOR_POS: return "doorPos";
            case DOOR_LOCK: return "doorLock";
            case OUTSIDE_TEMP: return "outsideTemp";
            case CABIN_TEMP: return "cabinTemp";
            case CLIMATE_POWER: return "climatePower";
            case SEAT_OCCUPIED: return "seatOccupied";
            case NAP_MODE: return "napMode";
            case RANGE_KM: return "rangeKm";
            case ODOMETER: return "odometer";
            case SPEED: return "speed";
            case MCU_LOG: return "mcuLog";
            case CAR_STATE: return "carState";
            case TRUNK_STATUS: return "trunkStatus";
            case USAGE_MODE: return "usageMode";
            case TRIP_DISTANCE: return "tripDistance";
            case TRIP_DURATION: return "tripDuration";
            case TRIP_FUNC_RESET: return "TRIP_FUNC_RESET";
            case TRIP_AUTO_RESET_OPTION: return "TRIP_FUNC_AUTO_RESET_OPTION";
            case PARKING_COMFORT: return "parkingComfort";
            case HEADLAMP_SWITCH: return "headlampSwitch";
            case TRANSMIT_USAGE_MODE: return "TRANSMIT_USAGE_MODE";
            case NOTIFY_INFO: return "notifyInfo";
            case POWER_OFF: return "BCM_FUNC_DISPLAY_ONOFF (the car's power-off)";
            default: return "0x" + Integer.toHexString(prop);
        }
    }

    public static boolean isFloat(int prop) {
        switch (prop) {
            case SOC_PCT: case BATTERY_WH: case CHARGE_CURRENT_SET: case CHARGE_POWER_KW:
            case CHARGE_WORK_CURRENT: case CHARGE_VOLTAGE:
                return true;
            default:
                return false;
        }
    }

    public static boolean isWatched(int prop) {
        switch (prop) {
            case SOC_PCT: case BATTERY_WH: case PLUG_STATE: case CHARGE_STATE: case AC_CHARGE_SWITCH:
            case CHARGE_CURRENT_SET: case CHARGE_POWER_KW: case CHARGE_WORK_CURRENT: case CHARGE_VOLTAGE:
                return true;
            default:
                return false;
        }
    }
}
