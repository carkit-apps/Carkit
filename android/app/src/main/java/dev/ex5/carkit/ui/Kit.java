package dev.ex5.carkit.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;

import java.util.function.Consumer;

import dev.ex5.carkit.R;

/**
 * The screen's building blocks: tiles, rows, the car's switch, sliders (0.8.3, no more steppers), fields, buttons, the "About" expander and the
 * problem line. One place for sizes and colours, so every section looks the same. The head unit shows 2560x1600 at
 * 160 dpi: one dp is one pixel, and everything is sized for a touch at arm's length.
 *
 * Colours come from @color, which has a day set (values) and a night set (values-night): the activity is
 * recreated when the car switches between them.
 */
public final class Kit {
    public static final float TITLE = 34, BODY = 30, SUB = 25, SMALL = 22;
    public static final int RADIUS = 32, ROW_H = 124, GAP = 32;

    public final Context ctx;
    /** True while the screen sets a switch to the saved value: its listener must not act on that. */
    private boolean binding;

    public Kit(Context ctx) { this.ctx = ctx; }

    public int dp(float v) { return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.getResources().getDisplayMetrics())); }
    public int c(int res) { return ctx.getColor(res); }
    public String s(int res) { return ctx.getString(res); }

    // ---- text

    public TextView text(CharSequence t, float sp, int color) {
        TextView v = new TextView(ctx);
        v.setText(t);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTextColor(c(color));
        v.setIncludeFontPadding(true);
        return v;
    }

    public TextView title(CharSequence t, float sp) {
        TextView v = text(t, sp, R.color.text);
        v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return v;
    }

    public TextView line(CharSequence t, float sp, int color) {
        TextView v = text(t, sp, color);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        return v;
    }

    /** Sets the text only when it changed (the screen is refreshed every second). */
    public static void put(TextView v, CharSequence t) {
        if (!TextUtils.equals(t, v.getText())) v.setText(t);
    }

    public void tint(TextView v, int color) {
        int col = c(color);
        if (v.getCurrentTextColor() != col) v.setTextColor(col);
    }

    public static void shown(View v, boolean on) {
        int vis = on ? View.VISIBLE : View.GONE;
        if (v.getVisibility() != vis) v.setVisibility(vis);
    }

    // ---- shapes

    public GradientDrawable round(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(c(color));
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    public GradientDrawable oval(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(c(color));
        return g;
    }

    /** A background that answers a touch: the colour with a ripple inside the same rounded shape. */
    public Drawable pressable(int color, float radiusDp) {
        return new RippleDrawable(ColorStateList.valueOf(0x30808080), round(color, radiusDp), round(R.color.text, radiusDp));
    }

    public Drawable pressableOval(int color) {
        return new RippleDrawable(ColorStateList.valueOf(0x30808080), oval(color), oval(R.color.text));
    }

    public LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }
    public LinearLayout.LayoutParams lpw(float weight) { return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight); }
    public static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    public LinearLayout vertical() {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public LinearLayout horizontal() {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setBaselineAligned(false);
        return l;
    }

    public View space(int w, int h) {
        View v = new View(ctx);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(w), dp(h)));
        return v;
    }

    /** A rounded tile on the grey surface: near white by day, clearly lighter than the night surface, a soft shadow. */
    public LinearLayout card() {
        LinearLayout l = vertical();
        raised(l, RADIUS);
        l.setPadding(dp(44), dp(28), dp(44), dp(28));
        return l;
    }

    /** 0.8.3: a card's surface and its soft shadow (as Custom Profiles' cards). */
    public void raised(View v, float radiusDp) {
        v.setBackground(round(R.color.tile, radiusDp));
        shadow(v, 3);
    }

    public void shadow(View v, float elevationDp) {
        v.setElevation(dp(elevationDp));
        v.setOutlineAmbientShadowColor(c(R.color.shadow));
        v.setOutlineSpotShadowColor(c(R.color.shadow));
    }

    /** A card with a small grey heading. */
    public LinearLayout card(String heading) {
        LinearLayout l = card();
        if (heading != null) {
            TextView h = text(heading, SUB, R.color.dim);
            h.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            h.setLetterSpacing(0.02f);
            h.setPadding(0, dp(10), 0, dp(10));
            l.addView(h);
        }
        return l;
    }

    public View divider() {
        View v = new View(ctx);
        v.setBackgroundColor(c(R.color.line));
        v.setLayoutParams(new LinearLayout.LayoutParams(MATCH, Math.max(1, dp(1.5f))));
        return v;
    }

    // ---- icons and badges

    public ImageView icon(int drawable, int sizeDp, int color) {
        ImageView i = new ImageView(ctx);
        i.setImageResource(drawable);
        i.setImageTintList(ColorStateList.valueOf(c(color)));
        i.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return i;
    }

    public void tintIcon(ImageView i, int color) {
        ColorStateList want = ColorStateList.valueOf(c(color));
        if (i.getImageTintList() == null || i.getImageTintList().getDefaultColor() != want.getDefaultColor()) i.setImageTintList(want);
    }

    /** A round icon badge: grey, or filled blue when the function is on. */
    public static final class Badge {
        public final FrameLayout view;
        final ImageView icon;
        Boolean active;
        int fill = -1;
        Badge(FrameLayout v, ImageView i) { view = v; icon = i; }
    }

    public Badge badge(int drawable, int sizeDp) {
        FrameLayout f = new FrameLayout(ctx);
        ImageView i = new ImageView(ctx);
        i.setImageResource(drawable);
        int inner = Math.round(sizeDp * 0.5f);
        f.addView(i, new FrameLayout.LayoutParams(dp(inner), dp(inner), Gravity.CENTER));
        f.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        Badge b = new Badge(f, i);
        setBadge(b, false);
        return b;
    }

    public void setBadge(Badge b, boolean active) { setBadgeFill(b, active ? R.color.accent : 0); }

    /** 0.8.3: the chip's colour says the state: blue = on, green = charging, amber = needs a look, grey (0) = off. */
    public void setBadgeFill(Badge b, int fill) {
        if (b.fill == fill && b.active != null) return;
        b.fill = fill;
        b.active = fill != 0;
        b.view.setBackground(oval(fill != 0 ? fill : R.color.badge));
        b.icon.setImageTintList(ColorStateList.valueOf(c(fill != 0 ? R.color.on_accent : R.color.icon)));
    }

    /** The fill for a state: warn/bad amber or red, on blue (or green while charging), off grey. */
    public static int fillFor(State st, boolean charging) {
        if (st.tone == WARN) return R.color.warn_fill;
        if (st.tone == BAD) return R.color.bad;
        if (!st.on) return 0;
        return charging ? R.color.good_fill : R.color.accent;
    }

    // ---- controls

    /**
     * The switch, as the car's own (0.8.3): Flyme's AutoSettings draws a 104 x 56 px track with 6 px corners and a
     * 24 x 40 px upright thumb 8 px in from the edge (fa_switch_track_on/off, fa_switch_thumb, dimens at w2560dp);
     * blue when on, grey when off, in the car's own day and night colours. At 160 dpi a dp is a pixel.
     */
    public Switch toggle(Consumer<Boolean> onChange) {
        Switch s = new Switch(ctx);
        StateListDrawable track = new StateListDrawable();
        track.addState(new int[] { android.R.attr.state_checked }, sized(round(R.color.switch_on, 6), 104, 56));
        track.addState(new int[0], sized(round(R.color.track_off, 6), 104, 56));
        StateListDrawable thumb = new StateListDrawable();
        // (a layer, not an InsetDrawable: Switch takes an InsetDrawable's insets as optical insets and shrinks the track by them)
        thumb.addState(new int[] { android.R.attr.state_checked }, inset(sized(round(R.color.thumb_on, 4), 24, 40), 8));
        thumb.addState(new int[0], inset(sized(round(R.color.thumb_off, 4), 24, 40), 8));
        s.setTrackDrawable(track);
        s.setThumbDrawable(thumb);
        s.setSwitchMinWidth(dp(104));
        s.setShowText(false);
        s.setText("");
        s.setMinHeight(dp(72));
        s.setOnCheckedChangeListener((CompoundButton b, boolean on) -> { if (!binding) onChange.accept(on); });
        return s;
    }

    private Drawable inset(Drawable d, int dpAll) {
        android.graphics.drawable.LayerDrawable l = new android.graphics.drawable.LayerDrawable(new Drawable[] { d });
        int i = dp(dpAll);
        l.setLayerInset(0, i, i, i, i);
        return l;
    }

    private GradientDrawable sized(GradientDrawable g, int w, int h) {
        g.setSize(dp(w), dp(h));
        return g;
    }

    /** Sets a switch to the saved value without its listener acting. */
    public void check(CompoundButton s, boolean on) {
        if (s.isChecked() == on) return;
        binding = true;
        try { s.setChecked(on); } finally { binding = false; }
    }

    public void checkRadio(RadioGroup g, int id) {
        if (g.getCheckedRadioButtonId() == id) return;
        binding = true;
        try { g.check(id); } finally { binding = false; }
    }

    public boolean binding() { return binding; }

    // ---- 0.8.3: the slider row, in place of every [-] value [+]

    /** A setting with a range: its title and note, the value on the right of the title (accent, live while dragging), the slider under them at the row's full width. */
    public static final class SliderRow {
        public final LinearLayout view;
        public final Row row;
        public final Slider bar;
        public final TextView value;
        final java.util.function.IntFunction<String> format;
        /** true: the setting is written at each step while dragging, not only when the finger lifts (the Loudspeaker's volume, heard while talking). */
        public boolean live;
        SliderRow(LinearLayout v, Row r, Slider b, TextView t, java.util.function.IntFunction<String> f) { view = v; row = r; bar = b; value = t; format = f; }
    }

    /** child: the smaller type of a sub-setting. set gets the value when the finger lifts (never while binding). */
    public SliderRow slider(String title, String sub, boolean child, Slider bar, java.util.function.IntFunction<String> format, java.util.function.IntConsumer set) {
        TextView v = title("", child ? 30 : 32);
        v.setTextColor(c(R.color.accent));
        v.setSingleLine(true);
        v.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Row r = child ? child(title, sub, v) : row(title, sub, v);
        r.view.setMinimumHeight(0);
        r.view.setPadding(0, dp(child ? 14 : 18), 0, dp(6));
        bar.setContentDescription(title);
        LinearLayout box = vertical();
        box.addView(r.view, new LinearLayout.LayoutParams(MATCH, WRAP));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(MATCH, WRAP);
        bp.bottomMargin = dp(child ? 10 : 14);
        box.addView(bar, bp);
        SliderRow sr = new SliderRow(box, r, bar, v, format);
        bar.listen(x -> { put(v, format.apply(x)); if (sr.live && !binding) set.accept(x); }, x -> { put(v, format.apply(x)); if (!binding) set.accept(x); });
        return sr;
    }

    public Slider bar() { return new Slider(ctx, this); }

    /** Shows the saved value (left alone while a finger is on the slider). */
    public void slide(SliderRow s, int value) {
        if (s.bar.dragging()) return;
        s.bar.show(value);
        put(s.value, s.format.apply(value));
    }

    public Button button(String label, boolean primary, View.OnClickListener click) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setTextColor(c(primary ? R.color.on_accent : R.color.text));
        b.setBackground(pressable(primary ? R.color.accent : R.color.badge, 44));
        b.setStateListAnimator(null);
        b.setElevation(0);
        b.setMinHeight(dp(88));
        b.setMinimumHeight(dp(88));
        b.setMinWidth(dp(150));
        b.setMinimumWidth(dp(150));
        b.setPadding(dp(40), 0, dp(40), 0);
        b.setOnClickListener(click);
        b.setLayoutParams(new LinearLayout.LayoutParams(WRAP, dp(88)));
        return b;
    }

    /** A filled, rounded text field. */
    public EditText field(String hint, int inputType, int widthDp) {
        EditText e = new EditText(ctx);
        e.setHint(hint);
        e.setInputType(inputType);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        e.setTextColor(c(R.color.text));
        e.setHintTextColor(c(R.color.faint));
        e.setSingleLine((inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0);
        StateListDrawable bg = new StateListDrawable();
        GradientDrawable focused = round(R.color.field, 22);
        focused.setStroke(dp(3), c(R.color.accent));
        bg.addState(new int[] { android.R.attr.state_focused }, focused);
        bg.addState(new int[0], round(R.color.field, 22));
        e.setBackground(bg);
        e.setPadding(dp(28), dp(14), dp(28), dp(14));
        e.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        e.setMinHeight(dp(88));
        e.setLayoutParams(new LinearLayout.LayoutParams(widthDp > 0 ? dp(widthDp) : MATCH, WRAP));
        return e;
    }

    /**
     * A choice of a few, as one rounded bar (0.8.3, as Custom Profiles' Off | Auto | On): a grey pill, the chosen part
     * a raised white pill with a fine outline, its text dark and medium; the others dim.
     */
    public RadioGroup segments(String[] labels, int[] ids) {
        RadioGroup g = new RadioGroup(ctx);
        g.setOrientation(RadioGroup.HORIZONTAL);
        g.setBackground(round(R.color.field, 44));
        int pad = dp(6);
        g.setPadding(pad, pad, pad, pad);
        g.setClipToPadding(false);
        for (int i = 0; i < labels.length; i++) {
            RadioButton r = new RadioButton(ctx);
            r.setId(ids[i]);
            r.setText(labels[i]);
            r.setButtonDrawable(null);
            r.setGravity(Gravity.CENTER);
            r.setTextSize(TypedValue.COMPLEX_UNIT_SP, 27);
            r.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            r.setTextColor(new ColorStateList(new int[][] { { android.R.attr.state_checked }, {} }, new int[] { c(R.color.text), c(R.color.dim) }));
            StateListDrawable bg = new StateListDrawable();
            GradientDrawable chosen = round(R.color.seg_selected, 38);
            chosen.setStroke(Math.max(1, dp(1.5f)), c(R.color.seg_stroke));
            bg.addState(new int[] { android.R.attr.state_checked }, chosen);
            bg.addState(new int[0], new RippleDrawable(ColorStateList.valueOf(0x30808080), null, round(R.color.text, 38)));
            r.setBackground(bg);
            r.setPadding(dp(30), 0, dp(30), 0);
            r.setMinHeight(dp(80));
            r.setOutlineAmbientShadowColor(c(R.color.shadow));
            r.setOutlineSpotShadowColor(c(R.color.shadow));
            r.setOnCheckedChangeListener((CompoundButton x, boolean on) -> x.setElevation(on ? dp(2) : 0));
            g.addView(r, new RadioGroup.LayoutParams(0, dp(80), 1f));
        }
        return g;
    }

    public void onSegment(RadioGroup g, Consumer<Integer> pick) {
        g.setOnCheckedChangeListener((RadioGroup gr, int id) -> { if (!binding) pick.accept(id); });
    }

    // ---- rows

    /** A settings row: a title with a one-line note under it, and the control at the end. */
    public static final class Row {
        public final LinearLayout view;
        public final TextView title, sub;
        /** The title and what may follow it on its line (the "Not tested yet" tag). */
        public Flow titleLine;
        Row(LinearLayout v, TextView t, TextView s) { view = v; title = t; sub = s; }
    }

    public Row row(String title, String sub, View control) {
        LinearLayout l = horizontal();
        l.setMinimumHeight(dp(ROW_H));
        l.setPadding(0, dp(16), 0, dp(16));
        LinearLayout texts = vertical();
        // 0.7.0: the title and its tag flow: a tag that does not fit after a long title goes under it, whole.
        Flow line = new Flow(ctx, dp(18), dp(8));
        TextView t = text(title, BODY, R.color.text);
        line.addView(t, new ViewGroup.LayoutParams(WRAP, WRAP));
        TextView s = text(sub == null ? "" : sub, SUB, R.color.dim);
        s.setPadding(0, dp(4), 0, 0);
        texts.addView(line);
        texts.addView(s);
        shown(s, sub != null);
        l.addView(texts, new LinearLayout.LayoutParams(0, WRAP, 1f));
        if (control != null) {
            LinearLayout.LayoutParams p = control.getLayoutParams() instanceof LinearLayout.LayoutParams
                    ? (LinearLayout.LayoutParams) control.getLayoutParams() : new LinearLayout.LayoutParams(WRAP, WRAP);
            p.setMarginStart(dp(28));
            p.gravity = Gravity.CENTER_VERTICAL;
            l.addView(control, p);
            if (control instanceof CompoundButton) wholeRow(l, (CompoundButton) control, title);
        }
        Row r = new Row(l, t, s);
        r.titleLine = line;
        return r;
    }

    /** 0.7.0: a touch anywhere on the row toggles its switch; the ripple covers the whole row. */
    public void wholeRow(View row, CompoundButton sw, String title) {
        sw.setContentDescription(title);
        row.setClickable(true);
        row.setFocusable(true);
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30808080), null, round(R.color.text, 20)));
        // (0.11.6: a switch the car's software does not allow says why)
        row.setOnClickListener(v -> { if (sw.isEnabled()) sw.toggle(); else if (dev.ex5.carkit.core.Root.refused() && !sw.isClickable() && ctx instanceof android.app.Activity) NeedsRoot.explain((android.app.Activity) ctx, this); });
    }

    /** Sets a row's note; an empty one hides it. */
    public void sub(Row r, CharSequence text, int color) {
        put(r.sub, text);
        tint(r.sub, color);
        shown(r.sub, text != null && text.length() > 0);
    }

    /** Adds rows to a card with thin lines between them. */
    public void rows(LinearLayout card, View... rows) {
        boolean first = true;
        for (View r : rows) {
            if (!first) card.addView(divider());
            card.addView(r);
            first = false;
        }
    }

    // ---- the hero header of a section: badge, title, state line, and its main switch

    public static final class Hero {
        public final LinearLayout view;
        public final Badge badge;
        public final TextView title, state;
        /** 0.8.3: where a page's key figures go (Hero.figure), between the title and the control. */
        LinearLayout figures;
        Hero(LinearLayout v, Badge b, TextView t, TextView s) { view = v; badge = b; title = t; state = s; }
    }

    /** The page's status card (0.8.3, as Custom Profiles' top card): its icon chip, name and state, key figures, and its main control. */
    public Hero hero(int icon, String title, View control) {
        LinearLayout l = horizontal();
        raised(l, 40);
        l.setPadding(dp(40), dp(36), dp(48), dp(36));
        l.setMinimumHeight(dp(184));
        Badge b = badge(icon, 112);
        l.addView(b.view);
        LinearLayout texts = vertical();
        TextView t = title(title, 42);
        TextView s = text("", BODY, R.color.dim);
        s.setPadding(0, dp(6), 0, 0);
        texts.addView(t);
        texts.addView(s);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        tp.setMarginStart(dp(36));
        l.addView(texts, tp);
        LinearLayout figs = horizontal();
        l.addView(figs, new LinearLayout.LayoutParams(WRAP, WRAP));
        if (control != null) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(WRAP, WRAP);
            p.setMarginStart(dp(32));
            l.addView(control, p);
        }
        Hero h = new Hero(l, b, t, s);
        h.figures = figs;
        return h;
    }

    /** A key figure in a status card: a big value over a small label, a thin line before it. Returns the value. */
    public TextView figure(Hero h, String label) {
        LinearLayout col = vertical();
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView v = text("–", 44, R.color.text);
        v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        v.setSingleLine(true);
        v.setIncludeFontPadding(false);
        TextView l = text(label, SUB, R.color.dim);
        l.setSingleLine(true);
        l.setPadding(0, dp(8), 0, 0);
        // its own width: with MATCH_PARENT (the default here) a text that grows after the first layout is cut off
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(WRAP, WRAP);
        vp.gravity = Gravity.START;
        col.addView(v, vp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, WRAP);     // (0.10.0: the label too: "Sunset today" was cut off)
        lp.gravity = Gravity.START;
        col.addView(l, lp);
        View sep = new View(ctx);
        sep.setBackgroundColor(c(R.color.line));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(Math.max(1, dp(2)), dp(88));
        sp.setMarginStart(dp(40));
        h.figures.addView(sep, sp);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(WRAP, WRAP);
        cp.setMarginStart(dp(40));
        cp.setMarginEnd(dp(8));
        h.figures.addView(col, cp);
        return v;
    }

    /** The top of a card that holds a whole function: its badge, its name and its state, no background of its own. */
    public Hero head(int icon, String title) {
        LinearLayout l = horizontal();
        l.setPadding(0, dp(16), 0, dp(20));
        Badge b = badge(icon, 96);
        l.addView(b.view);
        LinearLayout texts = vertical();
        TextView t = title(title, 36);
        TextView s = text("", SUB + 1, R.color.dim);
        s.setPadding(0, dp(4), 0, 0);
        texts.addView(t);
        texts.addView(s);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        tp.setMarginStart(dp(28));
        l.addView(texts, tp);
        return new Hero(l, b, t, s);
    }

    public void hero(Hero h, State st) {
        setBadgeFill(h.badge, fillFor(st, false));
        put(h.state, st.text);
        tint(h.state, toneColor(st.tone));
    }

    /** 0.8.7: a small padlock before a status line, in its colour (an encrypted connection). */
    public void lock(TextView v, boolean on) {
        boolean has = v.getCompoundDrawablesRelative()[0] != null;
        if (on) v.setCompoundDrawableTintList(ColorStateList.valueOf(v.getCurrentTextColor()));
        if (on == has) return;
        Drawable d = on ? ctx.getDrawable(R.drawable.ic_lock) : null;
        if (d != null) d.setBounds(0, 0, dp(32), dp(32));
        v.setCompoundDrawablesRelative(d, null, null, null);
        v.setCompoundDrawablePadding(on ? dp(10) : 0);
    }

    /** good / neutral / warn / bad, for a state line. */
    public static final int GOOD = 0, NEUTRAL = 1, WARN = 2, BAD = 3;

    public int toneColor(int tone) {
        switch (tone) {
            case GOOD: return R.color.good;
            case WARN: return R.color.warn;
            case BAD: return R.color.bad;
            default: return R.color.dim;
        }
    }

    // ---- the expander ("About", "How to fix") and the problem line

    public static final class Expander {
        public final LinearLayout view;
        public final LinearLayout body;
        final ImageView chevron;
        final TextView label;
        Expander(LinearLayout v, LinearLayout b, ImageView c, TextView l) { view = v; body = b; chevron = c; label = l; }
        public void open(boolean on) {
            shown(body, on);
            chevron.setRotation(on ? 180 : 0);
        }
        public boolean isOpen() { return body.getVisibility() == View.VISIBLE; }
    }

    public Expander expander(int icon, String label, int color) {
        LinearLayout v = vertical();
        LinearLayout head = horizontal();
        head.setMinimumHeight(dp(84));
        head.setPadding(dp(8), 0, dp(20), 0);
        head.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30808080), null, round(R.color.text, 42)));
        ImageView i = icon(icon, 34, color);
        TextView l = text(label, 27, color);
        l.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        ImageView ch = icon(R.drawable.ic_chevron_down, 30, color);
        head.addView(i);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, WRAP);
        lp.setMarginStart(dp(14));
        lp.setMarginEnd(dp(8));
        head.addView(l, lp);
        head.addView(ch);
        v.addView(head, new LinearLayout.LayoutParams(WRAP, WRAP));
        LinearLayout body = vertical();
        body.setPadding(dp(8), dp(4), 0, dp(12));
        v.addView(body);
        Expander e = new Expander(v, body, ch, l);
        e.open(false);
        head.setOnClickListener(x -> e.open(!e.isOpen()));
        head.setClickable(true);
        return e;
    }

    /** Grey paragraphs for an "About". */
    public TextView paragraph(CharSequence t) {
        TextView v = text(t, SUB, R.color.dim);
        v.setLineSpacing(dp(6), 1f);
        v.setPadding(0, dp(6), 0, dp(10));
        return v;
    }

    public TextView code(CharSequence t) {
        TextView v = text(t, SMALL, R.color.text);
        v.setTypeface(Typeface.MONOSPACE);
        v.setTextIsSelectable(true);
        v.setBackground(round(R.color.code_bg, 16));
        v.setPadding(dp(24), dp(18), dp(24), dp(18));
        v.setLineSpacing(dp(6), 1f);
        return v;
    }

    /** One clear coloured line for a problem, with the fix behind "How to fix". */
    public static final class Problem {
        public final LinearLayout view;
        final TextView text;
        final ImageView icon;
        final Expander fix;
        final TextView code;
        Problem(LinearLayout v, TextView t, ImageView i, Expander f, TextView c) { view = v; text = t; icon = i; fix = f; code = c; }
    }

    public Problem problem() {
        LinearLayout v = vertical();
        v.setPadding(dp(32), dp(20), dp(32), dp(12));
        LinearLayout head = horizontal();
        ImageView i = icon(R.drawable.ic_warning, 40, R.color.warn);
        TextView t = text("", 29, R.color.warn);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        head.addView(i);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        tp.setMarginStart(dp(20));
        head.addView(t, tp);
        v.addView(head);
        Expander fix = expander(R.drawable.ic_info, "How to fix", R.color.warn);
        fix.view.setPadding(dp(52), 0, 0, 0);
        TextView code = code("");
        fix.body.addView(code);
        v.addView(fix.view);
        shown(v, false);
        return new Problem(v, t, i, fix, code);
    }

    /** Shows (text not empty) or hides the problem line; tone WARN or BAD; fix "" = no "How to fix". */
    public void problem(Problem p, String text, int tone, String fix) {
        boolean on = text != null && !text.isEmpty();
        shown(p.view, on);
        if (!on) return;
        int color = toneColor(tone);
        put(p.text, text);
        tint(p.text, color);
        tintIcon(p.icon, color);
        Drawable want = round(tone == BAD ? R.color.bad_soft : R.color.warn_soft, 24);
        if (p.view.getTag() == null || (int) p.view.getTag() != tone) { p.view.setBackground(want); p.view.setTag(tone); }
        shown(p.fix.view, fix != null && !fix.isEmpty());
        put(p.code, fix == null ? "" : fix);
    }

    // =================================================================== 0.7.0: the redesign's components

    /** A narrow no-break space, between a number and its unit ("98 %", "7.2 kW"). */
    public static final String NB = "\u202F";

    /** "98 %": a percentage a person reads, always whole. */
    public static String pct(float v) { return Float.isNaN(v) ? "–" : Math.round(v) + NB + "%"; }
    public static String pct(int v) { return v + NB + "%"; }
    /** "7.2 kW", "60.2 kWh", "150 m": a number (already formatted) and its unit. */
    public static String unit(String number, String unit) { return number + NB + unit; }

    // ---- sub-settings

    public static final float CHILD_TITLE = 28, CHILD_SUB = 24;

    /** The children of a switch: indented 56 dp, with a 4 dp accent rule down their left; hidden while the parent is off. */
    public static final class SubGroup {
        public final FrameLayout view;
        public final LinearLayout body;
        SubGroup(FrameLayout v, LinearLayout b) { view = v; body = b; }
    }

    public SubGroup subGroup() {
        FrameLayout f = new FrameLayout(ctx);
        // The rule is drawn as the body's background (a layer 4 dp wide at x = 18 dp), so it never takes part in
        // measuring: a MATCH_PARENT view here stretched short pages to the full screen height on the car.
        GradientDrawable g = new GradientDrawable();
        g.setColor((c(R.color.accent) & 0xFFFFFF) | 0x59000000);
        g.setCornerRadius(dp(2));
        android.graphics.drawable.LayerDrawable rule = new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[] { g });
        rule.setLayerGravity(0, Gravity.LEFT | Gravity.FILL_VERTICAL);
        rule.setLayerWidth(0, dp(4));
        rule.setLayerInset(0, dp(18), dp(18), 0, dp(18));
        LinearLayout body = vertical();
        body.setBackground(rule);
        body.setPadding(dp(56), 0, 0, dp(4));
        f.addView(body, new FrameLayout.LayoutParams(MATCH, WRAP));
        f.setLayoutParams(new LinearLayout.LayoutParams(MATCH, WRAP));
        return new SubGroup(f, body);
    }

    /** Adds child rows to a sub-group, with thin lines between them that start at the indent. */
    public void children(SubGroup g, View... rows) {
        for (View r : rows) {
            if (g.body.getChildCount() > 0) g.body.addView(divider());
            g.body.addView(r);
        }
    }

    /** A child row: a little smaller than its parent (title 28 sp, note 24 sp, 104 dp). */
    public Row child(String title, String sub, View control) {
        Row r = row(title, sub, control);
        r.title.setTextSize(TypedValue.COMPLEX_UNIT_SP, CHILD_TITLE);
        r.sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, CHILD_SUB);
        r.view.setMinimumHeight(dp(104));
        r.view.setPadding(0, dp(12), 0, dp(12));
        return r;
    }

    /** Parent on: the group fades in (150 ms, no height animation); parent off: gone at once. */
    public void showGroup(SubGroup g, boolean on) {
        boolean visible = g.view.getVisibility() == View.VISIBLE;
        if (on == visible) return;
        if (!on) { g.view.setVisibility(View.GONE); return; }
        g.view.setAlpha(0f);
        g.view.setVisibility(View.VISIBLE);
        g.view.animate().alpha(1f).setDuration(150).start();
    }

    /** A control that applies but not right now: 40 % and not touchable (the reason is in a status line). */
    public static void usable(View v, boolean ok) {
        float a = ok ? 1f : 0.4f;
        if (v.getAlpha() != a) v.setAlpha(a);
        enable(v, ok);
    }

    private static void enable(View v, boolean ok) {
        if (v.isEnabled() != ok) v.setEnabled(ok);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) enable(g.getChildAt(i), ok);
        }
    }

    // ---- heads, stacked rows, notes, links, tags

    /** A feature card head: badge 96 dp, title 36 sp, status 26 sp and the function's switch; the whole head toggles. */
    public Hero featureHead(int icon, String title, CompoundButton sw) {
        Hero h = head(icon, title);
        if (sw != null) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(WRAP, WRAP);
            p.setMarginStart(dp(28));
            h.view.addView(sw, p);
            wholeRow(h.view, sw, title);
        }
        return h;
    }

    /** A row whose controls do not fit beside the text: the title and note at full width, the controls on a line under them. */
    public Row stacked(String title, String sub, View controls) {
        Row r = row(title, sub, null);
        LinearLayout texts = (LinearLayout) r.view.getChildAt(0);
        if (controls != null) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(WRAP, WRAP);
            p.topMargin = dp(18);
            texts.addView(controls, p);
        }
        return r;
    }

    /** A calm explanation: a small grey info icon and grey text (never amber). */
    public static final class Note {
        public final LinearLayout view;
        public final TextView text;
        Note(LinearLayout v, TextView t) { view = v; text = t; }
    }

    public Note note(CharSequence t) {
        LinearLayout l = horizontal();
        l.setGravity(Gravity.TOP);
        l.setPadding(0, dp(14), 0, dp(14));
        ImageView i = icon(R.drawable.ic_info, 28, R.color.dim);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(28), dp(28));
        ip.topMargin = dp(3);
        l.addView(i, ip);
        TextView v = text(t, SUB, R.color.dim);
        v.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        tp.setMarginStart(dp(16));
        l.addView(v, tp);
        return new Note(l, v);
    }

    /** A row that opens another page: a chevron on the right, the whole row answers. */
    public Row link(String title, String sub, Runnable open) {
        ImageView ch = icon(R.drawable.ic_chevron_right, 40, R.color.dim);
        Row r = row(title, sub, ch);
        r.view.setClickable(true);
        r.view.setFocusable(true);
        r.view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30808080), null, round(R.color.text, 20)));
        r.view.setOnClickListener(v -> open.run());
        r.view.setContentDescription(title);
        return r;
    }

    /** "Not tested yet": a quiet pill after a control's title, only when the registry says so (Tried). */
    public void tag(Row r, boolean tried) {
        if (tried) return;
        TextView pill = tagPill();
        pill.setMinHeight(dp(40));
        r.titleLine.addView(pill, new ViewGroup.LayoutParams(WRAP, dp(40)));
        shown(pill, Tried.shown(ctx));
        tagPills.add(pill);
    }

    /** 0.8.0: the same pill after a feature head's title. */
    public void tag(Hero h, boolean tried) {
        if (tried) return;
        LinearLayout texts = (LinearLayout) h.title.getParent();
        int at = texts.indexOfChild(h.title);
        texts.removeView(h.title);
        // as a row's title line: the title at its own width, the pill after it (or under it, whole, if it does not fit)
        Flow line = new Flow(ctx, dp(18), dp(8));
        line.addView(h.title, new ViewGroup.LayoutParams(WRAP, WRAP));
        TextView pill = tagPill();
        pill.setMinHeight(dp(40));
        line.addView(pill, new ViewGroup.LayoutParams(WRAP, dp(40)));
        texts.addView(line, at, new LinearLayout.LayoutParams(MATCH, WRAP));
        shown(pill, Tried.shown(ctx));
        tagPills.add(pill);
    }

    private final java.util.List<View> tagPills = new java.util.ArrayList<>();

    /** Settings switched the tags on or off: every tag already on a page follows at once. */
    public void applyTags() {
        boolean on = Tried.shown(ctx);
        for (View v : tagPills) shown(v, on);
    }

    public LinearLayout.LayoutParams tagParams() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(WRAP, dp(40));
        p.setMarginStart(dp(18));
        p.gravity = Gravity.CENTER_VERTICAL;
        return p;
    }

    /** The pill itself: 40 dp, a 1.5 dp faint outline, 22 sp dim text with a small info icon; no fill, no colour. */
    public TextView tagPill() {
        TextView t = text(s(R.string.tag_untried), SMALL, R.color.dim);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(20));
        g.setStroke(Math.max(1, dp(1.5f)), c(R.color.faint));
        t.setBackground(g);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(dp(16), 0, dp(18), 0);
        android.graphics.drawable.Drawable d = ctx.getDrawable(R.drawable.ic_info);
        if (d != null) {
            d = d.mutate();
            d.setTint(c(R.color.dim));
            d.setBounds(0, 0, dp(18), dp(18));
            t.setCompoundDrawables(d, null, null, null);
            t.setCompoundDrawablePadding(dp(8));
        }
        t.setSingleLine(true);
        return t;
    }

    // ---- chips (multi-select, wrapping)

    /** Lays its children out left to right, starting a new line when one does not fit. */
    public static final class Flow extends ViewGroup {
        private final int gapX, gapY;

        public Flow(Context c, int gapX, int gapY) { super(c); this.gapX = gapX; this.gapY = gapY; }

        @Override protected void onMeasure(int wSpec, int hSpec) {
            int padX = getPaddingLeft() + getPaddingRight(), padY = getPaddingTop() + getPaddingBottom();
            int max = MeasureSpec.getSize(wSpec) - padX;
            if (MeasureSpec.getMode(wSpec) == MeasureSpec.UNSPECIFIED) max = Integer.MAX_VALUE;
            int x = 0, y = 0, line = 0, widest = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View ch = getChildAt(i);
                if (ch.getVisibility() == GONE) continue;
                ch.measure(MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                int w = ch.getMeasuredWidth(), h = ch.getMeasuredHeight();
                if (x > 0 && x + w > max) { x = 0; y += line + gapY; line = 0; }
                x += w + gapX;
                widest = Math.max(widest, x - gapX);
                line = Math.max(line, h);
            }
            setMeasuredDimension(MeasureSpec.getMode(wSpec) == MeasureSpec.EXACTLY ? max + padX : widest + padX, y + line + padY);
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            // children on one line are centred on that line's height (a title and its tag line up)
            int max = r - l - getPaddingLeft() - getPaddingRight();
            int ox = getPaddingLeft(), y = getPaddingTop();
            int i = 0, n = getChildCount();
            while (i < n) {
                int x = 0, line = 0, end = i;
                for (; end < n; end++) {
                    View ch = getChildAt(end);
                    if (ch.getVisibility() == GONE) continue;
                    int w = ch.getMeasuredWidth();
                    if (x > 0 && x + w > max) break;
                    x += w + gapX;
                    line = Math.max(line, ch.getMeasuredHeight());
                }
                x = 0;
                for (int j = i; j < end; j++) {
                    View ch = getChildAt(j);
                    if (ch.getVisibility() == GONE) continue;
                    int w = ch.getMeasuredWidth(), h = ch.getMeasuredHeight();
                    int top = y + (line - h) / 2;
                    ch.layout(ox + x, top, ox + x + w, top + h);
                    x += w + gapX;
                }
                y += line + gapY;
                i = end;
            }
        }
    }

    public static final class Chips {
        public final Flow view;
        public final TextView[] chips;
        final boolean[] on;
        Chips(Flow v, TextView[] c) { view = v; chips = c; on = new boolean[c.length]; }
        public boolean on(int i) { return on[i]; }
    }

    /** Toggle chips, 72 dp tall, 26 sp, a check mark when chosen. pick gets (index, wanted state). */
    public Chips chips(String[] labels, java.util.function.BiConsumer<Integer, Boolean> pick) {
        Flow f = new Flow(ctx, dp(16), dp(16));
        TextView[] cs = new TextView[labels.length];
        Chips c = new Chips(f, cs);
        for (int i = 0; i < labels.length; i++) {
            final int at = i;
            TextView t = text(labels[i], 26, R.color.text);
            t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            t.setGravity(Gravity.CENTER);
            t.setMinHeight(dp(72));
            t.setClickable(true);
            t.setFocusable(true);
            t.setContentDescription(labels[i]);
            t.setOnClickListener(v -> pick.accept(at, !c.on[at]));
            t.setLayoutParams(new ViewGroup.LayoutParams(WRAP, dp(72)));
            cs[i] = t;
            f.addView(t);
            c.on[i] = true;
            chip(c, i, false);
        }
        return c;
    }

    public void chip(Chips c, int i, boolean on) {
        if (c.on[i] == on && c.chips[i].getBackground() != null) return;
        c.on[i] = on;
        TextView t = c.chips[i];
        t.setSelected(on);
        t.setTextColor(c(on ? R.color.accent : R.color.text));
        GradientDrawable g = round(on ? R.color.accent_soft : R.color.field, 36);
        if (on) g.setStroke(dp(2), c(R.color.accent));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30808080), g, round(R.color.text, 36)));
        if (on) {
            android.graphics.drawable.Drawable d = ctx.getDrawable(R.drawable.ic_check).mutate();
            d.setTint(c(R.color.accent));
            d.setBounds(0, 0, dp(30), dp(30));
            t.setCompoundDrawables(d, null, null, null);
            t.setCompoundDrawablePadding(dp(10));
            t.setPadding(dp(24), 0, dp(32), 0);
        } else {
            t.setCompoundDrawables(null, null, null, null);
            t.setPadding(dp(32), 0, dp(32), 0);
        }
    }

    // ---- fields with an inline error

    public static final class Field {
        public final LinearLayout view;
        public final EditText edit;
        public final TextView error;
        Field(LinearLayout v, EditText e, TextView er) { view = v; edit = e; error = er; }
    }

    /** A field with its error line under it (24 sp, red), never a popup. */
    public Field field(String hint, int inputType, int widthDp, String suffix) {
        LinearLayout v = vertical();
        EditText e = field(hint, inputType, widthDp);
        if (suffix != null) {
            LinearLayout line = horizontal();
            line.setBackground(e.getBackground());
            e.setBackground(null);
            line.addView(e, new LinearLayout.LayoutParams(widthDp > 0 ? dp(widthDp) : 0, WRAP, widthDp > 0 ? 0 : 1));
            TextView u = text(suffix, BODY, R.color.dim);
            u.setPadding(0, 0, dp(28), 0);
            line.addView(u);
            line.setMinimumHeight(dp(88));
            v.addView(line);
            e.setOnFocusChangeListener((x, f) -> line.setBackground(fieldBg(f, false)));
            line.setBackground(fieldBg(false, false));
        } else {
            v.addView(e);
        }
        TextView er = text("", 24, R.color.bad);
        er.setPadding(dp(8), dp(8), 0, 0);
        shown(er, false);
        v.addView(er);
        return new Field(v, e, er);
    }

    private Drawable fieldBg(boolean focused, boolean bad) {
        GradientDrawable g = round(R.color.field, 22);
        if (bad) g.setStroke(dp(3), c(R.color.bad));
        else if (focused) g.setStroke(dp(3), c(R.color.accent));
        return g;
    }

    /** Shows (or with null, clears) the error under a field, and turns its outline red. */
    public void error(Field f, String error) {
        boolean bad = error != null && !error.isEmpty();
        put(f.error, bad ? error : "");
        shown(f.error, bad);
        View box = f.view.getChildAt(0);
        if (box == f.edit) {
            StateListDrawable bg = new StateListDrawable();
            bg.addState(new int[] { android.R.attr.state_focused }, fieldBg(true, bad));
            bg.addState(new int[0], fieldBg(false, bad));
            f.edit.setBackground(bg);
        } else {
            box.setBackground(fieldBg(f.edit.hasFocus(), bad));
        }
    }

    // ---- dialogs, sized for this screen

    /** A ScrollView that is never taller than max. */
    static final class MaxScroll extends android.widget.ScrollView {
        final int max;
        MaxScroll(Context c, int max) { super(c); this.max = max; }
        @Override protected void onMeasure(int w, int h) { super.onMeasure(w, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST)); }
    }

    /** A dialog in the screen's own size: 1200 dp wide, title 40 sp, body 30 sp, buttons 96 dp. */
    public final class Box {
        public final android.app.Dialog dialog;
        public final LinearLayout card, body, buttons;
        Box(android.app.Dialog d, LinearLayout c, LinearLayout b, LinearLayout bt) { dialog = d; card = c; body = b; buttons = bt; }

        /** A button at the end; the first added goes on the left ([Cancel] [Primary]). tone: 0 secondary, 1 accent, 2 bad. */
        public Button button(String label, int tone, Runnable click) {
            Button b = Kit.this.button(label, tone != 0, v -> { if (click != null) click.run(); });
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, BODY);
            b.setMinWidth(dp(220));
            b.setMinimumWidth(dp(220));
            if (tone == 2) b.setBackground(pressable(R.color.bad, 48));
            else b.setBackground(pressable(tone == 1 ? R.color.accent : R.color.badge, 48));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(WRAP, dp(96));
            if (buttons.getChildCount() > 0) p.setMarginStart(dp(24));
            buttons.addView(b, p);
            return b;
        }

        public TextView paragraph(CharSequence t) {
            TextView v = text(t, BODY, R.color.text);
            v.setLineSpacing(dp(8), 1f);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(MATCH, WRAP);
            if (body.getChildCount() > 0) p.topMargin = dp(16);
            body.addView(v, p);
            return v;
        }

        public void show() { show(false); }

        /** input: the box sits at the top (the keyboard must not cover it) and a tap outside does not cancel. */
        public void show(boolean input) {
            android.view.Window w = dialog.getWindow();
            dialog.setContentView(card);
            if (w != null) {
                w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
                w.setLayout(dp(1200), WRAP);
                w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                w.setDimAmount(0.55f);
                if (input) {
                    w.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
                    android.view.WindowManager.LayoutParams a = w.getAttributes();
                    a.y = dp(25);
                    w.setAttributes(a);
                    w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                            | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
                }
            }
            dialog.setCanceledOnTouchOutside(!input);
            dialog.show();
        }
    }

    /** iconWarn: the amber warning badge left of the title (safety and risk dialogs). */
    public Box box(String title, boolean iconWarn) {
        android.app.Dialog d = new android.app.Dialog(ctx);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout card = vertical();
        GradientDrawable bg = round(R.color.tile, 40);
        card.setBackground(bg);
        card.setElevation(dp(24));
        card.setPadding(dp(56), dp(56), dp(56), dp(56));
        LinearLayout head = horizontal();
        if (iconWarn) {
            FrameLayout f = new FrameLayout(ctx);
            f.setBackground(oval(R.color.warn_soft));
            ImageView i = new ImageView(ctx);
            i.setImageResource(R.drawable.ic_warning);
            i.setImageTintList(ColorStateList.valueOf(c(R.color.warn)));
            f.addView(i, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER));
            LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(dp(88), dp(88));
            fp.setMarginEnd(dp(32));
            head.addView(f, fp);
        }
        TextView t = title(title, 40);
        t.setMaxLines(2);
        head.addView(t, new LinearLayout.LayoutParams(0, WRAP, 1f));
        card.addView(head);
        MaxScroll sc = new MaxScroll(ctx, dp(820));
        LinearLayout body = vertical();
        sc.addView(body, new android.widget.FrameLayout.LayoutParams(MATCH, WRAP));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(MATCH, WRAP);
        bp.topMargin = dp(32);
        card.addView(sc, bp);
        LinearLayout buttons = horizontal();
        buttons.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams btp = new LinearLayout.LayoutParams(MATCH, WRAP);
        btp.topMargin = dp(48);
        card.addView(buttons, btp);
        return new Box(d, card, body, buttons);
    }

    /** [Cancel] [yes]: yes runs only on its button. tone 1 accent, 2 bad (a risky choice). */
    public Box confirm(String title, boolean warn, String yes, int tone, Runnable onYes, CharSequence... paragraphs) {
        Box b = box(title, warn);
        for (CharSequence p : paragraphs) b.paragraph(p);
        b.button(s(R.string.cancel), 0, b.dialog::dismiss);
        b.button(yes, tone, () -> { b.dialog.dismiss(); onYes.run(); });
        b.show();
        return b;
    }

    /** A list to choose one from: rows 104 dp, 30 sp, a radio on the left; the chosen one tinted. */
    public Box listDialog(String title, String[] items, int chosen, java.util.function.IntConsumer pick) {
        Box b = box(title, false);
        for (int i = 0; i < items.length; i++) {
            final int at = i;
            LinearLayout r = horizontal();
            r.setMinimumHeight(dp(104));
            r.setPadding(dp(20), 0, dp(24), 0);
            GradientDrawable radio = new GradientDrawable();
            radio.setShape(GradientDrawable.OVAL);
            radio.setStroke(dp(4), c(i == chosen ? R.color.accent : R.color.faint));
            View dot = new View(ctx);
            dot.setBackground(radio);
            FrameLayout rf = new FrameLayout(ctx);
            rf.addView(dot, new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER));
            if (i == chosen) {
                View in = new View(ctx);
                in.setBackground(oval(R.color.accent));
                rf.addView(in, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
            }
            r.addView(rf, new LinearLayout.LayoutParams(dp(48), dp(48)));
            TextView t = text(items[i], BODY, R.color.text);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, WRAP, 1f);
            tp.setMarginStart(dp(28));
            r.addView(t, tp);
            r.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30808080), i == chosen ? round(R.color.accent_soft, 24) : null, round(R.color.text, 24)));
            r.setClickable(true);
            r.setContentDescription(items[i]);
            r.setOnClickListener(v -> { b.dialog.dismiss(); pick.accept(at); });
            b.body.addView(r, new LinearLayout.LayoutParams(MATCH, WRAP));
        }
        b.button(s(R.string.cancel), 0, b.dialog::dismiss);
        b.show();
        return b;
    }

    /** A text-input dialog. save gets the text and answers null (done: the dialog closes) or the error to show under the field. */
    public Box inputDialog(String title, String hint, String value, int inputType, String saveLabel, java.util.function.Function<String, String> save) {
        Box b = box(title, false);
        Field f = field(hint, inputType, 0, null);
        f.edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 32);
        f.edit.setMinHeight(dp(96));
        f.edit.setText(value == null ? "" : value);
        f.edit.setSelection(f.edit.getText().length());
        b.body.addView(f.view, new LinearLayout.LayoutParams(MATCH, WRAP));
        Runnable go = () -> {
            String err = save.apply(f.edit.getText().toString());
            if (err == null) b.dialog.dismiss();
            else error(f, err);
        };
        f.edit.setOnEditorActionListener((v, id, e) -> { if (id == EditorInfo.IME_ACTION_DONE) { go.run(); return true; } return false; });
        b.button(s(R.string.cancel), 0, b.dialog::dismiss);
        b.button(saveLabel, 1, go);
        b.show(true);
        f.edit.requestFocus();
        return b;
    }

    // ---- the snackbar (instead of a Toast) and the sticky save bar

    private android.view.ViewGroup overlay() {
        return ctx instanceof android.app.Activity ? ((android.app.Activity) ctx).findViewById(android.R.id.content) : null;
    }

    private View snack;

    /** A message at the bottom of the page area (above the car's dock): 1000 dp, 96 dp, 28 sp, 5 s. */
    public void snackbar(String text) {
        android.view.ViewGroup root = overlay();
        if (root == null) return;
        if (snack != null) root.removeView(snack);
        LinearLayout l = horizontal();
        l.setBackground(round(R.color.tile, 28));
        l.setElevation(dp(16));
        l.setPadding(dp(40), 0, dp(40), 0);
        TextView t = text(text, 28, R.color.text);
        t.setMaxLines(2);
        l.addView(t, new LinearLayout.LayoutParams(0, WRAP, 1f));
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(dp(1000), dp(96), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        p.leftMargin = dp(500);
        p.bottomMargin = dp(40);
        root.addView(l, p);
        snack = l;
        View mine = l;
        l.postDelayed(() -> { if (snack == mine) { root.removeView(mine); snack = null; } }, 5000);
    }

    /** "Changes not saved yet" [Discard] [Save], at the bottom of the page area while shown. */
    public static final class SaveBar {
        public final LinearLayout view;
        SaveBar(LinearLayout v) { view = v; }
    }

    public SaveBar saveBar(String text, Runnable discard, Runnable save) {
        LinearLayout l = horizontal();
        l.setBackground(round(R.color.tile, 28));
        l.setElevation(dp(16));
        l.setPadding(dp(44), 0, dp(24), 0);
        TextView t = text(text, 28, R.color.text);
        l.addView(t, new LinearLayout.LayoutParams(0, WRAP, 1f));
        l.addView(button(s(R.string.discard), false, v -> discard.run()));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(WRAP, dp(88));
        sp.setMarginStart(dp(20));
        l.addView(button(s(R.string.save), true, v -> save.run()), sp);
        shown(l, false);
        android.view.ViewGroup root = overlay();
        if (root != null) {
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(dp(1400), dp(120), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            p.leftMargin = dp(500);
            p.bottomMargin = dp(32);
            root.addView(l, p);
        }
        return new SaveBar(l);
    }
}
