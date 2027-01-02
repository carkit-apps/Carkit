package dev.ex5.carkit.aa;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

/** 0.11.4: which phone is an iPhone, and the command that calls one phone. */
public class PhonesTest {
    @Test public void iphones() {
        assertTrue(Phones.apple("Tim", Arrays.asList("0000111f-0000-1000-8000-00805f9b34fb", "00000000-DECA-FADE-DECA-DEAFDECACAFE")));
        assertTrue(Phones.apple(null, Collections.singletonList("02030302-1d19-415f-86f2-22a2106a0a77")));
        assertTrue("its services not known yet", Phones.apple("Tim's iPhone", Collections.emptyList()));
        assertFalse(Phones.apple("Pixel", Arrays.asList("0000111f-0000-1000-8000-00805f9b34fb", "4de17a00-52cb-11e6-bdf4-0800200c9a66")));
        assertFalse(Phones.apple(null, Collections.emptyList()));
    }

    @Test public void oneCommandForOnePhone() {
        String c = PhoneDialer.command("/x.apk", 10, "AA:BB:CC:DD:EE:01", true);
        assertTrue(c, c.startsWith("/system/xbin/su 1001000 sh -c 'CLASSPATH=/x.apk app_process ") && c.contains(" AA:BB:CC:DD:EE:01 swap' "));
        assertTrue(PhoneDialer.command("/x.apk", 0, "AA:BB:CC:DD:EE:01", false).contains(" AA:BB:CC:DD:EE:01 call' "));
        assertEquals("EE:01", Phones.end("AA:BB:CC:DD:EE:01"));
    }

    /** 0.13.1: two people share the car, no driver profiles: the phone that is connected is never swapped for the one of the last drive. */
    @Test public void withoutProfiles_theConnectedPhoneIsTheRightOne() {
        assertEquals("B", Phones.inUse("A", java.util.Collections.singletonList("B")));
        assertEquals("A", Phones.inUse("A", java.util.Arrays.asList("B", "A")));
        assertEquals("A", Phones.inUse("A", java.util.Collections.<String>emptyList()));
        assertEquals("B", Phones.inUse("", java.util.Collections.singletonList("B")));
    }
}
