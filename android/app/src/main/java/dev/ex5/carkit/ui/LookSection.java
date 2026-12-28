package dev.ex5.carkit.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import dev.ex5.carkit.R;
import dev.ex5.carkit.core.CoreService;
import dev.ex5.carkit.look.Look;
import dev.ex5.carkit.look.LookFiles;
import dev.ex5.carkit.look.LookModule;
import dev.ex5.carkit.look.LookScript;
import dev.ex5.carkit.look.LookSettings;
import dev.ex5.carkit.look.Originals;
import dev.ex5.carkit.look.Png;
import dev.ex5.carkit.look.Sheet;

/**
 * Car appearance: a new paint and pattern for the 3D car of the car's 360 view, or Santa's sleigh in its place
 * (Carstick's Car look, done by Carkit on the car: look/LookModule). The page: the state, a preview of the top view
 * in the chosen look, the choice (model, colour, pattern), and "Apply to the car" / "Back to original" with "Put
 * this look back after every restart".
 */
public final class LookSection extends Section {
    private final LookSettings settings;
    private final LookViews v;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService previewer = Executors.newSingleThreadExecutor(r -> new Thread(r, "carkit-look-preview"));
    private final AtomicInteger previewGen = new AtomicInteger();

    private Kit.Hero head;
    private NeedsRoot rootTop;     // 0.11.6
    private Kit.Row rowRoot;
    private View cardChoose;
    private ImageView preview;
    private TextView previewNote;
    private RadioGroup model;
    private LinearLayout colourBlock, patternBlock;
    private TextView sleighNote;
    private final LookViews.Swatch[] swatches = new LookViews.Swatch[Look.COLOURS.length];
    private LookViews.Swatch custom;
    private final TextView[] chips = new TextView[Look.STYLES.length];
    private Kit.Row rowApply, rowAuto;
    private Button btApply, btOriginal;
    private Switch swAuto;
    private TextView details;

    /** The choice on the screen; the car's colour and pattern kept while the sleigh is chosen. */
    private Look choice, lastCar;
    private String shownPreview = "";

    /** The car's own top view (read once). */
    private static Sheet carSheet;
    private static final Object SHEET_LOCK = new Object();

    public LookSection(Activity act, Kit k, Host host) {
        super("look", R.drawable.ic_paint, act.getString(R.string.look_title), act, k, host);
        settings = new LookSettings(act);
        v = new LookViews(act, k);
    }

    // ------------------------------------------------------------------ the page

    @Override protected View build() {
        choice = settings.chosen();
        lastCar = choice.sleigh() ? Look.ORIGINAL : choice;
        LinearLayout page = page();

        LinearLayout top = k.card();
        head = k.head(R.drawable.ic_paint, act.getString(R.string.look_title));
        top.addView(head.view);
        rowRoot = k.row(act.getString(R.string.look_title), "", null);
        Kit.shown(rowRoot.title, false);
        rootTop = new NeedsRoot(act, k, rowRoot, null, 0);
        top.addView(rowRoot.view);
        page.addView(top);

        // Preview (45 %) | Choose (55 %)
        LinearLayout left = k.card(act.getString(R.string.look_preview));
        FrameLayout frame = new FrameLayout(act);
        frame.setBackground(k.round(R.color.field, 24));
        preview = new ImageView(act);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setPadding(k.dp(24), k.dp(24), k.dp(24), k.dp(24));
        frame.addView(preview, new FrameLayout.LayoutParams(Kit.MATCH, Kit.MATCH));
        previewNote = k.text("", Kit.SUB, R.color.dim);
        previewNote.setGravity(Gravity.CENTER);
        previewNote.setPadding(k.dp(40), 0, k.dp(40), 0);
        frame.addView(previewNote, new FrameLayout.LayoutParams(Kit.MATCH, Kit.WRAP, Gravity.CENTER));
        left.addView(frame, new LinearLayout.LayoutParams(Kit.MATCH, k.dp(560)));
        TextView caption = k.text(act.getString(R.string.look_preview_caption), Kit.SUB, R.color.dim);
        caption.setPadding(0, k.dp(16), 0, 0);
        left.addView(caption);

        LinearLayout right = k.card(act.getString(R.string.look_choose));
        cardChoose = right;
        right.addView(label(R.string.look_model));
        model = k.segments(new String[] { act.getString(R.string.look_model_car), act.getString(R.string.look_model_sleigh) },
                new int[] { R.id.rb_look_car, R.id.rb_look_sleigh });
        k.onSegment(model, id -> choose(id == R.id.rb_look_sleigh ? new Look(Look.SLEIGH, null, "none") : lastCar));
        right.addView(model, new LinearLayout.LayoutParams(k.dp(640), Kit.WRAP));

        colourBlock = k.vertical();
        colourBlock.addView(label(R.string.look_colour));
        LinearLayout grid = k.vertical();
        LinearLayout row = null;
        for (int i = 0; i <= Look.COLOURS.length; i++) {
            if (i % 6 == 0) { row = k.horizontal(); row.setGravity(Gravity.TOP); grid.addView(row); }
            LookViews.Swatch s;
            if (i < Look.COLOURS.length) {
                final Look.Swatch sw = Look.COLOURS[i];
                s = v.swatch(sw.name, sw.rgb == null ? 0xFF7E8288 : 0xFF000000 | sw.rgb, false, x -> choose(new Look(Look.CAR, sw.rgb, choice.style)));
                swatches[i] = s;
            } else {
                s = v.swatch(act.getString(R.string.look_custom), 0, true,
                        x -> v.colourDialog(choice.base, rgb -> choose(new Look(Look.CAR, rgb, choice.style))));
                custom = s;
            }
            row.addView(s.view, new LinearLayout.LayoutParams(0, Kit.WRAP, 1f));
        }
        colourBlock.addView(grid);
        right.addView(colourBlock);
        sleighNote = k.text(act.getString(R.string.look_sleigh_red), Kit.BODY, R.color.dim);
        sleighNote.setPadding(0, k.dp(28), 0, k.dp(8));
        right.addView(sleighNote);

        patternBlock = k.vertical();
        patternBlock.addView(label(R.string.look_pattern));
        LookViews.Flow flow = new LookViews.Flow(act, k.dp(16), k.dp(16));
        for (int i = 0; i < Look.STYLES.length; i++) {
            final Look.Style st = Look.STYLES[i];
            chips[i] = v.chip(st.name, x -> choose(new Look(Look.CAR, choice.base, st.id)));
            flow.addView(chips[i]);
        }
        patternBlock.addView(flow, new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP));
        right.addView(patternBlock);

        LinearLayout cols = k.horizontal();
        cols.setGravity(Gravity.TOP);
        cols.addView(left, new LinearLayout.LayoutParams(0, Kit.MATCH, 45f));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, Kit.MATCH, 55f);
        rp.setMarginStart(k.dp(Kit.GAP));
        cols.addView(right, rp);
        page.addView(cols, gapTop());

        // Apply
        LinearLayout apply = k.card(act.getString(R.string.look_apply_group));
        LinearLayout stack = k.horizontal();
        btOriginal = k.button(act.getString(R.string.look_original), false, x -> askOriginal());
        btApply = k.button(act.getString(R.string.look_apply), true, x -> askApply());
        stack.addView(btOriginal);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(Kit.WRAP, k.dp(88));
        ap.setMarginStart(k.dp(20));
        stack.addView(btApply, ap);
        rowApply = k.row(act.getString(R.string.look_apply_title), act.getString(R.string.look_apply_sub), stack);
        swAuto = k.toggle(on -> {
            settings.setAuto(on);
            CoreService.start(act, new Intent(LookModule.ACTION_SETTINGS).putExtra(LookModule.EXTRA_WHO, "the screen"));
            refresh(Snap.take(act, true));
        });
        rowAuto = k.row(act.getString(R.string.look_auto_title), act.getString(R.string.look_auto_sub), swAuto);
        k.rows(apply, rowApply.view, rowAuto.view);
        page.addView(apply, gapTop());

        Kit.Expander about = about(page, act.getString(R.string.look_about_1), act.getString(R.string.look_about_2), act.getString(R.string.look_about_3));
        details = k.paragraph("");
        about.body.addView(details, 0);
        return page;
    }

    private TextView label(int res) {
        TextView t = k.title(act.getString(res), Kit.SUB + 1);
        t.setPadding(0, k.dp(28), 0, k.dp(14));
        return t;
    }

    private void choose(Look l) {
        choice = l;
        if (!l.sleigh()) lastCar = l;
        settings.setChosen(l);
        refresh(Snap.take(act, true));
    }

    private void askApply() {
        final Look l = choice;
        v.confirm(act.getString(R.string.look_confirm_title), act.getString(R.string.look_confirm_body), act.getString(R.string.look_confirm_ok), () -> {
            CoreService.start(act, new Intent(LookModule.ACTION_APPLY).putExtra(LookModule.EXTRA_LOOK, l.key()).putExtra(LookModule.EXTRA_WHO, "the screen"));
            ui.postDelayed(() -> refresh(Snap.take(act, true)), 300);
        });
    }

    private void askOriginal() {
        v.confirm(act.getString(R.string.look_original_confirm_title), act.getString(R.string.look_confirm_body), act.getString(R.string.look_original), () -> {
            CoreService.start(act, new Intent(LookModule.ACTION_ORIGINAL).putExtra(LookModule.EXTRA_WHO, "the screen"));
            ui.postDelayed(() -> refresh(Snap.take(act, true)), 300);
        });
    }

    // ------------------------------------------------------------------ refresh

    @Override public void refresh(Snap s) {
        if (!built()) return;
        JSONObject o = s.obj("look");
        k.hero(head, state(s));
        boolean noRoot = rootTop.refresh();
        Kit.shown(rowRoot.view, noRoot);
        Kit.usable(cardChoose, !noRoot);
        Kit.usable(rowAuto.view, !noRoot);

        boolean sleigh = choice.sleigh();
        k.checkRadio(model, sleigh ? R.id.rb_look_sleigh : R.id.rb_look_car);
        Kit.shown(colourBlock, !sleigh);
        Kit.shown(sleighNote, sleigh);
        Kit.shown(patternBlock, !sleigh);
        boolean known = false;
        for (int i = 0; i < swatches.length; i++) {
            Integer rgb = Look.COLOURS[i].rgb;
            boolean on = rgb == null ? choice.base == null : rgb.equals(choice.base);
            known |= on;
            v.chosen(swatches[i], on);
        }
        v.chosen(custom, !known);
        if (!known && choice.base != null) v.colour(custom, 0xFF000000 | choice.base, false);
        for (int i = 0; i < chips.length; i++) v.chosen(chips[i], Look.STYLES[i].id.equals(choice.style));

        // what is on the car, and what may be done
        Look onCar = Look.parse(Snap.str(o, "onCar", Look.ORIGINAL.key()));
        boolean other = onCar.isOriginal() && Snap.num(o, "mountsSeen", 0) > 0;
        boolean busy = !Snap.str(o, "busy", "").isEmpty();
        boolean inP = "P".equals(Snap.str(o, "gear", ""));
        boolean same = choice.equals(onCar) && !other;
        String why = noRoot ? act.getString(R.string.root_short) : o == null ? act.getString(R.string.look_why_p) : busy ? act.getString(R.string.look_why_busy) : !inP ? act.getString(R.string.look_why_p) : same ? act.getString(R.string.look_why_same) : "";
        btApply.setEnabled(why.isEmpty());
        btApply.setAlpha(why.isEmpty() ? 1f : 0.45f);
        boolean showOriginal = !onCar.isOriginal() || other;
        Kit.shown(btOriginal, showOriginal);
        boolean mayBack = inP && !busy && !noRoot;
        btOriginal.setEnabled(mayBack);
        btOriginal.setAlpha(mayBack ? 1f : 0.45f);
        android.text.SpannableStringBuilder sub = new android.text.SpannableStringBuilder(act.getString(R.string.look_apply_sub));
        if (!why.isEmpty()) {
            sub.append('\n');
            int from = sub.length();
            sub.append(why);
            sub.setSpan(new android.text.style.ForegroundColorSpan(k.c(R.color.warn)), from, sub.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (!sub.toString().contentEquals(rowApply.sub.getText())) k.sub(rowApply, sub, R.color.dim);
        Look applied = settings.applied();
        Kit.shown(rowAuto.view, !applied.isOriginal());
        k.check(swAuto, settings.auto());

        if (o != null) {
            Kit.put(details, act.getString(R.string.look_now, onCar.describe()) + "\n" + Snap.pairs(o));
        }
        updatePreview();
    }

    @Override public void onLeave() { }

    /** In one line, for the page's head and the Overview tile. */
    public static State state(Snap s) {
        JSONObject o = s.obj("look");
        if (dev.ex5.carkit.core.Root.refused()) return State.of(false, s.ctx.getString(R.string.root_state), Kit.NEUTRAL);
        if (o == null) return State.of(false, s.ctx.getString(R.string.look_state_original), Kit.NEUTRAL);
        if (!Snap.str(o, "busy", "").isEmpty()) return State.of(true, s.ctx.getString(R.string.look_state_applying), Kit.NEUTRAL);
        if (!Snap.bool(o, "lastOk", true) && Snap.num(o, "lastAt", 0) > 0)
            return State.of(true, s.ctx.getString(R.string.look_state_failed, Snap.str(o, "lastResult", "")), Kit.WARN);
        Look now = Look.parse(Snap.str(o, "onCar", Look.ORIGINAL.key()));
        if (now.isOriginal()) {
            if (Snap.num(o, "mountsSeen", 0) > 0) return State.of(true, s.ctx.getString(R.string.look_state_other), Kit.NEUTRAL);
            return State.of(false, s.ctx.getString(R.string.look_state_original), Kit.NEUTRAL);
        }
        String text = now.describe();
        if (Snap.bool(o, "auto", false)) text += " · " + s.ctx.getString(R.string.look_state_auto);
        return State.of(true, text, Kit.GOOD);
    }

    // ------------------------------------------------------------------ the preview (off the screen's thread)

    private void updatePreview() {
        final Look l = choice;
        if (l.key().equals(shownPreview)) return;
        shownPreview = l.key();
        final int gen = previewGen.incrementAndGet();
        final Context ctx = act.getApplicationContext();
        previewer.execute(() -> {
            Bitmap b = null;
            String note = "";
            try {
                Sheet car = carSheet(ctx);
                if (car == null) note = ctx.getString(R.string.look_preview_none);
                else {
                    Sheet painted;
                    if (l.sleigh()) {
                        byte[] png;
                        try (InputStream in = ctx.getAssets().open("look/sleigh/" + LookFiles.SLEIGH_SHEET)) { png = readAll(in); }
                        painted = LookFiles.sleighSheet(car, png);
                    } else if (l.isOriginal()) {
                        painted = car;
                    } else {
                        double[] base = l.base == null ? null : new double[] { l.base >> 16 & 255, l.base >> 8 & 255, l.base & 255 };
                        painted = car.with(car.paint(l.style, base, null));
                    }
                    b = sideways(painted);
                }
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                note = e.getMessage() == null ? e.toString() : e.getMessage();
                shownPreview = "";
            }
            final Bitmap bm = b;
            final String n = note;
            ui.post(() -> {
                if (gen != previewGen.get()) return;
                preview.setImageBitmap(bm);
                Kit.put(previewNote, n);
                Kit.shown(previewNote, !n.isEmpty());
            });
        });
    }

    /** The top view put together and turned on its side (front to the right), to fill the wide preview. */
    private static Bitmap sideways(Sheet s) {
        int[] box = new int[4];
        int[] px = s.compose(box);
        int w = box[2], h = box[3];
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) out[x * h + (h - 1 - y)] = px[y * w + x];
        return Bitmap.createBitmap(out, h, w, Bitmap.Config.ARGB_8888);
    }

    /**
     * The car's own top view: from the originals Carkit keeps, else from the car (only while nothing is mounted
     * over it: the car would hand out a look's sheet). Null when it cannot be had yet.
     */
    private static Sheet carSheet(Context ctx) throws IOException {
        synchronized (SHEET_LOCK) {
            if (carSheet != null) return carSheet;
            Originals o = new Originals(new File(ctx.getFilesDir(), "look/originals"));
            if (o.complete()) return carSheet = o.sheet();
            LookSettings ls = new LookSettings(ctx);
            CoreService svc = CoreService.get();
            if (svc != null && svc.look() != null && (!svc.look().onCar().isOriginal() || svc.look().mountsSeen() > 0)) return null;
            String img = LookModule.imageDir(ls);
            File png = new File(LookScript.originalPath(img, Originals.SHEET)), json = new File(LookScript.originalPath(img, Originals.FRAMES));
            if (!png.canRead() || !json.canRead()) return null;
            Png p;
            try (InputStream in = new FileInputStream(png)) { p = Png.read(in); }
            int[] src = { 948, 1188 };
            String text;
            try (InputStream in = new FileInputStream(json)) { text = new String(readAll(in), StandardCharsets.UTF_8); }
            List<Sheet.Frame> frames = Sheet.frames(text, src);
            return carSheet = new Sheet(p, frames, src[0], src[1]);
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[64 * 1024];
        for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
        return b.toByteArray();
    }
}
