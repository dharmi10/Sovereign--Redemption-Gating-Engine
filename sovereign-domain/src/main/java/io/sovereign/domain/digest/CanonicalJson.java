package io.sovereign.domain.digest;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A minimal canonical JSON writer: keys sorted, no insignificant whitespace, integers only, and no
 * floating point anywhere. Written by hand rather than taken from Jackson because the domain
 * module may not depend on a framework (ADR 0004) and because the exact byte layout is the thing
 * being hashed — a library upgrade must not be able to change a digest.
 *
 * <p>Strings are escaped to the JSON minimum. Numbers are written as {@code long} or
 * {@link BigInteger} decimal text, so a digest never depends on a formatting locale.
 */
public final class CanonicalJson {

    private CanonicalJson() {
    }

    /** An ordered, sorted JSON object under construction. */
    public static final class Obj {
        private final Map<String, String> fields = new TreeMap<>();

        public Obj put(String key, String value) {
            fields.put(key, value == null ? "null" : quote(value));
            return this;
        }

        public Obj put(String key, long value) {
            fields.put(key, Long.toString(value));
            return this;
        }

        public Obj put(String key, BigInteger value) {
            fields.put(key, value.toString());
            return this;
        }

        public Obj put(String key, boolean value) {
            fields.put(key, Boolean.toString(value));
            return this;
        }

        public Obj put(String key, Enum<?> value) {
            return put(key, value == null ? null : value.name());
        }

        public Obj put(String key, Obj value) {
            fields.put(key, value.render());
            return this;
        }

        public Obj putArray(String key, List<Obj> values) {
            fields.put(key, renderArray(values.stream().map(Obj::render).toList()));
            return this;
        }

        public Obj putStringArray(String key, List<String> values) {
            fields.put(key, renderArray(values.stream().map(CanonicalJson::quote).toList()));
            return this;
        }

        public String render() {
            List<String> parts = new ArrayList<>(fields.size());
            fields.forEach((key, value) -> parts.add(quote(key) + ":" + value));
            return "{" + String.join(",", parts) + "}";
        }

        @Override
        public String toString() {
            return render();
        }
    }

    public static Obj object() {
        return new Obj();
    }

    public static String array(List<Obj> values) {
        return renderArray(values.stream().map(Obj::render).toList());
    }

    private static String renderArray(List<String> rendered) {
        return "[" + String.join(",", rendered) + "]";
    }

    static String quote(String raw) {
        StringBuilder out = new StringBuilder(raw.length() + 2).append('"');
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }
}
