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
import dev.ex5.carkit.aaunlock.AaUnlockModule;
import dev.ex5.carkit.aaunlock.AaUnlockSettings;
import dev.ex5.carkit.bluetooth.BluetoothModule;
import dev.ex5.carkit.core.CoreService;
import dev.ex5.carkit.profiles.Profiles;
import dev.ex5.carkit.wifi.WifiSettings;

/**
 * Android Auto (0.7.0, split from "Wi-Fi & Android Auto"): Start Android Auto, what the car's one Wi-Fi is used for
 * now, a link to the home rule (on the Home Wi-Fi page), and passenger typing with its confirm dialogs.
 */
public final class AaSection extends Section {
    private final AaUnlockSettings aaUnlock;
    private final WifiSettings wifi;
    private Kit.Hero hero;
    private Button btStart, btStop, btToWifi;
    private Kit.Row rowRadio, rowLink, rowUnlockNow;
    private Switch swUnlockAa, swUse, swCall, swBluetooth;
    private Kit.SubGroup unlockGroup, phoneGroup;
    private Kit.Row rowPhone, rowBluetooth;
    private NeedsRoot rootCall, rootUnlock;     // 0.11.6
    private Button btTryAgain, btPhone;
    private TextView details;

    public AaSection(Activity act, Kit k, Host host) {
        super("aa", R.drawable.ic_android_auto, act.getString(R.string.nav_aa), act, k, host);
        aaUnlock = new AaUnlockSettings(act);
        wifi = new WifiSettings(act);
    }

    @Override protected View build() {
        LinearLayout page = page();
        btStart = k.button(act.getString(R.string.aa_to_aa), true, v -> act(Contract.aaToAa()));
        btStop = k.button(act.getString(R.string.aa_stop), false, v -> act(Contract.aaStop()));
        LinearLayout buttons = new LinearLayout(act);      // (one of the two shows)
        buttons.addView(btStart);
        buttons.addView(btStop);
        hero = k.hero(R.drawable.ic_android_auto, act.getString(R.string.aa_title), buttons);
        page.addView(hero.view);

        // ---- the phone (0.11.3; 0.11.4: "Use Android Auto", and whose phone)
        LinearLayout p = k.card(act.getString(R.string.aa_group_phone));
        swCall = k.toggle(on -> { wifi.setCallPhone(on); act(Contract.aaSettings()); });
        swUse = k.toggle(on -> { wifi.setUseAa(on); act(Contract.aaSettings()); });
        k.rows(p, k.row(act.getString(R.string.aa_use), act.getString(R.string.aa_use_sub), swUse).view);
        phoneGroup = k.subGroup();
        btPhone = k.button(act.getString(R.string.cp_open), false, v -> CustomProfiles.open(act));
        rowPhone = k.child(act.getString(R.string.aa_phone), "", btPhone);
        Kit.Row rowCall = k.child(act.getString(R.string.aa_call), act.getString(R.string.aa_call_sub), swCall);
        rootCall = new NeedsRoot(act, k, rowCall, swCall, R.string.aa_call_sub);
        k.children(phoneGroup, rowCall.view, rowPhone.view);
        p.addView(phoneGroup.view);
        swBluetooth = k.toggle(on -> { BluetoothModule.setOn(act, on); tell(BluetoothModule.ACTION_SETTINGS); refresh(Snap.take(act, true)); });     // 0.12.0
        rowBluetooth = k.row(act.getString(R.string.bt_left), "", swBluetooth);
        k.tag(rowBluetooth, Tried.BLUETOOTH_OFF);
        k.rows(p, rowBluetooth.view);
        page.addView(p, gapTop());

        // ---- A: the car's Wi-Fi
        LinearLayout a = k.card(act.getString(R.string.aa_group_radio));
        btToWifi = k.button(act.getString(R.string.aa_to_wifi), false, v -> act(Contract.aaToWifi()));
        rowRadio = k.row(act.getString(R.string.aa_radio), "", btToWifi);
        Kit.Note note = k.note(act.getString(R.string.aa_radio_note));
        rowLink = k.link(act.getString(R.string.aa_link_home), "", () -> host.openAt("wifi", "park"));
        k.rows(a, rowRadio.view, note.view, rowLink.view);
        page.addView(a, gapTop());

        // ---- B: no restrictions while driving (passenger use). Turning it on or off asks first: Android Auto restarts at once.
        LinearLayout b = k.card(act.getString(R.string.aaunlock_group));
        swUnlockAa = k.toggle(on -> {
            k.check(swUnlockAa, !on);
            if (!on && !unlockAaRestartFollows(Snap.take(act, true))) { setUnlockAa(false, false); return; }
            if (on) {
                k.confirm(act.getString(R.string.aaunlock_confirm_title), true, act.getString(R.string.aaunlock_confirm_yes), 1,
                        () -> setUnlockAa(true, true),
                        act.getString(R.string.aaunlock_confirm_1), act.getString(R.string.aaunlock_confirm_2), act.getString(R.string.aaunlock_restart_now));
            } else {
                k.confirm(act.getString(R.string.aaunlock_off_confirm_title), false, act.getString(R.string.aaunlock_off_confirm_yes), 1,
                        () -> setUnlockAa(false, true), act.getString(R.string.aaunlock_restart_now));
            }
        });
        Kit.Row rowUnlock = k.row(act.getString(R.string.aaunlock_title), act.getString(R.string.aaunlock_sub), swUnlockAa);
        k.tag(rowUnlock, Tried.AA_NO_RESTRICTIONS);
        rootUnlock = new NeedsRoot(act, k, rowUnlock, swUnlockAa, R.string.aaunlock_sub);
        Kit.Note warn = k.note(act.getString(R.string.aaunlock_warning));
        unlockGroup = k.subGroup();
        btTryAgain = k.button(act.getString(R.string.aaunlock_try_again), false, v -> {
            CoreService.start(act, new Intent(AaUnlockModule.ACTION_SETTINGS).putExtra(AaUnlockModule.EXTRA_TRY_AGAIN, true));
            refresh(Snap.take(act, true));
        });
        rowUnlockNow = k.child(act.getString(R.string.aaunlock_status), "", btTryAgain);
        k.children(unlockGroup, rowUnlockNow.view);
        k.rows(b, rowUnlock.view);
        b.addView(unlockGroup.view);
        b.addView(warn.view);
        page.addView(b, gapTop());

        about(page, act.getString(R.string.aa_note));
        Kit.Expander tech = details(page, act.getString(R.string.aa_tech), act.getString(R.string.aaunlock_note));
        details = k.paragraph("");
        tech.body.addView(details, 0);
        return page;
    }

    private void act(String action) {
        tell(action);
        refresh(Snap.take(act, true));
    }

    /** confirmed: the person said yes to "Android Auto restarts now": the module restarts it at once. */
    private void setUnlockAa(boolean on, boolean confirmed) {
        aaUnlock.setOn(on);
        k.check(swUnlockAa, on);
        CoreService.start(act, new Intent(AaUnlockModule.ACTION_SETTINGS).putExtra(AaUnlockModule.EXTRA_CONFIRMED, confirmed));
        refresh(Snap.take(act, true));
    }

    /**
     * Turning off restarts Android Auto when the patch is mounted or the receiver may still run the patched code.
     * (Turning on always does: the receiver runs all the time on the car, and Carkit cannot see other apps' processes.)
     */
    static boolean unlockAaRestartFollows(Snap s) {
        JSONObject u = s.obj("aaUnlock");
        if (u == null) return true;
        return Snap.bool(u, "mounted", true) || Snap.bool(u, "loaded", true) || Snap.bool(u, "unloadOwed", true);
    }

    @Override public void refresh(Snap s) {
        if (!built()) return;
        JSONObject aa = s.obj("aa");
        State st = state(s);
        k.hero(hero, st);
        String b = Snap.str(aa, "button", "");
        boolean running = Snap.bool(aa, "session", false);
        boolean starting = "switching".equals(b) || "waiting-phone".equals(b);
        boolean use = wifi.useAa();
        Kit.shown(btStart, use && !running && !starting);
        Kit.shown(btStop, use && (running || starting));
        k.check(swUse, use);
        k.showGroup(phoneGroup, use);
        boolean noRoot = rootCall.refresh();
        rootUnlock.refresh();
        k.check(swCall, wifi.callPhone() && !noRoot);
        phone(aa);
        Kit.shown(rowPhone.view, !noRoot);
        k.check(swBluetooth, BluetoothModule.on(act));
        boolean offNow = Snap.bool(s.obj("bluetooth"), "offByCarkit", false);
        k.sub(rowBluetooth, act.getString(R.string.bt_left_sub) + (offNow ? "\n" + act.getString(R.string.bt_left_now) : ""), R.color.dim);

        String radio = Snap.str(aa, "radio", "");
        String used = "aa".equals(radio) ? act.getString(R.string.aa_radio_aa)
                : "wifi".equals(radio) ? (homeConnected(s) ? act.getString(R.string.aa_radio_home, wifi.config().home) : act.getString(R.string.aa_radio_wifi))
                : "off".equals(radio) ? act.getString(R.string.off) : act.getString(R.string.aa_radio_unknown);
        String where = where(aa);
        k.sub(rowRadio, used + (where.isEmpty() ? "" : "\n" + where), R.color.dim);
        Kit.shown(btToWifi, "aa".equals(radio));
        boolean rule = Snap.getBool(Snap.prefs(act, "wifi"), Contract.AA_RULE, Contract.AA_RULE_DEFAULT);
        k.sub(rowLink, act.getString(rule ? R.string.aa_link_home_on : R.string.aa_link_home_off), R.color.dim);

        boolean on = aaUnlock.on() && !noRoot;
        k.check(swUnlockAa, on);
        k.showGroup(unlockGroup, on);
        State us = unlockAaState(s, on);
        k.sub(rowUnlockNow, us.text, k.toneColor(us.tone));
        JSONObject u = s.obj("aaUnlock");
        String ust = Snap.str(u, "state", "");
        Kit.shown(btTryAgain, "retry".equals(ust) || "failed".equals(ust));

        Kit.put(details, (aa == null ? "" : "Now: " + Snap.pairs(aa, "homeLat", "homeLon", "position")) + (u == null ? "" : "\nWhile driving: " + Snap.pairs(u)));
    }

    /** Whose phone is called, and how Carkit knows. */
    private void phone(JSONObject aa) {
        String name = Snap.str(aa, "phone", ""), who = Profiles.name();
        boolean byProfile = Snap.bool(aa, "phoneByProfile", false), problem = Snap.bool(aa, "phoneProblem", false);
        int text = aa == null ? R.string.starting : phoneText(problem, byProfile, !name.isEmpty(), Snap.bool(aa, "bluetoothOn", true), Snap.bool(aa, "phonePaired", true));
        boolean missing = text == R.string.aa_phone_unset || text == R.string.aa_phone_unpaired;
        String t = text == R.string.aa_phone_profile ? act.getString(text, name, who)
                : text == R.string.aa_phone_last ? act.getString(text, name)
                : missing ? act.getString(text, who)
                : act.getString(text);
        if (Snap.bool(aa, "phoneIphone", false)) t += "\n" + act.getString(R.string.aa_phone_iphone);
        k.sub(rowPhone, t, k.toneColor(problem || missing ? Kit.WARN : Kit.NEUTRAL));
        Kit.shown(btPhone, byProfile);
    }

    /** What is known about the phone. With Bluetooth off (0.11.7) the car lists no paired phone, so nothing is said about the pairing. */
    static int phoneText(boolean problem, boolean byProfile, boolean known, boolean bluetoothOn, boolean paired) {
        if (problem) return R.string.cp_problem;
        if (byProfile && !known) return R.string.aa_phone_unset;
        if (!bluetoothOn) return R.string.aa_phone_bluetooth_off;
        if (byProfile) return paired ? R.string.aa_phone_profile : R.string.aa_phone_unpaired;
        return known ? R.string.aa_phone_last : R.string.aa_phone_none;
    }

    private static boolean homeConnected(Snap s) {
        JSONObject w = s.obj("wifi");
        String c = Snap.str(w, "connected", ""), home = Snap.str(w, "home", "");
        return !c.isEmpty() && c.equals(home) || "home-wifi".equals(Snap.str(s.obj("aa"), "state", ""));
    }

    /** "In P · 3 m from home". */
    private static String where(JSONObject aa) {
        if (aa == null) return "";
        StringBuilder b = new StringBuilder();
        String gear = Snap.str(aa, "gear", "");
        if (!gear.isEmpty()) b.append("P".equals(gear) ? "In P" : "Gear " + gear);
        if (aa.has("distanceM") && !aa.isNull("distanceM")) {
            long d = Snap.num(aa, "distanceM", 0);
            if (b.length() > 0) b.append(" · ");
            b.append(d >= 1000 ? Kit.unit(String.format(Locale.US, "%.1f", d / 1000f), "km") : Kit.unit(String.valueOf(d), "m")).append(" from home");
        }
        return b.toString();
    }

    /** Android Auto in one line (its header and the Overview tile). */
    public static State state(Snap s) {
        JSONObject a = s.obj("aa");
        if (a == null) return State.of(false, s.ctx.getString(R.string.starting), Kit.NEUTRAL);
        if (!Snap.bool(a, "use", true)) return State.of(false, s.ctx.getString(R.string.aa_unused), Kit.NEUTRAL);
        String b = Snap.str(a, "button", "");
        long at = Snap.num(a, "buttonAt", 0);
        boolean fresh = at > 0 && System.currentTimeMillis() - at < 10 * 60_000;
        if ("switching".equals(b)) return State.of(true, "Starting…", Kit.NEUTRAL);
        if ("waiting-phone".equals(b)) return State.of(true, "Waiting for the phone…", Kit.NEUTRAL);
        if (Snap.bool(a, "session", false)) return State.of(true, "Running", Kit.GOOD);
        if ("failed".equals(b) && fresh) {
            String t = Snap.str(a, "buttonText", "");
            return State.of(false, t.isEmpty() ? "Didn't start" : "Didn't start: " + lower(t), Kit.WARN);
        }
        if (Snap.bool(a, "stopped", false)) return State.of(false, s.ctx.getString(R.string.aa_stopped), Kit.NEUTRAL);
        if ("wifi".equals(Snap.str(a, "radio", ""))) return State.of(false, "Not running · on your home Wi-Fi", Kit.NEUTRAL);
        return State.of(false, "Not running", Kit.NEUTRAL);
    }

    /** Passenger typing in one line, from the status JSON ("aaUnlock"). */
    static State unlockAaState(Snap s, boolean on) {
        JSONObject u = s.obj("aaUnlock");
        if (u == null) return State.of(on, on ? "Setting up…" : "Off", Kit.NEUTRAL);
        String st = Snap.str(u, "state", "");
        switch (st) {
            case "active": return State.of(true, "Active", Kit.GOOD);
            case "retry": return State.of(true, "Didn't work, trying again by itself", Kit.WARN);
            case "failed": return State.of(true, "Didn't work", Kit.WARN);
            case "off": case "": return State.of(on, on ? "Setting up…" : "Off", Kit.NEUTRAL);
            default: return State.of(on, on ? "Setting up…" : "Off", Kit.NEUTRAL);
        }
    }

    private static String lower(String t) { return t.isEmpty() ? t : Character.toLowerCase(t.charAt(0)) + t.substring(1); }
}
