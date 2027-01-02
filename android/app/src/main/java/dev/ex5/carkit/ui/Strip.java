package dev.ex5.carkit.ui;

import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

import dev.ex5.carkit.R;
import dev.ex5.carkit.charge.ChargeLimiter;

/**
 * The status card of the Charging page and the Overview (0.8.3): the battery as a ring with its level big in the
 * middle and the energy under it, then cable, charging power (0 while not charging) and range as big figures, and the
 * charge limit's line. 0.7.0: the power is never the car's own draw (it was Math.abs(powerKw), so heating showed as
 * "1.0 kW Charging power" while plugged in and not charging).
 */
public final class Strip {
    public final LinearLayout view;
    private final Kit k;
    private final TextView plug, power, range, big, pct, kwh, sub;
    private final Ring ring;
    private final android.widget.ImageView plugIcon;

    public Strip(Kit k) {
        this.k = k;
        view = k.horizontal();
        k.raised(view, 40);
        view.setPadding(k.dp(48), k.dp(32), k.dp(56), k.dp(32));

        // the ring, the level in its middle
        FrameLayout gauge = new FrameLayout(k.ctx);
        ring = new Ring(k.ctx);
        gauge.addView(ring, new FrameLayout.LayoutParams(Kit.MATCH, Kit.MATCH));
        LinearLayout mid = k.vertical();
        mid.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout top = k.horizontal();
        top.setGravity(Gravity.BOTTOM);
        big = k.text("", 72, R.color.text);
        big.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        big.setIncludeFontPadding(false);
        top.addView(big);
        pct = k.title("%", 34);
        pct.setTextColor(k.c(R.color.accent));
        pct.setIncludeFontPadding(false);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(Kit.WRAP, Kit.WRAP);
        pp.setMarginStart(k.dp(4));
        pp.bottomMargin = k.dp(8);
        top.addView(pct, pp);
        mid.addView(top);
        kwh = k.text("", 24, R.color.dim);
        kwh.setSingleLine(true);
        kwh.setPadding(0, k.dp(6), 0, 0);
        mid.addView(kwh);
        gauge.addView(mid, new FrameLayout.LayoutParams(Kit.WRAP, Kit.WRAP, Gravity.CENTER));
        view.addView(gauge, new LinearLayout.LayoutParams(k.dp(236), k.dp(236)));

        // the figures and the limit's line
        LinearLayout right = k.vertical();
        LinearLayout stats = k.horizontal();
        stats.setGravity(Gravity.TOP);
        LinearLayout plugCol = k.vertical();
        LinearLayout plugLine = k.horizontal();
        plugIcon = k.icon(R.drawable.ic_plug, 40, R.color.dim);
        plugLine.addView(plugIcon);
        plug = k.title("", 38);
        plug.setSingleLine(true);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(Kit.WRAP, Kit.WRAP);
        plp.setMarginStart(k.dp(14));
        plugLine.addView(plug, plp);
        plugCol.addView(plugLine);
        TextView plugLabel = k.text(k.s(R.string.strip_cable), Kit.SUB, R.color.dim);
        plugLabel.setPadding(0, k.dp(6), 0, 0);
        plugCol.addView(plugLabel);
        stats.addView(plugCol, new LinearLayout.LayoutParams(0, Kit.WRAP, 1.3f));
        power = stat(stats, k.s(R.string.strip_power));
        range = stat(stats, k.s(R.string.strip_range));
        right.addView(stats, new LinearLayout.LayoutParams(Kit.MATCH, Kit.WRAP));
        View line = new View(k.ctx);
        line.setBackgroundColor(k.c(R.color.line));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Kit.MATCH, Math.max(1, k.dp(2)));
        lp.topMargin = k.dp(28);
        lp.bottomMargin = k.dp(22);
        right.addView(line, lp);
        sub = k.line("", 27, R.color.dim);
        right.addView(sub);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, Kit.WRAP, 1f);
        rp.setMarginStart(k.dp(56));
        view.addView(right, rp);
    }

    private TextView stat(LinearLayout parent, String label) {
        LinearLayout col = k.vertical();
        TextView v = k.title("", 38);
        v.setSingleLine(true);
        TextView l = k.text(label, Kit.SUB, R.color.dim);
        l.setPadding(0, k.dp(6), 0, 0);
        col.addView(v);
        col.addView(l);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, Kit.WRAP, 1f);
        p.setMarginStart(k.dp(24));
        parent.addView(col, p);
        return v;
    }

    public void refresh(Snap s) {
        ChargeLimiter.Status st = s.status;
        ChargeLimiter.Config c = s.charge;
        boolean known = st.connected && !Float.isNaN(st.soc);
        Kit.put(big, known ? String.valueOf(Math.round(st.soc)) : "–");
        Kit.put(kwh, st.connected && !Float.isNaN(st.batteryWh) ? Kit.unit(String.format(Locale.US, "%.1f", st.batteryWh / 1000f), k.s(R.string.kwh)) : "");
        ring.set(known ? st.soc : Float.NaN, c.enabled ? c.limitPct : Float.NaN, st.connected && st.charging);

        String plugText;
        if (!st.connected) plugText = "–";
        else if (st.charging) plugText = k.s(R.string.strip_charging);
        else if (st.plugged) plugText = k.s(R.string.strip_plugged);
        else plugText = k.s(R.string.strip_unplugged);
        Kit.put(plug, plugText);
        k.tint(plug, st.charging ? R.color.good : R.color.text);
        k.tint(pct, st.charging ? R.color.good : R.color.accent);
        k.tintIcon(plugIcon, st.charging ? R.color.good : st.plugged ? R.color.icon : R.color.faint);
        int want = st.charging ? R.drawable.ic_charge : R.drawable.ic_plug;
        if (!Integer.valueOf(want).equals(plugIcon.getTag())) { plugIcon.setImageResource(want); plugIcon.setTag(want); }
        // The car's value only while charging: otherwise it is the last one before the stop, or the car's own draw
        // (heating, 12 V), so 0 (0.8.7). "–": not known (no connection to the car, or no value yet).
        Kit.put(power, st.connected && !st.charging ? Kit.unit("0", "kW")
                : st.connected && !Float.isNaN(st.powerKw) && st.powerKw > 0 ? Kit.unit(String.format(Locale.US, "%.1f", st.powerKw), "kW") : "–");
        float km = s.service != null && s.service.charge() != null ? s.service.charge().rangeKm() : Float.NaN;
        Kit.put(range, st.connected && !Float.isNaN(km) ? Kit.unit(String.valueOf(Math.round(km)), "km") : "–");

        Kit.put(sub, line(s));
        k.tint(sub, st.connected ? R.color.dim : R.color.warn);
    }

    /** "Full at about 21:40 · stops at 98 %" / "Stops at 98 % · 100 % every 30 days (next 12 Jan)" / "Charge limit off: charges to 100 %". */
    String line(Snap s) {
        ChargeLimiter.Status st = s.status;
        ChargeLimiter.Config c = s.charge;
        if (!st.connected) return k.s(R.string.car_not_connected);
        if (!c.enabled || c.limitPct >= 100) return k.s(R.string.strip_limit_off);
        String stops = Kit.pct(c.limitPct);
        if (st.charging && st.etaMs > 0) return k.ctx.getString(R.string.strip_full_at, ChargeSection.clock(System.currentTimeMillis() + st.etaMs), stops);
        String line = k.ctx.getString(R.string.strip_stops_at, stops);
        if (c.fullEveryDays > 0) {
            boolean due = st.nextFullDueAt != 0 && st.nextFullDueAt <= System.currentTimeMillis();
            line += " · " + (due || st.nextFullDueAt == 0 ? k.ctx.getString(R.string.strip_full_every_due, c.fullEveryDays)
                    : k.ctx.getString(R.string.strip_full_every, c.fullEveryDays, ChargeSection.day(st.nextFullDueAt)));
        }
        return line;
    }
}
