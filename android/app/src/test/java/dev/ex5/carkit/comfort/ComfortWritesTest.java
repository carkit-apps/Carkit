package dev.ex5.carkit.comfort;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.junit.Test;

import dev.ex5.carkit.vhal.Vhal;

/** 0.9.0: the Comfort page writes five things and nothing else, least of all something that moves or that keeps you safe. */
public class ComfortWritesTest {
    private static final int[] AREAS = { 0, 1, 2, 4, 5, 16, 64, 117, 0x20000 };

    /** Windows, sunroof and blind, doors, boot, mirrors, seat position, drive mode, brakes, safety systems, lights, locks, trips. */
    private static final int[] NEVER = {
            0x13400BC0, 0x13400BC1, 0x13200BC4, 0x13200514,                         // windows, sunroof, blind; the rear window's heating
            0x16400B00, 0x16400B01, 0x16200B02, 0x11200B45,                         // doors, boot, door locks, mirrors
            0x15400B82, 0x15400B84, 0x15400B85, 0x15400B86, 0x15400B8A, 0x25407645, 0x25207657, 0x2540763A,    // the seats' position and memory, profiles
            0x214070F9, 0x21407502, 0x21407008, 0x212073A2, 0x2120717C,             // drive mode, brake feel, regeneration, stopping, hill descent
            0x2120717D, 0x21207183, 0x21407182, 0x2120718B, 0x21407191, 0x21207197, 0x21207177, 0x2120707F, 0x2140719C,   // the safety systems
            0x21207255, 0x21207040, 0x21407016, 0x2120764F,                         // walk-away lock, locking in D, headlamps, the key search
            0x212072A8, 0x214072A9, 0x2140766B, 0x2140764E, 0x21207170,             // Tripmeter, its option, charging, usage mode, power-off
            0x21207626, 0x212072B9,                                                 // Parking Comfort, nap mode: read, never written here
            0x15200505, 0x15200506, 0x15200508, 0x15200512, 0x1520050A, 0x15600503, 0x15400500, 0x15400501, 0x15400513, 0x1540050B,    // the climate
            0x15200510 };                                                           // its power too, since 0.9.1 ([LEAVE] in ComfortModule)

    private static final Set<Integer> WRITTEN = new TreeSet<>(java.util.Arrays.asList(
            0x21207677, 0x25407673, 0x252070CD, 0x254070CA, 0x254070CE));

    @Test public void the_list_is_these_five_and_no_more() {
        List<String> allowed = new ArrayList<>();
        Set<Integer> props = new LinkedHashSet<>(WRITTEN);
        for (int p : NEVER) props.add(p);
        props.addAll(constants(Vhal.class));
        props.addAll(constants(Ids.class));
        for (int p : props) for (int a : AREAS) for (int v = -1; v <= 100; v++) if (ComfortWrites.allowed(p, a, v)) allowed.add(Ids.name(p) + "@" + a + "=" + v);
        assertEquals("[rapidCooling@0=0, rapidCooling@0=1, "
                + "recircMode@1=0, recircMode@1=1, recircMode@1=3, "
                + "massageOn@1=0, massageOn@1=1, massageOn@4=0, massageOn@4=1, "
                + "massageStrength@1=1, massageStrength@1=2, massageStrength@1=3, massageStrength@4=1, massageStrength@4=2, massageStrength@4=3, "
                + "massageProgramme@1=1, massageProgramme@1=2, massageProgramme@1=3, massageProgramme@1=4, massageProgramme@1=5, massageProgramme@1=6, "
                + "massageProgramme@4=1, massageProgramme@4=2, massageProgramme@4=3, massageProgramme@4=4, massageProgramme@4=5, massageProgramme@4=6]",
                sorted(allowed));
    }

    /** In the order of the list above, whatever order the sets gave. */
    private static String sorted(List<String> found) {
        String[] order = { "rapidCooling", "recircMode", "climatePower", "massageOn", "massageStrength", "massageProgramme" };
        List<String> out = new ArrayList<>();
        for (String o : order) for (String f : found) if (f.startsWith(o + "@")) out.add(f);
        for (String f : found) if (!out.contains(f)) out.add("UNEXPECTED " + f);
        return out.toString();
    }

    @Test public void everything_else_is_refused_even_when_it_can_be_read() {
        for (int p : NEVER) for (int a : AREAS) for (int v = 0; v <= 100; v++) {
            assertEquals(Ids.text(p, a), "not in Comfort's list of writes", ComfortWrites.refusal(p, a, v, 0));
        }
        // every id of the app and every id Comfort reads, but the five
        Set<Integer> all = constants(Vhal.class);
        all.addAll(ComfortCar.readIds());
        for (int p : all) if (!WRITTEN.contains(p)) for (int a : AREAS) assertNotNull(Ids.text(p, a), ComfortWrites.refusal(p, a, 1, 0));
        // and a sweep over the car's id space around the five: one digit off is refused
        for (int p : WRITTEN) for (int bit = 0; bit < 32; bit++) {
            int q = p ^ (1 << bit);
            if (!WRITTEN.contains(q)) for (int a : AREAS) assertFalse(Ids.text(q, a), ComfortWrites.allowed(q, a, 1) || ComfortWrites.allowed(q, a, 0));
        }
    }

    @Test public void nothing_is_written_when_the_value_now_cannot_be_read() {
        assertEquals("its value now can't be read", ComfortWrites.refusal(Ids.RAPID_COOLING, 0, 1, ComfortCar.UNKNOWN));
        assertNull(ComfortWrites.refusal(Ids.RAPID_COOLING, 0, 1, 0));
    }

    /** The ids against the decimals of the study (two ways of writing them, so a slip in one shows). */
    @Test public void the_ids_are_the_ones_the_car_has() {
        assertEquals(555775607, Ids.RAPID_COOLING);
        assertEquals(559968973, Ids.CABIN_TEMP);
        assertEquals(559968972, Ids.OUTSIDE_TEMP);
        assertEquals(354419984, Ids.CLIMATE_POWER);
        assertEquals(354419973, Ids.AC);
        assertEquals(354419974, Ids.MAX_AC);
        assertEquals(354419978, Ids.CLIMATE_AUTO);
        assertEquals(358614275, Ids.SET_TEMP);
        assertEquals(356517120, Ids.FAN);
        assertEquals(624981619, Ids.RECIRC_MODE);
        assertEquals(354419976, Ids.RECIRC_ON);
        assertEquals(356517139, Ids.SEAT_VENT);
        assertEquals(356517131, Ids.SEAT_HEAT);
        assertEquals(322964416, Ids.WINDOW_POS);
        assertEquals(557872412, Ids.USAGE_MODE);
        assertEquals(624981230, Ids.BELT);
        assertEquals(624981248, Ids.SEAT_OCCUPIED);
        assertEquals(622883021, Ids.MASSAGE_ON);
        assertEquals(624980170, Ids.MASSAGE_STRENGTH);
        assertEquals(624980174, Ids.MASSAGE_PROGRAMME);
        assertEquals(Vhal.PARKING_COMFORT, Ids.PARKING_COMFORT);
    }

    /** The module has one way out to the car, and it asks the list first. */
    @Test public void the_module_writes_in_one_place_only() throws IOException {
        File dir = new File("src/main/java/dev/ex5/carkit/comfort");
        int sends = 0;
        for (File f : dir.listFiles()) {
            String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            for (int i = s.indexOf("vhal.set"); i >= 0; i = s.indexOf("vhal.set", i + 1)) sends++;
            if (f.getName().equals("ComfortModule.java")) {
                int ask = s.indexOf("ComfortWrites.refusal("), send = s.indexOf("vhal.setInt(");
                assertTrue("the list is asked before it is sent", ask > 0 && ask < send);
            }
        }
        assertEquals(1, sends);
    }

    private static Set<Integer> constants(Class<?> c) {
        Set<Integer> out = new TreeSet<>();
        for (Field f : c.getFields()) {
            if (f.getType() != int.class) continue;
            try { int v = f.getInt(null); if ((v >>> 24) >= 0x11) out.add(v); } catch (IllegalAccessException e) { throw new AssertionError(e); }
        }
        return out;
    }
}
