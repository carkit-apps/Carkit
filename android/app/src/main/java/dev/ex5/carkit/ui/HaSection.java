package dev.ex5.carkit.ui;

import android.app.Activity;
import android.content.Intent;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import dev.ex5.carkit.R;
import dev.ex5.carkit.ha.HaLink;
import dev.ex5.carkit.ha.HaSettings;
import dev.ex5.carkit.ha.Tls;
import dev.ex5.carkit.ha.TlsChoice;

/**
 * Home Assistant (0.7.0): the master switch in the header (every card depends on it), the connection (always
 * shown: it is filled in before turning on), more settings (closed), and what Carkit shares (only while on). Edits
 * show a sticky "Changes not saved yet" bar; leaving the page with unsaved edits asks first.
 */
public final class HaSection extends Section {
    private static final int PICK_CA = 41;

    private final HaSettings settings;
    private Kit.Hero hero;
    private Kit.Problem problem;
    private Switch swHa, swTls, swAway;
    private Kit.Field hostF, port, user, password, name, prefix, discovery, awayUrl;
    private Kit.SubGroup tlsGroup, userGroup, awayGroup;
    private Kit.Row rowTls, rowCa, rowFound, rowAway;
    private LinearLayout foundBox;
    private View foundLine;
    private TextView print;
    private Button btCaRemove, btFound, btAwayRemove;
    private LinearLayout sensorsCard;
    private Kit.SaveBar saveBar;
    private TextView details;
    private boolean filling;
    private final java.util.List<Switch> sensorSwitches = new java.util.ArrayList<>();
    private final java.util.List<Kit.Row> sensorRows = new java.util.ArrayList<>();
    private android.content.SharedPreferences haPrefs;

    public HaSection(Activity act, Kit k, Host host) {
        super("ha", R.drawable.ic_home, act.getString(R.string.nav_ha), act, k, host);
        settings = new HaSettings(act);
    }

    @Override protected View build() {
        LinearLayout page = page();
        swHa = k.toggle(on -> { settings.setEnabled(on); tell(HaLink.ACTION_SETTINGS); refresh(Snap.take(act, true)); });
        hero = k.hero(R.drawable.ic_home, act.getString(R.string.ha_title), swHa);
        swHa.setContentDescription(act.getString(R.string.ha_title));
        page.addView(hero.view);
        problem = track(k.problem());
        page.addView(problem.view, gapTop());

        int text = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        // ---- A: connection
        LinearLayout left = k.card(act.getString(R.string.ha_group_broker));
        hostF = k.field(act.getString(R.string.ha_host_hint), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, 380, null);
        port = k.field(act.getString(R.string.ha_port), InputType.TYPE_CLASS_NUMBER, 160, null);
        port.edit.setGravity(android.view.Gravity.CENTER);
        LinearLayout hostPort = k.horizontal();
        hostPort.setGravity(android.view.Gravity.TOP);
        hostPort.addView(hostF.view);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(Kit.WRAP, Kit.WRAP);
        pp.setMarginStart(k.dp(12));
        hostPort.addView(port.view, pp);
        Kit.Row rowHost = k.stacked(act.getString(R.string.ha_host), act.getString(R.string.ha_host_sub), hostPort);
        swTls = k.toggle(on -> {
            settings.setTls(on);
            settings.setTlsOffByHand(!on);
            showSaved();
            tell(HaLink.ACTION_SETTINGS);
            if (on) tell(HaLink.ACTION_TLS_TEST);
            refresh(Snap.take(act, true));
        });
        // 0.8.7: Carkit tests by itself whether the server encrypts; the line says how it is, and why not
        rowTls = k.row(act.getString(R.string.ha_tls), "", swTls);
        tlsGroup = k.subGroup();
        // what the user can do about it: the server's name, its own certificate, or test again
        LinearLayout found = k.vertical();
        print = k.text("", 24, R.color.text);
        print.setTypeface(android.graphics.Typeface.MONOSPACE);
        print.setPadding(0, 0, 0, k.dp(16));
        found.addView(print);
        LinearLayout foundButtons = k.horizontal();
        btFound = k.button("", true, v -> onOffer());
        foundButtons.addView(btFound);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(Kit.WRAP, k.dp(88));
        ap.setMarginEnd(k.dp(16));
        btFound.setLayoutParams(ap);
        foundButtons.addView(k.button(act.getString(R.string.ha_tls_again), false, v -> { tell(HaLink.ACTION_TLS_TEST); refresh(Snap.take(act, true)); }));
        found.addView(foundButtons);
        rowFound = k.stacked("", "", found);
        rowFound.title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Kit.CHILD_TITLE);
        rowFound.sub.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Kit.CHILD_SUB);
        foundBox = k.vertical();
        foundBox.addView(rowFound.view);
        foundLine = k.divider();
        foundBox.addView(foundLine);
        tlsGroup.body.addView(foundBox);
        LinearLayout caButtons = k.horizontal();
        caButtons.addView(k.button(act.getString(R.string.ha_ca_pick), false, v -> pickCa()));
        btCaRemove = k.button(act.getString(R.string.ha_ca_remove), false, v -> { settings.setCa(""); settings.setPin(""); tell(HaLink.ACTION_SETTINGS); refresh(Snap.take(act, true)); });
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Kit.WRAP, k.dp(88));
        rp.setMarginStart(k.dp(16));
        caButtons.addView(btCaRemove, rp);
        rowCa = k.stacked(act.getString(R.string.ha_ca), act.getString(R.string.ha_ca_sub), caButtons);
        rowCa.title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Kit.CHILD_TITLE);
        rowCa.sub.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Kit.CHILD_SUB);
        tlsGroup.body.addView(rowCa.view);
        user = k.field("", text, 420, null);
        Kit.Row rowUser = k.stacked(act.getString(R.string.ha_user), null, user.view);
        userGroup = k.subGroup();
        password = k.field("", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 420, null);
        password.edit.setTypeface(android.graphics.Typeface.DEFAULT);
        Kit.Row rowPassword = k.stacked(act.getString(R.string.ha_password), null, password.view);
        rowPassword.title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Kit.CHILD_TITLE);
        k.children(userGroup, rowPassword.view);
        left.addView(rowHost.view);
        left.addView(k.divider());
        left.addView(rowTls.view);
        left.addView(tlsGroup.view);
        left.addView(k.divider());
        left.addView(rowUser.view);
        left.addView(userGroup.view);

        // ---- B: also away from home (0.13.0), then more settings (closed)
        LinearLayout rightCol = k.vertical();
        LinearLayout awayCard = k.card(act.getString(R.string.ha_group_away));
        swAway = k.toggle(on -> { settings.setAway(on); tell(HaLink.ACTION_SETTINGS); refresh(Snap.take(act, true)); });
        rowAway = k.row(act.getString(R.string.ha_away), "", swAway);
        awayGroup = k.subGroup();
        // Readable while it is typed (a long one, and Home Assistant doesn't say when it is wrong); once saved it is never shown again.
        awayUrl = k.field("", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, 480, null);
        awayUrl.edit.setTypeface(android.graphics.Typeface.DEFAULT);
        LinearLayout address = k.horizontal();
        address.setGravity(android.view.Gravity.TOP);
        address.addView(awayUrl.view);
        btAwayRemove = k.button(act.getString(R.string.ha_ca_remove), false, v -> {
            settings.setAwayUrl("");
            fill();
            dirtyChanged();
            tell(HaLink.ACTION_SETTINGS);
            refresh(Snap.take(act, true));
        });
        LinearLayout.LayoutParams ar = new LinearLayout.LayoutParams(Kit.WRAP, k.dp(88));
        ar.setMarginStart(k.dp(16));
        address.addView(btAwayRemove, ar);
        Kit.Row rowAddress = k.stacked(act.getString(R.string.ha_away_url), act.getString(R.string.ha_away_url_sub), address);
        rowAddress.title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Kit.CHILD_TITLE);
        rowAddress.sub.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Kit.CHILD_SUB);
        k.children(awayGroup, rowAddress.view);
        awayCard.addView(rowAway.view);
        awayCard.addView(awayGroup.view);
        awayCard.addView(k.note(act.getString(R.string.ha_away_note)).view);
        LinearLayout.LayoutParams ac = new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP);
        ac.bottomMargin = k.dp(Kit.GAP);
        rightCol.addView(awayCard, ac);
        Kit.Expander more = track(k.expander(R.drawable.ic_settings, act.getString(R.string.ha_group_topics), R.color.accent));
        LinearLayout right = k.card();
        name = k.field(HaSettings.defaultDeviceName(), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS, 0, null);
        prefix = k.field("carkit/ex5", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, 0, null);
        discovery = k.field("homeassistant", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, 0, null);
        k.rows(right,
                k.stacked(act.getString(R.string.ha_device_name), act.getString(R.string.ha_device_name_sub), name.view).view,
                k.stacked(act.getString(R.string.ha_prefix), null, prefix.view).view,
                k.stacked(act.getString(R.string.ha_discovery), null, discovery.view).view);
        more.body.addView(right, new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP));
        rightCol.addView(more.view, new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP));
        LinearLayout cols = k.horizontal();
        cols.setGravity(android.view.Gravity.TOP);
        cols.addView(left, new LinearLayout.LayoutParams(0, Kit.WRAP, 1f));
        LinearLayout.LayoutParams b = new LinearLayout.LayoutParams(0, Kit.WRAP, 1f);
        b.setMarginStart(k.dp(Kit.GAP));
        cols.addView(rightCol, b);
        page.addView(cols, gapTop());

        // ---- C: what Carkit shares (only while on)
        sensorsCard = sensors();
        page.addView(sensorsCard, gapTop());

        about(page, act.getString(R.string.ha_about));
        Kit.Expander tech = details(page, act.getString(R.string.ha_note));
        details = k.paragraph("");
        tech.body.addView(details, 0);
        fill();

        TextWatcher watch = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b2, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b2, int c) { }
            @Override public void afterTextChanged(Editable s) { if (!filling) dirtyChanged(); }
        };
        for (Kit.Field f : new Kit.Field[] { hostF, port, user, password, name, prefix, discovery, awayUrl }) f.edit.addTextChangedListener(watch);
        saveBar = k.saveBar(act.getString(R.string.ha_unsaved), () -> { fill(); dirtyChanged(); }, this::save);
        // room under the last card for the bar
        page.setPadding(0, 0, 0, k.dp(180));
        return page;
    }

    /** True when a field differs from what is saved (an empty password or webhook field keeps the saved one). */
    private boolean dirty() {
        return !hostF.edit.getText().toString().trim().equals(settings.host())
                || !port.edit.getText().toString().trim().equals(String.valueOf(settings.port()))
                || !user.edit.getText().toString().trim().equals(settings.user())
                || !password.edit.getText().toString().isEmpty()
                || !awayUrl.edit.getText().toString().trim().isEmpty()
                || !name.edit.getText().toString().trim().equals(settings.deviceName())
                || !prefix.edit.getText().toString().trim().equals(settings.prefix())
                || !discovery.edit.getText().toString().trim().equals(settings.discovery());
    }

    private void dirtyChanged() {
        if (saveBar != null) Kit.shown(saveBar.view, dirty());
        k.showGroup(userGroup, !user.edit.getText().toString().trim().isEmpty());
    }

    @Override public boolean mayLeave(Runnable proceed) {
        if (!built() || !dirty()) { if (saveBar != null) Kit.shown(saveBar.view, false); return true; }
        Kit.Box box = k.box(act.getString(R.string.ha_leave_title), false);
        box.paragraph(act.getString(R.string.ha_leave_body));
        box.button(act.getString(R.string.discard), 0, () -> { box.dialog.dismiss(); fill(); Kit.shown(saveBar.view, false); proceed.run(); });
        box.button(act.getString(R.string.save), 1, () -> { box.dialog.dismiss(); if (save()) { Kit.shown(saveBar.view, false); proceed.run(); } });
        box.show();
        return false;
    }

    @Override public void onLeave() { if (saveBar != null) Kit.shown(saveBar.view, false); }

    /** "What Carkit shares": a row per entity with its value now and a switch, the groups in two columns. */
    private LinearLayout sensors() {
        haPrefs = Snap.prefs(act, "ha");
        LinearLayout card = k.card(act.getString(R.string.ha_group_sensors));
        TextView note = k.text(act.getString(R.string.ha_sensors_sub), Kit.SUB, R.color.dim);
        note.setPadding(0, 0, 0, k.dp(8));
        card.addView(note);
        LinearLayout cols = k.horizontal();
        cols.setGravity(android.view.Gravity.TOP);
        LinearLayout[] col = { k.vertical(), k.vertical() };
        LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(0, Kit.WRAP, 1f);
        LinearLayout.LayoutParams b = new LinearLayout.LayoutParams(0, Kit.WRAP, 1f);
        b.setMarginStart(k.dp(64));
        cols.addView(col[0], a);
        cols.addView(col[1], b);
        // Battery, Charging | Car, Lights, Home Wi-Fi: about the same height each side.
        int[] side = { 0, 0, 1, 1, 1 };
        for (int g = 0; g < HaSensors.GROUPS.length; g++) {
            LinearLayout c = col[side[g]];
            TextView h = k.title(HaSensors.GROUPS[g], 28);
            h.setTextColor(k.c(R.color.accent));
            h.setPadding(0, k.dp(c.getChildCount() == 0 ? 16 : 40), 0, k.dp(4));
            c.addView(h);
            boolean first = true;
            for (Object[] e : HaSensors.ALL) {
                if ((int) e[2] != g) continue;
                String key = (String) e[0];
                Switch sw = k.toggle(on -> {
                    haPrefs.edit().putBoolean(Contract.haSensorKey(key), on).commit();
                    tell(HaLink.ACTION_SETTINGS);
                });
                sw.setTag(key);
                Kit.Row r = k.row((String) e[1], "", sw);
                r.view.setMinimumHeight(k.dp(96));
                r.view.setPadding(0, k.dp(8), 0, k.dp(8));
                if (!first) c.addView(k.divider());
                c.addView(r.view);
                first = false;
                sensorSwitches.add(sw);
                sensorRows.add(r);
            }
        }
        card.addView(cols);
        return card;
    }

    private void refreshSensors(Snap s) {
        for (int i = 0; i < sensorSwitches.size(); i++) {
            Switch sw = sensorSwitches.get(i);
            String key = (String) sw.getTag();
            k.check(sw, HaSensors.enabled(haPrefs, key));
            String v = HaSensors.value(s, key);
            k.sub(sensorRows.get(i), v.isEmpty() ? "–" : v, v.isEmpty() ? R.color.faint : R.color.dim);
        }
    }

    /** The server and port as saved now (Carkit can change them itself: the port of the encrypted connection, the server's name). */
    private void showSaved() {
        boolean was = filling;
        filling = true;
        shown[0] = settings.host();
        shown[1] = String.valueOf(settings.port());
        hostF.edit.setText(shown[0]);
        port.edit.setText(shown[1]);
        filling = was;
    }

    /** What the server and port fields were filled with last. */
    private final String[] shown = { "", "" };

    /** The button under the encryption line: "Use <name>" or "Trust it". */
    private void onOffer() {
        String offer = TlsChoice.offer(now(Snap.take(act, false)));
        if (TlsChoice.USE_NAME.equals(offer)) tell(HaLink.ACTION_TLS_NAME);
        else if (TlsChoice.TRUST.equals(offer)) tell(HaLink.ACTION_TLS_TRUST);
        refresh(Snap.take(act, true));
    }

    private TlsChoice.Now now(Snap s) {
        HaLink link = s.service != null ? s.service.ha() : null;
        return link != null ? link.tlsNow() : settings.tlsNow(false);
    }

    /** The fields as saved. The password and webhook fields stay empty: neither is ever shown back. */
    private void fill() {
        filling = true;
        showSaved();
        user.edit.setText(settings.user());
        password.edit.setText("");
        password.edit.setHint(act.getString(settings.hasPassword() ? R.string.ha_password_saved : R.string.ha_password_unset));
        awayUrl.edit.setText("");
        awayUrl.edit.setHint(act.getString(settings.hasAwayUrl() ? R.string.ha_password_saved : R.string.ha_away_url_hint));
        name.edit.setText(settings.deviceName());
        prefix.edit.setText(settings.prefix());
        discovery.edit.setText(settings.discovery());
        for (Kit.Field f : new Kit.Field[] { hostF, port, user, password, name, prefix, discovery, awayUrl }) k.error(f, null);
        filling = false;
    }

    /** Saves the fields; false (with the errors under the fields) when one is not right. */
    private boolean save() {
        boolean ok = true;
        int p;
        String portText = port.edit.getText().toString().trim();
        try { p = portText.isEmpty() ? HaSettings.PORT_DEFAULT : Integer.parseInt(portText); } catch (NumberFormatException e) { p = -1; }
        if (p < 1 || p > 65535) { k.error(port, act.getString(R.string.ha_port_error)); ok = false; } else k.error(port, null);
        String n = name.edit.getText().toString();
        if (n.trim().length() > HaSettings.NAME_MAX) { k.error(name, act.getString(R.string.ha_device_name_error, HaSettings.NAME_MAX)); ok = false; } else k.error(name, null);
        if (!dev.ex5.carkit.ha.Mqtt.validTopicPrefix(prefix.edit.getText().toString().trim())) { k.error(prefix, act.getString(R.string.ha_topic_error)); ok = false; } else k.error(prefix, null);
        if (!dev.ex5.carkit.ha.Mqtt.validTopicPrefix(discovery.edit.getText().toString().trim())) { k.error(discovery, act.getString(R.string.ha_topic_error)); ok = false; } else k.error(discovery, null);
        String hook = awayUrl.edit.getText().toString().trim();
        String wrong = hook.isEmpty() ? null : settings.setAwayUrl(hook);          // empty field: the saved address stays
        k.error(awayUrl, wrong == null ? null : act.getString(HaSettings.notHttps(wrong) ? R.string.ha_away_url_http : R.string.ha_away_url_error));
        if (wrong != null) ok = false;
        if (!ok) return false;
        boolean server = !hostF.edit.getText().toString().trim().equals(settings.host()) || p != settings.port();
        settings.setHost(hostF.edit.getText().toString());
        settings.setPort(p);
        String u = user.edit.getText().toString().trim();
        settings.setUser(u);
        String pass = password.edit.getText().toString();
        if (u.isEmpty()) settings.setPassword("");          // no user name: no password either
        else if (!pass.isEmpty()) settings.setPassword(pass);  // empty field: the saved password stays
        settings.setDeviceName(n);
        settings.setPrefix(prefix.edit.getText().toString());
        settings.setDiscovery(discovery.edit.getText().toString());
        fill();
        dirtyChanged();
        hideKeyboard(password.edit);
        tell(server ? HaLink.ACTION_TLS_SAVED : HaLink.ACTION_SETTINGS);      // a new server is tested for TLS first, then connected to
        refresh(Snap.take(act, true));
        return true;
    }

    private void pickCa() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try {
            host.startForResult(i, PICK_CA);
        } catch (RuntimeException e) {
            pasteCa();     // no file picker on this car: paste it instead
        }
    }

    private void pasteCa() {
        k.inputDialog(act.getString(R.string.ha_ca_paste_title), "-----BEGIN CERTIFICATE-----", settings.ca(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, act.getString(R.string.save), t -> takeCa(t.trim()));
    }

    /** null when taken, or what is wrong. */
    private String takeCa(String text) {
        if (!text.isEmpty() && !text.contains("-----BEGIN CERTIFICATE-----")) return act.getString(R.string.ha_ca_error);
        if (!settings.setCa(text)) return act.getString(R.string.ha_ca_long);
        tell(HaLink.ACTION_SETTINGS);
        refresh(Snap.take(act, true));
        return null;
    }

    @Override public void onActivityResult(int request, int result, Intent data) {
        if (request != PICK_CA || result != Activity.RESULT_OK || data == null || data.getData() == null) return;
        String err;
        try (java.io.InputStream in = act.getContentResolver().openInputStream(data.getData())) {
            if (in == null) throw new java.io.IOException("cannot be opened");
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > HaSettings.CA_MAX) throw new java.io.IOException(act.getString(R.string.ha_ca_long));
            }
            err = takeCa(new String(out.toByteArray(), java.nio.charset.StandardCharsets.US_ASCII).trim());
        } catch (java.io.IOException | RuntimeException e) {
            err = e.getMessage();
        }
        if (err != null) k.snackbar(err);
    }

    @Override public void refresh(Snap s) {
        if (!built()) return;
        boolean enabled = settings.enabled();
        k.check(swHa, enabled);
        boolean tls = settings.tls();
        k.check(swTls, tls);
        // Carkit itself changed the server or port (fields the user is not editing)
        if ((!shown[0].equals(settings.host()) || !shown[1].equals(String.valueOf(settings.port())))
                && hostF.edit.getText().toString().equals(shown[0]) && port.edit.getText().toString().equals(shown[1])) showSaved();
        TlsChoice.Now tn = now(s);
        boolean trouble = TlsChoice.problem(tn);
        k.sub(rowTls, TlsChoice.line(tn), trouble && tls ? R.color.warn : R.color.dim);
        String offer = TlsChoice.offer(tn);
        Kit.shown(foundBox, trouble);
        if (trouble) {
            boolean trust = TlsChoice.TRUST.equals(offer), name = TlsChoice.USE_NAME.equals(offer);
            Kit.put(rowFound.title, act.getString(name ? R.string.ha_tls_name : trust ? R.string.ha_tls_trust : R.string.ha_tls_retest));
            k.sub(rowFound, name ? act.getString(R.string.ha_tls_name_sub, tn.last.useName, tn.last.host) : act.getString(trust ? R.string.ha_tls_trust_sub : R.string.ha_tls_retest_sub), R.color.dim);
            Kit.shown(print, trust);
            if (trust) Kit.put(print, print(tn.last.fingerprint));
            Kit.shown(btFound, name || trust);
            Kit.put(btFound, name ? act.getString(R.string.ha_tls_name_use, tn.last.useName) : act.getString(R.string.ha_tls_trust_yes));
        }
        Kit.shown(foundLine, tls);
        k.showGroup(tlsGroup, tls || trouble);
        Kit.shown(rowCa.view, tls);
        k.sub(rowCa, act.getString(R.string.ha_ca_sub) + "\n" + (tn.pinned ? act.getString(R.string.ha_ca_pinned) + "\n" + print(settings.pin())
                : act.getString(settings.ca().isEmpty() ? R.string.ha_ca_none : R.string.ha_ca_set)), R.color.dim);
        Kit.shown(btCaRemove, !settings.ca().isEmpty() || tn.pinned);
        k.showGroup(userGroup, !user.edit.getText().toString().trim().isEmpty());
        k.check(swAway, settings.away());
        k.showGroup(awayGroup, settings.away());
        Kit.shown(btAwayRemove, settings.hasAwayUrl());
        State st0 = state(s);
        k.hero(hero, st0);
        k.lock(hero.state, st0.text.endsWith(ENCRYPTED));
        Kit.shown(sensorsCard, enabled);
        if (enabled) refreshSensors(s);
        HaLink.Status st = s.service != null && s.service.ha() != null ? s.service.ha().status() : null;
        State aw = away(st, enabled, settings.away(), settings.hasAwayUrl());
        k.sub(rowAway, aw.text, aw.tone == Kit.WARN ? R.color.warn : R.color.dim);
        String issue = "";
        if (enabled && st != null && !st.connected && !st.lastError.isEmpty() && "waiting".equals(st.state)) issue = "Last problem: " + st.lastError;
        if (!enabled && !"cleaned".equals(settings.lastStop()) && !settings.lastStop().isEmpty())
            issue = "Carkit's device couldn't be removed from Home Assistant (" + settings.lastStop() + "): delete it there by hand";
        k.problem(problem, issue, Kit.WARN, "");

        StringBuilder d = new StringBuilder("Now: MQTT server ");
        d.append(settings.host().isEmpty() ? "not set" : settings.host() + ":" + settings.port())
                .append(settings.tls() ? ", TLS" + (!settings.pin().isEmpty() ? " (only the certificate you trusted)" : settings.ca().isEmpty() ? " (Android's certificates)" : " (own certificate file)") : ", no TLS")
                .append(settings.user().isEmpty() ? ", no user name" : ", user \"" + settings.user() + "\", password " + (settings.hasPassword() ? "set" : "not set"));
        d.append("; topics ").append(settings.prefix()).append("/…, discovery ").append(settings.discovery()).append("/…");
        if (st != null && enabled) {
            if (!st.home.isEmpty()) d.append("; home check: ").append(st.home);
            if (st.connected) d.append("; sent ").append(st.published).append(" messages, ").append(st.commands).append(" commands from Home Assistant")
                    .append(st.rejected > 0 ? " (" + st.rejected + " refused)" : "");
            if (!st.lastConnectedAt.isEmpty()) d.append("; last connected ").append(st.lastConnectedAt);
            if (settings.away()) d.append("; away from home: webhook address ").append(settings.hasAwayUrl() ? "set" : "not set").append(", sent ").append(st.awayCount).append(" messages");
            if (st.tripPending) d.append("; a drive is recorded: its summary goes out at the next connection");
            if (st.deaths > 0) d.append("; the bridge's process ended unexpectedly ").append(st.deaths).append(" time(s)");
        }
        if (!enabled && "cleaned".equals(settings.lastStop())) d.append("; last turned off: Carkit's device was removed from Home Assistant");
        Kit.put(details, d.append('.').toString());
    }

    /** The fingerprint in two lines of 16 pairs. */
    private static String print(String hex) {
        String c = Tls.colons(hex);
        return c.length() > 48 ? c.substring(0, 48) + "\n" + c.substring(48) : c;
    }

    static final String ENCRYPTED = " · Encrypted";

    /** Not on the home Wi-Fi, in one line. */
    static State awayNow(HaLink.Status st) {
        switch (st.away) {
            case "sending": return State.of(true, "Away from home · Last sent " + ChargeSection.clock(st.awaySentAt), Kit.GOOD);
            case "starting": return State.of(true, "Away from home · Connecting…", Kit.NEUTRAL);
            case "no-network": return State.of(true, "Away from home · No internet", Kit.NEUTRAL);
            case "waiting": return State.of(true, "Away from home · Can't send, trying again at " + ChargeSection.clock(st.awayRetryAt), Kit.WARN);
            default: return State.of(true, "Waits for your home Wi-Fi", Kit.NEUTRAL);
        }
    }

    /** The line under "Also away from home": how it is, or why nothing is sent. */
    static State away(HaLink.Status st, boolean enabled, boolean on, boolean address) {
        if (!on) return State.of(false, "Off: only on your home Wi-Fi", Kit.NEUTRAL);
        if (!address) return State.of(true, "Fill in the webhook address and Save", Kit.WARN);
        if (!enabled) return State.of(true, "Starts when Home Assistant is on", Kit.NEUTRAL);
        String last = st == null || st.awaySentAt == 0 ? "" : "Last sent " + ChargeSection.clock(st.awaySentAt);
        switch (st == null ? "" : st.away) {
            case "home": return State.of(true, "Not needed now: the car is on your home Wi-Fi", Kit.NEUTRAL);
            case "home-unknown": return State.of(true, "Nothing is sent: Carkit can't tell if this Wi-Fi is home", Kit.WARN);
            case "no-network": return State.of(true, "No internet now" + (last.isEmpty() ? "" : " · " + last), Kit.NEUTRAL);
            case "waiting": return State.of(true, "Can't send: " + st.awayError + ". Trying again at " + ChargeSection.clock(st.awayRetryAt) + (last.isEmpty() ? "" : " · " + last), Kit.WARN);
            case "sending": return State.of(true, last, Kit.GOOD);
            default: return State.of(true, "Connecting…", Kit.NEUTRAL);
        }
    }

    /** Home Assistant in one line. */
    public static State state(Snap s) {
        HaSettings hs = new HaSettings(s.ctx);
        boolean enabled = hs.enabled();
        HaLink.Status st = s.service != null && s.service.ha() != null ? s.service.ha().status() : null;
        if (!enabled && (st == null || !st.stopping)) return State.of(false, "Off", Kit.NEUTRAL);
        if (st == null) return State.of(true, s.ctx.getString(R.string.starting), Kit.NEUTRAL);
        if (st.stopping) return State.of(true, "Turning off: removing the car from Home Assistant", Kit.NEUTRAL);
        switch (st.state) {
            case "connected": return State.of(true, "Connected" + (hs.tls() ? ENCRYPTED : " · Not encrypted"), Kit.GOOD);
            case "connecting": case "idle": case "off": case "": return State.of(true, "Connecting…", Kit.NEUTRAL);
            case "waiting": return State.of(true, "Can't connect · trying again at " + ChargeSection.clock(st.retryAt), Kit.WARN);
            case "not-set": return State.of(true, "Not set up: fill in the server and Save", Kit.WARN);
            case "not-home": return awayNow(st);
            case "home-unknown": return State.of(true, "Can't tell if this Wi-Fi is home: permission missing", Kit.WARN);
            case "stopped": return State.of(true, "Stopped", Kit.WARN);
            case "bridge-process-restarting": return State.of(true, "Restarting…", Kit.NEUTRAL);
            default: return State.of(true, st.state, Kit.NEUTRAL);
        }
    }
}
