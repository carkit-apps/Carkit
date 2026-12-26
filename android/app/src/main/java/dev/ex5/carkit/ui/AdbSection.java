package dev.ex5.carkit.ui;

import android.app.Activity;
import android.content.Intent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import dev.ex5.carkit.R;
import dev.ex5.carkit.adb.AdbKeepModule;
import dev.ex5.carkit.adb.AdbKeeper;
import dev.ex5.carkit.adb.AdbSettings;
import dev.ex5.carkit.core.CoreService;
import dev.ex5.carkit.rescue.DealerModule;
import dev.ex5.carkit.rescue.DealerRules;
import dev.ex5.carkit.rescue.DealerSettings;

/**
 * ADB access (0.7.0: at the end of the menu): when ADB is open, with the panel of "When the laptop asks" directly
 * under the choice (open now / close now, how long, any Wi-Fi, the pairing key), and the laptop cable (dealer visit).
 */
public final class AdbSection extends Section {
    private static final int[] WINDOW = { 5, 10, 15, 20, 30, 45, 60, 90, 120, 180, 240 };

    private final AdbSettings settings;
    private final DealerSettings dealer;
    private Kit.Hero hero;
    private Kit.Problem problem;
    private RadioGroup modes;
    private TextView modeNote;
    private Switch swAnyWifi, swDealer;
    private Kit.SliderRow window;
    private Kit.SubGroup requestPanel, dealerGroup;
    private Kit.Row rowRequest, rowSecret, rowDealerStatus;
    private Button btnOpen, btnClose;
    private TextView details;

    public AdbSection(Activity act, Kit k, Host host) {
        super("adb", R.drawable.ic_adb, act.getString(R.string.nav_adb), act, k, host);
        settings = new AdbSettings(act);
        dealer = new DealerSettings(act);
    }

    @Override protected View build() {
        LinearLayout page = page();
        hero = k.hero(R.drawable.ic_adb, act.getString(R.string.adb_title), null);
        page.addView(hero.view);
        problem = track(k.problem());
        page.addView(problem.view, gapTop());

        // ---- A: open ADB, and the panel of the chosen mode
        LinearLayout mode = k.card(act.getString(R.string.adb_group_mode));
        modes = k.segments(new String[] { act.getString(R.string.adb_request), act.getString(R.string.adb_home), act.getString(R.string.adb_always), act.getString(R.string.adb_off) },
                new int[] { R.id.rb_adb_request, R.id.rb_adb_home, R.id.rb_adb_always, R.id.rb_adb_off });
        k.onSegment(modes, id -> {
            settings.setMode(id == R.id.rb_adb_request ? AdbKeeper.REQUEST : id == R.id.rb_adb_always ? AdbKeeper.ALWAYS
                    : id == R.id.rb_adb_off ? AdbKeeper.MODE_OFF : AdbKeeper.HOME_ONLY);
            changed();
        });
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(Kit.MATCH, k.dp(92));
        mp.topMargin = k.dp(8);
        mode.addView(modes, mp);
        modeNote = k.text("", Kit.SUB, R.color.dim);
        modeNote.setPadding(k.dp(8), k.dp(20), 0, k.dp(12));
        mode.addView(modeNote);

        requestPanel = k.subGroup();
        window = k.slider(act.getString(R.string.adb_window), act.getString(R.string.adb_window_sub), true, k.bar().steps(WINDOW, null),
                v -> Kit.unit(String.valueOf(v), "min"), v -> { settings.setWindowMin(v); changed(); });
        swAnyWifi = k.toggle(on -> { settings.setRequestAnyWifi(on); changed(); });
        LinearLayout openClose = k.horizontal();
        btnOpen = k.button(act.getString(R.string.adb_open_now), false, v -> window(settings.windowMin()));
        btnClose = k.button(act.getString(R.string.adb_close_now), false, v -> window(0));
        openClose.addView(btnOpen);
        openClose.addView(btnClose);
        rowRequest = k.child(act.getString(R.string.adb_request_now), "", openClose);
        rowSecret = k.child(act.getString(R.string.adb_secret), "", k.button(act.getString(R.string.adb_new_secret), false, v -> k.confirm(
                act.getString(R.string.adb_new_secret_title), false, act.getString(R.string.adb_new_secret_yes), 1,
                () -> { tell(AdbKeepModule.ACTION_NEW_SECRET); refresh(Snap.take(act, true)); }, act.getString(R.string.adb_new_secret_body))));
        k.children(requestPanel,
                rowRequest.view,
                window.view,
                k.child(act.getString(R.string.adb_any_wifi), act.getString(R.string.adb_any_wifi_sub), swAnyWifi).view,
                rowSecret.view);
        mode.addView(requestPanel.view);
        page.addView(mode, gapTop());

        // ---- B: the laptop cable (was "ADB rescue" / "Dealer visit")
        LinearLayout cable = k.card(act.getString(R.string.rescue_title));
        swDealer = k.toggle(on -> {
            dealer.setDealerVisit(on);
            CoreService.start(act, new Intent(DealerModule.ACTION_SETTINGS));
            refresh(Snap.take(act, true));
        });
        Kit.Row rowDealer = k.row(act.getString(R.string.rescue_dealer), act.getString(R.string.rescue_dealer_sub), swDealer);
        k.tag(rowDealer, Tried.USB_CABLE);
        dealerGroup = k.subGroup();
        rowDealerStatus = k.child(act.getString(R.string.rescue_status), "", null);
        k.children(dealerGroup, rowDealerStatus.view);
        cable.addView(rowDealer.view);
        cable.addView(dealerGroup.view);
        page.addView(cable, gapTop());

        about(page, act.getString(R.string.adb_about), act.getString(R.string.adb_why));
        Kit.Expander tech = details(page, act.getString(R.string.adb_note), act.getString(R.string.rescue_note));
        details = k.paragraph("");
        tech.body.addView(details, 0);
        return page;
    }

    private void changed() {
        tell(AdbKeepModule.ACTION_SETTINGS);
        refresh(Snap.take(act, true));
    }

    /** Opens the window for this many minutes, or closes it (0): the driver is in the car. */
    private void window(int minutes) {
        CoreService.start(act, new Intent(AdbKeepModule.ACTION_WINDOW).putExtra(AdbKeepModule.EXTRA_MINUTES, minutes));
        refresh(Snap.take(act, true));
    }

    @Override public void refresh(Snap s) {
        if (!built()) return;
        String m = settings.mode();
        k.checkRadio(modes, AdbKeeper.REQUEST.equals(m) ? R.id.rb_adb_request : AdbKeeper.ALWAYS.equals(m) ? R.id.rb_adb_always
                : AdbKeeper.MODE_OFF.equals(m) ? R.id.rb_adb_off : R.id.rb_adb_home);
        Kit.put(modeNote, AdbKeeper.REQUEST.equals(m) ? act.getString(R.string.adb_request_note)
                : AdbKeeper.ALWAYS.equals(m) ? act.getString(R.string.adb_always_note)
                : AdbKeeper.MODE_OFF.equals(m) ? act.getString(R.string.adb_off_note) : act.getString(R.string.adb_home_note));
        k.tint(modeNote, AdbKeeper.ALWAYS.equals(m) ? R.color.warn : R.color.dim);
        boolean request = AdbKeeper.REQUEST.equals(m);
        k.showGroup(requestPanel, request);
        k.slide(window, settings.windowMin());
        k.check(swAnyWifi, settings.requestAnyWifi());

        JSONObject r = s.obj("adbRequest");
        State rs = requestState(s, m);
        k.sub(rowRequest, rs.text, k.toneColor(rs.tone));
        boolean open = Snap.bool(r, "windowOpen", false) || settings.windowUntil() > System.currentTimeMillis();
        Kit.shown(btnOpen, request && !open);
        Kit.shown(btnClose, request && open);
        boolean secret = Snap.bool(r, "secretSet", false);
        long fetched = Snap.num(r, "fetchedAt", 0);
        k.sub(rowSecret, r == null ? "" : !secret ? "None yet" : fetched > 0 ? "Set · Carstick fetched it on " + ChargeSection.time(fetched)
                : "Carstick hasn't fetched it yet", R.color.dim);

        k.hero(hero, state(s));
        boolean dealerOn = dealer.dealerVisit();
        k.check(swDealer, dealerOn);
        boolean owed = s.service != null && s.service.rescue() != null && s.service.rescue().status().backOwed;
        k.showGroup(dealerGroup, dealerOn || owed);
        State ds = rescueState(s);
        k.sub(rowDealerStatus, ds.text, k.toneColor(ds.tone));

        AdbKeepModule mod = s.service != null ? s.service.adb() : null;
        if (mod == null) { k.problem(problem, "", Kit.WARN, ""); Kit.put(details, ""); return; }
        AdbKeeper.Status a = mod.status();
        boolean fine = mod.fineLocation(), background = mod.backgroundLocation();
        String issue = "", fix = "";
        int tone = Kit.WARN;
        if (!a.permission) { issue = "Permission missing: Carkit can only watch ADB, not switch it"; fix = userCmd("WRITE_SECURE_SETTINGS"); tone = Kit.BAD; }
        if (!fine) { if (issue.isEmpty()) issue = "Location permission missing: Carkit can't recognise your home Wi-Fi"; fix += (fix.isEmpty() ? "" : "\n") + userCmd("ACCESS_FINE_LOCATION"); }
        if (!background) {
            if (issue.isEmpty()) issue = "Background location permission missing: away from this screen Carkit can't tell home";
            fix += (fix.isEmpty() ? "" : "\n") + userCmd("ACCESS_BACKGROUND_LOCATION");
        }
        if (issue.isEmpty() && Snap.bool(r, "migrationPending", false)) {
            issue = act.getString(R.string.adb_migration);
            fix = "tools\\adb-open.ps1 fetch";
        }
        long locked = Snap.num(r, "lockedUntil", 0);
        if (issue.isEmpty() && locked > System.currentTimeMillis()) issue = "Locked after 5 wrong requests until " + ChargeSection.clock(locked);
        k.problem(problem, issue, tone, fix);

        String value = a.adbEnabled == AdbKeeper.NOT_SET ? "not set" : String.valueOf(a.adbEnabled);
        String net = a.network == null ? "not connected" : a.network.isEmpty() ? "connected, name hidden from Carkit (background location?)" : "\"" + a.network + "\"";
        String last = Snap.str(r, "lastRequest", "");
        Kit.put(details, "Now: adb_enabled " + value
                + "; home Wi-Fi \"" + a.home + "\", connected: " + net
                + "; port " + a.checkedPort + (a.port == 0 ? " (none configured)" : "") + " " + (a.listening == 1 ? "answers" : a.listening == 0 ? "does not answer" : "not looked at yet")
                + (a.listeningAt != 0 ? " (looked at " + new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(a.listeningAt)) + ")" : "")
                + "; changed back by Carkit " + (a.lastAt != 0 ? "last on " + ChargeSection.time(a.lastAt) : "not yet") + (a.sinceStart > 1 ? " (" + a.sinceStart + " times in a row)" : "")
                + (r != null ? ".\nOn request: " + Snap.str(r, "why", "") + (Snap.str(r, "address", "").isEmpty() ? "" : ", " + Snap.str(r, "address", ""))
                    + (last.isEmpty() ? "" : "; last request: " + last) + (Snap.num(r, "failures", 0) > 0 ? "; bad requests since the start: " + Snap.num(r, "failures", 0) : "") : "")
                + ".\nLooked at when the screen goes on or off and every " + (AdbKeeper.PERIODIC_MS / 60_000) + " minutes; each reset is logged (RESET lines)."
                + "\nThree permissions, given once over ADB: WRITE_SECURE_SETTINGS " + (a.permission ? "given" : "MISSING")
                + ", ACCESS_FINE_LOCATION " + (fine ? "given" : "MISSING") + ", ACCESS_BACKGROUND_LOCATION " + (background ? "given" : "MISSING") + ".");
    }

    /** ADB access in one line. */
    public static State state(Snap s) {
        AdbKeepModule mod = s.service != null ? s.service.adb() : null;
        if (mod == null) return State.of(false, s.ctx.getString(R.string.starting), Kit.NEUTRAL);
        AdbKeeper.Status k = mod.status();
        String value = k.adbEnabled == AdbKeeper.NOT_SET ? "not set" : String.valueOf(k.adbEnabled);
        boolean homeOnly = AdbKeeper.HOME_ONLY.equals(k.mode);
        boolean open = k.adbEnabled == 1;
        if (!k.on) return State.of(false, "Left to the car (now " + (open ? "open" : "closed") + ")", Kit.NEUTRAL);
        if (!k.permission) return State.of(open, "Permission missing: Carkit can only watch", Kit.BAD);
        if (AdbKeeper.REQUEST.equals(k.mode)) {
            State r = requestState(s, k.mode);
            return State.of(open, r.text, r.tone);
        }
        if (k.gaveUp) return State.of(open, "Stopped: something kept changing ADB back", Kit.WARN);
        if (AdbKeeper.REFUSED.equals(k.state)) return State.of(open, "Android didn't let Carkit change ADB (see Activity log)", Kit.WARN);
        if (homeOnly && AdbKeeper.AWAY.equals(k.where)) return State.of(open, open ? "Away from home: closing…" : "Closed: away from home", open ? Kit.WARN : Kit.NEUTRAL);
        if (homeOnly && AdbKeeper.NOT_KNOWN.equals(k.where)) return State.of(open, "Not on your home Wi-Fi: closes in a minute", Kit.NEUTRAL);
        if (homeOnly && AdbKeeper.UNKNOWN.equals(k.where)) return State.of(open, "Can't tell if this Wi-Fi is home: left as it is", Kit.WARN);
        if (open) {
            if (k.listening == 0) return State.of(true, "Open, but port " + k.checkedPort + " doesn't answer", Kit.WARN);
            if (AdbKeeper.ALWAYS.equals(k.mode)) return State.of(true, "Open everywhere", Kit.WARN);
            return State.of(true, homeOnly ? "Open on your home Wi-Fi" : "Open", Kit.NEUTRAL);
        }
        return State.of(false, "Closed: opening again…", Kit.NEUTRAL);
    }

    /** "On request" in one line, from the status JSON ("adbRequest"). */
    static State requestState(Snap s, String mode) {
        if (!AdbKeeper.REQUEST.equals(mode)) return State.of(false, "", Kit.NEUTRAL);
        JSONObject r = s.obj("adbRequest");
        long until = Snap.num(r, "until", 0);
        if (Snap.bool(r, "windowOpen", false) || until > System.currentTimeMillis())
            return State.of(true, "Open" + (until > 0 ? " until " + ChargeSection.clock(until) : "") + " · asked by Carstick", Kit.NEUTRAL);
        if (r == null) return State.of(false, "Closed · Carstick on your computer can ask", Kit.NEUTRAL);
        if (Snap.bool(r, "migrationPending", false)) return State.of(false, "Closed · Carstick must fetch the pairing key first", Kit.WARN);
        if (!Snap.bool(r, "secretSet", true)) return State.of(false, "Closed · no pairing key yet: Carstick fetches it over ADB", Kit.WARN);
        if (Snap.bool(r, "listening", false)) return State.of(false, "Closed · Carstick on your computer can ask", Kit.NEUTRAL);
        String why = Snap.str(r, "why", "");
        return State.of(false, "Closed · not listening" + (why.isEmpty() ? "" : ": " + why), Kit.NEUTRAL);
    }

    /** The laptop cable (dealer visit) in one line. */
    public static State rescueState(Snap s) {
        if (s.service == null || s.service.rescue() == null) return State.of(false, s.ctx.getString(R.string.starting), Kit.NEUTRAL);
        DealerRules.Status r = s.service.rescue().status();
        if (r.on) {
            switch (r.state) {
                case DealerRules.CONFIRMED: return State.of(true, "The car confirms cable mode. USB sticks don't work now: EVCam doesn't record", Kit.WARN);
                case DealerRules.NOT_CONFIRMED: return State.of(true, "Not confirmed: the car still reports " + DealerRules.modeText(r.mode), Kit.BAD);
                case DealerRules.WRITING: return State.of(true, "Setting the USB socket…", Kit.NEUTRAL);
                default: return State.of(true, r.connected ? "Waiting for the car to report the USB socket…" : "Waiting for the car…", Kit.NEUTRAL);
            }
        }
        if (r.backOwed) {
            return DealerRules.NOT_CONFIRMED.equals(r.state) ? State.of(false, "Back to USB sticks not confirmed: the car reports " + DealerRules.modeText(r.mode), Kit.BAD)
                    : State.of(false, "Putting the USB socket back to USB sticks…", Kit.NEUTRAL);
        }
        return State.of(false, "Off · USB socket for sticks", Kit.NEUTRAL);
    }
}
