package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.junit.Test;

import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;
import dev.ex5.carkit.vhal.VhalClient;

/**
 * Nothing in the app writes TRIP_FUNC_RESET (0x212072A8 = 555774632): on the EX5 any write of it resets the Tripmeter
 * Up to 0.6.9 the hex read 0x212075A8 (a typo, an id the car does
 * not have); both spellings are checked.
 *
 * Three layers: VhalClient.setInt refuses the id before anything is sent; VhalClient is the only place that builds a
 * set message; and no line of the app's code, scripts or resources puts the id next to a write.
 */
public class NoTripmeterResetTest {

    private static final String[] IDS = { "212072a8", "555774632", "212075a8" };

    @Test public void theIdIsTheOneTheCarHas() {
        assertEquals(0x212072A8, Vhal.TRIP_FUNC_RESET);
        assertEquals(555774632, Vhal.TRIP_FUNC_RESET);
    }

    /** The refusal comes first: it is noted even with no connection (a normal write then only returns false, unnoted). */
    @Test public void vhalClientRefusesIt_beforeSending() {
        final List<String> notes = new ArrayList<>();
        VhalClient c = new VhalClient("127.0.0.1", 1, "test", Runnable::run, new VhalClient.Listener() {
            @Override public void onConnected() { }
            @Override public void onDisconnected(String why) { }
            @Override public void onValues(List<Proto.PropValue> values) { }
            @Override public void onSetStatus(int statusCode) { }
            @Override public void onNote(String text) { notes.add(text); }
        });
        for (int v : new int[] { 0, 1, 2, -1 }) assertFalse(c.setInt(Vhal.TRIP_FUNC_RESET, v));
        assertEquals(4, notes.size());
        for (String n : notes) assertTrue(n, n.startsWith("REFUSED: a write of TRIP_FUNC_RESET"));
        notes.clear();
        assertFalse("not connected", c.setInt(Vhal.TRIP_AUTO_RESET_OPTION, 1));
        assertTrue("the option is not refused, only unsent", notes.isEmpty());
    }

    /** Proto's set messages are built in VhalClient only, so its guard covers every write of the app. */
    @Test public void onlyVhalClientBuildsSetMessages() throws IOException {
        List<String> found = new ArrayList<>();
        for (File f : files(new File("src/main/java"))) {
            String s = read(f);
            if (s.contains("Proto.setInt(") || s.contains("Proto.setFloat(") || s.contains("Proto.set(")) found.add(f.getName());
            // no other route to a vehicle property: Android's car API or car_service's shell
            for (String other : new String[] { "setIntProperty", "setBooleanProperty", "set-property", "CarPropertyManager" }) {
                assertFalse(f + " uses " + other, s.contains(other) && !onlyInComments(s, other));
            }
        }
        assertEquals(List.of("VhalClient.java"), found);
    }

    /** No line of code, script or resource puts the id (or its name) next to a write; only the guard itself may. */
    @Test public void noLineWritesTheId() throws IOException {
        List<String> bad = new ArrayList<>();
        for (File f : files(new File("src/main"))) {
            List<String> lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String l = lines.get(i);
                String low = l.toLowerCase(Locale.ROOT);
                boolean mentions = l.contains("TRIP_FUNC_RESET");
                for (String id : IDS) mentions |= low.contains(id);
                if (!mentions) continue;
                if (l.contains("if (prop == Vhal.TRIP_FUNC_RESET)")) continue;          // the guard
                boolean write = low.contains("setint(") || low.contains("setfloat(") || low.contains("writeoption(")
                        || low.contains("send(") || low.contains("vhal-set") || low.contains("set-property");
                if (write) bad.add(f.getName() + ":" + (i + 1) + ": " + l.trim());
                if (!f.getName().endsWith(".java") && !f.getName().endsWith(".xml")) {
                    bad.add(f.getName() + ":" + (i + 1) + " (a script names the id): " + l.trim());
                }
            }
        }
        assertTrue(String.join("\n", bad), bad.isEmpty());
    }

    private static boolean onlyInComments(String source, String word) {
        for (String l : source.split("\n")) {
            String t = l.trim();
            if (!l.contains(word)) continue;
            if (t.startsWith("*") || t.startsWith("/*") || t.startsWith("//")) continue;
            int c = l.indexOf("//");
            if (c >= 0 && c < l.indexOf(word)) continue;
            return false;
        }
        return true;
    }

    private static List<File> files(File dir) {
        List<File> out = new ArrayList<>();
        assertTrue(dir.getAbsolutePath(), dir.isDirectory());
        File[] list = dir.listFiles();
        if (list == null) return out;
        for (File f : list) {
            if (f.isDirectory()) out.addAll(files(f));
            else if (text(f.getName())) out.add(f);
        }
        return out;
    }

    private static boolean text(String name) {
        for (String e : new String[] { ".java", ".xml", ".sh", ".py", ".txt", ".json", ".conf", ".rc" }) if (name.endsWith(e)) return true;
        return false;
    }

    private static String read(File f) throws IOException { return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); }
}
