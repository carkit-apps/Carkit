package dev.ex5.carkit.charge;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;

import dev.ex5.carkit.core.AppLog;

/**
 * 0.7.4: the charging button's state, shown in two places: Carkit's own entry in the Apps list, and the "Charging"
 * tile in DzB Desktop Icons' car controls (DzB Patch).
 *
 * The Apps list entry shows the state (ChargeLimiter.buttonState): each state is an activity-alias of
 * StopChargingActivity with its own icon and label, exactly one enabled at a time (showOwn). The DzB tile hears the
 * state from a broadcast (tellDzb). A tap, on either, acts on the state read at the moment of the tap.
 *
 * 0.7.5: the small app dev.ex5.stopcharging that Carkit could install for the DzB home screen, and its
 * switch, are gone: DzB never redraws an app icon, and the DzB tile and the top-bar icon (ChargeNotice) cover it.
 */
public final class ChargeButton {
    static final String DZB = "com.flyme.auto.car3d";
    static final String EXTRA_STATE = "state";
    private static final String PART = "charge";

    /** The states (ChargeLimiter.B_*), in the order of the aliases' names. */
    static final String[] STATES = { ChargeLimiter.B_UNKNOWN, ChargeLimiter.B_CHARGING, ChargeLimiter.B_STOPPED,
            ChargeLimiter.B_CHARGED, ChargeLimiter.B_IDLE, ChargeLimiter.B_UNPLUGGED };

    /** The label the button shows in a state (the same as the aliases' labels). */
    public static String label(String state) {
        switch (state == null ? "" : state) {
            case ChargeLimiter.B_CHARGING: return "Stop charging";
            case ChargeLimiter.B_STOPPED: return "Start charging";
            case ChargeLimiter.B_CHARGED: return "Charged";
            case ChargeLimiter.B_IDLE: return "Not charging";
            case ChargeLimiter.B_UNPLUGGED: return "Not plugged in";
            default: return "Charging";
        }
    }

    /** The alias's name part for a state: "Charging", "Stopped", ... ("Unknown" for anything else). */
    static String suffix(String state) {
        for (String s : STATES) if (s.equals(state)) return Character.toUpperCase(s.charAt(0)) + s.substring(1);
        return "Unknown";
    }

    /** Carkit's own alias for a state (in AndroidManifest.xml). */
    static String ownAlias(String state) { return "dev.ex5.carkit.ChargingButton" + suffix(state); }

    /** Enables Carkit's own alias for this state and disables the others (the Apps list entry). */
    public static void showOwn(Context c, String state) {
        try {
            swap(c.getPackageManager(), c.getPackageName(), ownAlias(state), STATES, ChargeButton::ownAlias);
        } catch (RuntimeException e) {
            AppLog.write(PART, "charging button: the Apps list entry could not be changed: " + e);
        }
    }

    interface Namer { String name(String state); }

    /** The wanted alias first (so that the package always has an entry), then the others off; no call when already so. */
    static void swap(PackageManager pm, String pkg, String want, String[] states, Namer namer) {
        ComponentName w = new ComponentName(pkg, want);
        if (pm.getComponentEnabledSetting(w) != PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
            pm.setComponentEnabledSetting(w, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
        for (String s : states) {
            String n = namer.name(s);
            if (n.equals(want)) continue;
            ComponentName o = new ComponentName(pkg, n);
            if (pm.getComponentEnabledSetting(o) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
                pm.setComponentEnabledSetting(o, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
        }
    }

    /**
     * DzB Patch: the "Charging" car-control tile in DzB Desktop Icons hears the state from the broadcast
     * dev.ex5.carkit.CHARGE_STATE (to its package only, extra "state" and "label"; it listens only to senders holding
     * dev.ex5.carkit.permission.CHARGE_BUTTON), at each change and when it asks (CHARGE_STATE_REQUEST,
     * StateRequestReceiver). An unpatched DzB has no receiver for it: nothing happens.
     */
    static final String ACTION_DZB_STATE = "dev.ex5.carkit.CHARGE_STATE";

    /** Called at each change of the state (ChargeLimitModule.publish) and when DzB asks: always sent while DzB is installed. */
    static void tellDzb(Context context, String state) {
        if (state == null) return;
        try { context.getPackageManager().getPackageInfo(DZB, 0); } catch (PackageManager.NameNotFoundException e) { return; }
        try {
            context.sendBroadcast(new Intent(ACTION_DZB_STATE).setPackage(DZB).putExtra(EXTRA_STATE, state).putExtra("label", label(state))
                    .addFlags(Intent.FLAG_RECEIVER_FOREGROUND));
        } catch (RuntimeException e) {
            AppLog.write(PART, "DzB could not be told the charging state: " + e);
        }
    }

    private ChargeButton() { }
}
