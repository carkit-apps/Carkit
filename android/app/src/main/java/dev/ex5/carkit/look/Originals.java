package dev.ex5.carkit.look;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * The car's own files a look is made from (Carstick's CarLookOriginals), kept in Carkit's own folder: once a look is
 * mounted, the car's paths hand out the look's files, not its own. Of the two big maps only the header is kept (the
 * sleigh needs their headers; the 3D car leaves them alone). Plain Java (desk-tested on the real files).
 */
public final class Originals {
    public static final String ATLAS = "J1_complete0812.png.pvr", ATLAS_PNG = "J1_complete0812.png",
            BANJIN = "Banjin3_albedometal.png.pvr", BANJIN_PNG = "Banjin3_albedometal.png", MODEL = "E245_J1_LHD.gltf",
            AORM = "0617_metalness_0617_roughness_J1_ao0813.png.pvr", NORMAL = "test11_normal.exr.pvr",
            SHEET = "carmodel.png", FRAMES = "carmodel.json";

    /** The car's files a look is made from (Carstick's Names). */
    public static final String[] NAMES = { ATLAS, BANJIN, MODEL, AORM, NORMAL, SHEET, FRAMES };
    /** Kept whole; the others (the PVRs but the atlas) by their header only, as NAME + ".head". */
    static boolean whole(String name) { return !name.endsWith(".pvr") || name.equals(ATLAS); }

    public interface Source {
        /** The car's file by its name (in NAMES). */
        InputStream open(String name) throws IOException;
    }

    /** The files straight from a folder (a copy of the car's, in the tests). */
    public static Source folder(final File dir) { return name -> new FileInputStream(new File(dir, name)); }

    private final File dir;

    public Originals(File dir) { this.dir = dir; }

    public File dir() { return dir; }

    private File kept(String name) { return new File(dir, whole(name) ? name : name + ".head"); }

    public boolean complete() {
        for (String n : NAMES) if (!kept(n).isFile()) return false;
        return true;
    }

    /**
     * Copies the car's files into the folder (replacing it), and checks them. Returns null when done, else what is
     * wrong (and the folder is left empty).
     */
    public String copyFrom(Source src) {
        File tmp = new File(dir.getPath() + ".new");
        deleteTree(tmp);
        if (!tmp.mkdirs() && !tmp.isDirectory()) return "Carkit's folder " + tmp + " could not be made";
        try {
            for (String n : NAMES) {
                try (InputStream in = src.open(n)) {
                    if (whole(n)) {
                        try (OutputStream out = new FileOutputStream(new File(tmp, n))) { copy(in, out); }
                    } else {
                        byte[] head = new byte[52];
                        readFully(in, head, 0, 52);
                        int meta = Pvr.le32(head, 48);
                        if (meta < 0 || meta > 1 << 20) throw new IOException(n + " is not a PVR v3 texture");
                        byte[] all = new byte[52 + meta];
                        System.arraycopy(head, 0, all, 0, 52);
                        readFully(in, all, 52, meta);
                        // The rest is read through, so that a file cut short is found here.
                        long rest = 0;
                        byte[] buf = new byte[256 * 1024];
                        for (int k; (k = in.read(buf)) > 0; ) rest += k;
                        if (all.length + rest != Pvr.expectedSize(all)) throw new IOException(n + ": " + (all.length + rest) + " bytes where its header says " + Pvr.expectedSize(all));
                        try (OutputStream out = new FileOutputStream(new File(tmp, n + ".head"))) { out.write(all); }
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            deleteTree(tmp);
            return e.getMessage() == null ? e.toString() : e.getMessage();
        }
        String problem = new Originals(tmp).problem();
        if (problem != null) { deleteTree(tmp); return problem; }
        deleteTree(dir);
        if (!tmp.renameTo(dir)) { deleteTree(tmp); return "Carkit's folder " + dir + " could not be written"; }
        return null;
    }

    /** What is wrong with the files kept; null when they are all there and as Car look expects. */
    public String problem() {
        for (String n : NAMES) if (!kept(n).isFile()) return n + " is missing";
        try {
            Pvr a = Pvr.read(kept(ATLAS), false);
            if (a.width != 2048 || a.height != 2048 || a.bytesPerPixel != 3 || a.mips != 12 || a.size != 16777283)
                return ATLAS + " is not the 2048x2048 RGB texture with 12 levels this was made for";
            if (header(BANJIN).bytesPerPixel != 3) return BANJIN + " is not an RGB texture";
            Pvr c = header(AORM);
            if (c.bytesPerPixel != 3 || c.width != 2048) return AORM + " is not the 2048x2048 RGB texture this was made for";
            Pvr d = header(NORMAL);
            if (d.bytesPerPixel != 6 || d.width != 2048) return NORMAL + " is not the 2048x2048 half-float texture this was made for";
            String head = text(MODEL);
            if (!head.contains("\"M_Vehicle_1\"") || !head.contains("J1_complete0812.png")) return MODEL + " is not the EX5's model";
            if (!text(FRAMES).contains("BASE_CE_CB")) return FRAMES + " is not the EX5's top view";
        } catch (IOException | RuntimeException e) {
            return e.getMessage() == null ? e.toString() : e.getMessage();
        }
        return null;
    }

    public Pvr atlas() throws IOException { return Pvr.read(kept(ATLAS), true); }

    /** One of the PVRs by its header (all its sizes; no pixels). */
    public Pvr header(String name) throws IOException {
        if (whole(name)) return Pvr.read(kept(name), false);
        return Pvr.fromHeader(readAll(kept(name)), name);
    }

    public Gltf model() throws IOException { return Gltf.parse(text(MODEL)); }

    public Sheet sheet() throws IOException {
        Png png;
        try (InputStream in = new FileInputStream(kept(SHEET))) { png = Png.read(in); }
        int[] src = { 948, 1188 };
        List<Sheet.Frame> frames = Sheet.frames(text(FRAMES), src);
        return new Sheet(png, frames, src[0], src[1]);
    }

    private String text(String name) throws IOException { return new String(readAll(kept(name)), StandardCharsets.UTF_8); }

    // ------------------------------------------------------------------ small file helpers

    static byte[] readAll(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) { return readAll(in); }
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        copy(in, b);
        return b.toByteArray();
    }

    static long copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[256 * 1024];
        long n = 0;
        for (int k; (k = in.read(buf)) > 0; ) { out.write(buf, 0, k); n += k; }
        return n;
    }

    static void readFully(InputStream in, byte[] b, int off, int len) throws IOException {
        while (len > 0) {
            int k = in.read(b, off, len);
            if (k <= 0) throw new IOException("file cut short");
            off += k; len -= k;
        }
    }

    static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
