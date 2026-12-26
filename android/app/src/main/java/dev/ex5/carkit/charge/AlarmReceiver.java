package dev.ex5.carkit.charge;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;

import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.CoreService;

/** A wake-up alarm of the charge limit: keeps the head unit awake for a moment and hands the alarm to the service. */
public final class AlarmReceiver extends BroadcastReceiver {
    /** Long enough to reconnect to the car, wait out the 15 s the limit must hold, and send the stop. */
    private static final long AWAKE_MS = 90_000;

    @Override public void onReceive(Context context, Intent intent) {
        AppLog.init(context);
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "carkit:charge-alarm").acquire(AWAKE_MS);
        } catch (RuntimeException e) {
            AppLog.write("charge", "no wake lock for the alarm: " + e);
        }
        Intent i = new Intent(ChargeLimitModule.ACTION_ALARM)
                .putExtra(ChargeLimitModule.EXTRA_KIND, intent.getStringExtra(ChargeLimitModule.EXTRA_KIND))
                .putExtra(ChargeLimitModule.EXTRA_PLANNED, intent.getLongExtra(ChargeLimitModule.EXTRA_PLANNED, 0));
        CoreService.start(context, i);
    }
}
