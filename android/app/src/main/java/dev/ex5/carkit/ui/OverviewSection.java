package dev.ex5.carkit.ui;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import dev.ex5.carkit.R;
import dev.ex5.carkit.charge.ChargeLimitModule;
import dev.ex5.carkit.core.CoreService;
import dev.ex5.carkit.setup.Permissions;
import dev.ex5.carkit.rescue.DealerModule;
import dev.ex5.carkit.rescue.DealerSettings;
import dev.ex5.carkit.speaker.SpeakerModule;

/**
 * The first page (0.7.0): attention banners (at most two, then "+N more"), the battery strip, and one tile per page
 * in the menu, in menu order, three to a row, all 200 dp tall. A tile's action button (Stop / Resume charging, Start
 * Android Auto) sits on its right and never pushes the text down. Hidden pages have no tile; Activity log and
 * Settings have none either.
 */
public final class OverviewSection extends Section {
    private Strip strip;
    private LinearLayout banners, grid;
    private final List<Tile> tiles = new ArrayList<>();
    private String shownIds = null;

    private static final class Tile {
        final String id;
        final Kit.Badge badge;
        final TextView status;
        final Function<Snap, State> state;
        final Button action;
        Tile(String id, Kit.Badge b, TextView s, Function<Snap, State> st, Button a) { this.id = id; badge = b; status = s; state = st; action = a; }
    }

    /** A banner that applies now: its text, its tone, and its button (null = none). */
    private static final class Banner {
        final String text, button;
        final int tone;
        final Runnable click;
        Banner(String text, int tone, String button, Runnable click) { this.text = text; this.tone = tone; this.button = button; this.click = click; }
    }

    public OverviewSection(Activity act, Kit k, Host host) {
        super("overview", R.drawable.ic_overview, act.getString(R.string.nav_overview), act, k, host);
    }

    @Override protected View build() {
        LinearLayout page = page();
        banners = k.vertical();
        page.addView(banners);
        strip = new Strip(k);
        page.addView(strip.view);
        grid = k.vertical();
        page.addView(grid);
        buildTiles();
        return page;
    }

    private static String ids(List<Section> menu) {
        StringBuilder b = new StringBuilder();
        for (Section s : menu) b.append(s.id).append(',');
        return b.toString();
    }

    private void buildTiles() {
        List<Section> menu = host.menu();
        shownIds = ids(menu);
        grid.removeAllViews();
        tiles.clear();
        List<Section> withTile = new ArrayList<>();
        for (Section s : menu) if (stateOf(s.id) != null) withTile.add(s);
        for (int r = 0; r * 3 < withTile.size(); r++) {
            LinearLayout row = k.horizontal();
            for (int c = 0; c < 3; c++) {
                int i = r * 3 + c;
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, k.dp(200), 1f);
                if (c > 0) lp.setMarginStart(k.dp(Kit.GAP));
                if (i >= withTile.size()) { row.addView(new View(act), lp); continue; }
                row.addView(tile(withTile.get(i)), lp);
            }
            grid.addView(row, gapTop());
        }
    }

    private View tile(Section sec) {
        LinearLayout tile = k.horizontal();
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setBackground(k.pressable(R.color.tile, Kit.RADIUS));
        k.shadow(tile, 3);
        tile.setPadding(k.dp(36), k.dp(24), k.dp(32), k.dp(24));
        Kit.Badge b = k.badge(sec.icon, 96);
        tile.addView(b.view);
        LinearLayout texts = k.vertical();
        TextView t = k.title(sec.label, 32);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView s = k.text("", 25, R.color.dim);
        s.setMaxLines(2);
        s.setEllipsize(android.text.TextUtils.TruncateAt.END);
        s.setPadding(0, k.dp(6), 0, 0);
        texts.addView(t);
        texts.addView(s);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, Kit.WRAP, 1f);
        tp.setMarginStart(k.dp(28));
        tile.addView(texts, tp);
        Button action = null;
        if ("charge".equals(sec.id) || "aa".equals(sec.id)) {
            action = k.button("", true, v -> onAction(sec.id));
            action.setTextSize(26);
            action.setMinimumHeight(k.dp(72));
            action.setMinHeight(k.dp(72));
            LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(Kit.WRAP, k.dp(72));
            ap.setMarginStart(k.dp(20));
            tile.addView(action, ap);
            Kit.shown(action, false);
        }
        tile.setOnClickListener(v -> host.open(sec.id));
        tile.setContentDescription(sec.label);
        tiles.add(new Tile(sec.id, b, s, stateOf(sec.id), action));
        return tile;
    }

    /** The tile's state, or null when the page has no tile. */
    private static Function<Snap, State> stateOf(String id) {
        switch (id) {
            case "charge": return ChargeSection::state;
            case "aa": return AaSection::state;
            case "speaker": return SpeakerSection::state;
            case "lights": return LightsSection::tileState;
            case "comfort": return ComfortSection::tileState;
            case "trip": return OverviewSection::tripTile;
            case "look": return LookSection::state;
            case "wifi": return HomeWifiSection::state;
            case "ha": return HaSection::state;
            case "adb": return AdbSection::state;
            default: return null;
        }
    }

    /** The trip tile: "New trip tried at the next drive" / "Last new trip 08:14" / "On" / "Off". */
    static State tripTile(Snap s) {
        State st = TripSection.state(s);
        if (!st.on) return State.of(false, "Off", Kit.NEUTRAL);
        if (st.text.startsWith("On · new trip tried when you drive off")) return State.of(true, "New trip tried at the next drive", Kit.GOOD);
        if (st.text.startsWith("On · new Current Trip seen ")) return State.of(true, "Last new trip " + st.text.substring("On · new Current Trip seen ".length()), Kit.GOOD);
        if (st.text.startsWith("On · did not work")) return State.of(true, "On · did not work so far", Kit.NEUTRAL);
        if (st.text.startsWith("On · waiting")) return State.of(true, "On", Kit.GOOD);
        return st;
    }

    private boolean acCharging(Snap s) { return s.status.charging && !"dc".equals(s.status.state); }

    private void onAction(String id) {
        Snap s = Snap.take(act, true);
        if ("charge".equals(id)) {
            if (s.status.canResume) CoreService.start(act, new Intent(ChargeLimitModule.ACTION_RESUME).putExtra(ChargeLimitModule.EXTRA_WHO, "the Overview tile's Resume button"));
            else if (acCharging(s)) CoreService.start(act, new Intent(ChargeLimitModule.ACTION_MANUAL_STOP).putExtra(ChargeLimitModule.EXTRA_WHO, "the Overview tile's Stop button"));
        } else if ("aa".equals(id)) {
            tell(Contract.aaToAa());
        }
        refresh(Snap.take(act, true));
    }

    /** The tile's line: "Off" for a function that is off, and without the details in brackets. */
    static String brief(State st) {
        String t = st.text;
        if (!st.on && t.startsWith("Off")) return "Off";
        int b = t.lastIndexOf(" (");
        if (b > 12 && t.endsWith(")") && !t.endsWith("(monthly)") && !t.endsWith("(asked once)")) t = t.substring(0, b);
        return t.isEmpty() ? t : Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    // ---- banners

    private List<Banner> banners(Snap s) {
        List<Banner> out = new ArrayList<>();
        CoreService svc = s.service;
        if (new DealerSettings(act).dealerVisit())
            out.add(new Banner(act.getString(R.string.banner_dealer), Kit.WARN, act.getString(R.string.turn_off), () -> {
                new DealerSettings(act).setDealerVisit(false);
                CoreService.start(act, new Intent(DealerModule.ACTION_SETTINGS));
            }));
        if (svc != null && !s.status.connected)
            out.add(new Banner(act.getString(R.string.banner_no_car), Kit.WARN, null, null));
        if (svc != null) {
            if (svc.ambient() != null && svc.ambient().status().stopped) out.add(stopped("Lights", "the car kept changing the ambient light back", "lights"));
            if (svc.night() != null && svc.night().status().stopped) out.add(stopped("Lights", "another app changed the night mode times", "lights"));
            if ("stop-cap".equals(s.status.state)) out.add(stopped("Charging", "the car keeps restarting the charge", "charge"));
            if (svc.adb() != null && svc.adb().status().gaveUp) out.add(stopped("ADB access", "something kept changing ADB back", "adb"));
            if (!Permissions.missing(act).isEmpty())
                out.add(0, new Banner(act.getString(R.string.banner_setup), Kit.WARN, act.getString(R.string.banner_setup_button), this::givePermissions));
        }
        JSONObject sp = s.obj("speaker");
        if ("unknown".equals(Snap.str(sp, "avasAfter", "")))
            out.add(new Banner(act.getString(R.string.banner_avas), Kit.WARN, act.getString(R.string.turn_on), () -> tell(SpeakerModule.ACTION_RESTORE)));
        if ("retry".equals(Snap.str(s.obj("aaUnlock"), "state", "")))
            out.add(new Banner(act.getString(R.string.banner_aaunlock), Kit.WARN, act.getString(R.string.open), () -> host.open("aa")));
        return out;
    }

    /** 0.10.0: through the head unit's own ADB, while that is open; else how to open it. */
    private void givePermissions() {
        CoreService svc = CoreService.get();
        Permissions.give(act, svc == null || svc.adb() == null ? 0 : svc.adb().adbdPort(), why -> {
            if (act.isDestroyed()) return;
            bannerKey = null;       // (not "": that is "no notes", and the old one would stay)
            refresh(Snap.take(act, true));
            if (why.isEmpty()) {
                k.snackbar(act.getString(R.string.setup_done));
                // every part looks at its permissions when it starts: all of them again
                act.stopService(new Intent(act, CoreService.class));
                tell(dev.ex5.carkit.profiles.ProfilesModule.ACTION_LOOK);
                return;
            }
            boolean closed = "closed".equals(why);
            Kit.Box b = k.box(act.getString(closed ? R.string.setup_closed : R.string.setup_failed), false);
            b.paragraph(closed ? act.getString(R.string.setup_closed_text) : why);
            b.button(act.getString(R.string.ok), 1, b.dialog::dismiss);
            b.show();
        });
    }

    private Banner stopped(String page, String why, String open) {
        return new Banner(act.getString(R.string.banner_stopped, page, why), Kit.WARN, act.getString(R.string.open), () -> host.open(open));
    }

    private String bannerKey = "";

    private void showBanners(Snap s) {
        List<Banner> list = banners(s);
        StringBuilder key = new StringBuilder();
        for (Banner b : list) key.append(b.text).append('|');
        if (key.toString().equals(bannerKey)) return;
        bannerKey = key.toString();
        banners.removeAllViews();
        for (int i = 0; i < list.size() && i < 2; i++) banners.addView(banner(list.get(i)), bannerParams());
        if (list.size() > 2) {
            TextView more = k.text(act.getString(R.string.banner_more, list.size() - 2), Kit.SUB, R.color.dim);
            more.setPadding(k.dp(8), 0, 0, 0);
            banners.addView(more, bannerParams());
        }
    }

    private LinearLayout.LayoutParams bannerParams() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP);
        p.bottomMargin = k.dp(Kit.GAP);
        return p;
    }

    private View banner(Banner b) {
        LinearLayout l = k.horizontal();
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setMinimumHeight(k.dp(96));
        l.setPadding(k.dp(32), k.dp(12), k.dp(24), k.dp(12));
        l.setBackground(k.round(b.tone == Kit.BAD ? R.color.bad_soft : R.color.warn_soft, Kit.RADIUS));
        l.addView(k.icon(R.drawable.ic_warning, 40, b.tone == Kit.BAD ? R.color.bad : R.color.warn));
        TextView t = k.text(b.text, 28, R.color.text);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, Kit.WRAP, 1f);
        tp.setMarginStart(k.dp(24));
        l.addView(t, tp);
        if (b.button != null) {
            Button bt = k.button(b.button, false, v -> { b.click.run(); bannerKey = null; refresh(Snap.take(act, true)); });
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(Kit.WRAP, k.dp(72));
            bp.setMarginStart(k.dp(24));
            l.addView(bt, bp);
        }
        return l;
    }

    @Override public void refresh(Snap s) {
        if (!built()) return;
        if (!ids(host.menu()).equals(shownIds)) buildTiles();
        showBanners(s);
        strip.refresh(s);
        for (Tile t : tiles) {
            State st;
            try { st = t.state.apply(s); } catch (RuntimeException e) { st = State.of(false, "–", Kit.NEUTRAL); }
            k.setBadgeFill(t.badge, Kit.fillFor(st, "charge".equals(t.id) && s.status.connected && s.status.charging));
            Kit.put(t.status, brief(st));
            k.tint(t.status, st.tone == Kit.WARN || st.tone == Kit.BAD ? k.toneColor(st.tone) : R.color.dim);
            if (t.action == null) continue;
            String label = null;
            if ("charge".equals(t.id)) {
                if (s.status.canResume) label = act.getString(R.string.tile_resume);
                else if (acCharging(s)) label = act.getString(R.string.tile_stop);
            } else if ("aa".equals(t.id)) {
                JSONObject a = s.obj("aa");
                String b = Snap.str(a, "button", "");
                boolean busy = "switching".equals(b) || "waiting-phone".equals(b) || Snap.bool(a, "session", false);
                if (a != null && !busy && Snap.bool(a, "use", true)) label = act.getString(R.string.tile_start);
            }
            if (label != null) Kit.put(t.action, label);
            Kit.shown(t.action, label != null);
        }
    }
}
