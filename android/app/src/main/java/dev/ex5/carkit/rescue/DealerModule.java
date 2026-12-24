package dev.ex5.carkit.rescue;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.ex5.carkit.MainActivity;
import dev.ex5.carkit.R;
import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.CoreService;
import dev.ex5.carkit.core.Module;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;
import dev.ex5.carkit.vhal.VhalClient;

/**
 * "ADB rescue" inside the service: the Dealer visit switch, the car's USB socket mode as the car sends it, the write
 * through the vehicle service, and a reminder in the notifications for as long as the socket is (to be) in ADB cable
 * mode, with a "Back to USB sticks" button. The rules are DealerRules.
 */
public final class DealerModule implements Module, DealerRules.Host {
    public static final String ACTION_SETTINGS = "dev.ex5.carkit.rescue.SETTINGS";
    public static final String ACTION_BACK = "dev.ex5.carkit.rescue.BACK";

    private static final String PART = "rescue";
    private static final String CHANNEL = "dealer";
    private static final int NOTIFICATION = 7;

    private final Context context;
    private final Handler handler;
    private final VhalClient vhal;
    private final DealerSettings settings;
    private final Map<String, Runnable> timers = new HashMap<>();
    private DealerRules rules;
    private volatile DealerRules.Status status = new DealerRules.Status();
    private boolean running;
    private String shown = "";

    public DealerModule(Context context, Handler handler, VhalClient vhal) {
        this.context = context.getApplicationContext();
        this.handler = handler;
        this.vhal = vhal;
        this.settings = new DealerSettings(context);
    }

    public DealerRules.Status status() { return status; }

    // ------------------------------------------------------------------ Module

    @Override public void start() {
        running = true;
        try {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Dealer visit reminder", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setSound(null, null);
            ch.enableVibration(false);
            context.getSystemService(NotificationManager.class).createNotificationChannel(ch);
        } catch (RuntimeException e) {
            log("the reminder's channel could not be made: " + e);
        }
        rules = new DealerRules(this, settings.dealerVisit(), settings.backOwed());
        rules.start();
        publish();
    }

    @Override public void stop() {
        running = false;
        for (Runnable r : timers.values()) handler.removeCallbacks(r);
        timers.clear();
    }

    @Override public void onVhalConnected() { rules.onConnected(System.currentTimeMillis()); publish(); }
    @Override public void onVhalDisconnected(String why) { rules.onDisconnected(); publish(); }

    @Override public void onValues(List<Proto.PropValue> values) {
        boolean any = false;
        for (Proto.PropValue v : values) {
            if (v.prop != Vhal.USB_SOCKET_MODE || !v.hasInt()) continue;
            rules.onMode(v.ints.get(0), System.currentTimeMillis());
            any = true;
        }
        if (any) publish();
    }

    @Override public boolean onCommand(Intent intent) {
        String action = intent.getAction();
        if (ACTION_SETTINGS.equals(action)) {
            rules.setOn(settings.dealerVisit(), System.currentTimeMillis(), "on the card");
            publish();
            return true;
        }
        if (ACTION_BACK.equals(action)) {
            settings.setDealerVisit(false);
            rules.setOn(false, System.currentTimeMillis(), "\"Back to USB sticks\"");
            publish();
            return true;
        }
        return false;
    }

    private void publish() {
        status = rules.status();
        remind(status);
    }

    /** The reminder: up while the socket is (to be) in ADB cable mode, or while going back is not confirmed. */
    private void remind(DealerRules.Status s) {
        String text;
        if (s.on) {
            text = DealerRules.CONFIRMED.equals(s.state)
                    ? "The USB socket is in ADB cable mode: USB sticks do not work (EVCam does not record to its stick)."
                    : DealerRules.NOT_CONFIRMED.equals(s.state)
                    ? "Setting the USB socket to ADB cable mode was NOT confirmed by the car. USB sticks may not work."
                    : "Setting the USB socket to ADB cable mode: USB sticks will not work.";
        } else if (s.backOwed) {
            text = "Putting the USB socket back to USB sticks: not confirmed by the car yet.";
        } else {
            text = "";
        }
        if (text.equals(shown)) return;
        shown = text;
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        try {
            if (text.isEmpty()) {
                nm.cancel(NOTIFICATION);
                return;
            }
            PendingIntent back = PendingIntent.getForegroundService(context, NOTIFICATION, new Intent(context, CoreService.class).setAction(ACTION_BACK),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = new Notification.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("Dealer visit: USB socket in ADB cable mode")
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setContentIntent(PendingIntent.getActivity(context, NOTIFICATION, new Intent(context, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                    .setOngoing(true)
                    .setOnlyAlertOnce(true);
            if (s.on) b.addAction(new Notification.Action.Builder(null, "Back to USB sticks", back).build());
            else b.setContentTitle("Dealer visit: back to USB sticks");
            nm.notify(NOTIFICATION, b.build());
        } catch (RuntimeException e) {
            log("the reminder could not be shown: " + e);
        }
    }

    // ------------------------------------------------------------------ DealerRules.Host

    @Override public boolean write(int mode) { return vhal.setInt(Vhal.USB_SOCKET_MODE, mode); }
    @Override public void saveOwed(boolean back) { settings.setBackOwed(back); }
    @Override public void log(String line) { AppLog.write(PART, line); }

    @Override public void later(final String timer, long delayMs) {
        cancel(timer);
        Runnable r = new Runnable() {
            @Override public void run() {
                if (timers.get(timer) != this) return;
                timers.remove(timer);
                if (!running) return;
                rules.onTimer(timer, System.currentTimeMillis());
                publish();
            }
        };
        timers.put(timer, r);
        handler.postDelayed(r, delayMs);
    }

    @Override public void cancel(String timer) {
        Runnable r = timers.remove(timer);
        if (r != null) handler.removeCallbacks(r);
    }
}
