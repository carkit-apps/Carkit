package dev.ex5.carkit.ui;

import android.app.Activity;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import dev.ex5.carkit.R;
import dev.ex5.carkit.core.AppLog;

/**
 * Activity log (0.7.0): the app's log, newest first, under day headers (Today, Yesterday). Each line has
 * its time, the page it belongs to as a small tag, and the text; problem lines get a warning sign. Filter chips
 * (All, Problems, one per page that has lines) pick what is listed. Nothing logged yet: an empty state.
 */
public final class ActivitySection extends Section {
    private static final int LINES = 150;
    /** The page names the chips show, in menu order; "Carkit" and unknown tags are only under All. */
    private static final String[] PAGES = { "Charging", "Android Auto", "Loudspeaker", "Lights", "Trip meter",
            "Car appearance", "Home Wi-Fi", "Home Assistant", "ADB" };

    private LinearLayout list, empty, card;
    private TextView count;
    private Kit.Chips chips;
    private String[] chipNames;
    private int filter = 0;
    private String newest = null;
    private int lastSize = -1;

    public ActivitySection(Activity act, Kit k, Host host) {
        super("activity", R.drawable.ic_activity, act.getString(R.string.nav_activity), act, k, host);
    }

    @Override protected View build() {
        LinearLayout page = page();
        card = k.card();
        card.setPadding(k.dp(44), k.dp(28), k.dp(44), k.dp(28));
        LinearLayout head = k.horizontal();
        TextView title = k.title(act.getString(R.string.activity_title), 38);
        head.addView(title, new LinearLayout.LayoutParams(0, Kit.WRAP, 1f));
        count = k.text("", Kit.SUB, R.color.dim);
        head.addView(count);
        head.setPadding(0, k.dp(8), 0, k.dp(20));
        card.addView(head);

        chipNames = new String[PAGES.length + 2];
        chipNames[0] = act.getString(R.string.activity_all);
        chipNames[1] = act.getString(R.string.activity_problems);
        System.arraycopy(PAGES, 0, chipNames, 2, PAGES.length);
        chips = k.chips(chipNames, (i, on) -> {
            filter = i;
            for (int j = 0; j < chipNames.length; j++) k.chip(chips, j, j == i);
            newest = null;
            refresh(null);
        });
        k.chip(chips, 0, true);
        chips.view.setPadding(0, 0, 0, k.dp(16));
        card.addView(chips.view);

        list = k.vertical();
        card.addView(list);
        page.addView(card);

        empty = k.vertical();
        empty.setGravity(Gravity.CENTER_HORIZONTAL);
        empty.setPadding(0, k.dp(120), 0, k.dp(120));
        empty.addView(k.icon(R.drawable.ic_activity, 96, R.color.faint));
        TextView et = k.title(act.getString(R.string.activity_empty), 34);
        et.setPadding(0, k.dp(24), 0, k.dp(8));
        empty.addView(et);
        empty.addView(k.text(act.getString(R.string.activity_empty_sub), Kit.BODY, R.color.dim));
        page.addView(empty);
        return page;
    }

    /** One parsed log line. */
    private static final class Line {
        String day = "", time = "", page = "", text;
        boolean problem;
    }

    private static Line parse(String raw) {
        Line l = new Line();
        l.text = raw;
        int bar = raw.indexOf(" | ");
        if (bar > 0 && raw.length() >= 19) {
            l.day = raw.substring(0, 10);
            l.time = raw.substring(11, 19);
            String text = raw.substring(bar + 3);
            int colon = text.indexOf(": ");
            if (colon > 0 && colon < 16 && text.substring(0, colon).indexOf(' ') < 0) {
                l.page = pageOf(text.substring(0, colon));
                text = text.substring(colon + 2);
            }
            l.text = text;
        }
        if (!l.text.isEmpty()) l.text = Character.toUpperCase(l.text.charAt(0)) + l.text.substring(1);
        l.problem = isProblem(raw);
        return l;
    }

    /** The log's tags shown as the page names. */
    static String pageOf(String tag) {
        switch (tag.toLowerCase(Locale.ROOT)) {
            case "charge": case "door": case "unlock": return "Charging";
            case "aa": case "aaunlock": return "Android Auto";
            case "wifi": return "Home Wi-Fi";
            case "ambient": case "night": return "Lights";
            case "trip": return "Trip meter";
            case "speaker": return "Loudspeaker";
            case "ha": return "Home Assistant";
            case "adb": case "rescue": return "ADB";
            case "look": return "Car appearance";
            case "app": return "Carkit";
            default: return tag;
        }
    }

    static boolean isProblem(String raw) {
        String l = raw.toLowerCase(Locale.ROOT);
        return raw.contains("WARNING") || raw.contains("NOT CONFIRMED") || raw.contains("STOPPED")
                || l.contains("failed") || l.contains("refused");
    }

    @Override public void refresh(Snap s) {
        if (!built()) return;
        List<String> raw = AppLog.recent(LINES);
        String last = raw.isEmpty() ? "" : raw.get(raw.size() - 1);
        if (last.equals(newest) && raw.size() == lastSize) return;
        newest = last;
        lastSize = raw.size();

        List<Line> lines = new ArrayList<>();
        Set<String> pages = new LinkedHashSet<>();
        boolean problems = false;
        for (int i = raw.size() - 1; i >= 0; i--) {
            Line l = parse(raw.get(i));
            lines.add(l);
            pages.add(l.page);
            problems |= l.problem;
        }
        Kit.shown(card, !lines.isEmpty());
        Kit.shown(empty, lines.isEmpty());
        Kit.put(count, act.getString(R.string.activity_count, lines.size()));
        // Only chips with entries are shown; a filter whose lines are gone falls back to All.
        Kit.shown(chips.chips[1], problems);
        for (int j = 0; j < PAGES.length; j++) Kit.shown(chips.chips[j + 2], pages.contains(PAGES[j]));
        if (filter > 0 && chips.chips[filter].getVisibility() != View.VISIBLE) {
            filter = 0;
            for (int j = 0; j < chipNames.length; j++) k.chip(chips, j, j == 0);
        }

        list.removeAllViews();
        String today = iso(0), yesterday = iso(-1), day = null;
        boolean firstInDay = true;
        for (Line l : lines) {
            if (filter == 1 && !l.problem) continue;
            if (filter >= 2 && !l.page.equals(chipNames[filter])) continue;
            if (!l.day.equals(day)) {
                day = l.day;
                String name = day.equals(today) ? act.getString(R.string.activity_today)
                        : day.equals(yesterday) ? act.getString(R.string.activity_yesterday) : shortDay(day);
                TextView h = k.text(name, 24, R.color.dim);
                h.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                h.setPadding(0, k.dp(list.getChildCount() == 0 ? 4 : 28), 0, k.dp(6));
                list.addView(h);
                firstInDay = true;
            }
            if (!firstInDay) list.addView(k.divider());
            list.addView(row(l));
            firstInDay = false;
        }
    }

    private View row(Line l) {
        LinearLayout row = k.horizontal();
        row.setGravity(Gravity.TOP);
        row.setPadding(0, k.dp(14), 0, k.dp(14));
        TextView time = k.text(l.time, 24, R.color.faint);
        time.setFontFeatureSettings("tnum");
        time.setPadding(0, k.dp(3), 0, 0);
        row.addView(time, new LinearLayout.LayoutParams(k.dp(140), Kit.WRAP));
        FrameLayout tagBox = new FrameLayout(act);
        if (!l.page.isEmpty()) {
            TextView tag = k.text(l.page, 21, R.color.dim);
            tag.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tag.setBackground(k.round(R.color.badge, 14));
            tag.setPadding(k.dp(14), k.dp(3), k.dp(14), k.dp(5));
            tag.setSingleLine(true);
            tagBox.addView(tag, new FrameLayout.LayoutParams(Kit.WRAP, Kit.WRAP));
        }
        row.addView(tagBox, new LinearLayout.LayoutParams(k.dp(230), Kit.WRAP));
        if (l.problem) {
            ImageView w = k.icon(R.drawable.ic_warning, 28, R.color.warn);
            LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(k.dp(28), k.dp(28));
            wp.setMarginEnd(k.dp(12));
            wp.topMargin = k.dp(3);
            row.addView(w, wp);
        }
        TextView text = k.text(l.text, 26, R.color.text);
        text.setLineSpacing(k.dp(4), 1f);
        row.addView(text, new LinearLayout.LayoutParams(0, Kit.WRAP, 1f));
        return row;
    }

    private static String iso(int addDays) {
        Calendar c = Calendar.getInstance();
        c.add(Calendar.DAY_OF_YEAR, addDays);
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(c.getTime());
    }

    private static String shortDay(String isoDay) {
        try {
            Date d = new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(isoDay);
            return new SimpleDateFormat("d MMM", Locale.US).format(d);
        } catch (java.text.ParseException e) {
            return isoDay;
        }
    }
}
