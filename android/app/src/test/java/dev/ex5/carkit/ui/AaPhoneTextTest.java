package dev.ex5.carkit.ui;

import static org.junit.Assert.assertEquals;

import dev.ex5.carkit.R;

import org.junit.Test;

/** 0.11.7: what the Android Auto page says about the phone, above all with the car's Bluetooth off. */
public class AaPhoneTextTest {
    private static int text(boolean byProfile, boolean known, boolean bluetoothOn, boolean paired) { return AaSection.phoneText(false, byProfile, known, bluetoothOn, paired); }

    @Test public void bluetoothOffSaysNothingAboutThePairing() {
        assertEquals(R.string.aa_phone_bluetooth_off, text(true, true, false, false));
        assertEquals("nor that there is none yet", R.string.aa_phone_bluetooth_off, text(false, false, false, false));
        assertEquals(R.string.aa_phone_bluetooth_off, text(false, true, false, false));
    }

    @Test public void whatCustomProfilesSaysHoldsWithBluetoothOffToo() {
        assertEquals(R.string.aa_phone_unset, text(true, false, false, false));
        assertEquals(R.string.cp_problem, AaSection.phoneText(true, true, false, false, false));
    }

    @Test public void bluetoothOn() {
        assertEquals(R.string.aa_phone_unpaired, text(true, true, true, false));
        assertEquals(R.string.aa_phone_profile, text(true, true, true, true));
        assertEquals(R.string.aa_phone_unset, text(true, false, true, false));
        assertEquals(R.string.aa_phone_last, text(false, true, true, true));
        assertEquals(R.string.aa_phone_none, text(false, false, true, false));
    }
}
