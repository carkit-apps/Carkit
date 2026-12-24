package dev.ex5.carkit.look;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * The flat top view of the parking view: carmodel.png, a sprite sheet whose frames (carmodel.json) are pieces of one
 * 948x1188 picture of the car seen from above, front up (Carstick's PaintSheet). Paints its grey body pixels, and
 * puts the frames of the car with everything closed together again for the preview on Carkit's screen.
 */
public final class Sheet {
    public static final class Frame {
        public String name;
        public int x, y, w, h, cx, cy;
        public boolean rotated;
        /** Its width and height in the sheet (a rotated frame lies on its side there). */
        int sw() { return rotated ? h : w; }
        int sh() { return rotated ? w : h; }
    }

    public final int width, height;
    /** RGBA, not premultiplied. */
    public final byte[] rgba;
    public final List<Frame> frames;
    /** The picture the frames are pieces of (948x1188 on the EX5). */
    public final int sourceW, sourceH;

    public Sheet(Png png, List<Frame> frames, int sourceW, int sourceH) {
        this.width = png.width; this.height = png.height; this.rgba = png.rgba; this.frames = frames;
        this.sourceW = sourceW; this.sourceH = sourceH;
    }

    private Sheet(Sheet like, byte[] rgba) {
        this.width = like.width; this.height = like.height; this.rgba = rgba; this.frames = like.frames;
        this.sourceW = like.sourceW; this.sourceH = like.sourceH;
    }

    /** The same frames over other pixels (the sleigh's sheet, a painted one). */
    public Sheet with(byte[] otherRgba) {
        if (otherRgba.length != rgba.length) throw new IllegalArgumentException("not the same size");
        return new Sheet(this, otherRgba);
    }

    /** carmodel.json's frames, in the file's order. */
    public static List<Frame> frames(String json, int[] sourceSize) {
        Object root = LookJson.parse(json);
        Map<String, Object> fs = LookJson.obj(root, "frames");
        if (fs == null) throw new IllegalArgumentException("carmodel.json has no frames");
        List<Frame> out = new ArrayList<>();
        for (Map.Entry<String, Object> e : fs.entrySet()) {
            Map<String, Object> fr = LookJson.obj(e.getValue(), "frame"), ss = LookJson.obj(e.getValue(), "spriteSourceSize");
            if (fr == null || ss == null) continue;
            Frame f = new Frame();
            f.name = e.getKey();
            f.x = LookJson.num(fr, "x", 0); f.y = LookJson.num(fr, "y", 0); f.w = LookJson.num(fr, "w", 0); f.h = LookJson.num(fr, "h", 0);
            f.cx = LookJson.num(ss, "x", 0); f.cy = LookJson.num(ss, "y", 0);
            Object r = ((Map<?, ?>) e.getValue()).get("rotated");
            f.rotated = Boolean.TRUE.equals(r);
            Map<String, Object> src = LookJson.obj(e.getValue(), "sourceSize");
            if (src != null && sourceSize != null) { sourceSize[0] = LookJson.num(src, "w", sourceSize[0]); sourceSize[1] = LookJson.num(src, "h", sourceSize[1]); }
            out.add(f);
        }
        return out;
    }

    // The car's body spans 213 px across (190 cm) and 517 px along (460 cm, closed boot) from (367, 339).
    public static final double CX = 473.5, FRONT = 339, PX_PER_CM_X = 213.0 / 190, PX_PER_CM_Z = 517.0 / 460;

    /** The sheet in a new paint: grey body pixels only (not the glass, the lights or the tyres). baseC null: the car's grey. */
    public byte[] paint(String style, double[] baseC, ExecutorService pool) {
        final byte[] src = rgba, dst = rgba.clone();
        final boolean original = baseC == null;
        final double[] greyC = { LookMath.PAINT_REF_2D, LookMath.PAINT_REF_2D, LookMath.PAINT_REF_2D };
        final Frame[] frameOf = new Frame[width * height];
        for (Frame f : frames)
            for (int y = f.y; y < f.y + f.sh() && y < height; y++)
                for (int x = f.x; x < f.x + f.sw() && x < width; x++) frameOf[y * width + x] = f;
        Rows.run(pool, height, y -> {
            double[] s = new double[3];
            for (int x = 0; x < width; x++) {
                int o = y * width + x, p = o * 4;
                Frame f = frameOf[o];
                if (f == null || f.name.regionMatches(true, 0, "TIRE", 0, 4) || src[p + 3] == 0) continue;
                double cx = f.cx + (f.rotated ? (y - f.y) : (x - f.x)), cy = f.cy + (f.rotated ? (f.h - 1 - (x - f.x)) : (y - f.y));
                int r0 = src[p] & 255, g0 = src[p + 1] & 255, b0 = src[p + 2] & 255;
                double v = (r0 + g0 + b0) / 3.0, sat = Math.max(r0, Math.max(g0, b0)) - Math.min(r0, Math.min(g0, b0));
                double w = LookMath.ss(57, 66, v) * (1 - LookMath.ss(25, 45, sat)) * (1 - LookMath.ss(170, 210, v));
                // The windscreen is as light as the darker paint: only the bonnet's lighter edge over it is painted.
                if (cy >= 472 && cy <= 558 && Math.abs(cx - CX) < 100) w *= LookMath.ss(70, 80, v);
                if (w <= 0) continue;
                double X = (CX - cx) / PX_PER_CM_X, Z = 270 - (cy - FRONT) / PX_PER_CM_Z;
                double a = 0;
                s[0] = s[1] = s[2] = 0;
                if (!"none".equals(style)) a = LookMath.pattern(style, X, 160, Z, 1, baseC != null ? baseC : greyC, original, s);
                if (original && a <= 0) continue;
                double tr, tg, tb, k;
                if (original) { tr = s[0]; tg = s[1]; tb = s[2]; k = w * a; }
                else { tr = LookMath.lerp(baseC[0], s[0], a); tg = LookMath.lerp(baseC[1], s[1], a); tb = LookMath.lerp(baseC[2], s[2], a); k = w; }
                dst[p] = (byte) LookMath.clampByte(LookMath.lerp(r0, LookMath.tint(tr, v, LookMath.PAINT_REF_2D), k));
                dst[p + 1] = (byte) LookMath.clampByte(LookMath.lerp(g0, LookMath.tint(tg, v, LookMath.PAINT_REF_2D), k));
                dst[p + 2] = (byte) LookMath.clampByte(LookMath.lerp(b0, LookMath.tint(tb, v, LookMath.PAINT_REF_2D), k));
            }
        });
        return dst;
    }

    /** The frames of the car with its bonnet, boot and doors closed, and its tyres: what the parking view shows when parked. */
    static boolean closedCar(String name) {
        String n = name.toUpperCase(java.util.Locale.ROOT);
        if (n.startsWith("TIRE_")) return true;
        if (n.startsWith("BASE_CE_CB")) return true;
        // CFLD.png, CFRD.png, CRLD.png, CRRD.png: the closed doors (the "2" ones are their other state)
        return n.length() == 8 && n.startsWith("C") && n.endsWith("D.PNG") && n.charAt(1) != 'E';
    }

    /**
     * The top view put together (tyres first, then the body, then the doors), cropped to the car with a margin:
     * ARGB pixels (Android's Bitmap order) into out, which is width*height of the returned box {x, y, w, h}.
     */
    public int[] compose(int[] box) {
        int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, x1 = 0, y1 = 0;
        List<Frame> use = new ArrayList<>();
        for (int pass = 0; pass < 3; pass++)
            for (Frame f : frames) {
                if (!closedCar(f.name)) continue;
                String n = f.name.toUpperCase(java.util.Locale.ROOT);
                int order = n.startsWith("TIRE_") ? 0 : n.startsWith("BASE_") ? 1 : 2;
                if (order != pass) continue;
                use.add(f);
                x0 = Math.min(x0, f.cx); y0 = Math.min(y0, f.cy); x1 = Math.max(x1, f.cx + f.w); y1 = Math.max(y1, f.cy + f.h);
            }
        if (use.isEmpty()) { x0 = 0; y0 = 0; x1 = sourceW; y1 = sourceH; }
        int m = 12;
        x0 = Math.max(0, x0 - m); y0 = Math.max(0, y0 - m); x1 = Math.min(sourceW, x1 + m); y1 = Math.min(sourceH, y1 + m);
        int w = x1 - x0, h = y1 - y0;
        int[] out = new int[w * h];
        for (Frame f : use) {
            for (int fy = 0; fy < f.h; fy++)
                for (int fx = 0; fx < f.w; fx++) {
                    // the frame's pixel (fx, fy) in the picture; where it lies in the sheet
                    int sx = f.rotated ? f.x + (f.h - 1 - fy) : f.x + fx, sy = f.rotated ? f.y + fx : f.y + fy;
                    if (sx < 0 || sy < 0 || sx >= width || sy >= height) continue;
                    int p = (sy * width + sx) * 4;
                    int a = rgba[p + 3] & 255;
                    if (a == 0) continue;
                    int tx = f.cx + fx - x0, ty = f.cy + fy - y0;
                    if (tx < 0 || ty < 0 || tx >= w || ty >= h) continue;
                    int r = rgba[p] & 255, g = rgba[p + 1] & 255, b = rgba[p + 2] & 255;
                    int d = out[ty * w + tx];
                    if (a < 255 && d != 0) {
                        int da = d >>> 24, dr = d >> 16 & 255, dg = d >> 8 & 255, db = d & 255;
                        int oa = a + da * (255 - a) / 255;
                        if (oa > 0) {
                            r = (r * a + dr * da * (255 - a) / 255) / oa;
                            g = (g * a + dg * da * (255 - a) / 255) / oa;
                            b = (b * a + db * da * (255 - a) / 255) / oa;
                        }
                        a = oa;
                    }
                    out[ty * w + tx] = a << 24 | r << 16 | g << 8 | b;
                }
        }
        if (box != null) { box[0] = x0; box[1] = y0; box[2] = w; box[3] = h; }
        return out;
    }
}
