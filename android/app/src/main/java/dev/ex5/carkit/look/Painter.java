package dev.ex5.carkit.look;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * The body paint of the 3D car (Carstick's CarLookPainter.BuildSurfaceMap and PaintAtlas): where each texel of the
 * 2048x2048 atlas J1_complete0812 is on the car, and the atlas in a new paint with its baked shading kept.
 *
 * Memory: Carstick keeps a float position and normal for every texel (100 MB). Here each texel keeps one int: the
 * triangle that drew it last (the same one whose position and normal Carstick keeps), or the texel it was grown
 * from; the position and the axis are worked out again, with the same arithmetic, when the texel is painted. 16 MB.
 */
public final class Painter {
    public static final int N = 2048;
    public static final String BODY_MATERIAL = "M_Vehicle_1";

    private final Pvr atlas;
    /** The body's triangles: their corners' positions, normals and atlas coordinates (texels). */
    private final float[] tp, tn;
    private final double[] tuv;
    private final int triangles;
    /** Per texel: 0 unused; t+1 drawn by triangle t; -(o+1) grown from texel o. */
    private final int[] ref;

    public Painter(Pvr atlas, Gltf model) {
        if (atlas.level0 == null || atlas.width != N || atlas.height != N || atlas.bytesPerPixel != 3) throw new IllegalArgumentException("the atlas is not 2048x2048 RGB");
        this.atlas = atlas;
        int count = 0;
        for (Gltf.Mesh m : model.meshes) if (BODY_MATERIAL.equals(m.material)) count += m.idx.length / 3;
        tp = new float[count * 9];
        tn = new float[count * 9];
        tuv = new double[count * 6];
        int t = 0;
        for (Gltf.Mesh m : model.meshes) {
            if (!BODY_MATERIAL.equals(m.material)) continue;
            for (int i = 0; i + 2 < m.idx.length; i += 3, t++)
                for (int c = 0; c < 3; c++) {
                    int v = m.idx[i + c];
                    for (int k = 0; k < 3; k++) { tp[t * 9 + c * 3 + k] = m.pos[v * 3 + k]; tn[t * 9 + c * 3 + k] = m.nrm[v * 3 + k]; }
                    tuv[t * 6 + c * 2] = m.uv[v * 2] * N;          // (float * int: as C#, a float product widened)
                    tuv[t * 6 + c * 2 + 1] = m.uv[v * 2 + 1] * N;
                }
        }
        triangles = t;
        ref = new int[N * N];
        build();
    }

    public int triangles() { return triangles; }

    private void build() {
        for (int t = 0; t < triangles; t++) {
            double ax = tuv[t * 6], ay = tuv[t * 6 + 1], bx = tuv[t * 6 + 2], by = tuv[t * 6 + 3], cx = tuv[t * 6 + 4], cy = tuv[t * 6 + 5];
            double d = (by - cy) * (ax - cx) + (cx - bx) * (ay - cy);
            if (Math.abs(d) < 1e-9) continue;
            int x0 = Math.max(0, (int) Math.floor(Math.min(ax, Math.min(bx, cx)))), x1 = Math.min(N - 1, (int) Math.ceil(Math.max(ax, Math.max(bx, cx))));
            int y0 = Math.max(0, (int) Math.floor(Math.min(ay, Math.min(by, cy)))), y1 = Math.min(N - 1, (int) Math.ceil(Math.max(ay, Math.max(by, cy))));
            for (int y = y0; y <= y1; y++)
                for (int x = x0; x <= x1; x++) {
                    double px = x + 0.5, py = y + 0.5;
                    double l1 = ((by - cy) * (px - cx) + (cx - bx) * (py - cy)) / d;
                    double l2 = ((cy - ay) * (px - cx) + (ax - cx) * (py - cy)) / d;
                    double l3 = 1 - l1 - l2;
                    if (l1 < -0.02 || l2 < -0.02 || l3 < -0.02) continue;
                    ref[y * N + x] = t + 1;
                }
        }
        // Grow the islands by a few texels, so that filtering and the smaller mip levels do not pull the original
        // grey into the edges of a pattern.
        int[] add = new int[1 << 16];
        for (int pass = 0; pass < 6; pass++) {
            int n = 0;
            for (int y = 0; y < N; y++)
                for (int x = 0; x < N; x++) {
                    int o = y * N + x;
                    if (ref[o] != 0) continue;
                    int from = -1;
                    if (x > 0 && ref[o - 1] != 0) from = o - 1;
                    else if (x < N - 1 && ref[o + 1] != 0) from = o + 1;
                    else if (y > 0 && ref[o - N] != 0) from = o - N;
                    else if (y < N - 1 && ref[o + N] != 0) from = o + N;
                    if (from >= 0) {
                        if (n + 2 > add.length) add = java.util.Arrays.copyOf(add, add.length * 2);
                        add[n++] = o; add[n++] = from;
                    }
                }
            for (int i = 0; i < n; i += 2) ref[add[i]] = -(add[i + 1] + 1);
        }
    }

    /** Whether a texel belongs to the body (drawn, or grown from it). */
    public boolean covered(int o) { return ref[o] != 0; }

    /** Where a covered texel is on the car (pos[0..2], cm) and which axis its surface mostly faces (0, 1, 2). */
    public int surface(int o, float[] pos) {
        int r = ref[o];
        while (r < 0) { o = -r - 1; r = ref[o]; }
        int t = r - 1;
        int x = o % N, y = o / N;
        double ax = tuv[t * 6], ay = tuv[t * 6 + 1], bx = tuv[t * 6 + 2], by = tuv[t * 6 + 3], cx = tuv[t * 6 + 4], cy = tuv[t * 6 + 5];
        double d = (by - cy) * (ax - cx) + (cx - bx) * (ay - cy);
        double px = x + 0.5, py = y + 0.5;
        double l1 = ((by - cy) * (px - cx) + (cx - bx) * (py - cy)) / d;
        double l2 = ((cy - ay) * (px - cx) + (ax - cx) * (py - cy)) / d;
        double l3 = 1 - l1 - l2;
        float[] n = new float[3];
        for (int k = 0; k < 3; k++) {
            pos[k] = (float) (l1 * tp[t * 9 + k] + l2 * tp[t * 9 + 3 + k] + l3 * tp[t * 9 + 6 + k]);
            n[k] = (float) (l1 * tn[t * 9 + k] + l2 * tn[t * 9 + 3 + k] + l3 * tn[t * 9 + 6 + k]);
        }
        float nx = Math.abs(n[0]), ny = Math.abs(n[1]), nz = Math.abs(n[2]);
        return nx >= ny && nx >= nz ? 0 : ny >= nz ? 1 : 2;
    }

    /** The body atlas in a new paint: the baked shading kept, the black trim and the chrome left alone. baseC null: the car's grey. */
    public byte[] paintAtlas(final String style, final double[] baseC, ExecutorService pool) {
        final byte[] src = atlas.level0, dst = new byte[src.length];
        final boolean original = baseC == null;
        final double[] greyC = { LookMath.PAINT_REF_3D, LookMath.PAINT_REF_3D, LookMath.PAINT_REF_3D };
        final boolean plain = "none".equals(style);
        Rows.run(pool, N, y -> {
            double[] s = new double[3];
            float[] pos = new float[3];
            for (int x = 0; x < N; x++) {
                int o = y * N + x, p = o * 3;
                int r0 = src[p] & 255, g0 = src[p + 1] & 255, b0 = src[p + 2] & 255;
                double v = (r0 + g0 + b0) / 3.0;
                double w = LookMath.paintWeight3D(v);
                double a = 0;
                s[0] = s[1] = s[2] = 0;
                if (!plain && ref[o] != 0) {
                    int axis = surface(o, pos);
                    a = LookMath.pattern(style, pos[0], pos[1], pos[2], axis, baseC != null ? baseC : greyC, original, s);
                }
                if (original && a <= 0) { dst[p] = src[p]; dst[p + 1] = src[p + 1]; dst[p + 2] = src[p + 2]; continue; }
                double tr, tg, tb, k;
                if (original) { tr = s[0]; tg = s[1]; tb = s[2]; k = w * a; }
                else { tr = LookMath.lerp(baseC[0], s[0], a); tg = LookMath.lerp(baseC[1], s[1], a); tb = LookMath.lerp(baseC[2], s[2], a); k = w; }
                dst[p] = (byte) LookMath.clampByte(LookMath.lerp(r0, LookMath.tint(tr, v, LookMath.PAINT_REF_3D), k));
                dst[p + 1] = (byte) LookMath.clampByte(LookMath.lerp(g0, LookMath.tint(tg, v, LookMath.PAINT_REF_3D), k));
                dst[p + 2] = (byte) LookMath.clampByte(LookMath.lerp(b0, LookMath.tint(tb, v, LookMath.PAINT_REF_3D), k));
            }
        });
        return dst;
    }

    /** The small part painted solid grey 51 (Banjin3_albedometal): the same colour, in the same shade. */
    public static byte[] banjinPixel(double[] baseC) {
        byte[] px = new byte[3];
        for (int c = 0; c < 3; c++) px[c] = (byte) LookMath.clampByte(LookMath.tint(baseC[c], 51, LookMath.PAINT_REF_3D));
        return px;
    }

    /** Body mesh names, for the checks. */
    public static List<String> bodyMeshes(Gltf g) {
        List<String> l = new ArrayList<>();
        for (Gltf.Mesh m : g.meshes) if (BODY_MATERIAL.equals(m.material)) l.add(m.name);
        return l;
    }
}
