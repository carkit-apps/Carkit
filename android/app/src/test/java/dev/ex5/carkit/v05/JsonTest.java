package dev.ex5.carkit.v05;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Map;

import dev.ex5.carkit.core.Json;

public class JsonTest {
    @Test public void flatObject() {
        Map<String, Object> m = Json.parse("{\"op\":\"open\",\"minutes\":30,\"ok\":true,\"s\":\"a\\\"b\\\\c\\u0041\",\"n\":null}");
        assertEquals("open", Json.str(m, "op"));
        assertEquals(30, Json.num(m, "minutes", 0));
        assertEquals(Boolean.TRUE, Json.bool(m, "ok"));
        assertEquals("a\"b\\cA", Json.str(m, "s"));
        assertNull(Json.str(m, "n"));
        assertEquals(7, Json.num(m, "missing", 7));
    }

    @Test public void notJson_isNull() {
        assertNull(Json.parse("nonsense"));
        assertNull(Json.parse("{\"a\":"));
        assertNull(Json.parse(null));
    }

    @Test public void quote() {
        assertEquals("\"a\\\"b\"", Json.quote("a\"b"));
    }
}
