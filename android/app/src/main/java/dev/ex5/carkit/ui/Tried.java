package dev.ex5.carkit.ui;

import android.content.Context;

/**
 * 0.7.0: which functions that write something lasting to the car have really worked on this car. A function not yet
 * tried gets a small "Not tested yet" tag after its title (Kit.tag), nothing else: no capitals, no amber.
 * Flip a constant once the car's log shows it working, and the tag goes everywhere at once. Settings can hide all tags.
 */
public final class Tried {
    private Tried() {}

    /** The charge limit's stop: stopped on the car. */
    public static final boolean CHARGE_LIMIT_STOP = true;
    /** The Stop charging button and home-screen icon: the same write as the limit. */
    public static final boolean STOP_CHARGING = true;
    /** Resume charging (writes the AC switch = 1). */
    public static final boolean RESUME_CHARGING = true;     // 0.8.0: proved (DzB tile, top-bar icon)
    /**
     * Unlock pressed twice on the key stops charging: tried on the car, and it did not stop (the lock was read from
     * a property this car never sends). Mended in 0.8.0, not tried on purpose since; the car's own locking and
     * unlocking was counted as two presses, mended in 0.8.7. (The new Current Trip was tried and did not work: said on its page.)
     */
    public static final boolean UNLOCK_AGAIN = false;
    /** A door opening stops charging (0.6.2 door signal). */
    public static final boolean DOOR_STOP = true;           // 0.8.0: proved
    /** The USB socket set for a laptop cable (dealer visit): on (read back 0) and back to USB sticks (read back 1). */
    public static final boolean USB_CABLE = true;
    /** No restrictions while driving: driven with, works. */
    public static final boolean AA_NO_RESTRICTIONS = true;
    /** Keep the car awake at home: held by Carkit (mode 2 within 1 s) and switched off at the end. */
    public static final boolean KEEP_AWAKE = true;
    /** 0.9.0, the Comfort page; true = has run on the car. */
    public static final boolean RAPID_COOLING = false, RECIRCULATE = true, BLUETOOTH_OFF = true, /* [LEAVE] CLIMATE_OFF = false, */ SEAT_MASSAGE = false;
    /** Car appearance: Carstick's Car look works on the car (the same mounts). */
    public static final boolean CAR_LOOK = true;

    /** Whether the tags are shown at all (Settings, on by default). */
    public static boolean shown(Context ctx) { return UiPrefs.get(ctx).tagsShown(); }
}
