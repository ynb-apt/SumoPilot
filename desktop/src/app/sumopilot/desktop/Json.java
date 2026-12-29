package app.sumopilot.desktop;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Just enough JSON for {@link Mcp}: objects are maps, arrays lists, numbers doubles. */
final class Json {
    private static final int DEEPEST = 60;
    private final String text;
    private int at, depth;

    private Json(String text) { this.text = text; }

    /** @throws IllegalArgumentException if it is not JSON */
    static Object read(String text) {
        Json j = new Json(text);
        Object o = j.value();
        j.space();
        if (j.at != text.length()) throw j.wrong();
        return o;
    }

    static String write(Object o) {
        StringBuilder b = new StringBuilder();
        write(o, b);
        return b.toString();
    }

    /** An object: name, value, name, value ... */
    static Map<String, Object> of(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]);
        return m;
    }

    /** What is in the object under this name, null if it is no object or does not have it. */
    static Object get(Object object, String name) { return object instanceof Map<?, ?> m ? m.get(name) : null; }

    private static void write(Object o, StringBuilder b) {
        if (o instanceof Map<?, ?> m) {
            char next = '{';
            for (var e : m.entrySet()) {
                b.append(next);
                write(e.getKey().toString(), b);
                b.append(':');
                write(e.getValue(), b);
                next = ',';
            }
            b.append(m.isEmpty() ? "{}" : "}");
        } else if (o instanceof List<?> l) {
            char next = '[';
            for (Object x : l) {
                b.append(next);
                write(x, b);
                next = ',';
            }
            b.append(l.isEmpty() ? "[]" : "]");
        } else if (o instanceof Double d && d == Math.rint(d) && Math.abs(d) < 1e15) {
            b.append(d.longValue()); // an id has to come back the way it was sent
        } else if (o == null || o instanceof Number || o instanceof Boolean) {
            b.append(o);
        } else {
            b.append('"');
            String s = o.toString();
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '"' || c == '\\') b.append('\\').append(c);
                else if (c == '\n') b.append("\\n");
                else if (c < 32) b.append(String.format("\\u%04x", (int) c));
                else b.append(c);
            }
            b.append('"');
        }
    }

    private Object value() {
        space();
        if (at >= text.length() || ++depth > DEEPEST) throw wrong();
        try {
            switch (text.charAt(at)) {
                case '{' -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    at++;
                    if (skip('}')) return m;
                    do {
                        space();
                        String name = string();
                        expect(':');
                        m.put(name, value());
                    } while (skip(','));
                    expect('}');
                    return m;
                }
                case '[' -> {
                    List<Object> l = new ArrayList<>();
                    at++;
                    if (skip(']')) return l;
                    do l.add(value());
                    while (skip(','));
                    expect(']');
                    return l;
                }
                case '"' -> { return string(); }
                case 't' -> { return word("true", true); }
                case 'f' -> { return word("false", false); }
                case 'n' -> { return word("null", null); }
                default -> {
                    int from = at;
                    while (at < text.length() && "+-.eE0123456789".indexOf(text.charAt(at)) >= 0) at++;
                    try {
                        return Double.parseDouble(text.substring(from, at));
                    } catch (NumberFormatException e) {
                        throw wrong();
                    }
                }
            }
        } finally {
            depth--;
        }
    }

    private Object word(String word, Object meaning) {
        if (!text.startsWith(word, at)) throw wrong();
        at += word.length();
        return meaning;
    }

    private String string() {
        if (at >= text.length() || text.charAt(at++) != '"') throw wrong();
        StringBuilder b = new StringBuilder();
        while (at < text.length()) {
            char c = text.charAt(at++);
            if (c == '"') return b.toString();
            if (c != '\\') {
                b.append(c);
                continue;
            }
            if (at >= text.length()) break;
            c = text.charAt(at++);
            switch (c) {
                case 'n' -> b.append('\n');
                case 't' -> b.append('\t');
                case 'r' -> b.append('\r');
                case 'b' -> b.append('\b');
                case 'f' -> b.append('\f');
                case 'u' -> {
                    if (at + 4 > text.length()) throw wrong();
                    try {
                        b.append((char) Integer.parseInt(text.substring(at, at + 4), 16));
                    } catch (NumberFormatException e) {
                        throw wrong();
                    }
                    at += 4;
                }
                default -> b.append(c);
            }
        }
        throw wrong();
    }

    private void space() {
        while (at < text.length() && text.charAt(at) <= ' ') at++;
    }

    private boolean skip(char c) {
        space();
        if (at >= text.length() || text.charAt(at) != c) return false;
        at++;
        return true;
    }

    private void expect(char c) {
        if (!skip(c)) throw wrong();
    }

    private IllegalArgumentException wrong() { return new IllegalArgumentException("no JSON at " + at); }
}
