package dev.ex5.carkit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

import dev.ex5.carkit.vhal.Proto;
import dev.ex5.carkit.vhal.Vhal;

/**
 * The hand-written messages against Google's protobuf library: the expected bytes below were printed by
 * `py -3 -I -X utf8 tests\fake_vhal.py --golden`, which builds the same messages with that library from the
 * definition in DLB Charging's vhal.proto.
 */
public class ProtoTest {

    @Test public void setIntIsWhatProtobufWrites() {
        assertEquals("0a0908ebec818a022a0100", hex(Proto.setInt(Vhal.AC_CHARGE_SWITCH, 0)));
        assertEquals("0a0908ebec818a022a0102", hex(Proto.setInt(Vhal.AC_CHARGE_SWITCH, 1)));
        assertEquals("0a0908ebec818a022a0109", hex(Proto.setInt(Vhal.AC_CHARGE_SWITCH, -5)));
        assertEquals("0a0f08feffffffffffffffff012a02d804", hex(Proto.setInt(-2, 300)));
    }

    /** 0.8.7: field 4, area_id, between the property and the value; left out for area 0. */
    @Test public void setIntWithAnAreaIsWhatProtobufWrites() throws Exception {
        assertEquals(354419984, Vhal.CLIMATE_POWER);
        assertEquals("0a0b08908a80a90120052a0100", hex(Proto.setInt(Vhal.CLIMATE_POWER, 0, Vhal.CLIMATE_AREA)));
        assertEquals("0a0b08908a80a90120052a0102", hex(Proto.setInt(Vhal.CLIMATE_POWER, 1, Vhal.CLIMATE_AREA)));
        assertEquals("0a0b08908a80a90120752a0102", hex(Proto.setInt(Vhal.CLIMATE_POWER, 1, 117)));
        assertEquals("0a0f08908a80a9012080808080022a0102", hex(Proto.setInt(Vhal.CLIMATE_POWER, 1, 0x20000000)));
        assertEquals("area 0 is not written", hex(Proto.setInt(Vhal.AC_CHARGE_SWITCH, 1)), hex(Proto.setInt(Vhal.AC_CHARGE_SWITCH, 1, 0)));
        Proto.PropValue v = Proto.parseWrapped(Proto.setInt(Vhal.CLIMATE_POWER, 0, Vhal.CLIMATE_AREA));
        assertEquals(Vhal.CLIMATE_POWER, v.prop);
        assertEquals(5, v.areaId);
        assertEquals(0, (int) v.ints.get(0));
    }

    /** The ids that carry their decimal in a comment, checked against it (0.8.7: the usage mode's hex was the touch sound's). */
    @Test public void theIdsAreTheOnesTheCarHas() {
        assertEquals(557872412, Vhal.USAGE_MODE);
        assertEquals(559968972, Vhal.OUTSIDE_TEMP);
        assertEquals(559968973, Vhal.CABIN_TEMP);
        assertEquals(624981248, Vhal.SEAT_OCCUPIED);
        assertEquals(555774649, Vhal.NAP_MODE);
    }

    @Test public void setFloatIsWhatProtobufWrites() {
        assertEquals("0a0c08f2e4818b023a0400008041", hex(Proto.setFloat(Vhal.CHARGE_CURRENT_SET, 16.0f)));
    }

    @Test public void theStopIsTheAcSwitchSetToZero() throws Exception {
        assertEquals(557872747, Vhal.AC_CHARGE_SWITCH);
        Proto.PropValue v = Proto.parseWrapped(Proto.setInt(Vhal.AC_CHARGE_SWITCH, Vhal.AC_STOP));
        assertEquals(557872747, v.prop);
        assertEquals(1, v.ints.size());
        assertEquals(0, (int) v.ints.get(0));
        assertEquals(0, v.areaId);
        assertTrue(v.floats.isEmpty());
    }

    @Test public void readsABatchFromProtobuf() throws Exception {
        List<Proto.PropValue> values = Proto.parseBatch(bytes(
                "0a0e0a0c088ee6818b023a040000c3420a0b0a090889e5818a022a01240a1c0a1808fee6818a0218cb89ec8ff72320042a02050e42017850021001"));
        assertEquals(3, values.size());
        assertEquals(Vhal.SOC_PCT, values.get(0).prop);
        assertEquals(97.5f, values.get(0).asFloat(), 0f);
        assertEquals(Vhal.PLUG_STATE, values.get(1).prop);
        assertEquals(18, (int) values.get(1).ints.get(0));
        Proto.PropValue c = values.get(2);
        assertEquals(Vhal.CHARGE_STATE, c.prop);
        assertEquals(-3, (int) c.ints.get(0));
        assertEquals(7, (int) c.ints.get(1));
        assertEquals(4, c.areaId);
        assertEquals(2, c.status);
        assertEquals(1234567890123L, c.timestamp);
        assertEquals("x", c.string);
    }

    /** A service built from the older (proto2) definition sends repeated numbers one by one, not packed. */
    @Test public void readsNumbersThatAreNotPacked() throws Exception {
        // WrappedVehiclePropValues{ values{ value{ prop=SOC, float_values: 97.5 (tag 0x3d, one by one) } },
        //                           values{ value{ prop=PLUG, int32_values: 18 (tag 0x28), int32_values: -1 } } }
        List<Proto.PropValue> values = Proto.parseBatch(bytes(
                "0a0d0a0b088ee6818b023d0000c342" + "0a0c0a0a0889e5818a0228242801"));
        assertEquals(2, values.size());
        assertEquals(97.5f, values.get(0).asFloat(), 0f);
        assertEquals(18, (int) values.get(1).ints.get(0));
        assertEquals(-1, (int) values.get(1).ints.get(1));
    }

    /** As DLB Charging does: a float property that arrives in the 64-bit field is read from its low 32 bits. */
    @Test public void floatFallsBackToTheInt64Field() throws Exception {
        int bits = Float.floatToRawIntBits(42.5f);
        StringBuilder inner = new StringBuilder("088ee6818b02" + "30");
        long v = bits & 0xFFFFFFFFL;
        while ((v & ~0x7FL) != 0) { inner.append(String.format("%02x", (v & 0x7F) | 0x80)); v >>>= 7; }
        inner.append(String.format("%02x", v));
        String value = String.format("%02x", inner.length() / 2) + inner;
        String wrapped = "0a" + value;
        String batch = "0a" + String.format("%02x", wrapped.length() / 2) + wrapped;
        List<Proto.PropValue> values = Proto.parseBatch(bytes(batch));
        assertEquals(42.5f, values.get(0).asFloat(), 0f);
    }

    @Test(expected = Proto.ProtoException.class) public void aCutMessageIsRefused() throws Exception {
        Proto.parseBatch(bytes("0a0e0a0c088ee6818b023a04"));
    }

    @Test public void statusCode() throws Exception {
        assertEquals(0, Proto.parseStatus(new byte[0]));
        assertEquals(3, Proto.parseStatus(bytes("0803")));
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x & 0xFF));
        return s.toString();
    }

    static byte[] bytes(String hex) {
        byte[] b = new byte[hex.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        return b;
    }
}
