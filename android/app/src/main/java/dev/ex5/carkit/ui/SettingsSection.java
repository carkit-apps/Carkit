package dev.ex5.carkit.ui;

import android.app.Activity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

import dev.ex5.carkit.BuildConfig;
import dev.ex5.carkit.R;

/**
 * Settings (0.7.0): which pages the menu shows (hidden pages keep working, their Overview tiles go too), whether the
 * "Not tested yet" tags are shown, and About Carkit (version, the connection to the car, privacy).
 */
public final class SettingsSection extends Section {
    private final List<Switch> menuSwitches = new ArrayList<>();
    private final List<String> menuIds = new ArrayList<>();
    private Button showAll;
    private Switch tags;
    private TextView conn;
    private View dot;
    private LinearLayout cpCard;
    private NeedsRoot rootImport;     // 0.11.6

    public SettingsSection(Activity act, Kit k, Host host) {
        super("settings", R.drawable.ic_settings, act.getString(R.string.nav_settings), act, k, host);
    }

    @Override protected View build() {
        LinearLayout page = page();
        UiPrefs prefs = UiPrefs.get(act);

        // ---- A: Menu
        LinearLayout menu = k.card(act.getString(R.string.settings_menu));
        menu.addView(k.note(act.getString(R.string.settings_menu_note)).view);
        List<View> rows = new ArrayList<>();
        for (Section s : host.all()) {
            boolean fixed = !UiPrefs.hideable(s.id);
            Switch sw = k.toggle(on -> {
                UiPrefs.get(act).setShown(s.id, on);
                host.menuChanged();
                refresh(null);
            });
            Kit.Row r = k.row(s.label, fixed ? act.getString(R.string.settings_always) : null, sw);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(k.dp(40), k.dp(40));
            ip.setMarginEnd(k.dp(24));
            ip.gravity = android.view.Gravity.CENTER_VERTICAL;
            r.view.addView(k.icon(s.icon, 40, R.color.dim), 0, ip);
            k.check(sw, fixed || prefs.shown(s.id));
            if (fixed) {
                sw.setEnabled(false);
                r.view.setAlpha(0.6f);
            } else {
                menuSwitches.add(sw);
                menuIds.add(s.id);
            }
            rows.add(r.view);
        }
        k.rows(menu, rows.toArray(new View[0]));
        showAll = k.button(act.getString(R.string.settings_show_all), false, v -> {
            UiPrefs.get(act).showAll();
            host.menuChanged();
            refresh(null);
        });
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(Kit.WRAP, Kit.WRAP);
        sp.topMargin = k.dp(16);
        menu.addView(showAll, sp);

        // ---- B: Labels
        LinearLayout labels = k.card(act.getString(R.string.settings_labels));
        tags = k.toggle(on -> { UiPrefs.get(act).setTagsShown(on); k.applyTags(); });
        labels.addView(k.row(act.getString(R.string.settings_tags), act.getString(R.string.settings_tags_sub), tags).view);
        k.check(tags, prefs.tagsShown());

        // ---- 0.10.0: Custom Profiles (only while it is installed)
        cpCard = k.card(act.getString(R.string.cp_settings_title));
        android.widget.Button imp = k.button(act.getString(R.string.cp_import_yes), false, v -> CustomProfiles.importDialog(act, k, () -> { }));
        Kit.Row rowImport = k.row(act.getString(R.string.cp_import_title), act.getString(R.string.cp_settings_sub), imp);
        rootImport = new NeedsRoot(act, k, rowImport, imp, R.string.cp_settings_sub);
        cpCard.addView(rowImport.view);

        // ---- C: About Carkit
        LinearLayout about = k.card(act.getString(R.string.settings_about));
        about.addView(k.text(act.getString(R.string.version, BuildConfig.VERSION_NAME), Kit.BODY, R.color.text));
        LinearLayout c = k.horizontal();
        c.setGravity(android.view.Gravity.CENTER_VERTICAL);
        c.setPadding(0, k.dp(16), 0, k.dp(16));
        dot = new View(act);
        c.addView(dot, new LinearLayout.LayoutParams(k.dp(16), k.dp(16)));
        conn = k.text("", Kit.BODY, R.color.dim);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(Kit.WRAP, Kit.WRAP);
        cp.setMarginStart(k.dp(16));
        c.addView(conn, cp);
        about.addView(c);
        about.addView(k.text(act.getString(R.string.settings_privacy), Kit.SUB, R.color.dim));

        LinearLayout right = k.vertical();
        right.addView(labels);
        right.addView(cpCard, gapTop());
        right.addView(about, gapTop());
        page.addView(columns(menu, right));
        return page;
    }

    @Override public void refresh(Snap s) {
        if (!built()) return;
        UiPrefs prefs = UiPrefs.get(act);
        boolean any = false;
        for (int i = 0; i < menuSwitches.size(); i++) {
            boolean on = prefs.shown(menuIds.get(i));
            k.check(menuSwitches.get(i), on);
            any |= !on;
        }
        Kit.shown(showAll, any);
        rootImport.refresh();
        Kit.shown(cpCard, dev.ex5.carkit.profiles.Profiles.installed());
        k.check(tags, prefs.tagsShown());
        if (s != null) {
            boolean ok = s.status.connected;
            Kit.put(conn, act.getString(ok ? R.string.car_connected : R.string.car_not_connected));
            if (!Boolean.valueOf(ok).equals(dot.getTag())) { dot.setTag(ok); dot.setBackground(k.oval(ok ? R.color.good : R.color.warn)); }     // (not a new drawing every second)
        }
    }
}
