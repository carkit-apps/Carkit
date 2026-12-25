package dev.ex5.carkit.core;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.UserManager;

/**
 * Starts the service when the head unit has started, and again after the app was updated.
 *
 * 0.6.6: also on LOCKED_BOOT_COMPLETED (this receiver is direct-boot aware for that alone), which Android sends to far
 * fewer apps than BOOT_COMPLETED and so arrives earlier: on the car user 10 was unlocked first,
 * Carkit's BOOT_COMPLETED came only 19 s after the Android Auto receiver was running. Only when
 * "Android Auto: passenger can type while driving" is on, so that the patch is applied as early as possible; with it
 * off Carkit starts exactly as before. Nothing is done while the user's storage is still locked (Carkit's settings
 * and log live there): BOOT_COMPLETED follows then.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        boolean early = Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(intent.getAction());
        if (early) {
            UserManager um = context.getSystemService(UserManager.class);
            if (um == null || !um.isUserUnlocked()) return;
            if (!new dev.ex5.carkit.aaunlock.AaUnlockSettings(context).on()) return;
        }
        AppLog.init(context);
        AppLog.write("app", "woken by " + intent.getAction());
        CoreService.start(context, null);
    }
}
