package dev.ex5.carkit.look;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Map;

/** Car appearance without the car's files: the look keys, the maths, PVR and PNG round trips, the root script. */
public class LookTest {
    // ------------------------------------------------------------------ keys

    @Test public void keys_asCarstickWritesThem() {
        assertEquals("car/original/none", Look.ORIGINAL.key());
        Look l = Look.parse("car/#FFFFFF/stripes");
        assertEquals(Integer.valueOf(0xFFFFFF), l.base);
        assertEquals("stripes", l.style);
        assertEquals("car/#FFFFFF/stripes", l.key());
        assertEquals("car/#C8141C/flames", new Look("car", Look.rgb(200, 20, 28), "flames").key());
        // the sleigh has no style
        assertEquals("sleigh/original/none", new Look("sleigh", null, "stripes").key());
        assertTrue(Look.parse("sleigh/original/none").sleigh());
    }

    @Test public void keys_nonsenseFallsBack() {
        assertTrue(Look.parse(null).isOriginal());
        assertTrue(Look.parse("").isOriginal());
        assertTrue(Look.parse("boat/#12/zigzag").isOriginal());
        Look l = Look.parse("car/#GGGGGG/dots");
        assertNull(l.base);
        assertEquals("dots", l.style);
        assertFalse(l.isOriginal());
        assertEquals(Look.parse("car/#c8141c/none"), Look.parse("car/#C8141C/none"));
    }

    @Test public void describe_forTheScreen() {
        assertEquals("Original look", Look.ORIGINAL.describe());
        assertEquals("Red · racing stripes", Look.parse("car/#C8141C/stripes").describe());
        assertEquals("White", Look.parse("car/#F6F6F3/none").describe());
        assertEquals("Original grey · flames", Look.parse("car/original/flames").describe());
        assertEquals("#123456 · polka dots", Look.parse("car/#123456/dots").describe());
        assertEquals("Santa's sleigh", Look.parse("sleigh/original/none").describe());
        assertEquals(11, Look.COLOURS.length);
        assertEquals(9, Look.STYLES.length);
    }

    // ------------------------------------------------------------------ maths

    @Test public void maths_basics() {
        assertEquals(0, LookMath.ss(1, 2, 0.5), 0);
        assertEquals(1, LookMath.ss(1, 2, 3), 0);
        assertEquals(0.5, LookMath.ss(0, 1, 0.5), 1e-12);
        assertEquals(0.25, LookMath.frac(-1.75), 1e-12);
        // C#'s Math.Round: halves to even
        assertEquals(2, LookMath.clampByte(2.5));
        assertEquals(4, LookMath.clampByte(3.5));
        assertEquals(0, LookMath.clampByte(-3));
        assertEquals(255, LookMath.clampByte(300));
        // the tint keeps the panel grey's colour, darkens below it, lightens above it
        assertEquals(200, LookMath.tint(200, 100, 100), 1e-9);
        assertTrue(LookMath.tint(200, 50, 100) < 200);
        assertEquals(255, LookMath.tint(200, 200, 100), 1e-9);
        double[] c = new double[3];
        LookMath.hsv(120, 1, 1, c);
        assertArrayEquals(new double[] { 0, 1, 0 }, c, 1e-12);
    }

    @Test public void hash_isCarstickUnsignedHash() {
        // h = 0x9E3779B9; h = (h ^ h >> 13) * 1274126177; h ^ h >> 16 (uint32), worked out by hand for (0, 0, 0)
        long h = 0x9E3779B9L;
        h = ((h ^ (h >>> 13)) * 1274126177L) & 0xFFFFFFFFL;
        h = h ^ (h >>> 16);
        assertEquals((int) h, LookMath.hash(0, 0, 0));
        double r = LookMath.rand(3, -7, 2);
        assertTrue(r >= 0 && r < 1);
        double n = LookMath.fbm(0.3, 1.7, -2.2);
        assertTrue(n >= 0 && n <= 1);
    }

    @Test public void patterns_coverWhereExpected() {
        double[] out = new double[3], white = { 246, 246, 243 };
        assertEquals(1, LookMath.pattern("stripes", 10, 100, 0, 1, white, false, out), 1e-9);    // inside the stripe
        assertArrayEquals(new double[] { 28, 28, 32 }, out, 0);                                     // dark over white
        assertEquals(0, LookMath.pattern("stripes", 40, 100, 0, 1, white, false, out), 1e-9);
        assertEquals(1, LookMath.pattern("flames", 50, 80, 265, 0, white, false, out), 1e-9);      // at the front
        assertEquals(0, LookMath.pattern("flames", 50, 80, -150, 0, white, false, out), 1e-9);     // not at the back
        assertEquals(0, LookMath.pattern("none", 0, 0, 0, 0, white, false, out), 0);
        assertTrue(LookMath.snowflake(0, 0, 10) == 0);
        assertTrue(LookMath.snowflake(30, 30, 10) > 20);
    }

    // ------------------------------------------------------------------ PVR and PNG

    private static byte[] header(int w, int h, int mips, int bitsPerChannel, int channels) {
        byte[] b = new byte[52 + 4];
        put(b, 0, 0x03525650);
        b[8] = 'r'; b[9] = 'g'; b[10] = 'b'; if (channels > 3) b[11] = 'a';
        for (int i = 0; i < channels; i++) b[12 + i] = (byte) bitsPerChannel;
        put(b, 24, h); put(b, 28, w); put(b, 32, 1); put(b, 36, 1); put(b, 40, 1); put(b, 44, mips); put(b, 48, 4);
        b[52] = 'M'; b[53] = 'E'; b[54] = 'T'; b[55] = 'A';
        return b;
    }

    private static void put(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24); }

    @Test public void pvr_roundTrip() throws Exception {
        byte[] head = header(4, 4, 3, 8, 3);
        Pvr p = Pvr.fromHeader(head, "t.pvr");
        assertEquals(4, p.width);
        assertEquals(3, p.bytesPerPixel);
        assertEquals(56 + 48 + 12 + 3, p.size);
        byte[] rgb = new byte[48];
        for (int i = 0; i < 16; i++) { rgb[i * 3] = (byte) (i * 10); rgb[i * 3 + 1] = (byte) 200; rgb[i * 3 + 2] = (byte) (i % 2 == 0 ? 0 : 255); }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        p.writeRgb(rgb, out, null);
        byte[] f = out.toByteArray();
        assertEquals(p.size, f.length);
        Pvr back = Pvr.read(new ByteArrayInputStream(f), f.length, "t.pvr", true);
        assertArrayEquals(head, back.header);
        assertArrayEquals(rgb, back.level0);
        // level 1, pixel (0,0): the box of pixels 0, 1, 4, 5 → (0+10+40+50+2)>>2 = 25; blue (0+255+0+255+2)>>2 = 128
        int l1 = 56 + 48;
        assertEquals(25, f[l1] & 255);
        assertEquals(200, f[l1 + 1] & 255);
        assertEquals(128, f[l1 + 2] & 255);
        // level 2 (1x1) from level 1's four
        assertEquals(f.length - 3, l1 + 12);
    }

    @Test public void pvr_solidAndChecks() throws Exception {
        byte[] head = header(4, 2, 2, 16, 3);
        Pvr p = Pvr.fromHeader(head, "n.pvr");
        assertEquals(6, p.bytesPerPixel);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        p.writeSolid(LookFiles.FLAT_NORMAL, out);
        byte[] f = out.toByteArray();
        assertEquals(p.size, f.length);
        for (int i = head.length; i < f.length; i++) assertEquals(LookFiles.FLAT_NORMAL[(i - head.length) % 6], f[i]);
        try {
            Pvr.read(new ByteArrayInputStream(f), f.length + 1, "n.pvr", false);
            throw new AssertionError("a wrong length must be refused");
        } catch (java.io.IOException expected) { assertTrue(expected.getMessage().contains("header says")); }
    }

    @Test public void png_roundTrip() throws Exception {
        int w = 37, h = 11;
        byte[] rgba = new byte[w * h * 4], rgb = new byte[w * h * 3];
        java.util.Random r = new java.util.Random(5);
        r.nextBytes(rgba);
        r.nextBytes(rgb);
        Png a = Png.read(new ByteArrayInputStream(Png.encode(rgba, w, h, 4)));
        assertEquals(w, a.width);
        assertArrayEquals(rgba, a.rgba);
        Png b = Png.read(new ByteArrayInputStream(Png.encode(rgb, w, h, 3)));
        assertArrayEquals(rgb, b.rgb());
    }

    @Test public void json_reads() {
        Object o = LookJson.parse("{\"a\":[1,2.5,-3e2],\"b\":{\"c\":\"x\\\"y\\u0041\"},\"t\":true,\"n\":null}");
        assertEquals(3, LookJson.arr(o, "a").size());
        assertEquals(-300.0, (Double) LookJson.arr(o, "a").get(2), 0);
        assertEquals("x\"yA", LookJson.str(LookJson.obj(o, "b"), "c"));
        assertEquals(7, LookJson.num(o, "missing", 7));
    }

    // ------------------------------------------------------------------ the script

    @Test public void script_targetsAndVerbs() {
        String s = LookScript.text(LookScript.IMAGE_DIR);
        assertTrue(s.startsWith("#!/system/bin/sh\n"));
        assertTrue(s.contains("D=/data/local/tmp/avmlook\n"));
        assertTrue(s.contains("J1_complete0812.png.pvr:/vendor/geely_aps/avm_resource/image/carmodel3d/junlian/E245_J1_LHD/animation3d/models/Geely/main/J1_complete0812.png.pvr"));
        assertTrue(s.contains("carmodel.png:/vendor/geely_aps/avm_resource/image/carmodel2d/carmodel.png"));
        assertTrue(s.contains("mounted() { grep -F -q \" $1 \" /proc/1/mounts; }"));
        for (String verb : new String[] { "status)", "restart)", "copy)", "mount)", "clean)", "verify)" }) assertTrue(verb, s.contains(verb));
        assertTrue(s.contains("mount -o bind $f $t"));
        // 0.8.4: the restart waits for "stopped" instead of a fixed second, and says when it stopped and started
        assertTrue(s.contains("echo \"stop-at $(up)\"; stop $S;"));
        assertTrue(s.contains("echo \"start-at $(up)\"; start $S;"));
        assertTrue(s.contains("service check $B"));
        // verify comes before the unmount loop: it changes nothing
        assertTrue(s.indexOf("verify)") < s.indexOf("umount $t"));
        assertTrue(s.trim().endsWith("echo look-done"));
        // 8 targets, as Carstick's
        assertEquals(8, LookScript.targets(LookScript.IMAGE_DIR).size());
        // no single quote anywhere (it goes through a quoted printf)
        assertFalse(s.contains("'"));
    }

    @Test public void script_answers() {
        String out = "unmounted /a/x.pvr (2)\nmd5 0123ABCD x.pvr\nmd5 ffff y.png\nmounted /a/x.pvr\nmount-failed /a/y.png\nservice running\nlook-done\n";
        assertTrue(LookScript.done(out));
        assertEquals("[/a/x.pvr]", LookScript.with(out, "unmounted").toString());
        assertEquals("[/a/x.pvr]", LookScript.with(out, "mounted").toString());
        assertEquals("[/a/y.png]", LookScript.with(out, "mount-failed").toString());
        Map<String, String> m = LookScript.sums(out);
        assertEquals("0123abcd", m.get("x.pvr"));
        assertEquals("running", LookScript.service(out));
        assertEquals("no-service", LookScript.service("no-service\nlook-done"));
        assertFalse(LookScript.done("mounted /a\n"));
    }

    // ------------------------------------------------------------------ 0.8.4: verify, the restart's times

    @Test public void verify_matchesOnlyTheSameFilesAndSums() {
        Map<String, String> saved = new java.util.LinkedHashMap<>();
        saved.put("carmodel.png", "0123456789abcdef0123456789abcdef");
        saved.put("J1_complete0812.png.pvr", "fedcba9876543210fedcba9876543210");
        String same = "md5 0123456789ABCDEF0123456789ABCDEF carmodel.png\nmd5 fedcba9876543210fedcba9876543210 J1_complete0812.png.pvr\nlook-done\n";
        assertTrue(LookScript.verified(same, saved));
        // in another order, and with the car's line ends
        assertTrue(LookScript.verified("md5 fedcba9876543210fedcba9876543210 J1_complete0812.png.pvr\r\nmd5 0123456789abcdef0123456789abcdef carmodel.png\r\nlook-done\r\n", saved));
        assertFalse("one sum differs", LookScript.verified(same.replace("fedcba98", "00000000"), saved));
        assertFalse("one file missing", LookScript.verified("md5 0123456789abcdef0123456789abcdef carmodel.png\nlook-done\n", saved));
        assertFalse("one file more", LookScript.verified(same.replace("look-done", "md5 aa carmodel_top.png\nlook-done"), saved));
        assertFalse("no look-done: not complete", LookScript.verified(same.replace("look-done\n", ""), saved));
        assertFalse("nothing saved", LookScript.verified(same, new java.util.HashMap<>()));
        assertFalse(LookScript.verified(same, null));
        assertFalse("nothing there", LookScript.verified("look-done\n", saved));
    }

    @Test public void restart_timesAndBinder() {
        String out = "stop-at 1234.56\nstart-at 1235.02\nservice running\nrunning-at 1235.31\nbinder found 1236.80\nlook-done\n";
        assertEquals("1234.56", LookScript.word(out, "stop-at"));
        assertEquals("1235.02", LookScript.word(out, "start-at"));
        assertEquals("1235.31", LookScript.word(out, "running-at"));
        assertEquals("found", LookScript.word(out, "binder"));
        assertEquals("1236.80", LookScript.binderAt(out));
        assertEquals("running", LookScript.service(out));
        assertEquals("", LookScript.word(out, "nothing"));
        assertEquals("not-found", LookScript.word("binder not-found 99.10\nlook-done", "binder"));
        assertEquals("down 0.8 s", LookModule.down("1234.56", "1235.31"));
        assertEquals("down ? s", LookModule.down("", "1235.31"));
    }

    static final String BASH = "C:\\Program Files\\Git\\bin\\bash.exe";

    /** Runs the script's verb in Git bash, with stand-ins for Android's getprop, stop, start and service in PATH. */
    static String run(java.io.File dir, String script, String... args) throws Exception {
        java.io.File f = new java.io.File(dir, "look.sh");
        java.nio.file.Files.write(f.toPath(), script.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        java.util.List<String> cmd = new java.util.ArrayList<>(java.util.Arrays.asList(BASH, "-c", "PATH=\"$1/bin:$PATH\"; shift; sh \"$@\"", "x", unix(dir), unix(f)));
        cmd.addAll(java.util.Arrays.asList(args));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        byte[] b = readAll(p.getInputStream());
        assertTrue("bash finished", p.waitFor(60, java.util.concurrent.TimeUnit.SECONDS));
        return new String(b, java.nio.charset.StandardCharsets.UTF_8);
    }

    static byte[] readAll(java.io.InputStream in) throws java.io.IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
        return o.toByteArray();
    }

    static String unix(java.io.File f) {
        String p = f.getAbsolutePath().replace('\\', '/');
        return p.length() > 1 && p.charAt(1) == ':' ? "/" + Character.toLowerCase(p.charAt(0)) + p.substring(2) : p;
    }

    static void write(java.io.File f, String text) throws java.io.IOException {
        //noinspection ResultOfMethodCallIgnored
        f.getParentFile().mkdirs();
        java.nio.file.Files.write(f.toPath(), text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test public void script_verifyAndRestart_inBash() throws Exception {
        org.junit.Assume.assumeTrue("Git bash not here", new java.io.File(BASH).isFile());
        java.io.File dir = java.nio.file.Files.createTempDirectory("carkit-look").toFile();
        try {
            java.io.File car = new java.io.File(dir, "avmlook");
            String text = LookScript.text(unix(new java.io.File(dir, "image"))).replace("D=" + LookScript.CAR_DIR + "\n", "D=" + unix(car) + "\n");
            // two of the look's files on the "head unit"
            write(new java.io.File(car, "carmodel.png"), "a picture");
            write(new java.io.File(car, "J1_complete0812.png.pvr"), "a texture");
            String v = run(dir, text, "verify");
            Map<String, String> sums = LookScript.sums(v);
            assertTrue(v, LookScript.done(v));
            assertEquals(v, 2, sums.size());
            assertEquals(LookFiles.hex(java.security.MessageDigest.getInstance("MD5").digest("a picture".getBytes(java.nio.charset.StandardCharsets.UTF_8))), sums.get("carmodel.png"));
            assertTrue(LookScript.verified(v, sums));
            assertTrue("verify leaves the files", new java.io.File(car, "carmodel.png").isFile());
            write(new java.io.File(car, "carmodel.png"), "another picture");
            assertFalse(LookScript.verified(run(dir, text, "verify"), sums));

            // the restart, under stand-ins: the service stops after a moment, starts, and its binder answers
            java.io.File bin = new java.io.File(dir, "bin");
            String st = unix(new java.io.File(dir, "state"));
            write(new java.io.File(dir, "state"), "running");
            write(new java.io.File(bin, "getprop"), "#!/bin/sh\ncat " + st + "\n");
            write(new java.io.File(bin, "stop"), "#!/bin/sh\necho stopping > " + st + "; (sleep 0.3; echo stopped > " + st + ") &\n");
            write(new java.io.File(bin, "start"), "#!/bin/sh\necho running > " + st + "\n");
            write(new java.io.File(bin, "service"), "#!/bin/sh\necho \"Service $2: found\"\n");
            String r = run(dir, text, "restart", "geely_aps", "AVMBinderService");
            assertTrue(r, LookScript.done(r));
            assertEquals(r, "running", LookScript.service(r));
            assertEquals(r, "found", LookScript.word(r, "binder"));
            double stop = Double.parseDouble(LookScript.word(r, "stop-at")), start = Double.parseDouble(LookScript.word(r, "start-at")),
                    up = Double.parseDouble(LookScript.word(r, "running-at"));
            assertTrue(r, stop <= start && start <= up);
            assertTrue("it waited for the stop: " + r, start - stop >= 0.2);
            assertTrue("and not a fixed second more: " + r, start - stop < 3.0);
            // a binder that never answers: "not-found" (after its 30 s; not waited for here: no binder name, no line)
            String r2 = run(dir, text, "restart", "geely_aps");
            assertEquals(r2, "", LookScript.word(r2, "binder"));
            assertEquals(r2, "running", LookScript.service(r2));
        } finally {
            deleteTree(dir);
        }
    }

    static void deleteTree(java.io.File f) {
        java.io.File[] k = f.listFiles();
        if (k != null) for (java.io.File c : k) deleteTree(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    @Test public void topView_closedCarFrames() {
        assertTrue(Sheet.closedCar("BASE_CE_CB.png"));
        assertFalse(Sheet.closedCar("BASE_OE_OB.png"));
        assertTrue(Sheet.closedCar("CFLD.png"));
        assertFalse(Sheet.closedCar("CFLD2.png"));
        assertFalse(Sheet.closedCar("OFLD.png"));
        assertTrue(Sheet.closedCar("TIRE_FRONTLEFT.png"));
        assertFalse(Sheet.closedCar("carmodel.png"));
    }
}
