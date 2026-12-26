package dev.ex5.carkit.charge;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.SystemClock;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.Module;
import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;
import dev.ex5.carkit.vhal.VhalClient;

/**
 * The charge limit inside the service: feeds ChargeLimiter with what the car sends, sends its stop, keeps its
 * state in the preferences, and plans the wake-up alarms.
 *
 * Alarms: whether an alarm can wake this head unit while the car charges is not known. So every alarm planned is
 * written down, every alarm that fires says how late it is and how long the head unit slept, and an alarm that
 * never came is reported at the next start. That is the evidence the first nights on the car are for.
 */
public final class ChargeLimitModule implements Module, ChargeLimiter.Host {
    public static final String ACTION_SETTINGS = "dev.ex5.carkit.charge.SETTINGS";
    public static final String ACTION_ALARM = "dev.ex5.carkit.charge.ALARM";
    public static final String ACTION_TEST_DATES = "dev.ex5.carkit.charge.TEST_DATES";
    /** 0.6.1: "Stop charging" (the desktop shortcut); extra EXTRA_WHO for the log. */
    public static final String ACTION_MANUAL_STOP = "dev.ex5.carkit.charge.MANUAL_STOP";
    public static final String EXTRA_WHO = "who";
    /** 0.6.1: "Resume charging" (the card's button). ACTION_TOGGLE is left only for ADB (debug.SET chargeToggle); 0.7.4: no icon toggles any more. */
    public static final String ACTION_RESUME = "dev.ex5.carkit.charge.RESUME";
    public static final String ACTION_TOGGLE = "dev.ex5.carkit.charge.TOGGLE";
    /** 0.7.4: the charging button (Carkit's Apps list entry, DzB's Charging tile): acts on the state read at the tap. */
    public static final String ACTION_BUTTON = "dev.ex5.carkit.charge.BUTTON";
    /** Tests only: the state the button and the notification show (ChargeLimiter.B_* or ChargeNotice.K_NO_POWER; "" = the car's). Display only. */
    public static final String ACTION_FORCE_SHOWN = "dev.ex5.carkit.charge.FORCE_SHOWN";
    /** DzB's Charging tile asked for the state (StateRequestReceiver): it is sent again. */
    public static final String ACTION_STATE_ASKED = "dev.ex5.carkit.charge.STATE_ASKED";
    public static final String EXTRA_STATE = "state";
    /** How long a "Stop charging" waits for the car's values when the service has only just started. */
    private static final long MANUAL_WAIT_MS = 8_000;
    public static final String EXTRA_KIND = "kind";
    public static final String EXTRA_PLANNED = "planned";

    private static final String PART = "charge";
    private static final String KIND_ETA = "eta";          // shortly before the battery should reach the limit
    private static final String KIND_RECHECK = "recheck";  // every RECHECK_MS while a stop may still be owed
    private static final long TICK_MS = 5_000;
    private static final long RECHECK_MS = 15 * 60_000;
    private static final long HEARTBEAT_MS = 10 * 60_000;
    private static final long CHARGING_SEEN_MS = 60 * 60_000;

    private final Context context;
    private final Handler handler;
    private final VhalClient vhal;
    private final ChargeSettings settings;
    private final AlarmManager alarms;
    private ChargeLimiter limiter;
    private ChargeLimiter.Saved saved;
    private volatile ChargeLimiter.Status status = new ChargeLimiter.Status();
    private volatile String etaText = "";
    private long etaAt, recheckAt, lastHeartbeat, lastChargingAt;
    private final EtaPlanner eta = new EtaPlanner();
    private long streamUpdates;
    private boolean running, unreachableNoted;
    private final Handler main = new Handler(android.os.Looper.getMainLooper());
    private volatile String lastManual = "";
    private volatile long lastManualAt;

    public ChargeLimitModule(Context context, Handler handler, VhalClient vhal) {
        this.context = context.getApplicationContext();
        this.handler = handler;
        this.vhal = vhal;
        this.settings = new ChargeSettings(context);
        this.alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        this.notice = new ChargeNotice(this.context, handler);
    }

    // ---- 0.7.4: the charging button (Carkit's Apps list entry, DzB's tile) and the top-bar icon
    private final ChargeNotice notice;
    private String buttonShown, forcedShown = "";

    public ChargeLimiter.Status status() { return status; }
    /** A sentence about when the limit should be reached and the alarm set for it, or "". */
    public String etaText() { return etaText; }

    // ---- 0.7.2: the battery's capacity from the car's own figures, and its daily record
    private BatteryLog healthLog;
    private BatteryHealth health;
    private volatile List<BatteryHealth.Entry> healthEntries = java.util.Collections.emptyList();
    private volatile BatteryHealth.Figure figure = new BatteryHealth.Figure();
    private float odometerKm = Float.NaN, outsideC = Float.NaN;
    private String figureNoted = "";
    private final SimpleDateFormat dayFormat = new SimpleDateFormat("yyyy-MM-dd", Locale.US), clockFormat = new SimpleDateFormat("HH:mm", Locale.US);

    /** The capacity in use and where it comes from (the record, the car now, or the fallback). */
    public BatteryHealth.Figure capacity() { return figure; }
    /** The battery health record, oldest first (a copy that does not change). */
    public List<BatteryHealth.Entry> healthEntries() { return healthEntries; }

    /** 0.7.0: the car's range in km, for the screen's battery strip (NaN while not known). Read only, never acted on. */
    private volatile float rangeKm = Float.NaN;
    public float rangeKm() { return rangeKm; }

    // ------------------------------------------------------------------ Module

    @Override public void start() {
        running = true;
        saved = settings.saved();
        ChargeLimiter.Config c = settings.config();
        limiter = new ChargeLimiter(this, c, saved);
        startHealth();
        log("started: limit " + (c.enabled ? c.limitPct + " %" : "off") + ", full charge "
                + (c.fullEveryDays > 0 ? "every " + c.fullEveryDays + " days" : "never by itself")
                + (c.fullNext ? ", charge to 100 % next time" : "")
                + (c.sendStop ? ", the stop is sent" : ", test mode: the stop is NOT sent, only logged")
                + ", last 100 % " + (saved.lastFullAt == 0 ? "not seen yet (counting from " + day(saved.baselineAt) + ")" : "on " + day(saved.lastFullAt))
                + (saved.stopAt != 0 ? ", a stop was sent during this plug-in at " + time(saved.stopAt) : "")
                + (saved.exempt.isEmpty() ? "" : ", this plug-in runs to 100 % (" + saved.exempt + ")"));
        // An alarm that was planned and is long past never came: the head unit was off, or alarms do not wake it.
        long now = System.currentTimeMillis();
        for (String kind : new String[] { KIND_ETA, KIND_RECHECK }) {
            long at = settings.alarmAt(kind);
            if (at != 0 && at < now - 120_000) {
                log("ALARM MISSED: the \"" + kind + "\" alarm planned for " + time(at) + " had not fired when the app started, "
                        + ((now - at) / 60_000) + " min later (the head unit was off, or alarms do not wake it)");
                settings.setAlarmAt(kind, 0);
            } else if (at != 0) {
                // Still ahead. Android forgets alarms when the head unit restarts, so it is not taken as set:
                // the next look at the car plans it again.
                settings.setAlarmAt(kind, 0);
            }
        }
        handler.postDelayed(ticker, TICK_MS);
        publish();
    }

    @Override public void stop() {
        running = false;
        handler.removeCallbacks(ticker);
    }

    @Override public void onVhalConnected() {
        log("vehicle service connected (" + Vhal.HOST + ":" + Vhal.PORT + ")");
        unreachableNoted = false;
        limiter.onConnected();
        publish();
    }

    @Override public void onVhalDisconnected(String why) {
        if (status.connected) {
            log("vehicle service lost: " + why);
        } else if (!unreachableNoted) {
            unreachableNoted = true;
            log("vehicle service not reachable on " + Vhal.HOST + ":" + Vhal.PORT + " (" + why + "); it keeps trying");
        }
        limiter.onDisconnected();
        rangeKm = Float.NaN;
        publish();
    }

    @Override public void onValues(List<Proto.PropValue> values) {
        streamUpdates += values.size();
        for (Proto.PropValue v : values) {
            if (Vhal.isWatched(v.prop)) limiter.onValue(v);
            else if (v.prop == Vhal.RANGE_KM) { float f = v.asFloat(); if (!Float.isNaN(f) && f >= 0) rangeKm = f; }
            else if (v.prop == Vhal.ODOMETER && v.status == 0) { float f = v.asFloat(); if (!Float.isNaN(f) && f > 0) odometerKm = f; }
            else if (v.prop == Vhal.OUTSIDE_TEMP && v.status == 0) { float f = v.asFloat(); if (!Float.isNaN(f) && f > -60 && f < 70) outsideC = f; }
        }
        publish();
    }

    @Override public boolean onCommand(Intent intent) {
        String action = intent.getAction();
        if (ACTION_SETTINGS.equals(action)) {
            limiter.setConfig(settings.config());
            publish();
            planAlarms();
            return true;
        }
        if (ACTION_TEST_DATES.equals(action)) {
            ChargeLimiter.Saved fresh = settings.saved();
            saved.baselineAt = fresh.baselineAt;
            saved.lastFullAt = fresh.lastFullAt;
            log("test: dates set, last 100 % " + (saved.lastFullAt == 0 ? "never" : day(saved.lastFullAt)) + ", counting from " + day(saved.baselineAt));
            limiter.setConfig(settings.config());
            publish();
            return true;
        }
        if (ACTION_MANUAL_STOP.equals(action) || ACTION_RESUME.equals(action) || ACTION_TOGGLE.equals(action) || ACTION_BUTTON.equals(action)) {
            String who = intent.getStringExtra(EXTRA_WHO);
            int op = ACTION_MANUAL_STOP.equals(action) ? OP_STOP : ACTION_RESUME.equals(action) ? OP_RESUME : ACTION_BUTTON.equals(action) ? OP_BUTTON : OP_TOGGLE;
            run(op, who == null || who.isEmpty() ? "the desktop shortcut" : who, true, SystemClock.elapsedRealtime());
            return true;
        }
        if (ACTION_FORCE_SHOWN.equals(action)) {
            String st = intent.getStringExtra(EXTRA_STATE);
            forcedShown = st == null || "car".equals(st) ? "" : st;      // "car" (or ""): the car's own state again
            log("test: the button and the notification show " + (forcedShown.isEmpty() ? "the car's state again" : "\"" + forcedShown + "\" (display only, nothing sent)"));
            publish();
            return true;
        }
        if (ACTION_STATE_ASKED.equals(action)) {
            if (buttonShown != null) ChargeButton.tellDzb(context, buttonShown);
            return true;
        }
        if (ACTION_ALARM.equals(action)) {
            String kind = intent.getStringExtra(EXTRA_KIND);
            long planned = intent.getLongExtra(EXTRA_PLANNED, 0);
            long late = System.currentTimeMillis() - planned;
            log("alarm \"" + kind + "\" fired, planned for " + time(planned) + ", " + (late / 1000) + " s late; the head unit has slept "
                    + ((SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()) / 1000) + " s since it started");
            if (KIND_ETA.equals(kind)) etaAt = 0; else recheckAt = 0;
            settings.setAlarmAt(kind, 0);
            vhal.retryNow();
            limiter.tick();
            publish();
            planAlarms();
            return true;
        }
        return false;
    }

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!running) return;
            limiter.tick();
            publish();
            planAlarms();
            long now = SystemClock.elapsedRealtime();
            if (status.plugged && now - lastHeartbeat >= HEARTBEAT_MS) {
                lastHeartbeat = now;
                log("still plugged in: " + status.state + ", battery " + num(status.soc, "%.1f %%") + ", power " + num(status.powerKw, "%.2f kW")
                        + ", " + streamUpdates + " values received from the car so far");
            }
            handler.postDelayed(this, TICK_MS);
        }
    };

    // ------------------------------------------------------------------ 0.6.1: "Stop charging"

    /**
     * Stops AC charging by hand (ChargeLimiter.manualStop). When the service has only just started, it waits up to
     * MANUAL_WAIT_MS for the connection and the plug state. With toast, the answer is shown in a short message.
     * Returns the answer, or null when it is still waiting (it then answers later by itself).
     */
    public String manualStop(final String who, final boolean toast, final long since) { return run(OP_STOP, who, toast, since); }
    /** 0.8.6: "Resume charging" without a toast (Home Assistant's Charging switch). */
    public String resume(final String who, final boolean toast, final long since) { return run(OP_RESUME, who, toast, since); }

    static final int OP_STOP = 0, OP_RESUME = 1, OP_TOGGLE = 2, OP_BUTTON = 3;

    private String run(final int op, final String who, final boolean toast, final long since) {
        boolean ready = status.connected && status.plug != ChargeLimiter.UNKNOWN;
        if (!ready && SystemClock.elapsedRealtime() - since < MANUAL_WAIT_MS) {
            handler.postDelayed(() -> { if (running) run(op, who, toast, since); }, 500);
            return null;
        }
        String r = op == OP_STOP ? limiter.manualStop(who) : op == OP_RESUME ? limiter.resume(who) : op == OP_BUTTON ? limiter.button(who) : limiter.toggle(who);
        if (ChargeLimiter.M_RESUMED.equals(r)) for (Runnable l : resumeListeners) l.run();
        lastManual = r;
        lastManualAt = System.currentTimeMillis();
        publish();
        planAlarms();
        if (toast) {
            final String text = tapText(r, status.soc, status.startCeiling);
            main.post(() -> android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_SHORT).show());
        }
        return r;
    }

    /**
     * 0.7.4: the short message after a tap (the charging button, the stop shortcut, Resume): what was done, at which
     * level ("Charging stopped at 76 %", "Charging started", "Already at the 98 % limit", "Not plugged in").
     */
    public static String tapText(String r, float soc, float ceiling) {
        String at = Float.isNaN(soc) ? "" : String.format(Locale.US, " at %.0f %%", Math.floor(soc));
        switch (r) {
            case ChargeLimiter.M_SENT: return "Charging stopped" + at;
            case ChargeLimiter.M_RESUMED: return "Charging started" + (ceiling < ChargeLimiter.FULL_PCT ? String.format(Locale.US, " (it stops at %.0f %%)", ceiling) : "");
            case ChargeLimiter.M_AT_LIMIT: return ceiling < ChargeLimiter.FULL_PCT ? String.format(Locale.US, "Already at the %.0f %% limit", ceiling) : "Already full";
            case ChargeLimiter.M_NOT_PLUGGED: return "Not plugged in";
            case ChargeLimiter.M_NOT_CHARGING: return "Not charging, and not stopped by Carkit: nothing to start";
            case ChargeLimiter.M_ALREADY: return "Not charging (already stopped)";
            default: return manualText(r);
        }
    }

    /** The words for an answer of manualStop, as the shortcut shows them. */
    public static String manualText(String r) {
        switch (r) {
            case ChargeLimiter.M_SENT: return "Charging stopped. You can unplug the car.";
            case ChargeLimiter.M_ALREADY: return "Not charging (already stopped)";
            case ChargeLimiter.M_NOT_CHARGING: return "Not charging";
            case ChargeLimiter.M_NOT_PLUGGED: return "Not charging (not plugged in)";
            case ChargeLimiter.M_DC: return "DC charging: only AC charging can be stopped here";
            case ChargeLimiter.M_NO_CAR: return "No connection to the car: nothing sent";
            case ChargeLimiter.M_RESUMED: return "Charging resumed";
            case ChargeLimiter.M_NOTHING_TO_RESUME: return "Nothing to resume: Carkit did not stop this charge";
            case ChargeLimiter.M_RESUME_FAILED: return "The start could not be sent to the car";
            default: return "The stop could not be sent to the car";
        }
    }

    private final java.util.List<Runnable> resumeListeners = new java.util.ArrayList<>();
    /** Called (on the service's thread) after a resume: the door rule takes a new starting point. */
    public void onResume(Runnable r) { resumeListeners.add(r); }

    /** The last answer of a manual stop ("" = none since the start) and when (wall ms). */
    public String lastManual() { return lastManual; }
    public long lastManualAt() { return lastManualAt; }

    private void publish() {
        status = limiter.status();
        if (status.charging) lastChargingAt = System.currentTimeMillis();
        String shown = forcedShown.isEmpty() ? status.button : ChargeNotice.K_NO_POWER.equals(forcedShown) ? ChargeLimiter.B_IDLE : forcedShown;
        if (!shown.equals(buttonShown)) {
            String was = buttonShown;
            buttonShown = shown;
            log("charging button: " + (was == null ? "" : was + " -> ") + buttonShown + " (\"" + ChargeButton.label(buttonShown) + "\")");
            ChargeButton.showOwn(context, buttonShown);
            ChargeButton.tellDzb(context, buttonShown);
        }
        if (running) notice.show(ChargeNotice.of(status, forcedShown), settings.noticeOn());
        healthStep();
        Runnable l = statusListener;
        if (l != null) l.run();
    }

    private Runnable statusListener;

    /** Called (on the service's thread) each time the status is renewed; null = none. Used by the HA bridge only while it is on. */
    public void setStatusListener(Runnable listener) { statusListener = listener; }

    // ------------------------------------------------------------------ the battery's capacity and its record

    private void startHealth() {
        float old = settings.dropOldPack();
        if (!Float.isNaN(old)) {
            log(String.format(Locale.US, "the old \"Usable battery capacity\" setting (%.2f kWh) is removed: Carkit now takes the car's own figure", old));
        }
        healthLog = new BatteryLog(context.getFilesDir());
        List<BatteryHealth.Entry> all = healthLog.read();
        healthEntries = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(all));
        BatteryHealth.Entry last = all.isEmpty() ? null : all.get(all.size() - 1);
        health = new BatteryHealth(last == null ? "" : last.date);
        String ha = BatteryHealth.haValue(last);
        if (!(ha == null ? "" : ha).equals(settings.healthLast())) settings.setHealthLast(ha);
        log("battery health record: " + (last == null ? "no entry yet (one a day, at the end of a charge to "
                + Math.round(BatteryHealth.MIN_SOC) + " % or more)" : all.size() + (all.size() == 1 ? " entry: " : " entries, the last ") + last));
        figure = BatteryHealth.figure(last, Float.NaN, Float.NaN);
        limiter.setCapacityKwh(figure.kwh);
    }

    /** At each renewal of the status: the record's rule, then the capacity the time-to-limit estimate uses. */
    private void healthStep() {
        if (health == null) return;
        Date now = new Date();
        BatteryHealth.Entry e = health.update(status.connected, status.charging, status.soc, status.batteryWh, outsideC, odometerKm,
                dayFormat.format(now), clockFormat.format(now));
        if (e != null) {
            try {
                healthLog.append(e);
                List<BatteryHealth.Entry> all = new java.util.ArrayList<>(healthEntries);
                all.add(e);
                healthEntries = java.util.Collections.unmodifiableList(all);
                settings.setHealthLast(BatteryHealth.haValue(e));
                BatteryHealth.Summary s = BatteryHealth.summarize(all, 1);
                log("battery health: recorded " + e + (s.count > 1 ? String.format(Locale.US, "; %+.2f kWh since %s (%d entries)", s.changeKwh, s.first.date, s.count) : "; the first entry"));
            } catch (java.io.IOException x) {
                log("battery health: the entry " + e + " could not be written: " + x);
            }
        }
        List<BatteryHealth.Entry> all = healthEntries;
        BatteryHealth.Figure f = BatteryHealth.figure(all.isEmpty() ? null : all.get(all.size() - 1), status.connected ? status.soc : Float.NaN,
                status.connected ? status.batteryWh : Float.NaN);
        figure = f;
        limiter.setCapacityKwh(f.kwh);
        // The log says where the figure comes from when that changes (the live value itself moves all the time).
        String noted = f.from + (f.entry != null ? f.entry.date : "");
        if (!noted.equals(figureNoted)) {
            figureNoted = noted;
            log(String.format(Locale.US, "battery capacity for the estimate: %.2f kWh (%s)", f.kwh,
                    BatteryHealth.FROM_RECORD.equals(f.from) ? "the record's entry of " + f.entry.date
                    : BatteryHealth.FROM_LIVE.equals(f.from) ? String.format(Locale.US, "the car's energy / level now, at %.1f %%", f.liveSoc)
                    : "nothing from the car yet: the fallback"));
        }
    }

    // ------------------------------------------------------------------ ChargeLimiter.Host

    @Override public long wall() { return System.currentTimeMillis(); }
    @Override public long elapsed() { return SystemClock.elapsedRealtime(); }
    @Override public boolean sendStop() { return vhal.setInt(Vhal.AC_CHARGE_SWITCH, Vhal.AC_STOP); }
    @Override public boolean sendStart() { return vhal.setInt(Vhal.AC_CHARGE_SWITCH, Vhal.AC_START); }
    @Override public void log(String line) { AppLog.write(PART, line); }
    @Override public void save(ChargeLimiter.Saved s) { settings.save(s); }
    @Override public void clearFullNext() { settings.setFullNext(false); }

    // ------------------------------------------------------------------ alarms

    private void planAlarms() {
        long now = System.currentTimeMillis();
        // Wake-ups are planned only around charging: for as long as a stop may still be owed and charging was seen
        // in the last hour. A car that sits plugged in without charging is not woken (the car starts the head unit
        // itself when a scheduled charge begins, and the app starts with it).
        boolean around = limiter.watching() && lastChargingAt != 0 && now - lastChargingAt < CHARGING_SEEN_MS;
        if (!around) {
            if (etaAt != 0) cancel(KIND_ETA);
            if (recheckAt != 0) cancel(KIND_RECHECK);
            etaText = "";
            return;
        }
        if (recheckAt == 0 || recheckAt < now - 60_000) set(KIND_RECHECK, now + RECHECK_MS);
        if (status.charging) eta.sample(now, status.powerKw); else eta.reset();
        long left = eta.smoothEta(limiter.etaMs(), status.powerKw);
        float toGo = Float.isNaN(status.soc) ? Float.NaN : settings.config().limitPct - status.soc;
        long want = eta.decide(now, left, toGo, etaAt);
        if (want == 0) cancel(KIND_ETA);
        else if (want > 0) set(KIND_ETA, want);
        if (left < 0) { etaText = ""; return; }
        etaText = "About " + span(left) + " to " + settings.config().limitPct + " % at " + num(eta.smoothKw(), "%.1f kW") + " (the last 5 min)"
                + (etaAt != 0 ? "; wake-up alarm set for " + time(etaAt) : "; the 15-minute check wakes the head unit until the limit is near");
    }

    private void set(String kind, long at) {
        PendingIntent pi = pending(kind, at);
        try {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        } catch (RuntimeException e) {
            log("alarm \"" + kind + "\" could not be set: " + e);
            return;
        }
        if (KIND_ETA.equals(kind)) etaAt = at; else recheckAt = at;
        settings.setAlarmAt(kind, at);
        log("alarm \"" + kind + "\" set for " + time(at));
    }

    private void cancel(String kind) {
        alarms.cancel(pending(kind, 0));
        if (KIND_ETA.equals(kind)) etaAt = 0; else recheckAt = 0;
        settings.setAlarmAt(kind, 0);
        log("alarm \"" + kind + "\" cancelled");
    }

    private PendingIntent pending(String kind, long at) {
        // A foreground broadcast: Android hands those out ahead of its queue of ordinary broadcasts, which can be
        // minutes behind right after the head unit has started.
        Intent i = new Intent(context, AlarmReceiver.class).setAction(ACTION_ALARM + "." + kind)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra(EXTRA_KIND, kind).putExtra(EXTRA_PLANNED, at);
        return PendingIntent.getBroadcast(context, KIND_ETA.equals(kind) ? 1 : 2, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    // ------------------------------------------------------------------ text

    private static String time(long at) { return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(at)); }
    private static String day(long at) { return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(at)); }
    private static String num(float f, String format) { return Float.isNaN(f) ? "?" : String.format(Locale.US, format, f); }

    public static String span(long ms) {
        long min = Math.max(1, Math.round(ms / 60_000.0));
        return min < 60 ? min + " min" : (min / 60) + " h " + (min % 60) + " min";
    }
}
