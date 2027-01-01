package dev.ex5.carkit.ui;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LightingColorFilter;
import android.graphics.Paint;
import android.graphics.RectF;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.HttpsURLConnection;

import dev.ex5.carkit.R;

/**
 * "Show on a map" (0.8.7): the home location on a few map pictures of openstreetmap.org, asked for only when the button is
 * tapped. Over HTTPS straight into memory: nothing on disk, and all of it freed when the dialog closes.
 */
final class HomeMap extends View {
    /** Which part of the world: the zoom at which the circle fits, and the centre in tiles. */
    static final class Part {
        static final int TILE = 256, SCALE = 2;      // each picture drawn twice as large: readable from the driver's seat
        final int zoom;
        final double x, y, metersPerPx;
        Part(double lat, double lon, double circleM, int heightPx) {
            int z = 18;
            while (z > 3 && 2 * circleM / perPx(lat, z) > heightPx * 0.8) z--;
            zoom = z;
            metersPerPx = perPx(lat, z);
            double n = 1 << z, r = Math.toRadians(lat);
            x = (lon + 180) / 360 * n;
            y = (1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2 * n;
        }
        private static double perPx(double lat, int zoom) { return 156543.03392 * Math.cos(Math.toRadians(lat)) / (1 << zoom) / SCALE; }
        /** The first and last tile over a length of px pixels around the centre c. */
        static int first(double c, int px) { return (int) Math.floor(c - px / 2.0 / (TILE * SCALE)); }
        static int last(double c, int px) { return (int) Math.floor(c + px / 2.0 / (TILE * SCALE)); }
    }

    static final String SERVER = "https://tile.openstreetmap.org/";
    private static final int HEIGHT = 600, MAX_BYTES = 400_000, TIMEOUT_MS = 8_000;

    private final Part part;
    private final float radiusM, accuracyM;
    private final Map<String, Bitmap> pictures = new HashMap<>();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG), picture = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final ExecutorService loader = Executors.newFixedThreadPool(2);
    private final TextView says;
    private int wanted, came, failed;
    private boolean closed;

    static void open(Activity act, Kit k, double lat, double lon, float accuracyM, int radiusM) {
        Kit.Box box = k.box(act.getString(R.string.aa_map_title), false);
        ConnectivityManager cm = (ConnectivityManager) act.getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkCapabilities c = cm == null ? null : cm.getNetworkCapabilities(cm.getActiveNetwork());
        if (c == null || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            box.paragraph(act.getString(R.string.aa_map_offline));
        } else {
            boolean sure = !Float.isNaN(accuracyM);
            TextView says = k.text(act.getString(R.string.aa_map_loading), Kit.CHILD_SUB, R.color.dim);
            Part part = new Part(lat, lon, Math.max(radiusM, sure ? accuracyM : 0), HEIGHT);
            boolean seen = sure && accuracyM / part.metersPerPx > DOT + 5;       // else its circle is under the dot
            HomeMap map = new HomeMap(act, k, part, radiusM, sure ? accuracyM : 0, says);
            box.body.addView(map, new LinearLayout.LayoutParams(Kit.MATCH, k.dp(HEIGHT)));
            says.setPadding(0, k.dp(16), 0, 0);
            box.body.addView(says);
            box.paragraph(act.getString(R.string.aa_map_ring, radiusM) + "\n" + (sure ? act.getString(seen ? R.string.aa_map_dot_ring : R.string.aa_map_dot, dev.ex5.carkit.aa.HomePlace.meters(accuracyM)) : act.getString(R.string.aa_map_dot_unsure)));
            box.dialog.setOnDismissListener(d -> map.close());
        }
        box.button(act.getString(R.string.close), 1, box.dialog::dismiss);
        box.show();
    }

    private static final int DOT = 9;
    private final int ring, ringSoft, dot;

    private HomeMap(Context ctx, Kit k, Part part, float radiusM, float accuracyM, TextView says) {
        super(ctx);
        this.part = part;
        this.radiusM = radiusM;
        this.accuracyM = accuracyM;
        this.says = says;
        ring = 0xFF1A66D9;
        ringSoft = 0x221A66D9;
        dot = 0xFFD93025;
        setContentDescription(ctx.getString(R.string.aa_map_title));
        boolean night = (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (night) picture.setColorFilter(new LightingColorFilter(0xFF9C9C9C, 0));      // not a white sheet in a dark car
        setBackgroundColor(night ? 0xFF3A3A3A : 0xFFE6E6E6);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        if (w == 0 || h == 0 || wanted > 0) return;
        int n = 1 << part.zoom;
        for (int y = Part.first(part.y, h); y <= Part.last(part.y, h); y++) for (int x = Part.first(part.x, w); x <= Part.last(part.x, w); x++) {
            if (y < 0 || y >= n) continue;
            wanted++;
            final String at = x + "/" + y, path = part.zoom + "/" + Math.floorMod(x, n) + "/" + y + ".png";
            loader.execute(() -> {
                Bitmap b = null;
                String why = "";
                try { b = load(path); } catch (IOException | RuntimeException e) { why = String.valueOf(e.getMessage()); }
                final Bitmap got = b;
                final String no = why;
                post(() -> arrived(at, got, no));
            });
        }
    }

    private static Bitmap load(String path) throws IOException {
        HttpsURLConnection c = (HttpsURLConnection) new URL(SERVER + path).openConnection();
        try {
            c.setUseCaches(false);
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setRequestProperty("User-Agent", "HomePlaceMap/1.0 (Android)");
            if (c.getResponseCode() != 200) throw new IOException("answer " + c.getResponseCode());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            try (InputStream in = c.getInputStream()) {
                for (int n; (n = in.read(b)) > 0; ) {
                    out.write(b, 0, n);
                    if (out.size() > MAX_BYTES) throw new IOException("the picture is too large");
                }
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap m = BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size(), o);
            if (m == null) throw new IOException("the picture could not be read");
            return m;
        } finally { c.disconnect(); }
    }

    private void arrived(String at, Bitmap b, String why) {
        if (closed) { if (b != null) b.recycle(); return; }
        if (b != null) { pictures.put(at, b); came++; } else failed++;
        if (came + failed >= wanted) Kit.put(says, failed == 0 ? "" : getContext().getString(came == 0 ? R.string.aa_map_failed : R.string.aa_map_partly) + (why.isEmpty() ? "" : " (" + why + ")"));
        Kit.shown(says, came + failed < wanted || failed > 0);
        invalidate();
    }

    private void close() {
        closed = true;
        loader.shutdownNow();
        for (Bitmap b : pictures.values()) b.recycle();
        pictures.clear();
    }

    @Override protected void onDraw(Canvas c) {
        if (closed) return;
        int w = getWidth(), h = getHeight(), side = Part.TILE * Part.SCALE;
        for (Map.Entry<String, Bitmap> e : pictures.entrySet()) {
            String[] xy = e.getKey().split("/");
            float left = (float) (w / 2.0 + (Integer.parseInt(xy[0]) - part.x) * side), top = (float) (h / 2.0 + (Integer.parseInt(xy[1]) - part.y) * side);
            c.drawBitmap(e.getValue(), null, new RectF(left, top, left + side, top + side), picture);
        }
        float cx = w / 2f, cy = h / 2f, r = (float) (radiusM / part.metersPerPx), a = (float) (accuracyM / part.metersPerPx);
        circle(c, cx, cy, r, ringSoft, ring, 5);
        if (a > 0) circle(c, cx, cy, a, 0x55D93025, dot, 2);
        circle(c, cx, cy, DOT, dot, 0xFFFFFFFF, 3);
        String credit = "© OpenStreetMap contributors";
        paint.setTextSize(22);
        paint.setStyle(Paint.Style.FILL);
        float tw = paint.measureText(credit);
        paint.setColor(0xDDFFFFFF);
        c.drawRect(w - tw - 24, h - 38, w, h, paint);
        paint.setColor(0xFF222222);
        c.drawText(credit, w - tw - 12, h - 12, paint);
    }

    private void circle(Canvas c, float x, float y, float r, int fill, int line, float width) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(fill);
        c.drawCircle(x, y, r, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(width);
        paint.setColor(line);
        c.drawCircle(x, y, r, paint);
    }
}
