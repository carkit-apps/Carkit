package dev.ex5.carkit.vhal;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The three messages of the vehicle service, written and read by hand (protobuf wire format).
 *
 *   VehiclePropValue        1 prop (int32), 2 value_type, 3 timestamp (int64), 4 area_id, 5 int32_values (sint32,
 *                           repeated), 6 int64_values (int64, repeated), 7 float_values (float, repeated),
 *                           8 string_value, 9 bytes_value, 10 status
 *   WrappedVehiclePropValue 1 value (VehiclePropValue), 2 update_status (bool)
 *   WrappedVehiclePropValues 1 values (WrappedVehiclePropValue, repeated)
 *   VehicleHalCallStatus    1 status_code (int32)
 *
 * What is written is byte for byte what the protobuf library writes for the same proto3 definition, which is what
 * DLB Charging sends to the car (checked against Python's protobuf in tests\fake_vhal.py and in ProtoTest).
 * What is read accepts repeated numbers both packed and one by one, as any protobuf reader must.
 */
public final class Proto {
    private Proto() {}

    public static final class ProtoException extends Exception {
        public ProtoException(String message) { super(message); }
    }

    public static final class PropValue {
        public int prop;
        public int valueType;
        public long timestamp;
        public int areaId;
        public int status;
        public final List<Integer> ints = new ArrayList<>(1);
        public final List<Long> longs = new ArrayList<>(1);
        public final List<Float> floats = new ArrayList<>(1);
        public String string = "";

        public boolean hasInt() { return !ints.isEmpty(); }

        /**
         * The value of a float property. As DLB Charging does: the first float, and when the car sent none, the
         * first 64-bit value with its low 32 bits read as a float.
         */
        public float asFloat() {
            if (!floats.isEmpty()) return floats.get(0);
            if (!longs.isEmpty()) return Float.intBitsToFloat((int) (long) longs.get(0));
            return Float.NaN;
        }

        @Override public String toString() {
            return Vhal.name(prop) + (areaId != 0 ? "@" + areaId : "") + " ints=" + ints + " floats=" + floats
                    + (longs.isEmpty() ? "" : " longs=" + longs) + (status != 0 ? " status=" + status : "");
        }
    }

    // ---------------------------------------------------------------- writing

    /** A WrappedVehiclePropValue that sets an integer property (area 0), as DLB Charging builds it. */
    public static byte[] setInt(int prop, int value) { return setInt(prop, value, 0); }

    /** 0.8.7: the same with an area (4: area_id; left out when 0, as the protobuf library does). */
    public static byte[] setInt(int prop, int value, int area) {
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        writeVarint(packed, zigzag32(value));
        ByteArrayOutputStream v = new ByteArrayOutputStream();
        if (prop != 0) { v.write(0x08); writeVarint(v, prop); }            // 1: prop (a negative int32 takes ten bytes)
        if (area != 0) { v.write(0x20); writeVarint(v, area); }             // 4: area_id
        v.write(0x2A); writeVarint(v, packed.size()); writeAll(v, packed);  // 5: int32_values, packed
        return wrap(v);
    }

    /** A WrappedVehiclePropValue that sets a float property (area 0). */
    public static byte[] setFloat(int prop, float value) { return setFloat(prop, value, 0); }

    /** 0.12.0: the same with an area. */
    public static byte[] setFloat(int prop, float value, int area) {
        ByteArrayOutputStream v = new ByteArrayOutputStream();
        if (prop != 0) { v.write(0x08); writeVarint(v, prop); }
        if (area != 0) { v.write(0x20); writeVarint(v, area); }
        v.write(0x3A); v.write(4);                                          // 7: float_values, packed
        int bits = Float.floatToRawIntBits(value);
        v.write(bits); v.write(bits >>> 8); v.write(bits >>> 16); v.write(bits >>> 24);
        return wrap(v);
    }

    private static byte[] wrap(ByteArrayOutputStream value) {
        ByteArrayOutputStream w = new ByteArrayOutputStream();
        w.write(0x0A); writeVarint(w, value.size()); writeAll(w, value);    // 1: value; update_status false is not written
        return w.toByteArray();
    }

    private static void writeAll(ByteArrayOutputStream to, ByteArrayOutputStream from) {
        byte[] b = from.toByteArray();
        to.write(b, 0, b.length);
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        while ((value & ~0x7FL) != 0) {
            out.write((int) ((value & 0x7F) | 0x80));
            value >>>= 7;
        }
        out.write((int) value);
    }

    private static long zigzag32(int n) { return ((n << 1) ^ (n >> 31)) & 0xFFFFFFFFL; }

    // ---------------------------------------------------------------- reading

    /** The values in a WrappedVehiclePropValues message (what the property stream delivers). */
    public static List<PropValue> parseBatch(byte[] data) throws ProtoException {
        List<PropValue> out = new ArrayList<>();
        Reader r = new Reader(data, 0, data.length);
        while (r.more()) {
            long tag = r.varint();
            if (tag == 0x0A) {
                PropValue v = parseWrapped(r.sub());
                if (v != null) out.add(v);
            } else {
                r.skip((int) (tag & 7));
            }
        }
        return out;
    }

    /** One WrappedVehiclePropValue (also what this app sends: used by the tests to read it back). */
    public static PropValue parseWrapped(byte[] data) throws ProtoException {
        return parseWrapped(new Reader(data, 0, data.length));
    }

    private static PropValue parseWrapped(Reader r) throws ProtoException {
        PropValue v = null;
        while (r.more()) {
            long tag = r.varint();
            if (tag == 0x0A) v = parseValue(r.sub());
            else r.skip((int) (tag & 7));
        }
        return v;
    }

    private static PropValue parseValue(Reader r) throws ProtoException {
        PropValue v = new PropValue();
        while (r.more()) {
            long tag = r.varint();
            int field = (int) (tag >>> 3), wire = (int) (tag & 7);
            switch (field) {
                case 1: if (wire == 0) v.prop = (int) r.varint(); else r.skip(wire); break;
                case 2: if (wire == 0) v.valueType = (int) r.varint(); else r.skip(wire); break;
                case 3: if (wire == 0) v.timestamp = r.varint(); else r.skip(wire); break;
                case 4: if (wire == 0) v.areaId = (int) r.varint(); else r.skip(wire); break;
                case 5:
                    if (wire == 0) v.ints.add(unzigzag32(r.varint()));
                    else if (wire == 2) { Reader p = r.sub(); while (p.more()) v.ints.add(unzigzag32(p.varint())); }
                    else r.skip(wire);
                    break;
                case 6:
                    if (wire == 0) v.longs.add(r.varint());
                    else if (wire == 2) { Reader p = r.sub(); while (p.more()) v.longs.add(p.varint()); }
                    else if (wire == 5) v.longs.add(r.fixed32() & 0xFFFFFFFFL);
                    else if (wire == 1) v.longs.add(r.fixed64());
                    else r.skip(wire);
                    break;
                case 7:
                    if (wire == 5) v.floats.add(Float.intBitsToFloat(r.fixed32()));
                    else if (wire == 2) { Reader p = r.sub(); while (p.remaining() >= 4) v.floats.add(Float.intBitsToFloat(p.fixed32())); }
                    else r.skip(wire);
                    break;
                case 8:
                    if (wire == 2) { Reader p = r.sub(); v.string = new String(p.data, p.pos, p.end - p.pos, StandardCharsets.UTF_8); }
                    else r.skip(wire);
                    break;
                case 10: if (wire == 0) v.status = (int) r.varint(); else r.skip(wire); break;
                default: r.skip(wire);
            }
        }
        return v;
    }

    /** VehicleHalCallStatus.status_code (0 when the message is empty). */
    public static int parseStatus(byte[] data) throws ProtoException {
        Reader r = new Reader(data, 0, data.length);
        int code = 0;
        while (r.more()) {
            long tag = r.varint();
            if (tag == 0x08) code = (int) r.varint();
            else r.skip((int) (tag & 7));
        }
        return code;
    }

    private static int unzigzag32(long n) {
        int i = (int) n;
        return (i >>> 1) ^ -(i & 1);
    }

    private static final class Reader {
        final byte[] data; int pos; final int end;

        Reader(byte[] data, int pos, int end) { this.data = data; this.pos = pos; this.end = end; }

        boolean more() { return pos < end; }
        int remaining() { return end - pos; }

        long varint() throws ProtoException {
            long result = 0;
            for (int shift = 0; shift < 64; shift += 7) {
                if (pos >= end) throw new ProtoException("the message ends inside a number");
                byte b = data[pos++];
                result |= (long) (b & 0x7F) << shift;
                if ((b & 0x80) == 0) return result;
            }
            throw new ProtoException("a number is longer than ten bytes");
        }

        int fixed32() throws ProtoException {
            if (end - pos < 4) throw new ProtoException("the message ends inside a 32-bit value");
            int v = (data[pos] & 0xFF) | (data[pos + 1] & 0xFF) << 8 | (data[pos + 2] & 0xFF) << 16 | (data[pos + 3] & 0xFF) << 24;
            pos += 4;
            return v;
        }

        long fixed64() throws ProtoException {
            long lo = fixed32() & 0xFFFFFFFFL;
            long hi = fixed32() & 0xFFFFFFFFL;
            return lo | hi << 32;
        }

        Reader sub() throws ProtoException {
            long len = varint();
            if (len < 0 || len > end - pos) throw new ProtoException("a field is longer than its message");
            Reader r = new Reader(data, pos, pos + (int) len);
            pos += (int) len;
            return r;
        }

        void skip(int wire) throws ProtoException {
            switch (wire) {
                case 0: varint(); break;
                case 1: if (end - pos < 8) throw new ProtoException("the message ends inside a 64-bit value"); pos += 8; break;
                case 2: sub(); break;
                case 5: if (end - pos < 4) throw new ProtoException("the message ends inside a 32-bit value"); pos += 4; break;
                default: throw new ProtoException("unknown wire type " + wire);
            }
        }
    }
}
