package dev.ex5.carkit.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

import dev.ex5.carkit.R;

/**
 * The battery ring of the status card (0.8.3, in place of the thin bar): a 270° gauge open at the bottom, the level
 * in the car's blue (green while charging) on a grey track, and a short mark across it at the charge limit.
 */
public final class Ring extends View {
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG), mark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private float level = Float.NaN, limit = Float.NaN;
    private boolean charging;
    private final float stroke, density;
    private static final float START = 135f, SWEEP = 270f;

    public Ring(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        stroke = 20 * density;
        for (Paint p : new Paint[] { track, fill }) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(stroke);
            p.setStrokeCap(Paint.Cap.ROUND);
        }
        track.setColor(c.getColor(R.color.field));
        mark.setStyle(Paint.Style.STROKE);
        mark.setStrokeWidth(4 * density);
        mark.setStrokeCap(Paint.Cap.ROUND);
        mark.setColor(c.getColor(R.color.text));
    }

    /** level and limit 0..100, NaN = not known (no fill, no mark). */
    public void set(float levelPct, float limitPct, boolean charging) {
        if (same(levelPct, level) && same(limitPct, limit) && charging == this.charging) return;
        level = levelPct;
        limit = limitPct;
        this.charging = charging;
        invalidate();
    }

    private static boolean same(float a, float b) { return Float.isNaN(a) ? Float.isNaN(b) : a == b; }

    @Override protected void onDraw(Canvas c) {
        float size = Math.min(getWidth(), getHeight()), half = stroke / 2f + 2 * density;
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        r.set(cx - size / 2f + half, cy - size / 2f + half, cx + size / 2f - half, cy + size / 2f - half);
        c.drawArc(r, START, SWEEP, false, track);
        if (!Float.isNaN(level)) {
            fill.setColor(getContext().getColor(charging ? R.color.good_fill : R.color.accent));
            float sweep = Math.max(0.5f, SWEEP * Math.max(0, Math.min(100, level)) / 100f);
            c.drawArc(r, START, sweep, false, fill);
        }
        if (!Float.isNaN(limit) && limit < 100) {
            double a = Math.toRadians(START + SWEEP * limit / 100f);
            float rad = r.width() / 2f, in = rad - stroke / 2f - 5 * density, out = rad + stroke / 2f + 5 * density;
            c.drawLine(cx + (float) Math.cos(a) * in, cy + (float) Math.sin(a) * in, cx + (float) Math.cos(a) * out, cy + (float) Math.sin(a) * out, mark);
        }
    }
}
