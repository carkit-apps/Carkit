package dev.ex5.carkit.ui;

import android.app.Activity;
import android.content.Intent;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;

import dev.ex5.carkit.R;
import dev.ex5.carkit.comfort.ComfortModule;
import dev.ex5.carkit.comfort.ComfortSettings;
import dev.ex5.carkit.comfort.CoolRules;
import dev.ex5.carkit.comfort.Ids;
// [LEAVE] import dev.ex5.carkit.comfort.LeaveRules;
import dev.ex5.carkit.comfort.MassageRules;
import dev.ex5.carkit.core.CoreService;
import dev.ex5.carkit.profiles.CpState;
import dev.ex5.carkit.profiles.Profiles;

/**
 * Comfort (0.9.0): rapid cooling when driving off and seat massage now and then ([LEAVE]: a third function, not in use,
 * see ComfortModule); each off by default, in its own card, its settings nested under its switch. The status card shows the cabin's and
 * the outside temperature.
 */
public final class ComfortSection extends Section {
    /** One seat's rows. */
    private final class Seat {
        final int area;
        final Switch sw;
        final Kit.Row row;
        final Kit.SubGroup group;
        final RadioGroup strength;
        final int[] ids;
        final Kit.Row programme, next;
        final Switch belt, wake;
        final Button now;
        boolean running;

        Seat(int area, String name, int... ids) {
            this.area = area;
            this.ids = ids;
            sw = k.toggle(on -> { settings.setMassageOn(area, on); changed(); });
            row = k.row(name, act.getString(R.string.massage_seat_sub), sw);
            group = k.subGroup();
            strength = k.segments(new String[] { MassageRules.STRENGTHS[1], MassageRules.STRENGTHS[2], MassageRules.STRENGTHS[3] }, ids);
            k.onSegment(strength, id -> { for (int i = 0; i < ids.length; i++) if (ids[i] == id) settings.setMassageStrength(area, i + 1); changed(); });
            strength.setLayoutParams(new LinearLayout.LayoutParams(k.dp(640), k.dp(92)));
            belt = k.toggle(on -> { settings.setMassageBelt(area, on); changed(); });
            wake = k.toggle(on -> { settings.setMassageWake(area, on); changed(); });
            Kit.Row rowBelt = k.child(act.getString(R.string.massage_belt), act.getString(R.string.massage_belt_sub), belt);
            Kit.Row rowWake = k.child(act.getString(R.string.massage_wake), act.getString(R.string.massage_wake_sub), wake);
            Kit.Row rowStrength = k.child(act.getString(R.string.massage_strength), null, strength);
            programme = k.link(act.getString(R.string.massage_programme), "", () -> k.listDialog(name + ": " + act.getString(R.string.massage_programme).toLowerCase(java.util.Locale.US),
                    MassageRules.PROGRAMMES, settings.massage().seat(area).programme, v -> { settings.setMassageProgramme(area, v); changed(); }));
            programme.title.setTextSize(TypedValue.COMPLEX_UNIT_SP, Kit.CHILD_TITLE);
            programme.sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, Kit.CHILD_SUB);
            now = k.button(act.getString(R.string.massage_start_now), false, v -> press());
            next = k.child(act.getString(R.string.massage_next), "", now);
            k.children(group, rowBelt.view, rowWake.view, rowStrength.view, programme.view, next.view);
        }

        private void press() {
            CoreService.start(act, new Intent(running ? ComfortModule.ACTION_MASSAGE_STOP : ComfortModule.ACTION_MASSAGE_START).putExtra(ComfortModule.EXTRA_SEAT, area));
            Kit.usable(now, false);         // until the car has answered (the screen is refreshed every second)
        }

        void refresh(MassageRules.Config c, ComfortModule m) {
            MassageRules.SeatConfig sc = c.seat(area);
            k.check(sw, sc.on);
            k.check(belt, sc.belt);
            k.check(wake, sc.wake);
            k.showGroup(group, sc.on);
            // Custom Profiles does it for this driver: Carkit's switch rests, unless it is set up already (then it waits)
            List<String> there = Profiles.doneThere(area == Ids.DRIVER ? CpState.MASSAGE_DRIVER : CpState.MASSAGE_PASSENGER);
            Kit.usable(row.view, sc.on || there.isEmpty());
            String line = !there.isEmpty() ? act.getString(sc.on ? R.string.massage_seat_waits : R.string.massage_seat_there)
                    : !sc.on ? act.getString(R.string.massage_seat_sub)
                    : act.getString(sc.belt && sc.wake ? R.string.massage_seat_both : sc.belt ? R.string.massage_seat_belt : sc.wake ? R.string.massage_seat_wake : R.string.massage_seat_hand);
            k.sub(row, line, R.color.dim);
            k.checkRadio(strength, ids[sc.strength - 1]);
            k.sub(programme, MassageRules.PROGRAMMES[sc.programme], R.color.dim);
            MassageRules.SeatStatus s = m == null ? new MassageRules.SeatStatus() : m.massageStatus(area);
            running = MassageRules.R_RUNNING.equals(s.run) || MassageRules.R_AGAIN.equals(s.run);
            boolean busy = MassageRules.R_STARTING.equals(s.run) || MassageRules.R_STOPPING.equals(s.run);
            Kit.put(next.title, act.getString(running ? R.string.massage_running : R.string.massage_next));
            Kit.put(now, act.getString(running ? R.string.massage_stop_now : R.string.massage_start_now));
            String text;
            if (m == null) text = act.getString(R.string.starting);
            else if (running) text = "Since " + ChargeSection.clock(s.since) + (s.until > 0 ? " · until " + ChargeSection.clock(s.until) + " at the latest" : "");
            else if (busy) text = MassageRules.R_STARTING.equals(s.run) ? "Starting…" : "Stopping…";
            else text = (there.isEmpty() ? upper(sc.belt || sc.wake ? s.next : act.getString(R.string.massage_hand_only)) : act.getString(R.string.massage_waits)) + (s.nowBlocked.isEmpty() ? "" : " · can\u2019t start now: " + s.nowBlocked);
            k.sub(next, text, R.color.dim);
            Kit.usable(now, m != null && (running || (!busy && s.nowBlocked.isEmpty())));
        }
    }

    private final ComfortSettings settings;
    private Kit.Hero hero, coolHead, /* [LEAVE] leaveHead, */ massageHead;
    private TextView cabin, outside, details;
    private Switch swCool, swRecirc, /* [LEAVE] swLeave, */ swStopP;
    private Kit.SubGroup coolGroup, limits;
    private Kit.SliderRow start, stop, max, every, perDay, stopAfter;
    private TextView limitsHeading;
    private Seat driver, passenger;
    private CustomProfiles.Driver cpDriver;
    private CustomProfiles.Box cpBox;
    private View cpList;

    public ComfortSection(Activity act, Kit k, Host host) {
        super("comfort", R.drawable.ic_comfort, act.getString(R.string.nav_comfort), act, k, host);
        settings = new ComfortSettings(act);
    }

    @Override protected View build() {
        LinearLayout page = page();
        hero = k.hero(R.drawable.ic_comfort, act.getString(R.string.nav_comfort), null);
        cabin = k.figure(hero, act.getString(R.string.comfort_cabin));
        outside = k.figure(hero, act.getString(R.string.comfort_outside));
        page.addView(hero.view);
        cpDriver = new CustomProfiles.Driver(act, k);
        page.addView(cpDriver.view, gapTop());

        // ---- A: rapid cooling when driving off
        LinearLayout a = k.card();
        swCool = k.toggle(on -> { settings.setCoolOn(on); changed(); });
        coolHead = k.featureHead(R.drawable.ic_snow, act.getString(R.string.cool_title), swCool);
        k.tag(coolHead, Tried.RAPID_COOLING);
        a.addView(coolHead.view);
        coolGroup = k.subGroup();
        start = k.slider(act.getString(R.string.cool_start), act.getString(R.string.cool_start_sub), true, k.bar().range(CoolRules.START_MIN, CoolRules.START_MAX, 1, null),
                ComfortSection::degrees, v -> { settings.setCoolStart(v); changed(); });
        stop = k.slider(act.getString(R.string.cool_stop), act.getString(R.string.cool_stop_sub), true, k.bar().range(CoolRules.STOP_MIN, CoolRules.STOP_MAX, 1, null),
                ComfortSection::degrees, v -> { settings.setCoolStop(v); changed(); });
        max = k.slider(act.getString(R.string.cool_max), act.getString(R.string.cool_max_sub), true, k.bar().range(CoolRules.MAX_MIN_MIN, CoolRules.MAX_MAX_MIN, 1, null),
                ComfortSection::minutes, v -> { settings.setCoolMax(v); changed(); });
        swRecirc = k.toggle(on -> { settings.setCoolRecirculate(on); changed(); });
        Kit.Row recirc = k.row(act.getString(R.string.cool_recirc), act.getString(R.string.cool_recirc_sub), swRecirc);
        k.tag(recirc, Tried.RECIRCULATE);
        k.children(coolGroup, start.view, stop.view, max.view);
        a.addView(coolGroup.view);
        k.rows(a, recirc.view);      // 0.12.0: also for the car's own Rapid Cooling button, so not under the switch above
        page.addView(a, gapTop());

        // [LEAVE] // ---- B: the climate off when the car has been left (a safety net)
        // [LEAVE] LinearLayout b = k.card();
        // [LEAVE] swLeave = k.toggle(on -> { settings.setLeaveOn(on); changed(); });
        // [LEAVE] leaveHead = k.featureHead(R.drawable.ic_power, act.getString(R.string.leave_title), swLeave);
        // [LEAVE] k.tag(leaveHead, Tried.CLIMATE_OFF);
        // [LEAVE] b.addView(leaveHead.view);
        // [LEAVE] b.addView(k.note(act.getString(R.string.leave_net)).view);
        // [LEAVE] page.addView(b, gapTop());

        // ---- C: seat massage: a switch per seat (no master), then what holds for both
        LinearLayout c = k.card();
        massageHead = k.head(R.drawable.ic_seat, act.getString(R.string.massage_title));
        k.tag(massageHead, Tried.SEAT_MASSAGE);
        c.addView(massageHead.view);
        cpBox = new CustomProfiles.Box(act, k, act.getString(R.string.cp_where_massage), () -> refresh(Snap.take(act, false)));
        c.addView(cpBox.view);
        driver = new Seat(Ids.DRIVER, act.getString(R.string.massage_driver), R.id.rb_md_low, R.id.rb_md_medium, R.id.rb_md_high);
        passenger = new Seat(Ids.PASSENGER, act.getString(R.string.massage_passenger), R.id.rb_mp_low, R.id.rb_mp_medium, R.id.rb_mp_high);
        c.addView(driver.row.view);
        c.addView(driver.group.view);
        c.addView(k.divider());
        c.addView(passenger.row.view);
        c.addView(passenger.group.view);
        limitsHeading = k.text(act.getString(R.string.massage_limits), Kit.SUB, R.color.dim);
        limitsHeading.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        limitsHeading.setPadding(0, k.dp(28), 0, k.dp(4));
        c.addView(limitsHeading);
        limits = k.subGroup();
        every = k.slider(act.getString(R.string.massage_every), act.getString(R.string.massage_every_sub), true, k.bar().range(MassageRules.EVERY_MIN, MassageRules.EVERY_MAX, 1, null),
                v -> v == 1 ? "Every trip" : Kit.unit(String.valueOf(v), "trips"), v -> { settings.setMassageEvery(v); changed(); });
        perDay = k.slider(act.getString(R.string.massage_per_day), act.getString(R.string.massage_per_day_sub), true, k.bar().range(MassageRules.DAY_MIN, MassageRules.DAY_MAX, 1, null),
                v -> v == 1 ? "Once" : v >= MassageRules.NO_DAY_LIMIT ? act.getString(R.string.massage_no_limit) : Kit.unit(String.valueOf(v), "times"), v -> { settings.setMassagePerDay(v); changed(); });
        swStopP = k.toggle(on -> { settings.setMassageStopInP(on); changed(); });
        Kit.Row inP = k.child(act.getString(R.string.massage_stop_p), act.getString(R.string.massage_stop_p_sub), swStopP);
        stopAfter = k.slider(act.getString(R.string.massage_stop_after), act.getString(R.string.massage_stop_after_sub), true, k.bar().steps(MassageRules.STOP_AFTER, null),
                v -> v == 0 ? act.getString(R.string.massage_stop_after_car) : minutes(v), v -> { settings.setMassageStopAfter(v); changed(); });
        k.children(limits, every.view, perDay.view, inP.view, stopAfter.view, cpList = customProfiles());
        c.addView(limits.view);
        page.addView(c, gapTop());

        about(page, act.getString(R.string.comfort_about), /* [LEAVE] act.getString(R.string.leave_when), act.getString(R.string.comfort_about_leave), */ act.getString(R.string.comfort_about_massage));
        Kit.Expander tech = details(page, act.getString(R.string.comfort_tech));
        details = k.paragraph("");
        tech.body.addView(details, 0);
        return page;
    }

    /** Which switches of Custom Profiles to turn off: only while Carkit can't see them (0.10.0). */
    private View customProfiles() {
        LinearLayout box = k.vertical();
        box.setPadding(0, k.dp(18), 0, k.dp(18));
        TextView title = k.text(act.getString(R.string.massage_cp_title), Kit.CHILD_TITLE, R.color.text);
        box.addView(title);
        TextView what = k.text(act.getString(R.string.massage_cp), Kit.CHILD_SUB, R.color.dim);
        what.setPadding(0, k.dp(4), 0, k.dp(8));
        box.addView(what);
        for (int s : new int[] { R.string.massage_cp_belt, R.string.massage_cp_wake, R.string.massage_cp_keep, R.string.massage_cp_park }) {
            TextView t = k.text("•  " + act.getString(s), Kit.CHILD_SUB, R.color.text);
            t.setPadding(k.dp(8), k.dp(6), 0, k.dp(6));
            box.addView(t);
        }
        return box;
    }

    private static String degrees(int v) { return Kit.unit(String.valueOf(v), "°C"); }
    private static String minutes(int v) { return Kit.unit(String.valueOf(v), "min"); }
    private static String temperature(float v) { return Float.isNaN(v) ? "–" : Kit.unit(String.format(java.util.Locale.US, "%.0f", v), "°C"); }
    private static String upper(String t) { return t.isEmpty() ? t : Character.toUpperCase(t.charAt(0)) + t.substring(1); }
    private static String lower(String t) { return t.isEmpty() || t.startsWith("Custom Profiles") ? t : Character.toLowerCase(t.charAt(0)) + t.substring(1); }

    private void changed() {
        tell(ComfortModule.ACTION_SETTINGS);
        refresh(Snap.take(act, false));
    }

    @Override public void refresh(Snap s) {
        if (!built()) return;
        ComfortModule m = module(s);
        k.hero(hero, tileState(s));
        Kit.put(cabin, m == null ? "–" : temperature(m.cabin()));
        Kit.put(outside, m == null ? "–" : temperature(m.outside()));

        CoolRules.Config c = settings.cool();
        k.check(swCool, c.on);
        k.check(swRecirc, c.recirculate);
        k.showGroup(coolGroup, c.on);
        k.slide(start, c.startC);
        k.slide(stop, c.stopC);
        k.slide(max, c.maxMin);
        k.hero(coolHead, coolState(s));

        // [LEAVE] k.check(swLeave, settings.leave().on);
        // [LEAVE] k.hero(leaveHead, leaveState(s));

        cpDriver.refresh();
        MassageRules.Config mc = settings.massage();
        List<String> there = new ArrayList<>(Profiles.doneThere(CpState.MASSAGE_DRIVER));
        for (String t : Profiles.doneThere(CpState.MASSAGE_PASSENGER)) if (!there.contains(t)) there.add(t);
        cpBox.refresh(there, mc.any());
        Kit.shown(cpList, Profiles.installed() && Profiles.cp() == null);
        driver.refresh(mc, m);
        passenger.refresh(mc, m);
        Kit.shown(limitsHeading, mc.any());
        k.showGroup(limits, mc.any());
        k.slide(every, mc.everyTrips);
        k.slide(perDay, mc.perDay);
        k.check(swStopP, mc.stopInP);
        k.slide(stopAfter, mc.stopAfterMin);
        k.hero(massageHead, massageState(s));

        if (m == null) { Kit.put(details, ""); return; }
        CoolRules.Status cs = m.coolStatus();
        // [LEAVE] LeaveRules.Status ls = m.leaveStatus();
        StringBuilder d = new StringBuilder("Now: cabin " + exact(m.cabin()) + ", outside " + exact(m.outside()) + ".");
        last(d, "Rapid cooling", cs.last, cs.lastAt);
        // [LEAVE] last(d, "Climate off when left", ls.last, ls.lastAt);
        last(d, "Massage, driver", m.massageStatus(Ids.DRIVER).last, m.massageStatus(Ids.DRIVER).lastAt);
        last(d, "Massage, passenger", m.massageStatus(Ids.PASSENGER).last, m.massageStatus(Ids.PASSENGER).lastAt);
        Kit.put(details, d.toString());
    }

    private static void last(StringBuilder d, String name, String what, long at) {
        if (at != 0) d.append("\n").append(name).append(", last (").append(ChargeSection.time(at)).append("): ").append(lower(what)).append(".");
    }

    private static String exact(float v) { return Float.isNaN(v) ? "not known" : Kit.unit(String.format(java.util.Locale.US, "%.1f", v), "°C"); }

    private static ComfortModule module(Snap s) { return s.service != null ? s.service.comfort() : null; }

    /** "Rapid cooling when driving off" in one line. */
    public static State coolState(Snap s) {
        CoolRules.Config c = new ComfortSettings(s.ctx).cool();
        ComfortModule m = module(s);
        if (!c.on && (m == null || CoolRules.S_OFF.equals(m.coolStatus().state))) return State.of(false, "Off", Kit.NEUTRAL);
        if (m == null) return State.of(true, s.ctx.getString(R.string.starting), Kit.NEUTRAL);
        if (!m.connected()) return State.of(c.on, "Waiting for the car…", Kit.WARN);
        CoolRules.Status st = m.coolStatus();
        return State.of(c.on, CoolRules.line(st, System.currentTimeMillis(), TimeZone.getDefault()), CoolRules.S_RUNNING.equals(st.state) ? Kit.GOOD : Kit.NEUTRAL);
    }

    // [LEAVE] /** "Switch the climate off when you have left the car" in one line. */
    // [LEAVE] public static State leaveState(Snap s) {
        // [LEAVE] ComfortModule m = module(s);
        // [LEAVE] if (!new ComfortSettings(s.ctx).leave().on) return State.of(false, "Off", Kit.NEUTRAL);
        // [LEAVE] if (m == null) return State.of(true, s.ctx.getString(R.string.starting), Kit.NEUTRAL);
        // [LEAVE] if (!m.connected()) return State.of(true, "Waiting for the car…", Kit.WARN);
        // [LEAVE] LeaveRules.Status st = m.leaveStatus();
        // [LEAVE] return State.of(true, LeaveRules.line(st, System.currentTimeMillis(), TimeZone.getDefault()),
                // [LEAVE] LeaveRules.S_WAITING.equals(st.state) && st.why.startsWith("can't tell") ? Kit.WARN : Kit.NEUTRAL);
    // [LEAVE] }

    /** Both seats in one line. */
    public static State massageState(Snap s) {
        MassageRules.Config c = new ComfortSettings(s.ctx).massage();
        ComfortModule m = module(s);
        boolean run = m != null && (MassageRules.R_RUNNING.equals(m.massageStatus(Ids.DRIVER).run) || MassageRules.R_RUNNING.equals(m.massageStatus(Ids.PASSENGER).run));
        boolean dThere = Profiles.blocked(CpState.MASSAGE_DRIVER), pThere = Profiles.blocked(CpState.MASSAGE_PASSENGER);
        if (!c.any() && !run) return State.of(false, dThere || pThere ? s.ctx.getString(R.string.massage_seat_there) : "Off", Kit.NEUTRAL);
        if (m == null) return State.of(true, s.ctx.getString(R.string.starting), Kit.NEUTRAL);
        if (!m.connected()) return State.of(true, "Waiting for the car…", Kit.WARN);
        if ((dThere || !c.driver.on) && (pThere || !c.passenger.on) && !run) return State.of(true, s.ctx.getString(R.string.massage_waits), Kit.NEUTRAL);
        String d = dThere ? "waits for Custom Profiles" : seatState(m.massageStatus(Ids.DRIVER)), p = pThere ? "waits for Custom Profiles" : seatState(m.massageStatus(Ids.PASSENGER));
        String text = c.driver.on && c.passenger.on ? (d.equals(p) ? "Both seats " + d : "Driver " + d + " · passenger " + p) : c.passenger.on ? "Passenger " + p : "Driver " + d;
        return State.of(c.any(), text, run ? Kit.GOOD : Kit.NEUTRAL);
    }

    private static String seatState(MassageRules.SeatStatus s) { return MassageRules.R_RUNNING.equals(s.run) || MassageRules.R_AGAIN.equals(s.run) ? "on now" : s.next; }

    /** The page's status and the Overview tile's: at most two lines, only what is on. */
    public static State tileState(Snap s) {
        ComfortSettings set = new ComfortSettings(s.ctx);
        CoolRules.Config c = set.cool();
        State cool = coolState(s), /* [LEAVE] leave = leaveState(s), */ massage = massageState(s);
        if (!cool.on && /* [LEAVE] !leave.on && */ !massage.on) return State.of(false, "Off".equals(massage.text) ? "Off" : "Massage: " + lower(massage.text), Kit.NEUTRAL);
        ComfortModule m = module(s);
        if (m == null) return State.of(true, s.ctx.getString(R.string.starting), Kit.NEUTRAL);
        if (!m.connected()) return State.of(true, "Waiting for the car…", Kit.WARN);
        List<String> parts = new ArrayList<>();
        if (cool.on) parts.add(CoolRules.S_RUNNING.equals(m.coolStatus().state) ? "Rapid cooling now" : "Rapid cooling from " + degrees(c.startC));
        if (massage.on) parts.add("Massage: " + lower(massage.text));
        // [LEAVE] if (leave.on) parts.add("Climate off when you leave");
        boolean good = cool.tone == Kit.GOOD || massage.tone == Kit.GOOD;
        // two lines fit in a tile
        return State.of(true, String.join("\n", parts.subList(0, Math.min(2, parts.size()))), good ? Kit.GOOD : Kit.NEUTRAL);
    }
}
