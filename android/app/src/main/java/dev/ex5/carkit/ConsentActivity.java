package dev.ex5.carkit;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;
import android.text.Html;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import dev.ex5.carkit.core.Consent;
import dev.ex5.carkit.ui.Kit;

/**
 * 0.10.1: the page before anything else (see Consent). A screen of its own, not a box over Carkit's: nothing behind it, no
 * way round it. "Accept and continue" works only once the box is ticked; "Close" and Back leave the app.
 */
public final class ConsentActivity extends Activity {
    private static final String NEXT = "next", TICKED = "ticked";
    private CheckBox tick;
    private int night;

    /** next: the start that was asked for, done after the yes. */
    static void ask(Context c, Intent next) {
        Intent i = new Intent(c, ConsentActivity.class);
        if (next != null) i.putExtra(NEXT, new Intent(next).setClass(c, MainActivity.class));
        if (!(c instanceof Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (Consent.accepted(this)) { finish(); return; }
        night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        Kit k = new Kit(this);

        LinearLayout page = k.vertical();
        page.setBackgroundColor(k.c(R.color.bg));
        page.setGravity(Gravity.CENTER);
        page.setPadding(k.dp(64), k.dp(48), k.dp(64), k.dp(48));
        LinearLayout card = k.vertical();
        card.setBackground(k.round(R.color.tile, 40));
        card.setPadding(k.dp(72), k.dp(56), k.dp(72), k.dp(56));
        int width = Math.min(k.dp(1720), getResources().getDisplayMetrics().widthPixels - k.dp(128));
        page.addView(card, new LinearLayout.LayoutParams(width, Kit.WRAP));

        LinearLayout head = k.horizontal();
        head.addView(k.icon(R.drawable.ic_warning, 72, R.color.warn));
        TextView title = k.title(getString(R.string.consent_title), 44);
        title.setMaxLines(2);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, Kit.WRAP, 1f);
        tp.setMarginStart(k.dp(32));
        head.addView(title, tp);
        card.addView(head);

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = k.vertical();
        for (int text : new int[] { R.string.consent_1, R.string.consent_2, R.string.consent_3, R.string.consent_4, R.string.consent_5 }) {
            TextView v = k.text(Html.fromHtml(getString(text), Html.FROM_HTML_MODE_LEGACY), 30, R.color.text);
            v.setLineSpacing(k.dp(8), 1f);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP);
            p.topMargin = k.dp(28);
            body.addView(v, p);
        }
        scroll.addView(body);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP, 1f);     // on a small screen this part gives way and scrolls
        sp.topMargin = k.dp(12);
        card.addView(scroll, sp);

        View line = new View(this);
        line.setBackgroundColor(k.c(R.color.line));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Kit.MATCH, k.dp(2));
        lp.topMargin = k.dp(48);
        card.addView(line, lp);

        tick = new CheckBox(this);
        tick.setText(R.string.consent_tick);
        tick.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 30);
        tick.setTextColor(k.c(R.color.text));
        tick.setLineSpacing(k.dp(6), 1f);
        tick.setMinHeight(k.dp(96));
        tick.setPadding(k.dp(24), k.dp(12), 0, k.dp(12));
        android.graphics.drawable.Drawable box = tick.getButtonDrawable();
        if (box != null) {      // Android's box is small for a car's screen: twice its size
            int side = k.dp(64);
            tick.setButtonDrawable(null);
            box = box.mutate();
            box.setBounds(0, 0, side, side);
            tick.setCompoundDrawablesRelative(box, null, null, null);
            tick.setCompoundDrawablePadding(k.dp(24));
            tick.setPadding(0, k.dp(12), 0, k.dp(12));
        }
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP);
        cp.topMargin = k.dp(20);
        card.addView(tick, cp);

        LinearLayout buttons = k.horizontal();
        buttons.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button close = button(k, R.string.consent_close, false, v -> leave());
        Button yes = button(k, R.string.consent_accept, true, v -> accept());
        buttons.addView(close, new LinearLayout.LayoutParams(Kit.WRAP, k.dp(96)));
        LinearLayout.LayoutParams yp = new LinearLayout.LayoutParams(Kit.WRAP, k.dp(96));
        yp.setMarginStart(k.dp(24));
        buttons.addView(yes, yp);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP);
        bp.topMargin = k.dp(20);
        card.addView(buttons, bp);

        tick.setChecked(state != null && state.getBoolean(TICKED));
        tick.setOnCheckedChangeListener((v, on) -> usable(yes, on));
        usable(yes, tick.isChecked());
        setContentView(page);
    }

    private static void usable(Button b, boolean on) {
        b.setEnabled(on);
        b.setAlpha(on ? 1f : 0.35f);
    }

    private Button button(Kit k, int text, boolean primary, View.OnClickListener click) {
        Button b = k.button(getString(text), primary, click);
        b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 30);
        b.setMinWidth(k.dp(260));
        b.setMinimumWidth(k.dp(260));
        b.setBackground(k.pressable(primary ? R.color.accent : R.color.badge, 48));
        return b;
    }

    private void accept() {
        if (!tick.isChecked()) return;
        Consent.accept(this, "on the screen");
        Intent next = getIntent().getParcelableExtra(NEXT);
        startActivity(next != null ? next : new Intent(this, MainActivity.class));
        finish();
    }

    private void leave() {
        moveTaskToBack(true);
        finish();
    }

    @Override public void onBackPressed() { leave(); }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (tick != null) out.putBoolean(TICKED, tick.isChecked());
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        if ((config.uiMode & Configuration.UI_MODE_NIGHT_MASK) != night) recreate();
    }
}
