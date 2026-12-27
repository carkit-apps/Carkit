package dev.ex5.carkit.ui;

import android.app.Activity;
import android.content.SharedPreferences;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import dev.ex5.carkit.R;
import dev.ex5.carkit.aa.HomePlace;
import dev.ex5.carkit.adb.AdbKeepModule;
import dev.ex5.carkit.adb.AdbKeeper;
import dev.ex5.carkit.adb.AdbSettings;
import dev.ex5.carkit.awake.AwakeModule;
import dev.ex5.carkit.awake.AwakeRules;
import dev.ex5.carkit.awake.AwakeSettings;
import dev.ex5.carkit.ha.HaSettings;
import dev.ex5.carkit.wifi.WifiModule;
import dev.ex5.carkit.wifi.WifiRules;
import dev.ex5.carkit.wifi.WifiSettings;

/**
 * Home Wi-Fi (0.7.0, the rest of the old "Wi-Fi & Android Auto"): the home network (used by several functions, so a
 * card of its own, first), "Keep Wi-Fi on at home" with its "When" and "Repair a stuck Wi-Fi connection" (0.7.1), and
 * "Use home Wi-Fi when parked at home"; 0.8.0: "Keep the car awake at home" (0.8.5: the car's usage mode 2, asked for) under the Wi-Fi
 * card, with its "When", "Stop below" and "Hold for at most".
 */
public final class HomeWifiSection extends Section {
    private static final int[] PARK = { 0, 5, 10, 15, 20, 30, 45, 60, 90, 120, 180, 300, 600 };
    private static final int[] JOIN = { 10, 15, 20, 30, 45, 60, 90, 120, 180, 300 };
    private static final int[] RADIUS = { 30, 50, 75, 100, 150, 200, 300, 500, 750, 1000, 1500, 2000 };
    private static final int[] FLOOR = { 20, 25, 30, 35, 40, 45, 50, 55, 60, 65, 70, 75, 80, 85, 90 };
    private static final int[] CAP = { 1, 2, 3, 4, 6, 8, 12, 18, 24, 36, 48, 72 };

    private final WifiSettings settings;
    private final SharedPreferences prefs;
    private Kit.Hero hero, keepHead, parkHead;
    private Kit.Problem problem;
    private Kit.Field home;
    private Button btSave;
    private TextView usedBy, whenNote;
    private Switch swKeep, swPark, swRepair;
    private RadioGroup when;
    private Kit.SubGroup keepGroup, parkGroup;
    private Kit.SliderRow park, join, radius;
    private Kit.Row rowPlace;
    private Button btForget, btMap;
    private TextView mapNote;
    private LinearLayout parkCard;
    private TextView details;
    // 0.8.0: keep the car awake at home
    private final AwakeSettings awakeSettings;
    private Kit.Hero awakeHead;
    private Switch swAwake;
    private RadioGroup awakeWhen;
    private TextView awakeWhenNote, awakeWifiHint;
    private Kit.SubGroup awakeGroup;
    private Kit.SliderRow floor, cap;
    private Kit.Row rowCap;

    public HomeWifiSection(Activity act, Kit k, Host host) {
        super("wifi", R.drawable.ic_wifi, act.getString(R.string.nav_wifi), act, k, host);
        settings = new WifiSettings(act);
        prefs = Snap.prefs(act, "wifi");
        awakeSettings = new AwakeSettings(act);
    }

    @Override public View anchor(String name) { return "park".equals(name) ? parkCard : null; }

    @Override protected View build() {
        LinearLayout page = page();
        hero = k.hero(R.drawable.ic_wifi, act.getString(R.string.wifi_title), null);
        page.addView(hero.view);
        problem = track(k.problem());
        page.addView(problem.view, gapTop());

        // ---- A: the home network, first: several functions use it
        LinearLayout a = k.card(act.getString(R.string.wifi_group_home));
        home = k.field(act.getString(R.string.wifi_home_hint), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, 420, null);
        home.edit.setText(settings.config().home);
        home.edit.setOnEditorActionListener((v, id, e) -> { if (id == EditorInfo.IME_ACTION_DONE) { saveHome(); return true; } return false; });
        btSave = k.button(act.getString(R.string.save), true, v -> saveHome());
        home.edit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int x, int y, int z) { }
            @Override public void onTextChanged(CharSequence s, int x, int y, int z) { }
            @Override public void afterTextChanged(Editable s) { Kit.usable(btSave, !s.toString().trim().equals(settings.config().home)); }
        });
        Kit.usable(btSave, false);
        LinearLayout field = k.horizontal();
        field.setGravity(android.view.Gravity.TOP);
        field.addView(home.view);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(Kit.WRAP, k.dp(88));
        sp.setMarginStart(k.dp(16));
        field.addView(btSave, sp);
        Kit.Row rowName = k.row(act.getString(R.string.wifi_home), act.getString(R.string.wifi_home_sub), field);
        usedBy = k.text("", 24, R.color.dim);
        usedBy.setPadding(0, k.dp(4), 0, k.dp(16));
        a.addView(rowName.view);
        a.addView(usedBy);
        page.addView(a, gapTop());

        // ---- B: keep Wi-Fi on at home, and when
        LinearLayout b = k.card();
        swKeep = k.toggle(on -> {
            settings.setOn(on);
            if (!on) settings.setAlways(false);
            wifiChanged();
        });
        keepHead = k.featureHead(R.drawable.ic_wifi, act.getString(R.string.wifi_keep), swKeep);
        b.addView(keepHead.view);
        keepGroup = k.subGroup();
        when = k.segments(new String[] { act.getString(R.string.wifi_when_plugged), act.getString(R.string.wifi_when_always) },
                new int[] { R.id.rb_wifi_plugged, R.id.rb_wifi_always });
        k.onSegment(when, id -> { settings.setOn(true); settings.setAlways(id == R.id.rb_wifi_always); wifiChanged(); });
        LinearLayout choice = k.vertical();
        choice.addView(when, new LinearLayout.LayoutParams(Kit.MATCH, k.dp(92)));
        whenNote = k.text("", Kit.CHILD_SUB, R.color.dim);
        whenNote.setPadding(k.dp(8), k.dp(14), 0, 0);
        choice.addView(whenNote);
        Kit.Row rowWhen = k.stacked(act.getString(R.string.wifi_when), null, choice);
        choice.getLayoutParams().width = Kit.MATCH;      // 0.8.3: the choice as wide as the card, as every row
        rowWhen.title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Kit.CHILD_TITLE);
        // 0.7.1 (wifi-stuck): while Wi-Fi is kept on at home, a connection that is stuck without an address is repaired
        swRepair = k.toggle(on -> { settings.setRepairStuck(on); wifiChanged(); });
        Kit.Row rowRepair = k.child(act.getString(R.string.wifi_repair_stuck), act.getString(R.string.wifi_repair_stuck_sub), swRepair);
        k.children(keepGroup, rowWhen.view, rowRepair.view);
        b.addView(keepGroup.view);
        page.addView(b, gapTop());

        // ---- 0.8.0: keep the car awake at home (0.8.5: by asking for the car's usage mode 2, as its voice assistant does)
        LinearLayout d = k.card();
        swAwake = k.toggle(on -> { awakeSettings.setOn(on); awakeChanged(); });
        awakeHead = k.featureHead(R.drawable.ic_car, act.getString(R.string.awake_title), swAwake);
        k.tag(awakeHead, Tried.KEEP_AWAKE);
        d.addView(awakeHead.view);
        awakeGroup = k.subGroup();
        awakeWhen = k.segments(new String[] { act.getString(R.string.awake_when_plugged), act.getString(R.string.awake_when_always) },
                new int[] { R.id.rb_awake_plugged, R.id.rb_awake_always });
        k.onSegment(awakeWhen, id -> { awakeSettings.setMode(id == R.id.rb_awake_always ? AwakeRules.ALWAYS : AwakeRules.PLUGGED); awakeChanged(); });
        LinearLayout awakeChoice = k.vertical();
        awakeChoice.addView(awakeWhen, new LinearLayout.LayoutParams(Kit.MATCH, k.dp(92)));
        awakeWhenNote = k.text("", Kit.CHILD_SUB, R.color.dim);
        awakeWhenNote.setPadding(k.dp(8), k.dp(14), 0, 0);
        awakeChoice.addView(awakeWhenNote);
        Kit.Row rowAwakeWhen = k.stacked(act.getString(R.string.awake_when), null, awakeChoice);
        awakeChoice.getLayoutParams().width = Kit.MATCH;
        rowAwakeWhen.title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Kit.CHILD_TITLE);
        // 0.8.3: sliders over the same choices
        floor = k.slider(act.getString(R.string.awake_floor), act.getString(R.string.awake_floor_sub), true, k.bar().steps(FLOOR, null),
                Kit::pct, v -> { awakeSettings.setFloor(v); awakeChanged(); });
        cap = k.slider(act.getString(R.string.awake_cap), act.getString(R.string.awake_cap_sub), true, k.bar().steps(CAP, null),
                v -> Kit.unit(String.valueOf(v), "h"), v -> { awakeSettings.setCap(v); awakeChanged(); });
        rowCap = cap.row;
        awakeWifiHint = k.text("", Kit.CHILD_SUB, R.color.warn);
        awakeWifiHint.setPadding(0, k.dp(16), 0, k.dp(16));
        k.children(awakeGroup, rowAwakeWhen.view, floor.view, cap.view);
        awakeGroup.body.addView(awakeWifiHint);          // no line above it: it is often hidden
        d.addView(awakeGroup.view);
        page.addView(d, gapTop());

        // ---- C: use home Wi-Fi when parked at home (Android Auto gives up the car's one Wi-Fi)
        parkCard = k.card();
        swPark = k.toggle(on -> { settings.setAaRule(on); aaChanged(); });
        parkHead = k.featureHead(R.drawable.ic_home, act.getString(R.string.aa_rule), swPark);
        parkCard.addView(parkHead.view);
        Kit.Note what = k.note(act.getString(R.string.aa_rule_sub));
        parkCard.addView(what.view);
        parkGroup = k.subGroup();
        // 0.8.3: sliders over the same choices the minus and plus stepped through
        park = k.slider(act.getString(R.string.aa_park_delay), act.getString(R.string.aa_park_delay_sub), true, k.bar().steps(PARK, null),
                HomeWifiSection::seconds, v -> { settings.setParkDelaySec(v); aaChanged(); });
        join = k.slider(act.getString(R.string.aa_join), act.getString(R.string.aa_join_sub), true, k.bar().steps(JOIN, null),
                HomeWifiSection::seconds, v -> { settings.setJoinTimeoutSec(v); aaChanged(); });
        radius = k.slider(act.getString(R.string.aa_radius), act.getString(R.string.aa_radius_sub), true, k.bar().steps(RADIUS, null),
                v -> Kit.unit(String.valueOf(v), "m"), v -> { settings.setHomeRadiusM(v); aaChanged(); });
        LinearLayout place = k.horizontal();
        place.addView(k.button(act.getString(R.string.aa_set_home), false, v -> HomeHere.open(act, k)));
        btMap = k.button(act.getString(R.string.aa_map), false, v -> {
            float lat = Snap.getFloat(prefs, Contract.HOME_LAT, Float.NaN), lon = Snap.getFloat(prefs, Contract.HOME_LON, Float.NaN);
            if (!Float.isNaN(lat) && !Float.isNaN(lon)) HomeMap.open(act, k, lat, lon, settings.homeAccuracyM(), Snap.getInt(prefs, Contract.HOME_RADIUS, Contract.HOME_RADIUS_DEFAULT));
        });
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(Kit.WRAP, k.dp(88));
        mp.setMarginStart(k.dp(16));
        place.addView(btMap, mp);
        btForget = k.button(act.getString(R.string.aa_forget_home), false, v -> k.confirm(act.getString(R.string.aa_forget_title), false,
                act.getString(R.string.aa_forget_yes), 2, () -> act(Contract.aaClearHome()), act.getString(R.string.aa_forget_body)));
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(Kit.WRAP, k.dp(88));
        fp.setMarginStart(k.dp(16));
        place.addView(btForget, fp);
        rowPlace = k.child(act.getString(R.string.aa_home_place), "", place);
        LinearLayout placeBox = k.vertical();
        placeBox.addView(rowPlace.view);
        mapNote = k.text(act.getString(R.string.aa_map_note), Kit.CHILD_SUB, R.color.dim);
        mapNote.setPadding(0, 0, 0, k.dp(16));
        placeBox.addView(mapNote);
        k.children(parkGroup,
                park.view,
                join.view,
                placeBox,
                radius.view);
        parkCard.addView(parkGroup.view);
        page.addView(parkCard, gapTop());

        about(page, act.getString(R.string.wifi_note), act.getString(R.string.awake_about));
        Kit.Expander tech = details(page, act.getString(R.string.wifi_tech), act.getString(R.string.aa_tech));
        details = k.paragraph("");
        tech.body.addView(details, 0);
        return page;
    }

    private void awakeChanged() {
        tell(AwakeModule.ACTION_SETTINGS);
        refresh(Snap.take(act, true));
    }

    private void act(String action) {
        tell(action);
        refresh(Snap.take(act, true));
    }

    private void wifiChanged() {
        tell(WifiModule.ACTION_SETTINGS);
        refresh(Snap.take(act, true));
    }

    /** A setting of the Android Auto rule: both modules look again. */
    private void aaChanged() {
        tell(WifiModule.ACTION_SETTINGS);
        act(Contract.aaSettings());
    }

    private void saveHome() {
        String name = home.edit.getText().toString().trim();
        if (name.isEmpty()) { k.error(home, act.getString(R.string.wifi_home_empty)); return; }
        k.error(home, null);
        settings.setHome(name);
        home.edit.setText(settings.config().home);
        Kit.usable(btSave, false);
        hideKeyboard(home.edit);
        tell(WifiModule.ACTION_SETTINGS);
        tell(AdbKeepModule.ACTION_SETTINGS);      // the same home is "ADB access"'s
        refresh(Snap.take(act, true));
    }

    /** "Used by: Android Auto, Home Assistant, ADB access": only functions that are on, and only pages in the menu. */
    private String usedBy() {
        UiPrefs ui = UiPrefs.get(act);
        List<String> by = new ArrayList<>();
        if (Snap.getBool(prefs, Contract.AA_RULE, Contract.AA_RULE_DEFAULT) && ui.shown("aa")) by.add(act.getString(R.string.nav_aa));
        if (new HaSettings(act).enabled() && ui.shown("ha")) by.add(act.getString(R.string.nav_ha));
        String m = new AdbSettings(act).mode();
        if ((AdbKeeper.HOME_ONLY.equals(m) || AdbKeeper.REQUEST.equals(m)) && ui.shown("adb")) by.add(act.getString(R.string.nav_adb));
        return by.isEmpty() ? act.getString(R.string.wifi_used_by_none) : act.getString(R.string.wifi_used_by, String.join(", ", by));
    }

    @Override public void refresh(Snap s) {
        if (!built()) return;
        WifiRules.Config c = settings.config();
        k.hero(hero, state(s));
        Kit.put(usedBy, usedBy());

        k.check(swKeep, c.on || c.always);
        k.check(swRepair, c.repairStuck);
        k.hero(keepHead, keepState(s));
        k.showGroup(keepGroup, c.on || c.always);
        k.checkRadio(when, c.always ? R.id.rb_wifi_always : R.id.rb_wifi_plugged);
        Kit.put(whenNote, act.getString(c.always ? R.string.wifi_when_always_note : R.string.wifi_when_plugged_note));

        // 0.8.0: keep the car awake at home
        AwakeRules.Config ac = awakeSettings.config();
        k.check(swAwake, ac.on);
        k.hero(awakeHead, awakeState(s));
        k.showGroup(awakeGroup, ac.on);
        k.checkRadio(awakeWhen, ac.always() ? R.id.rb_awake_always : R.id.rb_awake_plugged);
        Kit.put(awakeWhenNote, act.getString(ac.always() ? R.string.awake_when_always_note : R.string.awake_when_plugged_note));
        k.tint(awakeWhenNote, ac.always() ? R.color.warn : R.color.dim);
        k.slide(floor, ac.floorPct);
        k.slide(cap, ac.capHours);
        // 0.8.5: the time limit counts in both modes (from when the hold began, or charging last stopped)
        boolean wifiCovers = ac.always() ? c.always : (c.on || c.always);
        // the Keep-Wi-Fi switch off: turn it on; on, but only while plugged in while this holds without the cable: its "When"
        Kit.put(awakeWifiHint, wifiCovers ? "" : act.getString((c.on || c.always) && ac.always() ? R.string.awake_wifi_hint_when : R.string.awake_wifi_hint,
                act.getString(ac.always() ? R.string.wifi_when_always : R.string.wifi_when_plugged)));
        Kit.shown(awakeWifiHint, !wifiCovers);

        boolean rule = Snap.getBool(prefs, Contract.AA_RULE, Contract.AA_RULE_DEFAULT);
        k.check(swPark, rule);
        k.hero(parkHead, parkState(s));
        k.showGroup(parkGroup, rule);
        int p = Snap.getInt(prefs, Contract.PARK_DELAY, Contract.PARK_DELAY_DEFAULT);
        int j = Snap.getInt(prefs, Contract.JOIN_TIMEOUT, Contract.JOIN_TIMEOUT_DEFAULT);
        int r = Snap.getInt(prefs, Contract.HOME_RADIUS, Contract.HOME_RADIUS_DEFAULT);
        k.slide(park, p);
        k.slide(join, j);
        k.slide(radius, r);
        float lat = Snap.getFloat(prefs, Contract.HOME_LAT, Float.NaN), lon = Snap.getFloat(prefs, Contract.HOME_LON, Float.NaN);
        boolean place = !Float.isNaN(lat) && !Float.isNaN(lon);
        String by = Snap.getString(prefs, "homeSetBy", "");
        long at = prefs.getLong("homeSetAt", 0);
        String placeText = !place ? act.getString(R.string.aa_home_unset)
                : HomePlace.describe(by, at, settings.homeAccuracyM(), System.currentTimeMillis(), java.util.TimeZone.getDefault());
        k.sub(rowPlace, placeText, R.color.dim);
        Kit.shown(btForget, place);
        Kit.shown(btMap, place);
        Kit.shown(mapNote, place);

        WifiModule w = s.service != null ? s.service.wifi() : null;
        JSONObject wj = s.obj("wifi");
        JSONObject aa = s.obj("aa");
        if (w == null) { k.problem(problem, "", Kit.WARN, ""); Kit.put(details, ""); return; }
        String fix = "", issue = "";
        if (!w.locationPermission()) {
            issue = "Carkit is missing the location permission: it can't see your home Wi-Fi";
            fix = userCmd("ACCESS_FINE_LOCATION");
        }
        if (!w.backgroundLocation()) {
            if (issue.isEmpty()) issue = "Carkit is missing the background location permission: it can't see the Wi-Fi's name";
            fix = fix.isEmpty() ? userCmd("ACCESS_BACKGROUND_LOCATION") : fix + "\n" + userCmd("ACCESS_BACKGROUND_LOCATION");
        }
        String refused = Snap.str(wj, "refusedReason", "");
        if (issue.isEmpty() && !refused.isEmpty()) issue = "Android didn't let Carkit turn Wi-Fi on: " + refused;
        AwakeModule am = s.service.awake();
        if (issue.isEmpty() && am != null && am.status().legacyParkingComfort && !am.dumpPermission()) {
            issue = act.getString(R.string.awake_dump_missing);
            StringBuilder cmds = new StringBuilder();
            for (String perm : am.dumpMissing().split(" ")) cmds.append(cmds.length() == 0 ? "" : "\n").append(userCmd(perm));
            fix = cmds.toString();
        }
        k.problem(problem, issue, Kit.WARN, fix);

        WifiRules.Status ws = w.status();
        String pos = Snap.str(aa, "position", "");
        String last = Snap.str(aa, "lastAction", "");
        long lastAt = Snap.num(aa, "lastActionAt", 0);
        Kit.put(details, "Now: Wi-Fi " + (w.wifiEnabled() ? "on" : "off") + (ws.connected.isEmpty() ? "" : ", connected to \"" + ws.connected + "\"")
                + "; Wi-Fi lock " + (w.wifiLockHeld() ? "held" : "not held") + ", wake lock " + (w.wakeLockHeld() ? "held" : "not held") + "."
                + (place ? String.format(Locale.US, "\nHome location: %.5f, %.5f (%s).", lat, lon, by.isEmpty() ? "set" : by) : "")
                + (pos.isEmpty() ? "" : "\nThe car's position: " + pos + ".")
                + (last.isEmpty() ? "" : "\nLast: " + last + (lastAt > 0 ? " (" + ChargeSection.time(lastAt) + ")" : "") + "."));
    }

    static String seconds(int s) { return s >= 120 && s % 60 == 0 ? Kit.unit(String.valueOf(s / 60), "min") : Kit.unit(String.valueOf(s), "s"); }

    /** The page's header: the home network now. */
    public static State state(Snap s) {
        WifiModule w = s.service != null ? s.service.wifi() : null;
        if (w == null) return State.of(false, s.ctx.getString(R.string.starting), Kit.NEUTRAL);
        WifiRules.Status ws = w.status();
        WifiRules.Config c = new WifiSettings(s.ctx).config();
        if (c.home.trim().isEmpty()) return State.of(false, "Not set up: write your home network's name", Kit.WARN);
        boolean keep = c.on || c.always;
        if (!ws.connected.isEmpty() && ws.connected.equals(c.home))
            return State.of(true, "Connected to " + c.home + (keep && WifiRules.HOME.equals(ws.state) ? " · " + (c.always ? "kept on" : "kept on while plugged in") : ""), Kit.GOOD);
        if (WifiRules.AWAY.equals(ws.state)) return State.of(false, "Home network not in range", Kit.NEUTRAL);
        return keepState(s);
    }

    /** "Keep Wi-Fi on at home" in one line. */
    public static State keepState(Snap s) {
        WifiModule w = s.service != null ? s.service.wifi() : null;
        if (w == null) return State.of(false, s.ctx.getString(R.string.starting), Kit.NEUTRAL);
        WifiRules.Status st = w.status();
        switch (st.state) {
            case WifiRules.OFF: return State.of(false, "Off", Kit.NEUTRAL);
            case WifiRules.UNPLUGGED: return State.of(true, st.always ? "On · kept on until the car switches off" : "On · waits for the cable", Kit.NEUTRAL);
            case WifiRules.WAITING_WIFI: case WifiRules.SCANNING: return State.of(true, "Looking for " + st.home + "…", Kit.NEUTRAL);
            case WifiRules.HOME: return State.of(true, st.connected.isEmpty() ? "On · at home, connecting…" : "Connected to " + st.connected
                    + (st.plugged ? " · kept on while plugged in" : " · kept on"), Kit.GOOD);
            case WifiRules.AWAY: return State.of(true, "Home network not in range", Kit.NEUTRAL);
            case WifiRules.NO_WIFI: return State.of(true, "Couldn't switch Wi-Fi on (see Activity log)", Kit.WARN);
            case WifiRules.UNKNOWN: return State.of(true, "Can't tell if this Wi-Fi is home: permission missing", Kit.WARN);
            default: return State.of(true, st.state, Kit.NEUTRAL);
        }
    }

    /** 0.8.0: "Keep the car awake at home" in one line (AwakeRules.line). */
    public static State awakeState(Snap s) {
        AwakeModule a = s.service != null ? s.service.awake() : null;
        AwakeRules.Config c = new AwakeSettings(s.ctx).config();
        // 0.8.6: with the switch off the rules still speak for the laptop's ADB window and for a release that just
        // switched the car off; otherwise "Off"
        if (!c.on && (a == null || AwakeRules.S_OFF.equals(a.status().state))) return State.of(false, "Off", Kit.NEUTRAL);
        if (a == null) return State.of(true, s.ctx.getString(R.string.starting), Kit.NEUTRAL);
        AwakeRules.Status st = a.status();
        String line = AwakeRules.line(st, System.currentTimeMillis(), java.util.TimeZone.getDefault());
        int tone = AwakeRules.S_HOLDING.equals(st.state) ? Kit.GOOD
                : AwakeRules.S_HOLD_WAITING.equals(st.state) || (AwakeRules.S_NOT_HOLDING.equals(st.state) && st.why.startsWith("can't tell")) ? Kit.WARN
                : Kit.NEUTRAL;
        return State.of(c.on, line, tone);
    }

    /** "Use home Wi-Fi when parked at home" in one line, from the status JSON ("aa"). */
    public static State parkState(Snap s) {
        JSONObject a = s.obj("aa");
        SharedPreferences p = Snap.prefs(s.ctx, "wifi");
        boolean on = Snap.getBool(p, Contract.AA_RULE, Contract.AA_RULE_DEFAULT);
        if (a != null && a.has("on")) on = Snap.bool(a, "on", on);
        String off = "Off: Android Auto always keeps the car's Wi-Fi";
        if (!on) return State.of(false, off, Kit.NEUTRAL);
        if (a == null) return State.of(true, "On", Kit.NEUTRAL);
        int delay = Snap.getInt(p, Contract.PARK_DELAY, Contract.PARK_DELAY_DEFAULT);
        switch (Snap.str(a, "state", "")) {
            case "off": return State.of(false, off, Kit.NEUTRAL);
            case "no-home": return State.of(true, "On · home location not known yet", Kit.WARN);
            case "away": return State.of(true, "On · away from home: Android Auto keeps the Wi-Fi", Kit.NEUTRAL);
            case "home-aa": return State.of(true, "On · at home, driving: Android Auto keeps the Wi-Fi", Kit.NEUTRAL);
            case "waiting-park": return State.of(true, "On · in P at home: switching to home Wi-Fi in " + seconds(delay), Kit.NEUTRAL);
            case "switching": return State.of(true, "On · switching to home Wi-Fi…", Kit.NEUTRAL);
            case "home-wifi": return State.of(true, "On · on your home Wi-Fi", Kit.GOOD);
            case "handed-back": return State.of(true, "On · home Wi-Fi didn't connect: back to Android Auto", Kit.NEUTRAL);
            default: return State.of(true, "On", Kit.NEUTRAL);
        }
    }
}
