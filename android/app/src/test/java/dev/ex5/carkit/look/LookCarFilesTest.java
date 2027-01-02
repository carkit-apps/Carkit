package dev.ex5.carkit.look;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;

/**
 * Car appearance on the car's real files, against what Carstick made from the same files (byte for byte where the
 * maths allows). Skipped when the files are not on this computer: the car's originals in
 * %LOCALAPPDATA%\Temp\carstick-tests\carlook\originals (never in git), Carstick's outputs next to them
 * (files-sleigh, files-white-stripes, files-original-flames). CARKIT_LOOK_DIR points elsewhere.
 */
public class LookCarFilesTest {
    private static File base, origDir;
    private static Originals originals;
    private static ExecutorService pool;
    private static File tmp;

    @BeforeClass public static void setUp() throws IOException {
        String env = System.getenv("CARKIT_LOOK_DIR");
        String local = System.getenv("LOCALAPPDATA");
        base = env != null && !env.isEmpty() ? new File(env) : local != null ? new File(local, "Temp/carstick-tests/carlook") : new File("none");
        origDir = new File(base, "originals");
        if (!new File(origDir, Originals.ATLAS).isFile()) return;
        tmp = Files.createTempDirectory("carkit-look").toFile();
        originals = new Originals(new File(tmp, "originals"));
        assertNull(originals.copyFrom(Originals.folder(origDir)));
        pool = Rows.pool();
    }

    @AfterClass public static void tearDown() {
        if (pool != null) pool.shutdownNow();
        Originals.deleteTree(tmp);
    }

    private static void need(String sub) {
        assumeTrue("the car's files are not on this computer (" + origDir + ")", originals != null);
        if (sub != null) assumeTrue("Carstick's " + sub + " is not on this computer", new File(base, sub).isDirectory());
    }

    @Test public void originals_keptAndChecked() throws IOException {
        need(null);
        assertTrue(originals.complete());
        assertNull(originals.problem());
        // the two big maps by their header only
        assertTrue(new File(originals.dir(), Originals.NORMAL + ".head").length() < 4096);
        assertEquals(33554537, originals.header(Originals.NORMAL).size);
        assertEquals(6, originals.header(Originals.NORMAL).bytesPerPixel);
        assertEquals(16777283, originals.header(Originals.AORM).size);
    }

    @Test public void gltf_theRealModel() throws IOException {
        need(null);
        Gltf g = originals.model();
        assertEquals(68, g.meshes.size());
        int body = Painter.bodyMeshes(g).size();
        assertTrue("body meshes " + body, body > 0);
        for (Gltf.Mesh m : g.meshes) {
            assertEquals(m.name, 0, m.idx.length % 3);
            assertEquals(m.name, m.vertexCount() * 2, m.uv.length);
            for (int i : m.idx) assertTrue(m.name, i >= 0 && i < m.vertexCount());
        }
        Painter p = new Painter(originals.atlas(), g);
        int covered = 0;
        for (int o = 0; o < Painter.N * Painter.N; o++) if (p.covered(o)) covered++;
        assertTrue("covered " + covered, covered > 500_000);
    }

    @Test public void topView_framesAndPreview() throws IOException {
        need(null);
        Sheet s = originals.sheet();
        assertEquals(948, s.sourceW);
        assertEquals(1188, s.sourceH);
        assertTrue(s.frames.size() >= 20);
        int[] box = new int[4];
        int[] px = s.compose(box);
        assertEquals(box[2] * box[3], px.length);
        // the car (213 px across, 517 along) with a margin
        assertTrue(box[2] >= 213 && box[2] < 300);
        assertTrue(box[3] >= 517 && box[3] < 700);
        int opaque = 0;
        for (int v : px) if (v >>> 24 == 255) opaque++;
        assertTrue("opaque " + opaque, opaque > 213 * 400);
        writePreview(s, "preview-original.png");
    }

    /** The sleigh's PVRs, made on the head unit from the PNGs in the app with the car's headers: Carstick's byte for byte. */
    @Test public void sleigh_reproducesCarstickByteForByte() throws Exception {
        need("files-sleigh");
        File out = new File(tmp, "sleigh");
        LookFiles.Made m = LookFiles.make(Look.parse("sleigh/original/none"), originals, assets(), out, pool, w -> { });
        File want = new File(base, "files-sleigh");
        String[] names = { Originals.MODEL, Originals.ATLAS, Originals.ATLAS_PNG, Originals.AORM, Originals.NORMAL, Originals.SHEET };
        assertEquals(names.length, m.md5.size());
        for (String n : names) {
            assertEquals(n, md5(new File(want, n)), m.md5.get(n));
            assertEquals(n, md5(new File(want, n)), md5(new File(out, n)));
        }
        writePreview(m.sheet, "preview-sleigh.png");
    }

    @Test public void whiteStripes_asCarstick() throws Exception {
        need("files-white-stripes");
        compareWithCarstick("car/#F6F6F3/stripes", "files-white-stripes");
    }

    @Test public void originalFlames_asCarstick() throws Exception {
        need("files-original-flames");
        compareWithCarstick("car/original/flames", "files-original-flames");
    }

    private void compareWithCarstick(String key, String sub) throws Exception {
        File out = new File(tmp, sub);
        long t0 = System.nanoTime();
        LookFiles.Made m = LookFiles.make(Look.parse(key), originals, assets(), out, pool, w -> { });
        long ms = (System.nanoTime() - t0) / 1_000_000;
        File want = new File(base, sub);
        String[] have = out.list();
        java.util.Arrays.sort(have);
        String[] expect = want.list();
        java.util.Arrays.sort(expect);
        assertEquals(String.join(",", expect), String.join(",", have));
        // the textures: byte for byte (so far not one texel rounds the other way between C# and Java)
        for (String n : new String[] { Originals.ATLAS, Originals.BANJIN }) {
            File a = new File(want, n);
            if (!a.isFile()) continue;
            byte[] x = Files.readAllBytes(a.toPath()), y = Files.readAllBytes(new File(out, n).toPath());
            assertEquals(n, x.length, y.length);
            int diff = 0, worst = 0;
            for (int i = 0; i < x.length; i++) if (x[i] != y[i]) { diff++; worst = Math.max(worst, Math.abs((x[i] & 255) - (y[i] & 255))); }
            System.out.println(key + " " + n + ": " + diff + " of " + x.length + " bytes differ (at most by " + worst + "), made in " + ms + " ms");
            assertEquals(n + ": bytes that differ (at most by " + worst + ")", 0, diff);
        }
        // the PNGs: the same pixels (the encoders differ)
        for (String n : new String[] { Originals.ATLAS_PNG, Originals.SHEET, Originals.BANJIN_PNG }) {
            File a = new File(want, n);
            if (!a.isFile()) continue;
            Png x = read(a), y = read(new File(out, n));
            assertEquals(n, x.width, y.width);
            assertEquals(n, x.height, y.height);
            // Opaque pixels only: Windows' decoder (GDI+) goes through premultiplied alpha and so changes the colour of
            // the sheet's semi-transparent edge pixels by up to 27 before Carstick paints them; Png reads them exactly.
            int diff = 0, worst = 0, translucent = 0;
            for (int i = 0; i < x.rgba.length; i++) {
                if (x.rgba[i] == y.rgba[i]) continue;
                if ((x.rgba[i | 3] & 255) != 255) { translucent++; continue; }
                diff++;
                worst = Math.max(worst, Math.abs((x.rgba[i] & 255) - (y.rgba[i] & 255)));
            }
            System.out.println(key + " " + n + ": " + diff + " of " + x.rgba.length + " values of opaque pixels differ (at most by " + worst + "); "
                    + translucent + " of semi-transparent ones (Windows' decoder)");
            assertEquals(n + ": values of opaque pixels that differ (at most by " + worst + ")", 0, diff);
        }
        writePreview(m.sheet, "preview-" + sub.replace("files-", "") + ".png");
    }

    // ------------------------------------------------------------------ helpers

    private static LookFiles.SleighAssets assets() {
        File dir = new File("src/main/assets/look/sleigh");
        return name -> new FileInputStream(new File(dir, name));
    }

    private static Png read(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) { return Png.read(in); }
    }

    private static String md5(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[1 << 16];
            for (int k; (k = in.read(b)) > 0; ) md.update(b, 0, k);
        }
        return LookFiles.hex(md.digest());
    }

    /** The composed top view, for a look by eye: into build/look-previews. */
    private static void writePreview(Sheet s, String name) throws IOException {
        int[] box = new int[4];
        int[] px = s.compose(box);
        byte[] rgba = new byte[px.length * 4];
        for (int i = 0; i < px.length; i++) {
            rgba[i * 4] = (byte) (px[i] >> 16); rgba[i * 4 + 1] = (byte) (px[i] >> 8); rgba[i * 4 + 2] = (byte) px[i]; rgba[i * 4 + 3] = (byte) (px[i] >>> 24);
        }
        File dir = new File("build/look-previews");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        Files.write(new File(dir, name).toPath(), Png.encode(rgba, box[2], box[3], 4));
        assertTrue(Png.read(new ByteArrayInputStream(Files.readAllBytes(new File(dir, name).toPath()))).width == box[2]);
    }
}
