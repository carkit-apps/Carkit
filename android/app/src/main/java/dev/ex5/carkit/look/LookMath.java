package dev.ex5.carkit.look;

/**
 * The paint maths of Carstick's Car look (CarLook.cs), ported line for line so that the same look gives the same
 * texels: smoothstep, the hash and value noise, HSV, the tint that keeps the atlas's baked shading, and the nine
 * styles as functions of a point on the car (cm). C#'s Math.Round rounds halves to even: Math.rint here.
 */
public final class LookMath {
    private LookMath() { }

    /** The grey of the body's panels in the original atlas (they are mostly 90 to 110). */
    public static final double PAINT_REF_3D = 100;
    /** The same in the flat top view's sprite sheet (its bonnet is about 74). */
    public static final double PAINT_REF_2D = 78;

    public static double ss(double a, double b, double x) {
        double t = (x - a) / (b - a);
        if (t <= 0) return 0;
        if (t >= 1) return 1;
        return t * t * (3 - 2 * t);
    }

    public static double band(double d, double from, double to) { return band(d, from, to, 0.6); }

    public static double band(double d, double from, double to, double soft) {
        return ss(from - soft, from + soft, d) * (1 - ss(to - soft, to + soft, d));
    }

    public static double frac(double x) { return x - Math.floor(x); }

    public static double lerp(double a, double b, double t) { return a + (b - a) * t; }

    /** Carstick's 32-bit hash (unsigned in C#; the same bits here). */
    public static int hash(int a, int b, int c) {
        int h = a * 374761393 + b * 668265263 + c * (int) 2246822519L + 0x9E3779B9;
        h = (h ^ (h >>> 13)) * 1274126177;
        return h ^ (h >>> 16);
    }

    public static double rand(int a, int b, int c) { return (hash(a, b, c) & 0xFFFFFF) / (double) 0x1000000; }

    static double valueNoise(double x, double y, double z) {
        int xi = (int) Math.floor(x), yi = (int) Math.floor(y), zi = (int) Math.floor(z);
        double xf = x - xi, yf = y - yi, zf = z - zi;
        double u = xf * xf * (3 - 2 * xf), v = yf * yf * (3 - 2 * yf), w = zf * zf * (3 - 2 * zf);
        double x00 = lerp(rand(xi, yi, zi), rand(xi + 1, yi, zi), u), x10 = lerp(rand(xi, yi + 1, zi), rand(xi + 1, yi + 1, zi), u);
        double x01 = lerp(rand(xi, yi, zi + 1), rand(xi + 1, yi, zi + 1), u), x11 = lerp(rand(xi, yi + 1, zi + 1), rand(xi + 1, yi + 1, zi + 1), u);
        return lerp(lerp(x00, x10, v), lerp(x01, x11, v), w);
    }

    public static double fbm(double x, double y, double z) {
        double s = 0, a = 0.55, f = 1, n = 0;
        for (int i = 0; i < 4; i++) { s += a * valueNoise(x * f + 17.3 * i, y * f - 9.1 * i, z * f + 3.7 * i); n += a; a *= 0.5; f *= 2.03; }
        return s / n;
    }

    /** HSV (h in degrees, s and v 0..1) to RGB 0..1, into out[0..2]. */
    public static void hsv(double h, double s, double v, double[] out) {
        h = ((h % 360) + 360) % 360 / 60;
        int i = (int) Math.floor(h);
        double f = h - i, p = v * (1 - s), q = v * (1 - s * f), t = v * (1 - s * (1 - f));
        double r, g, b;
        switch (i) {
            case 0: r = v; g = t; b = p; break;
            case 1: r = q; g = v; b = p; break;
            case 2: r = p; g = v; b = t; break;
            case 3: r = p; g = q; b = v; break;
            case 4: r = t; g = p; b = v; break;
            default: r = v; g = p; b = q; break;
        }
        out[0] = r; out[1] = g; out[2] = b;
    }

    /**
     * One channel of the new paint for an original grey value v: the colour c, darkened in the baked shadows (v
     * below the panels' grey) and lifted toward white in the highlights.
     */
    public static double tint(double c, double v, double reference) {
        double s = v / reference;
        if (s <= 1) return c * Math.pow(Math.max(0, s), 0.85);
        return c + (255 - c) * Math.min(1, (s - 1) * 1.4);
    }

    /** How much of an atlas texel is paint (1) rather than black trim or chrome (0). */
    public static double paintWeight3D(double v) { return ss(18, 42, v) * (1 - ss(150, 185, v)); }

    /** C#'s (byte)(v < 0 ? 0 : v > 255 ? 255 : Math.Round(v)), as 0..255. */
    public static int clampByte(double v) { return v < 0 ? 0 : v > 255 ? 255 : (int) Math.rint(v); }

    /** Colour for patterns drawn over the base: white, or near black over a light base. */
    static void contrast(double[] b, boolean original, double[] out) {
        double lum = original ? 100 : 0.3 * b[0] + 0.59 * b[1] + 0.11 * b[2];
        if (lum > 150) { out[0] = 28; out[1] = 28; out[2] = 32; } else { out[0] = 245; out[1] = 245; out[2] = 245; }
    }

    /**
     * A style at one point of the car's surface (object space, cm: x to the left, y up, z to the front, the front
     * bumper at z = 270), given which axis the surface mostly faces (0 the sides, 1 up, 2 front/back). Returns how
     * much the style covers (0..1); its colour goes into out[0..2].
     */
    public static double pattern(String style, double x, double y, double z, int axis, double[] baseC, boolean original, double[] out) {
        out[0] = out[1] = out[2] = 0;
        double u, v;
        if (axis == 0) { u = z; v = y; } else if (axis == 1) { u = z; v = x; } else { u = x; v = y; }
        switch (style) {
            case "stripes": {
                contrast(baseC, original, out);
                return band(Math.abs(x), 3.5, 17);
            }
            case "flames": {
                double c = axis == 1 ? Math.abs(x) * 0.9 + 40 : y;
                double t = 270 - z;
                double len = 60 + 110 * Math.pow(0.5 + 0.5 * Math.cos(2 * Math.PI * c / 26 + 0.6 * Math.sin(c * 0.07)), 1.5) + 20 * Math.sin(c * 0.045);
                double a = 1 - ss(len - 1.5, len + 1.5, t);
                double q = Math.max(0, Math.min(1, t / len));
                double r, g, b;
                if (q < 0.5) { double k = q / 0.5; r = 255; g = lerp(228, 120, k); b = lerp(70, 10, k); }
                else { double k = (q - 0.5) / 0.5; r = lerp(255, 205, k); g = lerp(120, 25, k); b = 10; }
                double edge = band(t, len - 5, len + 0.5, 0.8);
                out[0] = lerp(r, 120, edge * 0.6); out[1] = lerp(g, 10, edge * 0.6); out[2] = lerp(b, 8, edge * 0.6);
                return a;
            }
            case "camo": {
                double n = fbm(x / 52, y / 52, z / 52);
                double[][] pal = original
                        ? new double[][] { { 88, 98, 58 }, { 112, 86, 52 }, { 46, 62, 38 }, { 32, 32, 28 } }
                        : new double[][] { baseC, { baseC[0] * 0.55, baseC[1] * 0.55, baseC[2] * 0.55 },
                                { lerp(baseC[0], 110, 0.6), lerp(baseC[1], 85, 0.6), lerp(baseC[2], 55, 0.6) }, { 32, 32, 28 } };
                double k1 = ss(0.44, 0.455, n), k2 = ss(0.52, 0.535, n), k3 = ss(0.6, 0.615, n);
                double[] c = pal[0];
                c = mix(c, pal[1], k1); c = mix(c, pal[2], k2); c = mix(c, pal[3], k3);
                out[0] = c[0]; out[1] = c[1]; out[2] = c[2];
                return 1;
            }
            case "dots": {
                contrast(baseC, original, out);
                final double sp = 30, rad = 8;
                double row = Math.floor(v / sp);
                double off = (((int) row) & 1) == 0 ? 0 : sp / 2;
                double du = frac((u + off) / sp) * sp - sp / 2, dv = frac(v / sp) * sp - sp / 2;
                return 1 - ss(rad - 0.7, rad + 0.7, Math.sqrt(du * du + dv * dv));
            }
            case "checkers": {
                contrast(baseC, original, out);
                final double sz = 20;
                double fu = u / sz, fv = v / sz;
                boolean on = (((long) Math.floor(fu) + (long) Math.floor(fv)) & 1) == 0;
                double e = Math.min(Math.min(frac(fu), 1 - frac(fu)), Math.min(frac(fv), 1 - frac(fv))) * sz;
                double sharp = ss(0, 0.7, e);
                return on ? 0.5 + 0.5 * sharp : 0.5 - 0.5 * sharp;
            }
            case "rainbow": {
                double h = Math.max(0, Math.min(1, (270 - z) / 460)) * 300;
                hsv(h, 0.85, 0.97, out);
                out[0] *= 255; out[1] *= 255; out[2] *= 255;
                return 1;
            }
            case "candy": {
                double[] red = original || 0.3 * baseC[0] + 0.59 * baseC[1] + 0.11 * baseC[2] > 170 ? new double[] { 200, 20, 30 } : baseC;
                double f = frac((u + v) * 0.7071 / 24);
                double e = Math.min(Math.min(f, Math.abs(f - 0.5)), 1 - f) * 24;
                double sharp = ss(0, 0.7, e);
                double white = f < 0.5 ? 0.5 - 0.5 * sharp : 0.5 + 0.5 * sharp;
                out[0] = lerp(red[0], 246, white); out[1] = lerp(red[1], 246, white); out[2] = lerp(red[2], 246, white);
                return 1;
            }
            case "snow": {
                final double cell = 44;
                int ci = (int) Math.floor(u / cell), cj = (int) Math.floor(v / cell);
                double jx = (rand(ci, cj, 1) - 0.5) * 14, jy = (rand(ci, cj, 2) - 0.5) * 14;
                double rot = rand(ci, cj, 3) * Math.PI / 3, rad = 9 + rand(ci, cj, 4) * 5;
                double px = u - (ci + 0.5) * cell - jx, py = v - (cj + 0.5) * cell - jy;
                double cs = Math.cos(rot), sn = Math.sin(rot);
                double d = snowflake(px * cs - py * sn, px * sn + py * cs, rad);
                double flake = 1 - ss(0.8, 1.7, d);
                if (!original) { out[0] = 248; out[1] = 248; out[2] = 250; return flake; }
                out[0] = lerp(158, 248, flake); out[1] = lerp(16, 248, flake); out[2] = lerp(28, 250, flake);
                return 1;
            }
            default:
                return 0;
        }
    }

    private static double[] mix(double[] p, double[] q, double k) { return new double[] { lerp(p[0], q[0], k), lerp(p[1], q[1], k), lerp(p[2], q[2], k) }; }

    /** Distance to a six-armed snowflake of radius R centred at the origin. */
    static double snowflake(double px, double py, double R) {
        double r = Math.sqrt(px * px + py * py);
        if (r > R + 3) return r - R;
        double th = Math.atan2(py, px);
        final double sector = Math.PI / 3;
        th -= Math.rint(th / sector) * sector;
        double qx = r * Math.cos(th), qy = Math.abs(r * Math.sin(th));
        double arm = qx < 0 ? r : qx > R ? Math.sqrt((qx - R) * (qx - R) + qy * qy) : qy;
        double b1 = seg(qx, qy, 0.5 * R, 0, 0.5 * R + 0.16 * R, 0.27 * R);
        double b2 = seg(qx, qy, 0.75 * R, 0, 0.75 * R + 0.1 * R, 0.17 * R);
        double hub = Math.max(0, r - 0.16 * R);
        return Math.min(Math.min(arm, hub), Math.min(b1, b2));
    }

    private static double seg(double qx, double qy, double ax, double ay, double bx, double by) {
        double vx = bx - ax, vy = by - ay, wx = qx - ax, wy = qy - ay;
        double t = Math.max(0, Math.min(1, (wx * vx + wy * vy) / (vx * vx + vy * vy)));
        double dx = wx - vx * t, dy = wy - vy * t;
        return Math.sqrt(dx * dx + dy * dy);
    }
}
