package dev.ex5.carkit.charge;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;

import java.util.Locale;

import dev.ex5.carkit.MainActivity;
import dev.ex5.carkit.R;
import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.CoreService;
import dev.ex5.carkit.ha.ChargeStatus;

/**
 * 0.7.4, the charging notification (the main control): while a cable is plugged in, Carkit's own
 * notification (the foreground service's, CoreService.NOTIFICATION: one notification, never a second one) says how
 * charging stands, and its one button stops or starts charging. The button goes to the same code as the charging
 * button (ChargeLimiter.button: the state is read again at the tap). Unplugged, or the switch "Charging icon in the top bar"
 * off, it is the plain "Watching the car" again. Its channel is the service's (low importance: no sound, no heads-up).
 *
 * On the car, Flyme never shows it: its notification list (AutoSystemUIPlugin, FlymeAutoNotificationDataManager.
 * checkEntry) only takes notifications from about 30 Flyme and ecarx packages, and never an ongoing or a foreground
 * service one. What Flyme does take from any app is a top-bar icon: a notification with the extras below
 * (StatusIconManager.FLAG_STATUS_ICON_*) puts an icon in the top bar, and a tap on it sends the notification's
 * content intent. So the same notification carries that icon, and its content intent is the button's (stop or
 * start) when there is one, else the Charging page.
 */
public final class ChargeNotice {
    public static final String K_PLAIN = "plain", K_CHARGING = "charging", K_STOPPED = "stopped", K_CHARGED = "charged",
            K_NO_POWER = "nopower", K_IDLE = "idle";
    private static final String PART = "charge";

    /** What the notification says. action = the button's label, "" = no button. */
    public static final class Content {
        public String kind = K_PLAIN, title = "", text = "", action = "";
        String key() { return kind + "|" + title + "|" + text + "|" + action; }
    }

    /**
     * The words for a state. forced: a state set by the debug extra (tests: the display only, from ChargeLimiter.B_*
     * or K_NO_POWER), "" = the car's.
     */
    public static Content of(ChargeLimiter.Status s, String forced) {
        Content c = new Content();
        String b = forced != null && !forced.isEmpty() ? forced : s.button;
        boolean noPower = K_NO_POWER.equals(forced) || (forced == null || forced.isEmpty()) && noPower(s);
        float ceiling = s.startCeiling;
        String limit = ceiling < ChargeLimiter.FULL_PCT ? pct(ceiling) : "100 %";
        if (ChargeLimiter.B_CHARGING.equals(b)) {
            c.kind = K_CHARGING;
            c.title = "Charging · " + pct(s.soc) + " → " + limit;
            StringBuilder t = new StringBuilder();
            if (!Float.isNaN(s.powerKw) && s.powerKw >= ChargeLimiter.MIN_POWER_KW) t.append(String.format(Locale.US, "%.1f kW", s.powerKw));
            if (s.etaMs >= 0) t.append(t.length() > 0 ? " · " : "").append("about ").append(ChargeLimitModule.span(s.etaMs)).append(" to ").append(limit);
            c.text = t.length() > 0 ? t.toString() : "Stops by itself at " + limit;
            c.action = "Stop charging";
        } else if (noPower) {
            c.kind = K_NO_POWER;
            c.title = "Plugged in · no power from the socket";
            c.text = "Battery " + pct(s.soc) + ". The cable is in, but the socket gives no power";
        } else if (ChargeLimiter.B_CHARGED.equals(b)) {
            c.kind = K_CHARGED;
            c.title = "Charged to " + pct(s.soc);
            c.text = ceiling < ChargeLimiter.FULL_PCT ? "The " + limit + " limit is reached" : "Full";
        } else if (ChargeLimiter.B_STOPPED.equals(b)) {
            c.kind = K_STOPPED;
            c.title = "Plugged in · charging stopped at " + pct(Float.isNaN(s.manualStopSoc) ? s.soc : s.manualStopSoc);
            c.text = "Stays stopped until you start it again or unplug";
            if (ChargeStatus.HA.equals(s.manualStopBy)) {                          // 0.13.3: not "stopped by you"
                c.title = "Plugged in · paused by Home Assistant at " + pct(Float.isNaN(s.manualStopSoc) ? s.soc : s.manualStopSoc);
                c.text = "Home Assistant can start it again, or you can";
            }
            c.action = "Start charging";
        } else if (ChargeLimiter.B_IDLE.equals(b)) {
            c.kind = K_IDLE;
            c.title = "Plugged in · not charging";
            c.text = "Battery " + pct(s.soc);
        }
        return c;
    }

    /** "Plugged, socket off": plug in, not charging, charging voltage 0 V, charge state 0. */
    static boolean noPower(ChargeLimiter.Status s) {
        return s.plugged && !s.charging && !Float.isNaN(s.voltage) && s.voltage < 1f
                && (s.chargeState == 0 || s.chargeState == ChargeLimiter.UNKNOWN);
    }

    // ------------------------------------------------------------------ Flyme's top-bar icon

    /** The extras Flyme's top bar reads (AutoSystemUIPlugin, StatusIconManager). */
    static final String FLYME_ICON = "flag_status_icon_notification", FLYME_ICON_ID = "flag_status_icon_id",
            FLYME_ICON_ICON = "flag_status_icon_icon", FLYME_ICON_HIDE = "flag_status_icon_hide",
            FLYME_ICON_DESCRIBE = "flag_status_icon_describe";
    /** Ours. Flyme's own icons use 2 to 22, 100 and 101; the list is one for all apps, so a number nobody else uses. */
    public static final int FLYME_ICON_NUMBER = 7406;
    /** The bitmap's size in pixels (the top bar's icons are about 45 px high at 160 dpi). */
    static final int FLYME_ICON_PX = 64;

    static int topBarIcon(String kind) {
        if (K_CHARGING.equals(kind)) return R.drawable.ic_topbar_charging;
        if (K_STOPPED.equals(kind)) return R.drawable.ic_topbar_stopped;
        if (K_CHARGED.equals(kind)) return R.drawable.ic_topbar_charged;
        return R.drawable.ic_topbar_idle;
    }

    /**
     * Adds the top-bar icon to a notification: shown for every kind but plain, hidden (still sent, with the same
     * number, or Flyme would keep the last one up: an update without the number is skipped) for plain. A bitmap: the
     * top bar runs as user 0, where Carkit is not installed, so it could not load a resource icon of ours.
     */
    public static void topBar(Context context, Notification.Builder b, String kind, String describe) {
        Bundle x = new Bundle();
        x.putBoolean(FLYME_ICON, true);
        x.putInt(FLYME_ICON_ID, FLYME_ICON_NUMBER);
        x.putBoolean(FLYME_ICON_HIDE, K_PLAIN.equals(kind));
        x.putString(FLYME_ICON_DESCRIBE, describe);
        try {
            Drawable d = context.getDrawable(topBarIcon(kind));
            Bitmap bm = Bitmap.createBitmap(FLYME_ICON_PX, FLYME_ICON_PX, Bitmap.Config.ARGB_8888);
            d.setBounds(0, 0, FLYME_ICON_PX, FLYME_ICON_PX);
            d.draw(new Canvas(bm));
            x.putParcelable(FLYME_ICON_ICON, Icon.createWithBitmap(bm));
        } catch (RuntimeException e) {
            AppLog.write(PART, "the top-bar icon could not be drawn: " + e);
        }
        b.addExtras(x);
    }

    static String pct(float f) { return Float.isNaN(f) ? "? %" : String.format(Locale.US, "%.0f %%", Math.floor(f)); }

    // ------------------------------------------------------------------ on the screen

    /**
     * At most one post per MIN_GAP_MS: Android drops a package's notification posts above about 5 a second, and the
     * car sends its values in bursts (at the plug-in above all), so a dropped last post would leave an old state on
     * screen. A change inside the gap is posted at its end, always the newest content.
     */
    static final long MIN_GAP_MS = 1_000;

    private final Context context;
    private final Handler handler;
    private String shownKey = "", shownKind = K_PLAIN;
    private Content want;
    private boolean scheduled;
    private long lastPostAt = -MIN_GAP_MS;

    ChargeNotice(Context context, Handler handler) { this.context = context; this.handler = handler; }

    /** Shows the content (or the plain notification), only when it changed. On the service's thread. */
    void show(Content c, boolean on) {
        if (!on) c = new Content();
        want = c;
        if (c.key().equals(shownKey)) return;
        long wait = lastPostAt + MIN_GAP_MS - SystemClock.elapsedRealtime();
        if (wait > 0) {
            if (!scheduled) { scheduled = true; handler.postDelayed(this::flush, wait); }
            return;
        }
        post(c);
    }

    private void flush() {
        scheduled = false;
        if (want != null && !want.key().equals(shownKey)) post(want);
    }

    private void post(Content c) {
        String key = c.key();
        lastPostAt = SystemClock.elapsedRealtime();
        boolean wasPlain = K_PLAIN.equals(shownKind);
        boolean newKind = !c.kind.equals(shownKind);
        shownKey = key;
        shownKind = c.kind;
        try {
            NotificationManager nm = context.getSystemService(NotificationManager.class);
            if (K_PLAIN.equals(c.kind)) {
                if (!wasPlain) {
                    nm.notify(CoreService.NOTIFICATION, CoreService.plainNotification(context));
                    AppLog.write(PART, "charging notification: back to the plain one");
                }
                return;
            }
            // The content intent: on the car, a tap on the top-bar icon (Flyme shows no notification of ours, see
            // above). With a button, the button's; else the Charging page.
            PendingIntent content = c.action.isEmpty()
                    ? PendingIntent.getActivity(context, 7,
                            new Intent(context, MainActivity.class).putExtra("section", "charge").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)
                    : PendingIntent.getForegroundService(context, 9,
                            new Intent(context, CoreService.class).setAction(ChargeLimitModule.ACTION_BUTTON)
                                    .putExtra(ChargeLimitModule.EXTRA_WHO, "the charging icon in the top bar (\"" + c.action + "\")"),
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = new Notification.Builder(context, CoreService.CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle(c.title)
                    .setContentText(c.text)
                    .setContentIntent(content)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setShowWhen(false)
                    .setCategory(Notification.CATEGORY_STATUS);
            if (!c.action.isEmpty()) {
                PendingIntent tap = PendingIntent.getForegroundService(context, 8,
                        new Intent(context, CoreService.class).setAction(ChargeLimitModule.ACTION_BUTTON)
                                .putExtra(ChargeLimitModule.EXTRA_WHO, "the charging notification's \"" + c.action + "\""),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                b.addAction(new Notification.Action.Builder(null, c.action, tap).build());
            }
            topBar(context, b, c.kind, c.title + (c.action.isEmpty() ? "" : " · tap: " + c.action));
            nm.notify(CoreService.NOTIFICATION, b.build());
            if (newKind) AppLog.write(PART, "charging notification: " + c.title + (c.action.isEmpty() ? "" : " [" + c.action + "]"));
        } catch (RuntimeException e) {
            AppLog.write(PART, "the charging notification could not be shown: " + e);
        }
    }
}
