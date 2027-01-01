package dev.ex5.carkit.ui;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 0.7.0: the screen's own preferences ("ui"): which menu items are hidden (a comma list of ids, key "menu.hidden";
 * Overview and Settings are never in it) and whether the "Not tested yet" tags are shown.
 * Hiding a page hides it from the menu and Overview only: its function keeps working.
 */
public final class UiPrefs {
    public static final String FILE = "ui", HIDDEN = "menu.hidden", TAGS = "tags.shown";

    private final SharedPreferences prefs;

    private UiPrefs(Context ctx) { prefs = ctx.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE); }

    public static UiPrefs get(Context ctx) { return new UiPrefs(ctx); }

    public static boolean hideable(String id) { return !"overview".equals(id) && !"settings".equals(id); }

    public Set<String> hidden() {
        Set<String> out = new LinkedHashSet<>();
        for (String s : prefs.getString(HIDDEN, "").split(",")) {
            String id = s.trim();
            if (!id.isEmpty() && hideable(id)) out.add(id);
        }
        return out;
    }

    public boolean shown(String id) { return !hidden().contains(id); }

    public void setShown(String id, boolean shown) {
        if (!hideable(id)) return;
        Set<String> h = hidden();
        if (shown) h.remove(id); else h.add(id);
        prefs.edit().putString(HIDDEN, String.join(",", h)).apply();
    }

    public void showAll() { prefs.edit().remove(HIDDEN).apply(); }

    public boolean tagsShown() { return prefs.getBoolean(TAGS, true); }

    public void setTagsShown(boolean on) { prefs.edit().putBoolean(TAGS, on).apply(); }
}
