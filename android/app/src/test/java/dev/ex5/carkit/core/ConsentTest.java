package dev.ex5.carkit.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 0.10.1: which installs were in use before there was a question to accept. */
public class ConsentTest {
    @Test public void a_new_install_was_not_in_use() {
        assertFalse(Consent.usedBefore(null));
        assertFalse(Consent.usedBefore(new String[0]));
        assertFalse("its own file does not count", Consent.usedBefore(new String[] { "consent.xml" }));
        assertFalse(Consent.usedBefore(new String[] { "consent.xml.bak" }));
    }

    @Test public void an_updated_one_was() {
        assertTrue(Consent.usedBefore(new String[] { "charge.xml", "ui.xml" }));
        assertTrue(Consent.usedBefore(new String[] { "consent.xml", "charge.xml" }));
    }
}
