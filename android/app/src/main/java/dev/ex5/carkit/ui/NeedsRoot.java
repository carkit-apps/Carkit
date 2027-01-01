package dev.ex5.carkit.ui;

import android.app.Activity;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import dev.ex5.carkit.R;
import dev.ex5.carkit.core.CoreService;
import dev.ex5.carkit.core.Root;
import dev.ex5.carkit.core.RootModule;

/**
 * 0.11.6: a function that needs root, on a car whose software does not give it (core.Root): its control is grey and
 * cannot be touched, a line under it says so, and an (i) before the control, or a touch on the row, opens why.
 */
final class NeedsRoot {
    private final Activity act;
    private final Kit k;
    private final Kit.Row row;
    private final View control, why;
    private final int sub;
    private boolean was;

    /** row: made with this control and this note (0 = no note of its own); control may be null (then only the note and the (i)). */
    NeedsRoot(Activity act, Kit k, Kit.Row row, View control, int sub) {
        this.act = act; this.k = k; this.row = row; this.control = control; this.sub = sub;
        why = info(act, k);
        int at = control == null ? row.view.getChildCount() : row.view.indexOfChild(control);
        row.view.addView(why, at, why.getLayoutParams());
        Kit.shown(why, false);
    }

    /** The (i): 88 dp to touch. */
    static View info(Activity act, Kit k) {
        FrameLayout f = new FrameLayout(act);
        f.addView(k.icon(R.drawable.ic_info, 44, R.color.accent), new FrameLayout.LayoutParams(k.dp(44), k.dp(44), Gravity.CENTER));
        f.setBackground(k.pressableOval(R.color.badge));
        f.setContentDescription(act.getString(R.string.root_why));
        f.setOnClickListener(v -> explain(act, k));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(k.dp(88), k.dp(88));
        p.setMarginStart(k.dp(28));
        p.gravity = Gravity.CENTER_VERTICAL;
        f.setLayoutParams(p);
        return f;
    }

    /** Each second, after the page set the row. True when the car does not allow it. */
    boolean refresh() {
        boolean no = Root.refused();
        Kit.shown(why, no);
        if (control != null) {
            // (not clickable: a touch on the grey switch goes to its row, which explains)
            if (control instanceof CompoundButton && control.isClickable() == no) control.setClickable(!no);
            if (no != was) Kit.usable(control, !no);
        }
        was = no;
        if (no) k.sub(row, (sub == 0 ? "" : act.getString(sub) + "\n") + act.getString(R.string.root_short), R.color.dim);
        else if (sub != 0) k.sub(row, act.getString(sub), R.color.dim);
        return no;
    }

    static void explain(Activity act, Kit k) {
        Kit.Box b = k.box(act.getString(R.string.root_title), false);
        b.paragraph(act.getString(R.string.root_text));
        b.paragraph(act.getString(R.string.root_list));
        b.paragraph(act.getString(R.string.root_later));
        if (!Root.said().isEmpty()) {
            android.widget.TextView t = b.paragraph(act.getString(R.string.root_said, Root.said()));
            t.setTextSize(Kit.SUB);
            k.tint(t, R.color.dim);
        }
        b.button(act.getString(R.string.root_again), 0, () -> {
            b.dialog.dismiss();
            CoreService.start(act, new Intent(RootModule.ACTION_CHECK).putExtra(RootModule.EXTRA_AGAIN, true));
            k.snackbar(act.getString(R.string.root_asking));
            b.card.postDelayed(() -> result(act, k, 20), 1_000);
        });
        b.button(act.getString(R.string.ok), 1, b.dialog::dismiss);
        b.show();
    }

    /** Says how "Check again" ended, once it has (it can take some seconds until the car's ADB answers). */
    private static void result(Activity act, Kit k, int left) {
        if (act.isDestroyed()) return;
        CoreService svc = CoreService.get();
        if (svc != null && svc.root() != null && svc.root().busy() && left > 0) {
            act.getWindow().getDecorView().postDelayed(() -> result(act, k, left - 1), 1_000);
            return;
        }
        k.snackbar(act.getString(Root.refused() ? R.string.root_still : Root.known() ? R.string.root_now : R.string.root_unknown));
    }
}
