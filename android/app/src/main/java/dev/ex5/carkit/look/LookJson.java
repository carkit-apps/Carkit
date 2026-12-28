package dev.ex5.carkit.look;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A whole-JSON reader (objects as LinkedHashMap in file order, arrays as ArrayList, numbers as Double, strings,
 * Boolean, null) for the glTF model and the sprite sheet's frames. Plain Java, so that the desk tests can read the
 * car's real files (on the desk Android's org.json is only a stub). Throws IllegalArgumentException on bad text.
 */
public final class LookJson {
    private final String s;
    private int pos;

    private LookJson(String s) { this.s = s; }

    public static Object parse(String text) {
        LookJson r = new LookJson(text);
        r.ws();
        Object v = r.value();
        r.ws();
        if (r.pos != r.s.length()) throw new IllegalArgumentException("text after the JSON at " + r.pos);
        return v;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> obj(Object o, String key) {
        Object v = o instanceof Map ? ((Map<String, Object>) o).get(key) : null;
        return v instanceof Map ? (Map<String, Object>) v : null;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> arr(Object o, String key) {
        Object v = o instanceof Map ? ((Map<String, Object>) o).get(key) : null;
        return v instanceof List ? (List<Object>) v : null;
    }

    @SuppressWarnings("unchecked")
    public static int num(Object o, String key, int fallback) {
        Object v = o instanceof Map ? ((Map<String, Object>) o).get(key) : null;
        return v instanceof Double ? (int) Math.round((Double) v) : fallback;
    }

    @SuppressWarnings("unchecked")
    public static String str(Object o, String key) {
        Object v = o instanceof Map ? ((Map<String, Object>) o).get(key) : null;
        return v instanceof String ? (String) v : null;
    }

    private void ws() { while (pos < s.length() && s.charAt(pos) <= ' ') pos++; }

    private Object value() {
        if (pos >= s.length()) throw new IllegalArgumentException("JSON ends early");
        char c = s.charAt(pos);
        switch (c) {
            case '{': {
                pos++;
                Map<String, Object> m = new LinkedHashMap<>();
                ws();
                if (peek() == '}') { pos++; return m; }
                while (true) {
                    ws();
                    String k = string();
                    ws();
                    expect(':');
                    ws();
                    m.put(k, value());
                    ws();
                    char n = next();
                    if (n == '}') return m;
                    if (n != ',') throw new IllegalArgumentException("',' or '}' expected at " + (pos - 1));
                }
            }
            case '[': {
                pos++;
                List<Object> l = new ArrayList<>();
                ws();
                if (peek() == ']') { pos++; return l; }
                while (true) {
                    ws();
                    l.add(value());
                    ws();
                    char n = next();
                    if (n == ']') return l;
                    if (n != ',') throw new IllegalArgumentException("',' or ']' expected at " + (pos - 1));
                }
            }
            case '"': return string();
            case 't': word("true"); return Boolean.TRUE;
            case 'f': word("false"); return Boolean.FALSE;
            case 'n': word("null"); return null;
            default: return number();
        }
    }

    private char peek() {
        if (pos >= s.length()) throw new IllegalArgumentException("JSON ends early");
        return s.charAt(pos);
    }

    private char next() { char c = peek(); pos++; return c; }

    private void expect(char c) { if (next() != c) throw new IllegalArgumentException("'" + c + "' expected at " + (pos - 1)); }

    private void word(String w) {
        if (!s.startsWith(w, pos)) throw new IllegalArgumentException(w + " expected at " + pos);
        pos += w.length();
    }

    private Double number() {
        int start = pos;
        while (pos < s.length() && "+-0123456789.eE".indexOf(s.charAt(pos)) >= 0) pos++;
        if (start == pos) throw new IllegalArgumentException("value expected at " + pos);
        return Double.valueOf(s.substring(start, pos));
    }

    private String string() {
        expect('"');
        int start = pos;
        // The common case (the glTF's big base64 buffer): no escapes, one substring.
        while (pos < s.length()) {
            char c = s.charAt(pos);
            if (c == '"') { String r = s.substring(start, pos); pos++; return r; }
            if (c == '\\') break;
            pos++;
        }
        StringBuilder b = new StringBuilder(s.substring(start, pos));
        while (true) {
            char c = next();
            if (c == '"') return b.toString();
            if (c != '\\') { b.append(c); continue; }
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
        }
    }
}
