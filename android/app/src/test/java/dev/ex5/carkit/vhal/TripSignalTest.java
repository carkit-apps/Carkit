package dev.ex5.carkit.vhal;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import org.junit.Test;

/** 0.11.5: the one message to the trip computer, and the check of the car's own list before it. */
public class TripSignalTest {

    private static String list(String name, int id, boolean readOnly, String three) {
        return "[{\"id\":{\"name\":\"SpdUnit\",\"value\":557842437}},{\"id\":{\"name\":\"" + name + "\",\"value\":" + id + "},\"readOnly\":" + readOnly
                + ",\"enumDefine\":{\"name\":\"TripRstReq\",\"items\":[{\"name\":\"Normal\",\"value\":0},{\"name\":\"ResetTrip1_All\",\"value\":1},"
                + "{\"name\":\"ResetTrip1_Trip\",\"value\":2}" + (three == null ? "" : ",{\"name\":\"" + three + "\",\"value\":3}") + "]}}]";
    }

    @Test public void the_message_is_trip_reset_request_3() {
        ByteArrayOutputStream id = new ByteArrayOutputStream();
        id.write(0x08);
        long n = TripSignal.LISTED_ID | TripSignal.WRITEABLE;
        assertEquals(0x23400007L, n);
        for (; n > 127; n >>>= 7) id.write((int) (n & 127) | 128);
        id.write((int) n);
        id.write(0x12);
        id.write(TripSignal.NAME.length());
        id.writeBytes(TripSignal.NAME.getBytes(StandardCharsets.US_ASCII));
        ByteArrayOutputStream m = new ByteArrayOutputStream();
        m.write(0x0a);
        m.write(id.size());
        m.writeBytes(id.toByteArray());
        m.write(0x1a);
        m.write(1);
        m.write(TripSignal.VALUE << 1);        // zigzag; 1 would be the Tripmeter
        assertArrayEquals(m.toByteArray(), TripSignal.RESET_CURRENT_TRIP);
        assertEquals(3, TripSignal.VALUE);
    }

    @Test public void only_a_car_whose_list_says_exactly_this() {
        assertNull(TripSignal.check(list("TripRstReq", 557842439, false, "ResetTrip2")));
        assertTrue(TripSignal.check(list("TripRstReq", 557842439, false, "ResetTrip1_All")).contains("not ResetTrip2"));
        assertTrue(TripSignal.check(list("TripRstReq", 557842439, false, null)).contains("no value 3"));
        assertTrue(TripSignal.check(list("TripRstReq", 557842440, false, "ResetTrip2")).contains("another number"));
        assertTrue(TripSignal.check(list("TripRstReq", 557842439, true, "ResetTrip2")).contains("cannot be written"));
        assertTrue(TripSignal.check(list("Other", 557842439, false, "ResetTrip2")).contains("no TripRstReq"));
        assertTrue(TripSignal.check("[]").contains("no TripRstReq"));
        assertTrue(TripSignal.check("garbage").contains("cannot be read"));
        assertTrue("no list, nothing sent", TripSignal.resetCurrentTrip("127.0.0.1").contains("cannot be read"));
    }

    /** Nothing else in the app talks to the signal service. */
    @Test public void only_this_class_knows_the_signal_service() throws Exception {
        try (java.util.stream.Stream<java.nio.file.Path> all = Files.walk(new File("src/main/java").toPath())) {
            List<String> found = all.filter(p -> p.toString().endsWith(".java")).filter(p -> {
                try { return new String(Files.readAllBytes(p), StandardCharsets.UTF_8).contains("\"transfer_proto"); } catch (java.io.IOException e) { return true; }
            }).map(p -> p.getFileName().toString()).collect(java.util.stream.Collectors.toList());
            assertEquals(List.of("TripSignal.java"), found);
        }
    }
}
