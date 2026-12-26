package dev.ex5.carkit.ui;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;

import dev.ex5.carkit.R;
import dev.ex5.carkit.StopChargingActivity;
import dev.ex5.carkit.core.AppLog;

/**
 * "Add to home screen" for Stop charging. A launcher that takes pinned shortcuts gets one (the result in a snackbar);
 * this car's launcher does not, so the Charging page shows where the Stop charging icon is instead (the Apps List).
 */
final class PinStop {
    private PinStop() {}

    /** Whether this launcher takes pinned shortcuts (the car's Flyme launcher does not). */
    static boolean supported(Activity act) {
        try {
            ShortcutManager sm = act.getSystemService(ShortcutManager.class);
            return sm != null && sm.isRequestPinShortcutSupported();
        } catch (RuntimeException e) {
            return false;
        }
    }

    static void add(Activity act, Kit k) {
        try {
            ShortcutManager sm = act.getSystemService(ShortcutManager.class);
            if (sm != null && sm.isRequestPinShortcutSupported()) {
                ShortcutInfo info = new ShortcutInfo.Builder(act, "stop_charging_pin")
                        .setShortLabel(act.getString(R.string.stop_charging))
                        .setLongLabel(act.getString(R.string.stop_charging_long))
                        .setIcon(Icon.createWithResource(act, R.mipmap.ic_stop_charging))
                        .setIntent(new Intent(StopChargingActivity.ACTION_STOP_ONLY).setClass(act, StopChargingActivity.class))
                        .build();
                sm.requestPinShortcut(info, null);
                AppLog.write("charge", "asked the launcher to add \"Stop charging\" to the home screen");
                k.snackbar(act.getString(R.string.pin_asked));
                return;
            }
        } catch (RuntimeException e) {
            AppLog.write("charge", "the pinned shortcut failed: " + e);
        }
        AppLog.write("charge", "this launcher takes no pinned shortcuts: the screen shows how to add the icon");
        Kit.Box b = k.box(act.getString(R.string.pin_title), false);
        b.paragraph(act.getString(R.string.pin_manual_1));
        b.button(act.getString(R.string.pin_ok), 1, b.dialog::dismiss);
        b.show();
    }
}
