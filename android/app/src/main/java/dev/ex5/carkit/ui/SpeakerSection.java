package dev.ex5.carkit.ui;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import dev.ex5.carkit.R;
import dev.ex5.carkit.core.CoreService;
import dev.ex5.carkit.speaker.Gain;
import dev.ex5.carkit.speaker.SpeakerModule;
import dev.ex5.carkit.speaker.SpeakerSettings;

/**
 * Loudspeaker (0.6.0; 0.6.8 laid out again; 0.7.1 in the
 * 0.7.0 frame: Kit's note and list dialog, "Sound settings" with the settings icon, Technical details as on every page):
 *   - "Talk to people outside": the Talk button, its state, the level, the volume (a mark at 100 % = "Normal");
 *   - "While you talk": the safety note, the longest talk, whether a talk is possible now;
 *   - "Sound settings" (closed): the Microphone card (echo and feedback control, measuring the echo, which
 *     microphone in a list, the sound processing, extra gain (only with the control off), delay) and "If something goes wrong" (test the outside speaker, turn the warning sound
 *     back on; both only while not talking);
 *   - About, and Technical details (the live values).
 * 0.11.0: what plays outside is chosen above the button: the microphone, the car's sound (the other apps'; it goes on
 * when the page is left and has no longest time) or both; its volumes; the speed it stops at.
 * "Turn the warning sound back on" also shows under the problem line when Carkit could not tell whether the warning
 * sound came back. Removed from the screen in 0.6.8: "AVAS while talking: leave running" (a test switch whose test
 * choice makes a talk fail; still over ADB, speakerStopAvas). Leaving the page ends a talk.
 */
public final class SpeakerSection extends Section {
    public static final int REQUEST_MIC = 4711;
    private final SpeakerSettings settings;
    private Kit.Hero hero;
    private Kit.Problem problem;
    private LinearLayout problemAction;
    private Button talk;
    private TextView talkState, volumeText, checkText, restoreText, details;
    private View meterFill;
    private FrameLayout meter;
    private Kit.SliderRow volume;
    private TextView figVolume, figMax;
    private Switch echo;
    private Kit.SliderRow maxStep, boostStep, bufferStep;
    private Kit.SliderRow carOut, carIn, stopStep, trimStep;
    private RadioGroup what;
    private Switch inStep, noAsk;
    private Kit.Row rowWhat, rowInStep, rowNoAsk;
    private Kit.Row rowCar, rowInput, rowEcho, rowCheck, rowRestore;
    private Button checkButton, restoreButton, measureButton;
    private Kit.Row rowMeasure;
    private RadioGroup source;
    private boolean talking;
    private boolean pendingTalk;
    private Kit.Box micDialog;

    public SpeakerSection(Activity act, Kit k, Host host) {
        super("speaker", R.drawable.ic_speaker, act.getString(R.string.nav_speaker), act, k, host);
        settings = new SpeakerSettings(act);
    }

    @Override protected View build() {
        LinearLayout page = page();
        hero = k.hero(R.drawable.ic_speaker, act.getString(R.string.ls_title), null);
        figVolume = k.figure(hero, act.getString(R.string.ls_volume));
        figMax = k.figure(hero, act.getString(R.string.ls_max_short));
        page.addView(hero.view);
        problem = track(k.problem());
        page.addView(problem.view, gapTop());
        // the one fix a person can do from here: under the problem line, only when it applies
        problemAction = k.horizontal();
        problemAction.setPadding(k.dp(32), k.dp(4), k.dp(32), k.dp(8));
        problemAction.addView(k.button(act.getString(R.string.ls_restore_row), true, v -> restore()));
        Kit.shown(problemAction, false);
        page.addView(problemAction);

        // ---- Card A: Talk, its state, the level, the volume
        LinearLayout left = k.card(act.getString(R.string.ls_group_talk));
        painted = -1; meterColour = -1;
        what = k.segments(new String[] { act.getString(R.string.ls_what_mic), act.getString(R.string.ls_what_car), act.getString(R.string.ls_what_both) },
                new int[] { R.id.rb_ls_what_mic, R.id.rb_ls_what_car, R.id.rb_ls_what_both });
        k.onSegment(what, id -> {
            settings.setWhat(id == R.id.rb_ls_what_car ? SpeakerSettings.CAR : id == R.id.rb_ls_what_both ? SpeakerSettings.BOTH : SpeakerSettings.MIC);
            tell(SpeakerModule.ACTION_SETTINGS);
            refresh(Snap.take(act, true));
        });
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(Kit.MATCH, k.dp(92));
        wp.topMargin = k.dp(12);
        left.addView(what, wp);
        rowWhat = k.row(act.getString(R.string.ls_what_mic), "", null);
        Kit.shown(rowWhat.title, false);
        rowWhat.view.setMinimumHeight(0);
        left.addView(rowWhat.view);
        talk = new Button(act);
        talk.setAllCaps(false);
        talk.setTextSize(TypedValue.COMPLEX_UNIT_SP, 44);
        talk.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        talk.setStateListAnimator(null);
        talk.setElevation(0);
        talk.setOnClickListener(v -> pressTalk());
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(Kit.MATCH, k.dp(200));
        tp.topMargin = k.dp(12);
        left.addView(talk, tp);
        talkState = k.text("", Kit.BODY, R.color.dim);
        talkState.setGravity(Gravity.CENTER_HORIZONTAL);
        talkState.setPadding(0, k.dp(18), 0, k.dp(12));
        left.addView(talkState);
        meter = new FrameLayout(act);
        meter.setBackground(k.round(R.color.field, 10));
        meterFill = new View(act);
        meterFill.setBackground(k.round(R.color.good, 10));
        // the level is a scale, not a width: no layout pass each second, so the screen can be idle (uiautomator)
        meterFill.setPivotX(0f);
        meterFill.setScaleX(0f);
        meter.addView(meterFill, new FrameLayout.LayoutParams(Kit.MATCH, Kit.MATCH));
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(Kit.MATCH, k.dp(20));
        mp.bottomMargin = k.dp(12);
        left.addView(meter, mp);
        left.addView(k.divider());
        // 0.8.3: the volume is the slider every range has (5 % steps, the mark at 100 % "Normal"), written while dragging
        volume = k.slider(act.getString(R.string.ls_volume), null, false,
                k.bar().range(0, Gain.VOLUME_MAX, 5, null).mark(100, act.getString(R.string.ls_volume_normal)),
                v -> v + " %", v -> { settings.setVolume(v); tell(SpeakerModule.ACTION_SETTINGS); });
        volume.live = true;
        volumeText = volume.value;
        carOut = k.slider(act.getString(R.string.ls_car_out), null, false, k.bar().range(0, 100, 5, null),
                v -> v + "\u202f%", v -> { settings.setMusicVolume(v); tell(SpeakerModule.ACTION_SETTINGS); });
        carOut.live = true;
        carIn = k.slider(act.getString(R.string.ls_car_in), act.getString(R.string.ls_car_in_sub), false, k.bar().range(0, 100, 5, null),
                v -> v == 0 ? act.getString(R.string.ls_silent) : v + "\u202f%", v -> { settings.setInsideVolume(v); tell(SpeakerModule.ACTION_SETTINGS); });
        carIn.live = true;
        k.rows(left, volume.view, carOut.view, carIn.view);

        // ---- Card B: while you talk
        LinearLayout right = k.card(act.getString(R.string.ls_group_safety));
        right.addView(k.note(act.getString(R.string.ls_safety)).view);
        maxStep = k.slider(act.getString(R.string.ls_max), act.getString(R.string.ls_max_sub), false,
                k.bar().range(SpeakerSettings.MAX_MIN, SpeakerSettings.MAX_MAX, 30, null), v -> clock(v), v -> set("maxSec", v));
        stopStep = k.slider(act.getString(R.string.ls_stop_speed), act.getString(R.string.ls_stop_speed_sub), false,
                k.bar().range(0, SpeakerSettings.STOP_MAX, 5, null), v -> speed(v), v -> { settings.setStopKmh(v); tell(SpeakerModule.ACTION_SETTINGS); refresh(Snap.take(act, true)); });
        rowCar = k.row(act.getString(R.string.ls_car_now), "", null);
        k.rows(right, stopStep.view, maxStep.view, rowCar.view);
        page.addView(columnsWeighted(left, right), gapTop());

        // ---- Sound settings (closed): the microphone, and what to do if something goes wrong
        Kit.Expander adv = track(k.expander(R.drawable.ic_settings, act.getString(R.string.ls_advanced), R.color.accent));
        // 0.11.0: the car's sound: inside and outside together, and Android's question
        LinearLayout car = k.card(act.getString(R.string.ls_what_car));
        inStep = k.toggle(on -> { settings.setInStep(on); tell(SpeakerModule.ACTION_SETTINGS); refresh(Snap.take(act, true)); });
        rowInStep = k.row(act.getString(R.string.ls_in_step), act.getString(R.string.ls_in_step_sub), inStep);
        trimStep = k.slider(act.getString(R.string.ls_trim), act.getString(R.string.ls_trim_sub), false,
                k.bar().range(-SpeakerSettings.TRIM_MAX, SpeakerSettings.TRIM_MAX, 10, 0), v -> (v > 0 ? "+" : "") + v + "\u202fms", v -> { settings.setTrimMs(v); tell(SpeakerModule.ACTION_SETTINGS); });
        noAsk = k.toggle(on -> { CoreService.start(act, new Intent(SpeakerModule.ACTION_ASK).putExtra(SpeakerModule.EXTRA_ON, !on)); refresh(Snap.take(act, true)); });
        rowNoAsk = k.row(act.getString(R.string.ls_no_ask), act.getString(R.string.ls_no_ask_sub), noAsk);
        k.rows(car, rowInStep.view, trimStep.view, rowNoAsk.view);
        adv.body.addView(car, new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP));
        LinearLayout mic = k.card(act.getString(R.string.ls_mic_card));
        echo = k.toggle(on -> { settings.setEcho(on); tell(SpeakerModule.ACTION_SETTINGS); refresh(Snap.take(act, true)); });
        rowEcho = k.row(act.getString(R.string.ls_echo), act.getString(R.string.ls_echo_sub), echo);
        rowEcho.view.setOnClickListener(v -> echo.toggle());     // the whole row switches
        // 0.8.2: measure the way back from the outside speaker into the microphone (a quiet 3 s sweep outside)
        measureButton = k.button(act.getString(R.string.ls_measure), false, v -> { tell(SpeakerModule.ACTION_MEASURE); refresh(Snap.take(act, true)); });
        rowMeasure = k.row(act.getString(R.string.ls_measure_row), "", measureButton);
        rowInput = k.row(act.getString(R.string.ls_input), "", k.button(act.getString(R.string.ls_input_next), false, v -> showMicDialog()));
        // sound processing: the title and its note on one row, the five choices under it at full width
        Kit.Row rowSource = k.row(act.getString(R.string.ls_source), act.getString(R.string.ls_source_sub), null);
        rowSource.view.setPadding(0, k.dp(16), 0, k.dp(8));
        source = k.segments(new String[] { act.getString(R.string.ls_src_mic), act.getString(R.string.ls_src_call), act.getString(R.string.ls_src_search),
                act.getString(R.string.ls_src_camcorder), act.getString(R.string.ls_src_raw) },
                new int[] { R.id.rb_ls_mic, R.id.rb_ls_call, R.id.rb_ls_search, R.id.rb_ls_camcorder, R.id.rb_ls_raw });
        k.onSegment(source, id -> { settings.setSource(sourceFor(id)); tell(SpeakerModule.ACTION_SETTINGS); refresh(Snap.take(act, true)); });
        LinearLayout processing = k.vertical();
        processing.addView(rowSource.view);
        LinearLayout.LayoutParams segp = new LinearLayout.LayoutParams(Kit.MATCH, k.dp(92));
        segp.bottomMargin = k.dp(20);
        processing.addView(source, segp);
        boostStep = k.slider(act.getString(R.string.ls_boost), act.getString(R.string.ls_boost_sub), false,
                k.bar().range(0, 30, 3, null), v -> "+" + v + "\u202fdB", v -> set("boostDb", v));
        bufferStep = k.slider(act.getString(R.string.ls_buffer), act.getString(R.string.ls_buffer_sub), false,
                k.bar().range(40, 500, 20, null), v -> v + "\u202fms", v -> set("bufferMs", v));
        k.rows(mic, rowEcho.view, rowMeasure.view, rowInput.view, processing, boostStep.view, bufferStep.view);
        adv.body.addView(mic, gapTop());

        LinearLayout trouble = k.card(act.getString(R.string.ls_trouble));
        checkButton = k.button(act.getString(R.string.ls_check), false, v -> { tell(SpeakerModule.ACTION_CHECK); refresh(Snap.take(act, true)); });
        rowCheck = k.row(act.getString(R.string.ls_check_row), act.getString(R.string.ls_check_sub), checkButton);
        checkText = k.text("", Kit.SUB, R.color.dim);
        checkText.setPadding(0, 0, 0, k.dp(16));
        LinearLayout checkBlock = k.vertical();
        checkBlock.addView(rowCheck.view);
        checkBlock.addView(checkText);
        restoreButton = k.button(act.getString(R.string.ls_restore), false, v -> restore());
        rowRestore = k.row(act.getString(R.string.ls_restore_row), act.getString(R.string.ls_restore_sub), restoreButton);
        restoreText = k.text("", Kit.SUB, R.color.dim);
        restoreText.setPadding(0, 0, 0, k.dp(16));
        LinearLayout restoreBlock = k.vertical();
        restoreBlock.addView(rowRestore.view);
        restoreBlock.addView(restoreText);
        k.rows(trouble, checkBlock, restoreBlock);
        adv.body.addView(trouble, gapTop());
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP);
        ap.topMargin = k.dp(12);
        page.addView(adv.view, ap);

        about(page, act.getString(R.string.ls_note));
        Kit.Expander tech = details(page, act.getString(R.string.ls_echo_note), act.getString(R.string.ls_tech_text));
        details = k.paragraph("");
        tech.body.addView(details, 0);
        return page;
    }

    /** Card A wider than card B (58 / 42). */
    private LinearLayout columnsWeighted(View left, View right) {
        LinearLayout row = k.horizontal();
        row.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(0, Kit.MATCH, 58f);
        LinearLayout.LayoutParams b = new LinearLayout.LayoutParams(0, Kit.MATCH, 42f);
        b.setMarginStart(k.dp(Kit.GAP));
        row.addView(left, a);
        row.addView(right, b);
        return row;
    }

    private static String sourceFor(int id) {
        if (id == R.id.rb_ls_call) return "voice_communication";
        if (id == R.id.rb_ls_search) return "voice_recognition";
        if (id == R.id.rb_ls_camcorder) return "camcorder";
        if (id == R.id.rb_ls_raw) return "unprocessed";
        return "mic";
    }

    private static int idFor(String source) {
        switch (source) {
            case "voice_communication": return R.id.rb_ls_call;
            case "voice_recognition": return R.id.rb_ls_search;
            case "camcorder": return R.id.rb_ls_camcorder;
            case "unprocessed": return R.id.rb_ls_raw;
            default: return R.id.rb_ls_mic;
        }
    }

    private void set(String key, int v) {
        switch (key) {
            case "maxSec": settings.setMaxSec(v); break;
            case "boostDb": settings.setBoostDb(v); break;
            default: settings.setBufferMs(v); break;
        }
        tell(SpeakerModule.ACTION_SETTINGS);
        refresh(Snap.take(act, true));
    }

    private void restore() {
        tell(SpeakerModule.ACTION_RESTORE);
        refresh(Snap.take(act, true));
    }

    // ---------------------------------------------------------------- the microphone list

    /** "Automatic (recommended)", then each microphone Android lists (and the one chosen, if it is not one of them). */
    private List<String[]> micChoices(JSONObject o) {
        List<String[]> l = new ArrayList<>();
        l.add(new String[] { "", act.getString(R.string.ls_input_auto) });
        JSONArray in = o == null ? null : o.optJSONArray("inputs");
        String want = settings.input();
        boolean seen = want.isEmpty();
        if (in != null) for (int i = 0; i < in.length(); i++) {
            JSONObject d = in.optJSONObject(i);
            if (d == null) continue;
            String key = d.optString("key");
            if (!d.optBoolean("mic", false) && !key.equals(want)) continue;
            l.add(new String[] { key, d.optString("name", d.optString("label", key)) });
            seen |= key.equals(want);
        }
        if (!seen) l.add(new String[] { want, want + " (not there now)" });
        return l;
    }

    /** "Change…": Kit's list dialog (sized for this screen, the review's 2.8): tap a row to choose. */
    private void showMicDialog() {
        if (micDialog != null && micDialog.dialog.isShowing()) return;
        List<String[]> choices = micChoices(snapSpeaker(Snap.take(act, true)));
        String now = settings.input();
        String[] labels = new String[choices.size()];
        int chosen = 0;
        for (int i = 0; i < labels.length; i++) {
            labels[i] = choices.get(i)[1];
            if (choices.get(i)[0].equals(now)) chosen = i;
        }
        micDialog = k.listDialog(act.getString(R.string.ls_input), labels, chosen, at -> {
            settings.setInput(choices.get(at)[0]);
            tell(SpeakerModule.ACTION_SETTINGS);
            refresh(Snap.take(act, true));
        });
    }

    // ---------------------------------------------------------------- Talk

    private void pressTalk() {
        if (talking) { talk(false); return; }
        if (act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingTalk = true;
            act.requestPermissions(new String[] { Manifest.permission.RECORD_AUDIO }, REQUEST_MIC);
            return;
        }
        talk(true);
    }

    private void talk(boolean on) {
        // the car's sound: Android asks first (ProjectionActivity starts it then); not when it could not start anyway
        if (on && !SpeakerSettings.MIC.equals(settings.what()) && Snap.bool(snapSpeaker(Snap.take(act, true)), "allowed", false)) {
            act.startActivity(new Intent(act, dev.ex5.carkit.speaker.ProjectionActivity.class));
            return;
        }
        CoreService.start(act, new Intent(SpeakerModule.ACTION_TALK).putExtra(SpeakerModule.EXTRA_ON, on).putExtra(SpeakerModule.EXTRA_WHO, "the Talk button"));
        talking = on;
        paintTalk(on, on ? "Starting…" : "Stopping…");
    }

    /** The answer to the microphone permission request (from MainActivity). */
    public void onPermission(boolean granted) {
        if (pendingTalk && granted) talk(true);
        pendingTalk = false;
        if (built()) refresh(Snap.take(act, true));
    }

    /** The page was left (another page, another app, the screen off): a talk ends. */
    @Override public void onLeave() {
        if (talking) CoreService.start(act, new Intent(SpeakerModule.ACTION_SCREEN_LEFT));
        talking = false;
        if (micDialog != null && micDialog.dialog.isShowing()) micDialog.dialog.dismiss();
    }

    /** Only what changed is set: a view set again each second keeps the screen from ever being idle. */
    private void paintTalk(boolean on, String text) {
        String w = settings.what();
        int name = w.equals(SpeakerSettings.MIC) ? on ? R.string.ls_stop : R.string.ls_talk
                : on ? R.string.ls_stop_car : w.equals(SpeakerSettings.CAR) ? R.string.ls_play : R.string.ls_play_talk;
        if (painted != name) {
            painted = name;
            talk.setText(act.getString(name));
            talk.setTextColor(k.c(R.color.on_accent));
            talk.setBackground(k.pressable(on ? R.color.bad : R.color.accent, 100));
            talk.setContentDescription(act.getString(name));
        }
        if (text != null) Kit.put(talkState, text);
    }
    private int painted = -1, meterColour = -1;

    static JSONObject snapSpeaker(Snap s) { return s.obj("speaker"); }

    @Override public void refresh(Snap s) {
        if (!built()) return;
        JSONObject o = snapSpeaker(s);
        String state = Snap.str(o, "state", "off");
        boolean active = state.equals("connecting") || state.equals("starting") || state.equals("live");
        boolean busy = active || state.equals("stopping");
        talking = active;
        k.hero(hero, state(s));
        String line;
        switch (state) {
            case "connecting": case "starting": line = "Starting…"; break;
            case "live": line = playing(o) ? carLine(o) : "Live · " + clock(Snap.num(o, "secondsLeft", 0)) + " left"; break;
            case "stopping": line = "Stopping…"; break;
            default: {
                String stop = Snap.str(o, "lastStop", "");
                line = !stop.isEmpty() ? "Stopped: " + stop : settings.what().equals(SpeakerSettings.MIC) ? "Press Talk and speak" : "Start the music, then press the button";
            }
        }
        paintTalk(active, line);
        // "Both": the microphone was off while the page was closed
        if (state.equals("live") && "both".equals(Snap.str(o, "playing", "")) && !Snap.bool(o, "carMic", true)) tell(SpeakerModule.ACTION_SCREEN_BACK);
        String w = settings.what();
        boolean withMic = !w.equals(SpeakerSettings.CAR), withCar = !w.equals(SpeakerSettings.MIC);
        k.checkRadio(what, w.equals(SpeakerSettings.CAR) ? R.id.rb_ls_what_car : w.equals(SpeakerSettings.BOTH) ? R.id.rb_ls_what_both : R.id.rb_ls_what_mic);
        for (int i = 0; i < what.getChildCount(); i++) Kit.usable(what.getChildAt(i), !busy);
        k.sub(rowWhat, withCar ? act.getString(withMic ? R.string.ls_what_both_sub : R.string.ls_what_car_sub) : "", R.color.dim);
        Kit.shown(rowWhat.view, withCar);
        Kit.put(volume.row.title, act.getString(withCar ? R.string.ls_volume_mic : R.string.ls_volume));
        Kit.put(carOut.row.title, act.getString(withMic ? R.string.ls_music_out : R.string.ls_car_out));
        Kit.put(carIn.row.title, act.getString(withMic ? R.string.ls_music_in : R.string.ls_car_in));
        Kit.shown(volume.view, withMic);
        Kit.shown(carOut.view, withCar);
        Kit.shown(carIn.view, withCar);
        Kit.shown(maxStep.view, !withCar);
        k.slide(carOut, settings.musicVolume());
        k.slide(carIn, settings.insideVolume());
        k.slide(stopStep, settings.stopKmh());
        k.slide(trimStep, settings.trimMs());
        k.check(inStep, settings.inStep());
        Kit.shown(trimStep.view, settings.inStep());
        k.check(noAsk, !Snap.bool(o, "asks", true));
        String askText = Snap.str(o, "askText", "");
        k.sub(rowNoAsk, act.getString(R.string.ls_no_ask_sub) + (askText.isEmpty() || askText.equals("…") ? "" : " · Not changed: " + askText), askText.length() > 1 ? R.color.warn : R.color.dim);
        String why = Snap.str(o, "insideWhy", "");
        k.sub(carIn.row, withCar && state.equals("live") && !why.isEmpty() ? "Use the car's own volume: " + why : act.getString(R.string.ls_car_in_sub), why.isEmpty() ? R.color.dim : R.color.warn);
        boolean enabled = !state.equals("stopping");
        if (talk.isEnabled() != enabled) { talk.setEnabled(enabled); talk.setAlpha(enabled ? 1f : 0.5f); }
        long in = Snap.num(o, "inputDb", -90);
        float frac = state.equals("live") ? Math.max(0f, Math.min(1f, (in + 60) / 60f)) : 0f;
        if (Math.abs(meterFill.getScaleX() - frac) > 0.005f) meterFill.setScaleX(frac);
        int colour = Snap.num(o, "limitingDb", 0) > 6 ? R.color.warn : R.color.good;
        if (meterColour != colour) { meterColour = colour; meterFill.setBackground(k.round(colour, 10)); }
        k.slide(volume, settings.volume());
        k.slide(maxStep, settings.maxSec());
        k.slide(boostStep, settings.boostDb());
        k.slide(bufferStep, settings.bufferMs());
        Kit.put(figVolume, withMic ? volume.value.getText() : carOut.value.getText());
        Kit.put(figMax, withCar ? act.getString(R.string.ls_no_limit) : clock(settings.maxSec()));
        k.checkRadio(source, idFor(settings.source()));
        k.check(echo, settings.echo());
        String speed = o != null && o.has("speedKmh") && !o.isNull("speedKmh") ? o.optDouble("speedKmh") + " km/h" : "";
        boolean allowed = Snap.bool(o, "allowed", false);
        boolean known = Snap.bool(o, "carKnown", false);
        String now = !known ? "The car is not connected yet"
                : allowed ? (!speed.isEmpty() && o.optDouble("speedKmh") > 2 ? Math.round(o.optDouble("speedKmh")) + " km/h" : "Standing still") + (withCar ? " · Possible" : " · Talk possible")
                : (!speed.isEmpty() && o.optDouble("speedKmh") > 2 ? (settings.stopKmh() == 0 ? "Moving" : "Faster than " + settings.stopKmh() + " km/h") + (withCar ? " · Not possible" : " · Talk not possible") : Snap.str(o, "blockReason", "Talk not possible now"));
        k.sub(rowCar, now, allowed ? R.color.good : R.color.dim);
        k.sub(rowInput, inputLabel(o), R.color.dim);
        k.sub(rowEcho, echoLine(o), R.color.dim);
        k.sub(rowMeasure, measureLine(o), R.color.dim);
        Kit.usable(measureButton, !busy && allowed);
        Kit.shown(boostStep.view, !settings.echo());       // the control sets the level itself
        // the result under the button that was pressed
        String check = Snap.str(o, "checkText", "");
        String cs = Snap.str(o, "check", "");
        boolean restoring = "restore".equals(Snap.str(o, "checkKind", ""));
        int tint = "failed".equals(cs) ? R.color.warn : "ok".equals(cs) ? R.color.good : R.color.dim;
        Kit.put(checkText, restoring ? "" : check);
        Kit.put(restoreText, restoring ? check : "");
        k.tint(checkText, tint);
        k.tint(restoreText, tint);
        Kit.shown(checkText, !restoring && !check.isEmpty());
        Kit.shown(restoreText, restoring && !check.isEmpty());
        boolean sideBusy = "running".equals(cs);
        Kit.usable(checkButton, !busy && !sideBusy);
        Kit.usable(restoreButton, !busy && !sideBusy);

        String issue = "";
        String fix = "";
        boolean avasUnknown = "unknown".equals(Snap.str(o, "avasAfter", ""));
        if (o == null) issue = "";
        else if (!Snap.bool(o, "micPermission", false)) {
            issue = "Carkit may not use the microphone yet: press Talk to allow it";
            fix = userCmd("RECORD_AUDIO");
        } else if (state.equals("live") && Snap.bool(o, "carForbidden", false)) issue = "The app playing now doesn't let its sound be copied: outside stays silent. Another app may work";
        else if (!active && avasUnknown) issue = "The pedestrian warning sound may still be off: Carkit could not check after the last talk";
        else if (!active && !Snap.str(o, "refused", "").isEmpty() && !allowed) issue = Snap.str(o, "refused", "");
        else if (!active && !Snap.str(o, "lastError", "").isEmpty() && state.equals("off") && Snap.str(o, "lastStop", "").startsWith("failed")) issue = "The last talk failed: " + Snap.str(o, "lastError", "");
        k.problem(problem, issue, Kit.WARN, fix);
        Kit.shown(problemAction, !busy && avasUnknown && issue.startsWith("The pedestrian"));
        Kit.put(details, o == null ? "" : "Now: " + Snap.pairs(o, "inputs", "password"));
    }

    /** The echo and feedback control's note: what it does, and what it found. */
    private String echoLine(JSONObject o) {
        String base = act.getString(R.string.ls_echo_sub);
        if (!settings.echo()) return "Off · the plain sound of earlier versions: the outside speaker can ring and howl";
        long ms = Snap.num(o, "echoDelayMs", -1);
        long howls = Snap.num(o, "howls", 0);
        String found = Snap.bool(o, "echoFound", false) && ms > 0 ? " · the echo comes back " + ms + " ms later" : "";
        return base + found + (howls > 0 ? " · stopped " + howls + (howls == 1 ? " howl" : " howls") : "");
    }

    /** The measurement's note: when the way back was measured on this car, or that the one from another EX5 is used. */
    private String measureLine(JSONObject o) {
        String sub = act.getString(R.string.ls_measure_sub);
        long at = Snap.num(o, "measureAt", 0);
        String way = Snap.str(o, "wayBack", "");
        if (at > 0) {
            String r = Snap.str(o, "measure", "");
            String when = new java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.UK).format(new java.util.Date(at));
            return sub + " · last measured " + when + (r.startsWith("no echo") ? " (no echo heard: nothing changed)" : "");
        }
        return sub + (way.startsWith("measured on this car") ? " · " + way : " · not measured by this Carkit yet: the one measured on another EX5 is used");
    }

    private String inputLabel(JSONObject o) {
        String want = settings.input();
        if (want.isEmpty()) return "Automatic";
        for (String[] c : micChoices(o)) if (c[0].equals(want)) return c[1];
        return want + " (not there now)";
    }

    private static boolean playing(JSONObject o) { String p = Snap.str(o, "playing", ""); return p.equals("car") || p.equals("both"); }

    private String carLine(JSONObject o) {
        String s = Snap.num(o, "carDb", -90) <= -70 ? "Live · waiting for music" : "Live · playing outside";
        if (Snap.bool(o, "carInStep", false)) return s + ", inside in step";
        long ms = Snap.num(o, "carDelayMs", -1);
        return s + (settings.inStep() && Snap.str(o, "insideWhy", "").isEmpty() || ms < 0 ? "" : ", " + ms + " ms after inside");
    }

    private String speed(int kmh) { return kmh == 0 ? act.getString(R.string.ls_standing) : act.getString(R.string.ls_faster, kmh); }

    static String clock(long sec) { return (sec / 60) + ":" + String.format(java.util.Locale.US, "%02d", sec % 60); }

    /** The Loudspeaker in one line (the page's header and the Overview tile). */
    public static State state(Snap s) {
        JSONObject o = snapSpeaker(s);
        String st = Snap.str(o, "state", "off");
        switch (st) {
            case "connecting": case "starting": return State.of(true, "Starting…", Kit.NEUTRAL);
            case "live": return State.of(true, playing(o) ? "Live · the car's sound" : "Live · " + clock(Snap.num(o, "secondsLeft", 0)) + " left", Kit.GOOD);
            case "stopping": return State.of(true, "Stopping…", Kit.NEUTRAL);
            default:
                if (o != null && !Snap.bool(o, "allowed", false)) {
                    String why = Snap.str(o, "blockReason", "");
                    if (!Snap.bool(o, "micPermission", true)) return State.of(false, "Not possible: the microphone is not allowed yet", Kit.NEUTRAL);
                    if (!Snap.bool(o, "carKnown", false) || why.contains("not known")) return State.of(false, "Waiting for the car…", Kit.NEUTRAL);
                    if (why.startsWith("Only up to")) return State.of(false, "Not possible: faster than " + Snap.num(o, "stopKmh", 0) + " km/h", Kit.NEUTRAL);
                    if (why.startsWith("Only while")) return State.of(false, "Not possible: the car is moving", Kit.NEUTRAL);
                    return State.of(false, "Not possible: " + lower(why.isEmpty() ? "not now" : why), Kit.NEUTRAL);
                }
                return State.of(false, "Ready", Kit.GOOD);
        }
    }

    private static String lower(String s) { return s.isEmpty() ? s : Character.toLowerCase(s.charAt(0)) + s.substring(1); }
}
