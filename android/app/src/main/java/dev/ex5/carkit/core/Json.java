package dev.ex5.carkit.core;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A small reader for flat JSON objects ({"a":"x","n":5,"b":true,"z":null}), with no Android in it, so that the
 * rule classes that read JSON (ADB on request) can be desk-tested: on the desk Android's
 * org.json is only a stub. Nested objects and arrays are skipped over (their value reads as null). Anything that is
 * not a well-formed object gives null.
 */
public final class Json {
    private Json() { }

    /** The object's members: String, Long, Double, Boolean or null. Null when the text is not one JSON object. */
    public static Map<String, Object> parse(String text) {
        if (text == null) return null;
        Json.Reader r = new Json.Reader(text.trim());
        try {
            Map<String, Object> out = new LinkedHashMap<>();
            r.expect('{');
            r.ws();
            if (r.peek() == '}') { r.pos++; r.ws(); return r.done() ? out : null; }
            while (true) {
                r.ws();
                String key = r.string();
                r.ws();
                r.expect(':');
                r.ws();
                out.put(key, r.value());
                r.ws();
                char c = r.next();
                if (c == '}') break;
                if (c != ',') return null;
            }
            r.ws();
            return r.done() ? out : null;
        } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
            return null;
        }
    }

    public static String str(Map<String, Object> m, String key) {
        Object o = m == null ? null : m.get(key);
        return o instanceof String ? (String) o : null;
    }

    /** A whole number, or def when absent or not a whole number. */
    public static long num(Map<String, Object> m, String key, long def) {
        Object o = m == null ? null : m.get(key);
        if (o instanceof Long) return (Long) o;
        if (o instanceof Double && (Double) o == Math.rint((Double) o)) return (long) (double) (Double) o;
        return def;
    }

    public static Boolean bool(Map<String, Object> m, String key) {
        Object o = m == null ? null : m.get(key);
        return o instanceof Boolean ? (Boolean) o : null;
    }

    /** A JSON string literal, quotes included. */
    public static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20) b.append(String.format(java.util.Locale.US, "\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }

    private static final class Reader {
        final String s;
        int pos;
        Reader(String s) { this.s = s; }
        char peek() { return s.charAt(pos); }
        char next() { return s.charAt(pos++); }
        boolean done() { return pos == s.length(); }
        void ws() { while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) pos++; }
        void expect(char c) { if (next() != c) throw new IllegalArgumentException(); }

        String string() {
            expect('"');
            StringBuilder b = new StringBuilder();
            while (true) {
                char c = next();
                if (c == '"') return b.toString();
                if (c == '\\') {
                    char e = next();
                    switch (e) {
                        case 'n': b.append('\n'); break;
                        case 't': b.append('\t'); break;
                        case 'r': b.append('\r'); break;
                        case 'b': b.append('\b'); break;
                        case 'f': b.append('\f'); break;
                        case 'u': b.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16)); pos += 4; break;
                        default: b.append(e);
                    }
                } else {
                    b.append(c);
                }
            }
        }

        Object value() {
            char c = peek();
            if (c == '"') return string();
            if (s.startsWith("true", pos)) { pos += 4; return Boolean.TRUE; }
            if (s.startsWith("false", pos)) { pos += 5; return Boolean.FALSE; }
            if (s.startsWith("null", pos)) { pos += 4; return null; }
            if (c == '{' || c == '[') { skipNested(); return null; }
            int start = pos;
            while (pos < s.length() && "+-0123456789.eE".indexOf(s.charAt(pos)) >= 0) pos++;
            String n = s.substring(start, pos);
            if (n.isEmpty()) throw new IllegalArgumentException();
            if (n.matches("-?\\d{1,18}")) return Long.parseLong(n);
            return Double.parseDouble(n);
        }

        void skipNested() {
            int depth = 0;
            boolean inString = false;
            do {
                char c = next();
                if (inString) {
                    if (c == '\\') pos++;
                    else if (c == '"') inString = false;
                } else if (c == '"') inString = true;
                else if (c == '{' || c == '[') depth++;
                else if (c == '}' || c == ']') depth--;
            } while (depth > 0);
        }
    }
}
