package dev.ex5.carkit.ui;

import android.app.Activity;
import android.content.Intent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;

import java.util.ArrayList;
import java.util.List;

import dev.ex5.carkit.R;
import dev.ex5.carkit.ambient.AmbientModule;
import dev.ex5.carkit.comfort.ComfortModule;
import dev.ex5.carkit.core.CoreService;
import dev.ex5.carkit.night.NightModule;
import dev.ex5.carkit.profiles.CpImport;
import dev.ex5.carkit.profiles.CpState;
import dev.ex5.carkit.profiles.Profiles;
import dev.ex5.carkit.profiles.ProfilesModule;

/**
 * 0.10.0: how a page shows Custom Profiles. Driver: whose settings these are, with the way to change the driver (in Custom
 * Profiles: Carkit has no chooser). Box: on a card whose function Custom Profiles does for that driver, why Carkit's switch
 * rests and what to switch off there; once Carkit's own is set up, that it takes over by itself then.
 */
final class CustomProfiles {
    private CustomProfiles() {}

    static void open(Activity act) {
        String p = ProfilesModule.find(act);
        Intent i = p.isEmpty() ? null : act.getPackageManager().getLaunchIntentForPackage(p);
        if (i == null) return;
        try { act.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (RuntimeException ignored) { }
    }

    /** " for Anna", or "" with one driver. */
    static String whose(Activity act) {
        String n = Profiles.name();
        return n.isEmpty() ? "" : " " + act.getString(R.string.cp_for, n);
    }

    /** The strip under a page's status card. */
    static final class Driver {
        final LinearLayout view;
        private final Kit.Row row;
        private final Activity act;
        private final Kit k;
        private final Kit.Problem problem;
        private final LinearLayout noRoot;     // 0.11.6

        Driver(Activity act, Kit k) {
            this.act = act;
            this.k = k;
            view = k.vertical();
            LinearLayout card = k.card();
            row = k.row("", act.getString(R.string.cp_driver_sub), k.button(act.getString(R.string.cp_change), false, v -> open(act)));
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(k.dp(48), k.dp(48));
            ip.setMarginEnd(k.dp(28));
            ip.gravity = android.view.Gravity.CENTER_VERTICAL;
            row.view.addView(k.icon(R.drawable.ic_person, 48, R.color.accent), 0, ip);
            card.addView(row.view);
            card.setPadding(card.getPaddingLeft(), k.dp(12), card.getPaddingRight(), k.dp(12));
            view.addView(card);
            problem = k.problem();
            LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP);
            view.addView(problem.view, pp);
            noRoot = k.card();
            Kit.Row r = k.row(act.getString(R.string.root_cp), act.getString(R.string.root_cp_sub), NeedsRoot.info(act, k));
            noRoot.addView(r.view);
            noRoot.setPadding(noRoot.getPaddingLeft(), k.dp(12), noRoot.getPaddingRight(), k.dp(12));
            view.addView(noRoot);
            Kit.shown(view, false);
        }

        void refresh() {
            String n = Profiles.name();
            boolean bad = Profiles.installed() && !Profiles.problem().isEmpty();
            Kit.shown(view, !n.isEmpty() || bad);
            boolean root = bad && dev.ex5.carkit.core.Root.refused();
            Kit.shown(view.getChildAt(0), !n.isEmpty() && !root);
            Kit.shown(noRoot, root);
            Kit.put(row.title, act.getString(R.string.cp_driver, n));
            k.problem(problem, bad && !root ? act.getString(R.string.cp_problem) : "", Kit.WARN, bad ? act.getString(R.string.cp_problem_fix, Profiles.problem()) : "");
        }
    }

    static final class Box {
        final LinearLayout view;
        private final android.widget.TextView title, text;
        private final Button imp, openMain, openToo;
        private final Activity act;
        private final String where;

        /** where: where the switches are in Custom Profiles, "" = not said. */
        Box(Activity act, Kit k, String where, Runnable afterImport) {
            this.act = act;
            this.where = where;
            view = k.vertical();
            view.setBackground(k.round(R.color.accent_soft, 24));
            view.setPadding(k.dp(32), k.dp(24), k.dp(32), k.dp(24));
            title = k.text("", Kit.CHILD_TITLE, R.color.text);
            title.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
            text = k.text("", Kit.CHILD_SUB, R.color.dim);
            text.setPadding(0, k.dp(8), 0, k.dp(20));
            text.setLineSpacing(k.dp(6), 1f);
            view.addView(title);
            view.addView(text);
            // the next step first and in blue: importing, later switching off there
            Kit.Flow buttons = new Kit.Flow(act, k.dp(16), k.dp(12));
            imp = k.button(act.getString(R.string.cp_import), true, v -> importDialog(act, k, afterImport));
            openMain = k.button(act.getString(R.string.cp_open), true, v -> open(act));
            openToo = k.button(act.getString(R.string.cp_open), false, v -> open(act));
            for (Button b : new Button[] { imp, openMain, openToo }) buttons.addView(b, new android.view.ViewGroup.LayoutParams(Kit.WRAP, k.dp(80)));
            view.addView(buttons, new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP);
            lp.topMargin = k.dp(16);
            lp.bottomMargin = k.dp(16);
            view.setLayoutParams(lp);
            Kit.shown(view, false);
        }

        /** there: the switches on in Custom Profiles; ready: Carkit's own is set up and waits. */
        void refresh(List<String> there, boolean ready) {
            Kit.shown(view, !there.isEmpty());
            if (there.isEmpty()) return;
            String w = whose(act);
            Kit.put(title, act.getString(ready ? R.string.cp_ready : R.string.cp_does, w));
            StringBuilder b = new StringBuilder(ready ? act.getString(R.string.cp_ready_text) : act.getString(R.string.cp_does_text));
            for (String s : there) b.append("\n•  ").append(s);
            if (!where.isEmpty()) b.append("\n").append(where);
            Kit.put(text, b);
            Kit.shown(imp, !ready);
            Kit.shown(openToo, !ready);
            Kit.shown(openMain, ready);
        }
    }

    /** What would be taken, driver by driver, then the import. */
    static void importDialog(Activity act, Kit k, Runnable after) {
        CpState s = Profiles.cp();
        if (s == null) {
            k.snackbar(act.getString(R.string.cp_problem));
            return;
        }
        List<CharSequence> p = new ArrayList<>();
        for (int n : s.inUse()) {
            List<String> l = CpImport.lines(s, n);
            if (l.isEmpty()) continue;
            StringBuilder b = new StringBuilder();
            if (s.profilesOn()) b.append(s.name(n)).append('\n');
            for (int i = 0; i < l.size(); i++) b.append(i == 0 ? "•  " : "\n•  ").append(l.get(i));
            android.text.SpannableString t = new android.text.SpannableString(b);
            if (s.profilesOn()) t.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, s.name(n).length(), 0);
            p.add(t);
        }
        if (p.isEmpty()) {
            Kit.Box box = k.box(act.getString(R.string.cp_import_title), false);
            box.paragraph(act.getString(R.string.cp_import_none));
            box.button(act.getString(R.string.ok), 1, box.dialog::dismiss);
            box.show();
            return;
        }
        p.add(act.getString(R.string.cp_import_after));
        k.confirm(act.getString(R.string.cp_import_title), false, act.getString(R.string.cp_import_yes), 1, () -> {
            CpImport.run(act, s);
            for (String a : new String[] { ComfortModule.ACTION_SETTINGS, AmbientModule.ACTION_SETTINGS, NightModule.ACTION_SETTINGS }) CoreService.start(act, new Intent(a));
            k.snackbar(act.getString(R.string.cp_imported));
            after.run();
        }, p.toArray(new CharSequence[0]));
    }

    static View gap(Kit k) { return k.space(1, k.dp(16)); }
}
