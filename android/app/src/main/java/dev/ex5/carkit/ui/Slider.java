package dev.ex5.carkit.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.function.IntConsumer;

/**
 * The slider (0.8.3), in place of the minus and plus buttons: a thick rounded bar like the car's own (Flyme's
 * fa_seekbar: a 72 px bar, the brand blue filling it), its handle a white upright bar like the car's switch thumb.
 * It moves in fixed steps only (values[]: 50..100 %, or 0, 7, 14 … days), so every position is a value the settings
 * accept; dragging snaps, a tap on the bar jumps there. The value is shown by the row (Kit.SliderRow), live while
 * dragging; the setting is written once, when the finger lifts.
 *
 * A vertical swipe that starts on the bar scrolls the page as before: the slider takes the touch only once the
 * finger has moved sideways more than up or down.
 */
public final class Slider extends View {
    private final Kit k;
    private int[] values = { 0, 1 };
    private int at;                 // the index shown
    private int origin;             // the index the fill starts from (0, or the middle for "before / after")
    private int markAt = -1;        // a mark under the bar (the Loudspeaker's 100 % "Normal"), -1 = none
    private String markLabel;
    private IntConsumer onMove, onSet;

    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG),
            handle = new Paint(Paint.ANTI_ALIAS_FLAG), tick = new Paint(Paint.ANTI_ALIAS_FLAG), tickOn = new Paint(Paint.ANTI_ALIAS_FLAG),
            label = new Paint(Paint.ANTI_ALIAS_FLAG), shade = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final int barH, radius, handleW, handleInset, pad, slop, markH;

    private float downX, downY;
    private int downAt;
    private boolean dragging, decided;

    public Slider(Context c, Kit k) {
        super(c);
        this.k = k;
        barH = k.dp(48);
        radius = k.dp(12);
        handleW = k.dp(12);
        handleInset = k.dp(8);
        pad = k.dp(4);
        markH = k.dp(34);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        track.setColor(k.c(dev.ex5.carkit.R.color.field));
        fill.setColor(k.c(dev.ex5.carkit.R.color.accent));
        handle.setColor(0xFFFFFFFF);
        shade.setColor(0x33000000);
        tick.setColor(k.c(dev.ex5.carkit.R.color.faint));
        tickOn.setColor(0x80FFFFFF);
        label.setColor(k.c(dev.ex5.carkit.R.color.dim));
        label.setTextSize(k.dp(22));
        label.setTextAlign(Paint.Align.CENTER);
        label.setTypeface(Typeface.DEFAULT);
        setClickable(true);
        setFocusable(true);
    }

    /** The values it steps through, in order; origin = the value the fill starts from (null = the first). */
    public Slider steps(int[] values, Integer originValue) {
        this.values = values.clone();
        origin = originValue == null ? 0 : nearest(originValue);
        invalidate();
        return this;
    }

    /** min..max in steps of step. */
    public Slider range(int min, int max, int step, Integer originValue) {
        int n = (max - min) / step + 1;
        int[] v = new int[n];
        for (int i = 0; i < n; i++) v[i] = min + i * step;
        return steps(v, originValue);
    }

    public Slider mark(int value, String text) {
        markAt = nearest(value);
        markLabel = text;
        requestLayout();
        return this;
    }

    /** move: each step while the finger is down (the row's value line); set: once, when it lifts on a new value. */
    public Slider listen(IntConsumer move, IntConsumer set) { onMove = move; onSet = set; return this; }

    public boolean dragging() { return dragging; }

    /** Shows a value (the saved one) without telling anyone; ignored while the finger is on the bar. */
    public void show(int value) {
        if (dragging) return;
        int i = nearest(value);
        if (i != at) { at = i; invalidate(); }
    }

    public int value() { return values[at]; }

    private int nearest(int value) {
        int best = 0;
        for (int i = 0; i < values.length; i++) if (Math.abs(values[i] - value) < Math.abs(values[best] - value)) best = i;
        return best;
    }

    @Override protected void onMeasure(int w, int h) {
        int height = barH + 2 * pad + (markAt >= 0 ? markH : 0);
        setMeasuredDimension(getDefaultSize(getSuggestedMinimumWidth(), w), resolveSize(height, h));
    }

    private float left() { return getPaddingLeft() + pad; }
    private float right() { return getWidth() - getPaddingRight() - pad; }

    /** The x of the handle's centre for index i: the handle never leaves the bar. */
    private float xOf(int i) {
        float a = left() + handleInset + handleW / 2f, b = right() - handleInset - handleW / 2f;
        return values.length < 2 ? a : a + (b - a) * i / (values.length - 1);
    }

    private int indexAt(float x) {
        float a = left() + handleInset + handleW / 2f, b = right() - handleInset - handleW / 2f;
        if (values.length < 2 || b <= a) return 0;
        int i = Math.round((x - a) / (b - a) * (values.length - 1));
        return Math.max(0, Math.min(values.length - 1, i));
    }

    @Override protected void onDraw(Canvas c) {
        float top = getPaddingTop() + pad, bottom = top + barH;
        float l = left(), rt = right();
        boolean on = isEnabled();
        r.set(l, top, rt, bottom);
        c.drawRoundRect(r, radius, radius, track);
        // the fill: from the origin to the handle, always covering the handle's own pad at the ends
        float hx = xOf(at), ox = xOf(origin);
        float fa, fb;
        if (origin == 0) { fa = l; fb = hx + handleW / 2f + handleInset; }
        else if (at >= origin) { fa = ox - handleW / 2f; fb = hx + handleW / 2f + handleInset; }
        else { fa = hx - handleW / 2f - handleInset; fb = ox + handleW / 2f; }
        fill.setAlpha(on ? 255 : 110);
        c.save();
        c.clipRect(l, top, rt, bottom);
        r.set(fa, top, fb, bottom);
        c.drawRoundRect(r, radius, radius, fill);
        c.restore();
        // ticks for a few steps (at most 13), and the origin of a two-sided slider
        if (values.length <= 13 || origin > 0) {
            float cy = (top + bottom) / 2f, rad = k.dp(3);
            for (int i = 0; i < values.length; i++) {
                if (i == at) continue;
                if (values.length > 13 && i != origin) continue;
                float x = xOf(i);
                boolean inFill = x >= Math.min(fa, fb) && x <= Math.max(fa, fb);
                c.drawCircle(x, cy, rad, inFill ? tickOn : tick);
            }
        }
        // the handle: an upright white bar, as the car's switch thumb
        float hh = barH - 2 * handleInset;
        r.set(hx - handleW / 2f, top + handleInset, hx + handleW / 2f, top + handleInset + hh);
        RectF s = new RectF(r);
        s.offset(0, k.dp(1.5f));
        c.drawRoundRect(s, k.dp(4), k.dp(4), shade);
        c.drawRoundRect(r, k.dp(4), k.dp(4), handle);
        if (markAt >= 0 && markLabel != null) {
            float x = xOf(markAt);
            c.drawRect(x - k.dp(1), bottom + k.dp(4), x + k.dp(1), bottom + k.dp(12), tick);
            c.drawText(markLabel, x, bottom + k.dp(12) - label.ascent(), label);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX(); downY = e.getY();
                downAt = at;
                dragging = false; decided = false;
                setPressed(true);
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = Math.abs(e.getX() - downX), dy = Math.abs(e.getY() - downY);
                if (!decided && (dx > slop || dy > slop)) {
                    decided = true;
                    if (dx >= dy) {
                        dragging = true;
                        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    }
                }
                if (dragging) moveTo(indexAt(e.getX()));
                return true;
            }
            case MotionEvent.ACTION_UP: {
                if (!decided || dragging) moveTo(indexAt(e.getX()));      // a tap jumps there; a drag ends where it is
                dragging = false;
                setPressed(false);
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                if (onSet != null && at != downAt) onSet.accept(values[at]);
                performClick();
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                // the page took the touch (a vertical scroll): back to the value it had
                if (at != downAt) { at = downAt; invalidate(); if (onMove != null) onMove.accept(values[at]); }
                dragging = false;
                setPressed(false);
                return true;
            default:
                return true;
        }
    }

    @Override public boolean performClick() { return super.performClick(); }

    private void moveTo(int i) {
        if (i == at) return;
        at = i;
        invalidate();
        if (onMove != null) onMove.accept(values[at]);
    }

    /** One step either way, for a spoken or keyboard "more / less" (accessibility). */
    public void nudge(int dir) {
        int i = Math.max(0, Math.min(values.length - 1, at + dir));
        if (i == at) return;
        moveTo(i);
        if (onSet != null) onSet.accept(values[at]);
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.SeekBar");
        info.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0, values.length - 1, at));
        if (at > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
        if (at < values.length - 1) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
    }

    @Override public boolean performAccessibilityAction(int action, android.os.Bundle args) {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) { nudge(1); return true; }
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) { nudge(-1); return true; }
        return super.performAccessibilityAction(action, args);
    }
}
