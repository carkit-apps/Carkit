package dev.ex5.carkit.look;

import java.util.Locale;

/**
 * One chosen look for the 3D car of the parking view (the "360 view"): the model (the car, or Santa's sleigh), a
 * base colour (null: the car's own grey) and a style. Ported from Carstick's CarLook.cs (Look, the swatches and the
 * styles), so that the keys are the same in both: "car/#RRGGBB/stripes", the car's own colour written "original".
 * No Android in here (desk-tested).
 */
public final class Look {
    public static final String CAR = "car", SLEIGH = "sleigh";

    /** "car" or "sleigh". */
    public final String model;
    /** 0xRRGGBB, or null for the car's own grey. */
    public final Integer base;
    /** One of STYLES' ids ("none" for plain); always "none" for the sleigh. */
    public final String style;

    public Look(String model, Integer base, String style) {
        this.model = SLEIGH.equals(model) ? SLEIGH : CAR;
        this.base = base == null ? null : base & 0xFFFFFF;
        this.style = this.model.equals(SLEIGH) || styleIndex(style) < 0 ? "none" : style;
    }

    public boolean isOriginal() { return CAR.equals(model) && base == null && "none".equals(style); }
    public boolean sleigh() { return SLEIGH.equals(model); }

    public String colourText() { return base == null ? "original" : String.format(Locale.ROOT, "#%06X", base); }

    /** Stable text for the settings: "car/#FFFFFF/stripes" (as Carstick writes it). */
    public String key() { return model + "/" + colourText() + "/" + (sleigh() ? "none" : style); }

    /** A key read back; anything not understood falls back to the original's part. */
    public static Look parse(String key) {
        String[] p = (key == null ? "" : key).split("/", -1);
        String model = p.length > 0 && (p[0].equals(CAR) || p[0].equals(SLEIGH)) ? p[0] : CAR;
        Integer base = null;
        if (p.length > 1 && p[1].startsWith("#") && p[1].length() == 7) {
            try { base = Integer.parseInt(p[1].substring(1), 16); } catch (NumberFormatException ignored) { }
        }
        String style = p.length > 2 && styleIndex(p[2]) >= 0 ? p[2] : "none";
        return new Look(model, base, style);
    }

    @Override public boolean equals(Object o) { return o instanceof Look && ((Look) o).key().equals(key()); }
    @Override public int hashCode() { return key().hashCode(); }
    @Override public String toString() { return key(); }

    // ------------------------------------------------------------------ swatches and styles

    public static final class Swatch {
        public final String id, name;
        /** 0xRRGGBB, or null for the car's own grey. */
        public final Integer rgb;
        Swatch(String id, String name, Integer rgb) { this.id = id; this.name = name; this.rgb = rgb; }
    }

    public static final class Style {
        public final String id, name;
        Style(String id, String name) { this.id = id; this.name = name; }
    }

    /** The 11 colours of Carstick's Car look, in its order: the car's own grey first. */
    public static final Swatch[] COLOURS = {
            new Swatch("original", "Original grey", null),
            new Swatch("white", "White", rgb(246, 246, 243)),
            new Swatch("black", "Black", rgb(22, 22, 24)),
            new Swatch("silver", "Silver", rgb(192, 195, 200)),
            new Swatch("red", "Red", rgb(200, 20, 28)),
            new Swatch("blue", "Blue", rgb(28, 72, 196)),
            new Swatch("green", "Green", rgb(24, 132, 62)),
            new Swatch("yellow", "Yellow", rgb(242, 202, 22)),
            new Swatch("orange", "Orange", rgb(242, 112, 16)),
            new Swatch("pink", "Pink", rgb(240, 108, 172)),
            new Swatch("purple", "Purple", rgb(116, 46, 172)),
    };

    /** The 9 styles, "none" (Plain) first. */
    public static final Style[] STYLES = {
            new Style("none", "Plain"),
            new Style("stripes", "Racing stripes"),
            new Style("flames", "Flames"),
            new Style("camo", "Camouflage"),
            new Style("dots", "Polka dots"),
            new Style("checkers", "Checkers"),
            new Style("rainbow", "Rainbow"),
            new Style("candy", "Candy cane"),
            new Style("snow", "Snowflakes"),
    };

    public static final Look ORIGINAL = new Look(CAR, null, "none");   // (after STYLES: the constructor reads them)

    public static int rgb(int r, int g, int b) { return (r & 255) << 16 | (g & 255) << 8 | (b & 255); }

    public static int styleIndex(String id) {
        for (int i = 0; i < STYLES.length; i++) if (STYLES[i].id.equals(id)) return i;
        return -1;
    }

    public static String styleName(String id) {
        int i = styleIndex(id);
        return i < 0 ? id : STYLES[i].name;
    }

    /** The swatch with exactly this colour, or null (a custom colour). */
    public static Swatch swatchOf(Integer rgb) {
        for (Swatch s : COLOURS) if (rgb == null ? s.rgb == null : rgb.equals(s.rgb)) return s;
        return null;
    }

    /** The colour's name ("Red"), or "#C8141C" for a custom one. */
    public static String colourName(Integer rgb) {
        Swatch s = swatchOf(rgb);
        return s != null ? s.name : String.format(Locale.ROOT, "#%06X", rgb & 0xFFFFFF);
    }

    /**
     * In a few words, for the screen: "Original look", "Red · racing stripes", "White", "Original grey · flames",
     * "Santa's sleigh".
     */
    public String describe() {
        if (isOriginal()) return "Original look";
        if (sleigh()) return "Santa's sleigh";
        String colour = colourName(base);
        return "none".equals(style) ? colour : colour + " · " + styleName(style).toLowerCase(Locale.ROOT);
    }
}
