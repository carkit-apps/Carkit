package dev.ex5.carkit.profiles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.regex.Pattern;

/** 0.10.0: reading Custom Profiles' settings as it writes them. */
public class CpStateTest {
    private static String b(String k, boolean v) { return "    <boolean name=\"" + k + "\" value=\"" + v + "\" />\n"; }
    private static String i(String k, int v) { return "    <int name=\"" + k + "\" value=\"" + v + "\" />\n"; }
    private static String s(String k, String v) { return "    <string name=\"" + k + "\">" + v + "</string>\n"; }

    private static final String TWO = "carkit 1 boot nonce\n" + i("profile_scope_version", 1) + b("driver_profiles_enabled", true) + b("profile_enabled_1", true)
            + s("profile_name_0", "Anna &amp; Ben") + s("profile_name_1", "Cleo") + i("profile_selected", 1)
            + b("p0_" + CpState.BELT_DRIVER, true) + i("p0_" + CpState.STRENGTH_DRIVER, 3) + i("p0_" + CpState.KEEP_ON, 30)
            + b("p1_" + CpState.WAKE_PASSENGER, true) + b("p1_" + CpState.NIGHT_AUTO, true) + b(CpState.AMBIENT_NIGHT, true) + "end\n";

    @Test public void the_driver_and_his_settings() {
        CpState c = CpState.parse(TWO);
        assertNotNull(c);
        assertTrue(c.profilesOn());
        assertEquals(1, c.active());
        assertEquals(Arrays.asList(0, 1), c.inUse());
        assertEquals("Anna & Ben", c.name(0));
        assertEquals("Cleo", c.name(1));
        assertEquals("User 3", c.name(2));
        assertEquals(3, c.value(0, CpState.STRENGTH_DRIVER, 1));
        assertEquals(30, c.keepOnMin(0));
        assertEquals(2, c.doing(CpState.MASSAGE_DRIVER, 0).size());
        assertEquals("Turn on massage on wake up (passenger)", c.doing(CpState.MASSAGE_PASSENGER, 1).get(0));
        assertTrue(c.doing(CpState.MASSAGE_DRIVER, 1).isEmpty());
        assertEquals(1, c.doing(CpState.NIGHT, 1).size());
        assertTrue("the plain key is an old one, not this driver's", c.doing(CpState.AMBIENT, 1).isEmpty());
        assertFalse(c.describe().contains("Cleo"));
    }

    @Test public void keep_on_alone_would_undo_a_stop() {
        CpState c = CpState.parse(i("profile_scope_version", 1) + i("p0_" + CpState.KEEP_ON, 15));
        assertEquals(1, c.doing(CpState.MASSAGE_DRIVER, 0).size());
        assertEquals(1, c.doing(CpState.MASSAGE_PASSENGER, 0).size());
        assertEquals("not one of its choices", 0, CpState.parse(i("profile_scope_version", 1) + i("p0_" + CpState.KEEP_ON, 7)).keepOnMin(0));
    }

    @Test public void driver_profiles_off_or_never_touched() {
        CpState c = CpState.parse(i("profile_scope_version", 1) + i("profile_selected", 2) + b("p0_" + CpState.AMBIENT_NIGHT, true));
        assertEquals(0, c.active());
        assertEquals(Collections.singletonList(0), c.inUse());
        assertEquals(1, c.doing(CpState.AMBIENT, 0).size());
        c = CpState.parse("");
        assertEquals(0, c.active());
        assertFalse(c.anything(0));
    }

    @Test public void a_selected_driver_that_was_switched_off() {
        assertEquals(0, CpState.parse(b("driver_profiles_enabled", true) + i("profile_selected", 2)).active());
        assertEquals(1, CpState.parse(b("driver_profiles_enabled", true) + b("profile_enabled_0", false) + b("profile_enabled_1", true) + i("profile_selected", 2)).active());
    }

    @Test public void an_older_version_without_profiles() {
        CpState c = CpState.parse(b(CpState.BELT_DRIVER, true));
        assertEquals(1, c.doing(CpState.MASSAGE_DRIVER, 0).size());
    }

    @Test public void only_the_named_lines_are_copied() {
        Pattern p = Pattern.compile(CpScript.pattern());
        for (String l : TWO.split("\n")) if (l.startsWith(" ")) assertTrue(l, p.matcher(l).find());
        for (String k : new String[] { "vin", "activation", "bluetooth_device_name_AA:BB:CC:DD:EE:FF", "profile_name_0_x", "store_token", "wifi_password" })
            assertFalse(k, p.matcher(s(k, "x")).find());
    }

    @Test public void the_phone_of_each_driver() {
        CpState c = CpState.parse(b("driver_profiles_enabled", true) + b("profile_enabled_1", true) + i("profile_scope_version", 4) + i("profile_selected", 1)
                + s("p0_profile_bluetooth_phone", "aa:bb:cc:dd:ee:01") + s("p1_profile_bluetooth_phone", ""));
        assertEquals("AA:BB:CC:DD:EE:01", c.phone(0));
        assertEquals("", c.phone(c.active()));
        assertEquals("not an address", "", CpState.parse(i("profile_scope_version", 4) + s("p0_profile_bluetooth_phone", "x; reboot")).phone(0));
        assertTrue(Pattern.compile(CpScript.pattern()).matcher(s("p2_profile_bluetooth_phone", "x")).find());
    }

    @Test public void two_the_same() {
        assertEquals(CpState.parse(TWO), CpState.parse(TWO));
        assertFalse(CpState.parse(TWO).equals(CpState.parse(TWO.replace("\"1\"", "\"0\""))));
    }

    @Test public void keys_per_driver() {
        assertEquals("coolOn", ScopedPrefs.key(Profiles.COMFORT_ALL, 0, "coolOn"));
        assertEquals("p2_coolOn", ScopedPrefs.key(Profiles.COMFORT_ALL, 2, "coolOn"));
        assertEquals("the seat's, not the driver's", "massageDriverRun", ScopedPrefs.key(Profiles.COMFORT_ALL, 2, "massageDriverRun"));
        assertEquals("place", ScopedPrefs.key(Profiles.AMBIENT, 1, "place"));
    }

    @Test public void only_his_own_trips_count() {
        TripCount t = new TripCount(0, -1);
        assertEquals(1, t.number(40));
        assertTrue(t.drives(40));
        assertFalse(t.drives(40));
        assertEquals(1, t.number(40));
        assertEquals("trips 41 to 43 were somebody else's", 2, t.number(44));
        assertTrue(t.drives(44));
        assertEquals(2, t.number(44));
        assertEquals("before 0.10.0 the car's own number", 77, new TripCount(76, -1).number(77));
    }
}
