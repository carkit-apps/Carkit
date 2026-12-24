package dev.ex5.carkit.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;
import java.util.function.Consumer;

import dev.ex5.carkit.R;

/**
 * Car appearance's own pieces of screen (until the redesign's Kit has them): colour swatches, single-choice chips
 * in a wrapping row, and dialogs in the screen's own style (a card, a big title, the Kit's buttons).
 */
final class LookViews {
    private final Activity act;
    private final Kit k;

    LookViews(Activity act, Kit k) { this.act = act; this.k = k; }

    // ------------------------------------------------------------------ a row that wraps

    /** Lays its children out left to right, starting a new line when one does not fit. */
    static final class Flow extends ViewGroup {
        private final int gapX, gapY;

        Flow(android.content.Context c, int gapX, int gapY) { super(c); this.gapX = gapX; this.gapY = gapY; }

        @Override protected void onMeasure(int wSpec, int hSpec) {
            int max = MeasureSpec.getSize(wSpec);
            if (MeasureSpec.getMode(wSpec) == MeasureSpec.UNSPECIFIED) max = Integer.MAX_VALUE;
            int x = 0, y = 0, line = 0, widest = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i);
                if (c.getVisibility() == GONE) continue;
                c.measure(MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                int w = c.getMeasuredWidth(), h = c.getMeasuredHeight();
                if (x > 0 && x + w > max) { x = 0; y += line + gapY; line = 0; }
                x += w + gapX;
                widest = Math.max(widest, x - gapX);
                line = Math.max(line, h);
            }
            setMeasuredDimension(MeasureSpec.getMode(wSpec) == MeasureSpec.EXACTLY ? max : widest, y + line);
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int max = r - l, x = 0, y = 0, line = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i);
                if (c.getVisibility() == GONE) continue;
                int w = c.getMeasuredWidth(), h = c.getMeasuredHeight();
                if (x > 0 && x + w > max) { x = 0; y += line + gapY; line = 0; }
                c.layout(x, y, x + w, y + h);
                x += w + gapX;
                line = Math.max(line, h);
            }
        }
    }

    // ------------------------------------------------------------------ chips

    /** A single-choice chip: 72 dp tall, 26 sp, filled blue when chosen. */
    TextView chip(String label, View.OnClickListener click) {
        TextView t = k.text(label, 26, R.color.text);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(k.dp(72));
        t.setPadding(k.dp(32), 0, k.dp(32), 0);
        t.setClickable(true);
        t.setFocusable(true);
        t.setOnClickListener(click);
        t.setLayoutParams(new ViewGroup.LayoutParams(Kit.WRAP, k.dp(72)));
        chosen(t, false);
        return t;
    }

    void chosen(TextView chip, boolean on) {
        if (Boolean.valueOf(on).equals(chip.getTag())) return;
        chip.setTag(on);
        chip.setTextColor(k.c(on ? R.color.on_accent : R.color.text));
        chip.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30808080), k.round(on ? R.color.accent : R.color.field, 36), k.round(R.color.text, 36)));
    }

    // ------------------------------------------------------------------ swatches

    /** A colour swatch: a 96 dp circle with its name under it; the chosen one has a 6 dp blue ring. */
    static final class Swatch {
        final LinearLayout view;
        final FrameLayout ring;
        final View dot;
        final TextView name;
        Boolean on;
        Swatch(LinearLayout v, FrameLayout r, View d, TextView n) { view = v; ring = r; dot = d; name = n; }
    }

    Swatch swatch(String name, int argb, boolean rainbow, View.OnClickListener click) {
        LinearLayout v = k.vertical();
        v.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout ring = new FrameLayout(act);
        View dot = new View(act);
        ring.addView(dot, new FrameLayout.LayoutParams(k.dp(96), k.dp(96), Gravity.CENTER));
        v.addView(ring, new LinearLayout.LayoutParams(k.dp(112), k.dp(112)));
        TextView n = k.line(name, Kit.SMALL, R.color.dim);
        n.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP);
        np.topMargin = k.dp(4);
        v.addView(n, np);
        v.setPadding(0, k.dp(4), 0, k.dp(8));
        v.setClickable(true);
        v.setFocusable(true);
        v.setOnClickListener(click);
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30808080), null, k.round(R.color.text, 24)));
        Swatch s = new Swatch(v, ring, dot, n);
        colour(s, argb, rainbow);
        chosen(s, false);
        return s;
    }

    /** The swatch's colour (rainbow: the colour wheel of "Custom…"). */
    void colour(Swatch s, int argb, boolean rainbow) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        if (rainbow) {
            g.setGradientType(GradientDrawable.SWEEP_GRADIENT);
            g.setColors(new int[] { 0xFFE53935, 0xFFFDD835, 0xFF43A047, 0xFF00ACC1, 0xFF1E88E5, 0xFF8E24AA, 0xFFE53935 });
        } else {
            g.setColor(argb);
        }
        g.setStroke(Math.max(1, k.dp(1.5f)), k.c(R.color.line));
        s.dot.setBackground(g);
    }

    void chosen(Swatch s, boolean on) {
        if (s.on != null && s.on == on) return;
        s.on = on;
        if (on) {
            GradientDrawable r = new GradientDrawable();
            r.setShape(GradientDrawable.OVAL);
            r.setColor(Color.TRANSPARENT);
            r.setStroke(k.dp(6), k.c(R.color.accent));
            s.ring.setBackground(r);
        } else {
            s.ring.setBackground(null);
        }
        k.tint(s.name, on ? R.color.text : R.color.dim);
    }

    // ------------------------------------------------------------------ dialogs

    /** A dialog in the screen's style: a card with a big title, the body, and buttons at the end. */
    final class Box {
        final Dialog dialog;
        final LinearLayout card, body, buttons;
        Box(Dialog d, LinearLayout c, LinearLayout b, LinearLayout bt) { dialog = d; card = c; body = b; buttons = bt; }

        Button button(String label, boolean primary, Runnable click) {
            Button b = k.button(label, primary, v -> { if (click != null) click.run(); });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Kit.WRAP, k.dp(88));
            p.setMarginStart(k.dp(20));
            buttons.addView(b, p);
            return b;
        }

        void show(int widthDp) {
            dialog.setContentView(card);
            Window w = dialog.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.setLayout(k.dp(widthDp), ViewGroup.LayoutParams.WRAP_CONTENT);
            }
            dialog.show();
        }
    }

    Box box(String title) {
        Dialog d = new Dialog(act);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = k.vertical();
        card.setBackground(k.round(R.color.tile, Kit.RADIUS));
        card.setPadding(k.dp(56), k.dp(48), k.dp(56), k.dp(40));
        TextView t = k.title(title, 36);
        card.addView(t);
        LinearLayout body = k.vertical();
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP);
        bp.topMargin = k.dp(20);
        card.addView(body, bp);
        LinearLayout buttons = k.horizontal();
        buttons.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams btp = new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP);
        btp.topMargin = k.dp(40);
        card.addView(buttons, btp);
        return new Box(d, card, body, buttons);
    }

    /** [Cancel] [ok]: ok runs only on its button. */
    void confirm(String title, String text, String ok, Runnable onOk) {
        Box b = box(title);
        TextView t = k.text(text, Kit.BODY, R.color.dim);
        t.setLineSpacing(k.dp(6), 1f);
        b.body.addView(t);
        b.button(act.getString(R.string.look_cancel), false, b.dialog::dismiss);
        b.button(ok, true, () -> { b.dialog.dismiss(); onOk.run(); });
        b.show(1000);
    }

    /** The colour dialog: a 12 x 6 grid of hues (across) and lightness (down), 96 dp cells, and a hex field. */
    void colourDialog(Integer current, Consumer<Integer> pick) {
        Box b = box(act.getString(R.string.look_custom_title));
        final int[] chosen = { current == null ? 0xC8141C : current };
        LinearLayout grid = k.vertical();
        final View[][] cells = new View[6][12];
        LinearLayout bottom = k.horizontal();
        final View sample = new View(act);
        final EditText hex = k.field(act.getString(R.string.look_custom_hex), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, 360);
        final TextView error = k.text("", Kit.SUB, R.color.warn);
        final Runnable[] mark = new Runnable[1];
        mark[0] = () -> {
            GradientDrawable g = k.round(R.color.tile, 24);
            g.setColor(0xFF000000 | chosen[0]);
            g.setStroke(Math.max(1, k.dp(1.5f)), k.c(R.color.line));
            sample.setBackground(g);
            for (int r = 0; r < 6; r++) for (int c = 0; c < 12; c++) cell(cells[r][c], gridColour(r, c), gridColour(r, c) == chosen[0]);
        };
        for (int r = 0; r < 6; r++) {
            LinearLayout row = k.horizontal();
            for (int c = 0; c < 12; c++) {
                final int rgb = gridColour(r, c);
                View cell = new View(act);
                cell.setClickable(true);
                cell.setOnClickListener(v -> {
                    chosen[0] = rgb;
                    hex.setText(String.format(Locale.ROOT, "#%06X", rgb));
                    error.setText("");
                    mark[0].run();
                });
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(k.dp(96), k.dp(96));
                p.setMargins(k.dp(3), k.dp(3), k.dp(3), k.dp(3));
                row.addView(cell, p);
                cells[r][c] = cell;
            }
            grid.addView(row);
        }
        b.body.addView(grid);
        bottom.addView(sample, new LinearLayout.LayoutParams(k.dp(96), k.dp(72)));
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(k.dp(360), Kit.WRAP);
        hp.setMarginStart(k.dp(24));
        bottom.addView(hex, hp);
        LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(0, Kit.WRAP, 1f);
        ep.setMarginStart(k.dp(24));
        bottom.addView(error, ep);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP);
        bp.topMargin = k.dp(28);
        b.body.addView(bottom, bp);
        hex.setText(String.format(Locale.ROOT, "#%06X", chosen[0]));
        hex.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int c, int d) { }
            @Override public void onTextChanged(CharSequence s, int a, int c, int d) { }
            @Override public void afterTextChanged(Editable s) {
                Integer v = parseHex(s.toString());
                if (v != null && v != chosen[0]) { chosen[0] = v; mark[0].run(); }
                if (v != null) error.setText("");
            }
        });
        mark[0].run();
        b.button(act.getString(R.string.look_cancel), false, b.dialog::dismiss);
        b.button(act.getString(R.string.look_custom_ok), true, () -> {
            Integer v = parseHex(hex.getText().toString());
            if (v == null) { error.setText(act.getString(R.string.look_custom_bad)); return; }
            b.dialog.dismiss();
            pick.accept(v);
        });
        b.show(12 * 102 + 112 + 40);
    }

    private void cell(View v, int rgb, boolean on) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(k.dp(20));
        g.setColor(0xFF000000 | rgb);
        if (on) {
            GradientDrawable ring = new GradientDrawable();
            ring.setCornerRadius(k.dp(20));
            ring.setColor(Color.TRANSPARENT);
            ring.setStroke(k.dp(6), k.c(R.color.accent));
            GradientDrawable inner = new GradientDrawable();
            inner.setCornerRadius(k.dp(14));
            inner.setColor(Color.TRANSPARENT);
            inner.setStroke(k.dp(3), k.c(R.color.tile));
            LayerDrawable l = new LayerDrawable(new android.graphics.drawable.Drawable[] { g, ring, inner });
            l.setLayerInset(2, k.dp(6), k.dp(6), k.dp(6), k.dp(6));
            v.setBackground(l);
        } else {
            v.setBackground(g);
        }
    }

    /** Row r (0 dark .. 5 light), column c (hue c * 30 degrees). */
    static int gridColour(int r, int c) {
        float[] hsl = { c * 30f, 0.78f, 0.22f + r * 0.11f };
        return hslToRgb(hsl[0], hsl[1], hsl[2]);
    }

    static int hslToRgb(float h, float s, float l) {
        float q = l < 0.5f ? l * (1 + s) : l + s - l * s, p = 2 * l - q;
        float hk = h / 360f;
        int r = Math.round(255 * hue(p, q, hk + 1f / 3)), g = Math.round(255 * hue(p, q, hk)), b = Math.round(255 * hue(p, q, hk - 1f / 3));
        return r << 16 | g << 8 | b;
    }

    private static float hue(float p, float q, float t) {
        if (t < 0) t += 1;
        if (t > 1) t -= 1;
        if (t < 1f / 6) return p + (q - p) * 6 * t;
        if (t < 1f / 2) return q;
        if (t < 2f / 3) return p + (q - p) * (2f / 3 - t) * 6;
        return p;
    }

    /** "#C8141C", "c8141c" -> 0xC8141C; null when not six hex digits. */
    static Integer parseHex(String s) {
        if (s == null) return null;
        s = s.trim();
        if (s.startsWith("#")) s = s.substring(1);
        if (!s.matches("[0-9A-Fa-f]{6}")) return null;
        return Integer.parseInt(s, 16);
    }

    static int dp(Activity a, float v) { return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, a.getResources().getDisplayMetrics())); }
}
