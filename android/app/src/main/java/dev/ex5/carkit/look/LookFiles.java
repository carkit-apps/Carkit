package dev.ex5.carkit.look;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * Makes the files of one look into a folder, by their names on the car (Carstick's CarLookPainter.Make), and gives
 * each one's MD5 (the root script checks the copies against them). Nothing for the original car: its files stay as
 * they are. The sleigh is not painted here: its files come with the app (Carstick made them; see Sleigh).
 */
public final class LookFiles {
    /** Every file a look may replace, in Carstick's order (CarLookCar.Targets). */
    public static final String[] TARGETS = {
            Originals.ATLAS, Originals.ATLAS_PNG, Originals.BANJIN, Originals.BANJIN_PNG, Originals.MODEL, Originals.AORM, Originals.NORMAL, Originals.SHEET,
    };

    /** The sleigh's files in the app: the model, the paint, its ao/roughness/metal map and the top view. */
    public interface SleighAssets {
        InputStream open(String name) throws IOException;
    }

    public static final String SLEIGH_MODEL = "E245_J1_LHD.gltf", SLEIGH_ATLAS = "J1_complete0812.png", SLEIGH_AORM = "sleigh-aorm.png", SLEIGH_SHEET = "carmodel.png";
    /** The sleigh's normal map: every texel "straight out" (half floats 0, 0.5, 1 as the car stores them). */
    static final byte[] FLAT_NORMAL = { 0x00, 0x38, 0x00, 0x38, 0x00, 0x3C };

    public interface Progress { void step(String what); }

    /** What was made: each file's MD5 (in TARGETS' order), and the painted top view for the preview. */
    public static final class Made {
        public final Map<String, String> md5 = new LinkedHashMap<>();
        public Sheet sheet;
    }

    public static Made make(Look look, Originals originals, SleighAssets sleigh, File dir, ExecutorService pool, Progress progress) throws IOException {
        Originals.deleteTree(dir);
        if (!dir.mkdirs() && !dir.isDirectory()) throw new IOException("Carkit's folder " + dir + " could not be made");
        Made made = new Made();
        if (look.isOriginal()) { made.sheet = originals.sheet(); return made; }
        if (look.sleigh()) { makeSleigh(originals, sleigh, dir, made, pool, progress); return made; }

        double[] baseC = look.base == null ? null : new double[] { look.base >> 16 & 255, look.base >> 8 & 255, look.base & 255 };
        progress.step("Reading the car's model");
        Pvr atlas = originals.atlas();
        Painter painter = new Painter(atlas, originals.model());
        progress.step("Painting the car");
        byte[] rgb = painter.paintAtlas(look.style, baseC, pool);
        painter = null;
        try (Out o = new Out(dir, Originals.ATLAS)) { atlas.writeRgb(rgb, o.out, pool); made.md5.put(Originals.ATLAS, o.done()); }
        atlas.level0 = null;
        try (Out o = new Out(dir, Originals.ATLAS_PNG)) { Png.write(o.out, rgb, Painter.N, Painter.N, 3); made.md5.put(Originals.ATLAS_PNG, o.done()); }
        rgb = null;
        if (baseC != null) {
            byte[] px = Painter.banjinPixel(baseC);
            Pvr banjin = originals.header(Originals.BANJIN);
            try (Out o = new Out(dir, Originals.BANJIN)) { banjin.writeSolid(px, o.out); made.md5.put(Originals.BANJIN, o.done()); }
            byte[] solid = new byte[banjin.width * banjin.height * 3];
            for (int i = 0; i < solid.length; i += 3) { solid[i] = px[0]; solid[i + 1] = px[1]; solid[i + 2] = px[2]; }
            try (Out o = new Out(dir, Originals.BANJIN_PNG)) { Png.write(o.out, solid, banjin.width, banjin.height, 3); made.md5.put(Originals.BANJIN_PNG, o.done()); }
        }
        progress.step("Painting the top view");
        Sheet sheet = originals.sheet();
        made.sheet = sheet.with(sheet.paint(look.style, baseC, pool));
        try (Out o = new Out(dir, Originals.SHEET)) { Png.write(o.out, made.sheet.rgba, sheet.width, sheet.height, 4); made.md5.put(Originals.SHEET, o.done()); }
        return reorder(made);
    }

    private static void makeSleigh(Originals originals, SleighAssets sleigh, File dir, Made made, ExecutorService pool, Progress progress) throws IOException {
        progress.step("Unpacking the sleigh");
        try (Out o = new Out(dir, Originals.MODEL); InputStream in = sleigh.open(SLEIGH_MODEL)) { Originals.copy(in, o.out); made.md5.put(Originals.MODEL, o.done()); }
        byte[] atlasPng;
        try (InputStream in = sleigh.open(SLEIGH_ATLAS)) { atlasPng = Originals.readAll(in); }
        try (Out o = new Out(dir, Originals.ATLAS_PNG)) { Pvr.write(o.out, atlasPng, 0, atlasPng.length); made.md5.put(Originals.ATLAS_PNG, o.done()); }
        Png a = Png.read(new java.io.ByteArrayInputStream(atlasPng));
        atlasPng = null;
        Pvr atlasHead = originals.header(Originals.ATLAS);
        try (Out o = new Out(dir, Originals.ATLAS)) { atlasHead.writeRgb(a.rgb(), o.out, pool); made.md5.put(Originals.ATLAS, o.done()); }
        a = null;
        Png arm;
        try (InputStream in = sleigh.open(SLEIGH_AORM)) { arm = Png.read(in); }
        try (Out o = new Out(dir, Originals.AORM)) { originals.header(Originals.AORM).writeRgb(arm.rgb(), o.out, pool); made.md5.put(Originals.AORM, o.done()); }
        arm = null;
        try (Out o = new Out(dir, Originals.NORMAL)) { originals.header(Originals.NORMAL).writeSolid(FLAT_NORMAL, o.out); made.md5.put(Originals.NORMAL, o.done()); }
        byte[] sheetPng;
        try (InputStream in = sleigh.open(SLEIGH_SHEET)) { sheetPng = Originals.readAll(in); }
        try (Out o = new Out(dir, Originals.SHEET)) { Pvr.write(o.out, sheetPng, 0, sheetPng.length); made.md5.put(Originals.SHEET, o.done()); }
        made.sheet = sleighSheet(originals.sheet(), sheetPng);
        reorder(made);
    }

    /** The sleigh's top view: its own pixels over the car's frames (it was drawn on the car's sheet). */
    public static Sheet sleighSheet(Sheet car, byte[] sheetPng) throws IOException {
        Png p = Png.read(new java.io.ByteArrayInputStream(sheetPng));
        if (p.width != car.width || p.height != car.height) throw new IOException("the sleigh's top view is not the size of the car's");
        return car.with(p.rgba);
    }

    private static Made reorder(Made m) {
        Map<String, String> sorted = new LinkedHashMap<>();
        for (String t : TARGETS) if (m.md5.containsKey(t)) sorted.put(t, m.md5.get(t));
        m.md5.clear();
        m.md5.putAll(sorted);
        return m;
    }

    /** One file being written: to NAME.part, then renamed; its MD5 on the way. */
    private static final class Out implements AutoCloseable {
        final File file, part;
        final MessageDigest md;
        final OutputStream out;
        boolean ok;

        Out(File dir, String name) throws IOException {
            file = new File(dir, name);
            part = new File(dir, name + ".part");
            try { md = MessageDigest.getInstance("MD5"); } catch (NoSuchAlgorithmException e) { throw new IOException(e); }
            out = new DigestOutputStream(new BufferedOutputStream(new FileOutputStream(part), 256 * 1024), md);
        }

        String done() throws IOException {
            out.close();
            if (!part.renameTo(file)) throw new IOException(file.getName() + " could not be written");
            ok = true;
            //noinspection ResultOfMethodCallIgnored
            file.setReadable(true, false);
            return hex(md.digest());
        }

        @Override public void close() throws IOException {
            if (ok) return;
            try { out.close(); } finally { //noinspection ResultOfMethodCallIgnored
                part.delete(); }
        }
    }

    public static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format(Locale.ROOT, "%02x", x & 255));
        return s.toString();
    }
}
