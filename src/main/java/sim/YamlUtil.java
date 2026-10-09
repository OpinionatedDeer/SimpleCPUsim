package sim;

import java.util.Map;

/** Shared value parsing and validation for the YAML loaders. */
final class YamlUtil {

    private YamlUtil() {}

    /** Parse an unsigned byte (0..255) written as decimal or 0x-prefixed hex. */
    static byte parseByte(Object obj, String context) {
        if (obj == null) {
            throw new RuntimeException(context + ": invalid byte value: null");
        }

        String s = obj.toString().trim();
        if (s.isEmpty()) {
            throw new RuntimeException(context + ": invalid byte value: empty string");
        }

        int value;
        try {
            if (s.startsWith("0x") || s.startsWith("0X")) {
                value = Integer.parseInt(s.substring(2), 16);
            } else {
                value = Integer.parseInt(s);
            }
        } catch (NumberFormatException e) {
            throw new RuntimeException(context + ": invalid byte value: " + s);
        }

        if (value < 0 || value > 0xFF) {
            throw new RuntimeException(context + ": byte value out of range 0..255: " + s);
        }
        return (byte) value;
    }

    static String requireString(Map<?, ?> map, String key, String context) {
        Object v = map.get(key);
        if (!(v instanceof String) || ((String) v).isEmpty()) {
            throw new RuntimeException(context + ": missing or invalid '" + key + "'");
        }
        return (String) v;
    }

    static int requireInt(Map<?, ?> map, String key, String context) {
        Object v = map.get(key);
        if (!(v instanceof Integer)) {
            throw new RuntimeException(context + ": '" + key + "' must be an integer, got "
                    + (v == null ? "nothing" : "'" + v + "'"));
        }
        return (Integer) v;
    }
}
