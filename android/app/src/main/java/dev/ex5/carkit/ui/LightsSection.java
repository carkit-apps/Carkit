package dev.ex5.carkit.ui;

import android.app.Activity;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import dev.ex5.carkit.R;
import dev.ex5.carkit.ambient.AmbientModule;
import dev.ex5.carkit.ambient.AmbientRules;
import dev.ex5.carkit.ambient.AmbientSettings;
import dev.ex5.carkit.ambient.SunCalc;
import dev.ex5.carkit.night.NightModule;
import dev.ex5.carkit.night.NightRules;
import dev.ex5.carkit.profiles.CpState;
import dev.ex5.carkit.profiles.Profiles;
import dev.ex5.carkit.night.NightSettings;

/**
 * Lights (0.7.0): two cards side by side, the ambient light (turned on automatically from sunset to sunrise, or
 * with the headlights) and Night mode (the screen's dark look by the sun), then the location both use for sunrise and
 * sunset, shown only while one of them needs it.
 */
public final class LightsSection extends Section {
    private static final int STEP = 5;

    private final AmbientSettings ambient;
    private final NightSettings night;
    private Kit.Hero hero, ambientHead, nightHead;
    private TextView sunset, sunrise;
    private Switch swWindow, swHeadlamps, swNight;
    private Kit.SliderRow before, after, dayOff, nightOff;
    private Kit.SubGroup windowGroup, nightGroup;
    private Kit.Row rowWindow, rowCar, rowPlace;
    private Kit.Note cpNote;
    private CustomProfiles.Driver cpDriver;
    private CustomProfiles.Box cpAmbient, cpNight;
    private Kit.Row rowHeadlamps;
    private Kit.Problem nightProblem, ambientProblem;
    private LinearLayout placeCard;
    private Button btGps;
    private TextView details;

    public LightsSection(Activity act, Kit k, Host host) {
        super("lights", R.drawable.ic_bulb, act.getString(R.string.nav_lights), act, k, host);
        ambient = new AmbientSettings(act);
        night = new NightSettings(act);
    }

    @Override protected View build() {
        LinearLayout page = page();
        // 0.8.3: the page's status card, with today's sunset and sunrise (what both cards go by)
        hero = k.hero(R.drawable.ic_bulb, act.getString(R.string.nav_lights), null);
        sunset = k.figure(hero, act.getString(R.string.lights_sunset));
        sunrise = k.figure(hero, act.getString(R.string.lights_sunrise));
        page.addView(hero.view);
        cpDriver = new CustomProfiles.Driver(act, k);
        page.addView(cpDriver.view, gapTop());

        // ---- A: ambient light (no master: two triggers under "Turn on automatically")
        LinearLayout left = k.card();
        ambientHead = k.head(R.drawable.ic_bulb, act.getString(R.string.ambient_title));
        left.addView(ambientHead.view);
        cpAmbient = new CustomProfiles.Box(act, k, "", () -> refresh(Snap.take(act, false)));
        left.addView(cpAmbient.view);
        ambientProblem = track(k.problem());
        left.addView(ambientProblem.view);
        TextView heading = k.text(act.getString(R.string.ambient_auto_heading), Kit.SUB, R.color.dim);
        heading.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        heading.setPadding(0, k.dp(16), 0, k.dp(4));
        left.addView(heading);
        swWindow = k.toggle(on -> { ambient.setWindow(on); ambientChanged(); });
        swHeadlamps = k.toggle(on -> { ambient.setHeadlamps(on); ambientChanged(); });
        // "Turn on": earlier (left) or later (right) than sunset; "Turn off": the same around sunrise. 0.8.3: two-sided
        // sliders in 5 min steps, the fill from "At sunset" (the middle) to the time chosen.
        before = k.slider(act.getString(R.string.ambient_before), null, true, offsets(),
                v -> around(-v, "sunset"), v -> { ambient.setBeforeMin(-v); ambientChanged(); });
        after = k.slider(act.getString(R.string.ambient_after), null, true, offsets(),
                v -> around(-v, "sunrise"), v -> { ambient.setAfterMin(v); ambientChanged(); });
        rowWindow = k.row(act.getString(R.string.ambient_window_title), "", swWindow);
        windowGroup = k.subGroup();
        k.children(windowGroup, before.view, after.view);
        left.addView(rowWindow.view);
        left.addView(windowGroup.view);
        left.addView(k.divider());
        rowHeadlamps = k.row(act.getString(R.string.ambient_headlamps_title), act.getString(R.string.ambient_headlamps_sub), swHeadlamps);
        left.addView(rowHeadlamps.view);

        // ---- B: night mode, its switch in the head, its settings in a sub-group
        LinearLayout right = k.card();
        swNight = k.toggle(on -> { night.setOn(on); nightChanged(); });
        nightHead = k.featureHead(R.drawable.ic_moon, act.getString(R.string.night_short), swNight);
        swNight.setContentDescription(act.getString(R.string.night_title));
        right.addView(nightHead.view);
        TextView look = k.text(act.getString(R.string.night_title) + " · " + act.getString(R.string.night_look).toLowerCase(Locale.US), Kit.SUB, R.color.dim);
        look.setPadding(0, 0, 0, k.dp(8));
        right.addView(look);
        cpNight = new CustomProfiles.Box(act, k, "", () -> refresh(Snap.take(act, false)));
        right.addView(cpNight.view);
        nightProblem = track(k.problem());
        right.addView(nightProblem.view);
        dayOff = k.slider(act.getString(R.string.night_day), null, true, offsets(),
                v -> around(-v, "sunrise"), v -> { night.setDayOffsetMin(v); nightChanged(); });
        nightOff = k.slider(act.getString(R.string.night_night), null, true, offsets(),
                v -> around(-v, "sunset"), v -> { night.setNightOffsetMin(v); nightChanged(); });
        rowCar = k.child(act.getString(R.string.night_car), "", null);
        nightGroup = k.subGroup();
        cpNote = k.note(act.getString(R.string.night_cp));
        k.children(nightGroup,
                dayOff.view,
                nightOff.view,
                rowCar.view,
                cpNote.view);
        right.addView(nightGroup.view);
        page.addView(columns(left, right), gapTop());

        // ---- C: the location both use (only while one of them needs it)
        placeCard = k.card(act.getString(R.string.ambient_place_card));
        LinearLayout buttons = k.horizontal();
        buttons.addView(k.button(act.getString(R.string.ambient_place_button), false, v -> typePlace()));
        btGps = k.button(act.getString(R.string.ambient_place_gps_button), false, v -> { ambient.setManualPlace(""); ambientChanged(); });
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(Kit.WRAP, k.dp(88));
        gp.setMarginStart(k.dp(16));
        buttons.addView(btGps, gp);
        rowPlace = k.row(act.getString(R.string.ambient_place), "", buttons);
        placeCard.addView(rowPlace.view);
        page.addView(placeCard, gapTop());

        about(page, act.getString(R.string.ambient_note));
        Kit.Expander tech = details(page, act.getString(R.string.ambient_tech), act.getString(R.string.night_note));
        details = k.paragraph("");
        tech.body.addView(details, 0);
        return page;
    }

    /** Minutes from the event, earlier (left, negative) to later (right), in 5 min steps; the fill starts at 0. */
    private Slider offsets() { return k.bar().range(-AmbientSettings.OFFSET_MAX, AmbientSettings.OFFSET_MAX, STEP, 0); }

    private void typePlace() {
        k.inputDialog(act.getString(R.string.ambient_place_card), act.getString(R.string.ambient_place_hint), ambient.manualPlaceText(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, act.getString(R.string.save), text -> {
                    if (text.trim().isEmpty() || !ambient.setManualPlace(text)) return act.getString(R.string.ambient_place_error);
                    ambientChanged();
                    return null;
                });
    }

    private void ambientChanged() {
        tell(AmbientModule.ACTION_SETTINGS);
        refresh(Snap.take(act, false));
    }

    private void nightChanged() {
        tell(NightModule.ACTION_SETTINGS);
        refresh(Snap.take(act, false));
    }

    /** "15 min before sunset" / "At sunset" / "15 min after sunset". before: minutes before the event. */
    static String around(int before, String event) {
        if (before == 0) return "At " + event;
        return Kit.unit(String.valueOf(Math.abs(before)), "min") + (before > 0 ? " before " : " after ") + event;
    }

    @Override public void refresh(Snap s) {
        if (!built()) return;
        cpDriver.refresh();
        AmbientRules.Config ac = ambient.config();
        java.util.List<String> aThere = Profiles.doneThere(CpState.AMBIENT), nThere = Profiles.doneThere(CpState.NIGHT);
        cpAmbient.refresh(aThere, ac.window || ac.headlamps);
        Kit.usable(rowWindow.view, ac.window || aThere.isEmpty());
        Kit.usable(rowHeadlamps.view, ac.headlamps || aThere.isEmpty());
        k.check(swWindow, ac.window);
        k.check(swHeadlamps, ac.headlamps);
        k.showGroup(windowGroup, ac.window);
        k.slide(before, -ac.beforeMin);
        k.slide(after, ac.afterMin);
        k.hero(ambientHead, ambientState(s));
        NightRules.Config nc = night.config();
        k.check(swNight, nc.on);
        cpNight.refresh(nThere, nc.on);
        Kit.usable(swNight, nc.on || nThere.isEmpty());
        nightHead.view.setClickable(nc.on || nThere.isEmpty());
        k.showGroup(nightGroup, nc.on);
        k.slide(dayOff, nc.dayOffsetMin);
        k.slide(nightOff, nc.nightOffsetMin);
        k.hero(nightHead, nightState(s));
        k.hero(hero, tileState(s));
        Kit.shown(placeCard, ac.window || nc.on);

        AmbientModule a = s.service != null ? s.service.ambient() : null;
        NightModule n = s.service != null ? s.service.night() : null;
        if (a == null || n == null) { Kit.put(details, ""); return; }
        AmbientRules.Status m = a.status();
        SunCalc.Day d = a.today();
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.US);
        boolean sun = d != null && d.kind == SunCalc.NORMAL;
        Kit.put(sunset, sun ? hm.format(new Date(d.set)) : "–");
        Kit.put(sunrise, sun ? hm.format(new Date(d.rise)) : "–");
        k.sub(rowWindow, d == null || d.kind != SunCalc.NORMAL ? a.sunText() : act.getString(R.string.ambient_today, hm.format(new Date(d.set)), hm.format(new Date(d.rise))), R.color.dim);

        String manual = ambient.manualPlaceText();
        boolean typed = a.placeText().contains("typed");
        if (a.place() == null) k.sub(rowPlace, act.getString(R.string.ambient_place_none), R.color.warn);
        else if (typed) k.sub(rowPlace, act.getString(R.string.ambient_place_typed, manual), R.color.dim);
        else k.sub(rowPlace, act.getString(R.string.ambient_place_gps), R.color.dim);
        Kit.shown(btGps, !manual.isEmpty());
        k.problem(ambientProblem, "", Kit.WARN, "");

        NightRules.Status ns = n.status();
        k.sub(rowCar, "Day from " + NightRules.hhmm(ns.carDay) + " · night from " + NightRules.hhmm(ns.carNight), R.color.dim);
        Kit.shown(cpNote.view, nc.on && !n.otherApp().isEmpty() && Profiles.cp() == null);
        k.problem(nightProblem, nc.on && ns.stopped ? "Stopped: another app changed these times. Turn it off and on to take over again." : "", Kit.WARN, "");
        int nm = a.nightMode();
        Kit.put(details, "Now: ambient light " + AmbientRules.onOff(m.lamp) + ", headlights " + AmbientRules.headlightText(m.headlights)
                + ", the car's display " + (nm == AmbientRules.UNKNOWN ? "?" : nm != 0 ? "in night mode" : "in day mode")
                + "; switched by Carkit since the app started: " + m.writes + (m.lastWriteAt != 0 ? " (last " + AmbientRules.onOff(m.lastWriteValue) + " at " + ChargeSection.clock(m.lastWriteAt) + ")" : "")
                + (m.onByHeadlamps ? "; on because of the headlights" : "") + ".\nPlace: " + a.placeText() + ".\nNight mode times from: " + ns.wanted.source
                + (ns.lastDay != NightRules.UNKNOWN ? "; Carkit wrote last: " + NightRules.hhmm(ns.lastDay) + ", " + NightRules.hhmm(ns.lastNight) : "")
                + (ns.stopped ? ".\n" + ns.stopWhy : "."));
    }

    /** The ambient light in one line. */
    public static State ambientState(Snap s) {
        AmbientRules.Config c = new AmbientSettings(s.ctx).config();
        boolean on = c.window || c.headlamps;
        AmbientModule a = s.service != null ? s.service.ambient() : null;
        if (Profiles.blocked(CpState.AMBIENT)) return State.of(on, s.ctx.getString(on ? R.string.cp_state_waits : R.string.cp_state_there), Kit.NEUTRAL);
        if (!on) return State.of(false, "Off", Kit.NEUTRAL);
        if (a == null) return State.of(true, s.ctx.getString(R.string.starting), Kit.NEUTRAL);
        AmbientRules.Status m = a.status();
        AmbientRules.Phase p = m.phase;
        if (m.stopped) return State.of(true, "Stopped: the car kept changing it back. Turn it off and on to try again", Kit.WARN);
        if (c.window && !p.known) return State.of(true, "No position known: type a place below", Kit.WARN);
        if (!m.connected) return State.of(true, "Waiting for the car…", Kit.WARN);
        String next = c.window && p.nextAt != 0 ? ChargeSection.clock(p.nextAt) : "";
        if (m.manual) return State.of(true, "Changed by hand · left alone" + (next.isEmpty() ? "" : " until " + next), Kit.NEUTRAL);
        boolean lit = m.lamp != AmbientRules.UNKNOWN && m.lamp != 0;
        String lamp = lit ? "On" : "Off";
        if (!next.isEmpty()) lamp += (p.day ? " · on at " : " · off at ") + next;
        else if (!c.window) lamp += " · follows the headlights";
        return State.of(true, lamp, lit ? Kit.GOOD : Kit.NEUTRAL);
    }

    /** Night mode by the sun in one line. */
    public static State nightState(Snap s) {
        NightRules.Config c = new NightSettings(s.ctx).config();
        NightModule n = s.service != null ? s.service.night() : null;
        if (Profiles.blocked(CpState.NIGHT)) return State.of(c.on, s.ctx.getString(c.on ? R.string.cp_state_waits : R.string.cp_state_there), Kit.NEUTRAL);
        if (!c.on) return State.of(false, "Off: the car's own times", Kit.NEUTRAL);
        if (n == null) return State.of(true, s.ctx.getString(R.string.starting), Kit.NEUTRAL);
        NightRules.Status st = n.status();
        if (st.stopped) return State.of(true, "Stopped: another app changed these times", Kit.WARN);
        if (!st.wanted.known) return State.of(true, "No position known: type a place below", Kit.WARN);
        if (st.carDay == st.wanted.day && st.carNight == st.wanted.night)
            return State.of(true, "Day from " + NightRules.hhmm(st.carDay) + " · night from " + NightRules.hhmm(st.carNight), Kit.GOOD);
        return State.of(true, "Setting day " + NightRules.hhmm(st.wanted.day) + " · night " + NightRules.hhmm(st.wanted.night) + "…", Kit.NEUTRAL);
    }

    /** The Overview tile's two lines: "Ambient: on at 18:00" and "Night mode: from 16:32". */
    public static State tileState(Snap s) {
        State a = ambientState(s), n = nightState(s);
        AmbientModule am = s.service != null ? s.service.ambient() : null;
        String line1 = "Ambient: " + (Profiles.blocked(CpState.AMBIENT) ? lower(a.text) : !a.on ? "off" : lower(a.text));
        String line2;
        NightModule nm = s.service != null ? s.service.night() : null;
        if (Profiles.blocked(CpState.NIGHT)) line2 = "Night mode: " + lower(n.text);
        else if (!n.on) line2 = "Night mode: car's own";
        else if (nm != null && nm.status().wanted.known) line2 = "Night mode: from " + NightRules.hhmm(nm.status().wanted.night);
        else line2 = "Night mode: " + lower(n.text);
        int tone = a.tone == Kit.WARN || n.tone == Kit.WARN ? Kit.WARN : Kit.NEUTRAL;
        return State.of(a.on || n.on, line1 + "\n" + line2, tone);
    }

    private static String lower(String t) { return t.isEmpty() || t.startsWith("Custom Profiles") ? t : Character.toLowerCase(t.charAt(0)) + t.substring(1); }
}
