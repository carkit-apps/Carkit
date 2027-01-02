package dev.ex5.carkit;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

import dev.ex5.carkit.adb.AdbKeepModule;
import dev.ex5.carkit.core.CoreService;
import dev.ex5.carkit.ui.AaSection;
import dev.ex5.carkit.ui.ActivitySection;
import dev.ex5.carkit.ui.AdbSection;
import dev.ex5.carkit.ui.ChargeSection;
import dev.ex5.carkit.ui.HaSection;
import dev.ex5.carkit.ui.HomeWifiSection;
import dev.ex5.carkit.ui.Kit;
import dev.ex5.carkit.ui.LightsSection;
import dev.ex5.carkit.ui.LookSection;
import dev.ex5.carkit.ui.OverviewSection;
import dev.ex5.carkit.ui.Section;
import dev.ex5.carkit.ui.SettingsSection;
import dev.ex5.carkit.ui.Snap;
import dev.ex5.carkit.ui.SpeakerSection;
import dev.ex5.carkit.ui.TripSection;
import dev.ex5.carkit.ui.UiPrefs;

/**
 * The app's screen: a left rail with the pages and the page chosen there. 0.7.0: the menu is in groups (Overview |
 * Charging, Android Auto, Loudspeaker, Lights, Trip meter, Car appearance | Home Wi-Fi, Home Assistant | Activity
 * log, ADB access, Settings); Settings can hide pages from it (UiPrefs). Light by day and dark by night: it follows
 * the car's UI mode, and is built again when that changes.
 *
 * For the tests (over ADB): {@code am start -n dev.ex5.carkit/.MainActivity --es section adb --ez open true} opens a
 * section with every "About" and "How to fix" open.
 */
public final class MainActivity extends Activity implements Section.Host {
    public static final String EXTRA_SECTION = "section", EXTRA_OPEN = "open";
    private static final String STATE_SECTION = "section";
    /** The menu's groups, by page id: a divider goes between two groups that both show something. */
    private static final String[][] GROUPS = {
            { "overview" },
            { "charge", "aa", "speaker", "lights", "comfort", "trip", "look" },
            { "wifi", "ha" },
            { "activity", "adb", "settings" },
    };

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Kit k;
    private final List<Section> sections = new ArrayList<>();
    private final java.util.Map<String, View[]> railItems = new java.util.HashMap<>();   // { row, bar, icon, label }
    private Section current;
    private FrameLayout content;
    private ScrollView scroll;
    private TextView tvVhal;
    private View dotVhal;
    private int uiNight;
    private String lastError;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!dev.ex5.carkit.core.Consent.accepted(this)) {     // 0.10.1: the terms first; this screen starts again after the yes
            ConsentActivity.ask(this, getIntent());
            finish();
            return;
        }
        setContentView(R.layout.activity_main);
        uiNight = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        k = new Kit(this);
        content = findViewById(R.id.content);
        scroll = findViewById(R.id.scroll);
        tvVhal = findViewById(R.id.tv_vhal);
        dotVhal = findViewById(R.id.dot_vhal);

        sections.add(new OverviewSection(this, k, this));
        sections.add(new ChargeSection(this, k, this));
        sections.add(new AaSection(this, k, this));          // 0.7.0: split from "Wi-Fi & Android Auto"
        sections.add(new SpeakerSection(this, k, this));
        sections.add(new LightsSection(this, k, this));
        sections.add(new dev.ex5.carkit.ui.ComfortSection(this, k, this));      // 0.9.0
        sections.add(new TripSection(this, k, this));        // 0.11.5: in the public build too, the car follows it now
        sections.add(new LookSection(this, k, this));        // 0.7.0
        sections.add(new HomeWifiSection(this, k, this));
        sections.add(new HaSection(this, k, this));
        sections.add(new ActivitySection(this, k, this));
        sections.add(new AdbSection(this, k, this));
        sections.add(new SettingsSection(this, k, this));    // 0.7.0
        buildRail();

        String first = state != null ? state.getString(STATE_SECTION, "overview") : "overview";
        open(first);
        // Built again (day/night, or Android brought it back): the saved section wins over the intent it began with.
        if (state == null) handle(getIntent());
    }

    private Section byId(String id) {
        for (Section s : sections) if (s.id.equals(id)) return s;
        return null;
    }

    @Override public List<Section> all() {
        List<Section> out = new ArrayList<>();
        for (String[] group : GROUPS) for (String id : group) {
            Section s = byId(id);
            if (s != null) out.add(s);
        }
        return out;
    }

    @Override public List<Section> menu() {
        UiPrefs prefs = UiPrefs.get(this);
        List<Section> out = new ArrayList<>();
        for (String[] group : GROUPS) for (String id : group) {
            Section s = byId(id);
            if (s != null && prefs.shown(id)) out.add(s);
        }
        return out;
    }

    /** The rail: 88 dp rows (less when they would not all fit, see fitRail), a divider between groups that both show something. Built again when the menu changes. */
    private void buildRail() {
        LinearLayout nav = findViewById(R.id.nav);
        nav.removeAllViews();
        railItems.clear();
        UiPrefs prefs = UiPrefs.get(this);
        boolean any = false;
        for (String[] group : GROUPS) {
            boolean divided = false;
            for (String id : group) {
                Section s = byId(id);
                if (s == null || !prefs.shown(id)) continue;
                if (any && !divided) {
                    View d = new View(this);
                    d.setBackgroundColor(k.c(R.color.line));
                    LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(Kit.MATCH, Math.max(1, k.dp(1)));
                    dp.setMargins(k.dp(40), k.dp(12), k.dp(40), k.dp(12));
                    nav.addView(d, dp);
                }
                divided = true;
                any = true;
                nav.addView(railRow(s), new LinearLayout.LayoutParams(Kit.MATCH, k.dp(RAIL_ROW)));
            }
        }
        markRail();
        fitRail();
        View scroll = findViewById(R.id.rail_scroll);
        if (scroll.getTag() == null) {
            scroll.setTag(Boolean.TRUE);
            scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { if (b - t != ob - ot) v.post(this::fitRail); });
        }
    }

    private static final int RAIL_ROW = 88, RAIL_ROW_MIN = 76;

    /**
     * 0.9.2: every page of the menu in sight. With Comfort the 13th row, "Settings", was cut off on the car, whose own bars
     * leave less height than the emulator's. The rows give up a few dp each, down to RAIL_ROW_MIN; then the rail scrolls.
     */
    private void fitRail() {
        int room = findViewById(R.id.rail_scroll).getHeight(), rows = railItems.size(), max = k.dp(RAIL_ROW);
        if (room <= 0 || rows == 0) return;
        LinearLayout nav = findViewById(R.id.nav);
        int dividers = 0;
        for (int i = 0; i < nav.getChildCount(); i++) {
            LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) nav.getChildAt(i).getLayoutParams();
            if (!(nav.getChildAt(i) instanceof FrameLayout)) dividers += p.height + p.topMargin + p.bottomMargin;
        }
        int row = Math.max(k.dp(RAIL_ROW_MIN), Math.min(max, (room - dividers) / rows));
        for (View[] r : railItems.values()) {
            if (r[0].getLayoutParams().height == row) continue;
            r[0].getLayoutParams().height = row;
            r[0].requestLayout();
        }
    }

    private View railRow(Section s) {
        FrameLayout row = new FrameLayout(this);
        View bar = new View(this);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(k.c(R.color.accent));
        bg.setCornerRadii(new float[] { 0, 0, k.dp(6), k.dp(6), k.dp(6), k.dp(6), 0, 0 });
        bar.setBackground(bg);
        row.addView(bar, new FrameLayout.LayoutParams(k.dp(8), k.dp(60), Gravity.START | Gravity.CENTER_VERTICAL));
        LinearLayout inner = k.horizontal();
        inner.setPadding(k.dp(64), 0, k.dp(24), 0);
        ImageView icon = k.icon(s.icon, 48, R.color.icon);
        inner.addView(icon);
        TextView label = k.text(s.label, 30, R.color.text);
        label.setSingleLine(true);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Kit.WRAP, 1f);
        lp.setMarginStart(k.dp(36));
        inner.addView(label, lp);
        row.addView(inner, new FrameLayout.LayoutParams(Kit.MATCH, Kit.MATCH, Gravity.CENTER_VERTICAL));
        row.setOnClickListener(v -> open(s.id));
        row.setContentDescription(s.label);
        railItems.put(s.id, new View[] { row, bar, icon, label });
        return row;
    }

    private void markRail() {
        for (java.util.Map.Entry<String, View[]> e : railItems.entrySet()) {
            boolean on = current != null && current.id.equals(e.getKey());
            View[] r = e.getValue();
            // 0.8.3: the chosen page's row fades out to the right (as the car's own Settings rail)
            android.graphics.drawable.GradientDrawable sel = new android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[] { k.c(R.color.rail_selected), k.c(R.color.rail_selected), k.c(R.color.rail_selected) & 0x00FFFFFF });
            r[0].setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x30808080),
                    on ? sel : null, new android.graphics.drawable.ColorDrawable(0xFF000000)));
            r[1].setVisibility(on ? View.VISIBLE : View.INVISIBLE);
            ((ImageView) r[2]).setImageTintList(android.content.res.ColorStateList.valueOf(k.c(on ? R.color.accent : R.color.icon)));
            TextView label = (TextView) r[3];
            label.setTextColor(k.c(on ? R.color.accent : R.color.text));
            label.setTypeface(Typeface.create(on ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        }
    }

    @Override public void menuChanged() {
        buildRail();
        // A page hidden while open: Overview opens (Settings itself can never be hidden).
        if (current != null && !UiPrefs.get(this).shown(current.id)) open("overview");
    }

    @Override public void open(String id) { openAt(id, null); }

    @Override public void openAt(String id, String anchor) {
        Section next = byId(id);
        if (next == null) next = sections.get(0);
        if (next == current) { scrollTo(anchor); return; }
        if (current != null) {
            final Section to = next;
            if (!current.mayLeave(() -> show(to, anchor))) return;
        }
        show(next, anchor);
    }

    private void show(Section next, String anchor) {
        if (current != null && current != next) current.onLeave();
        current = next;
        content.removeAllViews();
        View v = next.view();
        if (v.getParent() != null) ((android.view.ViewGroup) v.getParent()).removeView(v);
        content.addView(v, new FrameLayout.LayoutParams(Kit.MATCH, Kit.WRAP));
        scroll.scrollTo(0, 0);
        markRail();
        refreshNow();
        if (anchor != null) scroll.post(() -> scrollTo(anchor));
    }

    private void scrollTo(String anchor) {
        View a = anchor == null || current == null ? null : current.anchor(anchor);
        if (a == null) { scroll.smoothScrollTo(0, 0); return; }
        int y = 0;
        for (View v = a; v != null && v != content; v = (View) v.getParent()) y += v.getTop();
        scroll.smoothScrollTo(0, Math.max(0, y - k.dp(24)));
    }

    @Override public void startForResult(Intent intent, int request) { startActivityForResult(intent, request); }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handle(intent);
    }

    /** The test hooks: which section, and every expander open. */
    private void handle(Intent i) {
        if (i == null) return;
        String section = i.getStringExtra(EXTRA_SECTION);
        if (section != null) open(section);
        if (i.hasExtra(EXTRA_OPEN) && current != null) current.openAll(i.getBooleanExtra(EXTRA_OPEN, false));
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (current != null) out.putString(STATE_SECTION, current.id);
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        // The car switched between day and night: the colours come from values / values-night, so build again.
        int night = config.uiMode & Configuration.UI_MODE_NIGHT_MASK;
        if (night != uiNight) recreate();
    }

    @Override public void onBackPressed() {
        if (current != null && !"overview".equals(current.id)) open("overview");
        else super.onBackPressed();
    }

    @Override protected void onResume() {
        super.onResume();
        // Starts the service if it is not running, and has ADB access look again: the permission may have been
        // given since, and the page says whether ADB's port answers.
        CoreService.start(this, new Intent(AdbKeepModule.ACTION_CHECK));
        CoreService.start(this, new Intent(dev.ex5.carkit.core.RootModule.ACTION_CHECK));     // 0.11.6: once per start, unless the car gave it
        CoreService.start(this, new Intent(dev.ex5.carkit.profiles.ProfilesModule.ACTION_LOOK));     // 0.10.0: back from Custom Profiles, perhaps
        ui.post(refresh);
    }

    @Override protected void onPause() {
        ui.removeCallbacks(refresh);
        // 0.6.0: a talk on the Loudspeaker ends when its page goes out of sight
        if (current != null) current.onLeave();
        super.onPause();
    }

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            refreshNow();
            ui.postDelayed(this, 1000);
        }
    };

    private void refreshNow() {
        if (current == null) return;
        Snap s = Snap.take(this, !"activity".equals(current.id));
        try {
            current.refresh(s);
        } catch (RuntimeException e) {
            String why = current.id + ": " + e;
            if (!why.equals(lastError)) dev.ex5.carkit.core.AppLog.write("app", "the screen could not show " + why);
            lastError = why;
        }
        boolean connected = s.status.connected;
        Kit.put(tvVhal, getString(connected ? R.string.car_connected : R.string.car_not_connected));
        dotVhal.setBackground(k.oval(connected ? R.color.good : R.color.warn));
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != SpeakerSection.REQUEST_MIC) return;
        boolean granted = results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
        dev.ex5.carkit.core.AppLog.write("speaker", "microphone permission " + (granted ? "given" : "refused") + " on the screen");
        for (Section s : sections) if (s instanceof SpeakerSection) ((SpeakerSection) s).onPermission(granted);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        for (Section s : sections) if (s.built()) s.onActivityResult(request, result, data);
    }
}
