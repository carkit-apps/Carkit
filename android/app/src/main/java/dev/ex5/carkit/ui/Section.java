package dev.ex5.carkit.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;

import java.util.ArrayList;
import java.util.List;

import dev.ex5.carkit.R;
import dev.ex5.carkit.core.CoreService;

/** One page of the screen, opened from the left rail. Built once; refreshed every second while it is in front. */
public abstract class Section {
    /** What a section may ask of the screen around it. */
    public interface Host {
        void open(String section);
        /** Opens a page scrolled to one of its parts (Section.anchor). */
        void openAt(String section, String anchor);
        void startForResult(Intent intent, int request);
        /** The pages in the menu, in menu order (hidden ones left out). */
        List<Section> menu();
        /** Every page in menu order, hidden ones included (for Settings). */
        List<Section> all();
        /** The menu changed (Settings hid or showed a page). */
        void menuChanged();
    }

    public final String id;
    public final int icon;
    public final String label;
    protected final Activity act;
    protected final Kit k;
    protected final Host host;
    private View view;
    private final List<Kit.Expander> expanders = new ArrayList<>();

    protected Section(String id, int icon, String label, Activity act, Kit k, Host host) {
        this.id = id; this.icon = icon; this.label = label; this.act = act; this.k = k; this.host = host;
    }

    public final View view() {
        if (view == null) view = build();
        return view;
    }

    public boolean built() { return view != null; }

    protected abstract View build();

    public abstract void refresh(Snap s);

    /** Whether the page wants the whole height (no scrolling of its own content by the screen). */
    public boolean fillsHeight() { return false; }

    /** A part of the page another page can link to (Host.openAt), or null when the page has no such part. */
    public View anchor(String name) { return null; }

    /**
     * Before the page is left: true = go. A page with unsaved changes asks first and answers false; it then calls
     * proceed.run() once the person chose (save or discard).
     */
    public boolean mayLeave(Runnable proceed) { return true; }

    public void onActivityResult(int request, int result, Intent data) { }

    /** The page goes out of sight: another page was opened, or the screen was left (pause). */
    public void onLeave() { }

    /** Opens or closes every "About" and "How to fix" of this page (the tests read them all). */
    public void openAll(boolean on) { for (Kit.Expander e : expanders) e.open(on); }

    protected Kit.Expander track(Kit.Expander e) { expanders.add(e); return e; }

    protected Kit.Problem track(Kit.Problem p) { expanders.add(p.fix); return p; }

    /** The "About" at the end of a page: details as they are now (may be null), then the explanation. */
    protected Kit.Expander about(LinearLayout parent, String... paragraphs) {
        Kit.Expander e = track(k.expander(R.drawable.ic_info, act.getString(R.string.about), R.color.accent));
        for (String p : paragraphs) e.body.addView(k.paragraph(p));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP);
        lp.topMargin = k.dp(12);
        parent.addView(e.view, lp);
        return e;
    }

    /** "Technical details" under the About: the live values and the long explanation, closed by default. */
    protected Kit.Expander details(LinearLayout parent, String... paragraphs) {
        Kit.Expander e = track(k.expander(R.drawable.ic_adb, act.getString(R.string.technical_details), R.color.dim));
        for (String p : paragraphs) e.body.addView(k.paragraph(p));
        parent.addView(e.view, new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP));
        return e;
    }

    protected void tell(String action) { CoreService.start(act, new Intent(action)); }

    protected void hideKeyboard(EditText e) {
        e.clearFocus();
        ((InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(e.getWindowToken(), 0);
    }

    /** A page: a vertical column with the standard gaps. */
    protected LinearLayout page() {
        LinearLayout l = k.vertical();
        l.setPadding(0, 0, 0, k.dp(48));
        return l;
    }

    protected LinearLayout.LayoutParams gapTop() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP);
        p.topMargin = k.dp(Kit.GAP);
        return p;
    }

    /** Two cards side by side, the same height. */
    protected LinearLayout columns(View left, View right) {
        LinearLayout row = k.horizontal();
        row.setGravity(android.view.Gravity.TOP);
        LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(0, Kit.MATCH, 1f);
        LinearLayout.LayoutParams b = new LinearLayout.LayoutParams(0, Kit.MATCH, 1f);
        b.setMarginStart(k.dp(Kit.GAP));
        row.addView(left, a);
        row.addView(right, b);
        return row;
    }

    protected static String userCmd(String permission) {
        return "adb shell pm grant --user " + (android.os.Process.myUid() / 100000) + " dev.ex5.carkit android.permission." + permission;
    }
}
