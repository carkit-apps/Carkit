package dev.ex5.carkit.v06;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import dev.ex5.carkit.core.ProxyCleanup;

/** 0.6.3: the one-time cleanup of the proxy Carkit's old phone-internet function may have left set. */
public class ProxyCleanupTest {
    @Test public void clearedOnlyWhenItIsExactlyTheOneCarkitSet() {
        assertTrue(ProxyCleanup.shouldClear("192.168.43.7:29080", "192.168.43.7:29080"));
        assertFalse("Carkit had cleared it", ProxyCleanup.shouldClear("192.168.43.7:29080", ""));
        assertFalse("someone else's", ProxyCleanup.shouldClear("proxy.example:8080", "192.168.43.7:29080"));
        assertFalse("already none", ProxyCleanup.shouldClear(":0", "192.168.43.7:29080"));
        assertFalse(ProxyCleanup.shouldClear(null, "192.168.43.7:29080"));
        assertFalse(ProxyCleanup.shouldClear(":0", ":0"));
        assertFalse(ProxyCleanup.shouldClear(null, null));
    }
}
