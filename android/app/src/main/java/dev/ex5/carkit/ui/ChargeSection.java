package dev.ex5.carkit.ui;

import android.app.Activity;
import android.content.Intent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import dev.ex5.carkit.R;
import dev.ex5.carkit.charge.BatteryHealth;
import dev.ex5.carkit.charge.ChargeLimitModule;
import dev.ex5.carkit.charge.ChargeLimiter;
import dev.ex5.carkit.charge.ChargeSettings;
import dev.ex5.carkit.core.CoreService;
import dev.ex5.carkit.door.DoorModule;
import dev.ex5.carkit.door.DoorRules;
import dev.ex5.carkit.door.DoorSettings;
import dev.ex5.carkit.ha.ChargeStatus;
import dev.ex5.carkit.unlock.UnlockModule;
import dev.ex5.carkit.unlock.UnlockSettings;

/**
 * Charging (0.7.0): the battery strip is the page's header; then the charge limit with its settings in a sub-group,
 * "Stop charging now" and the top-bar icon, "Also stop charging when…" (unlock again, a door opens: they work
 * without the limit), and "Battery health": the battery capacity as the car's own figures
 * give it, read-only (up to 0.7.1 an editable "Usable battery capacity" under "More settings"), and its daily record
 * with a small line of the last values. A battery capacity is kWh and is never shown with a % sign; percentages are
 * whole numbers.
 */
public final class ChargeSection extends Section {
    /** "Charge to 100 % every": the choices the slider steps through (0 = never). */
    private static final int[] DAYS = { 0, 7, 14, 21, 30, 45, 60, 90, 120, 180 };

    private final ChargeSettings settings;
    private final UnlockSettings unlockSettings;
    private final DoorSettings doorSettings;
    private Strip strip;
    private Kit.Hero limitHead;
    private Switch swEnabled, swFullNext, swTest, swUnlock, swDoor;
    private Kit.SubGroup limitGroup, doorGroup;
    private Kit.SliderRow limit, days, doorGain;
    private Kit.Row rowDays, rowStopNow, rowTest, rowCapacity, rowRecord;
    private Kit.Row rowNotice;      // 0.7.4: the charging notification (Flyme's top-bar icon)
    private Switch swNotice;
    private Button btStop, btResume, btMore;
    private Kit.Chips doors;
    private TextView doorHint, resumeTag, capValue, recChange, recSince;
    private LinearLayout moreLine, recLine, recList;
    private Spark spark;
    private TextView live;
    private boolean moreOpen;

    public ChargeSection(Activity act, Kit k, Host host) {
        super("charge", R.drawable.ic_charge, act.getString(R.string.nav_charge), act, k, host);
        settings = new ChargeSettings(act);
        unlockSettings = new UnlockSettings(act);
        doorSettings = new DoorSettings(act);
    }

    @Override protected View build() {
        LinearLayout page = page();
        strip = new Strip(k);
        page.addView(strip.view);

        // ---- A: the charge limit, its settings in a sub-group (hidden while it is off)
        LinearLayout a = k.card();
        swEnabled = k.toggle(on -> { settings.setEnabled(on); changed(); });
        limitHead = k.featureHead(R.drawable.ic_charge, act.getString(R.string.charge_title), swEnabled);
        a.addView(limitHead.view);
        limitGroup = k.subGroup();
        // 0.8.3: sliders in place of minus and plus; every row of the group has the same width
        limit = k.slider(act.getString(R.string.charge_stop_at), act.getString(R.string.charge_stop_at_sub), true,
                k.bar().range(ChargeSettings.LIMIT_MIN, ChargeSettings.LIMIT_MAX, 1, null),
                v -> v >= 100 ? act.getString(R.string.charge_never_stops) : Kit.pct(v),
                v -> { settings.setLimitPct(v); changed(); });
        days = k.slider(act.getString(R.string.charge_full_every), "", true, k.bar().steps(DAYS, null),
                v -> v > 0 ? act.getString(R.string.charge_days, v) : act.getString(R.string.charge_never),
                v -> { settings.setFullEveryDays(v); changed(); });
        swFullNext = k.toggle(on -> { settings.setFullNext(on); changed(); });
        rowDays = days.row;
        // Test mode is the inverse of "send the stop" (on by default since 0.7.0), behind "More".
        swTest = k.toggle(on -> { settings.setSendStop(!on); changed(); });
        rowTest = k.child(act.getString(R.string.charge_send_stop), act.getString(R.string.charge_send_sub), swTest);
        btMore = k.button(act.getString(R.string.more), false, v -> { moreOpen = true; refresh(Snap.take(act, false)); });
        btMore.setBackground(null);
        btMore.setTextColor(k.c(R.color.accent));
        // the same chevron as the expanders (0.7.1: was a "▾" in the text, unlike every other "show more")
        android.graphics.drawable.Drawable chev = act.getDrawable(R.drawable.ic_chevron_down).mutate();
        chev.setTint(k.c(R.color.accent));
        chev.setBounds(0, 0, k.dp(30), k.dp(30));
        btMore.setCompoundDrawablesRelative(null, null, chev, null);
        btMore.setCompoundDrawablePadding(k.dp(8));
        btMore.setMinHeight(k.dp(72));
        btMore.setPadding(k.dp(8), 0, k.dp(8), 0);
        moreLine = k.horizontal();
        moreLine.addView(btMore, new LinearLayout.LayoutParams(Kit.WRAP, k.dp(72)));
        k.children(limitGroup,
                limit.view,
                days.view,
                k.child(act.getString(R.string.charge_full_next), act.getString(R.string.charge_full_next_sub), swFullNext).view,
                rowTest.view);
        limitGroup.body.addView(moreLine);
        a.addView(limitGroup.view);
        page.addView(a, gapTop());

        // ---- B: stop charging now, and the top-bar icon | C: also stop charging when…
        LinearLayout b = k.card(act.getString(R.string.charge_group_hand));
        LinearLayout buttons = k.horizontal();
        btStop = k.button(act.getString(R.string.charge_stop_button), true,
                v -> CoreService.start(act, new Intent(ChargeLimitModule.ACTION_MANUAL_STOP).putExtra(ChargeLimitModule.EXTRA_WHO, "the Charging page's Stop button")));
        buttons.addView(btStop, new LinearLayout.LayoutParams(Kit.WRAP, k.dp(88)));
        btResume = k.button(act.getString(R.string.charge_resume_button), false,
                v -> CoreService.start(act, new Intent(ChargeLimitModule.ACTION_RESUME).putExtra(ChargeLimitModule.EXTRA_WHO, "the Charging page's Resume button")));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Kit.WRAP, k.dp(88));
        rp.setMarginStart(k.dp(20));
        buttons.addView(btResume, rp);
        resumeTag = k.tagPill();
        buttons.addView(resumeTag, k.tagParams());
        rowStopNow = k.stacked(act.getString(R.string.charge_group_hand), "", buttons);
        rowStopNow.title.setVisibility(View.GONE);      // the card's heading says it
        // 0.7.4: the charging notification (on by default; on Flyme a top-bar icon). A launcher that takes pinned
        // shortcuts also gets "Add to home screen" (0.7.0; this car's does not). 0.7.5: the switch for the small
        // "Charging" app is gone (DzB's Charging tile and the top-bar icon cover it).
        swNotice = k.toggle(on -> { settings.setNoticeOn(on); CoreService.start(act, new Intent(ChargeLimitModule.ACTION_SETTINGS)); refresh(Snap.take(act, false)); });
        rowNotice = k.row(act.getString(R.string.charge_notice_title), act.getString(R.string.charge_notice_sub), swNotice);
        if (PinStop.supported(act)) {
            Kit.Row pin = k.row(act.getString(R.string.charge_pin_title), act.getString(R.string.charge_pin_sub),
                    k.button(act.getString(R.string.charge_pin_button), false, v -> PinStop.add(act, k)));
            k.rows(b, rowStopNow.view, rowNotice.view, pin.view);
        } else {
            k.rows(b, rowStopNow.view, rowNotice.view);
        }

        LinearLayout c = k.card(act.getString(R.string.charge_also_heading));
        swUnlock = k.toggle(on -> { unlockSettings.setOn(on); CoreService.start(act, new Intent(UnlockModule.ACTION_SETTINGS)); refresh(Snap.take(act, false)); });
        Kit.Row rowUnlock = k.row(act.getString(R.string.charge_unlock),
                act.getString(R.string.charge_unlock_sub, (int) (unlockSettings.rules().windowMs / 1000)), swUnlock);
        k.tag(rowUnlock, Tried.UNLOCK_AGAIN);
        swDoor = k.toggle(on -> { doorSettings.setOn(on); doorChanged(); });
        Kit.Row rowDoor = k.row(act.getString(R.string.charge_door), act.getString(R.string.charge_door_sub), swDoor);
        k.tag(rowDoor, Tried.DOOR_STOP);
        doorGroup = k.subGroup();
        String[] names = { act.getString(R.string.door_driver), act.getString(R.string.door_passenger), act.getString(R.string.door_rear_left),
                act.getString(R.string.door_rear_right), act.getString(R.string.door_boot) };
        doors = k.chips(names, (i, want) -> {
            int m = doorSettings.config().doors, bit = DoorRules.DOORS[i];
            int next = want ? m | bit : m & ~bit;
            if (next == 0) { Kit.shown(doorHint, true); return; }      // at least one door stays chosen
            Kit.shown(doorHint, false);
            doorSettings.setDoors(next);
            doorChanged();
        });
        LinearLayout which = k.vertical();
        which.setPadding(0, k.dp(16), 0, k.dp(16));
        TextView whichTitle = k.text(act.getString(R.string.charge_door_which), Kit.CHILD_TITLE, R.color.text);
        whichTitle.setPadding(0, 0, 0, k.dp(14));
        which.addView(whichTitle);
        which.addView(doors.view, new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP));
        doorHint = k.text(act.getString(R.string.charge_door_min_one), 24, R.color.bad);
        doorHint.setPadding(0, k.dp(10), 0, 0);
        Kit.shown(doorHint, false);
        which.addView(doorHint);
        doorGain = k.slider(act.getString(R.string.charge_door_gain), act.getString(R.string.charge_door_gain_sub), true,
                k.bar().range(0, Math.round(DoorRules.GAIN_MAX), 1, null),
                v -> v <= 0 ? act.getString(R.string.charge_door_any_time) : Kit.pct(v),
                v -> { doorSettings.setMinGainPct(v); doorChanged(); });
        k.children(doorGroup, which, doorGain.view);
        k.rows(c, rowUnlock.view, rowDoor.view);
        c.addView(doorGroup.view);
        page.addView(columns(b, c), gapTop());

        // ---- D: battery health: the capacity by the car's own figures, read-only, and its record
        LinearLayout d = k.card(act.getString(R.string.charge_health_heading));
        capValue = k.title("", 36);
        capValue.setSingleLine(true);
        rowCapacity = k.row(act.getString(R.string.charge_capacity), "", capValue);
        recLine = k.horizontal();
        recLine.setGravity(android.view.Gravity.CENTER_VERTICAL);
        LinearLayout change = k.vertical();
        recChange = k.title("", 36);
        recChange.setSingleLine(true);
        recSince = k.text("", Kit.SUB, R.color.dim);
        recSince.setPadding(0, k.dp(4), 0, 0);
        change.addView(recChange);
        change.addView(recSince);
        recLine.addView(change, new LinearLayout.LayoutParams(k.dp(330), Kit.WRAP));
        spark = new Spark(act);
        LinearLayout.LayoutParams spp = new LinearLayout.LayoutParams(0, k.dp(132), 1f);
        spp.setMarginEnd(k.dp(48));
        recLine.addView(spark, spp);
        recList = k.vertical();
        recLine.addView(recList, new LinearLayout.LayoutParams(k.dp(470), Kit.WRAP));
        rowRecord = k.stacked(act.getString(R.string.charge_record), act.getString(R.string.charge_record_sub, Kit.pct(Math.round(BatteryHealth.MIN_SOC))), recLine);
        ((LinearLayout.LayoutParams) recLine.getLayoutParams()).width = Kit.MATCH;
        k.rows(d, rowCapacity.view, rowRecord.view);
        page.addView(d, gapTop());

        about(page, act.getString(R.string.charge_note));
        Kit.Expander tech = details(page, act.getString(R.string.charge_tech), act.getString(R.string.charge_send_note),
                act.getString(R.string.charge_capacity_note));
        live = k.paragraph("");
        tech.body.addView(live, 0);
        return page;
    }

    /** "57.1": one decimal, a kWh value (never a percentage). */
    static String kwh(float v) { return String.format(Locale.US, "%.1f", v); }

    /** "−0.2 kWh" / "+0.1 kWh" / "±0.0 kWh": a change of capacity, with a real minus sign. */
    static String change(float v) {
        float r = Math.round(v * 10f) / 10f;
        String sign = r > 0 ? "+" : r < 0 ? "\u2212" : "\u00B1";
        return sign + Kit.unit(kwh(Math.abs(r)), "kWh");
    }

    /** Day and month from the record's "2026-01-18". */
    static String recordDay(String date) {
        try { return day(new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(date).getTime()); } catch (java.text.ParseException | RuntimeException e) { return date; }
    }

    private void doorChanged() {
        CoreService.start(act, new Intent(DoorModule.ACTION_SETTINGS));
        refresh(Snap.take(act, false));
    }

    private void changed() {
        CoreService.start(act, new Intent(ChargeLimitModule.ACTION_SETTINGS));
        refresh(Snap.take(act, false));
    }

    @Override public void refresh(Snap s) {
        if (!built()) return;
        k.check(swNotice, settings.noticeOn());
        ChargeLimiter.Config c = s.charge;
        ChargeLimiter.Status st = s.status;
        strip.refresh(s);

        // A
        k.check(swEnabled, c.enabled);
        k.hero(limitHead, state(s));
        k.setBadgeFill(limitHead.badge, Kit.fillFor(state(s), st.connected && st.charging));
        k.showGroup(limitGroup, c.enabled);
        k.slide(limit, c.limitPct);
        k.slide(days, c.fullEveryDays);
        String last = st.lastFullAt != 0 ? shortDay(st.lastFullAt) : act.getString(R.string.charge_full_not_seen);
        String full;
        if (c.fullEveryDays <= 0 || st.nextFullDueAt == 0) full = act.getString(R.string.charge_full_every_sub_never, last);
        else if (st.nextFullDueAt <= System.currentTimeMillis()) full = act.getString(R.string.charge_full_every_sub_due, last);
        else full = act.getString(R.string.charge_full_every_sub, last, shortDay(st.nextFullDueAt));
        k.sub(rowDays, full, R.color.dim);
        k.check(swFullNext, c.fullNext);
        k.check(swTest, !c.sendStop);
        boolean showTest = moreOpen || !c.sendStop;      // test mode on is never tucked away
        Kit.shown(rowTest.view, showTest);
        Kit.shown(moreLine, !showTest);
        // the divider before the test row follows it
        int at = limitGroup.body.indexOfChild(rowTest.view);
        if (at > 0) Kit.shown(limitGroup.body.getChildAt(at - 1), showTest);

        // B
        boolean charging = st.connected && st.charging;
        String line;
        int tone = R.color.dim;
        if (!st.connected) { line = act.getString(R.string.charge_no_car); tone = R.color.warn; }
        else if (st.manualStopAt != 0 && ChargeStatus.HA.equals(st.manualStopBy)) line = act.getString(R.string.charge_paused_ha, clock(st.manualStopAt));
        else if (st.manualStopAt != 0) line = act.getString(R.string.charge_stopped_by, st.manualStopBy.isEmpty() ? "by hand" : st.manualStopBy, clock(st.manualStopAt));
        else if (charging) line = act.getString(R.string.charge_charging_at, Float.isNaN(st.powerKw) || st.powerKw <= 0 ? "–" : Kit.unit(String.format(Locale.US, "%.1f", st.powerKw), "kW"));
        else if (st.plugged) line = act.getString(R.string.charge_not_charging);
        else line = act.getString(R.string.charge_not_plugged);
        k.sub(rowStopNow, line, tone);
        Kit.usable(btStop, charging);
        Kit.shown(btResume, st.canResume);
        Kit.shown(resumeTag, st.canResume && !Tried.RESUME_CHARGING && Tried.shown(act));

        // C
        k.check(swUnlock, unlockSettings.on());
        DoorRules.Config dc = doorSettings.config();
        k.check(swDoor, dc.on);
        k.showGroup(doorGroup, dc.on);
        for (int i = 0; i < 5; i++) k.chip(doors, i, (dc.doors & DoorRules.DOORS[i]) != 0);
        k.slide(doorGain, Math.round(dc.minGainPct));

        // D
        refreshHealth(s);

        Kit.put(live, st.connected
                ? "Now: plug " + (st.plug == ChargeLimiter.UNKNOWN ? "?" : ChargeLimiter.plugText(st.plug))
                    + " · charge state " + (st.chargeState == ChargeLimiter.UNKNOWN ? "? (judged from the power)" : st.chargeState + " (" + ChargeLimiter.chargeStateText(st.chargeState) + ")")
                    + " · " + num(st.powerKw, "%.1f kW") + " · "
                    + num(st.currentA, "%.0f A") + " · " + num(st.voltage, "%.0f V") + " · AC switch "
                    + (st.acSwitch == ChargeLimiter.UNKNOWN ? "?" : st.acSwitch == 0 ? "off" : st.acSwitch == 1 ? "on" : String.valueOf(st.acSwitch))
                    + " · state " + st.state + (s.eta.isEmpty() ? "" : "\n" + s.eta)
                    + (fig(s) == null ? "" : String.format(Locale.US, "\nBattery capacity used: %.2f kWh (%s)", fig(s).kwh, fig(s).from))
                : "Nothing can be read from the car, and nothing is sent to it");
    }

    private static BatteryHealth.Figure fig(Snap s) { return s.service != null && s.service.charge() != null ? s.service.charge().capacity() : null; }

    private void refreshHealth(Snap s) {
        BatteryHealth.Figure f = fig(s);
        if (f == null) f = new BatteryHealth.Figure();
        Kit.put(capValue, Kit.unit(kwh(f.kwh), act.getString(R.string.kwh)));
        k.tint(capValue, BatteryHealth.FROM_FALLBACK.equals(f.from) ? R.color.dim : R.color.text);
        String sub;
        if (BatteryHealth.FROM_RECORD.equals(f.from)) sub = act.getString(R.string.charge_capacity_sub_record, recordDay(f.entry.date), Kit.pct(f.entry.soc));
        else if (BatteryHealth.FROM_LIVE.equals(f.from)) sub = act.getString(R.string.charge_capacity_sub_live, Kit.pct(f.liveSoc));
        else sub = act.getString(R.string.charge_capacity_sub_none);
        k.sub(rowCapacity, sub, R.color.dim);

        List<BatteryHealth.Entry> all = s.service != null && s.service.charge() != null ? s.service.charge().healthEntries() : java.util.Collections.emptyList();
        BatteryHealth.Summary sum = BatteryHealth.summarize(all, 4);
        Kit.shown(recLine, sum.count > 0);
        if (sum.count == 0) {
            k.sub(rowRecord, act.getString(R.string.charge_record_none, Kit.pct(Math.round(BatteryHealth.MIN_SOC))), R.color.dim);
            return;
        }
        k.sub(rowRecord, act.getString(R.string.charge_record_sub, Kit.pct(Math.round(BatteryHealth.MIN_SOC))), R.color.dim);
        if (sum.count == 1) {
            Kit.put(recChange, Kit.unit(kwh(sum.first.capacityKwh), act.getString(R.string.kwh)));
            Kit.put(recSince, act.getString(R.string.charge_record_first, recordDay(sum.first.date)));
        } else {
            Kit.put(recChange, change(sum.changeKwh));
            Kit.put(recSince, act.getResources().getQuantityString(R.plurals.charge_record_since, sum.count, recordDay(sum.first.date), sum.count));
        }
        int from = Math.max(0, all.size() - 365);          // a year of points at most: older ones are in the file
        float[] v = new float[all.size() - from];
        for (int i = from; i < all.size(); i++) v[i - from] = all.get(i).capacityKwh;
        spark.set(v);
        // the last values, newest first: " 57.1 kWh   at 98 %"
        while (recList.getChildCount() < sum.recent.size()) {
            LinearLayout line = k.horizontal();
            line.setPadding(0, k.dp(3), 0, k.dp(3));
            line.addView(k.text("", Kit.SUB, R.color.dim), new LinearLayout.LayoutParams(k.dp(130), Kit.WRAP));
            line.addView(k.text("", Kit.SUB, R.color.text), new LinearLayout.LayoutParams(k.dp(170), Kit.WRAP));
            line.addView(k.text("", Kit.SUB, R.color.dim), new LinearLayout.LayoutParams(Kit.WRAP, Kit.WRAP));
            recList.addView(line);
        }
        for (int i = 0; i < recList.getChildCount(); i++) {
            LinearLayout line = (LinearLayout) recList.getChildAt(i);
            boolean has = i < sum.recent.size();
            Kit.shown(line, has);
            if (!has) continue;
            BatteryHealth.Entry e = sum.recent.get(i);
            Kit.put((TextView) line.getChildAt(0), recordDay(e.date));
            Kit.put((TextView) line.getChildAt(1), Kit.unit(kwh(e.capacityKwh), act.getString(R.string.kwh)));
            Kit.put((TextView) line.getChildAt(2), act.getString(R.string.charge_record_at, Kit.pct(e.soc)));
        }
    }

    /** The charge limit in one line (its card head and the Overview tile). */
    public static State state(Snap s) {
        ChargeLimiter.Config c = s.charge;
        ChargeLimiter.Status st = s.status;
        String at = Kit.pct(c.limitPct);
        switch (st.state) {
            case "off": return State.of(false, "Off: charges to 100" + Kit.NB + "%", Kit.NEUTRAL);
            case "no-vhal": return State.of(c.enabled, "Waiting for the car…", Kit.WARN);
            case "unplugged": return State.of(true, c.limitPct >= 100 ? "Not plugged in · charges to 100" + Kit.NB + "%" : "Not plugged in · stops at " + at, Kit.NEUTRAL);
            case "no-limit": return State.of(true, "On · 100" + Kit.NB + "%: never stops", Kit.NEUTRAL);
            case "charging-to-limit": return State.of(true, c.sendStop ? "Charging · stops at " + at : "Test mode · charging, would stop at " + at, c.sendStop ? Kit.GOOD : Kit.WARN);
            case "plugged-idle": return State.of(true, "Plugged in · not charging", Kit.NEUTRAL);
            case "holding": return State.of(true, c.sendStop ? "At " + at + ": stopping now" : "Test mode: would stop at " + at, c.sendStop ? Kit.GOOD : Kit.WARN);
            case "would-stop": return State.of(true, "Test mode: would stop now", Kit.WARN);
            case "stopped": return State.of(true, "Stopped at " + Kit.pct(st.stopSoc) + " · " + clock(st.stopAt), Kit.GOOD);
            case "to-full":
                if (ChargeLimiter.EXEMPT_ONCE.equals(st.exempt)) return State.of(true, "This charge goes to 100" + Kit.NB + "% (asked once)", Kit.GOOD);
                if (ChargeLimiter.EXEMPT_DUE.equals(st.exempt)) return State.of(true, "This charge goes to 100" + Kit.NB + "% (monthly)", Kit.GOOD);
                return State.of(true, "This charge went to 100" + Kit.NB + "%", Kit.GOOD);
            case "at-limit-not-charging": return State.of(true, "At the limit · not charging", Kit.GOOD);
            case "stop-cap": return State.of(true, "The car keeps restarting the charge: left alone until unplugged", Kit.WARN);
            case "manual-stop":
                if (ChargeStatus.HA.equals(st.manualStopBy)) return State.of(true, "Paused by Home Assistant at " + Kit.pct(st.manualStopSoc), Kit.GOOD);
                return State.of(true, "Stopped by you at " + Kit.pct(st.manualStopSoc) + " · stays stopped until unplugged", Kit.GOOD);
            case "dc": return State.of(true, "Fast charging: not stopped", Kit.NEUTRAL);
            default: return State.of(c.enabled, st.state, Kit.NEUTRAL);
        }
    }

    static String num(float f, String format) { return Float.isNaN(f) ? "?" : String.format(Locale.US, format, f); }
    static String day(long at) { return new SimpleDateFormat("d MMM", Locale.US).format(new Date(at)); }
    static String shortDay(long at) { return day(at); }
    static String time(long at) { return new SimpleDateFormat("d MMM, HH:mm", Locale.US).format(new Date(at)); }
    static String clock(long at) { return new SimpleDateFormat("HH:mm", Locale.US).format(new Date(at)); }
}
