package sim;

import java.util.HashMap;
import java.util.Map;

import static sim.Check.*;

public class YamlUtilTest {

    private static final String CTX = "register A init";

    /** parseByte as an unsigned int. */
    private static int pb(Object o) {
        return YamlUtil.parseByte(o, CTX) & 0xFF;
    }

    /** True if parseByte(o) fails with a message naming the context and the bad value (and part, if given). */
    private static boolean rejects(Object o, String shown, String part) {
        String m = errorOf(() -> YamlUtil.parseByte(o, CTX));
        return m != null && m.contains(CTX) && m.contains(shown) && (part == null || m.contains(part));
    }

    private static Map<String, Object> map(String key, Object value) {
        Map<String, Object> m = new HashMap<>();
        m.put(key, value);
        return m;
    }

    private static boolean hasAll(String msg, String... parts) {
        if (msg == null) return false;
        for (String p : parts) if (!msg.contains(p)) return false;
        return true;
    }

    public static void main(String[] args) {
        System.out.println("=== YamlUtilTest ===");

        // --- parseByte: accepted forms ---
        check("decimal 0 / 7 / 128", pb("0") == 0 && pb("7") == 7 && pb("128") == 0x80);
        check("decimal 255 is the upper bound", pb("255") == 255);
        check("0x hex, either digit case", pb("0x00") == 0 && pb("0xFF") == 255 && pb("0xff") == 255 && pb("0x1F") == 31);
        check("0X prefix accepted", pb("0X1f") == 31);
        check("surrounding whitespace ignored", pb(" 12 ") == 12 && pb("\t7\n") == 7 && pb("0x1F ") == 31);
        check("leading zeros are decimal, not octal", pb("010") == 10 && pb("09") == 9 && pb("00000000000255") == 255);
        check("Integer objects (as SnakeYAML gives them)", pb(0) == 0 && pb(200) == 200 && pb(255) == 255);
        check("Long objects", pb(7L) == 7 && pb(255L) == 255);

        // --- parseByte: errors carry context and the bad value ---
        String nul = errorOf(() -> YamlUtil.parseByte(null, CTX));
        check("null rejected with context", hasAll(nul, CTX, "null"));
        String emp = errorOf(() -> YamlUtil.parseByte("", CTX));
        check("empty string rejected with context", hasAll(emp, CTX, "empty"));
        String blank = errorOf(() -> YamlUtil.parseByte("   ", CTX));
        check("whitespace-only rejected as empty", hasAll(blank, CTX, "empty"));
        check("bare 0x prefix rejected", rejects("0x", "0x", "invalid"));
        check("bare 0X prefix rejected", rejects("0X", "0X", null));
        check("non-number zz rejected", rejects("zz", "zz", "invalid"));
        check("exponent 1e2 rejected", rejects("1e2", "1e2", null));
        check("float 5.0 rejected", rejects(5.0, "5.0", null));
        check("boolean rejected", rejects(Boolean.TRUE, "true", null));
        check("hex with inner space / double prefix rejected", rejects("0x 1F", "1F", null) && rejects("0x0x1", "0x0x1", null));
        check("256 out of range", rejects("256", "256", "out of range") && rejects(256, "256", "out of range"));
        check("-1 out of range", rejects("-1", "-1", "out of range") && rejects(-1, "-1", "out of range"));
        check("0x100 out of range", rejects("0x100", "0x100", "out of range"));
        check("Long 300 out of range", rejects(300L, "300", "out of range"));
        check("values beyond int range rejected",
                rejects("99999999999", "99999999999", null) && rejects(99999999999L, "99999999999", null)
                        && rejects("0xFFFFFFFF", "0xFFFFFFFF", null));
        check("negative hex rejected", rejects("0x-1", "0x-1", null));

        // --- requireString ---
        check("requireString returns the value", "A".equals(YamlUtil.requireString(map("name", "A"), "name", "register #1")));
        check("missing key names context and key",
                hasAll(errorOf(() -> YamlUtil.requireString(new HashMap<>(), "name", "register #1")), "register #1", "'name'"));
        check("empty string names context and key",
                hasAll(errorOf(() -> YamlUtil.requireString(map("name", ""), "name", "register #1")), "register #1", "'name'"));
        check("null value names context and key",
                hasAll(errorOf(() -> YamlUtil.requireString(map("reg", null), "reg", "instruction 1, micro-op #2")),
                        "instruction 1, micro-op #2", "'reg'"));
        check("non-string (Integer) rejected with context and key",
                hasAll(errorOf(() -> YamlUtil.requireString(map("reg", 5), "reg", "instruction 1, micro-op #2")),
                        "instruction 1, micro-op #2", "'reg'"));
        check("non-string (list) rejected",
                throwsOn(() -> YamlUtil.requireString(map("name", java.util.List.of("A")), "name", "c")));

        // --- requireInt ---
        check("requireInt returns the value",
                YamlUtil.requireInt(map("size", 2), "size", "register A") == 2
                        && YamlUtil.requireInt(map("size", 0), "size", "register A") == 0);
        check("missing size names context and key",
                hasAll(errorOf(() -> YamlUtil.requireInt(new HashMap<>(), "size", "register A")), "register A", "'size'"));
        check("null size names context and key",
                hasAll(errorOf(() -> YamlUtil.requireInt(map("size", null), "size", "register A")), "register A", "'size'"));
        check("string size names context, key and value",
                hasAll(errorOf(() -> YamlUtil.requireInt(map("size", "two"), "size", "register A")), "register A", "'size'", "two"));
        check("float / boolean size rejected with context",
                hasAll(errorOf(() -> YamlUtil.requireInt(map("size", 2.5), "size", "register A")), "register A", "'size'")
                        && hasAll(errorOf(() -> YamlUtil.requireInt(map("size", true), "size", "register A")), "register A", "'size'"));

        finish("YAMLUTIL");
    }
}
