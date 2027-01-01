package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;
import dev.ex5.carkit.vhal.VhalClient;

/** 0.8.7: no window of the car can be moved by this app: every property of the windows is refused before anything is sent. */
public class NoWindowWriteTest {

    /** Android's WINDOW_POS, WINDOW_MOVE and WINDOW_LOCK, a vendor one, and the rear window's heating (the same area type). */
    private static final int[] WINDOWS = { 0x13400BC0, 0x13400BC1, 0x13200BC4, 0x23407001, 0x13200514 };

    @Test public void everyWindowPropertyIsRefused_whateverTheValueOrArea() {
        final List<String> notes = new ArrayList<>();
        VhalClient c = new VhalClient("127.0.0.1", 1, "test", Runnable::run, new VhalClient.Listener() {
            @Override public void onConnected() { }
            @Override public void onDisconnected(String why) { }
            @Override public void onValues(List<Proto.PropValue> values) { }
            @Override public void onSetStatus(int statusCode) { }
            @Override public void onNote(String text) { notes.add(text); }
        });
        for (int prop : WINDOWS) {
            assertFalse(c.setInt(prop, 1));
            assertFalse(c.setInt(prop, 0, 16));
            assertFalse(c.setFloat(prop, 100f));
        }
        assertEquals(3 * WINDOWS.length, notes.size());
        for (String n : notes) assertTrue(n, n.startsWith("REFUSED: a write of the window property 0x"));
        notes.clear();
        assertFalse("not connected", c.setInt(Vhal.CLIMATE_POWER, 0, Vhal.CLIMATE_AREA));
        assertTrue("the climate is not refused, only unsent", notes.isEmpty());
    }

    /** 0.12.0: the one way through closes, and has no value to give it. */
    @Test public void onlyClosingExists() throws Exception {
        assertEquals(0, VhalClient.class.getMethod("closeWindows").getParameterCount());
        assertTrue(Vhal.isWindow(Vhal.WINDOW_POS));
        assertEquals("[16, 64, 256, 1024]", java.util.Arrays.toString(Vhal.SIDE_WINDOWS));
    }

    /** What Carkit does write is none of them. */
    @Test public void whatCarkitWritesIsNoWindow() {
        for (int prop : new int[] { Vhal.AC_CHARGE_SWITCH, Vhal.CHARGE_CURRENT_SET, Vhal.USB_SOCKET_MODE, Vhal.AMBIENT_LAMP, Vhal.CUSTOM_DAY_TIME,
                Vhal.CUSTOM_NIGHT_TIME, Vhal.TRIP_AUTO_RESET_OPTION, Vhal.PARKING_COMFORT, Vhal.HEADLAMP_SWITCH, Vhal.TRANSMIT_USAGE_MODE,
                Vhal.POWER_OFF, Vhal.CLIMATE_POWER }) {
            assertFalse(Vhal.name(prop), Vhal.isWindow(prop));
        }
    }
}
