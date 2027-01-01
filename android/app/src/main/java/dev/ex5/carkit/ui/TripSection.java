package dev.ex5.carkit.ui;

import android.app.Activity;
import android.content.Intent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.Locale;

import dev.ex5.carkit.R;
import dev.ex5.carkit.core.CoreService;
import dev.ex5.carkit.trip.TripModule;
import dev.ex5.carkit.trip.TripRules;
import dev.ex5.carkit.trip.TripSettings;

/**
 * 0.6.7, Trip meter (0.7.0: was "Current Trip"; 0.7.1 with 0.6.9's logic): "New trip each time you drive" with its
 * "Now" as a child, and "New trip now" in a card of its own: the car's Current Trip and Carkit's "This drive" start again at 0,
 * whenever the car is on (0.11.5: by the trip computer's own request, vhal/TripSignal). The Tripmeter is never written.
 * The logic is trip/TripModule's.
 */
public final class TripSection extends Section {
    private final TripSettings settings;
    private Kit.Hero head;
    private Switch swOn;
    private Kit.SubGroup group;
    private Kit.Row rowOn, rowNow, rowStatus;
    private Button btReset;
    /** 0.7.2: one tap at a time (15 taps in 3 s, as the page showed nothing for a moment). */
    private long nowTapAt;
    private TextView details;

    public TripSection(Activity act, Kit k, Host host) {
        super("trip", R.drawable.ic_trip, act.getString(R.string.nav_trip), act, k, host);
        settings = new TripSettings(act);
    }

    @Override protected View build() {
        LinearLayout page = page();
        head = k.hero(R.drawable.ic_trip, act.getString(R.string.tile_trip), null);
        page.addView(head.view);

        LinearLayout a = k.card();
        swOn = k.toggle(on -> {
            settings.setOn(on);
            tell(TripModule.ACTION_SETTINGS);
            refresh(Snap.take(act, true));
        });
        rowOn = k.row(act.getString(R.string.trip_title), "", swOn);
        group = k.subGroup();
        rowStatus = k.child(act.getString(R.string.trip_status), "", null);
        k.children(group, rowStatus.view);
        a.addView(rowOn.view);
        a.addView(group.view);
        page.addView(a, gapTop());

        LinearLayout b = k.card(act.getString(R.string.trip_now_group));
        btReset = k.button(act.getString(R.string.trip_now), false, v -> {
            long t = System.currentTimeMillis();
            if (t - nowTapAt < TripRules.NOW_MIN_GAP_MS && t >= nowTapAt) return;
            nowTapAt = t;
            Kit.usable(btReset, false);          // at once: the tap is seen
            k.sub(rowNow, act.getString(R.string.trip_now_working), R.color.dim);
            CoreService.start(act, new Intent(TripModule.ACTION_NOW).putExtra(TripModule.EXTRA_WHO, "the page's New trip now"));
            btReset.postDelayed(() -> { if (built()) refresh(Snap.take(act, true)); }, TripRules.NOW_MIN_GAP_MS);
        });
        rowNow = k.row(act.getString(R.string.trip_now_title), act.getString(R.string.trip_now_sub), btReset);
        b.addView(rowNow.view);
        page.addView(b, gapTop());

        about(page, act.getString(R.string.trip_about));
        Kit.Expander tech = details(page, act.getString(R.string.trip_note));
        details = k.paragraph("");
        tech.body.addView(details, 0);
        return page;
    }

    @Override public void refresh(Snap s) {
        if (!built()) return;
        boolean on = settings.on();
        k.check(swOn, on);
        k.hero(head, state(s));
        k.showGroup(group, on);
        JSONObject t = s.obj("trip");
        k.sub(rowOn, act.getString(R.string.trip_sub), R.color.dim);
        k.sub(rowStatus, nowLine(t), R.color.dim);
        String now = Snap.str(t, "lastNow", "");
        boolean carOn = carOn(t);
        long tNow = System.currentTimeMillis();
        boolean tapping = tNow - nowTapAt < TripRules.NOW_MIN_GAP_MS && tNow >= nowTapAt;
        Kit.usable(btReset, carOn && !tapping);
        if (tapping) k.sub(rowNow, act.getString(R.string.trip_now_working), R.color.dim);
        else if (!now.isEmpty() && tNow - Snap.num(t, "lastNowAt", 0) < 60_000) k.sub(rowNow, nowText(now, (long) Snap.num(t, "lastNowAt", 0)), R.color.dim);
        else if (!carOn) k.sub(rowNow, "Only while the car is on. Now: " + Snap.str(t, "usageText", "not known"), R.color.dim);
        else k.sub(rowNow, act.getString(R.string.trip_now_sub), R.color.dim);
        Kit.put(details, t == null ? "" : Snap.pairs(t));
    }

    /** The last "New trip now", said plainly (the log keeps the full line). */
    private String nowText(String r, long at) {
        String hm = new java.text.SimpleDateFormat("HH:mm", Locale.ROOT).format(new java.util.Date(at));
        if (r.startsWith("sent")) return act.getString(R.string.trip_now_sent, hm);
        if (r.startsWith("busy")) return act.getString(R.string.trip_now_busy);
        if (r.startsWith("not sent")) return act.getString(R.string.trip_now_off);
        if (r.startsWith("new Current Trip")) return act.getString(R.string.trip_now_done, hm);
        if (r.startsWith("NOT SENT")) return act.getString(R.string.trip_now_refused, r.substring(r.indexOf(": ") + 2));
        if (r.startsWith("NOT CONFIRMED")) return act.getString(R.string.trip_now_unseen);
        return r;
    }

    /** The car is on: any usage mode but abandoned (0) or switched off (1); a usage mode not known yet counts as on (0.6.9). */
    static boolean carOn(JSONObject t) {
        if (t == null || t.isNull("usage")) return t != null;
        long u = Snap.num(t, "usage", -1);
        return u != TripRules.UM_ABANDONED && u != TripRules.UM_INACTIVE;
    }

    /** "This drive …", then "Current Trip 12.3 km · 18 min · Tripmeter 1,234.5 km", then the last result. */
    static String nowLine(JSONObject t) {
        if (t == null) return "Starting…";
        StringBuilder b = new StringBuilder();
        long since = Snap.num(t, "driveSince", 0);
        if (since != 0) {
            Object dkm = t.opt("driveKm");
            double dk = dkm instanceof Number ? ((Number) dkm).doubleValue() : 0;
            long ds = Snap.num(t, "driveS", 0);
            b.append("This drive (since ").append(ChargeSection.clock(since)).append("): ").append(Kit.unit(String.format(Locale.US, "%,.1f", dk), "km"))
                    .append(" · ").append(Kit.unit(String.valueOf(ds / 60), "min"));
            b.append('\n');
        }
        int start = b.length();
        Object km = t.opt("currentKm");
        if (km instanceof Number) {
            b.append("Current Trip ").append(Kit.unit(String.format(Locale.US, "%,.1f", ((Number) km).doubleValue()), "km"));
            Object sec = t.opt("currentS");
            if (sec instanceof Number) b.append(" · ").append(Kit.unit(String.valueOf(((Number) sec).intValue() / 60), "min"));
        }
        Object tm = t.opt("tripmeterKm");
        if (tm instanceof Number) b.append(b.length() > start ? " · " : "").append("Tripmeter ").append(Kit.unit(String.format(Locale.US, "%,.1f", ((Number) tm).doubleValue()), "km"));
        b.append(b.length() > start ? "\n" : "").append("Car: ").append(Snap.str(t, "usageText", "not known"));
        String last = Snap.str(t, "lastResult", "");
        long at = Snap.num(t, "lastResultAt", 0);
        if (!last.isEmpty()) b.append("\nLast: ").append(at != 0 ? ChargeSection.clock(at) + " " : "").append(last);
        return b.toString();
    }

    /** In one line, for the page's head and the Overview tile. */
    public static State state(Snap s) {
        boolean on = new TripSettings(s.ctx).on();
        JSONObject t = s.obj("trip");
        if (!on) return State.of(false, "Off: the car's own rule (a new trip after about 4 hours parked)", Kit.NEUTRAL);
        if (t == null) return State.of(true, s.ctx.getString(R.string.starting), Kit.NEUTRAL);
        if (Snap.bool(t, "owed", false)) return State.of(true, "On · a new trip starts when you drive off", Kit.GOOD);
        if (Snap.str(t, "lastResult", "").startsWith("NOT ")) return State.of(true, "On · the last new trip did not start", Kit.WARN);
        long last = Snap.num(t, "lastNewTripAt", 0);
        return State.of(true, last != 0 ? "On · last new trip at " + ChargeSection.clock(last) : "On · waiting for the car to be switched off", Kit.GOOD);
    }
}
