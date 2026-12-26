package dev.ex5.carkit.v05;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import dev.ex5.carkit.adb.SecretsProvider;

/** The secret goes to root and the ADB shell only, in any Android user (the car's is user 10). */
public class SecretsTest {
    @Test public void onlyRootAndTheShell() {
        assertTrue(SecretsProvider.allowed(0));
        assertTrue(SecretsProvider.allowed(2000));
        assertTrue(SecretsProvider.allowed(1_002_000));     // the shell in user 10
        assertFalse(SecretsProvider.allowed(1000));         // system
        assertFalse(SecretsProvider.allowed(10_123));       // an app
        assertFalse(SecretsProvider.allowed(1_010_123));    // an app in user 10
        assertFalse(SecretsProvider.allowed(1_001_000));
    }
}
