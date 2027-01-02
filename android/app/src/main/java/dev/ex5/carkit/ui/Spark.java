package dev.ex5.carkit.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import dev.ex5.carkit.R;

/**
 * A small line of values (the battery capacity, one point a day), oldest on the left. The vertical
 * scale spans at least MIN_SPAN, so that day-to-day noise of a tenth of a kWh stays a nearly flat line instead of a
 * dramatic one; a dashed line marks the first value, to read the change against.
 */
public final class Spark extends View {
    /** The smallest vertical span, in the values' unit (kWh). */
    public static final float MIN_SPAN = 2f;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), dot = new Paint(Paint.ANTI_ALIAS_FLAG), base = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final float density;
    private float[] values = new float[0];

    public Spark(Context ctx) {
        super(ctx);
        density = ctx.getResources().getDisplayMetrics().density;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(3 * density);
        line.setStrokeJoin(Paint.Join.ROUND);
        line.setStrokeCap(Paint.Cap.ROUND);
        base.setStyle(Paint.Style.STROKE);
        base.setStrokeWidth(1.5f * density);
        base.setPathEffect(new DashPathEffect(new float[] { 8 * density, 8 * density }, 0));
        setContentDescription("Battery capacity, one point a day");
    }

    public void set(float[] v) {
        if (java.util.Arrays.equals(v, values)) return;
        values = v == null ? new float[0] : v.clone();
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        int n = values.length;
        if (n == 0) return;
        float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
        for (float v : values) { lo = Math.min(lo, v); hi = Math.max(hi, v); }
        float mid = (lo + hi) / 2f, span = Math.max(MIN_SPAN, hi - lo);
        lo = mid - span / 2f;
        float pad = 10 * density, w = getWidth() - 2 * pad, h = getHeight() - 2 * pad;
        line.setColor(getContext().getColor(R.color.accent));
        dot.setColor(getContext().getColor(R.color.accent));
        base.setColor(getContext().getColor(R.color.line));

        float y0 = pad + h - (values[0] - lo) / span * h;
        canvas.drawLine(pad, y0, pad + w, y0, base);
        path.reset();
        for (int i = 0; i < n; i++) {
            float x = n == 1 ? pad + w : pad + w * i / (n - 1);
            float y = pad + h - (values[i] - lo) / span * h;
            if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
        if (n > 1) canvas.drawPath(path, line);
        // dots only while they are far enough apart to be seen as dots; the last one always, bigger
        boolean dots = n <= 1 || w / (n - 1) >= 14 * density;
        for (int i = 0; i < n; i++) {
            if (!dots && i != n - 1) continue;
            float x = n == 1 ? pad + w : pad + w * i / (n - 1);
            float y = pad + h - (values[i] - lo) / span * h;
            canvas.drawCircle(x, y, (i == n - 1 ? 7 : 4.5f) * density, dot);
        }
    }
}
